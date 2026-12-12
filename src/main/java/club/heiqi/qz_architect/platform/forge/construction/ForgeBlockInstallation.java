package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.UUID;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 只把共同解释声明的有限安装字段写入新实体；完整来源、库存和密码不属于生存安装。 */
final class ForgeBlockInstallation {

    private ForgeBlockInstallation() {}

    static boolean supported(ForgeBlockContent host, World world, int[] p, ConstructionData.Target target) throws IOException {
        Boolean supported = host.targetSupported(world, p, target);
        if (supported != null) return supported;
        ConstructionData.Interpretation content = target.interpretation;
        if (content == null || content.state == null) return true;
        String identity = content.identity, attachment = VanillaBlockState.text(content.state, "attachment");
        // 床的两格均须有下方支撑；门和双格植物的上半归实际主成员安装。
        if (identity.equals("minecraft:bed")) return p[1] > 0 && solid(world, p, ForgeDirection.DOWN);
        if (content.hasCompanion && !content.primary()) return true;
        club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind kind = club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts
            .kind(identity);
        // 双格植物沿宿主种植条件验收；耕地顶面并非实心面，不能套用门的支撑规则。
        if (content.hasCompanion && content.primary()
            && kind != club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.PLANT
            && !solid(world, p, ForgeDirection.DOWN)) return false;
        // FIXED 的 attachment 只限定外观姿态；只有真正附着的内容才据此查询支撑面。
        boolean mounted = kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.TORCH
            || kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.BUTTON
            || kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.LEVER
            || kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.SKULL;
        if (mounted && attachment != null) {
            ForgeDirection side = direction(attachment);
            if (side == ForgeDirection.UNKNOWN) return false;
            if (kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.TORCH
                && side == ForgeDirection.DOWN)
                return p[1] > 0 && world.getBlock(p[0], p[1] - 1, p[2])
                    .canPlaceTorchOnTop(world, p[0], p[1] - 1, p[2]);
            return solid(world, p, side);
        }
        if (identity.equals("minecraft:cake") || identity.equals("minecraft:standing_sign"))
            return solid(world, p, ForgeDirection.DOWN);
        if (identity.equals("minecraft:ladder") || identity.equals("minecraft:wall_sign")) {
            ForgeDirection facing = direction(VanillaBlockState.text(content.state, "facing"));
            return facing != ForgeDirection.UNKNOWN && solid(world, p, facing.getOpposite());
        }
        String installation = host.installationIdentity(content);
        Block block = installation == null ? null : (Block) Block.blockRegistry.getObject(installation);
        if (kind == club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind.TRAPDOOR && block != null) {
            ForgeDirection support = direction(VanillaBlockState.text(content.state, "facing"));
            return support != ForgeDirection.UNKNOWN && block.canPlaceBlockOnSide(
                world,
                p[0],
                p[1],
                p[2],
                support.getOpposite()
                    .ordinal());
        }
        return block == null || block.canPlaceBlockAt(world, p[0], p[1], p[2]);
    }

    private static boolean solid(World world, int[] p, ForgeDirection side) {
        int x = p[0] + side.offsetX, y = p[1] + side.offsetY, z = p[2] + side.offsetZ;
        return y >= 0 && y < world.getHeight()
            && world.getBlock(x, y, z)
                .isSideSolid(world, x, y, z, side.getOpposite());
    }

