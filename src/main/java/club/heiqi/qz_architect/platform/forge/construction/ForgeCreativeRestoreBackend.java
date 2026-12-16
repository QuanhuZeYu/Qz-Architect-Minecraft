package club.heiqi.qz_architect.platform.forge.construction;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import club.heiqi.qz_architect.core.construction.ConstructionFailure;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import club.heiqi.qz_architect.content.BuiltinContentSemantics;
import club.heiqi.qz_architect.content.vanilla.VanillaVehicles;
import club.heiqi.qz_architect.core.construction.ConstructionSliceSpool;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Diagnostic;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Stage;
import club.heiqi.qz_architect.core.construction.ConstructionUnits;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.content.ContentComponent;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.RestoreTarget;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.ValueCodec;
import club.heiqi.qz_architect.storage.construction.ConstructionPreparation;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/**
 * 后台顺序整理附件索引，正文按当前单元解码，后续阶段清单随方块流生成。
 * 局部错误记录并跳过；文件版本变化或清单 I/O 失败时结束作业。
 */
final class ForgeCreativeRestoreBackend implements CreativeRestoreJob.Backend {

    // 每次已发生写入的批量提交完成列修复与传播，后续不再全图遍历一轮无变更列。
    private static final int[] PHASES = { 0, 1, 4, 2 };
    private static final Stage[] STAGES = { Stage.BLOCKS, Stage.TILE_ENTITIES, Stage.NOTIFICATIONS, Stage.ENTITIES };
    private final InstanceFacts facts;
    private final BlueprintLibrary library;
    private final ForgeCreativeRestoreWorld world;
    private final ConstructionUnits units;
    private final ForgeBlockContent content;
    private final ForgeSemanticRestore semantics;
    private static final int TILE_COST_BYTES = 20, TILE_FRAGMENT_BYTES = 4096;
    // stage1条目共同持有处理意图与消费位置；跨片跳过只保留计费头标量。
    private TileRead tileRead;

    private static final class TileRead {

        enum Intent { PENDING, READING, SKIPPING }

        final int length;
        final long retained, temporary;
        int offset;
        Intent intent = Intent.PENDING;

        TileRead(int length, long retained, long temporary) {
            this.length = length;
            this.retained = retained;
            this.temporary = temporary;
        }

        int remaining() {
            return length - offset;
        }

        void start(Intent next) {
            if (intent != Intent.PENDING && intent != next)
                throw new IllegalStateException("最终TE条目不能更改已开始的处理意图");
            intent = next;
        }
    }

    private ForgeConstructionAttachments attachments;
    private ForgeConstructionAttachments.Unit unit;
    private String attachmentDiagnostic = "";
    private final List<Work> prepared = new ArrayList<>();
    // 仅累加逐项资料；准备下一格时可复用尚未交给宿主的本批工作区。
    private long preparedItemBytes;
    private final ForgeMetadataStorage metadataStorage = new ForgeMetadataStorage();
    private final int height;
    private final ConstructionSliceSpool[] spools = new ConstructionSliceSpool[6];
    private final Path[] paths = new Path[6], indexes = new Path[6];
    private Path card, directory;
    private BasicFileAttributes version;
    private BodyReader reader;
    private volatile boolean cancelled;
    private volatile long errors, total;
    private volatile Diagnostic firstProblem;
    private long chunkNotReady;
    private volatile Stage currentStage = Stage.PREPARING;
    private int stage, outstanding;
    private boolean blocksEnded;
    private long entityOrdinal, entityMinimum;
    private long[] deferred;
    // 扩容只保留当前格报价，不把已释放的正文与解释树带入下一份额度。
    private long deferredMinimum;
    private CellRead reading;
    private final ConstructionPreparation pairs = new ConstructionPreparation(false);
    private Target pendingPair;
    private long pairReserve;
    private UnitProjection projection;
    // prepared 由当前 preparing 槽持有；发布后 Work 转由对应批次的 Completion 持有。

    ForgeCreativeRestoreBackend(InstanceFacts facts, BlueprintLibrary library, ForgeCreativeRestoreWorld world) {
        this.facts = facts;
        this.library = library;
        this.world = world;
        content = world.content();
        semantics = new ForgeSemanticRestore(content, facts);
        height = world.height();
        units = new ConstructionUnits(facts);
    }

    private void check() {
        if (cancelled) throw new java.util.concurrent.CancellationException("创造恢复已取消");
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    @Override
    public Stage stage() {
        return currentStage;
    }

    @Override
    public String diagnostics() {
        return attachmentDiagnostic + " " + world.diagnostics();
    }

    @Override
    public long total() {
        return total;
    }

    @Override
    public long errors() {
        return errors;
    }

    @Override
    public Diagnostic firstProblem() {
        return firstProblem;
    }

    @Override
    public synchronized void problem(Throwable error) {
        errors = Math.incrementExact(errors);
        if (firstProblem == null) {
            firstProblem = error instanceof CreativeRestoreJob.CapabilityGap && error.getMessage() != null
                ? new Diagnostic(Diagnostic.Kind.ITEM, "", error.getMessage())
                : Diagnostic.exception(Diagnostic.Kind.ITEM, "", error);
        }
        Throwable cause = error instanceof ForgeConstructionChunks.ChunkNotReadyException ? error : error.getCause();
        // 区块就绪缺口按类型汇总；伴随资源清理异常时记录完整堆栈。
        if (cause instanceof ForgeConstructionChunks.ChunkNotReadyException && error.getSuppressed().length == 0
            && cause.getSuppressed().length == 0) {
            chunkNotReady = Math.incrementExact(chunkNotReady);
            if (chunkNotReady == 1) ServerRuntime.LOG.warn(
                "创造复原动作区块尚未就绪 instance=" + facts.id
                    + "；同类日志按作业汇总，保留错误计数；首次动作："
                    + error.getMessage()
                    + "；"
                    + cause.getMessage());
            return;
        }
        // 前瞻时后台 stage 可能领先宿主；动作错误自身已携带真实 phase 与坐标。
        if (errors <= 32) ServerRuntime.LOG.error("创造复原项目缺口或异常 instance=" + facts.id + " errors=" + errors, error);
    }

    @Override
    public long prepare(long available) throws IOException {
        check();
        card = library.file(facts.content.id);
        version = Files.readAttributes(card, BasicFileAttributes.class);
        PngCardReader png = PngCardReader.openStreaming(card, () -> !cancelled);
        try {
            if (!facts.content.equals(png.identity())) throw new IOException("创造恢复蓝图身份冲突");
            reader = new BodyReader(png);
        } catch (IOException | RuntimeException error) {
            try {
                png.close();
            } catch (IOException close) {
                error.addSuppressed(close);
            }
            throw error;
        }
        if (reader.sizeX() != facts.sizeX || reader.sizeY() != facts.sizeY || reader.sizeZ() != facts.sizeZ)
            throw new IOException("实例与来源尺寸不符");
        unchanged();
        return 0;
    }

    private void unchanged() throws IOException {
        check();
        BasicFileAttributes now = Files.readAttributes(card, BasicFileAttributes.class);
        if (!now.isRegularFile() || now.size() != version.size()
            || !now.lastModifiedTime()
                .equals(version.lastModifiedTime())
            || !Objects.equals(now.fileKey(), version.fileKey())) throw new IOException("恢复期间蓝图来源已变化");
    }

    private int[] position(long x, long y, long z) throws IOException {
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000 || y < 0 || y >= height)
            throw new IOException("创造恢复坐标超出世界范围：" + x + "," + y + "," + z);
        return new int[] { Math.toIntExact(x), Math.toIntExact(y), Math.toIntExact(z) };
    }

