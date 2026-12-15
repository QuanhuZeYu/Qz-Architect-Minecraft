package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 工作台和已放实例共用一份作业读数。进度表示处理量，生存完成项只读作业回执。 */
final class ConstructionOverview {

    private ConstructionOverview() {}

    static void add(SceneNode parent, PanelStyle ui, PanelText text, ReadableSignal<ConstructionStatus> source) {
        SceneNode slot = PanelStyle.column().bind(NodeBinding.value(() -> source.get() != null, SceneNode::visible));
        parent.add(slot);
        SceneNode card = ui.card(slot);
        SceneNode header = ui.actions(card);
        ui.text(header, () -> ConstructionText.title(text, source.get()), false).size(Size.natural(), Size.natural());
        ui.text(header, () -> ConstructionText.stage(text, source.get()), true).size(Size.natural(), Size.natural());
        ui.text(card, () -> ConstructionText.progress(text, source.get()), false);
        ui.progress(card, "job_progress", () -> ConstructionText.percent(source.get()));
        SceneNode counts = ui.grid(6);
        card.add(counts);
        counts.bind(NodeBinding.value(() -> {
            ConstructionStatus status = source.get();
            return status != null && status.mode == ConstructionStatus.Mode.SURVIVAL;
        }, SceneNode::visible));
        ui.metric(counts, "construction_completed_rows", () -> stats(source).completedRows, false);
        ui.metric(counts, "construction_placed", () -> stats(source).placedActions, false);
        ui.metric(counts, "construction_satisfied", () -> stats(source).satisfiedOnCheck, false);
        ui.metric(counts, "construction_missing", () -> stats(source).missing, true);
        ui.metric(counts, "construction_conflicts", () -> stats(source).conflicts, true);
        ui.metric(counts, "construction_unsupported", () -> stats(source).unsupported, true);
        ui.metric(counts, "construction_faults", () -> stats(source).errors, true);
        ui.text(card, () -> {
            ConstructionStatus status = source.get();
            return status != null && status.busy() ? text.text("workspace_progress_hint") : "";
        }, true);
    }

    private static ConstructionStatus.Statistics stats(ReadableSignal<ConstructionStatus> source) {
        ConstructionStatus status = source.get();
        return status == null ? ConstructionStatus.Statistics.EMPTY : status.statistics;
    }
}
