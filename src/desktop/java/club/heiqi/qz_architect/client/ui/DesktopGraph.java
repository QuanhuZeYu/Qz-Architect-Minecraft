package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneFilePicker;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.input.SceneKey;
import club.heiqi.uilib.ui.scene.input.SceneShortcut;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.localization.LocalizationBinding;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 一个窗口持有一份可返回的本地草稿。只引用用户明确选中的蓝图和已打开的模型包。 */
final class DesktopGraph implements GraphPort {
    private record Saved(ModelGraph graph, String title) {}
    private record Request(boolean exit, Runnable proceed) {}

    private final ScenePageContext page;
    private final PanelStyle ui;
    private final Path directory;
    private final Signal<List<SceneNode>> picker;
    private final Signal<Saved> saved;
    private final Signal<Request> pending;
    private final Map<BlueprintIdentity, Path> cards = new ConcurrentHashMap<>();
    private Path browse;
    private volatile boolean closed;
    final SceneNode root;
    final GraphWorkspace editor;

    DesktopGraph(ScenePageContext page, PanelText text, LocalizationBinding labels, Path directory,
        ContentSemantics semantics, WorkbenchPreferences preferences, Runnable home) {
        this.page = page;
        this.directory = directory;
        browse = directory;
        picker = page.domain().signal(Collections.emptyList());
        ui = new PanelStyle(page, text, ToolMark.MODEL, false, preferences);
        ModelParameters parameters = new ModelParameters(page.domain(), new long[3], text);
        ModelSamples samples = new DesktopSamples(page, text, labels, semantics);
        ModelGraph initial = GraphValues.preset(GraphPresets.from(parameters), samples);
        GraphDraft draft = new GraphDraft(page.domain(), initial, parameters.name(), parameters);
        saved = page.domain().signal(new Saved(initial, parameters.name()));
        pending = page.domain().signal(null);
        SceneNode panel = PanelStyle.full(PanelStyle.column());
        ui.surface(panel);
        ui.titleBar(panel, () -> text.text("graph_editor"), () -> title(draft), null, home);
        editor = new GraphWorkspace(page, ui, this, draft, parameters, samples, page.domain().signal(false),
            page.domain().signal(""), panel);
        root = PanelStyle.full(SceneLayouts.overlay())
            .bind(NodeBinding.shortcuts(SceneShortcut.Scope.PAGE,
                SceneShortcut.primary(SceneKey.O, editor.command(() -> choose("qzmodel", editor.inspector::open))),
                SceneShortcut.primary(SceneKey.S, editor.command(() -> editor.inspector.save(true)))))
            .add(ui.window(panel, home))
            .add(SceneLayouts.overlay().bind(NodeBinding.ownedChildren(picker)))
            .add(saveDialog());
        // 关闭或更换文档先等写盘结果。失败保留草稿与原请求，成功后只执行一次。
        page.domain().effect(page.scope(), () -> {
            if (pending.get() != null && !needsAttention()) proceed();
        });
        page.own(() -> closed = true);
    }

    @Override
    public void checkpoint(ModelGraph graph, String title) {
        saved.set(new Saved(graph, title));
    }

    private String title(GraphDraft draft) {
        String title = draft.name.text().get().trim();
        return changed(draft) ? title + " *" : title;
    }

    private boolean changed(GraphDraft draft) {
        Saved previous = saved.get();
        return previous.graph() != draft.graph.get() || !previous.title().equals(draft.name.text().get().trim());
    }

    boolean needsAttention() {
        return editor.busy.get() || changed(editor.draft);
    }

    void requestClose(Runnable complete) {
        request(new Request(true, complete));
    }

    @Override
    public void requestOpen(Runnable open) {
        request(new Request(false, open));
    }

    private void request(Request next) {
        if (pending.get() != null) return;
        if (!needsAttention()) {
            next.proceed().run();
            return;
        }
        picker.set(Collections.emptyList());
        if (!editor.busy.get()) editor.feedback.set("");
        pending.set(next);
    }

    private void proceed() {
        Request next = pending.get();
        if (next == null) return;
        pending.set(null);
        next.proceed().run();
    }

    private boolean exiting() {
        return pending.get() != null && pending.get().exit();
    }

    private SceneNode saveDialog() {
        Runnable cancel = () -> pending.set(null);
        SceneNode header = PanelStyle.column();
        ui.heading(header, "desktop_unsaved");
        SceneNode body = PanelStyle.full(PanelStyle.column());
        ui.text(body, () -> editor.text(exiting() ? "desktop_unsaved_hint" : "desktop_open_hint",
            editor.draft.name.text().get().trim()), false);
        ui.text(body, editor.feedback, true);
        SceneNode footer = PanelStyle.column();
        SceneNode actions = ui.actions(footer);
        SceneNode keep = ui.button(actions, () -> editor.text("desktop_continue"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> true, cancel));
        ui.button(actions, () -> editor.text(exiting() ? "desktop_discard" : "desktop_discard_open"),
            PanelStyle.ActionStyle.DANGER, SceneCommand.of(() -> pending.get() != null, this::proceed));
        ui.button(actions, () -> editor.text(exiting() ? "desktop_save_exit" : "desktop_save_open"), PanelStyle.ActionStyle.PRIMARY,
            editor.command(() -> editor.tasks.save(true, file -> {})));
        return SceneDialog.create(page, page.theme(), () -> pending.get() != null && !editor.busy.get(),
            () -> new SceneDialog.Options(editor.text("desktop_unsaved"), PanelStyle.em(page) * 38,
                PanelStyle.em(page) * 14), new SceneDialog.Content(header, body, footer, keep, cancel));
    }

    @Override
    public Path models() {
        return directory;
    }

    @Override
    public boolean ready() {
        return !closed;
    }

    @Override
    public void post(Runnable action) {
        if (closed) return;
        page.domain().enqueue(() -> {
            if (!closed) action.run();
        });
    }

    @Override
    public Path cardFile(BlueprintIdentity identity) {
        return cards.get(identity);
    }

    @Override
    public void chooseCard(Consumer<ModelCard> chosen) {
        choose("png", path -> editor.tasks.card(path, card -> {
            cards.put(card.identity, path);
            chosen.accept(card);
        }));
    }

    @Override
    public void fileActions(SceneNode parent, Consumer<Path> open, Consumer<Path> insert) {
        SceneNode path = ui.ellipsis(parent, directory::toString, true);
        SceneTooltip.attach(page, path, () -> SceneTooltip.Content.text(directory.toString()));
        SceneNode actions = ui.actions(parent);
        editor.button(actions, "desktop_open", () -> choose("qzmodel", open));
        editor.button(actions, "desktop_insert", () -> choose("qzmodel", insert));
    }

    private void choose(String extension, Consumer<Path> chosen) {
        SceneFilePicker.Options options = new SceneFilePicker.Options().filter("*." + extension, extension)
            .clearText(() -> editor.text("search_clear"))
            .paginationText(() -> editor.text("graph_prev"), () -> editor.text("graph_next"));
        Runnable dismiss = () -> picker.set(Collections.emptyList());
        SceneNode dialog = SceneFilePicker.create(page, browse, options, path -> {
            dismiss.run();
            browse = path.getParent();
            chosen.accept(path);
        }, dismiss);
        picker.set(Collections.singletonList(dialog));
    }
}