    private void ensureDirectory() throws IOException {
        if (directory == null) directory = Files.createTempDirectory("qz-creative-");
    }

    private static final class NeedsBytes extends IOException {

        final long minimum;
        final boolean reusable;

        NeedsBytes(long minimum) {
            this(minimum, false);
        }

        NeedsBytes(long minimum, boolean reusable) {
            this.minimum = minimum;
            this.reusable = reusable;
        }
    }

    /** 独立2MiB引用缓存，只跨当前16³单元复用；不保留正文或解释结果。 */
    private final class UnitProjection {

        private static final long LIMIT = 2L * 1024 * 1024;
        private final long[] low = new long[3], high = new long[3];
        private final int ny, nz;
        private final RecordRef[] leaves = new RecordRef[4096];
        private final java.util.Set<RecordRef> roots = new java.util.HashSet<>();
        private long bytes = 512L + 4096L * 8;

        UnitProjection(ConstructionUnits.Unit bounds) {
            long[] a = facts.transform.inverseCell(bounds.low[0], bounds.low[1], bounds.low[2]);
            long[] b = facts.transform.inverseCell(bounds.high[0], bounds.high[1], bounds.high[2]);
            for (int axis = 0; axis < 3; axis++) {
                low[axis] = Math.min(a[axis], b[axis]);
                high[axis] = Math.max(a[axis], b[axis]);
                if (high[axis] - low[axis] >= 16) throw new IllegalStateException("建造单元投影超过16格");
            }
            ny = Math.toIntExact(high[1] - low[1] + 1);
            nz = Math.toIntExact(high[2] - low[2] + 1);
        }

        boolean contains(ContentComponent part) {
            return part.x >= low[0] && part.x <= high[0]
                && part.y >= low[1]
                && part.y <= high[1]
                && part.z >= low[2]
                && part.z <= high[2];
        }

        private int key(long x, long y, long z) {
            return Math.toIntExact(((x - low[0]) * ny + y - low[1]) * nz + z - low[2]);
        }

        boolean completed(RecordRef root) {
            return roots.contains(root);
        }

        RecordRef at(long[] local) throws IOException {
            RecordRef ref = leaves[key(local[0], local[1], local[2])];
            if (ref == null) throw new IOException("组合未声明当前格位");
            return ref;
        }

        private void charge(long more) throws CreativeRestoreJob.CapabilityGap {
            if (more > LIMIT - bytes) throw new CreativeRestoreJob.CapabilityGap("当前单元组成引用超过有界缓存工作集");
            bytes += more;
        }

        void accept(ContentComponent part, ContentRecord record) throws IOException {
            if (ContentRecord.COMPOSITE.equals(record.ref.partition)) return;
            int key = key(part.x, part.y, part.z);
            RecordRef previous = leaves[key];
            if (previous != null) {
                if (!previous.equals(record.ref)) throw new IOException("当前单元组成格位重复");
                return;
            }
            charge(128L + 2L * record.ref.partition.length());
            leaves[key] = record.ref;
        }

        void completedRoot(RecordRef root) throws CreativeRestoreJob.CapabilityGap {
            if (!roots.contains(root)) {
                charge(128L + 2L * root.partition.length());
                roots.add(root);
            }
        }

        void close() {
            java.util.Arrays.fill(leaves, null);
            roots.clear();
        }
    }

    private void clearProjection() {
        if (projection != null) {
            projection.close();
            projection = null;
        }
    }

    private void clearReading() {
        pairs.clear();
        pendingPair = null;
        if (reading != null) {
            reading.close();
            reading = null;
        }
    }

    private final class CellRead implements AutoCloseable {

        final int[] worldPosition;
        final long[] local;
        final RecordRef ref;
        ContentRecord content;
        ContentSemantics.Cursor selector;
        boolean leafResolved;
        java.util.BitSet projectedCells;
        final ForgeCreativeRestoreContent.Attachments parts = new ForgeCreativeRestoreContent.Attachments();

        CellRead(long[] point) throws IOException {
            worldPosition = position(point[0], point[1], point[2]);
            local = facts.transform.inverseCell(point[0], point[1], point[2]);
            ref = reader.cellReference(local[0], local[1], local[2]);
        }

        @Override
        public void close() {
            if (selector != null) {
                selector.close();
                selector = null;
            }
            content = null;
        }
    }

    private long sourceMinimum(long recordBytes, long annex) {
        long source = Math.addExact(recordBytes, annex);
        // 这里只准入正文与来源NBT的解码包络；拿到实际记录后再由共同解释器报价并准入。
        long projected = Math.multiplyExact(8L, source);
        long decoding = Math.addExact(4096L, Math.multiplyExact(2L, source));
        return Math.addExact(decoding, Math.addExact(Math.multiplyExact(2L, projected), content.maximumRestoreWorkspaceBytes()));
    }

