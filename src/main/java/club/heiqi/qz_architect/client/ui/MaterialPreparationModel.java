package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 查询与选择归备料页；库存回读触发按页更新，临时忙碌保留旧卡片与数量草稿。 */
final class MaterialPreparationModel implements AutoCloseable {

    final Signal<List<MaterialPreparation.Item>> rows;
    final Signal<MaterialPreparation.Page> snapshot;
    final Signal<MaterialPreparation.Item> selected;
    final Signal<MaterialPreparation.Filter> filter;
    final Signal<Materials.Source> held;
    final Signal<Boolean> shortages;
    final Signal<String> hint;
    final Signal<Boolean> loading, known, reference;
    final Signal<String> problem, next;
    final Signal<Long> unresolved;
    final Signal<Integer> index;
    final SceneEditState search, amount;
    final MaterialUseModel usage;
    final Signal<Boolean> exporting;
    final Signal<String> exportMessage;
    private MaterialShortages export;
    private final InstanceInteraction instance;
    private final MaterialSupplyModel supply;
    private final InstancePort port;
    private final SingleplayerSession session;
    private BlueprintIdentity content;
    private String query = "", cursor, requestedCursor;
    private int language;
    private MaterialSearch.Boundary boundary, following;
    private int requestedIndex;
    private long version, targetRevision = -1;
    private club.heiqi.qz_architect.core.space.SpatialTransform targetTransform;
    private Tracking tracking;
    private boolean pending = true, inFlight, closed, contentAvailable, active, scheduled;
    private SingleplayerSession.Query subscription = SingleplayerSession.Query.NONE;
    private ViewProbe probe;

    MaterialPreparationModel(ScenePageContext page, InstanceInteraction instance, MaterialSupplyModel supply,
        InstancePort port) {
        this.instance = instance;
        this.supply = supply;
        this.port = port;
        session = port.session();
        rows = page.domain()
            .signal(Collections.emptyList());
        snapshot = page.domain()
            .signal(null);
        selected = page.domain()
            .signal(null);
        filter = page.domain()
            .signal(MaterialPreparation.Filter.ALL);
        held = page.domain().signal(null);
        shortages = page.domain().signal(false);
        hint = page.domain().signal("");
        language = port.materialLanguage();
        loading = page.domain()
            .signal(false);
        known = page.domain()
            .signal(false);
        reference = page.domain().signal(false);
        problem = page.domain()
            .signal("");
        next = page.domain()
            .signal(null);
        unresolved = page.domain()
            .signal(0L);
        index = page.domain()
            .signal(0);
        search = new SceneEditState(page.domain(), "");
        amount = new SceneEditState(page.domain(), "1");
        usage = new MaterialUseModel(page, port, instance, this);
        exporting = page.domain().signal(false);
        exportMessage = page.domain().signal("");
    }

    boolean available() {
        InstanceFacts facts = instance.facts.get();
        return !closed && instance.current() && instance.ready.get() && facts != null && facts.contentAvailable();
    }

    boolean canRead() {
        MaterialPreparation.Page page = snapshot.get();
        return active && available() && !loading.get() && problem.get().isEmpty()
            && (page == null || !page.refreshing);
    }

    boolean canRefresh() {
        return active && available() && !loading.get();
    }

    boolean canTransfer() {
        MaterialPreparation.Page page = snapshot.get();
        InstanceFacts latest = session.instances().find(instance.id);
        return latest != null && latest.revision == targetRevision && latest.transform == targetTransform
            && latest.construction.tracking == tracking
            && !reference.get() && active && canRead()
            && page != null && page.complete && !page.locked
            && page.unverified == 0 && page.unloaded == 0 && supply.canTransfer();
    }

    /** 同一补料按钮：创造可补整个缺口，生存受背包可用量约束。 */
    long loadable(MaterialPreparation.Item item) {
        return !reference.get() && item.complete ? (supply.creative() ? item.missing : item.loadable()) : 0;
    }

