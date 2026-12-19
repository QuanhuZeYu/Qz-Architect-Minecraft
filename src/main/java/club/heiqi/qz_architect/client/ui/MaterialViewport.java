package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ui.GraphPreviewRaster.Angle;
import club.heiqi.qz_architect.client.ui.GraphPreviewRaster.Frame;
import club.heiqi.qz_architect.core.model.ModelSources.Appearance;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneStroke;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.image.ImagePlacement;
import club.heiqi.uilib.ui.scene.input.SceneEditEvent;
import club.heiqi.uilib.ui.scene.input.SceneKey;
import club.heiqi.uilib.ui.scene.input.ScenePointerEvent;
import club.heiqi.uilib.ui.scene.input.SceneShortcut;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintCommand;
import club.heiqi.uilib.ui.scene.paint.PaintPlan;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.paint.ScenePaintShapes;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;
import club.heiqi.uilib.ui.scene.text.TextLayout;
import club.heiqi.uilib.ui.scene.text.TextPolicy;

/** 现帧的像素和拾取表一起交付。旋转尚在后台计算时，点击仍以眼前这一帧为准。 */
final class MaterialViewport implements SceneControl {
    private static final ImageOptions FIT = ImageOptions.defaults();
    private final Consumer<Appearance> select;
    private final Signal<Frame> frame;
    private final Signal<ImageContent> image;
    private final Signal<View> view;
    private final Signal<Boolean> panMode;
    private final ReadableSignal<SceneAppearance.Palette> palette;
    private PaintPlan prepared;
    private LayoutBox previousBox, previousClip;
    private ImageContent previousImage;
    private View previousView;
    private SceneAppearance.Palette previousTheme;
    private long previousRevision;
    final Signal<Angle> angle;
    private ScenePointerEvent down;
    private Angle initial;
    private View start;
    private boolean moved, inside, panning;
    private LayoutBox lastBox;
    private double lastX, lastY;
    private final BooleanSupplier comparing;
    final Signal<Appearance> hover;

    private static final class View {
        final double x, y, zoom;

        View(double x, double y, double zoom) {
            this.x = Math.min(zoom / 2, Math.max(-zoom / 2, x));
            this.y = Math.min(zoom / 2, Math.max(-zoom / 2, y));
            this.zoom = zoom;
        }

        ImagePlacement place(ImageContent source, LayoutBox box, boolean picking) {
            int inset = picking ? 0 : Math.min(12, Math.min(box.width, box.height) / 12);
            int w = (int) Math.round((box.width - inset * 2) * zoom);
            int h = (int) Math.round((box.height - inset * 2) * zoom);
            int left = box.x + (box.width - w) / 2 + (int) Math.round(x * box.width);
            int top = box.y + (box.height - h) / 2 + (int) Math.round(y * box.height);
            return ImagePlacement.fit(source, new LayoutBox(left, top, w, h), FIT);
        }
    }

    private final PanelText labels;

    MaterialViewport(ScenePageContext page, PanelText labels) {
        this(page, labels, null, () -> false);
    }

    MaterialViewport(ScenePageContext page, PanelText labels, Consumer<Appearance> select, BooleanSupplier comparing) {
        this.labels = labels;
        this.comparing = comparing;
        palette = page.domain().computed(page.scope(), () -> new SceneAppearance.Palette(page.theme().get()));
        hover = page.domain().signal(null);
        this.select = select;
        angle = page.domain().signal(Angle.HOME);
        panMode = page.domain().signal(false);
        frame = page.domain().signal(null);
        image = page.domain().signal(null);
        view = page.domain().signal(new View(0, 0, 1));
    }

    boolean picking() {
        return select != null;
    }

    void clear() {
        cancel();
        hover.set(null);
        frame.set(null);
        image.set(null);
    }

    void present(Frame result, ImageContent pixels) {
        frame.set(result);
        image.set(pixels);
    }

    String hint() {
        if (!picking()) return labels.text("graph_view_hint");
        if (view.get().zoom > 1) return labels.text("replace_pan");
        return labels.text(comparing.getAsBoolean() ? "replace_orbit" : "replace_preview");
    }

    void inside(boolean value) {
        inside = value;
        if (!value) {
            lastBox = null;
            hover.set(null);
        }
    }

    void poll() {
        Appearance sample = inside && down == null && lastBox != null ? at(lastBox, lastX, lastY) : null;
        if (sample != hover.get()) hover.set(sample);
    }

