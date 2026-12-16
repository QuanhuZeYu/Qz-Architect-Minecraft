package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.control.SceneDragDrop;
import club.heiqi.uilib.ui.scene.control.SceneDroppable;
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
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 图和选区由工作台持有；画布只保留视口与尚未提交的手势。 */
final class GraphCanvas implements SceneControl {
    interface Actions {
        void select(int id);
        void move(int id, int x, int y);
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
    private final Actions actions;
    private final ReadableSignal<ModelGraph> graph;
    private final ReadableSignal<Integer> selected;
    private final ReadableSignal<Boolean> busy;
    private final ReadableSignal<GraphCanvasPaint> drawing;
    private final Signal<Camera> camera;
    private final Signal<Boolean> overview;
    private final Signal<Hit> pending;
    private final Signal<Drag> drag;
    private ReadableSignal<SceneDragDrop.Snapshot<Integer>> variable;
    private LayoutBox canvasBox;

    static SceneNode create(ScenePageContext page, GraphDraft draft, ReadableSignal<Boolean> busy, Actions actions,
        GraphVariables variables) {
        SceneAppearance ui = new SceneAppearance(page, page.theme());
        GraphCanvas canvas = new GraphCanvas(page, draft, busy, actions, ui);
        canvas.variable = variables.drag.snapshot();
        variables.canvas(canvas);
        SceneNode bar = SceneAppearance.row(4);
        bar.add(ui.ellipsis(() -> ToolText.trackedText("graph_canvas_hint"), .9f, true)
            .size(Size.fill(1), Size.natural()));
        bar.add(ui.action(() -> ToolText.trackedText(draft.darkCanvas.get() ? "graph_canvas_light" : "graph_canvas_dark"),
            null, () -> draft.darkCanvas.set(!draft.darkCanvas.get()), SceneAppearance.Role.GHOST));
        bar.add(ui.action(() -> ToolText.trackedText("graph_fit"), null, canvas::fit, SceneAppearance.Role.OUTLINE));
        SceneNode surface = new SceneNode().size(Size.fill(1), Size.fill(1)).clip(true).control(canvas)
            .clickFocus(true).focusable(true).onEscape(canvas::cancel);
        SceneNode target = SceneDroppable.create(page, variables.drag, GraphVariables.CANVAS, surface);
        return PanelStyle.full(PanelStyle.column()).own(ui.scope).add(target.size(Size.fill(1), Size.fill(1))).add(bar);
    }

    private GraphCanvas(ScenePageContext page, GraphDraft draft,
        ReadableSignal<Boolean> busy, Actions actions, SceneAppearance ui) {
        this.graph = draft.graph;
        this.selected = draft.selected;
        this.busy = busy;
        this.actions = actions;
        camera = page.domain().signal(null);
        overview = page.domain().signal(false);
        pending = page.domain().signal(null);
        drag = page.domain().signal(null);
        drawing = page.domain().computed(page.scope(),
            () -> new GraphCanvasPaint(graph.get(), actions, ui.colors.get(), draft.darkCanvas.get()));
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return Arrays.asList(drawing, selected, camera, overview, pending, drag, busy, variable);
    }

