package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import club.heiqi.qz_architect.client.ui.BlockCatalog.Entry;
import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneGrid;
import club.heiqi.uilib.ui.scene.control.SceneScrollbar;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 空搜索也展示注册表。只挂载可见的方块，重新选取原材不会重置查询和滚动位置。 */
final class BlockPicker implements AutoCloseable {
    private final ScenePageContext page;
    private final PanelStyle ui;
    private final BlockCatalog catalog;
    private final ModelSamples samples;
    private final ReadableSignal<Boolean> locked;
    private final ReadableSignal<String> query;
    private final Signal<List<Entry>> shown;
    private final Signal<Boolean> searching;
    private final Signal<Integer> columnEm;
    private final List<Entry> matching = new ArrayList<>();
    private final Signal<Sample> hovered;
    private SceneVirtualList<Entry, Sample> list;
    private String term;
    private String[] words;
    private int version, cursor;
    private boolean closed;

    BlockPicker(ScenePageContext page, PanelStyle ui, ModelSamples samples, SceneNode parent,
        ReadableSignal<Boolean> locked) {
        this.page = page;
        this.ui = ui;
        this.catalog = samples.catalog;
        this.samples = samples;
        this.locked = locked;
        query = ModelSamples.search(page, parent, locked, new SceneEditState(page.domain(), ""), "material_find");
        shown = page.domain().signal(Collections.emptyList());
        searching = page.domain().signal(true);
        columnEm = page.domain().signal(10);
        hovered = page.domain().signal(null);
        parent.own(this);
    }

    Sample hover() {
        return hovered.get();
    }

    void rows(SceneNode parent, ReadableSignal<Sample> selected, ReadableSignal<Boolean> enabled,
        Function<Sample, String> action, Consumer<Sample> choose) {
        ui.ellipsis(parent, () -> {
            if (searching.get()) return ToolText.trackedText("material_searching");
            if (shown.get().isEmpty()) return ToolText.trackedText("materials_no_match");
            return ToolText.trackedText("material_registered", ConstructionText.count(shown.get().size()));
        }, true);
        list = SceneVirtualList.create(page, shown, entry -> entry.sample,
            entry -> tile(entry.get(), selected, enabled, action, choose), () -> {
                int em = PanelStyle.em(page);
                return new SceneVirtualList.Options().grid(new SceneGrid.Policy(em * columnEm.get(), 4, 4))
                    .estimatedRowHeight(em * 3).overscan(em * 3);
            });
        parent.add(PanelStyle.full(PanelStyle.row(0)).add(list.node()).add(SceneScrollbar.create(page, list.node())));
    }

    private SceneNode tile(Entry entry, ReadableSignal<Sample> selected, ReadableSignal<Boolean> enabled,
        Function<Sample, String> action, Consumer<Sample> choose) {
        Sample sample = entry.sample;
        SceneNode owner = PanelStyle.column();
        ReadableSignal<Boolean> active = () -> selected.get() == sample;
        ReadableSignal<Boolean> available = () -> !closed && !locked.get() && enabled.get();
        ReadableSignal<String> description = () -> samples.compact(sample) + "  ·  " + entry.mod + "\n" + entry.registry;
        SceneNode row = ModelSamples.sampleRow(page, ui, sample, () -> samples.compact(sample), description);
        ui.check(row, active);
        SceneNode button = ui.entry(owner, () -> action.apply(sample), row, active,
            SceneCommand.of(available, () -> choose.accept(sample))).size(Size.fill(1), Size.natural());
        button.bind(NodeBinding.hoverWithin(available, 90000000L, (node, inside) -> {
            if (inside) hovered.set(sample);
            else if (hovered.get() == sample) hovered.set(null);
        }));
        SceneTooltip.attach(page, button, () -> SceneTooltip.Content.text(description.get()));
        return owner;
    }

    void poll() {
        if (closed) return;
        if (locked.get() && hovered.get() != null) hovered.set(null);
        String filter = query.get();
        int resources = ToolText.version();
        boolean reset = !filter.equals(term) || version != resources;
        if (reset) {
            version = resources;
            term = filter;
            words = term.isEmpty() ? new String[0] : term.split("\\s+");
            cursor = 0;
            matching.clear();
            hovered.set(null);
        }
        catalog.advance(version);
        List<Entry> entries = catalog.entries();
        int previous = matching.size();
        int width = reset ? 10 : columnEm.get();
        while (cursor < entries.size()) {
            Entry entry = entries.get(cursor++);
            if (!entry.matches(words)) continue;
            matching.add(entry);
            if (width < 15) width = Math.max(width, tileWidth(samples.compact(entry.sample)));
        }
        if (reset || previous != matching.size()) {
            columnEm.set(width);
            shown.set(new ArrayList<>(matching));
            if (reset && list != null) list.viewport().moveToPixels(0);
        }
        searching.set(!catalog.ready());
    }

    // 网格只在候选集合更新时估算列宽。为图标、勾选和内边距保留空间，超长名称仍可悬停查看。
    private static int tileWidth(String title) {
        int units = 0;
        for (int i = 0; i < title.length();) {
            int cp = title.codePointAt(i);
            units += cp < 128 ? 1 : 2;
            i += Character.charCount(cp);
        }
        return Math.min(15, 4 + (units + 1) / 2);
    }

    @Override
    public void close() {
        closed = true;
        matching.clear();
    }
}
