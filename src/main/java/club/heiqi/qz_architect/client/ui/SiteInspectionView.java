package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

import club.heiqi.qz_architect.client.SiteProjection.Filter;
import club.heiqi.qz_architect.client.SiteProjection.Summary;
import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.construction.SiteInspection.Side;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 单格对照固定在前，投影检查独立显示当前可见范围的进度和差异。 */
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
        if (model.supportsProjection()) projection(ui, text, model, body);
        return container;
    }

    private static void projection(PanelStyle ui, PanelText text, SiteInspectionModel model, SceneNode body) {
        SceneNode card = ui.card(body);
        SceneNode actions = ui.actions(card);
        ui.button(actions, () -> text.text(model.projecting() ? "site_projection_stop" : "site_projection_start"),
            PanelStyle.ActionStyle.PRIMARY, SceneCommand.of(model::canToggleProjection, model::toggleProjection));
        ui.button(actions, () -> text.text("site_projection_refresh"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::projecting, model::refreshProjection))
            .bind(NodeBinding.value(model::projecting, SceneNode::visible));
        SceneNode filters = ui.actions(card).bind(NodeBinding.value(model::projecting, SceneNode::visible));
        for (Filter filter : Filter.values()) {
            String key = "site_projection_" + filter.name().toLowerCase(Locale.ROOT);
            ui.choice(filters, () -> text.text(key), () -> model.projecting() && model.summary().filter == filter,
                SceneCommand.of(model::projecting, () -> model.filter(filter)));
        }
        ui.text(card, () -> progress(text, model.summary()), false);
        ui.text(card, () -> counts(text, model.summary()), false);
        ui.text(card, () -> example(text, model.summary()), true);
    }

    private static String progress(PanelText text, Summary range) {
        if (range == null) return "";
        StringJoiner lines = new StringJoiner("\n");
        if (range.problem != null && !range.problem.isEmpty()) lines.add(range.problem);
        lines.add(text.text("site_projection_progress", range.total, range.finished, range.total - range.finished,
            range.matching));
        if (range.limited) lines.add(text.text("site_projection_limited", range.total, range.available));
        return lines.toString();
    }

    private static String counts(PanelText text, Summary range) {
        if (range == null) return "";
        return text.text("site_projection_counts", range.missing, range.occupied, range.different) + " · "
            + text.text("site_projection_uncertain", range.unchecked + range.unsupported, range.unchecked,
                range.unsupported);
    }

    private static String example(PanelText text, Summary range) {
        if (range == null || range.example == null) return "";
        if (range.filter != Filter.DIFFERENCES && range.filter != Filter.DIFFERENT && range.filter != Filter.ALL) {
            return "";
        }
        Result result = range.example;
        Cell cell = result.cell;
        return text.text("site_projection_example", cell.x, cell.y, cell.z) + "\n" + side(text, result, true)
            + "\n" + side(text, result, false);
    }

    private static String status(PanelText text, SiteInspectionModel model) {
        if (model.missed.get()) return text.text("site_missed");
        Cell cell = model.cell.get();
        if (cell == null) return model.projecting() ? "" : text.text("site_hint");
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
