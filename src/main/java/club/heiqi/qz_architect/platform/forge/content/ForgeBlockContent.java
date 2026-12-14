package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.content.BuiltinContentSemantics;
import club.heiqi.qz_architect.content.vanilla.VanillaConstruction;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.construction.InventoryConstruction;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.construction.ForgeInventoryConstruction;
import club.heiqi.qz_architect.platform.forge.construction.ForgeVehicleHosts;

/** 宿主输入、编码与可用性。蓝图解释由 ContentSemantics 唯一负责。 */
public final class ForgeBlockContent {

    /** 已由共同解释完成变换的正式目标；不从恢复NBT反推，也不冒充完整Interpretation。 */
    public static final class RestoreTarget {
        public final String semanticIdentity;
        public final SemanticValue state;
        public final boolean tileEntity;

        public RestoreTarget(String semanticIdentity, SemanticValue state, boolean tileEntity) {
            this.semanticIdentity = java.util.Objects.requireNonNull(semanticIdentity);
            this.state = java.util.Objects.requireNonNull(state);
            this.tileEntity = tileEntity;
        }
    }

    /** 一次宿主调用的旧新主体；replacement在before时尚未挂载，after时必须是当前世界主体。 */
    public static final class RestoreContext {
        public final ForgeBlockContent content;
        public final RestoreTarget target;
        public final int phase, x, y, z, targetMetadata, previousMetadata;
        public final net.minecraft.world.WorldServer world;
        public final Block targetBlock, previousBlock;
        public final TileEntity previous, replacement;
        /** 本次受理的真实施工作者；旧调用缺省为 null，由内容能力明确裁决。 */
        public final java.util.UUID actor;

        public RestoreContext(ForgeBlockContent content, RestoreTarget target, int phase,
            net.minecraft.world.WorldServer world, int x, int y, int z, Block targetBlock, int targetMetadata,
            Block previousBlock, int previousMetadata, TileEntity previous, TileEntity replacement) {
            this(content, target, phase, world, x, y, z, targetBlock, targetMetadata,
                previousBlock, previousMetadata, previous, replacement, null);
        }

        public RestoreContext(ForgeBlockContent content, RestoreTarget target, int phase,
            net.minecraft.world.WorldServer world, int x, int y, int z, Block targetBlock, int targetMetadata,
            Block previousBlock, int previousMetadata, TileEntity previous, TileEntity replacement, java.util.UUID actor) {
            this.actor = actor;
            this.content = java.util.Objects.requireNonNull(content);
            this.target = java.util.Objects.requireNonNull(target);
            this.phase = phase; this.world = java.util.Objects.requireNonNull(world);
            this.x = x; this.y = y; this.z = z;
            this.targetBlock = java.util.Objects.requireNonNull(targetBlock); this.targetMetadata = targetMetadata;
            this.previousBlock = java.util.Objects.requireNonNull(previousBlock); this.previousMetadata = previousMetadata;
            this.previous = previous; this.replacement = replacement;
        }
    }

    /** 动态组合的实体没有固定的注册类。工厂只从正式目标和已定位的资料构造未挂载主体。 */
    public interface RestoreFactory {
        TileEntity create(RestoreTarget target, Block block, int metadata, NBTTagCompound tag) throws IOException;
    }

    /** 两格均由同一适配器负责。准备阶段只构造离线实体，挂载后才允许建立跨格引用。 */
    public interface PairedInstallation {
        boolean adjacent(Interpretation target, int dx, int dy, int dz);
        TileEntity prepareMember(Interpretation target, int x, int y, int z) throws IOException;
        boolean emptyCarrier(TileEntity tile) throws IOException;
        void connect(TileEntity main, TileEntity member, java.util.function.BooleanSupplier live) throws IOException;
    }

    public interface ConnectionDomain {
        ConnectionCheck open(WorldServer world, InstanceFacts instance);
    }

    public interface ConnectionCheck extends AutoCloseable {
        /** 未完成时让出当前目标；地址不可用时按单项能力缺口反馈。 */
        boolean ready(SemanticValue state, long deadline) throws HostEncodingGap;
        @Override void close();
    }

    public interface Adapter {

        default ConnectionDomain connections(SemanticValue state) { return null; }

        /** 仅按传入的固定语义组合不可变宿主能力；null表示该组合缺少能力，不读取实时注册表或修改世界。 */
        default Adapter snapshot(String identity, ContentSemantics semantics) { return this; }

        /** 现场观察与目标解释共用受理时固定的来源输入。 */
        default Adapter snapshot(String identity, ContentSemantics semantics, ForgeSourceInput sourceInput) { return snapshot(identity, semantics); }

        int encode(SemanticValue state);

        SemanticValue observe(int metadata, NBTTagCompound data);


        default String installationIdentity(String identity) { return identity; }
        /** 部分原生方块按方向分开注册；变换后的状态与元数据必须共同选择安装载体。 */
        default String installationIdentity(String identity, SemanticValue state) {
            return installationIdentity(identity);
        }
        default String problem(SemanticValue state) { return ""; }
        default java.util.List<ConstructionData.Material> materials(Interpretation value) throws IOException { return null; }
        default ConstructionData.Capability construction(ConstructionData.Capability delegate, ForgeBlockContent content) { return delegate; }
        default String installationProblem(Interpretation target, int metadata, boolean provider) { return provider == target.tileEntity ? "" : "目标附加状态与宿主安装能力不符"; }

