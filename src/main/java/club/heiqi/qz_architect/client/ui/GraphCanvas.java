package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import club.heiqi.qz_architect.client.ui.GraphGesture.Frame;
import club.heiqi.qz_architect.client.ui.GraphGesture.Mode;

import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.control.SceneDragDrop;
import club.heiqi.uilib.ui.scene.control.SceneDroppable;
import club.heiqi.uilib.ui.scene.geometry.SceneTransform;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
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
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 图和选区由工作台持有；画布只保留视口与尚未提交的手势。 */
final class GraphCanvas implements SceneControl {
    interface Actions extends PanelText {
        void select(int id, Set<Integer> ids, int dx, int dy);
        void search(boolean add);
        void history(boolean redo);
        void invalidLink();
        void connect(int source, int target, String input);
        void disconnect(int target, String input);
        void read(int variable, int x, int y);
        void invalidVariable();
        String portValue(Node node, Socket socket);
        String title(Node node);
        String port(Node node, Socket socket);
    }

    static final int WIDTH = 180;
    static final int HEADER = 36;
    static final int ROW = 26;
    static final int OUTPUT_Y = HEADER / 2;
    static final int CLEAR_X = WIDTH - 18;
    private static final int MARGIN = 16;
    private static final int HIT = 12;
    final SceneNode root, surface;
    private final ScenePageContext page;
    private final GraphDraft draft;
    private final Actions actions;
    private final ReadableSignal<ModelGraph> graph;
    private final ReadableSignal<Integer> selected;
    private final ReadableSignal<Boolean> busy;
    private final ReadableSignal<Integer> opacity;
    private final ReadableSignal<GraphCanvasPaint> drawing;
    private final Signal<Camera> camera;
    private final Signal<Boolean> overview, boxTool, snapping;
    private final Signal<Hit> pending, hover;
    private final Signal<Frame> drag;
    private final ReadableSignal<SceneDragDrop.Snapshot<Integer>> variable;
    private LayoutBox canvasBox;
    private double mouseX, mouseY;
    private boolean inside;

    GraphCanvas(ScenePageContext page, GraphDraft draft, ReadableSignal<Boolean> busy, Actions actions,
        GraphVariables variables, ReadableSignal<Integer> opacity) {
        this.opacity = opacity;
        this.page = page;
        this.draft = draft;
        this.graph = draft.graph;
        this.selected = draft.selected;
        this.busy = busy;
        this.actions = actions;
        SceneAppearance ui = new SceneAppearance(page, page.theme());
        variable = variables.drag.snapshot();
        variables.canvas(this);
        camera = page.domain().signal(null);
        overview = page.domain().signal(false);
        boxTool = page.domain().signal(false);
        snapping = page.domain().signal(true);
        pending = page.domain().signal(null);
        hover = page.domain().signal(null);
        drag = page.domain().signal(null);
        drawing = page.domain().computed(page.scope(), () -> new GraphCanvasPaint(graph.get(), actions, ui.colors.get()));
        surface = new SceneNode().size(Size.fill(1), Size.fill(1)).clip(true).control(this)
            .bind(PanelStyle.viewportClip(page))
            .clickFocus(true).focusable(true).onEscape(this::cancel)
            .bind(NodeBinding.hoverWithin(0, (node, value) -> {
                inside = value;
                if (!value) hover.set(null);
            }))
            .bind(shortcuts());
        SceneNode target = SceneDroppable.create(page, variables.drag, GraphVariables.CANVAS, surface);
        SceneNode bar = SceneAppearance.row(2);
        bar.add(EditorTool.BOX.button(page, ui, actions, command(this::toggleBox), boxTool));
        bar.add(EditorTool.ALL.button(page, ui, actions, command(this::selectAll), () -> false));
        bar.add(EditorTool.SNAP.button(page, ui, actions, command(() -> snapping.set(!snapping.get())), snapping));
        bar.add(new SceneNode().size(Size.fixed(6), Size.natural()));
        bar.add(ui.ellipsis(this::hint, .9f, true).size(Size.fill(1), Size.natural()));
        bar.add(EditorTool.FRAME.button(page, ui, actions, command(this::frameSelection), () -> false));
        bar.add(EditorTool.FIT.button(page, ui, actions, command(this::fit), () -> false));
        root = PanelStyle.full(PanelStyle.column()).gap(2).own(ui.scope)
            .add(target.size(Size.fill(1), Size.fill(1)))
            .add(ui.card(bar, PanelSurface.toolbarBackground(ui, opacity), () -> 0));
    }

