package club.heiqi.qz_architect.platform.forge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.SnapshotBatch;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionChunks;
import club.heiqi.qz_architect.platform.forge.construction.ForgeVehicleHosts;
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.binary.ValueCodec;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;

/**
 * 服务器宿主线程读取现场，向后台交接身份、数值和原始字节；活跃平台对象留在宿主。
 * 选区相对 16³ 单元合批，存储页独立；时间或字节额度不足时交出已有短段，宿主保留游标和有票据的区块窗口。
 */
public final class ForgeCaptureSource implements CaptureJob.Source {

    public interface BlockSnapshot {
        /** 同一族载体交付同一个固定工厂，一次捕获内共用一份关系调查。 */
        default ConnectionFactory connections() { return null; }
        default String machine(TileEntity tile) throws IOException { return null; }
        /** 所属本地库存形状；代理/虚拟库存由内容提供者裁决，读取不得触发远端访问。负一表示无本地库存。 */
        default int inventorySlots(TileEntity tile) throws IOException {
            return tile instanceof net.minecraft.inventory.IInventory ? ((net.minecraft.inventory.IInventory) tile).getSizeInventory() : -1;
        }
        default club.heiqi.qz_architect.core.content.SemanticValue relations(Chunk chunk, Block block, int metadata, int x, int y, int z, CaptureRequest request) { return null; }
        /** 宿主线程只读已持有位置，返回命名空间属性树；不得写世界、加载邻区块或保留平台对象，余量不足须抛空间异常。 */
        default SemanticValue observations(Chunk chunk, Block block, int metadata, int x, int y, int z, CaptureRequest request, long maximumBytes) throws IOException { return null; }
    }

    public interface ConnectionFactory {
        Connections open(WorldServer world, CaptureRequest request);
    }

    public interface Connections extends AutoCloseable {
        /** 未就绪时保留当前格位；不得改变现场或持有本格的原生对象。 */
        boolean ready(TileEntity tile, NBTTagCompound source, long deadline, long availableBytes) throws IOException;

        /** 只处理本格来源副本，在普通、创造与正式内容分流前统一去除外部地址。 */
        SemanticValue capture(TileEntity tile, NBTTagCompound source, SemanticValue observations) throws IOException;

        /** 本格成功进入批次后核销；序列化或额度让出重试时不得重复计入。 */
        default void accepted() throws IOException {}

        /** 所有方块交付后核对实际收集的连接，证据变化时中止本次发布。 */
        default void verify() throws IOException {}

        @Override void close();
    }

    private final java.util.Map<ConnectionFactory, Connections> surveys = new java.util.IdentityHashMap<>();
    private static final club.heiqi.qz_architect.core.content.ContentRegistry<BlockSnapshot> SNAPSHOTS = new club.heiqi.qz_architect.core.content.ContentRegistry<>("capture:block-snapshot");
    public static void registerSnapshot(String identity, String provider, String replaces, BlockSnapshot snapshot) { SNAPSHOTS.register(identity, provider, replaces, snapshot); }
    private final WorldServer world;
    private final DedicatedAccess access;
    private final CaptureRequest request;
    private ContentRegistry<BlockSnapshot> snapshots;
    private final ForgeVehicleHosts.Snapshot vehicleHosts;
    private static final long MAX_OBSERVATION_BYTES = 64L * 1024;
    private static final int UNIT_SIZE = club.heiqi.qz_architect.core.capture.CaptureProgress.UNIT_SIZE;
    private static final int UNIT_PAGES = UNIT_SIZE / BodyWriter.PAGE_SIZE;
    private final ForgeConstructionChunks chunks;
    private final Chunk[] window = new Chunk[4];
    private int windowX, windowZ;
    private boolean windowOpen;
    private long ux, uy, uz, px, py, pz, collected;
    private long chunkLoads, loadNanos, maxLoadNanos, units, startedUnits;
    private int cursor;
    private boolean finished, blocksFinished;
    private volatile boolean closed;
    private int entityChunkX, entityChunkZ, entitySection;
    private final EntityIdScan entityIds = new EntityIdScan();
    private long entitySequence;

