package club.heiqi.qz_architect.client.ui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ui.ModelSamples.Sample;
import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.MaterialEdit;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.model.ModelSources.Appearance;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.LocalCards.Destination;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneGrid;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.control.SceneScrollbar;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 使用者点建筑选取原材，在同一画面试色和替换。每次修改只更新原材到成品的映射。 */
final class ReplacementPanel implements AutoCloseable {
    private final ScenePageContext page;
    private final PanelStyle ui;
    private final ClientRuntime client;
    private final ToolSession session;
    private final EntityPlayer player;
    private final BlueprintSummary card;
    private final Geometry original;
    private final long[] target;
    private final MinecraftSamples samples;
    private final ReplacementMaterials materials;
    private final BlockPicker search;
    private final MaterialViewport viewport;
    private final ArrayDeque<Edit> history = new ArrayDeque<>();
    private final Signal<Boolean> canUndo;
    private SceneVirtualList<Sample, Sample> sources;
    private int width, height;
    private final Signal<List<Sample>> rows;
    private final Signal<Map<Sample, Sample>> changes;
    private final Signal<Sample> current;
    private final SceneEditState name;
    private final Signal<Boolean> loading, busy, before, retry, confirming;
    private final Signal<String> error, previewError;
    private final Signal<Integer> progress;
    private final ModelDelivery delivery;
    private final Consumer<BlueprintIdentity> complete;
    private boolean closed, updated;
    private String suggestion;
    final SceneNode root;

    ReplacementPanel(ScenePageContext page, ClientRuntime client, BlueprintSummary card, long[] target,
        Runnable back, Consumer<BlueprintIdentity> complete, Consumer<UUID> placed) {
        this.page = page;
        this.complete = complete;
        ui = new PanelStyle(page, ToolText::trackedText, ToolMark.LIBRARY, true, client.workbench());
        this.client = client;
        this.card = card;
        this.target = target.clone();
        session = client.session();
        player = Minecraft.getMinecraft().thePlayer;
        ModelCard source = new ModelCard(card);
        original = Geometry.card(source);
        samples = new MinecraftSamples(page.domain(), player, null);
        rows = page.domain().signal(Collections.emptyList());
        changes = page.domain().signal(Collections.emptyMap());
        current = page.domain().signal(null);
        loading = page.domain().signal(true);
        busy = page.domain().signal(false);
        before = page.domain().signal(false);
        retry = page.domain().signal(false);
        confirming = page.domain().signal(false);
        error = page.domain().signal("");
        previewError = page.domain().signal("");
        progress = page.domain().signal(-1);
        suggestion = text("replace_copy", card.name);
        name = new SceneEditState(page.domain(), suggestion);
        delivery = new ModelDelivery(client, this::active, this::failed, placed);
        SceneNode panel = PanelStyle.full(PanelStyle.column()).gap(0);
        ui.surface(panel);
        Runnable dismiss = () -> {
            if (confirming.get()) {
                confirming.set(false);
            } else {
                back.run();
            }
        };
        viewport = new MaterialViewport(page, ui.text, this::pick, before::get);
        materials = new ReplacementMaterials(session, source, Collections.emptyList(), samples);
        canUndo = page.domain().signal(false);
        SceneNode tools = PanelStyle.row(6).size(Size.natural(), Size.natural());
        ui.button(tools, () -> text("graph_undo"), ActionStyle.QUIET,
            SceneCommand.of(() -> canUndo.get() && !readOnly(), this::undo));
        ui.button(tools, () -> text(before.get() ? "replace_after" : "replace_before"), ActionStyle.STANDARD,
            SceneCommand.of(() -> !locked() && !confirming.get() && changed(), () -> before.set(!before.get())));
        ui.titleBar(panel, () -> card.name, () -> text("replace_title") + "  ·  "
            + text("replace_target", target[0], target[1], target[2]), tools, dismiss);
        SceneNode body = ui.inset(PanelStyle.full(PanelStyle.row(panel))).gap(10);
        SceneNode stage = PanelStyle.full(PanelStyle.column()).gap(8);
        body.add(stage);
        SceneNode pane = ui.inset(PanelStyle.full(PanelStyle.column()));
        ui.strong(pane, () -> {
            if (before.get()) return text("replace_browsing");
            Sample sample = current.get();
            return sample == null ? text("replace_to") : text("replace_to_named", samples.compact(sample));
        }, 1.08f);
        search = new BlockPicker(page, ui, samples, pane, this::readOnly);
        search.rows(pane, () -> changes.get().get(current.get()), () -> current.get() != null,
            sample -> text("replace_select_to", samples.label(sample)), this::choose);
        body.add(ui.workspace(pane).bind(NodeBinding.value(() -> {
            int width = PanelStyle.panelWidth(page);
            return Math.min(width * 2 / 5, Math.max(width / 3, PanelStyle.em(page) * 18));
        }, (node, width) -> node.size(Size.fixed(width), Size.fill(1)))));
        SceneNode preview = ui.inset(PanelStyle.full(PanelStyle.column()));
        SceneNode top = ui.bar(preview);
        ui.strong(PanelStyle.cell(top), this::selection, 1);
        ui.button(top, () -> text("replace_remove"), ActionStyle.QUIET, SceneCommand.of(
            () -> !readOnly() && changes.get().containsKey(current.get()), () -> choose(null)));
        SceneNode fit = ui.button(top, () -> text("graph_fit"), ActionStyle.QUIET, SceneCommand.of(
            () -> !locked(), viewport::reset));
        SceneTooltip.attach(page, fit, () -> SceneTooltip.Content.text(text("replace_look")));
        ui.ellipsis(preview, previewError, true);
        GraphPreview.Input input = new GraphPreview.Input(original, new Interpretation[0]);
        preview.add(GraphPreview.create(page, () -> input, session::cardFile, Collections::emptyList, samples,
            previewError::set, client::post, viewport, this::style));
        stage.add(ui.workspace(preview).size(Size.fill(1), Size.fill(3)));
        stage.add(sources());
        footer(panel);
        root = ui.window(panel, dismiss).own(this);
    }

