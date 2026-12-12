package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Changes;
import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.construction.ConstructionPreparation;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 宿主与后台轮流持有一批解释。只有宿主能读世界，只有后台能打开或释放卡。 */
final class SiteInspectionService {

    private static final int MAX_REQUESTS = 2;
    private static final long TARGET_LIMIT = 16L * 1024 * 1024;
    private static final long BATCH_THRESHOLD = 1024 * 1024;
    // 一个位置留给已发布批次、尚未退出执行壳的工作者。检查只读正式卡，不使用会话临时目录。
    private final SessionWorker worker = new SessionWorker("qz-architect-inspect", "现场检查", MAX_REQUESTS + 1, () -> {});
    private final List<Request> pending = new ArrayList<>();
    private final Function<InstanceFacts, WorldServer> validate;
    private SiteWatch watch;

    SiteInspectionService(Function<InstanceFacts, WorldServer> validate) {
        this.validate = validate;
    }

    /** 单人工作台同时只有一个选中对象；更换订阅时旧票据只能关闭自身。 */
    SingleplayerSession.Query watch(WorldServer world, Consumer<Outcome<Changes>> reply) {
        if (watch != null) watch.close();
        SiteWatch next = new SiteWatch(world);
        watch = next;
        reply.accept(Outcome.ok(next.changes));
        return () -> {
            if (watch == next) {
                next.close();
                watch = null;
            }
        };
    }

    SingleplayerSession.Query inspect(InstanceFacts fixed, WorldServer world, Path file, List<Cell> cells,
        Consumer<Outcome<List<Result>>> reply) {
        if (pending.size() >= MAX_REQUESTS) {
            throw new IllegalArgumentException(worker.busyMessage());
        }
        Request request = new Request(fixed, world, file, cells, reply);
        request.submit();
        pending.add(request);
        return request.ticket;
    }

    void pumpHost(long deadline) {
        if (pending.isEmpty()) {
            return;
        }
        for (Request request : new ArrayList<>(pending)) {
            if (request.ready && System.nanoTime() < deadline) {
                request.observe(deadline);
            }
        }
    }

    void close() {
        if (watch != null) {
            watch.close();
            watch = null;
        }
        List<Request> closing = new ArrayList<>(pending);
        pending.clear();
        for (Request request : closing) {
            request.ticket.close();
        }
        // 等所有在途切片退出，再释放交给宿主但尚未消费完的批次所持的读取器。
        worker.finish(() -> closing.forEach(Request::release));
    }

    /** 客户端持有已结束的查询句柄时，不连带保留世界、蓝图或回调。 */
    private static final class Ticket implements SingleplayerSession.Query {

        private volatile boolean cancelled;

        @Override
        public void close() {
            cancelled = true;
        }
    }

    private final class Request {

        private final InstanceFacts fixed;
        private final WorldServer world;
        private final Path file;
        private final List<Cell> cells;
        private final Consumer<Outcome<List<Result>>> reply;
        private final ForgeBlockContent content = ForgeBlockContent.snapshot();
        private final ConstructionData.Interpreter interpreter;
        private final ConstructionPreparation preparation = new ConstructionPreparation(false);
        private final List<ConstructionData.Interpretation> batch = new ArrayList<>();
        private final List<Result> results = new ArrayList<>();
        private final Ticket ticket = new Ticket();
        // 后台发布后不再接触本批，直到宿主消费完并提交下一批。
        private volatile boolean ready;
        private BodyReader body;
        private ConstructionData.Target candidate;
        private long held;
        private int prepared;
        private String failure;

        Request(InstanceFacts fixed, WorldServer world, Path file, List<Cell> cells, Consumer<Outcome<List<Result>>> reply) {
            this.fixed = fixed;
            this.world = world;
            this.file = file;
            this.cells = cells;
            this.reply = reply;
            interpreter = content.semantics().forConstruction(fixed.construction.initialContents);
        }

        private void submit() {
            ready = false;
            worker.executeSlices(this::advance, () -> {
                if (ticket.cancelled || failure != null || prepared == cells.size()) {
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
                while (!ticket.cancelled && prepared < cells.size() && held < BATCH_THRESHOLD) {
                    if (System.nanoTime() >= deadline) {
                        return false;
                    }
                    if (candidate == null) {
                        candidate = locate(cells.get(prepared));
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

        private void observe(long deadline) {
            if (!ticket.cancelled && failure == null) {
                try {
                    // 解释与观察共用本用途快照；能力替换只影响后续查询。
                    if (validate.apply(fixed) != world) {
                        throw new IllegalArgumentException("世界已变化，请重新检查");
                    }
                    int first = prepared - batch.size();
                    while (!ticket.cancelled && results.size() < prepared) {
                        if (System.nanoTime() >= deadline) {
                            return;
                        }
                        int index = results.size() - first;
                        results.add(SiteObservation.read(world, content, cells.get(results.size()), batch.get(index)));
                        batch.set(index, null);
                    }
                } catch (RuntimeException error) {
                    fail(error);
                }
            }
            batch.clear();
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
            if (!ticket.cancelled) {
                reply.accept(failure == null ? Outcome.ok(Collections.unmodifiableList(results)) : Outcome.failed(failure));
            }
        }

        private void fail(Exception error) {
            if (ticket.cancelled) {
                return;
            }
            if (failure == null) {
                failure = "现场检查失败：" + error.getMessage();
            }
            if (!(error instanceof IllegalArgumentException)) {
                int index = ready ? results.size() : prepared;
                Cell cell = cells.get(Math.min(index, cells.size() - 1));
                ServerRuntime.LOG.error("现场检查失败，实例：" + fixed.id + "，格位：" + cell.x + "," + cell.y + "," + cell.z, error);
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
