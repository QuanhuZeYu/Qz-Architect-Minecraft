package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;
import club.heiqi.qz_architect.platform.forge.instance.MergedMaterialItem;

/** 服务器宿主线程负责材料转移；玩家槽位与实例容器在同一机会更新，版本与精确键校验过期意图。 */
final class InstanceMaterialService {

    private static final String CURSOR_PREFIX = "k1:";
    private static final int ITEM_KEY_LENGTH = 64;
    private static final int MAX_CONVERSIONS = 128;
    private final InstanceMaterialData data;
    private final Set<SupplyJob> pending = new HashSet<>();

    InstanceMaterialService(InstanceMaterialData data) {
        this.data = data;
    }

    // 需求服务关闭时会取消查询，不再回调。先结束本会话的补料，避免共享调度器一直保留 WAIT 作业。
    void closeSupplies() {
        for (SupplyJob job : new ArrayList<>(pending)) {
            try {
                job.cancel();
            } catch (RuntimeException failure) {
                ServerRuntime.LOG.error("关闭补料作业失败", failure);
            }
        }
    }

    abstract static class SupplyJob implements JobScheduler.Job {
        private final InstanceMaterialService owner;
        final InstanceMaterialData data;
        final JobScheduler scheduler;
        final InstanceDemandSelection selection;
        MaterialDemandService.PreparedPage page;
        MaterialDemandService.Subscription reading;
        boolean finished;

        SupplyJob(InstanceMaterialService owner, JobScheduler scheduler, InstanceDemandSelection selection) {
            this.owner = owner;
            this.data = owner.data;
            this.scheduler = scheduler;
            this.selection = selection;
        }

        final void start() {
            scheduler.add(this);
            owner.pending.add(this);
        }

        private void cancel() {
            try {
                end(false);
            } finally {
                scheduler.wake(this);
            }
        }

        void end(boolean retire) {
            if (finished) return;
            finished = true;
            owner.pending.remove(this);
            page = null;
            try {
                if (reading != null) reading.close();
            } finally {
                reading = null;
                if (retire) selection.retireHost();
                else selection.invalidateHost();
            }
        }
    }