    private SceneCommand command(Runnable action) {
        return SceneCommand.of(() -> !busy.get() && drag.get() == null, action);
    }

    private NodeBinding shortcuts() {
        return NodeBinding.shortcuts(SceneShortcut.Scope.PAGE,
            SceneShortcut.of(SceneKey.B, command(this::toggleBox)),
            SceneShortcut.of(SceneKey.A, command(this::selectAll)),
            SceneShortcut.of(SceneKey.G, command(this::grab)),
            SceneShortcut.of(SceneKey.PERIOD, command(this::frameSelection)),
            SceneShortcut.of(SceneKey.HOME, command(this::fit)),
            SceneShortcut.of(SceneKey.A, command(() -> actions.search(true)), SceneShortcut.Modifier.SHIFT),
            SceneShortcut.primary(SceneKey.F, command(() -> actions.search(false))),
            SceneShortcut.primary(SceneKey.Z, command(() -> actions.history(false))),
            SceneShortcut.primaryShift(SceneKey.Z, command(() -> actions.history(true))),
            SceneShortcut.primary(SceneKey.Y, command(() -> actions.history(true))));
    }

    private String hint() {
        Frame current = drag.get();
        Hit source = activePort();
        if (source != null) {
            Hit target = current != null ? current.target : hover.get();
            if (target == null || source.same(target)) return actions.text("graph_link_hint");
            if (!source.compatible(target)) return actions.text("graph_link_invalid");
            Hit input = source.part == Part.INPUT ? source : target;
            return actions.text(input.linked() ? "graph_link_replace" : "graph_link_ready", actions.port(input.node, input.socket()));
        }
        if (current != null) {
            switch (current.gesture.mode) {
                case MOVE:
                    return actions.text("graph_moving", current.ids.size(), Math.round(current.dx), Math.round(current.dy));
                case BOX:
                    return actions.text("graph_marked", current.ids.size());
                case CLEAR:
                    return actions.text("graph_unlink_hint");
                default:
                    break;
            }
        }
        if (boxTool.get()) return actions.text("graph_box_hint");
        Hit hit = hover.get();
        if (hit != null) {
            if (hit.part == Part.CLEAR) return actions.text("graph_unlink_hint");
            if (hit.port()) return actions.text("graph_port_hint");
        }
        int count = draft.selection.get().size();
        if (count > 1) return actions.text("graph_selection_hint", count);
        Camera view = camera.get();
        String scale = view == null ? "" : Math.round(view.scale * 100) + "%   ";
        return scale + actions.text(hit == null ? "graph_canvas_hint" : "graph_node_hint");
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return Arrays.asList(drawing, selected, draft.selection, hover, camera, overview, pending, drag, busy, variable, opacity);
    }

    @Override
    public SceneSemantics semantics(SceneNode node) {
        return SceneSemantics.builder(SceneSemantics.Role.GROUP).name(actions.text("graph_nodes"))
            .description(actions.text("graph_canvas_hint")).value(actions.title(current())).build();
    }

    @Override
    public MeasuredSize measure(SceneNode node, Constraints constraints, SceneTextMeasurer text) {
        return new MeasuredSize(0, 0);
    }

    @Override
    public ChildPlacements arrange(SceneNode node, LayoutBox box, SceneChildMeasurer children) {
        return new ChildPlacements(Collections.emptyList());
    }

    static int height(Node node) {
        return HEADER + ROW * node.sockets().size() + 6;
    }

    static int inputY(int index) {
        return HEADER + ROW * index + ROW / 2;
    }

    private Node current() {
        return graph.get().node(selected.get());
    }

    void resetView() {
        cancel();
        overview.set(false);
        camera.set(null);
    }

    private void fit() {
        resetView();
        overview.set(true);
    }