    /** 正文、附件、正式目标树和编码工作区均在解释前准入，缺额度只保留引用与元数据游标。 */
    private Work cell(long[] point, long deadline, long workspaceLimit) throws IOException {
        if (pendingPair != null) return pair(point, deadline, workspaceLimit);
        if (reading == null) reading = new CellRead(point);
        long annex = unit.memoryBytes(point, deadline);
        if (annex < 0) {
            currentStage = Stage.INDEXING_ATTACHMENTS;
            return null;
        }
        RecordRef input = reading.leafResolved ? reading.content.ref
            : projection != null && projection.completed(reading.ref) ? projection.at(reading.local) : reading.ref;
        long overhead = Math.addExact(4096, Math.multiplyExact(2, annex));
        long minimum = sourceMinimum(reader.recordMemoryBytes(input), annex);
        if (minimum > workspaceLimit) throw new NeedsBytes(minimum);
        if (reading.content == null) reading.content = reader.recordForBudget(input);
        if (projection != null && projection.completed(reading.ref)) reading.leafResolved = true;
        if (ContentRecord.COMPOSITE.equals(reading.ref.partition) && !reading.leafResolved) {
            if (projection == null) projection = new UnitProjection(unit.bounds);
            if (!projection.completed(reading.ref)) {
                if (reading.selector == null) {
                    reading.projectedCells = new java.util.BitSet(4096);
                    reading.selector = content.semantics().components(reader, reading.content, projection::contains);
                }
                boolean complete = reading.selector
                    .advance(deadline, 512, (workspaceLimit - overhead) / 2, (part, record) -> {
                        if (!ContentRecord.COMPOSITE.equals(record.ref.partition)) {
                            int key = projection.key(part.x, part.y, part.z);
                            if (reading.projectedCells.get(key)) throw new IOException("组合重复组成格位");
                            reading.projectedCells.set(key);
                        }
                        projection.accept(part, record);
                    });
                long required = Math.addExact(
                    overhead,
                    Math.multiplyExact(2, Math.max(reading.selector.minimumBytes(), reading.selector.retainedBytes())));
                if (required > workspaceLimit) throw new NeedsBytes(required);
                if (!complete) return null;
                reading.selector.close();
                reading.selector = null;
                projection.completedRoot(reading.ref);
            }
            RecordRef leaf = projection.at(reading.local);
            reading.content = null;
            minimum = sourceMinimum(reader.recordMemoryBytes(leaf), annex);
            if (minimum > workspaceLimit) throw new NeedsBytes(minimum);
            reading.content = reader.record(leaf);
            reading.leafResolved = true;
        }
        if (!unit.read(point, reading.parts, deadline)) {
            currentStage = Stage.INDEXING_ATTACHMENTS;
            return null;
        }
        CellRead result = reading;
        reading = null;
        int[] p = result.worldPosition;
        long[] local = result.local;
        ContentRecord sourceContext = ForgeCreativeRestoreContent.sourceContext(result.content, result.parts);
        // 输入mapper先扫描真实来源NBT，足额后才解码原生树及解释正式目标；缺额重新准入当前格。
        long semanticMinimum = semantics.minimumBytes(result.content, sourceContext);
        if (semanticMinimum > workspaceLimit) throw new NeedsBytes(semanticMinimum, true);
        ForgeCreativeRestoreContent.Cell cell = ForgeCreativeRestoreContent
            .cell(reader, local[0], local[1], local[2], result.content, result.parts);
        // 正式内容及来源上下文随共同解释结果传递；宿主只验证最终安装身份。
        ConstructionData.Interpretation target = semantics
            .interpret(local[0], local[1], local[2], cell, facts.transform, workspaceLimit);
        if (target.pairing != null) {
            if (result.parts.problem() != null || cell.inventory != null)
                throw new CreativeRestoreJob.CapabilityGap("双格结构携带额外附件或库存");
            pendingPair = new Target(local[0], local[1], local[2], result.ref);
            pairReserve = semanticMinimum;
            return pair(point, deadline, workspaceLimit);
        }
        cell = semantics.encode(local[0], local[1], local[2], cell, facts.transform, target);
        if (target.partialOrientation && content.requiresFloor(target) && missingFloor(p)) {
            throw new CreativeRestoreJob.CapabilityGap("转正后下方没有支撑：" + cell.identity
                + " @ " + p[0] + "," + p[1] + "," + p[2]);
        }
        Block block;
        try {
            block = ForgeCreativeRestoreWorld.block(cell.identity);
            metadataStorage.require(cell.identity, cell.metadata);
        } catch (IOException gap) {
            throw new CreativeRestoreJob.CapabilityGap("目标宿主无法安装内容：" + cell.identity, gap);
        }
        if (cell.tag != null) {
            if (!block.hasTileEntity(cell.metadata))
                throw new CreativeRestoreJob.CapabilityGap("目标方块没有来源TE所需能力：" + cell.identity);
            if (!cell.tag.hasKey("id", 8)) throw new IOException("原始TE缺少类型");
            cell.tag.setInteger("x", p[0]);
            cell.tag.setInteger("y", p[1]);
            cell.tag.setInteger("z", p[2]);
        }
        // 附件能力与主体独立反馈，首条契约及计数有界保留，不能把未恢复的扩展当作完整成功。
        String attachmentProblem = result.parts.problem();
        if (attachmentProblem != null) problem(new CreativeRestoreJob.CapabilityGap(
            attachmentProblem + " 蓝图格位=" + local[0] + "," + local[1] + "," + local[2]
                + " 世界格位=" + p[0] + "," + p[1] + "," + p[2]));
        RestoreTarget targetState = cell.restoreTarget;
        // 每格仍独立解释并校验来源。只在当前批内合并已经完全相同的不可变目标，不共享原生 NBT。
        RestoreTarget previous = previousBlockTarget();
        if (cell.tag == null && !targetState.tileEntity && previous != null && !previous.tileEntity
            && previous.semanticIdentity.equals(targetState.semanticIdentity)
            && previous.state.equals(targetState.state)) targetState = previous;
        return new Work(0, p[0], p[1], p[2], cell.identity, cell.metadata, cell.tag, cell.tag != null, targetState);
    }

    // 正文按区块流式施工，当前世界可能还没有铺底。只查目标下方的蓝图引用，不按写入顺序猜测支撑。
    private boolean missingFloor(int[] p) throws IOException {
        if (p[1] == 0) return true;
        long[] at = facts.transform.inverseCell(p[0], p[1] - 1L, p[2]);
        if (at[0] < 0 || at[0] >= facts.sizeX || at[1] < 0 || at[1] >= facts.sizeY
            || at[2] < 0 || at[2] >= facts.sizeZ) return false;
        RecordRef ref = reader.cellReference(at[0], at[1], at[2]);
        return ContentRecord.ENTRY.equals(ref.partition) && reader.recordHasContract(ref, "minecraft:air");
    }

    private RestoreTarget previousBlockTarget() {
        if (prepared.isEmpty()) return null;
        Work previous = prepared.get(prepared.size() - 1);
        return previous.tile ? null : previous.restoreTarget;
    }