    private GraphPreview.Style style() {
        if (before.get()) return GraphPreview.Style.ORIGINAL;
        Sample source = current.get();
        Sample hover = source == null || readOnly() ? null : search.hover();
        return new GraphPreview.Style(changes.get(), source, hover);
    }

    private String selection() {
        if (before.get()) return text("replace_original_view");
        Sample from = current.get();
        Appearance at = viewport.hover.get();
        if (at != null && !readOnly()) {
            Sample hit = samples.match(at.identity, at.state);
            if (hit != null && hit != from && rows.get().contains(hit)) {
                return text("replace_at", samples.compact(hit), ConstructionText.count(materials.count(hit)));
            }
        }
        if (from == null) return text("replace_no_change");
        Sample to = changes.get().get(from);
        String label = to == null ? samples.compact(from) : text("replace_change", samples.compact(from), samples.compact(to));
        return text("replace_selected", label, ConstructionText.count(materials.count(from)));
    }

    private SceneNode sources() {
        SceneNode pane = ui.inset(PanelStyle.full(PanelStyle.column()));
        SceneNode bar = ui.bar(pane);
        ui.heading(bar, "replace_from");
        SceneNode searchBox = PanelStyle.cell(bar);
        searchBox.bind(NodeBinding.value(() -> rows.get().size() > 12, SceneNode::visible));
        ReadableSignal<String> filter = samples.search(page, searchBox, this::readOnly);
        ReadableSignal<List<Sample>> visible = page.domain().computed(page.scope(), () -> {
            String query = filter.get();
            if (query.isEmpty()) return rows.get();
            List<Sample> result = new ArrayList<>();
            for (Sample sample : rows.get()) {
                if (sample.matches(query)) result.add(sample);
            }
            return result;
        });
        ui.ellipsis(pane, () -> visible.get().isEmpty() && !rows.get().isEmpty()
            ? text("materials_no_match") : "", true);
        sources = SceneVirtualList.create(page, visible, sample -> sample, item -> entry(item.get()), () -> {
            int em = PanelStyle.em(page);
            return new SceneVirtualList.Options().grid(new SceneGrid.Policy(em * 13, 5, 4))
                .estimatedRowHeight(em * 3).overscan(em * 3);
        });
        pane.add(PanelStyle.full(PanelStyle.row(0)).add(sources.node()).add(SceneScrollbar.create(page, sources.node())));
        return ui.workspace(pane).bind(NodeBinding.value(() -> {
            int em = PanelStyle.em(page);
            return Math.min(page.viewportHeight().get() / 4, em * (PanelStyle.shortViewport(page) ? 8 : 10));
        }, (node, height) -> node.size(Size.fill(1), Size.fixed(height))));
    }

    private SceneNode entry(Sample sample) {
        SceneNode item = ModelSamples.sampleRow(page, ui, sample, () -> {
            Sample next = changes.get().get(sample);
            return next == null ? samples.compact(sample) : text("replace_change", samples.compact(sample), samples.compact(next));
        });
        ui.text(item, ConstructionText.count(materials.count(sample)), true);
        ui.check(item, () -> changes.get().containsKey(sample));
        SceneNode owner = PanelStyle.column();
        ui.entry(owner, () -> text("replace_select_from", samples.label(sample)), item, () -> current.get() == sample,
            SceneCommand.of(() -> !readOnly(), () -> select(sample))).size(Size.fill(1), Size.natural());
        return owner;
    }

