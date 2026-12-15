package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelFiles;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.image.ImageSource;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 只保留最新一轮请求。蓝图文件和像素归后台，页面只接收成图和统计。 */
final class GraphPreview implements AutoCloseable {

    private static final ImageSource BLANK = ImageSource.bitmap(new ImageContent(1, 1, new byte[4]));

    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1), action -> {
            Thread thread = new Thread(action, "Qz-GraphPreview");
            thread.setDaemon(true);
            return thread;
        });
    // 宿主的直接状态域在调用线程执行，后台回执必须先经 ClientRuntime.post。
    private final Executor main;
    private final ToolSession session;
    private final ModelSamples samples;
    private final Supplier<List<Path>> dependencies;
    private final Consumer<String> issue;
    private final Signal<ImageSource> image;
    private final Signal<ReadableSignal<String>> caption;
    private volatile long revision;

    private GraphPreview(ScenePageContext page, ToolSession session, Supplier<List<Path>> dependencies, Consumer<String> issue,
        Executor main, ModelSamples samples) {
        this.main = main;
        this.samples = samples;
        this.session = session;
        this.dependencies = dependencies;
        this.issue = issue;
        image = page.domain().signal(BLANK);
        caption = page.domain().signal(() -> ToolText.trackedText("graph_preview_idle"));
        page.own(this);
    }

    static SceneNode create(ScenePageContext page, ReadableSignal<Geometry> geometry,
        ToolSession session, Supplier<List<Path>> dependencies, ModelSamples samples, Consumer<String> issue, Executor main) {
        GraphPreview preview = new GraphPreview(page, session, dependencies, issue, main, samples);
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        page.domain().effect(page.scope(), () -> preview.request(geometry.get(), appearance.colors.get(), samples.palette()));
        ReadableSignal<String> label = page.domain().computed(page.scope(), () -> preview.caption.get().get());
        SceneNode column = PanelStyle.full(PanelStyle.column()).padding(8).own(appearance.scope);
        column.add(SceneImage.create(page, MinecraftImageServices.shared().images(), preview.image,
            () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)).alt(label.get()))
            .size(Size.fill(1), Size.fill(1)));
        column.add(appearance.ellipsis(label, .9f, true).size(Size.fill(1), Size.natural()));
        return column;
    }

    private void request(Geometry geometry, SceneAppearance.Palette colors, Interpretation[] palette) {
        long ticket = ++revision;
        worker.getQueue().clear();
        image.set(BLANK);
        if (geometry == null) {
            caption.set(() -> ToolText.trackedText("graph_preview_idle"));
            main.execute(() -> {
                if (revision == ticket) {
                    issue.accept("");
                }
            });
            return;
        }
        caption.set(() -> ToolText.trackedText("graph_preview_loading"));
        List<Path> archives = dependencies.get();
        worker.execute(() -> render(geometry, colors, archives, palette, () -> revision == ticket));
    }

    private void render(Geometry geometry, SceneAppearance.Palette colors, List<Path> archives, Interpretation[] palette,
        BooleanSupplier active) {
        GraphPreviewRaster result;
        try (ModelFiles files = new ModelFiles(session::cardFile, archives, active);
            ModelSources sources = new ModelSources(files, active, GraphDraft::transparent)) {
            sources.palette(palette);
            result = GraphPreviewRaster.draw(geometry, colors, sources, active);
        } catch (IOException | RuntimeException failure) {
            main.execute(() -> {
                if (active.getAsBoolean()) {
                    caption.set(() -> ToolText.trackedText("graph_preview_failed"));
                    String message = failure.getMessage();
                    issue.accept(message == null || message.isEmpty() ? ToolText.text("graph_preview_failed") : message);
                }
            });
            return;
        }
        if (result == null || !active.getAsBoolean()) return;
        main.execute(() -> {
            if (!active.getAsBoolean()) return;
            result.resolve(samples);
            worker.execute(() -> {
                if (!active.getAsBoolean()) return;
                ImageSource picture = result.image();
                main.execute(() -> {
                    if (!active.getAsBoolean()) return;
                    image.set(picture);
                    caption.set(result::description);
                    issue.accept("");
                });
            });
        });
    }

    @Override
    public void close() {
        revision++;
        worker.shutdownNow();
    }
}
