package club.heiqi.qz_architect.content;

/** 水平截面沿 Y 拉伸。坐标、计数和蓝图分页共用同一组闭区间，内孔与外侧都保留现场。 */
public final class ModelShape {

    public final int sizeX, sizeY, sizeZ;
    public final long blocks;
    private final int radius, innerRadius;

    public static ModelShape floor(int width, int depth, int thickness) {
        return new ModelShape(width, thickness, depth, -1, -1);
    }

    public static ModelShape wall(int length, int height, int thickness, boolean alongZ) {
        return new ModelShape(alongZ ? thickness : length, height, alongZ ? length : thickness, -1, -1);
    }

    /** 半径从中心格向外计，壁厚为零表示实心。 */
    public static ModelShape cylinder(int radius, int height, int shell) {
        if (radius < 1 || shell < 0 || shell > radius) throw new IllegalArgumentException("圆柱半径或壁厚无效");
        int diameter = Math.addExact(Math.multiplyExact(radius, 2), 1);
        return new ModelShape(diameter, height, diameter, radius, shell == 0 ? -1 : radius - shell);
    }

    private ModelShape(int x, int y, int z, int radius, int innerRadius) {
        if (x < 1 || y < 1 || z < 1) throw new IllegalArgumentException("尺寸须为正整数");
        sizeX = x;
        sizeY = y;
        sizeZ = z;
        this.radius = radius;
        this.innerRadius = innerRadius;
        long area = radius < 0 ? (long) x * z : disk(radius) - disk(innerRadius);
        blocks = Math.multiplyExact(area, y);
    }

    // 格心在半径 r + 0.5 以内，即整数距离平方不超过 r² + r。
    private static long squared(int r) {
        return (long) r * (r + 1);
    }

    private static long disk(int r) {
        if (r < 0) return 0;
        long cells = 0;
        int half = r;
        for (int row = 0; row <= r; row++) {
            while ((long) half * half + (long) row * row > squared(r)) half--;
            cells += (2L * half + 1) * (row == 0 ? 1 : 2);
        }
        return cells;
    }

    public boolean contains(int x, int z) {
        if (x < 0 || x >= sizeX || z < 0 || z >= sizeZ) return false;
        if (radius < 0) return true;
        long dx = x - radius, dz = z - radius;
        long distance = dx * dx + dz * dz;
        return distance <= squared(radius) && (innerRadius < 0 || distance > squared(innerRadius));
    }
}
