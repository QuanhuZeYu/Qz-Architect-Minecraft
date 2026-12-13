package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryCodec;

/** 创造复原消费共同核心的目标语义；来源只补充宿主未知字段，编码缺口独立反馈。 */
final class ForgeSemanticRestore {

    private final ForgeBlockContent host;
    private final ContentSemantics projection;

    ForgeSemanticRestore(ForgeBlockContent host, InstanceFacts instance) {
        this.host = java.util.Objects.requireNonNull(host);
        projection = host.semantics().forProjection(instance);
    }

    private long declaredBytes(ContentRecord semantic, ContentRecord sourceContext) throws IOException {
        // 正式解释与生存准备共用唯一声明；来源上下文只增加资料包络，宿主编码另计工作区。
        long bytes = host.semantics().interpretationBytes(semantic);
        if (sourceContext != null)
            bytes = Math.addExact(bytes, host.semantics().projectedDataBytes(sourceContext));
        return bytes;
    }

    long minimumBytes(ContentRecord semantic, ContentRecord sourceContext) throws IOException {
        return Math.addExact(4096L, Math.addExact(Math.multiplyExact(2L, declaredBytes(semantic, sourceContext)), host.maximumRestoreWorkspaceBytes()));
    }

    Interpretation interpret(long x, long y, long z,
        ForgeCreativeRestoreContent.Cell source, SpatialTransform transform, long workspaceLimit) throws IOException {
        if (source.semantic == null) throw new IllegalStateException("创造格位缺少正式内容上下文 @ " + x + "," + y + "," + z);
        long declared = declaredBytes(source.semantic, source.sourceContext);
        if (minimumBytes(source.semantic, source.sourceContext) > workspaceLimit) throw new IOException("正式恢复解释尚未取得声明的工作区");
        Interpretation target = projection
            .interpret(source.semantic, source.sourceContext, transform);
        if (target.memoryBytes() > declared) throw new IOException("内容解释超过其声明的恢复工作区");
        if (target.state == null || !target.semanticComplete)
            throw gap(source.semantic, x, y, z, target.problem == null ? "蓝图语义资料不完整" : target.problem);
        return target;
    }

    ForgeCreativeRestoreContent.Cell encode(long x, long y, long z, ForgeCreativeRestoreContent.Cell source,
        SpatialTransform transform, Interpretation target) throws IOException {
        String identity = host.installationIdentity(target);
        int metadata = host.encode(target);
        if (identity == null || metadata < 0) throw gap(source.semantic, x, y, z, "当前宿主不能编码目标语义姿态");
        // 身份编辑后，旧类型的私有字段与 TE 类型不能污染新类型。
        NBTTagCompound base = identity.equals(source.identity) ? source.tag : null;
        NBTTagCompound tag;
        try {
            tag = host.encodeTag(target, base, transform, x, y, z);
            if (source.inventory != null) {
                if (tag == null) throw gap(source.semantic, x, y, z, "宿主未提供正式库存的方块实体编码");
                tag.setTag("Items", ForgeInventoryCodec.write(source.inventory, "Slot", false));
            }
        } catch (ForgeBlockContent.HostEncodingGap missing) {
            throw gap(source.semantic, x, y, z, missing.getMessage());
        }
        return new ForgeCreativeRestoreContent.Cell(
            identity,
            metadata,
            tag,
            source.implementation,
            source.semantic,
            source.sourceContext,
            source.inventory,
            new ForgeBlockContent.RestoreTarget(target.identity, target.state, target.tileEntity));
    }

    private static CreativeRestoreJob.CapabilityGap gap(ContentRecord content, long x, long y, long z, String reason) {
        return new CreativeRestoreJob.CapabilityGap(
            reason + " contract=" + content.contract + " @ " + x + "," + y + "," + z);
    }
}
