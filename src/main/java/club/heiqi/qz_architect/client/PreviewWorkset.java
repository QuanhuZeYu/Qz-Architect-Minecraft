package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/**
 * 相机附近的有界分区工作集。探索由近到远推进，视锥外不发起新建。
 * 不生成全图索引；需求完成后一次发布，旧工作集在探索期间继续可用。
 */
final class PreviewWorkset {

    private final LinkedHashMap<PreviewPart.Key, Double> wanted = new LinkedHashMap<>();
    private Set<PreviewPart.Key> retained = new LinkedHashSet<>();
    private final Set<PreviewPart.Key> outsideView = new HashSet<>();
    private final Set<PreviewPart.Key> skipped = new HashSet<>();
    private final Map<PreviewPart.Key, Cost> costs = new HashMap<>();
    private final Set<PreviewPart.Key> outlines = new HashSet<>();
    private final PriorityQueue<Candidate> frontier = new PriorityQueue<>(
        (a, b) -> Double.compare(a.distance, b.distance));
    private final Set<PreviewPart.Key> visited = new HashSet<>();
    private final LinkedHashMap<PreviewPart.Key, Double> preparing = new LinkedHashMap<>();
    private final List<PreviewPart.Key> requests = new ArrayList<>();
    private SpatialTransform transform;
    private long cx = Long.MIN_VALUE, cy, cz;
    private final PreviewFrustum.View camera = new PreviewFrustum.View();
    private int capacity, faceBudget, cursor, explored;
    private long accepted, reused;
    private int residentFaces, residentOutlines, limitedMeshes;
    private double range;
    private long nx, ny, nz;
    private final long[] lower = new long[3], upper = new long[3];
    private InstanceView view;
    private boolean exploring;
    private int edge = PreviewPart.EDGE;
    private long revision;

    long revision() {
        return revision;
    }

    String inspect() {
        return "候选分区=" + wanted.size() + "，跳过分区=" + skipped.size()
            + "，暂存分区=" + retained.size() + "，累计复用=" + reused + "，累计装入=" + accepted
            + "，远景分区=" + residentOutlines
            + "，分区预算=" + capacity + "，面预算=" + faceBudget
            + "，几何降级=" + (limitedMeshes > 0) + "，探索中=" + exploring;
    }

    /** 沿用相机近处优先的发布顺序，读取方不持有探索中的游标。 */
    Iterable<PreviewPart.Key> visibleParts() {
        return wanted.keySet();
    }

    int edge() {
        return edge;
    }

    private static int partitionEdge(int faces) {
        int edge = PreviewPart.EDGE;
        while (edge > 1 && minimumFaces(edge) > faces) edge /= 2;
        return edge;
    }

    private static int minimumFaces(int edge) {
        return edge * edge * edge * PreviewPart.CELL_FACES;
    }

