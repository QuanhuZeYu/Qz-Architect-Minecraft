package club.heiqi.qz_architect.client.item;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import com.google.common.io.ByteStreams;
import com.google.gson.Gson;

/** 只接受工具资源使用的 GLB 2.0 子集：内嵌贴图、独立刚性部件、紧排顶点和线性关键帧。 */
final class ToolGlb {

    static final class Node {

        String name;
        int mesh = -1;
        float[] translation = { 0, 0, 0 };
        float[] rotation = { 0, 0, 0, 1 };
        float[] scale = { 1, 1, 1 };
    }

    static final class Mesh {

        Primitive[] primitives;
    }

    static final class Primitive {

        int indices, material, mode;
        Attributes attributes;
    }

    static final class Attributes {

        int POSITION, NORMAL, COLOR_0, TEXCOORD_0, TANGENT;
    }

    static final class Material {

        String name;
        Pbr pbrMetallicRoughness;
        float[] emissiveFactor = { 0, 0, 0 };
        Texture normalTexture;
        Extensions extensions;

        float emission() {
            if (extensions == null || extensions.KHR_materials_emissive_strength == null) return 1;
            return extensions.KHR_materials_emissive_strength.emissiveStrength;
        }
    }

    static final class Pbr {

        float metallicFactor, roughnessFactor;
        float[] baseColorFactor = { 1, 1, 1, 1 };
        Texture baseColorTexture, metallicRoughnessTexture;
    }

    static final class Texture {

        int index, source;
        float scale = 1;
    }

    private static final class Extensions {

        Strength KHR_materials_emissive_strength;
    }

    private static final class Strength {

        float emissiveStrength;
    }

    static final class Animation {

        String name;
        Channel[] channels;
        Sampler[] samplers;
    }

    static final class Sampler {

        int input, output;
        String interpolation;
    }

    static final class Channel {

        int sampler;
        Target target;
    }

    static final class Target {

        int node;
        String path;
    }

    private static final class View {

        int byteOffset, byteLength, byteStride;
    }

    private static final class Accessor {

        int bufferView, byteOffset, count, componentType;
        String type;
    }

    Node[] nodes;
    Mesh[] meshes;
    Material[] materials;
    Animation[] animations;
    private Accessor[] accessors, images;
    private Texture[] textures;
    private View[] bufferViews;
    private transient ByteBuffer binary;

    static ToolGlb read(InputStream stream) throws IOException {
        ByteBuffer file = ByteBuffer.wrap(ByteStreams.toByteArray(stream)).order(ByteOrder.LITTLE_ENDIAN);
        if (file.getInt() != 0x46546C67 || file.getInt() != 2 || file.getInt() != file.limit())
            throw new IOException("工具模型必须是 GLB 2.0");
        int length = file.getInt();
        if (file.getInt() != 0x4E4F534A || length < 0 || length > file.remaining() - 8)
            throw new IOException("工具模型缺少描述块");
        String json = new String(file.array(), file.position(), length, StandardCharsets.UTF_8);
        file.position(file.position() + length);
        int bytes = file.getInt();
        if (file.getInt() != 0x004E4942 || file.remaining() != bytes) throw new IOException("工具模型二进制块不完整");
        ToolGlb model = new Gson().fromJson(json, ToolGlb.class);
        model.binary = file.slice().order(ByteOrder.LITTLE_ENDIAN);
        return model;
    }

    InputStream image(Texture slot) {
        View view = bufferViews[images[textures[slot.index].source].bufferView];
        return new ByteArrayInputStream(binary.array(), binary.arrayOffset() + view.byteOffset, view.byteLength);
    }

    float[] floats(int id, int width) {
        ByteBuffer source = values(id, width, 5126, Float.BYTES);
        float[] result = new float[source.remaining() / Float.BYTES];
        source.asFloatBuffer().get(result);
        return result;
    }

    int count(int id) {
        return accessors[id].count;
    }

    ByteBuffer indices(int id) {
        return values(id, 1, 5123, Short.BYTES);
    }

    private ByteBuffer values(int id, int width, int component, int bytes) {
        Accessor accessor = accessors[id];
        View view = bufferViews[accessor.bufferView];
        int stride = width * bytes;
        if (accessor.componentType != component || !(width == 1 ? "SCALAR" : "VEC" + width).equals(accessor.type)
            || view.byteStride != 0 && view.byteStride != stride || accessor.count <= 0
            || accessor.byteOffset < 0 || accessor.byteOffset + (long) accessor.count * stride > view.byteLength)
            throw new IllegalArgumentException("不支持的工具数据布局：" + id);
        int offset = Math.addExact(view.byteOffset, accessor.byteOffset);
        ByteBuffer data = binary.duplicate();
        data.position(offset);
        data.limit(Math.addExact(offset, accessor.count * stride));
        return data.slice().order(ByteOrder.LITTLE_ENDIAN);
    }
}
