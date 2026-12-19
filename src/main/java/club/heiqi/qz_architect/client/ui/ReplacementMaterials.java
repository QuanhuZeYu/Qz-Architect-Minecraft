package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;

import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.model.ModelFiles;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.core.model.ModelSources.Appearance;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 按源图状态计数。后台只读卡片，宿主线程分批还原样本，最终仅保留可独立放置的种类。 */
final class ReplacementMaterials implements AutoCloseable {

    private static final int BATCH_SIZE = 64;
    private static final long BATCH_BYTES = 1024 * 1024;
    private final ArrayBlockingQueue<Map<Appearance, Count>> pending = new ArrayBlockingQueue<>(2);
    private final ForgeBlockContent host = ForgeBlockContent.snapshot();
    private final Map<Sample, Long> totals = new LinkedHashMap<>();
    private final Set<Sample> grouped = new HashSet<>();
    private final MinecraftSamples samples;
    private final Thread worker;
    private volatile boolean closed;
    private volatile boolean finished;
    private String failure;

    private static final class Count {
        long cells;
        boolean grouped;
    }

    ReplacementMaterials(ToolSession session, ModelCard card, List<Path> archives, MinecraftSamples samples) {
        this.samples = samples;
        worker = new Thread(() -> scan(session, card, archives), "Qz-ReplacementMaterials");
        worker.setDaemon(true);
        worker.start();
    }

    private void scan(ToolSession session, ModelCard card, List<Path> archives) {
        try (ModelFiles files = new ModelFiles(session::cardFile, archives, () -> !closed);
            ModelSources source = new ModelSources(files, () -> !closed, GraphDraft::transparent)) {
            Batch batch = new Batch();
            source.visitMaterials(card, batch::accept);
            batch.flush();
        } catch (IOException | RuntimeException error) {
            failure = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        } finally {
            finished = true;
        }
    }

    private final class Batch {
        private Map<Appearance, Count> entries = new LinkedHashMap<>();
        private long bytes;

        void accept(Appearance material, boolean independent) throws IOException {
            Count count = entries.get(material);
            if (count == null) {
                count = new Count();
                entries.put(material, count);
                bytes += material.state.memoryBytes();
            }
            count.cells++;
            if (!independent) count.grouped = true;
            if (entries.size() >= BATCH_SIZE || bytes >= BATCH_BYTES) flush();
        }

        void flush() throws IOException {
            if (entries.isEmpty()) return;
            try {
                pending.put(entries);
                entries = new LinkedHashMap<>();
                bytes = 0;
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }

    boolean poll() {
        Map<Appearance, Count> batch = pending.poll();
        if (batch != null) {
            batch.forEach((value, count) -> {
                Sample item;
                try {
                    item = samples.resolve(host, value.identity, value.state);
                } catch (RuntimeException unavailable) {
                    // 第三方状态不一定能还原成独立物品，继续读其余建材。
                    return;
                }
                if (item == null) return;
                if (count.grouped) grouped.add(item);
                totals.merge(item, count.cells, Long::sum);
            });
        }
        // 生产者先交出最后一批，再发布 finished。读取顺序不能颠倒。
        return finished && pending.isEmpty();
    }

    String problem() {
        return failure;
    }

    List<Sample> sources() {
        if (failure != null) return Collections.emptyList();
        List<Sample> rows = new ArrayList<>(totals.keySet());
        rows.removeAll(grouped);
        rows.sort(Comparator.comparingLong(this::count).reversed());
        return rows;
    }

    long count(Sample sample) {
        return totals.getOrDefault(sample, 0L);
    }

    @Override
    public void close() {
        closed = true;
        worker.interrupt();
        pending.clear();
    }
}