        /** 宿主线程只读目标态支撑；null沿既有支撑规则，非null替代其裁决。坐标只读，邻域须已由调用方持有。 */
        default Boolean targetSupported(World world, int[] p, ConstructionData.Target target, ForgeBlockContent content) throws IOException { return null; }
        /** 该姿态是否必须落地。后台只据此排除已知悬空的目标，实际支撑仍由宿主检查。 */
        default boolean requiresFloor(Interpretation target) { return false; }
        default boolean internalTileEntity() { return false; }

        /** 方块声明提供实体时，按实际成员判定本格是否持有实体，与目标语义是否需要配置无关。 */
        default boolean memberOwnsTileEntity(int metadata) { return true; }
        default Interpretation observe(ForgeBlockContent content, String hostIdentity, int metadata, TileEntity tile, Interpretation target) throws IOException { return null; }

        /** 单侧正式解释的业务身份与可读字段；只对已声明、可核对的内容补充说明。 */
        default void describeSite(Interpretation subject, SiteInspection.Description details) {}

        /** 只将正式配置写入本次fresh NBT；原生运行状态在读取成功后由afterConfiguration处理。 */
        default boolean configure(TileEntity tile, NBTTagCompound tag, SemanticValue state, int metadata) throws IOException { return false; }
        /** 施工作者在受理时固定；缺省委托旧扩展，宿主在世界线程核验真实玩家。 */
        default boolean configure(TileEntity tile, NBTTagCompound tag, SemanticValue state, int metadata, java.util.UUID actor) throws IOException { return configure(tile, tag, state, metadata); }
        /** 宿主线程内只读预检原主体；返回仅供本次调用的凭据，原生读取可能重建内部对象，不持有跨动作资源。 */
        default Object prepareConfiguration(TileEntity tile, SemanticValue state, int metadata) throws IOException { return null; }
        default Object prepareConfiguration(TileEntity tile, SemanticValue state, int metadata, java.util.UUID actor) throws IOException { return prepareConfiguration(tile, state, metadata); }
        /** 原生读取成功且世界引用恢复后刷新本主体派生状态；异常直接传播，不能声明配置已完成。 */
        default void afterConfiguration(TileEntity tile, SemanticValue state, int metadata, Object token) throws IOException {}
        default void afterConfiguration(TileEntity tile, SemanticValue state, int metadata, Object token, java.util.UUID actor) throws IOException { afterConfiguration(tile, state, metadata, token); }
        /** 旧主体所有者的只读离开门禁；目标变成原版或空气时也不能绕过。 */
        default void checkRemoval(RestoreContext context) throws IOException {}
        /** 缺省仍由注册类和原生方块工厂双重核验。专用工厂自行核验原生类型及内容，不读写世界。 */
        default RestoreFactory restoreFactory() { return null; }
        /** 仅最终实体挂载前调用。接纳实时元数据变更须核实旧实体仍代表同一目标。 */
        default boolean acceptsRestoreMetadata(RestoreTarget target, int actual, TileEntity previous) throws IOException {
            return false;
        }
        /** 只读准入本次新主体；token仅在同次prepare到apply间存活，不得持有需异步释放的资源。 */
        default Object beforeRestore(RestoreContext context) throws IOException { return null; }
        /** 新主体已挂载后的原生刷新；异常表示写后结果未知，不能补调用或转成前置缺口。 */
        default void afterRestore(RestoreContext context, Object token) throws IOException {}
        /** 新增token及现场检查临时资料的纯上界；原生TE本来的构造工作区仍沿恢复计费。 */
        default long maximumRestoreWorkspaceBytes() { return 0; }
        default void clearProjected(NBTTagCompound tag, Interpretation value) {}
        default void writeTag(ForgeBlockContent content, Interpretation value, NBTTagCompound tag, SpatialTransform transform, long x, long y, long z) throws IOException {}
        default boolean customInstallation() { return false; }
        default boolean customInstallation(Mode mode) { return customInstallation(); }

        /** 只读固定现场与正式目标，声明既存所属主体配置；不能替换主体或绕过共同预检，安装器写前仍须重核确切主体。 */
        default boolean canConfigure(ConstructionData.Actual before, Mode mode, ForgeBlockContent content) { return false; }
        default club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome install(net.minecraft.world.WorldServer world, int[] p, club.heiqi.qz_architect.core.construction.ConstructionCapability.Action action, ForgeBlockContent content, java.util.UUID actor, java.util.function.BooleanSupplier live) throws IOException { throw new UnsupportedOperationException(); }
        default boolean ownerMatches(net.minecraft.world.WorldServer world, int[] p, ConstructionData.Target target, ForgeBlockContent content, java.util.UUID actor) throws IOException { return true; }

        /** 仅声明本格实际槽访问；所属主体、材料与写后回执仍由库存施工统一裁决。 */
        default club.heiqi.qz_architect.platform.forge.construction.ForgeInventoryConstruction.Access inventory(
            TileEntity tile, Interpretation owner) { return null; }
        /** 同一库存用途的固定施工作者；旧扩展继续沿无施工作者入口。 */
        default club.heiqi.qz_architect.platform.forge.construction.ForgeInventoryConstruction.Access inventory(
            TileEntity tile, Interpretation owner, java.util.UUID actor) { return inventory(tile, owner); }

        default long maximumStateBytes() {
            return 65536;
        }
    }

    private static final ContentRegistry<Adapter> LIVE = new ContentRegistry<>("host:block");
    private static final ContentRegistry<String> HOST_IDENTITIES = new ContentRegistry<>("host:block-identity");
    private static final Set<String> HOST_NAMES = new LinkedHashSet<>();
    private static final Set<String> NAMES = new LinkedHashSet<>();
    private static boolean installed;
    private final ContentRegistry<Adapter> registry;
    private final Map<String, Adapter> adapters;
    private final ContentSemantics semantics;
    private final ForgeSourceInput sourceInput;
    private final ForgeVehicleHosts.Snapshot vehicleHosts;
    private final ContentRegistry<club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.Adapter> entityHosts = club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.snapshot();
    private final long entityRevision = club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.revision();
    private final ContentRegistry<String> hostIdentities;
    private final long restoreWorkspaceBytes;

