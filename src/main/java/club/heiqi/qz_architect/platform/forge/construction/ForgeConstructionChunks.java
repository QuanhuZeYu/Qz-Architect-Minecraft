package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import club.heiqi.qz_architect.core.construction.ConstructionFailure;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.common.ForgeChunkManager.Ticket;

/** 宿主线程管理动作期间的区块占用；票据按运行周期释放，加载配额由 Forge 服务器配置维护。 */
public final class ForgeConstructionChunks implements AutoCloseable {

    private static Object mod;
    private static int allocated;
    private static int capacity = Integer.MAX_VALUE;
    // 每区块仅首个主动载入者承担退场责任，最多与当前持有的票据数相同。
    private static final java.util.Set<Ticket> loadedHere = java.util.Collections.newSetFromMap(
        new java.util.IdentityHashMap<Ticket, Boolean>());

    /** 专服线程在开服、重载和停服时更新全服限额；已发出的票据仍由原用途归还。 */
    public static void capacity(int count) {
        capacity = count;
    }

    public static int allocated() {
        return allocated;
    }

    private final Thread host = Thread.currentThread();
    private final WorldServer world;
    private final java.util.Map<ChunkCoordIntPair, Ticket> tickets = new java.util.HashMap<>();

    public static void initialize(Object instance) {
        mod = instance;
        ForgeChunkManager.setForcedChunkLoadingCallback(instance, (tickets, loadedWorld) -> {
            // 加载占用是本次运行资源；重启后业务作业按需重新申请。
            for (Ticket saved : tickets) ForgeChunkManager.releaseTicket(saved);
        });
    }

    public ForgeConstructionChunks(WorldServer world) {
        this.world = world;
    }

    private void requireHost() {
        if (Thread.currentThread() != host) throw new ConstructionFailure("建造区块占用必须在服务器宿主线程");
    }

    public boolean holds(int x, int z) {
        requireHost();
        return tickets.containsKey(new ChunkCoordIntPair(x >> 4, z >> 4));
    }

    /** 宿主配置或有界占用能力不足；调用方作为预期能力缺口反馈。 */
    public static class CapacityGap extends IOException {

        private static final long serialVersionUID = 1L;

        public CapacityGap(String message) {
            super(message);
        }
    }

    /** 区块加载返回后仍可能尚未就绪；作业日志按类型汇总此类高频缺口。 */
    static final class ChunkNotReadyException extends CapacityGap {

        private static final long serialVersionUID = 1L;

        ChunkNotReadyException(ChunkCoordIntPair chunk) {
            super("动作区块尚未就绪 chunk=" + chunk.chunkXPos + "," + chunk.chunkZPos);
        }
    }

    public void acquire(int x, int z) throws IOException {
        acquire(new ChunkCoordIntPair(x >> 4, z >> 4), false);
    }

    private void acquire(ChunkCoordIntPair chunk, boolean active) throws IOException {
        requireHost();
        if (tickets.containsKey(chunk)) return;
        if (tickets.size() >= 64) throw new CapacityGap("安装组区块占用超限");
        if (allocated >= capacity) throw new CapacityGap("建筑师全服区块票据额度已满");
        if (mod == null) throw new ConstructionFailure("建造区块加载回调尚未注册");
        Ticket ticket = ForgeChunkManager.requestTicket(mod, world, ForgeChunkManager.Type.NORMAL);
        if (ticket == null) throw new CapacityGap("Forge 未提供建造区块票据，请检查服务器区块加载配置");
        tickets.put(chunk, ticket);
        allocated++;
        try {
            ForgeChunkManager.forceChunk(ticket, chunk);
            if (!ticket.getChunkList()
                .contains(chunk)) throw new IOException("Forge 未保留动作所需区块占用");
            // Forge 票据只防卸载。GTNH 在普通世界查询时可能返回占位空气，主动窗口必须显式载入。
            int x = chunk.chunkXPos;
            int z = chunk.chunkZPos;
            boolean load = active && !world.theChunkProviderServer.chunkExists(x, z);
            Chunk loaded = load ? world.theChunkProviderServer.loadChunk(x, z) : world.getChunkFromChunkCoords(x, z);
            if (loaded == null || loaded instanceof EmptyChunk || !loaded.isChunkLoaded
                || !loaded.isAtLocation(x, z) || !world.getChunkProvider().chunkExists(x, z)) {
                throw new ChunkNotReadyException(chunk);
            }
            if (load) loadedHere.add(ticket);
        } catch (IOException | RuntimeException failure) {
            try {
                close();
            } catch (RuntimeException cleanup) {
                cleanup.addSuppressed(failure);
                throw new ConstructionFailure("区块申请失败后无法释放占用", cleanup);
            }
            throw failure;
        }
    }