    void frameSelection() {
        cancel();
        if (canvasBox == null) return;
        double left = Double.POSITIVE_INFINITY;
        double top = Double.POSITIVE_INFINITY;
        double right = Double.NEGATIVE_INFINITY;
        double bottom = Double.NEGATIVE_INFINITY;
        for (Node node : graph.get().operations) {
            if (!draft.selection.get().contains(node.id)) continue;
            left = Math.min(left, node.x);
            top = Math.min(top, node.y);
            right = Math.max(right, (double) node.x + WIDTH);
            bottom = Math.max(bottom, (double) node.y + height(node));
        }
        double scale = Math.min(1.35, scale(canvasBox, right - left + 40, bottom - top + 40));
        camera.set(new Camera((left + right) * .5, (top + bottom) * .5, scale, current()));
    }

    private void toggleBox() {
        boolean enabled = !boxTool.get();
        cancel();
        boxTool.set(enabled);
        if (enabled) page.runtime().focusRouter().request(page.runtime().captureMount(surface));
    }

    private void selectAll() {
        cancel();
        Set<Integer> ids = new LinkedHashSet<>();
        for (Node node : graph.get().operations) ids.add(node.id);
        actions.select(selected.get(), ids, 0, 0);
    }

    private void grab() {
        if (canvasBox == null || !inside) return;
        cancel();
        page.runtime().focusRouter().request(page.runtime().captureMount(surface));
        Camera view = view(canvasBox);
        SceneTransform inverse = view.transform(canvasBox).inverse();
        double x = inverse.x(mouseX, mouseY);
        double y = inverse.y(mouseX, mouseY);
        GraphGesture gesture = new GraphGesture(draft, view, new Hit(current(), Part.BODY, -1), x, y, false, false, true);
        drag.set(gesture.new Frame(x, y, null, false));
    }

    /** 手动视口围绕逻辑中心缩放。选区移出画面时才跟随，平移时允许查看其他区域。 */
    static final class Camera {
        final double x, y, scale;
        final int id, left, top;

        Camera(double x, double y, double scale, Node focus) {
            this.x = x;
            this.y = y;
            this.scale = scale;
            id = focus.id;
            left = focus.x;
            top = focus.y;
        }

        SceneTransform transform(LayoutBox box) {
            return SceneTransform.of(scale, 0, 0, scale, box.x + box.width * .5 - x * scale,
                box.y + box.height * .5 - y * scale);
        }
    }

    private Camera view(LayoutBox box) {
        Camera last = camera.get();
        Node focus = current();
        if (last == null) {
            return drawing.get().fit(box, focus, overview.get());
        }
        if (last.id == focus.id && last.left == focus.x && last.top == focus.y) {
            return last;
        }
        double x = focus.x + WIDTH * .5;
        double y = focus.y + height(focus) * .5;
        if ((Math.abs(x - last.x) + WIDTH * .5) * last.scale > box.width * .5 - MARGIN
            || (Math.abs(y - last.y) + height(focus) * .5) * last.scale > box.height * .5 - MARGIN) {
            return new Camera(x, y, Math.min(last.scale, scale(box, WIDTH, height(focus))), focus);
        }
        return last;
    }

    static double scale(LayoutBox box, double width, double height) {
        return Math.min(Math.max(1, box.width - 2 * MARGIN) / width, Math.max(1, box.height - 2 * MARGIN) / height);
    }

    @Override
    public boolean scrollableContent() {
        return true;
    }

