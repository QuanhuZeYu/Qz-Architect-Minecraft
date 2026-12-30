package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;

import club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;

/** 自有 backend 回放 CPU 外观指令；RenderBlocks、TESR、Entity 与 Tessellator 生命周期归宿主。 */
public final class PreviewBackend {

    private final VanillaBlockAppearance appearance = new VanillaBlockAppearance();
    private final StateScope state = new StateScope();
    private final RegionOverlayRenderer issueOverlay, pivotOverlay;
    private final List<Mesh> commands = new ArrayList<>(), drawCommands = new ArrayList<>();
    private final PreviewVertexBatch batch = new PreviewVertexBatch();
    private static final int[][] VERTICES = { { 0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1 },
        { 0, 1, 1, 1, 1, 1, 1, 1, 0, 0, 1, 0 }, { 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, 0 },
        { 1, 0, 1, 1, 1, 1, 0, 1, 1, 0, 0, 1 }, { 0, 0, 1, 0, 1, 1, 0, 1, 0, 0, 0, 0 },
        { 1, 0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1 } };

    public PreviewBackend() {
        club.heiqi.qz_architect.client.extension.ArchitectClientExtensions.appearance(appearance);
        RegionOverlayRenderer.Geometry cell = new RegionOverlayRenderer.Geometry(
            new RegionOverlayRenderer.Style(1f, .55f, .08f, .26f, .14f, (short) 0xFFFF));
        cell.box(1, 1, 1);
        issueOverlay = new RegionOverlayRenderer(cell);
        RegionOverlayRenderer.Geometry pivot = new RegionOverlayRenderer.Geometry(
            new RegionOverlayRenderer.Style(.43f, 1f, .2f, .12f, .04f, (short) 0xFFFF));
        pivot.box(1, 1, 1);
        pivotOverlay = new RegionOverlayRenderer(pivot);
    }

    /** 模型与资料能力共用网格代次，来源缓存只依赖资料能力版本。 */
    long appearanceRevision() {
        return Math.addExact(
            appearance.registry()
                .revision(),
            Math.addExact(
                club.heiqi.qz_architect.client.appearance.AppearanceSnapshots.revision(),
                Math.addExact(club.heiqi.qz_architect.client.extension.ArchitectClientExtensions.revision(),
                    Math.addExact(club.heiqi.qz_architect.client.appearance.EntityAppearance.revision(),
                        club.heiqi.qz_architect.client.appearance.VanillaGhostTextures.revision()))));
    }

    Builder begin(PreviewOrientation part, PreviewSession session) {
        return new Builder(part, session);
    }

    /** 封面只消费地形裁剪后的面，不建立投影实例、拾取索引或世界分区缓冲。 */
    Builder beginCover(PreviewOrientation part) {
        return new Builder(part, null);
    }

    BlueprintPortrait portrait(long sx, long sy, long sz) {
        return new BlueprintPortrait(sx, sy, sz, batch);
    }

    BlueprintPortrait viewport() {
        return new BlueprintPortrait(batch);
    }

    CaptureWorldMesh captureMesh(net.minecraft.world.World world, ToolController.Selection selection,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent host, boolean surroundings) {
        return new CaptureWorldMesh(world, selection, host, appearance, surroundings);
    }

    /** 截止时间覆盖同一条流水线。即便前置工作已耗尽时间，下游合计也只保底一个原子步骤。 */
    static final class TimeSlice {

        private final long deadline;
        private boolean started;

        TimeSlice(long deadline) {
            this.deadline = deadline;
        }

        boolean take() {
            if (started && System.nanoTime() >= deadline) return false;
            started = true;
            return true;
        }
    }

    /** 客户端每 cell、占位格或合并矩形让出；单 cell 材质解析不可抢占，预算是协作式截止。 */
    public final class Builder {

        private final PreviewPart part;
        private final PreviewOrientation orientation;
        private final PreviewSession session;
        private final boolean terrain, outline;
        private int potentialSavings;
        private final List<Face> faces = new ArrayList<>();
        // 拾取集合保存全部实际占位格，合并面的代表格负责面定位。
        private final java.util.Set<PreviewPart.Key> cells = new java.util.LinkedHashSet<>();
        private PreviewPlaceholderMesh placeholders;
        private final Map<PreviewPart.Key, Boolean> opaque = new java.util.HashMap<>();
        private final PreviewFaceOcclusion occlusion = new PreviewFaceOcclusion(opaque);
        private java.util.Iterator<Map.Entry<PreviewPart.Key, club.heiqi.qz_architect.core.content.ContentRecord>> halo;
        private final Map<String, Problem> reasons = new LinkedHashMap<>();
        private int cursor, entityCursor, pruneCursor, retainedFaces;
        private int countCells, countEntities, remainingCells, visibleEntities, entityCapacity, emittedEntities;
        private int cellLimit, pendingPlaceholderFaces;
        private boolean budgeted, limited;
        private final int faceLimit;
        private boolean pruned;
        private PreviewSection section;
        private boolean measured, verticesReady, ready;