    /** 复用生存施工的来源、配对和预算游标。两格只生成一次主体动作，不再拆成独立的最终 TE 条目。 */
    private Work pair(long[] point, long deadline, long available) throws IOException {
        long budget = Math.max(0, available - pairReserve);
        ConstructionData.Prepared result = pairs.prepare(reader, pendingPair, budget, ConstructionPreparation.TARGET_BYTES,
            content.semantics(), facts.transform, deadline);
        if (result.targets.isEmpty()) {
            if (result.minimum > budget) throw new NeedsBytes(Math.addExact(pairReserve, result.minimum));
            return null;
        }
        pendingPair = null;
        Target group = result.targets.get(0);
        if (group.members.size() != 2 || group.interpretation == null || group.interpretation.pairing == null
            || !group.interpretation.problem.isEmpty())
            throw new CreativeRestoreJob.CapabilityGap("缺少相互指认的双格成员 @ " + group.x + "," + group.y + "," + group.z);
        Target other = group.members.get(1);
        long[] q = facts.transform.cell(other.x, other.y, other.z);
        int[] p = position(point[0], point[1], point[2]);
        String identity = content.installationIdentity(group.interpretation);
        int metadata = content.encode(group.interpretation);
        if (identity == null || metadata < 0)
            throw new CreativeRestoreJob.CapabilityGap("双格载体无法编码：" + group.interpretation.identity);
        Work work = new Work(0, p[0], p[1], p[2], identity, metadata, null, false);
        work.group = group;
        work.peer = position(q[0], q[1], q[2]);
        return work;
    }

    private Work entity(ContentRecord record) throws IOException {
        check();
        ConstructionData.Interpretation pose = content.semantics().interpret(record, facts.transform);
        NBTTagCompound tag = ForgeCreativeRestoreContent.entity(record, pose, content);
        tag.setInteger("Dimension", facts.dimension);
        if (tag.hasKey("Riding") || tag.hasKey("Leash"))
            throw new CreativeRestoreJob.CapabilityGap("实体关系来源尚无完整恢复能力：" + record.ref);
        // 共同语义入口已经完成位置、姿态及锚点变换；这里只验证宿主最终输出，不再次解释或变换。
        NBTTagList position = tag.getTagList("Pos", 6);
        if (position.tagCount() != 3) throw new IOException("实体目标Pos缺失");
        double[] target = { position.func_150309_d(0), position.func_150309_d(1), position.func_150309_d(2) };
        if (!Double.isFinite(target[0]) || !Double.isFinite(target[1])
            || !Double.isFinite(target[2])
            || target[0] < -30000000
            || target[0] >= 30000000
            || target[2] < -30000000
            || target[2] >= 30000000
            || target[1] < 0
            || target[1] >= height) throw new IOException("实体恢复坐标越界");
        Work work = new Work(
            2,
            (int) Math.floor(target[0]),
            (int) Math.floor(target[1]),
            (int) Math.floor(target[2]),
            "",
            0,
            tag,
            true);
        work.requiresTrack = pose.partialOrientation && VanillaVehicles.IDENTITIES.contains(pose.identity)
            && !VanillaVehicles.BOAT.equals(pose.identity);
        return work;
    }

    private static long charge(long length) {
        return Math.addExact(1024, Math.multiplyExact(length, 12));
    }

    private long restoreCharge(long length, long retained, long temporary) {
        return Math.addExact(charge(length), Math.addExact(Math.addExact(retained, temporary), content.maximumRestoreWorkspaceBytes()));
    }

    // 核心通常申请半份额度，超过半份时只按 minimum 重取。空批扩容时给逐项资料留出剩余额度的一半，
    // 否则工作区达到半份时，每次扩容都只够一格。单项能否恢复仍按原始报价判断。
    private long restoreBatchMinimum(long required, long limit) {
        long workspace = content.maximumRestoreWorkspaceBytes();
        if (required <= limit / 2 || workspace >= limit) return required;
        return Math.max(required, workspace + (limit - workspace) / 2);
    }

    private final class Work {

        final int phase, x, y, z, metadata;
        final String identity;
        final NBTTagCompound tag;
        final boolean tile;
        final RestoreTarget restoreTarget;
        Target group;
        int[] peer;
        long targetRetained, targetTemporary;
        boolean requiresTrack;
        boolean applied;

        Work(int phase, int x, int y, int z, String identity, int metadata, NBTTagCompound tag, boolean tile) {
            this(phase, x, y, z, identity, metadata, tag, tile, null);
        }

        Work(int phase, int x, int y, int z, String identity, int metadata, NBTTagCompound tag, boolean tile, RestoreTarget restoreTarget) {
            this.phase = phase;
            this.x = x;
            this.y = y;
            this.z = z;
            this.identity = identity;
            this.metadata = metadata;
            this.tag = tag;
            this.tile = tile;
            this.restoreTarget = restoreTarget;
        }

        /** 普通方块直接把不可变目标交给宿主，不生成随后就丢弃的最终 TE 清单。 */
        long blockCharge() throws IOException {
            if (tile || group != null) {
                byte[] payload = encode();
                long bytes = restoreCharge(payload.length, targetRetained, targetTemporary);
                return group == null ? bytes : Math.addExact(bytes, group.semanticBytes);
            }
            // 操作和确认记录逐项计费；同一棵树的首次引用与后续引用在整批确认后一起释放。
            long retained = 1024L + 2L * identity.length();
            if (restoreTarget != previousBlockTarget()) {
                retained = Math.addExact(retained, 128L + 2L * restoreTarget.semanticIdentity.length());
                retained = Math.addExact(retained, restoreTarget.state.memoryBytes());
            }
            return Math.addExact(retained, content.maximumRestoreWorkspaceBytes());
        }

        byte[] encode() throws IOException {
            byte[] nbt = tag == null ? null : NbtSnapshot.encode(tag);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeInt(x);
            data.writeInt(y);
            data.writeInt(z);
            data.writeUTF(identity);
            data.writeInt(metadata);
            data.writeBoolean(tile);
            data.writeInt(nbt == null ? 0 : nbt.length);
            if (nbt != null) data.write(nbt);
            data.writeBoolean(restoreTarget != null);
            if (restoreTarget != null) {
                data.writeUTF(restoreTarget.semanticIdentity);
                data.writeBoolean(restoreTarget.tileEntity);
                ValueCodec.write(data, restoreTarget.state);
            }
            data.flush();
            byte[] payload = bytes.toByteArray();
            if (payload.length > ValueCodec.MAX_BYTES) throw new CreativeRestoreJob.CapabilityGap("单条创造恢复资料超过片段上限");
            ValueCodec.MemorySize targetSize = scanTarget(payload);
            targetRetained = targetSize.retainedBytes; targetTemporary = targetSize.temporaryBytes;
            return payload;
        }