    void poll(boolean active) {
        if (closed) return;
        if (!active && this.active) {
            endExport("");
            usage.cancel();
            cancelReading();
            port.presentMaterials(null);
            pending = true;
        }
        this.active = active;
        int revision = port.materialLanguage();
        if (language != revision) {
            endExport("");
            language = revision;
            if (!query.isEmpty()) first();
        }
        InstanceFacts facts = instance.facts.get();
        BlueprintIdentity current = facts == null ? null : facts.content;
        boolean ready = facts != null && facts.contentAvailable();
        if (!Objects.equals(content, current) || contentAvailable != ready
            || facts != null && (targetRevision != facts.revision || targetTransform != facts.transform
                || tracking != facts.construction.tracking)) {
            endExport("");
            targetRevision = facts == null ? -1 : facts.revision;
            targetTransform = facts == null ? null : facts.transform;
            tracking = facts == null ? null : facts.construction.tracking;
            content = current;
            contentAvailable = ready;
            request(null, 0, true);
        }
        if (active && available() && pending && !inFlight && !instance.operating.get()) dispatch();
    }

    void search(String value) {
        query = value;
        request(null, 0, true);
    }

    void toggleShortages() {
        if (reference.get()) return;
        shortages.set(!shortages.get());
        first();
    }

    void toggleHeld() {
        if (held.get() != null) {
            held.set(null);
        } else {
            if (port.canGrab()) {
                hint.set("materials_hand_shortcut");
                return;
            }
            try {
                Materials.Source item = port.heldMaterial();
                if (item == null) {
                    hint.set("materials_empty_hand");
                    return;
                }
                held.set(item);
            } catch (java.io.IOException error) {
                hint.set("materials_hand_failed");
                return;
            }
        }
        first();
    }

    private boolean searching() {
        return !query.trim().isEmpty() || held.get() != null || shortages.get();
    }

    /** 缺料报告记录目标而非缺少的材料。清除旧筛选和选中项，重新读当前实例的缺口。 */
    void showMissing() {
        search.reset("");
        query = "";
        held.set(null);
        shortages.set(false);
        reference.set(false);
        filter.set(MaterialPreparation.Filter.MISSING);
        request(null, 0, true);
    }

    void reference(boolean value) {
        if (reference.get() == value) return;
        endExport("");
        reference.set(value);
        shortages.set(false);
        filter.set(MaterialPreparation.Filter.ALL);
        request(null, 0, true);
    }

    void filter(MaterialPreparation.Filter value) {
        if (reference.get()) return;
        if (filter.get() != value) {
            filter.set(value);
            request(null, 0, true);
        }
    }

    void first() {
        request(null, 0, true);
    }

    // 库存回读可能晚于新查询输入；沿用最新请求意图，避免旧页游标覆盖新查询。
    void refresh() {
        MaterialPreparation.Page page = snapshot.get();
        boolean restart = !problem.get().isEmpty() || page != null && page.refreshing;
        request(restart ? null : requestedCursor, restart ? 0 : requestedIndex, false);
    }

    void next() {
        if (!canRead() || next.get() == null) return;
        boundary = following;
        request(next.get(), index.get() + 1, true);
    }

    /** 现场未核实时解算器会保留整笔目标量；它可能高于实际剩余量，不能当成下限。 */
    static boolean estimated(MaterialPreparation.Page page) {
        if (page == null || !page.remaining) return false;
        // 进度页的待核数也包含尚未扫描的格位，不能因此把已确认的部分累计量降级为估量。
        long pendingCells = page.totalCells - page.processedCells;
        return page.unloaded > 0 || page.conflicts > 0 || page.unsupported > 0
            || page.unverified > pendingCells || page.unverified > 0 && page.unresolved > 0;
    }

    static String prefix(MaterialPreparation.Page page, MaterialPreparation.Item item) {
        if (estimated(page)) return "≈";
        return !item.complete || page != null && (!page.complete || page.unresolved > 0) ? "≥" : "";
    }

    String prefix(MaterialPreparation.Item item) {
        return prefix(snapshot.get(), item);
    }

    boolean canExport() {
        return active && available() && !reference.get() && snapshot.get() != null && problem.get().isEmpty()
            && !snapshot.get().refreshing && !instance.operating.get();
    }