        private Builder(PreviewOrientation part, PreviewSession session) {
            this.orientation = part;
            this.part = part.source;
            this.session = session;
            terrain = session == null || session.mode == PreviewSession.Mode.TERRAIN;
            outline = session != null && terrain && session.workset.outline(part.source.key);
            faceLimit = session == null ? 65536 : Math.max(6, session.workset.faceBudget());
        }

        /** 在交接前只有 CPU 数据。改精度沿用本票的解码和姿态，不重新读取蓝图。 */
        Builder forCurrentDetail() {
            return outline == session.workset.outline(part.key) ? this : new Builder(orientation, session);
        }

        public boolean advance(long deadlineNanos) {
            if (ready) return true;
            TimeSlice time = new TimeSlice(deadlineNanos);
            if (!measured) {
                if (!geometry(time)) return false;
                if (session == null) {
                    ready = true;
                    return true;
                }
                if (!time.take()) return false;
                // 压实后先报实费，确定要用该精度再分配顶点并排序。远景首次只估上界。
                int size = faces.size();
                int estimate = potentialSavings == 0 ? size : Math.min(size, pruneCursor - potentialSavings);
                session.workset.measure(session, part.key, outline, size, estimate);
                measured = true;
                if (!session.workset.needs(session, part.key) || outline != session.workset.outline(part.key))
                    return false;
            }
            if (section == null) {
                if (!time.take()) return false;
                // 地形内面已在 geometry 压实；只有逐格模式需要在完成状态变化时重新判断邻面。
                section = new PreviewSection(part.key, part.edge, faces, terrain ? null : occlusion);
            }
            if (!verticesReady) {
                if (!section.build(time)) return false;
                verticesReady = true;
            }
            // 地形首轮排序占用原票据和时间片。刚转入视锥的常驻网格也能立即绘制。
            if (terrain && !faces.isEmpty()) {
                section.prepare(session, cameraX, cameraY, cameraZ);
                if (!section.prepareHandoff(time)) return false;
            }
            ready = true;
            return true;
        }

        private boolean visibleCell(long x, long y, long z) {
            return session == null || session.visibleCell(x, y, z);
        }

        private boolean visibleEntity(PreviewPart.EntityMark entity) {
            return session == null || session.visibleEntity(entity.x, entity.y, entity.z);
        }

        private boolean geometry(TimeSlice time) {
            if (!prepareBudget(time)) return false;
            while (cursor < part.cells.size()) {
                if (!time.take()) return false;
                cell(part.cells.get(cursor++));
            }
            while (entityCursor < part.entities.size()) {
                if (!time.take()) return false;
                PreviewPart.EntityMark source = part.entities.get(entityCursor);
                PreviewPart.EntityMark target = orientation.target.entities.get(entityCursor++);
                // 实体按共同 point 变换后的连续锚点世界层归属，不套用方块 cell 的负轴偏移。
                if (visibleEntity(source) && emittedEntities < entityCapacity) {
                    entity(target);
                    emittedEntities++;
                }
            }
            // 邻域也经过实际外观解释；未知内容成为占位后，跨分区边界同样提供遮挡。
            if (halo == null) halo = part.neighbors.entrySet()
                .iterator();
            while (halo.hasNext()) {
                if (!time.take()) return false;
                Map.Entry<PreviewPart.Key, club.heiqi.qz_architect.core.content.ContentRecord> entry = halo.next();
                PreviewPart.Key key = entry.getKey();
                if (visibleCell(key.x, key.y, key.z) && !opaque.containsKey(key) && adjacent(key))
                    model(new PreviewPart.Cell(key.x, key.y, key.z, entry.getValue()), Integer.MAX_VALUE);
            }
            if (placeholders != null) {
                if (!placeholders.advance(faces, occlusion, time)) return false;
                placeholders = null;
            }
            // 地形模式不按完成事实过滤；按预算压实内部面，避免常驻不可见顶点。
            if (terrain && !pruned) {
                while (pruneCursor < faces.size()) {
                    if (!time.take()) return false;
                    Face face = faces.get(pruneCursor++);
                    if (occlusion.neighbor(face) == null) faces.set(retainedFaces++, face);
                }
                while (faces.size() > retainedFaces) {
                    if (!time.take()) return false;
                    faces.remove(faces.size() - 1);
                }
                pruned = true;
            }
            return true;
        }