    public ForgeCaptureSource(WorldServer world, CaptureRequest request) {
        this(world, request, null, () -> false);
    }

    public ForgeCaptureSource(WorldServer world, CaptureRequest request, UUID actor, BooleanSupplier authorized) {
        this.world = world;
        this.request = request;
        access = new DedicatedAccess(world, actor, DedicatedAccess.Use.CAPTURE, authorized);
        snapshots = SNAPSHOTS.snapshot();
        vehicleHosts = ForgeVehicleHosts.snapshot();
        chunks = new ForgeConstructionChunks(world);
        entityChunkX = Math.toIntExact(request.minX) >> 4;
        entityChunkZ = Math.toIntExact(request.minZ) >> 4;
    }

    @Override
    public SnapshotBatch collect(long deadline, long availableBytes) throws IOException {
        if (finished) return null;
        if (blocksFinished) return collectEntities(deadline, availableBytes);
        int minX = Math.toIntExact(request.minX + ux * UNIT_SIZE) >> 4;
        int minZ = Math.toIntExact(request.minZ + uz * UNIT_SIZE) >> 4;
        openWindow(minX, minZ);
        long unitX = ux, unitY = uy, unitZ = uz, occupied = 128;
        ArrayList<Batch> parts = new ArrayList<>(UNIT_PAGES * UNIT_PAGES * UNIT_PAGES);
        while (!blocksFinished && ux == unitX && uy == unitY && uz == unitZ && System.nanoTime() < deadline) {
            startedUnits = Math.max(startedUnits, units + 1);
            Batch part;
            try {
                part = collectPage(deadline, availableBytes - occupied);
            } catch (CaptureJob.SnapshotSpaceException space) {
                if (parts.isEmpty()) throw space;
                break;
            }
            if (part == null) break;
            parts.add(part);
            occupied += part.occupiedBytes();
            if (cursor != part.pageCells) break;
            cursor = 0;
            advancePage();
        }
        if (blocksFinished) {
            for (Connections survey : surveys.values()) survey.verify();
        }
        return parts.isEmpty() ? null : new UnitBatch(parts.toArray(new Batch[0]), occupied, units);
    }

