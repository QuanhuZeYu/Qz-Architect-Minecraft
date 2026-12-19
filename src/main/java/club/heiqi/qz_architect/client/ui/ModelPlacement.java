package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.model.ModelShape;

/** 落点与形体作为一次提交的整体快照；界面范围和放置协议均按同一包围盒换算。 */
final class ModelPlacement {

    final ModelShape shape;
    final long x, y, z;

    ModelPlacement(ModelShape shape, long x, long y, long z) {
        this.shape = shape;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    boolean fits(int height) {
        return y >= 0 && y + shape.sizeY <= height && x >= -29999999 && x + shape.sizeX <= 30000000
            && z >= -29999999 && z + shape.sizeZ <= 30000000;
    }

    String bounds(PanelText text) {
        return text.text("model_bounds", x, y, z, x + shape.sizeX - 1, y + shape.sizeY - 1, z + shape.sizeZ - 1);
    }

    long[] target() {
        // 与 WorldInteraction 的正 Y 放置对齐，偶数边用偏正向的中心格。
        return new long[] { x + shape.sizeX / 2, y, z + shape.sizeZ / 2 };
    }
}
