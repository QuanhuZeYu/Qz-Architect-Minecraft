package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 一页生存补料的独立副本；逐行、逐槽、逐次报价续行，全部确认后才转移真实来源。 */
final class SurvivalSupplyPlan {

    private static final int MAX_CONVERSIONS = 128;

    private enum Phase {
        CLASSIFY,
        COPY,
        ROW,
        SOURCE,
        CONVERSION,
        CONSUME,
        CHECK,
        READY
    }

    private final MaterialDemand.Page demand;
    private final List<String> keys;
    private final ForgeMaterialSupplies.Snapshot supplies;
    private final MaterialContainer container;
    private final EntityPlayerMP player;
    private final String selected;
    private final long maximum;
    private final long revision;
    private final ItemStack[] original;
    private final ItemStack[] replacement;
    private final Map<String, MaterialContainer.Entry> additions = new LinkedHashMap<>();
    private final List<String> amounts = new ArrayList<>();
    private Phase phase = Phase.CLASSIFY;
    private Iterator<MaterialContainer.Entry> checks;
    private MaterialDemand.Row row;
    private MaterialContainer.Key key;
    private ForgeMaterialSupplies.Quote quote;
    private ItemStack[] converted;
    private MaterialContainer.Entry convertedAddition;
    private int index, slot, selectedRows, conversions;
    private long rowRequested, remaining, requested, moved;
    private boolean quantitative, complete = true, unavailable;
    private Exception conversionFailure;
    private int diagnosticLength;

    SurvivalSupplyPlan(MaterialDemandService.PreparedPage prepared, ForgeMaterialSupplies.Snapshot supplies,
        MaterialContainer container, EntityPlayerMP player, String selected, long maximum) {
        if (maximum <= 0) throw new IllegalArgumentException("补充数量须为正整数");
        demand = prepared.demand;
        keys = prepared.keys;
        this.supplies = supplies;
        this.container = container;
        this.player = player;
        this.selected = selected;
        this.maximum = maximum;
        revision = container.revision();
        original = new ItemStack[player.inventory.mainInventory.length];
        replacement = new ItemStack[original.length];
    }

    boolean found() {
        return selectedRows != 0;
    }

    boolean quantitative() {
        return quantitative;
    }

    boolean advance(long deadline) throws IOException {
        while (System.nanoTime() < deadline && phase != Phase.READY) {
            switch (phase) {
                case CLASSIFY:
                    classify();
                    break;
                case COPY:
                    copySlot();
                    break;
                case ROW:
                    beginRow();
                    break;
                case SOURCE:
                    source();
                    break;
                case CONVERSION:
                    prepareConversion();
                    break;
                case CONSUME:
                    consume();
                    break;
                case CHECK:
                    if (checks.hasNext()) {
                        MaterialContainer.Entry entry = checks.next();
                        container.checkAdd(entry.item, entry.count);
                    } else {
                        phase = Phase.READY;
                    }
                    break;
                default:
                    throw new IllegalStateException("补料计划阶段无效");
            }
        }
        return phase == Phase.READY;
    }

    private void classify() {
        if (index == demand.rows.size()) {
            index = 0;
            phase = selectedRows == 0 ? Phase.READY : Phase.COPY;
            return;
        }
        int position = index++;
        if (!accepts(position)) return;
        MaterialDemand.Row candidate = demand.rows.get(position);
        selectedRows++;
        quantitative |= !supplies.physicalItems(candidate);
    }

    private boolean accepts(int position) {
        return selected == null || selected.equals(keys.get(position));
    }

    private void copySlot() {
        if (slot == original.length) {
            slot = 0;
            phase = Phase.ROW;
            return;
        }
        ItemStack stack = player.inventory.mainInventory[slot];
        original[slot] = stack == null ? null : stack.copy();
        replacement[slot] = stack == null ? null : stack.copy();
        slot++;
    }

    private void beginRow() throws IOException {
        if (index == demand.rows.size()) {
            Math.addExact(revision, additions.size());
            checks = additions.values().iterator();
            phase = Phase.CHECK;
            return;
        }
        int position = index++;
        if (!accepts(position)) return;
        row = demand.rows.get(position);
        key = new MaterialContainer.Key(keys.get(position), row.identity, row.damage, row.data());
        MaterialContainer.Entry stored = container.entry(key.key);
        rowRequested = Math.min(maximum, Math.max(0, row.count - (stored == null ? 0 : stored.count)));
        remaining = rowRequested;
        String problem = supplies.problem(row);
        if (!problem.isEmpty()) {
            if (!quantitative) throw new IOException(problem);
            unavailable = true;
            complete = false;
            note(problem);
            return;
        }
        slot = 0;
        phase = Phase.SOURCE;
    }

