package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.client.ui.ToolText;
import club.heiqi.qz_architect.core.model.ModelCurve;
import club.heiqi.qz_architect.core.model.RoadFootprint;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ArchitectTools;

/** 暂时从建模页返回世界。只持有原草稿的返回动作，捕获工具的选区独立。 */
public final class ModelSurvey {

    private enum Mode { CORNER, APPEND, REDRAW, REPLACE, INSERT }

    /** 只传操作、路点下标和形状快照，不跨世界选点持有检查器或页面节点。 */
    public static final class PathEdit {
        public static final PathEdit APPEND = new PathEdit(Mode.APPEND, -1);
        public static final PathEdit CORNER = new PathEdit(Mode.CORNER, -1);
        public static final PathEdit REDRAW = new PathEdit(Mode.REDRAW, -1);

        private final Mode mode;
        private final int index;
        private final ModelCurve.Form form;
        private final boolean closed;

        private PathEdit(Mode mode, int index) {
            this(mode, index, ModelCurve.Form.POLYLINE, false);
        }

        private PathEdit(Mode mode, int index, ModelCurve.Form form, boolean closed) {
            this.mode = mode;
            this.index = index;
            this.form = form;
            this.closed = closed;
        }

        public PathEdit onPath(ModelCurve.Form form, boolean closed) {
            return new PathEdit(mode, index, form, closed);
        }

        public static PathEdit replace(int index) {
            return new PathEdit(Mode.REPLACE, index);
        }

        public static PathEdit insertAfter(int index) {
            return new PathEdit(Mode.INSERT, index + 1);
        }

        private boolean singlePoint() {
            return mode == Mode.REPLACE || mode == Mode.INSERT;
        }
    }

    private final ToolSession session;
    private final Item tool;
    private final PathEdit edit;
    private final List<long[]> original;
    private final Consumer<List<long[]>> finish;
    private List<long[]> points;
    private long[] previewAim;
    private List<long[]> previewPoints;
    private List<long[]> previewLine;
    private boolean held;

    ModelSurvey(ToolSession session, PathEdit edit, List<long[]> points, Consumer<List<long[]>> finish) {
        this.session = session;
        this.edit = edit;
        this.original = points;
        this.points = edit.mode == Mode.REDRAW ? Collections.emptyList() : points;
        this.finish = finish;
        Minecraft mc = Minecraft.getMinecraft();
        tool = mc.thePlayer.getHeldItem() != null && mc.thePlayer.getHeldItem().getItem() == ArchitectTools.LIBRARY
            ? ArchitectTools.LIBRARY : ArchitectTools.MODEL;
        held = mc.gameSettings.keyBindUseItem.getIsKeyPressed();
        long[] start = points.get(0);
        if (edit.singlePoint()) ClientRuntime.tell(ToolText.text("model_point_pick", edit.index + 1));
        else if (edit.form == ModelCurve.Form.ARC) ClientRuntime.tell(ToolText.text("model_arc_pick"));
        else if (edit.mode == Mode.REDRAW) ClientRuntime.tell(ToolText.text("model_redraw_pick"));
        else ClientRuntime.tell(ToolText.text(edit.mode == Mode.CORNER ? "model_corner_pick" : "model_path_pick",
            start[0], start[1], start[2]));
    }

    public static long[] outside(MovingObjectPosition hit) {
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return null;
        ForgeDirection face = ForgeDirection.getOrientation(hit.sideHit);
        return new long[] { hit.blockX + face.offsetX, hit.blockY + face.offsetY, hit.blockZ + face.offsetZ };
    }

    boolean current(Minecraft mc, ToolSession active) {
        if (!mc.gameSettings.keyBindUseItem.getIsKeyPressed()) held = false;
        return session == active && session.ready() && mc.thePlayer != null && mc.thePlayer.isEntityAlive()
            && mc.thePlayer.getHeldItem() != null && mc.thePlayer.getHeldItem().getItem() == tool;
    }

    private long[] project(MovingObjectPosition hit) {
        long[] point = outside(hit);
        if (point != null) point[1] = original.get(0)[1];
        return point;
    }

