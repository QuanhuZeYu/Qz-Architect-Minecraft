package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import club.heiqi.qz_architect.client.appearance.BlockSwatches;
import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.qz_architect.client.ui.GraphPreviewRaster.Angle;
import club.heiqi.qz_architect.client.ui.GraphPreviewRaster.Frame;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelFiles;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.core.model.ModelSources.Appearance;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.ui.reactive.Owner;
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
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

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
    private final Supplier<List<Path>> dependencies;
    private final Consumer<String> issue;
    private final Signal<ImageSource> image;
    private final Signal<ReadableSignal<String>> caption;
    private volatile long revision;
    private final MaterialViewport viewport;
    private BlockSwatches swatches = new BlockSwatches();
    private Comparison comparison;
    private Angle angle = Angle.HOME;
    private Style style = Style.ORIGINAL;

    static final class Input {
        final Geometry geometry;
        final Interpretation[] palette;

        Input(Geometry geometry, Interpretation[] palette) {
            this.geometry = geometry;
            this.palette = palette;
        }
    }

    static final class Style {
        static final Style ORIGINAL = new Style(Collections.emptyMap(), null, null);
        final Map<Sample, Sample> changes;
        final Sample source, hover;

        Style(Map<Sample, Sample> changes, Sample source, Sample hover) {
            this.changes = changes;
            this.source = source;
            this.hover = hover;
        }
    }

    private GraphPreview(ScenePageContext page, ToolSession session, Supplier<List<Path>> dependencies,
        Consumer<String> issue, Executor main, MaterialViewport viewport) {
        this.main = main;
        this.session = session;
        this.dependencies = dependencies;
        this.issue = issue;
        this.viewport = viewport;
        image = page.domain().signal(BLANK);
        caption = page.domain().signal(() -> ToolText.trackedText("graph_preview_idle"));
    }

    static SceneNode create(ScenePageContext page, ReadableSignal<Input> input,
        ToolSession session, Supplier<List<Path>> dependencies, ModelSamples samples, Consumer<String> issue, Executor main) {
        return create(page, input, session, dependencies, samples, issue, main, null, null);
    }

    static SceneNode create(ScenePageContext page, ReadableSignal<Input> input,
        ToolSession session, Supplier<List<Path>> dependencies, ModelSamples samples, Consumer<String> issue, Executor main,
        MaterialViewport viewport, ReadableSignal<Style> style) {
        GraphPreview preview = new GraphPreview(page, session, dependencies, issue, main, viewport);
        Owner owner = page.scope().child();
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        page.domain().effect(owner, () -> {
            ToolText.track();
            preview.request(input.get(), appearance.colors.get(), samples);
        });
        ReadableSignal<String> label = page.domain().computed(owner, () -> preview.caption.get().get());
        SceneNode column = PanelStyle.full(PanelStyle.column()).padding(6).own(appearance.scope).own(preview).own(owner);
        if (viewport == null) {
            column.add(SceneImage.create(page, MinecraftImageServices.shared().images(), preview.image,
                () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)).alt(label.get()))
                .size(Size.fill(1), Size.fill(1)));
        } else {
            page.domain().effect(owner, () -> {
                preview.style = style.get();
                preview.angle = viewport.angle.get();
                if (preview.comparison != null) preview.comparison.paint();
            });
            column.add(new SceneNode().control(viewport).clip(true).clickFocus(true).focusable(true)
                .bind(NodeBinding.hoverWithin(0, (node, inside) -> viewport.inside(inside)))
                .size(Size.fill(1), Size.fill(1)));
        }
        column.add(appearance.ellipsis(label, .9f, true).size(Size.fill(1), Size.natural()));
        return column;
    }

    private void request(Input input, SceneAppearance.Palette colors, ModelSamples samples) {
        long ticket = ++revision;
        comparison = null;
        swatches = new BlockSwatches();
        worker.getQueue().clear();
        if (input == null) {
            image.set(BLANK);
            caption.set(() -> ToolText.trackedText("graph_preview_idle"));
            main.execute(() -> {
                if (revision == ticket) issue.accept("");
            });
            return;
        }
        caption.set(() -> ToolText.trackedText("graph_preview_loading"));
        List<Path> archives = dependencies.get();
        worker.execute(() -> render(input, colors, archives, samples, () -> revision == ticket));
    }

    private void render(Input input, SceneAppearance.Palette colors, List<Path> archives,
        ModelSamples samples, BooleanSupplier active) {
        GraphPreviewRaster result;
        try (ModelFiles files = new ModelFiles(session::cardFile, archives, active);
            ModelSources sources = new ModelSources(files, active, GraphDraft::transparent)) {
            sources.palette(input.palette);
            result = GraphPreviewRaster.read(input.geometry, sources, active, viewport != null);
        } catch (IOException | RuntimeException failure) {
            main.execute(() -> {
                if (!active.getAsBoolean()) return;
                image.set(BLANK);
                caption.set(() -> ToolText.trackedText("graph_preview_failed"));
                String message = failure.getMessage();
                issue.accept(message == null || message.isEmpty() ? ToolText.text("graph_preview_failed") : message);
            });
            return;
        }
        if (result == null || !active.getAsBoolean()) return;
        main.execute(() -> {
            if (active.getAsBoolean()) new Comparison(result, colors, samples).prepare(active);
        });
    }

    private final class Comparison {
        private final GraphPreviewRaster base;
        private final ModelSamples samples;
        private final ForgeBlockContent host = ForgeBlockContent.snapshot();
        private final Iterator<Map.Entry<Appearance, Integer>> remaining;
        private final int[] original;
        private Frame frame;

        Comparison(GraphPreviewRaster base, SceneAppearance.Palette colors, ModelSamples samples) {
            this.base = base;
            this.samples = samples;
            remaining = base.materials().entrySet().iterator();
            original = base.palette(colors);
        }

        void prepare(BooleanSupplier active) {
            if (!active.getAsBoolean()) return;
            if (remaining.hasNext()) {
                Map.Entry<Appearance, Integer> entry = remaining.next();
                original[entry.getValue()] = ModelSamples.sourceColor(host, entry.getKey(), swatches);
                main.execute(() -> prepare(active));
                return;
            }
            comparison = this;
            paint();
        }

        void paint() {
            long ticket = ++revision;
            worker.getQueue().clear();
            int[] palette = original.clone();
            boolean[] focus = style.source == null || style.hover != null ? null : new boolean[palette.length];
            Map<Sample, Integer> tints = new IdentityHashMap<>();
            style.changes.forEach((from, to) -> tints.put(from, ModelSamples.swatch(to, swatches)));
            if (style.hover != null) tints.put(style.source, ModelSamples.swatch(style.hover, swatches));
            if (focus != null || !tints.isEmpty()) {
                base.materials().forEach((value, index) -> {
                    Sample source = samples.match(value.identity, value.state);
                    Integer color = tints.get(source);
                    if (color != null) palette[index] = color;
                    if (focus != null && source == style.source) focus[index] = true;
                });
            }
            Angle desired = angle;
            Frame cached = frame;
            worker.execute(() -> draw(desired, cached, palette, focus, () -> revision == ticket));
        }

        private void draw(Angle desired, Frame cached, int[] palette, boolean[] focus, BooleanSupplier active) {
            if (!active.getAsBoolean()) return;
            Frame result;
            if (cached != null && cached.angle == desired) {
                result = cached;
            } else {
                result = base.new Frame(desired, viewport == null ? 512 : 1024);
                if (!result.project(active)) return;
            }
            ImageContent picture = result.image(palette, focus, active);
            if (picture == null || !active.getAsBoolean()) return;
            main.execute(() -> {
                if (!active.getAsBoolean()) return;
                frame = result;
                if (viewport == null) {
                    image.set(ImageSource.bitmap(picture));
                    caption.set(base::description);
                } else {
                    viewport.present(result, picture);
                    caption.set(viewport::hint);
                }
                issue.accept("");
            });
        }
    }

    @Override
    public void close() {
        revision++;
        worker.shutdownNow();
    }
}
