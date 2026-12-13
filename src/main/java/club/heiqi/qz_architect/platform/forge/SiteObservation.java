package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 服务器线程观察一个已加载的格位。不查安装邻域、支撑或供应，也不创建缺失的方块实体。 */
final class SiteObservation {

    private SiteObservation() {}

    static SiteInspection.Result read(WorldServer world, ForgeBlockContent content, SiteInspection.Cell cell,
        Interpretation target) {
        int x = Math.toIntExact(cell.x);
        int y = Math.toIntExact(cell.y);
        int z = Math.toIntExact(cell.z);
        if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)) return SiteInspection.unchecked(cell);
        if (target == null) return SiteInspection.unsupported(cell, "目标解释不可用或超出单格检查额度");
        Chunk chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
        if (!chunk.isChunkLoaded) return SiteInspection.unchecked(cell);
        Block block = chunk.getBlock(x & 15, y, z & 15);
        int metadata = chunk.getBlockMetadata(x & 15, y, z & 15);
        String identity = (String) Block.blockRegistry.getNameForObject(block);
        if (identity == null) return SiteInspection.unsupported(cell, "现场方块没有注册身份");
        // World.getTileEntity 在 1.7.10 可能惰性创建实体。这里只看区块已有映射，不把未就绪判成缺块。
        TileEntity tile = chunk.chunkTileEntityMap.get(new ChunkPosition(x & 15, y, z & 15));
        if (tile != null && (tile.isInvalid() || tile.getWorldObj() != world || tile.xCoord != x || tile.yCoord != y
            || tile.zCoord != z)) return SiteInspection.unchecked(cell);
        boolean provider = block.hasTileEntity(metadata);
        try {
            boolean expectedTile = content.memberOwnsTileEntity(identity, metadata, provider, target);
            if ((tile != null) != expectedTile) return SiteInspection.unchecked(cell);
            Interpretation actual = content.observeContent(identity, metadata, tile, target);
            return SiteInspection.compare(cell, target, actual, block == Blocks.air && tile == null, (value, detail) -> {
                ForgeBlockContent.Adapter adapter = content.adapter(value.identity);
                if (adapter != null) adapter.describeSite(value, detail);
            });
        } catch (IOException | IllegalArgumentException unavailable) {
            return SiteInspection.unsupported(cell, unavailable.getMessage());
        }
    }
}
