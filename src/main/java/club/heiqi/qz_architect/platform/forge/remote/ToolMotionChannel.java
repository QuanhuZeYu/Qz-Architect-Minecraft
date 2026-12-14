package club.heiqi.qz_architect.platform.forge.remote;

import java.util.EnumMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.qz_architect.platform.forge.ToolItem;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.util.AttributeKey;

/** 可丢弃的展示帧。独立协商，不占用 ForgeLink 业务流的序号、窗口或队列。 */
public final class ToolMotionChannel {

    private static final String CHANNEL = "qza_motion_v1";
    private static final AttributeKey<ToolMotionChannel> LINK = new AttributeKey<>(CHANNEL + ":link");
    private static final int REQUEST = 2;
    private static final int UPDATE = 2 * Integer.BYTES + 2 * Long.BYTES + REQUEST + 1;
    private static boolean installed;

    // 网络线程只覆盖最新帧；末姿态由服务端主线程独占，随连接释放。
    private final AtomicReference<Motion> pending = new AtomicReference<>();
    private final EnumMap<Kind, Motion> poses = new EnumMap<>(Kind.class);
    private int dimension;

    private ToolMotionChannel() {}

    public static synchronized void register() {
        if (installed) return;
        Events events = new Events();
        FMLCommonHandler.instance().bus().register(events);
        MinecraftForge.EVENT_BUS.register(events);
        NetworkRegistry.INSTANCE.newEventDrivenChannel(CHANNEL).register(events);
        installed = true;
    }

    private static ToolMotionChannel link(NetworkManager manager) {
        if (manager == null || !manager.isChannelOpen()) return null;
        return manager.channel().attr(LINK).get();
    }

    public static void send(NetworkManager manager, ToolAction action, int turns) {
        if (link(manager) == null || !valid(action, turns)) return;
        write(manager, Unpooled.buffer(REQUEST).writeByte(action.wireId).writeByte(turns));
    }

    private static boolean valid(ToolAction action, int turns) {
        return action != null && turns >= 0 && turns <= 3 && (turns == 0 || action.kind == Kind.INTERACT);
    }

    private static void write(NetworkManager manager, ByteBuf payload) {
        try {
            manager.scheduleOutboundPacket(new FMLProxyPacket(payload, CHANNEL));
        } catch (RuntimeException ignored) {
            // 断线时丢弃展示帧，不影响当前操作或业务连接。
        }
    }

    private static final class Motion {

        final ToolAction action;
        final int turns;

        Motion(ToolAction action, int turns) {
            this.action = action;
            this.turns = turns;
        }

        void deliver(EntityPlayerMP source, EntityPlayer viewer, boolean settled) {
            if (!(viewer instanceof EntityPlayerMP) || viewer == source || viewer.worldObj != source.worldObj) return;
            NetworkManager manager = connection((EntityPlayerMP) viewer);
            if (link(manager) == null || !manager.channel().isWritable()) return;
            UUID id = source.getUniqueID();
            ByteBuf frame = Unpooled.buffer(UPDATE);
            frame.writeInt(source.dimension).writeInt(source.getEntityId());
            frame.writeLong(id.getMostSignificantBits()).writeLong(id.getLeastSignificantBits());
            frame.writeByte(action.wireId).writeByte(turns).writeBoolean(settled);
            write(manager, frame);
        }
    }

    private void publish(EntityPlayerMP source, Motion motion) {
        poses.put(motion.action.kind, motion);
        WorldServer world = (WorldServer) source.worldObj;
        for (EntityPlayer viewer : world.getEntityTracker().getTrackingPlayers(source)) {
            motion.deliver(source, viewer, false);
        }
    }

    private void tick(EntityPlayerMP source) {
        if (source.dimension != dimension) {
            poses.clear();
            dimension = source.dimension;
        }
        Motion interaction = poses.get(Kind.INTERACT);
        boolean hidden = interaction != null && interaction.action == ToolAction.HIDE;
        if (!hidden && pending.get() == null) return;
        Motion motion = pending.getAndSet(null);
        ItemStack held = source.getHeldItem();
        Kind kind = held != null && held.getItem() instanceof ToolItem ? ((ToolItem) held.getItem()).kind : null;
        // 换手后松键可能没有恢复帧，不能把按住隐藏留给之后的追踪者。
        if (hidden && kind != Kind.INTERACT) {
            publish(source, new Motion(ToolAction.SHOW, interaction.turns));
        }
        if (motion != null && kind == motion.action.kind) publish(source, motion);
    }

    private static NetworkManager connection(EntityPlayerMP player) {
        if (player.playerNetServerHandler == null || player.playerNetServerHandler.playerEntity != player) return null;
        return player.playerNetServerHandler.netManager;
    }

    public static final class Events {

        @SubscribeEvent
        public void registration(FMLNetworkEvent.CustomPacketRegistrationEvent<?> event) {
            if (!event.registrations.contains(CHANNEL) || event.manager.isLocalChannel()
                || event.side != FMLCommonHandler.instance().getSide()) return;
            if ("REGISTER".equals(event.operation)) {
                event.manager.channel().attr(LINK).setIfAbsent(new ToolMotionChannel());
            } else if ("UNREGISTER".equals(event.operation)) {
                event.manager.channel().attr(LINK).set(null);
            }
        }

        @SubscribeEvent
        public void server(FMLNetworkEvent.ServerCustomPacketEvent event) {
            ToolMotionChannel link = link(event.manager);
            if (link == null || event.packet.getOrigin() != event.manager) return;
            ByteBuf frame = event.packet.payload();
            if (frame.readableBytes() != REQUEST) return;
            ToolAction action = ToolAction.decode(frame.readUnsignedByte());
            int turns = frame.readUnsignedByte();
            if (valid(action, turns)) link.pending.set(new Motion(action, turns));
        }

        @SubscribeEvent
        public void client(FMLNetworkEvent.ClientCustomPacketEvent event) {
            if (link(event.manager) == null || event.packet.getOrigin() != event.manager) return;
            ByteBuf frame = event.packet.payload();
            if (frame.readableBytes() != UPDATE) return;
            int dimension = frame.readInt();
            int entityId = frame.readInt();
            UUID player = new UUID(frame.readLong(), frame.readLong());
            ToolAction action = ToolAction.decode(frame.readUnsignedByte());
            int turns = frame.readUnsignedByte();
            int settled = frame.readUnsignedByte();
            if (!valid(action, turns) || settled > 1) return;
            QzArchitect.proxy.toolMotion(event.manager, dimension, entityId, player, action, turns, settled == 1);
        }

        @SubscribeEvent
        public void serverTick(TickEvent.ServerTickEvent event) {
            // 玩家更新受移动包驱动，以服务器节拍为准，每条连接只处理最新一次请求。
            if (event.phase != TickEvent.Phase.END || FMLCommonHandler.instance().getSide() != Side.SERVER) return;
            MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
            for (EntityPlayerMP player : server.getConfigurationManager().playerEntityList) {
                ToolMotionChannel link = link(connection(player));
                if (link != null) link.tick(player);
            }
        }

        @SubscribeEvent
        public void tracking(PlayerEvent.StartTracking event) {
            if (!(event.target instanceof EntityPlayerMP)) return;
            EntityPlayerMP source = (EntityPlayerMP) event.target;
            ToolMotionChannel link = link(connection(source));
            if (link == null || source.dimension != link.dimension) return;
            for (Motion pose : link.poses.values()) {
                pose.deliver(source, event.entityPlayer, true);
            }
        }
    }
}
