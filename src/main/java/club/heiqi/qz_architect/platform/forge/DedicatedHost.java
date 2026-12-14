package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.ChatComponentText;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;

import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionChunks;
import club.heiqi.qz_architect.platform.forge.remote.ServerPeer;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;

/** 一个独立服只有一个宿主时钟。连接只持有玩家业务，重连须等旧实例写入和作业收尾完成。 */
public final class DedicatedHost implements AutoCloseable {

    private final Path root, configuration;
    private final UUID worldId;
    private final Map<UUID, Connection> online = new LinkedHashMap<>();
    private final ArrayDeque<Connection> ready = new ArrayDeque<>();
    private final Map<UUID, Connection> retiring = new LinkedHashMap<>();
    private final Map<UUID, Region> building = new LinkedHashMap<>();
    private final JobScheduler scheduler = new JobScheduler();
    private final SnapshotBudget budget;
    private final ForgeJobDriver driver;
    private volatile DedicatedRules rules;

    public DedicatedHost(FMLServerStartingEvent event, Path gameRoot) throws IOException {
        if (!event.getServer().isDedicatedServer()) throw new IllegalArgumentException("需要独立服务器");
        root = event.getServer().worldServers[0].getSaveHandler().getWorldDirectory().toPath()
            .resolve("qz-architect").resolve("players");
        worldId = worldId(root.getParent());
        configuration = gameRoot.resolve("config/qz-architect-server.properties");
        rules = DedicatedRules.load(configuration);
        budget = new SnapshotBudget(scheduler, rules.snapshotMiB * DedicatedRules.MIB);
        ForgeConstructionChunks.capacity(rules.chunkTickets);
        driver = new ForgeJobDriver(scheduler, this::pump, this::save, () -> rules.tickMillis * 1_000_000L);
        FMLCommonHandler.instance().bus().register(this);
        FMLCommonHandler.instance().bus().register(driver);
        MinecraftForge.EVENT_BUS.register(driver);
        event.registerServerCommand(new Manage());
        ServerRuntime.LOG.info("独立服建筑师已就绪，玩家数据目录：{}", root);
    }