        List<Face> coverFaces() {
            if (!ready || session != null) throw new IllegalStateException("封面局部外观尚未完成");
            return faces;
        }

        public Mesh finish() {
            if (!ready || section == null) throw new IllegalStateException("局部外观尚未完成");
            if (part.entityReason != null) reasons.put(
                Problem.key("entity-limit", "entity", part.entityReason),
                new Problem("entity-limit", "entity", part.entityReason, "part=" + part.key));
            return new Mesh(faces, reasons, section, cells, limited || part.entityReason != null, outline);
        }

        /** 先按实际可见主体保留六面占位，再将剩余额度用于实际实体，整分区始终可接纳。 */
        private boolean prepareBudget(TimeSlice time) {
            if (budgeted) return true;
            while (countCells < part.cells.size()) {
                if (!time.take()) return false;
                PreviewPart.Cell cell = part.cells.get(countCells++);
                if (visibleCell(cell.x, cell.y, cell.z)) remainingCells++;
            }
            while (countEntities < part.entities.size()) {
                if (!time.take()) return false;
                PreviewPart.EntityMark entity = part.entities.get(countEntities++);
                if (visibleEntity(entity)) visibleEntities++;
            }
            int minimum = Math.multiplyExact(remainingCells, PreviewPart.CELL_FACES);
            if (minimum > faceLimit) throw new IllegalStateException("渲染请求超过最小主体额度 part=" + part.key);
            entityCapacity = Math.min(visibleEntities, (faceLimit - minimum) / PreviewPart.ENTITY_FACES);
            cellLimit = faceLimit - entityCapacity * PreviewPart.ENTITY_FACES;
            if (entityCapacity < visibleEntities) {
                limited = true;
                String reason = "当前图形工作集仅容纳部分实体标记，主体继续可用";
                reasons.put(Problem.key("entity-limit", "entity", reason),
                    new Problem("entity-limit", "entity", reason, "part=" + part.key + " visible=" + visibleEntities
                        + " admitted=" + entityCapacity));
            }
            budgeted = true;
            return true;
        }

        /** 遮挡解释限于与分区共面的第一层邻格；更外层资料供模型查询。 */
        private boolean adjacent(PreviewPart.Key key) {
            int edge = part.edge;
            long x = key.x - part.key.x * edge, y = key.y - part.key.y * edge,
                z = key.z - part.key.z * edge;
            if (x < -1 || x > edge || y < -1 || y > edge || z < -1 || z > edge) return false;
            return (x < 0 || x >= edge ? 1 : 0) + (y < 0 || y >= edge ? 1 : 0) + (z < 0 || z >= edge ? 1 : 0) == 1;
        }

