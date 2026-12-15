package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 底板透出现场；操作条可能盖在世界和热栏数字上，单独提高底色遮盖度。 */
final class PanelSurface {

    private static final int BASE_OPACITY = 0x9C;
    private static final int CARD_OPACITY = 0xB8;
    private static final int BAR_OPACITY = 0xEA;

    private PanelSurface() {}

    static SceneNode panel(SceneAppearance appearance, SceneNode content) {
        return appearance.panel(content, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            return alpha(colors.dark ? colors.background : colors.surface, BASE_OPACITY);
        }, () -> alpha(appearance.colors.get().border, 0xB0));
    }

    static SceneNode card(SceneAppearance appearance, SceneNode content) {
        return card(appearance, content, CARD_OPACITY);
    }

    static SceneNode bar(SceneAppearance appearance, SceneNode content) {
        return card(appearance, content, BAR_OPACITY);
    }

    private static SceneNode card(SceneAppearance appearance, SceneNode content, int opacity) {
        return appearance.card(content, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            return alpha(colors.dark ? colors.surface : colors.background, opacity);
        }, () -> 0);
    }

    private static int alpha(int color, int opacity) {
        return (color & 0x00FFFFFF) | (opacity << 24);
    }
}