    private void pick(Appearance material) {
        if (readOnly()) return;
        Sample sample = samples.match(material.identity, material.state);
        if (sample == null || !rows.get().contains(sample)) {
            error.set(text("replace_grouped"));
            return;
        }
        select(sample);
        sources.reveal(sample);
    }

    private void select(Sample sample) {
        error.set("");
        current.set(sample);
    }

    private static final class Edit {
        final Sample source, previous;

        Edit(Sample source, Sample previous) {
            this.source = source;
            this.previous = previous;
        }
    }

    private void choose(Sample to) {
        Sample from = current.get();
        if (readOnly() || from == null) return;
        Sample previous = changes.get().get(from);
        if (to == from) to = null;
        if (previous == to) return;
        if (history.size() >= 128) history.removeFirst();
        history.addLast(new Edit(from, previous));
        canUndo.set(true);
        apply(from, to);
    }

    private void undo() {
        if (readOnly() || history.isEmpty()) return;
        Edit edit = history.removeLast();
        canUndo.set(!history.isEmpty());
        select(edit.source);
        apply(edit.source, edit.previous);
        sources.reveal(edit.source);
    }

    private void apply(Sample from, Sample to) {
        error.set("");
        Map<Sample, Sample> next = new LinkedHashMap<>(changes.get());
        if (to == null) next.remove(from);
        else next.put(from, to);
        changes.set(Collections.unmodifiableMap(next));
        if (!name.snapshot().get().composing && name.text().get().equals(suggestion)) {
            suggestion = next.size() == 1 ? card.name + " · " + samples.compact(next.values().iterator().next())
                : text("replace_copy", card.name);
            name.reset(suggestion);
        }
    }

    private boolean readOnly() {
        return locked() || before.get() || confirming.get();
    }

