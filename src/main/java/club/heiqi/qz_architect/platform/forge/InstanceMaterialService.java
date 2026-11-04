package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;
import club.heiqi.qz_architect.platform.forge.instance.MergedMaterialItem;

/** 服务器宿主线程负责材料转移；玩家槽位与实例容器在同一机会更新，版本与精确键校验过期意图。 */
final class InstanceMaterialService {

    private static final String CURSOR_PREFIX = "k1:";
    private static final int ITEM_KEY_LENGTH = 64;
    private static final int MAX_CONVERSIONS = 128;
    private final InstanceMaterialData data;

    InstanceMaterialService(InstanceMaterialData data) {
        this.data = data;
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

    /** 当前模式剩余需求减精确库存；计划全部完成后统一更新容器和玩家背包。 */
    Materials.Result replenish(InstanceFacts facts, EntityPlayerMP player, long revision, boolean locked,
        MaterialDemand.Page demand) throws IOException {
        return replenish(facts, player, revision, locked, demand, null, Long.MAX_VALUE);
    }

    Materials.Result replenish(InstanceFacts facts, EntityPlayerMP player, long revision, boolean locked,
        MaterialDemand.Page demand, String selected, long maximum) throws IOException {
        return replenish(facts, player, revision, locked, demand, selected, maximum, ForgeMaterialSupplies.snapshot());
    }

    private Materials.Result replenish(InstanceFacts facts, EntityPlayerMP player, long revision, boolean locked,
        MaterialDemand.Page demand, String selected, long maximum, ForgeMaterialSupplies.Snapshot supplies) throws IOException {
        if (!supplies.current()) throw new IllegalArgumentException("材料供给能力已变化，请刷新补料");
        for (MaterialDemand.Row row : demand.rows) {
            String key = ForgeMaterialItems.key(row.identity, row.damage, row.data());
            if (selected != null && !selected.equals(key)) continue;
            if (!supplies.physicalItems(row))
                return replenishSupplies(facts, player, revision, locked, demand, selected, maximum, supplies);
            supplies.require(row);
        }
        if (maximum <= 0) throw new IllegalArgumentException("补充数量须为正整数");
        MaterialContainer container = current(facts, revision, locked);
        Map<String, Long> missing = new LinkedHashMap<>();
        long requested = 0;
        for (MaterialDemand.Row row : demand.rows) {
            String key = ForgeMaterialItems.key(row.identity, row.damage, row.data());
            if (selected != null && !selected.equals(key)) continue;
            MaterialContainer.Entry stored = container.entry(key);
            long need = Math.min(maximum, Math.max(0, row.count - (stored == null ? 0 : stored.count)));
            if (need > 0) {
                missing.put(key, need);
                requested = Math.addExact(requested, need);
            }
        }
        ItemStack[] replacement = player.inventory.mainInventory.clone();
        Map<String, MaterialContainer.Entry> additions = new LinkedHashMap<>();
        long moved = 0;
        for (int slot = 0; slot < replacement.length; slot++) {
            ItemStack stack = replacement[slot];
            MaterialContainer.Key item = ForgeStoredItems.key(stack);
            if (item == null) continue;
            long need = missing.getOrDefault(item.key, 0L);
            if (need == 0) continue;
            if (ForgeStoredItems.restore(item, 1) == null) throw new IllegalArgumentException("物品资料暂缺精确重建能力，保留背包物品");
            int amount = (int) Math.min(need, stack.stackSize);
            MaterialContainer.Entry previous = additions.get(item.key);
            additions.put(
                item.key,
                new MaterialContainer.Entry(item, Math.addExact(previous == null ? 0 : previous.count, amount)));
            missing.put(item.key, need - amount);
            moved = Math.addExact(moved, amount);
            if (amount == stack.stackSize) replacement[slot] = null;
            else {
                replacement[slot] = stack.copy();
                replacement[slot].stackSize -= amount;
            }
        }
        Math.addExact(container.revision(), additions.size());
        for (MaterialContainer.Entry entry : additions.values()) container.checkAdd(entry.item, entry.count);
        if (moved > 0) {
            for (MaterialContainer.Entry entry : additions.values()) container.add(entry.item, entry.count);
            System.arraycopy(replacement, 0, player.inventory.mainInventory, 0, replacement.length);
            changed(player);
        }
        return new Materials.Result(
            facts.id,
            moved == requested ? Materials.Code.OK : Materials.Code.PARTIAL,
            moved,
            requested,
            container.revision(),
            demand.unresolved,
            false,
            "");
    }

    private static void requireWithdrawal(MaterialContainer.Entry entry) throws IOException {
        requireWithdrawal(entry, ForgeMaterialSupplies.snapshot());
    }

    private static void requireWithdrawal(MaterialContainer.Entry entry, ForgeMaterialSupplies.Snapshot supplies) throws IOException {
        String problem = supplies.withdrawalProblem(ForgeMaterialSupplies.row(entry.item, entry.count));
        if (!problem.isEmpty()) throw new IllegalArgumentException(problem);
    }

    /** 单次报价与实际转换均在独立副本上完成；只提交已核实余物与净资源量。 */
    private Materials.Result replenishSupplies(InstanceFacts facts, EntityPlayerMP player, long revision, boolean locked,
        MaterialDemand.Page demand, String selected, long maximum, ForgeMaterialSupplies.Snapshot supplies) throws IOException {
        if (maximum <= 0) throw new IllegalArgumentException("补充数量须为正整数");
        MaterialContainer container = current(facts, revision, locked);
        ItemStack[] original = copies(player.inventory.mainInventory), replacement = copies(original);
        Map<String, MaterialContainer.Entry> additions = new LinkedHashMap<>();
        List<String> amounts = new ArrayList<>();
        long singleRequested = 0, singleMoved = 0;
        int selectedRows = 0, conversions = 0;
        boolean complete = true, unavailable = false;
        for (MaterialDemand.Row row : demand.rows) {
            MaterialContainer.Key key = supplies.key(row);
            if (selected != null && !selected.equals(key.key)) continue;
            selectedRows++;
            MaterialContainer.Entry stored = container.entry(key.key);
            long requested = Math.min(maximum, Math.max(0, row.count - (stored == null ? 0 : stored.count)));
            long remaining = requested;
            String problem = supplies.problem(row);
            if (!problem.isEmpty()) {
                unavailable = true; complete = false; amounts.add(problem); continue;
            }
            if (supplies.physicalItems(row)) {
                for (int slot = 0; slot < replacement.length && remaining > 0; slot++) {
                    ItemStack stack = replacement[slot];
                    MaterialContainer.Key item = ForgeStoredItems.key(stack);
                    if (!sameKey(key, item)) continue;
                    if (ForgeStoredItems.restore(item, 1) == null) throw new IOException("物品来源无法完整恢复");
                    int moved = (int) Math.min(remaining, stack.stackSize);
                    add(additions, key, moved);
                    if (moved == stack.stackSize) replacement[slot] = null;
                    else { replacement[slot] = stack.copy(); replacement[slot].stackSize -= moved; }
                    remaining -= moved;
                }
            } else {
                for (int slot = 0; slot < replacement.length && remaining > 0 && conversions < MAX_CONVERSIONS; slot++) {
                    while (replacement[slot] != null && remaining > 0 && conversions < MAX_CONVERSIONS) {
                        final ForgeMaterialSupplies.Quote quote;
                        try { quote = supplies.quote(row, replacement[slot], remaining); }
                        catch (IOException | RuntimeException failure) { return untouched(facts, container, demand, failure); }
                        if (quote == null) break;
                        ItemStack[] next = replacement.clone();
                        ItemStack source = next[slot];
                        if (source.stackSize == 1) next[slot] = null;
                        else { next[slot] = source.copy(); next[slot].stackSize--; }
                        if (!insertSingle(next, quote.remainder(), player.inventory.getInventoryStackLimit())) break;
                        Map<String, MaterialContainer.Entry> proposed = new LinkedHashMap<>(additions);
                        add(proposed, key, quote.quantity);
                        Math.addExact(container.revision(), proposed.size());
                        for (MaterialContainer.Entry addition : proposed.values()) container.checkAdd(addition.item, addition.count);
                        // 空间、LONG上限与余额先裁决；实际转换仍仅接独立单件副本。
                        try { supplies.consume(quote, replacement[slot]); }
                        catch (IOException | RuntimeException failure) { return untouched(facts, container, demand, failure); }
                        additions = proposed;
                        replacement = next;
                        remaining -= quote.quantity;
                        conversions++;
                    }
                }
            }
            long moved = requested - remaining;
            complete &= remaining == 0;
            singleRequested = requested; singleMoved = moved;
            amounts.add(supplies.label(row) + "：" + moved + "/" + requested + " " + supplies.unit(row));
        }
        if (!supplies.current()) throw new IllegalArgumentException("材料供给能力已变化，保留来源");
        if (!sameInventory(original, player.inventory.mainInventory)) throw new IllegalArgumentException("供给来源已变化，保留账户");
        Math.addExact(container.revision(), additions.size());
        for (MaterialContainer.Entry entry : additions.values()) container.checkAdd(entry.item, entry.count);
        if (!additions.isEmpty()) {
            // 先撤销满容器/电池，再记确认资源；未知提交异常不恢复原满来源，也不二次入账。
            try {
                System.arraycopy(replacement, 0, player.inventory.mainInventory, 0, replacement.length);
                player.inventory.markDirty();
                for (MaterialContainer.Entry entry : additions.values()) container.add(entry.item, entry.count);
                changed(player);
            } catch (RuntimeException failure) {
                data.markDirty();
                return new Materials.Result(facts.id, Materials.Code.UNKNOWN, 0, 0, container.revision(), demand.unresolved,
                    true, "供给提交异常，保留当前余物与已入账量，不自动重做：" + failure);
            }
        }
        String diagnostic = String.join("；", amounts);
        if (selectedRows != 1) diagnostic = "数量逐材料单位列示，不合计：" + diagnostic;
        if (diagnostic.length() > 4096) diagnostic = diagnostic.substring(0, 4096);
        return new Materials.Result(facts.id, complete && !unavailable ? Materials.Code.OK : Materials.Code.PARTIAL,
            selectedRows == 1 ? singleMoved : 0, selectedRows == 1 ? singleRequested : 0, container.revision(),
            demand.unresolved, unavailable, diagnostic);
    }

    private static Materials.Result untouched(InstanceFacts facts, MaterialContainer container, MaterialDemand.Page demand, Exception failure) {
        ServerRuntime.LOG.error("资源转换副本失败 instance=" + facts.id, failure);
        return new Materials.Result(facts.id, Materials.Code.INVALID, 0, 0, container.revision(), demand.unresolved, true,
            "UNTOUCHED：转换副本失败，源背包与账户尚未提交；不自动重做：" + failure);
    }

    private static boolean sameKey(MaterialContainer.Key first, MaterialContainer.Key second) {
        return first != null && second != null && first.key.equals(second.key) && first.identity.equals(second.identity)
            && first.damage == second.damage && java.util.Arrays.equals(first.tag(), second.tag());
    }

    private static void add(Map<String, MaterialContainer.Entry> additions, MaterialContainer.Key key, long count) {
        if (count <= 0) return;
        MaterialContainer.Entry previous = additions.get(key.key);
        if (previous != null && (!previous.item.identity.equals(key.identity) || previous.item.damage != key.damage
            || !java.util.Arrays.equals(previous.item.tag(), key.tag()))) throw new IllegalArgumentException("供给精确键冲突");
        additions.put(key.key, new MaterialContainer.Entry(key, Math.addExact(previous == null ? 0 : previous.count, count)));
    }

    private static ItemStack[] copies(ItemStack[] source) {
        ItemStack[] result = source.clone();
        for (int slot = 0; slot < result.length; slot++) if (result[slot] != null) result[slot] = result[slot].copy();
        return result;
    }

    private static boolean sameInventory(ItemStack[] before, ItemStack[] current) throws IOException {
        if (before.length != current.length) return false;
        for (int slot = 0; slot < before.length; slot++) {
            if (before[slot] == null || current[slot] == null) { if (before[slot] != current[slot]) return false; continue; }
            MaterialContainer.Key a = ForgeStoredItems.key(before[slot]), b = ForgeStoredItems.key(current[slot]);
            if (before[slot].stackSize != current[slot].stackSize || !sameKey(a, b)) return false;
        }
        return true;
    }

    /** 单件余物必须能装回背包；不向世界丢弃，也不把余物额外生成进资源账户。 */
    private static boolean insertSingle(ItemStack[] inventory, ItemStack item, int inventoryLimit) throws IOException {
        if (item == null) return true;
        MaterialContainer.Key key = ForgeStoredItems.key(item);
        if (key == null || item.stackSize != 1 || ForgeStoredItems.restore(key, 1) == null) throw new IOException("供给余物无法精确恢复");
        for (int slot = 0; slot < inventory.length; slot++) {
            ItemStack present = inventory[slot];
            if (present == null || !present.isStackable()) continue;
            MaterialContainer.Key existing = ForgeStoredItems.key(present);
            if (!sameKey(key, existing)) continue;
            int limit = Math.min(present.getMaxStackSize(), inventoryLimit);
            if (present.stackSize >= limit) continue;
            ItemStack next = present.copy(); next.stackSize++;
            if (!sameKey(key, ForgeStoredItems.key(next))) throw new IOException("供给余物合并无法精确恢复");
            inventory[slot] = next; return true;
        }
        if (inventoryLimit <= 0 || item.getMaxStackSize() <= 0) return false;
        for (int slot = 0; slot < inventory.length; slot++) if (inventory[slot] == null) { inventory[slot] = item.copy(); return true; }
        return false;
    }

    /** 生存补料按真实需求逐页报价；每页确认后提交，取消或读取失败保留已交付事实。 */
    void replenish(MaterialDemandService demands, JobScheduler scheduler, Supplier<InstanceFacts> current,
        Supplier<EntityPlayerMP> player, Path card, InstanceDemandSelection selection, String selected, long maximum,
        long revision, Consumer<Outcome<Materials.Result>> reply) {
        try { scheduler.add(new Replenishment(demands, scheduler, current, player, card, selection, selected, maximum, revision, reply)); }
        catch (RuntimeException | Error failure) { selection.invalidateHost(); throw failure; }
    }

    private final class Replenishment implements JobScheduler.Job {
        private final MaterialDemandService demands;
        private final JobScheduler scheduler;
        private final Supplier<InstanceFacts> current;
        private final Supplier<EntityPlayerMP> player;
        private final Path card;
        private final InstanceDemandSelection selection;
        private final ForgeMaterialSupplies.Snapshot supplies;
        private final InstanceFacts fixed;
        private final String selected;
        private final long maximum;
        private final Consumer<Outcome<Materials.Result>> reply;
        private MaterialDemandService.PreparedPage page;
        private MaterialDemandService.Subscription reading;
        private long revision, moved, requested, unresolved;
        private String cursor, problem = "", diagnostic = "";
        private boolean waiting, finished, found, quantitative, partial, unavailable;

        Replenishment(MaterialDemandService demands, JobScheduler scheduler, Supplier<InstanceFacts> current,
            Supplier<EntityPlayerMP> player, Path card, InstanceDemandSelection selection, String selected, long maximum,
            long revision, Consumer<Outcome<Materials.Result>> reply) {
            if (maximum <= 0) throw new IllegalArgumentException("补充数量须为正整数");
            this.demands = demands; this.scheduler = scheduler; this.current = current; this.player = player;
            this.card = card; this.selection = selection; this.supplies = selection.supplies;
            this.selected = selected; this.maximum = maximum; this.revision = revision; this.reply = reply;
            fixed = current.get();
        }

        @Override public JobStep advance(long deadline) {
            if (finished) return JobStep.DONE;
            try {
                InstanceFacts facts = current.get();
                if (facts.revision != fixed.revision || !facts.content.equals(fixed.content) || !facts.contentAvailable()
                    || !supplies.current() || selection.invalid()) throw new IllegalArgumentException("实例、需求或供给能力已变化，保留已提交量");
                if (data.container(fixed.id).revision() != revision) throw new IllegalArgumentException("实例库存已变化，保留已提交量");
                if (!problem.isEmpty()) return finish(Materials.Code.PARTIAL, problem);
                if (page == null) { if (!waiting) read(); return JobStep.WAIT; }
                if (!page.current() || !page.demand.complete || page.demand.unverified != 0 || page.demand.unloaded != 0)
                    throw new IllegalArgumentException("需求尚未完整校验，保留已提交量");
                unresolved = page.demand.unresolved;
                boolean hasRow = false;
                for (int index = 0; index < page.demand.rows.size(); index++) {
                    if (selected != null && !selected.equals(page.keys.get(index))) continue;
                    hasRow = found = true;
                    quantitative |= !supplies.physicalItems(page.demand.rows.get(index));
                }
                if (hasRow) {
                    Materials.Result result = InstanceMaterialService.this.replenish(facts, player.get(), revision, false,
                        page.demand, selected, maximum, supplies);
                    revision = result.containerRevision;
                    // 单行保留该材料单位；批量一旦涉及量化材料，清除此前件数且不再跨单位求和。
                    if (selected != null) { moved = result.actualMoved; requested = result.requested; }
                    else if (quantitative) { moved = requested = 0; }
                    else { moved = Math.addExact(moved, result.actualMoved); requested = Math.addExact(requested, result.requested); }
                    partial |= result.code != Materials.Code.OK; unavailable |= result.reconstructionUnavailable;
                    if (!result.diagnostic.isEmpty()) diagnostic = result.diagnostic.length() <= 4096
                        ? result.diagnostic : result.diagnostic.substring(0, 4096);
                    if (result.code == Materials.Code.UNKNOWN || result.code == Materials.Code.INVALID)
                        return finish(result.code, diagnostic);
                    if (selected != null) return finish(partial ? Materials.Code.PARTIAL : Materials.Code.OK, diagnostic);
                }
                cursor = page.demand.nextCursor;
                page = null;
                return cursor == null ? finish(partial || unresolved != 0 ? Materials.Code.PARTIAL : Materials.Code.OK,
                    selected != null && !found ? "该材料已不在蓝图需求中，请刷新" : diagnostic) : JobStep.CONTINUE;
            } catch (IOException | RuntimeException failure) {
                ServerRuntime.LOG.error("生存补料终止 instance=" + fixed.id, failure);
                return finish(Materials.Code.PARTIAL, failure.toString());
            }
        }

        private void read() {
            waiting = true;
            MaterialDemandService.Subscription subscription = demands.remaining(card, fixed.content, selection, "", cursor, true, outcome -> {
                if (finished) return;
                waiting = false; reading = null;
                if (outcome.success()) page = outcome.value;
                else problem = outcome.error;
                scheduler.wake(this);
            });
            if (finished || !waiting) subscription.close(); else reading = subscription;
        }

        private JobStep finish(Materials.Code code, String message) {
            finished = true;
            page = null;
            if (reading != null) { reading.close(); reading = null; }
            selection.invalidateHost();
            if (selected != null && !found && code == Materials.Code.OK) code = Materials.Code.INVALID;
            String note = quantitative && selected == null ? "数量按材料单位入账，不合计；" : "";
            reply.accept(Outcome.ok(new Materials.Result(fixed.id, code, quantitative && selected == null ? 0 : moved,
                quantitative && selected == null ? 0 : requested, data.container(fixed.id).revision(), unresolved, unavailable, note + message)));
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
            if (!active.getAsBoolean()) return finish("单人会话已关闭，余料沿世界保存");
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
                    Entity dropped;
                    if (merged) dropped = new MergedMaterialItem(player.worldObj, player.posX, player.posY,
                        player.posZ, entry.item, prototype, amount);
                    else {
                        EntityItem ordinary = new EntityItem(player.worldObj, player.posX, player.posY,
                            player.posZ, prototype);
                        dropped = ordinary;
                        // Forge 的默认替换会先成功生成自定义实体再返回 false；在本边界直接取得实际生成对象。
                        if (prototype.getItem().hasCustomEntity(prototype)) {
                            Entity custom = prototype.getItem().createEntity(player.worldObj, ordinary, prototype);
                            if (custom != null) dropped = custom;
                        }
                    }
                    if (dropped instanceof EntityItem) ((EntityItem) dropped).delayBeforeCanPickup = 10;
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
            moved,
            requested,
            container.revision(),
            0,
            false,
            "");
    }
}