        CreativeRestoreJob.Operation operation() {
            return new CreativeRestoreJob.Operation() {

                private boolean validated;
                private ForgeCreativeRestoreWorld.PreparedRestore replacement;
                private ForgePairInstallation paired;

                @Override
                public boolean prepare(long deadline) throws IOException {
                    replacement = null;
                    if (group != null) {
                        paired = null;
                        if (!world.prepare(phase, x, y, z, deadline)) return false;
                        try {
                            paired = world.preparePair(group, new int[] { x, y, z }, peer);
                        } catch (IOException gap) {
                            throw new CreativeRestoreJob.CapabilityGap("双格写前检查失败 @ " + x + "," + y + "," + z
                                + "：" + gap.getMessage(), gap);
                        }
                        return true;
                    }
                    if (!validated) try {
                        // 该边界只验证工厂与来源，不执行正式写入。
                        if (phase == 0) {
                            // 组合实体只能在正式准备中按整组部件构造并校验，不能用空方块的默认类推断。
                            if (tag != null) {
                                if (content.restoreFactory(restoreTarget) == null) {
                                    world.apply(6, x, y, z, identity, metadata, tag);
                                }
                            } else if (ForgeCreativeRestoreWorld.block(identity)
                                .hasTileEntity(metadata)) world.apply(6, x, y, z, identity, metadata, null);
                        } else if (phase == 2) preflightEntity(tag.getString("id"));
                    } catch (IOException error) {
                        throw new CreativeRestoreJob.CapabilityGap(
                            "恢复能力缺口 phase=" + phase + " block=" + identity + " @ " + x + "," + y + "," + z,
                            error);
                    }
                    validated = true;
                    if (!world.prepare(phase, x, y, z, deadline)) return false;
                    if (requiresTrack) world.requireTrack(x, y, z);
                    if (phase == 0 || phase == 1) {
                        try {
                            if (restoreTarget.tileEntity && !world.connections.ready(restoreTarget.semanticIdentity,
                                restoreTarget.state, deadline)) return false;
                            replacement = world.prepareRestore(phase, x, y, z, identity, metadata, tag, restoreTarget);
                        } catch (ForgeBlockContent.HostEncodingGap gap) {
                            throw new CreativeRestoreJob.CapabilityGap("恢复写前能力缺口 phase=" + phase + " block=" + identity
                                + " @ " + x + "," + y + "," + z + "：" + gap.getMessage(), gap);
                        }
                    }
                    return true;
                }

                @Override
                public void apply() throws IOException {
                    try {
                        if (group != null) {
                            paired.apply();
                        } else if (phase == 0 || phase == 1) {
                            if (replacement == null) throw new IllegalStateException("恢复动作缺少本次宿主准备");
                            world.applyRestore(replacement);
                        } else world.apply(
                            phase,
                            x,
                            y,
                            z,
                            identity,
                            metadata,
                            tag != null ? tag : tile ? new NBTTagCompound() : null);
                        applied = true;
                    } catch (ConstructionFailure failure) {
                        throw failure;
                    } catch (IOException | RuntimeException error) {
                        throw new IOException(
                            "恢复动作结果未知 phase=" + phase + " block=" + identity + " @ " + x + "," + y + "," + z,
                            error);
                    } finally {
                        // 主体与token只活在本次宿主prepare/apply，不交给后台确认或后续phase。
                        replacement = null;
                        paired = null;
                    }
                }

                @Override
                public int phase() {
                    return phase;
                }
            };
        }
    }

    private void preflightEntity(String identity) throws IOException {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("id", identity);
        world.apply(6, 0, 0, 0, "entity", 0, tag);
    }

    private ConstructionSliceSpool spool(int phase) throws IOException {
        ensureDirectory();
        if (spools[phase] == null) {
            paths[phase] = directory.resolve(phase + ".work");
            indexes[phase] = directory.resolve(phase + ".heads");
            // 来源已按建造顺序读取，后续阶段使用单链清单和固定规模索引。
            spools[phase] = new ConstructionSliceSpool(
                paths[phase],
                indexes[phase],
                1,
                ValueCodec.MAX_BYTES,
                this::check);
        }
        return spools[phase];
    }

    private void append(int phase, byte[] payload) throws IOException {
        spool(phase).append(0, payload);
        total = Math.incrementExact(total);
    }

    /** 计费头和正文小片构成一个逻辑stage1动作；头与片均不增加动作总量。 */
    private void appendTile(Work work) throws IOException {
        byte[] payload = work.encode();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(TILE_COST_BYTES);
        DataOutputStream cost = new DataOutputStream(bytes);
        // 负长度区分计费头与非负offset正文片，末片恰为20字节时也不能伪装下一头。
        cost.writeInt(-payload.length); cost.writeLong(work.targetRetained); cost.writeLong(work.targetTemporary);
        ConstructionSliceSpool spool = spool(1);
        spool.append(0, bytes.toByteArray());
        for (int offset = 0; offset < payload.length; offset += TILE_FRAGMENT_BYTES) {
            int length = Math.min(TILE_FRAGMENT_BYTES, payload.length - offset);
            byte[] fragment = new byte[Integer.BYTES + length];
            java.nio.ByteBuffer.wrap(fragment).putInt(offset);
            System.arraycopy(payload, offset, fragment, Integer.BYTES, length);
            spool.append(0, fragment);
        }
        total = Math.incrementExact(total);
    }

    private void clearTileCost() {
        tileRead = null;
    }

    private int nextWorkLength(int phase, ConstructionSliceSpool spool) throws IOException {
        if (phase != 1) return spool.nextLength();
        if (tileRead != null) return tileRead.length;
        int length = spool.nextLength();
        if (length < 0) return -1;
        if (length != TILE_COST_BYTES) throw new IOException("最终TE计费头长度非法");
        DataInputStream cost = new DataInputStream(new ByteArrayInputStream(spool.read()));
        int encodedLength = cost.readInt();
        if (encodedLength >= 0 || encodedLength == Integer.MIN_VALUE) throw new IOException("最终TE清单缺少计费头标记");
        int payloadLength = -encodedLength;
        long retained = cost.readLong(), temporary = cost.readLong();
        long maximumTree = Math.multiplyExact((long) ValueCodec.MAX_BYTES, 256L);
        if (payloadLength <= 0 || payloadLength > ValueCodec.MAX_BYTES || retained <= 0
            || retained > maximumTree || temporary < 0 || temporary > maximumTree)
            throw new IOException("最终TE计费头数值非法");
        tileRead = new TileRead(payloadLength, retained, temporary);
        return payloadLength;
    }

