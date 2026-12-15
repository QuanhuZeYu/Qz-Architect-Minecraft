package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.model.Bounds;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.core.model.Voxel;

/** 后台保留局部格位和去重后的正式外观，模型连接关系由投影的邻域访问器解释。 */
public final class RoutePreviewMesh {

    static final int CELLS = 16384;
    static final int MATERIALS = 512;
    private static final int STATE_BYTES = 8192;
    // 稀疏道路穿过的空气不应占用网格额度；限制总探查量和实际驻留格数。
    private static final int PROBES = CELLS * 8;

    public final boolean clipped;
    public final int blocks;
    final long x, y, z;
    final List<PreviewPart.Cell> cells;
    final Map<PreviewPart.Key, ContentRecord> neighbors;

    private RoutePreviewMesh(long[] origin, Bounds window, boolean clipped, List<PreviewPart.Cell> cells,
        Map<PreviewPart.Key, ContentRecord> neighbors) {
        x = origin[0] + window.minX;
        y = origin[1] + window.minY;
        z = origin[2] + window.minZ;
        this.clipped = clipped;
        this.blocks = cells.size();
        this.cells = cells;
        this.neighbors = neighbors;
    }

    /** origin 和 focus 均为世界格；大结构只平移裁窗，不缩放、跳格或压平高度。 */
    public static RoutePreviewMesh build(Geometry geometry, ModelSources sources, long[] origin, long[] focus,
        BooleanSupplier active) throws IOException {
        Bounds bounds = geometry.bounds;
        if (bounds.volume() > CELLS && bounds.volume() <= PROBES) {
            RoutePreviewMesh whole = collect(geometry, sources, origin, bounds, active);
            if (whole != null || !active.getAsBoolean() || Thread.currentThread().isInterrupted()) return whole;
        }
        return collect(geometry, sources, origin, window(bounds, origin, focus), active);
    }

    private static RoutePreviewMesh collect(Geometry geometry, ModelSources sources, long[] origin, Bounds window,
        BooleanSupplier active) throws IOException {
        List<PreviewPart.Cell> cells = new ArrayList<>();
        Map<PreviewPart.Key, ContentRecord> neighbors = new HashMap<>();
        Map<Object, ContentRecord> palette = new HashMap<>();
        int width = window.sizeX();
        int plane = width * window.sizeZ();
        for (int i = 0; i < window.volume(); i++) {
            if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) return null;
            int x = i % width;
            int y = i / plane;
            int z = i % plane / width;
            Voxel voxel = geometry.at(window.minX + x, window.minY + y, window.minZ + z, sources);
            if (voxel == null) continue;
            if (cells.size() == CELLS) return null;
            ModelSources.Appearance value = sources.appearance(voxel);
            // 超额状态只保留身份，避免大字段参与哈希和长期驻留。
            boolean precise = value.state != null && value.state.memoryBytes() <= STATE_BYTES;
            Object key = precise ? value : value.identity;
            ContentRecord record = palette.get(key);
            if (record == null && palette.size() < MATERIALS) {
                RecordRef ref = new RecordRef(ContentRecord.ENTRY, palette.size());
                record = new ContentRecord(ref, value.identity, precise ? value.state : SemanticValue.properties());
                palette.put(key, record);
            }
            cells.add(new PreviewPart.Cell(x, y, z, record));
            if (record != null) neighbors.put(new PreviewPart.Key(x, y, z), record);
        }
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) return null;
        return new RoutePreviewMesh(origin, window, window.volume() < geometry.bounds.volume(), cells, neighbors);
    }

    private static Bounds window(Bounds bounds, long[] origin, long[] focus) {
        if (bounds.volume() <= CELLS) return bounds;
        int low = 1;
        int high = CELLS;
        while (low < high) {
            int cap = (low + high + 1) / 2;
            long size = (long) Math.min(cap, bounds.sizeX()) * Math.min(cap, bounds.sizeY())
                * Math.min(cap, bounds.sizeZ());
            if (size <= CELLS) low = cap;
            else high = cap - 1;
        }
        int sx = Math.min(low, bounds.sizeX());
        int sy = Math.min(low, bounds.sizeY());
        int sz = Math.min(low, bounds.sizeZ());
        int x = start(bounds.minX, bounds.maxX, focus[0] - origin[0], sx);
        int y = start(bounds.minY, bounds.maxY, focus[1] - origin[1], sy);
        int z = start(bounds.minZ, bounds.maxZ, focus[2] - origin[2], sz);
        return new Bounds(x, y, z, x + (sx - 1), y + (sy - 1), z + (sz - 1));
    }

    private static int start(int min, int max, long focus, int size) {
        return (int) Math.max(min, Math.min(focus - size / 2, (long) max - size + 1));
    }
}