    @Override
    public boolean scroll(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (drag.get() == null && event.delta != 0) {
            hover.set(null);
            LayoutBox box = geometry.get(node).box;
            Camera old = view(box);
            double step = event.delta > 0 ? 1.2 : 1 / 1.2;
            double scale = Math.min(4, Math.max(Math.min(.2, old.scale), old.scale * step));
            double delta = 1 / old.scale - 1 / scale;
            camera.set(new Camera(old.x + (event.x - box.x - box.width * .5) * delta,
                old.y + (event.y - box.y - box.height * .5) * delta, scale, current()));
        }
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
    public boolean capturesAuxiliaryButton(SceneNode node, int button) {
        return button == ScenePointerEvent.MIDDLE;
    }

    @Override
    public boolean tracksHover() {
        return true;
    }

    @Override
    public void pointerHover(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        mouseX = event.preciseX;
        mouseY = event.preciseY;
        Frame current = drag.get();
        if (current != null && current.gesture.keyboard) {
            pointer(node, event, geometry);
            return;
        }
        LayoutBox box = geometry.get(node).box;
        SceneTransform inverse = view(box).transform(box).inverse();
        Hit next = target(inverse.x(mouseX, mouseY), inverse.y(mouseX, mouseY), activePort());
        if (next == null || !next.same(hover.get())) hover.set(next);
    }

    @Override
    public void focusChanged(SceneNode node, boolean focused, boolean eligible) {
        if (!focused) cancel();
    }

    @Override
    public void captureLost(SceneNode node) {
        cancel();
    }

    @Override
    public boolean cancelCaptureOnEscape(SceneNode node) {
        return drag.get() != null;
    }

    boolean cancel() {
        Frame active = drag.get();
        boolean handled = pending.get() != null || active != null || boxTool.get();
        if (active != null && active.gesture.mode == Mode.PAN) camera.set(active.gesture.view);
        pending.set(null);
        drag.set(null);
        hover.set(null);
        boxTool.set(false);
        return handled;
    }

    enum Part { BODY, INPUT, OUTPUT, CLEAR }

    static final class Hit {
        final Node node;
        final Part part;
        final int index;

        Hit(Node node, Part part, int index) {
            this.node = node;
            this.part = part;
            this.index = index;
        }

        Socket socket() {
            return node.sockets().get(index);
        }

        boolean port() {
            return part == Part.INPUT || part == Part.OUTPUT;
        }

        boolean compatible(Hit other) {
            if (other == null || !port() || !other.port() || part == other.part || node == other.node) return false;
            return part == Part.INPUT ? socket().kind == other.node.kind() : node.kind() == other.socket().kind;
        }

        boolean linked() {
            return part == Part.INPUT && node.inputs.containsKey(socket().key);
        }

        boolean same(Hit other) {
            return other != null && node == other.node && part == other.part && index == other.index;
        }
    }

    private Hit hit(Node node, double x, double y) {
        double dx = x - node.x;
        double dy = y - node.y;
        if (Math.abs(dx - WIDTH) <= HIT && Math.abs(dy - OUTPUT_Y) <= HIT) {
            return new Hit(node, Part.OUTPUT, -1);
        }
        int row = (int) Math.floor((dy - HEADER) / ROW);
        if (!node.op.readsVariable() && row >= 0 && row < node.sockets().size()) {
            if (Math.abs(dx) <= HIT) {
                return new Hit(node, Part.INPUT, row);
            }
            Integer source = node.inputs.get(node.sockets().get(row).key);
            if (source != null && Math.abs(dx - CLEAR_X) <= HIT && !graph.get().node(source).op.variable()
                && graph.get().node(source).op != ModelOp.BLOCK_VALUE) {
                return new Hit(node, Part.CLEAR, row);
            }
        }
        if (dx >= 0 && dx <= WIDTH && dy >= 0 && dy <= height(node)) {
            return new Hit(node, Part.BODY, -1);
        }
        return null;
    }

    private Hit hit(double x, double y) {
        Node focus = current();
        Hit result = hit(focus, x, y);
        List<Node> nodes = graph.get().operations;
        for (int i = nodes.size() - 1; result == null && i >= 0; i--) {
            Node node = nodes.get(i);
            if (node != focus) {
                result = hit(node, x, y);
            }
        }
        return result;
    }

    /** 输出拖到输入整行即可连接，从输入反向拖到标题也可连接。 */
    private Hit target(double x, double y, Hit source) {
        Hit hit = hit(x, y);
        if (source == null || hit == null || hit.node == source.node || hit.port()) return hit;
        Node node = hit.node;
        int row = (int) Math.floor((y - node.y - HEADER) / ROW);
        if (source.part == Part.OUTPUT && !node.op.readsVariable() && row >= 0 && row < node.sockets().size()) {
            return new Hit(node, Part.INPUT, row);
        }
        if (source.part == Part.INPUT && row < 0) return new Hit(node, Part.OUTPUT, -1);
        return hit;
    }

    @Override
    public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        if (event.kind == ScenePointerEvent.Kind.CANCEL) {
            cancel();
            return;
        }
        LayoutBox box = geometry.get(node).box;
        mouseX = event.preciseX;
        mouseY = event.preciseY;
        Frame hold = drag.get();
        Camera view = hold == null ? view(box) : hold.gesture.view;
        SceneTransform inverse = view.transform(box).inverse();
        double x = inverse.x(mouseX, mouseY);
        double y = inverse.y(mouseX, mouseY);
        if (event.kind == ScenePointerEvent.Kind.DOWN) {
            if (hold != null && hold.gesture.keyboard) {
                if (event.button == ScenePointerEvent.PRIMARY) commit(hold);
                else cancel();
                return;
            }
            boolean pan = event.button == ScenePointerEvent.MIDDLE;
            Hit start = pan || boxTool.get() ? null : target(x, y, activePort());
            boolean boxSelect = !pan && (boxTool.get() || start == null && event.shift);
            if ((start != null || boxSelect) && busy.get()) {
                cancel();
                return;
            }
            if (!pan && (start != null && !start.port() || boxSelect)) pending.set(null);
            GraphGesture gesture = new GraphGesture(draft, view, start, x, y, boxSelect, event.shift, false);
            drag.set(gesture.new Frame(x, y, null, false));
            hover.set(null);
            return;
        }
        if (hold == null) return;
        GraphGesture gesture = hold.gesture;
        if (gesture.graph != graph.get() || busy.get() && gesture.mode != Mode.PAN) {
            cancel();
            return;
        }
        boolean inside = box.contains(event.x, event.y);
        boolean release = event.kind == ScenePointerEvent.Kind.UP;
        Hit end = null;
        if (inside && (gesture.mode == Mode.LINK || gesture.mode == Mode.CLEAR)) {
            end = target(x, y, gesture.mode == Mode.LINK ? gesture.start : null);
        }
        Frame frame = gesture.new Frame(x, y, end, snapping.get() != event.primary);
        if (gesture.mode == Mode.PAN && frame.moved) {
            camera.set(new Camera(view.x - frame.dx, view.y - frame.dy, view.scale, current()));
        }
        if (!release) {
            drag.set(frame);
            return;
        }
        drag.set(null);
        if (gesture.mode == Mode.PAN) {
            if (!frame.moved && event.button == ScenePointerEvent.PRIMARY) {
                pending.set(null);
                int id = selected.get();
                if (draft.selection.get().size() > 1) actions.select(id, Collections.singleton(id), 0, 0);
            }
        } else if (gesture.mode == Mode.BOX) {
            boxTool.set(false);
            if (frame.moved && !frame.ids.isEmpty()) commit(frame);
        } else if (!inside) {
            pending.set(null);
        } else if (gesture.mode == Mode.MOVE) {
            commit(frame);
        } else if (gesture.mode == Mode.CLEAR) {
            if (gesture.start.same(end)) actions.disconnect(gesture.start.node.id, gesture.start.socket().key);
        } else {
            link(gesture.start, end, frame.moved);
        }
    }

