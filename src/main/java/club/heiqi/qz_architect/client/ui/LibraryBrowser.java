package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintFileName;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 页面会话持有异步查询与动作；回执按页面、世界和查询代核验，失效后丢弃。 */
final class LibraryBrowser implements AutoCloseable {

    private static final SingleplayerSession.LibraryPage EMPTY = new SingleplayerSession.LibraryPage(
        Collections.emptyList(), Collections.emptyList(), null);
    final Signal<SingleplayerSession.LibraryPage> results;
    final Signal<InstanceSnapshot> instances;
    private final Signal<Map<UUID, ConstructionStatus>> constructions;
    final Signal<BlueprintSummary> selected;
    final Signal<UUID> selectedInstance, removeConfirm;
    final Signal<Boolean> ready, loading, operating;
    final Signal<String> queryProblem, actionProblem, notice;
    final Signal<Integer> cardPage, instancePage;
    final Signal<UUID> deleteConfirm, placed;
    final SceneEditState name;
    final long[] target;
    private final double[] look;
    private final ClientRuntime client;
    private final SingleplayerSession session;
    private final World world;
    private final EntityPlayer player;
    private final int dimension;
    private final Signal<String> sessionProblem;
    private SingleplayerSession.Query subscription = SingleplayerSession.Query.NONE;
    private String requestedSearch = "";
    private UUID requestedCursor;
    private int requestedPage;
    private boolean pending = true, synchronizeName, closed;
    private long queryVersion;
    private UUID placedId;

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
        constructions = page.domain()
            .signal(Collections.emptyMap());
        selected = page.domain()
            .signal(null);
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
        placed = page.domain()
            .signal(null);
        name = new SceneEditState(page.domain(), "");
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
        boolean wasReady = ready.get();
        ready.set(session != null && session.ready());
        sessionProblem.set(session == null ? "" : session.problem());
        InstanceSnapshot snapshot = session == null ? InstanceSnapshot.empty() : session.instances();
        if (snapshot != instances.get()) {
            instances.set(snapshot);
            if (instancePage.get() * 32 >= snapshot.size()) instancePage.set(0);
            if (instance() == null) {
                selectedInstance.set(null);
                removeConfirm.set(null);
            }
        }
        if (!wasReady && ready.get()) pending = true;
        // 把同一次轮询前的多次输入合并成一次读取。
        if (pending && actionable()) dispatchQuery();
    }

    void search(String text) {
        requestedSearch = text;
        request(null, 0);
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
            selected.set(null);
            results.set(EMPTY);
        }
    }

    private void cancelQuery() {
        queryVersion++;
        subscription.close();
        subscription = SingleplayerSession.Query.NONE;
    }

    private void dispatchQuery() {
        long version = queryVersion;
        boolean saved = synchronizeName;
        synchronizeName = false;
        pending = false;
        loading.set(true);
        try {
            subscription = session.library(requestedSearch, requestedCursor,
                result -> client.post(() -> accept(version, saved, result)));
        } catch (IllegalStateException error) {
            loading.set(false);
            queryProblem.set(error.getMessage());
        }
    }

    private void accept(long version, boolean saved, SingleplayerSession.Outcome<SingleplayerSession.LibraryPage> reply) {
        // 旧回执可能已进入客户端队列，不能替新请求归还在途资格。
        if (version != queryVersion || !current()) return;
        subscription = SingleplayerSession.Query.NONE;
        loading.set(false);
        if (!reply.success()) {
            queryProblem.set(reply.error);
            return;
        }
        BlueprintSummary previous = selected.get();
        BlueprintSummary replacement = null;
        if (previous != null) {
            for (BlueprintSummary card : reply.value.cards) {
                if (card.identity.id.equals(previous.identity.id)) {
                    replacement = card;
                    break;
                }
            }
        }
        results.set(reply.value);
        cardPage.set(requestedPage);
        selected.set(replacement);
        // 普通刷新保留名称草稿，只有保存后的回读接纳服务端规范化名称。
        if (saved && replacement != null) name.reset(replacement.name);
    }

    void select(BlueprintSummary card) {
        if (!actionable() || loading.get()) return;
        BlueprintSummary previous = selected.get();
        selected.set(card);
        deleteConfirm.set(null);
        actionProblem.set("");
        notice.set("");
        if (card == null || previous == null || !previous.identity.equals(card.identity))
            name.reset(card == null ? "" : card.name);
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
                    selected.set(null);
                    name.reset("");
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
        if (actionable()) {
            selectedInstance.set(id);
            if (currentDimension()) client.workspace().select(id);
            removeConfirm.set(null);
        }
    }

    InstanceFacts instance() {
        UUID id = selectedInstance.get();
        return id == null ? null : instances.get().find(id);
    }

    List<InstanceFacts> visibleInstances() {
        List<InstanceFacts> values = instances.get();
        int start = Math.min(instancePage.get() * 32, values.size());
        return values.subList(start, Math.min(start + 32, values.size()));
    }

    void turnInstances(int direction) {
        if (!actionable()) return;
        int page = instancePage.get() + direction;
        if (page >= 0 && (page == 0 || page * 32 < instances.get()
            .size())) {
            instancePage.set(page);
            selectedInstance.set(null);
            removeConfirm.set(null);
        }
    }

    void place() {
        BlueprintSummary card = selected.get();
        if (!actionable() || loading.get() || card == null) return;
        operating.set(true);
        actionProblem.set("");
        notice.set("placing");
        try {
            session.place(card.identity, dimension, target, look, result -> client.post(() -> {
                if (!current()) return;
                operating.set(false);
                if (result.success()) {
                    placedId = result.value.id;
                    notice.set("placed");
                    selectedInstance.set(placedId);
                    client.workspace().select(placedId);
                    placed.set(placedId);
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

    boolean currentDimension() {
        InstanceFacts facts = instance();
        return facts != null && facts.dimension == dimension;
    }

    boolean canRemove() {
        InstanceFacts facts = instance();
        if (!actionable() || facts == null) return false;
        ConstructionStatus status = constructions.get()
            .get(facts.id);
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
