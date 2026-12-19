package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 不透明度只作用于背景层。画布透出现场，属性卡和底栏为小字保留衬底。 */
final class PanelSurface {
    private PanelSurface() {}

    static SceneNode panel(SceneAppearance appearance, SceneNode content, ReadableSignal<Integer> opacity) {
        return appearance.panel(content, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            if (colors.source.workbench) return alpha(colors.background, opacity.get());
            return withAlpha(colors.dark ? colors.background : colors.surface, 0x9c);
        }, () -> withAlpha(appearance.colors.get().border, 0xb0));
    }

    static SceneNode card(SceneAppearance appearance, SceneNode content, ReadableSignal<Integer> opacity) {
        return card(appearance, content, opacity, false);
    }

    static SceneNode bar(SceneAppearance appearance, SceneNode content, ReadableSignal<Integer> opacity) {
        return card(appearance, content, opacity, true);
    }

    /** 画布下的工具与提示沿用面板底色，不透明时省去这一层。 */
    static SceneNode toolbar(SceneAppearance appearance, SceneNode content, ReadableSignal<Integer> opacity) {
        return appearance.card(content, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            if (!colors.source.workbench || opacity.get() == 100) return 0;
            return textBackground(colors.background, opacity.get());
        }, () -> 0);
    }

    private static SceneNode card(SceneAppearance appearance, SceneNode content, ReadableSignal<Integer> opacity,
        boolean bar) {
        return appearance.card(content, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            if (!colors.source.workbench) {
                return withAlpha(colors.dark ? colors.surface : colors.background, bar ? 0xea : 0xb8);
            }
            return textBackground(colors.surface, opacity.get());
        }, () -> 0);
    }

    // 手持物可能正好压在属性或提示下方。小字衬底只透过面板剩余透光量的三分之一。
    private static int textBackground(int color, int opacity) {
        int transparency = 100 - opacity;
        return withAlpha(color, 255 - (transparency * 255 + 150) / 300);
    }

    static int layer(int color, int percent) {
        return alpha(color, percent * percent / 100);
    }

    private static int alpha(int color, int percent) {
        return withAlpha(color, (percent * 255 + 50) / 100);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | (alpha << 24);
    }
}
