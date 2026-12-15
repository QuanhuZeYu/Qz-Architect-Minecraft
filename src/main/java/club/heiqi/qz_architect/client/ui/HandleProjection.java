package club.heiqi.qz_architect.client.ui;

/** 格点与屏幕的局部投影。拖动固定按下帧，视角晃动和抓取偏心都不产生位移。 */
final class HandleProjection {
    final double x, y;
    private final double[] horizontal = new double[3];
    private final double[] vertical = new double[3];
    private final double[] depth = new double[3];

    static HandleProjection project(double[] camera, int width, int height, long[] point) {
        double dx = point[0] + .5 - camera[16];
        double dy = point[1] + 1.015 - camera[17];
        double dz = point[2] + .5 - camera[18];
        double w = row(camera, 3, dx, dy, dz);
        if (!(w > 0 && Math.abs(row(camera, 2, dx, dy, dz)) <= w)) return null;
        double u = row(camera, 0, dx, dy, dz) / w;
        double v = row(camera, 1, dx, dy, dz) / w;
        if (!(Math.abs(u) <= 1 && Math.abs(v) <= 1)) return null;
        return new HandleProjection(camera, width, height, w, u, v);
    }

    private static double row(double[] matrix, int i, double x, double y, double z) {
        return matrix[i] * x + matrix[i + 4] * y + matrix[i + 8] * z + matrix[i + 12];
    }

    private HandleProjection(double[] camera, int width, int height, double w, double u, double v) {
        x = (1 + u) * width * .5;
        y = (1 - v) * height * .5;
        for (int axis = 0; axis < 3; axis++) {
            int i = axis * 4;
            depth[axis] = camera[i + 3] / w;
            horizontal[axis] = (camera[i] / w - u * depth[axis]) * width * .5;
            vertical[axis] = (v * depth[axis] - camera[i + 1] / w) * height * .5;
        }
    }

    double length(int axis) {
        return Math.hypot(horizontal[axis], vertical[axis]);
    }

    double unitX(int axis) {
        return horizontal[axis] / length(axis);
    }

    double unitY(int axis) {
        return vertical[axis] / length(axis);
    }

    // 先求线性屏幕偏移对应的位移，再还原齐次分母。拒绝越过消失点或过远的解。
    long[] move(long[] start, int axis, double dx, double dy) {
        double[] delta = new double[3];
        if (axis >= 0) {
            delta[axis] = (dx * unitX(axis) + dy * unitY(axis)) / length(axis);
        } else {
            double det = horizontal[0] * vertical[2] - horizontal[2] * vertical[0];
            if (Math.abs(det) < .05 * length(0) * length(2) || Math.abs(det) < .01) return null;
            delta[0] = (dx * vertical[2] - dy * horizontal[2]) / det;
            delta[2] = (dy * horizontal[0] - dx * vertical[0]) / det;
        }
        double divisor = 1 - delta[0] * depth[0] - delta[1] * depth[1] - delta[2] * depth[2];
        if (!(divisor > .125 && divisor < 8)) return null;
        long[] result = start.clone();
        for (int i = 0; i < 3; i++) {
            double distance = delta[i] / divisor;
            if (!(Math.abs(distance) <= 256)) return null;
            result[i] += Math.round(distance);
        }
        return result;
    }
}