    private ForgeBlockContent(ContentRegistry<Adapter> registry, ContentSemantics semantics, ForgeSourceInput sourceInput, ForgeVehicleHosts.Snapshot vehicleHosts) {
        this.registry = registry;
        this.semantics = semantics;
        this.sourceInput = sourceInput;
        this.vehicleHosts = vehicleHosts;
        Map<String, Adapter> values = new java.util.LinkedHashMap<>();
        for (String identity : new LinkedHashSet<>(NAMES)) {
            Adapter source = registry.find(identity);
            if (source == null) continue;
            try {
                Adapter frozen = source.snapshot(identity, semantics, sourceInput);
                if (frozen != null) values.put(identity, frozen);
            } catch (RuntimeException | LinkageError failure) {
                throw new IllegalStateException("宿主内容快照装配失败：" + identity + "，provider="
                    + registry.provider(identity) + "，semantics=" + semantics.revision(), failure);
            }
        }
        this.adapters = java.util.Collections.unmodifiableMap(values);
        this.hostIdentities = HOST_IDENTITIES.snapshot();
        long maximum = 0;
        for (Adapter adapter : values.values()) {
            long bytes = adapter.maximumRestoreWorkspaceBytes();
            if (bytes < 0) throw new IllegalArgumentException("恢复生命周期工作区声明不能为负");
            maximum = Math.max(maximum, bytes);
        }
        // 旧离开门禁返回void且不保留临时资料，随后目标before/after独占同一工作区；计峰值而非累加两次。
        restoreWorkspaceBytes = maximum;
    }

    public static synchronized void register(String identity, String provider, String replaces, Adapter adapter) {
        install();
        LIVE.register(identity, provider, replaces, adapter);
        NAMES.add(identity);
    }

    /** 重发布前观察职责所有者；调用方在同一类锁内预验完整组合。 */
    public static synchronized String provider(String identity) {
        install();
        return LIVE.provider(identity);
    }

    public static synchronized long currentRevision() {
        install();
        return Math.addExact(Math.addExact(Math.addExact(LIVE.revision(), HOST_IDENTITIES.revision()), club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.revision()), Math.addExact(ForgeSourceInput.currentRevision(), Math.addExact(ForgeVehicleHosts.revision(), ContentSemantics.currentRevision())));
    }

    public static synchronized ForgeBlockContent snapshot() {
        install();
        // 不持子表锁调用Core；来源观察、目标解释与Vehicle分派共同落在同一注册窗口。
        ForgeSourceInput source = new ForgeSourceInput();
        while (true) {
            long sourceBefore = source.revision(), vehicleBefore = ForgeVehicleHosts.revision();
            // 预览、备料、辅助放置和两种建造均从这份可放置视图派生；不改变蓝图来源。
            ContentSemantics semantics = ContentSemantics.snapshot().forPlacement();
            ForgeSourceInput input = source.snapshot();
            ForgeVehicleHosts.Snapshot vehicles = ForgeVehicleHosts.snapshot();
            if (sourceBefore == input.revision() && vehicleBefore == vehicles.revision())
                return new ForgeBlockContent(LIVE.snapshot(), semantics, input, vehicles);
        }
    }

    public Adapter adapter(String identity) { return adapters.get(identity); }
    public long maximumRestoreWorkspaceBytes() { return restoreWorkspaceBytes; }

    public RestoreFactory restoreFactory(RestoreTarget target) {
        Adapter adapter = target == null ? null : adapters.get(target.semanticIdentity);
        return adapter == null || !target.tileEntity ? null : adapter.restoreFactory();
    }

    public void checkRemoval(RestoreContext context) throws IOException {
        if (context.content != this) throw new HostEncodingGap("恢复现场与固定宿主快照不符");
        String physical = (String) Block.blockRegistry.getNameForObject(context.previousBlock);
        if (physical == null) throw new HostEncodingGap("恢复旧主体缺少注册身份");
        Adapter previous = adapters.get(semanticIdentity(physical));
        if (previous != null) previous.checkRemoval(context);
    }

    public Object beforeRestore(RestoreContext context) throws IOException {
        if (context.content != this) throw new HostEncodingGap("恢复目标与固定宿主快照不符");
        Adapter target = adapters.get(context.target.semanticIdentity);
        return target == null ? null : target.beforeRestore(context);
    }

    public void afterRestore(RestoreContext context, Object token) throws IOException {
        if (context.content != this) throw new HostEncodingGap("恢复写后与固定宿主快照不符");
        Adapter target = adapters.get(context.target.semanticIdentity);
        if (target != null) target.afterRestore(context, token);
    }
    public club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.Adapter entityAdapter(String identity) { return entityHosts.find(identity); }
    public ForgeVehicleHosts.Snapshot vehicleHosts() { return vehicleHosts; }
    public java.util.List<ConstructionData.Material> materials(Interpretation content) throws IOException {
        club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.Adapter entity = entityHosts.find(content.identity);
        if (entity != null) return entity.materials(content);
        if (vehicleHosts.identities().contains(content.identity) || vehicleHosts.adapter(content.identity) != null)
            return ForgeVehicleInput.materials(content, vehicleHosts.adapter(content.identity));
        Adapter adapter = adapters.get(content.identity);
        java.util.List<ConstructionData.Material> materials = adapter == null ? null : adapter.materials(content);
        return materials == null ? club.heiqi.qz_architect.platform.forge.construction.ForgeChestNames.materials(content) : materials;
    }

