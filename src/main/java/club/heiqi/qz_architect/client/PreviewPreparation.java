package club.heiqi.qz_architect.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.library.SharedContentAccess;

/** 局部读取与外观生成的有界流水；票据从提交到消费占用同一槽位，状态通过回执交回客户端。 */
final class PreviewPreparation {

    private static final int CAPACITY = 4;
    private final Executor worker;
    private final Consumer<Runnable> post;
    private final PreviewPlanner planner;
    private final PreviewBackend backend;
    private final BiConsumer<PreviewSession, String> failed;
    private final Runnable changed;
    private final Set<Ticket> tickets = new LinkedHashSet<>();
    private final List<Ticket> batch = new ArrayList<>();
    private final ArrayDeque<Ticket> ready = new ArrayDeque<>();
    private boolean refillPending;
    private long completed, discarded, decodeNanos, buildNanos, maxBuildStepNanos;

    PreviewPreparation(Executor worker, Consumer<Runnable> post, PreviewPlanner planner, PreviewBackend backend,
        BiConsumer<PreviewSession, String> failed, Runnable changed) {
        this.worker = worker;
        this.post = post;
        this.planner = planner;
        this.backend = backend;
        this.failed = failed;
        this.changed = changed;
    }

    boolean hasRoom() {
        return tickets.size() < CAPACITY;
    }

    boolean hasFrameWork() {
        return refillPending || !ready.isEmpty() || !batch.isEmpty();
    }

    boolean request(PreviewSession session, PreviewPart.Key key) {
        if (!hasRoom()) return false;
        for (Ticket ticket : tickets)
            if (!ticket.cancelled && ticket.session == session && ticket.key.equals(key)) return false;
        Ticket ticket = new Ticket(session, key);
        tickets.add(ticket);
        batch.add(ticket);
        return true;
    }

    /** 取消置位后，后台票据仍占槽位，收到回执再归还，保持在途上限。 */
    void discardObsolete() {
        for (Ticket ticket : tickets) if (!ticket.current()) ticket.cancelled = true;
        if (!batch.isEmpty()) batch.removeIf(this::retireCancelled);
        if (!ready.isEmpty()) ready.removeIf(this::retireCancelled);
    }

    private boolean retireCancelled(Ticket ticket) {
        if (!ticket.cancelled) return false;
        retire(ticket);
        return true;
    }

    void dispatch() {
        refillPending = false;
        if (batch.isEmpty()) return;
        ArrayDeque<Ticket> submitted = new ArrayDeque<>(batch);
        try {
            worker.execute(() -> decodeBatch(submitted));
            batch.clear();
        } catch (RejectedExecutionException busy) {
            // 尚未交接，票据继续由客户端持有，下次激活重试。
        }
    }

    /** 读片让出后排到同一后台队尾，给放置和新批次机会，不等待下一次客户端推进。 */
    private void decodeBatch(ArrayDeque<Ticket> pending) {
        long deadline = System.nanoTime() + 5_000_000L;
        try {
            do {
                Ticket ticket = pending.getFirst();
                boolean done = decode(ticket, deadline);
                pending.removeFirst();
                if (!done) pending.addLast(ticket);
            } while (!pending.isEmpty() && System.nanoTime() < deadline);
        } catch (RuntimeException | Error failure) {
            for (Ticket abandoned : pending) post.accept(() -> retire(abandoned));
            throw failure;
        }
        if (pending.isEmpty()) return;
        try {
            worker.execute(() -> decodeBatch(pending));
        } catch (RejectedExecutionException busy) {
            // 只有无法续排时才归还未完成的票据，客户端负责淘汰失效项。
            post.accept(() -> {
                for (Ticket ticket : pending) {
                    if (ticket.current()) batch.add(ticket);
                    else retire(ticket);
                }
            });
        }
    }

    private boolean decode(Ticket ticket, long deadline) {
        if (ticket.cancelled || !ticket.lease.valid()) {
            post.accept(() -> retire(ticket));
            return true;
        }
        long start = System.nanoTime();
        try {
            if (ticket.read == null) {
                ticket.read = planner.begin(ticket.lease, ticket.key, ticket.edge, () -> !ticket.cancelled);
            }
            if (!ticket.read.advance(deadline)) {
                ticket.decodeNanos += System.nanoTime() - start;
                return false;
            }
            PreviewOrientation part = new PreviewOrientation(ticket.read.result(), ticket.transform);
            long elapsed = ticket.decodeNanos + System.nanoTime() - start;
            post.accept(() -> {
                decodeNanos += elapsed;
                if (!ticket.current()) {
                    retire(ticket);
                    return;
                }
                ticket.builder = backend.begin(part, ticket.session);
                ready.addLast(ticket);
            });
        } catch (java.util.concurrent.CancellationException cancelled) {
            post.accept(() -> retire(ticket));
        } catch (Exception error) {
            // 换封面也会改变文件版本。失效租约由调度器重新核验，旧片与取消走同一条归还路径。
            if (error instanceof java.io.IOException && !ticket.lease.valid()) {
                post.accept(() -> retire(ticket));
                return true;
            }
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                .error("预览局部读取失败 session=" + ticket.session.id + " part=" + ticket.key, error);
            post.accept(() -> {
                boolean current = ticket.current();
                retire(ticket);
                if (current) failed.accept(ticket.session, "局部读取失败：" + error.getMessage());
            });
        }
        return true;
    }

