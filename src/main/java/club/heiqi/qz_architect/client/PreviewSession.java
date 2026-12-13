package club.heiqi.qz_architect.client;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 每个用途持有独立展示条件，完成过滤由 completed 接口显式输入。 */
public final class PreviewSession {

    public enum Mode {
        TERRAIN,
        BLOCKS
    }

    public final int id, dimension;
    public long sx, sy, sz;
    public SpatialTransform transform;
    public Mode mode = Mode.TERRAIN;
    public float opacity = .5f;
    InstanceView view;
    SiteProjection projection;

    void configureView(InstanceView next) {
        if (!next.sameGeometry(view, transform, transform)) invalidate();
        view = next;
        opacity = next.opacity;
        mode = displayMode();
    }

    private Mode displayMode() {
        if (projection != null) return Mode.BLOCKS;
        return view.display == club.heiqi.qz_architect.core.instance.InstanceFacts.Display.TERRAIN ? Mode.TERRAIN : Mode.BLOCKS;
    }

    /** 现场筛选需要逐格洞壁，临时使用方块网格；不覆写用户的显示或施工完成集合。 */
    void projection(SiteProjection next) {
        if (projection == next) return;
        projection = next;
        Mode desired = displayMode();
        if (mode != desired) invalidate();
        mode = desired;
        maskEpoch++;
        completionRevision++;
    }

    boolean hidden(PreviewPart.Key key) {
        if (projection != null) return !projection.models().contains(key);
        return mode == Mode.BLOCKS && completed.contains(key);
    }

    /** 单点检查可以命中描边或已完成格，但不能穿过筛选选中不可见的前排投影。 */
    boolean inspectable(PreviewPart.Key key) {
        return projection == null || projection.marked(key);
    }

    /** 遮挡关系只跨相邻面。单格变化仅更新本分区和共面邻区，避免连续施工打断远处分区。 */
    void maskChanged(PreviewPart.Key key, boolean removed) {
        int edge = workset.edge();
        long x = key.x / edge, y = key.y / edge, z = key.z / edge;
        invalidateSection(x, y, z, removed);
        if (key.x % edge == 0) invalidateSection(x - 1, y, z, removed);
        if (key.y % edge == 0) invalidateSection(x, y - 1, z, removed);
        if (key.z % edge == 0) invalidateSection(x, y, z - 1, removed);
        if (key.x % edge == edge - 1) invalidateSection(x + 1, y, z, removed);
        if (key.y % edge == edge - 1) invalidateSection(x, y + 1, z, removed);
        if (key.z % edge == edge - 1) invalidateSection(x, y, z + 1, removed);
    }

    private void invalidateSection(long x, long y, long z, boolean removed) {
        PreviewBackend.Mesh mesh = meshes.get(new PreviewPart.Key(x, y, z));
        if (mesh != null) mesh.section.maskChanged(removed);
    }

    boolean visibleCell(long x, long y, long z) {
        return view == null || view.contains(transform, x, y, z);
    }

    boolean visibleEntity(double x, double y, double z) {
        if (view == null || !view.layered) return true;
        // 实体连续锚点沿共同 point 变换；负轴整数平面与方块 cell 的 -1 规则不同。
        double layer = Math.floor(transform.point(x, y, z)[1]);
        return layer >= view.minY && layer <= view.maxY;
    }
    club.heiqi.qz_architect.core.construction.ConstructionConfig construction = club.heiqi.qz_architect.core.construction.ConstructionConfig
        .defaults();
    double scanPosition;
    public String status = "准备文件中";
    SharedContentAccess.Lease lease;
    java.nio.file.Path source;
    club.heiqi.qz_architect.core.library.BlueprintIdentity expectedContent;
    boolean opening;
    long[] openingAnchor;
    final Map<PreviewPart.Key, PreviewBackend.Mesh> meshes = new LinkedHashMap<>();
    final Set<PreviewPart.Key> completed = new HashSet<>();
    final Set<String> reportedReasons = new java.util.LinkedHashSet<>();
    final Set<Long> completedEntities = new HashSet<>();
    java.util.UUID instance;
    club.heiqi.qz_architect.core.instance.InstanceFacts facts;
    // 下标仅由 PreviewCoordinator 维护，移除时交换尾项，避免多实例逐项线性查找。
    int scheduleIndex = -1;
    int eligibleIndex = -1;
    int visibleIndex = -1;
    final PreviewWorkset workset = new PreviewWorkset();

