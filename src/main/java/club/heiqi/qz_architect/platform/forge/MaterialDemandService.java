package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.InventoryMaterialDemand;
import club.heiqi.qz_architect.core.construction.ConstructionConfig.InitialContents;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockMaterialDemand;
import club.heiqi.qz_architect.storage.material.MaterialDemandCache;
import club.heiqi.qz_architect.storage.material.MaterialUseScan;

/** 宿主冻结授权和输入；单个工作泵轮转内容，同内容共享计算，回执只保留每个查询的最新一页。 */
final class MaterialDemandService implements AutoCloseable {

    private static final int MAX_PENDING = 4, MAX_INVALIDATIONS = 16, MAX_KEYS = 256, MAX_WORK = 2048;
    private static final long SLICE_NANOS = 8_000_000L;
    private final SessionWorker worker;
    private final Consumer<Runnable> post;
    private final BooleanSupplier active;
    private final MaterialDemandResolver resolver = new MaterialDemandResolver();
    private final ForgeBlockMaterialDemand blocks = new ForgeBlockMaterialDemand();
    private final Path directory;
    private MaterialDemandCache cache;
    private final AtomicLong contentRevision = new AtomicLong();
    private final Object lock = new Object();
    private final Set<UUID> invalidations = new HashSet<>();
    private final List<Request<?>> requests = new ArrayList<>();
    private final Map<String, String> preparedKeys = new LinkedHashMap<>(32, 0.75f, true);
    private long readingRevision;
    private volatile long supplyRevision = ForgeMaterialSupplies.revision();
    private int turn;
    private int pendingUses;
    private boolean invalidateAll, pumpQueued, deliveryQueued;
    private volatile boolean closed;
    private final InstanceDemandSelections selections;
    private final List<MaterialPreparationQuery> observers = new ArrayList<>();
    private volatile MaterialDemandProbe.Window timing;

    InstanceDemandSelection selection(club.heiqi.qz_architect.core.instance.InstanceFacts facts,
        net.minecraft.world.WorldServer world, Path progressRoot) {
        return selection(facts, world, progressRoot, false);
    }

    InstanceDemandSelection selectionForSupply(club.heiqi.qz_architect.core.instance.InstanceFacts facts,
        net.minecraft.world.WorldServer world, Path progressRoot) {
        return selection(facts, world, progressRoot, facts.construction.tracking
            == club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.DYNAMIC);
    }

    private InstanceDemandSelection selection(club.heiqi.qz_architect.core.instance.InstanceFacts facts,
        net.minecraft.world.WorldServer world, Path progressRoot, boolean fresh) {
        return selections.acquire(facts, world, progressRoot, fresh);
    }

    private void wake() {
        synchronized (lock) {
            // 运行中只合并通知，由泵的 finally 复查，避免宿主读取后台正在清理的 reader。
            if (closed || pumpQueued) return;
            // 提前唤醒复用单排合并；只等待宿主且没有 ready 时不空排后台泵。
            if (invalidateAll || !invalidations.isEmpty() || hasWorkLocked()) scheduleLocked();
        }
    }

    private final AtomicLong publications = new AtomicLong();
    long publication() { return publications.incrementAndGet(); }

    void observe(MaterialPreparationQuery observer) {
        observers.removeIf(MaterialPreparationQuery::closed);
        if (observers.size() >= MAX_PENDING) throw new IllegalArgumentException("材料观察订阅已达上限");
        observers.add(observer);
    }

    void pumpHost(long deadline) {
        MaterialDemandProbe.Window tracing = timing;
        if (!ArchitectDiagnostics.debugEnabled()) timing = tracing = null;
        else if (tracing == null || !MaterialDemandProbe.enabled(tracing.revision)) timing = tracing = new MaterialDemandProbe.Window();
        long started = tracing == null ? 0 : System.nanoTime();
        if (tracing != null) tracing.presence(observers.size(), selections.scanning());
        observers.removeIf(MaterialPreparationQuery::closed);
        for (MaterialPreparationQuery observer : new ArrayList<>(observers)) observer.pump(deadline);
        selections.pumpHost(deadline);
        wake();
        if (tracing != null && MaterialDemandProbe.enabled(tracing.revision)) {
            tracing.host(System.nanoTime() - started, observers.size(), selections.scanning());
            if (tracing.full()) tracing.finish("window");
        }
    }

