package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 不透明度只作用于背景层。嵌套面板降低第二层遮盖，前景、节点和输入框保留原色。 */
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

    private static SceneNode card(SceneAppearance appearance, SceneNode content, ReadableSignal<Integer> opacity,
        boolean bar) {
        return appearance.card(content, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            if (!colors.source.workbench) {
                return withAlpha(colors.dark ? colors.surface : colors.background, bar ? 0xea : 0xb8);
            }
            int percent = opacity.get();
            return bar ? alpha(colors.surface, percent) : layer(colors.surface, percent);
        }, () -> 0);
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
