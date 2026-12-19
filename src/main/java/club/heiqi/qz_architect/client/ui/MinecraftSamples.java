package club.heiqi.qz_architect.client.ui;

import java.io.IOException;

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
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 只在游戏线程观察方块、物品和材质。编辑器保留的是可随模型文件传递的方块语义。 */
final class MinecraftSamples extends ModelSamples {

    private static final class GameSample extends Sample {

        final ItemStack icon;

        GameSample(ItemStack icon, Interpretation material, int metadata) {
            super(material, metadata);
            this.icon = icon;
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

        @Override
        String name() {
            return names().title;
        }

        @Override
        String keywords() {
            return names().keywords();
        }

        @Override
        String qualified() {
            return names().qualified();
        }

        @Override
        SceneNode icon(ScenePageContext page, ReadableSignal<String> label) {
            MinecraftItemSource image = new MinecraftItemSource(icon);
            return SceneImage.create(page, MinecraftImageServices.shared().images(), () -> image, () -> {
                Size edge = Size.fixed(PanelStyle.em(page) * 2);
                return ImageOptions.defaults().size(edge, edge).tooltip(true).alt(label.get());
            });
        }
    }

    private final BlockCatalog catalog = new MinecraftBlockCatalog(this);

    MinecraftSamples(ReactiveDomain domain, EntityPlayer player, MovingObjectPosition hit) {
        super(domain, ToolText::trackedText);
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
        Sample fallback = remember(inspect(host, Blocks.stonebrick, 0, 0));
        add(host, Blocks.brick_block, 0, 0);
        initialize(fallback);
    }

    @Override
    BlockCatalog catalog() {
        return catalog;
    }

    @Override
    int version() {
        return ToolText.version();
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

    @Override
    Sample resolve(ModelRecipe.Material binding) {
        if (binding == null) return null;
        try {
            return resolve(ForgeBlockContent.snapshot(), binding.identity, binding.state);
        } catch (RuntimeException unavailable) {
            return null;
        }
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
            return new GameSample(new ItemStack(block, 1, damage), material, metadata);
        } catch (IOException unavailable) {
            return null;
        }
    }

    @Override
    Colors colors() {
        ForgeBlockContent host = ForgeBlockContent.snapshot();
        BlockSwatches swatches = new BlockSwatches();
        return new Colors() {
            @Override
            public int color(Sample sample) {
                Item item = ((GameSample) sample).icon.getItem();
                return swatch(Block.getBlockFromItem(item), sample.metadata, swatches);
            }

            @Override
            public int color(String identity, SemanticValue state) {
                try {
                    int metadata = host.encode(identity, state);
                    if (metadata < 0 || metadata > 15) return 0x929292;
                    String id = host.installationIdentity(identity, state);
                    Block block = (Block) Block.blockRegistry.getObject(id);
                    return swatch(block, metadata, swatches);
                } catch (RuntimeException unavailable) {
                    return 0x929292;
                }
            }
        };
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
        tint(colors, index, Block.getBlockFromItem(((GameSample) sample).icon.getItem()), sample.metadata);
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