    private void commit(Frame frame) {
        drag.set(null);
        if (frame.gesture.graph != graph.get() || busy.get()) return;
        int focus = frame.focus(selected.get());
        boolean move = frame.gesture.mode == Mode.MOVE;
        int dx = move ? (int) frame.dx : 0;
        int dy = move ? (int) frame.dy : 0;
        // 多选中的节点可以直接拖动整组，原地松开才收为单选。
        boolean single = move && !frame.moved && !frame.gesture.extend && !frame.gesture.keyboard;
        actions.select(focus, single ? Collections.singleton(focus) : frame.ids, dx, dy);
        Camera view = frame.gesture.view;
        camera.set(new Camera(view.x, view.y, view.scale, current()));
    }

    private void link(Hit start, Hit end, boolean moved) {
        Hit previous = activePort();
        pending.set(null);
        // 点连的第二次按下可以在整行发生，释放时仍以原始起点裁决。
        if (!moved && previous != null && (end == null || !end.port())) end = start;
        if (end == null || !end.port()) return;
        Hit first = start.same(end) ? previous : start;
        if (first == null || first.part == end.part) {
            if (!end.same(first) && !moved) pending.set(end);
            return;
        }
        if (!first.compatible(end)) {
            if (!moved) pending.set(first);
            actions.invalidLink();
            return;
        }
        Hit input = first.part == Part.INPUT ? first : end;
        Hit output = first.part == Part.OUTPUT ? first : end;
        actions.connect(output.node.id, input.node.id, input.socket().key);
    }

