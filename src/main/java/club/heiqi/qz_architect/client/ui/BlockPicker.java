package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import net.minecraft.block.Block;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 背包和蓝图候选立即可选。输入搜索词后才按帧访问模组注册表，落在当前页的少量匹配项才创建控件。 */
final class BlockPicker implements AutoCloseable {
    private static final int LIMIT = 32;
    private final ScenePageContext page;
    private final PanelStyle ui;
    private final ModelSamples samples;
    private final ReadableSignal<Boolean> locked;
    private final SceneEditState text;
    private final ReadableSignal<String> query;
    private final Signal<List<Sample>> shown;
    private final Signal<Boolean> searching, more;
    private final ForgeBlockContent host = ForgeBlockContent.snapshot();
    private final Set<Sample> matching = new LinkedHashSet<>();
    private Iterator<?> blocks;
    private Iterator<ItemStack> variants;
    private String term;
    private int version;
    private int limit;
    private boolean closed;

    BlockPicker(ScenePageContext page, PanelStyle ui, ModelSamples samples, SceneNode parent,
        ReadableSignal<Boolean> locked) {
        this.page = page;
        this.ui = ui;
        this.samples = samples;
        this.locked = locked;
        text = new SceneEditState(page.domain(), "");
        query = ModelSamples.search(page, parent, locked, text, "material_find");
        shown = page.domain().signal(Collections.emptyList());
        searching = page.domain().signal(false);
        more = page.domain().signal(false);
        parent.own(this);
    }

    void rows(SceneNode list, ReadableSignal<Sample> selected, Function<Sample, String> label,
        Function<Sample, String> action, Consumer<Sample> choose) {
        list.add(PanelStyle.column().gap(4).bind(NodeBinding.repeat(shown, sample -> sample, item -> {
            Sample sample = item.get();
            SceneNode owner = PanelStyle.column();
            SceneNode row = ModelSamples.sampleRow(page, ui, sample, () -> label.apply(sample));
            ui.check(row, () -> selected.get() == sample);
            ui.entry(owner, () -> action.apply(sample), row, () -> selected.get() == sample,
                SceneCommand.of(() -> !locked.get() && !closed, () -> choose.accept(sample)))
                .size(Size.fill(1), Size.natural());
            return owner;
        })));
        ui.text(list, () -> {
            if (searching.get()) return ToolText.trackedText("material_searching");
            if (!shown.get().isEmpty()) return "";
            return ToolText.trackedText(query.get().isEmpty() ? "material_hint" : "materials_no_match");
        }, true);
        ui.button(list, () -> ToolText.trackedText("material_more"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> more.get() && !locked.get(), () -> {
                limit += LIMIT;
                refresh();
            })).bind(NodeBinding.value(more, SceneNode::visible));
    }

    void clear() {
        if (!text.text().get().isEmpty()) text.reset("");
        term = null;
    }

    void poll() {
        if (closed) return;
        String filter = query.get();
        int resources = ToolText.version();
        if (!filter.equals(term) || version != resources) {
            version = resources;
            term = filter;
            limit = LIMIT;
            matching.clear();
            for (Sample sample : samples.candidates()) {
                if (sample.matches(term)) matching.add(sample);
            }
            variants = Collections.emptyIterator();
            blocks = term.isEmpty() ? Collections.emptyIterator() : Block.blockRegistry.iterator();
            refresh();
        }
        if (!searching.get() || matching.size() > limit) return;
        long deadline = System.nanoTime() + 1800000;
        int previous = matching.size();
        while ((variants.hasNext() || blocks.hasNext()) && matching.size() <= limit) {
            try {
                if (variants.hasNext()) {
                    inspect(variants.next());
                } else {
                    expand((Block) blocks.next());
                }
            } catch (RuntimeException unavailable) {
                // 个别第三方物品的展示列表依赖专有库存，跳过该候选。
            }
            if (System.nanoTime() >= deadline) break;
        }
        if (previous != matching.size() || !variants.hasNext() && !blocks.hasNext()) refresh();
    }

    private void refresh() {
        List<Sample> results = new ArrayList<>();
        for (Sample sample : matching) {
            if (results.size() == limit) break;
            results.add(sample);
        }
        shown.set(results);
        more.set(matching.size() > limit);
        searching.set(!more.get() && (blocks.hasNext() || variants.hasNext()));
    }

    private void expand(Block block) {
        if (block == null || !block.getMaterial().isSolid()) return;
        Item item = Item.getItemFromBlock(block);
        if (!(item instanceof ItemBlock)) return;
        String id = (String) Block.blockRegistry.getNameForObject(block);
        if (id == null || host.adapter(host.semanticIdentity(id)) == null) return;
        List<ItemStack> stacks = new ArrayList<>();
        item.getSubItems(item, CreativeTabs.tabAllSearch, stacks);
        variants = stacks.iterator();
    }

    private void inspect(ItemStack stack) {
        if (stack == null || stack.hasTagCompound() || !(stack.getItem() instanceof ItemBlock)) return;
        Item item = stack.getItem();
        Block block = Block.getBlockFromItem(item);
        String id = (String) Block.blockRegistry.getNameForObject(block);
        if (id == null || !id.toLowerCase(Locale.ROOT).contains(term)
            && !stack.getDisplayName().toLowerCase(Locale.ROOT).contains(term)) return;
        int damage = stack.getItemDamage();
        Sample value = ModelSamples.inspect(host, block, item.getMetadata(damage), damage);
        if (value != null) matching.add(samples.remember(value));
    }

    @Override
    public void close() {
        closed = true;
        blocks = null;
        variants = null;
        matching.clear();
    }
}