    void preview(Minecraft mc, PreviewBackend backend, ToolController controller, int range) {
        long[] aim = project(mc.thePlayer.rayTrace(mc.playerController.getBlockReachDistance(), 1));
        if (edit.mode == Mode.CORNER) {
            net.minecraft.entity.EntityLivingBase eye = mc.renderViewEntity;
            backend.prepareSelection(controller.snapshot(points.get(0), aim), null, eye.posX, eye.posY, eye.posZ, range);
        } else if (points.isEmpty() && aim == null) {
            backend.clearSelection();
        } else if (!points.isEmpty() && !edit.singlePoint() && !edit.closed && edit.form == ModelCurve.Form.POLYLINE) {
            backend.prepareRoad(points, points, aim);
        } else {
            if (arcComplete() || !edit.singlePoint() && !points.isEmpty()
                && Arrays.equals(aim, points.get(points.size() - 1))) aim = null;
            // 曲线和闭合边取决于准星所在的格子。只有候选格或已确认点变化时才需要重新计算。
            if (previewPoints == null || !Arrays.equals(previewAim, aim)) {
                previewAim = aim;
                previewPoints = aim == null ? points : withPoint(aim);
                previewLine = guide(previewPoints);
            }
            backend.prepareRoad(previewPoints, previewLine, null);
        }
    }

    private List<long[]> guide(List<long[]> controls) {
        if (controls.size() < 2) return controls;
        try {
            return ModelCurve.route(controls, edit.form.ordinal(), edit.closed).grid();
        } catch (IllegalArgumentException | ArithmeticException pending) {
            // 三点圆弧未选齐或准星暂时与前两点共线时，仍画出可调整的控制点。
            return controls;
        }
    }

    public static int limit(ModelCurve.Form form) {
        return form == ModelCurve.Form.ARC ? 3 : RoadFootprint.MAX_POINTS;
    }

    private boolean arcComplete() {
        return edit.form == ModelCurve.Form.ARC && points.size() >= limit(edit.form) && edit.mode != Mode.REPLACE;
    }

    private List<long[]> withPoint(long[] point) {
        List<long[]> next = new ArrayList<>(points);
        if (edit.mode == Mode.REPLACE) next.set(edit.index, point);
        else if (edit.mode == Mode.INSERT) next.add(edit.index, point);
        else next.add(point);
        return Collections.unmodifiableList(next);
    }

    /** 返回 true 表示已收笔。原版按住使用键会连发，选点只接纳按下边沿。 */
    boolean use(Minecraft mc, MovingObjectPosition hit) {
        if (held) return false;
        held = mc.gameSettings.keyBindUseItem.getIsKeyPressed();
        if (mc.thePlayer.isSneaking()) {
            int minimum = edit.form == ModelCurve.Form.ARC ? 3 : 2;
            finish.accept(edit.mode == Mode.REDRAW && points.size() < minimum ? original : points);
            return true;
        }
        if (arcComplete()) {
            ClientRuntime.tell(ToolText.text("model_arc_full"));
            return false;
        }
        long[] point = project(hit);
        if (point == null) {
            ClientRuntime.tell(ToolText.text("model_miss"));
            return false;
        }
        if (edit.mode != Mode.REPLACE && points.size() >= RoadFootprint.MAX_POINTS) {
            ClientRuntime.tell(ToolText.text("model_point_limit", RoadFootprint.MAX_POINTS));
            finish.accept(original);
            return true;
        }
        List<long[]> next = withPoint(point);
        for (int i = 0; i < next.size(); i++) {
            long[] other = next.get(i);
            if (edit.mode != Mode.CORNER && i > 0 && Arrays.equals(other, next.get(i - 1))) {
                ClientRuntime.tell(ToolText.text("model_duplicate_point"));
                return false;
            }
            if (Math.abs(point[0] - other[0]) >= RoadFootprint.MAX_SPAN
                || Math.abs(point[2] - other[2]) >= RoadFootprint.MAX_SPAN) {
                ClientRuntime.tell(ToolText.text("model_span", RoadFootprint.MAX_SPAN));
                return false;
            }
        }
        points = next;
        previewPoints = null;
        previewLine = null;
        if (edit.mode == Mode.CORNER || edit.singlePoint() || points.size() == RoadFootprint.MAX_POINTS) {
            finish.accept(points);
            return true;
        }
        ClientRuntime.tell(ToolText.text("model_point_added", points.size(), point[0], point[2]));
        return false;
    }
}