    // 同世界的复核、施工或捕获可能借用同一块。仅最后一个本模组持有者负责通知宿主退场。
    private void released(ChunkCoordIntPair chunk, Ticket ticket) {
        allocated--;
        if (!loadedHere.remove(ticket)) return;
        java.util.Set<Ticket> remaining = world.getPersistentChunks().get(chunk);
        for (Ticket other : remaining) {
            if (ticket.getModId().equals(other.getModId())) {
                loadedHere.add(other);
                return;
            }
        }
        int x = chunk.chunkXPos;
        int z = chunk.chunkZPos;
        if (remaining.isEmpty() && !world.getPlayerManager().func_152621_a(x, z)) {
            world.theChunkProviderServer.unloadChunksIfNotNearSpawn(x, z);
        }
    }

    private java.util.Set<ChunkCoordIntPair> requested = java.util.Collections.emptySet();
    private final java.util.ArrayDeque<ChunkCoordIntPair> releasing = new java.util.ArrayDeque<>(),
        loading = new java.util.ArrayDeque<>();

    /** 稀疏区域并集最多保留64区块；释放、申请和加载均在单次宿主截止时间内续进。 */
    public boolean retainRegions(java.util.List<int[]> regions, long deadline) throws IOException {
        requireHost();
        java.util.Set<ChunkCoordIntPair> wanted = new java.util.LinkedHashSet<>();
        if (regions.size() > 64) throw new CapacityGap("区块占用区域数量超限");
        for (int[] region : regions) {
            if (region.length != 4) throw new ConstructionFailure("区块区域参数无效");
            long width = (long) region[2] - region[0] + 1, depth = (long) region[3] - region[1] + 1;
            if (width <= 0 || depth <= 0 || width > 64 || depth > 64 || width * depth > 64)
                throw new CapacityGap("区块占用区域超过有界上限");
            for (long x = region[0]; x <= region[2]; x++) for (long z = region[1]; z <= region[3]; z++) {
                wanted.add(new ChunkCoordIntPair((int) x, (int) z));
                if (wanted.size() > 64) throw new CapacityGap("安装组区块占用超限");
            }
        }
        if (!wanted.equals(requested)) {
            requested = wanted;
            releasing.clear();
            loading.clear();
            for (ChunkCoordIntPair held : tickets.keySet()) if (!wanted.contains(held)) releasing.addLast(held);
            for (ChunkCoordIntPair needed : wanted) if (!tickets.containsKey(needed)) loading.addLast(needed);
        }
        while (!releasing.isEmpty()) {
            if (System.nanoTime() >= deadline) return false;
            ChunkCoordIntPair at = releasing.peekFirst();
            Ticket ticket = tickets.get(at);
            if (ticket != null) {
                try { ForgeChunkManager.releaseTicket(ticket); }
                catch (RuntimeException failure) { throw new ConstructionFailure("切换施工区域时无法释放区块占用", failure); }
                tickets.remove(at);
                released(at, ticket);
            }
            releasing.removeFirst();
        }
        while (!loading.isEmpty()) {
            if (System.nanoTime() >= deadline) return false;
            ChunkCoordIntPair at = loading.peekFirst();
            acquire(at, true);
            loading.removeFirst();
            // 区块生成是不可切分的宿主调用。超时则保留已就绪的窗口，下轮重验权限后才消费动作。
            if (System.nanoTime() >= deadline) return false;
        }
        return true;
    }

    public void retainChunks(int minX, int minZ, int maxX, int maxZ) throws IOException {
        retainRegions(java.util.Collections.singletonList(new int[] { minX, minZ, maxX, maxZ }), Long.MAX_VALUE);
    }

    @Override
    public void close() {
        requireHost();
        RuntimeException failed = null;
        java.util.Iterator<java.util.Map.Entry<ChunkCoordIntPair, Ticket>> iterator = tickets.entrySet().iterator();
        while (iterator.hasNext()) {
            java.util.Map.Entry<ChunkCoordIntPair, Ticket> entry = iterator.next();
            ChunkCoordIntPair chunk = entry.getKey();
            Ticket ticket = entry.getValue();
            try {
                ForgeChunkManager.releaseTicket(ticket);
                iterator.remove();
                released(chunk, ticket);
            } catch (RuntimeException e) {
                if (failed == null) failed = e;
                else failed.addSuppressed(e);
            }
        }
        requested = java.util.Collections.emptySet();
        releasing.clear();
        loading.clear();
        if (failed != null) throw new ConstructionFailure("施工区块资源释放失败", failed);
    }
}
