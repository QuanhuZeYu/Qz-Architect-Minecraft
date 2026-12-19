package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.List;
import java.util.function.IntUnaryOperator;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.geometry.SceneMesh;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneStroke;
import club.heiqi.uilib.ui.scene.geometry.SceneTransform;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.input.SceneEditEvent;
import club.heiqi.uilib.ui.scene.input.ScenePointerEvent;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintCommand;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.paint.ScenePaintShapes;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 数值框右侧独立拖柄。文本区保留原生选字和组字，拖动只在松开时提交一次。 */
final class IntegerDrag extends HandleCanvas {
    enum Phase { PREVIEW, COMMIT, CANCEL }

    interface Change {
        void apply(String value, Phase phase);
    }

    private static final SceneMesh ARROWS = ScenePath.builder().moveTo(-8, 0).lineTo(8, 0)
        .moveTo(-4, -4).lineTo(-8, 0).lineTo(-4, 4).moveTo(4, -4).lineTo(8, 0).lineTo(4, 4)
        .build().strokeMesh(new SceneStroke(1.7, SceneStroke.Cap.ROUND, SceneStroke.Join.ROUND, 4), .12);
    private final ScenePageContext page;
    private final PanelText labels;
    private final SceneEditState field;
    private final ReadableSignal<String> label;
    private final ReadableSignal<SceneAppearance.Palette> colors;
    private final IntUnaryOperator clamp;
    private final Change change;
    private final Signal<Boolean> dragging;
    private int start;
    private String original;
    private boolean previewed;
    private double lastX, offset;

    private IntegerDrag(ScenePageContext page, SceneAppearance ui, PanelText labels, SceneEditState field, ReadableSignal<String> label,
        IntUnaryOperator clamp, Change change) {
        this.page = page;
        this.labels = labels;
        this.field = field;
        this.label = label;
        this.clamp = clamp;
        this.change = change;
        this.colors = ui.colors;
        dragging = page.domain().signal(false);
    }

    static SceneNode create(ScenePageContext page, SceneAppearance ui, PanelText labels, SceneEditState field,
        ReadableSignal<String> label, ReadableSignal<Boolean> busy, IntUnaryOperator clamp, Change change) {
        IntegerDrag drag = new IntegerDrag(page, ui, labels, field, label, clamp, change);
        SceneNode handle = drag.layer()
            .bind(NodeBinding.value(() -> PanelStyle.em(page) * 2,
                (node, size) -> node.size(Size.fixed(size), Size.fixed(size))))
            .bind(NodeBinding.value(() -> !busy.get() && !field.snapshot().get().composing && drag.number() != null,
                SceneNode::enabled));
        return SceneTooltip.attach(page, handle, () -> SceneTooltip.Content.text(labels.text("number_drag_hint")),
            () -> new SceneTooltip.Options().timing(400_000_000L, 0, 0));
    }

    @Override
    public boolean scrollableContent() {
        return false;
    }

    @Override
    public SceneSemantics semantics(SceneNode node) {
        return SceneSemantics.builder(SceneSemantics.Role.GROUP)
            .name(labels.text("number_drag", label.get())).value(field.text().get())
            .description(labels.text("number_drag_hint")).build();
    }

    private Integer number() {
        try {
            return Integer.valueOf(field.text().get().trim());
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    @Override
    public boolean cancelCaptureOnEscape(SceneNode node) {
        return dragging.get();
    }

    @Override
    boolean cancel() {
        if (!dragging.get()) return false;
        dragging.set(false);
        if (previewed) {
            field.reset(original);
            change.apply(original, Phase.CANCEL);
        }
        return true;
    }

    @Override
    public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (event.kind == ScenePointerEvent.Kind.DOWN) {
            Integer value = number();
            if (value == null) return;
            start = value;
            previewed = false;
            original = field.text().get();
            offset = 0;
            lastX = event.preciseX;
            dragging.set(true);
            return;
        }
        if (!dragging.get()) return;
        if (event.kind == ScenePointerEvent.Kind.CANCEL) {
            cancel();
            return;
        }
        // 逐段累加，拖到一半按下 Shift 也不会让已经预览的值发生跳变。
        double step = PanelStyle.em(page) * (event.shift ? 2.0 : .5);
        offset += (event.preciseX - lastX) / step;
        lastX = event.preciseX;
        long delta = Math.round(offset);
        if (previewed || delta != 0) {
            int adjusted = adjusted(start, delta);
            if (start + delta != adjusted) offset = (double) adjusted - start;
            String next = Integer.toString(adjusted);
            if (!next.equals(field.text().get())) {
                field.reset(next);
                previewed = true;
                change.apply(next, Phase.PREVIEW);
            }
        }
        if (event.kind == ScenePointerEvent.Kind.UP) {
            if (!previewed || number() == start) cancel();
            else {
                dragging.set(false);
                change.apply(field.text().get(), Phase.COMMIT);
            }
        }
    }

    private int adjusted(int base, long delta) {
        int value = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, base + delta));
        return clamp.applyAsInt(value);
    }

    @Override
    public boolean edit(SceneNode node, SceneEditEvent event) {
        if (event.command == SceneEditEvent.Command.ESCAPE) return cancel();
        if (dragging.get() || event.command == null) return false;
        Integer value = number();
        if (value == null) return false;
        int step;
        switch (event.command) {
            case LEFT:
            case DOWN:
                step = -1;
                break;
            case RIGHT:
            case UP:
                step = 1;
                break;
            default:
                return false;
        }
        String next = Integer.toString(adjusted(value, step));
        if (!next.equals(field.text().get())) {
            field.reset(next);
            change.apply(next, Phase.COMMIT);
        }
        return true;
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return Arrays.asList(colors, dragging);
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder paint) {
        SceneGeometryView.Entry entry = geometry.get(node);
        LayoutBox box = entry.box;
        SceneAppearance.Palette palette = colors.get();
        boolean hover = page.runtime().pointerRouter().hoverTarget().get() == node;
        boolean active = dragging.get() || page.runtime().focusRouter().focusVisible(node);
        int color = !node.enabled() ? palette.border : active ? palette.accent : hover ? palette.text : palette.muted;
        int radius = Math.max(1, box.height / 4);
        if (active || hover) ScenePaintShapes.rounded(paint, box, entry.clip, active ? palette.selected : palette.hover, radius);
        double scale = Math.min(box.width, box.height) / 32.0;
        SceneTransform position = SceneTransform.of(scale, 0, 0, scale, box.x + box.width * .5, box.y + box.height * .5);
        paint.add(PaintCommand.path(ARROWS.transformed(position), entry.clip, color));
    }
}
