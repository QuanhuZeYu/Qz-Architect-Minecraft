package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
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
    private Comparison comparison;
    private BlockSwatches swatches = new BlockSwatches();
    private int resources;
    private Map<Sample, Sample> replacements;

    private GraphPreview(ScenePageContext page, ToolSession session, Supplier<List<Path>> dependencies, Consumer<String> issue,
        Executor main) {
        this.main = main;
        this.session = session;
        this.dependencies = dependencies;
        this.issue = issue;
        image = page.domain().signal(BLANK);
        caption = page.domain().signal(() -> ToolText.trackedText("graph_preview_idle"));
    }

    static SceneNode create(ScenePageContext page, ReadableSignal<Geometry> geometry,
        ToolSession session, Supplier<List<Path>> dependencies, ModelSamples samples, Consumer<String> issue, Executor main) {
        return create(page, geometry, session, dependencies, samples, issue, main, null);
    }

    static SceneNode create(ScenePageContext page, ReadableSignal<Geometry> geometry,
        ToolSession session, Supplier<List<Path>> dependencies, ModelSamples samples, Consumer<String> issue, Executor main,
        ReadableSignal<Map<Sample, Sample>> showResult) {
        GraphPreview preview = new GraphPreview(page, session, dependencies, issue, main);
        Owner owner = page.scope().child();
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        page.domain().effect(owner, () -> {
            int version = ToolText.version();
            if (preview.resources != version) {
                preview.comparison = null;
                preview.resources = version;
                preview.swatches = new BlockSwatches();
            }
            if (showResult == null) {
                preview.request(geometry.get(), appearance.colors.get(), samples.palette(), false);
            } else {
                preview.compare(geometry.get(), appearance.colors.get(), showResult.get());
            }
        });
        ReadableSignal<String> label = page.domain().computed(owner, () -> preview.caption.get().get());
        SceneNode column = PanelStyle.full(PanelStyle.column()).padding(8).own(appearance.scope).own(preview).own(owner);
        column.add(SceneImage.create(page, MinecraftImageServices.shared().images(), preview.image,
            () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)).alt(label.get()))
            .size(Size.fill(1), Size.fill(1)));
        column.add(appearance.ellipsis(label, .9f, true).size(Size.fill(1), Size.natural()));
        return column;
    }

    // 独立换材只有一个固定的蓝图输入。首轮采集格位，之后只重映射被选中的局部状态。
    private void compare(Geometry geometry, SceneAppearance.Palette colors, Map<Sample, Sample> selected) {
        replacements = selected;
        if (comparison == null) {
            request(geometry, colors, new Interpretation[0], true);
        } else {
            long ticket = ++revision;
            worker.getQueue().clear();
            comparison.paint(selected, () -> revision == ticket);
        }
    }

    private void request(Geometry geometry, SceneAppearance.Palette colors, Interpretation[] palette, boolean compare) {
        long ticket = ++revision;
        worker.getQueue().clear();
        // 换材始终是同一张底图。新图到达前留住上帧，比较时不闪白。
        if (!compare || geometry == null) image.set(BLANK);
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
        worker.execute(() -> render(geometry, colors, archives, palette, compare, () -> revision == ticket));
    }

    private void render(Geometry geometry, SceneAppearance.Palette colors, List<Path> archives, Interpretation[] palette,
        boolean compare, BooleanSupplier active) {
        GraphPreviewRaster result;
        try (ModelFiles files = new ModelFiles(session::cardFile, archives, active);
            ModelSources sources = new ModelSources(files, active, GraphDraft::transparent)) {
            sources.palette(palette);
            result = GraphPreviewRaster.draw(geometry, colors, sources, active, compare);
        } catch (IOException | RuntimeException failure) {
            main.execute(() -> {
                if (active.getAsBoolean()) {
                    image.set(BLANK);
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
            if (compare) {
                comparison = new Comparison(result, true);
                comparison.paint(replacements, active);
            } else {
                new Comparison(result, false).paint(Collections.emptyMap(), active);
            }
        });
    }

    private final class Comparison {
        private final GraphPreviewRaster base;
        private final boolean compare;
        private final ForgeBlockContent host = ForgeBlockContent.snapshot();
        private final Iterator<Map.Entry<Appearance, Integer>> remaining;
        private final int[] original;

        Comparison(GraphPreviewRaster base, boolean compare) {
            this.base = base;
            this.compare = compare;
            remaining = base.materials().entrySet().iterator();
            original = base.palette();
        }

        void paint(Map<Sample, Sample> selected, BooleanSupplier active) {
            if (!active.getAsBoolean()) return;
            if (remaining.hasNext()) {
                Map.Entry<Appearance, Integer> entry = remaining.next();
                original[entry.getValue()] = ModelSamples.sourceColor(host, entry.getKey(), swatches);
                // 每次回执只解析一种宿主纹理，沿用客户端的逐帧回调预算。
                main.execute(() -> paint(selected, active));
                return;
            }
            int[] palette = original.clone();
            selected.forEach((from, to) -> {
                int color = ModelSamples.swatch(to, swatches);
                base.materials().forEach((value, index) -> {
                    if (value.identity.equals(from.material.identity)
                        && ModelSources.sameMaterialState(value.state, from.material.localState)) {
                        palette[index] = color;
                    }
                });
            });
            GraphPreview.this.paint(base, palette, compare, active);
        }
    }

    private void paint(GraphPreviewRaster result, int[] palette, boolean compare, BooleanSupplier active) {
        worker.execute(() -> {
            if (!active.getAsBoolean()) return;
            ImageSource picture = result.image(palette);
            main.execute(() -> {
                if (!active.getAsBoolean()) return;
                image.set(picture);
                caption.set(compare ? () -> ToolText.trackedText("replace_preview") : result::description);
                issue.accept("");
            });
        });
    }

    @Override
    public void close() {
        revision++;
        worker.shutdownNow();
    }
}
