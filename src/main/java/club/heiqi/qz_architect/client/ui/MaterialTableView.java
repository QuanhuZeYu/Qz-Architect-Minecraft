package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControlMetrics;
import club.heiqi.uilib.ui.scene.control.SceneDataTable;
import club.heiqi.uilib.ui.scene.control.SceneTableAppearance;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 材料页只声明业务列和动作，网格外观、数字列与稳定键焦点由 UILib 承担。 */
final class MaterialTableView {

    private final ScenePageContext page;
    private final PanelStyle ui;
    private final PanelText text;
    private final MaterialPreparationModel model;
    private final MaterialSupplyModel supply;
    private final InstancePort port;
    private final Consumer<MaterialPreparation.Item> detail;
    private final SceneDataTable<MaterialPreparation.Item, String, String> table;

    MaterialTableView(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port, Consumer<MaterialPreparation.Item> detail) {
        this.page = page;
        this.ui = ui;
        this.text = text;
        this.model = model;
        this.supply = supply;
        this.port = port;
        this.detail = detail;
        SceneTableAppearance<MaterialPreparation.Item> appearance = new SceneTableAppearance<>(page, model.rows, page.theme(),
            this::selected, item -> {
                if (model.available()) model.select(item);
            });
        List<SceneDataTable.Column<MaterialPreparation.Item, String>> reference = Arrays.asList(
            // 名称列接收剩余宽度。长名称沿用省略与提示，数量列仍按完整数值保留宽度。
            appearance.column("material", () -> Size.fill(1).bounds(PanelStyle.em(page) * 9, Integer.MAX_VALUE),
                () -> text.text("materials_column_material"), this::material),
            appearance.column("unit", () -> Size.fixed(PanelStyle.em(page) * 4),
                () -> text.text("construction_material_unit"), this::unit),
            appearance.number("demand", () -> text.text(model.reference.get() ? "materials_column_total" : "materials_column_demand"),
                item -> model.prefix(item) + item.material.count));
        List<SceneDataTable.Column<MaterialPreparation.Item, String>> columns = new ArrayList<>(reference);
        columns.addAll(Arrays.asList(
            appearance.number("stored", () -> text.text("preparation_stored"),
                item -> Long.toString(item.stored)),
            appearance.number("available", () -> text.text("preparation_available"),
                item -> Long.toString(item.available)),
            appearance.number("missing", () -> text.text("preparation_shortage"),
                item -> model.prefix(item) + item.missing),
            appearance.column("status", () -> Size.fixed(PanelStyle.em(page) * 6),
                () -> text.text("materials_column_status"), this::status),
            appearance.column("actions", () -> Size.fixed(PanelStyle.em(page) * 5),
                () -> text.text("materials_column_actions"), this::actions)));
        table = appearance.create(item -> item.key, () -> model.reference.get() ? reference : columns);
        table.node().bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text.text("materials_table")).build()));
        table.node().bind(NodeBinding.value(() -> {
            SceneControlMetrics metrics = page.theme().get().metrics(SceneControlMetrics.Kind.TABLE);
            // 为表头、两行材料与横向滚动条保留预算；数据仍由原分页和虚拟列表按需构建。
            return metrics.rowHeightEstimate * 3 + metrics.scrollbarThickness;
        }, (node, height) -> node.size(Size.fill(1), Size.fill(1).bounds(height, Integer.MAX_VALUE))));
    }

    SceneNode node() { return table.node(); }

    void focus(String key) { table.focus(key); }

    private SceneNode material(ReadableSignal<MaterialPreparation.Item> row) {
        ReadableSignal<MaterialDemand.Row> item = () -> row.get().material;
        SceneNode holder = PanelStyle.column().gap(0);
        SceneNode choose = ui.entry(holder, () -> text.text("preparation_open", port.materialName(item.get())),
            MaterialItemView.label(page, ui, port, item), () -> selected(row.get()),
            SceneCommand.of(model::available, () -> detail.accept(row.get())))
            .size(Size.fill(1), Size.natural());
        MaterialItemView.describe(page, choose, text, port, item);
        return holder;
    }

    private SceneNode unit(ReadableSignal<MaterialPreparation.Item> row) {
        SceneNode content = PanelStyle.column().gap(0);
        ReadableSignal<String> unit = () -> MaterialItemView.unit(text, port, row.get().material);
        SceneNode label = ui.ellipsis(content, unit, true).size(Size.fill(1), Size.natural());
        SceneTooltip.attach(page, label, () -> SceneTooltip.Content.text(unit.get()));
        return content;
    }

    private SceneNode status(ReadableSignal<MaterialPreparation.Item> row) {
        SceneNode content = PanelStyle.column().gap(0);
        ui.ellipsis(content, () -> text.text(MaterialPreparationView.state(row.get(), model, supply)), true);
        return content;
    }

    private SceneNode actions(ReadableSignal<MaterialPreparation.Item> row) {
        SceneNode content = PanelStyle.row(4);
        SceneNode load = ui.retainedButton(content, () -> text.text("materials_load_row"), PanelStyle.ActionStyle.STANDARD,
            () -> model.loadable(row.get()) > 0 && !supply.locked(),
            SceneCommand.of(() -> model.canTransfer() && model.loadable(row.get()) > 0, () -> {
                model.select(row.get());
                model.replenish(row.get(), row.get().missing);
            }))
            .bind(NodeBinding.semantics(() -> SceneSemantics.builder()
                .name(text.text("materials_load_named", port.materialName(row.get().material))).build()));
        SceneTooltip.attach(page, load, () -> SceneTooltip.Content.text(
            text.text(supply.creative() ? "supply_create_hint" : "supply_replenish_hint")));
        return content;
    }

    private boolean selected(MaterialPreparation.Item row) {
        return model.selected.get() != null && row.key.equals(model.selected.get().key);
    }
}
