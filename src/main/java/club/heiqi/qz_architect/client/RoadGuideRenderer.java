package club.heiqi.qz_architect.client;

import java.util.List;

import club.heiqi.qz_architect.client.RegionOverlayRenderer.Geometry;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Style;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Vertices;

/** 沿曲线显示实际走向，圆点与准星标出已落笔和待选位置。 */
final class RoadGuideRenderer {

    private final Geometry confirmed = new Geometry(new Style(.25f, .9f, 1f, 0, (short) 0xFFFF));
    private final Geometry pending = new Geometry(new Style(1f, .72f, .2f, 0, (short) 0x0F0F));
    private final RegionOverlayRenderer overlay = new RegionOverlayRenderer(confirmed, pending);
    private List<long[]> points;
    private List<long[]> route;
    private boolean aiming;
    private long aimX, aimY, aimZ;

    void clear() {
        points = null;
        route = null;
        aiming = false;
    }

    RegionOverlayRenderer renderer() {
        return points == null ? null : overlay;
    }

    void prepare(List<long[]> next, List<long[]> line, long[] aim) {
        boolean changed = points != next || line != route;
        if (!changed && aiming == (aim != null)
            && (!aiming || (aimX == aim[0] && aimY == aim[1] && aimZ == aim[2]))) return;

        long[] origin = next.get(0);
        if (changed) {
            overlay.origin(origin[0], origin[1], origin[2]);
            confirmed.clear(true);
            for (long[] point : next) {
                if (point != aim) marker(confirmed.edges, origin, point, false);
            }
            for (int i = 1; i < line.size(); i++) {
                segment(confirmed.edges, origin, line.get(i - 1), line.get(i));
            }
            confirmed.finish(true);
            points = next;
            route = line;
        }

        pending.clear(true);
        aiming = aim != null;
        if (aiming) {
            aimX = aim[0];
            aimY = aim[1];
            aimZ = aim[2];
            long[] last = next.get(next.size() - 1);
            marker(pending.edges, origin, aim, true);
            // 动态输入的引导线已包含候选曲线，只有普通续画才补末段。
            if (last != aim) segment(pending.edges, origin, last, aim);
        }
        pending.finish(true);
    }

    /** 落在路线上的扁平圆点。外圈标示待选位置，已确认点以十字标出中心。 */
    private static void marker(Vertices edges, long[] origin, long[] point, boolean pending) {
        double x = point[0] - origin[0] + .5;
        double y = point[1] - origin[1] + 1.015;
        double z = point[2] - origin[2] + .5;
        double radius = pending ? .42 : .32;
        double previousX = x + radius;
        double previousZ = z;
        for (int i = 1; i <= 16; i++) {
            double angle = i * Math.PI / 8;
            edges.put(previousX, y, previousZ);
            previousX = x + radius * Math.cos(angle);
            previousZ = z + radius * Math.sin(angle);
            edges.put(previousX, y, previousZ);
        }
        if (pending) return;
        edges.put(x - .14, y, z);
        edges.put(x + .14, y, z);
        edges.put(x, y, z - .14);
        edges.put(x, y, z + .14);
    }

    /** 连接路点所在方块的顶面中心，略抬高以免与地表重合。 */
    private static void segment(Vertices target, long[] origin, long[] a, long[] b) {
        target.put(a[0] - origin[0] + .5, a[1] - origin[1] + 1.004, a[2] - origin[2] + .5);
        target.put(b[0] - origin[0] + .5, b[1] - origin[1] + 1.004, b[2] - origin[2] + .5);
    }
}
