package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.core.tool.ToolSession.LibraryPage;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;
import club.heiqi.qz_architect.core.tool.ToolSession.Query;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 目录检索只占一个工作者名额；换词和关页标记取消，打开与释放目录始终在同一工作者。 */
final class BlueprintCatalog {

    private static final int PAGE_SIZE = 32;
    private final BlueprintIndex cards;
    private final SessionWorker worker;
    private final Consumer<Runnable> post;
    private final BooleanSupplier active;

    BlueprintCatalog(BlueprintIndex cards, SessionWorker worker, Consumer<Runnable> post, BooleanSupplier active) {
        this.cards = cards;
        this.worker = worker;
        this.post = post;
        this.active = active;
    }

    Query query(String text, boolean favoritesOnly, UUID cursor, Consumer<Outcome<LibraryPage>> reply) {
        return query(text, favoritesOnly, null, cursor, reply);
    }

    Query query(String text, boolean favoritesOnly, BlueprintKind kind, UUID cursor,
        Consumer<Outcome<LibraryPage>> reply) {
        String search = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        ReadSession read = new ReadSession(search, favoritesOnly, kind, cursor);
        try {
            worker.executeSlices(read::advance, () -> read.finish(reply));
            return read;
        } catch (RejectedExecutionException busy) {
            reply.accept(Outcome.failed(worker.busyMessage()));
            return Query.NONE;
        }
    }

    private final class ReadSession implements Query {

        private final String search;
        private final boolean favoritesOnly;
        private final BlueprintKind kind;
        private final UUID cursor;
        private final BlueprintIndex.Scan scan = cards.scan();
        private final List<BlueprintSummary> available = new ArrayList<>(PAGE_SIZE);
        private final List<UUID> unreadable = new ArrayList<>();
        private Iterator<BlueprintIndex.Entry> iterator;
        private UUID last;
        private Outcome<LibraryPage> result;
        private volatile boolean cancelled;
        private long visited;

        ReadSession(String search, boolean favoritesOnly, BlueprintKind kind, UUID cursor) {
            this.search = search;
            this.favoritesOnly = favoritesOnly;
            this.kind = kind;
            this.cursor = cursor;
        }

        @Override
        public void close() {
            cancelled = true;
        }

        private boolean usable() {
            return !cancelled && active.getAsBoolean() && !Thread.currentThread().isInterrupted();
        }

        boolean advance() {
            if (!usable()) return true;
            long deadline = System.nanoTime() + ForgeJobDriver.budgetNanos();
            try {
                if (iterator == null) {
                    if (!scan.advance(deadline, this::usable)) return false;
                    iterator = cards.entries().iterator();
                }
                // 索引按卡内 UUID 有序，不因改名改变页序。只为命中本页的条目打开正文目录。
                while (System.nanoTime() < deadline) {
                    if (!usable()) return true;
                    if (!iterator.hasNext()) {
                        result = Outcome.ok(new LibraryPage(available, unreadable, null));
                        return true;
                    }
                    BlueprintIndex.Entry entry = iterator.next();
                    visited++;
                    if (cursor != null && entry.id.compareTo(cursor) <= 0) continue;
                    if (!matches(entry)) continue;
                    if (available.size() + unreadable.size() == PAGE_SIZE) {
                        result = Outcome.ok(new LibraryPage(available, unreadable, last));
                        return true;
                    }
                    include(entry);
                    last = entry.id;
                }
                return false;
            } catch (IOException | RuntimeException error) {
                if (usable()) {
                    ServerRuntime.LOG.error("蓝图库目录查询失败：" + cards.directory(), error);
                    result = Outcome.failed("蓝图库查询失败：" + error.getMessage());
                }
                return true;
            }
        }

        private boolean matches(BlueprintIndex.Entry entry) {
            // 在截取当前页前过滤。标签跟随卡内身份，不依赖路径，也不为未命中条目打开正文。
            if (!cards.listed(entry)) return false;
            if (kind != null && kind != entry.kind) return false;
            if (favoritesOnly && !entry.marks.favorite) return false;
            if (search.isEmpty()) return true;
            for (String tag : entry.marks.tags) {
                if (tag.toLowerCase(Locale.ROOT).contains(search)) return true;
            }
            return entry.name.toLowerCase(Locale.ROOT).contains(search)
                || entry.file.getFileName().toString().toLowerCase(Locale.ROOT).contains(search)
                || entry.id.toString().contains(search);
        }

        private void include(BlueprintIndex.Entry entry) {
            if (entry.identity == null) {
                unreadable.add(entry.id);
                return;
            }
            try (PngCardReader card = PngCardReader.openStreaming(entry.file, this::usable)) {
                if (!entry.identity.equals(card.identity())) throw new IOException("蓝图身份已变化");
                if (entry.kind != BlueprintKind.fromWorld(card.world())) throw new IOException("蓝图来源已变化");
                try (ContentReader body = new BodyReader(card, 0, this::usable)) {
                    available.add(new BlueprintSummary(card.identity(), card.owner(), card.name(), card.world(),
                        card.length(), body.sizeX(), body.sizeY(), body.sizeZ(), entry.marks));
                }
            } catch (IOException error) {
                if (!usable()) return;
                ServerRuntime.LOG.debug("蓝图卡片不可读：" + entry.file, error);
                unreadable.add(entry.id);
            }
        }

        void finish(Consumer<Outcome<LibraryPage>> reply) {
            try {
                scan.close();
            } catch (IOException | RuntimeException error) {
                ServerRuntime.LOG.error("关闭蓝图库目录失败", error);
                result = Outcome.failed("关闭蓝图库目录失败：" + error.getMessage());
            }
            if (ArchitectDiagnostics.debugEnabled()) {
                ServerRuntime.LOG.info("[library-query] visited=" + visited + " cancelled=" + cancelled);
            }
            if (result != null && usable()) post.accept(() -> {
                if (!cancelled) reply.accept(result);
            });
        }
    }
}
