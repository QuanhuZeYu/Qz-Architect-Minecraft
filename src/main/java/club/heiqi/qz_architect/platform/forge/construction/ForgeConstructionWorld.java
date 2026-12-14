package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.block.Block;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Disposition;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.platform.forge.DedicatedAccess;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 宿主端口执行已声明动作；完整安装组在一次有界宿主机会执行，结果未知时保留现场与已扣材料。 */
public final class ForgeConstructionWorld implements ConstructionCapability.Source {

    /** 仅由平台Service提供已授权施工人的身份与即时活性；核心不持有玩家或权限类型。 */
    public static final class PlayerContext {
        private final com.mojang.authlib.GameProfile profile;
        private final java.util.function.BooleanSupplier valid;

        public PlayerContext(com.mojang.authlib.GameProfile profile, java.util.function.BooleanSupplier valid) {
            this.profile = java.util.Objects.requireNonNull(profile);
            this.valid = java.util.Objects.requireNonNull(valid);
        }
    }

    private final Thread host = Thread.currentThread();
    private final ForgeMetadataStorage metadataStorage = new ForgeMetadataStorage();
    private final club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content;
    private final ForgeMaterialSupplies.Snapshot supplies;
    private final InstanceFacts fixed;
    private final Mode mode;
    private final WorldServer world;
    private final DedicatedAccess access;
    // 已由Service授权的当前施工玩家；仅新车受理写owner，动态观察构造不提供此上下文。
    private final PlayerContext player;
    private final ForgeConstructionChunks chunks;
    private final ForgeBlockPlacement placement;
    private final ForgeConnectionChecks connections;
    private final long cellBytes;
    private boolean closed;

    public ForgeConstructionWorld(InstanceFacts fixed, WorldServer world, Mode mode) {
        this(fixed, world, mode, club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.snapshot());
    }

    public ForgeConstructionWorld(InstanceFacts fixed, WorldServer world, Mode mode,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content) {
        this(fixed, world, mode, content, null);
    }

    public ForgeConstructionWorld(InstanceFacts fixed, WorldServer world, Mode mode,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content, PlayerContext player) {
        this(fixed, world, mode, content, player, ForgeMaterialSupplies.snapshot());
    }

    public ForgeConstructionWorld(InstanceFacts fixed, WorldServer world, Mode mode,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content, PlayerContext player,
        ForgeMaterialSupplies.Snapshot supplies) {
        this.content = content;
        this.supplies = java.util.Objects.requireNonNull(supplies);
        this.player = player;
        if (world == null || world.isRemote || world.provider.dimensionId != fixed.dimension)
            throw new IllegalArgumentException("建造实例世界不符");
        this.fixed = fixed;
        this.mode = java.util.Objects.requireNonNull(mode);
        this.world = world;
        access = player == null
            ? new DedicatedAccess(world, fixed.owner, DedicatedAccess.Use.INSPECT)
            : new DedicatedAccess(world, player.profile.getId(), DedicatedAccess.Use.BUILD, player.valid);
        vehicle = new ForgeVehicleConstruction.Binding(access);
        this.connections = new ForgeConnectionChecks(world, fixed, content);
        this.chunks = new ForgeConstructionChunks(world);
        this.placement = new ForgeBlockPlacement(world, chunks, error -> {
            updateProblem.accept(error);
            club.heiqi.qz_architect.platform.forge.ServerRuntime.LOG.error("[construction-update] 已执行动作的宿主更新失败", error);
        });
        long longest = 0;
        for (Object block : Block.blockRegistry) {
            String name = (String) Block.blockRegistry.getNameForObject(block);
            if (name != null) longest = Math.max(longest, name.length());
        }
        this.cellBytes = Math
            .addExact(Math.addExact(224L, Math.multiplyExact(longest, 2L)), content.maximumStateBytes());
    }

    @Override
    public long maximumCellBytes() {
        return cellBytes;
    }

    private void requireHost() throws IOException {
        if (Thread.currentThread() != host) throw new IllegalStateException("建造世界访问必须在服务器宿主线程");
        if (closed) throw new IOException("建造世界用途已关闭");
    }

