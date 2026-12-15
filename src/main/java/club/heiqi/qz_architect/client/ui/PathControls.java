package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.model.ModelCurve.Form;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 快速道路和现场路径共用同一组控制点语义。 */
final class PathControls {
    private PathControls() {}

    static Form form(String value) {
        for (Form form : Form.values()) {
            if (Integer.toString(form.ordinal()).equals(value)) return form;
        }
        return Form.POLYLINE;
    }

    static void add(PanelStyle ui, SceneNode parent, ReadableSignal<Boolean> busy, ReadableSignal<Form> current,
        Consumer<Form> select) {
        add(ui, parent, parent, busy, current, select);
    }

    static void add(PanelStyle ui, SceneNode parent, SceneNode controls, ReadableSignal<Boolean> busy,
        ReadableSignal<Form> current, Consumer<Form> select) {
        SceneNode row = ui.actions(controls);
        for (Form form : Form.values()) {
            String key = "model_curve_" + form.name().toLowerCase(Locale.ROOT);
            ui.choice(row, () -> ToolText.trackedText(key), () -> current.get() == form,
                SceneCommand.of(() -> !busy.get(), () -> {
                    if (current.get() != form) select.accept(form);
                }));
        }
        ui.text(parent, () -> {
            switch (current.get()) {
                case ARC:
                    return ToolText.trackedText("model_curve_arc_hint");
                case SMOOTH:
                    return ToolText.trackedText("model_curve_smooth_hint");
                default:
                    return ToolText.trackedText("graph_path_loop_hint");
            }
        }, true);
    }
}