    MaterialDemandService(Path directory, SessionWorker worker, Consumer<Runnable> post, BooleanSupplier active) {
        this.directory = directory;
        this.worker = worker;
        this.post = post;
        this.active = active;
        selections = new InstanceDemandSelections(this::resolver, contentRevision::get, this::wake);
        blocks.refresh(resolver);
        InventoryMaterialDemand
            .register(resolver, club.heiqi.qz_architect.content.vanilla.VanillaContracts.INVENTORY, "qz:vanilla", null, club.heiqi.qz_architect.platform.forge.content.ForgeInventoryMaterialItems::resolve);
        // 两种 ANNEX 来源都是主体凭据；SOURCE 同名记录仍由主体材料能力解释。
        for (String contract : new String[] { "forge:creative_block_source", "forge:block_source" })
            resolver.register(
                club.heiqi.qz_architect.core.content.ContentRecord.ANNEX, contract, "qz:forge", null,
                MaterialDemandResolver.Capability.empty());
        cache = newCache();
    }

    private MaterialDemandCache newCache() {
        return new MaterialDemandCache(
            directory,
            () -> !closed && active.getAsBoolean() && readingRevision == contentRevision.get() && blocks.current(),
            resolver::revision);
    }

    private void refreshBlocks() {
        long nextSupplyRevision = ForgeMaterialSupplies.revision();
        if (blocks.current() && supplyRevision == nextSupplyRevision) return;
        if (!blocks.current()) blocks.refresh(resolver);
        supplyRevision = nextSupplyRevision;
        synchronized (lock) {
            contentRevision.incrementAndGet();
            invalidations.clear();
            invalidateAll = true;
            scheduleLocked();
        }
    }

    MaterialDemandResolver resolver() {
        refreshBlocks();
        return resolver;
    }

    long contentRevision() {
        return contentRevision.get();
    }

    interface Subscription extends AutoCloseable {

        default boolean stalePage() { return false; }

        @Override
        void close();
    }

    Subscription page(Path card, BlueprintIdentity identity, String query, String cursor,
        Consumer<Outcome<MaterialDemand.Page>> reply) {
        validateQuery(query, cursor);
        return read(
            identity,
            fixed -> cache.page(card, identity, fixed, query, cursor, false),
            false,
            (page, keys, supplies, selectionFacts) -> page,
            reply);
    }

    Subscription page(Path card, BlueprintIdentity identity, InitialContents contents, String query, String cursor,
        Consumer<Outcome<MaterialDemand.Page>> reply) {
        validateQuery(query, cursor);
        return read(identity, fixed -> cache.page(card, identity, fixed, query, cursor, false), false,
            (page, keys, supplies, selectionFacts) -> page, reply, null, java.util.Objects.requireNonNull(contents));
    }

    private String invalidReason(MaterialDemandResolver.Snapshot fixed, ForgeMaterialSupplies.Snapshot supplies,
        long version) {
        if (!blocks.current() || fixed.revision != resolver.revision()
            || !supplies.current()) return "材料注册或供给能力已变化，请刷新";
        return version != contentRevision.get() ? "蓝图内容已变化，请刷新材料需求" : "";
    }