        private void entity(PreviewPart.EntityMark entity) {
            String modelProblem = null;
            try {
                int remaining = faceLimit - faces.size() - pendingPlaceholderFaces - (entityCapacity - emittedEntities - 1) * PreviewPart.ENTITY_FACES;
                club.heiqi.qz_architect.client.appearance.AppearanceMesh mesh = club.heiqi.qz_architect.client.appearance.EntityAppearance.compile(entity, remaining);
                if (mesh != null && mesh.getQuadCount() > remaining) {
                    limited = true;
                    throw new club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.BudgetUnavailable("实体外观超过当前共享面预算，保留姿态标记");
                }
                if (mesh != null) {
                    double[] right = club.heiqi.qz_architect.core.space.EntityPose.right(entity.pose),
                        up = club.heiqi.qz_architect.core.space.EntityPose.up(entity.pose),
                        forward = club.heiqi.qz_architect.core.space.EntityPose.forward(entity.pose);
                    boolean reflected = right[0] * (up[1] * forward[2] - up[2] * forward[1])
                        + right[1] * (up[2] * forward[0] - up[0] * forward[2])
                        + right[2] * (up[0] * forward[1] - up[1] * forward[0]) < 0;
                    // 分区绘制统一处理实例反射，网格这里只修来源pose自身手性。
                    reflected ^= orientation.reflected;
                    for (int first = 0; first < mesh.getVertexCount(); first += 4) {
                        double[] vertices = new double[12];
                        float[] uv = new float[8], colors = new float[16];
                        for (int i = 0; i < 4; i++) {
                            int vertex = first + (reflected ? 3 - i : i);
                            double[] point = club.heiqi.qz_architect.core.space.EntityPose.vertex(entity.pose,
                                mesh.get(vertex, 0), mesh.get(vertex, 1), mesh.get(vertex, 2));
                            for (int axis = 0; axis < 3; axis++) vertices[i * 3 + axis] = point[axis];
                            uv[i * 2] = mesh.get(vertex, 3); uv[i * 2 + 1] = mesh.get(vertex, 4);
                            for (int c = 0; c < 4; c++) colors[i * 4 + c] = mesh.get(vertex, 5 + c);
                        }
                        orientation.sourceEntityVertex(vertices);
                        faces.add(new Face(vertices, uv, colors, null, entity.id));
                    }
                    return;
                }
            } catch (club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.Unavailable gap) {
                if (gap instanceof club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.BudgetUnavailable) limited = true;
                modelProblem = gap.getMessage();
            } catch (java.io.IOException error) {
                throw new IllegalArgumentException("实体外观姿态无效 entity=" + entity.id, error);
            }
            String key = entity.droppedItem ? (entity.item == null ? "item-unknown" : "minecraft:item")
                : "entity-unknown";
            String reason = modelProblem == null ? club.heiqi.qz_architect.client.appearance.EntityAppearance.reason(entity) : modelProblem;
            reasons.putIfAbsent(
                Problem.key(key, "entity", reason),
                new Problem(key, "entity", reason, "entity=" + entity.id));
            // 实体以带缺能力原因的小盒和方向条呈现。
            for (int side = 0; side < PreviewPart.ENTITY_FACES; side++) {
                double[] vertices = club.heiqi.qz_architect.client.appearance.EntityAppearance.face(entity, side);
                orientation.sourceEntityVertex(vertices);
                faces.add(new Face(vertices, null, true, null, entity.id));
            }
        }

        private club.heiqi.qz_architect.client.appearance.AppearanceMesh model(PreviewPart.Cell cell, int maximum) {
            PreviewPart.Key key = new PreviewPart.Key(cell.x, cell.y, cell.z);
            PreviewPart.Cell target = orientation.cell(cell);
            PreviewPart.Key targetKey = new PreviewPart.Key(target.x, target.y, target.z);
            String problem = orientation.target.appearanceProblems.get(targetKey);
            String stage = part.appearanceProblems.containsKey(key) ? "source"
                : problem == null ? "model" : "transform";
            club.heiqi.qz_architect.client.appearance.AppearanceMesh model = null;
            if (problem == null && faces.size() >= maximum) {
                limited = true;
                problem = "当前图形工作集容量不足，局部以占位显示";
            }
            if (problem == null) try {
                // 分层时先保留模型内部面，再按可见主体及 halo 统一裁剪剖面。
                VanillaBlockAppearance.Compiled compiled = appearance.preview(orientation.target, target,
                    terrain && (session == null || session.view == null || !session.view.layered),
                    Math.max(0, maximum - faces.size()));
                model = compiled.mesh;
                if (model != null && model.getQuadCount() > maximum - faces.size()) {
                    limited = true;
                    model = null;
                    problem = "单格外观超过当前图形工作集容量，保留语义并显示占位";
                } else if (model != null && compiled.problem != null && !compiled.problem.isEmpty()) {
                    problem = compiled.problem;
                    stage = "capability";
                } else if (model != null) {
                    // 信息只随已生成的真实模型交付，不能进入阻止生成模型的 appearanceProblems。
                    Interpretation state = orientation.target.contentStates.get(targetKey);
                    if (state != null && state.partialOrientation) {
                        stage = "orientation";
                        problem = "部分方块按可放置的朝向预览和建造";
                    }
                }
            } catch (club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.Unavailable unavailable) {
                if (unavailable instanceof club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.BudgetUnavailable) limited = true;
                problem = unavailable.getMessage();
            } catch (RuntimeException | LinkageError error) {
                throw new IllegalStateException(
                    "预览单格外观失败 session=" + (session == null ? "封面" : session.id)
                        + " cell=" + key + " contract=" + cell.record.contract,
                    error);
            }
            opaque.put(key, model == null || appearance.opaque(orientation.target, target.record));
            if (model == null || problem != null) {
                String identity = club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance
                    .identity(target.record);
                if (identity == null) identity = target.record.contract;
                String reason = problem == null ? "尚无该内容状态的外观解释" : problem;
                String reportKey = Problem.key(identity, stage, reason);
                if (!reasons.containsKey(reportKey)) reasons.put(
                    reportKey,
                    new Problem(
                        identity,
                        stage,
                        reason,
                        "source=" + key
                            + " target="
                            + target.x
                            + ","
                            + target.y
                            + ","
                            + target.z
                            + ("orientation".equals(stage) ? "" : " record=" + target.record.value)));
            }
            return model;
        }

