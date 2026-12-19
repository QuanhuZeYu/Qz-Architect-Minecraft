package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneDragDrop;
import club.heiqi.uilib.ui.scene.control.SceneDragHandle;
import club.heiqi.uilib.ui.scene.control.SceneDraggable;
import club.heiqi.uilib.ui.scene.control.SceneLayer;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 右栏是变量的定义处。输入口可直接引用定义，画布上的读取节点只决定展示位置。 */
final class GraphVariables {
    static final int CANVAS = -1;
    final SceneDragDrop<Integer> drag;
    private final GraphWorkspace editor;
    private final GraphDraft draft;
    private final PanelStyle ui;
    private final ScenePageContext page;
    private final ModelSamples samples;
    private final Signal<Boolean> folded;
    private GraphCanvas canvas;
    private BlockPicker picker;
    private SceneNode pickerOwner;
    private SceneNode openingFocus;
    private SceneNode editing;
    private int added = -1;
    private SceneNode pendingName;
    private Runnable finishEdit;
    private Signal<List<SceneNode>> expanded;

    GraphVariables(GraphWorkspace editor) {
        this.editor = editor;
        draft = editor.draft;
        ui = editor.ui;
        page = editor.page;
        samples = editor.samples;
        folded = page.domain().signal(PanelStyle.shortViewport(page));
        drag = SceneDragDrop.create(page, SceneDragDrop.Collision.POINTER, drop -> {
            if (drop.target == CANVAS && canvas != null) {
                editor.run(() -> canvas.drop(drop.source, drop.x, drop.y));
            }
        });
    }

    void canvas(GraphCanvas control) {
        canvas = control;
    }

    boolean pending() {
        return pendingName != null || picker != null || finishEdit != null;
    }

    void poll() {
        // 新行要等右栏完成挂载再定位。用原生导航只滚动显露所需的距离。
        if (pendingName != null) {
            if (pendingName.destroyed()) pendingName = null;
            else if (pendingName.runtime() == page.runtime()) {
                page.runtime().focusRouter().navigateTo(page.runtime().captureMount(pendingName));
                pendingName = null;
            }
        }
        if (picker == null && finishEdit == null) return;
        SceneNode focused = page.runtime().focusRouter().focused().get();
        if (editing != null && editing != focused) finish();
        if (picker != null) {
            if (focused != openingFocus && focused != null && !insidePicker(focused)) collapse();
            else picker.poll();
        }
    }

    void collapse() {
        if (expanded != null) expanded.set(Collections.emptyList());
        expanded = null;
        picker = null;
        pickerOwner = null;
        openingFocus = null;
    }

    void toolbar(SceneNode parent) {
        SceneNode title = ui.bar(parent).padding(5);
        ui.button(title, () -> (folded.get() ? "▸ " : "▾ ") + editor.text("variables"), ActionStyle.QUIET,
            editor.command(() -> {
                collapse();
                folded.set(!folded.get());
            }));
        SceneNode choices = ui.actions(PanelStyle.cell(title));
        addButton(choices, ModelOp.MATERIAL_PARAMETER, "variable_block");
        addButton(choices, ModelOp.INTEGER_PARAMETER, "variable_integer");
        addButton(choices, ModelOp.BOOLEAN_PARAMETER, "variable_flag");
    }

    void panel(SceneNode parent, boolean editing) {
        ModelGraph graph = draft.graph.get();
        if (!editing && graph.activeVariables.isEmpty()) return;
        SceneNode section = PanelStyle.column().gap(6);
        parent.add(section);
        if (!editing) ui.strong(section, () -> editor.text("variables"), 1.05f);
        for (Node node : graph.variables) {
            if (editing || graph.activeVariables.contains(node)) row(section, node, editing);
        }
        for (Node variable : graph.activeVariables) {
            if (!graph.variables.contains(variable)) row(section, variable, false);
        }
        if (editing) {
            if (!graph.variables.isEmpty()) ui.separator(section);
            section.bind(NodeBinding.value(() -> !folded.get() && !graph.variables.isEmpty(), SceneNode::visible));
        }
    }

