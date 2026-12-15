package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.ToolController.Selection;

/** 取面原点是选区最小格，投影原点是整个取景框的中心。拖动期间固定取景，松手再适配。 */
public final class CaptureCamera {

    public static final double HOME_YAW = Math.toRadians(38);
    public static final double HOME_PITCH = Math.toRadians(27);
    public final double yaw, pitch;
    final double span;
    private final double[] horizontal, vertical;
    private final double[] center = new double[3];

    public CaptureCamera(Selection frame, double yaw, double pitch) {
        this.yaw = yaw;
        this.pitch = pitch;
        double c = Math.cos(yaw), s = Math.sin(yaw);
        double h = Math.sin(pitch);
        horizontal = new double[] { c, 0, -s };
        vertical = new double[] { s * h, -Math.cos(pitch), c * h };
        double width = 0, height = 0;
        for (int axis = 0; axis < 3; axis++) {
            center[axis] = (frame.first[axis] + frame.second[axis] + 1) * .5;
            long size = size(frame, axis);
            width += Math.abs(horizontal[axis]) * size;
            height += Math.abs(vertical[axis]) * size;
        }
        span = Math.max(width, height) / .79;
    }

    public static long size(Selection selection, int axis) {
        return Math.abs(selection.first[axis] - selection.second[axis]) + 1;
    }

    double origin(Selection selection, int axis) {
        return center[axis] - Math.min(selection.first[axis], selection.second[axis]);
    }

    // 三个位分别选择 X、Y、Z 的外侧面。单格也有上下两个不同的抓取点。
    public static boolean high(int corner, int axis) {
        return (corner & (1 << axis)) != 0;
    }

    public double[] project(Selection selection, int corner) {
        double x = 0, y = 0;
        for (int axis = 0; axis < 3; axis++) {
            double offset = high(corner, axis) ? size(selection, axis) : 0;
            double delta = offset - origin(selection, axis);
            x += horizontal[axis] * delta;
            y += vertical[axis] * delta;
        }
        return new double[] { x / span, y / span };
    }

    /** 拖动量相对于取景边长。俯角由控制器限制在非奇异区间，求按下时水平面的逆映射。 */
    public long[] drag(double dx, double dy, boolean height) {
        if (height) return new long[] { 0, Math.round(dy * span / vertical[1]), 0 };
        double det = horizontal[0] * vertical[2] - horizontal[2] * vertical[0];
        long x = Math.round((dx * vertical[2] - dy * horizontal[2]) * span / det);
        long z = Math.round((dy * horizontal[0] - dx * vertical[0]) * span / det);
        return new long[] { x, 0, z };
    }
}
