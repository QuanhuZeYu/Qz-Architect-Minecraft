package club.heiqi.qz_architect.client.ui;

import java.util.Collections;

import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 详情复用页面级数量草稿，选择或窗口重排不把操作状态放进虚拟卡片。 */
final class MaterialDetailView {

    private MaterialDetailView() {}

    static SceneNode create(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port) {
        SceneNode body = PanelStyle.column();
        ui.text(body, () -> model.selected.get() == null ? text.text("preparation_select_hint") : "", true);
        // 列表绑定独占自己的子节点，空态提示保留在外层。
        SceneNode selection = PanelStyle.column();
        body.add(selection);
        selection.bind(
            NodeBinding.repeat(
                () -> model.selected.get() == null ? Collections.emptyList()
                    : Collections.singletonList(model.selected.get()),
                item -> item.key,
                item -> content(page, ui, text, model, supply, port, item)));
        return SceneScrollArea.create(page, body)
            .node();
    }

    private static SceneNode content(ScenePageContext page, PanelStyle ui, PanelText text,
        MaterialPreparationModel model, MaterialSupplyModel supply, InstancePort port,
        ReadableSignal<MaterialPreparation.Item> item) {
        SceneNode body = PanelStyle.column()
            .gap(4);
        SceneNode header = PanelStyle.row(8);
        body.add(header);
        header.add(
            port.materialIcon(page, () -> item.get().material)
                .bind(
                    NodeBinding.value(
                        () -> PanelStyle.em(page) * 3,
                        (node, size) -> node.size(Size.fixed(size), Size.fixed(size)))));
        SceneNode names = PanelStyle.cell(header)
            .clip(true);
        ui.text(names, () -> port.materialName(item.get().material), false);
        MaterialItemView.describe(page, header, text, port, () -> item.get().material);
        ui.text(names, () -> model.reference.get() ? ""
            : text.text(MaterialPreparationView.state(item.get(), model, supply)), true);
        if (port.canLocate()) {
            SceneNode actions = PanelStyle.column().size(Size.natural(), Size.natural());
            header.add(actions);
            SceneNode locate = ui.button(actions,
                () -> text.text(model.usage.reading.get() ? "materials_cancel_use" : "materials_find_use"),
                PanelStyle.ActionStyle.STANDARD, SceneCommand.of(
                    () -> model.usage.reading.get() || model.canRead() && port.canLocate(),
                    () -> model.usage.toggle(text)));
            SceneTooltip.attach(page, locate, () -> SceneTooltip.Content.text(text.text("materials_use_hint")));
            ui.text(body, model.usage.problem, true);
        }
        metrics(ui, text, body, port, item, model);
        SceneNode transfer = PanelStyle.column().gap(4)
            .bind(NodeBinding.value(() -> !model.reference.get(), SceneNode::visible));
        body.add(transfer);
        SceneNode quantity = PanelStyle.row(6);
        transfer.add(quantity);
        SceneNode quantityLabel = ui.label(quantity, "preparation_quantity", false)
            .size(Size.natural(), Size.natural());
        quantity.add(
            SceneTextField
                .create(
                    page,
                    model.amount,
                    page.theme(),
                    () -> !model.canTransfer(),
                    submission -> model.amount.accept(submission, submission.text),
                    SceneTextField.SubmitPolicy.INPUT,
                    () -> text.text("preparation_quantity"))
                .bind(
                    NodeBinding.semantics(
                        () -> SceneSemantics.builder()
                            .labelledBy(quantityLabel)
                            .build())));
        ui.text(transfer, () -> model.quantity() > 0 ? "" : text.text("preparation_quantity_error"), true);
        SceneNode shortcuts = ui.actions(transfer);
        ui.button(
            shortcuts,
            () -> text.text("preparation_use_loadable"),
            PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(
                () -> model.loadable(item.get()) > 0,
                () -> model.amount.reset(Long.toString(model.loadable(item.get())))));
        ui.button(
            shortcuts,
            () -> text.text("preparation_use_stored"),
            PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> item.get().stored > 0, () -> model.amount.reset(Long.toString(item.get().stored))));
        SceneNode actions = ui.actions(transfer);
        SceneNode load = ui.retainedButton(
            actions,
            () -> text.text("preparation_load_amount"),
            PanelStyle.ActionStyle.PRIMARY,
            () -> model.loadable(item.get()) > 0 && !supply.locked(),
            SceneCommand.of(
                () -> model.canTransfer() && model.quantity() > 0,
                () -> model.replenish(item.get(), model.quantity())));
        SceneTooltip.attach(
            page,
            load,
            () -> SceneTooltip.Content
                .text(text.text(supply.creative() ? "supply_create_hint" : "supply_replenish_hint")));
        ui.retainedButton(
            actions,
            () -> text.text("preparation_withdraw_amount"),
            PanelStyle.ActionStyle.STANDARD,
            () -> item.get().stored > 0 && !supply.locked(),
            SceneCommand.of(
                () -> model.canTransfer() && model.quantity() > 0,
                () -> model.withdraw(item.get(), model.quantity())));
        return body;
    }

    private static void metrics(PanelStyle ui, PanelText text, SceneNode parent, InstancePort port,
        ReadableSignal<MaterialPreparation.Item> item, MaterialPreparationModel model) {
        ReadableSignal<String> unit = () -> MaterialItemView.unit(text, port, item.get().material);
        ReadableSignal<Boolean> estimate = () -> MaterialPreparationModel.estimated(model.snapshot.get());
        SceneNode first = PanelStyle.row(8);
        SceneNode second = PanelStyle.row(8);
        parent.add(first).add(second);
        metric(ui, text, first, unit,
            () -> estimate.get() ? "materials_estimate_demand" : !model.prefix(item.get()).isEmpty() ? "preparation_counted"
                : model.reference.get() ? "preparation_required" : "preparation_remaining",
            () -> item.get().material.count);
        metric(ui, text, first, unit, () -> "preparation_stored", () -> item.get().stored)
            .bind(NodeBinding.value(() -> !model.reference.get(), SceneNode::visible));
        second.bind(NodeBinding.value(() -> !model.reference.get(), SceneNode::visible));
        metric(ui, text, second, unit, () -> "preparation_available", () -> item.get().available);
        metric(ui, text, second, unit,
            () -> estimate.get() ? "materials_estimate_gap" : model.prefix(item.get()).isEmpty() ? "preparation_shortage"
                : "preparation_missing_counted",
            () -> item.get().missing);
    }

    private static SceneNode metric(PanelStyle ui, PanelText text, SceneNode parent, ReadableSignal<String> unit,
        ReadableSignal<String> label, ReadableSignal<Long> value) {
        SceneNode cell = PanelStyle.cell(parent);
        ui.text(cell, () -> text.text("preparation_metric", text.text(label.get()), value.get(), unit.get()), false);
        return cell;
    }
}