    // 用屏幕上最后绘制的同一视口换算落点，缩放或平移后仍允许拖到整行输入。
    void drop(int id, int x, int y) {
        LayoutBox box = canvasBox;
        if (box == null || busy.get() || !box.contains(x, y)) return;
        SceneTransform inverse = view(box).transform(box).inverse();
        double worldX = inverse.x(x, y);
        double worldY = inverse.y(x, y);
        Hit destination = hit(worldX, worldY);
        if (destination == null) {
            actions.read(id, (int) Math.round(worldX - WIDTH / 2.0), (int) Math.round(worldY - OUTPUT_Y));
            return;
        }
        Hit port = variablePort(box, id, x, y);
        if (port == null) actions.invalidVariable();
        else actions.connect(id, port.node.id, port.socket().key);
    }

    private Hit variablePort(LayoutBox box, int id, int x, int y) {
        SceneTransform inverse = view(box).transform(box).inverse();
        double worldY = inverse.y(x, y);
        Hit destination = hit(inverse.x(x, y), worldY);
        if (destination == null) return null;
        Node node = destination.node;
        int row = (int) Math.floor((worldY - node.y - HEADER) / ROW);
        if (node.op.readsVariable() || row < 0 || row >= node.sockets().size()) return null;
        if (graph.get().node(id).kind() != node.sockets().get(row).kind) return null;
        return new Hit(node, Part.INPUT, row);
    }

    private Hit activePort() {
        SceneDragDrop.Snapshot<Integer> value = variable.get();
        if (value.active && value.target != null && canvasBox != null) {
            return variablePort(canvasBox, value.source, value.x, value.y);
        }
        Frame frame = drag.get();
        if (frame != null && frame.gesture.mode == Mode.LINK) return frame.gesture.start;
        Hit hit = pending.get();
        return hit != null && !busy.get() && graph.get().operations.contains(hit.node) ? hit : null;
    }

    @Override
    public boolean edit(SceneNode node, SceneEditEvent event) {
        if (event.command == SceneEditEvent.Command.HOME) {
            fit();
            return true;
        }
        if (event.command == SceneEditEvent.Command.ESCAPE) {
            return cancel();
        }
        if (busy.get()) return false;
        if (drag.get() != null) {
            if (drag.get().gesture.keyboard && event.command == SceneEditEvent.Command.CONFIRM) {
                commit(drag.get());
                return true;
            }
            return false;
        }
        if (event.command == SceneEditEvent.Command.UNDO || event.command == SceneEditEvent.Command.REDO) {
            actions.history(event.command == SceneEditEvent.Command.REDO);
            return true;
        }
        if (event.command == SceneEditEvent.Command.SELECT_ALL) {
            selectAll();
            return true;
        }
        boolean next = event.command == SceneEditEvent.Command.RIGHT || event.command == SceneEditEvent.Command.DOWN;
        if (!next && event.command != SceneEditEvent.Command.LEFT && event.command != SceneEditEvent.Command.UP) {
            return false;
        }
        List<Node> nodes = graph.get().operations;
        int index = Math.floorMod(nodes.indexOf(current()) + (next ? 1 : -1), nodes.size());
        cancel();
        int id = nodes.get(index).id;
        actions.select(id, Collections.singleton(id), 0, 0);
        return true;
    }

    @Override
    public void preparePaint(SceneNode node, SceneGeometryView geometry, SceneTextMeasurer text, long revision) {
        GraphCanvasPaint paint = drawing.get();
        LayoutBox box = geometry.get(node).box;
        canvasBox = box;
        paint.prepare(text, revision, box, view(box).transform(box), current(), draft.selection.get(),
            drag.get(), activePort(), hover.get(), opacity.get());
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
        drawing.get().paint(target);
    }
}
