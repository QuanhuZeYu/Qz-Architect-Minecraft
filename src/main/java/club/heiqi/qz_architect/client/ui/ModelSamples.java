package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.block.material.MapColor;
import net.minecraft.entity.player.EntityPlayer;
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

/** 注册表、模板与蓝图按方块语义共用样本。预览和施工从同一张图生成本次的材料表。 */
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

        // 资源重载后按需更新，避免每次绘制或重建重名索引都向物品查询说明。
        private BlockName localized;
        private int nameVersion;

        private BlockName names() {
            int version = ToolText.version();
            if (localized == null || version != nameVersion) {
                localized = BlockName.resolve(icon, material);
                nameVersion = version;
            }
            return localized;
        }

        String name() {
            return names().title;
        }

        String keywords() {
            return names().keywords();
        }

        ModelRecipe.Material binding() {
            return new ModelRecipe.Material(material.identity, material.localState);
        }

        boolean matches(String query) {
            return query.isEmpty() || keywords().toLowerCase(Locale.ROOT).contains(query)
                || material.identity.toLowerCase(Locale.ROOT).contains(query);
        }
    }

    final BlockCatalog catalog = new BlockCatalog(this);
    private final List<Sample> samples = new ArrayList<>();
    private final Map<String, Map<SemanticValue, Sample>> known = new HashMap<>();
    private final Signal<Integer> revision;
    private int labelRevision = -1;
    private int labelResources = -1;
    private final Map<String, Integer> titles = new HashMap<>();
    private final Map<String, Integer> captions = new HashMap<>();
    // 快捷模板只给本次建模提供初值。进入节点图后，每个部位都由图内的定义独立取值。
    private final List<Sample> imported = new ArrayList<>();
    final Signal<Sample> surface;
    final Signal<Sample> inlay;
    private final Sample fallback;

    ModelSamples(ReactiveDomain domain, EntityPlayer player, MovingObjectPosition hit) {
        revision = domain.signal(0);
        ForgeBlockContent host = ForgeBlockContent.snapshot();
        if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            World world = player.worldObj;
            Block block = world.getBlock(hit.blockX, hit.blockY, hit.blockZ);
            int metadata = world.getBlockMetadata(hit.blockX, hit.blockY, hit.blockZ);
            add(host, block, metadata, block.damageDropped(metadata));
        }
        for (ItemStack stack : player.inventory.mainInventory) {
            if (stack == null || stack.stackSize <= 0 || stack.hasTagCompound()
                || !(stack.getItem() instanceof ItemBlock)) continue;
            try {
                Item item = stack.getItem();
                int damage = stack.getItemDamage();
                add(host, Block.getBlockFromItem(item), item.getMetadata(damage), damage);
            } catch (RuntimeException unavailable) {
                // 不可独立还原的物品不参加模板取样。
            }
        }
        fallback = remember(inspect(host, Blocks.stonebrick, 0, 0));
        add(host, Blocks.brick_block, 0, 0);
        surface = domain.signal(samples.isEmpty() ? null : samples.get(0));
        inlay = domain.signal(samples.size() > 1 ? samples.get(1) : surface.get());
    }

    // 仅为保存过编号字面量的源卡还原材料表，背包增减与变量列表都不会改变它。
    void restore(ModelRecipe recipe) {
        imported.clear();
        for (ModelRecipe.Material value : recipe.materials) imported.add(resolve(value));
        for (int id : recipe.graph.materialParameters.values()) {
            if (id < imported.size()) imported.set(id, null);
        }
        while (!imported.isEmpty() && imported.get(imported.size() - 1) == null) {
            imported.remove(imported.size() - 1);
        }
    }

    Sample defaultBlock() {
        return fallback != null ? fallback : surface.get();
    }

    Sample exampleBlock() {
        for (Sample sample : samples) {
            if (sample != defaultBlock()) return sample;
        }
        return defaultBlock();
    }

    Sample fixed(String value) {
        if (value == null) return null;
        try {
            int id = Integer.parseInt(value);
            if (id >= 0 && id < imported.size()) return imported.get(id);
        } catch (NumberFormatException pending) {
            return null;
        }
        return defaultBlock();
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

    Sample match(String identity, SemanticValue state) {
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

    private void indexNames() {
        int count = revision.get();
        int resources = ToolText.version();
        if (count == labelRevision && resources == labelResources) return;
        titles.clear();
        captions.clear();
        for (Sample sample : samples) titles.merge(sample.name(), 1, Integer::sum);
        for (Sample sample : samples) captions.merge(caption(sample), 1, Integer::sum);
        labelRevision = count;
        labelResources = resources;
    }

    private String caption(Sample sample) {
        BlockName name = sample.names();
        return titles.getOrDefault(name.title, 0) <= 1 ? name.title : name.qualified();
    }

    String compact(Sample sample) {
        indexNames();
        String label = caption(sample);
        if (captions.getOrDefault(label, 0) <= 1) return label;
        String id = sample.material.identity;
        int split = id.indexOf(':');
        if (split <= 0 || id.startsWith("minecraft:")) return label;
        return label + " · " + id.substring(0, split);
    }

    // 极少数第三方物品在本地化后仍完全同名，仅为语义操作保留唯一的注册标识。
    String label(Sample sample) {
        String label = compact(sample);
        if (captions.getOrDefault(caption(sample), 0) <= 1) return label;
        return label + " · " + sample.material.identity + ":" + sample.metadata;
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
        for (ModelGraph.Node node : graph.nodes) {
            if (node.op.storesBlock()) resolve(node.parameter);
        }
        for (ModelGraph.Node node : graph.materialParameters.keySet()) resolve(node.parameter);
    }

    Sample current(ModelGraph.Node source) {
        if (source.parameter == null) return null;
        return match(source.parameter.identity, source.parameter.state);
    }

    Interpretation[] quickPalette() {
        return new Interpretation[] { material(surface.get()), material(inlay.get()) };
    }

    private static Interpretation material(Sample sample) {
        return sample == null ? null : sample.material;
    }

    Interpretation[] palette(ModelGraph graph) {
        int size = imported.size();
        for (int index : graph.materialParameters.values()) size = Math.max(size, index + 1);
        Interpretation[] result = new Interpretation[size];
        for (int index = 0; index < imported.size(); index++) result[index] = material(imported.get(index));
        graph.materialParameters.forEach((node, slot) -> result[slot] = material(current(node)));
        return result;
    }

    static SceneNode sampleRow(ScenePageContext page, PanelStyle ui, Sample sample, ReadableSignal<String> label) {
        return sampleRow(page, ui, sample, label, label);
    }

    static SceneNode sampleRow(ScenePageContext page, PanelStyle ui, Sample sample, ReadableSignal<String> label,
        ReadableSignal<String> description) {
        SceneNode row = SceneAppearance.row(5);
        MinecraftItemSource image = new MinecraftItemSource(sample.icon);
        // 替换后的说明会触发图像选项更新，尺寸也在同一处绑定，避免列表随选材重新排布。
        row.add(SceneImage.create(page, MinecraftImageServices.shared().images(), () -> image, () -> {
            Size edge = Size.fixed(PanelStyle.em(page) * 2);
            return ImageOptions.defaults().size(edge, edge).tooltip(true).alt(label.get());
        }));
        SceneNode title = ui.ellipsis(PanelStyle.cell(row), label, false);
        SceneTooltip.attach(page, title, () -> SceneTooltip.Content.text(description.get()));
        return row;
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

    static int sourceColor(ForgeBlockContent host, ModelSources.Appearance value, BlockSwatches swatches) {
        try {
            int metadata = host.encode(value.identity, value.state);
            if (metadata < 0 || metadata > 15) return 0x929292;
            String id = host.installationIdentity(value.identity, value.state);
            Block block = (Block) Block.blockRegistry.getObject(id);
            return swatch(block, metadata, swatches);
        } catch (RuntimeException unavailable) {
            return 0x929292;
        }
    }

    static int swatch(Sample target, BlockSwatches swatches) {
        return swatch(Block.getBlockFromItem(target.icon.getItem()), target.metadata, swatches);
    }

    private static int swatch(Block block, int metadata, BlockSwatches swatches) {
        // 草方块的侧面纹理是泥土，树叶纹理依赖世界染色。无世界预览沿用快速铺设的表面色。
        if (block == Blocks.grass || block == Blocks.leaves || block == Blocks.leaves2) {
            int[] color = { 0x929292 };
            tint(color, 0, block, metadata);
            return color[0];
        }
        return swatches.color(block, metadata, 0x929292);
    }

    void tintSurface(int[] colors) {
        tint(colors, 0, surface.get());
        tint(colors, 1, inlay.get());
        // 很多石材共用地图色。只调整示意图亮度，保留预览中的铺装纹路。
        if (surface.get() != null && inlay.get() != null && surface.get() != inlay.get() && colors[0] == colors[1]) {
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
}
