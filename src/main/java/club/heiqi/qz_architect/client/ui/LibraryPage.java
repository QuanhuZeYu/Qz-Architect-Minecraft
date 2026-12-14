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
import club.heiqi.qz_architect.client.item.ToolMotion;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.control.SceneMasterDetail;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.image.ImageSource;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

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
            mc.displayGuiScreen(null);
            Screen screen = new Screen(client, point, direction, instances);
            mc.displayGuiScreen(screen);
            if (!instances && mc.currentScreen == screen && session != null && session.ready()) {
                client.toolMotion().play(ToolMotion.Action.OPEN);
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
        private final SceneEditState search;
        private final Signal<List<SceneNode>> activeInstance;
        private final Signal<Boolean> manageBlueprint;
        private final Signal<Boolean> enlarged;
        private InstancePanel interaction;
        private boolean closed, closing;

        Surface(ScenePageContext page, ClientRuntime client, long[] target, double[] look, boolean instances) {
            this.page = page;
            this.client = client;
            ui = new PanelStyle(page, ToolText::trackedText);
            model = new LibraryBrowser(page, client, target, look);
            instanceTab = page.domain()
                .signal(instances);
            search = new SceneEditState(page.domain(), "");
            activeInstance = page.domain()
                .signal(Collections.emptyList());
            manageBlueprint = page.domain()
                .signal(false);
            enlarged = page.domain().signal(false);
            page.own(this);
            SceneNode panel = PanelStyle.full(PanelStyle.column());
            ui.surface(panel);
            SceneNode header = ui.titleBar(panel, () -> ToolText.trackedText("browser"), null, this::leave);
            SceneNode navigation = ui.actions(header);
            SceneNode tabs = ui.tabs(navigation);
            tab(tabs, "library", false);
            tab(tabs, "instances", true);
            button(
                navigation,
                "settings",
                PanelStyle.ActionStyle.QUIET,
                () -> true,
                () -> DiagnosticsPage.open(client));
            ui.label(navigation, "target", true, model.target[0], model.target[1], model.target[2])
                .size(Size.natural(), Size.natural())
                .bind(NodeBinding.value(() -> !instanceTab.get(), SceneNode::visible));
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
                .add(PanelStyle.frame(page, panel));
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
                && !search.snapshot()
                    .get().composing
                && !model.name.snapshot()
                    .get().composing
                && !model.tags.snapshot()
                    .get().composing;
        }

        private void tab(SceneNode parent, String key, boolean instances) {
            SceneNode content = PanelStyle.column()
                .size(Size.natural(), Size.natural());
            ui.label(content, key, false);
            ui.entry(
                parent,
                () -> ToolText.trackedText(key),
                content,
                () -> instanceTab.get() == instances,
                SceneCommand.of(this::interactive, () -> instanceTab.set(instances)))
                .size(Size.natural(), Size.natural());
        }

        private SceneNode section(SceneNode panel, boolean instances) {
            SceneNode section = PanelStyle.full(PanelStyle.column())
                .padding(12);
            panel.add(section);
            section.bind(NodeBinding.value(() -> instanceTab.get() == instances, SceneNode::visible));
            return section;
        }

        private void split(SceneNode parent, SceneNode list, SceneNode detail, ReadableSignal<Boolean> selected) {
            // 没有明确选择时让卡片铺满可用宽度，不为填充详情触发大型蓝图补绘。
            parent.add(SceneMasterDetail.create(page, list, detail,
                () -> new SceneMasterDetail.Policy(wide(), selected.get(), 2, 3, 0, 0)).gap(6));
        }

        private void library(SceneNode panel) {
            SceneNode section = section(panel, false);
            SceneNode list = PanelStyle.full(PanelStyle.column()), detail = PanelStyle.full(PanelStyle.column());
            split(section, list, detail, () -> model.selected.get() != null);
            SceneNode toolbar = PanelStyle.row(8);
            list.add(toolbar);
            SceneNode field = SceneSearchField.create(page, search, page.theme(), submission -> {
                search.accept(submission, submission.text);
                model.search(submission.text);
            },
                SceneTextField.SubmitPolicy.INPUT,
                () -> ToolText.trackedText("search"),
                () -> ToolText.trackedText("search_clear"),
                () -> {
                    search.reset("");
                    model.search("");
                }).node.bind(NodeBinding.value(() -> !model.operating.get(), SceneNode::enabled));
            toolbar.add(field);
            SceneTooltip.attach(page, field, () -> SceneTooltip.Content.text(ToolText.trackedText("library_search_hint")));
            SceneNode refresh = button(
                toolbar,
                "refresh",
                PanelStyle.ActionStyle.STANDARD,
                () -> !model.loading.get(),
                () -> {
                    client.covers().refresh();
                    model.refresh();
                });
            refresh.bind(
                NodeBinding
                    .value(() -> PanelStyle.em(page) * 6, (n, width) -> n.size(Size.fixed(width), Size.natural())));
            toolbar.bind(
                NodeBinding
                    .value(this::wide, (node, value) -> node.axis(value ? SceneNode.Axis.ROW : SceneNode.Axis.COLUMN)));
            SceneNode scope = ui.actions(list);
            ui.choice(scope, () -> ToolText.trackedText("library_all"), () -> !model.favoritesOnly.get(),
                SceneCommand.of(this::interactive, () -> model.favorites(false)));
            ui.choice(scope, () -> ToolText.trackedText("library_only_favorites"), model.favoritesOnly,
                SceneCommand.of(this::interactive, () -> model.favorites(true)));
            ui.text(scope, () -> {
                ToolSession.LibraryPage result = model.results.get();
                if (result.unreadable.isEmpty()) return ToolText.trackedText("library_result_count", result.cards.size());
                return ToolText.trackedText("library_mixed_count", result.cards.size(), result.unreadable.size());
            }, true);
            SceneNode results = ui.scroll(list);
            ui.text(results, () -> {
                if (!model.ready.get()) return model.availability();
                if (model.loading.get()) return ToolText.trackedText("loading");
                if (!model.queryProblem.get().isEmpty()) return model.queryProblem.get();
                ToolSession.LibraryPage result = model.results.get();
                if (!result.cards.isEmpty() || !result.unreadable.isEmpty()) return "";
                return ToolText.trackedText(model.favoritesOnly.get() ? "library_favorites_empty" : "empty");
            }, true);
            SceneNode rows = ui.grid(18);
            results.add(rows);
            // 本页条目按蓝图身份协调，选择、加载和状态更新复用既有内容树。
            rows.bind(NodeBinding.repeat(() -> model.results.get().cards, card -> card.identity.id, card -> {
                SceneNode content = PanelStyle.row(8);
                content.add(thumbnail(card));
                SceneNode summary = PanelStyle.column();
                content.add(SceneLayouts.center(summary));
                SceneNode title = ui.ellipsis(summary, () -> card.get().name, false);
                SceneTooltip.attach(page, title, () -> SceneTooltip.Content.text(card.get().name));
                SceneNode metadata = ui.ellipsis(summary, () -> cardInfo(card.get()), true);
                SceneTooltip.attach(page, metadata, () -> SceneTooltip.Content.text(cardInfo(card.get())));
                SceneNode tile = PanelStyle.column();
                SceneNode owner = ui.card(tile).gap(6).axis(SceneNode.Axis.ROW);
                ui.entry(
                    owner,
                    () -> card.get().name,
                    content,
                    () -> model.selected.get() != null && model.selected.get().identity.equals(card.get().identity),
                    SceneCommand.of(() -> interactive() && !model.loading.get(), () -> model.select(card.get())))
                    .size(Size.fill(1), Size.natural());
                ui.rowAction(owner, "library_place_now", () -> ToolText.trackedText("library_place_card", card.get().name),
                    SceneCommand.of(() -> interactive() && !model.loading.get(), () -> place(card.get())));
                return tile;
            }));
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
                    SceneCommand
                        .of(() -> interactive() && !model.loading.get() && model.cardPage.get() > 0, model::firstPage),
                    () -> ToolText.trackedText("next_page"),
                    SceneCommand.of(() -> interactive() && !model.loading.get() && model.results.get().next != null,
                        model::nextPage))
                    .bind(NodeBinding.value(() -> model.cardPage.get() > 0 || model.results.get().next != null,
                        SceneNode::visible)));
            SceneNode identity = PanelStyle.column();
            detail.add(identity);
            SceneNode top = PanelStyle.row(identity);
            ui.heading(PanelStyle.cell(top), "blueprint_detail");
            button(top, "back_list", PanelStyle.ActionStyle.QUIET, () -> true, () -> model.select(null));
            ui.button(top, () -> ToolText.trackedText(model.selected.get() != null && model.selected.get().marks.favorite
                ? "library_unfavorite" : "library_favorite"), PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> interactive() && model.canMark(), model::toggleFavorite))
                .bind(NodeBinding.value(() -> model.selected.get() != null, SceneNode::visible));
            ui.ellipsis(identity, () -> model.selected.get() == null ? "" : model.selected.get().name, false);
            ui.ellipsis(identity, () -> model.selected.get() == null ? "" : cardInfo(model.selected.get()), true);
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
            button(
                buttons,
                "place",
                PanelStyle.ActionStyle.PRIMARY,
                () -> !model.loading.get() && model.selected.get() != null,
                () -> place(model.selected.get()));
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
            slot.bind(NodeBinding.value(() -> PanelStyle.em(page) * (model.selected.get() == null ? 5 : 3),
                (node, edge) -> node.size(Size.fixed(edge), Size.fixed(edge))));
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
            coverDetail(body);
            ui.label(body, "placement_hint", true);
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
            split(section, list, detail, () -> model.selectedInstance.get() != null);
            ui.text(
                list,
                () -> ToolText.trackedText(
                    "instance_count",
                    model.instances.get()
                        .size()),
                true);
            SceneNode rows = ui.scroll(list);
            ui.label(rows, "instances_empty", true)
                .bind(
                    NodeBinding.value(
                        () -> model.instances.get()
                            .isEmpty(),
                        SceneNode::visible));
            SceneNode entries = ui.grid(18);
            rows.add(entries);
            entries.bind(NodeBinding.repeat(model::visibleInstances, facts -> facts.id, facts -> {
                SceneNode content = PanelStyle.column().gap(3);
                ui.ellipsis(content, () -> model.blueprintName(facts.get()), false);
                ui.ellipsis(content, () -> instanceTitle(facts.get()), false);
                ui.ellipsis(content, () -> anchor(facts.get()), true);
                ui.text(content, () -> instanceStatus(facts.get()), true);
                SceneNode tile = PanelStyle.column();
                SceneNode owner = ui.card(tile).gap(6).axis(SceneNode.Axis.ROW);
                ui.entry(owner, () -> instanceTitle(facts.get()), content,
                    () -> facts.get().id.equals(model.selectedInstance.get()),
                    SceneCommand.of(this::interactive, () -> model.selectInstance(facts.get().id)))
                    .size(Size.fill(1), Size.natural());
                ui.rowAction(owner, "instance_open_now",
                    () -> ToolText.trackedText("instance_open_named", instanceTitle(facts.get())),
                    SceneCommand.of(() -> interactive() && model.local(facts.get()), () -> {
                        model.selectInstance(facts.get().id);
                        openInstance(InstancePanel.Section.BUILD);
                    }));
                return tile;
            }));
            list.add(ScenePagination.create(page, page.theme(),
                () -> ToolText.trackedText("instance_pages", model.instancePage.get() + 1, model.lastInstancePage() + 1),
                () -> ToolText.trackedText("previous_page"),
                SceneCommand.of(() -> interactive() && model.instancePage.get() > 0, () -> model.turnInstances(-1)),
                () -> ToolText.trackedText("next_page"),
                SceneCommand.of(() -> interactive() && model.instancePage.get() < model.lastInstancePage(),
                    () -> model.turnInstances(1)))
                .bind(NodeBinding.value(() -> model.lastInstancePage() > 0, SceneNode::visible)));
            SceneNode body = ui.scroll(detail);
            SceneNode heading = PanelStyle.row(body);
            ui.heading(PanelStyle.cell(heading), "instance_detail");
            button(heading, "back_list", PanelStyle.ActionStyle.QUIET, () -> true, () -> {
                model.selectedInstance.set(null);
                model.removeConfirm.set(null);
            });
            heading.add(ui.projectionSwitch(() -> {
                InstanceView view = model.projection(model.instance());
                return view != null && view.enabled;
            }, () -> interactive() && model.projection(model.instance()) != null, model::showProjection)
                .bind(NodeBinding.value(model::currentDimension, SceneNode::visible)));
            ui.ellipsis(body, () -> model.blueprintName(model.instance()), false);
            ui.text(body, () -> model.instance() == null ? "" : instanceTitle(model.instance()), false);
            ui.text(body, () -> model.instance() == null ? "" : anchor(model.instance()), true);
            ui.text(body, () -> model.instance() == null ? "" : size(model.instance()), true);
            ui.text(body, () -> InstanceExtent.range(ToolText::trackedText, model.instance()), true);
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
            SceneNode actions = ui.actions(ui.footer(detail));
            button(
                actions,
                "open_instance",
                PanelStyle.ActionStyle.PRIMARY,
                model::currentDimension,
                () -> openInstance(InstancePanel.Section.BUILD));
            button(actions, "tab_materials", PanelStyle.ActionStyle.STANDARD, model::currentDimension,
                () -> openInstance(InstancePanel.Section.MATERIALS));
            button(actions, "tab_position", PanelStyle.ActionStyle.STANDARD, model::currentDimension,
                () -> openInstance(InstancePanel.Section.POSITION));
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
            return ToolText.trackedText("instance", PanelStyle.shortId(facts.id), facts.dimension);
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
        }
    }
}
