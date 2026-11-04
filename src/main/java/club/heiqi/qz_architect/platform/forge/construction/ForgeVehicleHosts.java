package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityMinecart;
import net.minecraft.entity.item.EntityBoat;
import net.minecraft.entity.item.EntityMinecartEmpty;
import net.minecraft.entity.item.EntityMinecartChest;
import net.minecraft.entity.item.EntityMinecartFurnace;
import net.minecraft.entity.item.EntityMinecartTNT;
import net.minecraft.entity.item.EntityMinecartHopper;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.content.vanilla.VanillaVehicles;

/** 车辆实现与正常生命周期的宿主职责；原版与扩展共用精确身份注册。 */
public final class ForgeVehicleHosts {
    public interface Adapter {
        Class<?> implementation(String identity) throws IOException;
        default Entity create(WorldServer world, String identity) throws IOException { try { return (Entity) implementation(identity).getConstructor(net.minecraft.world.World.class).newInstance(world); } catch (ReflectiveOperationException error) { throw new IOException("创建车辆失败：" + identity, error); } }
        default Entity create(WorldServer world, Target target) throws IOException { return create(world, target.interpretation.identity); }
        default boolean configuration(Entity entity) throws IOException { return defaults(entity); }
        default boolean defaults(Entity entity) throws IOException { return vanillaDefaults(entity); }
        default boolean sourceDefaults(String identity, String sourceClass, NBTTagCompound tag) throws IOException {
            if (tag.hasKey("ForgeData") && (!tag.hasKey("ForgeData", 10) || !tag.getCompoundTag("ForgeData").hasNoTags())) return false;
            if (VanillaVehicles.BOAT.equals(identity)) return !tag.hasKey("ForgeData");
            net.minecraft.nbt.NBTTagList motion = tag.getTagList("Motion", 6);
            if (motion.tagCount() != 3) return false;
            for (int axis = 0; axis < 3; axis++) if (motion.func_150309_d(axis) != 0) return false;
            return true;
        }
        default void sourceFields(String sourceClass, NBTTagCompound tag, Set<String> fields) {}
        default void encodeDefaults(String identity, NBTTagCompound tag) throws IOException { if (VanillaVehicles.TNT.equals(identity)) tag.setInteger("TNTFuse", -1); }
        default String problem(String identity) throws IOException { implementation(identity); return ""; }
        default java.util.List<Material> materials(Interpretation value) throws IOException { return null; }
        default NBTTagCompound encode(Interpretation value) throws IOException { return null; }
        default boolean boat() { return false; }
        default boolean customCreation() { return false; }
        default boolean ignoreOccupant(Entity entity, WorldServer world) throws IOException { return false; }
        default Outcome execute(WorldServer world, Action action, ForgeConstructionChunks chunks, BooleanSupplier live) throws IOException { return null; }
        default void initializeOwner(Entity entity, com.mojang.authlib.GameProfile player) throws IOException {}
        default boolean ownedBy(Entity entity, com.mojang.authlib.GameProfile player) throws IOException { return true; }
        default void activate(Entity entity) throws IOException {}
    }
    public interface Behavior {
        default boolean extensions(Entity entity, Map<?, ?> properties) throws IOException { return properties == null || properties.isEmpty(); }
        default boolean derivedData(Entity entity, NBTTagCompound data) throws IOException { return false; }
        default Entity captureOwner(Entity entity, WorldServer world, Chunk chunk, CaptureRequest request) throws IOException { return null; }
    }
    private static final ContentRegistry<Boolean> IDENTITIES = new ContentRegistry<>("content:vehicle");
    private static final Set<String> NAMES = new java.util.LinkedHashSet<>();
    private static final ContentRegistry<Adapter> REGISTRY = new ContentRegistry<>("host:vehicle");
    private static final ContentRegistry<java.util.function.Supplier<String>> SOURCES = new ContentRegistry<>("source:vehicle");
    private static final List<Behavior> BEHAVIORS = new ArrayList<>();
    private static final String[] SOURCE_NAMES = { "Boat", "MinecartRideable", "MinecartChest", "MinecartFurnace", "MinecartTNT", "MinecartHopper" };
    private static final Class<?>[] TYPES = { EntityBoat.class, EntityMinecartEmpty.class, EntityMinecartChest.class, EntityMinecartFurnace.class, EntityMinecartTNT.class, EntityMinecartHopper.class };
    static { for (int i = 0; i < TYPES.length; i++) { final Class<?> type = TYPES[i]; String identity = VanillaVehicles.IDENTITIES.get(i); registerIdentity(identity, "qz:vanilla", null); REGISTRY.register(identity, "qz:vanilla", null, new Adapter() { public Class<?> implementation(String name) throws IOException { String source = SOURCE_NAMES[VanillaVehicles.IDENTITIES.indexOf(name)]; if (net.minecraft.entity.EntityList.stringToClassMapping.get(source) != type) throw new club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap("车辆来源身份被未声明宿主替换：" + name); return type; } }); SOURCES.register(SOURCE_NAMES[i] + "/" + type.getName(), "qz:vanilla", null, () -> identity); } }
    private ForgeVehicleHosts() {}
    private static int field(Entity entity, String... names) throws IOException {
        for (String name : names) try { java.lang.reflect.Field field = entity.getClass().getField(name); return field.getInt(entity); }
        catch (NoSuchFieldException missing) { try { Class<?> type = entity instanceof EntityMinecartFurnace ? EntityMinecartFurnace.class : EntityMinecartHopper.class; java.lang.reflect.Field field = type.getDeclaredField(name); field.setAccessible(true); return field.getInt(entity); } catch (NoSuchFieldException absent) { } catch (IllegalAccessException error) { throw new IOException("读取车辆状态失败", error); } }
        catch (IllegalAccessException error) { throw new IOException("读取车辆状态失败", error); }
        throw new IOException("车辆状态字段不存在");
    }
    private static boolean vanillaDefaults(Entity entity) throws IOException {
        if (entity.ridingEntity != null || entity.riddenByEntity != null || entity.noClip) return false;
        if (entity instanceof EntityMinecart && (entity.motionX != 0 || entity.motionY != 0 || entity.motionZ != 0)) return false;
        if (entity instanceof EntityMinecartFurnace && (field(entity, "fuel", "field_94110_c") != 0 || ((EntityMinecartFurnace) entity).pushX != 0 || ((EntityMinecartFurnace) entity).pushZ != 0)) return false;
        if (entity instanceof EntityMinecartHopper) { int cooldown = field(entity, "transferTicker", "field_98044_b"); if (cooldown != -1 && cooldown != 0) return false; }
        return !(entity instanceof EntityMinecartTNT) || !((EntityMinecartTNT) entity).isIgnited();
    }
    public static void registerIdentity(String identity, String provider, String replaces) { IDENTITIES.register(identity, provider, replaces, Boolean.TRUE); NAMES.add(identity); }
    public static java.util.Set<String> identities() { return java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(NAMES)); }
    public static long revision() { return Math.addExact(IDENTITIES.revision(), REGISTRY.revision()); }
    public static void register(String identity, String provider, String replaces, Adapter adapter) { REGISTRY.register(identity, provider, replaces, adapter); }
    public static void registerSource(String source, String implementation, String identity, String provider) { SOURCES.register(source + "/" + implementation, provider, null, () -> identity); }
    public static void registerSource(String source, String implementation, String provider, java.util.function.Supplier<String> contract) { SOURCES.register(source + "/" + implementation, provider, null, contract); }
    public static void behavior(Behavior behavior) { BEHAVIORS.add(behavior); }
    public static Adapter adapter(String identity) { return REGISTRY.find(identity); }
    public static boolean accepts(Target target) { return target != null && target.interpretation != null && IDENTITIES.find(target.interpretation.identity) != null; }
    public static String sourceContract(String source, String implementation) { Class<?> live = (Class<?>) net.minecraft.entity.EntityList.stringToClassMapping.get(source); java.util.function.Supplier<String> contract = SOURCES.find(source + "/" + implementation); return live != null && implementation.equals(live.getName()) && contract != null ? contract.get() : null; }
    public static Class<?> implementation(String identity) throws IOException { Adapter adapter = adapter(identity); if (adapter == null) throw new club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap("宿主缺少车辆实现：" + identity); return adapter.implementation(identity); }
    public static NBTTagCompound encode(Interpretation value) throws IOException { Adapter adapter = adapter(value.identity); return adapter == null ? null : adapter.encode(value); }
    public static boolean extensions(Entity entity, Map<?, ?> properties) throws IOException { if (properties == null || properties.isEmpty()) return true; for (Behavior behavior : BEHAVIORS) if (behavior.extensions(entity, properties)) return true; return false; }
    public static boolean derivedData(Entity entity, NBTTagCompound data) throws IOException { if (data == null || data.hasNoTags()) return true; for (Behavior behavior : BEHAVIORS) if (behavior.derivedData(entity, data)) return true; return false; }
    public static Entity captureOwner(Entity entity, WorldServer world, Chunk chunk, CaptureRequest request) throws IOException { for (Behavior behavior : BEHAVIORS) { Entity owner = behavior.captureOwner(entity, world, chunk, request); if (owner != null) return owner; } return null; }
}
