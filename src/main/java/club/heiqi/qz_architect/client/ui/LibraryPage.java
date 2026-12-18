package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.InstanceView;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.client.ToolReach;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.control.SceneMasterDetail;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneScrollViewport;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.image.ImageSource;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 浏览与实例管理各有独立内容区；选择更新详情，输入、分页与页面节点持续复用。 */
final class LibraryPage {

    private LibraryPage() {}

    static void open(ClientRuntime client, long[] target, double[] look, boolean instances) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null || !mc.thePlayer.isEntityAlive()) return;
        GuiScreen origin = mc.currentScreen;
        World world = mc.theWorld;
        EntityPlayer player = mc.thePlayer;
        int dimension = player.dimension;
        ToolSession session = client.session();
        long[] point = target.clone();
        double[] direction = look.clone();
        client.enqueueUi(() -> {
            if (mc.currentScreen != origin || mc.theWorld != world
                || mc.thePlayer != player
                || !player.isEntityAlive()
                || player.dimension != dimension
                || client.session() != session) return;
            Screen screen = new Screen(client, point, direction, instances);
            mc.displayGuiScreen(screen);
            if (!instances && mc.currentScreen == screen && session != null && session.ready()) {
                client.toolMotion().play(ToolAction.OPEN);
            }
        });
    }

    private static final class Screen extends MinecraftSceneScreen {

        private final ClientRuntime client;
        private final Surface[] surface;

        Screen(ClientRuntime client, long[] target, double[] look, boolean instances) {
            this(client, target, look, instances, new Surface[1]);
        }

        private Screen(ClientRuntime client, long[] target, double[] look, boolean instances, Surface[] surface) {
            super(client.uiDomain(), page -> surface[0] = new Surface(page, client, target, look, instances));
            this.client = client;
            this.surface = surface;
        }

        @Override
        public void updateScreen() {
            if (ToolPanels.leaveDeadScreen(this)) return;
            super.updateScreen();
            client.post(() -> { if (surface[0] != null) surface[0].poll(); });
        }

        @Override
        public boolean doesGuiPauseGame() {
            return false;
        }

        @Override
        public void drawDefaultBackground() {
            if (Minecraft.getMinecraft().theWorld == null) super.drawDefaultBackground();
        }
    }

    private static final class Surface implements AutoCloseable {

        private final ScenePageContext page;
        private final ClientRuntime client;
        private final PanelStyle ui;
        private final LibraryBrowser model;
        private final Signal<Boolean> instanceTab;
        private final Signal<List<SceneNode>> activeInstance;
        private final Signal<Boolean> manageBlueprint;
        private final Signal<Boolean> enlarged;
        private InstancePanel interaction;
        private ReplacementPanel replacement;
        private boolean closed, closing;

        Surface(ScenePageContext page, ClientRuntime client, long[] target, double[] look, boolean instances) {
            this.page = page;
            this.client = client;
            ui = new PanelStyle(page, ToolText::trackedText, ToolMark.LIBRARY, true, client.workbench());
            model = new LibraryBrowser(page, client, target, look);
            instanceTab = page.domain()
                .signal(instances);
            activeInstance = page.domain()
                .signal(Collections.emptyList());
            manageBlueprint = page.domain()
                .signal(false);
            enlarged = page.domain().signal(false);
            page.own(this);
            SceneNode panel = PanelStyle.full(PanelStyle.column());
            ui.surface(panel);
            SceneNode navigation = SceneAppearance.row(8).size(Size.natural(), Size.natural());
            SceneNode tabs = ui.tabs(navigation);
            tab(tabs, "library", false);
            tab(tabs, "instances", true);
            button(navigation, "settings", PanelStyle.ActionStyle.QUIET, () -> true, () -> DiagnosticsPage.open(client));
            ui.titleBar(panel, () -> ToolText.trackedText("browser"), this::context, navigation, this::leave);
            library(panel);
            instances(panel);
            SceneNode footer = ui.footer(panel);
            footer.scrollable(true)
                .clip(true)
                .bind(
                    NodeBinding.value(
                        () -> Math.max(
                            1,
                            Math.min(
                                PanelStyle.em(page) * 5,
                                page.viewportHeight()
                                    .get() / 5)),
                        (node, height) -> node.size(
                            Size.fill(1),
                            Size.natural()
                                .bounds(0, height))));
            footer.bind(
                NodeBinding.value(
                    () -> !model.message()
                        .isEmpty(),
                    SceneNode::visible));
            ui.text(footer, model::message, true);
            SceneNode browser = SceneLayouts.overlay()
                .add(ui.window(panel, () -> false));
            browser.bind(
                NodeBinding.value(
                    () -> activeInstance.get()
                        .isEmpty(),
                    SceneNode::visible));
            browser.add(LibraryManagement.confirmation(page, ui, model));
            browser.add(removeConfirmation());
            browser.add(enlargedCover());
            browser.onEscape(this::back);
            SceneNode workspace = PanelStyle.full(PanelStyle.column())
                .gap(0)
                .bind(NodeBinding.ownedChildren(activeInstance));
            workspace.bind(
                NodeBinding.value(
                    () -> !activeInstance.get()
                        .isEmpty(),
                    SceneNode::visible));
            page.mountOwned(
                SceneLayouts.overlay()
                    .add(browser)
                    .add(workspace));
            page.domain()
                .effect(page.scope(), this::showCovers);
            model.poll();
        }

        private void showCovers() {
            if (instanceTab.get() || !activeInstance.get().isEmpty()) {
                client.covers().show(Collections.emptyList(), null);
                return;
            }
            BlueprintSummary selected = model.selected.get();
            client.covers().show(model.results.get().cards, selected == null ? null : selected.identity);
        }

        private boolean wide() {
            return PanelStyle.panelWidth(page) >= PanelStyle.em(page) * 48;
        }

        private boolean interactive() {
            return !closing && !closed
                && model.actionable()
                && !model.deleting()
                && !model.instanceSearch.snapshot().get().composing
                && !model.filters.search.snapshot()
                    .get().composing
                && !model.name.snapshot()
                    .get().composing
                && !model.tags.snapshot()
                    .get().composing;
        }

        private void tab(SceneNode parent, String key, boolean instances) {
            ui.choice(parent, () -> ToolText.trackedText(key), () -> instanceTab.get() == instances,
                SceneCommand.of(this::interactive, () -> instanceTab.set(instances)));
        }

        private SceneNode section(SceneNode panel, boolean instances) {
            SceneNode section = ui.inset(PanelStyle.full(PanelStyle.column())).gap(12);
            panel.add(section);
            section.bind(NodeBinding.value(() -> instanceTab.get() == instances, SceneNode::visible));
            return section;
        }

        private void split(SceneNode parent, SceneNode list, SceneNode detail, ReadableSignal<Boolean> selected) {
            // 没有明确选择时让卡片铺满可用宽度，不为填充详情触发大型蓝图补绘。
            parent.add(SceneMasterDetail.create(page, list, detail,
                () -> new SceneMasterDetail.Policy(wide(), selected.get(),
                    PanelStyle.panelWidth(page) >= PanelStyle.em(page) * 72 ? 3 : 2, 2, 0, 0)).gap(12));
        }

        private void library(SceneNode panel) {
            SceneNode section = section(panel, false);
            // 工具栏只按窗口宽度排布；展开详情、筛选或滚动结果都不改变搜索与收藏的位置。
            SceneNode scope = model.filters.add(section, ui, this::interactive, () -> !model.operating.get(),
                () -> PanelStyle.panelWidth(page) >= PanelStyle.em(page) * 51);
            button(scope, "refresh", PanelStyle.ActionStyle.STANDARD, () -> !model.loading.get(), () -> {
                client.covers().refresh();
                model.refresh();
            });
            SceneNode list = PanelStyle.full(PanelStyle.column()), detail = PanelStyle.full(PanelStyle.column());
            split(section, list, detail, () -> model.selected.get() != null);
            SceneNode results = PanelStyle.column().gap(12);
            SceneScrollArea.Area scroll = SceneScrollArea.create(page, results);
            list.add(scroll.node());
            SceneScrollViewport viewport = SceneScrollViewport.of(page, scroll.viewport(SceneNode.Axis.COLUMN));
            ui.text(results, () -> {
                if (!model.ready.get()) return model.availability();
                if (model.loading.get() && model.results.get().cards.isEmpty()) return ToolText.trackedText("loading");
                return model.queryProblem.get();
            }, true);
            model.filters.empty(results, ui, () -> {
                ToolSession.LibraryPage result = model.results.get();
                return model.ready.get() && !model.loading.get() && model.queryProblem.get().isEmpty()
                    && result.cards.isEmpty() && result.unreadable.isEmpty();
            }, this::interactive);
            // 只有少数结果时也保持封面和操作相邻，避免独张蓝图占满宽屏。
            SceneNode rows = ui.grid(17).bind(NodeBinding.value(() -> {
                int count = Math.max(1, model.results.get().cards.size());
                return Size.fill(1).bounds(1, PanelStyle.em(page) * 24 * count);
            }, (node, width) -> node.size(width, Size.natural())));
            results.add(rows);
            rows.bind(NodeBinding.repeat(() -> model.results.get().cards, card -> card.identity.id, this::tile));
            SceneNode problems = PanelStyle.column();
            results.add(problems);
            problems.bind(NodeBinding.repeat(() -> model.results.get().unreadable, id -> id, id -> {
                SceneNode row = PanelStyle.column();
                ui.text(row, () -> ToolText.trackedText("library_unreadable", id.get()), true);
                return row;
            }));
            list.add(
                ScenePagination.create(
                    page,
                    page.theme(),
                    () -> ToolText.trackedText("page", model.cardPage.get() + 1),
                    () -> ToolText.trackedText("first_page"),
                    SceneCommand.of(() -> interactive() && !model.loading.get() && model.cardPage.get() > 0, () -> {
                        viewport.moveToPixels(0);
                        model.firstPage();
                    }),
                    () -> ToolText.trackedText("next_page"),
                    SceneCommand.of(() -> interactive() && !model.loading.get() && model.results.get().next != null,
                        () -> {
                            viewport.moveToPixels(0);
                            model.nextPage();
                        }))
                    .bind(NodeBinding.value(() -> model.cardPage.get() > 0 || model.results.get().next != null,
                        SceneNode::visible)));
            SceneNode identity = PanelStyle.column();
            detail.add(identity);
            SceneNode top = ui.bar(identity);
            ui.heading(PanelStyle.cell(top), "blueprint_detail");
            button(top, "back_list", PanelStyle.ActionStyle.QUIET, () -> true, () -> model.select(null));
            ui.button(top, () -> ToolText.trackedText(model.selected.get() != null && model.selected.get().marks.favorite
                ? "library_unfavorite" : "library_favorite"), PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> interactive() && model.canMark(), model::toggleFavorite))
                .bind(NodeBinding.value(() -> model.selected.get() != null, SceneNode::visible));
            ui.ellipsis(identity, () -> model.selected.get() == null ? "" : model.selected.get().name, false);
            ui.ellipsis(identity, () -> model.selected.get() == null ? "" : cardInfo(model.selected.get()), true);
            LibraryFilters.legacy(identity, ui, model.selected);
            detail.add(
                ui.pages(
                    () -> Arrays.asList(
                        new SceneTabs.Tab<>(false, () -> ToolText.trackedText("library_placement"), () -> placement()),
                        new SceneTabs.Tab<>(
                            true,
                            () -> ToolText.trackedText("tab_manage"),
                            () -> blueprintManagement())),
                    manageBlueprint,
                    next -> { if (interactive()) manageBlueprint.set(next); }));
            SceneNode actions = ui.footer(detail);
            actions.bind(NodeBinding.value(() -> !manageBlueprint.get(), SceneNode::visible));
            SceneNode buttons = ui.actions(actions);
            button(buttons, "replace_title", PanelStyle.ActionStyle.STANDARD,
                () -> !model.loading.get() && model.selected.get() != null, () -> replace(model.selected.get()));
            editParameters(buttons, model.selected, () -> true);
            ui.button(buttons, () -> ToolText.trackedText("site_adjust"), PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> interactive() && !model.loading.get(), model::adjust))
                .bind(NodeBinding.value(() -> model.selected.get() != null && model.selected.get().editable(),
                    SceneNode::visible));
            ui.button(buttons, () -> ToolText.trackedText(Boolean.TRUE.equals(model.dynamic.get())
                ? model.siteAction("site_place_", "place") : "place"), PanelStyle.ActionStyle.PRIMARY,
                SceneCommand.of(() -> interactive() && !model.loading.get() && model.selected.get() != null,
                    () -> place(model.selected.get())));
        }

        private String context() {
            if (instanceTab.get()) return ToolText.trackedText("instance_count", model.instances.get().size());
            String target = ToolText.trackedText("target", model.target[0], model.target[1], model.target[2]);
            if (model.loading.get() || !model.ready.get()) return target;
            ToolSession.LibraryPage result = model.results.get();
            String count = result.unreadable.isEmpty() ? ToolText.trackedText("library_result_count", result.cards.size())
                : ToolText.trackedText("library_mixed_count", result.cards.size(), result.unreadable.size());
            return target + "   ·   " + count;
        }

        private SceneNode tile(ReadableSignal<BlueprintSummary> card) {
            SceneNode tile = PanelStyle.column();
            SceneNode body = ui.tile(tile);
            SceneNode content = PanelStyle.column().gap(6);
            content.add(thumbnail(card));
            ReadableSignal<Boolean> selected = () -> model.selected.get() != null
                && model.selected.get().identity.equals(card.get().identity);
            SceneNode title = ui.bar(content);
            ui.strong(PanelStyle.cell(title), () -> card.get().name, 1);
            ui.check(title, selected);
            ui.entry(body, () -> card.get().name, content, selected,
                SceneCommand.of(() -> interactive() && !model.loading.get(), () -> model.select(card.get())))
                .padding(0)
                .size(Size.fill(1), Size.natural());
            SceneNode actions = ui.bar(body);
            SceneNode metadata = ui.ellipsis(PanelStyle.cell(actions), () -> cardInfo(card.get()), true);
            SceneTooltip.attach(page, metadata, () -> SceneTooltip.Content.text(cardInfo(card.get())));
            editParameters(actions, card, () -> !selected.get());
            ui.rowAction(actions, "replace_short", () -> ToolText.trackedText("replace_card", card.get().name),
                SceneCommand.of(() -> interactive() && !model.loading.get(), () -> replace(card.get())));
            ui.rowAction(actions, "library_place_now", () -> ToolText.trackedText("library_place_card", card.get().name),
                SceneCommand.of(() -> interactive() && !model.loading.get(), () -> place(card.get())));
            LibraryFilters.legacy(body, ui, card);
            return tile;
        }

        private void editParameters(SceneNode parent, ReadableSignal<BlueprintSummary> card, ReadableSignal<Boolean> show) {
            SceneNode content = PanelStyle.column().size(Size.natural(), Size.natural());
            ui.label(content, "library_edit_parameters", false);
            ReadableSignal<String> name = () -> card.get() == null ? ""
                : ToolText.trackedText("library_edit_card", card.get().name);
            SceneNode edit = ui.entry(parent, name, content, () -> false,
                SceneCommand.of(() -> interactive() && !model.loading.get() && card.get() != null && card.get().editable(),
                    () -> model.editParameters(card.get())))
                .size(Size.natural(), Size.natural())
                .bind(NodeBinding.value(() -> show.get() && card.get() != null && card.get().editable(), SceneNode::visible));
            SceneTooltip.attach(page, edit, () -> SceneTooltip.Content.text(name.get()));
        }

        private void replace(BlueprintSummary card) {
            if (!interactive() || model.loading.get() || !model.results.get().cards.contains(card)
                || replacement != null || interaction != null) return;
            try {
                model.actionProblem.set("");
                model.notice.set("");
                long[] target = ModelPage.adjustmentOrigin(ToolReach.hit(Minecraft.getMinecraft()), model.target);
                replacement = new ReplacementPanel(page, client, card, target, this::returnToLibrary, identity -> {
                    model.notice.set("replace_saved");
                    returnToLibrary();
                }, id -> ToolPanels.openInstance(client, id, ""));
                activeInstance.set(Collections.singletonList(replacement.root));
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                model.actionProblem.set(ToolText.text("graph_card_size"));
            }
        }

        private void returnToLibrary() {
            if (replacement == null) return;
            boolean refresh = replacement.saved();
            replacement.close();
            replacement = null;
            activeInstance.set(Collections.emptyList());
            if (refresh) model.refresh();
        }

        private void place(BlueprintSummary card) {
            model.place(card, () -> openInstance(InstancePanel.Section.BUILD));
        }

        private ImageSource selectedCover() {
            BlueprintSummary selected = model.selected.get();
            return selected == null ? null : client.covers().image(selected.identity);
        }

        private SceneNode thumbnail(ReadableSignal<BlueprintSummary> card) {
            SceneNode slot = imageSlot(() -> client.covers().image(card.get().identity));
            slot.bind(NodeBinding.value(() -> {
                int em = PanelStyle.em(page);
                if (PanelStyle.shortViewport(page)) return em * 5;
                return Math.min(em * 10, page.viewportHeight().get() / 9);
            }, (node, height) -> node.size(Size.fill(1), Size.fixed(height))));
            return slot;
        }

        private SceneNode imageSlot(ReadableSignal<ImageSource> source) {
            SceneNode slot = SceneLayouts.overlay().clip(true);
            // 列表预留图槽稳定行高；空源不申请图片租约。
            slot.bind(NodeBinding.<ImageSource, ImageSource>repeat(() -> {
                ImageSource image = source.get();
                return image == null ? Collections.emptyList() : Collections.singletonList(image);
            }, image -> image, image -> SceneImage.create(
                page,
                MinecraftImageServices.shared().images(),
                image,
                () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)),
                page.theme(),
                new SceneNode())));
            return slot;
        }

        private SceneNode enlargedCover() {
            SceneNode header = PanelStyle.column();
            ui.ellipsis(header, () -> model.selected.get() == null ? "" : model.selected.get().name, false);
            SceneNode image = PanelStyle.full(imageSlot(() -> enlarged.get() ? selectedCover() : null));
            SceneNode footer = SceneLayouts.wrap(8);
            SceneNode close = ui.button(footer, () -> ToolText.trackedText("close"), PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> true, () -> enlarged.set(false)));
            return SceneDialog.create(page, page.theme(), enlarged, () -> {
                int edge = Math.min(page.viewportHeight().get(), PanelStyle.em(page) * 38);
                return new SceneDialog.Options(ToolText.trackedText("library_cover_view"), edge, edge);
            }, new SceneDialog.Content(header, image, footer, close, () -> enlarged.set(false)));
        }

        private boolean coverBusy() {
            BlueprintSummary selected = model.selected.get();
            return selected != null && client.covers().busy(selected.identity);
        }

        private void coverDetail(SceneNode body) {
            ui.text(body, () -> {
                BlueprintSummary selected = model.selected.get();
                if (selected == null) return "";
                if (coverBusy()) return ToolText.trackedText("library_cover_busy");
                String problem = client.covers().problem(selected.identity);
                if (!problem.isEmpty()) return problem;
                return selectedCover() == null ? ToolText.trackedText("library_cover_empty") : "";
            }, true);
            SceneNode image = imageSlot(this::selectedCover);
            image.bind(NodeBinding.value(
                () -> Math.min(PanelStyle.em(page) * 24, Math.max(1, page.viewportHeight().get() / 3)),
                (node, edge) -> node.size(Size.fill(1), Size.fixed(edge))));
            ui.entry(body, () -> ToolText.trackedText("library_cover_view"), image, () -> false,
                SceneCommand.of(() -> interactive() && selectedCover() != null, () -> enlarged.set(true)))
                .bind(NodeBinding.value(() -> selectedCover() != null, SceneNode::visible));
        }

        private SceneNode placement() {
            SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
            SceneNode modes = ui.tabs(body);
            modes.bind(NodeBinding.value(() -> model.dynamic.get() != null, SceneNode::visible));
            ui.choice(modes, () -> ToolText.trackedText(model.siteAction("site_choose_", "route_draw")),
                () -> Boolean.TRUE.equals(model.dynamic.get()),
                SceneCommand.of(this::interactive, () -> model.dynamic.set(true)));
            ui.choice(modes, () -> ToolText.trackedText("route_original"), () -> Boolean.FALSE.equals(model.dynamic.get()),
                SceneCommand.of(this::interactive, () -> model.dynamic.set(false)));
            ui.text(body, () -> ToolText.trackedText(Boolean.TRUE.equals(model.dynamic.get())
                ? model.siteAction("site_hint_", "placement_hint") : "placement_hint"), true);
            coverDetail(body);
            return container;
        }

        private SceneNode blueprintManagement() {
            SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
            LibraryManagement.editor(body, ui, model, this::interactive);
            SceneNode preview = PanelStyle.column();
            preview.bind(NodeBinding.value(() -> model.selected.get() != null, SceneNode::visible));
            body.add(preview);
            button(
                ui.actions(preview),
                "library_cover_update",
                PanelStyle.ActionStyle.STANDARD,
                () -> !model.loading.get() && model.selected.get() != null && !coverBusy(),
                () -> client.covers().regenerate(model.selected.get().identity));
            coverDetail(preview);
            SceneNode management = ui.section(body, "library_delete", "library_manage_hint");
            management.bind(NodeBinding.value(() -> model.selected.get() != null, SceneNode::visible));
            button(
                ui.actions(management),
                "library_delete",
                PanelStyle.ActionStyle.DANGER,
                () -> !model.loading.get() && model.selected.get() != null,
                model::requestDelete);
            return container;
        }

        private void instances(SceneNode panel) {
            SceneNode section = section(panel, true);
            SceneNode list = PanelStyle.full(PanelStyle.column()), detail = PanelStyle.full(PanelStyle.column());
            SceneNode rows = PanelStyle.column();
            SceneScrollArea.Area scroll = SceneScrollArea.create(page, rows);
            SceneScrollViewport viewport = SceneScrollViewport.of(page, scroll.viewport(SceneNode.Axis.COLUMN));
            // 筛选栏在主从布局之外，开关详情不让编辑框换行或挪位。
            instanceFilters(section, viewport);
            split(section, list, detail, () -> model.selectedInstance.get() != null);
            list.add(scroll.node());
            ui.text(rows, () -> {
                if (!model.visibleInstances().isEmpty()) return "";
                return ToolText.trackedText(model.instances.get().isEmpty() ? "instances_empty" : "instance_no_results");
            }, true);
            SceneNode entries = ui.grid(21).bind(NodeBinding.value(() -> {
                int count = Math.max(1, model.visibleInstances().size());
                return Size.fill(1).bounds(1, PanelStyle.em(page) * 29 * count);
            }, (node, width) -> node.size(width, Size.natural())));
            rows.add(entries);
            entries.bind(NodeBinding.repeat(model::visibleInstances, facts -> facts.id, this::instanceTile));
            list.add(ScenePagination.create(page, page.theme(),
                () -> ToolText.trackedText("instance_pages", model.instancePage.get() + 1, model.lastInstancePage() + 1),
                () -> ToolText.trackedText("previous_page"),
                SceneCommand.of(() -> interactive() && model.instancePage.get() > 0, () -> {
                    viewport.moveToPixels(0);
                    model.turnInstances(-1);
                }),
                () -> ToolText.trackedText("next_page"),
                SceneCommand.of(() -> interactive() && model.instancePage.get() < model.lastInstancePage(),
                    () -> {
                        viewport.moveToPixels(0);
                        model.turnInstances(1);
                    }))
                .bind(NodeBinding.value(() -> model.lastInstancePage() > 0, SceneNode::visible)));
            SceneNode body = ui.scrollingPane(detail, 1);
            SceneNode heading = ui.bar(body);
            ui.heading(PanelStyle.cell(heading), "instance_detail");
            button(heading, "back_list", PanelStyle.ActionStyle.QUIET, () -> true, () -> {
                model.selectedInstance.set(null);
                model.removeConfirm.set(null);
            });
            heading.add(ui.projectionSwitch(() -> {
                InstanceView view = model.projection(model.instance());
                return view != null && view.enabled;
            }, () -> interactive() && model.projection(model.instance()) != null,
                enabled -> model.showProjection(model.instance(), enabled))
                .bind(NodeBinding.value(model::currentDimension, SceneNode::visible)));
            SceneNode summary = PanelStyle.column().gap(3);
            body.add(summary);
            ui.strong(summary, () -> model.instance() == null ? "" : instanceTitle(model.instance()), 1.05f);
            ui.text(summary, () -> model.instance() == null || model.blueprintName(model.instance()).isEmpty()
                ? "" : size(model.instance()), false);
            ui.text(summary, () -> model.instance() == null ? ""
                : anchor(model.instance()) + (model.currentDimension() ? " · " + instanceLocation(model.instance()) : ""), true);
            ui.text(summary, () -> InstanceExtent.range(ToolText::trackedText, model.instance()), true);
            ui.text(summary, () -> model.instance() == null ? ""
                : ToolText.trackedText("instance", model.instance().id, model.instance().dimension), true);
            SceneNode actions = ui.actions(body);
            actions.bind(NodeBinding.value(model::currentDimension, SceneNode::visible));
            button(actions, "tab_materials", PanelStyle.ActionStyle.STANDARD, model::currentDimension,
                () -> openInstance(InstancePanel.Section.MATERIALS));
            button(actions, "tab_position", PanelStyle.ActionStyle.STANDARD, model::currentDimension,
                () -> openInstance(InstancePanel.Section.POSITION));
            button(actions, "open_instance", PanelStyle.ActionStyle.PRIMARY, model::currentDimension,
                () -> openInstance(InstancePanel.Section.BUILD));
            ConstructionOverview.add(body, ui, ToolText::trackedText, () -> model.construction(model.instance()));
            ui.text(
                body,
                () -> model.instance() == null || model.instance().contentProblem == null ? ""
                    : model.instance().contentProblem,
                true);
            ui.text(body, this::previewProblem, true)
                .bind(NodeBinding.value(() -> !previewProblem().isEmpty(), SceneNode::visible));
            button(
                body,
                "retry_preview",
                PanelStyle.ActionStyle.STANDARD,
                () -> model.instance() != null && client.previewFailed(model.instance().id),
                () -> client.retryPreview(model.instance().id)).bind(
                    NodeBinding.value(
                        () -> model.instance() != null && client.previewFailed(model.instance().id),
                        SceneNode::visible));
            ui.text(
                body,
                () -> model.instance() != null && !model.currentDimension()
                    ? ToolText.trackedText("instance_other_dimension", model.instance().dimension)
                    : "",
                true);
            ui.separator(body);
            SceneNode management = ui.section(body, "interaction_remove_title", "interaction_remove_hint");
            management.bind(NodeBinding.value(model::currentDimension, SceneNode::visible));
            ui.text(
                management,
                () -> model.instance() != null && !model.canRemove()
                    ? ToolText.trackedText("interaction_remove_stop_first")
                    : "",
                true);
            button(
                ui.actions(management),
                "remove",
                PanelStyle.ActionStyle.DANGER,
                model::canRemove,
                () -> model.removeConfirm.set(model.selectedInstance.get()));
        }

        private void instanceFilters(SceneNode section, SceneScrollViewport viewport) {
            SceneNode tools = PanelStyle.row(section).bind(NodeBinding.value(() -> PanelStyle.panelWidth(page)
                >= PanelStyle.em(page) * 32 ? SceneNode.Axis.ROW : SceneNode.Axis.COLUMN, SceneNode::axis));
            Runnable restart = () -> {
                viewport.moveToPixels(0);
                model.restartInstances();
            };
            SceneSearchField.View field = SceneSearchField.create(page, model.instanceSearch, page.theme(), submission -> {
                if (model.instanceSearch.accept(submission, submission.text)) restart.run();
            }, SceneTextField.SubmitPolicy.INPUT, () -> ToolText.trackedText("instance_search"),
                () -> ToolText.trackedText("search_clear"), () -> {
                    model.instanceSearch.reset("");
                    restart.run();
                });
            field.editor.bind(NodeBinding.semantics(() -> SceneSemantics.builder()
                .name(ToolText.trackedText("instance_search")).build()));
            tools.add(field.node.size(Size.fill(1), Size.natural())
                .bind(NodeBinding.value(() -> !model.operating.get(), SceneNode::enabled)));
            SceneNode tabs = ui.tabs(tools);
            instanceScope(tabs, "library_all", false, restart);
            instanceScope(tabs, "instance_local", true, restart);
        }

        private void instanceScope(SceneNode tabs, String key, boolean local, Runnable restart) {
            ui.choice(tabs, () -> ToolText.trackedText(key), () -> model.localOnly.get() == local,
                SceneCommand.of(this::interactive, () -> {
                    if (model.localOnly.get() == local) return;
                    model.localOnly.set(local);
                    restart.run();
                }));
        }

        private SceneNode instanceTile(ReadableSignal<InstanceFacts> facts) {
            SceneNode tile = PanelStyle.column();
            SceneNode owner = ui.bar(ui.tile(tile));
            SceneNode content = PanelStyle.column().gap(3);
            ui.strong(content, () -> instanceTitle(facts.get()), 1);
            ui.ellipsis(content, () -> anchor(facts.get()), false);
            ui.ellipsis(content, () -> {
                String status = instanceStatus(facts.get());
                return instanceLocation(facts.get()) + (status.isEmpty() ? "" : " · " + status);
            }, true);
            ReadableSignal<String> name = () -> instanceTitle(facts.get()) + " · " + anchor(facts.get());
            SceneNode entry = ui.entry(owner, name, content, () -> facts.get().id.equals(model.selectedInstance.get()),
                SceneCommand.of(this::interactive, () -> model.selectInstance(facts.get().id)))
                .padding(3)
                .size(Size.fill(1), Size.natural());
            SceneTooltip.attach(page, entry, () -> SceneTooltip.Content.text(name.get()));
            ReadableSignal<Boolean> local = () -> model.local(facts.get());
            ReadableSignal<Boolean> shown = () -> {
                InstanceView view = model.projection(facts.get());
                return view != null && view.enabled;
            };
            // 同一行按图标和按钮本身的宽度保留操作区，剩余宽度交给可收缩的名称。
            owner.add(VisibilityButton.create(page, shown,
                () -> ToolText.trackedText(shown.get() ? "instance_hide" : "instance_show") + " · " + name.get(),
                SceneCommand.of(() -> interactive() && model.projection(facts.get()) != null,
                    () -> model.showProjection(facts.get(), !shown.get())))
                .bind(NodeBinding.value(local, SceneNode::visible)));
            SceneNode open = ui.button(owner, () -> ToolText.trackedText("instance_open_now"),
                PanelStyle.ActionStyle.STANDARD, SceneCommand.of(() -> interactive() && local.get(), () -> {
                    model.selectInstance(facts.get().id);
                    openInstance(InstancePanel.Section.BUILD);
                })).bind(NodeBinding.value(local, SceneNode::visible));
            SceneTooltip.attach(page, open, () -> SceneTooltip.Content.text(
                ToolText.trackedText("instance_open_named", name.get())));
            return tile;
        }

        private String instanceLocation(InstanceFacts facts) {
            if (!model.local(facts)) return ToolText.trackedText("instance_dimension", facts.dimension);
            return ToolText.trackedText("instance_distance", model.distance(facts));
        }

        private String instanceStatus(InstanceFacts facts) {
            InstanceView view = model.projection(facts);
            ConstructionStatus status = model.construction(facts);
            String state = ConstructionText.state(ToolText::trackedText, status);
            if (status != null && status.busy()) {
                state += " · " + ConstructionText.progress(ToolText::trackedText, status);
            }
            if (view == null) return state;
            String projection = ToolText.trackedText(view.enabled ? "workspace_projection_visible" : "workspace_projection_hidden");
            return state.isEmpty() ? projection : projection + " · " + state;
        }

        private SceneNode removeConfirmation() {
            SceneNode header = PanelStyle.column();
            ui.heading(header, "interaction_remove_confirm_title");
            SceneNode body = PanelStyle.full(PanelStyle.column())
                .scrollable(true)
                .clip(true);
            ui.text(body, () -> model.instance() == null ? ""
                : instanceTitle(model.instance()) + " · " + anchor(model.instance()), false);
            ui.text(
                body,
                () -> model.selectedInstance.get() == null ? ""
                    : ToolText.trackedText(
                        "interaction_remove_confirm_hint",
                        PanelStyle.shortId(model.selectedInstance.get())),
                false);
            ui.text(body, model::message, true);
            SceneNode footer = SceneLayouts.wrap(8);
            SceneNode cancel = ui.button(
                footer,
                () -> ToolText.trackedText("cancel"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> !model.operating.get(), () -> model.removeConfirm.set(null)));
            ui.button(
                footer,
                () -> ToolText.trackedText("remove_confirm"),
                PanelStyle.ActionStyle.DANGER,
                SceneCommand.of(model::canRemove, model::remove));
            return SceneDialog.create(
                page,
                page.theme(),
                this::confirming,
                () -> new SceneDialog.Options(
                    ToolText.trackedText("interaction_remove_confirm_title"),
                    PanelStyle.em(page) * 38,
                    Math.max(
                        1,
                        Math.min(
                            page.viewportHeight()
                                .get() - PanelStyle.em(page) * 2,
                            PanelStyle.em(page) * 24))),
                new SceneDialog.Content(
                    header,
                    body,
                    footer,
                    cancel,
                    () -> { if (!model.operating.get()) model.removeConfirm.set(null); }));
        }

        private void openInstance(InstancePanel.Section initial) {
            if (interaction != null || !interactive() || !model.currentDimension()) return;
            interaction = InstancePage.panel(page, client, model.selectedInstance.get(), () -> {
                interaction = null;
                activeInstance.set(Collections.emptyList());
            }, this::leave, initial);
            activeInstance.set(Collections.singletonList(interaction.node()));
            interaction.poll();
        }

        private boolean back() {
            if (ui.resume()) return true;
            if (enlarged.get()) {
                enlarged.set(false);
                return true;
            }
            if (model.deleting()) {
                model.cancelDelete();
                return true;
            }
            if (confirming()) {
                if (!model.operating.get()) model.removeConfirm.set(null);
                return true;
            }
            if (!wide()) {
                if (instanceTab.get() && model.selectedInstance.get() != null) {
                    model.selectedInstance.set(null);
                    return true;
                }
                if (!instanceTab.get() && model.selected.get() != null) {
                    model.select(null);
                    return true;
                }
            }
            leave();
            return true;
        }

        private boolean confirming() {
            return model.selectedInstance.get() != null
                && Objects.equals(model.selectedInstance.get(), model.removeConfirm.get());
        }

        private String previewProblem() {
            client.previewRevision()
                .get();
            return model.instance() == null ? "" : client.previewProblem(model.instance().id);
        }

        private String cardInfo(BlueprintSummary card) {
            String size = ToolText.trackedText("size", card.sizeX, card.sizeY, card.sizeZ);
            String marked = card.marks.favorite ? ToolText.trackedText("library_starred") + " · " : "";
            return marked + size + (card.marks.tags.isEmpty() ? "" : " · " + card.marks.text());
        }

        private String size(InstanceFacts facts) {
            return ToolText.trackedText("size", facts.sizeX, facts.sizeY, facts.sizeZ);
        }

        private String instanceTitle(InstanceFacts facts) {
            String name = model.blueprintName(facts);
            return name.isEmpty() ? size(facts) : name;
        }

        private String anchor(InstanceFacts facts) {
            return ToolText.trackedText(
                "anchor",
                facts.transform.anchor(SpatialTransform.Axis.X),
                facts.transform.anchor(SpatialTransform.Axis.Y),
                facts.transform.anchor(SpatialTransform.Axis.Z));
        }

        private SceneNode button(SceneNode parent, String key, PanelStyle.ActionStyle style,
            ReadableSignal<Boolean> enabled, Runnable action) {
            return ui.button(
                parent,
                () -> ToolText.trackedText(key),
                style,
                SceneCommand.of(() -> interactive() && enabled.get(), action));
        }

        void poll() {
            if (closed) return;
            if (!model.current()) {
                leave();
                return;
            }
            model.poll();
            if (interaction != null) interaction.poll();
            if (replacement != null) replacement.poll();
        }

        private void leave() {
            if (closed || closing) return;
            closing = true;
            client.enqueueUi(() -> {
                GuiScreen active = Minecraft.getMinecraft().currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) Minecraft.getMinecraft()
                    .displayGuiScreen(null);
            });
        }

        @Override
        public void close() {
            closed = true;
            client.covers().show(Collections.emptyList(), null);
            if (interaction != null) interaction.close();
            if (replacement != null) replacement.close();
        }
    }
}
