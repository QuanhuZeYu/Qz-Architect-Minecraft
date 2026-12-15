package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.client.ui.ModelParameters.Dimension;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.PavingPattern;

/** 预设只生成可编辑的普通节点；路径和素材仍由当前工作台提供。 */
final class GraphPresets {
    private final List<Node> nodes = new ArrayList<>();
    private final List<Pin> exposed = new ArrayList<>();
    private int nextId = 1;

    private GraphPresets() {
    }

    static ModelGraph from(ModelParameters parameters) {
        GraphPresets graph = new GraphPresets();
        Node shape;
        switch (parameters.form.get()) {
            case FLOOR:
                PavingPattern pattern = parameters.pattern.get();
                shape = graph.add(graph.node(ModelOp.FLOOR, 0, 0)
                    .value("width", text(parameters, Dimension.WIDTH))
                    .value("depth", text(parameters, Dimension.DEPTH))
                    .value("thickness", text(parameters, Dimension.THICKNESS))
                    .value("pattern", Integer.toString(pattern.ordinal()))
                    .value("scale", pattern == PavingPattern.PLAIN ? "1" : text(parameters, Dimension.SCALE)),
                    "width", "depth", "thickness", "pattern", "scale", "material", "trim");
                break;
            case WALL:
                boolean alongZ = parameters.alongZ.get();
                String length = text(parameters, Dimension.LENGTH);
                String thickness = text(parameters, Dimension.THICKNESS);
                shape = graph.add(graph.node(ModelOp.BOX, 0, 0)
                    .value("width", alongZ ? thickness : length)
                    .value("height", text(parameters, Dimension.HEIGHT))
                    .value("depth", alongZ ? length : thickness), "width", "height", "depth", "material");
                break;
            case ROAD:
                Node path = graph.add(graph.node(ModelOp.PATH, 0, 0)
                    .value("curve", Integer.toString(parameters.curve.get().ordinal()))
                    .value("closed", parameters.closed.get() ? "1" : "0"), "curve", "closed");
                shape = graph.add(graph.node(ModelOp.ROAD, 1, 0).link("path", path.id)
                    .value("width", text(parameters, Dimension.ROAD_WIDTH))
                    .value("thickness", text(parameters, Dimension.THICKNESS))
                    .value("border", text(parameters, Dimension.BORDER)),
                    "width", "thickness", "border", "material", "trim");
                break;
            case CYLINDER:
                shape = graph.add(graph.node(ModelOp.CYLINDER, 0, 0)
                    .value("radius", text(parameters, Dimension.RADIUS))
                    .value("height", text(parameters, Dimension.HEIGHT))
                    .value("shell", parameters.hollow.get() ? text(parameters, Dimension.SHELL) : "0"),
                    "radius", "height", "shell", "material");
                break;
            default:
                throw new AssertionError(parameters.form.get());
        }
        String rise = text(parameters, Dimension.RISE);
        Node placed;
        if (shape.op == ModelOp.ROAD || shape.op == ModelOp.CYLINDER) {
            placed = graph.add(graph.after(shape, ModelOp.TRANSFORM).value("y", rise), "y");
        } else {
            placed = graph.add(graph.after(shape, ModelOp.PLACE).value("rise", rise)
                .value("anchor", Integer.toString(parameters.anchor.get().ordinal())), "anchor", "rise");
        }
        return graph.output(placed);
    }

    private static String text(ModelParameters parameters, Dimension key) {
        return parameters.fields.get(key).text().get();
    }

    static ModelGraph avenue() {
        GraphPresets graph = new GraphPresets();
        Node path = graph.add(graph.node(ModelOp.PATH, 0, 0), "curve", "closed");
        Node thickness = graph.add(graph.node(ModelOp.VALUE, 0, 150)
            .name(ToolText.text("graph_road_thickness")), "value");
        Node lamp = graph.add(graph.node(ModelOp.BLUEPRINT, 0, 415));
        Node road = graph.add(graph.node(ModelOp.ROAD, 1, 0).link("path", path.id)
            .link("thickness", thickness.id), "width", "border", "material", "trim");
        // 取点周期和序号筛选共用同一个输入，避免接缝处出现半个灯距。
        Node period = graph.add(graph.node(ModelOp.VALUE, 0, 295).value("value", "2")
            .name(ToolText.text("graph_lamp_period")), "value");
        Node points = graph.add(graph.node(ModelOp.SAMPLE, 1, 242).link("path", path.id)
            .link("period", period.id).value("side", "1"), "spacing", "side");
        // 灯底始终抬到路面上一格，厚度由同一数值端口驱动。
        Node raised = graph.add(graph.after(lamp, ModelOp.TRANSFORM).link("y", thickness.id));
        Node index = graph.add(graph.node(ModelOp.INDEX, 0, 660));
        Node modulo = graph.add(graph.node(ModelOp.MODULO, 1, 660).link("a", index.id).link("b", period.id));
        Node select = graph.add(graph.node(ModelOp.EQUAL, 2, 660).link("a", modulo.id), "b");
        Node lamps = graph.add(graph.node(ModelOp.INSTANCE, 3, 307).link("points", points.id)
            .link("geometry", raised.id).link("selection", select.id).value("follow", "1")
            .value("turns", "2"), "turns", "follow");
        Node joined = graph.add(graph.node(ModelOp.JOIN, 4, 120).link("a", road.id).link("b", lamps.id));
        return graph.output(joined);
    }

    static ModelGraph checker() {
        GraphPresets graph = new GraphPresets();
        Node size = graph.add(graph.node(ModelOp.VALUE, 0, 460).value("value", "2"), "value");
        Node column = graph.tile(ModelOp.X, 300, size);
        Node row = graph.tile(ModelOp.Z, 640, size);
        Node sum = graph.add(graph.node(ModelOp.ADD, 3, 460).link("a", column.id).link("b", row.id));
        Node parity = graph.add(graph.node(ModelOp.MODULO, 4, 460).link("a", sum.id).value("b", "2"));
        Node odd = graph.add(graph.node(ModelOp.EQUAL, 5, 460).link("a", parity.id).value("b", "1"));
        Node board = graph.add(graph.node(ModelOp.BOX, 5, 0).value("width", "16").value("depth", "16"),
            "width", "depth", "height", "material");
        Node painted = graph.add(graph.after(board, ModelOp.PAINT).link("selection", odd.id), "material");
        return graph.output(graph.add(graph.after(painted, ModelOp.PLACE), "anchor", "rise"));
    }

    private Node tile(ModelOp axis, int y, Node size) {
        Node coordinate = add(node(axis, 0, y));
        Node quotient = add(node(ModelOp.DIVIDE, 1, y).link("a", coordinate.id).link("b", size.id));
        return add(node(ModelOp.FLOOR_VALUE, 2, y).link("value", quotient.id));
    }

    private static final int STEP = 236;

    private Node node(ModelOp op, int column, int y) {
        return Node.create(nextId++, op, 40 + column * STEP, 40 + y);
    }

    private Node after(Node geometry, ModelOp op) {
        return Node.create(nextId++, op, geometry.x + STEP, geometry.y).link("geometry", geometry.id);
    }

    private Node add(Node node, String... ports) {
        nodes.add(node);
        for (String port : ports) {
            exposed.add(new Pin(node.id, port, port));
        }
        return node;
    }

    private ModelGraph output(Node geometry) {
        Node output = add(after(geometry, ModelOp.OUTPUT));
        return new ModelGraph(nodes, output.id, exposed);
    }
}