    PreviewPart.Key nextPart() {
        syncOrientation();
        return workset.next(this);
    }

    void partRequested() {
        workset.requested();
    }

    long completionRevision;
    long maskEpoch;
    long generation;
    boolean closed, active, failed;
    long transformRevision;
    private int[] modelBasis;
    private SpatialTransform observedTransform;

    /** 可视成员不变时平移复用模型；跨世界分层或姿态改变使模型及在途构建失效。 */
    void syncOrientation() {
        if (transform == null || observedTransform == transform) return;
        SpatialTransform previous = observedTransform;
        observedTransform = transform;
        int[] next = transform.basis();
        if (java.util.Arrays.equals(modelBasis, next)) {
            if (view != null && view.layered && previous != null
                && previous.cell(0, 0, 0)[1] != transform.cell(0, 0, 0)[1]) invalidate();
            return;
        }
        boolean prepared = modelBasis != null;
        modelBasis = next;
        transformRevision++;
        if (prepared) invalidate();
    }

    void transformChanged() {
        syncOrientation();
    }

    PreviewSession(int id, int dimension) {
        this.id = id;
        this.dimension = dimension;
    }

    void opened(SharedContentAccess.Lease lease, long[] size, long x, long y, long z) {
        this.lease = lease;
        sx = size[0];
        sy = size[1];
        sz = size[2];
        transform = SpatialTransform.identity(sx, sy, sz)
            .move(x, y, z);
        openingAnchor = null;
        status = "局部准备中";
    }

    boolean reportReason(String key) {
        if (reportedReasons.contains(key)) return false;
        if (reportedReasons.size() >= 128) reportedReasons.remove(
            reportedReasons.iterator()
                .next());
        reportedReasons.add(key);
        return true;
    }

    public void completed(long x, long y, long z, boolean value) {
        PreviewPart.Key key = new PreviewPart.Key(x, y, z);
        if (value ? completed.add(key) : completed.remove(key)) completionRevision++;
    }

    void invalidate() {
        generation++;
        for (PreviewBackend.Mesh mesh : meshes.values()) mesh.close();
        meshes.clear();
        workset.clear();
        reportedReasons.clear();
    }

    /** 仅既有debug inspect按需读取；不以共享流水计数冒充本会话的网格创建或关闭次数。 */
    String inspectResources() {
        long faces = 0;
        for (PreviewBackend.Mesh mesh : meshes.values()) faces += mesh.faces.size();
        return "generation=" + generation + " liveMeshes=" + meshes.size() + "，常驻面=" + faces + "，" + workset.inspect();
    }

    final PreviewBounds bounds = new PreviewBounds();

    public double distanceSquared(double x, double y, double z) {
        if (transform == null) return 0;
        bounds.update(transform, sx, sy, sz);
        return bounds.distanceSquared(x, y, z);
    }

    static double distanceSquared(SpatialTransform transform, long sx, long sy, long sz, double x, double y, double z) {
        if (transform == null) return 0;
        double[] min = { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY };
        double[] max = { Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
        for (int i = 0; i < 8; i++) {
            double[] p = transform.point((i & 1) == 0 ? 0 : sx, (i & 2) == 0 ? 0 : sy, (i & 4) == 0 ? 0 : sz);
            for (int a = 0; a < 3; a++) {
                min[a] = Math.min(min[a], p[a]);
                max[a] = Math.max(max[a], p[a]);
            }
        }
        double[] point = { x, y, z };
        double sum = 0;
        for (int a = 0; a < 3; a++) {
            double d = Math.max(0, Math.max(min[a] - point[a], point[a] - max[a]));
            sum += d * d;
        }
        return sum;
    }
}
