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
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.model.ModelRecipe;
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

        Sample(ItemStack icon, Interpretation material) {
            this.icon = icon;
            this.material = material;
        }

        String name() {
            ToolText.track();
            return icon.getDisplayName();
        }
    }

    private final List<Sample> samples = new ArrayList<>();
    private final List<Sample> numbered = new ArrayList<>();
    final Signal<Sample> main, trim;

    ModelSamples(ReactiveDomain domain, EntityPlayer player, MovingObjectPosition hit) {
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
    void restore(List<ModelRecipe.Material> bindings) {
        ForgeBlockContent host = ForgeBlockContent.snapshot();
        numbered.clear();
        for (int i = 0; i < bindings.size(); i++) {
            Sample sample = resolve(host, bindings.get(i));
            if (i == 0) main.set(sample);
            else if (i == 1) trim.set(sample);
            else numbered.add(sample);
        }
        for (Sample sample : samples) {
            if (numbered.size() < 254 && !numbered.contains(sample)) numbered.add(sample);
        }
    }

    private Sample resolve(ForgeBlockContent host, ModelRecipe.Material binding) {
        if (binding == null || binding.state.type != SemanticValue.Type.PROPERTIES) return null;
        Sample existing = match(binding);
        if (existing != null) return existing;
        if (host.adapter(binding.identity) == null) return null;
        int meta = host.encode(binding.identity, binding.state);
        if (meta < 0 || meta > 15) return null;
        String id = host.installationIdentity(binding.identity, binding.state);
        Block block = (Block) Block.blockRegistry.getObject(id);
        if (block == null || block == Blocks.air) return null;
        add(host, block, meta, block.damageDropped(meta));
        return match(binding);
    }

    private Sample match(ModelRecipe.Material binding) {
        for (Sample sample : samples) {
            if (sample.material.identity.equals(binding.identity) && sample.material.localState.equals(binding.state)) {
                return sample;
            }
        }
        return null;
    }

    private void add(ForgeBlockContent host, Block block, int metadata, int damage) {
        // 楼梯、台阶和玻璃等无需标准立方体渲染；以状态能否独立还原为准。
        if (block == null || block == Blocks.air || metadata < 0 || metadata > 15 || block.hasTileEntity(metadata)
            || !block.getMaterial().isSolid() || Item.getItemFromBlock(block) == null) return;
        String id = (String) Block.blockRegistry.getNameForObject(block);
        if (id == null || host.adapter(host.semanticIdentity(id)) == null) return;
        try {
            Interpretation material = host.observeContent(id, metadata, null);
            if (!material.semanticComplete || material.tileEntity || material.dependent || material.hasCompanion
                || !material.problem.isEmpty() || !id.equals(host.installationIdentity(material))
                || host.encode(material) != metadata || host.materials(material).isEmpty()) return;
            for (Sample sample : samples) {
                if (sample.material.identity.equals(material.identity) && sample.material.localState.equals(material.localState)) return;
            }
            samples.add(new Sample(new ItemStack(block, 1, damage), material));
        } catch (IOException unavailable) {
            // 当前适配器无法无损解释该样本，其余候选仍然可用。
        }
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
            SceneNode row = SceneAppearance.row(5);
            MinecraftItemSource image = new MinecraftItemSource(sample.icon);
            row.add(SceneImage.create(page, MinecraftImageServices.shared().images(), () -> image,
                () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)).tooltip(true).alt(sample.name()))
                .bind(NodeBinding.value(() -> PanelStyle.em(page) * 2,
                    (node, edge) -> node.size(Size.fixed(edge), Size.fixed(edge)))));
            ui.ellipsis(PanelStyle.cell(row), sample::name, false);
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

    private static String name(Sample sample) {
        return sample == null ? "—" : sample.name();
    }

    private static boolean matches(Sample sample, String query) {
        return query.isEmpty() || sample.name().toLowerCase(Locale.ROOT).contains(query);
    }

    private static ReadableSignal<String> search(ScenePageContext page, SceneNode parent, ReadableSignal<Boolean> busy) {
        SceneEditState state = new SceneEditState(page.domain(), "");
        SceneSearchField.View field = SceneSearchField.create(page, state, page.theme(),
            submission -> state.accept(submission, submission.text), SceneTextField.SubmitPolicy.INPUT,
            () -> ToolText.trackedText("model_search"), () -> ToolText.trackedText("search_clear"), () -> state.reset(""));
        field.editor.bind(NodeBinding.semantics(() -> SceneSemantics.builder()
            .name(ToolText.trackedText("model_search")).build()));
        parent.add(field.node.bind(NodeBinding.value(() -> !busy.get(), SceneNode::enabled)));
        return () -> state.text().get().trim().toLowerCase(Locale.ROOT);
    }

    Interpretation[] palette() {
        List<Interpretation> palette = new ArrayList<>();
        palette.add(main.get() == null ? null : main.get().material);
        palette.add(trim.get() == null ? null : trim.get().material);
        // 0/1 跟随主辅材，其余编号引用开页或源图中的固定样本。
        for (Sample sample : numbered) {
            palette.add(sample == null ? null : sample.material);
        }
        return palette.toArray(new Interpretation[0]);
    }

    /** 客户端按本次材料和蓝图内容取地图近似色。未知或非方块内容保留示意色。 */
    void tint(int[] colors, Map<String, Integer> sources) {
        tintSurface(colors);
        for (int i = 0; i < numbered.size(); i++) tint(colors, i + 2, numbered.get(i));
        for (Map.Entry<String, Integer> item : sources.entrySet()) {
            Block block = (Block) Block.blockRegistry.getObject(item.getKey());
            tint(colors, item.getValue(), block, 0);
        }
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
        Item item = sample.icon.getItem();
        tint(colors, index, Block.getBlockFromItem(item), item.getMetadata(sample.icon.getItemDamage()));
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
