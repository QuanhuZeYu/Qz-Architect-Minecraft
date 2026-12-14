package club.heiqi.qz_architect.client.ui;

import java.math.BigInteger;
import java.util.Locale;

import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;

/** 正常阶段与统计在页面求值时按当前语言格式化，异常定位和原文保持服务端诊断。 */
final class ConstructionText {

    private ConstructionText() {}

    static String state(PanelText text, ConstructionStatus status) {
        return status == null ? "" : text.text("state_" + status.state.name().toLowerCase(Locale.ROOT));
    }

    static String title(PanelText text, ConstructionStatus status) {
        if (status == null) return "";
        return text.text("construction_mode_" + status.mode.name().toLowerCase(Locale.ROOT)) + " · " + state(text, status);
    }

    static String stage(PanelText text, ConstructionStatus status) {
        if (status == null || !status.busy()) return "";
        return text.text("construction_stage_" + status.stage.name().toLowerCase(Locale.ROOT));
    }

    /** 未知总量不画比例；整数向下取整，避免大数溢出或最后一项尚未处理就显示 100%。 */
    static int percent(ConstructionStatus status) {
        if (status == null || status.total <= 0 || status.completed > status.total) return -1;
        return BigInteger.valueOf(status.completed).multiply(BigInteger.valueOf(100))
            .divide(BigInteger.valueOf(status.total)).intValue();
    }

    static String progress(PanelText text, ConstructionStatus status) {
        if (status == null) return "";
        int percent = percent(status);
        if (status.total <= 0) return text.text("construction_processed", count(status.completed));
        String amount = text.text("restore_progress", count(status.completed), count(status.total));
        return percent < 0 ? amount : text.text("construction_ratio", amount, percent);
    }

    static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    static String detail(PanelText text, ConstructionStatus status) {
        if (status == null) return "";
        StringBuilder result = new StringBuilder();
        if (status.mode == ConstructionStatus.Mode.CREATIVE && status.statistics.errors > 0) {
            append(result, text.text("construction_errors", count(status.statistics.errors)));
        }
        if (status.state == ConstructionStatus.State.CANCELLED
            || status.state == ConstructionStatus.State.COMPLETE_WITH_ERRORS) {
            append(result, text.text("construction_preserved"));
        }
        for (ConstructionStatus.Diagnostic diagnostic : status.diagnostics) {
            append(result, text.text("construction_diagnostic_" + diagnostic.kind.name().toLowerCase(Locale.ROOT),
                diagnostic.context, diagnostic.message));
        }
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
