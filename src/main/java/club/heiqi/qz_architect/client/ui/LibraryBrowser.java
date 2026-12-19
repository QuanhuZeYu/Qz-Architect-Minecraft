package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.InstanceView;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.client.ToolReach;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintFileName;
import club.heiqi.qz_architect.core.library.BlueprintMarks;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 页面会话持有异步查询与动作；回执按页面、世界和查询代核验，失效后丢弃。 */
final class LibraryBrowser implements AutoCloseable {

    private static final int INSTANCE_PAGE_SIZE = 32;
    private static final ToolSession.LibraryPage EMPTY = new ToolSession.LibraryPage(
        Collections.emptyList(), Collections.emptyList(), null);
    final Signal<ToolSession.LibraryPage> results;
    final Signal<InstanceSnapshot> instances;
    final SceneEditState instanceSearch;
    final Signal<Boolean> localOnly;
    private final Signal<ChunkCoordinates> origin;
    private final ReadableSignal<List<InstanceFacts>> matches;
    private final Signal<Map<UUID, ConstructionStatus>> constructions;
    final Signal<BlueprintSummary> selected;
    final Signal<Boolean> dynamic;
    private SiteChoice selectedSite;
    final Signal<UUID> selectedInstance, removeConfirm;
    final Signal<Boolean> ready, loading, operating;
    final Signal<String> queryProblem, actionProblem, notice;
    final Signal<Integer> cardPage, instancePage;
    private final Signal<Integer> upload;
    final Signal<UUID> deleteConfirm;
    final SceneEditState name, tags;
    final LibraryFilters filters;
    final long[] target;
    private final double[] look;
    private final ClientRuntime client;
    private final ToolSession session;
    private final World world;
    private final EntityPlayer player;
    private final int dimension;
    private final Signal<String> sessionProblem;
    private ToolSession.Query subscription = ToolSession.Query.NONE;
    private UUID requestedCursor;
    private int requestedPage;
    private boolean pending = true, synchronizeName, closed;
    private long queryVersion;
    private BlueprintSummary placing;
    private UUID placedId;
    private BlueprintSummary editing;

    LibraryBrowser(ScenePageContext page, ClientRuntime client, long[] target, double[] look) {
        this.client = client;
        this.target = target.clone();
        this.look = look.clone();
        Minecraft mc = Minecraft.getMinecraft();
        world = mc.theWorld;
        player = mc.thePlayer;
        dimension = player.dimension;
        session = client.session();
        results = page.domain().signal(EMPTY);
        instances = page.domain().signal(InstanceSnapshot.empty());
        instanceSearch = new SceneEditState(page.domain(), "");
        localOnly = page.domain().signal(false);
        origin = page.domain().signal(playerCell());
        matches = page.domain().computed(page.scope(), this::matchingInstances);
        constructions = page.domain()
            .signal(Collections.emptyMap());
        selected = page.domain()
            .signal(null);
        dynamic = page.domain().signal(null);
        selectedInstance = page.domain()
            .signal(client.workspace().selected().get());
        removeConfirm = page.domain()
            .signal(null);
        ready = page.domain()
            .signal(false);
        loading = page.domain()
            .signal(false);
        operating = page.domain()
            .signal(false);
        queryProblem = page.domain()
            .signal("");
        actionProblem = page.domain()
            .signal("");
        upload = page.domain().signal(-1);
        notice = page.domain()
            .signal("");
        sessionProblem = page.domain()
            .signal("");
        cardPage = page.domain()
            .signal(0);
        instancePage = page.domain()
            .signal(0);
        deleteConfirm = page.domain()
            .signal(null);
        name = new SceneEditState(page.domain(), "");
        tags = new SceneEditState(page.domain(), "");
        filters = new LibraryFilters(page, this::firstPage);
        page.own(this);
    }

    boolean current() {
        Minecraft mc = Minecraft.getMinecraft();
        return !closed && mc.theWorld == world
            && mc.thePlayer == player
            && player.dimension == dimension
            && client.session() == session
            && (session == null || session.active());
    }

