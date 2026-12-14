package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 查询与分页围绕材料表格组织，详情继续共享同一份材料事实。 */
final class MaterialPreparationView {

    private final MaterialTableView table;
    private final SceneNode node;

    MaterialPreparationView(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port, Consumer<MaterialPreparation.Item> choose) {
        node = PanelStyle.full(PanelStyle.column())
            .gap(4);
        Runnable clearSearch = () -> {
            model.search.reset("");
            model.search("");
        };
        SceneSearchField.View search = SceneSearchField.create(page, model.search, page.theme(), submission -> {
            model.search.accept(submission, submission.text);
            model.search(submission.text);
        },
            SceneTextField.SubmitPolicy.INPUT,
            () -> text.text("materials_search"),
            () -> text.text("search_clear"),
            clearSearch);
        search.editor.bind(
            NodeBinding.semantics(
                () -> SceneSemantics.builder()
                    .name(text.text("materials_search"))
                    .build()));
        search.node.size(Size.fill(1), Size.natural())
            .bind(NodeBinding.value(model::available, SceneNode::enabled));
        SceneNode controls = SceneLayouts.wrap(4).size(Size.natural(), Size.natural());
        SceneNode filters = ui.tabs(controls)
            .bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text.text("materials_filter")).build()))
            .bind(NodeBinding.value(() -> !model.reference.get(), SceneNode::visible));
        for (MaterialPreparation.Filter value : MaterialPreparation.Filter.values()) {
            String key = "preparation_filter_" + value.name().toLowerCase(Locale.ROOT);
            ui.choice(filters, () -> text.text(key), () -> model.filter.get() == value,
                SceneCommand.of(() -> model.available() && !model.reference.get(), () -> model.filter(value)));
        }
        if (port.supportsHeldMaterial()) {
            ui.button(controls, () -> text.text(model.held.get() == null ? "materials_held" : "materials_held_clear"),
                PanelStyle.ActionStyle.STANDARD, SceneCommand.of(model::available, model::toggleHeld));
        }
        ui.button(controls, () -> text.text(model.shortages.get() ? "materials_default_order" : "materials_shortages"),
            PanelStyle.ActionStyle.STANDARD, SceneCommand.of(model::available, model::toggleShortages))
            .bind(NodeBinding.value(() -> !model.reference.get(), SceneNode::visible));
        // 分栏消费当前容器的真实约束；侧栏开合、翻译和字号变化都沿标准布局重排。
        node.add(
            SceneLayouts.split(
                search.node,
                controls,
                () -> new SceneLayouts.SplitOptions(PanelStyle.em(page) * 18, Math.max(6, PanelStyle.em(page) / 2))));
        ui.ellipsis(node, () -> {
            if (!model.hint.get().isEmpty()) return text.text(model.hint.get());
            Materials.Source item = model.held.get();
            if (item == null) return "";
            return text.text("materials_held_summary", port.materialName(item.material()),
                MaterialItemView.details(text, item.damage, item.hasTag, item.key));
        }, true).size(Size.fill(1), Size.natural());
        MaterialTrackingView.add(page, node, ui, text, model);
        ui.text(
            node,
            () -> model.unresolved.get() > 0 ? text.text("materials_partial", model.unresolved.get()) : "",
            true);
        ui.text(node, () -> {
            MaterialPreparation.Page value = model.snapshot.get();
            return value == null || value.complete ? ""
                : text.text(
                    "preparation_progress",
                    value.processedCells,
                    value.totalCells,
                    value.processedExtras,
                    value.totalExtras,
                    value.processedMergeRows);
        }, true);
        ui.text(
            node,
            () -> !model.available() ? text.text("materials_unavailable")
                : !model.problem.get()
                    .isEmpty()
                        ? model.problem.get()
                        : model.loading.get() ? text.text("preparation_loading")
                            : model.known.get() && model.rows.get()
                                .isEmpty() ? text.text("materials_no_match")
                                    : !model.known.get() ? text.text("materials_initial") : "",
            true);
        SceneNode recovery = ui.actions(node)
            .bind(NodeBinding.value(() -> model.rows.get().isEmpty() || !model.problem.get().isEmpty(), SceneNode::visible));
        ui.button(
            recovery,
            () -> text.text("search_clear"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(
                () -> model.available() && !model.search.text().get().isEmpty(),
                () -> { clearSearch.run(); search.focus.tryExecute(); }))
            .bind(NodeBinding.value(() -> !model.search.text().get().isEmpty(), SceneNode::visible));
        ui.button(
            recovery,
            () -> text.text("materials_reset_filter"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(
                () -> model.available() && !model.reference.get(),
                () -> model.filter(MaterialPreparation.Filter.ALL)))
            .bind(NodeBinding.value(() -> !model.reference.get() && model.filter.get() != MaterialPreparation.Filter.ALL, SceneNode::visible));
        ui.button(
            recovery,
            () -> text.text("materials_retry"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::canRefresh, model::refresh));
        table = new MaterialTableView(page, ui, text, model, supply, port, choose);
        node.add(table.node());
        node.add(
            ScenePagination.create(
                page,
                page.theme(),
                () -> text.text("page", model.index.get() + 1),
                () -> text.text("first_page"),
                SceneCommand.of(() -> model.canRead() && model.index.get() > 0, model::first),
                () -> text.text("next_page"),
                SceneCommand.of(() -> model.canRead() && model.next.get() != null, model::next))
                .bind(NodeBinding.value(() -> model.index.get() > 0 || model.next.get() != null, SceneNode::visible)));
    }

    SceneNode node() {
        return node;
    }

    void focus(String key) {
        table.focus(key);
    }

    static String state(MaterialPreparation.Item item, MaterialPreparationModel model, MaterialSupplyModel supply) {
        if (MaterialPreparationModel.estimated(model.snapshot.get())) return "materials_estimate";
        if (!model.known.get()) return "preparation_counting";
        if (!model.prefix(item).isEmpty()) return "preparation_lower_bound";
        if (item.missing == 0) return "preparation_ready";
        if (supply.creative()) return "preparation_create";
        return item.available > 0 ? "preparation_can_load" : "preparation_missing";
    }
}
