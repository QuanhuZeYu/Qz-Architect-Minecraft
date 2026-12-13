package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Disposition;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Placement;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 单次有界组合安装：完整只读准备后逐笔写入，已受理的现场与材料不回退。 */
final class ForgePlacementGroup {

    private final ForgeConstructionWorld source;
    private final WorldServer world;
    private final ForgeConstructionChunks chunks;
    private final ForgeBlockPlacement placement;
    private final ForgeMetadataStorage metadataStorage;
    private final ForgeBlockContent content;
    private final Mode mode;
    private final UUID actor;
    private final BooleanSupplier live;
    private final Action action;
    private final boolean survival;
    private final List<Member> members = new ArrayList<>();
    private boolean accepted;

    /** 一份编码结果对应一个实际格位；邻接校验、写入和通知不再维护平行下标。 */
    static final class Member {

        final Placement plan;
        final int[] position;
        final Block block;
        final int metadata;

        Member(Placement plan, int[] position, Block block, int metadata) {
            this.plan = plan;
            this.position = position;
            this.block = block;
            this.metadata = metadata;
        }

        boolean installed(WorldServer world) {
            return world.getBlock(position[0], position[1], position[2]) == block;
        }
    }

    ForgePlacementGroup(ForgeConstructionWorld source, WorldServer world, ForgeConstructionChunks chunks,
        ForgeBlockPlacement placement, ForgeMetadataStorage metadataStorage, ForgeBlockContent content, Mode mode,
        UUID actor, BooleanSupplier live, Action action) {
        this.source = source;
        this.world = world;
        this.chunks = chunks;
        this.placement = placement;
        this.metadataStorage = metadataStorage;
        this.content = content;
        this.mode = mode;
        this.actor = actor;
        this.live = live;
        this.action = action;
        this.survival = mode == Mode.SURVIVAL;
    }

    private Outcome stopped(String reason) {
        return new Outcome(accepted ? Disposition.UNKNOWN : Disposition.UNCHANGED, false,
            Collections.emptyList(), Collections.emptyList(),
            reason + (accepted ? "，保留已写现场与预扣材料" : "，未发起写入"));
    }