    /** 在同一客户端预算内连续消费就绪局部。 */
    void advance(long deadline, boolean guaranteeStep, Runnable refill) {
        discardObsolete();
        do {
            // 仅客户端刻保底一步；帧末回执耗尽余量时，连首步上传也留给下次机会。
            if (System.nanoTime() < deadline) refill.run();
            if (ready.isEmpty() || !guaranteeStep && System.nanoTime() >= deadline) return;
            Ticket ticket = ready.removeFirst();
            if (!ticket.current()) {
                retire(ticket);
                continue;
            }
            long start = System.nanoTime();
            try {
                PreviewSession session = ticket.session;
                boolean wasLimited = session.workset.limited();
                ticket.builder = ticket.builder.forCurrentDetail();
                if (!ticket.builder.advance(deadline)) {
                    if (session.workset.limited() != wasLimited) changed.run();
                    if (!ticket.current()) {
                        retire(ticket);
                        continue;
                    }
                    // 在途几何仍占用原槽，下一次机会先给其他已就绪局部。
                    ready.addLast(ticket);
                    continue;
                }
                PreviewBackend.Mesh mesh = ticket.builder.finish();
                changed.run();
                if (!session.workset.accept(session, ticket.key, mesh)) {
                    retire(ticket);
                    continue;
                }
                session.status = "已准备 " + session.meshes.size() + " 个可见局部";
                completed++;
                // 外观能力说明留在所选实例的工作台与日志；后台准备多个实例不能向游玩视野逐条投放长报告。
                for (java.util.Map.Entry<String, PreviewBackend.Problem> entry : mesh.reasons.entrySet()) {
                    if (!session.reportReason(entry.getKey())) continue;
                    PreviewBackend.Problem problem = entry.getValue();
                    org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                        .info(
                            "[preview-appearance] session=" + session.id
                                + " instance="
                                + session.instance
                                + " basis="
                                + java.util.Arrays.toString(session.transform.basis())
                                + " stage="
                                + problem.stage
                                + " identity="
                                + problem.identity
                                + " "
                                + problem.details
                                + " reason="
                                + problem.reason);
                }
            } catch (RuntimeException error) {
                org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                    .error("预览外观准备失败 session=" + ticket.session.id + " part=" + ticket.key, error);
                failed.accept(ticket.session, "外观准备失败：" + error.getMessage());
            } finally {
                long elapsed = System.nanoTime() - start;
                buildNanos += elapsed;
                maxBuildStepNanos = Math.max(maxBuildStepNanos, elapsed);
            }
            tickets.remove(ticket);
            refillPending = true;
        } while (System.nanoTime() < deadline);
    }

    private void retire(Ticket ticket) {
        if (ticket.read != null) {
            ticket.read.close();
            ticket.read = null;
        }
        if (tickets.remove(ticket)) {
            refillPending = true;
            discarded++;
        }
    }

    String inspect() {
        return "流水槽=" + tickets.size()
            + "/"
            + CAPACITY
            + "，已完成局部="
            + completed
            + "，丢弃="
            + discarded
            + "，解码累计ns="
            + decodeNanos
            + "，外观累计ns="
            + buildNanos
            + "，最长外观推进ns="
            + maxBuildStepNanos;
    }

    private static final class Ticket {

        final PreviewSession session;
        final PreviewPart.Key key;
        final int edge;
        final long generation;
        final club.heiqi.qz_architect.core.space.SpatialTransform transform;
        final SharedContentAccess.Lease lease;
        volatile boolean cancelled;
        PreviewBackend.Builder builder;
        PreviewPlanner.Read read;
        long decodeNanos;

        Ticket(PreviewSession session, PreviewPart.Key key) {
            session.syncOrientation();
            this.session = session;
            this.key = key;
            this.edge = session.workset.edge();
            this.generation = session.generation;
            this.lease = session.lease;
            this.transform = session.transform;
        }

        boolean current() {
            session.syncOrientation();
            return !cancelled && !session.closed
                && session.active
                && !session.failed
                && generation == session.generation
                && lease == session.lease
                && lease.valid()
                && session.workset.needs(session, key);
        }
    }
}