    SceneNode controls(ScenePageContext page, SceneAppearance ui) {
        SceneNode tools = SceneAppearance.row(2).size(Size.fill(1), Size.natural());
        viewButton(page, ui, tools, "graph_view_home", Angle.HOME, "Home");
        viewButton(page, ui, tools, "graph_view_front", Angle.FRONT, "1");
        viewButton(page, ui, tools, "graph_view_side", Angle.SIDE, "3");
        viewButton(page, ui, tools, "graph_view_top", Angle.TOP, "7");
        tools.add(new SceneNode().size(Size.fill(1), Size.natural()));
        tools.add(ui.label(() -> Math.round(view.get().zoom * 100) + "%", .85f, true)
            .size(Size.natural(), Size.natural()));
        tools.add(EditorTool.PAN.button(page, ui, labels, SceneCommand.of(() -> true, () -> panMode.set(!panMode.get())), panMode));
        return tools;
    }

    private void viewButton(ScenePageContext page, SceneAppearance ui, SceneNode tools, String key, Angle preset,
        String shortcut) {
        ReadableSignal<String> label = () -> labels.text(key);
        SceneNode button = ui.action(label, ui.label(label, .9f, false), () -> look(preset),
            SceneAppearance.Role.ENTRY, () -> angle.get() == preset);
        tools.add(SceneTooltip.attach(page, button, () -> SceneTooltip.Content.text(label.get(), shortcut)));
    }

    NodeBinding shortcuts(ScenePageContext page) {
        return NodeBinding.shortcuts(SceneShortcut.Scope.PAGE,
            shortcut(page, SceneKey.DIGIT_1, Angle.FRONT), shortcut(page, SceneKey.DIGIT_3, Angle.SIDE),
            shortcut(page, SceneKey.DIGIT_7, Angle.TOP));
    }

    private SceneShortcut shortcut(ScenePageContext page, SceneKey key, Angle preset) {
        return SceneShortcut.of(key, SceneCommand.of(() -> {
            SceneNode focus = page.runtime().focusRouter().focused().get();
            return down == null && (inside || focus != null && focus.control() == this);
        }, () -> look(preset)));
    }

    void reset() {
        look(Angle.HOME);
    }

    private void look(Angle preset) {
        cancel();
        angle.set(preset);
        panMode.set(false);
        view.set(new View(0, 0, 1));
    }

    @Override
    public boolean edit(SceneNode node, SceneEditEvent event) {
        if (down != null || event.command == null) return false;
        Angle current = angle.get();
        double step = Math.PI / (event.shift ? 36 : 12);
        switch (event.command) {
            case HOME:
                reset();
                break;
            case LEFT:
            case RIGHT:
                angle.set(new Angle(current.yaw + (event.command == SceneEditEvent.Command.LEFT ? step : -step), current.pitch));
                break;
            case UP:
            case DOWN:
                angle.set(new Angle(current.yaw, current.pitch + (event.command == SceneEditEvent.Command.UP ? step : -step)));
                break;
            default:
                return false;
        }
        return true;
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return Arrays.asList(image, view, palette);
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
        Angle pose = angle.get();
        String value = labels.text("graph_view_pose", Math.round(Math.toDegrees(pose.yaw)),
            Math.round(Math.toDegrees(pose.pitch)), Math.round(view.get().zoom * 100));
        return SceneSemantics.builder(SceneSemantics.Role.GROUP).name(labels.text("model_view"))
            .description(hint()).value(value).build();
    }

    @Override
    public void preparePaint(SceneNode node, SceneGeometryView geometry, SceneTextMeasurer text, long revision) {
        ImageContent pixels = image.get();
        SceneGeometryView.Entry entry = geometry.get(node);
        LayoutBox box = entry.box;
        View current = view.get();
        SceneAppearance.Palette theme = palette.get();
        if (prepared != null && previousImage == pixels && previousView == current && previousTheme == theme
            && same(previousBox, box) && same(previousClip, entry.clip) && previousRevision == revision) return;
        LayoutBox clip = entry.clip == null ? box : entry.clip.intersect(box);
        PaintPlanBuilder target = new PaintPlanBuilder();
        if (!picking()) {
            ScenePaintShapes.rounded(target, box, clip, theme.dark ? 0x64131a24 : 0x552f4967, 11);
        }
        if (pixels != null) {
            target.add(PaintCommand.image(box, clip, current.place(pixels, box, picking())));
            if (!picking() && box.width > 180 && box.height > 68) {
                axes(target, clip, box, text, theme, frame.get().angle);
            }
        }
        prepared = target.build();
        previousBox = box;
        previousClip = entry.clip;
        previousImage = pixels;
        previousView = current;
        previousTheme = theme;
        previousRevision = revision;
    }

    private static boolean same(LayoutBox a, LayoutBox b) {
        return a == b || a != null && b != null && a.x == b.x && a.y == b.y && a.width == b.width && a.height == b.height;
    }

