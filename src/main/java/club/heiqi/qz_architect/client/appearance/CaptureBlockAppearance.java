package club.heiqi.qz_architect.client.appearance;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

import net.minecraft.block.Block;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 世界格已经是宿主编码。邻接和当前格共用原始身份与 metadata，不经安装语义往返转换。 */
public final class CaptureBlockAppearance {

    private final VanillaBlockAppearance appearance;
    private final Map<Integer, ContentRecord> palette = new HashMap<>();
    private final Map<ContentRecord, AppearanceTransforms.Encoding> encodings = new IdentityHashMap<>();

    public CaptureBlockAppearance(VanillaBlockAppearance appearance) {
        this.appearance = appearance;
    }

    public Map<ContentRecord, AppearanceTransforms.Encoding> encodings() {
        return encodings;
    }

    /** 只在格间回收；调用者同步丢弃 BlockAccess 内已解释的状态。 */
    public boolean resetPalette() {
        if (palette.size() < 1024) return false;
        palette.clear();
        encodings.clear();
        return true;
    }

    public ContentRecord state(Block block, int metadata) {
        int id = Block.getIdFromBlock(block) * 16 + metadata;
        ContentRecord record = palette.get(id);
        if (record != null) return record;
        String identity = (String) Block.blockRegistry.getNameForObject(block);
        if (identity == null || !identity.contains(":")) return null;
        record = new ContentRecord(new RecordRef(ContentRecord.ENTRY, id), identity, SemanticValue.properties());
        palette.put(id, record);
        encodings.put(record, new AppearanceTransforms.Encoding(identity, metadata));
        return record;
    }

    public AppearanceMesh model(BlockAccess access, Block block, int metadata, int x, int y, int z) {
        AppearanceMesh.Builder output = AppearanceMesh.builder();
        ModelContext context = new ModelContext(x, y, z);
        if (!appearance.appendModel(context, output, access, block, metadata, 256)) return null;
        return output.build();
    }
}
