package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

import club.heiqi.qz_architect.core.model.Bounds;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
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
    final Signal<ModelGraph> graph;
    final Signal<Boolean> darkCanvas;
    final Signal<Boolean> dynamic;
    final Signal<ModelSurface> surface;
    final Signal<String> surfaceProblem;
    final Signal<Integer> selected;
    final Signal<Boolean> undoable, redoable;
    final SceneEditState name;
    final List<Path> archives = new ArrayList<>();
    private final Deque<ModelGraph> past = new ArrayDeque<>();
    private final Deque<ModelGraph> future = new ArrayDeque<>();
    private String editing;
    int cornerX, cornerZ;
    boolean parameters;
    boolean showPoints;
    boolean variant;

    GraphDraft(ReactiveDomain domain, ModelGraph initial, String title) {
        graph = domain.signal(initial);
        darkCanvas = domain.signal(true);
        dynamic = domain.signal(true);
        surface = domain.signal(null);
        surfaceProblem = domain.signal("");
        selected = domain.signal(focus(initial));
        name = new SceneEditState(domain, title);
        undoable = domain.signal(false);
        redoable = domain.signal(false);
    }

    static int focus(ModelGraph graph) {
        for (Node node : graph.nodes) {
            if (node.op == ModelOp.BLUEPRINT && node.card == null) return node.id;
        }
        return graph.nodes.get(0).id;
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

    void sampleSurface(long[] origin) {
        try {
            surface.set(SurfaceSample.read(origin, cornerX, cornerZ));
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
        Node selectedNode = current();
        if (selectedNode.op == ModelOp.PATH) return selectedNode;
        for (Node node : graph.get().nodes) {
            if (node.op == ModelOp.PATH) return node;
        }
        return null;
    }

    void change(ModelGraph next, int focus) {
        change(next, focus, null);
    }

    void edit(Node node, String key) {
        change(graph.get().with(node), selected.get(), node.id + ":" + key);
    }

    private void change(ModelGraph next, int focus, String key) {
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
        for (Node node : next.nodes) {
            if (node.id == id) present = true;
        }
        show(next, present ? id : next.output);
    }

    private void show(ModelGraph next, int focus) {
        graph.set(next);
        selected.set(focus);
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
