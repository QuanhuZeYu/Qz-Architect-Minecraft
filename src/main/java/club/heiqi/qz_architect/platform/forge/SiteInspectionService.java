package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionOrder;
import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Changes;
import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.construction.SiteReview;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;
import club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionChunks;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.construction.ConstructionPreparation;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 宿主与后台轮流持有一批解释。只有宿主能读世界，只有后台能打开或释放卡。 */
final class SiteInspectionService {

    // 单格、可见窗口和整实例各有一次在途查询；限制低持有量或无解释目标的批长。
    private static final int MAX_REQUESTS = 3;
    private static final int BATCH_CELLS = 1024;
    private static final long TARGET_LIMIT = 16L * 1024 * 1024;
    private static final long BATCH_THRESHOLD = 1024 * 1024;
    // 为刚取消、仍在释放读取器的一组请求保留位置，另留一个给刚发布批次、尚未退出的工作者。
    private static final int MAX_PENDING = 2 * MAX_REQUESTS;
    private final SessionWorker worker = new SessionWorker("qz-architect-inspect", "现场检查", MAX_PENDING + 1, () -> {});
    private final List<Request> pending = new ArrayList<>();
    private final Function<InstanceFacts, WorldServer> validate;
    private SiteWatch watch;
    private Runnable validateWatch;

    SiteInspectionService(Function<InstanceFacts, WorldServer> validate) {
        this.validate = validate;
    }

    /** 一份工作台订阅只对应受理时的实例版本和世界。旧票据只释放自己的监听。 */
    ToolSession.Query watch(InstanceFacts fixed, WorldServer world, Consumer<Outcome<Changes>> reply) {
        clearWatch();
        SiteWatch next = new SiteWatch(world);
        watch = next;
        validateWatch = () -> {
            try {
                if (validate.apply(fixed) != world) throw new IllegalArgumentException("实例世界已变化");
            } catch (IllegalArgumentException | IllegalStateException changed) {
                clearWatch();
                reply.accept(Outcome.failed(changed.getMessage()));
            }
        };
        reply.accept(Outcome.ok(next.changes));
        return () -> {
            if (watch == next) clearWatch();
        };
    }

    private void clearWatch() {
        if (watch != null) watch.close();
        watch = null;
        validateWatch = null;
    }

    ToolSession.Query inspect(InstanceFacts fixed, WorldServer world, Path file, List<Cell> cells,
        Consumer<Outcome<List<Result>>> reply) {
        checkCapacity();
        return start(new Request(fixed, world, file, cells.size()) {

            private final List<Result> results = new ArrayList<>();

            @Override
            Cell cell(long ordinal) {
                return cells.get(Math.toIntExact(ordinal));
            }

            @Override
            void accept(Result result) {
                results.add(result);
            }

            @Override
            void finish(String failure) {
                reply.accept(failure == null ? Outcome.ok(Collections.unmodifiableList(results)) : Outcome.failed(failure));
            }
        }, true);
    }

    ToolSession.Query review(InstanceFacts fixed, WorldServer world, Path file, Consumer<Outcome<SiteReview>> reply) {
        checkCapacity();
        long total = Math.multiplyExact(fixed.sizeX, Math.multiplyExact(fixed.sizeY, fixed.sizeZ));
        SiteReview.Scan scan = new SiteReview.Scan(total);
        // 只借用施工的区块柱顺序，不改玩家配置。按世界 Y 分层时，有序行沿世界 X 延伸。
        ConstructionConfig columns = new ConstructionConfig(SpatialTransform.Axis.Y, false, true, false, false);
        ConstructionOrder order = new ConstructionOrder(fixed.construction(columns));
        ToolSession.Query ticket = start(new Request(fixed, world, file, total) {

            private long x, y, z;
            private long endX = -1;

            @Override
            Cell cell(long ordinal) {
                if (x > endX) {
                    ConstructionOrder.Box row = order.nextOrdered(16);
                    if (row == null) throw new IllegalStateException("整图复核范围提前结束");
                    long[] a = fixed.transform.cell(row.low[0], row.low[1], row.low[2]);
                    long[] b = fixed.transform.cell(row.high[0], row.high[1], row.high[2]);
                    x = Math.min(a[0], b[0]);
                    endX = Math.max(a[0], b[0]);
                    y = a[1];
                    z = a[2];
                }
                return new Cell(x++, y, z);
            }

            @Override
            void accept(Result result) {
                scan.accept(result);
            }

            @Override
            void progress() {
                reply.accept(Outcome.ok(scan.snapshot()));
            }

            @Override
            void finish(String failure) {
                if (failure == null) progress();
                else reply.accept(Outcome.failed(failure));
            }
        }, false);
        reply.accept(Outcome.ok(scan.snapshot()));
        return ticket;
    }

