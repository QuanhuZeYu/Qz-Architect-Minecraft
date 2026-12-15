package club.heiqi.qz_architect.client.ui;

import java.util.Collections;

import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 由父布局给出画布范围，拖动期间独占指针，失焦和 Escape 沿同一路径取消。 */
abstract class HandleCanvas implements SceneControl {

    boolean focused;

    abstract boolean cancel();

    final SceneNode layer() {
        return new SceneNode().size(Size.fill(1), Size.fill(1)).clip(true).control(this)
            .clickFocus(true).focusable(true).onEscape(this::cancel);
    }

    @Override
    public MeasuredSize measure(SceneNode node, Constraints constraints, SceneTextMeasurer text) {
        return new MeasuredSize(0, 0);
    }

    @Override
    public ChildPlacements arrange(SceneNode node, LayoutBox box, SceneChildMeasurer children) {
        return new ChildPlacements(Collections.emptyList());
    }

    @Override
    public boolean scrollableContent() {
        return true;
    }

    @Override
    public boolean capturesPointer() {
        return true;
    }

    @Override
    public Object pointerTarget(SceneNode node, SceneGeometryView geometry, int x, int y) {
        return geometry.get(node).box.contains(x, y) ? this : null;
    }

    @Override
    public boolean pointerTargetValid(SceneNode node, Object target) {
        return target == this;
    }

    @Override
    public void captureLost(SceneNode node) {
        cancel();
    }

    @Override
    public void focusChanged(SceneNode node, boolean focused, boolean eligible) {
        this.focused = focused && eligible;
        if (!this.focused) cancel();
    }
}
