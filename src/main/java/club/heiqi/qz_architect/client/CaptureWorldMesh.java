package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.client.appearance.AppearanceMesh;
import club.heiqi.qz_architect.client.appearance.BlockAccess;
import club.heiqi.qz_architect.client.appearance.CaptureBlockAppearance;
import club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance;
import club.heiqi.qz_architect.client.appearance.VanillaGhostGeometry;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 主体与一格参照层各自裁面；现场选区始终保留原点和尺寸，参照层可用负局部坐标。 */
final class CaptureWorldMesh {

    private static final int PROBES = 262144;
    private static final int FACE_LIMIT = 32768;

    private final World world;
    private final int x0, y0, z0, sx, sy, sz;
    private final int nx, ny, nz, pad, maxY;
    private final Random random = new Random(0);
    private final int[] order;
    private int remaining;
    private boolean sampled, missing;
    private final List<PreviewBackend.Face> faces = new ArrayList<>();
    private final List<PreviewBackend.Face> context = new ArrayList<>();

    // 当前格的只读模型视图只在同步编译期间使用，逐格替换邻域，不保留整片世界快照。
    private final Map<PreviewPart.Key, ContentRecord> neighbors = new HashMap<>();
    private final Map<PreviewPart.Key, Boolean> opaque = new HashMap<>();
    private final PreviewFaceOcclusion occlusion = new PreviewFaceOcclusion(opaque);
    private final CaptureBlockAppearance appearance;
    private final PreviewPart part;
    private BlockAccess access;

    CaptureWorldMesh(World world, ToolController.Selection selection, ForgeBlockContent host,
        VanillaBlockAppearance models, boolean surroundings) {
        this.world = world;
        pad = surroundings ? 1 : 0;
        maxY = world.getHeight() - 1;
        appearance = new CaptureBlockAppearance(models);
        long[] a = selection.first, b = selection.second;
        x0 = Math.toIntExact(Math.min(a[0], b[0]));
        y0 = Math.toIntExact(Math.min(a[1], b[1]));
        z0 = Math.toIntExact(Math.min(a[2], b[2]));
        sx = Math.toIntExact(Math.max(a[0], b[0]) - x0 + 1);
        sy = Math.toIntExact(Math.max(a[1], b[1]) - y0 + 1);
        sz = Math.toIntExact(Math.max(a[2], b[2]) - z0 + 1);

        // 保留整列，避免等距跳过薄地面。按水平长轴二分采样密度，不计算原始体积。
        ny = Math.min(sy, 256) + 2 * pad;
        int span = Math.max(sx, sz);
        int low = 1, high = span;
        while (low < high) {
            int mid = low + (high - low + 1) / 2;
            long columns = (long) samples(sx, mid, span) * samples(sz, mid, span);
            if (columns <= PROBES / ny) low = mid;
            else high = mid - 1;
        }
        nx = samples(sx, low, span);
        nz = samples(sz, low, span);
        sampled = nx < sx + 2 * pad || ny < sy + 2 * pad || nz < sz + 2 * pad;
        remaining = nx * ny * nz;
        order = new int[remaining];

        part = new PreviewPart(new PreviewPart.Key(0, 0, 0), PreviewPart.EDGE, Collections.emptyList(), neighbors,
            Collections.emptyList(), null, Collections.emptyMap(), Collections.emptyMap(), host, host.semantics(),
            Collections.emptyMap(), Collections.emptyMap(), appearance.encodings());
        access = new BlockAccess(part, true);
    }

    private int samples(int size, int count, int span) {
        int inside = size == 1 ? 1 : Math.max(2, (int) ((long) size * count / span));
        return inside + 2 * pad;
    }

    private int coordinate(int index, int count, int size) {
        if (index < pad) return -1;
        if (index >= count - pad) return size;
        int inside = count - 2 * pad;
        return inside == 1 ? 0 : (int) ((long) (index - pad) * (size - 1) / (inside - 1));
    }

