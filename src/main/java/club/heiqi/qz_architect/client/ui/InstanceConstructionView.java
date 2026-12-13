package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.MaterialUsage;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControlMetrics;
import club.heiqi.uilib.ui.scene.control.SceneDataTable;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneTableAppearance;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 建造页组织配置、材料入口与作业回执；状态事实仍由实例模型提供。 */
final class InstanceConstructionView {

    private enum Direction {
        X_POSITIVE(Axis.X, false), X_NEGATIVE(Axis.X, true),
        Y_POSITIVE(Axis.Y, false), Y_NEGATIVE(Axis.Y, true),
        Z_POSITIVE(Axis.Z, false), Z_NEGATIVE(Axis.Z, true);

        final Axis axis;
        final boolean reverse;

        Direction(Axis axis, boolean reverse) {
            this.axis = axis;
            this.reverse = reverse;
        }

        String key() { return "order_" + name().toLowerCase(Locale.ROOT); }
    }

    private InstanceConstructionView() {}

    static SceneNode create(ScenePageContext page, PanelStyle ui, PanelText text, InstanceInteraction model,
        InstancePort port, Runnable showMaterials, Consumer<ConstructionReport> showMissing) {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        ConstructionReportView.add(page, body, ui, text, model, showMissing);
        SceneNode columns = PanelStyle.row(12);
        columns.bind(NodeBinding.value(
            () -> PanelStyle.panelWidth(page) >= PanelStyle.em(page) * 66 ? SceneNode.Axis.ROW : SceneNode.Axis.COLUMN,
            SceneNode::axis));
        body.add(columns);
        SceneNode settings = ui.card(PanelStyle.cell(columns));
        ConstructionModeView.add(page, settings, ui, text, model);
        SceneNode order = ui.section(settings, "order_title", "order_world_hint");
        List<SceneSelect.Option<Direction>> directions = new ArrayList<>();
        for (Direction value : Direction.values()) directions.add(new SceneSelect.Option<>(value, () -> text.text(value.key())));
        order.add(SceneSelect.create(page, () -> directions, () -> direction(model.facts.get()),
            next -> model.configure(next.axis, next.reverse), () -> text.text("order_title"), page.theme())
            .size(Size.fill(1), Size.natural())
            .bind(NodeBinding.value(model::canConfigure, SceneNode::enabled)));
        SceneNode contents = ui.section(settings, "contents_title", "contents_hint");
        SceneNode inventory = ui.actions(contents);
        inventory.add(SceneSwitch.create(page, model::fillInventory, () -> text.text("contents_inventory"), page.theme(),
            model::fillInventory, false).bind(NodeBinding.value(model::canConfigure, SceneNode::enabled)));
        ui.label(inventory, "contents_inventory", false);
        SceneNode fluids = ui.actions(contents);
        fluids.add(SceneSwitch.create(page, model::fillFluids, () -> text.text("contents_fluids"), page.theme(),
            model::fillFluids, false).bind(NodeBinding.value(model::canConfigure, SceneNode::enabled)));
        ui.label(fluids, "contents_fluids", false);
        SceneNode energy = ui.actions(contents);
        energy.add(SceneSwitch.create(page, model::fillEnergy, () -> text.text("contents_energy"), page.theme(),
            model::fillEnergy, false).bind(NodeBinding.value(model::canConfigure, SceneNode::enabled)));
        ui.label(energy, "contents_energy", false);
        SceneNode links = ui.section(settings, "connections_title", "connections_hint");
        SceneNode channels = ui.actions(links);
        channels.add(SceneSwitch.create(page, model::projectChannels, () -> text.text("project_channels"), page.theme(),
            model::projectChannels, false).bind(NodeBinding.value(model::canConfigure, SceneNode::enabled)));
        ui.label(channels, "project_channels", false);
        ui.text(settings, () -> model.constructionBusy() ? text.text("order_locked") : "", true);

        SceneNode preparation = ui.card(PanelStyle.cell(columns));
        ui.text(preparation, () -> text.text(model.creative.get() ? "restore_title" : "survival_title"), false);
        ui.text(preparation, () -> text.text(!model.creative.get() ? "survival_summary"
            : model.originalOrientation() ? "restore_summary" : "restore_semantic_summary"), true);
        ui.text(preparation, () -> text.text(model.creative.get() ? "workspace_restore_steps" : "workspace_build_steps"), true);
        ui.button(ui.actions(preparation), () -> text.text(model.creative.get() ? "workspace_view_materials" : "workspace_prepare_materials"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::current, showMaterials));
        ui.label(preparation, "restore_close_hint", true);
        ui.button(ui.actions(preparation), () -> text.text("transform_reset"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.canMove() && !model.originalOrientation(), model::resetOrientation))
            .bind(NodeBinding.value(() -> !model.originalOrientation(), SceneNode::visible));

        SceneNode result = ui.card(body);
        result.bind(NodeBinding.value(() -> model.construction.get() != null, SceneNode::visible));
        ui.heading(result, "workspace_job_detail");
        ui.text(result, () -> {
            ConstructionStatus status = model.construction.get();
            return status == null ? "" : text.text("state_" + status.state.name().toLowerCase(Locale.ROOT));
        }, false);
        ui.text(result, () -> {
            ConstructionStatus status = model.construction.get();
            return status == null ? "" : text.text("restore_progress", status.completed, status.total);
        }, true);
        ui.text(result, () -> model.constructionBusy() ? text.text("workspace_progress_hint") : "", true);
        ui.text(result, () -> ConstructionText.detail(text, model.construction.get()), true);
        materialUsage(page, result, ui, text, model, port);

        SceneNode preview = ui.card(body);
        preview.bind(NodeBinding.value(() -> !port.previewProblem(model.id).isEmpty(), SceneNode::visible));
        ui.heading(preview, "preview_status");
        ui.text(preview, () -> port.previewProblem(model.id), true);
        ui.button(ui.actions(preview), () -> text.text("retry_preview"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.current() && port.previewFailed(model.id), () -> port.retryPreview(model.id)))
            .bind(NodeBinding.value(() -> port.previewFailed(model.id), SceneNode::visible));
        return container;
    }

