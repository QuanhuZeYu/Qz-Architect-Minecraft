package club.heiqi.qz_architect.client;

import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.client.RegionOverlayRenderer.Geometry;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Style;
import club.heiqi.qz_architect.client.RegionOverlayRenderer.Vertices;
import club.heiqi.qz_architect.core.construction.SiteInspection;

/** 仅在可见差异批次变化时替换描边，相机移动复用局部顶点。 */
final class SiteOverlay {

    static final int MAX_CELLS = 1024;

    private final Geometry occupied = outline(1f, .55f, .08f);
    private final Geometry different = outline(.8f, .38f, 1f);
    private final Geometry unknown = outline(.7f, .7f, .7f);
    private final Geometry[] parts = { occupied, different, unknown };
    private final RegionOverlayRenderer renderer = new RegionOverlayRenderer(parts);
    private boolean prepared;

    private static Geometry outline(float red, float green, float blue) {
        return new Geometry(new Style(red, green, blue, 0, (short) 0xFFFF));
    }

    void replace(Iterable<SiteInspection.Result> results) {
        prepared = false;
        for (Geometry part : parts) part.clear(true);
        SiteInspection.Cell origin = null;
        int count = 0;
        for (SiteInspection.Result result : results) {
            Geometry part;
            switch (result.status) {
                case OCCUPIED:
                    part = occupied;
                    break;
                case DIFFERENT:
                    part = different;
                    break;
                case UNCHECKED:
                case UNSUPPORTED:
                    part = unknown;
                    break;
                default:
                    continue;
            }
            SiteInspection.Cell cell = result.cell;
            if (origin == null) {
                origin = cell;
                renderer.origin(origin.x, origin.y, origin.z);
            }
            double x = cell.x - origin.x;
            double y = cell.y - origin.y;
            double z = cell.z - origin.z;
            RegionOverlayRenderer.edges(part.edges, x - .002, y - .002, z - .002, x + 1.002, y + 1.002, z + 1.002);
            if (part == different) {
                facing(part.edges, result.target.fields.get("facing"), x + .5, y + .5, z + .5);
            }
            count++;
            if (count == MAX_CELLS) break;
        }
        for (Geometry part : parts) part.finish(true);
        prepared = count > 0;
    }

    /** 目标已是世界朝向；短线从格心伸出目标面，实心方块内的部分沿用遮挡虚线。 */
    private static void facing(Vertices edges, String facing, double x, double y, double z) {
        if (facing == null) return;
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            if (!side.name().equalsIgnoreCase(facing)) continue;
            edges.put(x, y, z);
            edges.put(x + .75 * side.offsetX, y + .75 * side.offsetY, z + .75 * side.offsetZ);
            return;
        }
    }

    RegionOverlayRenderer renderer() {
        return prepared ? renderer : null;
    }
}