    /** 独立于页面和现场选择器；给材料泵和它的下一片保留接纳位置。 */
    Subscription firstUse(Path card, InstanceFacts facts, MaterialDemand.Row item,
        Consumer<Outcome<SiteInspection.Cell>> reply) {
        if (closed) throw new IllegalArgumentException("材料查询会话已关闭");
        if (pendingUses >= MAX_PENDING) throw new RejectedExecutionException(worker.busyMessage());
        refreshBlocks();
        MaterialDemandResolver.Snapshot fixed = resolver.snapshot().forConstruction(facts.construction.initialContents);
        ForgeMaterialSupplies.Snapshot supplies = ForgeMaterialSupplies.snapshot();
        long version = contentRevision.get();

        class Search implements Subscription {
            private volatile boolean cancelled;
            private MaterialUseScan scan;
            private Outcome<SiteInspection.Cell> result;
            private Exception failure;

            private boolean live() {
                return !cancelled && !closed && active.getAsBoolean();
            }

            boolean step() {
                if (!live() || !invalidReason(fixed, supplies, version).isEmpty()) return true;
                long deadline = System.nanoTime() + SLICE_NANOS;
                try {
                    if (scan == null) scan = new MaterialUseScan(card, facts.content, directory, fixed, item,
                        () -> live() && version == contentRevision.get());
                    if (!scan.advance(deadline, MAX_WORK)) return false;
                    result = Outcome.ok(scan.result(facts.transform));
                } catch (IOException | RuntimeException error) {
                    failure = error;
                }
                return true;
            }

            void finish() {
                if (scan != null) try {
                    scan.close();
                } catch (IOException | RuntimeException error) {
                    if (failure == null) failure = error;
                    else failure.addSuppressed(error);
                }
                scan = null;
                post.accept(this::deliver);
            }

            private void deliver() {
                pendingUses--;
                if (!live()) return;
                String problem = invalidReason(fixed, supplies, version);
                if (!problem.isEmpty()) reply.accept(Outcome.failed(problem));
                else if (failure != null) {
                    ServerRuntime.LOG.error("材料用途读取失败 content=" + facts.content.id, failure);
                    reply.accept(Outcome.failed("材料用途读取失败：" + failure.getMessage()));
                } else if (result == null) reply.accept(Outcome.failed("材料用途查询提前结束"));
                else reply.accept(result);
            }

            @Override
            public void close() {
                cancelled = true;
            }
        }

        Search search = new Search();
        worker.executeSlices(search::step, search::finish);
        pendingUses++;
        return search;
    }

    /** 不透明精确键由工作者逐项计算；宿主只按键查库存。 */
    static final class PreparedPage {

        final MaterialDemand.Page demand;
        final List<String> keys;
        final ForgeMaterialSupplies.Snapshot supplies;
        final InstanceDemandSelection selection;

        boolean current() { return supplies.current() && (selection == null || !selection.invalid()); }

        PreparedPage(MaterialDemand.Page demand, List<String> keys, ForgeMaterialSupplies.Snapshot supplies,
            InstanceDemandSelection selection) {
            if (keys.size() != demand.rows.size()) throw new IllegalArgumentException("备料键与材料行数量不一致");
            this.supplies = supplies;
            this.selection = selection;
            this.demand = demand;
            this.keys = java.util.Collections.unmodifiableList(new ArrayList<>(keys));
        }
    }

    Subscription remaining(Path card, BlueprintIdentity identity, InstanceDemandSelection selection,
        String query, String cursor, boolean exactOnly, Consumer<Outcome<PreparedPage>> reply) {
        try {
            validateQuery(query, cursor);
            return read(identity, fixed -> cache.page(card, identity, fixed, query, cursor, exactOnly, selection),
                true, PreparedPage::new, reply, selection);
        } catch (RuntimeException | Error failure) {
            if (selection != null) selection.retireHost();
            throw failure;
        }
    }

    Subscription matching(Path card, BlueprintIdentity identity, InstanceDemandSelection selection,
        List<MaterialDemand.Row> candidates, Consumer<Outcome<MaterialDemand.Page>> reply) {
        try {
            List<MaterialDemand.Row> snapshot = new ArrayList<>(candidates);
            return read(identity, fixed -> cache.matching(card, identity, fixed, snapshot, selection),
                false, (page, keys, supplies, selectionFacts) -> page, reply, selection);
        } catch (RuntimeException | Error failure) {
            if (selection != null) selection.retireHost();
            throw failure;
        }
    }

