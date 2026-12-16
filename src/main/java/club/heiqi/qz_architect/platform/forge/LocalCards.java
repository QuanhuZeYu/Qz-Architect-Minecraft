package club.heiqi.qz_architect.platform.forge;

import static club.heiqi.qz_architect.platform.forge.ServerRuntime.LOG;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintJob;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.core.library.BlueprintMarks;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.core.tool.ToolSession.LibraryPage;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;
import club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/** 会话持有本地目录的发布权。宿主完成首次索引扫描后开放业务，后台分片只处理文件。 */
public final class LocalCards implements AutoCloseable {

    public enum Destination { LIBRARY, PLACEMENT }

    private static final int MAX_MUTATIONS = 16;
    private final BlueprintIndex index;
    private final Consumer<Runnable> post;
    private final Supplier<ToolSession> session;
    private final Consumer<UUID> invalidate;
    private final SessionWorker worker;
    private final BlueprintCatalog catalog;
    private final BlueprintManagement management;
    private final ArrayDeque<Runnable> mutations = new ArrayDeque<>();
    private final Set<CardRewrite> pendingCovers = ConcurrentHashMap.newKeySet();
    private boolean changing;
    private boolean stopped;
    private volatile boolean closed;

    public LocalCards(BlueprintIndex index, Consumer<Runnable> post, Supplier<ToolSession> session) {
        this(index, post, session, id -> {}, () -> {});
    }

    LocalCards(BlueprintIndex index, Consumer<Runnable> post, Supplier<ToolSession> session, Consumer<UUID> invalidate,
        Runnable drained) {
        this.index = index;
        this.post = post;
        this.session = session;
        this.invalidate = invalidate;
        worker = new SessionWorker("qz-architect-library", "蓝图库", 8, drained);
        management = new BlueprintManagement(index);
        catalog = new BlueprintCatalog(index, worker, post, () -> !closed);
    }

    /** 远端会话的个人蓝图库在客户端读盘，不与网络或 UI 线程争用。 */
    public void open(Consumer<Outcome<Void>> reply) {
        BlueprintIndex.Scan scan = index.scan();
        worker.executeSlices(() -> {
            if (closed) return true;
            try {
                java.nio.file.Files.createDirectories(index.directory());
                if (!scan.advance(System.nanoTime() + ForgeJobDriver.budgetNanos(), () -> !closed)) return false;
                post.accept(() -> reply.accept(Outcome.ok(null)));
            } catch (IOException | RuntimeException error) {
                LOG.error("客户端蓝图库扫描失败", error);
                post.accept(() -> reply.accept(Outcome.failed("无法读取本地蓝图库")));
            }
            return true;
        }, () -> {
            try {
                scan.close();
            } catch (IOException error) {
                LOG.error("蓝图库扫描释放失败", error);
            }
        });
    }

    private void requireReady() {
        ToolSession current = session.get();
        if (closed || current == null || !current.ready()) throw new IllegalArgumentException("蓝图库正在准备或会话已关闭");
    }

    public ToolSession.Query library(String query, boolean favoritesOnly, UUID cursor,
        Consumer<Outcome<LibraryPage>> reply) {
        return library(query, favoritesOnly, null, cursor, reply);
    }

    public ToolSession.Query library(String query, boolean favoritesOnly, BlueprintKind kind, UUID cursor,
        Consumer<Outcome<LibraryPage>> reply) {
        requireReady();
        return catalog.query(query, favoritesOnly, kind, cursor, reply);
    }

    public void markBlueprint(BlueprintIdentity content, BlueprintMarks expected, BlueprintMarks marks,
        Consumer<Outcome<BlueprintIdentity>> reply) {
        requireReady();
        if (content == null || expected == null || marks == null) throw new IllegalArgumentException("蓝图标记缺失");
        mutate(new Operation<BlueprintIdentity>(reply, true) {
            @Override
            BlueprintIdentity advance(long deadline) throws IOException {
                management.updateMarks(content, expected, marks);
                return content;
            }
        });
    }

    public void renameBlueprint(BlueprintIdentity content, String name, Consumer<Outcome<BlueprintIdentity>> reply) {
        requireReady();
        if (content == null || name == null || name.trim().isEmpty() || name.length() > 4096)
            throw new IllegalArgumentException("蓝图名称为空或过长");
        String fixed = name.trim();
        mutate(new CardRewrite(content, () -> management.beginRename(content, fixed), reply));
    }

