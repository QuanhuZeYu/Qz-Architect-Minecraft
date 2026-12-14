package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import club.heiqi.qz_architect.client.appearance.AppearanceTransforms;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.HorizontalEntity;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 来源缓存保持不变；每次姿态准备在目标坐标中解释状态与邻接，输出仍归来源分区管理。 */
final class PreviewOrientation {

    final PreviewPart source, target;
    private final SpatialTransform orientation;
    private final int[] inverse = new int[3];
    private final boolean unchangedAxes;
    final boolean reflected;

    PreviewOrientation(PreviewPart source, SpatialTransform transform) {
        this.source = source;
        int[] basis = transform.basis();
        orientation = transform.orientation();
        unchangedAxes = orientation.isTranslation();
        int parity = 1;
        for (int i = 0; i < 3; i++) {
            inverse[Math.abs(basis[i]) - 1] = basis[i] < 0 ? -(i + 1) : i + 1;
            if (basis[i] < 0) parity = -parity;
            for (int j = i + 1; j < 3; j++) if (Math.abs(basis[i]) > Math.abs(basis[j])) parity = -parity;
        }
        reflected = parity < 0;
        ContentRegistry<AppearanceTransforms.Capability> transforms = AppearanceTransforms.snapshot();
        Map<PreviewPart.Key, ContentRecord> neighbors = new HashMap<>();
        Map<ContentRecord, AppearanceTransforms.Encoding> encodings = new java.util.IdentityHashMap<>();
        Map<PreviewPart.Key, SemanticValue> data = new HashMap<>();
        Map<PreviewPart.Key, String> problems = new HashMap<>();
        Map<PreviewPart.Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates = new HashMap<>();
        for (Map.Entry<PreviewPart.Key, ContentRecord> entry : source.neighbors.entrySet()) {
            PreviewPart.Key key = entry.getKey();
            PreviewPart.Key next = unchangedAxes ? key : key(key.x, key.y, key.z);
            AppearanceTransforms.Result result = AppearanceTransforms
                .transform(transforms, source, key, entry.getValue(), orientation);
            neighbors.put(next, result.record);
            if (result.encoding != null) encodings.put(result.record, result.encoding);
            if (result.content != null) contentStates.put(next, result.content);
            if (result.data != null) data.put(next, result.data);
            String problem = source.appearanceProblems.get(key);
            if (problem == null) problem = result.problem;
            if (problem != null) problems.put(next, problem);
        }
        Map<PreviewPart.Key, PreviewPart.Garage> garages = new HashMap<>();
        for (Map.Entry<PreviewPart.Key, PreviewPart.Garage> entry : source.garages.entrySet()) {
            PreviewPart.Key sourceKey = entry.getKey(), next = key(sourceKey.x, sourceKey.y, sourceKey.z);
            PreviewPart.Garage garage = entry.getValue();
            club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation top;
            try {
                top = garage.topState == null ? null : source.semantics.transform(garage.topState, orientation);
            } catch (java.io.IOException error) {
                throw new IllegalArgumentException("车库门共同姿态解释失败 cell=" + sourceKey, error);
            }
            SemanticValue topData = garage.data;
            String problem = garage.problem;
            if (top != null && problem == null) try {
                topData = club.heiqi.qz_architect.client.appearance.AppearanceSnapshots.project(
                    club.heiqi.qz_architect.client.appearance.AppearanceSnapshots.snapshot(),
                    new ContentRecord(
                        new club.heiqi.qz_architect.core.content.RecordRef(ContentRecord.ENTRY, 0),
                        top.identity,
                        top.state),
                    source.blockContent,
                    top,
                    orientation,
                    garage.top.x,
                    garage.top.y,
                    garage.top.z);
            } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap unavailable) {
                problem = "当前宿主无法提供车库门顶部外观：" + unavailable.getMessage();
                topData = null;
            } catch (java.io.IOException error) {
                throw new IllegalArgumentException("车库门顶部外观读取失败 cell=" + sourceKey, error);
            }
            garages.put(
                next,
                new PreviewPart.Garage(
                    key(garage.bottom.x, garage.bottom.y, garage.bottom.z),
                    key(garage.top.x, garage.top.y, garage.top.z),
                    topData,
                    top,
                    problem));
            if (problem != null) problems.put(next, problem);
        }
        ArrayList<PreviewPart.EntityMark> entities = new ArrayList<>();
        for (PreviewPart.EntityMark entity : source.entities) try {
            SemanticValue pose = null;
            if (entity.identity != null && (entity.problem == null || entity.problem.isEmpty())
                && source.semantics.capability(entity.identity) instanceof HorizontalEntity) {
                pose = HorizontalEntity.placedPose(entity.pose, orientation);
            }
            entities.add(
                new PreviewPart.EntityMark(
                    entity.id,
                    pose == null ? EntityPose.transform(entity.pose, orientation) : pose,
                    entity.droppedItem,
                    entity.item,
                    entity.problem, entity.identity, entity.state == null || entity.renderer == null ? null
                        : entity.renderer.transform(entity.state, orientation), entity.renderer));
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("实体共同姿态解释失败 entity=" + entity.id, error);
        }
        target = new PreviewPart(
            source.key,
            source.edge,
            new ArrayList<>(),
            neighbors,
            entities,
            source.entityReason,
            data,
            problems,
            source.blockContent,
            source.semantics,
            contentStates,
            garages,
            encodings);
    }

    PreviewPart.Key key(long x, long y, long z) {
        if (unchangedAxes) return new PreviewPart.Key(x, y, z);
        long[] point = orientation.cell(x, y, z);
        return new PreviewPart.Key(point[0], point[1], point[2]);
    }

    PreviewPart.Cell cell(PreviewPart.Cell source) {
        PreviewPart.Key key = key(source.x, source.y, source.z);
        return new PreviewPart.Cell(key.x, key.y, key.z, target.neighbors.get(key));
    }

    /**
     * glyph 已使用目标共同 pose；这里只逆映射到来源分区存储，绘制矩阵抵消该存储映射，
     * 不再施加第二次业务姿态；实例平移仍只更新绘制矩阵。
     */
    void sourceEntityVertex(double[] vertices) {
        if (unchangedAxes) return;
        for (int corner = 0; corner < 4; corner++) {
            int start = corner * 3;
            double x = vertices[start], y = vertices[start + 1], z = vertices[start + 2];
            vertices[start] = component(inverse[0], x, y, z);
            vertices[start + 1] = component(inverse[1], x, y, z);
            vertices[start + 2] = component(inverse[2], x, y, z);
        }
    }

    private static double component(int axis, double x, double y, double z) {
        int index = Math.abs(axis);
        double value = index == 1 ? x : index == 2 ? y : z;
        return axis < 0 ? -value : value;
    }

    /** 目标模型逆映射回来源分区，经绘制矩阵正向映射后呈现目标姿态。 */
    void sourceVertex(double[] vertices, int corner, long x, long y, long z, double vx, double vy, double vz) {
        double dx = vx - .5, dy = vy - .5, dz = vz - .5;
        int start = corner * 3;
        vertices[start] = x + (component(inverse[0], dx, dy, dz) + .5);
        vertices[start + 1] = y + (component(inverse[1], dx, dy, dz) + .5);
        vertices[start + 2] = z + (component(inverse[2], dx, dy, dz) + .5);
    }
}
