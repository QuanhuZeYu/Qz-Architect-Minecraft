package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.block.material.MapColor;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.appearance.BlockSwatches;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 右键时在游戏线程固定样本。只重复可独立编码的普通方块，不复制库存、方块实体或物品标签。 */
final class ModelSamples {

    static final class Sample {

        final ItemStack icon;
        final Interpretation material;
        final int metadata;

        Sample(ItemStack icon, Interpretation material, int metadata) {
            this.icon = icon;
            this.material = material;
            this.metadata = metadata;
        }

        String name() {
            ToolText.track();
            try {
                return icon.getDisplayName();
            } catch (RuntimeException missing) {
                return material.identity;
            }
        }

        ModelRecipe.Material binding() {
            return new ModelRecipe.Material(material.identity, material.localState);
        }

        boolean matches(String query) {
            return query.isEmpty() || name().toLowerCase(Locale.ROOT).contains(query)
                || material.identity.toLowerCase(Locale.ROOT).contains(query);
        }
    }

    private final List<Sample> samples = new ArrayList<>();
    private final Map<String, Map<SemanticValue, Sample>> known = new HashMap<>();
    private final Signal<ModelGraph> parameters;
    private final Signal<Integer> revision;
    private int labelRevision = -1;
    private int labelResources = -1;
    private final Map<String, Integer> titles = new HashMap<>();
    private final List<Sample> numbered = new ArrayList<>();
    final Signal<Sample> main, trim;

