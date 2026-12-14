package club.heiqi.qz_architect.client.item;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;

import club.heiqi.qz_architect.client.held.HeldAnimation;
import club.heiqi.qz_architect.client.held.HeldPose;
import club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.qz_architect.platform.forge.ToolItem;
import club.heiqi.qz_architect.platform.forge.remote.ToolMotionChannel;

/** 客户端只同步操作边沿。同一件网格可以被多名玩家交替绘制，不能共用过渡姿态。 */
public final class ToolMotion {

    private static void animate(HeldAnimation track, ToolAction action, int offset, boolean settled) {
        track.play(action.clip, settled, (pose, elapsed) -> {
            if (offset != 0) {
                float angle = offset * (float) Math.PI / 2;
                pose.rotateY("坐标晶核", angle);
                pose.rotateY("悬浮晶种", -angle);
            }
            if (elapsed > 0) sustain(pose, action, elapsed);
        });
    }

    // 保留当前交互的结果，只让已展开的部件活动。
    private static void sustain(HeldPose pose, ToolAction action, float elapsed) {
        float phase = elapsed * (float) Math.PI;
        switch (action) {
            case FIRST:
                pose.scale("金色角点", 1 + 0.09f * (float) Math.sin(phase * 1.5f));
                break;
            case SECOND:
                float sweep = 0.5f - 0.5f * (float) Math.cos(phase);
                pose.towardPeakY("扫描截面", ToolAction.CAPTURE.clip, sweep);
                break;
            case OPEN:
            case READ:
                String prefix = action == ToolAction.OPEN ? "档案层" : "建筑层";
                pose.translateGroup(prefix, 0, 0.012f * (float) Math.sin(phase), 0);
                break;
            case PICK:
            case TURN:
            case REVERSE:
            case SNAP:
            case SHOW:
                pose.translate("悬浮晶种", 0, 0.009f * (float) Math.sin(phase * 1.5f), 0);
                break;
            default:
                break;
        }
    }

    // 玩家生成包和展示帧可能在不同的队列里。只暂存身份与轨道，不持有旧世界或玩家对象。
    private static final class TrackedPlayer {

        final int dimension, entityId;
        final EnumMap<Kind, HeldAnimation> tracks = new EnumMap<>(Kind.class);
        int spawnTicks = 20;

        TrackedPlayer(int dimension, int entityId) {
            this.dimension = dimension;
            this.entityId = entityId;
        }

        boolean expired(Minecraft mc, UUID uuid) {
            if (mc.thePlayer.dimension != dimension) return true;
            Entity source = mc.theWorld.getEntityByID(entityId);
            if (source == null) return spawnTicks-- <= 0;
            spawnTicks = 0;
            return !(source instanceof EntityPlayer) || source.isDead || !uuid.equals(source.getUniqueID());
        }
    }

    private final EnumMap<Kind, HeldAnimation> local = new EnumMap<>(Kind.class);
    private final Map<UUID, TrackedPlayer> remote = new HashMap<>();
    private int turns;

    public void play(ToolAction action) {
        if (action == ToolAction.PICK) turns = 0;
        // 正转片段为 0 → 90°，反转为 90° → 0；累加的是晶核显示朝向，不回写实例。
        if (action == ToolAction.REVERSE) turns = (turns + 3) % 4;
        int offset = action.kind == Kind.INTERACT ? turns : 0;
        animate(local.computeIfAbsent(action.kind, key -> new HeldAnimation()), action, offset, false);
        if (action == ToolAction.TURN) turns = (turns + 1) % 4;

        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.isSingleplayer()) return;
        ItemStack held = mc.thePlayer.getHeldItem();
        if (held != null && held.getItem() instanceof ToolItem && ((ToolItem) held.getItem()).kind == action.kind) {
            ToolMotionChannel.send(mc.thePlayer.sendQueue.getNetworkManager(), action, offset);
        }
    }

    public void receive(NetworkManager connection, int dimension, int id, UUID uuid, ToolAction action, int offset,
        boolean settled) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null || mc.thePlayer.dimension != dimension
            || mc.thePlayer.sendQueue.getNetworkManager() != connection) return;
        if (uuid.equals(mc.thePlayer.getUniqueID())) return;
        Entity source = mc.theWorld.getEntityByID(id);
        if (source != null && (!(source instanceof EntityPlayer) || !uuid.equals(source.getUniqueID()))) return;
        animate(tracked(uuid, dimension, id, action.kind), action, offset, settled);
    }

    HeldAnimation current(EntityPlayer player, Kind kind) {
        if (player == Minecraft.getMinecraft().thePlayer) return local.computeIfAbsent(kind, key -> new HeldAnimation());
        return tracked(player.getUniqueID(), player.dimension, player.getEntityId(), kind);
    }

    private HeldAnimation tracked(UUID uuid, int dimension, int id, Kind kind) {
        TrackedPlayer player = remote.get(uuid);
        if (player == null || player.dimension != dimension || player.entityId != id) {
            player = new TrackedPlayer(dimension, id);
            remote.put(uuid, player);
        }
        return player.tracks.computeIfAbsent(kind, key -> new HeldAnimation());
    }

    public void prune() {
        if (remote.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) remote.clear();
        else remote.entrySet().removeIf(entry -> entry.getValue().expired(mc, entry.getKey()));
    }

    // 业务会话可以晚于首次追踪建立，重建本地草稿不能清掉刚收到的旁观姿态。
    public void resetLocal() {
        local.clear();
        turns = 0;
    }
}