    String availability() {
        ready.get();
        sessionProblem.get();
        ToolText.track();
        return ready.get() ? "" : ToolController.sessionProblem(session);
    }

    boolean actionable() {
        return current() && ready.get() && !operating.get();
    }

    void poll() {
        if (!current()) return;
        if (session != null) constructions.set(session.constructions());
        if (client.remote() != null && placing != null) {
            upload.set(client.remote().uploadProgress(placing.identity));
        }
        boolean wasReady = ready.get();
        ready.set(session != null && session.ready());
        sessionProblem.set(session == null ? "" : session.problem());
        InstanceSnapshot snapshot = session == null ? InstanceSnapshot.empty() : session.instances();
        ChunkCoordinates cell = playerCell();
        if (snapshot != instances.get() || !cell.equals(origin.get())) {
            origin.set(cell);
            instances.set(snapshot);
            reconcileInstances();
        }
        if (!wasReady && ready.get()) pending = true;
        // 把同一次轮询前的多次输入合并成一次读取。
        if (pending && actionable()) dispatchQuery();
    }

    void refresh() {
        request(requestedCursor, requestedPage, true);
    }

    void firstPage() {
        request(null, 0);
    }

    void nextPage() {
        UUID next = results.get().next;
        if (!loading.get() && next != null) request(next, cardPage.get() + 1);
    }

    private void request(UUID cursor, int index) {
        request(cursor, index, false);
    }

    private void request(UUID cursor, int index, boolean preserveSelection) {
        if (closed) return;
        cancelQuery();
        requestedCursor = cursor;
        requestedPage = index;
        pending = true;
        synchronizeName = false;
        loading.set(true);
        queryProblem.set("");
        deleteConfirm.set(null);
        if (!preserveSelection) {
            cardPage.set(index);
            showCard(null, false);
            notice.set("");
            actionProblem.set("");
            results.set(EMPTY);
        }
    }

    private void cancelQuery() {
        queryVersion++;
        subscription.close();
        subscription = ToolSession.Query.NONE;
    }

    private void dispatchQuery() {
        long version = queryVersion;
        boolean saved = synchronizeName;
        synchronizeName = false;
        pending = false;
        loading.set(true);
        try {
            subscription = filters.request(session, requestedCursor,
                result -> client.post(() -> accept(version, saved, result)));
        } catch (IllegalStateException error) {
            loading.set(false);
            queryProblem.set(error.getMessage());
        }
    }

    private void accept(long version, boolean saved, ToolSession.Outcome<ToolSession.LibraryPage> reply) {
        // 旧回执可能已进入客户端队列，不能替新请求归还在途资格。
        if (version != queryVersion || !current()) return;
        subscription = ToolSession.Query.NONE;
        loading.set(false);
        if (!reply.success()) {
            queryProblem.set(reply.error);
            return;
        }
        if (requestedPage > 0 && reply.value.cards.isEmpty() && reply.value.unreadable.isEmpty()) {
            // 取消收藏或改动标签可能让当前页只剩空位。
            firstPage();
            return;
        }
        BlueprintSummary previous = selected.get();
        BlueprintSummary replacement = null;
        if (previous != null) {
            for (BlueprintSummary card : reply.value.cards) {
                if (card.identity.equals(previous.identity)) {
                    replacement = card;
                    break;
                }
            }
        }
        results.set(reply.value);
        if (!instanceSearch.text().get().isEmpty()) reconcileInstances();
        cardPage.set(requestedPage);
        showCard(replacement, saved);
    }

    void select(BlueprintSummary card) {
        if (!actionable() || loading.get()) return;
        showCard(card, false);
        deleteConfirm.set(null);
        if (card != null) client.toolMotion().play(ToolAction.READ);
        actionProblem.set("");
        notice.set("");
    }