    public ContentSemantics semantics() {
        return semantics;
    }

    public long revision() {
        return Math.addExact(Math.addExact(Math.addExact(registry.revision(), hostIdentities.revision()), entityRevision), Math.addExact(sourceInput.revision(), Math.addExact(vehicleHosts.revision(), semantics.revision())));
    }

    public Set<String> identities() {
        return semantics.identities();
    }

    public long maximumStateBytes() {
        long maximum = 65536;
        for (String identity : semantics.identities()) {
            Adapter adapter = adapters.get(identity);
            if (adapter != null) maximum = Math.max(maximum, adapter.maximumStateBytes());
        }
        return maximum;
    }

    public boolean supports(ContentRecord record) {
        String identity = identity(record);
        return identity != null && semantics.identities()
            .contains(identity);
    }

    public ContentRegistry<ConstructionData.Capability> construction(SpatialTransform transform) {
        ContentRegistry<ConstructionData.Capability> result = VanillaConstruction.registry(semantics, semantics.identities(), transform);
        for (String identity : new String[] { "minecraft:chest", "minecraft:trapped_chest" })
            result.register(identity, "qz:forge-chest", result.provider(identity), new club.heiqi.qz_architect.platform.forge.construction.ForgeChestNames(
                (club.heiqi.qz_architect.core.construction.ConstructionCapability) result.find(identity)));
        for (String identity : club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.IDENTITIES)
            result.register(identity, "qz:entity", result.provider(identity), new club.heiqi.qz_architect.platform.forge.construction.ForgeEntityConstruction(entityHosts, vehicleHosts));
        for (String identity : vehicleHosts.identities())
            result.register(identity, "qz:entity", result.provider(identity), new club.heiqi.qz_architect.platform.forge.construction.ForgeEntityConstruction(entityHosts, vehicleHosts));
        for (String identity : semantics.identities()) if (entityHosts.find(identity) != null)
            result.register(identity, "qz:entity", result.provider(identity), new club.heiqi.qz_architect.platform.forge.construction.ForgeEntityConstruction(entityHosts, vehicleHosts));
        for (String identity : semantics.identities()) {
            Adapter adapter = adapters.get(identity);
            if (adapter != null && result.find(identity) != null) {
                ConstructionData.Capability capability = adapter.construction(result.find(identity), this);
                if (capability != result.find(identity)) result.register(identity, "qz:host-content", result.provider(identity), capability);
            }
        }
        result.register(InventoryConstruction.CONTRACT, "qz:inventory", null, new ForgeInventoryConstruction());
        return result;
    }

    private static void install() {
        if (installed) return;
        installed = true;
        // 宿主用不可见的空气外观表示保留格，施工层仍按独立的语义身份跳过它。
        add(BuiltinContentSemantics.PRESERVE, new Adapter() {
            @Override
            public int encode(SemanticValue state) {
                return 0;
            }

            @Override
            public String installationIdentity(String identity) {
                return "minecraft:air";
            }

            @Override
            public SemanticValue observe(int metadata, NBTTagCompound data) {
                return SemanticValue.properties();
            }
        });
        ContentSemantics.registerInput("forge:1.7.10", "qz:forge", null, new ForgeSourceInput());
        ContentSemantics.registerInput("forge:entity:1.7.10", "qz:forge", null, new ForgePlaceableEntityInput());
        ContentSemantics.registerInput("forge:vehicle:1.7.10", "qz:forge", null, new ForgeVehicleInput());
        ContentSemantics.registerInput("forge:unknown-entity", "qz:forge", null, new ContentSemantics.InputMapper() {
            public boolean accepts(ContentRecord record) { return ContentRecord.ENTITY.equals(record.ref.partition) && "forge:entity_source".equals(record.contract); }
            public ContentRecord project(ContentRecord record, ContentRecord context) {
                SemanticValue data = SemanticFields.get(record.value, "data");
                if (data == null) data = SemanticValue.properties();
                data = SemanticFields.with(data, "semantic_gap", SemanticValue.text("旧实体来源尚未声明独立行为语义"));
                return new ContentRecord(record.ref, record.contract, SemanticFields.with(record.value, "data", data));
            }
        });
        for (String identity : VanillaSpatialContracts.identities()
            .keySet()) {
            Block block = registered(identity);
            if (block == null) continue;
            add(identity, new HostCodec(identity));
        }
    }

    private static void add(String contract, Adapter adapter) {
        LIVE.register(contract, "qz:forge", null, adapter);
        NAMES.add(contract);
    }

    private static Block registered(String identity) {
        Block block = (Block) Block.blockRegistry.getObject(identity);
        return block != null && identity.equals(Block.blockRegistry.getNameForObject(block)) ? block : null;
    }

    public static String identity(ContentRecord record) {
        if (record == null) return null;
        return ContentRecord.ENTRY.equals(record.ref.partition) ? record.contract
            : SemanticFields.text(source(record), "identity");
    }

    public static SemanticValue source(ContentRecord record) {
        return ForgeSourceInput.source(record);
    }

    public static ContentRecord project(ContentRecord record, ContentRecord sourceContext) throws IOException {
        return ContentSemantics.snapshot().project(record, sourceContext);
    }

