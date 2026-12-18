package club.heiqi.qz_architect.client.ui;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.function.BiConsumer;

import net.minecraft.client.Minecraft;

import club.heiqi.qz_architect.client.CaptureCamera;
import club.heiqi.qz_architect.client.CaptureScene;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController.Selection;
import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.geometry.SceneMesh;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneTransform;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.input.SceneEditEvent;
import club.heiqi.uilib.ui.scene.input.ScenePointerEvent;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintCommand;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 八个点选择各轴的上下界，而非依赖两次点击的先后。屏幕手势和键盘共用改角、回退路径。 */
final class SelectionDiagram extends HandleCanvas {

    private static final int INK = 0xff13232f;
    private static final SceneMesh DOT = ScenePath.ellipse(0, 0, 1, 1).fillMesh(.04);
    private static final SceneMesh LINE = SceneMesh.rectangle(0, -.5, 1, 1);
    private static final int[] AXIS = { 0xfffc7477, 0xff51e1ab, 0xff69baff };
    private final ScenePageContext page;
    private final ReadableSignal<Selection> accepted;
    private final ReadableSignal<Boolean> editable;
    private final BiConsumer<long[], long[]> resize;
    private final Signal<Integer> active;
    private final Signal<Boolean> vertical, surroundings;
    private final Signal<CaptureCamera> camera;
    private final Signal<Boolean> undoable, redoable;
    private final Deque<Selection> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final int maxY;
    private Grab grab;
    private Selection current;

    private SelectionDiagram(ScenePageContext page, ReadableSignal<Selection> accepted, ReadableSignal<Boolean> editable,
        BiConsumer<long[], long[]> resize) {
        this.page = page;
        this.accepted = accepted;
        this.editable = editable;
        this.resize = resize;
        maxY = Minecraft.getMinecraft().theWorld.getHeight() - 1;
        current = accepted.get();
        active = page.domain().signal(0);
        vertical = page.domain().signal(false);
        undoable = page.domain().signal(false);
        redoable = page.domain().signal(false);
        surroundings = page.domain().signal(true);
        camera = page.domain().signal(CaptureCamera.home(current));
    }

    static void add(ScenePageContext page, SceneNode parent, PanelStyle ui, ReadableSignal<Selection> accepted,
        ReadableSignal<Boolean> editable, BiConsumer<long[], long[]> resize, ClientRuntime client) {
        SelectionDiagram canvas = new SelectionDiagram(page, accepted, editable, resize);
        CaptureScene scene = client.openCaptureScene();
        page.own(scene);
        page.domain().effect(page.scope(), () -> {
            Selection next = accepted.get();
            if (next != canvas.current) canvas.external(next);
            scene.request(next, canvas.camera.get(), canvas.surroundings.get());
        });
        canvas.mount(parent, ui, scene);
    }

