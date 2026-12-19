package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.model.ModelShape;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.image.ImageSource;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 按输出像素采样。截面、选材或主题变化时重建，不为大尺寸草稿创建逐格节点。 */
final class ModelDiagram {

    private static final int SIDE = 193;

    private ModelDiagram() {}

    static SceneNode create(ScenePageContext page, ReadableSignal<ModelShape> shape, MinecraftSamples samples) {
        ReadableSignal<ImageSource> image = page.domain().computed(page.scope(),
            () -> render(shape.get(), new SceneAppearance.Palette(page.theme().get()), samples));
        return SceneImage.create(page, MinecraftImageServices.shared().images(), image,
            () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)))
            .bind(NodeBinding.value(() -> PanelStyle.em(page) * (PanelStyle.shortViewport(page) ? 10 : 17),
                (node, height) -> node.size(Size.fill(1), Size.fixed(height))));
    }

    private static ImageSource render(ModelShape shape, SceneAppearance.Palette colors, MinecraftSamples samples) {
        byte[] pixels = new byte[SIDE * SIDE * 4];
        if (shape != null) {
            int[] palette = { colors.accent, colors.dark ? 0xfffbbf24 : 0xffb45309 };
            samples.tintSurface(palette);
            double width = shape.sizeX + shape.sizeZ;
            double height = width / 2 + shape.sizeY;
            double scale = Math.max(width, height) / (SIDE - 2);
            double top = (SIDE - height / scale) / 2;
            for (int u = 0; u < SIDE; u++) {
                double delta = (u - SIDE / 2) * scale + (shape.sizeX - shape.sizeZ) / 2.0;
                column(shape, palette, pixels, u, delta, scale, top);
            }
        }
        return ImageSource.bitmap(new ImageContent(SIDE, SIDE, pixels));
    }

    private static int shade(int color, int light) {
        int red = (color >>> 16 & 255) * light / 100;
        int green = (color >>> 8 & 255) * light / 100;
        int blue = (color & 255) * light / 100;
        return red << 16 | green << 8 | blue;
    }

    // 每列沿 x - z = delta 由近及远穿过格子。按顶面交区间投影，即使墙厚不足一像素也能画出侧壁。
    private static void column(ModelShape shape, int[] palette, byte[] pixels, int u,
        double delta, double scale, double top) {
        int x = (int) Math.ceil(Math.min(shape.sizeX, shape.sizeZ + delta)) - 1;
        int z = (int) Math.ceil(Math.min(shape.sizeZ, shape.sizeX - delta)) - 1;
        int limit = SIDE;
        while (x >= 0 && z >= 0 && limit > 0) {
            double left = x - delta / 2, right = z + delta / 2;
            if (shape.contains(x, z)) {
                double start = top + Math.max(left, right) / scale;
                double end = top + (Math.min(left, right) + 1) / scale;
                int first = Math.max(0, (int) Math.floor(start));
                int last = Math.min(limit, (int) Math.ceil(end + shape.sizeY / scale));
                int surface = palette[shape.accent(x, z) ? 1 : 0];
                int light = left < right ? 79 : 60;
                int rim = shade(surface, light), face = shade(palette[0], light);
                for (int v = first; v < last; v++) {
                    int color = v + .5 < end ? surface : v + .5 < end + 1 / scale ? rim : face;
                    if (scale < .12 && v == first) color = rim;
                    int index = (v * SIDE + u) * 4;
                    pixels[index] = (byte) (color >>> 16);
                    pixels[index + 1] = (byte) (color >>> 8);
                    pixels[index + 2] = (byte) color;
                    pixels[index + 3] = (byte) 255;
                }
                limit = first;
            }
            if (left >= right) x--;
            if (right >= left) z--;
        }
    }
}
