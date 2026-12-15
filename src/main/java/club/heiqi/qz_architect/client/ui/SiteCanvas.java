package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.geometry.SceneMesh;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneTransform;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.input.SceneEditEvent;
import club.heiqi.uilib.ui.scene.input.ScenePointerEvent;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintCommand;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 仅持有屏幕手势，选中、预览和历史归放置会话。 */
final class SiteCanvas implements SceneControl {
    interface Actions {
        void select(int index);
        void drag(int index, long[] target, boolean finish);
        void cancelDrag();
        void insert(int index, long[] point);
        void remove();
        void undo(boolean redo);
        void nudge(int axis, int steps);
    }

    private static final int PLANE = -1;
    private static final int INSERT = -2;
    private static final int INK = 0xff101927;
    private static final int[] COLORS = { 0xffff5762, 0xff61e682, 0xff519fff };
    private static final SceneMesh DOT = ScenePath.ellipse(0, 0, 8, 8).fillMesh(.15);
    private static final SceneMesh ARROW = arrow(0);
    private static final SceneMesh OUTLINE = arrow(1.5);
    private final ScenePageContext page;
    private final ReadableSignal<List<long[]>> points;
    private final ReadableSignal<Integer> selected;
    private final ReadableSignal<double[]> camera;
    private final ReadableSignal<Boolean> insertable;
    private final Actions actions;
    private Grab grab;
    private boolean focused;

    static SceneNode create(ScenePageContext page, ReadableSignal<List<long[]>> points,
        ReadableSignal<Integer> selected, ReadableSignal<double[]> camera, ReadableSignal<Boolean> insertable,
        Actions actions) {
        SiteCanvas canvas = new SiteCanvas(page, points, selected, camera, insertable, actions);
        return new SceneNode().size(Size.fill(1), Size.fill(1)).clip(true).control(canvas)
            .clickFocus(true).focusable(true).onEscape(canvas::cancel);
    }

    private SiteCanvas(ScenePageContext page, ReadableSignal<List<long[]>> points,
        ReadableSignal<Integer> selected, ReadableSignal<double[]> camera, ReadableSignal<Boolean> insertable,
        Actions actions) {
        this.page = page;
        this.points = points;
        this.selected = selected;
        this.camera = camera;
        this.insertable = insertable;
        this.actions = actions;
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return Arrays.asList(points, selected, camera, insertable, page.theme(), page.viewportWidth(), page.viewportHeight());
    }

    @Override
    public SceneSemantics semantics(SceneNode node) {
        return SceneSemantics.builder(SceneSemantics.Role.GROUP).name(ToolText.trackedText("site_handles")).build();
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
    public boolean scrollableContent() {
        return true;
    }

    @Override
    public boolean scroll(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (!focused || grab != null || event.delta == 0 || !geometry.get(node).box.contains(event.x, event.y)) {
            return false;
        }
        actions.nudge(1, Integer.signum(event.delta));
        return true;
    }

    @Override
    public boolean capturesPointer() {
        return true;
    }

    @Override
    public Object pointerTarget(SceneNode node, SceneGeometryView geometry, int x, int y) {
        return geometry.get(node).box.contains(x, y) ? this : null;
    }

    @Override
    public boolean pointerTargetValid(SceneNode node, Object target) {
        return target == this;
    }

    @Override
    public void captureLost(SceneNode node) {
        cancel();
    }

    @Override
    public boolean cancelCaptureOnEscape(SceneNode node) {
        return grab != null;
    }

    @Override
    public void focusChanged(SceneNode node, boolean focused, boolean eligible) {
        this.focused = focused && eligible;
        if (!this.focused) cancel();
    }

    private boolean cancel() {
        Grab old = grab;
        grab = null;
        if (old != null && old.last != null) actions.cancelDrag();
        return old != null;
    }

    @Override
    public boolean edit(SceneNode node, SceneEditEvent event) {
        if (!focused || event.command == null) return false;
        if (event.command == SceneEditEvent.Command.ESCAPE) return cancel();
        if (grab != null) return false;
        switch (event.command) {
            case UNDO:
            case REDO:
                actions.undo(event.command == SceneEditEvent.Command.REDO);
                break;
            case DELETE:
                actions.remove();
                break;
            case LEFT:
            case RIGHT:
                actions.nudge(0, event.command == SceneEditEvent.Command.LEFT ? -1 : 1);
                break;
            case UP:
            case DOWN:
                actions.nudge(2, event.command == SceneEditEvent.Command.UP ? -1 : 1);
                break;
            case PAGE_UP:
            case PAGE_DOWN:
                actions.nudge(1, event.command == SceneEditEvent.Command.PAGE_UP ? 1 : -1);
                break;
            default:
                return false;
        }
        return true;
    }

    private static final class Grab {
        final HandleProjection anchor;
        final int index, axis;
        final long[] start;
        final double x, y;
        long[] last;

        Grab(HandleProjection anchor, int index, int axis, long[] point, ScenePointerEvent event) {
            this.anchor = anchor;
            this.index = index;
            this.axis = axis;
            start = point.clone();
            x = event.preciseX;
            y = event.preciseY;
        }
    }

    @Override
    public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        LayoutBox box = geometry.get(node).box;
        if (event.kind == ScenePointerEvent.Kind.CANCEL) {
            cancel();
            return;
        }
        if (event.kind == ScenePointerEvent.Kind.DOWN && event.button == 0) {
            if (box.contains(event.x, event.y)) {
                grab = hit(event);
                if (grab != null && grab.axis != INSERT) actions.select(grab.index);
            }
            return;
        }
        Grab hold = grab;
        boolean finish = event.kind == ScenePointerEvent.Kind.UP && event.button == 0;
        if (hold == null || (!finish && event.kind != ScenePointerEvent.Kind.MOVE)) return;
        if (!box.contains(event.x, event.y) || camera.get() == null) {
            if (finish) cancel();
            return;
        }
        if (finish) grab = null;
        double dx = event.preciseX - hold.x;
        double dy = event.preciseY - hold.y;
        if (hold.axis == INSERT) {
            if (finish && Math.hypot(dx, dy) < 5 * scale() && insertable.get()) actions.insert(hold.index, hold.start);
            return;
        }
        if (hold.last == null && Math.hypot(dx, dy) < 3 * scale()) return;
        long[] target = hold.anchor.move(hold.start, hold.axis, dx, dy);
        if (target == null) {
            if (finish && hold.last != null) actions.cancelDrag();
            return;
        }
        if (hold.last == null && Arrays.equals(target, hold.start)) return;
        if (!finish && Arrays.equals(target, hold.last)) return;
        hold.last = target;
        actions.drag(hold.index, target, finish);
    }

