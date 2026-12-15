package club.heiqi.qz_architect.client;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintIndex;

/** 多实例可见性与公平调度；事实扫描、工作集探索和准备共用客户端预算。 */
final class PreviewCoordinator {

    private static final int RESIDENT_SECTIONS = 256;
    private static final int RESIDENT_FACES = 262144;
    private final ClientRuntime runtime;
    private final PreviewBackend backend;
    private final PreviewPreparation preparation;
    private final Map<UUID, PreviewSession> instances = new LinkedHashMap<>();
    private final List<PreviewSession> ordered = new ArrayList<>();
    private final List<PreviewSession> eligible = new ArrayList<>();
    private final List<PreviewSession> visible = new ArrayList<>();
    private InstanceSnapshot snapshot = InstanceSnapshot.empty();
    private Iterator<InstanceFacts> scanning;
    private boolean dirty = true;
    private int dimension = Integer.MIN_VALUE;
    private long worldX = Long.MIN_VALUE, worldY, worldZ;
    private int maintenanceCursor, workCursor, requestCursor;
    private int allocationsRemaining;

    PreviewCoordinator(ClientRuntime runtime, PreviewBackend backend, PreviewPreparation preparation) {
        this.runtime = runtime;
        this.backend = backend;
        this.preparation = preparation;
    }

    PreviewSession instance(UUID id) {
        return instances.get(id);
    }

    List<PreviewSession> visible() {
        return visible;
    }

    void changed() {
        dirty = true;
    }

    void added(PreviewSession session) {
        session.scheduleIndex = ordered.size();
        ordered.add(session);
        if (session.instance != null) instances.put(session.instance, session);
    }

    void removed(PreviewSession session) {
        removeOrdered(session);
        removeEligible(session);
        removeVisible(session);
        if (session.instance != null) instances.remove(session.instance, session);
        changed();
    }

    void clearWorld() {
        for (PreviewSession session : new ArrayList<>(instances.values())) runtime.close(session.id);
        instances.clear();
        snapshot = InstanceSnapshot.empty();
        scanning = null;
        dimension = Integer.MIN_VALUE;
        worldX = Long.MIN_VALUE;
        changed();
    }

    void reconcile(Minecraft mc, double distance, long deadline) {
        if (runtime.session() == null || !runtime.session().ready()) return;
        if (dimension != mc.thePlayer.dimension) {
            clearWorld();
            dimension = mc.thePlayer.dimension;
        }
        InstanceSnapshot next = runtime.session().instances();
        if (snapshot != next) {
            snapshot = next;
            changed();
        }
        long x = (long) Math.floor(mc.thePlayer.posX);
        long y = (long) Math.floor(mc.thePlayer.posY);
        long z = (long) Math.floor(mc.thePlayer.posZ);
        if (x != worldX || y != worldY || z != worldZ) {
            worldX = x;
            worldY = y;
            worldZ = z;
            changed();
        }
        if (scanning == null && dirty) {
            scanning = snapshot.iterator();
            dirty = false;
        }
        // 途中收到新信号保留下一轮需求，不重置游标，避免持续移动饿死末尾实例。
        boolean first = true;
        while (scanning != null && (first || System.nanoTime() < deadline)) {
            first = false;
            if (!scanning.hasNext()) {
                scanning = null;
                break;
            }
            InstanceFacts fact = snapshot.find(scanning.next().id);
            if (fact != null) reconcile(fact, mc, distance);
        }
    }

    private boolean wanted(InstanceFacts fact, Minecraft mc, double distance) {
        InstanceView view = runtime.workspace().view(fact.id);
        return fact.dimension == dimension && fact.contentAvailable() && view != null && view.enabled
            && view.opacity > 0 && (runtime.toolController().moving(fact.id)
                || PreviewSession.distanceSquared(fact.transform, fact.sizeX, fact.sizeY, fact.sizeZ,
                    mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ) <= distance * distance);
    }

    private Path source(InstanceFacts fact) {
        if (runtime.remote() == null) {
            BlueprintIndex.Entry source = QzArchitect.proxy.localSource(runtime.session(), fact.content);
            return source == null ? runtime.session().cardFile(fact.content) : source.file;
        }
        if (!runtime.remote().available(fact.content)) return null;
        return runtime.remote().source(fact.content);
    }

