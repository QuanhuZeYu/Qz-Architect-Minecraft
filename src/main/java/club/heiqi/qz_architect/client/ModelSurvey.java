package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.client.ui.ToolText;
import club.heiqi.qz_architect.core.model.RoadFootprint;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ArchitectTools;

/** 暂时从建模页返回世界。只持有原草稿的返回动作，捕获工具的选区独立。 */
public final class ModelSurvey {

    private final ToolSession session;
    private final boolean road;
    private final Consumer<List<long[]>> finish;
    private List<long[]> points;
    private boolean held;

    ModelSurvey(ToolSession session, boolean road, List<long[]> points, Consumer<List<long[]>> finish) {
        this.session = session;
        this.road = road;
        this.points = points;
        this.finish = finish;
        held = Minecraft.getMinecraft().gameSettings.keyBindUseItem.getIsKeyPressed();
        long[] start = points.get(0);
        ClientRuntime.tell(ToolText.text(road ? "model_path_pick" : "model_corner_pick", start[0], start[1], start[2]));
    }

    public static long[] outside(MovingObjectPosition hit) {
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return null;
        ForgeDirection face = ForgeDirection.getOrientation(hit.sideHit);
        return new long[] { hit.blockX + face.offsetX, hit.blockY + face.offsetY, hit.blockZ + face.offsetZ };
    }

    boolean current(Minecraft mc, ToolSession active) {
        if (!mc.gameSettings.keyBindUseItem.getIsKeyPressed()) held = false;
        return session == active && session.ready() && mc.thePlayer != null && mc.thePlayer.isEntityAlive()
            && mc.thePlayer.getHeldItem() != null && mc.thePlayer.getHeldItem().getItem() == ArchitectTools.MODEL;
    }

    private long[] project(MovingObjectPosition hit) {
        long[] point = outside(hit);
        if (point != null) point[1] = points.get(0)[1];
        return point;
    }

    void preview(Minecraft mc, PreviewBackend backend, ToolController controller, int range) {
        long[] aim = project(mc.thePlayer.rayTrace(mc.playerController.getBlockReachDistance(), 1));
        if (road) backend.prepareRoad(points, aim);
        else {
            net.minecraft.entity.EntityLivingBase eye = mc.renderViewEntity;
            backend.prepareSelection(controller.snapshot(points.get(0), aim), null, eye.posX, eye.posY, eye.posZ, range);
        }
    }

    /** 返回 true 表示已收笔。原版按住使用键会连发，选点只接纳按下边沿。 */
    boolean use(Minecraft mc, MovingObjectPosition hit) {
        if (held) return false;
        held = mc.gameSettings.keyBindUseItem.getIsKeyPressed();
        if (mc.thePlayer.isSneaking()) {
            finish.accept(points);
            return true;
        }
        long[] point = project(hit);
        if (point == null) {
            ClientRuntime.tell(ToolText.text("model_miss"));
            return false;
        }
        if (road && java.util.Arrays.equals(point, points.get(points.size() - 1))) return false;
        for (long[] other : points) {
            if (Math.abs(point[0] - other[0]) >= RoadFootprint.MAX_SPAN
                || Math.abs(point[2] - other[2]) >= RoadFootprint.MAX_SPAN) {
                ClientRuntime.tell(ToolText.text("model_span", RoadFootprint.MAX_SPAN));
                return false;
            }
        }
        List<long[]> next = new ArrayList<>(points);
        next.add(point);
        points = Collections.unmodifiableList(next);
        if (!road || points.size() == RoadFootprint.MAX_POINTS) {
            finish.accept(points);
            return true;
        }
        ClientRuntime.tell(ToolText.text("model_point_added", points.size(), point[0], point[2]));
        return false;
    }
}