    private static Outcome unchanged(String reason) {
        return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), reason);
    }

    private Outcome qualification() {
        if (!live.getAsBoolean()) return stopped("当前施工玩家授权或参与资格已失效");
        if (world.captureBlockSnapshots) return stopped("世界正在捕获其他动作");
        return null;
    }

    private boolean writable() {
        return live.getAsBoolean() && !world.captureBlockSnapshots;
    }

    Outcome execute() throws IOException {
        Outcome problem = prepare();
        if (problem != null) return problem;
        for (Member member : members) {
            Interpretation target = member.plan.target.interpretation;
            if (target != null && target.pairing != null) return installPair();
        }
        boolean custom = content.customInstallation(action.identity, mode);
        problem = qualification();
        if (problem != null) return problem;
        if (custom) return installCustom();
        for (Member member : members) {
            problem = install(member);
            if (problem != null) return problem;
        }
        // 第二箱的回调可改变第一箱的朝向；恢复也属于安装，不是可忽略的后续通知。
        if (accepted && !ForgeChestInstallation.orient(world, members, placement, this::writable))
            return stopped("恢复箱体朝向期间主体变化或施工资格失效");
        return notifyInstalled();
    }

    private Outcome prepare() throws IOException {
        if (action.force && mode != Mode.CREATIVE) throw new IOException("生存实例不得执行强制覆盖");
        for (Placement plan : action.placements) {
            Outcome problem = encode(plan);
            if (problem != null) return problem;
        }
        // 整组齐备后才核对相邻成员；任一格位不满足时没有写入，也没有通知责任。
        for (Member member : members) {
            Outcome problem = checkSite(member, source.at(member.plan.target, member.position));
            if (problem != null) return problem;
        }
        return null;
    }

    private Outcome encode(Placement plan) throws IOException {
        int[] p = source.position(plan.target);
        for (Member prior : members) {
            if (java.util.Arrays.equals(prior.position, p)) throw new IOException("安装组包含重复格位");
        }
        if (!chunks.holds(p[0], p[2])) throw new IOException("动作必需区块未持有占用");
        Interpretation intent = plan.target.interpretation;
        String installation = intent == null ? content.installationIdentity(plan.identity, plan.state)
            : content.installationIdentity(intent);
        Block block = installation == null ? null : (Block) Block.blockRegistry.getObject(installation);
        if (block == null || !installation.equals(Block.blockRegistry.getNameForObject(block)))
            return unchanged("目标方块安装能力不可用：" + plan.identity);
        int encoded = intent == null ? content.encode(plan.identity, plan.state) : content.encode(intent);
        if (encoded < 0) return unchanged("宿主不能编码目标语义姿态：" + plan.identity);
        metadataStorage.require(installation, encoded);
        boolean provider = block.hasTileEntity(encoded);
        if (intent == null) {
            if (provider != plan.tileEntity) return unchanged("目标附加状态与宿主安装能力不符");
        } else {
            String problem = content.installationProblem(intent, encoded, provider);
            if (!problem.isEmpty()) return unchanged(problem);
        }
        members.add(new Member(plan, p, block, encoded));
        return null;
    }

    private Outcome checkSite(Member member, Actual before) throws IOException {
        Placement plan = member.plan;
        if (!same(before, plan.expected)) return stopped("现场已变化");
        boolean configuring = canConfigure(plan, before);
        if (survival) {
            if (plan.identity.equals("minecraft:air") && !matches(before, plan)) return stopped("生存建造保留目标空气格现场");
            if (!before.replaceable && !configuring) return stopped("生存安装组包含不可替换方块");
        } else if (!action.force && !matches(before, plan) && !air(before) && !existingTile(member, before)) {
            return stopped("现场主体冲突");
        }
        if (!configuring && !before.solidSupport) return stopped("目标安装缺少支撑或放置条件");
        // 同一方块也可能先改木种或朝向再配置实体。仅明确接管配置的适配器自行裁决。
        if (!configuring && !air(before) && !matches(before, plan)) {
            Outcome denied = checkRemoval(member);
            if (denied != null) return denied;
        }
        String problem = ForgeChestInstallation.problem(world, chunks, members, member, before, survival);
        return problem.isEmpty() ? null : stopped(problem);
    }

    // 整组预检与每次普通写入前都按原主体核验，避免同步回调改变相邻成员。
    private Outcome checkRemoval(Member member) throws IOException {
        int[] p = member.position;
        Placement plan = member.plan;
        ForgeBlockContent.RestoreTarget target = new ForgeBlockContent.RestoreTarget(
            plan.identity, plan.state, plan.tileEntity);
        Block previous = world.getBlock(p[0], p[1], p[2]);
        int metadata = world.getBlockMetadata(p[0], p[1], p[2]);
        TileEntity tile = world.getTileEntity(p[0], p[1], p[2]);
        try {
            content.checkRemoval(new ForgeBlockContent.RestoreContext(content, target, 0, world,
                p[0], p[1], p[2], member.block, member.metadata, previous, metadata, tile, null, actor));
        } catch (ForgeBlockContent.HostEncodingGap gap) {
            return stopped(gap.getMessage());
        }
        if (previous != world.getBlock(p[0], p[1], p[2]) || metadata != world.getBlockMetadata(p[0], p[1], p[2])
            || tile != world.getTileEntity(p[0], p[1], p[2])) return stopped("核验替换权限期间现场已变化");
        return null;
    }

    private boolean existingTile(Member member, Actual before) {
        Placement plan = member.plan;
        if (!before.identity.equals(plan.identity) || !member.installed(world)) return false;
        if (plan.tileEntity && before.tileEntity) return true;
        int[] p = member.position;
        return content.internalTileEntity(plan.target.interpretation) && world.getTileEntity(p[0], p[1], p[2]) != null;
    }

    private Outcome installPair() throws IOException {
        if (members.size() != 2) return unchanged("双格结构缺少完整安装组");
        Member first = members.get(0);
        Member second = members.get(1);
        ForgePairInstallation pair;
        try {
            pair = new ForgePairInstallation(world, chunks, placement, content, actor, this::writable, false,
                first.plan.target, first.position, second.plan.target, second.position);
        } catch (IOException gap) {
            return unchanged(gap.getMessage());
        }
        try {
            pair.apply();
        } catch (IOException failure) {
            if (!pair.started()) return unchanged(failure.getMessage());
            return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(),
                "双格安装中断，保留现场与预扣材料：" + failure.getMessage(), failure);
        }
        return notifyInstalled();
    }

    private Outcome installCustom() throws IOException {
        int[] p = members.get(0).position;
        placement.configured(p[0], p[1], p[2]);
        Outcome result = content.install(world, p, action, actor, this::writable);
        // 适配器持有内部写入边界与回执；后置失效不能推翻已完成的安装事实。
        if (result.disposition == Disposition.UNCHANGED && !writable())
            return stopped("安装期间施工玩家授权或参与资格已失效");
        return result;
    }

    private Outcome install(Member member) throws IOException {
        Placement plan = member.plan;
        int[] p = member.position;
        // 上一成员的原生回调可改变本格和相邻箱体，不能复用预检时的现场。
        Actual before = source.at(plan.target, p);
        Outcome problem = checkSite(member, before);
        if (problem != null) return problem;
        if (!survival && matches(before, plan)) return qualification();
        boolean configureOnly = !survival && existingTile(member, before);
        problem = qualification();
        if (problem != null) return problem;
        if (!configureOnly) {
            if (!placement.place(p[0], p[1], p[2], member.block, member.metadata, ForgeBlockPlacement.Policy.INSTALL, null))
                return stopped("宿主未受理完整组合安装动作");
            accepted = true;
            // setter 可同步触发其他模组。只复核主体；双箱等合法邻接回调允许改变朝向。
            if (!member.installed(world)) return stopped("安装回调已替换目标方块");
            problem = qualification();
            if (problem != null) return problem;
        }
        accepted |= placement.metadata(p[0], p[1], p[2], member.metadata);
        if (!member.installed(world)) return stopped("朝向回调已替换目标方块");
        problem = qualification();
        if (problem != null || !plan.tileEntity) return problem;
        TileEntity tile = world.getTileEntity(p[0], p[1], p[2]);
        if (tile == null || tile.getWorldObj() != world || tile.isInvalid())
            return stopped("安装主体缺少有效的方块实体");
        placement.configured(p[0], p[1], p[2]);
        ForgeBlockInstallation.configure(tile, (String) Block.blockRegistry.getNameForObject(member.block),
            plan.state, member.metadata, content.adapter(plan.identity), actor,
            () -> writable() && member.installed(world) && world.getTileEntity(p[0], p[1], p[2]) == tile
                && !tile.isInvalid());
        accepted = true;
        return null;
    }

    private Outcome notifyInstalled() {
        Throwable updateProblem = null;
        try {
            for (Member member : members) {
                if (!writable()) {
                    updateProblem = new IOException("安装已执行，后续通知前施工玩家授权或参与资格已失效");
                    break;
                }
                int[] p = member.position;
                placement.notifyNeighbors(p[0], p[1], p[2], member.block, false);
                if (!writable()) {
                    updateProblem = new IOException("安装已执行，后续通知期间施工玩家授权或参与资格已失效");
                    break;
                }
            }
        } catch (RuntimeException error) {
            updateProblem = new IOException("安装已执行，宿主后续更新异常", error);
        }
        return new Outcome(Disposition.APPLIED, true, action.materials, action.returned, "", updateProblem);
    }

    private static boolean same(Actual a, Actual b) {
        return a.identity.equals(b.identity) && java.util.Objects.equals(a.state, b.state)
            && a.sourceToken == b.sourceToken
            && a.tileEntity == b.tileEntity
            && a.solidSupport == b.solidSupport
            && a.replaceable == b.replaceable;
    }

    private static boolean air(Actual value) {
        return value.identity.equals("minecraft:air") && !value.tileEntity;
    }

    private static boolean matches(Actual value, Placement target) {
        club.heiqi.qz_architect.core.content.SemanticValue state = target.target.interpretation == null ? target.state
            : target.target.interpretation.comparisonState();
        return value.identity.equals(target.identity) && state.equals(value.state)
            && value.tileEntity == target.tileEntity;
    }

    /** 仅单格既存所属主体可声明配置；每次都以当前固定观测重判，不成为替换通行证。 */
    private boolean canConfigure(Placement member, Actual before) {
        return action.placements.size() == 1
            && (mode == Mode.CREATIVE || content.customInstallation(action.identity, mode))
            && member.identity.equals(action.identity) && before.identity.equals(member.identity)
            && (before.tileEntity || content.internalTileEntity(member.target.interpretation))
            && content.canConfigure(before, mode);
    }
}
