package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.List;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneRadioGroup;
import club.heiqi.uilib.ui.scene.control.SceneSlider;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 显示、世界高度和辅助入口复用正式 scene 控件与页面 scope。 */
final class InstanceDisplayView {

    private InstanceDisplayView() {}

    static SceneNode create(ScenePageContext page, PanelStyle ui, PanelText text, InstanceDisplayModel model) {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scrollContent(container);
        projection(page, ui, text, model, ui.card(body));
        layers(page, ui, text, model, ui.card(body));
        assist(ui, text, model, ui.card(body));
        return container;
    }

    private static void projection(ScenePageContext page, PanelStyle ui, PanelText text, InstanceDisplayModel model,
        SceneNode card) {
        SceneNode visibility = ui.section(card, "view_title", "view_hint");
        ui.label(visibility, "world_keys", true);
        List<SceneRadioGroup.Option<InstanceFacts.Display>> modes = Arrays.asList(
            new SceneRadioGroup.Option<>(InstanceFacts.Display.TERRAIN, () -> text.text("view_terrain"), model::available),
            new SceneRadioGroup.Option<>(InstanceFacts.Display.PER_BLOCK, () -> text.text("view_blocks"), model::available));
        visibility.add(SceneRadioGroup.create(page, () -> modes,
            () -> model.view() == null ? null : model.view().display,
            display -> { if (model.available()) model.configure(model.view().display(display)); },
            new SceneRadioGroup.Options().variant(SceneRadioGroup.Variant.SEGMENTED)).node()
            .axis(SceneNode.Axis.ROW)
            .size(Size.natural(), Size.natural()));
        SceneNode editor = ui.confirmEditor(model.opacity, () -> !model.available(), model::opacity);
        SceneNode slider = SceneSlider.create(page, model::opacitySlider, value -> {}, model::commitOpacity)
            .bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text.text("view_opacity")).build()));
        // 拖动预览归滑杆；业务值只在最终提交时写入，精确输入保留独立确认方式。
        SceneNode controls = PanelStyle.column().add(slider).add(ui.fieldBox(editor));
        visibility.add(SceneField.create(page, page.theme(),
            () -> new SceneField.Labels(text.text("view_opacity"), "", PanelStyle.error(model.opacity)),
            new SceneField.Content(controls, editor, null)));
    }

    private static void layers(ScenePageContext page, PanelStyle ui, PanelText text, InstanceDisplayModel model,
        SceneNode card) {
        SceneNode layers = ui.section(card, "view_layers", "view_layers_hint");
        ui.text(layers, model::layerState, false);
        ui.text(layers, model::layerExtent, true);
        SceneNode range = PanelStyle.row(layers).bind(NodeBinding.value(
            () -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 44 ? SceneNode.Axis.COLUMN : SceneNode.Axis.ROW,
            SceneNode::axis));
        field(page, text, model, ui, range, model.minimum, "view_minimum",
            submission -> model.layers(model.minimum, submission, false));
        field(page, text, model, ui, range, model.maximum, "view_maximum",
            submission -> model.layers(model.maximum, submission, false));
        SceneNode actions = ui.actions(layers);
        ui.button(actions, () -> text.text("view_range"), PanelStyle.ActionStyle.PRIMARY,
            SceneCommand.of(model::available, () -> model.layers(null, null, false)));
        ui.button(actions, () -> text.text("view_single"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::available, () -> model.layers(null, null, true)));
        ui.button(actions, () -> text.text("view_all"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(model::available, model::allLayers));
        SceneNode navigation = ui.actions(layers);
        ui.button(navigation, () -> text.text("view_layers_previous"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.canShiftLayer(false), () -> model.shiftLayer(false)));
        ui.button(navigation, () -> text.text("view_layers_next"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.canShiftLayer(true), () -> model.shiftLayer(true)));
        ui.label(layers, "view_layers_navigation_hint", true);
    }

    private static void assist(PanelStyle ui, PanelText text, InstanceDisplayModel model, SceneNode card) {
        SceneNode assist = ui.section(card, "assist_title", "assist_hint");
        ui.toggle(assist, () -> text.text("assist_enabled"), model.workspace().assisting(), () -> !model.canAssist(),
            value -> {
                if (model.canAssist()) model.workspace().assist(value);
            });
        ui.text(assist, model::assistProblem, true);
        ui.text(assist, () -> model.workspace().feedback().get(), true);
    }

    private static void field(ScenePageContext page, PanelText text, InstanceDisplayModel model, PanelStyle ui,
        SceneNode parent, SceneEditState state, String key, java.util.function.Consumer<SceneEditState.Submission> submit) {
        SceneNode editor = ui.confirmEditor(state, () -> !model.available(), submit);
        parent.add(SceneField.create(page, page.theme(), () -> new SceneField.Labels(text.text(key), "", PanelStyle.error(state)),
            new SceneField.Content(ui.fieldBox(editor), editor, null)).size(Size.fill(1), Size.natural()));
    }
}