    private void addButton(SceneNode parent, ModelOp type, String key) {
        ui.button(parent, () -> "+ " + editor.text(key), ActionStyle.QUIET, editor.command(() -> {
            ModelGraph graph = draft.graph.get();
            Node node = Node.create(graph.nextId(), type, 0, 0).name(GraphValues.unique(graph, editor.text(key)));
            if (type.storesBlock() && samples.defaultBlock() != null) node = node.parameter(samples.defaultBlock().binding());
            draft.change(graph.with(node), draft.selected.get());
            folded.set(false);
            added = node.id;
            try {
                editor.showSelection();
            } finally {
                added = -1;
            }
        }));
    }

    private void row(SceneNode parent, Node original, boolean editing) {
        Signal<Node> value = page.domain().signal(original);
        ReadableSignal<String> name = () -> editor.title(value.get());
        SceneNode group = PanelStyle.column().gap(2);
        parent.add(group);
        SceneNode row = PanelStyle.row(4);
        group.add(row);
        if (editing) {
            row.add(handle(original.id, name));
            nameField(PanelStyle.cell(row, 5), value, name);
        } else {
            ui.ellipsis(PanelStyle.cell(row, 5), name, false);
        }
        SceneNode right = PanelStyle.cell(row, 7);
        switch (original.op) {
            case MATERIAL_PARAMETER:
                block(group, right, name, samples.resolve(original.parameter),
                    sample -> update(value, value.get().parameter(sample.binding()), null));
                break;
            case INTEGER_PARAMETER:
                numberField(right, value, name);
                break;
            case BOOLEAN_PARAMETER:
                ReadableSignal<Boolean> checked = () -> "1".equals(value.get().value("value"));
                right.add(SceneSwitch.create(page, checked, name, page.theme(),
                    on -> update(value, value.get().value("value", on ? "1" : "0"), null), false)
                    .bind(NodeBinding.value(() -> !editor.busy.get(), SceneNode::enabled)));
                break;
            default:
                throw new IllegalArgumentException("未知变量类型");
        }
        if (editing) options(group, row, original.id, name);
    }

    private void update(Signal<Node> value, Node next, SceneEditState field) {
        ModelGraph graph = draft.graph.get();
        draft.change(graph.definition(value.get(), next), draft.selected.get(), field);
        value.set(next);
    }

    private void nameField(SceneNode cell, Signal<Node> value, ReadableSignal<String> title) {
        editField(cell, title, () -> editor.text("variable_name", title.get()), added == value.get().id, null, (field, candidate) -> {
            if (candidate.isEmpty()) return editor.text("variable_empty");
            for (Node other : draft.graph.get().variables) {
                if (other != value.get() && other.name.equals(candidate)) return editor.text("variable_duplicate");
            }
            if (!candidate.equals(value.get().name)) update(value, value.get().name(candidate), field);
            return "";
        });
    }

    private void numberField(SceneNode cell, Signal<Node> value, ReadableSignal<String> title) {
        ReadableSignal<String> number = () -> value.get().value("value");
        IntegerDrag.Change adjust = (candidate, phase) -> {
            Node original = value.get();
            Node next = original.value("value", candidate);
            draft.adjust(phase, () -> draft.graph.get().definition(original, next));
            if (phase == IntegerDrag.Phase.COMMIT) value.set(next);
        };
        editField(cell, number, () -> editor.text("variable_number", title.get()), false, adjust, (field, candidate) -> {
            try {
                String parsed = Integer.toString(Integer.parseInt(candidate));
                if (!parsed.equals(number.get())) update(value, value.get().value("value", parsed), field);
                return "";
            } catch (NumberFormatException invalid) {
                return editor.text("variable_invalid_integer");
            }
        });
    }