    void toggleExport(PanelText text) {
        if (export != null) {
            endExport("");
            return;
        }
        if (!canExport()) return;
        try {
            export = new MaterialShortages(port, instance.facts.get(), text, this::endExport);
            exporting.set(true);
            exportMessage.set(text.text("materials_export_running"));
            export.read(null);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            endExport(text.text("materials_export_failed", failure.getMessage()));
        }
    }

    private void endExport(String message) {
        if (export != null) export.close();
        export = null;
        exporting.set(false);
        exportMessage.set(message);
    }

    void select(MaterialPreparation.Item item) {
        MaterialPreparation.Item old = selected.get();
        if (old == null || !old.key.equals(item.key)) usage.cancel();
        selected.set(item);
        if (old == null || !old.key.equals(item.key)) amount.reset(Long.toString(Math.max(1, loadable(item))));
        ViewProbe tracing = probe();
        if (tracing != null) {
            if (old == null || !old.key.equals(item.key)) tracing.selectedChanges++;
            else tracing.selectedKept++;
            tracing.sample("select", snapshot.get());
        }
    }

    long quantity() {
        String value = amount.text()
            .get();
        if (value.isEmpty() || value.length() > 19) return 0;
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) < '0' || value.charAt(i) > '9') return 0;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            return 0;
        }
    }

    void replenish(MaterialPreparation.Item item, long quantity) {
        if (canTransfer() && quantity > 0 && loadable(item) > 0)
            supply.replenish(item, snapshot.get().containerRevision, quantity);
    }

    void withdraw(MaterialPreparation.Item item, long quantity) {
        if (canTransfer() && quantity > 0 && item.stored > 0)
            supply.withdraw(item, snapshot.get().containerRevision, quantity);
    }

    private void request(String value, int page, boolean clear) {
        if (closed) return;
        if (value == null) boundary = null;
        following = null;
        hint.set("");
        requestedCursor = value;
        requestedIndex = page;
        cancelReading();
        pending = true;
        loading.set(true);
        problem.set("");
        ViewProbe tracing = probe();
        if (tracing != null) {
            tracing.requests++;
            if (clear) {
                tracing.clears++;
                if (selected.get() != null) { tracing.selectedChanges++; tracing.selectedCleared++; }
            }
        }
        if (clear) {
            usage.cancel();
            port.presentMaterials(null);
            rows.set(Collections.emptyList());
            snapshot.set(null);
            selected.set(null);
            next.set(null);
            known.set(false);
        }
        if (tracing != null) tracing.sample(clear ? "clear" : "request", snapshot.get());
        schedule();
    }

    private void schedule() {
        if (closed || scheduled) return;
        scheduled = true;
        port.post(() -> {
            scheduled = false;
            if (!closed) poll(active);
        });
    }

    private void cancelReading() {
        version++;
        SingleplayerSession.Query previous = subscription;
        subscription = SingleplayerSession.Query.NONE;
        previous.close();
        inFlight = false;
        loading.set(false);
    }

    private void dispatch() {
        PageReceipt receipt = new PageReceipt();
        pending = false;
        inFlight = true;
        loading.set(true);
        ViewProbe tracing = probe();
        if (tracing != null) {
            tracing.dispatches++;
            tracing.sample("dispatch", snapshot.get());
        }
        try {
            java.util.function.Consumer<SingleplayerSession.Outcome<MaterialPresentation.Page>> reply =
                outcome -> port.post(() -> receipt.accept(outcome));
            SingleplayerSession.Query opened;
            if (searching()) {
                Materials.Source source = held.get();
                MaterialSearch search = new MaterialSearch(port, instance.id, filter.get(),
                    receipt.totalReference ? receipt.requestedTracking : null, query,
                    source == null ? null : source.material(), shortages.get(), boundary, reply, () -> {
                        if (receipt.current()) request(null, 0, false);
                    });
                opened = search;
                search.read(null);
            } else if (receipt.totalReference) {
                opened = MaterialReferenceQuery.open(session, instance.id, query, receipt.pageCursor, receipt.requestedTracking,
                    result -> reply.accept(result.success()
                        ? SingleplayerSession.Outcome.ok(MaterialPresentation.plain(result.value))
                        : SingleplayerSession.Outcome.failed(result.error)));
            } else {
                opened = port.materialPreparationPresentation(instance.id, query, filter.get(), receipt.pageCursor, reply);
            }
            // 宿主允许同步回执；打开期间失效的查询不能覆盖当前订阅。
            if (receipt.current()) {
                subscription = opened;
            } else {
                opened.close();
            }
        } catch (IllegalArgumentException | IllegalStateException failure) {
            if (receipt.current()) failReading(failure.getMessage());
        }
    }

    private void failReading(String reason) {
        cancelReading();
        port.presentMaterials(null);
        problem.set(reason);
        traceFailure(reason);
    }

    /** 每轮查询单独持有回执资格；展示可保留旧完整页，操作资格仍由新回执决定。 */
    private final class PageReceipt {
        final long requested = version;
        final Tracking requestedTracking = tracking;
        final int pageIndex = requestedIndex;
        final String pageCursor = requestedCursor;
        final boolean totalReference = reference.get();
        long lastRevision = -1;
        boolean partial;

        boolean current() {
            return !closed && active && instance.current() && requested == version;
        }

        void accept(SingleplayerSession.Outcome<MaterialPresentation.Page> outcome) {
            if (!current()) return;
            instance.poll();
            poll(active);
            if (!current()) return;
            if (!outcome.success()) {
                failReading(outcome.error);
                return;
            }
            MaterialPreparation.Page page = outcome.value.page;
            if (!totalReference && page.tracking != requestedTracking) {
                request(null, 0, true);
                return;
            }
            // DYNAMIC 的 complete 仅结束本轮计算，订阅持续到页面、目标或模式失效。
            if (page.revision <= lastRevision) return;
            lastRevision = page.revision;
            partial |= !page.complete;
            inFlight = !page.complete;
            loading.set(!page.complete);
            ViewProbe observed = probe();
            if (observed != null) observed.received++;
            if (retainDisplay(page, observed)) return;
            applyDisplay(outcome.value, totalReference, partial || page.resetPage, pageCursor, pageIndex);
            reconcileSelection(page, observed);
            if (page.complete && !page.refreshing && page.unverified == 0
                && page.rows.isEmpty() && index.get() > 0) request(null, 0, true);
        }
    }

    private boolean retainDisplay(MaterialPreparation.Page page, ViewProbe observed) {
        MaterialPreparation.Page displayed = snapshot.get();
        if (page.complete || displayed == null || !displayed.complete) return false;
        if (observed != null) {
            observed.retainedPartial++;
            if (selected.get() != null) observed.selectedKept++;
            observed.sample("retained", page);
        }
        return true;
    }

    private void applyDisplay(MaterialPresentation.Page described, boolean totalReference, boolean firstPage,
        String pageCursor, int pageIndex) {
        MaterialPreparation.Page page = described.page;
        cursor = firstPage ? null : pageCursor;
        // 数量与固定供应描述在同一状态域机会中接纳。
        port.presentMaterials(totalReference ? null : described);
        rows.set(page.rows);
        snapshot.set(page);
        next.set(page.complete ? page.nextCursor : null);
        following = searching() && next.get() != null && !page.rows.isEmpty()
            ? new MaterialSearch.Boundary(described, page.rows.get(page.rows.size() - 1)) : null;
        unresolved.set(page.unresolved);
        index.set(firstPage ? 0 : pageIndex);
        known.set(page.complete);
        if (page.complete) {
            requestedCursor = cursor;
            requestedIndex = index.get();
        }
    }

    private void reconcileSelection(MaterialPreparation.Page page, ViewProbe observed) {
        MaterialPreparation.Item selection = selected.get();
        if (selection != null) {
            MaterialPreparation.Item replacement = null;
            for (MaterialPreparation.Item item : page.rows) {
                if (item.key.equals(selection.key)) {
                    replacement = item;
                    break;
                }
            }
            // 选择是用户意图；仅当前完整结果可确认材料已退出查询。
            if (replacement != null || page.complete && !page.refreshing && page.unverified == 0) {
                if (replacement == null) usage.cancel();
                selected.set(replacement);
            }
        }
        if (observed != null) {
            observed.applied++;
            if (selection != null) {
                if (selected.get() == null) {
                    observed.selectedChanges++;
                    observed.selectedCleared++;
                } else {
                    observed.selectedKept++;
                }
            }
            observed.sample("apply", page);
        }
    }

    private ViewProbe probe() {
        if (!ArchitectDiagnostics.debugEnabled()) return null;
        if (probe == null) probe = new ViewProbe();
        return probe;
    }

    private void traceFailure(String reason) {
        ViewProbe tracing = probe();
        if (tracing == null) return;
        tracing.failures++;
        tracing.failure = tracing.reason(reason);
        tracing.sample("failure", null);
    }

    /** 仅记录状态接纳和用户选择，保持绘制与 Signal/Computed 求值没有日志副作用。 */
    private final class ViewProbe {
        private static final int MAX_SAMPLES = 32;
        private final long started = System.nanoTime();
        private long requests, dispatches, received, applied, retainedPartial, clears, failures;
        private long selectedChanges, selectedKept, selectedCleared, revision = -1;
        private int samples, incomingRows = -1;
        private boolean complete, refreshing, locked, reset;
        private String state = "", failure = "";

        void sample(String event, MaterialPreparation.Page page) {
            if (page != null) {
                revision = page.revision;
                incomingRows = page.rows.size();
                complete = page.complete;
                refreshing = page.refreshing;
                locked = page.locked;
                reset = page.resetPage;
            }
            if (samples >= MAX_SAMPLES) return;
            String nextState = event + ":" + version + ":" + incomingRows + ":" + complete + ":" + refreshing
                + ":" + locked + ":" + reset + ":" + rows.get().size() + ":" + loading.get()
                + ":" + (selected.get() != null) + ":" + selectedChanges;
            if (nextState.equals(state)) return;
            state = nextState;
            samples++;
            write(event);
        }

        void finish() { write("close"); }

        private void write(String event) {
            MaterialPreparation.Page displayed = snapshot.get();
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").info(
                "[material-view] instance=" + instance.id + " viewNs=" + started + " event=" + event
                    + " request=" + version + " reference=" + reference.get() + " filter=" + filter.get()
                    + " revision=" + revision + " displayRevision=" + (displayed == null ? -1 : displayed.revision)
                    + " incomingRows=" + incomingRows + " rows=" + rows.get().size() + " index=" + index.get()
                    + " complete=" + complete + " refreshing=" + refreshing + " locked=" + locked
                    + " resetPage=" + reset + " loading=" + loading.get() + " selected=" + (selected.get() != null)
                    + " displayComplete=" + (displayed != null && displayed.complete)
                    + " displayRefreshing=" + (displayed != null && displayed.refreshing)
                    + " requests=" + requests + " dispatched=" + dispatches + " received=" + received
                    + " applied=" + applied + " retainedPartial=" + retainedPartial + " clears=" + clears
                    + " selectedChanges=" + selectedChanges + " selectedKept=" + selectedKept
                    + " selectedCleared=" + selectedCleared + " failures=" + failures + " samples=" + samples
                    + " elapsedNs=" + (System.nanoTime() - started) + " failure=" + failure);
        }

        private String reason(String problem) {
            String value = problem == null ? "unknown" : problem.replace('\r', ' ').replace('\n', ' ');
            if (query != null && !query.isEmpty()) value = value.replace(query, "<query>");
            value = value.replaceAll("[A-Za-z0-9+/=_:-]{32,}", "<opaque>");
            return value.length() <= 160 ? value : value.substring(0, 157) + "...";
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        endExport("");
        usage.cancel();
        cancelReading();
        port.presentMaterials(null);
        if (probe != null && ArchitectDiagnostics.debugEnabled()) probe.finish();
        rows.set(Collections.emptyList());
        snapshot.set(null);
        selected.set(null);
        held.set(null);
        boundary = null;
        following = null;
    }
}