    int[] position(Target target) throws IOException {
        long[] p = fixed.transform.cell(target.x, target.y, target.z);
        if (p[0] < -30000000 || p[0] >= 30000000
            || p[2] < -30000000
            || p[2] >= 30000000
            || p[1] < 0
            || p[1] >= world.getHeight()) throw new IOException("建造世界坐标越界");
        return new int[] { Math.toIntExact(p[0]), Math.toIntExact(p[1]), Math.toIntExact(p[2]) };
    }

    private final ForgeVehicleConstruction.Binding vehicle;
    private Target preparing;
    private boolean preparingWindow;
    private String preparationProblem = "";
    private List<int[]> regions = Collections.emptyList();

    @Override
    public boolean prepare(Target target) throws IOException {
        return prepare(target, System.nanoTime() + club.heiqi.qz_architect.platform.forge.ForgeJobDriver.budgetNanos());
    }

    @Override
    public boolean prepare(Target target, long deadline) throws IOException {
        requireHost();
        vehicle.retain(target);
        if (world.captureBlockSnapshots) throw new IOException("世界正在捕获其他动作快照，不能发起建造");
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition)) {
            if (!placement.flush(deadline)) return false;
            preparationProblem = "";
            try {
                boolean ready = ForgeEntityConstruction.prepare(world, target, chunks, deadline, content, access);
                preparingWindow = !ready;
                return ready;
            } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap | ForgeConstructionChunks.CapacityGap gap) {
                preparationProblem = gap.getMessage();
                chunks.close();
                return true;
            }
        }
        int[] anchor = position(target);
        access.require(anchor[0], anchor[1], anchor[2]);
        boolean append = placement.accepts(anchor[0], anchor[2]);
        for (Target member : target.members) {
            int[] point = position(member);
            access.require(point[0], point[1], point[2]);
            append &= placement.accepts(point[0], point[2]);
        }
        if (!append && !placement.flush(deadline)) return false;
        if (preparing != target) {
            List<int[]> next = new ArrayList<>();
            region(next, target);
            for (Target member : target.members) region(next, member);
            regions = Collections.unmodifiableList(next);
            preparing = target;
            preparationProblem = "";
        }
        // 自由组合可以相距很远；只准备各成员邻域，逐区块取得而不填满整组包围矩形。
        preparingWindow = false;
        try {
            boolean ready = connections.ready(target.interpretation, deadline);
            for (Target member : target.members) {
                if (!ready) break;
                ready = connections.ready(member.interpretation, deadline);
            }
            if (ready) ready = chunks.retainRegions(regions, deadline);
            preparingWindow = !ready;
            return ready;
        } catch (ForgeConstructionChunks.CapacityGap | ForgeBlockContent.HostEncodingGap gap) {
            preparationProblem = gap.getMessage();
            chunks.close();
            return true;
        }
    }

    private void region(List<int[]> result, Target target) throws IOException {
        int[] p = position(target);
        int x = p[0] & ~15, z = p[2] & ~15;
        // 同一块内续写时占用集合保持完整，先前dirty列的传播邻域不会被下一格释放。
        result.add(new int[] { (x - 18) >> 4, (z - 18) >> 4, (x + 33) >> 4, (z + 33) >> 4 });
    }

    Actual at(Target target, int[] p) throws IOException {
        access.require(p[0], p[1], p[2]);
        if (target.content != null && club.heiqi.qz_architect.core.construction.InventoryConstruction.CONTRACT.equals(target.content.contract))
            return ForgeInventoryConstruction.read(world, p, target, content, player == null ? fixed.owner : player.profile.getId());
        Block block = world.getBlock(p[0], p[1], p[2]);
        String name = (String) Block.blockRegistry.getNameForObject(block);
        if (name == null) throw new IOException("现场方块缺少注册身份");
        boolean support = ForgeBlockInstallation.supported(content, world, p, target);
        int sourceToken = world.getBlockMetadata(p[0], p[1], p[2]);
        boolean tileEntity = world.getTileEntity(p[0], p[1], p[2]) != null;
        Interpretation observed = content
            .observeContent(name, sourceToken, world.getTileEntity(p[0], p[1], p[2]), target.interpretation);
        String problem = observed != null && name.equals(observed.identity)
            && (content.internalTileEntity(target.interpretation)
                || club.heiqi.qz_architect.content.vanilla.VanillaChestNames.supports(name)) ? observed.problem : "";
        if (observed != null && content.customInstallation(observed.identity)) problem = observed.problem;
        if (target.interpretation != null) {
            String installation = content.installationIdentity(target.interpretation);
            Object available = installation == null ? null : Block.blockRegistry.getObject(installation);
            int encoded = content.encode(target.interpretation);
            if (!(available instanceof Block) || !installation.equals(Block.blockRegistry.getNameForObject(available)))
                problem = "当前宿主缺少目标方块安装能力";
            else if (encoded < 0) {
                problem = content.configurationProblem(target.interpretation.identity, target.interpretation.state);
                if (problem.isEmpty()) problem = "当前宿主不能编码目标语义姿态";
            }
            else {
                String installationProblem = content
                    .installationProblem(target.interpretation, encoded, ((Block) available).hasTileEntity(encoded));
                if (!installationProblem.isEmpty()) problem = installationProblem;
                for (club.heiqi.qz_architect.core.construction.ConstructionData.Material material : content.materials(target.interpretation)) {
                    String supplyProblem = supplies.problem(material);
                    if (!supplyProblem.isEmpty()) {
                        problem = supplyProblem;
                        break;
                    }
                }
            }
        }
        return new Actual(
            target,
            observed == null ? content.semanticIdentity(name) : observed.identity,
            observed == null ? null : observed.comparisonState(),
            sourceToken,
            observed == null ? tileEntity : observed.tileEntity,
            support,
            Collections.emptyList(),
            !tileEntity && (block.isAir(world, p[0], p[1], p[2]) || block.isReplaceable(world, p[0], p[1], p[2])),
            problem);
    }

    @Override
    public Actual read(Target target) throws IOException {
        requireHost();
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition)) {
            if (!preparationProblem.isEmpty()) return new Actual(target, "qz:unknown_entity",
                club.heiqi.qz_architect.core.content.SemanticValue.properties(), 0, false, false, Collections.emptyList(), false, preparationProblem);
            return ForgeVehicleConstruction.accepts(target, content.vehicleHosts()) ? ForgeVehicleConstruction.observe(world, target, chunks, false, vehicle, content.vehicleHosts())
                : ForgeEntityConstruction.observe(world, target, chunks, false, content, access);
        }
        if (preparing == target && !preparationProblem.isEmpty())
            return new Actual(target, "", null, 0, false, false, Collections.emptyList(), false, preparationProblem);
        int[] p = position(target);
        if (!chunks.holds(p[0], p[2])) throw new IllegalStateException("建造现场在所需区块准备完成前读取");
        Actual current = at(target, p);
        if (target.members.isEmpty()) return current;
        List<Actual> members = new ArrayList<>();
        for (Target member : target.members) members.add(at(member, position(member)));
        return new Actual(
            target,
            current.identity,
            current.state,
            current.sourceToken,
            current.tileEntity,
            current.solidSupport,
            members,
            current.replaceable,
            current.problem);
    }

    /** 观察不申请票据、不触发加载；支撑及成员邻域未加载时返回未知。 */
    public Actual observeLoaded(Target target) throws IOException {
        requireHost();
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition))
            return ForgeVehicleConstruction.accepts(target, content.vehicleHosts()) ? ForgeVehicleConstruction.observe(world, target, chunks, true, vehicle, content.vehicleHosts())
                : ForgeEntityConstruction.observe(world, target, chunks, true, content, access);
        List<Target> members = new ArrayList<>();
        members.add(target);
        members.addAll(target.members);
        for (Target member : members) {
            int[] p = position(member);
            access.require(p[0], p[1], p[2]);
            for (int x = (p[0] - 1) >> 4; x <= (p[0] + 1) >> 4; x++)
                for (int z = (p[2] - 1) >> 4; z <= (p[2] + 1) >> 4; z++)
                    if (!world.getChunkProvider().chunkExists(x, z)) return null;
        }
        Actual current = at(target, position(target));
        if (target.members.isEmpty()) return current;
        List<Actual> observed = new ArrayList<>();
        for (Target member : target.members) observed.add(at(member, position(member)));
        return new Actual(target, current.identity, current.state, current.sourceToken, current.tileEntity,
            current.solidSupport, observed, current.replaceable, current.problem);
    }

    private boolean live() {
        if (closed) return false;
        if (player == null) return true;
        access.requireActive();
        return (world.func_73046_m().isDedicatedServer() || player.valid.getAsBoolean())
            && ForgeBlockInstallation.findActor(world, player.profile.getId()) != null;
    }

    private static Outcome unchanged(String reason) {
        return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), reason);
    }

    @Override
    public Outcome execute(Action action) throws IOException {
        requireHost();
        access.requireWriter();
        if (!live()) return unchanged("当前施工玩家授权已失效，未发起写入");
        for (club.heiqi.qz_architect.core.construction.ConstructionData.Material material : action.materials) {
            String problem = supplies.problem(material);
            if (!problem.isEmpty()) return unchanged(problem);
        }
        if (world.captureBlockSnapshots) return unchanged("世界正在捕获其他动作，未发起写入");
        if (action.operation == ConstructionCapability.Operation.ENTITY)
            return ForgeVehicleConstruction.accepts(action.target, content.vehicleHosts()) ? ForgeVehicleConstruction.execute(world, action, chunks, this::live, vehicle, player == null ? null : player.profile, content.vehicleHosts())
                : ForgeEntityConstruction.execute(world, action, chunks, this::live, content, access);
        if (action.operation == ConstructionCapability.Operation.INVENTORY
            && club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(action.target.ref.partition))
            return ForgeVehicleConstruction.execute(world, action, chunks, this::live, vehicle, player == null ? null : player.profile, content.vehicleHosts());
        if (action.operation == ConstructionCapability.Operation.INVENTORY) {
            int[] p = position(action.target);
            access.require(p[0], p[1], p[2]);
            if (!chunks.holds(p[0], p[2])) throw new IOException("库存动作必需区块未持有占用");
            return ForgeInventoryConstruction.execute(world, p, action, content,
                player == null ? null : player.profile.getId(), () -> {
                    access.require(p[0], p[1], p[2]);
                    return live();
                });
        }
        return new ForgePlacementGroup(this, world, chunks, placement, metadataStorage, content, mode,
            player == null ? null : player.profile.getId(), this::live, action).execute();
    }

    private java.util.function.Consumer<Throwable> updateProblem = error -> {};

    @Override
    public void onUpdateProblem(java.util.function.Consumer<Throwable> listener) {
        updateProblem = java.util.Objects.requireNonNull(listener);
    }

    @Override
    public boolean flush(long deadline) throws IOException { return placement.flush(deadline); }

    @Override
    public boolean pendingUpdates() { return placement.pending(); }

    @Override
    public void shutdown() throws IOException { placement.shutdown(); }

    @Override
    public String diagnostics() { return placement.diagnostics(); }

    @Override
    public void release() {
        if (Thread.currentThread() != host) throw new IllegalStateException("区块释放必须在宿主线程");
        if (preparingWindow || placement.pending()) return;
        preparing = null;
        regions = Collections.emptyList();
        preparationProblem = "";
        chunks.close();
    }

    @Override
    public void close() {
        if (closed) return;
        RuntimeException failure = null;
        try { placement.close(); }
        catch (IOException error) { failure = new java.io.UncheckedIOException("建造世界更新收尾失败", error); }
        catch (RuntimeException error) { failure = error; }
        finally {
            vehicle.clear();
            connections.close();
            preparingWindow = false;
            preparing = null;
            regions = Collections.emptyList();
            try { chunks.close(); }
            catch (RuntimeException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        closed = true;
        if (failure != null) throw failure;
    }
}