    private void mount(SceneNode parent, PanelStyle ui, CaptureScene scene) {
        SceneNode top = ui.actions(parent);
        ui.heading(top, "capture_overview");
        ui.button(top, () -> text("graph_undo"), ActionStyle.QUIET,
            SceneCommand.of(() -> editable.get() && undoable.get(), () -> history(false)));
        ui.button(top, () -> text("graph_redo"), ActionStyle.QUIET,
            SceneCommand.of(() -> editable.get() && redoable.get(), () -> history(true)));
        ui.button(top, () -> text("capture_turn"), ActionStyle.QUIET, SceneCommand.of(() -> true,
            () -> follow(camera.get().rotate(camera.get().yaw + Math.PI / 2, camera.get().pitch))));
        ui.button(top, () -> text("capture_home"), ActionStyle.QUIET, SceneCommand.of(() -> true,
            () -> camera.set(CaptureCamera.home(accepted.get()))));
        SceneNode viewport = SceneLayouts.overlay();
        viewport.add(SceneImage.create(page, MinecraftImageServices.shared().images(), scene.image(),
            () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)).alt(text("capture_overview")))
            .size(Size.fill(1), Size.fill(1)));
        viewport.add(layer());
        parent.add(viewport.clip(true).bind(NodeBinding.value(() -> {
            int em = PanelStyle.em(page);
            return Math.max(11 * em, Math.min(28 * em, page.viewportHeight().get() * 2 / 5));
        }, (node, height) -> node.size(Size.fill(1), Size.fixed(height)))));
        viewControls(parent, ui);
        SceneNode bar = ui.actions(parent);
        bar.bind(NodeBinding.value(editable, SceneNode::visible));
        ui.button(bar, () -> text("capture_next", active.get() + 1), ActionStyle.STANDARD,
            SceneCommand.of(editable, () -> {
                int next = (active.get() + 1) % 8;
                active.set(next);
                camera.set(camera.get().reveal(next));
            }));
        SceneNode modes = ui.tabs(bar);
        ui.choice(modes, () -> text("capture_horizontal"), () -> !vertical.get(),
            SceneCommand.of(editable, () -> vertical.set(false)));
        ui.choice(modes, () -> text("capture_vertical"), vertical,
            SceneCommand.of(editable, () -> vertical.set(true)));
        for (int axis = 0; axis < 3; axis++) {
            step(ui, bar, axis, -1);
            step(ui, bar, axis, 1);
        }
        ui.text(parent, () -> {
            Selection s = accepted.get();
            long volume = CaptureCamera.size(s, 0) * CaptureCamera.size(s, 1) * CaptureCamera.size(s, 2);
            String suffix = scene.status();
            return text("capture_volume", ConstructionText.count(volume))
                + (suffix.isEmpty() ? "" : "  ·  " + text(suffix));
        }, false);
        ui.label(parent, "region_hint", true).bind(NodeBinding.value(editable, SceneNode::visible));
    }

    private void viewControls(SceneNode parent, PanelStyle ui) {
        SceneNode row = ui.actions(parent);
        SceneNode toggle = SceneSwitch.create(page, surroundings, () -> text("capture_context"), page.theme(),
            surroundings::set)
            .size(Size.natural(), Size.natural());
        SceneTooltip.attach(page, toggle, () -> SceneTooltip.Content.text(text("capture_context_hint")));
        row.add(toggle);
        zoomButton(ui, row, -1);
        ui.strong(row, () -> camera.get().percent() + "%", 1).size(Size.natural(), Size.natural());
        zoomButton(ui, row, 1);
    }

    private void zoomButton(PanelStyle ui, SceneNode row, int step) {
        ui.button(row, () -> text(step > 0 ? "capture_zoom_in" : "capture_zoom_out"), ActionStyle.STANDARD,
            SceneCommand.of(() -> camera.get().canZoom(step), () -> follow(camera.get().zoom(step, 0, 0))));
    }

    private void step(PanelStyle ui, SceneNode bar, int axis, int amount) {
        String label = (amount < 0 ? "−" : "+") + "XYZ".charAt(axis);
        ui.button(bar, () -> label, ActionStyle.STANDARD, SceneCommand.of(() -> {
            if (!editable.get()) return false;
            Selection s = accepted.get();
            boolean high = CaptureCamera.high(active.get(), axis);
            long lo = Math.min(s.first[axis], s.second[axis]);
            long hi = Math.max(s.first[axis], s.second[axis]);
            long value = high ? hi : lo;
            return limit(value + amount, high, high ? lo : hi, axis) != value;
        }, () -> nudge(axis, amount)))
            .bind(NodeBinding.value(() -> vertical.get() == (axis == 1), SceneNode::visible));
    }

    private static String text(String key, Object... args) {
        return ToolText.trackedText(key, args);
    }

    private void follow(CaptureCamera view) {
        camera.set(editable.get() ? view.reveal(active.get()) : view);
    }

    private void fit() {
        follow(camera.get().reframe(accepted.get()));
    }

    private void external(Selection next) {
        current = next;
        grab = null;
        undo.clear();
        redo.clear();
        updateHistory();
        fit();
    }

    private void updateHistory() {
        undoable.set(!undo.isEmpty());
        redoable.set(!redo.isEmpty());
    }

    private void write(long[] a, long[] b) {
        resize.accept(a, b);
        current = accepted.get();
    }

    private void finish(Selection start) {
        if (Arrays.equals(start.first, current.first) && Arrays.equals(start.second, current.second)) return;
        if (undo.size() == 32) undo.removeFirst();
        undo.addLast(start);
        redo.clear();
        updateHistory();
        fit();
    }

    private void history(boolean forward) {
        Deque<Selection> from = forward ? redo : undo;
        if (grab != null || !editable.get() || from.isEmpty()) return;
        (forward ? undo : redo).addLast(current);
        Selection next = from.removeLast();
        write(next.first, next.second);
        updateHistory();
        fit();
    }

    private long limit(long value, boolean high, long opposite, int axis) {
        long low = axis == 1 ? 0 : -Selection.LIMIT;
        long upper = axis == 1 ? maxY : Selection.LIMIT;
        return high ? Math.max(opposite, Math.min(upper, value)) : Math.min(opposite, Math.max(low, value));
    }

    // 从按下快照求绝对位移。A/B 可能在不同轴互为上下界；等坐标时低侧归 A，高侧归 B。
    private void move(Selection start, int corner, long dx, long dy, long dz) {
        long[] a = start.first.clone(), b = start.second.clone();
        long[] delta = { dx, dy, dz };
        for (int axis = 0; axis < 3; axis++) {
            if (delta[axis] == 0) continue;
            boolean high = CaptureCamera.high(corner, axis);
            boolean moveA = high == (a[axis] > b[axis]);
            long[] moving = moveA ? a : b;
            long opposite = moveA ? b[axis] : a[axis];
            moving[axis] = limit(moving[axis] + delta[axis], high, opposite, axis);
        }
        if (!Arrays.equals(current.first, a) || !Arrays.equals(current.second, b)) write(a, b);
    }

    private void nudge(int axis, int amount) {
        if (!editable.get() || grab != null) return;
        Selection start = accepted.get();
        move(start, active.get(), axis == 0 ? amount : 0, axis == 1 ? amount : 0, axis == 2 ? amount : 0);
        finish(start);
    }

    private static final class Grab {
        final double x, y, side;
        final Selection start;
        final int corner;
        final CaptureCamera view;
        final boolean height, pan;
        boolean moved;

        Grab(ScenePointerEvent event, LayoutBox box, SelectionDiagram canvas, int corner, boolean pan) {
            x = event.preciseX;
            y = event.preciseY;
            side = Math.max(1, Math.min(box.width, box.height));
            start = canvas.accepted.get();
            view = canvas.camera.get();
            height = canvas.vertical.get();
            this.corner = corner;
            this.pan = pan;
        }
    }

    // SceneImage 以 CONTAIN 模式居中显示正方形，放大后的线框也须裁到同一范围。
    private static LayoutBox viewport(LayoutBox box) {
        int side = Math.min(box.width, box.height);
        return new LayoutBox(box.x + (box.width - side) / 2, box.y + (box.height - side) / 2, side, side);
    }

    @Override
    public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        LayoutBox area = geometry.get(node).box;
        if (event.kind == ScenePointerEvent.Kind.CANCEL) {
            cancel();
            return;
        }
        if (event.kind == ScenePointerEvent.Kind.DOWN && area.contains(event.x, event.y)) {
            LayoutBox box = viewport(area);
            boolean pan = event.shift;
            boolean pick = event.button == ScenePointerEvent.PRIMARY && !pan && editable.get() && box.contains(event.x, event.y);
            int hit = pick ? hit(box, event.preciseX, event.preciseY) : -1;
            if (hit >= 0) active.set(hit);
            grab = new Grab(event, box, this, hit, pan);
            return;
        }
        boolean up = event.kind == ScenePointerEvent.Kind.UP;
        if (grab == null || (!up && event.kind != ScenePointerEvent.Kind.MOVE)) return;
        Grab held = grab;
        if (held.corner >= 0 && !editable.get()) {
            cancel();
            return;
        }
        double px = event.preciseX - held.x, py = event.preciseY - held.y;
        if (!held.moved && Math.hypot(px, py) < 3 * unit()) {
            if (up) grab = null;
            return;
        }
        held.moved = true;
        double dx = px / held.side, dy = py / held.side;
        CaptureCamera view = held.view;
        if (held.pan) {
            camera.set(view.pan(dx, dy));
        } else if (held.corner < 0) {
            double pitch = Math.max(.18, Math.min(1.42, view.pitch + dy * Math.PI));
            camera.set(view.rotate(view.yaw - dx * Math.PI, pitch));
        } else {
            long[] delta = view.drag(dx, dy, held.height);
            move(held.start, held.corner, delta[0], delta[1], delta[2]);
        }
        if (up) {
            grab = null;
            if (held.corner >= 0) finish(held.start);
        }
    }

    @Override
    boolean cancel() {
        Grab held = grab;
        if (held == null) return false;
        grab = null;
        if (held.corner < 0) camera.set(held.view);
        else if (editable.get()) write(held.start.first, held.start.second);
        return true;
    }

    @Override
    public boolean edit(SceneNode node, SceneEditEvent event) {
        if (!focused || event.command == null) return false;
        if (event.command == SceneEditEvent.Command.ESCAPE) return cancel();
        if (grab != null || !editable.get()) return false;
        switch (event.command) {
            case UNDO:
            case REDO:
                history(event.command == SceneEditEvent.Command.REDO);
                break;
            case LEFT:
            case RIGHT:
                nudge(0, event.command == SceneEditEvent.Command.LEFT ? -1 : 1);
                break;
            case UP:
            case DOWN:
                nudge(2, event.command == SceneEditEvent.Command.UP ? -1 : 1);
                break;
            case PAGE_UP:
            case PAGE_DOWN:
                nudge(1, event.command == SceneEditEvent.Command.PAGE_UP ? 1 : -1);
                break;
            default:
                return false;
        }
        return true;
    }

    @Override
    public boolean scroll(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (grab != null) return true;
        LayoutBox box = viewport(geometry.get(node).box);
        if (!box.contains(event.x, event.y) || event.delta == 0) return false;
        int step = Integer.signum(event.delta);
        if (event.shift) {
            if (focused && editable.get()) nudge(1, step);
        } else {
            double x = (event.preciseX - box.x) / box.width - .5;
            double y = (event.preciseY - box.y) / box.height - .5;
            camera.set(camera.get().zoom(step, x, y));
        }
        return true;
    }

    @Override
    public boolean capturesAuxiliaryButton(SceneNode node, int button) {
        return button == ScenePointerEvent.MIDDLE;
    }

    @Override
    public boolean cancelCaptureOnEscape(SceneNode node) {
        return grab != null;
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return Arrays.asList(accepted, camera, active, vertical, editable, page.theme());
    }

    @Override
    public SceneSemantics semantics(SceneNode node) {
        return SceneSemantics.builder(SceneSemantics.Role.GROUP).name(text("capture_handles")).build();
    }

    private double[] point(LayoutBox box, int corner) {
        double[] p = camera.get().project(accepted.get(), corner);
        int side = Math.min(box.width, box.height);
        p[0] = box.x + box.width * .5 + p[0] * side;
        p[1] = box.y + box.height * .5 + p[1] * side;
        return p;
    }

    private int hit(LayoutBox box, double x, double y) {
        int best = -1;
        double radius = unit() * 11;
        for (int i = 0; i < 8; i++) {
            double[] p = point(box, i);
            double distance = Math.hypot(p[0] - x, p[1] - y);
            if (distance < radius || distance == radius && i == active.get()) {
                best = i;
                radius = distance;
            }
        }
        return best;
    }

    private double unit() {
        return page.theme().get().textStyle.logicalEm / 16.0;
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
        LayoutBox box = viewport(geometry.get(node).box);
        double[][] points = new double[8][];
        for (int i = 0; i < 8; i++) points[i] = point(box, i);
        int selected = editable.get() ? active.get() : -1;
        for (int i = 0; i < 8; i++) {
            for (int axis = 0; axis < 3; axis++) {
                if (CaptureCamera.high(i, axis)) continue;
                int end = i | (1 << axis);
                boolean lit = (selected == i || selected == end) && vertical.get() == (axis == 1);
                double[] a = points[i], b = points[end];
                double dx = b[0] - a[0], dy = b[1] - a[1];
                double length = Math.hypot(dx, dy);
                if (length < .5) continue;
                double k = unit() / length;
                SceneTransform border = SceneTransform.of(dx, dy, -dy * k * 3, dx * k * 3, a[0], a[1]);
                target.add(PaintCommand.path(LINE.transformed(border), box, 0x7713232f));
                double w = (lit ? 2.2 : 1.1) * k;
                SceneTransform edge = SceneTransform.of(dx, dy, -dy * w, dx * w, a[0], a[1]);
                target.add(PaintCommand.path(LINE.transformed(edge), box, lit ? AXIS[axis] : 0xcc6be8e2));
            }
        }
        if (selected < 0) return;
        for (int i = 0; i < 8; i++) {
            if (i == selected) continue;
            dot(target, box, points[i], 6, INK);
            dot(target, box, points[i], 4, 0xffe3fffc);
        }
        dot(target, box, points[selected], 9, INK);
        dot(target, box, points[selected], 7, 0xffffc44e);
        dot(target, box, points[selected], 3, INK);
    }

    private void dot(PaintPlanBuilder target, LayoutBox box, double[] p, double radius, int color) {
        double r = radius * unit();
        SceneTransform view = SceneTransform.of(r, 0, 0, r, p[0], p[1]);
        target.add(PaintCommand.path(DOT.transformed(view), box, color));
    }
}
