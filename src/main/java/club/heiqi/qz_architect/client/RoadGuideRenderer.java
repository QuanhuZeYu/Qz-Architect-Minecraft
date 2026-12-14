package club.heiqi.qz_architect.client;

import java.util.List;

import club.heiqi.qz_architect.client.RegionOverlayRenderer.Geometry;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Style;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Vertices;

/** 已选折线按不可变快照缓存，移动准星只更新末端的待选段。 */
final class RoadGuideRenderer {

    private final Geometry confirmed = new Geometry(new Style(.25f, .9f, 1f, 0, (short) 0xFFFF));
    private final Geometry pending = new Geometry(new Style(1f, .72f, .2f, 0, (short) 0x0F0F));
    private final RegionOverlayRenderer overlay = new RegionOverlayRenderer(confirmed, pending);
    private List<long[]> points;
    private boolean aiming;
    private long aimX, aimY, aimZ;

    void clear() {
        points = null;
        aiming = false;
    }

    RegionOverlayRenderer renderer() {
        return points == null ? null : overlay;
    }

    void prepare(List<long[]> next, long[] aim) {
        boolean changed = points != next;
        if (!changed && aiming == (aim != null)
            && (!aiming || (aimX == aim[0] && aimY == aim[1] && aimZ == aim[2]))) return;

        long[] origin = next.get(0);
        if (changed) {
            overlay.origin(origin[0], origin[1], origin[2]);
            confirmed.clear(true);
            for (int i = 0; i < next.size(); i++) {
                long[] point = next.get(i);
                long x = point[0] - origin[0], y = point[1] - origin[1], z = point[2] - origin[2];
                RegionOverlayRenderer.edges(confirmed.edges, x - .004, y - .004, z - .004,
                    x + 1.004, y + 1.004, z + 1.004);
                if (i > 0) segment(confirmed.edges, origin, next.get(i - 1), point);
            }
            confirmed.finish(true);
            points = next;
        }

        pending.clear(true);
        aiming = aim != null;
        if (aiming) {
            aimX = aim[0];
            aimY = aim[1];
            aimZ = aim[2];
            segment(pending.edges, origin, next.get(next.size() - 1), aim);
        }
        pending.finish(true);
    }

    /** 连接路点所在方块的顶面中心，略抬高以免与地表重合。 */
    private static void segment(Vertices target, long[] origin, long[] a, long[] b) {
        target.put(a[0] - origin[0] + .5, a[1] - origin[1] + 1.004, a[2] - origin[2] + .5);
        target.put(b[0] - origin[0] + .5, b[1] - origin[1] + 1.004, b[2] - origin[2] + .5);
    }
}
