package club.heiqi.qz_architect.client.ui;

import java.util.Locale;

import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.qz_architect.core.model.ModelReplacements;
import club.heiqi.qz_architect.core.model.PavingPattern;

/** 节点、公开端口和现场调整共用当前页面的语言与命名规则。 */
interface GraphLabels extends PanelText {

    default String operation(ModelOp op) {
        return text("graph_op_" + op.name().toLowerCase(Locale.ROOT));
    }

    default String nodeTitle(Node node) {
        if (!node.name.isEmpty()) return node.name;
        if (node.card != null) return node.card.name;
        return operation(node.op);
    }

    default String portLabel(Node node, Socket socket) {
        if (node.op == ModelOp.REPLACE && socket.kind == ModelOp.Kind.MATERIAL) {
            for (int i = 0; i < ModelReplacements.count(node); i++) {
                if (ModelReplacements.from(i).equals(socket.key)) return text("material_from", i + 1);
                if (ModelReplacements.to(i).equals(socket.key)) return text("material_to", i + 1);
            }
        }
        if (socket.key.equals("b")) {
            if (node.op == ModelOp.MODULO || node.op == ModelOp.DIVIDE) return text("graph_divisor");
            if (node.op == ModelOp.EQUAL) return text("graph_target");
        }
        if (node.group != null) {
            for (Pin pin : node.group.exposed) {
                if (pin.key().equals(socket.key)) return pinLabel(node.group, pin);
            }
        }
        return text("graph_port_" + socket.key);
    }

    default String pinLabel(ModelGraph graph, Pin pin) {
        if (!pin.name.isEmpty() && !pin.name.equals(pin.port)) return pin.name;
        Node node = graph.node(pin.node);
        return portLabel(node, node.socket(pin.port));
    }

    /** 组内原插口决定控件和文案，读写与连线仍使用最外层的公开键。 */
    static String inputKey(Node node, String key) {
        if (node.group != null) {
            for (Pin pin : node.group.exposed) {
                if (pin.key().equals(key)) return inputKey(node.group.node(pin.node), pin.port);
            }
        }
        return key;
    }

    default String choice(String key, String value) {
        if ("pattern".equals(key)) {
            for (PavingPattern option : PavingPattern.values()) {
                if (value.equals(Integer.toString(option.ordinal()))) return ModelParameters.patternName(this, option);
            }
        } else if ("anchor".equals(key)) {
            for (ModelParameters.Anchor option : ModelParameters.Anchor.values()) {
                if (value.equals(Integer.toString(option.ordinal()))) return option.label(this);
            }
        }
        return value;
    }
}