        private void cell(PreviewPart.Cell cell) {
            if (!visibleCell(cell.x, cell.y, cell.z)) return;
            PreviewPart.Key key = new PreviewPart.Key(cell.x, cell.y, cell.z);
            remainingCells--;
            int maximum = cellLimit - remainingCells * PreviewPart.CELL_FACES - pendingPlaceholderFaces;
            club.heiqi.qz_architect.client.appearance.AppearanceMesh model = model(cell, maximum);
            if (model == null) {
                if (session != null) cells.add(key);
                if (terrain) {
                    if (placeholders == null) placeholders = new PreviewPlaceholderMesh(part.key, part.edge, VERTICES);
                    placeholders.add(key);
                    pendingPlaceholderFaces += PreviewPart.CELL_FACES;
                    return;
                }
                // BLOCKS 保留逐格六面，完成过滤后才能正确显露相邻格的洞壁。
                for (int side = 0; side < 6; side++) {
                    double[] vertices = new double[12];
                    for (int i = 0; i < 4; i++) {
                        vertices[i * 3] = cell.x + VERTICES[side][i * 3];
                        vertices[i * 3 + 1] = cell.y + VERTICES[side][i * 3 + 1];
                        vertices[i * 3 + 2] = cell.z + VERTICES[side][i * 3 + 2];
                    }
                    faces.add(new Face(vertices, null, true, key, null));
                }
                return;
            }
            if (session != null && model.getVertexCount() > 0) cells.add(key);
            if (session != null && terrain && PreviewOutline.worthwhile(model)) {
                if (outline) model = PreviewOutline.simplify(model, VERTICES);
                else potentialSavings += model.getQuadCount() - PreviewPart.CELL_FACES;
            }
            for (int first = 0; first < model.getVertexCount(); first += 4) {
                double[] vertices = new double[12];
                float[] uv = new float[8], colors = new float[16];
                for (int i = 0; i < 4; i++) {
                    int vertex = first + (orientation.reflected ? 3 - i : i);
                    orientation.sourceVertex(
                        vertices,
                        i,
                        cell.x,
                        cell.y,
                        cell.z,
                        model.get(vertex, 0),
                        model.get(vertex, 1),
                        model.get(vertex, 2));
                    uv[i * 2] = model.get(vertex, 3);
                    uv[i * 2 + 1] = model.get(vertex, 4);
                    for (int c = 0; c < 4; c++) colors[i * 4 + c] = model.get(vertex, 5 + c);
                }
                faces.add(new Face(vertices, uv, colors, key, null));
            }
        }
    }

    private final long scanEpoch = System.nanoTime();
    private final PreviewFrustum frustum = new PreviewFrustum();
    private final Runnable sceneDraw = this::drawScene, sectionDraw = this::drawSections;
    private Collection<PreviewSession> renderingSessions;
    private UUID hidden;
    private double cameraX, cameraY, cameraZ;
    private long preparationDeadline, renderNanos, maxRenderNanos, candidateFaces, submittedFaces;
    private long remainingPreparation;
    private long terrainFrames, missingFrames, partialFrames;
    private int drawCalls, prepareCursor, totalSections, culledSections;

    public String inspect() {
        return "分区draw=" + drawCalls
            + "，可见分区="
            + (totalSections - culledSections)
            + "/"
            + totalSections
            + "，视锥剔除="
            + culledSections
            + "，视锥内候选面="
            + candidateFaces
            + "，提交面="
            + submittedFaces
            + "，地形帧=" + terrainFrames
            + "，缺网格帧=" + missingFrames
            + "，提交不全帧=" + partialFrames
            + "，本帧绘制ns="
            + renderNanos
            + "，最长绘制ns="
            + maxRenderNanos;
    }

    void invalidateShaders() {
        batch.close();
    }

    void close() {
        clearSelection();
        invalidateShaders();
        drawCommands.clear();
        previousCandidates.clear();
        frustum.ready = false;
    }

    double[] handleView(double[] previous) {
        return frustum.snapshot(previous);
    }

    PreviewFrustum.View camera() {
        return frustum.ready ? frustum.view : null;
    }

    private final List<Mesh> previousCandidates = new ArrayList<>();
    private double sortedX = Double.NaN, sortedY, sortedZ;
    private long viewRevision;
    private int viewWidth, viewHeight;
    private float viewFov;

