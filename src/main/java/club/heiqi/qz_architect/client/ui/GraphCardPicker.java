package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.core.tool.ToolSession.LibraryPage;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneScrollViewport;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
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

/** 选择器只读图库摘要，图节点接收固定版本的内容身份，不创建投影实例。 */
final class GraphCardPicker implements AutoCloseable {
    private static final LibraryPage EMPTY = new LibraryPage(Collections.emptyList(), Collections.emptyList(), null);
    private final ScenePageContext page;
    private final PanelStyle ui;
    private final ClientRuntime client;
    private final ToolSession session;
    private final Consumer<ModelCard> chosen;
    private final SceneEditState search;
    private final Signal<Boolean> favorites, loading;
    private final Signal<LibraryPage> results;
    private final Signal<BlueprintSummary> unsupported;
    private final Signal<Integer> number;
    private final Signal<String> problem;
    private ToolSession.Query query = ToolSession.Query.NONE;
    private boolean closed;
    private long revision;

    static SceneNode create(ScenePageContext page, PanelStyle ui, ClientRuntime client, ToolSession session,
        Consumer<ModelCard> chosen, Runnable cancel) {
        GraphCardPicker picker = new GraphCardPicker(page, ui, client, session, chosen);
        return picker.panel(cancel);
    }

    private GraphCardPicker(ScenePageContext page, PanelStyle ui, ClientRuntime client, ToolSession session,
        Consumer<ModelCard> chosen) {
        this.page = page;
        this.ui = ui;
        this.client = client;
        this.session = session;
        this.chosen = chosen;
        search = new SceneEditState(page.domain(), "");
        favorites = page.domain().signal(false);
        loading = page.domain().signal(false);
        results = page.domain().signal(EMPTY);
        unsupported = page.domain().signal(null);
        number = page.domain().signal(1);
        problem = page.domain().signal("");
    }

    private SceneNode panel(Runnable cancel) {
        // 检查器早于整页替换，查询和封面由此子树释放。
        SceneNode root = PanelStyle.full(PanelStyle.column()).own(this);
        // 矮侧栏里搜索和筛选随列表滚动，避免固定工具栏吃掉结果区。
        SceneNode list = PanelStyle.column().bind(NodeBinding.value(() -> PanelStyle.em(page) / 2, SceneNode::padding));
        SceneScrollArea.Area scroll = SceneScrollArea.create(page, list);
        root.add(scroll.node());
        SceneNode top = PanelStyle.row(list);
        ui.ellipsis(PanelStyle.cell(top), () -> ToolText.trackedText("graph_card"), false);
        ui.button(top, () -> ToolText.trackedText("graph_back"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> !closed, cancel));
        filters(list);
        ui.text(list, this::status, true);
        list.add(ui.grid(18).bind(NodeBinding.repeat(() -> results.get().cards, card -> card.identity.id, this::tile)));
        list.add(PanelStyle.column().bind(NodeBinding.repeat(() -> results.get().unreadable, id -> id, id -> {
            SceneNode row = PanelStyle.column();
            ui.text(row, () -> ToolText.trackedText("library_unreadable", id.get()), true);
            return row;
        })));
        root.add(pagination(SceneScrollViewport.of(page, scroll.viewport(SceneNode.Axis.COLUMN))));
        first();
        return root;
    }

    private void filters(SceneNode list) {
        SceneNode field = SceneSearchField.create(page, search, page.theme(), submission -> {
            if (search.accept(submission, submission.text)) first();
        }, SceneTextField.SubmitPolicy.INPUT, () -> ToolText.trackedText("search"),
            () -> ToolText.trackedText("search_clear"), () -> {
                search.reset("");
                first();
            }).node;
        list.add(field);
        SceneTooltip.attach(page, field, () -> SceneTooltip.Content.text(ToolText.trackedText("library_search_hint")));
        SceneNode filters = ui.actions(list);
        ui.choice(filters, () -> ToolText.trackedText("library_all"), () -> !favorites.get(),
            SceneCommand.of(this::interactive, () -> filter(false)));
        ui.choice(filters, () -> ToolText.trackedText("library_only_favorites"), favorites,
            SceneCommand.of(this::interactive, () -> filter(true)));
        ui.button(filters, () -> ToolText.trackedText("refresh"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> interactive() && !loading.get(), this::first));
    }

