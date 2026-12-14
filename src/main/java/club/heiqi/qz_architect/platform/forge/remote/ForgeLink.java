package club.heiqi.qz_architect.platform.forge.remote;

import java.util.ArrayDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetworkManager;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;

/** 每条物理连接独占一个有序双向流。注册事件早于登录，首包也可能早于客户端创建业务会话。 */
public final class ForgeLink {

    private static final String CHANNEL = "qz_architect";
    private static final AttributeKey<ForgeLink> LINK = new AttributeKey<>(CHANNEL + ":link");
    private static final int PART = 24 * 1024;
    private static final int HEADER = 2 * Integer.BYTES;
    // 单整数控制帧：负数归还窗口，零单向终止业务流。
    private static final int CLOSE = 0;
    private static final int WINDOW = 64;
    private static final int PER_TICK = 16;
    private static boolean installed;

    private final NetworkManager manager;
    private final ArrayDeque<byte[]> outbound = new ArrayDeque<>();
    private final ArrayDeque<byte[]> inbound = new ArrayDeque<>();
    private boolean registered;
    private boolean receivedData;
    private String failure;
    private int queuedBytes;
    private int sentOffset;
    private int sentSequence;
    private int inFlight;
    private int unconfirmedTicks;
    private int receivedSequence;
    private int receivedOffset;
    private byte[] assembling;
    private int pendingAck;

    private ForgeLink(NetworkManager manager) {
        this.manager = manager;
    }

    public static synchronized void register() {
        if (installed) return;
        Events events = new Events();
        FMLCommonHandler.instance().bus().register(events);
        NetworkRegistry.INSTANCE.newEventDrivenChannel(CHANNEL).register(events);
        installed = true;
    }

    public static ForgeLink open(NetworkManager manager, EntityPlayerMP player) {
        Side side = player == null ? Side.CLIENT : Side.SERVER;
        if (!accepts(manager, side) || player != null && player.playerNetServerHandler.netManager != manager) {
            throw new IllegalStateException("建筑师通道仅支持当前独立服连接");
        }
        return link(manager);
    }

    private static boolean accepts(NetworkManager manager, Side side) {
        // 内置服务器即使开放局域网，物理侧仍为 CLIENT。远程客户端由独立服先发业务握手。
        return side == FMLCommonHandler.instance().getSide() && !manager.isLocalChannel();
    }

    private static ForgeLink link(NetworkManager manager) {
        Attribute<ForgeLink> slot = manager.channel().attr(LINK);
        ForgeLink current = slot.get();
        if (current != null) return current;
        ForgeLink created = new ForgeLink(manager);
        current = slot.setIfAbsent(created);
        if (current != null) return current;
        manager.channel().closeFuture().addListener(future -> created.close());
        return created;
    }

    public synchronized boolean ready() {
        return registered && failure == null && manager.isChannelOpen();
    }

    /** 成功入队即接管消息数组，调用方不可重新写入。 */
    public synchronized void send(byte[] frame) {
        checkOpen();
        if (frame.length == 0 || frame.length > Wire.LIMIT) {
            throw new IllegalArgumentException("建筑师消息长度越界");
        }
        if (outbound.size() >= 256 || queuedBytes + frame.length > 2 * Wire.LIMIT) {
            throw new RejectedExecutionException("建筑师发送队列已满");
        }
        outbound.add(frame);
        queuedBytes += frame.length;
    }

    public void tick(Consumer<byte[]> receiver) {
        byte[] message;
        while ((message = receive()) != null) {
            receiver.accept(message);
        }
        flush();
    }

    private synchronized void enqueue(ByteBuf payload) {
        if (failure != null) return;
        if (!registered) {
            fail("对端尚未注册建筑师通道");
            return;
        }
        int size = payload.readableBytes();
        if (size == Integer.BYTES) {
            int ack = payload.readInt();
            if (ack == CLOSE) {
                retire("对端已关闭建筑师通道");
                return;
            }
            if (ack > 0 || ack < -inFlight) {
                fail("建筑师分片回执越界");
                return;
            }
            inFlight += ack;
            unconfirmedTicks = 0;
            return;
        }
        if (size <= HEADER || size > HEADER + PART || inbound.size() + pendingAck >= WINDOW) {
            fail("建筑师接收分片超限");
            return;
        }
        byte[] copy = new byte[size];
        payload.readBytes(copy);
        receivedData = true;
        inbound.add(copy);
    }

