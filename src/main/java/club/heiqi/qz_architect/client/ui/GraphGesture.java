package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import club.heiqi.qz_architect.client.ui.GraphCanvas.Camera;
import club.heiqi.qz_architect.client.ui.GraphCanvas.Hit;
import club.heiqi.qz_architect.client.ui.GraphCanvas.Part;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;

import static club.heiqi.qz_architect.client.ui.GraphCanvas.WIDTH;
import static club.heiqi.qz_architect.client.ui.GraphCanvas.height;

/** 手势期间固定起始图、视口和选区。每次移动从起点求差，吸附和四舍五入都不会逐帧累积。 */
final class GraphGesture {
    enum Mode { PAN, BOX, MOVE, LINK, CLEAR }

    final ModelGraph graph;
    final Camera view;
    final Mode mode;
    final Hit start;
    final double x, y;
    final Set<Integer> original;
    final boolean extend, keyboard;
    private final Set<Integer> moving;
    private boolean crossedThreshold;

    GraphGesture(GraphDraft draft, Camera view, Hit start, double x, double y,
        boolean box, boolean extend, boolean keyboard) {
        graph = draft.graph.get();
        original = draft.selection.get();
        this.view = view;
        this.start = start;
        this.x = x;
        this.y = y;
        this.extend = extend;
        this.keyboard = keyboard;
        if (box) mode = Mode.BOX;
        else if (start == null) mode = Mode.PAN;
        else if (start.part == Part.CLEAR) mode = Mode.CLEAR;
        else if (start.part == Part.BODY) mode = Mode.MOVE;
        else mode = Mode.LINK;
        if (mode == Mode.MOVE && !original.contains(start.node.id)) {
            Set<Integer> group = extend ? new LinkedHashSet<>(original) : new LinkedHashSet<>();
            group.add(start.node.id);
            moving = Collections.unmodifiableSet(group);
        } else moving = original;
    }

    final class Frame {
        final GraphGesture gesture = GraphGesture.this;
        final Set<Integer> ids;
        final boolean moved;
        final double dx, dy;
        final Hit target;
        final double guideX, guideY;

        Frame(double toX, double toY, Hit target, boolean snap) {
            this.target = target;
            double rawX = toX - x;
            double rawY = toY - y;
            crossedThreshold |= Math.hypot(rawX, rawY) * view.scale >= 3;
            moved = crossedThreshold;
            if (mode == Mode.MOVE) {
                Offset offset = new Offset(moved ? rawX : 0, moved ? rawY : 0);
                if (snap && moved) align(offset);
                dx = Math.round(offset.dx);
                dy = Math.round(offset.dy);
                guideX = offset.guideX;
                guideY = offset.guideY;
                ids = moved || keyboard ? moving : click();
            } else {
                dx = rawX;
                dy = rawY;
                guideX = Double.NaN;
                guideY = Double.NaN;
                ids = mode == Mode.BOX && moved ? enclosed(toX, toY) : original;
            }
        }

        boolean moves(Node node) {
            return gesture.mode == Mode.MOVE && ids.contains(node.id);
        }

        int focus(int previous) {
            if (gesture.mode == Mode.MOVE && ids.contains(start.node.id)) return start.node.id;
            return ids.isEmpty() || ids.contains(previous) ? previous : ids.iterator().next();
        }
    }

    private Set<Integer> click() {
        if (!extend || !original.contains(start.node.id) || original.size() == 1) return moving;
        Set<Integer> ids = new LinkedHashSet<>(original);
        ids.remove(start.node.id);
        return Collections.unmodifiableSet(ids);
    }

    private Set<Integer> enclosed(double endX, double endY) {
        Set<Integer> ids = extend ? new LinkedHashSet<>(original) : new LinkedHashSet<>();
        for (Node node : graph.operations) {
            if (Math.min(x, endX) <= (double) node.x + WIDTH && Math.max(x, endX) >= node.x
                && Math.min(y, endY) <= (double) node.y + height(node) && Math.max(y, endY) >= node.y) {
                ids.add(node.id);
            }
        }
        return Collections.unmodifiableSet(ids);
    }

    private static final class Offset {
        double dx, dy;
        double guideX = Double.NaN, guideY = Double.NaN;

        Offset(double dx, double dy) {
            this.dx = dx;
            this.dy = dy;
        }
    }

    /** 吸附距离以屏幕像素计。多选以手柄所在节点对齐，组内相对位置不变。 */
    private void align(Offset offset) {
        Node anchor = start.node;
        double x = anchor.x + offset.dx;
        double y = anchor.y + offset.dy;
        double nearestX = 7 / view.scale;
        double nearestY = nearestX;
        for (Node node : graph.operations) {
            if (moving.contains(node.id)) continue;
            double distanceX = Math.abs(node.x - x);
            if (distanceX < nearestX) {
                nearestX = distanceX;
                offset.dx = (double) node.x - anchor.x;
                offset.guideX = node.x;
            }
            double distanceY = Math.abs(node.y - y);
            if (distanceY < nearestY) {
                nearestY = distanceY;
                offset.dy = (double) node.y - anchor.y;
                offset.guideY = node.y;
            }
            double bottom = (double) node.y + height(node);
            double distanceBottom = Math.abs(bottom - y - height(anchor));
            if (distanceBottom < nearestY) {
                nearestY = distanceBottom;
                offset.dy = bottom - anchor.y - height(anchor);
                offset.guideY = bottom;
            }
        }
    }
}