    private SceneNode pagination(SceneScrollViewport viewport) {
        return ScenePagination.create(page, page.theme(), () -> ToolText.trackedText("page", number.get()),
            () -> ToolText.trackedText("first_page"),
            SceneCommand.of(() -> interactive() && !loading.get() && number.get() > 1, () -> {
                viewport.moveToPixels(0);
                first();
            }),
            () -> ToolText.trackedText("next_page"),
            SceneCommand.of(() -> interactive() && !loading.get() && results.get().next != null, () -> {
                viewport.moveToPixels(0);
                request(results.get().next, number.get() + 1);
            }))
            .bind(NodeBinding.value(() -> number.get() > 1 || results.get().next != null, SceneNode::visible));
    }

    private SceneNode tile(ReadableSignal<BlueprintSummary> card) {
        SceneNode content = PanelStyle.row(6);
        content.add(thumbnail(card));
        SceneNode summary = PanelStyle.column();
        content.add(SceneLayouts.center(summary));
        SceneNode title = ui.ellipsis(summary, () -> card.get().name, false);
        SceneTooltip.attach(page, title, () -> SceneTooltip.Content.text(card.get().name));
        ReadableSignal<String> size = () -> ToolText.trackedText("size", card.get().sizeX, card.get().sizeY, card.get().sizeZ);
        SceneNode dimensions = ui.ellipsis(summary, size, true);
        SceneTooltip.attach(page, dimensions, () -> SceneTooltip.Content.text(size.get()));
        SceneNode tile = PanelStyle.column();
        ui.entry(tile, () -> card.get().name, content, () -> false,
            SceneCommand.of(() -> interactive() && !loading.get(), () -> select(card.get())))
            .size(Size.fill(1), Size.natural());
        ui.text(tile, () -> unsupported.get() == card.get() ? ToolText.trackedText("graph_card_size") : "", true);
        return tile;
    }

    private SceneNode thumbnail(ReadableSignal<BlueprintSummary> card) {
        SceneNode slot = SceneLayouts.overlay().clip(true);
        slot.bind(NodeBinding.value(() -> PanelStyle.em(page) * 3,
            (node, edge) -> node.size(Size.fixed(edge), Size.fixed(edge))));
        slot.bind(NodeBinding.<ImageSource, ImageSource>repeat(() -> {
            ImageSource source = client.covers().image(card.get().identity);
            return source == null ? Collections.emptyList() : Collections.singletonList(source);
        }, source -> source, source -> SceneImage.create(page, MinecraftImageServices.shared().images(), source,
            () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)), page.theme(), new SceneNode())));
        return slot;
    }

    private void select(BlueprintSummary card) {
        if (!current() || !results.get().cards.contains(card)) return;
        ModelCard selected;
        try {
            selected = new ModelCard(card);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            // 图库尺寸是 long；不把建模器无法接收的包围盒误报为文件损坏。
            unsupported.set(card);
            return;
        }
        chosen.accept(selected);
    }

    private boolean current() {
        return !closed && session != null && client.session() == session && session.active() && session.ready();
    }

    private boolean interactive() {
        return !closed && !search.snapshot().get().composing;
    }

    private String status() {
        if (loading.get()) return ToolText.trackedText("loading");
        if (!problem.get().isEmpty()) return problem.get();
        if (!results.get().cards.isEmpty() || !results.get().unreadable.isEmpty()) return "";
        return ToolText.trackedText(favorites.get() ? "library_favorites_empty" : "empty");
    }

    private void filter(boolean value) {
        if (favorites.get() == value) return;
        favorites.set(value);
        first();
    }

    private void first() {
        request(null, 1);
    }

    private void request(UUID cursor, int index) {
        if (closed) return;
        long ticket = ++revision;
        query.close();
        query = ToolSession.Query.NONE;
        releasePage();
        unsupported.set(null);
        results.set(EMPTY);
        number.set(index);
        problem.set("");
        loading.set(true);
        if (!current()) {
            loading.set(false);
            problem.set(ToolController.sessionProblem(session));
            return;
        }
        try {
            query = session.library(search.text().get(), favorites.get(), cursor,
                result -> client.post(() -> accept(ticket, result)));
        } catch (IllegalStateException failure) {
            loading.set(false);
            problem.set(failure.getMessage());
        }
    }

    private void accept(long ticket, ToolSession.Outcome<LibraryPage> result) {
        // 取消查询时回执可能已经进入客户端队列。
        if (ticket != revision || !current()) return;
        query = ToolSession.Query.NONE;
        loading.set(false);
        if (!result.success()) {
            problem.set(result.error);
            return;
        }
        results.set(result.value);
        client.covers().show(result.value.cards, null);
    }

    private void releasePage() {
        if (client.session() == session && !results.get().cards.isEmpty()) {
            client.covers().show(Collections.emptyList(), null);
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        query.close();
        releasePage();
    }
}
