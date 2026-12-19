package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.client.ModelSurvey;
import club.heiqi.qz_architect.client.ui.ModelParameters.Anchor;
import club.heiqi.qz_architect.client.ui.ModelParameters.Dimension;
import club.heiqi.qz_architect.client.ui.ModelParameters.Form;
import club.heiqi.qz_architect.core.model.PavingPattern;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 只挂载当前页面的控件。选点时释放节点，返回后绑定回同一份草稿。 */
final class ModelEditor {

    private final ModelParameters model;
    private final PanelStyle ui;
    private final ReadableSignal<Boolean> busy;

    ModelEditor(ModelParameters model, PanelStyle ui, SceneNode parent, ReadableSignal<Boolean> busy, Runnable pick) {
        this.model = model;
        this.ui = ui;
        this.busy = busy;
        SceneNode forms = ui.actions(parent);
        SceneNode tabs = ui.tabs(forms);
        for (Form option : Form.values()) {
            ui.choice(tabs, () -> ToolText.trackedText(option.label), () -> model.form.get() == option,
                command(() -> model.form.set(option)));
        }
        survey(forms, parent, pick);
        ui.label(parent, "model_hint", true)
            .bind(NodeBinding.value(() -> model.form.get() == Form.FLOOR, SceneNode::visible));
        ui.separator(parent);
        directions(parent);
        options(parent, Form.WALL, model.alongZ, "model_x", "model_z");
        options(parent, Form.CYLINDER, model.hollow, "model_solid", "model_hollow");
        patterns(parent);
        ui.separator(parent);
        SceneNode dimensions = ui.grid(8);
        parent.add(dimensions);
        for (Dimension key : Dimension.values()) {
            dimensions.add(field(key).bind(NodeBinding.value(() -> model.visible(key), SceneNode::visible)));
        }
        ui.label(parent, "model_radius_hint", true)
            .bind(NodeBinding.value(() -> model.form.get() == Form.CYLINDER, SceneNode::visible));
    }

    private SceneCommand command(Runnable run) {
        return SceneCommand.of(() -> !busy.get(), run);
    }

    private void survey(SceneNode forms, SceneNode parent, Runnable pick) {
        SceneNode row = ui.actions(forms).size(Size.natural(), Size.natural());
        row.bind(NodeBinding.value(() -> model.form.get() == Form.FLOOR || model.form.get() == Form.ROAD,
            SceneNode::visible));
        ui.button(row, () -> ToolText.trackedText(model.form.get() == Form.FLOOR ? "model_pick_corner"
            : "model_add_points"), PanelStyle.ActionStyle.STANDARD, SceneCommand.of(() -> !busy.get()
                && (model.form.get() != Form.ROAD || model.points.get().size() < ModelSurvey.limit(model.curve.get())), pick));
        ui.button(row, () -> ToolText.trackedText("model_undo"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> !busy.get() && model.points.get().size() > 1, model::undoPoint))
            .bind(NodeBinding.value(() -> model.form.get() == Form.ROAD, SceneNode::visible));
        SceneNode paths = PanelStyle.column();
        parent.add(paths.bind(NodeBinding.value(() -> model.form.get() == Form.ROAD, SceneNode::visible)));
        ui.text(paths, () -> ToolText.trackedText("model_points", model.points.get().size()) + "   ·   "
            + ToolText.trackedText("model_road_hint"), true);
        PathControls.add(ui, paths, busy, model.curve, model.curve::set);
        ui.toggle(paths, () -> ToolText.trackedText("graph_port_closed"), model.closed, busy, model.closed::set);
    }

    private void directions(SceneNode parent) {
        SceneNode row = ui.options(parent, "model_layout",
            () -> model.form.get() == Form.FLOOR || model.form.get() == Form.WALL);
        for (Anchor option : Anchor.values()) {
            ui.choice(row, () -> option.label(ui.text), () -> model.anchor.get() == option, command(() -> model.anchor.set(option)));
        }
    }

    private void patterns(SceneNode parent) {
        SceneNode row = ui.options(parent, "model_pattern", () -> model.form.get() == Form.FLOOR);
        for (PavingPattern option : PavingPattern.values()) {
            ui.choice(row, () -> ModelParameters.patternName(ui.text, option), () -> model.pattern.get() == option,
                command(() -> model.pattern.set(option)));
        }
    }

    private void options(SceneNode parent, Form owner, Signal<Boolean> option, String first, String second) {
        SceneNode row = ui.actions(parent);
        row.bind(NodeBinding.value(() -> model.form.get() == owner, SceneNode::visible));
        ui.choice(row, () -> ToolText.trackedText(first), () -> !option.get(), command(() -> option.set(false)));
        ui.choice(row, () -> ToolText.trackedText(second), option, command(() -> option.set(true)));
    }

    private SceneNode field(Dimension key) {
        SceneEditState field = model.fields.get(key);
        return ui.dimension(field, () -> {
            String label = key == Dimension.SCALE && model.pattern.get() == PavingPattern.BORDER
                ? "model_edge" : key.label;
            String error = field.snapshot().get().composing ? "" : model.problem(key, field.text().get());
            return new SceneField.Labels(ToolText.trackedText(label), "", error);
        }, busy, submission -> {
            String error = model.problem(key, submission.text);
            if (error.isEmpty()) field.accept(submission, submission.text);
            else field.reject(submission, error);
        }, value -> model.clamp(key, value));
    }
}
