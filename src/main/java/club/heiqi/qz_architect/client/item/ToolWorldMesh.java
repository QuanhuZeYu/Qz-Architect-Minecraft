package club.heiqi.qz_architect.client.item;

import java.lang.reflect.Method;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.function.BooleanSupplier;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;

import org.lwjgl.opengl.GL11;

/** 光影接管手持、实体和阴影阶段时，仍用同一份网格和姿态，提交原生漫反射、法线和光照坐标。 */
final class ToolWorldMesh {

    private static final BooleanSupplier SHADERS = shaderQuery();
    private final FloatBuffer vertices;
    private final IntBuffer indices;
    private final FloatBuffer materials;
    private int[] colors;
    private final Transform transform = new Transform();

    ToolWorldMesh(ToolMesh mesh) {
        vertices = mesh.vertices;
        indices = mesh.indices;
        materials = mesh.materials;
    }

    // 仅缓存可选 API。用户可以在游戏内切换光影，不能按启动时状态选择永久路径。
    private static BooleanSupplier shaderQuery() {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object iris = api.getMethod("getInstance").invoke(null);
            Method active = api.getMethod("isShaderPackInUse");
            return () -> {
                try {
                    return Boolean.TRUE.equals(active.invoke(iris));
                } catch (ReflectiveOperationException | LinkageError unsupported) {
                    return true;
                }
            };
        } catch (ClassNotFoundException absent) {
            return () -> false;
        } catch (ReflectiveOperationException | LinkageError unsupported) {
            return () -> true;
        }
    }

    static boolean shaderPackActive() {
        return SHADERS.getAsBoolean();
    }

    private int[] vertexColors() {
        int[] rgba = new int[vertices.limit() / ToolMesh.STRIDE];
        for (int i = 0; i < rgba.length; i++) {
            int v = i * ToolMesh.STRIDE;
            int mat = (int) vertices.get(v + 12) * 8;
            if (mat < 0) continue;
            int color = Math.round(255 * materials.get(mat + 3));
            for (int c = 0; c < 3; c++) {
                float linear = vertices.get(v + 6 + c) + materials.get(mat + 4 + c);
                int value = (int) Math.round(255 * Math.pow(Math.min(1, linear), 1 / 2.2));
                color = (color << 8) | value;
            }
            rgba[i] = color;
        }
        return rgba;
    }

    void draw(FloatBuffer pose, int start, int count) {
        if (count == 0) return;
        if (colors == null) colors = vertexColors();
        int light = ((int) OpenGlHelper.lastBrightnessY << 16) | (int) OpenGlHelper.lastBrightnessX;
        Tessellator batch = Tessellator.instance;
        batch.startDrawing(GL11.GL_TRIANGLES);
        int part = -1, material = -1;
        for (int i = start; i < start + count; i++) {
            int index = indices.get(i);
            int v = index * ToolMesh.STRIDE;
            int next = (int) vertices.get(v + 11);
            if (next != part) {
                part = next;
                transform.load(pose, part * ToolRig.STRIDE);
            }
            if (transform.hidden) continue;
            int mat = (int) vertices.get(v + 12) * 8;
            if (mat != material) {
                material = mat;
                boolean glowing = materials.get(mat + 4) + materials.get(mat + 5) + materials.get(mat + 6) > 0;
                batch.setBrightness(glowing ? 0xF000F0 : light);
            }
            int color = colors[index];
            batch.setColorRGBA(color >> 16 & 255, color >> 8 & 255, color & 255, color >>> 24);
            transform.vertex(batch, vertices, v);
        }
        batch.draw();
    }

    /** 索引按部件连续，四元数只在换部件时展开。位置乘缩放，法线乘逆缩放再归一化。 */
    private static final class Transform {

        private float tx, ty, tz, sx, sy, sz;
        private float xx, xy, xz, yx, yy, yz, zx, zy, zz;
        private boolean hidden;

        void load(FloatBuffer p, int base) {
            tx = p.get(base);
            ty = p.get(base + 1);
            tz = p.get(base + 2);
            int scale = base + ToolRig.SCALE;
            sx = p.get(scale);
            sy = p.get(scale + 1);
            sz = p.get(scale + 2);
            hidden = Math.min(Math.abs(sx), Math.min(Math.abs(sy), Math.abs(sz))) <= 0.0001f;
            if (hidden) return;
            int q = base + ToolRig.ROTATION;
            float x = p.get(q), y = p.get(q + 1), z = p.get(q + 2), w = p.get(q + 3);
            float k = 2 / (x * x + y * y + z * z + w * w);
            xx = 1 - k * (y * y + z * z);
            xy = k * (x * y - z * w);
            xz = k * (x * z + y * w);
            yx = k * (x * y + z * w);
            yy = 1 - k * (x * x + z * z);
            yz = k * (y * z - x * w);
            zx = k * (x * z - y * w);
            zy = k * (y * z + x * w);
            zz = 1 - k * (x * x + y * y);
        }

        void vertex(Tessellator batch, FloatBuffer data, int v) {
            float x = data.get(v + 3) / sx, y = data.get(v + 4) / sy, z = data.get(v + 5) / sz;
            float inv = (float) (1 / Math.sqrt(x * x + y * y + z * z));
            batch.setNormal((xx * x + xy * y + xz * z) * inv, (yx * x + yy * y + yz * z) * inv,
                (zx * x + zy * y + zz * z) * inv);
            x = data.get(v) * sx;
            y = data.get(v + 1) * sy;
            z = data.get(v + 2) * sz;
            batch.addVertexWithUV(xx * x + xy * y + xz * z + tx, yx * x + yy * y + yz * z + ty,
                zx * x + zy * y + zz * z + tz, data.get(v + 9), data.get(v + 10));
        }
    }
}