    /** 筛选变化可暂时隐藏选中卡片。只保留最后一张卡的草稿，不把它带到其他身份上。 */
    private void showCard(BlueprintSummary card, boolean saved) {
        selected.set(card);
        dynamic.set(null);
        selectedSite = card != null && card.editable() ? new SiteChoice(card) : null;
        if (selectedSite != null) selectedSite.read();
        if (card == null) return;
        boolean changed = editing == null || !editing.identity.equals(card.identity);
        if (changed || saved || !editing.name.equals(card.name) && name.text().get().equals(editing.name))
            name.reset(card.name);
        if (changed || !editing.marks.tags.equals(card.marks.tags) && tags.text().get().equals(editing.marks.text()))
            tags.reset(card.marks.text());
        editing = card;
    }

    String fileName() {
        BlueprintSummary card = selected.get();
        return card == null ? "" : session.cardFile(card.identity).getFileName().toString();
    }

    boolean needsFileNameSync() {
        BlueprintSummary card = selected.get();
        return card != null && name.text().get().equals(card.name)
            && !BlueprintFileName.matches(fileName(), card.name, card.identity.id);
    }

    boolean canMark() {
        BlueprintSummary card = selected.get();
        return actionable() && !loading.get() && card != null && card.marks.problem.isEmpty()
            && !tags.snapshot().get().composing;
    }

    boolean canSaveTags() {
        return canMark() && !tags.text().get().equals(selected.get().marks.text());
    }

    void toggleFavorite() {
        if (!canMark()) return;
        BlueprintMarks saved = selected.get().marks;
        // 单独切换收藏不提交编辑中的标签，也不能覆盖草稿。
        writeMarks(BlueprintMarks.of(!saved.favorite, saved.text()), false);
    }

    void saveTags() {
        if (!canSaveTags()) return;
        BlueprintMarks saved = selected.get().marks;
        BlueprintMarks next;
        try {
            next = BlueprintMarks.of(saved.favorite, tags.text().get());
        } catch (IllegalArgumentException invalid) {
            notice.set("");
            actionProblem.set(invalid.getMessage());
            return;
        }
        if (saved.equals(next)) {
            tags.reset(saved.text());
            actionProblem.set("");
            return;
        }
        writeMarks(next, true);
    }

    private void writeMarks(BlueprintMarks next, boolean saveTags) {
        BlueprintSummary card = selected.get();
        operating.set(true);
        notice.set("");
        actionProblem.set("");
        try {
            session.markBlueprint(card.identity, card.marks, next, result -> client.post(() -> {
                if (!current()) return;
                operating.set(false);
                if (!result.success()) {
                    actionProblem.set(result.error);
                    return;
                }
                if (saveTags) {
                    tags.reset(next.text());
                    notice.set("library_tags_saved");
                }
                refresh();
            }));
        } catch (IllegalStateException error) {
            operating.set(false);
            actionProblem.set(error.getMessage());
        }
    }

    boolean canRename() {
        BlueprintSummary card = selected.get();
        SceneEditState.Snapshot draft = name.snapshot()
            .get();
        return actionable() && !loading.get()
            && card != null
            && !draft.composing
            && !draft.text.trim()
                .isEmpty()
            && (!draft.text.equals(card.name) || needsFileNameSync());
    }

    void rename() {
        if (!canRename()) return;
        BlueprintSummary card = selected.get();
        String draft = name.text()
            .get();
        operating.set(true);
        actionProblem.set("");
        notice.set("library_saving");
        try {
            session.renameBlueprint(card.identity, draft, result -> client.post(() -> {
                if (!current()) return;
                operating.set(false);
                if (result.success()) {
                    notice.set("library_saved");
                    refresh();
                    synchronizeName = true;
                } else {
                    notice.set("");
                    actionProblem.set(result.error);
                }
            }));
        } catch (IllegalStateException error) {
            operating.set(false);
            notice.set("");
            actionProblem.set(error.getMessage());
        }
    }

    void requestDelete() {
        if (actionable() && !loading.get() && selected.get() != null) {
            actionProblem.set("");
            notice.set("");
            deleteConfirm.set(selected.get().identity.id);
        }
    }