    // 数据片按序号和剩余字节数连续拼接；只为主线程已消费的分片返还窗口。
    private synchronized byte[] receive() {
        checkOpen();
        while (!inbound.isEmpty() && pendingAck < PER_TICK) {
            ByteBuf part = Unpooled.wrappedBuffer(inbound.remove());
            int sequence = part.readInt();
            int remaining = part.readInt();
            if (sequence != receivedSequence || remaining <= 0 || remaining > Wire.LIMIT
                || part.readableBytes() != Math.min(remaining, PART)
                || assembling != null && assembling.length - receivedOffset != remaining) {
                throw new IllegalStateException("建筑师分片序号或长度不一致");
            }
            if (assembling == null) assembling = new byte[remaining];
            int size = part.readableBytes();
            part.readBytes(assembling, receivedOffset, size);
            receivedOffset += size;
            receivedSequence++;
            pendingAck++;
            if (receivedOffset == assembling.length) {
                byte[] message = assembling;
                assembling = null;
                receivedOffset = 0;
                return message;
            }
        }
        return null;
    }

    private synchronized void flush() {
        checkOpen();
        if (!registered) return;
        if (inFlight > 0 && ++unconfirmedTicks > 600) {
            throw new IllegalStateException("建筑师分片回执超时");
        }
        if (pendingAck > 0 && manager.channel().isWritable()) {
            write(Unpooled.buffer(Integer.BYTES).writeInt(-pendingAck));
            pendingAck = 0;
        }
        for (int i = 0; i < PER_TICK && !outbound.isEmpty() && inFlight < WINDOW; i++) {
            if (!manager.channel().isWritable()) break;
            byte[] message = outbound.element();
            int remaining = message.length - sentOffset;
            int size = Math.min(PART, remaining);
            ByteBuf part = Unpooled.buffer(HEADER + size);
            part.writeInt(sentSequence++);
            part.writeInt(remaining);
            part.writeBytes(message, sentOffset, size);
            write(part);
            inFlight++;
            sentOffset += size;
            if (sentOffset == message.length) {
                queuedBytes -= outbound.remove().length;
                sentOffset = 0;
            }
        }
    }

    private void write(ByteBuf part) {
        // 直接投递到绑定的连接，避免按玩家或当前客户端重新解析到另一条连接。
        ChannelFutureListener completion = future -> {
            if (!future.isSuccess()) fail("建筑师网络发送失败");
        };
        try {
            manager.scheduleOutboundPacket(new FMLProxyPacket(part, CHANNEL), completion);
        } catch (RuntimeException error) {
            throw new IllegalStateException("建筑师网络发送失败", error);
        }
    }

    private void checkOpen() {
        if (failure != null) throw new IllegalStateException(failure);
        if (!manager.isChannelOpen()) throw new IllegalStateException("建筑师网络连接已断开");
    }

    public void close() {
        fail("建筑师通道已关闭");
    }

    private synchronized void fail(String reason) {
        if (failure != null) return;
        retire(reason);
        // 不等下一次 tick，也不向仅注册了通道的局域网房主首发。
        if (!registered || !manager.isChannelOpen()) return;
        if (!receivedData && FMLCommonHandler.instance().getSide() != Side.SERVER) return;
        try {
            write(Unpooled.buffer(Integer.BYTES).writeInt(CLOSE));
        } catch (IllegalStateException ignored) {
            // 物理连接可能同时断开，通知失败也要让宿主完成清理。
        }
    }

    private void retire(String reason) {
        if (failure != null) return;
        failure = reason;
        inbound.clear();
        outbound.clear();
        assembling = null;
    }

    public static final class Events {

        @SubscribeEvent
        public void registration(FMLNetworkEvent.CustomPacketRegistrationEvent<?> event) {
            if (!event.registrations.contains(CHANNEL) || !accepts(event.manager, event.side)) return;
            ForgeLink link = link(event.manager);
            synchronized (link) {
                if ("REGISTER".equals(event.operation)) {
                    link.registered = true;
                } else if ("UNREGISTER".equals(event.operation) && link.registered) {
                    link.retire("对端已注销建筑师通道");
                }
            }
        }

        @SubscribeEvent
        public void client(FMLNetworkEvent.ClientCustomPacketEvent event) {
            packet(event);
        }

        @SubscribeEvent
        public void server(FMLNetworkEvent.ServerCustomPacketEvent event) {
            packet(event);
        }

        private void packet(FMLNetworkEvent.CustomPacketEvent<?> event) {
            if (!accepts(event.manager, event.side()) || event.packet.getOrigin() != event.manager) return;
            link(event.manager).enqueue(event.packet.payload());
        }
    }
}