    boolean advance(long deadline) {
        PreviewBackend.TimeSlice slice = new PreviewBackend.TimeSlice(deadline);
        while (remaining > 0 && slice.take()) {
            // 固定种子的增量洗牌。面额耗尽时仍覆盖整个取景范围，不只留下起点附近的切片。
            int slot = random.nextInt(remaining);
            int index = order[slot] == 0 ? slot : order[slot] - 1;
            remaining--;
            order[slot] = order[remaining] == 0 ? remaining + 1 : order[remaining];
            int x = coordinate(index % nx, nx, sx);
            int z = coordinate(index / nx % nz, nz, sz);
            int y = coordinate(index / nx / nz, ny, sy);
            collect(x, y, z);
        }
        return remaining == 0;
    }

    List<PreviewBackend.Face> faces() {
        return faces;
    }

    List<PreviewBackend.Face> context() {
        return context;
    }

    boolean sampled() {
        return sampled;
    }

    boolean missing() {
        return missing;
    }

    private Chunk loaded(int x, int z) {
        int cx = (x0 + x) >> 4, cz = (z0 + z) >> 4;
        // 客户端 chunkExists 可能恒为真，未收到的数据由 EmptyChunk 代替。
        if (world.getChunkProvider().chunkExists(cx, cz)) {
            Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
            if (chunk != null && !(chunk instanceof EmptyChunk) && chunk.isChunkLoaded && chunk.isAtLocation(cx, cz))
                return chunk;
        }
        missing = true;
        return null;
    }

    private boolean outside(int x, int y, int z) {
        return x < 0 || x >= sx || y < 0 || y >= sy || z < 0 || z >= sz;
    }

    private boolean inWorld(int x, int y, int z) {
        return y0 + y >= 0 && y0 + y <= maxY && Math.abs(x0 + x) <= ToolController.Selection.LIMIT
            && Math.abs(z0 + z) <= ToolController.Selection.LIMIT;
    }

    private void collect(int x, int y, int z) {
        if (!inWorld(x, y, z)) return;
        boolean outer = outside(x, y, z);
        List<PreviewBackend.Face> layer = outer ? context : faces;
        int limit = outer ? FACE_LIMIT / 2 : FACE_LIMIT;
        if (layer.size() >= limit) {
            sampled = true;
            return;
        }
        Chunk chunk = loaded(x, z);
        if (chunk == null) return;
        int cx = (x0 + x) & 15, cy = y0 + y, cz = (z0 + z) & 15;
        Block block = chunk.getBlock(cx, cy, cz);
        if (block == Blocks.air) return;
        int metadata = chunk.getBlockMetadata(cx, cy, cz);
        PreviewPart.Key key = new PreviewPart.Key(x, y, z);
        opaque.clear();
        neighbors.clear();
        if (appearance.resetPalette()) access = new BlockAccess(part, true);
        neighbors.put(key, appearance.state(block, metadata));
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            neighbor(x + side.offsetX, y + side.offsetY, z + side.offsetZ, true, outer);
        }
        if (opaque.size() == 6 && solid(block)) return;

