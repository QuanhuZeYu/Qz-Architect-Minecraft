package club.heiqi.qz_architect.client.ui;

import java.util.EnumMap;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 主库和节点选卡共用筛选语义；每个入口独立保存各分类的检索和收藏条件。 */
final class LibraryFilters {
    private final ScenePageContext page;
    private final EnumMap<BlueprintKind, String> queries = new EnumMap<>(BlueprintKind.class);
    private final EnumMap<BlueprintKind, Boolean> favorites = new EnumMap<>(BlueprintKind.class);
    private final Runnable restart;
    private final Signal<BlueprintKind> kind;
    private final Signal<Boolean> favoritesOnly;
    final SceneEditState search;

    LibraryFilters(ScenePageContext page, Runnable restart) {
        this.page = page;
        this.restart = restart;
        kind = page.domain().signal(BlueprintKind.REGULAR);
        favoritesOnly = page.domain().signal(false);
        search = new SceneEditState(page.domain(), "");
    }

    SceneNode add(SceneNode list, PanelStyle ui, ReadableSignal<Boolean> interactive, ReadableSignal<Boolean> enabled,
        ReadableSignal<Boolean> inline) {
        SceneNode tools = PanelStyle.row(list).bind(NodeBinding.value(() -> inline.get()
            ? SceneNode.Axis.ROW : SceneNode.Axis.COLUMN, SceneNode::axis));
        SceneNode kinds = ui.tabs(tools);
        ui.choice(kinds, () -> ToolText.trackedText("library_regular"), () -> kind.get() == BlueprintKind.REGULAR,
            SceneCommand.of(interactive::get, () -> choose(BlueprintKind.REGULAR)));
        ui.choice(kinds, () -> ToolText.trackedText("library_geometry"), () -> kind.get() == BlueprintKind.GEOMETRY,
            SceneCommand.of(interactive::get, () -> choose(BlueprintKind.GEOMETRY)));
        SceneSearchField.View field = SceneSearchField.create(page, search, page.theme(), submission -> {
            if (search.accept(submission, submission.text)) restart.run();
        }, SceneTextField.SubmitPolicy.INPUT, () -> ToolText.trackedText("search"),
            () -> ToolText.trackedText("search_clear"), () -> {
                search.reset("");
                restart.run();
            });
        field.editor.bind(NodeBinding.semantics(() -> SceneSemantics.builder()
            .name(ToolText.trackedText("search")).build()));
        field.node.size(Size.fill(1), Size.natural()).bind(NodeBinding.value(enabled, SceneNode::enabled));
        SceneTooltip.attach(page, field.node, () -> SceneTooltip.Content.text(ToolText.trackedText("library_search_hint")));
        // 分类可以独占一行，搜索与筛选只在连最小搜索宽度也放不下时才分行。
        SceneNode scope = SceneLayouts.wrap(8).size(Size.natural(), Size.natural());
        tools.add(SceneLayouts.split(field.node, scope, () -> new SceneLayouts.SplitOptions(PanelStyle.em(page) * 10, 8)));
        SceneNode filter = ui.tabs(scope);
        ui.choice(filter, () -> ToolText.trackedText("library_all"), () -> !favoritesOnly.get(),
            SceneCommand.of(interactive::get, () -> filter(false)));
        ui.choice(filter, () -> ToolText.trackedText("library_only_favorites"), favoritesOnly,
            SceneCommand.of(interactive::get, () -> filter(true)));
        return scope;
    }

    void empty(SceneNode parent, PanelStyle ui, ReadableSignal<Boolean> show, ReadableSignal<Boolean> interactive) {
        SceneNode section = PanelStyle.column();
        parent.add(section.bind(NodeBinding.value(show, SceneNode::visible)));
        SceneNode empty = ui.card(section);
        ui.strong(empty, () -> ToolText.trackedText(filtered() ? "library_no_results" : "empty"), 1.05f);
        ui.text(empty, this::emptyHint, true);
        ui.button(ui.actions(empty), () -> ToolText.trackedText("library_clear_filters"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> interactive.get() && filtered(), this::clear))
            .bind(NodeBinding.value(this::filtered, SceneNode::visible));
    }

    private boolean filtered() {
        return favoritesOnly.get() || !search.text().get().isEmpty();
    }

    private String emptyHint() {
        if (filtered()) return ToolText.trackedText("library_no_results_hint");
        return ToolText.trackedText(kind.get() == BlueprintKind.GEOMETRY ? "library_geometry_hint" : "library_empty_hint");
    }

    private void clear() {
        search.reset("");
        favoritesOnly.set(false);
        restart.run();
    }

    private void choose(BlueprintKind next) {
        if (kind.get() == next) return;
        queries.put(kind.get(), search.text().get());
        favorites.put(kind.get(), favoritesOnly.get());
        kind.set(next);
        search.reset(queries.getOrDefault(next, ""));
        favoritesOnly.set(favorites.getOrDefault(next, false));
        restart.run();
    }

    private void filter(boolean value) {
        if (favoritesOnly.get() == value) return;
        favoritesOnly.set(value);
        restart.run();
    }

    ToolSession.Query request(ToolSession session, UUID cursor, Consumer<ToolSession.Outcome<ToolSession.LibraryPage>> reply) {
        return session.library(search.text().get(), favoritesOnly.get(), kind.get(), cursor, reply);
    }

    static void legacy(SceneNode parent, PanelStyle ui, ReadableSignal<BlueprintSummary> card) {
        ui.text(parent, () -> {
            BlueprintSummary summary = card.get();
            if (summary == null || summary.kind != BlueprintKind.GEOMETRY || summary.editable()) return "";
            return ToolText.trackedText("library_legacy_geometry");
        }, true);
    }
}
