package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.IWorldAccess;
import net.minecraft.world.World;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.ChunkEvent;

import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Changes;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/** 按世界订阅方块和区块变化。服务端聚合成复核窗口，客户端选区只需判定相交。 */
public final class SiteWatch implements AutoCloseable, IWorldAccess {

    @FunctionalInterface
    public interface RangeListener {
        void changed(int x, int y, int z, int ex, int ey, int ez);
    }

    private final World world;
    private final RangeListener listener;
    private final Inbox inbox = new Inbox();
    final Changes changes = inbox;
    private boolean closed;

    SiteWatch(World world) {
        this(world, null);
    }

    public SiteWatch(World world, RangeListener listener) {
        this.world = world;
        this.listener = listener != null ? listener : inbox::recordRange;
        world.addWorldAccess(this);
        MinecraftForge.EVENT_BUS.register(this);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        world.removeWorldAccess(this);
        MinecraftForge.EVENT_BUS.unregister(this);
        inbox.drain();
    }

    @SubscribeEvent
    public void loaded(ChunkEvent.Load event) {
        changed(event);
    }

    @SubscribeEvent
    public void unloaded(ChunkEvent.Unload event) {
        changed(event);
    }

    @SubscribeEvent
    public void noteChanged(net.minecraftforge.event.world.NoteBlockEvent.Change event) {
        if (event.world == world) markBlockForUpdate(event.x, event.y, event.z);
    }

    private void changed(ChunkEvent event) {
        if (event.world != world) return;
        int x = event.getChunk().xPosition << 4;
        int z = event.getChunk().zPosition << 4;
        listener.changed(x, Integer.MIN_VALUE, z, x + 15, Integer.MAX_VALUE, z + 15);
    }

    @Override
    public void markBlockForUpdate(int x, int y, int z) {
        listener.changed(x, y, z, x, y, z);
    }

    @Override
    public void markBlockForRenderUpdate(int x, int y, int z) {
        listener.changed(x, y, z, x, y, z);
    }

    @Override
    public void markBlockRangeForRenderUpdate(int x, int y, int z, int ex, int ey, int ez) {
        listener.changed(Math.min(x, ex), Math.min(y, ey), Math.min(z, ez),
            Math.max(x, ex), Math.max(y, ey), Math.max(z, ez));
    }

    private static final class Inbox implements Changes {

        private Batch pending;

        synchronized void recordRange(int x, int y, int z, int ex, int ey, int ez) {
            if (pending == null) pending = new Batch();
            pending.add(x, y, z, ex, ey, ez);
        }

        @Override
        public synchronized Predicate<Cell> drain() {
            Batch snapshot = pending;
            pending = null;
            return snapshot;
        }
    }

    private static final class Batch implements Predicate<Cell> {

        private static final int MAX_CELLS = 4096;
        private static final int MAX_CHUNKS = 256;
        private static final int MAX_RANGES = 32;
        private final Set<Cell> cells = new HashSet<>();
        private final Map<ChunkCoordIntPair, Bounds> chunks = new HashMap<>();
        private final ArrayList<Bounds> ranges = new ArrayList<>();

        void add(int x, int y, int z, int ex, int ey, int ez) {
            // 高频渲染通知按格去重，容量用尽后才将新格并入所在区块的局部包围盒。
            if (x == ex && y == ey && z == ez) {
                Cell cell = new Cell(x, y, z);
                if (cells.size() < MAX_CELLS) {
                    cells.add(cell);
                    return;
                }
                if (cells.contains(cell)) return;
            }
            if ((x >> 4) == (ex >> 4) && (z >> 4) == (ez >> 4)) {
                ChunkCoordIntPair key = new ChunkCoordIntPair(x >> 4, z >> 4);
                Bounds bounds = chunks.get(key);
                if (bounds == null && chunks.size() < MAX_CHUNKS) {
                    bounds = new Bounds();
                    chunks.put(key, bounds);
                }
                if (bounds != null) {
                    bounds.include(x, y, z, ex, ey, ez);
                    return;
                }
            }
            // 跨区块通知不展开；超额范围并入末项，保守扩大复核范围而不丢失变化。
            if (ranges.size() < MAX_RANGES) ranges.add(new Bounds());
            ranges.get(ranges.size() - 1).include(x, y, z, ex, ey, ez);
        }

        @Override
        public boolean test(Cell cell) {
            if (cells.contains(cell)) return true;
            if (!chunks.isEmpty()) {
                Bounds local = chunks.get(new ChunkCoordIntPair((int) (cell.x >> 4), (int) (cell.z >> 4)));
                if (local != null && local.contains(cell)) return true;
            }
            for (Bounds range : ranges) {
                if (range.contains(cell)) return true;
            }
            return false;
        }
    }

    private static final class Bounds {

        private int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        private int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        void include(int x, int y, int z, int ex, int ey, int ez) {
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, ex);
            maxY = Math.max(maxY, ey);
            maxZ = Math.max(maxZ, ez);
        }

        boolean contains(Cell cell) {
            return cell.x >= minX && cell.x <= maxX && cell.y >= minY && cell.y <= maxY
                && cell.z >= minZ && cell.z <= maxZ;
        }
    }

    @Override public void playSound(String name, double x, double y, double z, float volume, float pitch) {}
    @Override public void playSoundToNearExcept(EntityPlayer player, String name, double x, double y, double z, float volume, float pitch) {}
    @Override public void spawnParticle(String name, double x, double y, double z, double dx, double dy, double dz) {}
    @Override public void playRecord(String name, int x, int y, int z) {}
    @Override public void broadcastSound(int sound, int x, int y, int z, int data) {}
    @Override public void playAuxSFX(EntityPlayer player, int effect, int x, int y, int z, int data) {}
    @Override public void destroyBlockPartially(int breaker, int x, int y, int z, int progress) {}
    @Override public void onStaticEntitiesChanged() {}
    @Override public void onEntityCreate(Entity entity) {}
    @Override public void onEntityDestroy(Entity entity) {}
}
