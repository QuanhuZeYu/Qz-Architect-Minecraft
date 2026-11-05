package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.content.ContentRegistry;

/** 实体内容提供候选与正式状态，宿主统一保护区块、现场、权限及安装回执。 */
public final class ForgeEntityHosts {
    public interface Adapter {
        /** 仅构造未入世界的候选；不得通知世界、spawn或触发运行生命周期。 */
        Entity create(WorldServer world, Target target) throws IOException;
        /** 构造与匹配涉及通用行为能力时消费本用途固定子表。 */
        default Entity create(WorldServer world, Target target, ForgeVehicleHosts.Snapshot hosts) throws IOException { return create(world, target); }
        /** 只读同一目标的全部正式字段，不调用实体save或推进tick。 */
        boolean matches(Entity entity, Interpretation target) throws IOException;
        default boolean matches(Entity entity, Interpretation target, ForgeVehicleHosts.Snapshot hosts) throws IOException { return matches(entity, target); }
        List<Material> materials(Interpretation target) throws IOException;
        NBTTagCompound encode(Interpretation target) throws IOException;
        default String installationProblem(Interpretation target) throws IOException { return ""; }
    }

    public interface Snapshot {
        /** 宿主线程内向独有namespace追加有界事实；参数tag为空，通用NBT由宿主保留。 */
        void capture(Entity entity, CaptureRequest request, NBTTagCompound tag) throws IOException;
    }

    private static final ContentRegistry<Adapter> ADAPTERS = new ContentRegistry<>("host:entity");
    private static final ContentRegistry<Snapshot> SNAPSHOTS = new ContentRegistry<>("capture:entity-runtime");
    private static final Set<String> NAMES = new LinkedHashSet<>();
    private ForgeEntityHosts() {}

    public static synchronized void register(String identity, String provider, String replaces, Adapter adapter) {
        ADAPTERS.register(identity, provider, replaces, adapter);
        NAMES.add(identity);
    }
    public static Adapter adapter(String identity) { return ADAPTERS.find(identity); }
    public static synchronized ContentRegistry<Adapter> snapshot() { return ADAPTERS.snapshot(); }
    public static synchronized Set<String> identities() { return Collections.unmodifiableSet(new LinkedHashSet<>(NAMES)); }
    public static synchronized long revision() { return Math.addExact(ADAPTERS.revision(), SNAPSHOTS.revision()); }
    public static synchronized void registerSnapshot(String source, String implementation, String provider, String replaces, Snapshot snapshot) {
        SNAPSHOTS.register(source + "/" + implementation, provider, replaces, snapshot);
    }
    public static void capture(Entity entity, String source, CaptureRequest request, NBTTagCompound tag) throws IOException {
        if (net.minecraft.entity.EntityList.stringToClassMapping.get(source) != entity.getClass()) return;
        Snapshot snapshot = SNAPSHOTS.find(source + "/" + entity.getClass().getName());
        if (snapshot == null) return;
        NBTTagCompound extra = new NBTTagCompound();
        snapshot.capture(entity, request, extra);
        for (Object object : extra.func_150296_c()) {
            String key = (String) object;
            if (key.indexOf(':') <= 0 || tag.hasKey(key)) throw new IOException("实体快照必须追加独有namespace，不能覆盖来源NBT：" + key);
            tag.setTag(key, extra.getTag(key));
        }
    }
}