    private boolean displayed(PreviewSession session) {
        return session.active && session.transform != null && session.opacity > 0
            && (hidden == null || !hidden.equals(session.instance));
    }

    long render(Collection<PreviewSession> sessions, UUID hidden, double cx, double cy, double cz, long budgetNanos) {
        long start = System.nanoTime(), deadline = start + budgetNanos;
        this.hidden = hidden;
        drawCalls = totalSections = culledSections = 0;
        candidateFaces = submittedFaces = 0;
        renderingSessions = sessions;
        cameraX = cx;
        cameraY = cy;
        cameraZ = cz;
        commands.clear();
        try {
            double scanPhase = ((start - scanEpoch) % 4_000_000_000L) / 4_000_000_000.0;
            Minecraft mc = Minecraft.getMinecraft();
            if (!frustum.ready || viewWidth != mc.displayWidth
                || viewHeight != mc.displayHeight
                || viewFov != mc.gameSettings.fovSetting) {
                viewWidth = mc.displayWidth;
                viewHeight = mc.displayHeight;
                viewFov = mc.gameSettings.fovSetting;
                viewRevision++;
            }
            // 即使尚无候选也采样，首轮工作集在下一次调度即可使用完整视图。
            frustum.capture(cx, cy, cz, mc.renderViewEntity.rotationYaw, mc.renderViewEntity.rotationPitch, viewRevision);
            boolean moved = false;
            boolean terrain = false, blocks = false, missing = false;
            for (PreviewSession s : sessions) if (displayed(s)) {
                s.syncOrientation();
                if (s.mode == PreviewSession.Mode.TERRAIN) {
                    terrain = true;
                    missing |= s.workset.missing(s.meshes.size());
                } else blocks = true;
                s.bounds.update(s.transform, s.sx, s.sy, s.sz);
                s.scanPosition = s.bounds
                    .scanPosition(s.construction.axis.ordinal(), s.construction.reverse, scanPhase);
                for (Mesh mesh : s.meshes.values()) {
                    totalSections++;
                    moved |= mesh.section.prepare(s, cx, cy, cz);
                    // 可见分区参与排序、上传与绘制；重返视野后接续有界推进。
                    if (!mesh.section.visible(frustum, cx, cy, cz)) {
                        culledSections++;
                        continue;
                    }
                    candidateFaces += mesh.section.faceCount();
                    commands.add(mesh);
                }
            }
            preparationDeadline = budgetNanos > 0 ? deadline : 0;
            boolean candidatesChanged = !commands.equals(previousCandidates);
            if (candidatesChanged) {
                drawCommands.clear();
                drawCommands.addAll(commands);
                previousCandidates.clear();
                previousCandidates.addAll(commands);
            }
            // 分区距离也随格内位移变化；实例变换由 prepare 的返回值单独触发失效。
            if (candidatesChanged || moved || cx != sortedX || cy != sortedY || cz != sortedZ) {
                sortCommands();
                sortedX = cx;
                sortedY = cy;
                sortedZ = cz;
            }
            remainingPreparation = commands.isEmpty() ? Math.max(0, deadline - System.nanoTime()) : 0;
            state.run(sceneDraw);
            // 仅纯地形的候选面已经剔除内面；方块模式另有施工与差异掩码，不能直接比较。
            if (terrain && !blocks) {
                terrainFrames++;
                if (missing) missingFrames++;
                if (submittedFaces != candidateFaces) partialFrames++;
            }
            return remainingPreparation;
        } finally {
            renderingSessions = null;
            this.hidden = null;
            commands.clear();
            renderNanos = System.nanoTime() - start;
            maxRenderNanos = Math.max(maxRenderNanos, renderNanos);
        }
    }

    /** 相邻距离没有逆序时复用原顺序；否则原地最小堆输出远到近顺序，复用列表存储。 */
    private void sortCommands() {
        int size = drawCommands.size(), ordered = 1;
        while (ordered < size
            && drawCommands.get(ordered - 1).section.distance >= drawCommands.get(ordered).section.distance) ordered++;
        if (ordered >= size) return;
        for (int i = size / 2 - 1; i >= 0; i--) siftCommands(i, size);
        for (int end = size - 1; end > 0; end--) {
            Mesh first = drawCommands.get(0);
            drawCommands.set(0, drawCommands.get(end));
            drawCommands.set(end, first);
            siftCommands(0, end);
        }
    }

