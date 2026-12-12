package club.heiqi.qz_architect.client;

import java.util.BitSet;
import java.util.List;

/** 合并范围限于外观解释确认的占位格；内容支持情况由外观提供者判定。 */
final class PreviewPlaceholderMesh {

    private final int edge, plane;
    private final long ox, oy, oz;
    private final int[][] corners;
    private final BitSet occupied;
    // 每个方向按法向切片，再按 v/u 排列。只遍历有占位的格和未合并的面。
    private final BitSet[] masks = new BitSet[PreviewPart.CELL_FACES];
    private int maskCursor, side, cursor;

    PreviewPlaceholderMesh(PreviewPart.Key part, int edge, int[][] corners) {
        this.edge = edge;
        plane = edge * edge;
        occupied = new BitSet(plane * edge);
        for (int i = 0; i < masks.length; i++) masks[i] = new BitSet(plane * edge);
        ox = part.x * edge;
        oy = part.y * edge;
        oz = part.z * edge;
        this.corners = corners;
    }

    void add(PreviewPart.Key cell) {
        int x = (int) (cell.x - ox), y = (int) (cell.y - oy), z = (int) (cell.z - oz);
        if (x < 0 || x >= edge || y < 0 || y >= edge || z < 0 || z >= edge)
            throw new IllegalArgumentException("占位格超出当前局部：" + cell);
        occupied.set(index(x, y, z));
    }

    /** 空位不消耗步数；每步只处理一格的六邻面或一个至多 16×16 的矩形。 */
    boolean advance(List<PreviewBackend.Face> faces, PreviewFaceOcclusion occlusion, PreviewBackend.TimeSlice time) {
        for (int at = occupied.nextSetBit(maskCursor); at >= 0; at = occupied.nextSetBit(maskCursor)) {
            if (!time.take()) return false;
            expose(at, occlusion);
            maskCursor = at + 1;
        }
        while (side < masks.length) {
            BitSet mask = masks[side];
            int at = mask.nextSetBit(cursor);
            if (at < 0) {
                side++;
                cursor = 0;
                continue;
            }
            if (!time.take()) return false;
            faces.add(merge(mask, at));
            cursor = at + 1;
        }
        return true;
    }

    private void expose(int at, PreviewFaceOcclusion occlusion) {
        int x = at % edge, z = at / edge % edge, y = at / plane;
        if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y - 1, oz + z)))
            masks[0].set(y * plane + z * edge + x);
        if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y + 1, oz + z)))
            masks[1].set(y * plane + z * edge + x);
        if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y, oz + z - 1)))
            masks[2].set(z * plane + y * edge + x);
        if (!occlusion.opaque(new PreviewPart.Key(ox + x, oy + y, oz + z + 1)))
            masks[3].set(z * plane + y * edge + x);
        if (!occlusion.opaque(new PreviewPart.Key(ox + x - 1, oy + y, oz + z)))
            masks[4].set(x * plane + y * edge + z);
        if (!occlusion.opaque(new PreviewPart.Key(ox + x + 1, oy + y, oz + z)))
            masks[5].set(x * plane + y * edge + z);
    }

    private PreviewBackend.Face merge(BitSet mask, int at) {
        int u = at % edge, v = at / edge % edge, slice = at / plane;
        int width = Math.min(edge - u, mask.nextClearBit(at) - at);
        int height = 1;
        while (v + height < edge) {
            int start = at + height * edge;
            if (mask.nextClearBit(start) < start + width) break;
            height++;
        }
        for (int row = 0; row < height; row++) {
            int start = at + row * edge;
            mask.clear(start, start + width);
        }
        return face(side, slice, u, v, width, height);
    }

    private PreviewBackend.Face face(int direction, int slice, int u, int v, int width, int height) {
        long x, y, z;
        int sx, sy, sz;
        if (direction < 2) {
            x = ox + u;
            y = oy + slice;
            z = oz + v;
            sx = width;
            sy = 1;
            sz = height;
        } else if (direction < 4) {
            x = ox + u;
            y = oy + v;
            z = oz + slice;
            sx = width;
            sy = height;
            sz = 1;
        } else {
            x = ox + slice;
            y = oy + v;
            z = oz + u;
            sx = 1;
            sy = height;
            sz = width;
        }
        double[] vertices = new double[12];
        for (int i = 0; i < 4; i++) {
            vertices[i * 3] = x + corners[direction][i * 3] * sx;
            vertices[i * 3 + 1] = y + corners[direction][i * 3 + 1] * sy;
            vertices[i * 3 + 2] = z + corners[direction][i * 3 + 2] * sz;
        }
        // 代表格只为面保留定位；Mesh.cells 由 Builder 保存所有实际占位格。
        return new PreviewBackend.Face(vertices, null, true, new PreviewPart.Key(x, y, z), null);
    }

    private int index(int x, int y, int z) {
        return y * plane + z * edge + x;
    }
}
