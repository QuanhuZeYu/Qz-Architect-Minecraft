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

import club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.qz_architect.platform.forge.ToolItem;
import club.heiqi.qz_architect.platform.forge.remote.ToolMotionChannel;

/** 客户端只同步操作边沿。同一件网格可以被多名玩家交替绘制，不能共用过渡姿态。 */
public final class ToolMotion {

    static final class Playback {

        ToolAction action;
        int offset;
        boolean settled;
        float[] pose, previous;
        private long started = System.nanoTime();

        void play(ToolAction action, int offset, boolean settled) {
            this.action = action;
            this.offset = offset;
            this.settled = settled;
            started = System.nanoTime();
            if (pose != null) {
                float[] scratch = previous;
                previous = pose;
                pose = scratch;
            }
        }

        // 开页、切视角或短时离开视野都不会暂停、重播动作；新追踪者从完成姿态开始。
        float seconds() {
            return (System.nanoTime() - started) * 1.0e-9f;
        }
    }

    // 玩家生成包和展示帧可能在不同的队列里。只暂存身份与轨道，不持有旧世界或玩家对象。
    private static final class TrackedPlayer {

        final int dimension, entityId;
        final EnumMap<Kind, Playback> tracks = new EnumMap<>(Kind.class);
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

    private final EnumMap<Kind, Playback> local = new EnumMap<>(Kind.class);
    private final Map<UUID, TrackedPlayer> remote = new HashMap<>();
    private int turns;

    public void play(ToolAction action) {
        if (action == ToolAction.PICK) turns = 0;
        // 正转片段为 0 → 90°，反转为 90° → 0；累加的是晶核显示朝向，不回写实例。
        if (action == ToolAction.REVERSE) turns = (turns + 3) % 4;
        int offset = action.kind == Kind.INTERACT ? turns : 0;
        local.computeIfAbsent(action.kind, key -> new Playback()).play(action, offset, false);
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
        tracked(uuid, dimension, id, action.kind).play(action, offset, settled);
    }

    Playback current(EntityPlayer player, Kind kind) {
        if (player == Minecraft.getMinecraft().thePlayer) return local.computeIfAbsent(kind, key -> new Playback());
        return tracked(player.getUniqueID(), player.dimension, player.getEntityId(), kind);
    }

    private Playback tracked(UUID uuid, int dimension, int id, Kind kind) {
        TrackedPlayer player = remote.get(uuid);
        if (player == null || player.dimension != dimension || player.entityId != id) {
            player = new TrackedPlayer(dimension, id);
            remote.put(uuid, player);
        }
        return player.tracks.computeIfAbsent(kind, key -> new Playback());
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
