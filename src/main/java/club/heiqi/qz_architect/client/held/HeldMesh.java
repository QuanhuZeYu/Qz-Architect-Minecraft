package club.heiqi.qz_architect.client.held;

import java.awt.Color;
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
final class HeldMesh {

    static final int STRIDE = 17;
    final FloatBuffer vertices, materials;
    final IntBuffer indices;
    final BufferedImage atlas;
    private final int[] rows;
    private final int layers;
    int opaque;
    private int translucent;

    HeldMesh(HeldGlb glb) throws IOException {
        if (glb.meshes.length > 32 || glb.materials.length > 16) throw new IOException("物品超出着色器部件或材质容量");
        rows = new int[glb.materials.length];
        materials = BufferUtils.createFloatBuffer(glb.materials.length * 8);
        List<HeldGlb.Material> pages = new ArrayList<>();
        for (int i = 0; i < glb.materials.length; i++) {
            HeldGlb.Material mat = glb.materials[i];
            HeldGlb.Pbr pbr = mat.pbrMetallicRoughness;
            rows[i] = page(pages, mat);
            materials.put(pbr.metallicFactor).put(pbr.roughnessFactor);
            materials.put(mat.normalTexture == null ? 0 : mat.normalTexture.scale).put(pbr.baseColorFactor[3]);
            for (float component : mat.emissiveFactor) materials.put(component * mat.emission());
            materials.put(0);
        }
        materials.flip();
        layers = pages.size();
        atlas = atlas(glb, pages);
        int points = 0, total = 0;
        for (HeldGlb.Mesh mesh : glb.meshes) {
            points = Math.addExact(points, glb.count(mesh.primitives[0].attributes.POSITION));
            for (HeldGlb.Primitive group : mesh.primitives) total = Math.addExact(total, glb.count(group.indices));
        }
        if (points <= 0 || points > 250000 || total <= 0 || total > 1000000) throw new IOException("物品网格大小无效");
        vertices = BufferUtils.createFloatBuffer(points * STRIDE);
        indices = BufferUtils.createIntBuffer(total);
        int base = 0;
        for (int part = 0; part < glb.meshes.length; part++) base += append(glb, part, base);
        vertices.flip();
    }

    private static int page(List<HeldGlb.Material> pages, HeldGlb.Material mat) {
        HeldGlb.Pbr pbr = mat.pbrMetallicRoughness;
        for (int i = 0; i < pages.size(); i++) {
            HeldGlb.Material other = pages.get(i);
            HeldGlb.Pbr textures = other.pbrMetallicRoughness;
            if (same(other.normalTexture, mat.normalTexture) && same(textures.baseColorTexture, pbr.baseColorTexture)
                && same(textures.metallicRoughnessTexture, pbr.metallicRoughnessTexture)) return i;
        }
        pages.add(mat);
        return pages.size() - 1;
    }

    private static boolean same(HeldGlb.Texture first, HeldGlb.Texture second) {
        return first == second || first != null && second != null && first.index == second.index;
    }

    // 允许纯色、顶点色和仅有漫反射的模型，缺失贴图使用中性值，不要求补齐三张纹理。
    private static BufferedImage atlas(HeldGlb glb, List<HeldGlb.Material> pages) throws IOException {
        BufferedImage[] images = new BufferedImage[pages.size() * 3];
        int width = 1, height = 1, index = 0;
        for (HeldGlb.Material mat : pages) {
            HeldGlb.Pbr pbr = mat.pbrMetallicRoughness;
            HeldGlb.Texture[] slots = { pbr.baseColorTexture, mat.normalTexture, pbr.metallicRoughnessTexture };
            for (HeldGlb.Texture slot : slots) {
                if (slot != null) {
                    BufferedImage image = ImageIO.read(glb.image(slot));
                    if (image == null) throw new IOException("无法解码物品贴图");
                    images[index] = image;
                    width = Math.max(width, image.getWidth());
                    height = Math.max(height, image.getHeight());
                }
                index++;
            }
        }
        BufferedImage atlas = new BufferedImage(width * 3, height * pages.size(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D canvas = atlas.createGraphics();
        try {
            for (int i = 0; i < images.length; i++) {
                int x = i % 3 * width, y = i / 3 * height;
                if (images[i] == null) {
                    canvas.setColor(i % 3 == 1 ? new Color(128, 128, 255) : Color.WHITE);
                    canvas.fillRect(x, y, width, height);
                } else {
                    canvas.drawImage(images[i], x, y, width, height, null);
                }
            }
        } finally {
            canvas.dispose();
        }
        return atlas;
    }

    private int append(HeldGlb glb, int part, int base) {
        HeldGlb.Primitive[] groups = glb.meshes[part].primitives;
        HeldGlb.Attributes data = groups[0].attributes;
        int count = glb.count(data.POSITION);
        float[] pos = glb.floats(data.POSITION, 3);
        float[] normal = glb.floats(data.NORMAL, 3);
        float[] color = data.COLOR_0 < 0 ? null : glb.floats(data.COLOR_0, 3);
        float[] uv = data.TEXCOORD_0 < 0 ? null : glb.floats(data.TEXCOORD_0, 2);
        float[] tangent = data.TANGENT < 0 ? null : glb.floats(data.TANGENT, 4);
        for (int i = 0; i < count; i++) {
            vertices.put(pos, 3 * i, 3).put(normal, 3 * i, 3);
            if (color == null) vertices.put(1).put(1).put(1);
            else vertices.put(color, 3 * i, 3);
            if (uv == null) vertices.put(0.5f / 3).put(0.5f);
            else vertices.put(uv[2 * i] / 3).put(uv[2 * i + 1]);
            vertices.put(part).put(-1);
            if (tangent != null) vertices.put(tangent, 4 * i, 4);
            else vertices.put(1).put(0).put(0).put(1);
        }
        for (HeldGlb.Primitive group : groups) {
            if (group.mode != 4 || group.attributes.POSITION != data.POSITION)
                throw new IllegalArgumentException("每个部件必须共享三角网格");
            addIndices(glb, group, base, count);
        }
        return count;
    }

    private void addIndices(HeldGlb glb, HeldGlb.Primitive group, int base, int count) {
        int material = group.material;
        boolean solid = glb.materials[material].pbrMetallicRoughness.baseColorFactor[3] >= 1;
        ByteBuffer source = glb.indices(group.indices);
        int size = glb.count(group.indices);
        if (size % 3 != 0) throw new IllegalArgumentException("物品三角形索引数无效");
        int bytes = source.remaining() / size;
        int index = solid ? opaque : indices.capacity() - translucent - size;
        if (solid) opaque += size;
        else translucent += size;
        while (source.hasRemaining()) {
            int v = bytes == 1 ? Byte.toUnsignedInt(source.get())
                : bytes == 2 ? Short.toUnsignedInt(source.getShort()) : source.getInt();
            if (v < 0 || v >= count) throw new IllegalArgumentException("物品三角形索引越界");
            indices.put(index++, base + v);
            int offset = (base + v) * STRIDE;
            if (vertices.get(offset + 12) < 0) {
                float[] tint = glb.materials[material].pbrMetallicRoughness.baseColorFactor;
                for (int i = 0; i < 3; i++) {
                    int channel = offset + 6 + i;
                    vertices.put(channel, vertices.get(channel) * tint[i]);
                }
                vertices.put(offset + 10, (vertices.get(offset + 10) + rows[material]) / layers);
                vertices.put(offset + 12, material);
            } else if (vertices.get(offset + 12) != material) {
                throw new IllegalArgumentException("不同材质不能复用同一顶点");
            }
        }
    }
}
