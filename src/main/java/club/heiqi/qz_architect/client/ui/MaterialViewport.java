package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.client.ui.GraphPreviewRaster.Angle;
import club.heiqi.qz_architect.client.ui.GraphPreviewRaster.Frame;
import club.heiqi.qz_architect.core.model.ModelSources.Appearance;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.image.ImagePlacement;
import club.heiqi.uilib.ui.scene.input.ScenePointerEvent;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintCommand;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 现帧的像素和拾取表一起交付。旋转尚在后台计算时，点击仍以眼前这一帧为准。 */
final class MaterialViewport implements SceneControl {
    private static final ImageOptions FIT = ImageOptions.defaults();
    private final Consumer<Appearance> select;
    private final Signal<Frame> frame;
    private final Signal<ImageContent> image;
    private final Signal<View> view;
    final Signal<Angle> angle;
    private ScenePointerEvent down;
    private Angle initial;
    private View start;
    private boolean moved, inside;
    private LayoutBox lastBox;
    private int lastX, lastY;
    private final BooleanSupplier comparing;
    final Signal<Appearance> hover;

    private static final class View {
        final double x, y, zoom;

        View(double x, double y, double zoom) {
            this.x = Math.min(zoom / 2, Math.max(-zoom / 2, x));
            this.y = Math.min(zoom / 2, Math.max(-zoom / 2, y));
            this.zoom = zoom;
        }

        ImagePlacement place(ImageContent source, LayoutBox box) {
            int w = (int) Math.round(box.width * zoom);
            int h = (int) Math.round(box.height * zoom);
            int left = box.x + (box.width - w) / 2 + (int) Math.round(x * box.width);
            int top = box.y + (box.height - h) / 2 + (int) Math.round(y * box.height);
            return ImagePlacement.fit(source, new LayoutBox(left, top, w, h), FIT);
        }
    }

    MaterialViewport(ScenePageContext page, Consumer<Appearance> select, BooleanSupplier comparing) {
        this.comparing = comparing;
        hover = page.domain().signal(null);
        this.select = select;
        angle = page.domain().signal(Angle.HOME);
        frame = page.domain().signal(null);
        image = page.domain().signal(null);
        view = page.domain().signal(new View(0, 0, 1));
    }

    void present(Frame result, ImageContent pixels) {
        frame.set(result);
        image.set(pixels);
    }

    String hint() {
        if (view.get().zoom > 1) return ToolText.trackedText("replace_pan");
        return ToolText.trackedText(comparing.getAsBoolean() ? "replace_orbit" : "replace_preview");
    }

    void inside(boolean value) {
        inside = value;
    }

    void poll() {
        Appearance sample = inside && down == null && lastBox != null ? at(lastBox, lastX, lastY) : null;
        if (sample != hover.get()) hover.set(sample);
    }

    void reset() {
        angle.set(Angle.HOME);
        view.set(new View(0, 0, 1));
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return Arrays.asList(image, view);
    }

    @Override
    public MeasuredSize measure(SceneNode node, Constraints constraints, SceneTextMeasurer text) {
        return new MeasuredSize(0, 0);
    }

    @Override
    public ChildPlacements arrange(SceneNode node, LayoutBox box, SceneChildMeasurer children) {
        return new ChildPlacements(Collections.emptyList());
    }

    @Override
    public SceneSemantics semantics(SceneNode node) {
        return SceneSemantics.builder(SceneSemantics.Role.GROUP).name(ToolText.trackedText("model_view"))
            .description(ToolText.trackedText("replace_preview")).build();
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
        ImageContent pixels = image.get();
        if (pixels == null) return;
        SceneGeometryView.Entry entry = geometry.get(node);
        LayoutBox clip = entry.clip == null ? entry.box : entry.clip.intersect(entry.box);
        target.add(PaintCommand.image(entry.box, clip, view.get().place(pixels, entry.box)));
    }

    @Override
    public boolean capturesPointer() {
        return true;
    }

    @Override
    public Object pointerTarget(SceneNode node, SceneGeometryView geometry, int x, int y) {
        LayoutBox box = geometry.get(node).box;
        if (!box.contains(x, y)) return null;
        // 命中查询只缓存坐标，离开路由的只读阶段再更新标题。
        lastBox = box;
        lastX = x;
        lastY = y;
        return this;
    }

    @Override
    public boolean pointerTargetValid(SceneNode node, Object target) {
        return target == this;
    }

    @Override
    public void captureLost(SceneNode node) {
        down = null;
    }

    @Override
    public boolean cancelCaptureOnEscape(SceneNode node) {
        return down != null;
    }

    @Override
    public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (event.kind == ScenePointerEvent.Kind.CANCEL) {
            down = null;
            return;
        }
        LayoutBox box = geometry.get(node).box;
        if (event.kind == ScenePointerEvent.Kind.DOWN) {
            down = event;
            initial = angle.get();
            start = view.get();
            moved = false;
            return;
        }
        if (down == null) return;
        boolean release = event.kind == ScenePointerEvent.Kind.UP;
        int button = down.button;
        double dx = event.x - down.x;
        double dy = event.y - down.y;
        if (release) down = null;
        moved |= Math.hypot(dx, dy) >= 4;
        if (!moved) {
            if (release && button == 0 && box.contains(event.x, event.y)) {
                Appearance hit = at(box, event.preciseX, event.preciseY);
                if (hit != null) select.accept(hit);
            }
            return;
        }
        if (start.zoom == 1) {
            double scale = Math.PI / Math.max(100, Math.min(box.width, box.height));
            angle.set(new Angle(initial.yaw - dx * scale, initial.pitch + dy * scale));
        } else {
            view.set(new View(start.x + dx / Math.max(1, box.width), start.y + dy / Math.max(1, box.height), start.zoom));
        }
    }

    private Appearance at(LayoutBox box, double px, double py) {
        ImageContent pixels = image.get();
        if (pixels == null) return null;
        ImagePlacement placement = view.get().place(pixels, box);
        int x = (int) Math.floor((px - placement.x) * pixels.width / placement.width);
        int y = (int) Math.floor((py - placement.y) * pixels.height / placement.height);
        return frame.get().at(x, y);
    }

    @Override
    public boolean scrollableContent() {
        return true;
    }

    @Override
    public boolean scroll(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (down != null || event.delta == 0) return true;
        View current = view.get();
        LayoutBox box = geometry.get(node).box;
        double zoom = Math.max(1, Math.min(8, current.zoom * (event.delta > 0 ? 1.2 : 1 / 1.2)));
        double ratio = zoom / current.zoom;
        double x = (event.preciseX - box.x) / Math.max(1, box.width) - .5;
        double y = (event.preciseY - box.y) / Math.max(1, box.height) - .5;
        view.set(zoom == 1 ? new View(0, 0, 1)
            : new View(x + (current.x - x) * ratio, y + (current.y - y) * ratio, zoom));
        return true;
    }
}
