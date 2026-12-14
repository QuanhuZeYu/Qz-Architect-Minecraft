package club.heiqi.qz_architect.platform.forge;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import cpw.mods.fml.common.registry.GameRegistry;

/** 建筑师随身工具及其配方。 */
public final class ArchitectTools {

    public enum Kind {
        CAPTURE,
        LIBRARY,
        INTERACT,
        MODEL
    }

    public static final ToolItem CAPTURE = new ToolItem(Kind.CAPTURE, "selection_tool");
    public static final ToolItem LIBRARY = new ToolItem(Kind.LIBRARY, "library_tool");
    public static final ToolItem INTERACT = new ToolItem(Kind.INTERACT, "interaction_tool");
    public static final ToolItem MODEL = new ToolItem(Kind.MODEL, "modeling_tool");
    private static final CreativeTabs TAB = new CreativeTabs("qz_architect") {

        @Override
        public Item getTabIconItem() {
            return CAPTURE;
        }
    };
    private static boolean registered;

    private ArchitectTools() {}

    public static void register() {
        if (registered) return;
        registered = true;
        register(CAPTURE, "selection_tool");
        register(LIBRARY, "library_tool");
        register(INTERACT, "interaction_tool");
        register(MODEL, "modeling_tool");

        // 随身合成栏即可制作，第四格决定用途。
        GameRegistry.addRecipe(new ShapelessOreRecipe(CAPTURE, "stickWood", "plankWood", Items.flint, "stickWood"));
        GameRegistry.addRecipe(new ShapelessOreRecipe(LIBRARY, "stickWood", "plankWood", Items.flint, "plankWood"));
        GameRegistry.addRecipe(new ShapelessOreRecipe(INTERACT, "stickWood", "plankWood", Items.flint, Items.flint));
        GameRegistry.addRecipe(new ShapelessOreRecipe(MODEL, "stickWood", "plankWood", Items.flint, Items.paper));
    }

    private static void register(ToolItem item, String name) {
        item.setCreativeTab(TAB);
        GameRegistry.registerItem(item, name);
    }
}