    private void reconcile(InstanceFacts fact, Minecraft mc, double distance) {
        PreviewSession preview = instances.get(fact.id);
        if (!wanted(fact, mc, distance)) {
            if (preview != null) runtime.close(preview.id);
            return;
        }
        if (preview != null && !fact.content.equals(preview.expectedContent)) {
            runtime.close(preview.id);
            preview = null;
        }
        if (preview == null) {
            Path available = source(fact);
            if (available == null) return;
            preview = new PreviewSession(runtime.nextPreviewId(), fact.dimension);
            preview.source = available;
            preview.expectedContent = fact.content;
            preview.sx = fact.sizeX;
            preview.sy = fact.sizeY;
            preview.sz = fact.sizeZ;
            preview.instance = fact.id;
            runtime.registerPreview(preview);
        }
        preview.transform = runtime.toolController().moveTransform(fact.id, fact.transform);
        preview.configureView(runtime.workspace().view(fact.id));
        preview.construction = fact.construction;
        preview.facts = fact;
    }

    void advance(Minecraft mc, double distance, long deadline, Runnable receive) {
        // 即使前面的输入或回执耗尽预算，也至少核对一个租约；轮转保证失效与退出最终到达。
        int remaining = ordered.size();
        boolean first = true;
        long started = System.nanoTime();
        long maintenanceDeadline = started + Math.max(0, deadline - started) / 4;
        while (remaining-- > 0 && !ordered.isEmpty() && (first || System.nanoTime() < maintenanceDeadline)) {
            first = false;
            maintenanceCursor = Math.floorMod(maintenanceCursor, ordered.size());
            PreviewSession session = ordered.get(maintenanceCursor);
            maintain(session, mc, distance);
            if (maintenanceCursor < ordered.size() && ordered.get(maintenanceCursor) == session) maintenanceCursor++;
        }
        updateWorksets(mc, distance, deadline);
        preparation.discardObsolete();
        // 成员变化后先轮转收敛全部额度，再接纳新几何；旧网格仅被缩减，避免暂态突破共享容量。
        if (allocationsRemaining > 0) return;
        fill(deadline, true);
        preparation.advance(deadline, true, () -> {
            receive.run();
            fill(deadline, true);
        });
    }

    boolean canAdvanceFrame() {
        return allocationsRemaining == 0 && !eligible.isEmpty();
    }

    void advanceFrame(long deadline, Runnable receive) {
        if (System.nanoTime() >= deadline) return;
        preparation.advance(deadline, false, () -> {
            receive.run();
            if (System.nanoTime() >= deadline) return;
            if (preparation.hasRoom()) fill(deadline, false);
            else preparation.dispatch();
        });
    }

    /** 轮转一份可见用途后才检查截止，避免固定输入开销耗光每轮全部额度。 */
    private void updateWorksets(Minecraft mc, double distance, long deadline) {
        // tick 的实体位置可能已传送，分区播种和视锥筛选统一读取最近的世界渲染帧。
        PreviewFrustum.View camera = backend.camera();
        if (camera == null) return;
        int count = eligible.size();
        long workStarted = System.nanoTime();
        long workDeadline = workStarted + Math.max(0, deadline - workStarted) / 2;
        for (int visited = 0; visited < count; visited++) {
            if (visited > 0 && System.nanoTime() >= workDeadline) break;
            int index = Math.floorMod(workCursor++, count);
            PreviewSession session = eligible.get(index);
            session.transformChanged();
            int slots = RESIDENT_SECTIONS / count + (index < RESIDENT_SECTIONS % count ? 1 : 0);
            long previous = session.workset.revision();
            boolean wasLimited = session.workset.limited();
            // 每个用途只用当前剩余预算的一份，首项不能持续占满整个工作集阶段。
            long now = System.nanoTime();
            long share = now + Math.max(0, workDeadline - now) / (count - visited);
            session.workset.update(session, camera, Math.min(distance, mc.gameSettings.renderDistanceChunks * 16.0), slots,
                RESIDENT_FACES / Math.min(count, RESIDENT_SECTIONS), share);
            if (slots > 0) {
                if (session.visibleIndex < 0 && visible.size() < RESIDENT_SECTIONS) {
                    session.visibleIndex = visible.size();
                    visible.add(session);
                }
            } else {
                removeVisible(session);
                release(session, "预览容量已分配给其他用途");
            }
            if (previous != session.workset.revision() || wasLimited != session.workset.limited()) runtime.previewChanged();
            if (allocationsRemaining > 0) allocationsRemaining--;
        }
    }