    // 世界重建时取得新的分区；同一存档重启继续使用已经核验的投影缓存。
    private static UUID worldId(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve("world.id");
        if (Files.notExists(file)) {
            UUID created = UUID.randomUUID();
            Files.write(file, created.toString().getBytes(StandardCharsets.US_ASCII), StandardOpenOption.CREATE_NEW);
            return created;
        }
        if (Files.size(file) != 36) throw new IOException("建筑师世界标识长度无效");
        try {
            return UUID.fromString(new String(Files.readAllBytes(file), StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("建筑师世界标识无效", invalid);
        }
    }

    @SubscribeEvent
    public void joined(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        EntityPlayerMP player = (EntityPlayerMP) event.player;
        Connection previous = online.get(player.getUniqueID());
        if (previous != null) retire(previous);
        Connection connection = new Connection(player);
        online.put(connection.id, connection);
        ready.addLast(connection);
    }

    @SubscribeEvent
    public void left(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        EntityPlayerMP player = (EntityPlayerMP) event.player;
        Connection current = online.get(player.getUniqueID());
        if (current != null && player.playerNetServerHandler.netManager == current.manager) retire(current);
    }

    private void retire(Connection connection) {
        if (!online.remove(connection.id, connection)) return;
        ready.remove(connection);
        if (connection.runtime == null) return;
        if (connection.peer != null) connection.peer.close();
        connection.runtime.close();
        retiring.put(connection.id, connection);
    }

    private void pump(long deadline) {
        // 为同一时钟下的世界作业留出执行时间，超时的玩家从下轮队首先推进。
        long start = System.nanoTime();
        long intake = start + (deadline - start) / 2;
        Iterator<Connection> it = retiring.values().iterator();
        while (it.hasNext() && System.nanoTime() < intake) {
            Connection previous = it.next();
            if (previous.runtime.drained(intake)) {
                building.remove(previous.id);
                it.remove();
            }
        }
        for (int left = ready.size(); left > 0 && !ready.isEmpty(); left--) {
            long now = System.nanoTime();
            if (now >= intake) break;
            Connection c = ready.removeFirst();
            try {
                if (!c.connected()) retire(c);
                else if (!retiring.containsKey(c.id)) c.advance(now + (intake - now) / left);
            } catch (IOException | RuntimeException error) {
                ServerRuntime.LOG.error("建筑师玩家会话已关闭：" + c.id, error);
                if (c.connected()) c.player().addChatMessage(new ChatComponentText("建筑师会话已关闭，请重新连接"));
                retire(c);
            }
            if (online.get(c.id) == c) ready.addLast(c);
        }
    }

    private void save(WorldServer world) {
        for (Connection c : online.values()) if (c.runtime != null) c.runtime.checkpoint(world);
    }

    @Override
    public void close() {
        FMLCommonHandler.instance().bus().unregister(this);
        FMLCommonHandler.instance().bus().unregister(driver);
        MinecraftForge.EVENT_BUS.unregister(driver);
        for (Connection c : new ArrayList<>(online.values())) retire(c);
        for (Connection c : retiring.values()) c.runtime.shutdown();
        retiring.clear();
        building.clear();
        ForgeConstructionChunks.capacity(Integer.MAX_VALUE);
    }

    final class Connection {
        final UUID id;
        private final NetworkManager manager;
        private ServerRuntime runtime;
        private ServerPeer peer;

        Connection(EntityPlayerMP player) {
            id = player.getUniqueID();
            manager = player.playerNetServerHandler.netManager;
        }

        boolean connected() {
            return online.get(id) == this && manager.isChannelOpen()
                && manager.getNetHandler() instanceof NetHandlerPlayServer
                && id.equals(((NetHandlerPlayServer) manager.getNetHandler()).playerEntity.getUniqueID());
        }

        EntityPlayerMP player() {
            if (!connected()) throw new IllegalArgumentException("玩家已经离线");
            return ((NetHandlerPlayServer) manager.getNetHandler()).playerEntity;
        }

        JobScheduler scheduler() {
            return scheduler;
        }

        SnapshotBudget budget() {
            return budget;
        }

        void advance(long deadline) throws IOException {
            if (runtime == null) {
                runtime = new ServerRuntime(root.resolve(id.toString()), this);
                UUID partition = UUID.nameUUIDFromBytes((worldId + ":" + id).getBytes(StandardCharsets.UTF_8));
                peer = new ServerPeer(player(), partition, runtime, runtime.cards(), runtime::post, () -> rules);
            }
            peer.receive();
            runtime.pump(deadline);
            Region active = building.get(id);
            if (active != null && !runtime.session().constructionBusy(active.instance)) building.remove(id);
            peer.publish();
        }

        void checkPlacement(int count) {
            if (count >= rules.instancesPerPlayer) throw new IllegalArgumentException("已达个人实例数量上限");
        }

        void checkCreative() {
            if (!rules.creative || rules.creativeOperatorsOnly && !player().canCommandSenderUseCommand(2, "qz_architect"))
                throw new IllegalArgumentException("服务器未授予创造施工权限");
        }

        void checkMode(boolean creative) {
            if (creative) checkCreative();
            else if (!rules.survival) throw new IllegalArgumentException("服务器已关闭生存建造");
        }

        void checkBuild(InstanceFacts facts, boolean creative) {
            checkMode(creative);
            if (building.containsKey(id)) throw new IllegalArgumentException("请先完成或停止当前施工");
            if (building.size() >= rules.activeBuilds) throw new IllegalArgumentException("全服施工作业已满");
            Region next = new Region(facts);
            for (Region held : building.values()) {
                if (held.overlaps(next)) throw new IllegalArgumentException("施工区域与进行中的作业重叠");
            }
        }

        void started(InstanceFacts facts) {
            building.put(id, new Region(facts));
        }

        long storageLimit() {
            return rules.storageMiB * DedicatedRules.MIB;
        }

        void beforeCapture() {
            peer.retainCompletedCaptures();
        }

        boolean captureEnabled() {
            return rules.capture;
        }

        void checkCapture(WorldServer world, CaptureRequest request, int active) {
            if (!rules.capture || !request.owner.equals(id) || player().worldObj != world)
                throw new IllegalArgumentException("服务器未允许在当前区域捕获");
            if (active >= rules.capturesPerPlayer) throw new IllegalArgumentException("个人捕获作业已满");
            int count = 0;
            for (Connection c : online.values()) {
                if (c.runtime != null) count += c.runtime.activeCaptures();
            }
            if (count >= rules.activeCaptures) throw new IllegalArgumentException("全服捕获作业已满");
        }
    }

    /** 变换是轴置换与翻转，两端点的逐轴极值即完整包围盒；生存与创造共用写入占用。 */
    private static final class Region {
        final UUID instance;
        final int dimension;
        final long[] min, max;

        Region(InstanceFacts facts) {
            instance = facts.id;
            dimension = facts.dimension;
            min = facts.transform.cell(0, 0, 0);
            max = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
            for (int axis = 0; axis < min.length; axis++) {
                long first = min[axis];
                min[axis] = Math.min(first, max[axis]);
                max[axis] = Math.max(first, max[axis]);
            }
        }

        boolean overlaps(Region other) {
            if (dimension != other.dimension) return false;
            for (int axis = 0; axis < min.length; axis++) {
                if (max[axis] < other.min[axis] || other.max[axis] < min[axis]) return false;
            }
            return true;
        }
    }

    private final class Manage extends CommandBase {
        @Override
        public String getCommandName() {
            return "qz_architect";
        }

        @Override
        public String getCommandUsage(ICommandSender sender) {
            return "/qz_architect reload | status";
        }

        @Override
        public int getRequiredPermissionLevel() {
            return 2;
        }

        @Override
        public void processCommand(ICommandSender sender, String[] args) {
            if (args.length != 1) throw new WrongUsageException(getCommandUsage(sender));
            if ("reload".equals(args[0])) {
                try {
                    DedicatedRules next = DedicatedRules.load(configuration);
                    budget.setLimit(next.snapshotMiB * DedicatedRules.MIB);
                    ForgeConstructionChunks.capacity(next.chunkTickets);
                    rules = next;
                    sender.addChatMessage(new ChatComponentText("建筑师专服配置已更新"));
                } catch (IOException | IllegalArgumentException error) {
                    throw new CommandException("配置未生效：" + error.getMessage());
                }
            } else if ("status".equals(args[0])) {
                sender.addChatMessage(new ChatComponentText("建筑师：在线=" + online.size() + "，施工="
                    + building.size() + "，收尾=" + retiring.size() + "，区块票据=" + ForgeConstructionChunks.allocated()
                    + "/" + rules.chunkTickets + "，" + driver.describe()));
            } else throw new WrongUsageException(getCommandUsage(sender));
        }
    }
}
