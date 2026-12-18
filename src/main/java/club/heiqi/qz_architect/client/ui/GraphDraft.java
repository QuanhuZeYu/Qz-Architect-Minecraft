package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import club.heiqi.qz_architect.core.model.Bounds;
import club.heiqi.qz_architect.core.model.ModelCurve;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelSite;
import club.heiqi.qz_architect.core.model.ModelSurface;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;

/** 即使暂时回到世界布点，仍保留同一份图、选中项与编辑历史。 */
final class GraphDraft {
    static final String PRESERVE = club.heiqi.qz_architect.content.BuiltinContentSemantics.PRESERVE;

    static boolean transparent(String identity) {
        return "minecraft:air".equals(identity) || PRESERVE.equals(identity);
    }

    private static final int HISTORY = 48;
    private final ModelParameters site;
    final Signal<Boolean> evaluatedArc;
    final Signal<ModelGraph> graph;
    private final Signal<ModelGraph> adjustment;
    final Signal<Boolean> dynamic;
    final Signal<ModelSurface> surface;
    final Signal<String> surfaceProblem;
    final Signal<Integer> selected;
    final Signal<Set<Integer>> selection;
    final Signal<Boolean> undoable, redoable;
    final SceneEditState name;
    final List<Path> archives = new ArrayList<>();
    private final Deque<ModelGraph> past = new ArrayDeque<>();
    private final Deque<ModelGraph> future = new ArrayDeque<>();
    private Object editing;
    int cornerX, cornerZ;
    boolean parameters;
    boolean showPoints;
    boolean variant;

    GraphDraft(ReactiveDomain domain, ModelGraph initial, String title, ModelParameters site) {
        this.site = site;
        evaluatedArc = domain.signal(null);
        graph = domain.signal(initial);
        adjustment = domain.signal(null);
        dynamic = domain.signal(true);
        surface = domain.signal(null);
        surfaceProblem = domain.signal("");
        selected = domain.signal(focus(initial));
        selection = domain.signal(Collections.singleton(selected.get()));
        name = new SceneEditState(domain, title);
        undoable = domain.signal(false);
        redoable = domain.signal(false);
    }

    static int focus(ModelGraph graph) {
        for (Node node : graph.nodes) {
            if (node.op == ModelOp.BLUEPRINT && node.card == null) return node.id;
        }
        return graph.operations.get(0).id;
    }

    static List<long[]> relative(ModelParameters model) {
        return relative(model.points.get(), model.start);
    }

    static List<long[]> relative(List<long[]> points, long[] start) {
        List<long[]> result = new ArrayList<>(points.size());
        for (long[] point : points) {
            result.add(new long[] { point[0] - start[0], point[1] - start[1], point[2] - start[2] });
        }
        return result;
    }

    boolean sharedEndpoints() {
        ModelSite inputs = graph.get().site();
        return (inputs.path || inputs.points) && inputs.usesEndpoints();
    }

    // 与现场取样相同，组合图从同一序列的末点读取范围；独立对角只供单独使用选区的图。
    int dx() {
        return sharedEndpoints() ? extent(0) : cornerX;
    }

    int dz() {
        return sharedEndpoints() ? extent(2) : cornerZ;
    }

    private int extent(int axis) {
        List<long[]> points = site.points.get();
        if (points.isEmpty()) return 0;
        return Math.toIntExact(points.get(points.size() - 1)[axis] - site.start[axis]);
    }

    void sampleSurface() {
        try {
            surface.set(SurfaceSample.read(site.start, dx(), dz()));
            surfaceProblem.set("");
        } catch (IllegalArgumentException unavailable) {
            surface.set(null);
            surfaceProblem.set(unavailable.getMessage());
        }
    }

    List<Path> dependencies() {
        return new ArrayList<>(archives);
    }

    Node current() {
        return graph.get().node(selected.get());
    }

    Node pathNode() {
        ModelGraph model = graph.get();
        Node path = model.pathNode();
        return path != null && model.nodes.contains(path) ? path : null;
    }

