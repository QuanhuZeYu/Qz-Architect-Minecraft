package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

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
    final Signal<Sample> main, trim;

    ModelSamples(ReactiveDomain domain, EntityPlayer player, MovingObjectPosition hit) {
        ForgeBlockContent host = ForgeBlockContent.snapshot();
        for (int slot = 0; slot < InventoryPlayer.getHotbarSize(); slot++) {
            ItemStack stack = player.inventory.getStackInSlot(slot);
            if (stack == null || stack.hasTagCompound() || !(stack.getItem() instanceof ItemBlock)) continue;
            Item item = stack.getItem();
            add(host, Block.getBlockFromItem(item), item.getMetadata(stack.getItemDamage()), stack.getItemDamage());
        }
        if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            World world = player.worldObj;
            Block block = world.getBlock(hit.blockX, hit.blockY, hit.blockZ);
            int metadata = world.getBlockMetadata(hit.blockX, hit.blockY, hit.blockZ);
            add(host, block, metadata, block.damageDropped(metadata));
        }
        main = domain.signal(samples.isEmpty() ? null : samples.get(0));
        trim = domain.signal(samples.size() < 2 ? null : samples.get(1));
    }

    private void add(ForgeBlockContent host, Block block, int metadata, int damage) {
        if (block == null || block == Blocks.air || block.hasTileEntity(metadata) || !block.getMaterial().isSolid()
            || !block.renderAsNormalBlock() || Item.getItemFromBlock(block) == null) return;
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
        ReadableSignal<Boolean> two) {
        SceneNode section = ui.section(parent, "model_material", samples.isEmpty() ? "model_empty" : null);
        if (samples.isEmpty()) return;
        Signal<Boolean> editingTrim = page.domain().signal(false);
        ReadableSignal<Boolean> secondary = () -> two.get() && editingTrim.get();
        SceneNode roles = ui.actions(section);
        roles.bind(NodeBinding.value(two, SceneNode::visible));
        ui.choice(roles, () -> ToolText.trackedText("model_main"), () -> !secondary.get(),
            SceneCommand.of(() -> !busy.get(), () -> editingTrim.set(false)));
        ui.choice(roles, () -> ToolText.trackedText("model_trim"), secondary,
            SceneCommand.of(() -> !busy.get() && trim.get() != null, () -> editingTrim.set(true)));
        ui.button(roles, () -> ToolText.trackedText("model_swap"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> !busy.get() && trim.get() != null, this::swap));
        ui.text(section, () -> ToolText.trackedText(two.get() ? "model_surface" : "model_source"), true);
        SceneNode grid = ui.grid(10);
        section.add(grid);
        for (Sample sample : samples) {
            SceneNode row = PanelStyle.row(6);
            MinecraftItemSource image = new MinecraftItemSource(sample.icon);
            row.add(SceneImage.create(page, MinecraftImageServices.shared().images(), () -> image,
                () -> ImageOptions.defaults().size(Size.fill(1), Size.fill(1)).tooltip(true).alt(sample.name()))
                .bind(NodeBinding.value(() -> PanelStyle.em(page) * 2,
                    (node, edge) -> node.size(Size.fixed(edge), Size.fixed(edge)))));
            ui.ellipsis(PanelStyle.cell(row), sample::name, false);
            ui.entry(grid, sample::name, row, () -> (secondary.get() ? trim : main).get() == sample,
                SceneCommand.of(() -> !busy.get(), () -> choose(sample, secondary.get())));
        }
    }

    private void choose(Sample sample, boolean secondary) {
        if ((secondary ? main : trim).get() == sample) swap();
        else (secondary ? trim : main).set(sample);
    }

    private void swap() {
        Sample previous = main.get();
        main.set(trim.get());
        trim.set(previous);
    }
}