        AppearanceMesh mesh = null;
        float[] tint = null;
        try {
            // 流体拐角、楼梯、连线等还会查询斜邻格。
            if (!solid(block) || block.getRenderType() != 0) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dy = -1; dy <= 1; dy++) {
                            if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 1)
                                neighbor(x + dx, y + dy, z + dz, false, outer);
                        }
                    }
                }
            }
            mesh = appearance.model(access, block, metadata, x, y, z);
            if (mesh != null && mesh.getQuadCount() > 0)
                tint = biomeTint(chunk, block, metadata, x, y, z);
        } catch (RuntimeException unavailable) {
            // 缺少方块实体字段或第三方模型依赖真实渲染器，回退当前格的侧面图标。
        }
        if (mesh == null) mesh = cube(block, metadata);
        if (mesh == null || mesh.getQuadCount() == 0) return;
        int before = layer.size();
        for (int first = 0; first < mesh.getVertexCount(); first += 4) {
            PreviewBackend.Face face = face(mesh, first, key, outer ? pad : 0);
            if (occlusion.neighbor(face) != null) continue;
            if (tint != null) applyTint(face.colors, tint, block == Blocks.grass);
            if (layer.size() == limit) {
                layer.subList(before, layer.size()).clear();
                sampled = true;
                return;
            }
            layer.add(face);
        }
    }

    private void neighbor(int x, int y, int z, boolean adjacent, boolean outer) {
        if (x < -pad || x >= sx + pad || y < -pad || y >= sy + pad || z < -pad || z >= sz + pad) return;
        if (outside(x, y, z) != outer || !inWorld(x, y, z)) return;
        Chunk chunk = loaded(x, z);
        if (chunk == null) return;
        int cx = (x0 + x) & 15, cy = y0 + y, cz = (z0 + z) & 15;
        Block block = chunk.getBlock(cx, cy, cz);
        if (block == Blocks.air) return;
        PreviewPart.Key key = new PreviewPart.Key(x, y, z);
        if (adjacent && solid(block)) opaque.put(key, true);
        neighbors.put(key, appearance.state(block, chunk.getBlockMetadata(cx, cy, cz)));
    }

    private static boolean solid(Block block) {
        return block.isOpaqueCube() && block.renderAsNormalBlock();
    }

    // BlockAccess 以平原编译蓝图。只读客户端已有的生物群系表，避免 World 惰性补写未知列。
    private float[] biomeTint(Chunk chunk, Block block, int metadata, int x, int y, int z) {
        boolean grass = block == Blocks.grass || block == Blocks.tallgrass && metadata != 0;
        boolean foliage = block == Blocks.leaves2 || block == Blocks.vine
            || block == Blocks.leaves && (metadata & 3) != 1 && (metadata & 3) != 2;
        if (!grass && !foliage && block != Blocks.water && block != Blocks.flowing_water) return null;
        int wx = x0 + x, wy = y0 + y, wz = z0 + z;
        int id = chunk.getBiomeArray()[(wz & 15) * 16 + (wx & 15)] & 255;
        if (id == 255) return null;
        BiomeGenBase biome = BiomeGenBase.getBiome(id);
        if (biome == null) return null;
        int rgb = grass ? biome.getBiomeGrassColor(wx, wy, wz)
            : foliage ? biome.getBiomeFoliageColor(wx, wy, wz) : biome.getWaterColorMultiplier();
        float[] tint = VanillaGhostGeometry.color(rgb);
        float[] base = VanillaGhostGeometry.color(block.colorMultiplier(access, x, y, z));
        for (int i = 0; i < 3; i++) tint[i] = base[i] > 0 ? tint[i] / base[i] : 1;
        return tint;
    }

    private static void applyTint(float[] colors, float[] tint, boolean grass) {
        // 草底和侧面的泥土层保持无色，草顶与侧面叠层沿用模型的方向明暗。
        if (grass && colors[0] == colors[1] && colors[1] == colors[2]) return;
        for (int i = 0; i < colors.length; i += 4) {
            for (int c = 0; c < 3; c++) colors[i + c] = Math.min(1, colors[i + c] * tint[c]);
        }
    }

    private static AppearanceMesh cube(Block block, int metadata) {
        try {
            AppearanceMesh.Builder output = AppearanceMesh.builder();
            float[] color = VanillaGhostGeometry.color(block.getRenderColor(metadata));
            for (int side = 0; side < 6; side++) {
                float shade = VanillaGhostGeometry.shade(side);
                VanillaGhostGeometry.boundedFace(output, side, block.getIcon(side, metadata), 0, 0, 0,
                    0, 0, 0, 1, 1, 1, color[0] * shade, color[1] * shade, color[2] * shade);
            }
            return output.build();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private PreviewBackend.Face face(AppearanceMesh mesh, int first, PreviewPart.Key key, int margin) {
        double[] vertices = new double[12];
        float[] uv = new float[8], colors = new float[16];
        for (int i = 0; i < 4; i++) {
            int v = first + i;
            // 植物偏移、斜轨等允许越过本格，只在整个选区边缘收束。
            vertices[i * 3] = Math.max(-margin, Math.min(sx + margin, key.x + (double) mesh.get(v, 0)));
            vertices[i * 3 + 1] = Math.max(-margin, Math.min(sy + margin, key.y + (double) mesh.get(v, 1)));
            vertices[i * 3 + 2] = Math.max(-margin, Math.min(sz + margin, key.z + (double) mesh.get(v, 2)));
            uv[i * 2] = mesh.get(v, 3);
            uv[i * 2 + 1] = mesh.get(v, 4);
            for (int c = 0; c < 4; c++) colors[i * 4 + c] = mesh.get(v, 5 + c);
            if (margin != 0) colors[i * 4 + 3] *= .38f;
        }
        return new PreviewBackend.Face(vertices, uv, colors, key, null);
    }
}