    private byte[] readTileFragment(ConstructionSliceSpool spool) throws IOException {
        int expected = Math.min(TILE_FRAGMENT_BYTES, tileRead.remaining());
        if (expected <= 0 || spool.nextLength() != Integer.BYTES + expected) throw new IOException("最终TE正文片长度或结尾非法");
        byte[] fragment = spool.read();
        if (java.nio.ByteBuffer.wrap(fragment).getInt() != tileRead.offset)
            throw new IOException("最终TE正文片重复、缺失或顺序错误");
        tileRead.offset += expected;
        return fragment;
    }

    private boolean skipTile(ConstructionSliceSpool spool, long deadline) throws IOException {
        tileRead.start(TileRead.Intent.SKIPPING);
        boolean attempted = false;
        while (tileRead.remaining() > 0 && (!attempted || System.nanoTime() < deadline)) {
            attempted = true;
            int expected = Math.min(TILE_FRAGMENT_BYTES, tileRead.remaining());
            if (spool.nextLength() != Integer.BYTES + expected) throw new IOException("最终TE正文片长度或结尾非法");
            // 跳过复用spool固定缓冲；合法降额至512时也不再申请整片正文。
            if (spool.skipWithIntPrefix() != tileRead.offset)
                throw new IOException("最终TE正文片重复、缺失或顺序错误");
            tileRead.offset += expected;
        }
        if (tileRead.remaining() != 0) return false;
        clearTileCost();
        return true;
    }

    private Work readTile(ConstructionSliceSpool spool) throws IOException {
        TileRead read = tileRead;
        read.start(TileRead.Intent.READING);
        if (read.offset != 0) throw new IllegalStateException("最终TE完整读取缺少正文前缀");
        // 完整工作集已计入本次available；原子读完后随批次交接，空片不保留未计账payload。
        try {
            byte[] payload = new byte[read.length];
            while (read.remaining() > 0) {
                int offset = read.offset;
                byte[] fragment = readTileFragment(spool);
                System.arraycopy(fragment, Integer.BYTES, payload, offset, fragment.length - Integer.BYTES);
            }
            ValueCodec.MemorySize size = scanTarget(payload);
            if (size.retainedBytes != read.retained || size.temporaryBytes != read.temporary)
                throw new IOException("最终TE目标树占用与计费头不符");
            return decode(1, payload);
        } finally {
            clearTileCost();
        }
    }

    private static boolean readFlag(DataInputStream data) throws IOException {
        int value = data.readUnsignedByte();
        if (value > 1) throw new IOException("恢复清单布尔值非法");
        return value == 1;
    }

    /** 先扫描目标树占用，不解码NBT或创建SemanticValue；供写入计费头和读入交叉校验共用。 */
    private static ValueCodec.MemorySize scanTarget(byte[] payload) throws IOException {
        DataInputStream data = new DataInputStream(new ByteArrayInputStream(payload));
        data.readInt(); data.readInt(); data.readInt(); data.readUTF(); data.readInt(); readFlag(data);
        int length = data.readInt();
        if (length < 0 || length > data.available() || data.skipBytes(length) != length) throw new IOException("恢复NBT长度非法");
        ValueCodec.MemorySize size = new ValueCodec.MemorySize();
        if (readFlag(data)) {
            String identity = data.readUTF();
            if (identity.isEmpty()) throw new IOException("恢复正式目标身份为空");
            readFlag(data);
            size = ValueCodec.scanMemory(data);
            size.retainedBytes = Math.addExact(size.retainedBytes, 128L + identity.length() * 2L);
        }
        if (data.available() != 0) throw new IOException("恢复清单有尾随字段");
        return size;
    }

    private Work decode(int phase, byte[] payload) throws IOException {
        DataInputStream data = new DataInputStream(new ByteArrayInputStream(payload));
        int x = data.readInt(), y = data.readInt(), z = data.readInt();
        String identity = data.readUTF();
        int metadata = data.readInt();
        boolean tile = readFlag(data);
        int length = data.readInt();
        if (length < 0 || length > data.available()) throw new IOException("恢复NBT长度非法");
        NBTTagCompound tag = null;
        if (length != 0) {
            byte[] nbt = new byte[length];
            data.readFully(nbt);
            tag = NbtSnapshot.decode(nbt);
        }
        RestoreTarget target = null;
        if (readFlag(data)) {
            String semanticIdentity = data.readUTF();
            boolean tileEntity = readFlag(data);
            target = new RestoreTarget(semanticIdentity, ValueCodec.read(data), tileEntity);
        }
        if (data.available() != 0 || (phase == 0 || phase == 1) && target == null) throw new IOException("恢复清单缺正式目标或有尾随字段");
        return new Work(phase, x, y, z, identity, metadata, tag, tile, target);
    }

    /** 工作台只显示受影响的对象，具体字节数保留在首次错误的日志里。 */
    private static CreativeRestoreJob.CapabilityGap oversized(String subject, long required, long limit) {
        return new CreativeRestoreJob.CapabilityGap(
            subject + "占用的内存过多，已跳过这一项",
            new IOException("复原工作区不足，需要 " + required + " 字节，上限 " + limit + " 字节"));
    }

    private CreativeRestoreJob.Operation rejected(int phase, long required, long limit) {
        return new CreativeRestoreJob.Operation() {

            @Override
            public boolean prepare(long deadline) throws IOException {
                throw oversized(phase == 1 ? "方块附加数据" : "邻居更新", required, limit);
            }

            @Override
            public void apply() {}

            @Override
            public int phase() {
                return phase;
            }
        };
    }

    /** 后台串行拥有每批游标；宿主 flush 后重新提交任务，才读取 Work.applied。 */
    private final class BatchCompletion implements CreativeRestoreJob.Completion {

        private final List<Work> work;
        private final long hostWorkspace;
        private int cursor;
        private boolean done;

        BatchCompletion(List<Work> work, long hostWorkspace) {
            this.work = work;
            this.hostWorkspace = hostWorkspace;
            outstanding++;
        }

        @Override
        public long hostWorkspaceBytes() {
            return hostWorkspace;
        }

        @Override
        public boolean complete(long workNanos) throws IOException {
            if (done) return true;
            long deadline = System.nanoTime() + workNanos;
            boolean attempted = false;
            while (cursor < work.size() && (!attempted || System.nanoTime() < deadline)) {
                attempted = true;
                check();
                Work item = work.get(cursor);
                if (item.phase == 0 && item.applied) {
                    if (item.tile) appendTile(item);
                    byte[] location = new Work(4, item.x, item.y, item.z, item.identity, item.metadata, null, item.tile)
                        .encode();
                    append(4, location);
                    if (item.group != null) {
                        int[] q = item.peer;
                        append(4, new Work(4, q[0], q[1], q[2], item.identity, item.metadata, null, false).encode());
                    }
                }
                work.set(cursor++, null);
            }
            if (cursor < work.size()) return false;
            work.clear();
            done = true;
            outstanding--;
            return true;
        }
    }

