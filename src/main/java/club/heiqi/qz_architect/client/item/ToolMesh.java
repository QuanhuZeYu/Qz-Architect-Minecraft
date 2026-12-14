package club.heiqi.qz_architect.client.item;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;

/** 资源重载时将共享纹理拼成三列，按深度写入策略合并部件。 */
final class ToolMesh {

    static final int STRIDE = 17;
    final FloatBuffer vertices, materials;
    final IntBuffer indices;
    final BufferedImage atlas;
    private final int[] rows;
    private final int layers;
    int opaque;
    private int translucent;

    ToolMesh(ToolGlb glb) throws IOException {
        if (glb.meshes.length > 32 || glb.materials.length > 16) throw new IOException("工具超出着色器部件或材质容量");
        rows = new int[glb.materials.length];
        materials = BufferUtils.createFloatBuffer(glb.materials.length * 8);
        List<ToolGlb.Material> pages = new ArrayList<>();
        for (int i = 0; i < glb.materials.length; i++) {
            ToolGlb.Material mat = glb.materials[i];
            ToolGlb.Pbr pbr = mat.pbrMetallicRoughness;
            rows[i] = page(pages, mat);
            materials.put(pbr.metallicFactor).put(pbr.roughnessFactor);
            materials.put(mat.normalTexture.scale).put(pbr.baseColorFactor[3]);
            for (float component : mat.emissiveFactor) materials.put(component * mat.emission());
            materials.put(0);
        }
        materials.flip();
        layers = pages.size();
        atlas = atlas(glb, pages);
        int points = 0, total = 0;
        for (ToolGlb.Mesh mesh : glb.meshes) {
            points = Math.addExact(points, glb.count(mesh.primitives[0].attributes.POSITION));
            for (ToolGlb.Primitive group : mesh.primitives) total = Math.addExact(total, glb.count(group.indices));
        }
        if (points <= 0 || points > 250000 || total <= 0 || total > 1000000) throw new IOException("工具网格大小无效");
        vertices = BufferUtils.createFloatBuffer(points * STRIDE);
        indices = BufferUtils.createIntBuffer(total);
        int base = 0;
        for (int part = 0; part < glb.meshes.length; part++) base += append(glb, part, base);
        vertices.flip();
    }

    private static int page(List<ToolGlb.Material> pages, ToolGlb.Material mat) {
        ToolGlb.Pbr pbr = mat.pbrMetallicRoughness;
        for (int i = 0; i < pages.size(); i++) {
            ToolGlb.Material other = pages.get(i);
            ToolGlb.Pbr textures = other.pbrMetallicRoughness;
            if (other.normalTexture.index == mat.normalTexture.index
                && textures.baseColorTexture.index == pbr.baseColorTexture.index
                && textures.metallicRoughnessTexture.index == pbr.metallicRoughnessTexture.index) return i;
        }
        pages.add(mat);
        return pages.size() - 1;
    }

    private static BufferedImage atlas(ToolGlb glb, List<ToolGlb.Material> pages) throws IOException {
        BufferedImage first = ImageIO.read(glb.image(pages.get(0).pbrMetallicRoughness.baseColorTexture));
        int width = first.getWidth(), height = first.getHeight();
        BufferedImage atlas = new BufferedImage(width * 3, height * pages.size(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D canvas = atlas.createGraphics();
        try {
            int y = 0;
            for (ToolGlb.Material mat : pages) {
                ToolGlb.Pbr pbr = mat.pbrMetallicRoughness;
                canvas.drawImage(y == 0 ? first : ImageIO.read(glb.image(pbr.baseColorTexture)), 0, y, null);
                canvas.drawImage(ImageIO.read(glb.image(mat.normalTexture)), width, y, null);
                canvas.drawImage(ImageIO.read(glb.image(pbr.metallicRoughnessTexture)), width * 2, y, null);
                y += height;
            }
        } finally {
            canvas.dispose();
        }
        return atlas;
    }

    private int append(ToolGlb glb, int part, int base) {
        ToolGlb.Primitive[] groups = glb.meshes[part].primitives;
        ToolGlb.Attributes data = groups[0].attributes;
        int count = glb.count(data.POSITION);
        float[] pos = glb.floats(data.POSITION, 3);
        float[] normal = glb.floats(data.NORMAL, 3);
        float[] color = glb.floats(data.COLOR_0, 3);
        float[] uv = glb.floats(data.TEXCOORD_0, 2);
        float[] tangent = glb.floats(data.TANGENT, 4);
        for (int i = 0; i < count; i++) {
            vertices.put(pos, 3 * i, 3).put(normal, 3 * i, 3).put(color, 3 * i, 3);
            vertices.put(uv[2 * i] / 3).put(uv[2 * i + 1]).put(part).put(-1);
            vertices.put(tangent, 4 * i, 4);
        }
        for (ToolGlb.Primitive group : groups) {
            if (group.mode != 4 || group.attributes.POSITION != data.POSITION)
                throw new IllegalArgumentException("每个部件必须共享三角网格");
            addIndices(glb, group, base, count);
        }
        return count;
    }

    private void addIndices(ToolGlb glb, ToolGlb.Primitive group, int base, int count) {
        int material = group.material;
        boolean solid = glb.materials[material].pbrMetallicRoughness.baseColorFactor[3] >= 1;
        ByteBuffer source = glb.indices(group.indices);
        int size = source.remaining() / Short.BYTES;
        int index = solid ? opaque : indices.capacity() - translucent - size;
        if (solid) opaque += size;
        else translucent += size;
        while (source.hasRemaining()) {
            int v = Short.toUnsignedInt(source.getShort());
            if (v >= count) throw new IllegalArgumentException("工具三角形索引越界");
            indices.put(index++, base + v);
            int offset = (base + v) * STRIDE;
            if (vertices.get(offset + 12) < 0) {
                vertices.put(offset + 10, (vertices.get(offset + 10) + rows[material]) / layers);
                vertices.put(offset + 12, material);
            } else if (vertices.get(offset + 12) != material) {
                throw new IllegalArgumentException("不同材质不能复用同一顶点");
            }
        }
    }
}
