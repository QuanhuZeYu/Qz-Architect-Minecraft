package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.LogManager;

import club.heiqi.qz_architect.client.appearance.AppearanceSnapshots;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 主体与按需扩展的邻域使用相同的语义解释、外观提取和来源记录压缩。 */
final class AppearanceNeighborhood {

    private static final int MAX_EXTRA_CELLS = 4096;
    private static final SpatialTransform SOURCE = SpatialTransform.identity(1, 1, 1);

    private final BlueprintIdentity blueprint;
    private final ForgeBlockContent host;
    private final ContentRegistry<AppearanceSnapshots.Capability> snapshots;
    final Map<PreviewPart.Key, ContentRecord> cells = new HashMap<>();
    final Map<PreviewPart.Key, SemanticValue> data = new HashMap<>();
    final Map<PreviewPart.Key, String> problems = new HashMap<>();
    final Map<PreviewPart.Key, Interpretation> states = new HashMap<>();

    AppearanceNeighborhood(BlueprintIdentity blueprint, ForgeBlockContent host,
        ContentRegistry<AppearanceSnapshots.Capability> snapshots) {
        this.blueprint = blueprint;
        this.host = host;
        this.snapshots = snapshots;
    }

    ContentRecord include(ContentReader reader, PreviewPart.Key key, ContentRecord record, String capacity)
        throws IOException {
        if (capacity != null) problems.put(key, capacity);
        else collect(reader, key, record);
        ContentRecord compact = PreviewPlanner.appearanceRecord(record);
        cells.put(key, compact);
        return compact;
    }

    private void collect(ContentReader reader, PreviewPart.Key key, ContentRecord record) throws IOException {
        Interpretation content = ConstructionTargets.interpret(reader, key.x, key.y, key.z, record, host.semantics(), SOURCE);
        states.put(key, content);
        try {
            SemanticValue visual = AppearanceSnapshots.snapshot(snapshots, reader, key.x, key.y, key.z, record, host, content);
            if (visual != null) data.put(key, visual);
        } catch (ForgeBlockContent.HostEncodingGap error) {
            // 正式内容仍可在目标姿态重新编码；来源姿态的宿主缺口不阻止重试。
            if (!ContentRecord.ENTRY.equals(record.ref.partition)) {
                problems.put(key, "来源外观数据无法解码：" + error.getMessage());
                LogManager.getLogger("Qz-Architect").warn(
                    "预览来源外观解码失败 blueprint=" + blueprint + " cell=" + key + " contract=" + record.contract,
                    error);
            }
        }
    }

    /** 依赖按快照声明的相对格位访问；只递归已产生外观的实际格位。 */
    void extend(ContentReader reader) throws IOException {
        ArrayDeque<PreviewPart.Key> queue = new ArrayDeque<>(data.keySet());
        int reads = 0;
        while (!queue.isEmpty()) {
            PreviewPart.Key origin = queue.remove();
            for (SemanticValue dependency : AppearanceSnapshots.dependencies(data.get(origin))) {
                List<SemanticValue> offset = dependency.list();
                if (offset.size() != 3) throw new IOException("外观依赖不是三维偏移");
                long x = Math.addExact(origin.x, offset.get(0).bits());
                long y = Math.addExact(origin.y, offset.get(1).bits());
                long z = Math.addExact(origin.z, offset.get(2).bits());
                if (x < 0 || y < 0 || z < 0 || x >= reader.sizeX() || y >= reader.sizeY() || z >= reader.sizeZ())
                    continue;
                PreviewPart.Key key = new PreviewPart.Key(x, y, z);
                if (cells.containsKey(key)) continue;
                if (reads >= MAX_EXTRA_CELLS) {
                    problems.put(origin, "外观多格依赖超过单局部访问预算");
                    continue;
                }
                reads++;
                reader.readCells(x, y, z, x, y, z, (cx, cy, cz, content) -> {
                    ContentRecord local = ContentRecord.COMPOSITE.equals(content.ref.partition)
                        ? PreviewPlanner.resolve(reader, content, cx, cy, cz)
                        : content;
                    include(reader, key, local, null);
                    if (data.containsKey(key)) queue.add(key);
                });
            }
        }
    }
}