    private HandleProjection project(long[] point) {
        return HandleProjection.project(camera.get(), page.viewportWidth().get(), page.viewportHeight().get(), point);
    }

    private double scale() {
        return page.theme().get().textStyle.logicalEm / 16.0;
    }

    private Grab hit(ScenePointerEvent event) {
        if (camera.get() == null) return null;
        List<long[]> list = points.get();
        int active = selected.get();
        double size = scale();
        double best = 10 * size;
        Grab result = null;
        for (int i = 0; i < list.size(); i++) {
            long[] point = list.get(i);
            HandleProjection p = project(point);
            if (p == null) continue;
            double dx = event.preciseX - p.x;
            double dy = event.preciseY - p.y;
            double distance = Math.hypot(dx, dy);
            if (distance < best || (distance == best && i == active)) {
                best = distance;
                result = new Grab(p, i, PLANE, point, event);
            }
        }
        if (result != null) return result;
        if (active >= 0 && active < list.size()) {
            long[] point = list.get(active);
            HandleProjection p = project(point);
            if (p != null) {
                double dx = event.preciseX - p.x;
                double dy = event.preciseY - p.y;
                best = 7 * size;
                for (int axis = 0; axis < 3; axis++) {
                    if (p.length(axis) < .5) continue;
                    double along = dx * p.unitX(axis) + dy * p.unitY(axis);
                    double across = Math.abs(dx * p.unitY(axis) - dy * p.unitX(axis));
                    if (along > 9 * size && along <= 52 * size && across < best) {
                        best = across;
                        result = new Grab(p, active, axis, point, event);
                    }
                }
            }
        }
        if (result != null || !insertable.get()) return result;
        for (int i = 1; i < list.size(); i++) {
            long[] point = SiteEdits.midpoint(list.get(i - 1), list.get(i));
            HandleProjection p = project(point);
            if (p != null && Math.hypot(event.preciseX - p.x, event.preciseY - p.y) <= 9 * size) {
                return new Grab(p, i, INSERT, point, event);
            }
        }
        return null;
    }

    private static SceneMesh arrow(double border) {
        double shaft = 1.7 + border;
        double tip = 5 + border;
        return ScenePath.builder().moveTo(8, -shaft).lineTo(36 - border, -shaft)
            .lineTo(36 - border, -tip).lineTo(47 + border, 0).lineTo(36 - border, tip)
            .lineTo(36 - border, shaft).lineTo(8, shaft).close().build().fillMesh(.15);
    }

    private void dot(PaintPlanBuilder target, LayoutBox box, HandleProjection p,
        double rx, double ry, int color) {
        double unit = scale() / 8;
        SceneTransform view = SceneTransform.of(rx * unit, 0, 0, ry * unit, p.x, p.y);
        target.add(PaintCommand.path(DOT.transformed(view), box, color));
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
        if (camera.get() == null) return;
        LayoutBox box = geometry.get(node).box;
        List<long[]> list = points.get();
        if (insertable.get()) {
            for (int i = 1; i < list.size(); i++) {
                HandleProjection p = project(SiteEdits.midpoint(list.get(i - 1), list.get(i)));
                if (p == null) continue;
                dot(target, box, p, 7, 7, INK);
                dot(target, box, p, 4.5, 1.3, 0xff87f8ef);
                dot(target, box, p, 1.3, 4.5, 0xff87f8ef);
            }
        }
        HandleProjection active = null;
        for (int i = 0; i < list.size(); i++) {
            HandleProjection p = project(list.get(i));
            if (p == null) continue;
            if (i == selected.get()) {
                active = p;
                continue;
            }
            dot(target, box, p, 6, 6, INK);
            dot(target, box, p, 4, 4, 0xffe2faff);
        }
        if (active == null) return;
        for (int axis = 0; axis < 3; axis++) {
            if (active.length(axis) < .5) continue;
            double x = active.unitX(axis) * scale();
            double y = active.unitY(axis) * scale();
            SceneTransform view = SceneTransform.of(x, y, -y, x, active.x, active.y);
            target.add(PaintCommand.path(OUTLINE.transformed(view), box, INK));
            target.add(PaintCommand.path(ARROW.transformed(view), box, COLORS[axis]));
        }
        dot(target, box, active, 10, 10, INK);
        dot(target, box, active, 8, 8, 0xffffbe42);
        dot(target, box, active, 5, 5, INK);
        dot(target, box, active, 3, 3, 0xffffd875);
    }
}
