package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.StatCollector;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 主名供整组检索，雕刻样式供展示。只有实际重名时才显示补充的区别。 */
final class BlockName {
    private static final String STYLE = "qz_architect.tools.carving.";
    final String family;
    final String title;
    final String detail;

    private BlockName(String family, String title, String detail) {
        this.family = family;
        this.title = title;
        this.detail = detail;
    }

    static BlockName resolve(ItemStack icon, Interpretation material) {
        String base = material.identity;
        try {
            base = plain(icon.getDisplayName());
            if (base.isEmpty()) base = material.identity;
            if (material.identity.startsWith("chisel:")) {
                String description = carving(icon, material.identity);
                if (!description.isEmpty()) return new BlockName(base, description, style(material));
            }
        } catch (RuntimeException unavailable) {
            // 第三方物品信息不可用时，仍能用通用名或注册名选材。
        }
        return new BlockName(base, base, "");
    }

    String keywords() {
        String terms = family.equals(title) ? title : family + " " + title;
        return detail.isEmpty() ? terms : terms + " " + detail;
    }

    String qualified() {
        if (!detail.isEmpty()) return detail + " · " + title;
        if (!title.contains(family)) return family + " · " + title;
        return title;
    }

    private static String carving(ItemStack icon, String id) {
        int damage = icon.getItemDamage();
        // 原石的首行说明生成条件，物品主名就是原石名。
        if (damage == 0 && ("chisel:andesite".equals(id) || "chisel:diorite".equals(id)
            || "chisel:granite".equals(id))) return "";

        // Chisel 的首行是雕刻样式。工厂板、染色玻璃等的语言键和注册名、数据值并不一一对应。
        List<String> info = new ArrayList<>();
        icon.getItem().addInformation(icon, Minecraft.getMinecraft().thePlayer, info, false);
        String description = info.isEmpty() ? "" : plain(info.get(0));
        if (!description.isEmpty() && !description.endsWith(".desc")) return description;
        String key = "tile." + id.substring("chisel:".length()) + "." + damage + ".desc";
        return StatCollector.canTranslate(key) ? plain(StatCollector.translateToLocal(key)) : "";
    }

    // 仅用装饰扩展给出的稳定样式标识，避免把数据值当作名字或翻译索引。
    private static String style(Interpretation material) {
        SemanticValue variant = material.localState.propertyValues().get("variant");
        if (variant == null || variant.type != SemanticValue.Type.TEXT) return "";
        String id = variant.text();
        String key = STYLE + id.substring(id.lastIndexOf('.') + 1);
        if (StatCollector.canTranslate(key)) return StatCollector.translateToLocal(key);
        key = STYLE + material.identity.substring("chisel:".length());
        return StatCollector.canTranslate(key) ? StatCollector.translateToLocal(key) : "";
    }

    private static String plain(String value) {
        return value == null ? "" : EnumChatFormatting.getTextWithoutFormattingCodes(value).trim();
    }
}