    boolean deleting() {
        return selected.get() != null && selected.get().identity.id.equals(deleteConfirm.get());
    }

    void cancelDelete() {
        if (!operating.get()) deleteConfirm.set(null);
    }

    void delete() {
        if (!actionable() || loading.get() || !deleting()) return;
        BlueprintSummary card = selected.get();
        operating.set(true);
        actionProblem.set("");
        notice.set("library_deleting");
        try {
            session.deleteBlueprint(card.identity, result -> client.post(() -> {
                if (!current()) return;
                operating.set(false);
                if (result.success()) {
                    deleteConfirm.set(null);
                    showCard(null, false);
                    editing = null;
                    name.reset("");
                    tags.reset("");
                    notice.set("library_deleted");
                    refresh();
                } else {
                    notice.set("");
                    actionProblem.set(result.error);
                }
            }));
        } catch (IllegalStateException error) {
            operating.set(false);
            notice.set("");
            actionProblem.set(error.getMessage());
        }
    }

    void selectInstance(UUID id) {
        selectInstance(id, true);
    }

    private void selectInstance(UUID id, boolean picked) {
        if (actionable()) {
            selectedInstance.set(id);
            if (currentDimension()) {
                client.workspace().select(id);
                if (picked && id.equals(client.workspace().selected().get())) {
                    client.toolMotion().play(ToolAction.PICK);
                }
            }
            removeConfirm.set(null);
        }
    }

    InstanceFacts instance() {
        UUID id = selectedInstance.get();
        return id == null ? null : instances.get().find(id);
    }

    private ChunkCoordinates playerCell() {
        return new ChunkCoordinates(MathHelper.floor_double(player.posX), MathHelper.floor_double(player.boundingBox.minY),
            MathHelper.floor_double(player.posZ));
    }

    long distance(InstanceFacts facts) {
        return Math.round(Math.sqrt(distanceSquared(facts, origin.get())));
    }

    private double distanceSquared(InstanceFacts facts, ChunkCoordinates cell) {
        if (!local(facts)) return Double.POSITIVE_INFINITY;
        double x = (double) facts.transform.anchor(SpatialTransform.Axis.X) - cell.posX;
        double y = (double) facts.transform.anchor(SpatialTransform.Axis.Y) - cell.posY;
        double z = (double) facts.transform.anchor(SpatialTransform.Axis.Z) - cell.posZ;
        return x * x + y * y + z * z;
    }

    private List<InstanceFacts> matchingInstances() {
        boolean currentOnly = localOnly.get();
        String query = instanceSearch.text().get().trim().toLowerCase(Locale.ROOT);
        String position = query.replaceAll("[,， ]+", " ").trim();
        List<InstanceFacts> rows = new ArrayList<>();
        for (InstanceFacts facts : instances.get()) {
            if (currentOnly && !local(facts)) continue;
            if (!query.isEmpty() && !matchesInstance(facts, query, position)) continue;
            rows.add(facts);
        }
        // 同距离及异维度沿用快照顺序，不拿不同世界的坐标比较远近。
        ChunkCoordinates cell = origin.get();
        rows.sort(Comparator.comparingDouble(facts -> distanceSquared(facts, cell)));
        return rows;
    }

    private boolean matchesInstance(InstanceFacts facts, String query, String position) {
        if (blueprintName(facts).toLowerCase(Locale.ROOT).contains(query)
            || facts.id.toString().contains(query) || facts.content.id.toString().contains(query)) return true;
        String coordinates = facts.transform.anchor(SpatialTransform.Axis.X) + " "
            + facts.transform.anchor(SpatialTransform.Axis.Y) + " " + facts.transform.anchor(SpatialTransform.Axis.Z);
        return !position.isEmpty() && coordinates.contains(position);
    }

    void restartInstances() {
        instancePage.set(0);
        selectedInstance.set(null);
        removeConfirm.set(null);
    }