    @Override
    public SceneSemantics semantics(SceneNode node) {
        return SceneSemantics.builder(SceneSemantics.Role.GROUP).name(ToolText.trackedText("graph_nodes"))
            .description(ToolText.trackedText("graph_canvas_hint")).value(actions.title(current())).build();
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

    private void fit() {
        cancel();
        overview.set(true);
        camera.set(null);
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
        if (drag.get() == null) {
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
    public void captureLost(SceneNode node) {
        cancel();
    }

    @Override
    public boolean cancelCaptureOnEscape(SceneNode node) {
        return drag.get() != null;
    }

    private boolean cancel() {
        boolean active = pending.get() != null || drag.get() != null;
        pending.set(null);
        drag.set(null);
        return active;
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

    static final class Drag {
        final Hit start;
        final double x, y, dx, dy;

        Drag(Hit start, double x, double y, double dx, double dy) {
            this.start = start;
            this.x = x;
            this.y = y;
            this.dx = dx;
            this.dy = dy;
        }

        boolean moves(Node node) {
            return start != null && start.node == node && start.part == Part.BODY;
        }
    }

    @Override
    public void pointer(SceneNode node, ScenePointerEvent event, SceneGeometryView geometry) {
        LayoutBox box = geometry.get(node).box;
        Camera view = view(box);
        SceneTransform inverse = view.transform(box).inverse();
        double x = inverse.x(event.x, event.y);
        double y = inverse.y(event.x, event.y);
        Drag hold = drag.get();
        if (event.kind == ScenePointerEvent.Kind.DOWN) {
            Hit start = hit(x, y);
            if (start != null && busy.get()) {
                cancel();
                return;
            }
            drag.set(new Drag(start, x, y, 0, 0));
            return;
        }
        if (hold == null) {
            return;
        }
        boolean release = event.kind == ScenePointerEvent.Kind.UP;
        if (release) {
            drag.set(null);
        }
        Hit start = hold.start;
        if (start == null) {
            double dx = hold.dx + x - hold.x;
            double dy = hold.dy + y - hold.y;
            if (x != hold.x || y != hold.y) {
                camera.set(new Camera(view.x + hold.x - x, view.y + hold.y - y, view.scale, current()));
            }
            // 点连可跨视口：平移后保留起点，单击空白才取消。
            if (release && Math.hypot(dx, dy) * view.scale < 3) {
                pending.set(null);
            } else if (!release) {
                drag.set(new Drag(null, hold.x, hold.y, dx, dy));
            }
        } else if (busy.get() || !graph.get().operations.contains(start.node)) {
            cancel();
        } else if (!release) {
            drag.set(new Drag(start, hold.x, hold.y, x - hold.x, y - hold.y));
        } else if (box.contains(event.x, event.y)) {
            release(view, start, hit(x, y), x - hold.x, y - hold.y);
        } else {
            pending.set(null);
        }
    }

    private void release(Camera view, Hit start, Hit end, double dx, double dy) {
        Hit previous = activePort();
        pending.set(null);
        if (start.part == Part.BODY) {
            camera.set(view);
            actions.select(start.node.id);
            if (Math.hypot(dx, dy) * view.scale >= 3) {
                actions.move(start.node.id, (int) Math.round(start.node.x + dx), (int) Math.round(start.node.y + dy));
            }
        } else if (start.part == Part.CLEAR) {
            if (start.same(end)) {
                actions.disconnect(start.node.id, start.socket().key);
            }
        } else if (end != null && end.port()) {
            Hit first = start.same(end) ? previous : start;
            if (first == null || first.part == end.part) {
                if (!end.same(first)) {
                    pending.set(end);
                }
                return;
            }
            Hit input = first.part == Part.INPUT ? first : end;
            Hit output = first.part == Part.OUTPUT ? first : end;
            actions.connect(output.node.id, input.node.id, input.socket().key);
        }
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
        if (busy.get() || drag.get() != null) {
            return false;
        }
        boolean next = event.command == SceneEditEvent.Command.RIGHT || event.command == SceneEditEvent.Command.DOWN;
        if (!next && event.command != SceneEditEvent.Command.LEFT && event.command != SceneEditEvent.Command.UP) {
            return false;
        }
        List<Node> nodes = graph.get().operations;
        int index = Math.floorMod(nodes.indexOf(current()) + (next ? 1 : -1), nodes.size());
        cancel();
        actions.select(nodes.get(index).id);
        return true;
    }

    @Override
    public void preparePaint(SceneNode node, SceneGeometryView geometry, SceneTextMeasurer text, long revision) {
        GraphCanvasPaint paint = drawing.get();
        LayoutBox box = geometry.get(node).box;
        canvasBox = box;
        paint.prepare(text, revision, box, view(box).transform(box), current(), drag.get(), activePort());
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder target) {
        drawing.get().paint(target);
    }
}
