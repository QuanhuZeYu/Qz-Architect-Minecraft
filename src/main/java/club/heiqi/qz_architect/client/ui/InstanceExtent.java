package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 实例变换只交换轴和改变符号，对角格即可确定完整世界格范围，分层与透明度不裁剪施工。 */
final class InstanceExtent {

    private InstanceExtent() {}

    static String range(PanelText text, InstanceFacts facts) {
        if (facts == null) return "";
        long[] first = facts.transform.cell(0, 0, 0);
        long[] last = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
        return text.text("workspace_extent",
            Math.min(first[0], last[0]), Math.min(first[1], last[1]), Math.min(first[2], last[2]),
            Math.max(first[0], last[0]), Math.max(first[1], last[1]), Math.max(first[2], last[2]));
    }
}