    private void maintain(PreviewSession session, Minecraft mc, double distance) {
        InstanceFacts fact = session.instance == null ? null : snapshot.find(session.instance);
        if (session.dimension != mc.thePlayer.dimension || session.instance != null
            && fact == null) {
            runtime.close(session.id);
            return;
        }
        if (fact != null && fact != session.facts) {
            reconcile(fact, mc, distance);
            if (session.closed) return;
        }
        if (fact != null && runtime.session() != null && runtime.session().ready()) {
            // 身份不因重命名改变，已保存的投影也不必重放；只替换旧路径持有的租约。
            Path source = source(fact);
            if (source == null) {
                runtime.close(session.id);
                return;
            }
            if (!source.equals(session.source)) {
                session.source = source;
                runtime.retryPreview(fact.id);
            }
        }
        if (session.lease != null && !session.lease.valid()) {
            release(session, "蓝图文件变化，正在重新验证");
            if (session.expectedContent != null) session.failed = false;
            else runtime.previewFailed(session, "蓝图文件已变化，请在蓝图浏览器重新读取预览");
            session.active = false;
        } else {
            session.active = runtime.toolController().moving(session.instance)
                || session.distanceSquared(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ) <= distance * distance;
            if (!session.active) release(session, "展示距离外");
        }
        boolean active = session.active && !session.failed && session.transform != null;
        if (active) {
            if (session.eligibleIndex < 0) {
                session.eligibleIndex = eligible.size();
                eligible.add(session);
                allocationsRemaining = eligible.size();
            }
        } else {
            removeEligible(session);
            removeVisible(session);
        }
    }

    private void removeOrdered(PreviewSession session) {
        int index = session.scheduleIndex;
        if (index < 0) return;
        PreviewSession last = ordered.remove(ordered.size() - 1);
        if (index < ordered.size()) {
            ordered.set(index, last);
            last.scheduleIndex = index;
        }
        session.scheduleIndex = -1;
    }

    private void removeEligible(PreviewSession session) {
        int index = session.eligibleIndex;
        if (index < 0) return;
        PreviewSession last = eligible.remove(eligible.size() - 1);
        if (index < eligible.size()) {
            eligible.set(index, last);
            last.eligibleIndex = index;
        }
        session.eligibleIndex = -1;
        allocationsRemaining = eligible.size();
    }

    private void removeVisible(PreviewSession session) {
        int index = session.visibleIndex;
        if (index < 0) return;
        PreviewSession last = visible.remove(visible.size() - 1);
        if (index < visible.size()) {
            visible.set(index, last);
            last.visibleIndex = index;
        }
        session.visibleIndex = -1;
    }

    private void release(PreviewSession session, String status) {
        if (session.lease == null) return;
        session.invalidate();
        runtime.retireLease(session.lease);
        session.lease = null;
        session.status = status;
    }

    private void fill(long deadline, boolean allowAcquire) {
        if (allocationsRemaining > 0 || ordered.isEmpty()) return;
        int remaining = ordered.size();
        // 一整轮都没有新增请求就停；首次机会保留给租约获取和被拒后重投。
        do {
            PreviewSession session = ordered.get(Math.floorMod(requestCursor++, ordered.size()));
            remaining--;
            if (session.closed || !session.active || session.failed) continue;
            if (session.lease == null) {
                if (allowAcquire) acquireIfNeeded(session);
                continue;
            }
            if (!preparation.hasRoom()) break;
            if (requestPart(session)) remaining = ordered.size();
        } while (remaining > 0 && System.nanoTime() < deadline);
        preparation.dispatch();
    }

    private void acquireIfNeeded(PreviewSession session) {
        if (session.opening) return;
        boolean wanted = session.transform == null ? session.openingAnchor != null : session.workset.enabled();
        if (wanted) runtime.acquire(session);
    }

    private boolean requestPart(PreviewSession session) {
        if (!session.lease.valid()) return false;
        PreviewPart.Key key = session.nextPart();
        if (key == null) return false;
        boolean requested = preparation.request(session, key);
        session.partRequested();
        return requested;
    }
}
