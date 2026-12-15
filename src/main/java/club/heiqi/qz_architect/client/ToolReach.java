package club.heiqi.qz_architect.client;

import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;

import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;

/** 选点工具独立于玩家交互和放置触及。 */
public final class ToolReach {

    private ToolReach() {}

    public static int distance() {
        return ArchitectDiagnostics.toolReach();
    }

    public static MovingObjectPosition hit(Minecraft mc) {
        return hit(mc, distance());
    }

    private static MovingObjectPosition hit(Minecraft mc, int distance) {
        if (mc.thePlayer == null || mc.theWorld == null) return null;
        MovingObjectPosition hit = mc.thePlayer.rayTrace(distance, 1);
        return hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK ? hit : null;
    }

    /** 仅选区和蓝图定位允许空中落点；现场绘制需要真实命中面。 */
    public static long[] target(Minecraft mc) {
        int distance = distance();
        MovingObjectPosition hit = hit(mc, distance);
        if (hit != null) return new long[] { hit.blockX, hit.blockY, hit.blockZ };
        if (mc.thePlayer == null || mc.theWorld == null) return null;
        Vec3 eye = mc.thePlayer.getPosition(1), look = mc.thePlayer.getLook(1);
        return new long[] { (long) Math.floor(eye.xCoord + look.xCoord * distance),
            (long) Math.floor(eye.yCoord + look.yCoord * distance),
            (long) Math.floor(eye.zCoord + look.zCoord * distance) };
    }
}