    public static void registerHostIdentity(String hostIdentity, String provider, String replaces, String semanticIdentity) { HOST_IDENTITIES.register(hostIdentity, provider, replaces, semanticIdentity); HOST_NAMES.add(hostIdentity); }
    public Set<String> hostAliases() { return java.util.Collections.unmodifiableSet(new LinkedHashSet<>(HOST_NAMES)); }
    public String semanticIdentity(String hostIdentity) { String identity = hostIdentities.find(hostIdentity); return identity == null ? hostIdentity : identity; }
    public String installationIdentity(String identity) { Adapter adapter = adapters.get(identity); return adapter == null ? identity : adapter.installationIdentity(identity); }
    public String installationIdentity(String identity, SemanticValue state) {
        Adapter adapter = adapters.get(identity);
        return adapter == null ? identity : adapter.installationIdentity(identity, state);
    }

    public String installationIdentity(Interpretation value) {
        return installationIdentity(value.identity, value.state);
    }

    public String installationIdentity(ContentRecord record) {
        return installationIdentity(identity(record), record.value);
    }

    public int encode(Interpretation value) {
        return value == null || !value.semanticComplete ? -1 : encode(value.identity, value.state);
    }

    public int encode(String identity, SemanticValue state) {
        if (state == null || !configurationProblem(identity, state).isEmpty() || SemanticFields.get(state, "local_basis") != null
            || SemanticFields.get(state, "semantic_gap") != null) return -1;
        for (Map.Entry<String, SemanticValue> field : state.propertyValues()
            .entrySet())
            if (field.getKey()
                .startsWith("material_")
                || field.getKey()
                    .startsWith("moving_")) {
                        String nested = SemanticFields.text(field.getValue(), "identity");
                        if (nested == null || encode(nested, SemanticFields.get(field.getValue(), "state")) < 0)
                            return -1;
                    }
        if (identity.equals("minecraft:piston_extension")) {
            SemanticValue nested = SemanticFields.get(state, "moving_outer");
            if (nested == null) nested = SemanticFields.get(state, "moving_content");
            return nested == null ? -1
                : encode(SemanticFields.text(nested, "identity"), SemanticFields.get(nested, "state"));
        }
        Adapter adapter = adapters.get(identity);
        return adapter == null ? -1 : adapter.encode(state);
    }

    public String configurationProblem(String identity, SemanticValue state) {
        Adapter adapter = adapters.get(identity);
        String problem = adapter == null ? "" : adapter.problem(state);
        if (!problem.isEmpty()) return problem;
        if (club.heiqi.qz_architect.content.vanilla.VanillaChestNames.supports(identity))
            return club.heiqi.qz_architect.platform.forge.construction.ForgeChestNames.problem(identity, state);
        if (club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(identity)) return ForgeSignText.problem(state);
        if (!identity.equals("minecraft:beacon")) return "";
        return ForgeBeaconEffects.problem(state);
    }

    /** 宿主内部实体是实现载体；内容配置、安装工厂与实际成员角色在同一适配器裁决。 */
    public String installationProblem(Interpretation target, int metadata, boolean provider) {
        String configuration = configurationProblem(target.identity, target.state);
        if (!configuration.isEmpty()) return configuration;
        Adapter adapter = adapters.get(target.identity);
        return adapter == null ? provider == target.tileEntity ? "" : "目标附加状态与宿主安装能力不符" : adapter.installationProblem(target, metadata, provider);
    }
    public boolean requiresFloor(Interpretation target) {
        Adapter adapter = adapters.get(target.identity);
        return adapter != null && adapter.requiresFloor(target);
    }

    /** 依目标正式身份分发，同一施工用途沿已取得的适配器快照判断现场支撑。 */
    public Boolean targetSupported(World world, int[] p, ConstructionData.Target target) throws IOException {
        Adapter adapter = target.interpretation == null ? null : adapters.get(target.interpretation.identity);
        return adapter == null ? null : adapter.targetSupported(world, p, target, this);
    }
    public boolean internalTileEntity(Interpretation target) { Adapter adapter = target == null ? null : adapters.get(target.identity); return adapter != null && adapter.internalTileEntity(); }
    public boolean customInstallation(String identity) { Adapter adapter = adapters.get(identity); return adapter != null && adapter.customInstallation(); }
    public boolean customInstallation(String identity, Mode mode) { Adapter adapter = adapters.get(identity); return adapter != null && adapter.customInstallation(mode); }
    public boolean canConfigure(ConstructionData.Actual before, Mode mode) {
        Adapter adapter = before.target.interpretation == null ? null : adapters.get(before.target.interpretation.identity);
        return adapter != null && adapter.canConfigure(before, mode, this);
    }
    public club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome install(net.minecraft.world.WorldServer world, int[] p, club.heiqi.qz_architect.core.construction.ConstructionCapability.Action action, java.util.UUID actor, java.util.function.BooleanSupplier live) throws IOException { return adapters.get(action.identity).install(world, p, action, this, actor, live); }
    public boolean ownerMatches(net.minecraft.world.WorldServer world, int[] p, ConstructionData.Target target, java.util.UUID actor) throws IOException { Adapter adapter = target.interpretation == null ? null : adapters.get(target.interpretation.identity); return adapter == null || adapter.ownerMatches(world, p, target, this, actor); }

    public int metadata(ContentRecord record) throws IOException {
        return encode(semantics.interpret(record, SpatialTransform.identity(1, 1, 1)));
    }

    private Adapter observationAdapter(String hostIdentity, Interpretation target) {
        return target != null && hostIdentity.equals(installationIdentity(target))
            ? adapters.get(target.identity) : adapters.get(semanticIdentity(hostIdentity));
    }

    public boolean memberOwnsTileEntity(String hostIdentity, int metadata, boolean provider, Interpretation target) {
        if (!provider) return false;
        Adapter adapter = observationAdapter(hostIdentity, target);
        return adapter == null || adapter.memberOwnsTileEntity(metadata);
    }

