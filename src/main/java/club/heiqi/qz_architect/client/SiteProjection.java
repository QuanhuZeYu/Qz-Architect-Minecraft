package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import club.heiqi.qz_architect.client.PreviewPart.Key;
import club.heiqi.qz_architect.client.SiteWindow.Slot;
import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Changes;
import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.construction.SiteInspection.Status;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.uilib.ui.reactive.Signal;

/** 选中实例独占的现场投影。关页后仍可观察世界，换对象则归还临时网格和监听。 */
public final class SiteProjection {

    static final int PART_EDGE = 8;

    public enum Filter {
        DIFFERENCES,
        MISSING,
        OCCUPIED,
        DIFFERENT,
        UNKNOWN,
        ALL;

        boolean includes(Status status) {
            if (this == ALL) return true;
            switch (status) {
                case MATCH:
                    return false;
                case MISSING:
                    return this == DIFFERENCES || this == MISSING;
                case OCCUPIED:
                    return this == DIFFERENCES || this == OCCUPIED;
                case DIFFERENT:
                    return this == DIFFERENCES || this == DIFFERENT;
                default:
                    return this == UNKNOWN;
            }
        }
    }

    public static final class Summary {

        private final UUID id;
        public final Filter filter;
        public final int total, available, finished, matching, missing, occupied, different, unchecked, unsupported;
        public final boolean limited;
        public final String problem;
        public final Result example;

        private Summary(SiteProjection owner, int total, int[] counts, Result example) {
            id = owner.id;
            filter = owner.filter;
            problem = owner.problem;
            this.example = example;
            this.total = total;
            available = owner.window.available;
            limited = owner.window.limited;
            matching = counts[Status.MATCH.ordinal()];
            missing = counts[Status.MISSING.ordinal()];
            occupied = counts[Status.OCCUPIED.ordinal()];
            different = counts[Status.DIFFERENT.ordinal()];
            unchecked = counts[Status.UNCHECKED.ordinal()];
            unsupported = counts[Status.UNSUPPORTED.ordinal()];
            finished = matching + missing + occupied + different + unchecked + unsupported;
        }
    }

    private final ClientRuntime client;
    private final Signal<Summary> summary;
    private Set<Key> models = Collections.emptySet();
    private final Set<Key> targets = new HashSet<>();
    private UUID id;
    private Filter filter;
    private PreviewSession preview;
    private InstanceFacts fixed;
    private long generation, capabilities;
    private SingleplayerSession.Query watch = SingleplayerSession.Query.NONE;
    private Changes changes;
    private SiteOverlay overlay;
    private SiteWindow window;
    private SingleplayerSession.Query query = SingleplayerSession.Query.NONE;
    private List<Slot> requested;
    private String problem;
    private boolean dirty;

    SiteProjection(ClientRuntime client) {
        this.client = client;
        summary = client.uiDomain().signal(null);
    }

    public boolean active(UUID instance) {
        Summary current = summary.get();
        return current != null && current.id.equals(instance);
    }

    public Summary summary() {
        return summary.get();
    }

    public void start(UUID instance) {
        if (!instance.equals(client.workspace().selected().get()) || active(instance)) return;
        stop();
        id = instance;
        filter = Filter.DIFFERENCES;
        reset();
        publish();
    }

    public void stop() {
        if (id == null) return;
        detach();
        id = null;
        window = null;
        summary.set(null);
    }

    public void refresh() {
        if (id == null) return;
        reset();
        publish();
    }

    public void filter(Filter next) {
        if (id == null || filter == next) return;
        filter = next;
        if (preview != null) preview.maskEpoch++;
        publish();
    }

    boolean running() {
        return id != null;
    }

    Set<Key> models() {
        return models;
    }

    boolean marked(Key key) {
        return targets.contains(key);
    }

    boolean current() {
        return preview != null && !preview.closed && preview.generation == generation && preview.transform == fixed.transform;
    }

    SiteOverlay overlay() {
        return current() ? overlay : null;
    }

