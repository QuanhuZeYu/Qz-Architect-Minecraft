package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;

import static club.heiqi.qz_architect.client.ui.GraphWorkspace.text;

/** 在生成或导入图时把具体建材带入图内。此后编辑只认定义和连线，与模板、背包顺序无关。 */
final class GraphValues {
    private GraphValues() {}

    static String role(Node node, String port) {
        switch (node.op) {
            case FLOOR:
                return text(port.equals("trim") ? "part_inlay" : "part_floor");
            case ROAD:
                return text(port.equals("trim") ? "part_curb" : "part_road");
            case CYLINDER:
                return text("part_column");
            case BOX:
                return text("part_body");
            case PAINT:
                return text("part_pattern");
            case SWITCH_MATERIAL:
                return text(port.equals("yes") ? "part_pattern" : "part_floor");
            default:
                return text("graph_port_" + port);
        }
    }

    static String unique(ModelGraph graph, String label) {
        Set<String> used = new HashSet<>();
        for (Node variable : graph.variables) used.add(variable.name);
        return unique(used, label);
    }

    private static String unique(Set<String> used, String label) {
        String name = label;
        int suffix = 2;
        while (!used.add(name)) name = label + " " + suffix++;
        return name;
    }

    static ModelGraph preset(ModelGraph graph, ModelSamples samples) {
        return fill(graph, samples, true, -1);
    }

    static ModelGraph importGraph(ModelGraph graph, ModelSamples samples) {
        return fill(graph, samples, false, -1);
    }

    static ModelGraph defaults(ModelGraph graph, ModelSamples samples, int id) {
        return fill(graph, samples, false, id);
    }

    /** 取消引用只取消联动，输入继续使用当时看到的值。 */
    static ModelGraph detach(ModelGraph graph, ModelSamples samples, int id, String port) {
        Node node = graph.node(id);
        Integer source = node.inputs.get(port);
        if (source == null) return graph;
        Node value = graph.node(source);
        if (value.op.readsVariable() && value.inputs.containsKey("variable")) {
            value = graph.node(value.inputs.get("variable"));
        }
        if (value.op.storesBlock() && value.parameter != null) return graph.block(id, port, value.parameter);
        Node detached = node.link(port, -1);
        if (value.op.variable()) detached = detached.value(port, value.value("value"));
        return defaults(graph.with(detached), samples, id);
    }

    private static ModelGraph fill(ModelGraph graph, ModelSamples samples, boolean preset, int target) {
        List<Node> nodes = new ArrayList<>();
        List<Node> values = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Node variable : graph.variables) names.add(variable.name);
        // ModelSamples 已按方块身份与状态归一。固定输入可共享不可变常量，命名变量始终各自独立。
        Map<Sample, Node> constants = new IdentityHashMap<>();
        for (Node node : graph.nodes) {
            if (node.op != ModelOp.BLOCK_VALUE) continue;
            Sample sample = samples.resolve(node.parameter);
            if (sample != null) constants.put(sample, node);
        }
        int next = graph.nextId();
        for (Node original : graph.nodes) {
            Node node = original;
            if (node.group != null && target < 0 && !preset) {
                ModelGraph child = importGraph(node.group, samples);
                if (child != node.group) {
                    node = new Node(node.id, node.op, node.x, node.y, node.values, node.inputs, null, child, node.name);
                }
            }
            if (node.group == null && (target < 0 || target == node.id)) {
                for (Socket port : node.sockets()) {
                    if (port.kind != ModelOp.Kind.MATERIAL || node.inputs.containsKey(port.key)
                        || node.value(port.key) == null) continue;
                    boolean detail = "1".equals(node.value(port.key));
                    Sample sample;
                    if (preset) sample = detail ? samples.inlay.get() : samples.surface.get();
                    else if (target < 0) sample = samples.fixed(node.value(port.key));
                    else if (node.op == ModelOp.REPLACE && port.key.startsWith("from")) sample = samples.exampleBlock();
                    else sample = samples.defaultBlock();
                    if (sample == null) continue;
                    Node definition = preset ? null : constants.get(sample);
                    if (definition == null) {
                        ModelOp type = preset ? ModelOp.MATERIAL_PARAMETER : ModelOp.BLOCK_VALUE;
                        definition = Node.create(next++, type, 0, 0).parameter(sample.binding());
                        if (preset) definition = definition.name(unique(names, role(node, port.key)));
                        else constants.put(sample, definition);
                        values.add(definition);
                    }
                    node = node.link(port.key, definition.id);
                }
            }
            nodes.add(node);
        }
        if (values.isEmpty() && nodes.equals(graph.nodes)) return graph;
        nodes.addAll(values);
        return new ModelGraph(nodes, graph.output, graph.exposed);
    }
}
