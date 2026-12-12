package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.LibraryPage;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Query;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 目录检索只占一个工作者名额；换词和关页标记取消，打开与释放目录始终在同一工作者。 */
final class BlueprintCatalog {

    private static final int PAGE_SIZE = 32, ENTRIES_PER_STEP = 64, HEADERS_PER_STEP = 4;
    private final Path cards;
    private final BlueprintLibrary library;
    private final SessionWorker worker;
    private final Consumer<Runnable> post;
    private final BooleanSupplier active;

    BlueprintCatalog(Path cards, BlueprintLibrary library, SessionWorker worker, Consumer<Runnable> post,
        BooleanSupplier active) {
        this.cards = cards;
        this.library = library;
        this.worker = worker;
        this.post = post;
        this.active = active;
    }

    Query query(String text, UUID cursor, Consumer<Outcome<LibraryPage>> reply) {
        String search = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        ReadSession read = new ReadSession(search, cursor);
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
        private final UUID cursor;
        // 只有成功验证的卡片才有摘要。失效文件仅以文件名 UUID 占一个分页位置。
        private final TreeMap<UUID, BlueprintSummary> selected = new TreeMap<>();
        private DirectoryStream<Path> stream;
        private Iterator<Path> iterator;
        private Outcome<LibraryPage> result;
        private volatile boolean cancelled;
        private long visited;

        ReadSession(String search, UUID cursor) {
            this.search = search;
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
                if (stream == null) {
                    stream = Files.newDirectoryStream(cards, "*.png");
                    iterator = stream.iterator();
                }
                int headers = 0;
                for (int i = 0; i < ENTRIES_PER_STEP && headers < HEADERS_PER_STEP; i++) {
                    if (!usable()) return true;
                    if (System.nanoTime() >= deadline) return false;
                    if (!iterator.hasNext()) {
                        result = Outcome.ok(page());
                        return true;
                    }
                    Path file = iterator.next();
                    visited++;
                    UUID id = candidate(file);
                    if (id == null) continue;
                    headers++;
                    include(id);
                }
                return false;
            } catch (IOException | RuntimeException error) {
                if (usable()) {
                    ServerRuntime.LOG.error("蓝图库目录查询失败：" + cards, error);
                    result = Outcome.failed("蓝图库查询失败：" + error.getMessage());
                }
                return true;
            }
        }

        private UUID candidate(Path file) {
            String name = file.getFileName().toString();
            UUID id;
            try {
                id = UUID.fromString(name.substring(0, name.length() - 4));
            } catch (IllegalArgumentException invalid) {
                return null;
            }
            if (!name.equals(id + ".png") || cursor != null && id.compareTo(cursor) <= 0) return null;
            if (selected.size() > PAGE_SIZE && id.compareTo(selected.lastKey()) >= 0) return null;
            return id;
        }

        private void include(UUID id) {
            boolean matches = search.isEmpty() || id.toString().contains(search);
            BlueprintSummary summary;
            try (PngCardReader card = PngCardReader.openStreaming(library.file(id), this::usable)) {
                if (!card.identity().id.equals(id)) throw new IOException("文件名与蓝图 UUID 不一致");
                matches = matches || card.name().toLowerCase(Locale.ROOT).contains(search);
                if (!matches) return;
                try (ContentReader body = new BodyReader(card, 0, this::usable)) {
                    summary = new BlueprintSummary(card.identity(), card.owner(), card.name(), card.world(),
                        card.length(), body.sizeX(), body.sizeY(), body.sizeZ());
                }
            } catch (IOException unreadable) {
                if (!usable() || !matches) return;
                ServerRuntime.LOG.debug("蓝图卡片不可读：" + id, unreadable);
                summary = null;
            }
            selected.put(id, summary);
            if (selected.size() > PAGE_SIZE + 1) selected.pollLastEntry();
        }

        private LibraryPage page() {
            boolean more = selected.size() > PAGE_SIZE;
            if (more) selected.pollLastEntry();
            List<BlueprintSummary> available = new ArrayList<>(selected.size());
            List<UUID> unreadable = new ArrayList<>();
            for (Map.Entry<UUID, BlueprintSummary> entry : selected.entrySet()) {
                if (entry.getValue() == null) unreadable.add(entry.getKey());
                else available.add(entry.getValue());
            }
            return new LibraryPage(available, unreadable, more ? selected.lastKey() : null);
        }

        void finish(Consumer<Outcome<LibraryPage>> reply) {
            try {
                if (stream != null) stream.close();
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
