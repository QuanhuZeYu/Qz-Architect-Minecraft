package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.material.MaterialPreparation.Filter;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 模式和更新阶段合并为摘要；待校验等非零缺口仍直接展示。 */
final class MaterialTrackingView {

    private MaterialTrackingView() {}

    static void add(ScenePageContext context, SceneNode parent, PanelStyle ui, PanelText text,
        MaterialPreparationModel model) {
        SceneNode summary = ui.ellipsis(parent, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            if (page == null) return "";
            String scope = text.text("materials_scope",
                text.text(page.tracking == Tracking.STATIC ? "tracking_static_short" : "tracking_dynamic_short"),
                text.text(page.remaining ? "materials_remaining" : "materials_total"));
            if (MaterialPreparationModel.estimated(page)) return scope + " · " + text.text("materials_estimate");
            if (!page.complete || page.unresolved > 0) return scope + " · " + text.text("preparation_lower_bound");
            if (!page.remaining) return scope;
            if (page.refreshing || model.loading.get()) return scope + " · " + text.text("materials_refreshing");
            if (!model.problem.get().isEmpty() || page.rows.isEmpty()) return scope;
            return scope + " · " + counts(text, page);
        }, true).size(Size.fill(1), Size.natural());
        SceneTooltip.attach(context, summary, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            return SceneTooltip.Content.text(page == null ? "" : text.text("materials_scope",
                text.text(page.tracking == Tracking.STATIC ? "tracking_static" : "tracking_dynamic"),
                text.text(page.remaining ? "materials_remaining" : "materials_total"))
                + (page.remaining ? "\n" + verification(text, page) : ""));
        });
        ui.text(parent, () -> {
            MaterialPreparation.Page page = model.snapshot.get();
            return page == null || !page.remaining || page.unverified == 0 && page.unloaded == 0
                && page.conflicts == 0 && page.unsupported == 0 ? "" : verification(text, page);
        }, true);
    }

    /** 只计当前结果页的材料种类；背包可补属于缺料子集，不累计跨单位的物品或资源数量。 */
    private static String counts(PanelText text, MaterialPreparation.Page page) {
        int ready = 0;
        int missing = 0;
        int available = 0;
        for (MaterialPreparation.Item item : page.rows) {
            if (!item.complete) return text.text("preparation_lower_bound");
            if (Filter.READY.accepts(item)) ready++;
            if (Filter.MISSING.accepts(item)) missing++;
            if (Filter.AVAILABLE.accepts(item)) available++;
        }
        return text.text("materials_page_counts", page.rows.size(), ready, missing, available);
    }

    private static String verification(PanelText text, MaterialPreparation.Page page) {
        String result = text.text("materials_verification", page.unverified, page.unloaded, page.conflicts, page.unsupported);
        return page.tracking == Tracking.STATIC && page.complete && page.unverified > 0
            ? result + " · " + text.text("materials_static_verify_hint") : result;
    }
}
