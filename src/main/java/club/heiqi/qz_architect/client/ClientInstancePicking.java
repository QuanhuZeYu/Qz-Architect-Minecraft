package club.heiqi.qz_architect.client;

import java.util.UUID;

import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;

import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 工作对象仍按包围框点选，但框先应用同一客户端显示与世界分层条件。 */
final class ClientInstancePicking {

    private ClientInstancePicking() {}

    // 原生射线按浮点视线求交，包围盒按归一化视线求交。同一面允许舍入误差，仍受原触及限制。
    private static final double FACE_EPSILON = 1e-6;

    static UUID pick(Iterable<InstanceFacts> instances, ClientInstanceWorkspace workspace, int dimension,
        Vec3 eye, Vec3 look, double reach, double blockDistance) {
        look = look.normalize();
        UUID selected = null;
        double nearest = Math.min(reach, blockDistance + FACE_EPSILON);
        for (InstanceFacts facts : instances) {
            if (facts.dimension != dimension || !facts.contentAvailable() || facts.id.equals(workspace.hidden())) continue;
            InstanceView view = workspace.view(facts.id);
            if (view == null || !view.enabled || view.opacity == 0) continue;
            long[] a = facts.transform.cell(0, 0, 0);
            long[] b = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
            long[] min = new long[3], max = new long[3];
            for (int axis = 0; axis < 3; axis++) {
                min[axis] = Math.min(a[axis], b[axis]);
                max[axis] = Math.addExact(Math.max(a[axis], b[axis]), 1);
            }
            if (view.layered) {
                if (facts.transform.basis()[1] < 0) max[1] = Math.addExact(max[1], 1);
                min[1] = Math.max(min[1], view.minY);
                if (view.maxY < max[1] - 1) max[1] = view.maxY + 1;
                if (min[1] >= max[1]) continue;
            }
            double distance = PreviewPicking.intersection(min, max, eye, look);
            if (distance <= nearest && (selected == null || distance < nearest || facts.id.compareTo(selected) < 0)) {
                nearest = distance;
                selected = facts.id;
            }
        }
        return selected;
    }

    static PreviewPicking.Hit projected(InstanceFacts facts, PreviewSession preview, Vec3 eye, Vec3 look,
        MovingObjectPosition block, double distance, boolean inspection) {
        if (!ready(facts, preview)) return null;
        boolean hit = block != null && block.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK;
        double reach = hit ? Math.min(distance, eye.distanceTo(block.hitVec) + FACE_EPSILON) : distance;
        return PreviewPicking.trace(preview, eye, look, Math.min(512, reach), inspection || preview.projection != null);
    }

    private static boolean ready(InstanceFacts facts, PreviewSession preview) {
        return preview != null && preview.active && !preview.closed && !preview.failed && preview.opacity > 0
            && preview.facts == facts && preview.transform == facts.transform;
    }

    /** 投影可能先于世界方块命中。若网格已隐藏完成项，仍可检查同格实际方块，不选取邻格。 */
    static SiteInspection.Cell pointed(InstanceFacts facts, PreviewSession preview, Vec3 eye, Vec3 look,
        MovingObjectPosition block, double distance) {
        PreviewPicking.Hit projected = projected(facts, preview, eye, look, block, distance, true);
        if (projected != null) return new SiteInspection.Cell(projected.x, projected.y, projected.z);
        if (!ready(facts, preview) || preview.projection != null || block == null
            || block.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK || eye.distanceTo(block.hitVec) > distance) {
            return null;
        }
        long[] local = facts.transform.inverseCell(block.blockX, block.blockY, block.blockZ);
        if (local[0] < 0 || local[0] >= facts.sizeX || local[1] < 0 || local[1] >= facts.sizeY
            || local[2] < 0 || local[2] >= facts.sizeZ || !preview.visibleCell(local[0], local[1], local[2])) return null;
        return new SiteInspection.Cell(block.blockX, block.blockY, block.blockZ);
    }
}
