package club.heiqi.qz_architect.client.ui;

import java.util.Locale;

import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;

/** 正常阶段与统计在页面求值时按当前语言格式化，异常定位和原文保持服务端诊断。 */
final class ConstructionText {

    private ConstructionText() {}

    static String detail(PanelText text, ConstructionStatus status) {
        if (status == null) return "";
        StringBuilder result = new StringBuilder(
            text.text(
                "construction_mode_" + status.mode.name()
                    .toLowerCase(Locale.ROOT)));
        append(
            result,
            text.text(
                "construction_stage_" + status.stage.name()
                    .toLowerCase(Locale.ROOT)));
        ConstructionStatus.Statistics stats = status.statistics;
        if (status.mode == ConstructionStatus.Mode.SURVIVAL) {
            append(
                result,
                text.text(
                    "construction_build_statistics",
                    stats.placedActions,
                    stats.satisfiedOnCheck));
            long skipped = Math.addExact(Math.addExact(stats.missing, stats.conflicts), stats.unsupported);
            if (skipped > 0) {
                append(result, text.text("construction_skipped", skipped, stats.missing, stats.conflicts, stats.unsupported));
            }
            if (stats.errors > 0) {
                append(result, text.text("construction_item_errors", stats.errors));
            }
        } else if (stats.errors > 0) append(result, text.text("construction_errors", stats.errors));
        if (status.state == ConstructionStatus.State.CANCELLED
            || status.state == ConstructionStatus.State.COMPLETE_WITH_ERRORS)
            append(result, text.text("construction_preserved"));
        for (ConstructionStatus.Diagnostic diagnostic : status.diagnostics) append(
            result,
            text.text(
                "construction_diagnostic_" + diagnostic.kind.name()
                    .toLowerCase(Locale.ROOT),
                diagnostic.context,
                diagnostic.message));
        return result.toString();
    }

    static String issue(PanelText text, ConstructionIssue issue) {
        return text.text("construction_issue_" + issue.status.name().toLowerCase(Locale.ROOT), issue.count, issue.identity);
    }

    private static void append(StringBuilder result, String line) {
        if (result.length() > 0) result.append('\n');
        result.append(line);
    }
}