    void tick(long deadline) {
        if (!running()) return;
        InstanceFacts selected = client.workspace().facts().get();
        if (selected == null || !id.equals(selected.id) || !selected.contentAvailable()) {
            stop();
            return;
        }
        PreviewSession next = client.instancePreview(id);
        InstanceView view = client.workspace().view(id);
        if (next == null || !next.active || next.failed || next.closed || next.facts != selected
            || next.transform != selected.transform || next.view != view || !view.enabled || view.opacity == 0) {
            if (preview != null) {
                detach();
                publish();
            }
            return;
        }
        if (preview != next) {
            detach();
            preview = next;
            preview.projection(this);
            overlay = new SiteOverlay();
        }
        long revision = ForgeBlockContent.currentRevision();
        if (fixed != selected || generation != next.generation || revision != capabilities) {
            fixed = selected;
            generation = next.generation;
            capabilities = revision;
            reset();
        }
        // 被淘汰的分区和本 tick 到达的现场更新先撤下，再决定是否发布这一批。
        dirty |= window.synchronize(next);
        if (changes != null) dirty |= window.invalidate(changes.drain());
        if (dirty) {
            publish();
            if (System.nanoTime() >= deadline) return;
        }
        if (changes != null && requested == null && problem.isEmpty() && summary.get().finished < summary.get().total) {
            request();
        }
    }

    private void reset() {
        watch.close();
        watch = SingleplayerSession.Query.NONE;
        changes = null;
        query.close();
        query = SingleplayerSession.Query.NONE;
        requested = null;
        window = new SiteWindow();
        problem = "";
        dirty = true;
        if (fixed == null) return;
        preview.maskEpoch++;
        SiteWindow owner = window;
        try {
            watch = client.session().watchSite(id, fixed.revision, outcome -> client.post(() -> {
                if (window != owner) return;
                if (outcome.success()) changes = outcome.value;
                else problem = outcome.error;
                dirty = true;
            }));
        } catch (IllegalStateException unavailable) {
            problem = unavailable.getMessage();
        }
    }

    private void detach() {
        fixed = null;
        reset();
        if (preview != null && !preview.closed) preview.projection(null);
        preview = null;
        overlay = null;
        models = Collections.emptySet();
        targets.clear();
    }

    private void request() {
        List<Slot> batch = window.take();
        if (batch.isEmpty()) return;
        List<Cell> cells = new ArrayList<>(batch.size());
        for (Slot slot : batch) cells.add(slot.cell);
        requested = batch;
        try {
            query = client.session().inspectSite(id, fixed.revision, cells,
                outcome -> client.post(() -> accept(batch, outcome)));
        } catch (IllegalStateException unavailable) {
            requested = null;
            problem = unavailable.getMessage();
            dirty = true;
        }
    }

    private void accept(List<Slot> batch, Outcome<List<Result>> outcome) {
        if (requested != batch) return;
        query.close();
        query = SingleplayerSession.Query.NONE;
        requested = null;
        if (outcome.success()) window.accept(batch, outcome.value);
        else problem = outcome.error;
        dirty = true;
    }

    private void publish() {
        dirty = false;
        int total = 0;
        int[] counts = new int[Status.values().length];
        Result example = null;
        Set<Key> visible = new HashSet<>();
        targets.clear();
        List<Result> outlines = new ArrayList<>();
        for (Slot slot : window.slots()) {
            total++;
            Result value = slot.result;
            if (value == null) continue;
            Status status = value.status;
            counts[status.ordinal()]++;
            if (example == null && status == Status.DIFFERENT) example = value;
            if (!filter.includes(status)) continue;
            targets.add(slot.key);
            if (status == Status.MISSING || status == Status.MATCH) visible.add(slot.key);
            else outlines.add(value);
        }
        if (overlay != null) overlay.replace(outlines);
        // 单纯新增结果允许旧批次先提交，撤回格位则立即拒绝旧索引。过滤中的批次持有原集合。
        if (preview != null && !visible.equals(models)) {
            for (Key key : models) {
                if (!visible.contains(key)) preview.maskChanged(key, true);
            }
            for (Key key : visible) {
                if (!models.contains(key)) preview.maskChanged(key, false);
            }
        }
        models = Collections.unmodifiableSet(visible);
        summary.set(new Summary(this, total, counts, example));
    }
}