    private void footer(SceneNode panel) {
        SceneNode footer = ui.footer(panel);
        SceneNode status = ui.bar(footer);
        SceneNode summary = ui.ellipsis(PanelStyle.cell(status), this::summary, false);
        SceneTooltip.attach(page, summary, () -> SceneTooltip.Content.text(details()));
        ui.progress(footer, "model_saving", progress);
        SceneNode row = ui.bar(footer);
        ui.label(row, "replace_name", true)
            .bind(NodeBinding.value(() -> !confirming.get(), SceneNode::visible));
        SceneNode editor = ui.inputEditor(name, this::readOnly, submission -> {
            if (name.accept(submission, submission.text)) {
                confirming.set(false);
                error.set("");
            }
        });
        editor.bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text("replace_name")).build()));
        PanelStyle.cell(row).bind(NodeBinding.value(() -> !confirming.get(), SceneNode::visible))
            .add(ui.fieldBox(editor));
        SceneNode originalName = PanelStyle.cell(row).bind(NodeBinding.value(confirming, SceneNode::visible));
        ui.ellipsis(originalName, () -> card.name, false);
        ui.button(row, () -> text("replace_cancel"), ActionStyle.QUIET,
            SceneCommand.of(confirming, () -> confirming.set(false)))
            .bind(NodeBinding.value(confirming, SceneNode::visible));
        SceneNode copy = ui.button(row, () -> text(retry.get() ? "replace_retry" : "replace_save"), ActionStyle.PRIMARY,
            SceneCommand.of(() -> valid() && fits() && !name.text().get().trim().isEmpty(), () -> publish(true)));
        copy.bind(NodeBinding.value(() -> !confirming.get(), SceneNode::visible));
        SceneTooltip.attach(page, copy, () -> SceneTooltip.Content.text(text(retry.get() ? "replace_retry" : "replace_save_hint")));
        SceneNode save = ui.button(row, () -> text("replace_original"), ActionStyle.STANDARD,
            SceneCommand.of(() -> valid() && !retry.get(), () -> publish(false)));
        save.bind(NodeBinding.value(() -> !confirming.get(), SceneNode::visible));
        ui.button(row, () -> text("replace_confirm"), ActionStyle.DANGER,
            SceneCommand.of(() -> confirming.get() && valid() && !retry.get(), () -> publish(false)))
            .bind(NodeBinding.value(confirming, SceneNode::visible));
        SceneTooltip.attach(page, save, () -> SceneTooltip.Content.text(text("replace_original_hint", card.name)));
    }

    private String details() {
        if (!changed()) return summary();
        StringBuilder list = new StringBuilder(summary());
        changes.get().forEach((from, to) -> {
            if (list.length() > 0) list.append('\n');
            list.append(samples.compact(from)).append(" → ").append(samples.compact(to)).append(" × ")
                .append(ConstructionText.count(materials.count(from)));
        });
        return list.toString();
    }

    private String summary() {
        if (!error.get().isEmpty()) return error.get();
        if (busy.get()) return text(delivery.placing() ? "placing" : "model_saving");
        if (loading.get()) return text("replace_reading");
        if (rows.get().isEmpty()) return text("replace_no_source");
        if (confirming.get()) return text("replace_confirm_hint", card.name, changes.get().size(), count());
        if (before.get()) return text("replace_locked");
        Sample a = current.get();
        Sample b = changes.get().get(a);
        if (a == null) return text("replace_pick_from");
        Sample hover = search.hover();
        if (hover != null && hover != (b == null ? a : b)) {
            return text("replace_hover", samples.compact(a), samples.compact(hover), ConstructionText.count(materials.count(a)));
        }
        if (b == null && changed()) return text("replace_next", changes.get().size(), count(), samples.compact(a));
        if (b == null) return text("replace_pick_to", samples.compact(a), ConstructionText.count(materials.count(a)));
        if (!fits()) return text("replace_bounds");
        if (name.text().get().trim().isEmpty()) return text("replace_need_name");
        long resulting = changes.get().containsKey(b) ? 0 : materials.count(b);
        for (Map.Entry<Sample, Sample> change : changes.get().entrySet()) {
            if (change.getValue() == b) resulting += materials.count(change.getKey());
        }
        String total = ConstructionText.count(resulting);
        if (changes.get().size() > 1) return text("replace_many", changes.get().size(), count(), samples.compact(b), total);
        return text("replace_summary", samples.compact(a), samples.compact(b), count(), samples.compact(b), total);
    }

    private String count() {
        long replaced = 0;
        for (Sample sample : changes.get().keySet()) replaced += materials.count(sample);
        return ConstructionText.count(replaced);
    }

    private boolean fits() {
        return GraphDraft.fits(original.bounds, target, player.worldObj.getHeight());
    }

    private boolean changed() {
        return !changes.get().isEmpty();
    }

    private boolean locked() {
        return closed || loading.get() || busy.get() || retry.get();
    }

    boolean saved() {
        return updated || delivery.placing();
    }

    private boolean active() {
        Minecraft mc = Minecraft.getMinecraft();
        return !closed && mc.thePlayer == player && mc.theWorld == player.worldObj && player.isEntityAlive()
            && client.session() == session && session.ready();
    }

    private boolean valid() {
        return active() && !before.get() && !busy.get() && !loading.get() && changed() && !name.snapshot().get().composing;
    }

    private void publish(boolean copy) {
        if (!valid()) return;
        error.set("");
        if (!copy && !confirming.get()) {
            confirming.set(true);
            return;
        }
        confirming.set(false);
        busy.set(true);
        if (retry.get()) {
            delivery.retryPlacement(target);
            return;
        }
        try {
            List<MaterialEdit.Change> rules = new ArrayList<>();
            changes.get().forEach((from, to) -> rules.add(new MaterialEdit.Change(from.material, to.material)));
            MaterialEdit change = new MaterialEdit(card, rules, copy ? name.text().get().trim() : null);
            if (copy) {
                delivery.place(change, Destination.LIBRARY, target);
            } else {
                delivery.save(change, id -> {
                    updated = true;
                    complete.accept(id);
                });
            }
        } catch (IllegalArgumentException invalid) {
            failed(invalid.getMessage());
        }
    }

    private void failed(String reason) {
        retry.set(delivery.placing());
        error.set(reason == null ? text("graph_preview_failed") : reason);
        progress.set(-1);
        busy.set(false);
    }

    void poll() {
        if (!active()) return;
        if (busy.get()) progress.set(delivery.progress());
        if (loading.get()) {
            if (!materials.poll()) return;
            List<Sample> found = materials.sources();
            if (materials.problem() != null) error.set(materials.problem());
            rows.set(found);
            if (found.size() == 1) current.set(found.get(0));
            loading.set(false);
        }
        search.poll();
        viewport.poll();
        if (width != page.viewportWidth().get() || height != page.viewportHeight().get()) {
            width = page.viewportWidth().get();
            height = page.viewportHeight().get();
            if (current.get() != null) sources.reveal(current.get());
        }
    }

    private static String text(String key, Object... args) {
        return ToolText.trackedText(key, args);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        materials.close();
        delivery.close();
    }
}
