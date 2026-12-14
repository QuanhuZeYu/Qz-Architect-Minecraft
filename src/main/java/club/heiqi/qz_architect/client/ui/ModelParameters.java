package club.heiqi.qz_architect.client.ui;

import java.util.EnumMap;
import java.util.Map;

import club.heiqi.qz_architect.content.ModelShape;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 未提交的文本留在字段里；仅将当前形体的合法数值交给示意图和生成器。 */
final class ModelParameters {

    private enum Dimension {
        WIDTH("model_width", 9),
        DEPTH("model_depth", 7),
        LENGTH("model_length", 9),
        RADIUS("model_radius", 3),
        HEIGHT("model_height", 5),
        THICKNESS("model_thickness", 1),
        SHELL("model_shell", 1);

        final String label;
        final int initial;

        Dimension(String label, int initial) {
            this.label = label;
            this.initial = initial;
        }
    }

    private enum Form {
        FLOOR("model_floor", Dimension.WIDTH, Dimension.DEPTH, Dimension.THICKNESS),
        WALL("model_wall", Dimension.LENGTH, Dimension.HEIGHT, Dimension.THICKNESS),
        CYLINDER("model_cylinder", Dimension.RADIUS, Dimension.HEIGHT, Dimension.SHELL);

        final String label;
        final Dimension[] dimensions;

        Form(String label, Dimension... dimensions) {
            this.label = label;
            this.dimensions = dimensions;
        }
    }

    private final Map<Dimension, SceneEditState> fields = new EnumMap<>(Dimension.class);
    private final Signal<Form> form;
    private final Signal<Boolean> alongZ, hollow;
    private final ReadableSignal<Boolean> busy;
    final ReadableSignal<ModelShape> shape;

    ModelParameters(ScenePageContext page, PanelStyle ui, SceneNode parent, ReadableSignal<Boolean> busy) {
        this.busy = busy;
        form = page.domain().signal(Form.FLOOR);
        alongZ = page.domain().signal(false);
        hollow = page.domain().signal(false);
        for (Dimension key : Dimension.values()) {
            fields.put(key, new SceneEditState(page.domain(), Integer.toString(key.initial)));
        }
        shape = page.domain().computed(page.scope(), this::resolve);
        SceneNode tabs = ui.tabs(parent);
        for (Form option : Form.values()) {
            ui.choice(tabs, () -> ToolText.trackedText(option.label), () -> form.get() == option,
                SceneCommand.of(() -> !busy.get(), () -> form.set(option)));
        }
        options(ui, parent, Form.WALL, alongZ, "model_x", "model_z");
        options(ui, parent, Form.CYLINDER, hollow, "model_solid", "model_hollow");
        SceneNode dimensions = ui.grid(9);
        parent.add(dimensions);
        for (Dimension key : Dimension.values()) {
            SceneEditState field = fields.get(key);
            SceneNode editor = ui.field(field, () -> new SceneField.Labels(ToolText.trackedText(key.label), "",
                field.snapshot().get().composing ? "" : problem(key, field.text().get())), busy, submission -> {
                    String error = problem(key, submission.text);
                    if (error.isEmpty()) field.accept(submission, submission.text);
                    else field.reject(submission, error);
                });
            dimensions.add(editor.bind(NodeBinding.value(() -> visible(key), SceneNode::visible)));
        }
        ui.label(parent, "model_radius_hint", true)
            .bind(NodeBinding.value(() -> form.get() == Form.CYLINDER, SceneNode::visible));
    }

    private void options(PanelStyle ui, SceneNode parent, Form owner, Signal<Boolean> option, String first, String second) {
        SceneNode row = ui.actions(parent);
        row.bind(NodeBinding.value(() -> form.get() == owner, SceneNode::visible));
        ui.choice(row, () -> ToolText.trackedText(first), () -> !option.get(),
            SceneCommand.of(() -> !busy.get(), () -> option.set(false)));
        ui.choice(row, () -> ToolText.trackedText(second), option,
            SceneCommand.of(() -> !busy.get(), () -> option.set(true)));
    }

    private boolean visible(Dimension key) {
        if (key == Dimension.SHELL && !hollow.get()) return false;
        for (Dimension dimension : form.get().dimensions) {
            if (dimension == key) return true;
        }
        return false;
    }

    String name() {
        return ToolText.trackedText(form.get().label);
    }

    private int value(Dimension key) {
        return parse(fields.get(key).text().get());
    }

    private static int parse(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private String problem(Dimension key, String text) {
        // 限制单次交互草稿的跨度，圆柱截面计数只需扫过半径，不随柱高增长。
        int max = key == Dimension.SHELL ? value(Dimension.RADIUS) : 4096;
        if (max < 1) return "";
        int parsed = parse(text);
        return parsed > 0 && parsed <= max ? "" : ToolText.trackedText("model_range", max);
    }

    private ModelShape resolve() {
        for (Dimension key : form.get().dimensions) {
            if (!visible(key)) continue;
            SceneEditState field = fields.get(key);
            if (field.snapshot().get().composing || !problem(key, field.text().get()).isEmpty()) return null;
        }
        switch (form.get()) {
            case FLOOR:
                return ModelShape.floor(value(Dimension.WIDTH), value(Dimension.DEPTH), value(Dimension.THICKNESS));
            case WALL:
                return ModelShape.wall(value(Dimension.LENGTH), value(Dimension.HEIGHT), value(Dimension.THICKNESS), alongZ.get());
            case CYLINDER:
                return ModelShape.cylinder(value(Dimension.RADIUS), value(Dimension.HEIGHT), hollow.get() ? value(Dimension.SHELL) : 0);
            default:
                throw new AssertionError(form.get());
        }
    }
}
