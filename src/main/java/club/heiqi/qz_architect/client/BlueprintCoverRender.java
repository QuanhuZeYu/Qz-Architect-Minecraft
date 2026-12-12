package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 一张图只持有当前局部、有界预取和固定尺寸的离屏缓冲。后台与客户端按局部移交所有权。 */
final class BlueprintCoverRender implements AutoCloseable {

    final BlueprintIdentity identity;
    private final Path file;
    private final ClientRuntime client;
    private final Executor worker;
    private final SharedContentAccess content;
    private final PreviewPlanner planner;
    private final PreviewBackend backend;
    private volatile boolean closed;

    // 读取期间仅工作者访问；关闭与当前后台批次的回执汇合后释放租约。
    private SharedContentAccess.Lease lease;
    private PreviewPlanner.Read read;
    private SpatialTransform transform;
    private long sx, sy, sz, x, y, z;

    private boolean pending, exhausted;
    private Exception failure;
    private final ArrayBlockingQueue<PreviewOrientation> ready = new ArrayBlockingQueue<>(2);
    private boolean geometryReady;
    private PreviewBackend.Builder building;
    private BlueprintPortrait portrait;
    private ByteBuffer captured;
    private byte[] pixels;

    BlueprintCoverRender(BlueprintIdentity identity, Path file, ClientRuntime client, Executor worker,
        SharedContentAccess content, PreviewPlanner planner, PreviewBackend backend) {
        this.identity = identity;
        this.file = file;
        this.client = client;
        this.worker = worker;
        this.content = content;
        this.planner = planner;
        this.backend = backend;
    }

    byte[] advance(long deadline) throws Exception {
        if (failure != null) throw failure;
        if (pixels != null) return pixels;
        if (captured != null) {
            if (!pending) submit(this::resolve);
            return null;
        }
        do {
            if (building == null) {
                PreviewOrientation part = ready.poll();
                if (part != null) building = backend.beginCover(part);
            }
            if (!pending && !exhausted && ready.remainingCapacity() > 0) submit(this::decode);
            if (building == null) {
                if (exhausted) capture();
                return null;
            }
            if (!geometryReady) {
                geometryReady = building.advance(deadline);
                if (!geometryReady || System.nanoTime() >= deadline) return null;
            }
            if (building.coverFaces().isEmpty()) {
                building = null;
                geometryReady = false;
                continue;
            }
            if (portrait == null) {
                portrait = backend.portrait(sx, sy, sz);
                if (System.nanoTime() >= deadline) return null;
            }
            if (!portrait.draw(building.coverFaces(), deadline)) return null;
            building = null;
            geometryReady = false;
        } while (System.nanoTime() < deadline);
        return null;
    }

    private void capture() {
        if (portrait == null) {
            pixels = BlueprintPortrait.EMPTY;
            return;
        }
        captured = portrait.capture();
        portrait.close();
        portrait = null;
        submit(this::resolve);
    }

    private void submit(Runnable batch) {
        pending = true;
        try {
            worker.execute(batch);
        } catch (RejectedExecutionException busy) {
            // 队列与世界预览共享；保留当前位置，下个客户端机会再申请。
            pending = false;
        }
    }

    private void open() throws IOException {
        lease = content.acquire(file);
        if (!identity.equals(lease.identity())) throw new IOException("蓝图身份已变化，请刷新列表");
        lease.read(reader -> {
            sx = reader.sizeX();
            sy = reader.sizeY();
            sz = reader.sizeZ();
            transform = SpatialTransform.identity(sx, sy, sz);
            return null;
        });
    }

    private void decode() {
        try {
            if (!closed && lease == null) open();
            long deadline = System.nanoTime() + 5_000_000L;
            while (!closed && ready.remainingCapacity() > 0) {
                if (read == null) read = planner.begin(lease, new PreviewPart.Key(x, y, z), () -> !closed);
                if (read.advance(deadline)) {
                    PreviewPart part = read.result();
                    read.close();
                    read = null;
                    // 只有主体或实体才需要客户端编译；纯邻域和空局部在后台连续越过。
                    if (!part.cells.isEmpty() || !part.entities.isEmpty()) {
                        ready.add(new PreviewOrientation(part, transform));
                    }
                    if (!nextPart()) {
                        client.post(() -> {
                            exhausted = true;
                            returned();
                        });
                        return;
                    }
                }
                if (System.nanoTime() >= deadline) {
                    worker.execute(this::decode);
                    return;
                }
            }
        } catch (RejectedExecutionException busy) {
            // 读片已让出，交回客户端续排。
        } catch (IOException | RuntimeException error) {
            fail(error);
            return;
        }
        client.post(this::returned);
    }

    private boolean nextPart() {
        // 以最后一个合法索引作比较，避免分区总数乘积或向上取整溢出。
        if (++x <= (sx - 1) / PreviewPart.EDGE) return true;
        x = 0;
        if (++z <= (sz - 1) / PreviewPart.EDGE) return true;
        z = 0;
        return ++y <= (sy - 1) / PreviewPart.EDGE;
    }

    private void resolve() {
        try {
            if (!lease.valid()) throw new IOException("蓝图已变化，请刷新列表");
            byte[] result = closed ? null : BlueprintPortrait.resolve(captured);
            client.post(() -> {
                pixels = result;
                returned();
            });
        } catch (IOException | RuntimeException error) {
            fail(error);
        }
    }

    private void fail(Exception error) {
        client.post(() -> {
            failure = error;
            returned();
        });
    }

    private void returned() {
        pending = false;
        if (closed) release();
    }

    private void release() {
        ready.clear();
        if (read != null) read.close();
        if (lease != null) client.retireLease(lease);
        read = null;
        lease = null;
    }

    @Override
    public void close() {
        closed = true;
        building = null;
        if (portrait != null) portrait.close();
        if (!pending) release();
    }
}
