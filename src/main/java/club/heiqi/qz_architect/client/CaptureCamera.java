package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.ToolController.Selection;

/** 取面原点是选区最小格，投影原点是整个取景框的中心。拖动期间固定取景，松手再适配。 */
public final class CaptureCamera {

    private static final double HOME_YAW = Math.toRadians(38);
    private static final double HOME_PITCH = Math.toRadians(27);
    private static final int[] SCALE = { 50, 75, 100, 125, 150, 200, 250, 300, 400, 500, 600, 800 };
    private static final int HOME = 2;
    private final Selection frame;
    private final int level;
    private final double panX, panY;
    public final double yaw, pitch;
    final double span;
    private final double[] horizontal, vertical;
    private final double[] center = new double[3];

    public static CaptureCamera home(Selection frame) {
        return new CaptureCamera(frame, HOME_YAW, HOME_PITCH, HOME, 0, 0);
    }

    private CaptureCamera(Selection frame, double yaw, double pitch, int level, double x, double y) {
        this.frame = frame;
        this.yaw = yaw;
        this.pitch = pitch;
        this.level = level;
        double c = Math.cos(yaw), s = Math.sin(yaw);
        double h = Math.sin(pitch);
        horizontal = new double[] { c, 0, -s };
        vertical = new double[] { s * h, -Math.cos(pitch), c * h };
        double width = 0, height = 0;
        for (int axis = 0; axis < 3; axis++) {
            center[axis] = (frame.first[axis] + frame.second[axis] + 1) * .5;
            // 始终预留两端各一格。开关仅改变图层，方便在同一位置比对。
            long size = size(frame, axis) + 2;
            width += Math.abs(horizontal[axis]) * size;
            height += Math.abs(vertical[axis]) * size;
        }
        span = Math.max(width, height) / .92 * 100 / percent();
        // 位移以正方形视口边长为单位，映回正交基后取面和手柄共用同一原点。
        panX = clamp(x, width * .5 / span);
        panY = clamp(y, height * .5 / span);
        for (int axis = 0; axis < 3; axis++) {
            center[axis] -= (horizontal[axis] * panX + vertical[axis] * panY) * span;
        }
    }

    private static double clamp(double value, double limit) {
        return Math.max(-limit, Math.min(limit, value));
    }

    public int percent() {
        return SCALE[level];
    }

    public boolean canZoom(int step) {
        return level + step >= 0 && level + step < SCALE.length;
    }

    public CaptureCamera zoom(int step, double x, double y) {
        if (!canZoom(step)) return this;
        double ratio = (double) SCALE[level + step] / percent();
        return new CaptureCamera(frame, yaw, pitch, level + step,
            x + (panX - x) * ratio, y + (panY - y) * ratio);
    }

    public CaptureCamera pan(double dx, double dy) {
        return new CaptureCamera(frame, yaw, pitch, level, panX + dx, panY + dy);
    }

    public CaptureCamera rotate(double yaw, double pitch) {
        return new CaptureCamera(frame, yaw, pitch, level, panX, panY);
    }

    public CaptureCamera reframe(Selection next) {
        return new CaptureCamera(next, yaw, pitch, level, panX, panY);
    }

    /** 放大后切角或微调，只在新角点超出可编辑区域时把它移回视口。 */
    public CaptureCamera reveal(int corner) {
        if (level <= HOME && panX == 0 && panY == 0) return this;
        double[] p = project(frame, corner);
        double x = clamp(p[0], .39) - p[0];
        double y = clamp(p[1], .39) - p[1];
        return x == 0 && y == 0 ? this : pan(x, y);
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
