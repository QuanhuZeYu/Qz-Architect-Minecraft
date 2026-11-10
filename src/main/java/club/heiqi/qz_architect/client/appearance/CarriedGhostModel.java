package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/** 移动活塞复用自有模型选择，空内容与递归移动活塞交回上层判为缺能力。 */
public final class CarriedGhostModel {

    private final VanillaBlockAppearance models;
    private final BlockAccess access;

    public CarriedGhostModel(VanillaBlockAppearance models, BlockAccess access) {
        this.models = models;
        this.access = access;
    }

    public boolean append(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata,
        net.minecraft.nbt.NBTTagCompound fields) {
        return append(context, output, block, metadata, fields, Integer.MAX_VALUE);
    }

    /** maximumFaces 为整个 output 的面数上限，包含调用前已有几何；调用方只按新增顶点计账。 */
    public boolean append(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata,
        net.minecraft.nbt.NBTTagCompound fields, int maximumFaces) {
        if (block == null || block == Blocks.air || block == Blocks.piston_extension) return false;
        return models.appendModel(context, output, access.carried(context, block, metadata, fields), block, metadata, maximumFaces);
    }

    boolean append(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata) {
        if (block == null || block == Blocks.air || block == Blocks.piston_extension) return false;
        return models.appendModel(context, output, access.carried(context, block, metadata), block, metadata);
    }
}