    public Interpretation observeContent(String hostIdentity, int metadata, TileEntity tile) throws IOException {
        return observeContent(hostIdentity, metadata, tile, null);
    }

    /** 同一实际宿主可按目标已声明的原版门契约观察；默认观察仍采用宿主的正式契约。 */
    public Interpretation observeContent(String hostIdentity, int metadata, TileEntity tile, Interpretation target)
        throws IOException {
        Adapter adapter = observationAdapter(hostIdentity, target);
        if (adapter != null) {
            Interpretation observed = adapter.observe(this, hostIdentity, metadata, tile, target);
            if (observed != null) return observed;
        }
        String identity = semanticIdentity(hostIdentity);
        NBTTagCompound data = null;
        if (tile != null && (hostIdentity.equals("minecraft:flower_pot") || hostIdentity.equals("minecraft:skull") || hostIdentity.equals("minecraft:noteblock") || identity.equals("minecraft:beacon") || club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(hostIdentity))) { data = new NBTTagCompound(); tile.writeToNBT(data); }
        SemanticValue state = sourceInput.observeContent(identity, metadata, data);
        if (club.heiqi.qz_architect.content.vanilla.VanillaChestNames.supports(identity)) {
            String name = club.heiqi.qz_architect.platform.forge.construction.ForgeChestNames.name(tile);
            state = SemanticFields.with(state, name == null ? "semantic_gap" : "name",
                SemanticValue.text(name == null ? "现场箱体不是精确原版TileEntityChest" : name));
        }
        state = SemanticFields.with(state, "block_entity", SemanticValue.bool(tile != null));
        return semantics.interpret(
            new ContentRecord(new RecordRef(ContentRecord.ENTRY, 0), identity, state),
            SpatialTransform.identity(1, 1, 1));
    }

    public SemanticValue observe(String identity, int metadata, TileEntity tile) {
        try {
            return observeContent(identity, metadata, tile).comparisonState();
        } catch (IOException error) {
            throw new IllegalArgumentException("宿主现场映射失败：" + identity, error);
        }
    }

    public static final class HostEncodingGap extends IOException {

        public HostEncodingGap(String reason) {
            super(reason);
        }
    }

    /** 已经变换的正式实体姿态回写；roll、反射和未知行为由宿主缺口反馈。 */
    public NBTTagCompound encodeEntity(Interpretation value, NBTTagCompound source) throws IOException {
        if (!value.semanticComplete) throw new HostEncodingGap(value.problem);
        club.heiqi.qz_architect.platform.forge.construction.ForgeEntityHosts.Adapter entity = entityHosts.find(value.identity);
        if (entity != null) return entity.encode(value);
        NBTTagCompound extended = vehicleHosts.encode(value);
        if (extended != null) return extended;
        if (club.heiqi.qz_architect.content.vanilla.VanillaVehicles.IDENTITIES.contains(value.identity)) return ForgeVehicleInput.encode(value, vehicleHosts.adapter(value.identity));
        if (club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.IDENTITIES.contains(value.identity))
            return ForgePlaceableEntityInput.encode(value);
        SemanticValue pose = SemanticFields.get(value.state, "pose");
        if (pose == null) throw new IOException("实体解释缺少正式pose");
        float[] angles = club.heiqi.qz_architect.core.space.EntityPose.yawPitch(pose);
        if (angles == null) throw new HostEncodingGap("当前宿主实体仅支持yaw/pitch，目标姿态含roll或反射");
        if (!value.identity.equals("minecraft:item")) throw new HostEncodingGap("当前宿主尚未声明该实体的输出能力：" + value.identity);
        SemanticValue data = SemanticFields.get(value.state, "data"),
            properties = SemanticFields.get(data, "properties");
        NBTTagCompound tag = source == null ? new NBTTagCompound() : (NBTTagCompound) source.copy();
        if (properties != null) tag = ForgeSemanticNbt.compound(properties);
        SemanticValue item = SemanticFields.get(data, "item");
        if (item == null) throw new IOException("正式掉落物缺少item");
        tag.setString("id", "Item");
        tag.setTag("Item", ForgeInventoryCodec.itemTag(item));
        double[] point = club.heiqi.qz_architect.core.space.EntityPose.position(pose);
        net.minecraft.nbt.NBTTagList position = new net.minecraft.nbt.NBTTagList();
        for (double coordinate : point) position.appendTag(new net.minecraft.nbt.NBTTagDouble(coordinate));
        tag.setTag("Pos", position);
        net.minecraft.nbt.NBTTagList rotation = new net.minecraft.nbt.NBTTagList();
        for (float angle : angles) rotation.appendTag(new net.minecraft.nbt.NBTTagFloat(angle));
        tag.setTag("Rotation", rotation);
        return tag;
    }