    /** 只由活动页面持有一个临时复核；复核结果不挤占展示缓存，不变化就不触发失效。 */
    Subscription recheckInventory(Path card, club.heiqi.qz_architect.core.instance.InstanceFacts facts,
        net.minecraft.world.WorldServer world, Path progressRoot, DynamicInstanceDemandSelection baseline,
        Consumer<Outcome<Boolean>> reply) {
        DynamicInstanceDemandSelection checking = selections.acquireDynamic(facts, world, progressRoot);
        checking.scanKind("recheck");
        try {
            Subscription reading = read(facts.content, fixed -> cache.recheck(card, facts.content, fixed, checking), false,
                (page, keys, supplies, selectionFacts) -> !java.util.Arrays.equals(
                    baseline.inventoryFingerprint(), checking.inventoryFingerprint()),
                outcome -> {
                    checking.invalidateHost();
                    reply.accept(outcome);
                }, checking);
            return () -> {
                try {
                    reading.close();
                } finally {
                    checking.invalidateHost();
                }
            };
        } catch (RuntimeException | Error failure) {
            checking.invalidateHost();
            throw failure;
        }
    }

    private static void validateQuery(String query, String cursor) {
        if (query != null && query.length() > 4096 || cursor != null && cursor.length() > 256)
            throw new IllegalArgumentException("材料查询或游标过长");
    }

    private interface Query {

        MaterialDemandCache.Query open(MaterialDemandResolver.Snapshot fixed) throws IOException;
    }

    private interface Mapping<T> {

        T apply(MaterialDemand.Page page, List<String> keys, ForgeMaterialSupplies.Snapshot supplies,
            InstanceDemandSelection selection);
    }

    private <T> Subscription read(BlueprintIdentity identity, Query query, boolean prepared, Mapping<T> mapping,
        Consumer<Outcome<T>> reply) {
        return read(identity, query, prepared, mapping, reply, null, null);
    }

    private <T> Subscription read(BlueprintIdentity identity, Query query, boolean prepared, Mapping<T> mapping,
        Consumer<Outcome<T>> reply, InstanceDemandSelection selection) {
        InitialContents contents = selection == null ? null : selection.facts.construction.initialContents;
        return read(identity, query, prepared, mapping, reply, selection, contents);
    }

    private <T> Subscription read(BlueprintIdentity identity, Query query, boolean prepared, Mapping<T> mapping,
        Consumer<Outcome<T>> reply, InstanceDemandSelection selection, InitialContents contents) {
        if (closed) throw new IllegalArgumentException("材料查询会话已关闭");
        refreshBlocks();
        synchronized (lock) {
            if (closed) throw new IllegalArgumentException("材料查询会话已关闭");
            if (requests.size() >= MAX_PENDING) {
                // 未接纳的选择器尚未打开后台资源；宿主直接撤销监听，不再竞争工作队列。
                if (selection != null) selection.retireHost();
                reply.accept(Outcome.failed("材料查询正在处理，请稍后重试"));
                return () -> {};
            }
            MaterialDemandResolver.Snapshot fixed = resolver.snapshot();
            if (contents != null) fixed = fixed.forConstruction(contents);
            Request<T> request = new Request<>(
                identity,
                fixed,
                contentRevision.get(),
                query,
                prepared,
                mapping,
                reply,
                selection,
                contents);
            requests.add(request);
            scheduleLocked();
            return request;
        }
    }

    private static void closeUnused(InstanceDemandSelection selection) throws IOException {
        // 请求尚未打开也可能引用已完成缓存；只有缓存淘汰可以关闭这份共享快照。
        if (selection.finished) return;
        selection.close();
    }

    private final class Request<T> implements Subscription {

        final BlueprintIdentity identity;
        final InstanceDemandSelection selection;
        final MaterialDemandResolver.Snapshot fixed;
        final InitialContents contents;
        final long version;
        final ForgeMaterialSupplies.Snapshot supplies;
        final Query query;
        final boolean prepared;
        final Mapping<T> mapping;
        final Consumer<Outcome<T>> reply;
        MaterialDemandCache.Query reader;
        InstanceDemandSelection readerSelection;
        MaterialDemand.Page preparing;
        final List<String> keys = new ArrayList<>(MaterialDemand.MAX_ROWS);
        Outcome<T> latest;
        volatile boolean terminal, cancelled;
        private volatile boolean stalePage;
        boolean cleaned;

