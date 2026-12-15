package club.heiqi.qz_architect.client;

import java.nio.FloatBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 自有 backend 的可见性判断；每帧读取宿主当前矩阵，坐标与分区绘制同为相机相对空间。 */
final class PreviewFrustum {

    private final FloatBuffer projection = BufferUtils.createFloatBuffer(16),
        modelview = BufferUtils.createFloatBuffer(16);
    private final double[] clip = new double[16];
    final View view = new View();
    boolean ready;

    void capture(double x, double y, double z, float yaw, float pitch, long revision) {
        view.x = x;
        view.y = y;
        view.z = z;
        view.yaw = Math.floorMod((int) Math.floor(yaw / 10), 36);
        view.pitch = (int) Math.floor(pitch / 10);
        view.revision = revision;
        double[] planes = view.planes;
        projection.clear();
        modelview.clear();
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projection);
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelview);
        // OpenGL列主序：先应用modelview，再应用projection。
        for (int column = 0; column < 4; column++) for (int row = 0; row < 4; row++) {
            double value = 0;
            for (int k = 0; k < 4; k++) value += (double) projection.get(k * 4 + row) * modelview.get(column * 4 + k);
            clip[column * 4 + row] = value;
        }
        for (int axis = 0; axis < 3; axis++) for (int side = 0; side < 2; side++)
            for (int column = 0; column < 4; column++) planes[(axis * 2 + side) * 4 + column] = clip[column * 4 + 3]
                + (side == 0 ? 1 : -1) * clip[column * 4 + axis];
        ready = true;
    }

    /** 复用当前世界绘制矩阵，只有相机真的变化时才让场景控制柄重新投影。 */
    double[] snapshot(double[] previous) {
        if (!ready) return null;
        if (previous != null && previous[16] == view.x && previous[17] == view.y && previous[18] == view.z) {
            int i = 0;
            while (i < clip.length && previous[i] == clip[i]) i++;
            if (i == clip.length) return previous;
        }
        double[] result = java.util.Arrays.copyOf(clip, 19);
        result[16] = view.x;
        result[17] = view.y;
        result[18] = view.z;
        return result;
    }

    /** 每轮探索只复制一次相机与裁剪平面，续行时不混入后续帧。 */
    static final class View {

        private final double[] planes = new double[24];
        double x, y, z;
        int yaw, pitch;
        long revision;

        void copyFrom(View source) {
            x = source.x;
            y = source.y;
            z = source.z;
            yaw = source.yaw;
            pitch = source.pitch;
            revision = source.revision;
            System.arraycopy(source.planes, 0, planes, 0, planes.length);
        }

        boolean partVisible(SpatialTransform transform, PreviewPart.Key key, int edge, long sx, long sy, long sz) {
            double margin = edge;
            double[] a = transform.point(key.x * edge, key.y * edge, key.z * edge);
            double[] b = transform.point(
                Math.min(sx, (key.x + 1) * edge),
                Math.min(sy, (key.y + 1) * edge),
                Math.min(sz, (key.z + 1) * edge));
            return intersects(planes,
                Math.min(a[0], b[0]) - x - margin,
                Math.min(a[1], b[1]) - y - margin,
                Math.min(a[2], b[2]) - z - margin,
                Math.max(a[0], b[0]) - x + margin,
                Math.max(a[1], b[1]) - y + margin,
                Math.max(a[2], b[2]) - z + margin);
        }
    }

    boolean intersects(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return intersects(view.planes, minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static boolean intersects(double[] planes, double minX, double minY, double minZ, double maxX,
        double maxY, double maxZ) {
        for (int plane = 0; plane < 6; plane++) {
            int i = plane * 4;
            double a = planes[i], b = planes[i + 1], c = planes[i + 2], d = planes[i + 3];
            double value = a * (a < 0 ? minX : maxX) + b * (b < 0 ? minY : maxY) + c * (c < 0 ? minZ : maxZ) + d;
            // 矩阵来自 float；边界容差随平面系数缩放，稳定视锥边缘裁决。
            double tolerance = (Math.abs(a) + Math.abs(b) + Math.abs(c) + Math.abs(d)) * 1e-6;
            if (value < -tolerance) return false;
        }
        return true;
    }
}
