package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityHanging;
import net.minecraft.entity.item.EntityItemFrame;
import net.minecraft.entity.item.EntityPainting;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryCodec;
import club.heiqi.qz_architect.platform.forge.content.ForgePlaceableEntityInput;

/** 实体只在现有Source执行边界提交；不拆除冲突，不把现场满足记作自身执行。 */
public final class ForgeEntityConstruction implements ConstructionCapability {
    /** 宿主单项观察的明确访问额度；超过后反馈UNKNOWN，防密集实体区阻塞tick，不裁剪成空现场。 */
    private static final int MAX_ENTITY_VISITS = 1024;
    private final club.heiqi.qz_architect.core.content.ContentRegistry<ForgeEntityHosts.Adapter> entities;
    private final ForgeVehicleHosts.Snapshot vehicles;
    public ForgeEntityConstruction() { this(ForgeEntityHosts.snapshot(), ForgeVehicleHosts.snapshot()); }
    public ForgeEntityConstruction(club.heiqi.qz_architect.core.content.ContentRegistry<ForgeEntityHosts.Adapter> entities) { this(entities, ForgeVehicleHosts.snapshot()); }
    public ForgeEntityConstruction(club.heiqi.qz_architect.core.content.ContentRegistry<ForgeEntityHosts.Adapter> entities, ForgeVehicleHosts.Snapshot vehicles) {
        this.entities = entities.snapshot();
        this.vehicles = java.util.Objects.requireNonNull(vehicles);
    }
    @Override public Result compare(ContentRecord target, Actual actual, Mode mode) { return plan(target, actual, mode, false).result; }
    @Override public Plan planStatic(ContentRecord target, Actual actual, Mode mode, boolean force) { return plan(target, actual, mode, force); }
    @Override public Plan plan(ContentRecord record, Actual actual, Mode mode, boolean force) {
        Interpretation value = actual.target.interpretation;
        if (value == null || !value.semanticComplete || value.problem != null && !value.problem.isEmpty())
            return new Plan(Result.of(Status.UNSUPPORTED, value == null ? "实体缺少正式解释" : value.problem), null);
        ForgeEntityHosts.Adapter adapter = entities.find(value.identity);
        if (adapter != null) try {
            String problem = adapter.installationProblem(value);
            if (!problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, problem), null);
        } catch (IOException gap) { return new Plan(Result.of(Status.UNSUPPORTED, gap.getMessage()), null); }
        if (!actual.problem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, actual.problem), null);
        if (value.comparisonState().equals(SemanticFields.get(actual.state, "entity")))
            return new Plan(Result.of(Status.SATISFIED, "现场实体完整匹配"), null);
        if (!actual.replaceable || !actual.solidSupport)
            return new Plan(Result.of(Status.CONFLICT, "实体目标占用、支撑或已有内容冲突，保留现场"), null);
        try {
            if (vehicles.accepts(actual.target) && vehicles.adapter(value.identity) == null) throw new ForgeBlockContent.HostEncodingGap("宿主缺少车辆安装能力：" + value.identity);
            String hostProblem = vehicles.accepts(actual.target) ? vehicles.adapter(value.identity).problem(value.identity) : "";
            if (!hostProblem.isEmpty()) return new Plan(Result.of(Status.UNSUPPORTED, hostProblem), null);
            Action action = new Action(Operation.ENTITY, Collections.singletonList(new Placement(actual.target,
                value.identity, value.state, false, actual)), false, adapter != null ? adapter.materials(value) : ForgeVehicleConstruction.accepts(actual.target, vehicles)
                    ? club.heiqi.qz_architect.platform.forge.content.ForgeVehicleInput.materials(value, vehicles.adapter(value.identity)) : ForgePlaceableEntityInput.materials(value), Collections.emptyList());
            return new Plan(Result.of(Status.NEEDED, "安装可生存实体"), action);
        } catch (IOException gap) {
            return new Plan(Result.of(Status.UNSUPPORTED, gap.getMessage()), null);
        }
    }

    /** 默认构造没有试画读世界；选定motive后才计算一次精确目标几何。 */
    static EntityHanging create(WorldServer world, Target target, ForgeVehicleHosts.Snapshot vehicles) throws IOException {
        Interpretation content = target.interpretation;
        if (content == null || !VanillaPlaceableEntities.IDENTITIES.contains(content.identity))
            throw new ForgeBlockContent.HostEncodingGap("宿主未声明该可摆放实体");
        SemanticValue state = content.state;
        EntityHanging entity;
        if (VanillaPlaceableEntities.PAINTING.equals(content.identity)) {
            EntityPainting painting = new EntityPainting(world);
            EntityPainting.EnumArt found = null;
            for (EntityPainting.EnumArt art : EntityPainting.EnumArt.values())
                if (art.title.equals(SemanticFields.text(state, "motive"))) found = art;
            if (found == null || found.sizeX != SemanticFields.integer(state, "width", 0)
                || found.sizeY != SemanticFields.integer(state, "height", 0))
                throw new ForgeBlockContent.HostEncodingGap("当前宿主无法表达目标画幅");
            painting.art = found;
            entity = painting;
        } else {
            EntityItemFrame frame = new EntityItemFrame(world);
            SemanticValue item = SemanticFields.get(state, "item");
            if (item != null) {
                ItemStack stack = ForgePlaceableEntityInput.displayedItem(item);
                if (stack == null || stack.stackSize != 1) throw new ForgeBlockContent.HostEncodingGap("展示物不可重建为精确一件物品");
                // 候选仅验证物品可重建；DataWatcher设置会通知世界，实际赋值必须留在execute边界。
            }
            int rotation = SemanticFields.integer(state, "rotation", -1);
            if (rotation < 0 || rotation > 3) throw new ForgeBlockContent.HostEncodingGap("展示框旋转超出宿主范围");
            entity = frame;
        }
        long[] anchor = VanillaPlaceableEntities.anchor(state);
        if (anchor[0] < -30000000 || anchor[0] >= 30000000 || anchor[2] < -30000000 || anchor[2] >= 30000000
            || anchor[1] < 0 || anchor[1] >= world.getHeight()) throw new ForgeBlockContent.HostEncodingGap("实体锚点超出宿主坐标范围");
        entity.field_146063_b = Math.toIntExact(anchor[0]); entity.field_146064_c = Math.toIntExact(anchor[1]);
        entity.field_146062_d = Math.toIntExact(anchor[2]);
        int direction = SemanticFields.integer(state, "direction", -1);
        if (direction < 0 || direction > 3) throw new ForgeBlockContent.HostEncodingGap("实体挂载方向不可表达");
        entity.setDirection(direction);
        if (!normalBehavior(entity, false, vehicles)) throw new ForgeBlockContent.HostEncodingGap("新实体包含当前未支持的持久或扩展行为");
        double[] position = EntityPose.position(SemanticFields.get(state, "pose"));
        if (entity.posX != position[0] || entity.posY != position[1] || entity.posZ != position[2])
            throw new ForgeBlockContent.HostEncodingGap("宿主挂载几何与目标连续位置不符");
        return entity;
    }

    private static Entity candidate(WorldServer world, Target target, ForgeEntityHosts.Adapter adapter, ForgeVehicleHosts.Snapshot vehicles) throws IOException {
        if (adapter == null) return create(world, target, vehicles);
        String problem = adapter.installationProblem(target.interpretation);
        if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        Entity entity = adapter.create(world, target, vehicles);
        if (entity == null || entity.worldObj != world || entity.addedToChunk || entity.isDead)
            throw new IOException("实体候选违反未入世界的构造合同：" + target.interpretation.identity);
        double[] point = EntityPose.position(SemanticFields.get(target.interpretation.state, "pose"));
        if (entity.posX != point[0] || entity.posY != point[1] || entity.posZ != point[2])
            throw new IOException("实体候选位置与正式目标不符：" + target.interpretation.identity);
        AxisAlignedBB box = entity.boundingBox;
        if (box == null || !Double.isFinite(box.minX) || !Double.isFinite(box.maxX) || !Double.isFinite(box.minY)
            || !Double.isFinite(box.maxY) || !Double.isFinite(box.minZ) || !Double.isFinite(box.maxZ)
            || box.minX < -30000000 || box.maxX >= 30000000 || box.minZ < -30000000 || box.maxZ >= 30000000
            || box.minY < 0 || box.maxY >= world.getHeight() || box.maxX - box.minX > 16
            || box.maxY - box.minY > 16 || box.maxZ - box.minZ > 16)
            throw new ForgeBlockContent.HostEncodingGap("实体候选边界超出宿主范围或局部观察额度");
        return entity;
    }

    static int[] region(Entity entity) {
        AxisAlignedBB box = entity.boundingBox;
        // 查询直接遍历已持有Chunk中的分段列表；覆盖MAX_ENTITY_RADIUS，避免漏掉跨chunk大实体。
        double radius = Math.max(1, net.minecraft.world.World.MAX_ENTITY_RADIUS);
        int[] area = new int[] { MathHelper.floor_double(Math.min(box.minX, box.maxX) - radius) >> 4,
            MathHelper.floor_double(Math.min(box.minZ, box.maxZ) - radius) >> 4,
            MathHelper.floor_double(Math.max(box.minX, box.maxX) + radius) >> 4,
            MathHelper.floor_double(Math.max(box.minZ, box.maxZ) + radius) >> 4 };
        if ((long) (area[2] - area[0] + 1) * (area[3] - area[1] + 1) > 64)
            throw new IllegalArgumentException("实体局部区块工作集超过64");
        return area;
    }

    static boolean prepare(WorldServer world, Target target, ForgeConstructionChunks chunks, long deadline, ForgeBlockContent content) throws IOException {
        if (ForgeVehicleConstruction.accepts(target, content.vehicleHosts())) return ForgeVehicleConstruction.prepare(world, target, chunks, deadline, content.vehicleHosts());
        if (target.interpretation == null || !target.interpretation.semanticComplete) return true;
        return chunks.retainRegions(Collections.singletonList(region(candidate(world, target, content.entityAdapter(target.interpretation.identity), content.vehicleHosts()))), deadline);
    }

    private static final java.lang.reflect.Field DROP_CHANCE = field(EntityItemFrame.class, "itemDropChance", "field_82337_e"),
        CUSTOM_DATA = field(Entity.class, "customEntityData"), EXTENSIONS = field(Entity.class, "extendedProperties"),
        INVULNERABLE = field(Entity.class, "invulnerable", "field_83001_bt");

    private static java.lang.reflect.Field field(Class<?> type, String... names) {
        for (String name : names) try {
            java.lang.reflect.Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException missing) { /* 在开发名和运行时SRG名之间选择。 */ }
        return null;
    }

    private static Object read(java.lang.reflect.Field field, Object value) throws IOException {
        if (field == null) throw new ForgeBlockContent.HostEncodingGap("实体只读行为字段当前不可访问");
        try { return field.get(value); }
        catch (IllegalAccessException failure) { throw new IOException("实体只读行为字段访问失败", failure); }
    }

    public static NBTTagCompound entityData(Entity entity) throws IOException { return (NBTTagCompound) read(CUSTOM_DATA, entity); }

    public static boolean normalBehavior(Entity entity) throws IOException { return normalBehavior(entity, false); }

    public static boolean normalBehavior(Entity entity, boolean intrinsicInvulnerable) throws IOException {
        return normalBehavior(entity, intrinsicInvulnerable, ForgeVehicleHosts.snapshot());
    }

    public static boolean normalBehavior(Entity entity, boolean intrinsicInvulnerable, ForgeVehicleHosts.Snapshot vehicles) throws IOException {
        // 原模组内生seat固定覆写为无敌，来源持久Invulnerable仍须为false；其它扩展行为逐项保留门槛。
        if (entity.isEntityInvulnerable() && !intrinsicInvulnerable || (Boolean) read(INVULNERABLE, entity)) return false;
        Object data = read(CUSTOM_DATA, entity), extensions = read(EXTENSIONS, entity);
        if (!vehicles.extensions(entity, (java.util.Map<?, ?>) extensions) || data != null && !((NBTTagCompound) data).hasNoTags()
            && !vehicles.derivedData(entity, (NBTTagCompound) data)) return false;
        return !(entity instanceof EntityItemFrame) || Float.floatToRawIntBits((Float) read(DROP_CHANCE, entity)) == Float.floatToRawIntBits(1F);
    }

    /** 只比较目标已计费的字段；不序列化现场Entity，不触发扩展saveNBTData，也不复制任意大现场Item tag。 */
    private static boolean matchesEntity(EntityHanging entity, Interpretation wanted, ForgeVehicleHosts.Snapshot vehicles) throws IOException {
        SemanticValue state = wanted.state;
        Class<?> implementation = VanillaPlaceableEntities.PAINTING.equals(wanted.identity) ? EntityPainting.class : EntityItemFrame.class;
        if (entity.getClass() != implementation || !normalBehavior(entity, false, vehicles)
            || entity.hangingDirection != SemanticFields.integer(state, "direction", -1)
            || !VanillaPlaceableEntities.matchesRotation(entity.hangingDirection, entity.rotationYaw, entity.rotationPitch)) return false;
        long[] anchor = VanillaPlaceableEntities.anchor(state);
        double[] point = EntityPose.position(SemanticFields.get(state, "pose"));
        if (entity.field_146063_b != anchor[0] || entity.field_146064_c != anchor[1] || entity.field_146062_d != anchor[2]
            || entity.posX != point[0] || entity.posY != point[1] || entity.posZ != point[2]
            || entity.getWidthPixels() != SemanticFields.integer(state, "width", 0)
            || entity.getHeightPixels() != SemanticFields.integer(state, "height", 0)) return false;
        if (entity instanceof EntityPainting) {
            if (!((EntityPainting) entity).art.title.equals(SemanticFields.text(state, "motive"))) return false;
        } else {
            EntityItemFrame frame = (EntityItemFrame) entity;
            if (frame.getRotation() != SemanticFields.integer(state, "rotation", -1)) return false;
            SemanticValue item = SemanticFields.get(state, "item");
            ItemStack actual = frame.getDisplayedItem();
            if (item == null) {
                if (actual != null) return false;
            } else {
                ItemStack desired = ForgePlaceableEntityInput.displayedItem(item);
                if (actual == null || actual.stackSize != 1 || actual.getItem() != desired.getItem()
                    || actual.getItemDamage() != desired.getItemDamage() || !ItemStack.areItemStackTagsEqual(desired, actual)) return false;
            }
        }
        return true;
    }

    // 1.7.10的setDirection在薄法向生成min>max；查询须有序，两份相同反向盒直接intersectsWith会漏掉自身。
    // 原版实体的boundingBox保持原样，候选相交按标量比较，避免为每个现场实体分配查询盒。
    private static boolean intersects(AxisAlignedBB first, AxisAlignedBB second) {
        return first != null && second != null
            && Math.max(first.minX, first.maxX) > Math.min(second.minX, second.maxX)
            && Math.min(first.minX, first.maxX) < Math.max(second.minX, second.maxX)
            && Math.max(first.minY, first.maxY) > Math.min(second.minY, second.maxY)
            && Math.min(first.minY, first.maxY) < Math.max(second.minY, second.maxY)
            && Math.max(first.minZ, first.maxZ) > Math.min(second.minZ, second.maxZ)
            && Math.min(first.minZ, first.maxZ) < Math.max(second.minZ, second.maxZ);
    }

    /** 观察只消费已存在区块；数量超过限额保持未知，不创建整世界实体列表。 */
    static Actual observe(WorldServer world, Target target, ForgeConstructionChunks chunks, boolean loadedOnly, ForgeBlockContent content) throws IOException {
        if (ForgeVehicleConstruction.accepts(target, content.vehicleHosts())) return ForgeVehicleConstruction.observe(world, target, chunks, loadedOnly, null, content.vehicleHosts());
        if (target.interpretation == null || !target.interpretation.semanticComplete) return new Actual(target, "qz:unknown_entity",
            SemanticValue.properties(), 0, false, false, Collections.emptyList(), false,
            target.interpretation == null ? "实体缺少正式解释" : target.interpretation.problem);
        EntityObservation observation = new EntityObservation(world, target, content);
        for (int x = observation.region[0]; x <= observation.region[2]; x++) for (int z = observation.region[1]; z <= observation.region[3]; z++) {
            if (loadedOnly && !world.getChunkProvider().chunkExists(x, z)) return null;
            if (!loadedOnly && !chunks.holds(x << 4, z << 4)) throw new IOException("实体占用查询区域未完整持有");
        }
        Actual terminal = observation.observeEntities(world);
        if (terminal != null) return terminal;
        observation.collision |= blockCollision(world, observation.wanted, observation.box);
        List<SemanticValue> support = new ArrayList<>();
        boolean supported = observeSupport(world, observation.wanted, support);
        return observation.actual(supported, support);
    }

    /** 一次只读观察独占候选几何与匹配事实，不跨执行边界缓存现场。 */
    private static final class EntityObservation {
        private final Target target;
        private final ForgeEntityHosts.Adapter adapter;
        private final ForgeVehicleHosts.Snapshot vehicles;
        private final Entity wanted;
        private final int[] region;
        private final AxisAlignedBB box;
        private SemanticValue occupant;
        private SemanticValue matched;
        private boolean collision;

        private EntityObservation(WorldServer world, Target target, ForgeBlockContent content) throws IOException {
            this.target = target;
            adapter = content.entityAdapter(target.interpretation.identity);
            vehicles = content.vehicleHosts();
            wanted = candidate(world, target, adapter, vehicles);
            region = region(wanted);
            AxisAlignedBB raw = wanted.boundingBox;
            box = AxisAlignedBB.getBoundingBox(Math.min(raw.minX, raw.maxX), Math.min(raw.minY, raw.maxY),
                Math.min(raw.minZ, raw.maxZ), Math.max(raw.minX, raw.maxX), Math.max(raw.minY, raw.maxY), Math.max(raw.minZ, raw.maxZ));
        }

        private Actual observeEntities(WorldServer world) throws IOException {
            AxisAlignedBB nearby = box.expand(.25, .25, .25);
            double radius = Math.max(1, net.minecraft.world.World.MAX_ENTITY_RADIUS);
            int low = Math.max(0, MathHelper.floor_double((box.minY - radius) / 16));
            int high = Math.min(15, MathHelper.floor_double((box.maxY + radius) / 16));
            int visited = 0;
            for (int x = region[0]; x <= region[2]; x++) for (int z = region[1]; z <= region[3]; z++) {
                Chunk chunk = world.getChunkFromChunkCoords(x, z);
                for (int section = low; section <= high; section++) for (Object object : chunk.entityLists[section]) {
                    if (++visited > MAX_ENTITY_VISITS) return new Actual(target, "qz:unknown_entity", SemanticValue.properties(), 0, false,
                        false, Collections.emptyList(), false, "实体现场局部查询超过有界额度");
                    Entity entity = (Entity) object;
                    if (entity.isDead || !intersects(entity.boundingBox, nearby)) continue;
                    AxisAlignedBB otherBox = entity.getBoundingBox(), collisionBox = wanted.getCollisionBox(entity);
                    if (intersects(otherBox, box) || intersects(collisionBox, box)) collision = true;
                    if (adapter == null && !(entity instanceof EntityHanging) || !intersects(entity.boundingBox, box)) continue;
                    // 第二个占用立即形成冲突；只需保留首个实体的完整指纹。
                    if (occupant != null) return new Actual(target, "qz:entity_conflict",
                        SemanticValue.properties(SemanticValue.property("overlap", SemanticValue.bool(true))), 0, false,
                        true, Collections.emptyList(), false);
                    boolean matches = adapter == null ? matchesEntity((EntityHanging) entity, target.interpretation, vehicles)
                        : adapter.matches(entity, target.interpretation, vehicles);
                    if (matches) matched = target.interpretation.comparisonState();
                    occupant = SemanticValue.properties(SemanticValue.property("uuid", SemanticValue.text(entity.getUniqueID().toString())),
                        SemanticValue.property("state", matched == null ? SemanticValue.text(entity.getClass().getName()) : matched));
                }
            }
            return null;
        }

        private Actual actual(boolean supported, List<SemanticValue> support) {
            List<SemanticValue> observed = occupant == null ? Collections.emptyList() : Collections.singletonList(occupant);
            SemanticValue snapshot = SemanticValue.properties(SemanticValue.property("occupants", SemanticValue.list(observed)),
                SemanticValue.property("supports", SemanticValue.list(support)), SemanticValue.property("collision", SemanticValue.bool(collision)));
            if (matched != null) snapshot = SemanticFields.with(snapshot, "entity", matched);
            return new Actual(target, matched != null ? target.interpretation.identity : "minecraft:air",
                snapshot, 0, false, supported, Collections.emptyList(), occupant == null && !collision);
        }
    }

    private static boolean blockCollision(WorldServer world, Entity wanted, AxisAlignedBB box) {
        boolean collision = false;
        List<AxisAlignedBB> boxes = new ArrayList<>();
        for (int x = MathHelper.floor_double(box.minX); x <= MathHelper.floor_double(box.maxX); x++)
            for (int y = MathHelper.floor_double(box.minY) - 1; y <= MathHelper.floor_double(box.maxY); y++)
                for (int z = MathHelper.floor_double(box.minZ); z <= MathHelper.floor_double(box.maxZ); z++) {
                    if (y < 0 || y >= world.getHeight()) {
                        collision = true;
                        continue;
                    }
                    Block block = world.getBlock(x, y, z);
                    block.addCollisionBoxesToList(world, x, y, z, box, boxes, wanted);
                    if (!boxes.isEmpty()) collision = true;
                    boxes.clear();
                }
        return collision;
    }

    private static boolean observeSupport(WorldServer world, Entity wanted, List<SemanticValue> support) {
        if (!(wanted instanceof EntityHanging)) return true;
        boolean supported = true;
        EntityHanging hanging = (EntityHanging) wanted;
        int widthPixels = hanging.getWidthPixels(), heightPixels = hanging.getHeightPixels();
        int width = Math.max(1, widthPixels / 16), height = Math.max(1, heightPixels / 16);
        int sx = MathHelper.floor_double(wanted.posX - widthPixels / 32F), sy = MathHelper.floor_double(wanted.posY - heightPixels / 32F),
            sz = MathHelper.floor_double(wanted.posZ - widthPixels / 32F);
        boolean alongX = hanging.hangingDirection == 0 || hanging.hangingDirection == 2;
        for (int u = 0; u < width; u++) for (int v = 0; v < height; v++) {
            int x = alongX ? sx + u : hanging.field_146063_b,
                y = sy + v, z = alongX ? hanging.field_146062_d : sz + u;
            if (y < 0 || y >= world.getHeight()) {
                supported = false;
                continue;
            }
            Block block = world.getBlock(x, y, z);
            supported &= block.getMaterial().isSolid();
            support.add(SemanticValue.text(x + "," + y + "," + z + ":" + Block.blockRegistry.getNameForObject(block) + ":" + world.getBlockMetadata(x, y, z)));
        }
        return supported;
    }

    public static boolean usable(Entity entity, ForgeConstructionChunks chunks, java.util.function.BooleanSupplier live) {
        if (!live.getAsBoolean()) return false;
        int[] area = region(entity);
        for (int x = area[0]; x <= area[2]; x++) for (int z = area[1]; z <= area[3]; z++)
            if (!chunks.holds(x << 4, z << 4)) return false;
        return true;
    }

    private static Outcome lostOwnership() {
        return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
            "实体通知或受理期间宿主用途已关闭或区块占用释放，保留预扣待核对");
    }

    static Outcome execute(WorldServer world, Action action, ForgeConstructionChunks chunks,
        java.util.function.BooleanSupplier live, ForgeBlockContent content) throws IOException {
        if (ForgeVehicleConstruction.accepts(action.target, content.vehicleHosts())) return ForgeVehicleConstruction.execute(world, action, chunks, live, null, null, content.vehicleHosts());
        Actual current = observe(world, action.target, chunks, false, content);
        if (!current.problem.isEmpty() || !current.replaceable || !current.solidSupport
            || !Objects.equals(current.state, action.expected.state))
            return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), "实体现场已变化，保留现场");
        ForgeEntityHosts.Adapter adapter = content.entityAdapter(action.target.interpretation.identity);
        Entity entity = candidate(world, action.target, adapter, content.vehicleHosts());
        if (!usable(entity, chunks, live)) return lostOwnership();
        if (entity instanceof EntityItemFrame) {
            EntityItemFrame frame = (EntityItemFrame) entity;
            SemanticValue item = SemanticFields.get(action.state, "item");
            if (item != null) {
                frame.setDisplayedItem(ForgePlaceableEntityInput.displayedItem(item));
                if (!usable(entity, chunks, live)) return lostOwnership();
            }
            frame.setItemRotation(SemanticFields.integer(action.state, "rotation", 0));
            if (!usable(entity, chunks, live)) return lostOwnership();
        }
        if (!usable(entity, chunks, live)) return lostOwnership();
        boolean accepted = world.spawnEntityInWorld(entity);
        if (!usable(entity, chunks, live)) return lostOwnership();
        if (!accepted) {
            // setter通知与Forge受理事件已经触达世界；false不能证明没有副作用，保留预扣待核对。
            return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
                "宿主未确认实体安装，事件已触达，保留预扣待核对");
        }
        boolean matches = adapter == null ? matchesEntity((EntityHanging) entity, action.target.interpretation, content.vehicleHosts())
            : adapter.matches(entity, action.target.interpretation, content.vehicleHosts());
        boolean complete = !entity.isDead && world.getEntityByID(entity.getEntityId()) == entity && matches;
        if (!complete) return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
            "实体受理后的身份或完整状态未获确认，保留预扣待核对");
        return new Outcome(Disposition.APPLIED, true, action.materials, Collections.emptyList(), "");
    }
}
