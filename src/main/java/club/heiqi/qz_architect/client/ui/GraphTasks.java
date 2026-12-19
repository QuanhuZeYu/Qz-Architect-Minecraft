package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelArchive;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.model.ModelCompiler;
import club.heiqi.qz_architect.core.model.ModelCompiler.Evaluation;
import club.heiqi.qz_architect.core.model.ModelFiles;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelSurface;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 编辑请求合并为最新一张图，文件操作和求值串行；回执只在原页面有效时生效。 */
final class GraphTasks implements AutoCloseable {
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(3), action -> {
            Thread thread = new Thread(action, "Qz-ModelGraph");
            thread.setDaemon(true);
            return thread;
        });
    private final ModelCompiler compiler = new ModelCompiler();
    private final GraphPort port;
    private final Path directory;
    private final GraphDraft draft;
    private final ModelSamples samples;
    private final Signal<Boolean> busy;
    private final Signal<String> feedback;
    final Signal<Evaluation> result;
    final Signal<GraphPreview.Input> preview;
    final ReadableSignal<Geometry> geometry;
    final Signal<Boolean> compiling;
    final Signal<Integer> failedNode;
    final Signal<String> problem, previewError;
    private volatile long revision;
    private volatile boolean closed;
    private Runnable pending;

    GraphTasks(ScenePageContext page, GraphPort port, GraphDraft draft, ModelParameters site,
        ModelSamples samples, Signal<Boolean> busy, Signal<String> feedback) {
        this.port = port;
        this.directory = port.models();
        this.draft = draft;
        this.samples = samples;
        this.busy = busy;
        this.feedback = feedback;
        result = page.domain().signal(null);
        preview = page.domain().signal(null);
        geometry = page.domain().computed(page.scope(), () -> result.get() == null ? null : result.get().geometry);
        compiling = page.domain().signal(true);
        failedNode = page.domain().signal(null);
        problem = page.domain().signal("");
        previewError = page.domain().signal("");
        page.own(this);
        page.domain().effect(page.scope(), () -> refresh(draft.evaluationGraph(), GraphDraft.relative(site)));
    }

    private void refresh(ModelGraph graph, List<long[]> path) {
        long ticket = ++revision;
        samples.bind(graph);
        int dx = draft.dx();
        int dz = draft.dz();
        ModelSurface surface = draft.surface.get();
        if (pending != null) worker.remove(pending);
        problem.set("");
        failedNode.set(null);
        draft.evaluatedArc.set(null);
        compiling.set(true);
        pending = () -> {
            try {
                Evaluation evaluation = compiler.evaluate(graph, path, dx, dz, surface);
                port.post(() -> {
                    if (ticket != revision || !active()) return;
                    updatePreview(graph, evaluation.geometry);
                    result.set(evaluation);
                    draft.evaluatedArc.set(evaluation.arc);
                    compiling.set(false);
                });
            } catch (RuntimeException error) {
                port.post(() -> {
                    if (ticket != revision || !active()) return;
                    preview.set(null);
                    result.set(null);
                    compiling.set(false);
                    if (error instanceof ModelCompiler.Problem) failedNode.set(((ModelCompiler.Problem) error).node);
                    problem.set(message(error));
                });
            }
        };
        worker.execute(pending);
    }

    private void updatePreview(ModelGraph graph, Geometry geometry) {
        // 槽号只属于本次求值。复用几何时仍可能换了建材，二者都未变才沿用预览。
        Interpretation[] palette = samples.palette(graph);
        GraphPreview.Input previous = preview.get();
        if (previous != null && previous.geometry == geometry && Arrays.equals(previous.palette, palette)) return;
        preview.set(new GraphPreview.Input(geometry, palette));
    }

    void save(boolean bundle, Consumer<Path> saved) {
        String name = draft.name.text().get().trim();
        ModelGraph graph = draft.graph.get();
        List<Path> files = draft.dependencies();
        background(() -> {
            try (ModelFiles inputs = new ModelFiles(port::cardFile, files, this::active)) {
                return inputs.save(directory, name, graph, bundle);
            }
        }, file -> {
            port.checkpoint(graph, name);
            saved.accept(file);
        });
    }

    void list(Consumer<List<Path>> result) {
        background(() -> ModelFiles.list(directory), result);
    }

    void open(Path file, Consumer<ModelGraph> result) {
        background(() -> ModelArchive.load(file), graph -> {
            if (!draft.archives.contains(file)) draft.archives.add(file);
            result.accept(graph);
        });
    }

    void card(Path file, Consumer<ModelCard> result) {
        background(() -> new ModelCard(PngCardReader.summary(file)), result);
    }

    private interface Source<T> {
        T read() throws IOException;
    }

    private boolean active() {
        return !closed && port.ready() && !Thread.currentThread().isInterrupted();
    }

    private <T> void background(Source<T> operation, Consumer<T> done) {
        if (closed || busy.get()) return;
        busy.set(true);
        feedback.set("");
        worker.execute(() -> {
            try {
                T value = operation.read();
                port.post(() -> {
                    if (!active()) return;
                    busy.set(false);
                    try {
                        done.accept(value);
                    } catch (IllegalArgumentException error) {
                        feedback.set(message(error));
                    }
                });
            } catch (IOException | RuntimeException error) {
                port.post(() -> {
                    if (!active()) return;
                    busy.set(false);
                    feedback.set(message(error));
                });
            }
        });
    }

    private static String message(Exception error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    @Override
    public void close() {
        closed = true;
        revision++;
        worker.shutdownNow();
    }
}