    void update(PreviewSession session, PreviewFrustum.View frame, double distance, int limit, int faces,
        long deadline) {
        int nextEdge = partitionEdge(faces);
        // 范围检查按完整分区取近处窗口，单分区最多占半窗，避免只查到大分区的一角。
        if (session.projection != null) nextEdge = Math.min(nextEdge, SiteProjection.PART_EDGE);
        boolean budgetChanged = faceBudget != faces;
        if (edge != nextEdge) {
            // 新请求网格改变分区坐标的含义；旧 GL 网格与在途结果共同失效。
            session.invalidate();
            edge = nextEdge;
        } else if (budgetChanged) {
            // 旧额度下的在途构建失效；超新额或扩额后仍受限的旧网格按当前额度重新准备。
            session.generation++;
            requeueBudgetMeshes(session, faces);
        }
        // 只约束单份完整请求；常驻数量仍按实际面数裁决，保留地形合面后的可见范围。
        int nextCapacity = faces >= minimumFaces(edge) ? limit : 0;
        long[] local = session.transform.inverseCell(
            (long) Math.floor(frame.x), (long) Math.floor(frame.y), (long) Math.floor(frame.z));
        long px = Math.floorDiv(local[0], edge), py = Math.floorDiv(local[1], edge),
            pz = Math.floorDiv(local[2], edge);
        faceBudget = faces;
        if (camera.revision != frame.revision || view != session.view || transform != session.transform
            || px != cx
            || py != cy
            || pz != cz
            || camera.yaw != frame.yaw
            || camera.pitch != frame.pitch
            || range != distance
            || capacity != nextCapacity
            || budgetChanged) {
            camera.copyFrom(frame);
            view = session.view;
            transform = session.transform;
            cx = px;
            cy = py;
            cz = pz;
            range = distance;
            capacity = nextCapacity;
            nx = count(session.sx);
            ny = count(session.sy);
            nz = count(session.sz);
            frontier.clear();
            visited.clear();
            preparing.clear();
            explored = 0;
            outsideView.clear();
            exploring = capacity > 0 && range(session);
            if (exploring) add(
                Math.max(lower[0], Math.min(upper[0], px)),
                Math.max(lower[1], Math.min(upper[1], py)),
                Math.max(lower[2], Math.min(upper[2], pz)));
            else publish(session);
        }
        // 每次探索有时间与数量双边界，转身或跨区时复用旧几何直到新需求发布。
        int maximum = Math.max(32, capacity * 16);
        // 多用途分片可能小于入口开销；至少处理一个候选，避免小额用途始终没有进展。
        boolean first = true;
        while (exploring && (first || System.nanoTime() < deadline)) {
            first = false;
            Candidate next = frontier.poll();
            if (next == null || next.distance > range * range
                || explored++ >= maximum
                || preparing.size() >= capacity) {
                publish(session);
                break;
            }
            PreviewPart.Key key = next.key;
            if (camera.partVisible(transform, key, edge, session.sx, session.sy, session.sz)) {
                preparing.put(key, next.distance);
            } else if (session.meshes.containsKey(key) || outsideView.size() < capacity && costs.containsKey(key)) {
                // 近处装不下的分区也保留实测费用，折返时直接判定额度，避免反复解码后丢弃。
                outsideView.add(key);
            }
            if (key.x > 0) add(key.x - 1, key.y, key.z);
            if (key.x + 1 < nx) add(key.x + 1, key.y, key.z);
            if (key.y > 0) add(key.x, key.y - 1, key.z);
            if (key.y + 1 < ny) add(key.x, key.y + 1, key.z);
            if (key.z > 0) add(key.x, key.y, key.z - 1);
            if (key.z + 1 < nz) add(key.x, key.y, key.z + 1);
        }
        if (budgetChanged && exploring) assignDetail(session);
    }

