package club.heiqi.qz_architect.platform.forge;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityHanging;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionFailure;
import cpw.mods.fml.common.Loader;

/** 仅宿主线程使用。固定受理时的玩家对象，不缓存领地、角色或游戏模式的裁决。 */
public final class DedicatedAccess {

    public enum Use {
        CAPTURE("捕获"), INSPECT("现场检查"), BUILD("生存建造"), RESTORE("创造恢复");

        final String label;

        Use(String label) {
            this.label = label;
        }
    }

    private final WorldServer world;
    private final EntityPlayerMP player;
    private final Use use;
    private final Claims claims;
    private final BooleanSupplier authorized;

    public DedicatedAccess(WorldServer world, UUID actor, Use use) {
        this(world, actor, use, () -> use == Use.INSPECT);
    }

    public DedicatedAccess(WorldServer world, UUID actor, Use use, BooleanSupplier authorized) {
        this.authorized = java.util.Objects.requireNonNull(authorized);
        this.world = world;
        this.use = use;
        if (!world.func_73046_m().isDedicatedServer()) {
            player = null;
            claims = null;
            return;
        }
        EntityPlayer current = actor == null ? null : world.func_152378_a(actor);
        if (!(current instanceof EntityPlayerMP)) throw new ConstructionFailure(use.label + "玩家不在当前世界");
        player = (EntityPlayerMP) current;
        try {
            claims = Loader.isModLoaded("serverutilities") ? new Claims() : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            throw new ConstructionFailure("无法接入 ServerUtilities 领地保护", error);
        }
    }

    public void requireWriter() {
        if (player != null && use != Use.BUILD && use != Use.RESTORE)
            throw new ConstructionFailure("只读世界用途不能执行施工动作");
    }

    // 连接轮转和作业调度不在同一预算内；每次现场访问都以当前连接与策略为准。
    public void requireActive() {
        if (player == null) return;
        try {
            if (!authorized.getAsBoolean()) throw new ConstructionFailure(use.label + "授权已失效");
        } catch (IllegalArgumentException denied) {
            throw new ConstructionFailure(denied.getMessage(), denied);
        }
        if (player.isDead || player.worldObj != world || player.dimension != world.provider.dimensionId
            || world.getEntityByID(player.getEntityId()) != player)
            throw new ConstructionFailure(use.label + "玩家已离开当前世界");
        if (use == Use.RESTORE && !player.capabilities.isCreativeMode)
            throw new ConstructionFailure("施工作者已离开创造模式");
        if (use == Use.BUILD && player.capabilities.isCreativeMode)
            throw new ConstructionFailure("施工作者已离开生存模式");
    }

    public void require(int x, int y, int z) {
        if (player == null) return;
        requireActive();
        try {
            if (world.canMineBlock(player, x, y, z)
                && (use == Use.CAPTURE || use == Use.INSPECT || player.canPlayerEdit(x, y, z, 1, player.getHeldItem()))
                && (claims == null || claims.allows(player, x, y, z, use))) return;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            throw new ConstructionFailure("无法确认" + use.label + "权限", error);
        }
        throw new ConstructionFailure("保护区域不允许" + use.label + " @ " + x + "," + y + "," + z);
    }

    // 仅用于一页空气或一个实体，不能用整幅选区调用。出生点保护与领地均按水平列裁决。
    void requireColumns(int minX, int minZ, int maxX, int maxZ, int y) {
        if (player == null) return;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) require(x, y, z);
        }
    }

    public void require(Entity entity) {
        if (player == null) return;
        AxisAlignedBB box = entity.boundingBox;
        if (box == null || !Double.isFinite(entity.posX) || !Double.isFinite(entity.posY) || !Double.isFinite(entity.posZ))
            throw new ConstructionFailure("无法确认实体位置的" + use.label + "权限");
        // 原版悬挂物收缩后的薄边坐标可能反向，和现场观察一样取实际两端。
        double minX = Math.min(box.minX, box.maxX), maxX = Math.max(box.minX, box.maxX);
        double minZ = Math.min(box.minZ, box.maxZ), maxZ = Math.max(box.minZ, box.maxZ);
        if (!Double.isFinite(minX) || !Double.isFinite(maxX) || !Double.isFinite(minZ) || !Double.isFinite(maxZ)
            || minX < -30000000 || maxX >= 30000000 || minZ < -30000000 || maxZ >= 30000000
            || maxX - minX > 16 || maxZ - minZ > 16)
            throw new ConstructionFailure("无法确认实体占用区域的" + use.label + "权限");
        int y = MathHelper.floor_double(entity.posY);
        require(MathHelper.floor_double(entity.posX), y, MathHelper.floor_double(entity.posZ));
        requireColumns(MathHelper.floor_double(minX), MathHelper.floor_double(minZ),
            MathHelper.floor_double(maxX), MathHelper.floor_double(maxZ), y);
        if (entity instanceof EntityHanging) {
            EntityHanging hanging = (EntityHanging) entity;
            require(hanging.field_146063_b, hanging.field_146064_c, hanging.field_146062_d);
        }
    }

    /**
     * ServerUtilities 2.4.22 的单格事件接口会读取世界并放行特定方块白名单。
     * 批量操作直接查询队伍规则，不以一格可交互推断整片可复制，也不为检查加载区块。
     */
    private static final class Claims {
        private final Field instance, universe, world, teams, claiming, interaction, editing;
        private final Constructor<?> position;
        private final Method chunk, player, team, data, interactStatus, editStatus, hasStatus;

        Claims() throws ReflectiveOperationException {
            Class<?> config = Class.forName("serverutils.ServerUtilitiesConfig");
            world = config.getField("world");
            teams = config.getField("teams");
            claiming = world.getType().getField("chunk_claiming");
            interaction = teams.getType().getField("interaction_protection");
            editing = teams.getType().getField("grief_protection");
            Class<?> chunks = Class.forName("serverutils.data.ClaimedChunks");
            instance = chunks.getField("instance");
            universe = chunks.getField("universe");
            player = universe.getType().getMethod("getPlayer", UUID.class);
            Class<?> coordinates = Class.forName("serverutils.lib.math.ChunkDimPos");
            position = coordinates.getConstructor(int.class, int.class, int.class, int.class);
            chunk = chunks.getMethod("getChunk", coordinates);
            team = chunk.getReturnType().getMethod("getTeam");
            data = chunk.getReturnType().getMethod("getData");
            interactStatus = data.getReturnType().getMethod("getInteractWithBlocksStatus");
            editStatus = data.getReturnType().getMethod("getEditBlocksStatus");
            hasStatus = team.getReturnType().getMethod("hasStatus", player.getReturnType(), editStatus.getReturnType());
        }

        boolean allows(EntityPlayerMP actor, int x, int y, int z, Use use) throws ReflectiveOperationException {
            if (!claiming.getBoolean(world.get(null))) return true;
            Object manager = instance.get(null);
            if (manager == null) return false;
            Object claim = chunk.invoke(manager, position.newInstance(x, y, z, actor.dimension));
            if (claim == null) return true;
            Object member = player.invoke(universe.get(manager), actor.getUniqueID());
            if (member == null) return false;
            Object owner = team.invoke(claim);
            Object settings = data.invoke(claim);
            Object protection = teams.get(null);
            if (interaction.getBoolean(protection)
                && !Boolean.TRUE.equals(hasStatus.invoke(owner, member, interactStatus.invoke(settings)))) return false;
            return use == Use.INSPECT || !editing.getBoolean(protection)
                || Boolean.TRUE.equals(hasStatus.invoke(owner, member, editStatus.invoke(settings)));
        }
    }
}
