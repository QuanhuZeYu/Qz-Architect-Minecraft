package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 样本按方块身份和状态归一，预览和施工从同一张图生成本次的材料表。 */
abstract class ModelSamples {

    interface Colors {
        int color(String identity, SemanticValue state);

        default int color(Sample sample) {
            return color(sample.material.identity, sample.material.localState);
        }
    }

    abstract static class Sample {
        final Interpretation material;
        final int metadata;

        Sample(Interpretation material, int metadata) {
            this.material = material;
            this.metadata = metadata;
        }

        abstract String name();

        String keywords() {
            return name();
        }

        String qualified() {
            return name();
        }

        abstract SceneNode icon(ScenePageContext page, ReadableSignal<String> label);

        ModelRecipe.Material binding() {
            return new ModelRecipe.Material(material.identity, material.localState);
        }

        boolean matches(String query) {
            return query.isEmpty() || keywords().toLowerCase(Locale.ROOT).contains(query)
                || material.identity.toLowerCase(Locale.ROOT).contains(query);
        }
    }

    final PanelText text;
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
    private Sample fallback;

    ModelSamples(ReactiveDomain domain, PanelText text) {
        this.text = text;
        revision = domain.signal(0);
        surface = domain.signal(null);
        inlay = domain.signal(null);
    }

    final void initialize(Sample fallback) {
        this.fallback = fallback;
        surface.set(samples.isEmpty() ? null : samples.get(0));
        inlay.set(samples.size() > 1 ? samples.get(1) : surface.get());
    }

    abstract BlockCatalog catalog();

    abstract int version();

    abstract Colors colors();

    abstract Sample resolve(ModelRecipe.Material binding);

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

    private void indexNames() {
        int count = revision.get();
        int resources = version();
        if (count == labelRevision && resources == labelResources) return;
        titles.clear();
        captions.clear();
        for (Sample sample : samples) titles.merge(sample.name(), 1, Integer::sum);
        for (Sample sample : samples) captions.merge(caption(sample), 1, Integer::sum);
        labelRevision = count;
        labelResources = resources;
    }

    private String caption(Sample sample) {
        String title = sample.name();
        return titles.getOrDefault(title, 0) <= 1 ? title : sample.qualified();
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
        row.add(sample.icon(page, label));
        SceneNode title = ui.ellipsis(PanelStyle.cell(row), label, false);
        SceneTooltip.attach(page, title, () -> SceneTooltip.Content.text(description.get()));
        return row;
    }

    ReadableSignal<String> search(ScenePageContext page, SceneNode parent, ReadableSignal<Boolean> busy) {
        return search(page, parent, busy, new SceneEditState(page.domain(), ""), "model_search");
    }

    ReadableSignal<String> search(ScenePageContext page, SceneNode parent, ReadableSignal<Boolean> busy,
        SceneEditState state, String key) {
        SceneSearchField.View field = SceneSearchField.create(page, state, page.theme(),
            submission -> state.accept(submission, submission.text), SceneTextField.SubmitPolicy.INPUT,
            () -> text.text(key), () -> text.text("search_clear"), () -> state.reset(""));
        field.editor.bind(NodeBinding.semantics(() -> SceneSemantics.builder()
            .name(text.text(key)).build()));
        parent.add(field.node.bind(NodeBinding.value(() -> !busy.get(), SceneNode::enabled)));
        return () -> state.text().get().trim().toLowerCase(Locale.ROOT);
    }
}
