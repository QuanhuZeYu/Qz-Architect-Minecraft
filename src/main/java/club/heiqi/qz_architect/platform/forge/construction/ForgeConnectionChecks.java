package club.heiqi.qz_architect.platform.forge.construction;

import java.util.IdentityHashMap;
import java.util.Map;

import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 一次作业独占连接准入状态。内容族仅遇到需要检查的目标时才创建调查，不改变已解释的地址。 */
final class ForgeConnectionChecks implements AutoCloseable {
    private final WorldServer world;
    private final InstanceFacts instance;
    private final ForgeBlockContent content;
    private final Map<ForgeBlockContent.ConnectionDomain, ForgeBlockContent.ConnectionCheck> checks = new IdentityHashMap<>();

    ForgeConnectionChecks(WorldServer world, InstanceFacts instance, ForgeBlockContent content) {
        this.world = world;
        this.instance = instance;
        this.content = content;
    }

    boolean ready(Interpretation target, long deadline) throws ForgeBlockContent.HostEncodingGap {
        return target == null || !target.tileEntity || ready(target.identity, target.state, deadline);
    }

    boolean ready(String identity, SemanticValue state, long deadline) throws ForgeBlockContent.HostEncodingGap {
        ForgeBlockContent.Adapter adapter = content.adapter(identity);
        if (adapter == null) return true;
        ForgeBlockContent.ConnectionDomain domain = adapter.connections(state);
        if (domain == null) return true;
        return checks.computeIfAbsent(domain, key -> key.open(world, instance)).ready(state, deadline);
    }

    @Override public void close() {
        for (ForgeBlockContent.ConnectionCheck check : checks.values()) check.close();
        checks.clear();
    }
}
