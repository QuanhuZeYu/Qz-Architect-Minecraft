package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.construction.SiteInspection.Side;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 主体结果只描述本次检查的格位。目标与现场分别显示可核对字段，未提供的值不补默认值。 */
final class SiteInspectionView {

    private SiteInspectionView() {}

    static SceneNode create(PanelStyle ui, PanelText text, SiteInspectionModel model) {
        SceneNode container = PanelStyle.full(PanelStyle.column());
        SceneNode body = ui.scroll(container).padding(0);
        SceneNode card = ui.card(body);
        SceneNode actions = ui.actions(card);
        ui.button(actions, () -> text.text("site_point"), PanelStyle.ActionStyle.PRIMARY,
            SceneCommand.of(model::available, model::pointed));
        ui.button(actions, () -> text.text("site_anchor"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::available, model::anchor));
        ui.button(actions, () -> text.text("site_refresh"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> model.available() && model.cell.get() != null, model::refresh));
        ui.text(card, () -> status(text, model), false);
        ui.text(card, () -> side(text, model.result.get(), true), false);
        ui.text(card, () -> side(text, model.result.get(), false), false);
        ui.text(card, () -> model.result.get() == null ? model.error.get() : model.result.get().problem, true);
        return container;
    }

    private static String status(PanelText text, SiteInspectionModel model) {
        if (model.missed.get()) return text.text("site_missed");
        Cell cell = model.cell.get();
        if (cell == null) return text.text("site_hint");
        Result result = model.result.get();
        String label = result == null ? model.loading.get() ? "site_reading" : "site_failed"
            : "site_" + result.status.name().toLowerCase(Locale.ROOT);
        return text.text("site_result", cell.x, cell.y, cell.z, text.text(label));
    }

    private static String side(PanelText text, Result result, boolean target) {
        if (result == null) return "";
        Side side = target ? result.target : result.actual;
        if (side == null) return "";
        StringJoiner parts = new StringJoiner(" · ");
        parts.add(side.identity);
        for (Map.Entry<String, String> field : side.fields.entrySet()) {
            String key = field.getKey();
            String value = field.getValue();
            if (key.startsWith("cover.")) {
                parts.add(text.text("site_cover", direction(text, key.substring(6)), value));
            } else if (key.equals("mirrored")) {
                parts.add(text.text(Boolean.parseBoolean(value) ? "site_mirrored" : "site_normal"));
            } else {
                if (key.equals("connections") || key.equals("input_disabled")) {
                    StringJoiner sides = new StringJoiner(", ");
                    for (String sideName : value.split(",")) sides.add(direction(text, sideName));
                    value = sides.toString();
                } else if (key.equals("facing") || key.equals("up") || key.equals("output")) {
                    value = direction(text, value);
                }
                parts.add(text.text("site_field_" + key, value));
            }
        }
        return text.text(target ? "site_target" : "site_actual", parts.toString());
    }

    private static String direction(PanelText text, String value) {
        switch (value) {
            case "north":
            case "south":
            case "west":
            case "east":
                return text.text("position_" + value);
            case "up":
            case "down":
            case "none":
                return text.text("site_" + value);
            default:
                return value;
        }
    }
}