    private static ForgeDirection direction(String value) {
        if (value == null) return ForgeDirection.UNKNOWN;
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) if (side.name()
            .equalsIgnoreCase(value)) return side;
        return ForgeDirection.UNKNOWN;
    }

    static void configure(TileEntity tile, String identity, SemanticValue state, int metadata,
        ForgeBlockContent.Adapter adapter, UUID actor, java.util.function.BooleanSupplier live) throws IOException {
        if (tile == null) throw new IOException("安装主体没有生成声明的方块实体：" + identity);
        World world = tile.getWorldObj();
        requireConfiguration(world, actor, live);
        if (club.heiqi.qz_architect.content.vanilla.VanillaChestNames.supports(identity)) {
            ForgeChestNames.configure(tile, state);
            requireConfiguration(world, actor, live);
            return;
        }
        NBTTagCompound fresh = new NBTTagCompound();
        tile.writeToNBT(fresh);
        requireConfiguration(world, actor, live);
        boolean changed = false;
        if (club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(identity)) {
            club.heiqi.qz_architect.platform.forge.content.ForgeSignText.write(fresh, state);
            changed = true;
        } else if (identity.equals("minecraft:beacon")) {
            club.heiqi.qz_architect.platform.forge.content.ForgeBeaconEffects.write(fresh, state);
            changed = true;
        } else if (identity.equals("minecraft:flower_pot")) {
            String item = text(state, "pot_item");
            Object value = item == null || item.isEmpty() ? null : Item.itemRegistry.getObject(item);
            if (item != null && !item.isEmpty()
                && (value == null || !(value instanceof Item)
                    || !item.equals(Item.itemRegistry.getNameForObject(value))))
                throw new IOException("花盆目标物品安装能力不可用：" + item);
            fresh.setInteger("Item", value == null ? 0 : Item.getIdFromItem((Item) value));
            fresh.setInteger("Data", number(state, "pot_damage", 0));
            changed = true;
        } else if (identity.equals("minecraft:skull")) {
            fresh.setByte("SkullType", (byte) number(state, "skull_type", 0));
            fresh.setByte("Rot", (byte) number(state, "skull_rotation", 0));
            changed = true;
        } else if (identity.equals("minecraft:noteblock")) {
            fresh.setByte("note", (byte) number(state, "note", 0));
            changed = true;
        }
        if (adapter != null) changed |= adapter.configure(tile, fresh, state, metadata, actor);
        requireConfiguration(world, actor, live);
        if (changed) {
            Object token = adapter == null ? null : adapter.prepareConfiguration(tile, state, metadata, actor);
            requireConfiguration(world, actor, live);
            tile.getBlockType();
            requireConfiguration(world, actor, live);
            tile.setWorldObj(null);
            try {
                requireConfiguration(world, actor, live);
                tile.readFromNBT(fresh);
            } finally {
                tile.setWorldObj(world);
            }
            // 只在原生读取成功、世界引用恢复后处理派生状态；后置失败仍保留已变更NBT，异常交原执行边界。
            requireConfiguration(world, actor, live);
            tile.markDirty();
            requireConfiguration(world, actor, live);
            if (adapter != null) adapter.afterConfiguration(tile, state, metadata, token, actor);
            requireConfiguration(world, actor, live);
        }
    }

    private static void requireConfiguration(World world, UUID actor, java.util.function.BooleanSupplier live)
        throws IOException {
        if (!live.getAsBoolean()) throw new ForgeBlockContent.HostEncodingGap("施工资格失效或安装主体已变化");
        requireActor(world, actor);
    }

    /** 只解析本世界当前在线的真实玩家；null 保留旧无施工作者调用的兼容行为。 */
    static EntityPlayerMP requireActor(World world, UUID actor) throws IOException {
        if (actor == null) return null;
        EntityPlayerMP player = findActor(world, actor);
        if (player != null) return player;
        throw new ForgeBlockContent.HostEncodingGap("施工作者不在当前服务器世界，无法执行真实玩家配置");
    }

    /** 缺席、死亡或离开本世界是正常现场失效，由写入者按是否已受理写入归属回执。 */
    static EntityPlayerMP findActor(World world, UUID actor) {
        if (actor != null && world != null && !world.isRemote) for (Object entry : world.playerEntities) {
            if (!(entry instanceof EntityPlayerMP)) continue;
            EntityPlayerMP player = (EntityPlayerMP) entry;
            if (actor.equals(player.getUniqueID()) && player.worldObj == world && !player.isDead) return player;
        }
        return null;
    }

    private static String text(SemanticValue state, String name) {
        SemanticValue value = state.propertyValues()
            .get(name);
        return value != null && value.type == SemanticValue.Type.TEXT ? value.text() : null;
    }

    private static int number(SemanticValue state, String name, int fallback) {
        SemanticValue value = state.propertyValues()
            .get(name);
        return value != null && value.type == SemanticValue.Type.INT ? (int) value.bits() : fallback;
    }
}
