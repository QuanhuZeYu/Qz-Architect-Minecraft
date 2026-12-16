package club.heiqi.qz_architect.client.ui;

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
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.MaterialEdit;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.LocalCards.Destination;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 使用者按原图建材改成品。每个原料最多有一个去向，勾选另一行不会清掉已有替换。 */
final class ReplacementPanel implements AutoCloseable {
    private final ScenePageContext page;
    private final PanelStyle ui;
    private final ClientRuntime client;
    private final ToolSession session;
    private final EntityPlayer player;
    private final BlueprintSummary card;
    private final Geometry original;
    private final long[] target;
    private final ModelSamples samples;
    private final ReplacementMaterials materials;
    private final BlockPicker search;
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
        ui = new PanelStyle(page, ToolText::trackedText, ToolMark.LIBRARY, true);
        this.client = client;
        this.card = card;
        this.target = target.clone();
        session = client.session();
        player = Minecraft.getMinecraft().thePlayer;
        ModelCard source = new ModelCard(card);
        original = Geometry.card(source);
        samples = new ModelSamples(page.domain(), player, null);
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
        ui.titleBar(panel, () -> text("replace_title"),
            () -> card.name + "  ·  " + text("replace_target", target[0], target[1], target[2]), null, dismiss);
        SceneNode body = ui.inset(PanelStyle.full(PanelStyle.row(panel))).gap(12);
        body.bind(NodeBinding.value(() -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 47
            ? SceneNode.Axis.COLUMN : SceneNode.Axis.ROW, SceneNode::axis));
        SceneNode choices = PanelStyle.row(12).size(Size.fill(3), Size.fill(3));
        body.add(choices);
        choices.add(sources());
        SceneNode pane = ui.inset(PanelStyle.full(PanelStyle.column()));
        ui.heading(pane, "replace_to");
        search = new BlockPicker(page, ui, samples, pane, () -> locked() || current.get() == null);
        SceneNode results = ui.scrollContent(pane).gap(4);
        search.rows(results, () -> changes.get().get(current.get()), samples::label,
            sample -> text("replace_select_to", samples.label(sample)), this::choose);
        choices.add(ui.workspace(pane).size(Size.fill(1), Size.fill(1)));
        body.add(preview());
        footer(panel);
        root = ui.window(panel, dismiss).own(this);
        materials = new ReplacementMaterials(session, source, Collections.emptyList(), samples);
    }

    private SceneNode sources() {
        SceneNode pane = ui.inset(PanelStyle.full(PanelStyle.column()));
        ui.heading(pane, "replace_from");
        SceneNode searchBox = PanelStyle.column();
        pane.add(searchBox.bind(NodeBinding.value(() -> rows.get().size() > 10, SceneNode::visible)));
        ReadableSignal<String> filter = ModelSamples.search(page, searchBox, this::locked);
        ui.ellipsis(pane, () -> rows.get().size() > 10 ? "" : text("replace_from_hint"), true);
        SceneNode list = ui.scrollContent(pane).gap(4);
        ui.text(list, () -> {
            if (loading.get()) return text("replace_reading");
            if (rows.get().isEmpty()) return error.get().isEmpty() ? text("replace_no_source") : "";
            if (filter.get().isEmpty()) return "";
            for (Sample sample : rows.get()) {
                if (sample.matches(filter.get())) return "";
            }
            return text("materials_no_match");
        }, true);
        list.add(PanelStyle.column().gap(4).bind(NodeBinding.repeat(rows, item -> item, item -> entry(item.get(), filter))));
        return ui.workspace(pane).size(Size.fill(1), Size.fill(1));
    }

    private SceneNode entry(Sample sample, ReadableSignal<String> filter) {
        SceneNode item = ModelSamples.sampleRow(page, ui, sample, () -> {
            Sample next = changes.get().get(sample);
            return next == null ? samples.label(sample) : samples.label(sample) + " → " + samples.label(next);
        });
        ui.text(item, ConstructionText.count(materials.count(sample)), true);
        ui.check(item, () -> changes.get().containsKey(sample));
        SceneNode owner = PanelStyle.column();
        ui.entry(owner, () -> text("replace_select_from", samples.label(sample)), item, () -> current.get() == sample,
            SceneCommand.of(() -> !locked(), () -> {
                if (current.get() != sample) search.clear();
                current.set(sample);
                error.set("");
                confirming.set(false);
            })).size(Size.fill(1), Size.natural());
        return owner.bind(NodeBinding.value(() -> sample.matches(filter.get()), SceneNode::visible));
    }

    private void choose(Sample to) {
        Sample from = current.get();
        if (locked() || from == null) return;
        confirming.set(false);
        if (from == to) {
            error.set(text(changes.get().containsKey(from) ? "replace_unchanged" : "replace_same"));
            return;
        }
        error.set("");
        before.set(false);
        Map<Sample, Sample> next = new LinkedHashMap<>(changes.get());
        if (to == null) {
            next.remove(from);
            current.set(next.isEmpty() ? null : next.keySet().iterator().next());
            search.clear();
        } else {
            next.put(from, to);
        }
        changes.set(Collections.unmodifiableMap(next));
        if (!name.snapshot().get().composing && name.text().get().equals(suggestion)) {
            suggestion = next.size() == 1 ? card.name + " · " + next.values().iterator().next().name()
                : text("replace_copy", card.name);
            name.reset(suggestion);
        }
    }

    private SceneNode preview() {
        SceneNode pane = ui.inset(PanelStyle.full(PanelStyle.column()));
        SceneNode modes = ui.tabs(pane);
        ui.choice(modes, () -> text("replace_before"), () -> !changed() || before.get(),
            SceneCommand.of(this::changed, () -> compare(true)));
        ui.choice(modes, () -> text("replace_after"), () -> changed() && !before.get(),
            SceneCommand.of(this::changed, () -> compare(false)));
        ui.ellipsis(pane, previewError, true);
        pane.add(GraphPreview.create(page, () -> original, session, Collections::emptyList, samples,
            previewError::set, client::post, () -> before.get() ? Collections.emptyMap() : changes.get()));
        return ui.workspace(pane).size(Size.fill(2), Size.fill(2));
    }

    private void compare(boolean original) {
        confirming.set(false);
        before.set(original);
    }

    private void footer(SceneNode panel) {
        SceneNode footer = ui.footer(panel);
        SceneNode status = ui.bar(footer);
        SceneNode summary = ui.ellipsis(PanelStyle.cell(status), this::summary, false);
        SceneTooltip.attach(page, summary, () -> SceneTooltip.Content.text(details()));
        ui.button(status, () -> text("replace_remove"), ActionStyle.QUIET, SceneCommand.of(
            () -> !locked() && changes.get().containsKey(current.get()), () -> choose(null)));
        ui.progress(footer, "model_saving", progress);
        SceneNode row = ui.bar(footer);
        ui.label(row, "replace_name", true)
            .bind(NodeBinding.value(() -> !confirming.get(), SceneNode::visible));
        SceneNode editor = ui.inputEditor(name, this::locked, submission -> {
            if (name.accept(submission, submission.text)) {
                confirming.set(false);
                error.set("");
            }
        });
        editor.bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text("replace_name")).build()));
        PanelStyle.cell(row).bind(NodeBinding.value(() -> !confirming.get(), SceneNode::visible))
            .add(ui.fieldBox(editor));
        SceneNode originalName = PanelStyle.cell(row).bind(NodeBinding.value(confirming, SceneNode::visible));
        ui.ellipsis(originalName, () -> text("replace_before") + "  ·  " + card.name, false);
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
            list.append(samples.label(from)).append(" → ").append(samples.label(to)).append(" × ")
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
        Sample a = current.get();
        Sample b = changes.get().get(a);
        if (a == null) return text("replace_pick_from");
        if (b == null && changed()) return text("replace_next", changes.get().size(), count(), samples.label(a));
        if (b == null) return text("replace_pick_to", samples.label(a), ConstructionText.count(materials.count(a)));
        if (!fits()) return text("replace_bounds");
        if (name.text().get().trim().isEmpty()) return text("replace_need_name");
        long resulting = changes.get().containsKey(b) ? 0 : materials.count(b);
        for (Map.Entry<Sample, Sample> change : changes.get().entrySet()) {
            if (change.getValue() == b) resulting += materials.count(change.getKey());
        }
        String total = ConstructionText.count(resulting);
        if (changes.get().size() > 1) return text("replace_many", changes.get().size(), count(), samples.label(b), total);
        return text("replace_summary", samples.label(a), samples.label(b), count(), samples.label(b), total);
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
        return active() && !busy.get() && !loading.get() && changed() && !name.snapshot().get().composing;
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