    private void source() throws IOException {
        if (remaining == 0 || slot == replacement.length
            || !supplies.physicalItems(row) && conversions == MAX_CONVERSIONS) {
            finishRow();
            return;
        }
        ItemStack stack = replacement[slot];
        if (stack == null) {
            slot++;
            return;
        }
        if (supplies.physicalItems(row)) {
            MaterialContainer.Key item = ForgeStoredItems.key(stack);
            if (sameKey(key, item)) {
                if (ForgeStoredItems.restore(item, 1) == null) throw new IOException("物品来源无法完整恢复");
                int count = (int) Math.min(remaining, stack.stackSize);
                add(key, count);
                replacement[slot] = subtract(stack, count);
                remaining -= count;
            }
            slot++;
            return;
        }
        convert(stack);
    }

    private void convert(ItemStack stack) throws IOException {
        try {
            quote = supplies.quote(row, stack, remaining);
        } catch (IOException | RuntimeException failure) {
            failedConversion(failure);
            return;
        }
        if (quote == null) {
            slot++;
            return;
        }
        phase = Phase.CONVERSION;
    }

    private void prepareConversion() throws IOException {
        ItemStack[] next = replacement.clone();
        next[slot] = subtract(replacement[slot], 1);
        if (!insertSingle(next, quote.remainder(), player.inventory.getInventoryStackLimit())) {
            quote = null;
            slot++;
            phase = Phase.SOURCE;
            return;
        }
        // 每次只校验变化的账户项，避免每份报价复制并重扫整页累计项。
        MaterialContainer.Entry addition = addition(key, quote.quantity);
        Math.addExact(revision, additions.size() + (additions.containsKey(key.key) ? 0L : 1L));
        container.checkAdd(addition.item, addition.count);
        converted = next;
        convertedAddition = addition;
        phase = Phase.CONSUME;
    }

    private void consume() {
        try {
            supplies.consume(quote, replacement[slot]);
        } catch (IOException | RuntimeException failure) {
            failedConversion(failure);
            return;
        }
        additions.put(key.key, convertedAddition);
        System.arraycopy(converted, 0, replacement, 0, converted.length);
        remaining -= quote.quantity;
        conversions++;
        quote = null;
        converted = null;
        convertedAddition = null;
        phase = Phase.SOURCE;
    }

    private void failedConversion(Exception failure) {
        conversionFailure = failure;
        phase = Phase.READY;
    }

    private void finishRow() {
        long delivered = rowRequested - remaining;
        complete &= remaining == 0;
        if (!quantitative) {
            requested = Math.addExact(requested, rowRequested);
            moved = Math.addExact(moved, delivered);
        } else {
            requested = rowRequested;
            moved = delivered;
            note(supplies.label(row) + "：" + delivered + "/" + rowRequested + " " + supplies.unit(row));
        }
        phase = Phase.ROW;
    }

    private void note(String text) {
        if (diagnosticLength >= 4096) return;
        String bounded = text.substring(0, Math.min(text.length(), 4096 - diagnosticLength));
        amounts.add(bounded);
        diagnosticLength += bounded.length() + 1;
    }

    private MaterialContainer.Entry addition(MaterialContainer.Key item, long count) {
        MaterialContainer.Entry previous = additions.get(item.key);
        if (previous != null && !sameKey(previous.item, item)) throw new IllegalArgumentException("供给精确键冲突");
        return new MaterialContainer.Entry(item, Math.addExact(previous == null ? 0 : previous.count, count));
    }

    private void add(MaterialContainer.Key item, long count) {
        additions.put(item.key, addition(item, count));
    }

