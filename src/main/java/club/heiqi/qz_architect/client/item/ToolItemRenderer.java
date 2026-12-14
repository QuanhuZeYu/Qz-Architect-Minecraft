package club.heiqi.qz_architect.client.item;

import net.minecraft.util.ResourceLocation;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.held.HeldItemRenderer;
import club.heiqi.qz_architect.platform.forge.ArchitectTools;
import club.heiqi.qz_architect.platform.forge.ToolItem;

/** 建筑师只声明物品、外观资源与播放源。握柄共用一套姿势，终端单独托底。 */
public final class ToolItemRenderer {

    private ToolItemRenderer() {}

    public static void register(ToolMotion motion) {
        HeldItemRenderer renderer = new HeldItemRenderer(resource("shaders/tool"));
        bind(renderer, motion, ArchitectTools.CAPTURE, "selection_tool", "handle", "选区扫描");
        bind(renderer, motion, ArchitectTools.LIBRARY, "library_tool", "support", "蓝图重建");
        bind(renderer, motion, ArchitectTools.INTERACT, "interaction_tool", "handle", "晶核转向");
        bind(renderer, motion, ArchitectTools.MODEL, "modeling_tool", "handle", "轮廓推演");
        renderer.install();
    }

    private static void bind(HeldItemRenderer renderer, ToolMotion motion, ToolItem item, String model, String grip,
        String idle) {
        renderer.bind(item, resource("models/item/" + model + ".glb"), resource("models/grip/" + grip + ".json"), idle,
            (player, stack) -> motion.current(player, item.kind));
    }

    private static ResourceLocation resource(String path) {
        return new ResourceLocation(QzArchitect.MOD_ID, path);
    }
}
