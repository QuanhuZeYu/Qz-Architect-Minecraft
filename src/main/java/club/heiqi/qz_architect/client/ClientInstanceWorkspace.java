package club.heiqi.qz_architect.client;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;

/** 一客户端一工作对象；页面只订阅，关闭页面保留选择，宿主身份变化统一收尾。 */
public final class ClientInstanceWorkspace {

    private final Signal<UUID> selected;
    private final Signal<InstanceFacts> facts;
    private final Signal<Pivot> pivot;
    private final Signal<Boolean> assisting;
    private final Signal<String> feedback;
    private final Signal<Long> viewRevision;
    private final Map<UUID, InstanceView> views = new HashMap<>();
    private final Runnable changed;
    private final Runnable deselected;
    private SingleplayerSession session;
    private Object world, player;
    private int dimension;
    private InstanceSnapshot snapshot;
    private long generation;
    private CellMarker marker;
    private UUID hidden;

    /** 临时指示物不覆盖投影的可见性、图层或透明度。渲染只读已确认的世界格。 */
    static final class CellMarker {

        final Predicate<InstanceSnapshot> valid;
        final long x, y, z;

        CellMarker(long x, long y, long z, Predicate<InstanceSnapshot> valid) {
            this.valid = valid;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    public ClientInstanceWorkspace(ReactiveDomain domain, Runnable changed) {
        this(domain, changed, () -> {});
    }

    ClientInstanceWorkspace(ReactiveDomain domain, Runnable changed, Runnable deselected) {
        this.changed = changed;
        this.deselected = deselected;
        selected = domain.signal(null);
        facts = domain.signal(null);
        pivot = domain.signal(null);
        assisting = domain.signal(false);
        feedback = domain.signal("");
        viewRevision = domain.signal(0L);
    }

    public ReadableSignal<UUID> selected() { return selected; }
    public ReadableSignal<InstanceFacts> facts() { return facts; }
    public ReadableSignal<Boolean> assisting() { return assisting; }
    public ReadableSignal<String> feedback() { return feedback; }
    long generation() { return generation; }

    boolean current(SingleplayerSession active, Object currentWorld, Object currentPlayer, int currentDimension) {
        return session != null && session == active && session.ready() && world == currentWorld && player == currentPlayer
            && dimension == currentDimension;
    }

    public void update(SingleplayerSession available, Object currentWorld, Object currentPlayer, int currentDimension) {
        if (available != null && !available.ready()) available = null;
        if (session != available || world != currentWorld || player != currentPlayer || dimension != currentDimension) {
            session = available;
            world = currentWorld;
            player = currentPlayer;
            dimension = currentDimension;
            snapshot = null;
            views.clear();
            select(null);
            viewRevision.set(viewRevision.get() + 1);
            changed.run();
        }
        if (session == null) return;
        InstanceSnapshot next = session.instances();
        // 换轮不一定更新实例快照，不能跳过报告身份的核对。
        if (marker != null && !marker.valid.test(next)) clearMarker();
        if (snapshot == next) return;
        snapshot = next;
        views.keySet().removeIf(id -> next.find(id) == null);
        UUID id = selected.get();
        InstanceFacts current = id == null ? null : next.find(id);
        if (current == null || current.dimension != dimension) select(null);
        else if (facts.get() != current) {
            publishFacts(current);
            generation++;
        }
    }

    public void select(UUID id) {
        InstanceFacts next = id == null || session == null ? null : session.instances().find(id);
        if (next != null && next.dimension != dimension) next = null;
        UUID value = next == null ? null : next.id;
        if (!java.util.Objects.equals(selected.get(), value)) {
            deselected.run();
            clearMarker();
            hide(false);
            selected.set(value);
            assisting.set(false);
            feedback.set("");
            generation++;
        }
        publishFacts(next);
    }

    /** 临时基准只记蓝图格位，随选中实例一起移动；锚点仍是原本体定义的几何中心。 */
    public static final class Pivot {

        final PreviewPart.Key local;
        private final BlueprintIdentity content;
        private final UUID instance;

        private Pivot(InstanceFacts current, PreviewPart.Key local) {
            this.local = local;
            content = current.content;
            instance = current.id;
        }

        private boolean applies(InstanceFacts current) {
            return current != null && current.contentAvailable() && instance.equals(current.id)
                && content.equals(current.content);
        }

        public long[] world(SpatialTransform transform) {
            return transform.cell(local.x, local.y, local.z);
        }

        public SpatialTransform align(SpatialTransform transform, long[] target) {
            return transform.alignCell(local.x, local.y, local.z, target[0], target[1], target[2]);
        }
    }

    public Pivot pivot(InstanceFacts current) {
        Pivot value = pivot.get();
        return value != null && value.applies(current) ? value : null;
    }

    void pin(InstanceFacts current, PreviewPart.Key local) {
        pivot.set(new Pivot(current, local));
    }

    public void clearPivot() {
        pivot.set(null);
    }

    /** 姿态和补偿平移组成一次提交；普通平移不固定基准的世界位置。 */
    public SpatialTransform oriented(InstanceFacts current, SpatialTransform next) {
        Pivot value = pivot(current);
        return value == null ? next : value.align(next, value.world(current.transform));
    }

    private void publishFacts(InstanceFacts current) {
        Pivot value = pivot.get();
        if (value != null && !value.applies(current)) clearPivot();
        facts.set(current);
    }

    private boolean currentReport(ConstructionReport report, InstanceSnapshot instances) {
        UUID id = selected.get();
        if (id == null) return false;
        ConstructionStatus current = session.constructions().get(id);
        if (current == null || current.report != report) return false;
        // 同一快照内复用定位时已验证的变换。
        if (marker != null && instances == snapshot) return true;
        InstanceFacts item = instances.find(id);
        return item != null && item.contentAvailable() && report.matches(item);
    }

    void locate(ConstructionReport report, ConstructionIssue issue) {
        clearMarker();
        if (session == null || !session.ready() || !currentReport(report, session.instances())) return;
        long[] cell = issue.worldCell();
        if (cell != null && report.issues.contains(issue))
            marker = new CellMarker(cell[0], cell[1], cell[2], next -> currentReport(report, next));
    }

    /** 用途标在查找时的投影格，不借用施工报告，也不把它解释为尚未建造。 */
    void locate(InstanceFacts target, SiteInspection.Cell cell) {
        clearMarker();
        if (session == null || !session.ready() || !target.id.equals(selected.get())
            || session.instances().find(target.id) != target || !target.contentAvailable()) return;
        marker = new CellMarker(cell.x, cell.y, cell.z, next -> next.find(target.id) == target);
    }

    CellMarker marker() {
        return marker;
    }

    void clearMarker() {
        marker = null;
    }

    /** 按住临时隐藏仅遮住当前对象，不重写显示设置、分层或回收其网格。 */
    void hide(boolean down) {
        hidden = down ? selected.get() : null;
    }

    UUID hidden() {
        return hidden;
    }

    public InstanceView view(UUID id) {
        viewRevision.get();
        InstanceView view = views.get(id);
        if (view != null) return view;
        InstanceFacts current = session == null ? null : session.instances().find(id);
        if (current == null) return null;
        view = InstanceView.defaults(current);
        views.put(id, view);
        return view;
    }

    public void configure(UUID id, InstanceView view) {
        if (session == null || session.instances().find(id) == null) return;
        views.put(id, java.util.Objects.requireNonNull(view));
        generation++;
        viewRevision.set(viewRevision.get() + 1);
        feedback.set("");
        changed.run();
    }

    public void assist(boolean enabled) {
        assisting.set(enabled && facts.get() != null && facts.get().contentAvailable());
        generation++;
        feedback.set("");
    }

    public void feedback(String value) {
        feedback.set(value);
    }
}