    public void publishModel(BlueprintJob model, BlueprintIndex destination, Consumer<Outcome<BlueprintIdentity>> reply) {
        requireReady();
        mutate(new Operation<BlueprintIdentity>(reply, true) {
            private boolean prepared;

            @Override
            public void run() {
                if (model.revising() != null && referenced(model.revising(), true)) {
                    reject("请先停止引用该蓝图的施工作业再修改蓝图");
                } else {
                    super.run();
                }
            }

            @Override
            void deliver(Outcome<BlueprintIdentity> outcome) {
                if (!closed && model.unknown()) {
                    stopMutations();
                    session.get().failed("蓝图库发布结果未知，当前会话已停止变更");
                }
                super.deliver(outcome);
            }

            @Override
            BlueprintIdentity advance(long deadline) throws IOException {
                if (!prepared) {
                    java.nio.file.Files.createDirectories(destination.directory());
                    prepared = true;
                }
                return model.advance(destination, deadline, () -> !closed && !model.cancelled());
            }

            @Override
            boolean cancelled() {
                return model.cancelled();
            }

            @Override
            BlueprintIdentity published() {
                return model.published();
            }

            @Override
            void release() throws IOException {
                try {
                    model.close();
                } finally {
                    if (model.revising() != null && model.published() != null) {
                        invalidate.accept(model.revising().id);
                    }
                }
            }
        });
    }

    public void publishCover(BlueprintIdentity content, int side, byte[] pixels,
        Consumer<Outcome<BlueprintIdentity>> reply) {
        requireReady();
        if (content == null || pixels == null) throw new IllegalArgumentException("蓝图封面缺失");
        mutate(new CardRewrite(content, () -> management.beginCover(content, side, pixels), reply));
    }

