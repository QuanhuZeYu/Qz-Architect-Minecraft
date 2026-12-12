package club.heiqi.qz_architect.client;

import java.util.Arrays;

import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.client.ClientInstanceWorkspace.Pivot;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;

/** 只保存当前视线的一次试调。只有屏幕已显示、再次命中仍成立的落点才可提交。 */
public final class InstanceSnap {

    public enum Mode {
        OVERLAP(null),
        FACE(null),
        X(Axis.X),
        Y(Axis.Y),
        Z(Axis.Z);

        private final Axis axis;

        Mode(Axis axis) {
            this.axis = axis;
        }

        public String label() {
            return "snap_" + name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    final Mode mode;
    final Pivot pivot;
    private final long[] source;
    private final SpatialTransform original;
    private SpatialTransform preview;
    private long[] target;
    private boolean shown;

    public InstanceSnap(Mode mode, Pivot pivot, InstanceFacts current) {
        this.mode = mode;
        this.pivot = pivot;
        original = current.transform;
        source = pivot.world(original);
        preview = original;
    }

    SpatialTransform update(Minecraft mc, InstanceView view) {
        long[] next = aim(mc, view);
        if (!Arrays.equals(next, target)) {
            target = next;
            preview = target == null ? original : pivot.align(original, target);
            shown = false;
        }
        return preview;
    }

    private long[] aim(Minecraft mc, InstanceView view) {
        if (view == null || !view.enabled || view.opacity == 0 || mc.playerController == null) return null;
        if (mc.objectMouseOver != null && mc.objectMouseOver.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY) {
            return null;
        }
        double reach = mc.playerController.getBlockReachDistance();
        MovingObjectPosition hit = mc.thePlayer.rayTrace(reach, 1);
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK
            || mc.thePlayer.getPosition(1).distanceTo(hit.hitVec) > reach
            || !mc.theWorld.blockExists(hit.blockX, hit.blockY, hit.blockZ)) return null;
        long[] cell = { hit.blockX, hit.blockY, hit.blockZ };
        if (mode == Mode.FACE) {
            ForgeDirection side = ForgeDirection.getOrientation(hit.sideHit);
            if (side == ForgeDirection.UNKNOWN) return null;
            cell[0] += side.offsetX;
            cell[1] += side.offsetY;
            cell[2] += side.offsetZ;
        } else if (mode.axis != null) {
            for (int axis = 0; axis < cell.length; axis++) {
                if (axis != mode.axis.ordinal()) cell[axis] = source[axis];
            }
        }
        if (view.layered && (cell[1] < view.minY || cell[1] > view.maxY)) return null;
        if (!mc.theWorld.blockExists(Math.toIntExact(cell[0]), Math.toIntExact(cell[1]), Math.toIntExact(cell[2]))) {
            return null;
        }
        return cell;
    }

    boolean targeted() {
        return target != null;
    }

    void displayed(long[] marker) {
        shown = target != null && Arrays.equals(marker, target);
    }

    boolean confirmed() {
        return shown && target != null;
    }
}
