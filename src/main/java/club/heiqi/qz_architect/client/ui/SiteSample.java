package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.model.ModelCompiler.Evaluation;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelSite;
import club.heiqi.qz_architect.core.model.ModelSurface;

/** 一次不可变的现场输入。组合节点共用起点、末点与选点序列；地表只在客户端线程读取。 */
final class SiteSample {
    final ModelGraph graph;
    final List<long[]> points;
    final long[] origin;
    final int dx, dz;
    final ModelSurface surface;

    SiteSample(ModelGraph graph, List<long[]> points, long[] firstOffset) {
        this.graph = graph;
        this.points = points;
        origin = points.get(0).clone();
        for (int i = 0; i < 3; i++) origin[i] = Math.subtractExact(origin[i], firstOffset[i]);
        long[] end = end();
        dx = Math.toIntExact(end[0] - origin[0]);
        dz = Math.toIntExact(end[2] - origin[2]);
        surface = graph.site().surface ? SurfaceSample.read(origin, dx, dz) : null;
    }

    String elevation() {
        long lowest = Long.MAX_VALUE;
        long highest = Long.MIN_VALUE;
        for (long[] point : points) {
            lowest = Math.min(lowest, point[1]);
            highest = Math.max(highest, point[1]);
        }
        return highest > lowest ? ToolText.text("site_elevation", highest - lowest) : "";
    }

    long[] end() {
        return points.get(points.size() - 1);
    }

    List<long[]> guide(ModelSite site, Evaluation result) {
        if (result.path != null) {
            List<long[]> world = result.path.grid();
            for (long[] point : world) {
                for (int axis = 0; axis < 3; axis++) point[axis] += origin[axis];
            }
            return world;
        }
        if (site.axis || site.radius) return Arrays.asList(origin, end());
        if (site.corner && !site.surface) {
            long[] across = { end()[0], origin[1], origin[2] };
            long[] along = { origin[0], origin[1], end()[2] };
            return Arrays.asList(origin, across, end(), along, origin);
        }
        // 独立点位和地表不是折线，不能用直线把它们相连。
        return Collections.emptyList();
    }

    static String measure(ModelSite site, int dx, int dz) {
        if (site.radius) return ToolText.text("site_r", ModelSite.length(dx, dz));
        if (site.axis) return ToolText.text("site_l", ModelSite.length(dx, dz), dx, dz);
        return ToolText.text("site_extent", Math.abs((long) dx) + 1, Math.abs((long) dz) + 1);
    }

    static String gesture(ModelSite site) {
        if (site.path) return "path";
        if (site.points) return "points";
        if (site.surface) return "terrain";
        if (site.radius) return "radius";
        if (site.axis) return "axis";
        return "area";
    }
}