    /** 编辑中保留组字、空串与负号。提交或移开焦点后，字段必须显示图里正在使用的值。 */
    private void editField(SceneNode cell, ReadableSignal<String> stored, ReadableSignal<String> name,
        boolean selectName, IntegerDrag.Change adjust, BiFunction<SceneEditState, String, String> apply) {
        SceneEditState field = new SceneEditState(page.domain(), stored.get());
        SceneNode input = ui.inputEditor(field, editor.busy, submission -> {
            if (!field.accept(submission, submission.text)) return;
            String candidate = submission.text.trim();
            String error = apply.apply(field, candidate);
            editor.feedback.set(error);
            editing = page.runtime().focusRouter().focused().get();
            finishEdit = () -> {
                if (!field.snapshot().get().text.equals(stored.get())) field.reset(stored.get());
                draft.endEdit(field);
            };
            if (submission.complete || editing == null) finish();
        });
        input.bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(name.get()).build()));
        cell.add(adjust == null ? ui.fieldBox(input)
            : ui.numberBox(input, field, name, editor.busy, candidate -> candidate, adjust));
        if (selectName) {
            field.select(0, stored.get().length());
            pendingName = input;
        }
    }

    private void finish() {
        if (finishEdit != null) finishEdit.run();
        finishEdit = null;
        editing = null;
    }

    private SceneNode handle(int id, ReadableSignal<String> name) {
        SceneNode ghost = PanelStyle.column().padding(6);
        ui.strong(ghost, name, 1);
        SceneDraggable.Options options = new SceneDraggable.Options()
            .activation(4, 0, 0).autoScroll(false).overlay(ui.workspace(ghost).size(Size.fixed(146), Size.natural()));
        SceneNode source = SceneDraggable.create(page, SceneDragHandle.create(page.theme()),
            SceneDraggable.state(page.domain()), drag.draggable(id, options));
        source.bind(NodeBinding.value(() -> !editor.busy.get(), SceneNode::enabled));
        source.bind(NodeBinding.semantics(() -> SceneSemantics.builder(SceneSemantics.Role.GROUP)
            .name(editor.text("variable_drag", name.get())).build()));
        SceneTooltip.attach(page, source, () -> SceneTooltip.Content.text(editor.text("variable_drag_hint")));
        return source;
    }

    private void options(SceneNode group, SceneNode row, int id, ReadableSignal<String> name) {
        Signal<Boolean> open = page.domain().signal(false);
        SceneNode toggle = ui.button(row, () -> "…", ActionStyle.QUIET, editor.command(() -> open.set(!open.get())));
        toggle.bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(editor.text("variable_more", name.get())).build()));
        SceneNode bar = ui.actions(group).bind(NodeBinding.value(open, SceneNode::visible));
        ui.button(bar, () -> editor.text("variable_read"), ActionStyle.STANDARD, editor.command(() -> {
            Node anchor = draft.current();
            int left = anchor.x - GraphCanvas.WIDTH - 60;
            int top = anchor.y;
            for (Node node : draft.graph.get().operations) {
                if (Math.abs(node.x - left) < GraphCanvas.WIDTH) top = Math.max(top, node.y + GraphCanvas.height(node) + 32);
            }
            editor.read(id, left, top);
        }));
        int uses = 0;
        for (Node node : draft.graph.get().nodes) {
            for (int input : node.inputs.values()) {
                if (input == id) uses++;
            }
        }
        if (uses > 0) {
            ui.label(bar, "variable_uses", true, uses);
        } else {
            ui.button(bar, () -> editor.text("variable_delete"), ActionStyle.DANGER, editor.command(() -> {
                draft.change(draft.graph.get().without(id), draft.selected.get());
                editor.showSelection();
            }));
        }
    }

    /** 选择器挂在编辑行上，跟随行移动，避免挤占预览或受右栏滚动范围裁剪。 */
    void block(SceneNode group, SceneNode cell, ReadableSignal<String> title, Sample initial, Consumer<Sample> change) {
        Signal<Sample> current = page.domain().signal(initial);
        Signal<List<SceneNode>> line = page.domain().signal(label(initial));
        Signal<List<SceneNode>> options = page.domain().signal(Collections.emptyList());
        SceneNode content = PanelStyle.column().bind(NodeBinding.ownedChildren(line));
        ReadableSignal<String> name = () -> editor.text("variable_choose", title.get(),
            current.get() == null ? editor.text("material_choose") : samples.compact(current.get()));
        SceneNode layer = pickerLayer(options);
        SceneNode button = ui.entry(cell, name, content, () -> !options.get().isEmpty(), editor.command(() -> {
            boolean same = expanded == options;
            collapse();
            if (same) return;
            SceneNode list = PanelStyle.full(PanelStyle.column()).gap(6);
            SceneNode top = ui.bar(list);
            ui.strong(top, name, 1);
            ui.button(top, () -> editor.text("close"), ActionStyle.QUIET, editor.command(this::collapse));
            picker = new BlockPicker(page, ui, samples, list, editor.busy);
            picker.rows(list, current, () -> true, sample -> editor.text("material_select", samples.label(sample)),
                sample -> editor.run(() -> {
                    if (sample != current.get()) {
                        change.accept(sample);
                        current.set(sample);
                        line.set(label(sample));
                    }
                    collapse();
                }));
            expanded = options;
            pickerOwner = group;
            openingFocus = page.runtime().focusRouter().focused().get();
            options.set(Collections.singletonList(ui.popup(list)));
        })).size(Size.fill(1), Size.natural());
        SceneTooltip.attach(page, button, () -> SceneTooltip.Content.text(name.get()));
        group.add(layer);
    }

    private SceneNode pickerLayer(Signal<List<SceneNode>> options) {
        boolean parameters = draft.parameters;
        SceneLayer.Policy policy = new SceneLayer.Policy(6, SceneLayer.Participation.INTERACTIVE);
        SceneNode layer = SceneLayer.create(page, () -> policy, (node, source, viewport, size) -> {
            int left = source.x - policy.gap - size.width;
            int top = source.y + (source.height - size.height) / 2;
            int bottom = viewport.y + viewport.height - size.height - policy.gap;
            int edge = Math.max(policy.gap, (viewport.width - PanelStyle.panelWidth(page)) / 2);
            if (parameters) {
                // 参数页左半边是模型。候选紧贴当前值的下方或上方，预览始终可见。
                left = Math.min(source.x, viewport.x + viewport.width - size.width - edge);
                int below = source.y + source.height + policy.gap;
                int above = source.y - size.height - policy.gap;
                int roomBelow = bottom - below;
                int roomAbove = above - viewport.y - policy.gap;
                top = roomBelow >= 0 || roomBelow >= roomAbove ? below : above;
            }
            return new LayoutBox(Math.max(viewport.x + edge, left),
                Math.max(viewport.y + policy.gap, Math.min(top, bottom)), size.width, size.height);
        }, Collections.singletonList(page.theme()));
        layer.bind(NodeBinding.ownedChildren(options))
            .bind(NodeBinding.value(() -> !options.get().isEmpty(), SceneNode::visible))
            .bind(NodeBinding.value(() -> {
                int em = PanelStyle.em(page);
                int width = Math.min(em * 32, Math.max(1, PanelStyle.panelWidth(page) / 2 - policy.gap));
                int room = page.viewportHeight().get();
                // 参数页为当前行及上下间距留位，节点页可以沿属性栏展开。
                int available = parameters ? (room - em * 3) / 2 - 2 * policy.gap : room * 3 / 4;
                int height = Math.min(em * 30, Math.max(1, available));
                return new LayoutBox(0, 0, width, height);
            }, (node, size) -> node.size(Size.fixed(size.width), Size.fixed(size.height))))
            .onEscape(() -> {
                if (expanded != options) return false;
                collapse();
                return true;
            });
        return layer;
    }

    private boolean insidePicker(SceneNode focused) {
        for (SceneNode node = focused; node != null; node = node.parent()) {
            if (node == pickerOwner) return true;
        }
        return false;
    }

    private List<SceneNode> label(Sample sample) {
        if (sample != null) {
            return Collections.singletonList(ModelSamples.sampleRow(page, ui, sample, () -> samples.compact(sample)));
        }
        SceneNode empty = PanelStyle.column();
        ui.label(empty, "material_choose", true);
        return Collections.singletonList(empty);
    }
}