    private void checkCapacity() {
        int active = 0;
        for (Request request : pending) {
            if (!request.ticket.cancelled) active++;
        }
        if (active >= MAX_REQUESTS || pending.size() >= MAX_PENDING) {
            throw new IllegalArgumentException(worker.busyMessage());
        }
    }

    private ToolSession.Query start(Request request, boolean interactive) {
        // 仅主动整图复核申请区块，点查和可见投影仍只读已加载现场。
        if (!interactive) request.window = new ForgeConstructionChunks(request.world);
        request.submit();
        // 点查和投影有自己的短批次，不被整实例扫描占满宿主时段。
        if (interactive) pending.add(0, request);
        else pending.add(request);
        return request.ticket;
    }

    void pumpHost(long deadline) {
        if (validateWatch != null) validateWatch.run();
        if (pending.isEmpty()) {
            return;
        }
        // 给后续材料查询和作业留出时间。取消回收只做交接，不读取世界。
        long now = System.nanoTime();
        long until = now + Math.max(0, deadline - now) / 2;
        List<Request> current = new ArrayList<>(pending);
        int left = current.size();
        for (Request request : current) {
            if (request.ticket.cancelled) request.releaseWindow();
            now = System.nanoTime();
            if (request.ready && (request.ticket.cancelled || now < until)) {
                request.observe(now + Math.max(0, until - now) / left);
            }
            left--;
        }
    }

    void close() {
        clearWatch();
        List<Request> closing = new ArrayList<>(pending);
        pending.clear();
        for (Request request : closing) {
            request.ticket.close();
            request.releaseWindow();
        }
        // 等所有在途切片退出，再释放交给宿主但尚未消费完的批次所持的读取器。
        worker.finish(() -> closing.forEach(Request::release));
    }

    /** 客户端持有已结束的查询句柄时，不连带保留世界、蓝图或回调。 */
    private static final class Ticket implements ToolSession.Query {

        private volatile boolean cancelled;

        @Override
        public void close() {
            cancelled = true;
        }
    }

    private abstract class Request {

        private final InstanceFacts fixed;
        private final WorldServer world;
        private final DedicatedAccess access;
        private final Path file;
        private final long total;
        private final ForgeBlockContent content = ForgeBlockContent.snapshot();
        private final ConstructionData.Interpreter interpreter;
        private final ConstructionPreparation preparation = new ConstructionPreparation(false);
        private final List<ConstructionData.Interpretation> batch = new ArrayList<>();
        private final List<Cell> positions = new ArrayList<>();
        private final Ticket ticket = new Ticket();
        private ForgeConstructionChunks window;
        // 后台发布后不再接触本批，直到宿主消费完并提交下一批。
        private volatile boolean ready;
        private BodyReader body;
        private ConstructionData.Target candidate;
        private long held;
        private long prepared;
        private int consumed;
        private String failure;

        Request(InstanceFacts fixed, WorldServer world, Path file, long total) {
            this.fixed = fixed;
            this.world = world;
            access = new DedicatedAccess(world, fixed.owner, DedicatedAccess.Use.INSPECT);
            this.file = file;
            this.total = total;
            interpreter = content.semantics().forProjection(fixed).forConstruction(fixed.construction.initialContents);
        }

        abstract Cell cell(long ordinal);

        abstract void accept(Result result);

        void progress() {}

        abstract void finish(String failure);

        private void submit() {
            ready = false;
            worker.executeSlices(this::advance, () -> {
                if (ticket.cancelled || failure != null || prepared == total) {
                    release();
                }
                ready = true;
            });
        }