    private static MaterialUsage.Snapshot usage(InstanceInteraction model) {
        ConstructionStatus status = model.constructionSource();
        return status == null ? MaterialUsage.Snapshot.EMPTY : status.statistics.materialUsage;
    }

    private static int usagePage(MaterialUsage.Snapshot snapshot, int requested) {
        return Math.max(0, Math.min(requested, Math.max(0, snapshot.rows - 1) / MaterialDemand.MAX_ROWS));
    }

    /** 每次只物化可见页；表格继续由UILib虚拟行管理，不复制整份统计或按显示名称归并。 */
    private static void materialUsage(ScenePageContext page, SceneNode parent, PanelStyle ui, PanelText text,
        InstanceInteraction model, InstancePort port) {
        Owner owner = page.scope().child();
        // 建造Tab卸载即关闭computed和当前页缓存，不让整页持有历次Tab的统计快照。
        SceneNode detail = PanelStyle.column().own(owner);
        parent.add(detail);
        detail.bind(NodeBinding.value(() -> {
            ConstructionStatus status = model.construction.get();
            return status != null && status.mode == ConstructionStatus.Mode.SURVIVAL;
        }, SceneNode::visible));
        ui.heading(detail, "construction_material_usage");
        ui.text(detail, () -> usage(model).rows == 0 ? text.text("construction_material_empty") : "", true);
        ui.text(detail, () -> usage(model).limited ? text.text("construction_material_limited") : "", true);
        ui.text(detail, () -> usage(model).overflow ? text.text("construction_material_overflow") : "", true);
        Signal<Integer> index = page.domain().signal(0);
        InstancePort display = port.materialScope(model::constructionSource);
        UsageWindow window = new UsageWindow(model, display, page.domain().signal(""));
        owner.own(window::close);
        ui.text(detail, () -> window.problem.get(), true);
        detail.bind(NodeBinding.value(() -> new UsageSelection(model.constructionSource(),
            usagePage(usage(model), index.get()) * MaterialDemand.MAX_ROWS), (node, selection) -> window.request(selection)));
        ReadableSignal<List<UsageRow>> rows = page.domain().computed(owner, () -> window.rows(usage(model), index.get()));
        SceneTableAppearance<UsageRow> appearance = new SceneTableAppearance<>(page, rows, page.theme(), row -> false, row -> {});
        List<SceneDataTable.Column<UsageRow, String>> columns = Arrays.asList(
            appearance.column("material", () -> Size.fill(1).bounds(PanelStyle.em(page) * 22, Integer.MAX_VALUE),
                () -> text.text("materials_column_material"), row -> {
                    SceneNode cell = PanelStyle.row(6);
                    cell.add(display.materialIcon(page, () -> row.get().material).bind(NodeBinding.value(
                        () -> Math.max(1, PanelStyle.em(page) * 3 / 2),
                        (self, size) -> self.size(Size.fixed(size), Size.fixed(size)))));
                    ui.ellipsis(cell, () -> display.materialName(row.get().material), false).size(Size.fill(1), Size.natural());
                    SceneTooltip.attach(page, cell, () -> SceneTooltip.Content.text(display.materialTooltip(row.get().material)
                        + "\n" + row.get().material.identity + "\n" + MaterialBackpackView.details(text,
                            row.get().material.damage, row.get().material.dataBytes() > 0, row.get().material.key())));
                    return cell;
                }),
            appearance.number("unit", () -> text.text("construction_material_unit"), row -> {
                String unit = display.materialUnit(row.material);
                return unit.isEmpty() ? text.text("construction_material_unit_unknown")
                    : "item".equals(unit) ? text.text("construction_material_unit_item") : "mb".equals(unit) ? "mB" : unit;
            }),
            appearance.number("used", () -> text.text("construction_material_used"), row -> Long.toString(row.usage.used)),
            appearance.number("returned", () -> text.text("construction_material_returned"), row -> Long.toString(row.usage.returned)),
            appearance.number("uncertain", () -> text.text("construction_material_uncertain"), row -> Long.toString(row.usage.uncertain)),
            appearance.column("status", () -> Size.fixed(PanelStyle.em(page) * 14),
                () -> text.text("materials_column_status"), row -> {
                    SceneNode cell = PanelStyle.column();
                    ui.text(cell, () -> row.get().usage.overflow ? text.text("construction_material_row_overflow") : "", true);
                    return cell;
                }));
        // 索引只绑定本页虚拟控件；材料身份仍由Core完整identity/damage/data行裁决。
        SceneNode table = appearance.create(row -> row.index, () -> columns).node();
        detail.add(table);
        table.bind(NodeBinding.value(() -> usage(model).rows > 0, SceneNode::visible));
        table.bind(NodeBinding.value(() -> {
            SceneControlMetrics metrics = page.theme().get().metrics(SceneControlMetrics.Kind.TABLE);
            return metrics.rowHeightEstimate * 7 + metrics.scrollbarThickness;
        }, (node, height) -> node.size(Size.fill(1), Size.fixed(height))));
        detail.add(ScenePagination.create(page, page.theme(), () -> text.text("page", usagePage(usage(model), index.get()) + 1),
            () -> text.text("first_page"), SceneCommand.of(() -> model.current() && usagePage(usage(model), index.get()) > 0,
                () -> index.set(0)),
            () -> text.text("next_page"), SceneCommand.of(() -> model.current()
                && (usagePage(usage(model), index.get()) + 1) * MaterialDemand.MAX_ROWS < usage(model).rows,
                () -> index.set(usagePage(usage(model), index.get()) + 1)))
            .bind(NodeBinding.value(() -> usage(model).rows > MaterialDemand.MAX_ROWS, SceneNode::visible)));
    }

