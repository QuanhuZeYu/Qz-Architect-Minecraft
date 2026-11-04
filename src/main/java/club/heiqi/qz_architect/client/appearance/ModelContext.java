package club.heiqi.qz_architect.client.appearance;

/** 邻接使用蓝图坐标，几何输出当前格位局部坐标；存储分区由读取层组织。 */
public final class ModelContext {

    private final long x, y, z;

    public ModelContext(long x, long y, long z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public long getLocalX() {
        return x;
    }

    public long getLocalY() {
        return y;
    }

    public long getLocalZ() {
        return z;
    }
}
