package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import net.minecraft.block.Block;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 页面内共享的宿主方块目录。迭代注册表、枚举物品变体和读取本地化名均在游戏线程分批进行。 */
final class BlockCatalog {
    private static final long SLICE_NANOS = 1500000L;
    private final ModelSamples samples;
    private final List<Entry> entries = new ArrayList<>();
    private final Set<Sample> indexed = new HashSet<>();
    private final Map<String, String> mods = new HashMap<>();
    private ForgeBlockContent host;
    private Iterator<?> blocks;
    private Iterator<ItemStack> variants;
    private int resources;

    static final class Entry {
        final Sample sample;
        final String registry;
        final String mod;
        private final String keywords;
        private final String origin;
        private final String variant;

        Entry(Sample sample, String id, String mod) {
            this.sample = sample;
            this.registry = id + ":" + sample.metadata;
            this.mod = mod;
            int separator = id.indexOf(':');
            String namespace = separator < 0 ? id : id.substring(0, separator);
            this.origin = (namespace + " " + mod).toLowerCase(Locale.ROOT);
            this.variant = "#" + sample.metadata;
            keywords = (sample.keywords() + " " + registry + " " + sample.material.identity + " " + mod)
                .toLowerCase(Locale.ROOT);
        }

        boolean matches(String[] terms) {
            for (String term : terms) {
                if (term.startsWith("@")) {
                    if (!origin.contains(term.substring(1))) return false;
                } else if (term.startsWith("#")) {
                    if (!term.equals(variant)) return false;
                } else if (term.indexOf(':') != term.lastIndexOf(':')) {
                    if (!registry.equalsIgnoreCase(term)) return false;
                } else if (!keywords.contains(term)) {
                    return false;
                }
            }
            return true;
        }
    }

    BlockCatalog(ModelSamples samples) {
        this.samples = samples;
    }

    private void begin(int version) {
        resources = version;
        host = ForgeBlockContent.snapshot();
        mods.clear();
        for (ModContainer mod : Loader.instance().getModList()) {
            mods.put(mod.getModId().toLowerCase(Locale.ROOT), mod.getName());
        }
        entries.clear();
        indexed.clear();
        variants = Collections.emptyIterator();
        blocks = Block.blockRegistry.iterator();
    }

    boolean ready() {
        return blocks != null && !blocks.hasNext() && !variants.hasNext();
    }

    List<Entry> entries() {
        return entries;
    }

    void advance(int version) {
        if (blocks == null || version != resources) begin(version);
        if (ready()) return;
        long deadline = System.nanoTime() + SLICE_NANOS;
        do {
            try {
                if (variants.hasNext()) {
                    inspect(variants.next());
                } else {
                    expand((Block) blocks.next());
                }
            } catch (RuntimeException unavailable) {
                // 第三方物品可能依赖专有容器，保留其余可独立放置的变体。
            }
        } while (!ready() && System.nanoTime() < deadline);
    }

    private void expand(Block block) {
        if (block == null || !block.getMaterial().isSolid()) return;
        Item item = Item.getItemFromBlock(block);
        if (!(item instanceof ItemBlock)) return;
        String id = (String) Block.blockRegistry.getNameForObject(block);
        if (id == null || host.adapter(host.semanticIdentity(id)) == null) return;
        List<ItemStack> stacks = new ArrayList<>();
        item.getSubItems(item, CreativeTabs.tabAllSearch, stacks);
        if (stacks.isEmpty()) stacks.add(new ItemStack(item));
        variants = stacks.iterator();
    }

    private void inspect(ItemStack stack) {
        if (stack == null || stack.hasTagCompound() || !(stack.getItem() instanceof ItemBlock)) return;
        Item item = stack.getItem();
        Block block = Block.getBlockFromItem(item);
        String id = (String) Block.blockRegistry.getNameForObject(block);
        if (id == null) return;
        int damage = stack.getItemDamage();
        Sample value = ModelSamples.inspect(host, block, item.getMetadata(damage), damage);
        if (value == null) return;
        Sample sample = samples.remember(value);
        if (!indexed.add(sample)) return;
        int colon = id.indexOf(':');
        String domain = colon < 0 ? id : id.substring(0, colon);
        String mod = mods.getOrDefault(domain.toLowerCase(Locale.ROOT), domain);
        entries.add(new Entry(sample, id, mod));
    }
}