    private void reconcileInstances() {
        InstanceFacts current = instance();
        int index = current == null ? -1 : matches.get().indexOf(current);
        if (index >= 0) {
            instancePage.set(index / INSTANCE_PAGE_SIZE);
        } else {
            instancePage.set(Math.min(instancePage.get(), lastInstancePage()));
            selectedInstance.set(null);
            removeConfirm.set(null);
        }
    }

    List<InstanceFacts> visibleInstances() {
        List<InstanceFacts> values = matches.get();
        int start = Math.min(instancePage.get() * INSTANCE_PAGE_SIZE, values.size());
        return values.subList(start, start + Math.min(INSTANCE_PAGE_SIZE, values.size() - start));
    }

    int lastInstancePage() {
        return Math.max(0, matches.get().size() - 1) / INSTANCE_PAGE_SIZE;
    }

    void turnInstances(int direction) {
        if (!actionable()) return;
        int page = instancePage.get() + direction;
        if (page >= 0 && page <= lastInstancePage()) {
            instancePage.set(page);
            selectedInstance.set(null);
            removeConfirm.set(null);
        }
    }

    void editParameters(BlueprintSummary card) {
        if (!actionable() || loading.get() || card == null || !card.editable() || !results.get().cards.contains(card)) {
            return;
        }
        operating.set(true);
        actionProblem.set("");
        notice.set("loading");
        // 成功由建模页接管屏幕，失败才解锁当前图库。
        ModelPage.edit(client, card, target.clone(), problem -> {
            if (!current()) return;
            operating.set(false);
            notice.set("");
            actionProblem.set(problem);
        });
    }

    String siteAction(String action, String fallback) {
        if (dynamic.get() == null || selectedSite == null || selectedSite.recipe == null) return fallback;
        return action + SiteSample.gesture(selectedSite.recipe.graph.site());
    }

    void adjust() {
        if (!actionable() || loading.get() || selectedSite == null) return;
        operating.set(true);
        actionProblem.set("");
        notice.set("loading");
        selectedSite.place(null, true);
    }

    void place(BlueprintSummary card, Runnable onPlaced) {
        if (!actionable() || loading.get() || card == null || !results.get().cards.contains(card)) return;
        operating.set(true);
        actionProblem.set("");
        upload.set(-1);
        if (!card.editable()) {
            placeOriginal(card, onPlaced);
            return;
        }
        notice.set("loading");
        SiteChoice choice = selected.get() == card ? selectedSite : new SiteChoice(card);
        choice.place(onPlaced, false);
    }

    /** 只为当前详情保留一份源图。行尾直接放置也读同一配方，不借用其他卡的覆盖设置。 */
    private final class SiteChoice {
        private final BlueprintSummary card;
        private ModelRecipe recipe;
        private List<Path> archives;
        private String error;
        private Runnable pending;

        SiteChoice(BlueprintSummary card) {
            this.card = card;
        }

        void read() {
            client.loadModel(session, card.identity, (loaded, files) -> {
                if (!current()) return;
                recipe = loaded;
                archives = files;
                if (selectedSite == this && recipe.graph.site().supported()) dynamic.set(recipe.dynamic);
                resume();
            }, reason -> {
                if (!current()) return;
                error = reason;
                resume();
            });
        }

        private void resume() {
            Runnable action = pending;
            pending = null;
            if (action != null) action.run();
        }

        void place(Runnable onPlaced, boolean adjust) {
            if (error != null) {
                failRoute(error);
            } else if (recipe == null) {
                pending = () -> place(onPlaced, adjust);
                if (selectedSite != this) read();
            } else if (adjust || (selectedSite == this ? Boolean.TRUE.equals(dynamic.get()) : recipe.dynamic)) {
                try {
                    ModelSamples bindings = new MinecraftSamples(client.uiDomain(), player, null);
                    bindings.restore(recipe);
                    bindings.bind(recipe.graph);
                    long[] origin = adjust ? ModelPage.adjustmentOrigin(ToolReach.hit(Minecraft.getMinecraft()), target)
                        : null;
                    SitePlacement.start(client, card.name, recipe, archives, bindings.palette(recipe.graph), null,
                        LibraryBrowser.this::failRoute, origin);
                } catch (RuntimeException invalid) {
                    failRoute(invalid.getMessage());
                }
            } else {
                placeOriginal(card, onPlaced);
            }
        }
    }