    /** 正式字段覆盖来源副本，来源只补充未被正式解释的字段；这里不重新解释蓝图。 */
    public NBTTagCompound encodeTag(Interpretation value, NBTTagCompound source, SpatialTransform transform,
        long localX, long localY, long localZ) throws IOException {
        if (!value.semanticComplete) throw new HostEncodingGap("内容语义存在明确缺口：" + value.problem);
        SemanticValue state = value.state, properties = SemanticFields.get(state, "properties");
        // 只读观测保留在正式解释中，不能作为宿主NBT字段或迫使普通方块生成块实体资料。
        if (SemanticFields.get(properties, "qz:observations") != null) {
            properties = SemanticFields.without(properties, "qz:observations");
            if (!value.tileEntity && properties.propertyValues().isEmpty()) return null;
        }
        if (!value.tileEntity && properties == null) return null;
        NBTTagCompound tag = source == null ? new NBTTagCompound() : (NBTTagCompound) source.copy();
        if (properties != null) tag = ForgeSemanticNbt.compound(properties);
        clearProjected(tag, value);
        SemanticValue recordItem = SemanticFields.get(state, "record_item");
        if (recordItem != null) {
            NBTTagCompound record = ForgeInventoryCodec.itemTag(recordItem);
            tag.setTag("RecordItem", record);
            tag.setInteger("Record", record.getShort("id") & 65535);
        }
        if (value.identity.equals("minecraft:flower_pot")) {
            String identity = SemanticFields.text(state, "pot_item");
            Item item = identity == null || identity.isEmpty() ? null : registeredItem(identity);
            tag.setInteger("Item", item == null ? 0 : Item.getIdFromItem(item));
            tag.setInteger("Data", SemanticFields.integer(state, "pot_damage", 0));
        }
        if (value.identity.equals("minecraft:skull")) {
            tag.setByte("SkullType", (byte) SemanticFields.integer(state, "skull_type", 0));
            tag.setByte("Rot", (byte) SemanticFields.integer(state, "skull_rotation", 0));
        }
        if (value.identity.equals("minecraft:noteblock"))
            tag.setByte("note", (byte) SemanticFields.integer(state, "note", 0));
        if (club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(value.identity)) ForgeSignText.write(tag, state);
        if (value.identity.equals("minecraft:beacon")) ForgeBeaconEffects.write(tag, state);
        SemanticValue moving = SemanticFields.get(state, "moving_content");
        if (moving != null) {
            String nested = SemanticFields.text(moving, "identity");
            Block block = registered(installationIdentity(nested));
            if (block == null) throw new HostEncodingGap("宿主缺少被移动内容：" + nested);
            tag.setInteger("blockId", Block.getIdFromBlock(block));
            int movedMetadata = encode(nested, SemanticFields.get(moving, "state"));
            if (movedMetadata < 0) throw new HostEncodingGap("宿主不能编码被移动内容姿态：" + nested);
            tag.setInteger("blockData", movedMetadata);
            writeDirection(tag, state, "facing", "facing", false);
        }
        SemanticValue copied = SemanticFields.get(state, "material_BlockID");
        if (copied != null) {
            String nested = SemanticFields.text(copied, "identity");
            Interpretation interpreted = semantics.interpret(
                new ContentRecord(new RecordRef(ContentRecord.ENTRY, 0), nested, SemanticFields.get(copied, "state")),
                SpatialTransform.identity(1, 1, 1));
            interpreted = new Interpretation(
                interpreted.identity,
                interpreted.state,
                interpreted.tileEntity,
                interpreted.materials,
                interpreted.returned,
                interpreted.role,
                interpreted.hasCompanion
                    ? new int[] { interpreted.companionX, interpreted.companionY, interpreted.companionZ }
                    : null,
                interpreted.dependent,
                interpreted.problem,
                interpreted.localState,
                interpreted.localBasis(),
                interpreted.components,
                ContentSemantics.transformRelations(interpreted.relations, transform),
                interpreted.semanticComplete,
                interpreted.pairing);
            NBTTagCompound nestedTag = encodeTag(interpreted, null, transform, localX, localY, localZ);
            if (nestedTag == null) tag.removeTag("copiedTileEntity");
            else {
                long[] point = transform.cell(localX, localY, localZ);
                nestedTag.setInteger("x", Math.toIntExact(point[0]));
                nestedTag.setInteger("y", Math.toIntExact(point[1]));
                nestedTag.setInteger("z", Math.toIntExact(point[2]));
                tag.setTag("copiedTileEntity", nestedTag);
            }
        }
        SemanticValue inventory = SemanticFields.get(state, "inventory");
        if (inventory != null) tag.setTag("Inventory", ForgeInventoryCodec.write(inventory, "IntSlot", true));
        SemanticValue ordinary = SemanticFields.get(state, "ordinary_inventory");
        if (ordinary != null) tag.setTag("Items", ForgeInventoryCodec.write(ordinary, "Slot", false));
        SemanticValue fluids = SemanticFields.get(state, "fluids");
        if (fluids != null && fluids.type == SemanticValue.Type.PROPERTIES)
            for (Map.Entry<String, SemanticValue> fluid : fluids.propertyValues()
                .entrySet()) {
                    NBTTagCompound encoded = ForgeSemanticNbt.compound(fluid.getValue());
                    String name = encoded.getString("FluidName");
                    if (!encoded.hasKey("FluidName", 8) || name.isEmpty()
                        || !encoded.hasKey("Amount", 3)
                        || encoded.getInteger("Amount") < 0) throw new IOException("正式流体记录无效：" + fluid.getKey());
                    if (net.minecraftforge.fluids.FluidRegistry.getFluid(name) == null)
                        throw new HostEncodingGap("宿主缺少流体：" + name);
                    tag.setTag(fluid.getKey(), encoded);
                }
        Adapter adapter = adapters.get(value.identity);
        if (adapter != null) adapter.writeTag(this, value, tag, transform, localX, localY, localZ);
        String type = vanillaTile(installationIdentity(value));
        if (type != null) tag.setString("id", type);
        else if (!tag.hasKey("id", 8)) throw new HostEncodingGap("正式内容缺少宿主实体类型：" + value.identity);
        return tag;
    }