    Materials.Page page(InstanceFacts facts, EntityPlayerMP player, String cursor, boolean locked) throws IOException {
        MaterialContainer container = data.container(facts.id);
        String after = null;
        if (cursor != null && !cursor.isEmpty()) {
            if (!cursor.startsWith(CURSOR_PREFIX) || cursor.length() != CURSOR_PREFIX.length() + ITEM_KEY_LENGTH)
                throw new IllegalArgumentException("实例库存游标已失效，请返回首页");
            after = cursor.substring(CURSOR_PREFIX.length());
            for (int i = 0; i < after.length(); i++) {
                char c = after.charAt(i);
                if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) throw new IllegalArgumentException("实例库存游标无效");
            }
        }
        // 背包是完整槽位快照；库存同时受行数与整页资料额度约束，避免一次回执复制无限工作集。
        long bytes = Materials
            .pageBytes(CURSOR_PREFIX + "0000000000000000000000000000000000000000000000000000000000000000");
        List<Materials.Source> sources = new ArrayList<>();
        for (int slot = 0; slot < player.inventory.mainInventory.length; slot++) {
            ItemStack stack = player.inventory.mainInventory[slot];
            MaterialContainer.Key key = ForgeStoredItems.key(stack);
            if (key == null) continue;
            Materials.Source source = new Materials.Source(
                slot,
                key.key,
                key.identity,
                key.damage,
                key.tag(),
                key.identity,
                stack.stackSize);
            bytes += source.memoryBytes();
            if (bytes > Materials.MAX_PAGE_BYTES) throw new IOException("背包完整物品资料超过材料快照工作集额度");
            sources.add(source);
        }
        List<Materials.Row> rows = new ArrayList<>();
        String last = after;
        boolean more = false;
        for (MaterialContainer.Entry entry : container.entriesAfter(after)) {
            if (rows.size() == Materials.MAX_ROWS) {
                more = true;
                break;
            }
            Materials.Row row = new Materials.Row(
                entry.item.key,
                entry.item.identity,
                entry.item.damage,
                entry.item.tag(),
                0,
                entry.count);
            if (bytes + row.memoryBytes() > Materials.MAX_PAGE_BYTES) {
                if (rows.isEmpty()) throw new IOException("背包快照与首项库存完整资料合计超过材料页工作集额度");
                more = true;
                break;
            }
            bytes += row.memoryBytes();
            rows.add(row);
            last = entry.item.key;
        }
        String next = more ? CURSOR_PREFIX + last : "";
        return new Materials.Page(
            facts.id,
            container.revision(),
            facts.revision,
            more,
            !container.empty(),
            locked,
            next,
            rows,
            sources);
    }

    long revision(InstanceFacts facts) {
        return data.container(facts.id)
            .revision();
    }

    /** 宿主一次叠合需求、实例库存和背包；按统计完整性构造材料行后再筛选。 */
    List<MaterialPreparation.Item> preparation(InstanceFacts facts, EntityPlayerMP player,
        MaterialDemandService.PreparedPage prepared, MaterialPreparation.Filter filter) throws IOException {
        MaterialContainer container = data.container(facts.id);
        boolean current = prepared.current();
        ForgeMaterialSupplies.Snapshot supplies = prepared.supplies;
        List<MaterialPreparation.Item> rows = new ArrayList<>(prepared.demand.rows.size());
        boolean complete = current && prepared.demand.complete && prepared.demand.unsupported == 0;
        for (int i = 0; i < prepared.demand.rows.size(); i++) {
            String key = prepared.keys.get(i);
            MaterialContainer.Entry entry = container.entry(key);
            MaterialDemand.Row row = prepared.demand.rows.get(i);
            boolean supported = current && supplies.problem(row).isEmpty();
            MaterialPreparation.Item item = new MaterialPreparation.Item(
                prepared.demand.rows.get(i),
                key,
                entry == null ? 0 : entry.count,
                supported ? supplies.available(row, player.inventory.mainInventory, MAX_CONVERSIONS) : 0,
                complete && supported);
            if (filter.accepts(item)) rows.add(item);
        }
        return rows;
    }

    private MaterialContainer current(InstanceFacts facts, long revision, boolean locked) {
        if (locked) throw new IllegalArgumentException("请先停止实例建造并等待收尾再存取材料");
        MaterialContainer container = data.container(facts.id);
        if (container.revision() != revision) throw new IllegalArgumentException("实例库存已变化，请刷新");
        return container;
    }

    Materials.Result fill(InstanceFacts facts, EntityPlayerMP player, int slot, String expected, long revision,
        boolean locked) throws IOException {
        MaterialContainer container = current(facts, revision, locked);
        if (slot < 0 || slot >= player.inventory.mainInventory.length) throw new IllegalArgumentException("背包槽位无效");
        ItemStack stack = player.inventory.mainInventory[slot];
        MaterialContainer.Key item = ForgeStoredItems.key(stack);
        if (item == null || !item.key.equals(expected)) throw new IllegalArgumentException("背包物品已变化，请刷新");
        if (ForgeStoredItems.restore(item, 1) == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留背包物品");
        ForgeMaterialSupplies.snapshot().require(ForgeMaterialSupplies.row(item, stack.stackSize));
        int moved = stack.stackSize;
        container.checkAdd(item, moved);
        container.add(item, moved);
        player.inventory.mainInventory[slot] = null;
        changed(player);
        return result(facts, container, moved, moved);
    }

    Materials.Result withdraw(InstanceFacts facts, EntityPlayerMP player, String key, long revision, boolean locked)
        throws IOException {
        MaterialContainer.Entry entry = data.container(facts.id)
            .entry(key);
        if (entry == null) throw new IllegalArgumentException("库存物品已变化，请刷新");
        requireWithdrawal(entry);
        ItemStack sample = ForgeStoredItems.restore(entry.item, 1);
        if (sample == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留实例库存");
        return withdraw(
            facts,
            player,
            key,
            Math.min(sample.getMaxStackSize(), player.inventory.getInventoryStackLimit()),
            revision,
            locked);
    }

    Materials.Result withdraw(InstanceFacts facts, EntityPlayerMP player, String key, long amount, long revision,
        boolean locked) throws IOException {
        if (amount <= 0) throw new IllegalArgumentException("取回数量须为正整数");
        MaterialContainer container = current(facts, revision, locked);
        MaterialContainer.Entry entry = container.entry(key);
        if (entry == null) throw new IllegalArgumentException("库存物品已变化，请刷新");
        requireWithdrawal(entry);
        ItemStack sample = ForgeStoredItems.restore(entry.item, 1);
        if (sample == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留实例库存");
        int limit = Math.min(sample.getMaxStackSize(), player.inventory.getInventoryStackLimit());
        if (limit <= 0) throw new IllegalArgumentException("物品栈数量上限无效");
        long requested = Math.min(entry.count, amount), remaining = requested;
        ItemStack[] replacement = player.inventory.mainInventory.clone();
        // 独立计划先填同类栈、再填空位，确认后统一转移；原版便捷入口在创造模式满背包时会丢弃物品。
        for (int phase = 0; phase < 2 && remaining > 0; phase++)
            for (int slot = 0; slot < replacement.length && remaining > 0; slot++) {
                ItemStack stack = replacement[slot];
                if ((phase == 0) != (stack != null)) continue;
                if (stack != null) {
                    MaterialContainer.Key actual = ForgeStoredItems.key(stack);
                    if (actual == null || !key.equals(actual.key) || !stack.isStackable()) continue;
                }
                int capacity = stack == null ? limit
                    : Math.min(stack.getMaxStackSize(), player.inventory.getInventoryStackLimit()) - stack.stackSize;
                int moved = (int) Math.min(remaining, Math.max(0, capacity));
                if (moved == 0) continue;
                ItemStack next = ForgeStoredItems.restore(entry.item, (stack == null ? 0 : stack.stackSize) + moved);
                if (next == null) throw new IllegalArgumentException("物品资料重建失败，保留原库存");
                replacement[slot] = next;
                remaining -= moved;
            }
        long moved = requested - remaining;
        if (moved > 0) {
            container.remove(key, moved);
            System.arraycopy(replacement, 0, player.inventory.mainInventory, 0, replacement.length);
            changed(player);
        }
        return result(facts, container, moved, requested);
    }

    List<MaterialDemand.Row> candidates(EntityPlayerMP player) throws IOException {
        List<MaterialDemand.Row> rows = new ArrayList<>();
        for (ItemStack stack : player.inventory.mainInventory) {
            MaterialContainer.Key item = ForgeStoredItems.key(stack);
            if (item != null) rows.add(new MaterialDemand.Row(item.identity, item.damage, 1, item.tag()));
        }
        return rows;
    }

    private static void requireWithdrawal(MaterialContainer.Entry entry) throws IOException {
        requireWithdrawal(entry, ForgeMaterialSupplies.snapshot());
    }

    private static void requireWithdrawal(MaterialContainer.Entry entry, ForgeMaterialSupplies.Snapshot supplies) throws IOException {
        String problem = supplies.withdrawalProblem(ForgeMaterialSupplies.row(entry.item, entry.count));
        if (!problem.isEmpty()) throw new IllegalArgumentException(problem);
    }

    /** 生存补料按真实需求逐页规划；计划跨步持有副本，每页确认后提交。 */
    void replenish(MaterialDemandService demands, JobScheduler scheduler, Supplier<InstanceFacts> current,
        Supplier<EntityPlayerMP> player, Path card, InstanceDemandSelection selection, String selected, long maximum,
        long revision, Consumer<Outcome<Materials.Result>> reply) {
        try {
            new Replenishment(demands, scheduler, current, player, card, selection, selected, maximum,
                revision, reply).start();
        } catch (RuntimeException | Error failure) {
            selection.invalidateHost();
            throw failure;
        }
    }

    private final class Replenishment extends SupplyJob {
        private final MaterialDemandService demands;
        private final Supplier<InstanceFacts> current;
        private final Supplier<EntityPlayerMP> player;
        private final Path card;
        private final ForgeMaterialSupplies.Snapshot supplies;
        private final InstanceFacts fixed;
        private final String selected;
        private final long maximum;
        private final Consumer<Outcome<Materials.Result>> reply;
        private SurvivalSupplyPlan plan;
        private long revision, unresolved;
        private Materials.TransferTotal total = new Materials.TransferTotal(0, 0);
        private String cursor, problem = "", diagnostic = "";
        private boolean waiting, found, partial, unavailable;

        Replenishment(MaterialDemandService demands, JobScheduler scheduler, Supplier<InstanceFacts> current,
            Supplier<EntityPlayerMP> player, Path card, InstanceDemandSelection selection, String selected, long maximum,
            long revision, Consumer<Outcome<Materials.Result>> reply) {
            super(InstanceMaterialService.this, scheduler, selection);
            if (maximum <= 0) throw new IllegalArgumentException("补充数量须为正整数");
            this.demands = demands;
            this.current = current;
            this.player = player;
            this.card = card;
            supplies = selection.supplies;
            this.selected = selected;
            this.maximum = maximum;
            this.revision = revision;
            this.reply = reply;
            fixed = current.get();
        }

        @Override
        public JobStep advance(long deadline) {
            if (finished) return JobStep.DONE;
            if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
            try {
                validate();
                if (!problem.isEmpty()) return finish(Materials.Code.PARTIAL, problem);
                if (page == null) {
                    if (!waiting) read();
                    return JobStep.WAIT;
                }
                validatePage();
                unresolved = page.demand.unresolved;
                if (plan == null) {
                    plan = new SurvivalSupplyPlan(page, supplies, data.container(fixed.id), player.get(),
                        selected, maximum);
                }
                boolean ready = plan.advance(deadline);
                found |= plan.found();
                if (!ready) return JobStep.CONTINUE;
                if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
                // 续行期间实例、权限、现场需求和来源都可能变化；写前重新取得所属边界事实。
                InstanceFacts facts = validate();
                validatePage();
                EntityPlayerMP owner = player.get();
                Materials.Result result = plan.commit(facts, owner, () -> changed(owner), data::markDirty);
                revision = result.containerRevision;
                aggregate(result);
                if (result.code == Materials.Code.UNKNOWN || result.code == Materials.Code.INVALID)
                    return finish(result.code, diagnostic);
                if (selected != null && plan.found())
                    return finish(partial ? Materials.Code.PARTIAL : Materials.Code.OK, diagnostic);
                cursor = page.demand.nextCursor;
                page = null;
                plan = null;
                return cursor == null ? finish(partial || unresolved != 0 ? Materials.Code.PARTIAL : Materials.Code.OK,
                    selected != null && !found ? "该材料已不在蓝图需求中，请刷新" : diagnostic) : JobStep.CONTINUE;
            } catch (IOException | RuntimeException failure) {
                if (plan != null) found |= plan.found();
                ServerRuntime.LOG.error("生存补料终止 instance=" + fixed.id, failure);
                return finish(Materials.Code.PARTIAL, failure.toString());
            }
        }

        private InstanceFacts validate() {
            InstanceFacts facts = current.get();
            if (facts.revision != fixed.revision || !facts.content.equals(fixed.content) || !facts.contentAvailable()
                || !supplies.current() || selection.invalid())
                throw new IllegalArgumentException("实例、需求或供给能力已变化，保留已提交量");
            if (data.container(fixed.id).revision() != revision)
                throw new IllegalArgumentException("实例库存已变化，保留已提交量");
            return facts;
        }

        private void validatePage() {
            if (!page.current() || !page.demand.complete || page.demand.unverified != 0 || page.demand.unloaded != 0)
                throw new IllegalArgumentException("需求尚未完整校验，保留已提交量");
        }

        private void aggregate(Materials.Result result) {
            // 任一页没有同单位合计，后续的纯物品页也不能重新建立整轮总量。
            if (result.total == null) total = null;
            else if (total != null) total = total.plus(result.total);
            partial |= result.code != Materials.Code.OK;
            unavailable |= result.reconstructionUnavailable;
            if (!result.diagnostic.isEmpty()) diagnostic = result.diagnostic;
        }

        private void read() {
            waiting = true;
            MaterialDemandService.Subscription subscription = demands.remaining(card, fixed.content, selection, "",
                cursor, true, outcome -> {
                    if (finished) return;
                    waiting = false;
                    reading = null;
                    if (outcome.success()) page = outcome.value;
                    else problem = outcome.error;
                    scheduler.wake(this);
                });
            if (finished || !waiting) subscription.close();
            else reading = subscription;
        }

        @Override
        void end(boolean retire) {
            plan = null;
            super.end(retire);
        }

        private JobStep finish(Materials.Code code, String message) {
            end(false);
            if (selected != null && !found && code == Materials.Code.OK) code = Materials.Code.INVALID;
            reply.accept(Outcome.ok(new Materials.Result(fixed.id, code, total, data.container(fixed.id).revision(),
                unresolved, unavailable, message)));
            return JobStep.DONE;
        }
    }

    /** 调用方持续持有实例变更锁；成功生成才扣除当前项，失败保留实例与尚未转移的库存。 */
    JobScheduler.Job release(InstanceFacts facts, Supplier<EntityPlayerMP> current, BooleanSupplier active,
        Consumer<String> completed) {
        return new DropRelease(facts, current, active, completed);
    }

    private final class DropRelease implements JobScheduler.Job {

        private final InstanceFacts facts;
        private final MaterialContainer container;
        private final ForgeMaterialSupplies.Snapshot supplies = ForgeMaterialSupplies.snapshot();
        private final Supplier<EntityPlayerMP> current;
        private final BooleanSupplier active;
        private final Consumer<String> completed;
        private boolean finished;
        private String dropping = "";

        DropRelease(InstanceFacts facts, Supplier<EntityPlayerMP> current, BooleanSupplier active,
            Consumer<String> completed) {
            this.facts = facts;
            this.container = data.container(facts.id);
            this.current = current;
            this.active = active;
            this.completed = completed;
        }

        @Override
        public JobStep advance(long deadline) {
            if (finished) return JobStep.DONE;
            if (!active.getAsBoolean()) return finish("玩家会话已关闭，余料随世界保存");
            try {
                while (System.nanoTime() < deadline) {
                    EntityPlayerMP player = current.get();
                    MaterialContainer.Entry entry = container.first();
                    if (entry == null) return finish("");
                    dropping = entry.item.key;
                    requireWithdrawal(entry, supplies);
                    ItemStack prototype = ForgeStoredItems.restore(entry.item, 1);
                    if (prototype == null) return finish("物品当前无法精确重建：" + entry.item.identity);
                    boolean merged = prototype.isStackable() && !prototype.isItemDamaged();
                    long amount = merged ? entry.count : 1;
                    // 扣减版本先验证，避免实体已生成后才发现库存版本不能继续递增。
                    Math.incrementExact(container.revision());
                    // 玩家站立时脚底紧贴支撑面。物品中心若在脚底，半个碰撞箱会陷入地面并被原版横向挤出。
                    boolean dedicated = player.mcServer.isDedicatedServer();
                    double dropY = dedicated ? player.boundingBox.minY + 0.5D : player.posY;
                    Entity dropped;
                    if (merged) dropped = new MergedMaterialItem(player.worldObj, player.posX, dropY,
                        player.posZ, entry.item, prototype, amount);
                    else {
                        EntityItem ordinary = new EntityItem(player.worldObj, player.posX, dropY,
                            player.posZ, prototype);
                        dropped = ordinary;
                        // Forge 的默认替换会先成功生成自定义实体再返回 false；在本边界直接取得实际生成对象。
                        if (prototype.getItem().hasCustomEntity(prototype)) {
                            Entity custom = prototype.getItem().createEntity(player.worldObj, ordinary, prototype);
                            if (custom != null) dropped = custom;
                        }
                    }
                    if (dropped instanceof EntityItem) {
                        EntityItem item = (EntityItem) dropped;
                        item.delayBeforeCanPickup = 10;
                        if (dedicated) {
                            // 按原版所有者规则优先交还本人，避免随机横向初速把余料抛向邻近玩家或坡外。
                            item.func_145797_a(player.getCommandSenderName());
                            item.motionX = 0;
                            item.motionZ = 0;
                        }
                    }
                    final boolean spawned;
                    try {
                        spawned = player.worldObj.spawnEntityInWorld(dropped);
                    } catch (RuntimeException failure) {
                        // 世界先加入实体再通知跟踪器；后置通知失败时，已归世界的这一份仍须从库存扣除。
                        if (player.worldObj.loadedEntityList.contains(dropped)) container.remove(entry.item.key, amount);
                        throw failure;
                    }
                    if (!spawned) return finish("世界拒绝生成物品：" + entry.item.identity);
                    container.remove(entry.item.key, amount);
                }
                return JobStep.CONTINUE;
            } catch (IllegalArgumentException failure) {
                return finish(failure.toString());
            } catch (IOException | ArithmeticException failure) {
                ServerRuntime.LOG.error("取消实例余料释放失败 instance=" + facts.id + " key=" + dropping, failure);
                return finish(failure.toString());
            } catch (RuntimeException failure) {
                ServerRuntime.LOG.error("取消实例余料释放异常 instance=" + facts.id + " key=" + dropping, failure);
                return finish("物品生成异常：" + failure.getMessage());
            }
        }

        private JobStep finish(String problem) {
            if (!finished) {
                finished = true;
                completed.accept(problem);
            }
            return JobStep.DONE;
        }
    }

    private void changed(EntityPlayerMP player) {
        data.markDirty();
        player.inventory.markDirty();
        player.inventoryContainer.detectAndSendChanges();
    }

    private static Materials.Result result(InstanceFacts facts, MaterialContainer container, long moved,
        long requested) {
        return new Materials.Result(
            facts.id,
            moved == requested ? Materials.Code.OK : Materials.Code.PARTIAL,
            new Materials.TransferTotal(moved, requested),
            container.revision(),
            0,
            false,
            "");
    }
}