    /** 最后的精确背包核验与提交不可让出；账户版本保护此前逐项校验，所有来源先撤销再入账。 */
    Materials.Result commit(InstanceFacts facts, EntityPlayerMP currentPlayer, Runnable changed, Runnable dirty)
        throws IOException {
        if (phase != Phase.READY) throw new IllegalStateException("补料计划尚未完成");
        if (conversionFailure != null) {
            ServerRuntime.LOG.error("资源转换副本失败 instance=" + facts.id, conversionFailure);
            return result(facts, Materials.Code.INVALID, 0, 0, true,
                "UNTOUCHED：转换副本失败，源背包与账户尚未提交；不自动重做：" + conversionFailure);
        }
        if (!supplies.current()) throw new IllegalArgumentException("材料供给能力已变化，保留来源");
        if (container.revision() != revision) throw new IllegalArgumentException("实例库存已变化，保留已提交量");
        if (currentPlayer != player) throw new IllegalArgumentException("供给玩家已变化，保留来源");
        if (found() && !sameInventory(original, player.inventory.mainInventory))
            throw new IllegalArgumentException("供给来源已变化，保留账户");
        if (!additions.isEmpty()) {
            try {
                System.arraycopy(replacement, 0, player.inventory.mainInventory, 0, replacement.length);
                player.inventory.markDirty();
                for (MaterialContainer.Entry entry : additions.values()) container.add(entry.item, entry.count);
                changed.run();
            } catch (RuntimeException failure) {
                dirty.run();
                return result(facts, Materials.Code.UNKNOWN, 0, 0, true,
                    "供给提交异常，保留当前余物与已入账量，不自动重做：" + failure);
            }
        }
        String diagnostic = quantitative ? String.join("；", amounts) : "";
        if (quantitative && selectedRows != 1) diagnostic = "数量逐材料单位列示，不合计：" + diagnostic;
        if (diagnostic.length() > 4096) diagnostic = diagnostic.substring(0, 4096);
        boolean countable = !quantitative || selectedRows == 1;
        return result(facts, complete && !unavailable ? Materials.Code.OK : Materials.Code.PARTIAL,
            countable ? moved : 0, countable ? requested : 0, unavailable, diagnostic);
    }

    private Materials.Result result(InstanceFacts facts, Materials.Code code, long actual, long wanted,
        boolean reconstructionUnavailable, String diagnostic) {
        return new Materials.Result(facts.id, code, actual, wanted, container.revision(), demand.unresolved,
            reconstructionUnavailable, diagnostic);
    }

    private static ItemStack subtract(ItemStack stack, int count) {
        if (stack.stackSize == count) return null;
        ItemStack remaining = stack.copy();
        remaining.stackSize -= count;
        return remaining;
    }

    private static boolean sameKey(MaterialContainer.Key first, MaterialContainer.Key second) {
        return first != null && second != null && first.key.equals(second.key) && first.sameIdentity(second);
    }

    private static boolean sameInventory(ItemStack[] before, ItemStack[] current) throws IOException {
        if (before.length != current.length) return false;
        for (int slot = 0; slot < before.length; slot++) {
            if (before[slot] == null || current[slot] == null) {
                if (before[slot] != current[slot]) return false;
                continue;
            }
            if (before[slot].stackSize != current[slot].stackSize
                || !sameKey(ForgeStoredItems.key(before[slot]), ForgeStoredItems.key(current[slot]))) return false;
        }
        return true;
    }

    /** 单件余物只在有界背包中合并或占空位，不丢弃，也不额外生成账户资源。 */
    private static boolean insertSingle(ItemStack[] inventory, ItemStack item, int inventoryLimit) throws IOException {
        if (item == null) return true;
        MaterialContainer.Key itemKey = ForgeStoredItems.key(item);
        if (itemKey == null || item.stackSize != 1 || ForgeStoredItems.restore(itemKey, 1) == null)
            throw new IOException("供给余物无法精确恢复");
        for (int slot = 0; slot < inventory.length; slot++) {
            ItemStack present = inventory[slot];
            if (present == null || !present.isStackable()) continue;
            if (!sameKey(itemKey, ForgeStoredItems.key(present))) continue;
            int limit = Math.min(present.getMaxStackSize(), inventoryLimit);
            if (present.stackSize >= limit) continue;
            ItemStack next = present.copy();
            next.stackSize++;
            if (!sameKey(itemKey, ForgeStoredItems.key(next))) throw new IOException("供给余物合并无法精确恢复");
            inventory[slot] = next;
            return true;
        }
        if (inventoryLimit <= 0 || item.getMaxStackSize() <= 0) return false;
        for (int slot = 0; slot < inventory.length; slot++) {
            if (inventory[slot] != null) continue;
            inventory[slot] = item.copy();
            return true;
        }
        return false;
    }
}
