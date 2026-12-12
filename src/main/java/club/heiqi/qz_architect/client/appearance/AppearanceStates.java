package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 按正式合同或完整来源身份匹配状态能力；未知身份返回空，由上层显示占位。 */
public final class AppearanceStates {

    public interface Capability {

        BlockAccess.State resolve(ContentRecord record);
    }

    private static final ContentRegistry<Capability> REGISTRY = new ContentRegistry<>("appearance-state");

    private AppearanceStates() {}

    public static ContentRegistry<Capability> registry() {
        return REGISTRY;
    }

    public static long revision() {
        return REGISTRY.revision();
    }

    public static BlockAccess.State resolve(ContentRecord record) {
        return resolve(club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.snapshot(), record);
    }

    public static BlockAccess.State resolve(club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content,
        ContentRecord record) {
        if (record == null) return null;
        if (content.supports(record)) return common(content, record);
        String identity = record.contract;
        if ("forge:block_source".equals(record.contract)) {
            SemanticValue name = AppearanceSnapshots.field(record.value, "identity");
            if (name == null || name.type != SemanticValue.Type.TEXT) return null;
            identity = name.text();
        }
        Capability capability = REGISTRY.find(identity);
        return capability == null ? null : capability.resolve(record);
    }

    /** 只复用本分区正式输出；未编码的来源和其他贡献者照常经过各自的状态能力。 */
    static BlockAccess.State target(club.heiqi.qz_architect.client.PreviewPart part, ContentRecord record) {
        AppearanceTransforms.Encoding encoded = part.encodings.get(record);
        return encoded == null ? resolve(part.blockContent, record) : registered(encoded.identity, encoded.metadata);
    }

    private static BlockAccess.State registered(String identity, int metadata) {
        if (identity == null || metadata < 0) return null;
        net.minecraft.block.Block block = net.minecraft.block.Block.getBlockFromName(identity);
        if (block == null || !identity.equals(net.minecraft.block.Block.blockRegistry.getNameForObject(block)))
            return null;
        return new BlockAccess.State(block, metadata);
    }

    public static BlockAccess.State common(club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content,
        ContentRecord record) {
        try {
            return registered(content.installationIdentity(record), content.metadata(record));
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("共同外观状态解释失败", error);
        }
    }
}