    private void requeueBudgetMeshes(PreviewSession session, int faces) {
        revision++;
        boolean expanded = faces > faceBudget;
        Iterator<Map.Entry<PreviewPart.Key, PreviewBackend.Mesh>> iterator = session.meshes.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<PreviewPart.Key, PreviewBackend.Mesh> entry = iterator.next();
            PreviewBackend.Mesh mesh = entry.getValue();
            if (mesh.faces.size() > faces || expanded && mesh.limited) {
                costs.remove(entry.getKey());
                mesh.close();
                iterator.remove();
            }
        }
        // 旧预算下跳过或仅完成报价的分区尚无常驻结果，须按新额度重测。
        costs.keySet().retainAll(session.meshes.keySet());
    }

    private long count(long size) {
        return (size - 1) / edge + 1;
    }

    /** 世界 Y 是带符号轴置换中的单一来源轴，直接从可见层播种，避免扫描隐藏层。 */
    private boolean range(PreviewSession session) {
        java.util.Arrays.fill(lower, 0);
        upper[0] = nx - 1;
        upper[1] = ny - 1;
        upper[2] = nz - 1;
        if (view == null || !view.layered) return true;
        long[] first = transform.cell(0, 0, 0);
        long[] last = transform.cell(session.sx - 1, session.sy - 1, session.sz - 1);
        int basis = transform.basis()[1], axis = Math.abs(basis) - 1;
        // 负轴上的整数实体锚点可落在其来源格上界，连同邻分区和结构顶端一起保留。
        long worldMaximum = Math.max(first[1], last[1]);
        if (basis < 0) worldMaximum = Math.addExact(worldMaximum, 1);
        long min = Math.max(view.minY, Math.min(first[1], last[1]));
        long max = Math.min(view.maxY, worldMaximum);
        if (min > max) return false;
        long a = transform.inverseCell(first[0], min, first[2])[axis];
        long b = transform.inverseCell(first[0], max, first[2])[axis];
        long[] sizes = { session.sx, session.sy, session.sz };
        long sourceMinimum = Math.max(0, Math.min(a, b));
        long sourceMaximum = Math.min(sizes[axis] - 1, Math.addExact(Math.max(a, b), basis < 0 ? 1 : 0));
        if (sourceMinimum > sourceMaximum) return false;
        lower[axis] = Math.floorDiv(sourceMinimum, edge);
        upper[axis] = Math.floorDiv(sourceMaximum, edge);
        return true;
    }

    private void add(long x, long y, long z) {
        if (x < lower[0] || x > upper[0] || y < lower[1] || y > upper[1] || z < lower[2] || z > upper[2]) return;
        PreviewPart.Key key = new PreviewPart.Key(x, y, z);
        if (!visited.add(key)) return;
        double[] a = transform.point(x * edge, y * edge, z * edge);
        double[] b = transform
            .point((x + 1) * edge, (y + 1) * edge, (z + 1) * edge);
        double dx = outside(camera.x, a[0], b[0]), dy = outside(camera.y, a[1], b[1]),
            dz = outside(camera.z, a[2], b[2]);
        frontier.add(new Candidate(key, dx * dx + dy * dy + dz * dz));
    }

    private static double outside(double value, double a, double b) {
        return Math.max(0, Math.max(Math.min(a, b) - value, value - Math.max(a, b)));
    }

    private void publish(PreviewSession session) {
        exploring = false;
        if (!sameNeighborhood()) {
            revision++;
            // 刚离开视野的近处分区优先于更早的缓存。只留成品，不为视锥外发起构建。
            Set<PreviewPart.Key> recent = new LinkedHashSet<>();
            for (PreviewPart.Key key : requests) {
                if (outsideView.contains(key) && session.meshes.containsKey(key)) recent.add(key);
            }
            for (PreviewPart.Key key : retained) {
                if (outsideView.contains(key)) recent.add(key);
                else if (preparing.containsKey(key) && session.meshes.containsKey(key)) reused++;
            }
            retained = recent;
            wanted.clear();
            wanted.putAll(preparing);
            requests.clear();
            requests.addAll(wanted.keySet());
        } else retained.retainAll(outsideView);
        costs.keySet().removeIf(key -> !wanted.containsKey(key) && !outsideView.contains(key));
        outsideView.clear();
        preparing.clear();
        frontier.clear();
        visited.clear();
        assignDetail(session);
    }

    private boolean sameNeighborhood() {
        if (wanted.size() != preparing.size()) return false;
        // 与上一次真实分配的距离比较，反复小幅跨界不换精度，持续位移仍会更新。
        for (Map.Entry<PreviewPart.Key, Double> entry : preparing.entrySet()) {
            Double previous = wanted.get(entry.getKey());
            if (previous == null || Math.abs(Math.sqrt(previous) - Math.sqrt(entry.getValue())) >= edge * .25)
                return false;
        }
        return true;
    }

    boolean outline(PreviewPart.Key key) {
        return outlines.contains(key);
    }

    boolean hasOutlines() {
        return residentOutlines > 0;
    }

    /** 先保证近身细节和可见范围，再保留已有精度和刚离开视野的成品，最后升级远景。 */
    private void assignDetail(PreviewSession session) {
        int remaining = faceBudget, sections = capacity;
        skipped.clear();
        outlines.clear();
        cursor = 0;
        for (PreviewPart.Key key : requests) {
            Cost cost = costs.get(key);
            if (sections-- <= 0) {
                skipped.add(key);
            } else if (cost != null) {
                if (wanted.get(key) <= edge * edge && cost.detail <= remaining) {
                    remaining -= cost.detail;
                } else if (cost.base <= remaining) {
                    remaining -= cost.base;
                    if (cost.base < cost.detail) outlines.add(key);
                } else skipped.add(key);
            }
        }
        remaining = allocateDetail(session, remaining, true);
        // 目标费用只决定接下来建什么。降级网格尚未交接时，不能把预计省下的面借给升级。
        residentFaces = residentOutlines = limitedMeshes = 0;
        Iterator<Map.Entry<PreviewPart.Key, PreviewBackend.Mesh>> iterator = session.meshes.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<PreviewPart.Key, PreviewBackend.Mesh> entry = iterator.next();
            PreviewPart.Key key = entry.getKey();
            PreviewBackend.Mesh mesh = entry.getValue();
            if (retained.contains(key)) continue;
            if (!wants(key) || !costs.containsKey(key)) {
                mesh.close();
                iterator.remove();
                revision++;
            } else account(mesh, 1);
        }
        // 转头腾出的额度若立刻拿去升级远景，折返时会同时触发重读和降级。
        int cachedFaces = retainMeshes(session, sections, Math.min(remaining, faceBudget - residentFaces));
        residentFaces += cachedFaces;
        allocateDetail(session, remaining - cachedFaces, false);
        // 新实例分走硬额度时必须立即收缩；只变更精度时常驻总量始终在原额度内。
        for (int i = requests.size() - 1; residentFaces > faceBudget && i >= 0; i--) {
            PreviewBackend.Mesh removed = session.meshes.remove(requests.get(i));
            if (removed == null) continue;
            account(removed, -1);
            removed.close();
            revision++;
        }
    }

    private int allocateDetail(PreviewSession session, int remaining, boolean existingOnly) {
        if (outlines.isEmpty() || remaining == 0) return remaining;
        for (PreviewPart.Key key : requests) {
            if (!outlines.contains(key)) continue;
            if (existingOnly) {
                PreviewBackend.Mesh mesh = session.meshes.get(key);
                if (mesh == null || mesh.outline) continue;
            }
            Cost cost = costs.get(key);
            int extra = cost.detail - cost.base;
            if (extra <= remaining) {
                outlines.remove(key);
                remaining -= extra;
            }
        }
        return remaining;
    }

    private int retainMeshes(PreviewSession session, int sections, int spareFaces) {
        int used = 0;
        Iterator<PreviewPart.Key> cached = retained.iterator();
        while (cached.hasNext()) {
            PreviewPart.Key key = cached.next();
            PreviewBackend.Mesh mesh = session.meshes.get(key);
            if (mesh != null && sections > 0 && mesh.faces.size() <= spareFaces - used) {
                sections--;
                used += mesh.faces.size();
                continue;
            }
            cached.remove();
            if (mesh != null) {
                session.meshes.remove(key);
                mesh.close();
                revision++;
            }
        }
        return used;
    }

    private void account(PreviewBackend.Mesh mesh, int delta) {
        residentFaces += delta * mesh.faces.size();
        if (mesh.outline) residentOutlines += delta;
        if (mesh.limited) limitedMeshes += delta;
    }

    /** 候选与附近已测过的分区沿用实测费用，精细与远景切换时避免按估算值来回重建。 */
    private static final class Cost {

        int detail, base;
        boolean measured;
    }

    void measure(PreviewSession session, PreviewPart.Key key, boolean outline, int faces, int estimate) {
        Cost cost = costs.computeIfAbsent(key, ignored -> new Cost());
        if (outline) {
            cost.base = Math.min(cost.detail, faces);
            cost.measured = true;
        } else {
            cost.detail = faces;
            cost.base = cost.measured ? Math.min(cost.base, faces) : estimate;
        }
        assignDetail(session);
    }

    boolean needs(PreviewSession session, PreviewPart.Key key) {
        if (!wants(key)) return false;
        PreviewBackend.Mesh old = session.meshes.get(key);
        boolean simplified = outline(key);
        if (old != null && old.outline == simplified) return false;
        Cost cost = costs.get(key);
        if (cost == null) return true;
        int available = faceBudget - residentFaces + (old == null ? 0 : old.faces.size());
        return (simplified ? cost.base : cost.detail) <= available;
    }

    PreviewPart.Key next(PreviewSession session) {
        while (cursor < requests.size()) {
            PreviewPart.Key key = requests.get(cursor);
            if (needs(session, key)) return key;
            cursor++;
        }
        return null;
    }

    void requested() {
        cursor++;
    }

    int faceBudget() {
        return faceBudget;
    }

    boolean enabled() {
        return capacity > 0;
    }

    boolean limited() {
        return capacity == 0 && transform != null || !skipped.isEmpty() || limitedMeshes > 0;
    }

    private boolean wants(PreviewPart.Key key) {
        return wanted.containsKey(key) && !skipped.contains(key);
    }

    boolean missing(int resident) {
        return resident - retained.size() < wanted.size() - skipped.size();
    }

    boolean accept(PreviewSession session, PreviewPart.Key key, PreviewBackend.Mesh mesh) {
        // 从报价到交接可能跨帧，按当前需求和常驻余量再核一次。
        if (!costs.containsKey(key) || !needs(session, key) || mesh.outline != outline(key)) {
            mesh.close();
            return false;
        }
        PreviewBackend.Mesh old = session.meshes.get(key);
        if (session.mode == PreviewSession.Mode.TERRAIN && !mesh.faces.isEmpty())
            mesh.section.takeOver(old == null ? null : old.section);
        if (old != null) {
            account(old, -1);
            old.close();
        }
        session.meshes.put(key, mesh);
        accepted++;
        account(mesh, 1);
        // 降级交接后才有实际余量，重新考虑之前因余额不足而暂缓的候选。
        cursor = 0;
        revision++;
        return true;
    }

    void clear() {
        revision++;
        transform = null;
        wanted.clear();
        retained.clear();
        outsideView.clear();
        requests.clear();
        skipped.clear();
        outlines.clear();
        costs.clear();
        preparing.clear();
        frontier.clear();
        visited.clear();
        cursor = 0;
        exploring = false;
        residentFaces = residentOutlines = limitedMeshes = 0;
    }

    private static final class Candidate {

        final PreviewPart.Key key;
        final double distance;

        Candidate(PreviewPart.Key key, double distance) {
            this.key = key;
            this.distance = distance;
        }
    }
}