    private static final class UsageRow {
        final int index;
        final MaterialUsage.Row usage;
        final MaterialDemand.Row material;

        UsageRow(int index, MaterialUsage.Row usage) {
            this.index = index; this.usage = usage;
            // count只供物品显示持有单件身份；三个真实long量从usage分别读取。
            material = new MaterialDemand.Row(usage.keyMaterial.identity, usage.keyMaterial.damage, 1, usage.keyMaterial.data());
        }
    }

    private static final class UsageSelection {
        final ConstructionStatus source;
        final int firstRow;

        UsageSelection(ConstructionStatus source, int firstRow) { this.source = source; this.firstRow = firstRow; }

        @Override public boolean equals(Object value) {
            return value instanceof UsageSelection && ((UsageSelection) value).source == source
                && ((UsageSelection) value).firstRow == firstRow;
        }

        @Override public int hashCode() { return 31 * System.identityHashCode(source) + firstRow; }
    }

    private static final class UsageWindow implements AutoCloseable {
        private final InstanceInteraction model;
        private final InstancePort port;
        final Signal<String> problem;
        private SingleplayerSession.Query query = SingleplayerSession.Query.NONE;
        private UsageSelection requested;
        private long version;
        private boolean closed;
        private MaterialUsage.Snapshot snapshot;
        private int index = -1;
        private List<UsageRow> visible = Collections.emptyList();

