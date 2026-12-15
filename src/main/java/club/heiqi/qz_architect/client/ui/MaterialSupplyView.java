package club.heiqi.qz_architect.client.ui;

import java.util.StringJoiner;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneGrid;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneScrollbar;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 实例库存与背包各自维护展示和操作；同页排版归材料工作区。 */
final class MaterialSupplyView {

    private MaterialSupplyView() {}

    static SceneNode status(ScenePageContext page, PanelStyle ui, PanelText text, MaterialSupplyModel model) {
        SceneNode status = PanelStyle.column()
            .gap(2);
        ui.text(
            status,
            () -> model.moving.get() ? text.text("supply_transferring")
                : model.loading.get() ? text.text("supply_loading")
                    : !model.available() ? text.text("unavailable") : "",
            true);
        ui.text(status, () -> model.locked() ? text.text("supply_locked") : "", true);
        ui.text(status, model.problem, false);
        ui.text(status, () -> feedback(text, model), false);
        SceneNode feedback = SceneScrollArea.create(page, status)
            .node()
            .bind(NodeBinding.value(() -> {
                return model.moving.get() || model.loading.get()
                    || !model.available()
                    || model.locked()
                    || !model.problem.get()
                        .isEmpty()
                    || model.result.get() != null;
            }, SceneNode::visible));
        feedback.bind(
            NodeBinding.value(
                () -> PanelStyle.em(page) * (PanelStyle.shortViewport(page) ? 2 : 3),
                (node, height) -> node.size(Size.fill(1), Size.fixed(height))));
        return feedback;
    }

    private static String feedback(PanelText text, MaterialSupplyModel model) {
        Materials.Result result = model.result.get();
        if (result == null) return "";
        StringJoiner feedback = new StringJoiner(" · ");
        String name = model.operationName();
        if (!name.isEmpty()) feedback.add(name);
        if (result.total != null) {
            String action = model.filling.get() ? "supply_filled" : "supply_withdrawn";
            feedback.add(text.text(action, result.total.actualMoved, result.total.requested));
        }
        if (result.code == Materials.Code.STALE) feedback.add(text.text("supply_changed"));
        if (result.unresolved > 0) feedback.add(text.text("supply_unresolved", result.unresolved));
        if (result.reconstructionUnavailable) feedback.add(text.text("supply_reconstruction_unavailable"));
        if (!result.diagnostic.isEmpty()) feedback.add(result.diagnostic);
        return feedback.toString();
    }

    static SceneNode inventory(ScenePageContext page, PanelStyle ui, PanelText text, MaterialSupplyModel model,
        InstancePort port) {
        SceneNode container = PanelStyle.full(PanelStyle.column());
        ui.label(container, "supply_withdraw_hint", true)
            .bind(NodeBinding.value(() -> !PanelStyle.shortViewport(page), SceneNode::visible));
        SceneNode body = PanelStyle.column();
        container.add(body);
        ui.text(
            body,
            () -> model.snapshot.get() != null && model.rows.get()
                .isEmpty() ? text.text("supply_inventory_empty") : "",
            true);
        SceneNode grid = SceneVirtualList.create(page, model.rows, row -> row.key,
            row -> stored(page, ui, text, model, port, row), () -> {
                int em = PanelStyle.em(page);
                int gap = gridGap(page);
                return new SceneVirtualList.Options().grid(new SceneGrid.Policy(em * 18, gap, gap * 2))
                    .estimatedRowHeight(em * 14)
                    .overscan(em * 3);
            }).node().bind(NodeBinding.value(() -> gridGap(page), SceneNode::padding));
        container.add(PanelStyle.full(PanelStyle.row(0)).add(grid).add(SceneScrollbar.create(page, grid)));
        container.add(
            ScenePagination.create(
                page,
                page.theme(),
                () -> text.text("page", model.index.get() + 1),
                () -> text.text("first_page"),
                SceneCommand.of(() -> model.canRead() && model.index.get() > 0, model::first),
                () -> text.text("next_page"),
                SceneCommand.of(() -> model.canRead() && model.hasNext(), model::next))
                .bind(NodeBinding.value(() -> model.index.get() > 0 || model.hasNext(), SceneNode::visible)));
        return container;
    }

    private static int gridGap(ScenePageContext page) {
        return Math.max(6, PanelStyle.em(page) / 2);
    }

    private static SceneNode stored(ScenePageContext page, PanelStyle ui, PanelText text, MaterialSupplyModel model,
        InstancePort port, ReadableSignal<Materials.Row> row) {
        Owner owner = page.scope()
            .child();
        ReadableSignal<MaterialDemand.Row> display = page.domain()
            .computed(
                owner,
                () -> row.get()
                    .material());
        ReadableSignal<String> name = page.domain()
            .computed(
                owner,
                () -> MaterialItemView.name(
                    port,
                    display.get(),
                    row.get()
                        .displayProblem()));
        SceneNode holder = PanelStyle.column()
            .own(owner), card = ui.card(holder);
        card.padding(0);
        SceneNode content = PanelStyle.row(6);
        content.add(
            MaterialItemView.create(
                page,
                port,
                display,
                () -> row.get()
                    .displayProblem())
                .bind(
                    NodeBinding.value(
                        () -> PanelStyle.em(page) * 2,
                        (node, size) -> node.size(Size.fixed(size), Size.fixed(size)))));
        SceneNode names = PanelStyle.cell(content)
            .clip(true);
        ui.ellipsis(names, name, false)
            .size(Size.fill(1), Size.natural());
        ui.text(names, () -> text.text("supply_stored", row.get().stored), true);
        SceneNode action = ui
            .retainedAction(
                card,
                () -> text.text("supply_stored_card", name.get(), row.get().stored),
                content,
                () -> row.get().stored > 0,
                SceneCommand.of(() -> model.canTransfer() && row.get().stored > 0, () -> model.withdraw(row.get())))
            .size(Size.fill(1), Size.natural());
        SceneTooltip.attach(
            page,
            action,
            () -> SceneTooltip.Content.text(MaterialItemView.tooltip(text, port, display.get(),
                row.get().displayProblem(), row.get().hasTag, row.get().key) + "\n" + text.text("supply_withdraw")));
        return holder;
    }

    static SceneNode backpack(ScenePageContext page, PanelStyle ui, SceneNode slots) {
        SceneNode container = PanelStyle.full(PanelStyle.column());
        ui.label(container, "supply_fill_hint", true);
        SceneNode body = PanelStyle.column();
        body.add(slots);
        container.add(
            SceneScrollArea.create(page, body, new SceneScrollArea.Options().axes(SceneScrollArea.Axes.BOTH))
                .node());
        return container;
    }
}
