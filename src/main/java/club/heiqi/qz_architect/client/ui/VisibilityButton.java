package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.control.SceneVector;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneStroke;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 图标表示当前状态，语义名称与提示说明下一步操作和目标。 */
final class VisibilityButton {
    private static final SceneVector.Model OPEN = icon(ScenePath.builder()
        .moveTo(2, 12).cubicTo(7, 3, 17, 3, 22, 12).cubicTo(17, 21, 7, 21, 2, 12).close()
        .moveTo(9, 12).cubicTo(9, 8, 15, 8, 15, 12).cubicTo(15, 16, 9, 16, 9, 12).close());
    private static final SceneVector.Model HIDDEN = icon(ScenePath.builder()
        .moveTo(3, 3).lineTo(21, 21)
        .moveTo(6, 7).quadTo(3.5, 9, 2, 12).quadTo(8, 22, 17, 18)
        .moveTo(10, 5.5).quadTo(17, 4, 22, 12).quadTo(21, 14, 19.5, 15.5));

    private VisibilityButton() {}

    private static SceneVector.Model icon(ScenePath.Builder path) {
        return new SceneVector.Model(path.build(), 24, 24, null, 0xff000000,
            new SceneStroke(2, SceneStroke.Cap.ROUND, SceneStroke.Join.ROUND, 4));
    }

    static SceneNode create(ScenePageContext page, ReadableSignal<Boolean> visible, ReadableSignal<String> name,
        SceneCommand command) {
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        SceneNode glyph = SceneVector.create(page, () -> visible.get() ? OPEN : HIDDEN, () -> 0, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            if (!command.executable().get()) {
                return colors.source.disabledText;
            }
            return visible.get() ? colors.accent : colors.muted;
        }).size(Size.fill(1), Size.fill(1));
        // 用标准动作根承载整格命中，避免只有细描边可点。
        SceneNode action = appearance.action(name, glyph, command, SceneAppearance.Role.GHOST, visible)
            .own(appearance.scope)
            .bind(NodeBinding.value(() -> PanelStyle.em(page), (button, em) -> {
                button.size(Size.fixed(em * 2), Size.fixed(em * 2));
                button.padding(em / 3);
            }));
        SceneTooltip.attach(page, action, () -> SceneTooltip.Content.text(name.get()));
        return action;
    }
}