        UsageWindow(InstanceInteraction model, InstancePort port, Signal<String> problem) {
            this.model = model; this.port = port; this.problem = problem;
        }

        void request(UsageSelection selection) {
            if (closed || selection.equals(requested)) return;
            requested = selection;
            long expectedVersion = ++version;
            query.close();
            query = SingleplayerSession.Query.NONE;
            // 请求和回执都归现有UI队列；绑定计算只交接意图，不在computed中写Signal。
            port.post(() -> {
                if (!current(selection, expectedVersion)) return;
                port.presentMaterials(null);
                problem.set("");
                if (selection.source == null || selection.source.mode != ConstructionStatus.Mode.SURVIVAL
                    || selection.source.statistics.materialUsage.rows == 0) return;
                try {
                    query = port.constructionPresentation(model.id, selection.source, selection.firstRow, outcome -> port.post(() -> {
                        if (!current(selection, expectedVersion)) return;
                        if (!outcome.success()) { problem.set(outcome.error); return; }
                        MaterialPresentation.UsagePage page = outcome.value;
                        if (!page.matches(selection.source, selection.firstRow)) {
                            problem.set("施工材料描述与当前统计页不符");
                            return;
                        }
                        problem.set(page.problem);
                        port.presentMaterials(page);
                    }));
                } catch (IllegalArgumentException | IllegalStateException failure) {
                    problem.set(failure.getMessage());
                }
            });
        }

        private boolean current(UsageSelection selection, long expectedVersion) {
            return !closed && version == expectedVersion && model.current() && model.constructionSource() == selection.source;
        }

        List<UsageRow> rows(MaterialUsage.Snapshot current, int requested) {
            int selected = usagePage(current, requested);
            if (snapshot == current && index == selected) return visible;
            int start = selected * MaterialDemand.MAX_ROWS, end = Math.min(current.rows, start + MaterialDemand.MAX_ROWS);
            List<UsageRow> next = new ArrayList<>(end - start);
            for (int row = start; row < end; row++) next.add(new UsageRow(row, current.valueAt(row)));
            snapshot = current; index = selected;
            visible = Collections.unmodifiableList(next);
            return visible;
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            version++;
            query.close();
            query = SingleplayerSession.Query.NONE;
            requested = null;
            snapshot = null;
            visible = Collections.emptyList();
            port.presentMaterials(null);
        }
    }

    private static Direction direction(InstanceFacts facts) {
        if (facts == null) return null;
        for (Direction value : Direction.values())
            if (value.axis == facts.construction.axis && value.reverse == facts.construction.reverse) return value;
        throw new IllegalStateException("建造方向缺少对应选项");
    }
}
