package club.heiqi.qz_architect.client;

import java.awt.Color;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraftforge.common.util.ForgeDirection;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import club.heiqi.qz_architect.client.appearance.AppearanceMesh;
import club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance;
import club.heiqi.qz_architect.client.appearance.VanillaGhostGeometry;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 非整格逐格交由投影解析邻域；普通实心格共用材质模板，按相邻格的真实遮挡裁面。 */
final class RoutePreviewRenderer implements Runnable {

    private static final int FACE_LIMIT = RoutePreviewMesh.CELLS * PreviewPart.CELL_FACES;
    private static final int PAGE_FLOATS = 2048 * 4 * (PreviewSection.STRIDE / Float.BYTES);
    private final List<FloatBuffer> pages = new ArrayList<>();
    private final PreviewVertexBatch batch;
    private final int[][] corners;
    private final VanillaBlockAppearance appearance;
    private RoutePreviewMesh mesh;
    private PreviewPart part;
    private AppearanceMesh[] templates;
    private boolean[] untextured;
    private Boolean[] opaque;
    private ForgeBlockContent host;
    private long revision;
    private int cursor, faces, used;

    RoutePreviewRenderer(PreviewVertexBatch batch, int[][] corners, VanillaBlockAppearance appearance) {
        this.batch = batch;
        this.corners = corners;
        this.appearance = appearance;
    }

    void set(RoutePreviewMesh next) {
        if (next == mesh) return;
        mesh = next;
        part = null;
        if (next == null) {
            host = null;
            templates = null;
            pages.clear();
        }
    }

    boolean present() {
        return mesh != null && mesh.blocks > 0;
    }

    void prepare(long version, PreviewBackend.TimeSlice time) {
        if (part == null || version != revision) {
            if (!time.take()) return;
            if (host == null || version != revision) host = ForgeBlockContent.snapshot();
            revision = version;
            part = new PreviewPart(new PreviewPart.Key(0, 0, 0), mesh.cells, mesh.neighbors, Collections.emptyList(),
                "", Collections.emptyMap(), Collections.emptyMap(), host, Collections.emptyMap());
            templates = new AppearanceMesh[RoutePreviewMesh.MATERIALS + 1];
            untextured = new boolean[templates.length];
            opaque = new Boolean[templates.length];
            cursor = 0;
            faces = 0;
            used = 0;
        }
        while (cursor < mesh.blocks && time.take()) {
            PreviewPart.Cell cell = mesh.cells.get(cursor++);
            // 先给后续各格保留六面，复杂模型用完余量后仍可回退到方块贴图。
            int remaining = FACE_LIMIT - faces - (mesh.blocks - cursor) * PreviewPart.CELL_FACES;
            AppearanceMesh model = null;
            int limit = Math.min(remaining, 128);
            if (cell.record != null && !opaque(cell.record)) {
                try {
                    model = appearance.compile(part, cell, true, limit);
                } catch (RuntimeException unavailable) {
                    // 缺少附件或扩展外观时只降级当前格。
                }
            }
            if (model == null || model.getQuadCount() > limit) {
                cube(cell);
            } else {
                for (int i = 0; i < model.getQuadCount(); i++) emit(cell, model, i, false);
            }
        }
    }

    private boolean opaque(ContentRecord record) {
        if (record == null) return false;
        int index = (int) record.ref.id;
        if (opaque[index] == null) {
            try {
                opaque[index] = appearance.opaque(part, record);
            } catch (RuntimeException unavailable) {
                opaque[index] = false;
            }
        }
        return opaque[index];
    }

    private void cube(PreviewPart.Cell cell) {
        int index = cell.record == null ? RoutePreviewMesh.MATERIALS : (int) cell.record.ref.id;
        if (templates[index] == null) templates[index] = template(index, cell.record);
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            PreviewPart.Key neighbor = new PreviewPart.Key(cell.x + side.offsetX, cell.y + side.offsetY,
                cell.z + side.offsetZ);
            if (!opaque(part.neighbors.get(neighbor))) emit(cell, templates[index], side.ordinal(), untextured[index]);
        }
    }

    private AppearanceMesh template(int index, ContentRecord record) {
        if (record != null) {
            try {
                String id = host.installationIdentity(record);
                int metadata = host.encode(record.contract, record.value);
                Block block = (Block) Block.blockRegistry.getObject(id);
                if (block != null && block != Blocks.air) {
                    if (metadata < 0 || metadata > 15) metadata = 0;
                    AppearanceMesh.Builder output = AppearanceMesh.builder();
                    float[] tint = VanillaGhostGeometry.color(block.getRenderColor(metadata));
                    for (int side = 0; side < 6; side++) {
                        float light = VanillaGhostGeometry.shade(side);
                        VanillaGhostGeometry.boundedFace(output, side, block.getIcon(side, metadata), 0, 0, 0,
                            0, 0, 0, 1, 1, 1, tint[0] * light, tint[1] * light, tint[2] * light);
                    }
                    return output.build();
                }
            } catch (RuntimeException unavailable) {
                // 依赖真实世界的扩展外观无法独立取图，仍按材料分色保留格位。
            }
        }
        untextured[index] = true;
        AppearanceMesh.Builder output = AppearanceMesh.builder();
        float[] tint = VanillaGhostGeometry.color(Color.HSBtoRGB(index * .618034f, .6f, .98f));
        for (int side = 0; side < corners.length; side++) {
            float light = VanillaGhostGeometry.shade(side);
            int[] face = corners[side];
            for (int i = 0; i < face.length; i += 3) {
                output.vertex(face[i], face[i + 1], face[i + 2], 0, 0,
                    tint[0] * light, tint[1] * light, tint[2] * light, 1);
            }
        }
        return output.build();
    }

    private void emit(PreviewPart.Cell cell, AppearanceMesh model, int quad, boolean flat) {
        if (used == 0 || !pages.get(used - 1).hasRemaining()) {
            if (used == pages.size()) pages.add(BufferUtils.createFloatBuffer(PAGE_FLOATS));
            pages.get(used++).clear();
        }
        FloatBuffer vertices = pages.get(used - 1);
        for (int i = 0; i < 4; i++) {
            int v = quad * 4 + i;
            vertices.put(model.get(v, 3)).put(model.get(v, 4)).put(flat ? 1 : 0);
            vertices.put(model.get(v, 5)).put(model.get(v, 6)).put(model.get(v, 7)).put(.62f * model.get(v, 8));
            vertices.put(cell.x + model.get(v, 0)).put(cell.y + model.get(v, 1)).put(cell.z + model.get(v, 2));
        }
        faces++;
    }

    void translate(double cx, double cy, double cz) {
        GL11.glTranslated(mesh.x - cx, mesh.y - cy, mesh.z - cz);
    }

    @Override
    public void run() {
        batch.portrait();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        for (int i = 0; i < used; i++) {
            FloatBuffer vertices = pages.get(i);
            int end = vertices.position();
            vertices.position(0);
            GL11.glTexCoordPointer(3, PreviewSection.STRIDE, vertices);
            vertices.position(3);
            GL11.glColorPointer(4, PreviewSection.STRIDE, vertices);
            vertices.position(7);
            GL11.glVertexPointer(3, PreviewSection.STRIDE, vertices);
            vertices.position(end);
            GL11.glDrawArrays(GL11.GL_QUADS, 0, end * Float.BYTES / PreviewSection.STRIDE);
        }
    }
}
