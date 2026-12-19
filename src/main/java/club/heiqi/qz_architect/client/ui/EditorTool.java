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

/** 动作根负责整个方形热区、键盘与读屏，细线图形只承担标识。 */
enum EditorTool {
    BOX("graph_box", "B", ScenePath.builder()
        .moveTo(9, 3).lineTo(4, 3).lineTo(4, 8).moveTo(15, 3).lineTo(20, 3).lineTo(20, 8)
        .moveTo(4, 14).lineTo(4, 19).lineTo(9, 19).moveTo(11, 11).lineTo(21, 15).lineTo(16, 16)
        .lineTo(15, 21).close()),
    SNAP("graph_snap", "Ctrl", ScenePath.builder()
        .moveTo(4, 4).lineTo(9, 4).lineTo(9, 13).cubicTo(9, 17, 15, 17, 15, 13).lineTo(15, 4)
        .lineTo(20, 4).lineTo(20, 13).cubicTo(20, 23.5, 4, 23.5, 4, 13).close()
        .moveTo(4, 8).lineTo(9, 8).moveTo(15, 8).lineTo(20, 8)),
    FRAME("graph_frame", ".", ScenePath.builder()
        .moveTo(3, 12).lineTo(8, 12).moveTo(16, 12).lineTo(21, 12)
        .moveTo(12, 3).lineTo(12, 8).moveTo(12, 16).lineTo(12, 21)
        .moveTo(12, 5).cubicTo(21.3, 5, 21.3, 19, 12, 19).cubicTo(2.7, 19, 2.7, 5, 12, 5).close()),
    FIT("graph_fit", "Home", ScenePath.builder()
        .moveTo(9, 4).lineTo(3, 4).lineTo(3, 10).moveTo(15, 4).lineTo(21, 4).lineTo(21, 10)
        .moveTo(9, 20).lineTo(3, 20).lineTo(3, 14).moveTo(15, 20).lineTo(21, 20).lineTo(21, 14)
        .moveTo(8, 9).lineTo(16, 9).lineTo(16, 15).lineTo(8, 15).close()),
    THEME("graph_theme", "", ScenePath.builder()
        .moveTo(12, 3).cubicTo(24, 3, 24, 21, 12, 21).cubicTo(0, 21, 0, 3, 12, 3).close()
        .moveTo(12, 3).lineTo(12, 21).moveTo(15, 7).lineTo(15, 17).moveTo(18, 10).lineTo(18, 14)),
    UNDO("graph_undo", "Ctrl Z", ScenePath.builder()
        .moveTo(9, 5).lineTo(4, 10).lineTo(9, 15).moveTo(4, 10).lineTo(14, 10).cubicTo(18, 10, 20, 13, 20, 18)),
    REDO("graph_redo", "Ctrl Shift Z", ScenePath.builder()
        .moveTo(15, 5).lineTo(20, 10).lineTo(15, 15).moveTo(20, 10).lineTo(10, 10).cubicTo(6, 10, 4, 13, 4, 18)),
    ALL("graph_all", "A", ScenePath.builder()
        .moveTo(3, 4).lineTo(13, 4).lineTo(13, 11).lineTo(3, 11).close()
        .moveTo(11, 14).lineTo(21, 14).lineTo(21, 21).lineTo(11, 21).close()
        .moveTo(5, 15).lineTo(5, 18).lineTo(7, 18).moveTo(17, 7).lineTo(19, 7).lineTo(19, 10)),
    PAN("graph_view_pan", "Shift MMB", ScenePath.builder()
        .moveTo(3, 12).lineTo(21, 12).moveTo(12, 3).lineTo(12, 21)
        .moveTo(6, 9).lineTo(3, 12).lineTo(6, 15).moveTo(18, 9).lineTo(21, 12).lineTo(18, 15)
        .moveTo(9, 6).lineTo(12, 3).lineTo(15, 6).moveTo(9, 18).lineTo(12, 21).lineTo(15, 18));

    private final String key, shortcut;
    private final SceneVector.Model icon;

    EditorTool(String key, String shortcut, ScenePath.Builder path) {
        this.key = key;
        this.shortcut = shortcut;
        icon = new SceneVector.Model(path.build(), 24, 24, null, 0xffffffff,
            new SceneStroke(1.9, SceneStroke.Cap.ROUND, SceneStroke.Join.ROUND, 4));
    }

    SceneNode button(ScenePageContext page, SceneAppearance ui, PanelText labels, SceneCommand command,
        ReadableSignal<Boolean> active) {
        ReadableSignal<String> name = () -> labels.text(key);
        SceneNode glyph = SceneVector.create(page, () -> icon, () -> 0, () -> {
            SceneAppearance.Palette palette = ui.colors.get();
            if (!command.executable().get()) return palette.border;
            return active.get() ? palette.accent : palette.text;
        }).bind(NodeBinding.value(() -> PanelStyle.em(page) * 5 / 4, EditorTool::square));
        SceneNode action = ui.action(name, glyph, command, SceneAppearance.Role.ENTRY, active)
            .bind(NodeBinding.value(() -> PanelStyle.em(page) * 2, EditorTool::square));
        return SceneTooltip.attach(page, action, () -> SceneTooltip.Content.text(name.get(), shortcut));
    }

    private static void square(SceneNode node, int size) {
        node.size(Size.fixed(size), Size.fixed(size));
    }
}