        Request(BlueprintIdentity identity, MaterialDemandResolver.Snapshot fixed, long version, Query query,
            boolean prepared, Mapping<T> mapping, Consumer<Outcome<T>> reply,
            InstanceDemandSelection selection, InitialContents contents) {
            this.selection = selection;
            this.contents = contents;
            this.supplies = selection == null ? ForgeMaterialSupplies.snapshot() : selection.supplies;
            this.identity = identity;
            this.fixed = fixed;
            this.version = version;
            this.query = query;
            this.prepared = prepared;
            this.mapping = mapping;
            this.reply = reply;
        }

        String invalidReason() {
            return MaterialDemandService.this.invalidReason(fixed, supplies, version);
        }

        void open() throws IOException {
            if (reader != null) return;
            reader = query.open(fixed);
            // 游标可复用另一份完成快照；宿主边界只验证一次，并保留缓存实际持有的选择器。
            MaterialDemandResolver.Selection actual = reader.selection();
            if (actual != null && !(actual instanceof InstanceDemandSelection))
                throw new IOException("材料缓存返回了非实例选择器：" + actual.getClass().getName());
            readerSelection = (InstanceDemandSelection) actual;
        }

        void poll() {
            if (preparing == null) preparing = reader.poll();
        }

        void deliverPrepared(long deadline) throws IOException {
            if (preparing == null || terminal || cancelled) return;
            if (prepared) {
                while (keys.size() < preparing.rows.size() && System.nanoTime() < deadline)
                    keys.add(key(preparing.rows.get(keys.size())));
                if (keys.size() < preparing.rows.size()) return;
            }
            MaterialDemand.Page page = preparing;
            T value = mapping.apply(page, keys, supplies, readerSelection);
            preparing = null;
            keys.clear();
            if (page.complete) cleanup();
            publish(Outcome.ok(value), page.complete);
        }

        void publish(Outcome<T> outcome, boolean last) {
            synchronized (lock) {
                if (closed || cancelled || terminal) return;
                // 尚未交给宿主的 partial 可被新修订覆盖；final/失败使该订阅终止。
                latest = outcome;
                terminal = last;
                queueDeliveryLocked();
            }
        }

        @Override
        public boolean stalePage() { return stalePage; }

        void fail(Exception failure) {
            stalePage = failure instanceof MaterialDemandCache.StalePage;
            try {
                cleanup();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
                stalePage = false;
            }
            if (!stalePage && !closed && active.getAsBoolean() && !cancelled && invalidReason().isEmpty())
                ServerRuntime.LOG.error("蓝图材料需求读取失败 content=" + identity.id, failure);
            publish(Outcome.failed("材料需求读取失败：" + failure.getMessage()), true);
        }

        void cleanup() throws IOException {
            if (cleaned) return;
            cleaned = true;
            preparing = null;
            keys.clear();
            if (reader != null) {
                MaterialDemandCache.Query closing = reader;
                reader = null;
                readerSelection = null;
                closing.close();
            } else if (selection != null) closeUnused(selection);
        }

        Runnable delivery() {
            Outcome<T> outcome = latest;
            latest = null;
            return () -> {
                if (closed || cancelled || !active.getAsBoolean()) return;
                String problem = invalidReason();
                if (!problem.isEmpty()) {
                    close();
                    reply.accept(Outcome.failed(problem));
                } else reply.accept(outcome);
            };
        }

        @Override
        public void close() {
            synchronized (lock) {
                if (cancelled) return;
                cancelled = true;
                latest = null;
                if (requests.contains(this)) scheduleLocked();
            }
        }
    }

    private String key(MaterialDemand.Row row) {
        String key = preparedKeys.get(row.key());
        if (key == null) {
            key = club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems
                .key(row.identity, row.damage, row.data());
            if (preparedKeys.size() == MAX_KEYS) preparedKeys.remove(
                preparedKeys.keySet()
                    .iterator()
                    .next());
            preparedKeys.put(row.key(), key);
        }
        return key;
    }

    private void scheduleLocked() {
        if (closed || pumpQueued) return;
        pumpQueued = true;
        try {
            worker.execute(this::pump);
        } catch (RejectedExecutionException failure) {
            pumpQueued = false;
            for (Request<?> request : requests)
                if (!request.cancelled && !request.terminal) reject(request, worker.busyMessage());
            if (invalidateAll || !invalidations.isEmpty()) ServerRuntime.LOG.error("材料缓存失效入队失败", failure);
        }
    }