    private Batch collectPage(long deadline, long availableBytes) throws IOException {
        int ny = (int) Math.min(BodyWriter.PAGE_SIZE, request.sizeY() - py * BodyWriter.PAGE_SIZE);
        int nz = (int) Math.min(BodyWriter.PAGE_SIZE, request.sizeZ() - pz * BodyWriter.PAGE_SIZE);
        int total = BodyWriter.cellCount(px, py, pz, request.sizeX(), request.sizeY(), request.sizeZ());
        int start = cursor;
        // null 分节代表全空气；isEmpty() 分节仍可能含 metadata，按实际存储逐格读取。
        if (emptyPage(deadline)) {
            ModContainer mod = Loader.instance()
                .getIndexedModList()
                .get("minecraft");
            String version = mod == null ? "unknown" : mod.getVersion();
            long bytes = 256L + version.length() * 2L;
            if (bytes > availableBytes) throw tooLarge(
                Math.toIntExact(request.minX + px * BodyWriter.PAGE_SIZE),
                Math.toIntExact(request.minY + py * BodyWriter.PAGE_SIZE),
                Math.toIntExact(request.minZ + pz * BodyWriter.PAGE_SIZE),
                availableBytes);
            collected = Math.addExact(collected, total - cursor);
            cursor = total;
            return new Batch(px, py, pz, start, total, ny, nz, version, bytes);
        }
        ArrayList<Cell> cells = new ArrayList<>();
        long occupied = 128;
        Chunk chunk = null;
        java.util.Map<Block, String[]> identities = new java.util.IdentityHashMap<>();
        while (cursor < total && System.nanoTime() < deadline) {
            int x = Math.toIntExact(request.minX + px * BodyWriter.PAGE_SIZE + cursor / (ny * nz));
            int y = Math.toIntExact(request.minY + py * BodyWriter.PAGE_SIZE + (cursor / nz) % ny);
            int z = Math.toIntExact(request.minZ + pz * BodyWriter.PAGE_SIZE + cursor % nz);
            access.require(x, y, z);
            // 按当前格位加载区块，加载后重查软预算；窗口最多覆盖当前单元的四个水平区块。
            if (chunk == null || chunk.xPosition != (x >> 4) || chunk.zPosition != (z >> 4)) {
                chunk = chunk(x >> 4, z >> 4);
                if (System.nanoTime() >= deadline) break;
            }
            // 使用 MC 分节存储入口，保留 EndlessIDs 等宿主扩展的 ID 与 metadata 位宽。
            ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();
            ExtendedBlockStorage section = y >= 0 && (y >> 4) < sections.length ? sections[y >> 4] : null;
            Block block = section == null ? Blocks.air : section.getBlockByExtId(x & 15, y & 15, z & 15);
            String[] info = identities.get(block);
            if (info == null) {
                String name = (String) Block.blockRegistry.getNameForObject(block);
                if (name == null) throw new IOException("方块没有注册身份：" + x + "," + y + "," + z);
                ModContainer mod = Loader.instance()
                    .getIndexedModList()
                    .get(name.substring(0, name.indexOf(':')));
                info = new String[] { name, mod == null ? "unknown" : mod.getVersion(), block.getClass()
                    .getName() };
                identities.put(block, info);
            }
            String identity = info[0], version = info[1], implementation = info[2];
            int metadata = section == null ? 0 : section.getExtBlockMetadata(x & 15, y & 15, z & 15);
            // 含 TE 的方块通过世界入口处理待安装 TE，普通方块直接使用分节数据。
            TileEntity tile = block.hasTileEntity(metadata) ? world.getTileEntity(x, y, z) : null;
            BlockSnapshot snapshot = snapshots.find(identity);
            String machine = snapshot == null ? null : snapshot.machine(tile);
            // 逐格保守计入 Cell、集合引用与共享身份字符串；实现身份按 8 字节引用、32 字节字符串结构及 UTF-16 正文计费。
            // 观测引用计入固定成本，观测值树按memoryBytes计入；NBT另计复制与序列化缓冲余量。
            club.heiqi.qz_architect.core.content.SemanticValue relations = snapshot == null ? null : snapshot.relations(chunk, block, metadata, x, y, z, request);
            int inventorySlots = snapshot == null
                ? (tile instanceof net.minecraft.inventory.IInventory ? ((net.minecraft.inventory.IInventory) tile).getSizeInventory() : -1)
                : snapshot.inventorySlots(tile);
            long base = 216L + identity.length() * 2L
                + version.length() * 2L
                + implementation.length() * 2L
                + (machine == null ? 0 : machine.length() * 2L)
                + (relations == null ? 0 : relations.memoryBytes());
            if (base > availableBytes - occupied) {
                if (!cells.isEmpty()) break;
                throw tooLarge(x, y, z, availableBytes);
            }
            SemanticValue observations;
            try {
                long maximum = Math.min(MAX_OBSERVATION_BYTES, availableBytes - occupied - base);
                observations = snapshot == null ? null : snapshot.observations(chunk, block, metadata, x, y, z, request, maximum);
                base = Math.addExact(base, observationBytes(observations, maximum));
            } catch (CaptureJob.SnapshotSpaceException space) {
                if (!cells.isEmpty()) break;
                throw tooLarge(x, y, z, availableBytes);
            }
            byte[] nbt = null;
            if (tile != null) {
                NBTTagCompound tag = new NBTTagCompound();
                tile.writeToNBT(tag);
                ConnectionFactory factory = snapshot == null ? null : snapshot.connections();
                Connections survey = factory == null ? null : surveys.computeIfAbsent(factory, key -> key.open(world, request));
                LimitedBytes bytes;
                try {
                    if (survey != null) {
                        if (!survey.ready(tile, tag, deadline, availableBytes - occupied - base)) break;
                        SemanticValue next = survey.capture(tile, tag, observations);
                        if (next != observations) {
                            if (observations != null) base -= observations.memoryBytes();
                            base += observationBytes(next, Math.min(MAX_OBSERVATION_BYTES, availableBytes - occupied - base));
                            observations = next;
                        }
                    }
                    int maximum = (int) Math.min(ValueCodec.MAX_BYTES / 2, (availableBytes - occupied - base) / 4);
                    bytes = new LimitedBytes(maximum);
                    CompressedStreamTools.write(tag, new DataOutputStream(bytes));
                } catch (CaptureJob.SnapshotSpaceException e) {
                    if (!cells.isEmpty()) break;
                    throw tooLarge(x, y, z, availableBytes);
                }
                nbt = bytes.bytes();
                if (survey != null) survey.accepted();
            }
            occupied += base + (nbt == null ? 0 : nbt.length * 4L);
            cells.add(
                new Cell(
                    identity,
                    metadata,
                    nbt,
                    version,
                    x - (long) request.minX,
                    y - (long) request.minY,
                    z - (long) request.minZ,
                    machine,
                    implementation,
                    inventorySlots,
                    relations,
                    observations));
            cursor++;
            collected = Math.incrementExact(collected);
        }
        if (cells.isEmpty()) return null;
        Batch batch = new Batch(px, py, pz, start, total, cells.toArray(new Cell[0]), occupied);

        return batch;
    }