    public void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply) {
        requireReady();
        if (content == null) throw new IllegalArgumentException("未选择蓝图");
        mutate(new Operation<UUID>(reply, true) {
            private final BlueprintIndex.Scan scan = index.scan();
            private Path file;

            @Override
            public void run() {
                if (referenced(content, false)) {
                    reject("当前世界仍有实例引用该蓝图，请先移除实例");
                    return;
                }
                // 到达队首后固定文件，分片核对目录中是否还有同身份副本。
                file = index.file(content.id);
                super.run();
            }

            @Override
            UUID advance(long deadline) throws IOException {
                if (!scan.advance(deadline, () -> !closed)) return null;
                management.delete(content, file);
                invalidate.accept(content.id);
                return content.id;
            }

            @Override
            void release() throws IOException {
                scan.close();
            }
        });
    }

    private boolean referenced(BlueprintIdentity content, boolean busyOnly) {
        ToolSession current = session.get();
        for (InstanceFacts facts : current.instances()) {
            if (facts.content.id.equals(content.id) && (!busyOnly || current.constructionBusy(facts.id))) return true;
        }
        return false;
    }

    void inspect(Path file, String[] args, Consumer<Outcome<String>> reply) {
        requireReady();
        CardInspectCommand.Inspection read = CardInspectCommand.beginInspect(file, args, () -> !closed);
        new Operation<String>(reply, false) {
            @Override
            String advance(long deadline) throws IOException {
                return read.advance(deadline);
            }

            @Override
            void release() throws IOException {
                read.close();
            }
        }.run();
    }

    // 实例保存、放置和卡片变更共用队列；回执到达宿主后才交出队首。
    void mutate(Runnable action) {
        if (closed || stopped) throw new IllegalArgumentException("当前会话已停止变更");
        if (mutations.size() + (changing ? 1 : 0) >= MAX_MUTATIONS)
            throw new IllegalArgumentException("变更队列已满，请稍后重试");
        mutations.add(action);
        if (!changing) nextMutation();
    }

    boolean changing() {
        return changing;
    }

    void nextMutation() {
        if (closed || stopped) return;
        Runnable next = mutations.poll();
        changing = next != null;
        if (next != null) next.run();
    }

    void stopMutations() {
        stopped = true;
        mutations.clear();
        pendingCovers.forEach(CardRewrite::discardPending);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        management.close();
        mutations.clear();
        worker.finish(() -> {
            pendingCovers.forEach(CardRewrite::discard);
            pendingCovers.clear();
        });
    }

    private abstract class Operation<T> implements Runnable {

        final Consumer<Outcome<T>> reply;
        private final boolean mutation;
        private Outcome<T> result;

        Operation(Consumer<Outcome<T>> reply, boolean mutation) {
            this.reply = reply;
            this.mutation = mutation;
        }

        abstract T advance(long deadline) throws IOException;

        void release() throws IOException {}

        T published() {
            return null;
        }

        boolean waiting() {
            return false;
        }

        void defer() {}

        void discardPending() {}

        @Override
        public void run() {
            try {
                worker.executeSlices(this::step, this::finish);
            } catch (RejectedExecutionException busy) {
                reject(worker.busyMessage());
            }
        }

        void reject(String message) {
            discardPending();
            deliver(Outcome.failed(message));
        }

        boolean cancelled() {
            return false;
        }

        private boolean step() {
            if (closed) return true;
            if (cancelled()) {
                result = Outcome.failed("已取消生成蓝图");
                return true;
            }
            try {
                T value = advance(System.nanoTime() + ForgeJobDriver.budgetNanos());
                if (value == null) return waiting();
                result = Outcome.ok(value);
            } catch (IOException | RuntimeException error) {
                fail("蓝图库操作失败", error);
            }
            return true;
        }

        private void fail(String reason, Exception error) {
            LOG.error(reason, error);
            T value = published();
            result = value == null ? Outcome.failed(reason + "：" + error.getMessage()) : Outcome.ok(value);
        }

        private void finish() {
            if (!closed && result == null && waiting()) {
                defer();
                return;
            }
            try {
                release();
            } catch (IOException | RuntimeException error) {
                fail("蓝图库用途释放失败", error);
            }
            if (result != null) post.accept(() -> deliver(result));
        }

        void deliver(Outcome<T> outcome) {
            if (closed) return;
            try {
                reply.accept(outcome);
            } finally {
                if (mutation) nextMutation();
            }
        }
    }

    private interface Rewrite {

        PngCardRewriter.RewriteSession begin() throws IOException;
    }

    private final class CardRewrite extends Operation<BlueprintIdentity> {

        private final BlueprintIdentity content;
        private final Rewrite operation;
        private PngCardRewriter.RewriteSession rewrite;

        CardRewrite(BlueprintIdentity content, Rewrite operation, Consumer<Outcome<BlueprintIdentity>> reply) {
            super(reply, true);
            this.content = content;
            this.operation = operation;
        }

        @Override
        public void run() {
            if (referenced(content, true)) reject("请先停止引用该蓝图的施工作业再修改蓝图");
            else super.run();
        }

        @Override
        BlueprintIdentity advance(long deadline) throws IOException {
            if (rewrite == null) rewrite = operation.begin();
            else if (waiting()) pendingCovers.remove(this);
            if (rewrite.advance(deadline)) return rewrite.publishedIdentity();
            if (waiting() && pendingCovers.size() >= MAX_MUTATIONS) throw new IOException("蓝图封面等待队列已满");
            return null;
        }

        @Override
        boolean waiting() {
            return rewrite != null && rewrite.waitingForReaders() != null;
        }

        // 临时卡已封口，等待期间不占工作者和队首。唤醒时重新检查引用与原文件版本。
        @Override
        void defer() {
            if (ArchitectDiagnostics.debugEnabled()) LOG.info("蓝图封面等待读取结束：{}", content);
            pendingCovers.add(this);
            post.accept(LocalCards.this::nextMutation);
            rewrite.waitingForReaders().thenRun(() -> post.accept(() -> {
                if (closed || !pendingCovers.contains(this)) return;
                try {
                    requireReady();
                    mutate(this);
                } catch (IllegalArgumentException error) {
                    discardPending();
                    reply.accept(Outcome.failed(error.getMessage()));
                }
            }));
        }

        @Override
        void discardPending() {
            if (pendingCovers.remove(this)) ForkJoinPool.commonPool().execute(this::discard);
        }

        void discard() {
            try {
                release();
            } catch (IOException | RuntimeException error) {
                LOG.error("未发布的蓝图封面清理失败：" + content, error);
            }
        }

        @Override
        BlueprintIdentity published() {
            return rewrite == null ? null : rewrite.publishedIdentity();
        }

        @Override
        void deliver(Outcome<BlueprintIdentity> outcome) {
            if (!closed && rewrite != null && rewrite.unknown()) {
                stopMutations();
                session.get().failed("蓝图库发布结果未知，当前会话已停止变更");
            }
            super.deliver(outcome);
        }

        @Override
        void release() throws IOException {
            pendingCovers.remove(this);
            try {
                if (rewrite != null) rewrite.close();
            } finally {
                if (published() != null) invalidate.accept(content.id);
            }
        }
    }
}
