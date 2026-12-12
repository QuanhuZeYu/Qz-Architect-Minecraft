package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.platform.forge.construction.ForgePlacementGroup.Member;

/** 箱体回调只允许影响本动作声明的合法同型配对，组外容器保持现场。 */
final class ForgeChestInstallation {

    private static final int[][] NEIGHBORS = { { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 } };

    private ForgeChestInstallation() {}

    private static boolean chest(String identity) {
        return identity.equals("minecraft:chest") || identity.equals("minecraft:trapped_chest");
    }

    static String problem(WorldServer world, ForgeConstructionChunks chunks, List<Member> members, Member member,
        Actual before, boolean survival) throws IOException {
        String identity = member.plan.identity;
        if (!chest(identity)) return "";
        int[] p = member.position;
        if (identity.equals(before.identity) && !(world.getTileEntity(p[0], p[1], p[2]) instanceof TileEntityChest))
            return "箱体现场方块实体类型不支持";
        if (!survival) return "";
        String facing = SemanticFields.text(member.plan.state, "facing");
        Member partner = null;
        for (Member other : members) {
            if (other == member || !other.plan.identity.equals(identity) || other.position[1] != p[1]) continue;
            int dx = other.position[0] - p[0];
            int dz = other.position[2] - p[2];
            if (Math.abs(dx) + Math.abs(dz) != 1) continue;
            if (partner != null) return "箱体安装组存在多个同型邻箱";
            partner = other;
            if (!Objects.equals(facing, SemanticFields.text(other.plan.state, "facing"))) return "双箱安装朝向不一致";
            boolean acrossX = "north".equals(facing) || "south".equals(facing);
            boolean acrossZ = "east".equals(facing) || "west".equals(facing);
            if (!(acrossX && dx != 0 || acrossZ && dz != 0)) return "双箱安装配对轴与朝向不兼容";
        }
        return checkNeighbors(world, chunks, member, partner);
    }

    private static String checkNeighbors(WorldServer world, ForgeConstructionChunks chunks, Member member,
        Member partner) throws IOException {
        int[] p = member.position;
        for (int[] offset : NEIGHBORS) {
            int x = p[0] + offset[0];
            int z = p[2] + offset[1];
            if (partner != null && partner.position[0] == x && partner.position[2] == z) continue;
            chunks.acquire(x, z);
            if (world.getBlock(x, p[1], z) == member.block) return "组外相邻箱体会受安装回调影响，保留现场";
        }
        return "";
    }

    static boolean orient(WorldServer world, List<Member> members, ForgeBlockPlacement placement, BooleanSupplier live) {
        for (Member member : members) {
            if (!chest(member.plan.identity)) continue;
            if (!member.installed(world) || !live.getAsBoolean()) return false;
            int[] p = member.position;
            placement.metadata(p[0], p[1], p[2], member.metadata);
            if (!member.installed(world) || !live.getAsBoolean()) return false;
        }
        return true;
    }
}