    private static long observationBytes(SemanticValue observations, long maximumBytes) throws IOException {
        if (observations == null) return 0;
        if (observations.type != SemanticValue.Type.PROPERTIES) throw new IOException("方块观测事实必须是命名空间属性树");
        for (String key : observations.propertyValues().keySet())
            if (!key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw new IOException("方块观测事实缺少合法命名空间：" + key);
        long bytes = observations.memoryBytes();
        if (bytes > maximumBytes) throw new CaptureJob.SnapshotSpaceException("方块观测事实超过64KiB或当前快照余量");
        return bytes;
    }

    private boolean emptyPage(long deadline) throws IOException {
        int minX = Math.toIntExact(request.minX + px * BodyWriter.PAGE_SIZE),
            minY = Math.toIntExact(request.minY + py * BodyWriter.PAGE_SIZE),
            minZ = Math.toIntExact(request.minZ + pz * BodyWriter.PAGE_SIZE);
        int maxX = Math.toIntExact(Math.min(request.maxX, (long) minX + BodyWriter.PAGE_SIZE - 1));
        int maxY = Math.toIntExact(Math.min(request.maxY, (long) minY + BodyWriter.PAGE_SIZE - 1));
        int maxZ = Math.toIntExact(Math.min(request.maxZ, (long) minZ + BodyWriter.PAGE_SIZE - 1));
        for (int x = minX >> 4; x <= maxX >> 4; x++) for (int z = minZ >> 4; z <= maxZ >> 4; z++) {
            if (System.nanoTime() >= deadline) return false;
            access.require(Math.max(minX, x << 4), minY, Math.max(minZ, z << 4));
            ExtendedBlockStorage[] sections = chunk(x, z).getBlockStorageArray();
            if (System.nanoTime() >= deadline) return false;
            for (int y = minY >> 4; y <= maxY >> 4; y++)
                if (y >= 0 && y < sections.length && sections[y] != null) return false;
        }
        // 全空气快路径仍会交付整页；只覆盖当前页，不能用一个角代表整片保护区。
        access.requireColumns(minX, minZ, maxX, maxZ, minY);
        return true;
    }

    /** 单元内逐页完成，低额度保留当前页引用；竖直单元连续处理以复用水平区块占用。 */
    private void advancePage() {
        if (pz < Math.min((uz + 1) * UNIT_PAGES - 1, (request.sizeZ() - 1) / BodyWriter.PAGE_SIZE)) {
            pz++;
            return;
        }
        pz = uz * UNIT_PAGES;
        if (py < Math.min((uy + 1) * UNIT_PAGES - 1, (request.sizeY() - 1) / BodyWriter.PAGE_SIZE)) {
            py++;
            return;
        }
        py = uy * UNIT_PAGES;
        if (px < Math.min((ux + 1) * UNIT_PAGES - 1, (request.sizeX() - 1) / BodyWriter.PAGE_SIZE)) {
            px++;
            return;
        }
        units++;
        if (uy < (request.sizeY() - 1) / UNIT_SIZE) uy++;
        else {
            uy = 0;
            if (uz < (request.sizeZ() - 1) / UNIT_SIZE) uz++;
            else {
                uz = 0;
                if (ux < (request.sizeX() - 1) / UNIT_SIZE) ux++;
                else blocksFinished = true;
            }
        }
        px = ux * UNIT_PAGES;
        py = uy * UNIT_PAGES;
        pz = uz * UNIT_PAGES;
    }

    private void openWindow(int x, int z) {
        if (windowOpen && windowX == x && windowZ == z) return;
        chunks.close();
        java.util.Arrays.fill(window, null);
        windowX = x;
        windowZ = z;
        windowOpen = true;
    }

    private Chunk chunk(int x, int z) throws IOException {
        int dx = x - windowX, dz = z - windowZ;
        if (dx < 0 || dx > 1 || dz < 0 || dz > 1) throw new IllegalStateException("捕获区块越出当前单元窗口");
        int index = dx * 2 + dz;
        if (window[index] == null) {
            long start = System.nanoTime();
            try {
                chunks.acquire(Math.multiplyExact(x, 16), Math.multiplyExact(z, 16));
                window[index] = world.getChunkFromChunkCoords(x, z);
            } finally {
                long elapsed = System.nanoTime() - start;
                chunkLoads++;
                loadNanos += elapsed;
                maxLoadNanos = Math.max(maxLoadNanos, elapsed);
            }
        }
        return window[index];
    }

    private SnapshotBatch collectEntities(long deadline, long availableBytes) throws IOException {
        // 从当前 chunk 的原有分层集合分段提取整数 ID，活跃 Entity 引用留在宿主集合。
        openWindow(entityChunkX, entityChunkZ);
        access.require(Math.max(Math.toIntExact(request.minX), entityChunkX << 4), Math.toIntExact(request.minY),
            Math.max(Math.toIntExact(request.minZ), entityChunkZ << 4));
        Chunk chunk = chunk(entityChunkX, entityChunkZ);
        if (System.nanoTime() >= deadline) return null;
        ArrayList<EntityCell> snapshots = new ArrayList<>();
        long occupied = 128;
        while (entitySection < chunk.entityLists.length && System.nanoTime() < deadline) {
            java.util.List entities = chunk.entityLists[entitySection];
            if (!entityIds
                .scan(entities.size(), i -> ((net.minecraft.entity.Entity) entities.get(i)).getEntityId(), deadline))
                break;
            if (System.nanoTime() >= deadline) break;
            if (!entityIds.hasCandidate()) {
                entityIds.sectionDone();
                entitySection++;
                continue;
            }
            int candidate = entityIds.candidate();
            net.minecraft.entity.Entity entity = world.getEntityByID(candidate);
            // 按候选 ID 重查活跃归属；玩家及其子类由玩家生命周期管理，捕获时跳过。
            if (entity == null || entity instanceof net.minecraft.entity.player.EntityPlayer
                || !entity.addedToChunk
                || entity.chunkCoordX != entityChunkX
                || entity.chunkCoordY != entitySection
                || entity.chunkCoordZ != entityChunkZ) {
                entityIds.advance();
                continue;
            }
            double x = entity.posX - request.minX, y = entity.posY - request.minY, z = entity.posZ - request.minZ;
            // 宿主先筛选选区内实体；后台再按独立位置裁决，通过选区筛选后登记 UUID 去重。
            if (entity.isDead || !Double.isFinite(x)
                || !Double.isFinite(y)
                || !Double.isFinite(z)
                || x < 0
                || y < 0
                || z < 0
                || x >= request.sizeX()
                || y >= request.sizeY()
                || z >= request.sizeZ()) {
                entityIds.advance();
                continue;
            }
            access.require(entity);
            // 已证明的内生seat在本步改采owner完整快照，再沿writer来源UUID持久去重；无证明时保留原实体及来源缺口。
            net.minecraft.entity.Entity owner = vehicleHosts.captureOwner(entity, world, chunk, request);
            boolean derivedBoat = owner != null;
            if (derivedBoat) {
                access.require(owner);
                entity = owner; x = owner.posX - request.minX; y = owner.posY - request.minY; z = owner.posZ - request.minZ;
            }
            String identity = net.minecraft.entity.EntityList.getEntityString(entity);
            String sourceClass = entity.getClass()
                .getName();
            if (identity == null || identity.isEmpty()
                || net.minecraft.entity.EntityList.stringToClassMapping.get(identity) != entity.getClass())
                throw new IOException("实体没有可生成的注册身份：class=" + sourceClass + "，UUID=" + entity.getUniqueID());
            long base = 256L + identity.length() * 2L + sourceClass.length() * 2L;
            if (base > availableBytes - occupied) {
                if (!snapshots.isEmpty()) break;
                throw oversizedEntity(entity, availableBytes);
            }
            int maximum = (int) Math.min(ValueCodec.MAX_BYTES / 2, (availableBytes - occupied - base) / 4);
            java.util.UUID source = entity.getUniqueID();
            float yaw = entity.rotationYaw, pitch = entity.rotationPitch;
            NBTTagCompound tag = new NBTTagCompound();
            entity.writeToNBT(tag);
            club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.capture(entity, identity, request, tag);
            LimitedBytes bytes = new LimitedBytes(maximum);
            try {
                CompressedStreamTools.write(tag, new DataOutputStream(bytes));
            } catch (CaptureJob.SnapshotSpaceException tooLarge) {
                if (!snapshots.isEmpty()) break;
                throw oversizedEntity(entity, availableBytes);
            }
            byte[] nbt = bytes.bytes();
            occupied += base + nbt.length * 4L;
            snapshots.add(new EntityCell(identity, sourceClass, source, entitySequence, x, y, z, yaw, pitch, nbt, derivedBoat));
            entitySequence = Math.incrementExact(entitySequence);
            entityIds.advance();
        }
        if (entitySection == chunk.entityLists.length) {
            entitySection = 0;
            entityIds.sectionDone();
            if (entityChunkZ < (Math.toIntExact(request.maxZ) >> 4)) entityChunkZ++;
            else {
                entityChunkZ = Math.toIntExact(request.minZ) >> 4;
                if (entityChunkX < (Math.toIntExact(request.maxX) >> 4)) entityChunkX++;
                else finished = true;
            }
        }
        return snapshots.isEmpty() ? null
            : new EntityBatch(
                snapshots.toArray(new EntityCell[0]),
                occupied,
                request.sizeX(),
                request.sizeY(),
                request.sizeZ());
    }

    private static CaptureJob.SnapshotSpaceException tooLarge(int x, int y, int z, long bytes) {
        CaptureJob.SnapshotSpaceException error = new CaptureJob.SnapshotSpaceException(
            "位置 (" + x + ", " + y + ", " + z + ") 的方块数据过大，请移出选区后再捕获");
        error.initCause(new IOException("方块数据超过单片段上限或捕获余量 " + bytes + " 字节"));
        return error;
    }

    private static CaptureJob.SnapshotSpaceException oversizedEntity(net.minecraft.entity.Entity entity, long bytes) {
        CaptureJob.SnapshotSpaceException error = new CaptureJob.SnapshotSpaceException(
            "位置 (" + (int) Math.floor(entity.posX) + ", " + (int) Math.floor(entity.posY) + ", "
                + (int) Math.floor(entity.posZ) + ") 的实体数据过大，请移出选区后再捕获");
        error.initCause(new IOException("实体数据超过单片段上限或捕获余量 " + bytes + " 字节，UUID=" + entity.getUniqueID()));
        return error;
    }

    /** 限制序列化缓冲增长；第三方 writeToNBT 构造 tag 的瞬时内存仍由平台能力负责。 */
    private static final class LimitedBytes extends OutputStream {

        private final ByteArrayOutputStream out = new ByteArrayOutputStream(0);
        private final int maximum;

        LimitedBytes(int maximum) {
            this.maximum = maximum;
        }

        private void room(int count) throws IOException {
            if (count > maximum - out.size()) throw new CaptureJob.SnapshotSpaceException("来源NBT超过快照余量或单片段限额");
        }

        @Override
        public void write(int value) throws IOException {
            room(1);
            out.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            room(length);
            out.write(bytes, offset, length);
        }

        byte[] bytes() {
            return out.toByteArray();
        }
    }

    @Override
    public boolean finished() {
        return finished;
    }

    @Override
    public String progress() {
        return "格位=" + collected
            + "，页=("
            + px
            + ","
            + py
            + ","
            + pz
            + ")，页内="
            + cursor
            + "，单元="
            + units
            + "，区块获取="
            + chunkLoads
            + "，区块获取ns="
            + loadNanos
            + "，最长区块获取ns="
            + maxLoadNanos
            + "，实体="
            + entitySequence
            + "，实体区块=("
            + entityChunkX
            + ","
            + entityChunkZ
            + ")，采集结束="
            + finished;
    }

    @Override
    public long completedCells() {
        return collected;
    }

    @Override
    public long startedUnits() {
        return startedUnits;
    }

    @Override
    public long totalCells() {
        return Math.multiplyExact(Math.multiplyExact(request.sizeX(), request.sizeY()), request.sizeZ());
    }

    @Override
    public long capturedEntities() {
        return entitySequence;
    }

    @Override
    public void close() {
        if (closed) return;
        finished = true;
        entityIds.sectionDone();
        try {
            chunks.close();
            closed = true;
        } finally {
            java.util.Arrays.fill(window, null);
            snapshots = null;
            windowOpen = false;
            for (Connections survey : surveys.values()) survey.close();
            surveys.clear();
        }
    }

    public static final class Cell {

        public final String identity, modVersion, machineName;
        /** 宿主采集实现归属；后台据此识别原版注册名被替换的来源，注册表访问归宿主负责。 */
        public final String implementation;
        public final long x, y, z;
        public final int metadata;
        public final byte[] nbt;
        public final int inventorySlots;
        public final club.heiqi.qz_architect.core.content.SemanticValue relations;
        /** 捕获时只读的命名事实，值树深不可变；缺席不同于已观察到false。 */
        public final SemanticValue observations;

        Cell(String identity, int metadata, byte[] nbt, String modVersion, long x, long y, long z, String machineName) {
            this(identity, metadata, nbt, modVersion, x, y, z, machineName, null);
        }

        Cell(String identity, int metadata, byte[] nbt, String modVersion, long x, long y, long z, String machineName,
            String implementation) {
            this(identity, metadata, nbt, modVersion, x, y, z, machineName, implementation, -1, null);
        }

        Cell(String identity, int metadata, byte[] nbt, String modVersion, long x, long y, long z, String machineName,
            String implementation, int inventorySlots, club.heiqi.qz_architect.core.content.SemanticValue relations) {
            this(identity, metadata, nbt, modVersion, x, y, z, machineName, implementation, inventorySlots, relations, null);
        }

        Cell(String identity, int metadata, byte[] nbt, String modVersion, long x, long y, long z, String machineName,
            String implementation, int inventorySlots, club.heiqi.qz_architect.core.content.SemanticValue relations, SemanticValue observations) {
            this.identity = identity;
            this.metadata = metadata;
            this.nbt = nbt;
            this.modVersion = modVersion;
            this.x = x;
            this.y = y;
            this.z = z;
            this.machineName = machineName;
            this.implementation = implementation;
            this.inventorySlots = inventorySlots;
            this.relations = relations;
            this.observations = observations;
        }
    }

    public static final class EntityCell {

        public final String identity, sourceClass;
        public final boolean derivedBoat;
        public final java.util.UUID source;
        public final long sequence;
        public final double x, y, z;
        public final float yaw, pitch;
        public final byte[] nbt;

        EntityCell(String identity, String sourceClass, java.util.UUID source, long sequence, double x, double y,
            double z, float yaw, float pitch, byte[] nbt) {
            this(identity, sourceClass, source, sequence, x, y, z, yaw, pitch, nbt, false);
        }

        EntityCell(String identity, String sourceClass, java.util.UUID source, long sequence, double x, double y,
            double z, float yaw, float pitch, byte[] nbt, boolean derivedBoat) {
            this.derivedBoat = derivedBoat;
            this.identity = identity;
            this.sourceClass = sourceClass;
            this.source = source;
            this.sequence = sequence;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.nbt = nbt;
        }
    }

    public static final class EntityBatch implements SnapshotBatch {

        public EntityCell[] entities;
        public final long sizeX, sizeY, sizeZ;
        private final long bytes;

        EntityBatch(EntityCell[] entities, long bytes, long sizeX, long sizeY, long sizeZ) {
            this.entities = entities;
            this.bytes = bytes;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
        }

        @Override
        public long occupiedBytes() {
            return bytes;
        }

        @Override
        public void release() {
            entities = null;
        }
    }

    /** 同一 16³ 单元中的已有页短段立即交接。 */
    public static final class UnitBatch implements SnapshotBatch {

        public Batch[] parts;
        private final long bytes;
        private final long units;

        UnitBatch(Batch[] parts, long bytes, long units) {
            this.parts = parts;
            this.bytes = bytes;
            this.units = units;
        }

        @Override
        public long completedUnits() {
            return units;
        }

        @Override
        public long occupiedBytes() {
            return bytes;
        }

        @Override
        public void release() {
            if (parts != null) {
                for (Batch part : parts) part.release();
                parts = null;
            }
        }
    }

    public static final class Batch implements SnapshotBatch {

        public final long pageX, pageY, pageZ;
        public final int offset, pageCells, count;
        private final int ny, nz;
        public Cell[] cells;
        private final long bytes;

        Batch(long x, long y, long z, int offset, int total, Cell[] cells, long bytes) {
            pageX = x;
            pageY = y;
            pageZ = z;
            this.offset = offset;
            pageCells = total;
            this.cells = cells;
            this.bytes = bytes;
            count = cells.length;
            ny = nz = 0;
        }

        Batch(long x, long y, long z, int offset, int total, int ny, int nz, String airVersion, long bytes) {
            pageX = x;
            pageY = y;
            pageZ = z;
            this.offset = offset;
            pageCells = total;
            count = total - offset;
            this.ny = ny;
            this.nz = nz;
            this.bytes = bytes;
            cells = new Cell[] { new Cell("minecraft:air", 0, null, airVersion, 0, 0, 0, null) };
        }

        public Cell cell(int index) {
            if (ny == 0) return cells[index];
            int local = offset + index;
            return new Cell(
                "minecraft:air",
                0,
                null,
                cells[0].modVersion,
                pageX * BodyWriter.PAGE_SIZE + local / (ny * nz),
                pageY * BodyWriter.PAGE_SIZE + (local / nz) % ny,
                pageZ * BodyWriter.PAGE_SIZE + local % nz,
                null);
        }

        @Override
        public long occupiedBytes() {
            return bytes;
        }

        @Override
        public void release() {
            cells = null;
        }
    }
}