    ModelCurve.Form pathForm() {
        // 连线和组覆盖可能改变路径约束。图尚未求值成功时仍允许按未接线的形式补点。
        Boolean arc = evaluatedArc.get();
        if (Boolean.TRUE.equals(arc)) return ModelCurve.Form.ARC;
        Node path = graph.get().pathNode();
        if (path == null || path.inputs.containsKey("curve")) return ModelCurve.Form.POLYLINE;
        ModelCurve.Form form = PathControls.form(path.value("curve"));
        return form == ModelCurve.Form.ARC && arc != null ? ModelCurve.Form.POLYLINE : form;
    }

    /** 拖动中的参数只给求值器预览，松开时写入正式图和一次历史。 */
    ModelGraph evaluationGraph() {
        ModelGraph temporary = adjustment.get();
        return temporary == null ? graph.get() : temporary;
    }

    void adjust(IntegerDrag.Phase phase, java.util.function.Supplier<ModelGraph> next) {
        if (phase == IntegerDrag.Phase.PREVIEW) {
            adjustment.set(next.get());
            return;
        }
        adjustment.set(null);
        if (phase == IntegerDrag.Phase.COMMIT) change(next.get(), selected.get());
    }

    void change(ModelGraph next, int focus) {
        change(next, focus, null);
    }

    /** 属性面板始终对应选区中的活动节点。选区只保存可见操作，不包含变量定义与内部材料值。 */
    void select(int focus, Set<Integer> ids) {
        selected.set(focus);
        Set<Integer> next = new LinkedHashSet<>(ids);
        next.add(focus);
        selection.set(Collections.unmodifiableSet(next));
    }

    void translate(int focus, Set<Integer> ids, int dx, int dy) {
        if (dx != 0 || dy != 0) {
            ModelGraph previous = graph.get();
            List<Node> nodes = new ArrayList<>(previous.nodes.size());
            for (Node node : previous.nodes) {
                nodes.add(ids.contains(node.id) ? node.at(Math.addExact(node.x, dx), Math.addExact(node.y, dy)) : node);
            }
            change(new ModelGraph(nodes, previous.output, previous.exposed), focus);
        }
        select(focus, ids);
    }

    void edit(Node node, String key) {
        change(graph.get().with(node), selected.get(), node.id + ":" + key);
    }

    void endEdit(Object key) {
        if (editing == key) editing = null;
    }

    void change(ModelGraph next, int focus, Object key) {
        if (key == null || !key.equals(editing)) {
            if (past.size() == HISTORY) past.removeFirst();
            past.addLast(graph.get());
        }
        editing = key;
        future.clear();
        show(next, focus);
    }

    void history(boolean redo) {
        Deque<ModelGraph> source = redo ? future : past;
        Deque<ModelGraph> target = redo ? past : future;
        if (source.isEmpty()) return;
        editing = null;
        target.addLast(graph.get());
        ModelGraph next = source.removeLast();
        int id = selected.get();
        boolean present = false;
        for (Node node : next.operations) {
            if (node.id == id) present = true;
        }
        show(next, present ? id : next.output);
    }

    private void show(ModelGraph next, int focus) {
        adjustment.set(null);
        Set<Integer> keep = new LinkedHashSet<>();
        if (selection.get().contains(focus)) {
            for (Node node : next.operations) {
                if (selection.get().contains(node.id)) keep.add(node.id);
            }
        }
        graph.set(next);
        select(focus, keep);
        undoable.set(!past.isEmpty());
        redoable.set(!future.isEmpty());
    }

    static boolean fits(Bounds bounds, long[] start, int height) {
        return start[1] + bounds.minY >= 0 && start[1] + bounds.maxY < height
            && start[0] + bounds.minX >= -29999999 && start[0] + bounds.maxX < 30000000
            && start[2] + bounds.minZ >= -29999999 && start[2] + bounds.maxZ < 30000000;
    }

    static long[] target(Bounds bounds, long[] start) {
        return new long[] { start[0] + bounds.minX + bounds.sizeX() / 2, start[1] + bounds.minY,
            start[2] + bounds.minZ + bounds.sizeZ() / 2 };
    }

    static ModelGraph empty() {
        return new ModelGraph(Collections.singletonList(Node.create(1, ModelOp.OUTPUT, 600, 120)), 1,
            Collections.emptyList());
    }
}
