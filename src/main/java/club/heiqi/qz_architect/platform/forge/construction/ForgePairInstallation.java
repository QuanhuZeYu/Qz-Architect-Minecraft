package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.PairedInstallation;

/** 双格结构只占用两个空位。两份离线主体在第一次写入前齐备，原生连接只在双侧挂载后执行。 */
final class ForgePairInstallation {
    private final WorldServer world;
    private final ForgeConstructionChunks chunks;
    private final ForgeBlockPlacement placement;
    private final ForgeBlockContent content;
    private final UUID actor;
    private final BooleanSupplier live;
    private final boolean restore;
    private final PairedInstallation adapter;
    private final Site main, member;
    private final boolean complete;
    private boolean started;

    ForgePairInstallation(WorldServer world, ForgeConstructionChunks chunks, ForgeBlockPlacement placement,
        ForgeBlockContent content, UUID actor, BooleanSupplier live, boolean restore, Target first, int[] p,
        Target second, int[] q) throws IOException {
        this.world = world;
        this.chunks = chunks;
        this.placement = placement;
        this.content = content;
        this.actor = actor;
        this.live = live;
        this.restore = restore;
        Interpretation target = first.interpretation;
        long distance = Math.abs((long) p[0] - q[0]) + Math.abs((long) p[1] - q[1]) + Math.abs((long) p[2] - q[2]);
        if (distance != 1 || target == null || target.pairing == null || !target.primary()
            || !target.matchesCompanion(second.interpretation, second.x - first.x, second.y - first.y, second.z - first.z))
            throw new HostEncodingGap("双格安装缺少互相指认的相邻主从件");
        ForgeBlockContent.Adapter provider = content.adapter(target.identity);
        if (!(provider instanceof PairedInstallation)) throw new HostEncodingGap("宿主缺少双格安装能力");
        adapter = (PairedInstallation) provider;
        if (!adapter.adjacent(target, q[0] - p[0], q[1] - p[1], q[2] - p[2])
            || !adapter.adjacent(second.interpretation, p[0] - q[0], p[1] - q[1], p[2] - q[2]))
            throw new HostEncodingGap("双格目标引用与世界坐标不符");
        main = new Site(target, p);
        member = new Site(second.interpretation, q);
        if (main.block != member.block || main.metadata != member.metadata)
            throw new HostEncodingGap("双格安装要求一致的宿主载体");
        requireAccess();
        complete = restore && main.matches() && member.matches();
        if (!complete) {
            requireVacant();
            main.prepare();
            member.prepare();
        }
    }

    private void requireAccess() throws IOException {
        EntityPlayerMP player = ForgeBlockInstallation.requireActor(world, actor);
        if (player == null || restore && !player.capabilities.isCreativeMode
            || !main.allowed(player) || !member.allowed(player) || !writable())
            throw new HostEncodingGap("双格施工权限或区块占用已失效");
    }

    private boolean writable() {
        return !world.captureBlockSnapshots && live.getAsBoolean() && chunks.holds(main.x, main.z)
            && chunks.holds(member.x, member.z);
    }

    private void requireVacant() throws IOException {
        if (!main.empty() || !member.empty()) throw new HostEncodingGap("双格施工需要两处空位，保留已有主体");
    }

    boolean started() {
        return started;
    }

    void apply() throws IOException {
        requireAccess();
        if (complete) {
            if (!main.matches() || !member.matches()) throw new HostEncodingGap("双格结构现场已变化");
            return;
        }
        requireVacant();
        started = true;
        main.mount();
        requireAccess();
        if (!main.mounted() || !member.empty()) throw new IOException("主件安装回调改变了双格现场");
        member.mount();
        requireAccess();
        if (!mounted()) throw new IOException("双格结构挂载后主体已变化");
        adapter.connect(main.tile, member.tile, this::mounted);
        if (!mounted() || !main.matches() || !member.matches()) throw new IOException("双格原生连接回读失败");
    }

    private boolean mounted() {
        return writable() && main.mounted() && member.mounted();
    }

    private final class Site {
        final int x, y, z, metadata;
        final Interpretation target;
        final Block block;
        TileEntity tile;

        Site(Interpretation target, int[] p) throws IOException {
            this.target = target;
            x = p[0];
            y = p[1];
            z = p[2];
            String name = content.installationIdentity(target);
            metadata = content.encode(target);
            if (name == null || metadata < 0 || !target.problem.isEmpty() || !target.tileEntity)
                throw new HostEncodingGap("双格主体无法编码");
            block = ForgeCreativeRestoreWorld.block(name);
            new ForgeMetadataStorage().require(name, metadata);
            String problem = content.installationProblem(target, metadata, block.hasTileEntity(metadata));
            if (!problem.isEmpty()) throw new HostEncodingGap(problem);
        }

        boolean allowed(EntityPlayerMP player) {
            return chunks.holds(x, z) && world.canMineBlock(player, x, y, z)
                && player.canPlayerEdit(x, y, z, 1, player.getHeldItem());
        }

        boolean empty() {
            return world.getBlock(x, y, z) == Blocks.air && world.getTileEntity(x, y, z) == null;
        }

        boolean carrier() {
            return world.getBlock(x, y, z) == block && world.getBlockMetadata(x, y, z) == metadata;
        }

        boolean matches() throws IOException {
            if (!carrier()) return false;
            Interpretation actual = content.observeContent(content.installationIdentity(target), metadata,
                world.getTileEntity(x, y, z), target);
            return actual != null && actual.semanticComplete && actual.problem.isEmpty()
                && target.comparisonState().equals(actual.comparisonState());
        }

        void prepare() throws IOException {
            tile = adapter.prepareMember(target, x, y, z);
            if (tile == null || tile.getWorldObj() != null || tile.isInvalid()
                || tile.xCoord != x || tile.yCoord != y || tile.zCoord != z)
                throw new HostEncodingGap("双格离线主体坐标或生命周期异常");
        }

        void mount() throws IOException {
            if (restore) {
                placement.place(x, y, z, block, metadata, ForgeBlockPlacement.Policy.RESTORE, tile);
            } else {
                if (!placement.place(x, y, z, block, metadata, ForgeBlockPlacement.Policy.INSTALL, null))
                    throw new IOException("宿主拒绝双格载体");
                TileEntity fresh = world.getTileEntity(x, y, z);
                if (!writable() || !carrier() || !adapter.emptyCarrier(fresh) || world.getTileEntity(x, y, z) != fresh)
                    throw new IOException("双格载体被安装回调改变");
                placement.tile(x, y, z, tile);
            }
        }

        boolean mounted() {
            return carrier() && world.getTileEntity(x, y, z) == tile && tile.getWorldObj() == world && !tile.isInvalid();
        }
    }
}