    /** 已由正式字段接管的原始同义键不再作为缺省来源；未知扩展键继续由properties保留。 */
    private void clearProjected(NBTTagCompound tag, Interpretation value) {
        SemanticValue state = value.state;
        String identity = value.identity;
        Adapter adapter = adapters.get(identity);
        if (adapter != null) adapter.clearProjected(tag, value);
        if (ForgeSourceInput.ordinarySlots(identity) >= 0 || SemanticFields.get(state, "ordinary_inventory") != null)
            remove(tag, "Items");
        switch (identity) {
            case "minecraft:jukebox":
                remove(tag, "Record", "RecordItem");
                break;
            case "minecraft:flower_pot":
                remove(tag, "Item", "Data");
                break;
            case "minecraft:skull":
                remove(tag, "SkullType", "Rot");
                break;
            case "minecraft:noteblock":
                remove(tag, "note");
                break;
            case "minecraft:piston_extension":
                remove(tag, "blockId", "blockData", "facing");
                break;
            default:
                break;
        }
    }

    private static void remove(NBTTagCompound tag, String... keys) {
        for (String key : keys) tag.removeTag(key);
    }

    private static String vanillaTile(String identity) {
        switch (identity) {
            case "minecraft:chest":
            case "minecraft:trapped_chest":
                return "Chest";
            case "minecraft:furnace":
            case "minecraft:lit_furnace":
                return "Furnace";
            case "minecraft:noteblock":
                return "Music";
            case "minecraft:standing_sign":
            case "minecraft:wall_sign":
                return "Sign";
            case "minecraft:skull":
                return "Skull";
            case "minecraft:flower_pot":
                return "FlowerPot";
            case "minecraft:enchanting_table":
                return "EnchantTable";
            case "minecraft:piston_extension":
                return "Piston";
            case "minecraft:hopper":
                return "Hopper";
            case "minecraft:brewing_stand":
                return "Cauldron";
            case "minecraft:dispenser":
                return "Trap";
            case "minecraft:dropper":
                return "Dropper";
            case "minecraft:unpowered_comparator":
            case "minecraft:powered_comparator":
                return "Comparator";
            case "minecraft:beacon":
                return "Beacon";
            case "minecraft:command_block":
                return "Control";
            case "minecraft:daylight_detector":
                return "DLDetector";
            case "minecraft:jukebox":
                return "RecordPlayer";
            case "minecraft:ender_chest":
                return "EnderChest";
            default:
                return null;
        }
    }

    private static long[] relation(SemanticValue relation, SpatialTransform transform) throws IOException {
        long[] point = new long[3];
        for (int i = 0; i < 3; i++) {
            SemanticValue value = SemanticFields.get(relation, new String[] { "x", "y", "z" }[i]);
            if (value == null || value.type != SemanticValue.Type.LONG) throw new IOException("正式关系坐标缺失");
            point[i] = value.bits();
        }
        return point;
    }

    private static void writeDirection(NBTTagCompound tag, SemanticValue state, String key, String target,
        boolean shortValue) {
        String value = SemanticFields.text(state, key);
        String[] sides = { "down", "up", "north", "south", "west", "east" };
        for (int i = 0; i < sides.length; i++) if (sides[i].equals(value)) {
            if (shortValue) tag.setShort(target, (short) i);
            else tag.setInteger(target, i);
            return;
        }
    }

    private static Item registeredItem(String identity) throws IOException {
        Object item = Item.itemRegistry.getObject(identity);
        if (!(item instanceof Item) || !identity.equals(Item.itemRegistry.getNameForObject(item)))
            throw new HostEncodingGap("宿主缺少物品：" + identity);
        return (Item) item;
    }

    private static final class HostCodec implements Adapter {
        private final String identity;
        private final ForgeSourceInput sourceInput;
        HostCodec(String identity) { this(identity, new ForgeSourceInput()); }
        private HostCodec(String identity, ForgeSourceInput sourceInput) { this.identity = identity; this.sourceInput = sourceInput; }
        @Override public Adapter snapshot(String identity, ContentSemantics semantics, ForgeSourceInput sourceInput) {
            return new HostCodec(identity, sourceInput);
        }

        @Override
        public boolean requiresFloor(Interpretation target) {
            return VanillaSpatialContracts.kind(identity) == VanillaSpatialContracts.Kind.RAIL;
        }

        @Override
        public int encode(SemanticValue state) {
            if (state == null || state.type != SemanticValue.Type.PROPERTIES) return -1;
            // 先采用显式姿态，缺省字段只作兜底。例如石英柱给出 axis 和 surface，
            // 不能把缺省的 up、variant 补齐后提前匹配成普通石英块。
            int fallback = -1;
            for (int metadata = 0; metadata < 16; metadata++) {
                SemanticValue expected = ForgeVanillaStateCodec.decodeSpatial(identity, metadata);
                if (expected == null) continue;
                boolean matches = true;
                boolean implicit = false;
                for (Map.Entry<String, SemanticValue> field : expected.propertyValues().entrySet()) {
                    SemanticValue actual = SemanticFields.get(state, field.getKey());
                    if (actual == null) {
                        implicit = true;
                        if (field.getKey().equals("variant")) actual = SemanticValue.intValue(0);
                        if (field.getKey().equals("up")) actual = SemanticValue.text("up");
                    }
                    if (!field.getValue().equals(actual)) {
                        matches = false;
                        break;
                    }
                }
                if (!matches) continue;
                if (!implicit) return metadata;
                if (fallback < 0) fallback = metadata;
            }
            return fallback;
        }
        public SemanticValue observe(int metadata, NBTTagCompound data) { try { return sourceInput.observeContent(identity, metadata, data); } catch (IOException error) { throw new IllegalArgumentException("宿主状态映射失败", error); } }
    }
}