    private static void axes(PaintPlanBuilder target, LayoutBox clip, LayoutBox box, SceneTextMeasurer text,
        SceneAppearance.Palette theme, Angle pose) {
        // 与正交栅格共用 Minecraft 的 Y 向上坐标，指示器始终对应已到达的那一帧。
        double cos = Math.cos(pose.yaw);
        double sin = Math.sin(pose.yaw);
        double tilt = Math.sin(pose.pitch);
        axis(target, clip, box, text, theme, "X", cos, sin * tilt, theme.dark ? 0xffff9486 : 0xff932d26);
        axis(target, clip, box, text, theme, "Z", -sin, cos * tilt, theme.dark ? 0xff8fc7ff : 0xff185088);
        axis(target, clip, box, text, theme, "Y", 0, -Math.cos(pose.pitch), theme.dark ? 0xff9edb7d : 0xff31671f);
    }

    private static void axis(PaintPlanBuilder target, LayoutBox clip, LayoutBox box, SceneTextMeasurer text,
        SceneAppearance.Palette theme, String name, double dx, double dy, int color) {
        if (Math.hypot(dx, dy) < .35) return;
        double x = box.x + 29;
        double y = box.y + box.height - 29;
        ScenePath line = ScenePath.builder().moveTo(x, y).lineTo(x + dx * 14, y + dy * 14).build();
        target.add(PaintCommand.path(line.strokeMesh(new SceneStroke(1.7), .2), clip, color));
        TextLayout glyph = text.layout(name, theme.textStyle.withEm(11).withColor(color), 18, TextPolicy.SINGLE_LINE);
        int left = (int) Math.round(x + dx * 22) - glyph.width / 2;
        int top = (int) Math.round(y + dy * 22) - glyph.height / 2;
        target.add(PaintCommand.text(new LayoutBox(left, top, glyph.width, glyph.height), clip, glyph));
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
        for (PaintCommand command : prepared.commands()) target.add(command);
    }

    @Override
    public boolean capturesPointer() {
        return true;
    }

    @Override
    public boolean capturesAuxiliaryButton(SceneNode node, int button) {
        return button == ScenePointerEvent.MIDDLE;
    }

    @Override
    public Object pointerTarget(SceneNode node, SceneGeometryView geometry, int x, int y) {
        return geometry.get(node).box.contains(x, y) ? this : null;
    }

    @Override
    public boolean tracksHover() {
        return picking();
    }

    @Override
    public void pointerHover(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        lastBox = geometry.get(node).box;
        lastX = event.preciseX;
        lastY = event.preciseY;
    }

    @Override
    public boolean pointerTargetValid(SceneNode node, Object target) {
        return target == this;
    }

    @Override
    public void captureLost(SceneNode node) {
        cancel();
    }

    private void cancel() {
        if (down == null) return;
        down = null;
        angle.set(initial);
        view.set(start);
    }

    @Override
    public boolean cancelCaptureOnEscape(SceneNode node) {
        return down != null;
    }

    @Override
    public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (event.kind == ScenePointerEvent.Kind.CANCEL) {
            cancel();
            return;
        }
        LayoutBox box = geometry.get(node).box;
        if (picking()) pointerHover(node, event, geometry);
        if (event.kind == ScenePointerEvent.Kind.DOWN) {
            down = event;
            initial = angle.get();
            start = view.get();
            // 中键始终旋转，Shift + 中键始终平移。主键沿用换材页和建模页各自的工具。
            boolean pan = event.button == ScenePointerEvent.PRIMARY && (picking() ? start.zoom > 1 : panMode.get());
            panning = pan != event.shift;
            moved = false;
            return;
        }
        if (down == null) return;
        boolean release = event.kind == ScenePointerEvent.Kind.UP;
        int button = down.button;
        double dx = event.preciseX - down.preciseX;
        double dy = event.preciseY - down.preciseY;
        if (release) down = null;
        moved |= Math.hypot(dx, dy) >= 4;
        if (!moved) {
            if (picking() && release && button == 0 && box.contains(event.x, event.y)) {
                Appearance hit = at(box, event.preciseX, event.preciseY);
                if (hit != null) select.accept(hit);
            }
            return;
        }
        if (!panning) {
            double scale = Math.PI / Math.max(100, Math.min(box.width, box.height));
            angle.set(new Angle(initial.yaw - dx * scale, initial.pitch + dy * scale));
        } else {
            view.set(new View(start.x + dx / Math.max(1, box.width), start.y + dy / Math.max(1, box.height), start.zoom));
        }
    }

    private Appearance at(LayoutBox box, double px, double py) {
        ImageContent pixels = image.get();
        if (pixels == null) return null;
        ImagePlacement placement = view.get().place(pixels, box, picking());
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