    ModelSamples(ReactiveDomain domain, EntityPlayer player, MovingObjectPosition hit) {
        parameters = domain.signal(null);
        revision = domain.signal(0);
        ForgeBlockContent host = ForgeBlockContent.snapshot();
        // 主背包按原生槽序从快捷栏开始。用同一份快照生成候选和节点槽号，不扫描装备栏。
        for (ItemStack stack : player.inventory.mainInventory) {
            if (stack == null || stack.stackSize <= 0 || stack.hasTagCompound()
                || !(stack.getItem() instanceof ItemBlock)) continue;
            Item item = stack.getItem();
            try {
                int damage = stack.getItemDamage();
                add(host, Block.getBlockFromItem(item), item.getMetadata(damage), damage);
            } catch (RuntimeException unavailable) {
                // 第三方物品可能要求专有数据才能解析元数据，跳过该槽。
            }
        }
        if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            World world = player.worldObj;
            Block block = world.getBlock(hit.blockX, hit.blockY, hit.blockZ);
            int metadata = world.getBlockMetadata(hit.blockX, hit.blockY, hit.blockZ);
            add(host, block, metadata, block.damageDropped(metadata));
        }
        main = domain.signal(samples.isEmpty() ? null : samples.get(0));
        trim = domain.signal(samples.size() < 2 ? null : samples.get(1));
        numbered.addAll(samples);
    }

    // 先按原图语义还原槽号，再追加背包候选。整理背包不会改变已保存的编号。
    void restore(ModelRecipe recipe) {
        ForgeBlockContent host = ForgeBlockContent.snapshot();
        main.set(null);
        trim.set(null);
        numbered.clear();
        // 参数的默认方块由节点持有。求值时临时分配的高位槽不应变成下次编辑的固定样本。
        List<ModelRecipe.Material> fixed = new ArrayList<>(recipe.materials);
        for (int slot : recipe.graph.materialParameters.values()) {
            if (slot < fixed.size()) fixed.set(slot, null);
        }
        int end = fixed.size();
        while (end > 0 && fixed.get(end - 1) == null) end--;
        for (int i = 0; i < end; i++) {
            ModelRecipe.Material binding = fixed.get(i);
            Sample sample = binding == null ? null : resolve(host, binding.identity, binding.state);
            if (i == 0) main.set(sample);
            else if (i == 1) trim.set(sample);
            else numbered.add(sample);
        }
        for (Sample sample : samples) {
            if (numbered.size() < ModelRecipe.MAX_SLOTS - 2 && !numbered.contains(sample)) numbered.add(sample);
        }
    }

    List<Sample> candidates() {
        return new ArrayList<>(samples);
    }

    Sample resolve(ForgeBlockContent host, String identity, SemanticValue state) {
        if (state.type != SemanticValue.Type.PROPERTIES) return null;
        Sample existing = match(identity, state);
        if (existing != null) return existing;
        if (host.adapter(identity) == null) return null;
        int meta = host.encode(identity, state);
        if (meta < 0 || meta > 15) return null;
        String id = host.installationIdentity(identity, state);
        Block block = (Block) Block.blockRegistry.getObject(id);
        if (block == null || block == Blocks.air) return null;
        Sample sample = inspect(host, block, meta, block.damageDropped(meta));
        if (sample == null || !sample.material.identity.equals(identity)
            || !ModelSources.sameMaterialState(sample.material.localState, state)) return null;
        return remember(sample);
    }

    private Sample match(String identity, SemanticValue state) {
        Map<SemanticValue, Sample> variants = known.get(identity);
        if (variants == null) return null;
        Sample direct = variants.get(state);
        if (direct != null) return direct;
        for (Sample sample : variants.values()) {
            if (ModelSources.sameMaterialState(sample.material.localState, state)) return sample;
        }
        return null;
    }

    Sample resolve(ModelRecipe.Material binding) {
        if (binding == null) return null;
        try {
            return resolve(ForgeBlockContent.snapshot(), binding.identity, binding.state);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    String label(Sample sample) {
        int count = revision.get();
        int resources = ToolText.version();
        if (count != labelRevision || resources != labelResources) {
            titles.clear();
            for (Sample item : samples) titles.merge(item.name(), 1, Integer::sum);
            labelRevision = count;
            labelResources = resources;
        }
        String title = sample.name();
        if (titles.getOrDefault(title, 0) <= 1) return title;
        return title + " · " + sample.metadata + "  " + sample.material.identity;
    }

    Sample remember(Sample value) {
        if (value == null) return null;
        Sample knownValue = match(value.material.identity, value.material.localState);
        if (knownValue != null) return knownValue;
        samples.add(value);
        revision.set(samples.size());
        known.computeIfAbsent(value.material.identity, id -> new HashMap<>()).put(value.material.localState, value);
        return value;
    }

    private void add(ForgeBlockContent host, Block block, int metadata, int damage) {
        remember(inspect(host, block, metadata, damage));
    }

    static Sample inspect(ForgeBlockContent host, Block block, int metadata, int damage) {
        if (block == null || block == Blocks.air || metadata < 0 || metadata > 15 || block.hasTileEntity(metadata)
            || !block.getMaterial().isSolid() || Item.getItemFromBlock(block) == null) return null;
        String id = (String) Block.blockRegistry.getNameForObject(block);
        if (id == null || host.adapter(host.semanticIdentity(id)) == null) return null;
        try {
            Interpretation material = host.observeContent(id, metadata, null);
            if (!material.semanticComplete || material.tileEntity || material.dependent || material.hasCompanion
                || !material.problem.isEmpty() || !id.equals(host.installationIdentity(material))
                || host.encode(material) != metadata || host.materials(material).isEmpty()) return null;
            return new Sample(new ItemStack(block, 1, damage), material, metadata);
        } catch (IOException unavailable) {
            return null;
        }
    }

    void bind(ModelGraph graph) {
        for (ModelGraph.Node node : graph.materialParameters.keySet()) resolve(node.parameter);
        parameters.set(graph);
    }

    void picker(ScenePageContext page, PanelStyle ui, SceneNode parent, ReadableSignal<Boolean> busy,
        ReadableSignal<Boolean> two, boolean showSlots) {
        if (samples.isEmpty()) {
            ui.label(parent, "model_empty", true);
            return;
        }
        SceneNode section = PanelStyle.column();
        parent.add(section);
        Signal<Boolean> editingTrim = page.domain().signal(false);
        ReadableSignal<Boolean> secondary = () -> two.get() && editingTrim.get();
        SceneNode roles = ui.actions(section);
        roles.bind(NodeBinding.value(two, SceneNode::visible));
        ui.choice(roles, () -> (showSlots ? "0 · " : "") + ToolText.trackedText("model_main"), () -> !secondary.get(),
            SceneCommand.of(() -> !busy.get(), () -> editingTrim.set(false)));
        ui.choice(roles, () -> (showSlots ? "1 · " : "") + ToolText.trackedText("model_trim"), secondary,
            SceneCommand.of(() -> !busy.get(), () -> editingTrim.set(true)));
        ui.button(roles, () -> ToolText.trackedText("model_swap"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> !busy.get() && main.get() != null && trim.get() != null, this::swap));
        if (showSlots) {
            ui.text(section, () -> "0 · " + name(main.get()) + "    /    1 · " + name(trim.get()), true);
        } else {
            ui.text(section, () -> ToolText.trackedText(two.get() ? "model_surface" : "model_source"), true);
        }
        Map<Sample, String> slots = new HashMap<>();
        if (showSlots) {
            for (int i = 0; i < numbered.size(); i++) {
                Sample sample = numbered.get(i);
                if (sample != null) slots.merge(sample, Integer.toString(i + 2), (a, b) -> a + ", " + b);
            }
        }
        ReadableSignal<String> query = samples.size() > InventoryPlayer.getHotbarSize()
            ? search(page, section, busy) : () -> "";
        SceneNode grid = ui.grid(showSlots ? 12 : 10);
        section.add(grid);
        for (Sample sample : samples) {
            SceneNode row = sampleRow(page, ui, sample, sample::name);
            if (slots.containsKey(sample)) ui.text(row, slots.get(sample), true);
            ReadableSignal<Boolean> selected = () -> (secondary.get() ? trim : main).get() == sample;
            ui.check(row, selected);
            ui.entry(grid, sample::name, row, selected,
                SceneCommand.of(() -> !busy.get(), () -> choose(sample, secondary.get())))
                .bind(NodeBinding.value(() -> matches(sample, query.get()), SceneNode::visible));
        }
        ui.label(section, "materials_no_match", true).bind(NodeBinding.value(() -> !query.get().isEmpty()
            && samples.stream().noneMatch(sample -> matches(sample, query.get())), SceneNode::visible));
    }

    static SceneNode sampleRow(ScenePageContext page, PanelStyle ui, Sample sample, ReadableSignal<String> label) {
        SceneNode row = SceneAppearance.row(5);
        MinecraftItemSource image = new MinecraftItemSource(sample.icon);
        // 替换后的说明会触发图像选项更新，尺寸也在同一处绑定，避免列表随选材重新排布。
        row.add(SceneImage.create(page, MinecraftImageServices.shared().images(), () -> image, () -> {
            Size edge = Size.fixed(PanelStyle.em(page) * 2);
            return ImageOptions.defaults().size(edge, edge).tooltip(true).alt(label.get());
        }));
        SceneNode title = ui.ellipsis(PanelStyle.cell(row), label, false);
        SceneTooltip.attach(page, title, () -> SceneTooltip.Content.text(label.get()));
        return row;
    }

    private static String name(Sample sample) {
        return sample == null ? "—" : sample.name();
    }

    private static boolean matches(Sample sample, String query) {
        return query.isEmpty() || sample.name().toLowerCase(Locale.ROOT).contains(query);
    }

    static ReadableSignal<String> search(ScenePageContext page, SceneNode parent, ReadableSignal<Boolean> busy) {
        return search(page, parent, busy, new SceneEditState(page.domain(), ""), "model_search");
    }

    static ReadableSignal<String> search(ScenePageContext page, SceneNode parent, ReadableSignal<Boolean> busy,
        SceneEditState state, String key) {
        SceneSearchField.View field = SceneSearchField.create(page, state, page.theme(),
            submission -> state.accept(submission, submission.text), SceneTextField.SubmitPolicy.INPUT,
            () -> ToolText.trackedText(key), () -> ToolText.trackedText("search_clear"), () -> state.reset(""));
        field.editor.bind(NodeBinding.semantics(() -> SceneSemantics.builder()
            .name(ToolText.trackedText(key)).build()));
        parent.add(field.node.bind(NodeBinding.value(() -> !busy.get(), SceneNode::enabled)));
        return () -> state.text().get().trim().toLowerCase(Locale.ROOT);
    }

    Sample at(int slot) {
        if (slot == 0) return main.get();
        if (slot == 1) return trim.get();
        return slot >= 2 && slot - 2 < numbered.size() ? numbered.get(slot - 2) : null;
    }

    Interpretation[] palette() {
        List<Interpretation> palette = new ArrayList<>();
        palette.add(main.get() == null ? null : main.get().material);
        palette.add(trim.get() == null ? null : trim.get().material);
        // 0/1 跟随主辅材，其余编号引用开页或源图中的固定样本。
        for (Sample sample : numbered) {
            palette.add(sample == null ? null : sample.material);
        }
        Interpretation[] result = palette.toArray(new Interpretation[0]);
        ModelGraph graph = parameters.get();
        if (graph == null || graph.materialParameters.isEmpty()) return result;
        Interpretation[] bound = Arrays.copyOf(result, ModelRecipe.MAX_SLOTS);
        graph.materialParameters.forEach((node, slot) -> {
            Sample sample = resolve(node.parameter);
            bound[slot] = sample == null ? null : sample.material;
        });
        return bound;
    }

    static int sourceColor(ForgeBlockContent host, ModelSources.Appearance value, BlockSwatches swatches) {
        try {
            int metadata = host.encode(value.identity, value.state);
            if (metadata < 0 || metadata > 15) return 0x929292;
            String id = host.installationIdentity(value.identity, value.state);
            Block block = (Block) Block.blockRegistry.getObject(id);
            return swatches.color(block, metadata, 0x929292);
        } catch (RuntimeException unavailable) {
            return 0x929292;
        }
    }

    static int swatch(Sample target, BlockSwatches swatches) {
        return swatches.color(Block.getBlockFromItem(target.icon.getItem()), target.metadata, 0x929292);
    }

    void tintSurface(int[] colors) {
        tint(colors, 0, main.get());
        tint(colors, 1, trim.get());
        // 很多石材共用地图色。只调整示意图亮度，保留预览中的铺装纹路。
        if (main.get() != null && trim.get() != null && main.get() != trim.get() && colors[0] == colors[1]) {
            int half = (colors[1] & 0xfefefe) >>> 1;
            colors[1] = (colors[1] & 0x8000) == 0 ? half + 0x7f7f7f : half;
        }
    }

    private static void tint(int[] colors, int index, Sample sample) {
        if (sample == null) return;
        tint(colors, index, Block.getBlockFromItem(sample.icon.getItem()), sample.metadata);
    }

    private static void tint(int[] colors, int index, Block block, int metadata) {
        if (block == null || block == Blocks.air) return;
        try {
            MapColor tint = block.getMapColor(metadata);
            if (tint != null && tint.colorValue != 0) colors[index] = tint.colorValue;
            if (block.getLightValue() > 0) colors[index] = 0xffca63;
        } catch (RuntimeException unavailable) {
            // 部分扩展仅在真实世界和特定元数据下可查询外观。
        }
    }

    private void choose(Sample sample, boolean secondary) {
        Signal<Sample> target = secondary ? trim : main;
        if ((secondary ? main : trim).get() != sample) {
            target.set(sample);
        } else if (target.get() != null || !secondary) {
            swap();
        }
    }

    private void swap() {
        Sample previous = main.get();
        main.set(trim.get());
        trim.set(previous);
    }
}
