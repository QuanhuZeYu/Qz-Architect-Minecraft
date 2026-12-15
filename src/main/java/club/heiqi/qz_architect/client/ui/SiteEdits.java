package club.heiqi.qz_architect.client.ui;

import java.util.ArrayDeque;
import java.util.Deque;

import club.heiqi.qz_architect.core.model.ModelHandles;

/** 取点和鼠标编辑共用历史。拖动期间只换临时版本，释放时才记一步。 */
final class SiteEdits {
    private static final int LIMIT = 64;
    private final Deque<Step> past = new ArrayDeque<>();
    private final Deque<Step> future = new ArrayDeque<>();
    private final int height;
    private Step current;
    private ModelHandles preview;
    // 界面重建时恢复操作上下文，不作为形状的撤销步骤。
    boolean whole;
    String parameter = "";

    private static final class Step {
        final ModelHandles model;
        final int index;

        Step(ModelHandles model, int index) {
            this.model = model;
            this.index = Math.min(Math.max(0, index), model.points.size() - 1);
        }
    }

    SiteEdits(ModelHandles start, int height) {
        current = new Step(start, 0);
        this.height = height;
    }

    ModelHandles model() {
        return preview != null ? preview : current.model;
    }

    int selected() {
        return current.index;
    }

    void select(int index) {
        current = new Step(current.model, index);
    }

    private void check(ModelHandles next) {
        for (long[] cell : next.points) {
            if (cell[1] < 0 || cell[1] >= height || cell[0] < -29999999 || cell[0] >= 30000000
                || cell[2] < -29999999 || cell[2] >= 30000000) {
                throw new IllegalArgumentException(ToolText.text("bounds"));
            }
        }
    }

    static long[] midpoint(long[] a, long[] b) {
        long[] mid = new long[3];
        for (int axis = 0; axis < 3; axis++) mid[axis] = Math.round((a[axis] + b[axis]) * .5);
        return mid;
    }

    void append(long[] point) {
        int index = current.model.points.size();
        apply(current.model.insert(index, point), index);
    }

    void apply(ModelHandles next, int index) {
        check(next);
        preview = null;
        if (current.model.same(next)) return;
        if (past.size() >= LIMIT) past.removeFirst();
        past.addLast(current);
        current = new Step(next, index);
        future.clear();
    }

    void drag(int index, long[] target, boolean all, boolean finish) {
        if (finish) preview = null;
        ModelHandles value = current.model.move(index, target, all);
        if (finish) {
            apply(value, index);
        } else if (!value.same(model())) {
            check(value);
            preview = value;
        }
    }

    void cancelDrag() {
        preview = null;
    }

    boolean available(boolean redo) {
        return !(redo ? future : past).isEmpty();
    }

    void history(boolean redo) {
        preview = null;
        if (!available(redo)) return;
        (redo ? past : future).addLast(current);
        current = (redo ? future : past).removeLast();
    }
}
