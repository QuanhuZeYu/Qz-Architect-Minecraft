package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneVector;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneStroke;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 入口与当前选项共用工具色，禁用和错误仍沿用主题语义。 */
enum ToolMark {
    CAPTURE(0xff087868, 0xff68dfc5, 0xffe4f6f2, 0xff123530, ScenePath.builder()
        .moveTo(8, 3).lineTo(4, 3).lineTo(4, 8)
        .moveTo(16, 3).lineTo(20, 3).lineTo(20, 8)
        .moveTo(4, 16).lineTo(4, 21).lineTo(8, 21)
        .moveTo(16, 21).lineTo(20, 21).lineTo(20, 16)
        .moveTo(8, 12).lineTo(16, 12).moveTo(12, 8).lineTo(12, 16)),
    LIBRARY(0xffa34f09, 0xffffbe6e, 0xfffff3df, 0xff38291a, ScenePath.builder()
        .moveTo(3, 4).lineTo(7, 4).lineTo(7, 20).lineTo(3, 20).close()
        .moveTo(7, 6).lineTo(11, 6).lineTo(11, 20).lineTo(7, 20)
        .moveTo(13, 5).lineTo(17, 4).lineTo(21, 19).lineTo(17, 20).close()
        .moveTo(3, 9).lineTo(7, 9)),
    INSTANCE(0xff2458be, 0xff88b6ff, 0xffeaf1ff, 0xff192b47, ScenePath.builder()
        .moveTo(12, 2).lineTo(21, 7).lineTo(21, 17).lineTo(12, 22).lineTo(3, 17).lineTo(3, 7).close()
        .moveTo(3, 7).lineTo(12, 12).lineTo(21, 7).moveTo(12, 12).lineTo(12, 22)
        .moveTo(7.5, 4.5).lineTo(16.5, 9.5)),
    MODEL(0xff7142bc, 0xffc3a0ff, 0xfff2edff, 0xff302342, ScenePath.builder()
        .moveTo(12, 2).lineTo(22, 7).lineTo(12, 12).lineTo(2, 7).close()
        .moveTo(2, 12).lineTo(12, 17).lineTo(22, 12)
        .moveTo(2, 17).lineTo(12, 22).lineTo(22, 17));

    private final int light, dark, lightSurface, darkSurface;
    private final SceneVector.Model symbol;

    ToolMark(int light, int dark, int lightSurface, int darkSurface, ScenePath.Builder path) {
        this.light = light;
        this.dark = dark;
        this.lightSurface = lightSurface;
        this.darkSurface = darkSurface;
        symbol = new SceneVector.Model(path.build(), 24, 24, null, light,
            new SceneStroke(1.8, SceneStroke.Cap.ROUND, SceneStroke.Join.ROUND, 4));
    }

    int accent(SceneAppearance.Palette palette) {
        return palette.dark ? dark : light;
    }

    SceneNode node(ScenePageContext page, SceneAppearance appearance) {
        SceneNode glyph = SceneVector.create(page, () -> symbol, () -> 0, () -> accent(appearance.colors.get()))
            .bind(NodeBinding.value(() -> PanelStyle.em(page) * 3 / 2, ToolMark::square));
        return appearance.card(SceneLayouts.center(glyph), () -> appearance.colors.get().dark ? darkSurface : lightSurface)
            .bind(NodeBinding.value(() -> PanelStyle.em(page) * 5 / 2, ToolMark::square));
    }

    private static void square(SceneNode node, int edge) {
        node.size(Size.fixed(edge), Size.fixed(edge));
    }
}