    private <T> void reject(Request<T> request, String message) {
        request.publish(Outcome.failed(message), true);
    }

    private void pump() {
        try {
            applyInvalidations();
            List<Request<?>> snapshot;
            synchronized (lock) {
                snapshot = new ArrayList<>(requests);
            }
            List<Request<?>> live = new ArrayList<>(MAX_PENDING);
            for (Request<?> request : snapshot) {
                if (request.cancelled || request.terminal || closed || !active.getAsBoolean()) {
                    try {
                        request.cleanup();
                    } catch (IOException failure) {
                        ServerRuntime.LOG.error("取消材料查询清理失败", failure);
                    }
                    synchronized (lock) {
                        if (request.cancelled || closed || !active.getAsBoolean() || request.latest == null) {
                            requests.remove(request);
                        }
                    }
                } else if (!request.terminal) {
                    String problem = request.invalidReason();
                    if (problem.isEmpty()) live.add(request);
                    else request.fail(new IOException(problem));
                }
            }
            if (live.isEmpty()) return;
            if (turn >= live.size()) turn = 0;
            Request<?> selected = live.get(turn++);
            readingRevision = selected.version;
            long deadline = System.nanoTime() + SLICE_NANOS;
            List<Request<?>> group = new ArrayList<>(MAX_PENDING);
            // 轮换同内容查询的读页与键计算优先级，避免稀疏筛选独占最终文件扫描。
            int start = live.indexOf(selected);
            for (int i = 0; i < live.size(); i++) {
                Request<?> request = live.get((start + i) % live.size());
                if (!selected.identity.equals(request.identity)
                    || !java.util.Objects.equals(selected.contents, request.contents)
                    || !(selected.selection == null ? request.selection == null
                        : request.selection != null && selected.selection.key().equals(request.selection.key()))) continue;
                try {
                    request.deliverPrepared(deadline);
                    if (!request.terminal && !request.cancelled) {
                        request.open();
                        // 游标可采用同目标的另一份完成快照；工作片只合并实际共享的计算。
                        if (group.isEmpty() || request.readerSelection == group.get(0).readerSelection) group.add(request);
                    }
                } catch (IOException | RuntimeException failure) {
                    request.fail(failure);
                }
            }
            if (group.isEmpty()) return;
            List<MaterialDemandCache.Query> readers = new ArrayList<>(group.size());
            for (Request<?> request : group) readers.add(request.reader);
            try {
                MaterialDemandCache.Query reader = readers.get(0);
                MaterialDemandProbe.Window window = timing;
                if (window != null && !MaterialDemandProbe.enabled(window.revision)) window = null;
                DynamicInstanceDemandSelection selection = group.get(0).readerSelection instanceof DynamicInstanceDemandSelection
                    ? (DynamicInstanceDemandSelection) group.get(0).readerSelection : null;
                MaterialDemandProbe.Scan tracing = selection == null ? null : selection.timing();
                boolean measured = window != null || tracing != null;
                long cells = measured ? reader.processedCells() : 0, extras = measured ? reader.processedExtras() : 0;
                long mergeRows = measured ? reader.processedMergeRows() : 0, started = measured ? System.nanoTime() : 0;
                try { cache.advance(readers, deadline, MAX_WORK); }
                finally {
                    if (measured && (tracing != null && MaterialDemandProbe.enabled(tracing.revision)
                        || window != null && MaterialDemandProbe.enabled(window.revision))) {
                        long completedNs = System.nanoTime(), elapsed = completedNs - started;
                        long cellsDelta = reader.processedCells() - cells, extrasDelta = reader.processedExtras() - extras;
                        long mergeDelta = reader.processedMergeRows() - mergeRows;
                        if (tracing != null && MaterialDemandProbe.enabled(tracing.revision))
                            tracing.worker(elapsed, cellsDelta, extrasDelta, mergeDelta, selection.finished, completedNs);
                        if (window != null && MaterialDemandProbe.enabled(window.revision))
                            window.worker(elapsed, cellsDelta, extrasDelta, mergeDelta);
                    }
                }
                for (Request<?> request : group) if (!request.cancelled) {
                    request.poll();
                    request.deliverPrepared(deadline);
                }
            } catch (IOException | RuntimeException failure) {
                try {
                    cache.invalidate(selected.identity.id);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                for (Request<?> request : group) request.fail(failure);
            }
        } catch (Error failure) {
            List<Request<?>> stopped;
            synchronized (lock) {
                stopped = new ArrayList<>(requests);
            }
            for (Request<?> request : stopped) if (!request.terminal)
                request.fail(new IOException("材料工作者异常终止 content=" + request.identity.id, failure));
            throw failure;
        } finally {
            synchronized (lock) {
                // 泵运行中的唤醒已合并；清标后重查已发布的 ready，避免漏掉并发进展。
                pumpQueued = false;
                if (!closed && (invalidateAll || !invalidations.isEmpty() || hasWorkLocked())) scheduleLocked();
            }
        }
    }

    private boolean hasWorkLocked() {
        for (Request<?> request : requests)
            if (request.cancelled || !request.cleaned && (request.terminal
                || request.reader == null || !request.reader.waiting())) return true;
        return false;
    }

    private void queueDeliveryLocked() {
        if (closed || deliveryQueued) return;
        deliveryQueued = true;
        post.accept(this::deliver);
    }

    private void deliver() {
        List<Runnable> deliveries = new ArrayList<>(MAX_PENDING);
        synchronized (lock) {
            deliveryQueued = false;
            java.util.Iterator<Request<?>> iterator = requests.iterator();
            while (iterator.hasNext()) {
                Request<?> request = iterator.next();
                if (request.latest != null && !request.cancelled) deliveries.add(request.delivery());
                // 拒绝也必须经过后台收尾；宿主交付回执不接管 reader 的所有权。
                if (request.terminal && request.cleaned) iterator.remove();
            }
        }
        for (Runnable delivery : deliveries) delivery.run();
    }

    /** 发布有界失效信号立即返回；当前工作片经 active 停步，工作者负责关闭 reader 和 run。 */
    void invalidate(UUID content) {
        synchronized (lock) {
            if (closed) return;
            contentRevision.incrementAndGet();
            if (!invalidateAll) {
                invalidations.add(content);
                if (invalidations.size() > MAX_INVALIDATIONS) {
                    invalidations.clear();
                    invalidateAll = true;
                }
            }
            scheduleLocked();
        }
    }

    private void applyInvalidations() {
        List<UUID> changed;
        boolean all;
        synchronized (lock) {
            changed = new ArrayList<>(invalidations);
            invalidations.clear();
            all = invalidateAll;
            invalidateAll = false;
        }
        if (all) {
            closeCache();
            cache = newCache();
            return;
        }
        for (UUID content : changed) try {
            cache.invalidate(content);
        } catch (IOException failure) {
            ServerRuntime.LOG.error("材料缓存失效清理失败 content=" + content, failure);
        }
    }

    private void closeCache() {
        try {
            cache.close();
        } catch (IOException failure) {
            ServerRuntime.LOG.error("关闭材料需求缓存失败", failure);
        }
        preparedKeys.clear();
    }

    @Override
    public void close() {
        MaterialDemandProbe.Window tracing = timing;
        if (tracing != null) tracing.finish("close");
        timing = null;
        for (MaterialPreparationQuery observer : new ArrayList<>(observers)) observer.close();
        observers.clear();
        selections.closeHost();
        synchronized (lock) {
            if (closed) return;
            closed = true;
            invalidations.clear();
            invalidateAll = false;
            for (Request<?> request : requests) {
                request.cancelled = true;
                request.latest = null;
            }
        }
        worker.finish(() -> {
            List<Request<?>> closing;
            synchronized (lock) {
                closing = new ArrayList<>(requests);
                requests.clear();
            }
            for (Request<?> request : closing) try {
                request.cleanup();
            } catch (IOException failure) {
                ServerRuntime.LOG.error("关闭材料查询失败", failure);
            }
            closeCache();
        });
    }
}
