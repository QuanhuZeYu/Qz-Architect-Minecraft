package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.localization.LocalizationBinding;
import club.heiqi.uilib.ui.scene.localization.LocalizationSnapshot;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 材料状态交给建筑师内容提供者解释。色块只用于桌面辨认，不写入模型。 */
final class DesktopSamples extends ModelSamples {
    private final ContentSemantics semantics;
    private final ReadableSignal<LocalizationSnapshot> language;
    private final Map<String, Integer> colors = new LinkedHashMap<>();
    private final List<Sample> choices = new ArrayList<>();
    private final Catalog catalog = new Catalog();
    private LocalizationSnapshot previous;
    private int revision;

    DesktopSamples(ScenePageContext page, PanelText text, LocalizationBinding labels, ContentSemantics semantics) {
        super(page.domain(), text);
        this.semantics = semantics;
        language = labels.snapshot();
        colors.put("minecraft:stonebrick", 0x898886);
        colors.put("minecraft:brick_block", 0xad6655);
        colors.put("minecraft:stone", 0x7d7d7d);
        colors.put("minecraft:cobblestone", 0x696969);
        colors.put("minecraft:planks", 0xb28b56);
        colors.put("minecraft:sandstone", 0xdfcd94);
        colors.put("minecraft:iron_block", 0xd4d8da);
        colors.put("minecraft:gold_block", 0xffd64b);
        colors.put("minecraft:nether_brick", 0x452a35);
        colors.put("minecraft:obsidian", 0x302a49);
        colors.put("minecraft:lapis_block", 0x3157a0);
        colors.put("minecraft:emerald_block", 0x35ba75);
        for (String id : colors.keySet()) {
            Sample sample = read(id, SemanticValue.properties());
            if (sample != null && sample.material.semanticComplete && sample.material.problem.isEmpty()) {
                choices.add(remember(sample));
            }
        }
        initialize(choices.isEmpty() ? null : choices.get(0));
    }

    @Override
    BlockCatalog catalog() {
        return catalog;
    }

    @Override
    int version() {
        LocalizationSnapshot next = language.get();
        if (previous != next) {
            previous = next;
            revision++;
        }
        return revision;
    }

    @Override
    Colors colors() {
        return (identity, state) -> color(identity);
    }

    private int color(String identity) {
        return colors.getOrDefault(identity, 0x929292);
    }

    @Override
    Sample resolve(ModelRecipe.Material binding) {
        if (binding == null) return null;
        Sample existing = match(binding.identity, binding.state);
        if (existing != null) return existing;
        return remember(read(binding.identity, binding.state));
    }

    private Sample read(String id, SemanticValue state) {
        try {
            ContentRecord entry = new ContentRecord(new RecordRef(ContentRecord.ENTRY, 0), id, state);
            Interpretation value = semantics.interpret(entry, SpatialTransform.identity(1, 1, 1));
            return new Swatch(value);
        } catch (IOException | IllegalArgumentException unsupported) {
            // 无法在桌面解释的扩展仍保留原始节点绑定，允许用户在游戏中继续编辑。
            return null;
        }
    }

    private final class Swatch extends Sample {
        Swatch(Interpretation material) {
            super(material, SemanticFields.integer(material.localState, "variant", 0));
        }

        @Override
        String name() {
            String id = material.identity;
            if (!colors.containsKey(id) || metadata != 0) return id + ":" + metadata;
            return text.text("desktop_material." + id.substring(id.indexOf(':') + 1));
        }

        @Override
        SceneNode icon(ScenePageContext page, ReadableSignal<String> label) {
            SceneAppearance ui = new SceneAppearance(page, page.theme());
            return ui.card(new SceneNode(), () -> 0xff000000 | color(material.identity), () -> ui.colors.get().border)
                .own(ui.scope)
                .bind(NodeBinding.value(() -> PanelStyle.em(page) * 2,
                    (node, edge) -> node.size(Size.fixed(edge), Size.fixed(edge))))
                .bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(label.get()).build()));
        }
    }

    private final class Catalog extends BlockCatalog {
        private final List<Entry> entries = new ArrayList<>();
        private int version = -1;

        @Override
        boolean ready() {
            return true;
        }

        @Override
        List<Entry> entries() {
            return entries;
        }

        @Override
        void advance(int version) {
            if (version == this.version) return;
            this.version = version;
            entries.clear();
            for (Sample sample : choices) entries.add(new Entry(sample, sample.material.identity, "Minecraft"));
        }
    }
}
