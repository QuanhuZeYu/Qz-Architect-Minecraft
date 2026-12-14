package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 分组来自本轮终态，分页仅限制长原因和坐标在作业卡片中占用的篇幅。 */
final class ConstructionReportView {

    private static final int PAGE_SIZE = 4;

    private ConstructionReportView() {}

    static void add(ScenePageContext page, SceneNode parent, PanelStyle ui, PanelText text, InstanceInteraction model,
        Consumer<ConstructionReport> showMissing) {
        SceneNode detail = ui.card(parent);
        detail.bind(NodeBinding.value(() -> hasIssues(model.construction.get()), SceneNode::visible));
        // 页码归属不可变报告；切换作业即卸载旧行及页码。
        detail.bind(NodeBinding.repeat(() -> {
            ConstructionStatus status = model.construction.get();
            return hasIssues(status) ? Collections.singletonList(status.report) : Collections.<ConstructionReport>emptyList();
        }, report -> report,
            report -> content(page, ui, text, model, report.get(), showMissing)));
    }

    private static boolean hasIssues(ConstructionStatus status) {
        ConstructionReport report = status == null ? null : status.report;
        return report != null && (!report.issues.isEmpty() || report.otherBlocked > 0 || report.unlocated > 0);
    }

    private static SceneNode content(ScenePageContext page, PanelStyle ui, PanelText text, InstanceInteraction model,
        ConstructionReport report, Consumer<ConstructionReport> showMissing) {
        SceneNode body = PanelStyle.column().gap(2);
        SceneNode heading = PanelStyle.row(body);
        ui.heading(PanelStyle.cell(heading), "construction_issues");
        // 缺料入口查询的是整个实例的当前缺口，不属于某一个问题行。
        ui.button(heading, () -> text.text("issue_missing"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.currentReport(report), () -> showMissing.accept(report)))
            .bind(NodeBinding.value(() -> {
                ConstructionStatus status = model.construction.get();
                return status != null && status.statistics.missing > 0;
            }, SceneNode::visible));
        if (report.unlocated > 0) {
            ui.label(body, "construction_issues_unlocated", true, report.unlocated);
        }
        if (report.otherBlocked > 0) {
            ui.label(body, "construction_issues_other", true, report.otherBlocked);
        }
        List<ConstructionIssue> issues = report.issues;
        if (issues.isEmpty()) {
            return body;
        }
        Signal<Integer> index = page.domain().signal(0);
        if (issues.size() > PAGE_SIZE) {
            body.add(ScenePagination.create(page, page.theme(),
                () -> text.text("page", index.get() + 1),
                () -> text.text("previous_page"),
                SceneCommand.of(() -> model.current() && index.get() > 0, () -> index.set(index.get() - 1)),
                () -> text.text("next_page"),
                SceneCommand.of(() -> model.current() && (index.get() + 1) * PAGE_SIZE < issues.size(),
                    () -> index.set(index.get() + 1))));
        }
        SceneNode rows = ui.grid(32);
        body.add(rows);
        rows.bind(NodeBinding.repeat(() -> {
            int start = index.get() * PAGE_SIZE;
            return issues.subList(start, Math.min(start + PAGE_SIZE, issues.size()));
        }, issue -> issue, issue -> row(ui, text, model, report, issue.get())));
        return body;
    }

    private static SceneNode row(PanelStyle ui, PanelText text, InstanceInteraction model, ConstructionReport report,
        ConstructionIssue issue) {
        SceneNode row = PanelStyle.column().gap(1);
        ui.text(row, () -> ConstructionText.issue(text, issue), false);
        ui.text(row, issue.reason, true);
        SceneNode actions = ui.actions(row);
        long[] cell = issue.worldCell();
        if (cell != null) {
            ui.label(actions, "construction_issue_first", true, cell[0], cell[1], cell[2])
                .size(Size.natural(), Size.natural());
            ui.button(actions, () -> text.text("issue_locate"), PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> model.canLocate(report), () -> model.locate(report, issue)));
        } else {
            ui.label(actions, "construction_issue_no_position", true).size(Size.natural(), Size.natural());
        }
        return row;
    }
}