    private void siftCommands(int root, int size) {
        Mesh value = drawCommands.get(root);
        while (root < size / 2) {
            int child = root * 2 + 1;
            if (child + 1 < size
                && drawCommands.get(child + 1).section.distance < drawCommands.get(child).section.distance) child++;
            if (value.section.distance <= drawCommands.get(child).section.distance) break;
            drawCommands.set(root, drawCommands.get(child));
            root = child;
        }
        drawCommands.set(root, value);
    }

    private static void projectionState() {
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_BLEND);
        GL14.glBlendEquation(GL14.GL_FUNC_ADD);
        GL14.glBlendFuncSeparate(
            GL11.GL_SRC_ALPHA,
            GL11.GL_ONE_MINUS_SRC_ALPHA,
            GL11.GL_ONE,
            GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glCullFace(GL11.GL_BACK);
        GL11.glFrontFace(GL11.GL_CCW);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0);
        Minecraft.getMinecraft()
            .getTextureManager()
            .bindTexture(TextureMap.locationBlocksTexture);
        // 投影共面偏移只影响片元深度，保持世界遮挡。
        GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
        GL11.glPolygonOffset(-1f, -1f);
    }

    private void drawScene() {
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            projectionState();
            if (!commands.isEmpty()) batch.run(sectionDraw);
            GL20.glUseProgram(0);
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            // 路径只显示实际几何，不能把跨越的大片空地也染色。取点期间让出已有投影的方框。
            if (roadGuide.renderer() != null) return;
            for (PreviewSession s : renderingSessions) {
                if (!displayed(s) || s.projection != null || s.lease == null || s.lease.pathBased()) continue;
                s.bounds.overlay
                    .camera(cameraX, cameraY, cameraZ, Math.max(1f, Minecraft.getMinecraft().displayHeight / 720f));
                s.bounds.overlay.run();
            }
        } finally {
            GL11.glPopMatrix();
        }
    }

    /** 排序与上传共享同一软截止时间，已开始的单次 GL 上传允许自然完成。 */
    private void prepareSections(long deadline) {
        // 每个分区先提交上轮结果再排序；轮转游标让昂贵分区耗尽预算后仍能继续其它分区。
        if (commands.isEmpty()) return;
        TimeSlice time = new TimeSlice(deadline);
        for (int count = 0; count < commands.size(); count++) {
            if (count > 0 && System.nanoTime() >= deadline) break;
            if (prepareCursor >= commands.size()) prepareCursor = 0;
            PreviewSection section = commands.get(prepareCursor++).section;
            section.upload(time);
            section.advanceOrder(time);
            section.upload(time);
        }
    }

    private void drawSections() {
        // 上传和绘制共用 batch 的 GL 绑定保存/恢复作用域。
        if (preparationDeadline != 0) {
            prepareSections(preparationDeadline);
            remainingPreparation = Math.max(0, preparationDeadline - System.nanoTime());
        }
        for (Mesh mesh : drawCommands) if (batch.draw(mesh.section)) {
            drawCalls++;
            submittedFaces += mesh.section.submittedFaceCount();
        }
    }

    private final CaptureSelectionRenderer captureSelection = new CaptureSelectionRenderer();
    private final RoadGuideRenderer roadGuide = new RoadGuideRenderer();
    private final RoutePreviewRenderer route = new RoutePreviewRenderer(batch, VERTICES, appearance);

    void routePreview(RoutePreviewMesh mesh) {
        route.set(mesh);
    }

    /** tick 准备 CPU 几何，GL 回放归 render 阶段。 */
    void prepareSelection(ToolController.Selection selection,
        club.heiqi.qz_architect.core.capture.CaptureProgress progress, double cx, double cy, double cz, int distance) {
        roadGuide.clear();
        routePreview(null);
        captureSelection.prepare(selection, progress, cx, cy, cz, distance);
    }

    void prepareRoad(List<long[]> controls, List<long[]> route, long[] aim) {
        captureSelection.clear();
        roadGuide.prepare(controls, route, aim);
    }

    void clearSelection() {
        captureSelection.clear();
        roadGuide.clear();
        routePreview(null);
    }

    private void drawRoute(double cx, double cy, double cz) {
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            projectionState();
            route.translate(cx, cy, cz);
            batch.run(route);
        } finally {
            GL11.glPopMatrix();
        }
    }

    /** 几何批次由自身 backend 回放，并沿用预览的完整状态隔离。 */
    public void selection(double cx, double cy, double cz) {
        RegionOverlayRenderer road = roadGuide.renderer();
        if (road == null && !captureSelection.prepared()) return;
        float scale = Math.max(1f, Minecraft.getMinecraft().displayHeight / 720f);
        if (road != null) {
            if (route.present()) {
                route.prepare(appearanceRevision(), new TimeSlice(System.nanoTime() + 1_500_000L));
                state.run(() -> drawRoute(cx, cy, cz));
            }
            road.camera(cx, cy, cz, scale);
            state.run(road);
        } else {
            captureSelection.camera(cx, cy, cz, scale);
            state.run(captureSelection);
        }
    }

    /** 轴向吸附保留另外两轴，落点可能在身后；只有本帧视锥包含框心才能确认。 */
    boolean pivot(long[] cell, double cx, double cy, double cz) {
        if (cell == null || !frustum.ready) return false;
        pivotOverlay.origin(cell[0], cell[1], cell[2]);
        pivotOverlay.camera(cx, cy, cz, Math.max(1.5f, Minecraft.getMinecraft().displayHeight / 480f));
        state.run(pivotOverlay);
        double x = cell[0] + .5 - cx, y = cell[1] + .5 - cy, z = cell[2] + .5 - cz;
        return frustum.intersects(x, y, z, x, y, z);
    }

    void marker(ClientInstanceWorkspace.CellMarker marker, double cx, double cy, double cz) {
        if (marker == null) return;
        issueOverlay.origin(marker.x, marker.y, marker.z);
        issueOverlay.camera(cx, cy, cz, Math.max(1f, Minecraft.getMinecraft().displayHeight / 720f));
        state.run(issueOverlay);
    }

    void site(SiteOverlay overlay, double cx, double cy, double cz) {
        if (overlay == null) return;
        RegionOverlayRenderer renderer = overlay.renderer();
        if (renderer == null) return;
        renderer.camera(cx, cy, cz, Math.max(1f, Minecraft.getMinecraft().displayHeight / 720f));
        state.run(renderer);
    }

    /** attrib 栈保存固定管线状态；program 由独立快照恢复。 */
    private static final class StateScope {

        void run(Runnable draw) {
            int matrix = GL11.glGetInteger(GL11.GL_MATRIX_MODE), unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            try {
                GL20.glUseProgram(0);
                // 回放使用自身材质颜色，暂时关闭宿主 lightmap 纹理单元。
                GL13.glActiveTexture(GL13.GL_TEXTURE1);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
                GL11.glDisable(GL11.GL_FOG);
                draw.run();
            } finally {
                try {
                    GL20.glUseProgram(program);
                } finally {
                    try {
                        GL13.glActiveTexture(unit);
                        GL11.glMatrixMode(matrix);
                    } finally {
                        GL11.glPopAttrib();
                    }
                }
            }
        }
    }

    /** 每种内容、阶段与原因保留一个样本；模型准备时生成，绘制热路径直接消费网格。 */
    static final class Problem {

        final String identity, stage, reason, details;

        Problem(String identity, String stage, String reason, String details) {
            this.identity = identity;
            this.stage = stage;
            this.reason = reason;
            this.details = details;
        }

        static String key(String identity, String stage, String reason) {
            return identity + "\n" + stage + "\n" + reason;
        }

        @Override
        public String toString() {
            return identity + "：" + reason;
        }
    }

    public static final class Mesh {

        final List<Face> faces;
        final Map<String, Problem> reasons;
        final java.util.Set<PreviewPart.Key> cells;
        final PreviewSection section;
        final boolean limited, outline;

        Mesh(List<Face> faces, Map<String, Problem> reasons, PreviewSection section,
            java.util.Set<PreviewPart.Key> cells, boolean limited, boolean outline) {
            this.limited = limited;
            this.outline = outline;
            this.faces = faces;
            this.reasons = Collections.unmodifiableMap(reasons);
            this.section = section;
            this.cells = Collections.unmodifiableSet(cells);
        }

        void close() {
            section.close();
        }
    }

    static final class Face {

        final double[] vertices;
        final float[] uv, colors;
        final boolean placeholder;
        final PreviewPart.Key cell;
        final Long entity;

        Face(double[] vertices, float[] uv, boolean placeholder, PreviewPart.Key cell, Long entity) {
            this.vertices = vertices;
            this.uv = uv;
            this.colors = null;
            this.placeholder = placeholder;
            this.cell = cell;
            this.entity = entity;
        }

        Face(double[] vertices, float[] uv, float[] colors, PreviewPart.Key cell, Long entity) {
            this.vertices = vertices;
            this.uv = uv;
            this.colors = colors;
            this.placeholder = false;
            this.cell = cell;
            this.entity = entity;
        }
    }
}
