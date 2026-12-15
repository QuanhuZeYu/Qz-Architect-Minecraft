package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.client.ToolController.Selection;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneVector;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneStroke;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 两角含端点。只画包围盒，尺寸再大也只需要三个面，不访问世界内容。 */
final class SelectionDiagram {
    private static final int TOP = 0xff8fe1ce, LEFT = 0xff34ae9b, RIGHT = 0xff137c73;
    private static final SceneStroke EDGE = new SceneStroke(0.8, SceneStroke.Cap.ROUND, SceneStroke.Join.ROUND, 4);

    private final SceneVector.Model top, left, right;
    private final long volume;

    private SelectionDiagram(Selection selection) {
        long x = span(selection, 0), y = span(selection, 1), z = span(selection, 2);
        volume = x * y * z;
        double scale = 92 / Math.max(x + z, (x + z) * .5 + y);
        double w = x * scale, h = y * scale, d = z * scale;
        double a = 50 - (w + d) / 2, b = 50 - (w + d) / 4 - h / 2;
        top = face(ScenePath.builder().moveTo(a, b + d / 2).lineTo(a + d, b)
            .lineTo(a + w + d, b + w / 2).lineTo(a + w, b + (w + d) / 2), TOP);
        left = face(ScenePath.builder().moveTo(a, b + d / 2).lineTo(a + w, b + (w + d) / 2)
            .lineTo(a + w, b + (w + d) / 2 + h).lineTo(a, b + d / 2 + h), LEFT);
        right = face(ScenePath.builder().moveTo(a + w, b + (w + d) / 2).lineTo(a + w + d, b + w / 2)
            .lineTo(a + w + d, b + w / 2 + h).lineTo(a + w, b + (w + d) / 2 + h), RIGHT);
    }

    private static long span(Selection selection, int axis) {
        return Math.abs(selection.first[axis] - selection.second[axis]) + 1;
    }

    private static SceneVector.Model face(ScenePath.Builder path, int color) {
        return new SceneVector.Model(path.close().build(), 100, 100, color, RIGHT, EDGE);
    }

    static void add(ScenePageContext page, SceneNode parent, PanelStyle ui, ReadableSignal<Selection> accepted) {
        ReadableSignal<SelectionDiagram> box = page.domain().computed(page.scope(),
            () -> new SelectionDiagram(accepted.get()));
        SceneNode graphic = SceneLayouts.overlay()
            .add(SceneVector.create(page, () -> box.get().left).size(Size.fill(1), Size.fill(1)))
            .add(SceneVector.create(page, () -> box.get().right).size(Size.fill(1), Size.fill(1)))
            .add(SceneVector.create(page, () -> box.get().top).size(Size.fill(1), Size.fill(1)));
        graphic.bind(NodeBinding.value(() -> PanelStyle.em(page) * (PanelStyle.shortViewport(page) ? 7 : 11),
            (node, edge) -> node.size(Size.fixed(edge), Size.fixed(edge))));
        parent.add(SceneLayouts.center(graphic).size(Size.fill(1), Size.natural()));
        ui.text(parent, () -> ToolText.trackedText("capture_volume", ConstructionText.count(box.get().volume)), false);
    }
}