    private void failRoute(String error) {
        operating.set(false);
        notice.set("");
        actionProblem.set(error == null ? ToolText.text("graph_preview_failed") : error);
    }

    private void placeOriginal(BlueprintSummary card, Runnable onPlaced) {
        placing = card;
        notice.set("placing");
        try {
            session.place(card.identity, dimension, target, look, result -> client.post(() -> {
                if (!current()) return;
                placing = null;
                operating.set(false);
                if (result.success()) {
                    placedId = result.value.id;
                    notice.set("placed");
                    // 本地与专服都先发布实例快照再交付成功回执，先同步列表再进入新实例。
                    poll();
                    client.toolMotion().play(ToolAction.PLACE);
                    selectInstance(placedId, false);
                    if (currentDimension()) {
                        instanceSearch.reset("");
                        reconcileInstances();
                        onPlaced.run();
                    }
                } else {
                    notice.set("");
                    actionProblem.set(result.error);
                }
            }));
        } catch (IllegalStateException error) {
            placing = null;
            operating.set(false);
            notice.set("");
            actionProblem.set(error.getMessage());
        }
    }

    /** 改名和重扫后随图库回执重取名称，不受当前图库分页或分类限制。 */
    String blueprintName(InstanceFacts facts) {
        results.get();
        return facts == null ? "" : QzArchitect.proxy.instanceName(session, facts.content);
    }

    ConstructionStatus construction(InstanceFacts facts) {
        return facts == null ? null : constructions.get().get(facts.id);
    }

    boolean local(InstanceFacts facts) {
        return facts != null && facts.dimension == dimension;
    }

    boolean currentDimension() {
        return local(instance());
    }

    InstanceView projection(InstanceFacts facts) {
        return local(facts) ? client.workspace().view(facts.id) : null;
    }

    void showProjection(InstanceFacts facts, boolean enabled) {
        InstanceView view = projection(facts);
        if (actionable() && view != null && session.instances().find(facts.id) == facts) {
            client.workspace().configure(facts.id, view.enabled(enabled));
        }
    }

    boolean canRemove() {
        if (!actionable() || !currentDimension()) return false;
        ConstructionStatus status = construction(instance());
        return status == null || !status.busy();
    }

    void remove() {
        UUID id = selectedInstance.get();
        if (!canRemove() || !id.equals(removeConfirm.get())) return;
        operating.set(true);
        actionProblem.set("");
        notice.set("removing");
        try {
            session.remove(id, result -> client.post(() -> {
                if (!current()) return;
                operating.set(false);
                removeConfirm.set(null);
                if (result.success()) {
                    selectedInstance.set(null);
                    notice.set("removed");
                } else {
                    notice.set("");
                    actionProblem.set(result.error);
                }
            }));
        } catch (IllegalStateException error) {
            operating.set(false);
            notice.set("");
            actionProblem.set(error.getMessage());
        }
    }

    String message() {
        String unavailable = availability();
        if (!unavailable.isEmpty()) return unavailable;
        if (!actionProblem.get()
            .isEmpty()) return actionProblem.get();
        if (!queryProblem.get()
            .isEmpty()) return queryProblem.get();
        String key = notice.get();
        if (key.equals("placing") && upload.get() >= 0 && upload.get() < 100) {
            return ToolText.trackedText("uploading", upload.get());
        }
        if (key.isEmpty()) return "";
        return key.equals("placed") ? ToolText.trackedText(key, PanelStyle.shortId(placedId))
            : ToolText.trackedText(key);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        cancelQuery();
    }
}