    private CreativeRestoreJob.Next empty(long minimum, boolean exhausted, boolean blockedOnAck) {
        return new CreativeRestoreJob.Next(
            java.util.Collections.emptyList(),
            minimum,
            exhausted,
            0,
            blockedOnAck,
            null);
    }

    private CreativeRestoreJob.Next publish(List<CreativeRestoreJob.Operation> operations, List<Work> work,
        long occupied) {
        return new CreativeRestoreJob.Next(operations, 512, false, occupied, false, new BatchCompletion(work, 0));
    }

    @Override
    public CreativeRestoreJob.Next next(long available, long limit, long workNanos) throws IOException {
        // 后台从实际执行时起算调用方本次响应预算的时长。
        long deadline = System.nanoTime() + workNanos;
        unchanged();
        if (attachments == null) {
            ensureDirectory();
            attachments = new ForgeConstructionAttachments(facts, reader, directory, this::check);
        }
        boolean attempted = false;
        if (stage == 0) {
            CreativeRestoreJob.Next next = nextUnit(available, limit, deadline);
            if (next != null) return next;
            attempted = true;
        }
        if (stage < PHASES.length && PHASES[stage] == 2) return nextEntities(available, limit, deadline, attempted);
        List<CreativeRestoreJob.Operation> operations = new ArrayList<>();
        List<Work> batchWork = new ArrayList<>();
        long occupied = 0, minimum = 512;
        while (stage < PHASES.length && occupied < available && (!attempted || System.nanoTime() < deadline)) {
            attempted = true;
            check();
            int phase = PHASES[stage];
            Work work;
            long workCharge;
            if (phase == 2) return nextEntities(available, limit, deadline, attempted);
            ConstructionSliceSpool spool = spools[phase];
            if (available - occupied < 512) {
                minimum = 512;
                break;
            }
            int length = spool == null ? -1 : nextWorkLength(phase, spool);
            if (length < 0) {
                if (!operations.isEmpty()) break;
                if (outstanding != 0) return empty(512, false, true);
                if (spool != null) spool.close();
                stage++;
                continue;
            }
            long required = phase == 1 ? restoreCharge(length, tileRead.retained, tileRead.temporary) : charge(length);
            // 跳过一旦开始就持续排空；提额只影响下一条，不能把当前条目的suffix重新解释成完整正文。
            if ((phase == 1 && tileRead.intent == TileRead.Intent.SKIPPING) || required > limit) {
                // 512已覆盖拒绝动作与条目标量；spool用固定缓存排空，正文无需额外申请。
                if (phase == 1) {
                    if (!skipTile(spool, deadline)) break;
                } else spool.skip();
                operations.add(rejected(phase, required, limit));
                occupied += 512;
                continue;
            }
            // 只有实际 TE 动作才占宿主工作区，拒绝动作不算；同批 prepare/apply 串行消费。
            workCharge = phase == 1 && !batchWork.isEmpty()
                ? required - content.maximumRestoreWorkspaceBytes() : required;
            if (workCharge > available - occupied) {
                minimum = phase == 1 ? restoreBatchMinimum(required, limit) : required;
                break;
            }
            work = phase == 1 ? readTile(spool) : decode(phase, spool.read());
            // 同批跨单元时由 Operation.prepare 按截止时间先刷新旧单元；不缓存未计费的下一单元动作。
            operations.add(work.operation());
            batchWork.add(work);
            occupied += workCharge;
        }
        unchanged();
        currentStage = stage < STAGES.length ? STAGES[stage] : Stage.CLOSING;
        return operations.isEmpty() ? empty(minimum, stage == PHASES.length, false)
            : publish(operations, batchWork, occupied);
    }

    /** 实体来源不依赖阶段清单；独立推进同一ordinal及其扩容报价。 */
    private CreativeRestoreJob.Next nextEntities(long available, long limit, long deadline, boolean attempted)
        throws IOException {
        List<CreativeRestoreJob.Operation> operations = new ArrayList<>();
        List<Work> batchWork = new ArrayList<>();
        long occupied = 0, minimum = 512;
        while (occupied < available && (!attempted || System.nanoTime() < deadline)) {
            attempted = true;
            check();
            Work work;
            byte[] payload;
            if (entityOrdinal == reader.entityCount()) {
                if (!operations.isEmpty()) break;
                if (outstanding != 0) return empty(512, false, true);
                stage++;
                break;
            }
            long bodyMinimum = sourceMinimum(reader.recordMemoryBytes(reader.entityReference(entityOrdinal)), 0);
            long admission = Math.max(bodyMinimum, entityMinimum);
            if (admission > limit) {
                problem(oversized("第 " + (entityOrdinal + 1) + " 个实体", admission, limit));
                entityOrdinal++;
                entityMinimum = 0;
                continue;
            }
            if (admission > available - occupied) {
                minimum = admission;
                break;
            }
            try {
                ContentRecord record = reader.entity(entityOrdinal);
                // 正文/NBT包络与宿主工作区先准入；共同解释器对实际记录报价，足额后才创建正式目标。
                long declared = Math.addExact(content.semantics().interpretationBytes(record),
                    ForgeCreativeRestoreContent.entitySourceBytes(record));
                long semanticMinimum = Math.addExact(bodyMinimum, Math.multiplyExact(2L, declared));
                if (semanticMinimum > Math.min(limit, available - occupied)) throw new NeedsBytes(semanticMinimum);
                work = entity(record);
                payload = work.encode();
            } catch (NeedsBytes needed) {
                // Next扩容会归还整份preparing额度；只保留同一ordinal及最低需求，不跨片持有解码树。
                if (needed.minimum > limit) {
                    problem(oversized("第 " + (entityOrdinal + 1) + " 个实体", needed.minimum, limit));
                    entityOrdinal++;
                    entityMinimum = 0;
                    continue;
                }
                entityMinimum = needed.minimum;
                minimum = needed.minimum;
                break;
            } catch (CreativeRestoreJob.CapabilityGap gap) {
                problem(gap);
                entityOrdinal++;
                entityMinimum = 0;
                continue;
            } catch (IOException | RuntimeException error) {
                check();
                throw new IOException("实体来源准备失败 ordinal=" + entityOrdinal, error);
            }
            long charged = charge(payload.length);
            if (charged > limit) throw new IOException("实体编码超出解码前声明的工作集 ordinal=" + entityOrdinal);
            if (charged > available - occupied) throw new IOException("实体编码结果超过解码前预留");
            entityOrdinal++;
            entityMinimum = 0;
            total = Math.incrementExact(total);
            operations.add(work.operation());
            batchWork.add(work);
            occupied += charged;
        }
        unchanged();
        currentStage = stage < STAGES.length ? STAGES[stage] : Stage.CLOSING;
        return operations.isEmpty() ? empty(minimum, stage == PHASES.length, false)
            : publish(operations, batchWork, occupied);
    }

