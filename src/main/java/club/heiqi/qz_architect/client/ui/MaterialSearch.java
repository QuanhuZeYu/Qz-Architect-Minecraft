package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.material.MaterialPreparation.Item;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation.Descriptor;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation.Page;

/** 名称由客户端当前语言解释，数量来自宿主。跨页只保留排在游标之后的最前一个窗口。 */
final class MaterialSearch extends MaterialWalk {

    private static final class Candidate {

        final Item item;
        final Descriptor descriptor;
        final long bytes;

        Candidate(Item item, Descriptor descriptor) {
            this.item = item;
            this.descriptor = descriptor;
            long icon = descriptor == null || descriptor.displayItem == null ? 0 : descriptor.displayItem.memoryBytes();
            long text = descriptor == null ? 0 : 2L * (descriptor.unit.length() + descriptor.label.length());
            bytes = item.material.memoryBytes() + 96L + icon + text;
        }
    }

    static final class Boundary {

        final Scope scope;
        final Item last;

        Boundary(Page source, Item last) {
            scope = new Scope(source);
            this.last = last;
        }
    }

    private final String[] terms;
    private final MaterialPreparation.Filter filter;
    private final MaterialDemand.Row held;
    private final boolean shortages;
    private final InstancePort names;
    private final Boundary after;
    private final Comparator<Item> order;
    private final PriorityQueue<Candidate> candidates;
    private final Consumer<Outcome<Page>> reply;
    private final Runnable restart;
    private long bytes;
    private Item excluded;
    private Page reading, delivered;
    private int offset;

    MaterialSearch(InstancePort port, UUID instance, MaterialPreparation.Filter filter, Tracking reference,
        String search, MaterialDemand.Row held, boolean shortages, Boundary after, Consumer<Outcome<Page>> reply,
        Runnable restart) {
        super(port, instance, reference);
        this.filter = filter;
        this.held = held;
        this.shortages = shortages;
        this.after = after;
        this.reply = reply;
        this.restart = restart;
        String clean = search.trim().toLowerCase(Locale.ROOT);
        terms = clean.isEmpty() ? new String[0] : clean.split("\\s+");
        names = port.materialScope(null);
        order = (left, right) -> {
            int count = shortages ? Long.compare(right.missing, left.missing) : 0;
            return count != 0 ? count : left.material.compareItem(right.material);
        };
        candidates = new PriorityQueue<>((left, right) -> order.compare(right.item, left.item));
    }

    private boolean matches(Item item) {
        if (!filter.accepts(item)) return false;
        MaterialDemand.Row material = item.material;
        if (held != null && held.compareItem(material) != 0) return false;
        if (terms.length == 0) return true;
        String identity = material.identity.toLowerCase(Locale.ROOT);
        String registry = identity + ":" + material.damage;
        String name = null;
        for (String term : terms) {
            if (term.startsWith("@")) {
                if (!identity.substring(0, identity.indexOf(':')).equals(term.substring(1))) return false;
            } else if (!registry.contains(term)) {
                if (name == null) name = names.materialName(material).toLowerCase(Locale.ROOT);
                if (!name.contains(term)) return false;
            }
        }
        return true;
    }

    private void consider(Item item, Descriptor descriptor) {
        if (after != null && order.compare(item, after.last) <= 0) return;
        if (excluded != null && order.compare(item, excluded) >= 0 || !matches(item)) return;
        Candidate candidate = new Candidate(item, descriptor);
        candidates.add(candidate);
        bytes += candidate.bytes;
        // 大资料挤出页尾后，不能用更靠后的轻量行补洞，否则下一页会跳过被挤掉的材料。
        while (candidates.size() > MaterialDemand.MAX_ROWS || bytes > MaterialDemand.MAX_PAGE_BYTES) {
            Candidate tail = candidates.remove();
            bytes -= tail.bytes;
            excluded = tail.item;
        }
    }

    @Override
    void accept(Page source, boolean continuation) {
        if (!source.page.complete || source.page.refreshing) {
            if (after != null || continuation) return;
            reply.accept(Outcome.ok(source.window(Collections.emptyList(), Collections.emptyList(), null)));
            return;
        }
        if (after != null && !after.scope.matches(source)) {
            invalidated();
            return;
        }
        if (reading != null || delivered != null) {
            // 订阅定期回送库存。完全相同的覆盖不反复重算名称或全表排序。
            Page previous = reading == null ? delivered : reading;
            if (sameOverlay(previous, source)) return;
            invalidated();
            return;
        }
        reading = source;
        names.presentMaterials(source);
        offset = 0;
        advance();
    }

    private static boolean sameOverlay(Page previous, Page next) {
        MaterialPreparation.Page a = previous.page, b = next.page;
        if (a.locked != b.locked || a.unverified != b.unverified || a.unloaded != b.unloaded
            || a.rows.size() != b.rows.size()) return false;
        for (int i = 0; i < a.rows.size(); i++) {
            Item left = a.rows.get(i), right = b.rows.get(i);
            if (!left.key.equals(right.key) || left.available != right.available || left.stored != right.stored
                || left.material.count != right.material.count || left.complete != right.complete) return false;
        }
        return true;
    }

    private void advance() {
        if (!active()) return;
        Page source = reading;
        long deadline = System.nanoTime() + 750_000L;
        while (offset < source.page.rows.size()) {
            Item item = source.page.rows.get(offset++);
            consider(item, source.find(item.material));
            if (System.nanoTime() >= deadline) {
                port.post(this::advance);
                return;
            }
        }
        reading = null;
        names.presentMaterials(null);
        // 原始流按完整身份归并。已命中唯一手持项或自然序已有下一窗口时，无须读取后缀。
        boolean more = held == null ? shortages || excluded == null : candidates.isEmpty();
        if (more && source.page.nextCursor != null) {
            read(source.page.nextCursor);
            return;
        }
        delivered = source;
        List<Item> items = new ArrayList<>();
        List<Descriptor> descriptions = new ArrayList<>();
        while (!candidates.isEmpty()) {
            Candidate row = candidates.remove();
            items.add(row.item);
            if (row.descriptor != null) descriptions.add(row.descriptor);
        }
        Collections.reverse(items);
        Collections.reverse(descriptions);
        if (excluded != null && items.isEmpty()) {
            failed("单项材料超出显示页工作集");
            return;
        }
        String next = excluded == null ? null : items.get(items.size() - 1).key;
        reply.accept(Outcome.ok(source.window(items, descriptions, next)));
    }

    @Override
    void invalidated() {
        close();
        restart.run();
    }

    @Override
    void failed(String message) {
        close();
        reply.accept(Outcome.failed(message));
    }
}
