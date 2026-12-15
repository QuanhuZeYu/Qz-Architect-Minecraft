package club.heiqi.qz_architect.client.ui;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.qz_architect.core.model.ModelCurve;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelOp.Kind;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.qz_architect.core.model.PavingPattern;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

import static club.heiqi.qz_architect.client.ui.GraphWorkspace.text;

/** 现场调整绘制形状与公开参数，历史与预览由宿主统一接收。 */
final class SitePorts {
    private final ReadableSignal<ModelGraph> graph;
    private final Consumer<ModelGraph> change;
    private final Signal<String> selected;
    private final ReadableSignal<List<Pin>> pins;
    private final ReadableSignal<Integer> index;
    private final ReadableSignal<List<String>> options;
    private final SceneEditState draft;
    private ModelGraph editing;
    private Pin target;

    private SitePorts(ScenePageContext page, ReadableSignal<ModelGraph> graph, Signal<String> selected,
        Consumer<ModelGraph> change) {
        this.graph = graph;
        this.change = change;
        this.selected = selected;
        pins = page.domain().computed(page.scope(), () -> available(graph.get()));
        index = page.domain().computed(page.scope(), () -> {
            String key = selected.get();
            List<Pin> list = pins.get();
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).key().equals(key)) return i;
            }
            return 0;
        });
        options = page.domain().computed(page.scope(), () -> choices(graph.get(), current()));
        draft = new SceneEditState(page.domain(), "");
        page.domain().effect(page.scope(), this::syncDraft);
    }

    private void syncDraft() {
        ModelGraph model = graph.get();
        Pin pin = current();
        // reset 也会读取草稿；只在切换插口或图版本时重置，保留输入中的小数与负号。
        if (editing == model && target == pin) return;
        editing = model;
        target = pin;
        draft.reset(value());
    }

    static SceneNode create(ScenePageContext page, PanelStyle ui, ReadableSignal<ModelGraph> graph,
        Signal<String> selected, Consumer<ModelGraph> change) {
        return new SitePorts(page, graph, selected, change).row(page, ui);
    }

    private SceneNode row(ScenePageContext page, PanelStyle ui) {
        SceneNode row = SceneAppearance.row(4).bind(NodeBinding.value(() -> current() != null, SceneNode::visible));
        navigate(page, ui, row, -1);
        ui.text(row, () -> current() == null ? "" : (index.get() + 1) + " / " + pins.get().size(), true);
        navigate(page, ui, row, 1);
        SceneNode title = ui.ellipsis(PanelStyle.cell(row), this::title, false);
        SceneTooltip.attach(page, title, () -> SceneTooltip.Content.text(title()));

        ReadableSignal<Boolean> numeric = () -> current() != null && options.get().isEmpty();
        SceneNode numbers = SceneAppearance.row(4).bind(NodeBinding.value(numeric, SceneNode::visible));
        row.add(numbers);
        ui.button(numbers, () -> "−", ActionStyle.STANDARD, SceneCommand.of(numeric, () -> step(-1)));
        SceneNode editor = ui.confirmEditor(draft, () -> !numeric.get(), this::submit);
        numbers.add(ui.fieldBox(editor));
        ui.button(numbers, () -> "+", ActionStyle.STANDARD, SceneCommand.of(numeric, () -> step(1)));

        ReadableSignal<Boolean> choice = () -> !options.get().isEmpty();
        ui.button(row, this::label, ActionStyle.STANDARD, SceneCommand.of(choice, this::cycle))
            .size(Size.fill(1), Size.natural())
            .bind(NodeBinding.value(choice, SceneNode::visible));
        return row;
    }

    private void navigate(ScenePageContext page, PanelStyle ui, SceneNode row, int direction) {
        ReadableSignal<Boolean> multiple = () -> pins.get().size() > 1;
        SceneNode button = ui.button(row, () -> direction < 0 ? "‹" : "›", ActionStyle.QUIET,
            SceneCommand.of(multiple, () -> {
                List<Pin> list = pins.get();
                int next = Math.floorMod(index.get() + direction, list.size());
                selected.set(list.get(next).key());
            })).bind(NodeBinding.value(multiple, SceneNode::visible));
        SceneTooltip.attach(page, button,
            () -> SceneTooltip.Content.text(text(direction < 0 ? "site_port_previous" : "site_port_next")));
    }

    private static List<Pin> available(ModelGraph graph) {
        List<Pin> result = new ArrayList<>();
        if (graph == null) return result;
        for (Pin pin : graph.exposed) {
            Node node = graph.node(pin.node);
            if (node.inputs.containsKey(pin.port) || node.value(pin.port) == null) continue;
            Kind kind = node.socket(pin.port).kind;
            if (kind == Kind.NUMBER || kind == Kind.BOOLEAN) result.add(pin);
        }
        // 与选区与路径页相同：顶层路径直接编辑形状；组内端口仍须由组公开。
        Node path = graph.pathNode();
        if (path != null && graph.nodes.contains(path)) {
            for (Socket socket : path.sockets()) {
                if (path.inputs.containsKey(socket.key) || path.value(socket.key) == null) continue;
                Pin shape = new Pin(path.id, socket.key, "");
                if (result.stream().noneMatch(pin -> pin.key().equals(shape.key()))) result.add(shape);
            }
        }
        return result;
    }

    private Pin current() {
        return pins.get().isEmpty() ? null : pins.get().get(index.get());
    }

    private String title() {
        Pin pin = current();
        if (pin == null) return "";
        ModelGraph model = graph.get();
        return GraphWorkspace.nodeTitle(model.node(pin.node)) + " · " + GraphWorkspace.pinLabel(model, pin);
    }

    private String value() {
        Pin pin = current();
        return pin == null ? "" : graph.get().node(pin.node).value(pin.port);
    }

    private void apply(String next) {
        Pin pin = current();
        if (pin == null || next.equals(value())) return;
        ModelGraph model = graph.get();
        change.accept(model.with(model.node(pin.node).value(pin.port, next)));
    }

    private void submit(SceneEditState.Submission submission) {
        String next = submission.text.trim();
        if (!draft.accept(submission, value())) return;
        if (Double.isFinite(number(next))) apply(next);
    }

    private static double number(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException invalid) {
            return Double.NaN;
        }
    }

    private void step(int direction) {
        double current = number(value());
        if (!Double.isFinite(current)) return;
        BigDecimal next = BigDecimal.valueOf(current).add(BigDecimal.valueOf(direction));
        apply(next.stripTrailingZeros().toPlainString());
    }

    // 组插口的键是公开映射；只向内查选项语义，写入仍作用于最外层。
    private static List<String> choices(ModelGraph graph, Pin pin) {
        List<String> labels = new ArrayList<>();
        if (pin == null) return labels;
        Node node = graph.node(pin.node);
        if (node.group != null) {
            for (Pin inner : node.group.exposed) {
                if (inner.key().equals(pin.port)) return choices(node.group, inner);
            }
        }
        if (node.socket(pin.port).kind == Kind.BOOLEAN) {
            labels.add(text("graph_false"));
            labels.add(text("graph_true"));
        } else if (pin.port.equals("pattern")) {
            for (PavingPattern pattern : PavingPattern.values()) labels.add(ModelParameters.patternName(pattern));
        } else if (pin.port.equals("anchor")) {
            for (ModelParameters.Anchor anchor : ModelParameters.Anchor.values()) labels.add(anchor.label());
        } else if (pin.port.equals("curve")) {
            for (ModelCurve.Form form : ModelCurve.Form.values()) {
                labels.add(text("model_curve_" + form.name().toLowerCase(Locale.ROOT)));
            }
        }
        return labels;
    }

    private int ordinal() {
        double number = number(value());
        return number >= 0 && number < options.get().size() && number == (int) number ? (int) number : -1;
    }

    private String label() {
        int ordinal = ordinal();
        return ordinal < 0 ? value() : options.get().get(ordinal);
    }

    private void cycle() {
        apply(Integer.toString((ordinal() + 1) % options.get().size()));
    }
}