    /** 方块阶段独占当前单元与解码工作区；返回 null 表示全部单元已确认，可继续后续阶段。 */
    private CreativeRestoreJob.Next nextUnit(long available, long limit, long deadline) throws IOException {
        long minimum = 512;
        boolean attempted = false;
        while (available > 0 && (!attempted || System.nanoTime() < deadline)) {
            attempted = true;
            check();
            if (!prepared.isEmpty() && available - preparedItemBytes <= content.maximumRestoreWorkspaceBytes())
                return publishUnit(limit);
            if (unit == null) {
                ConstructionUnits.Unit bounds = blocksEnded ? null : units.next();
                if (bounds == null) {
                    blocksEnded = true;
                    if (!prepared.isEmpty()) return publishUnit(limit);
                    if (outstanding != 0) return empty(512, false, true);
                    for (ConstructionSliceSpool spool : spools) if (spool != null) spool.seal(true);
                    stage++;
                    return null;
                }
                unit = attachments.open(bounds);
            }
            long[] point = deferred == null ? unit.bounds.next() : deferred;
            deferred = null;
            if (point == null) {
                try {
                    unit.close();
                } finally {
                    unit = null;
                    clearProjection();
                }
                if (!prepared.isEmpty()) return publishUnit(limit);
                continue;
            }
            Work work;
            long charged;
            try {
                if (deferredMinimum > Math.min(limit, available - preparedItemBytes))
                    throw new NeedsBytes(deferredMinimum, true);
                work = cell(point, deadline, available - preparedItemBytes);
                if (work == null) {
                    deferred = point;
                    break;
                }
                if (work.group != null && work.group.pairedSecondary()
                    || work.restoreTarget != null && BuiltinContentSemantics.PRESERVE.equals(work.restoreTarget.semanticIdentity)) {
                    deferredMinimum = 0;
                    continue;
                }
                charged = work.blockCharge();
                if (charged > available - preparedItemBytes) throw new NeedsBytes(charged, true);
            } catch (NeedsBytes needed) {
                clearReading();
                unit.restartRead();
                deferred = point;
                // 组成游标的临时峰值依赖推进位置，不能当作下一轮从头解释的固定报价。
                deferredMinimum = needed.reusable ? needed.minimum : 0;
                if (needed.minimum > limit) {
                    deferred = null;
                    deferredMinimum = 0;
                    String location = "(" + point[0] + ", " + point[1] + ", " + point[2] + ")";
                    problem(oversized("位置 " + location + " 的方块", needed.minimum, limit));
                    continue;
                }
                if (!prepared.isEmpty()) return publishUnit(limit);
                minimum = restoreBatchMinimum(needed.minimum, limit);
                break;
            } catch (CreativeRestoreJob.CapabilityGap gap) {
                clearReading();
                unit.restartRead();
                deferredMinimum = 0;
                problem(gap);
                continue;
            } catch (IOException | RuntimeException error) {
                clearReading();
                check();
                throw new IOException("来源格位准备失败 @ " + point[0] + "," + point[1] + "," + point[2], error);
            }
            deferredMinimum = 0;
            prepared.add(work);
            preparedItemBytes += charged - content.maximumRestoreWorkspaceBytes();
            total = Math.incrementExact(total);
        }
        unchanged();
        currentStage = Stage.BLOCKS;
        return empty(minimum, false, false);
    }

    /** 完整单元或已达额度的部分交接宿主，当前解码工作区由后台继续独占。 */
    private CreativeRestoreJob.Next publishUnit(long limit) throws IOException {
        unchanged();
        List<CreativeRestoreJob.Operation> result = new ArrayList<>(prepared.size());
        List<Work> work = new ArrayList<>(prepared);
        for (Work item : work) result.add(item.operation());
        // 世界提交后，现场检查和 token 已释放；确认只用逐项留存的资料及计费过的编码空间。
        long workspace = content.maximumRestoreWorkspaceBytes();
        long bytes = Math.addExact(preparedItemBytes, workspace);
        prepared.clear();
        preparedItemBytes = 0;
        currentStage = Stage.BLOCKS;
        // 宿主峰值已占半额时，下一批仍需扩容。不能沿用单元尾批的实际占用，否则批量会逐次缩水。
        long minimum = !blocksEnded && workspace >= limit / 2 && workspace < limit
            ? restoreBatchMinimum(workspace + 1, limit) : 512;
        return new CreativeRestoreJob.Next(result, minimum, false, bytes, false, new BatchCompletion(work, workspace));
    }

    private synchronized void summarizeChunkNotReady() {
        if (chunkNotReady == 0) return;
        ServerRuntime.LOG
            .warn("创造复原动作区块未就绪汇总 instance=" + facts.id + " count=" + chunkNotReady + " totalErrors=" + errors);
        chunkNotReady = 0;
    }

    @Override
    public void close() throws IOException {
        summarizeChunkNotReady();
        clearReading();
        clearProjection();
        prepared.clear();
        preparedItemBytes = 0;
        clearTileCost();
        entityMinimum = 0;
        deferred = null;
        deferredMinimum = 0;
        IOException failure = null;
        if (unit != null) try {
            unit.close();
        } catch (IOException error) {
            failure = error;
        } finally {
            unit = null;
        }
        for (int i = 0; i < spools.length; i++) if (spools[i] != null) try {
            spools[i].close();
        } catch (IOException error) {
            failure = merge(failure, error);
        } finally {
            spools[i] = null;
        }
        if (attachments != null) try {
            attachments.close();
        } catch (IOException error) {
            failure = merge(failure, error);
        } finally {
            attachmentDiagnostic = attachments.diagnostic();
            attachments = null;
        }
        if (reader != null) try {
            reader.close();
        } catch (IOException error) {
            failure = merge(failure, error);
        } finally {
            reader = null;
        }
        for (Path path : paths) if (path != null) try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            failure = merge(failure, error);
        }
        for (Path path : indexes) if (path != null) try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            failure = merge(failure, error);
        }
        if (directory != null) try {
            Files.deleteIfExists(directory);
        } catch (IOException error) {
            failure = merge(failure, error);
        }
        if (failure != null) throw failure;
    }

    private static IOException merge(IOException first, IOException next) {
        if (first == null) return next;
        first.addSuppressed(next);
        return first;
    }
}