        private boolean advance() {
            if (ticket.cancelled || failure != null) {
                return true;
            }
            try {
                long deadline = System.nanoTime() + ForgeJobDriver.budgetNanos();
                if (body == null) {
                    body = PngCardReader.openBody(file, fixed.content, () -> !ticket.cancelled, 0);
                    if (body.sizeX() != fixed.sizeX || body.sizeY() != fixed.sizeY || body.sizeZ() != fixed.sizeZ) {
                        throw new IOException("蓝图尺寸与实例不符");
                    }
                }
                // 只留下当前格解释。越过交接线后先交付，至多多持有一个已准入的目标。
                while (!ticket.cancelled && prepared < total && batch.size() < BATCH_CELLS && held < BATCH_THRESHOLD) {
                    if (System.nanoTime() >= deadline) {
                        return false;
                    }
                    if (candidate == null) {
                        Cell position = cell(prepared);
                        candidate = locate(position);
                        positions.add(position);
                    }
                    ConstructionData.Prepared step = preparation.prepare(body, candidate, TARGET_LIMIT,
                        ConstructionPreparation.TARGET_BYTES, interpreter, fixed.transform, deadline);
                    if (step.targets.isEmpty() && step.minimum <= TARGET_LIMIT) {
                        return false;
                    }
                    ConstructionData.Interpretation target = null;
                    if (!step.targets.isEmpty()) {
                        // 正式组成与伴随的根解释就是查询格，成员顺序不是格位顺序。
                        ConstructionData.Target root = step.targets.get(0);
                        if (root.x != candidate.x || root.y != candidate.y || root.z != candidate.z) {
                            throw new IllegalStateException("现场检查解释与查询格位不符");
                        }
                        target = root.interpretation;
                    } else {
                        preparation.clear();
                    }
                    batch.add(target);
                    if (target != null) {
                        held = Math.addExact(held, target.memoryBytes());
                    }
                    prepared++;
                    candidate = null;
                }
            } catch (IOException | RuntimeException error) {
                fail(error);
            }
            return true;
        }

        private ConstructionData.Target locate(Cell cell) throws IOException {
            long[] local = fixed.transform.inverseCell(cell.x, cell.y, cell.z);
            long x = local[0];
            long y = local[1];
            long z = local[2];
            if (x < 0 || x >= fixed.sizeX || y < 0 || y >= fixed.sizeY || z < 0 || z >= fixed.sizeZ) {
                throw new IllegalArgumentException("检查位置不在实例范围内");
            }
            return new ConstructionData.Target(x, y, z, body.cellReference(x, y, z));
        }

        // 后台可能还在读卡，甚至已经归还最后一批所用的读取器。Forge 票据始终由宿主单独回收。
        private void releaseWindow() {
            if (window == null) return;
            try {
                window.close();
            } catch (RuntimeException error) {
                // 一个用途的释放失败不能跳过同会话其他票据和后台读卡收尾。
                if (ticket.cancelled) ServerRuntime.LOG.error("现场复核取消后区块释放失败：" + fixed.id, error);
                else fail(error);
            } finally {
                window = null;
            }
        }

        private void observe(long deadline) {
            if (!ticket.cancelled && failure == null) {
                try {
                    // 解释与观察共用本用途快照；能力替换只影响后续查询。
                    if (validate.apply(fixed) != world) {
                        throw new IllegalArgumentException("世界已变化，请重新检查");
                    }
                    int start = consumed;
                    while (!ticket.cancelled && consumed < batch.size()) {
                        if (System.nanoTime() >= deadline) {
                            if (consumed > start) progress();
                            return;
                        }
                        Cell cell = positions.get(consumed);
                        int x = Math.toIntExact(cell.x);
                        int z = Math.toIntExact(cell.z);
                        access.require(x, Math.toIntExact(cell.y), z);
                        if (window != null && !window.holds(x, z)) {
                            int[] chunk = { x >> 4, z >> 4, x >> 4, z >> 4 };
                            if (!window.retainRegions(Collections.singletonList(chunk), deadline)) {
                                if (consumed > start) progress();
                                return;
                            }
                        }
                        accept(SiteObservation.read(world, content, cell, batch.get(consumed)));
                        batch.set(consumed, null);
                        consumed++;
                    }
                    if (!ticket.cancelled && prepared < total) progress();
                } catch (IOException | RuntimeException error) {
                    fail(error);
                }
            }
            if (ticket.cancelled || failure != null || prepared == total) releaseWindow();
            batch.clear();
            positions.clear();
            consumed = 0;
            held = 0;
            if (worker.isShutdown()) {
                return;
            }
            if (body != null) {
                // 取消或现场失败也交还后台，由同一收尾路径释放卡。
                submit();
                return;
            }
            pending.remove(this);
            if (!ticket.cancelled) finish(failure);
        }

        private void fail(Exception error) {
            if (ticket.cancelled) {
                return;
            }
            if (failure == null) {
                failure = "现场检查失败：" + error.getMessage();
            }
            if (!(error instanceof IllegalArgumentException)) {
                int index = ready ? consumed : positions.size() - 1;
                String where = "现场检查失败，实例：" + fixed.id;
                if (index >= 0 && index < positions.size()) {
                    Cell cell = positions.get(index);
                    where += "，格位：" + cell.x + "," + cell.y + "," + cell.z;
                }
                ServerRuntime.LOG.error(where, error);
            }
        }

        private void release() {
            preparation.clear();
            candidate = null;
            if (body != null) {
                try {
                    body.close();
                } catch (IOException error) {
                    fail(error);
                } finally {
                    body = null;
                }
            }
        }
    }
}
