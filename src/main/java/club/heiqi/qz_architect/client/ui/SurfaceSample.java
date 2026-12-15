package club.heiqi.qz_architect.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import club.heiqi.qz_architect.core.model.ModelSurface;

/** 在用户明确请求时读取已载入区块的高度表。局部 Y 指向遮光表面上方一格。 */
final class SurfaceSample {
    private SurfaceSample() {}

    static ModelSurface read(long[] origin, int dx, int dz) {
        int width = Math.abs(dx) + 1;
        int depth = Math.abs(dz) + 1;
        if ((long) width * depth > ModelSurface.MAX_CELLS) throw new IllegalArgumentException(ToolText.text("graph_ground_limit"));
        int x0 = Math.min(0, dx);
        int z0 = Math.min(0, dz);
        World world = Minecraft.getMinecraft().theWorld;
        int[] heights = new int[width * depth];
        for (int z = 0; z < depth; z++) {
            int wz = Math.toIntExact(origin[2] + z0 + z);
            for (int x = 0; x < width; x++) {
                int wx = Math.toIntExact(origin[0] + x0 + x);
                if (!world.getChunkProvider().chunkExists(wx >> 4, wz >> 4)) {
                    throw new IllegalArgumentException(ToolText.text("graph_ground_unloaded"));
                }
                heights[z * width + x] = Math.toIntExact(world.getHeightValue(wx, wz) - origin[1]);
            }
        }
        return new ModelSurface(x0, z0, width, depth, heights);
    }
}
