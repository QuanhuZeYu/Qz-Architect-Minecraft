package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ModelSurvey;
import club.heiqi.qz_architect.client.ModelSurvey.PathEdit;
import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.qz_architect.core.model.ModelFiles;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.qz_architect.core.model.ModelReplacements;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.model.ModelSite;
import club.heiqi.qz_architect.core.model.PavingPattern;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

import static club.heiqi.qz_architect.client.ui.GraphWorkspace.text;

/** 属性和公开参数编辑相同的端口。切换选择时替换侧栏，连续输入不重建编辑控件。 */
final class GraphInspector {
    private final GraphWorkspace editor;
    private final PanelStyle ui;
    private final ScenePageContext page;
    private final GraphDraft draft;

    GraphInspector(GraphWorkspace editor) {
        this.editor = editor;
        ui = editor.ui;
        page = editor.page;
        draft = editor.draft;
    }

    private SceneNode panel(ReadableSignal<String> title, boolean back) {
        SceneNode container = PanelStyle.full(PanelStyle.column());
        if (!back && !draft.parameters) {
            container.gap(0);
            editor.variables.toolbar(container);
        }
        SceneNode content = ui.scroll(container);
        if (!back) editor.variables.panel(content, !draft.parameters);
        if (title != null) {
            SceneNode heading = ui.bar(content);
            ui.strong(PanelStyle.cell(heading), title, 1.05f);
            if (back) editor.button(heading, "graph_back", editor::showSelection);
            else if (!draft.parameters && draft.selection.get().size() > 1) grouping(heading);
            ui.separator(content);
        }
        editor.show(container);
        return content;
    }

    private SceneNode panel(String title) {
        return panel(() -> text(title), true);
    }

    private void grouping(SceneNode heading) {
        Integer output = editor.groupOutput();
        if (output == null) {
            ui.label(heading, "graph_multi_output", true);
            return;
        }
        Node exit = draft.graph.get().node(output);
        SceneNode action = ui.button(heading, () -> text("graph_pack", output), ActionStyle.STANDARD,
            editor.command(() -> editor.pack(output)));
        SceneTooltip.attach(page, action, () -> SceneTooltip.Content.text(text("graph_exit", editor.title(exit))));
    }

    void inspect(Node node) {
        int id = node.id;
        SceneNode root = panel(() -> "#" + id + "   " + editor.title(node), false);
        if (node.op == ModelOp.BLUEPRINT) card(root, node);
        if (ModelSite.input(node.op) || node.op == ModelOp.OUTPUT || node.group != null) binding(root);
        if (node.op == ModelOp.PATH || node.op == ModelOp.SITE_POINTS) path(root);
        else if (ModelSite.input(node.op)) corner(root);
        if (node.op == ModelOp.SURFACE || node.op == ModelOp.DRAPE) terrain(root);
        if (node.op == ModelOp.OUTPUT) ui.label(root, "graph_output_hint", true);
        // 首屏优先展示建材输入，尺寸仍沿用原有节点定义顺序。
        for (Socket socket : node.sockets()) {
            if (socket.kind == ModelOp.Kind.MATERIAL) port(root, node, socket, () -> editor.port(node, socket), false);
        }
        for (Socket socket : node.sockets()) {
            if (socket.kind != ModelOp.Kind.MATERIAL) port(root, node, socket, () -> editor.port(node, socket), false);
        }
        if (node.op == ModelOp.REPLACE) {
            SceneNode rules = ui.actions(root);
            int count = ModelReplacements.count(node);
            if (count < ModelRecipe.MAX_SLOTS) editor.button(rules, "material_add_pair", () -> resize(id, count + 1));
            if (count > 1) editor.button(rules, "material_remove_pair", () -> resize(id, count - 1));
            ui.label(root, "material_rules_hint", true);
        }
        SceneNode actions = ui.actions(root);
        if (node.kind() == ModelOp.Kind.GEOMETRY && node.id != draft.graph.get().output) {
            editor.button(actions, "graph_output", () -> {
                draft.change(draft.graph.get().output(id), id);
                editor.showSelection();
            });
        }
        if (node.id != draft.graph.get().output) {
            ui.button(actions, () -> text("graph_delete"), ActionStyle.DANGER, editor.command(() -> {
                ModelGraph next = draft.graph.get().without(id);
                draft.change(next, next.output);
                editor.showSelection();
            }));
        }
        if (!node.sockets().isEmpty() && !node.op.readsVariable()) editor.button(actions, "graph_links", () -> links(node));
        if (node.group != null) editor.button(actions, "graph_unpack", () -> editor.unpack(id));
        if (node.op.readsVariable()) return;
        SceneEditState name = new SceneEditState(page.domain(), node.name);
        field(root, name, () -> text("graph_alias"), value -> {
            Node current = draft.graph.get().node(id);
            if (!current.name.equals(value)) draft.edit(current.name(value), name);
        });
    }

    private void resize(int id, int count) {
        ModelGraph changed = ModelReplacements.resize(draft.graph.get(), id, count);
        draft.change(GraphValues.defaults(changed, editor.samples, id), id);
        editor.showSelection();
    }

    private String variableLabel(Node definition) {
        for (Node node : draft.graph.get().variables) {
            if (node.id == definition.id) return editor.title(node);
        }
        return GraphWorkspace.nodeTitle(definition);
    }

    private void field(SceneNode root, SceneEditState state, ReadableSignal<String> label, Consumer<String> update) {
        root.add(ui.field(state, () -> new SceneField.Labels(label.get(), "", PanelStyle.error(state)), editor.busy,
            submission(state, update)));
    }

    private Consumer<SceneEditState.Submission> submission(SceneEditState state, Consumer<String> update) {
        return submission -> {
            if (state.accept(submission, submission.text)) {
                editor.feedback.set("");
                update.accept(submission.text);
                if (submission.complete) draft.endEdit(state);
            }
        };
    }

    private void card(SceneNode parent, Node node) {
        ui.ellipsis(parent, () -> node.card == null ? text("graph_unset") : node.card.name, true);
        if (node.card != null) ui.label(parent, "size", true, node.card.sizeX, node.card.sizeY, node.card.sizeZ);
        ui.button(ui.actions(parent), () -> text("graph_card"), ActionStyle.PRIMARY, editor.command(() -> {
            editor.show(GraphCardPicker.create(page, ui, editor.client, editor.client.session(), chosen -> {
                ModelGraph graph = draft.graph.get();
                draft.change(graph.with(graph.node(node.id).card(chosen)), node.id);
                editor.showSelection();
            }, editor::showSelection));
        }));
    }

    private void port(SceneNode parent, Node node, Socket socket, ReadableSignal<String> title, boolean simple) {
        String key = socket.key;
        Integer source = node.inputs.get(key);
        String initial = node.value(key);
        SceneNode eye = simple || node.op.readsVariable() ? null : exposure(node.id, key, title);
        SceneNode group = PanelStyle.column();
        parent.add(group);
        SceneNode row = SceneAppearance.row(8);
        SceneNode cell = PanelStyle.cell(row);
        ModelGraph owner = draft.graph.get();
        Node connected = source == null ? null : owner.node(source);
        if (socket.kind == ModelOp.Kind.MATERIAL && (connected == null || connected.op == ModelOp.BLOCK_VALUE)
            && !node.op.readsVariable()) {
            group.add(row);
            ui.ellipsis(cell, title, true);
            ModelSamples.Sample current = connected == null ? editor.samples.fixed(initial) : editor.samples.current(connected);
            editor.variables.block(group, PanelStyle.cell(row, 2), title, current,
                sample -> draft.change(draft.graph.get().block(node.id, key, sample.binding()), node.id));
        } else if (connected != null && connected.op.variable()) {
            group.add(row);
            ui.ellipsis(cell, () -> {
                if (node.op.readsVariable()) return editor.portValue(node, socket);
                String variable = variableLabel(connected);
                return variable.equals(title.get()) ? variable : title.get() + "  ← " + variable;
            }, true);
            if (!node.op.readsVariable()) linkButton(row, title, node, socket, true);
        } else if (source != null || initial == null) {
            group.add(row);
            ui.ellipsis(cell, () -> title.get() + (source == null ? "  —" : "  ← #" + source), true);
            linkButton(row, title, node, socket, source != null);
        } else if (key.equals("curve")) {
            group.add(SceneField.create(page, page.theme(), () -> new SceneField.Labels(title.get(), "", ""), row));
            PathControls.add(ui, group, cell, editor.busy,
                () -> PathControls.form(draft.graph.get().node(node.id).value(key)),
                form -> {
                    ModelGraph graph = draft.graph.get();
                    Node path = graph.node(node.id).value(key, Integer.toString(form.ordinal()));
                    draft.change(graph.with(path), node.id);
                });
        } else if (socket.kind == ModelOp.Kind.BOOLEAN) {
            group.add(row);
            ReadableSignal<Boolean> enabled = () -> "1".equals(draft.graph.get().node(node.id).value(key));
            ui.toggle(cell, title, enabled, editor.busy, value -> {
                if (value.equals(enabled.get())) {
                    return;
                }
                ModelGraph graph = draft.graph.get();
                draft.change(graph.with(graph.node(node.id).value(key, value ? "1" : "0")), node.id);
            });
        } else if (key.equals("pattern") || key.equals("anchor")) {
            group.add(SceneField.create(page, page.theme(), () -> new SceneField.Labels(title.get(), "", ""), row));
            ui.button(cell, () -> choice(key, initial), ActionStyle.STANDARD, editor.command(() -> options(node, socket)))
                .size(Size.fill(1), Size.natural());
        } else {
            SceneEditState value = new SceneEditState(page.domain(), initial);
            SceneNode input = ui.inputEditor(value, editor.busy, submission(value, inputText -> {
                Node current = draft.graph.get().node(node.id);
                String next = inputText.trim();
                if (!current.value(key).equals(next)) draft.edit(current.value(key, next), value);
            }));
            // 标题和错误留给字段；图标只与输入框共用中线，窄窗也不拆行。
            cell.add(ui.numberBox(input, value, title, editor.busy, candidate -> candidate, (next, phase) ->
                draft.adjust(phase, () -> {
                    ModelGraph graph = draft.graph.get();
                    return graph.with(graph.node(node.id).value(key, next));
                })));
            group.add(SceneField.create(page, page.theme(),
                () -> new SceneField.Labels(title.get(), "", PanelStyle.error(value)),
                new SceneField.Content(row, input, null)));
        }
        if (eye != null) {
            row.add(eye);
        }
    }

    private void linkButton(SceneNode row, ReadableSignal<String> title, Node node, Socket socket, boolean linked) {
        String action = linked ? "graph_cut" : "graph_link";
        SceneNode button = ui.button(row, () -> text(action), ActionStyle.STANDARD, editor.command(() -> {
            if (linked) editor.disconnect(node.id, socket.key);
            else choose(node, socket);
        }));
        button.bind(NodeBinding.semantics(() -> SceneSemantics.builder()
            .name(text(action) + " · " + title.get()).build()));
    }

    private SceneNode exposure(int id, String key, ReadableSignal<String> title) {
        ReadableSignal<Boolean> exposed = () -> draft.graph.get().exposed(id, key);
        ReadableSignal<String> name = () -> text(exposed.get() ? "graph_unpin" : "graph_pin") + " · " + title.get();
        // 只切换公开状态，不替换侧栏，保留滚动位置和键盘焦点。
        return VisibilityButton.create(page, exposed, name, editor.command(() -> {
            draft.change(draft.graph.get().toggle(new Pin(id, key, key)), id);
        }));
    }

    static String choice(String key, String value) {
        if ("pattern".equals(key)) {
            for (PavingPattern option : PavingPattern.values()) {
                if (value.equals(Integer.toString(option.ordinal()))) return ModelParameters.patternName(option);
            }
        } else if ("anchor".equals(key)) {
            for (ModelParameters.Anchor option : ModelParameters.Anchor.values()) {
                if (value.equals(Integer.toString(option.ordinal()))) return option.label();
            }
        }
        return value;
    }

    private void options(Node node, Socket socket) {
        String key = socket.key;
        SceneNode options = panel(() -> editor.port(node, socket), true);
        int count = key.equals("pattern") ? PavingPattern.values().length : ModelParameters.Anchor.values().length;
        for (int i = 0; i < count; i++) {
            String value = Integer.toString(i);
            ui.button(options, () -> choice(key, value), ActionStyle.STANDARD, editor.command(() -> {
                draft.change(draft.graph.get().with(draft.graph.get().node(node.id).value(key, value)), node.id);
                editor.showSelection();
            }));
        }
    }

    private void links(Node target) {
        SceneNode options = panel("graph_link");
        for (Socket socket : target.sockets()) {
            ui.button(options, () -> editor.port(target, socket), ActionStyle.STANDARD,
                editor.command(() -> choose(target, socket)));
        }
        ui.label(options, "graph_link_hint", true);
    }

    private void choose(Node target, Socket socket) {
        SceneNode root = panel(() -> editor.port(target, socket), true);
        ui.label(root, "graph_choose_source", true);
        for (Node source : draft.graph.get().nodes) {
            if (source.id == target.id || source.kind() != socket.kind || source.op == ModelOp.BLOCK_VALUE) continue;
            ui.button(root, () -> "#" + source.id + "   " + editor.title(source), ActionStyle.STANDARD,
                editor.command(() -> editor.connect(source.id, target.id, socket.key)));
        }
    }

    void parameters() {
        ModelGraph graph = draft.graph.get();
        ModelSite site = graph.site();
        boolean inputs = site.supported() || graph.nodes.stream().anyMatch(node -> node.op == ModelOp.BLUEPRINT)
            || graph.exposed.stream().anyMatch(pin -> editable(graph, pin));
        boolean empty = graph.activeVariables.isEmpty() && !inputs;
        SceneNode root = panel(inputs || empty ? () -> text("graph_parameters") : null, false);
        binding(root);
        if (site.path || site.points) path(root);
        if (site.usesEndpoints()) corner(root);
        if (site.surface) terrain(root);
        for (Node node : graph.nodes) {
            if (node.op == ModelOp.BLUEPRINT) card(root, node);
        }
        if (empty) {
            ui.label(root, "graph_empty_parameters", true);
        }
        for (Pin pin : graph.exposed) {
            if (!editable(graph, pin)) continue;
            Node node = graph.node(pin.node);
            port(root, node, node.socket(pin.port),
                () -> editor.title(node) + " · " + editor.pinLabel(graph, pin), true);
        }
    }

    private static boolean editable(ModelGraph graph, Pin pin) {
        Integer source = graph.node(pin.node).inputs.get(pin.port);
        return source == null || graph.node(source).op == ModelOp.BLOCK_VALUE;
    }

    void site() {
        SceneNode root = panel("graph_site");
        long[] start = editor.site.start;
        ui.label(root, "model_origin", true, start[0], start[1], start[2]);
        binding(root);
        path(root);
        pathOptions(root, draft.pathNode());
        corner(root);
        terrain(root);
    }

    private void terrain(SceneNode parent) {
        ui.text(parent, () -> text(draft.surface.get() == null ? "graph_ground_hint" : "graph_ground_ready"), true);
        editor.button(ui.actions(parent), "graph_ground", () -> {
            draft.sampleSurface();
            if (draft.surface.get() != null) editor.feedback.set(text("graph_ground_ready"));
        });
    }

    // 现场选点可直接改所有未接线的路径端口；参数页则只展示眼睛开启的端口。
    private void pathOptions(SceneNode root, Node node) {
        if (node == null) return;
        for (Socket socket : node.sockets()) {
            if (node.inputs.containsKey(socket.key)) continue;
            port(root, node, socket, () -> editor.title(node) + " · " + editor.port(node, socket), true);
        }
    }

    private void binding(SceneNode parent) {
        ModelSite site = draft.graph.get().site();
        if (!site.supported()) return;
        ui.toggle(parent, () -> text(site.path ? "graph_draw_path" : "graph_bind_site"),
            draft.dynamic, editor.busy, draft.dynamic::set);
        ui.text(parent, () -> text(draft.dynamic.get() ? "site_hint_" + SiteSample.gesture(site)
            : "graph_path_fixed"), true);
        if ((site.path || site.points) && site.usesEndpoints()) ui.label(parent, "site_combined", true);
    }

    private boolean individual() {
        ModelSite site = draft.graph.get().site();
        return site.points && !site.path;
    }

    private String pointCount() {
        return text(individual() ? "site_count" : "model_points", editor.site.points.get().size());
    }

    private void redraw(SceneNode actions) {
        editor.button(actions, individual() ? "site_redraw" : "model_redraw_path",
            () -> editor.editPath(PathEdit.REDRAW));
    }

    private void path(SceneNode parent) {
        ui.text(parent, this::pointCount, true);
        SceneNode actions = ui.actions(parent);
        editor.button(actions, individual() ? "site_edit" : "model_edit_points", this::editPoints);
        redraw(actions);
        ui.button(actions, () -> text(individual() ? "site_more" : "model_add_points"), ActionStyle.STANDARD,
            SceneCommand.of(this::canInsert, () -> editor.survey.accept(true)));
        ui.button(actions, () -> text("model_undo"), ActionStyle.QUIET,
            SceneCommand.of(() -> !editor.busy.get()
                && editor.site.points.get().size() > 1, editor.site::undoPoint));
        editor.button(actions, "graph_clear_path",
            () -> editor.site.points.set(Collections.singletonList(editor.site.start)));
    }

    private boolean canInsert() {
        return !editor.busy.get() && editor.site.points.get().size() < ModelSurvey.limit(draft.pathForm());
    }

    void editPoints() {
        SceneNode root = panel(individual() ? "site_edit" : "model_edit_points");
        redraw(ui.actions(root));
        if (!individual()) pathOptions(root, draft.pathNode());
        ui.text(root, this::pointCount, true);
        // 以点对象而非坐标为行键，闭合路径允许首尾同坐标。删除后保留滚动容器。
        root.add(PanelStyle.column().bind(NodeBinding.repeat(editor.site.points, point -> point, this::pointRow)));
    }

    private SceneNode pointRow(ReadableSignal<long[]> point) {
        ReadableSignal<Integer> index = () -> editor.site.points.get().indexOf(point.get());
        ReadableSignal<String> label = () -> {
            long[] p = point.get();
            return "#" + (index.get() + 1) + "  X " + p[0] + "  Y " + p[1] + "  Z " + p[2];
        };
        SceneNode info = ui.rowText(label);
        SceneNode actions = SceneLayouts.wrap(6).size(Size.natural(), Size.natural());
        ui.rowAction(actions, "model_replace_point", () -> text("model_replace_point") + " · " + label.get(),
            SceneCommand.of(() -> !editor.busy.get() && index.get() >= 0,
                () -> editor.editPath(PathEdit.replace(index.get()))));
        ui.rowAction(actions, "model_insert_point", () -> text("model_insert_point") + " · " + label.get(),
            SceneCommand.of(() -> canInsert() && index.get() >= 0,
                () -> editor.editPath(PathEdit.insertAfter(index.get()))));
        ui.rowAction(actions, "model_delete_point", () -> text("model_delete_point") + " · " + label.get(),
            SceneCommand.of(() -> !editor.busy.get() && editor.site.canDeletePoint(index.get()),
                () -> editor.site.deletePoint(index.get())));
        SceneNode row = PanelStyle.column();
        ui.separator(row);
        return row.add(SceneLayouts.split(info, actions, () -> new SceneLayouts.SplitOptions(PanelStyle.em(page) * 16, 6)));
    }

    private void corner(SceneNode parent) {
        ModelSite site = draft.graph.get().site();
        ui.text(parent, () -> {
            ToolText.track();
            return SiteSample.measure(site, draft.dx(), draft.dz());
        }, true);
        if (draft.sharedEndpoints()) return;
        String key = site.radius ? "site_pick_radius" : site.axis ? "site_pick_axis" : "model_pick_corner";
        editor.button(ui.actions(parent), key, () -> editor.survey.accept(false));
    }

    void presets() {
        SceneNode root = panel("graph_presets");
        ui.heading(root, "site_presets");
        editor.button(root, "site_paving", () -> editor.installSite(GraphPresets.paving(), text("site_paving")));
        editor.button(root, "site_terrain", () -> editor.installSite(GraphPresets.terrain(), text("site_terrain")));
        editor.button(root, "site_span", () -> editor.installSite(GraphPresets.span(), text("site_span")));
        editor.button(root, "site_circle", () -> editor.installSite(GraphPresets.circle(), text("site_circle")));
        editor.button(root, "site_posts", () -> editor.installSite(GraphPresets.posts(), text("site_posts")));
        editor.button(root, "graph_avenue", () -> editor.installSite(GraphPresets.avenue(), text("graph_avenue")));
        ui.separator(root);
        editor.button(root, "graph_from_quick", () -> editor.preset(GraphPresets.from(editor.site), editor.site.name()));
        editor.button(root, "graph_checker", () -> editor.preset(GraphPresets.checker(), text("graph_checker")));
        editor.button(root, "graph_blank", () -> editor.install(GraphDraft.empty(), text("graph_blank")));
    }

    private void search(SceneNode root, SceneEditState state, String key, Runnable confirm) {
        SceneNode input = ui.confirmEditor(state, editor.busy, submission(state, value -> confirm.run()));
        root.add(SceneField.create(page, page.theme(), () -> new SceneField.Labels(text(key), "", ""),
            new SceneField.Content(ui.fieldBox(input), input, null)).size(Size.fill(1), Size.natural()));
        editor.focus(input);
    }

    void outline() {
        SceneNode root = panel("graph_outline");
        ModelGraph graph = draft.graph.get();
        SceneEditState search = new SceneEditState(page.domain(), "");
        ReadableSignal<Set<Integer>> matches = page.domain().computed(rootScope(root), () -> {
            String query = query(search);
            Set<Integer> selected = new LinkedHashSet<>();
            for (Node node : graph.operations) {
                if (matches(node, query)) selected.add(node.id);
            }
            return selected;
        });
        search(root, search, "graph_find", () -> {
            if (!matches.get().isEmpty()) editor.locate(matches.get().iterator().next());
        });
        ui.label(root, "graph_no_match", true).bind(NodeBinding.value(() -> matches.get().isEmpty(), SceneNode::visible));
        for (Node node : graph.operations) {
            ReadableSignal<String> title = () -> "#" + node.id + "   " + editor.title(node);
            ui.choice(root, title, () -> draft.selection.get().contains(node.id), editor.command(() -> editor.locate(node.id)))
                .bind(NodeBinding.value(() -> matches.get().contains(node.id), SceneNode::visible));
        }
    }

    private Owner rootScope(SceneNode root) {
        Owner scope = page.scope().child();
        root.own(scope);
        return scope;
    }

    private static String query(SceneEditState search) {
        return search.text().get().trim().toLowerCase(Locale.ROOT);
    }

    private boolean matches(Node node, String query) {
        if (query.isEmpty()) return true;
        String id = Integer.toString(node.id);
        if (query.startsWith("#")) return id.equals(query.substring(1));
        if (id.equals(query) || contains(editor.title(node), query) || matches(node.op, query)) return true;
        for (Socket socket : node.sockets()) {
            if (contains(socket.key, query) || contains(editor.port(node, socket), query)) return true;
        }
        return false;
    }

    private static boolean contains(String name, String query) {
        return name.toLowerCase(Locale.ROOT).contains(query);
    }

    private static boolean matches(ModelOp op, String query) {
        return contains(GraphWorkspace.operation(op), query) || contains(op.name(), query);
    }

    void palette() {
        SceneNode root = panel("graph_add");
        SceneEditState search = new SceneEditState(page.domain(), "");
        List<ModelOp> options = new ArrayList<>();
        for (ModelOp op : ModelOp.values()) {
            if (op == ModelOp.GROUP || op == ModelOp.MATERIAL || op == ModelOp.BLOCK_VALUE
                || op.variable() || op.readsVariable()) continue;
            options.add(op);
        }
        options.sort((a, b) -> Boolean.compare(ModelSite.input(b), ModelSite.input(a)));
        ReadableSignal<Set<ModelOp>> matches = page.domain().computed(rootScope(root), () -> {
            String query = query(search);
            Set<ModelOp> visible = new LinkedHashSet<>();
            for (ModelOp op : options) {
                if (matches(op, query)) visible.add(op);
            }
            return visible;
        });
        search(root, search, "graph_search", () -> {
            if (!matches.get().isEmpty()) editor.run(() -> editor.add(matches.get().iterator().next(), null, ""));
        });
        ui.label(root, "graph_no_match", true).bind(NodeBinding.value(() -> matches.get().isEmpty(), SceneNode::visible));
        for (boolean input : new boolean[] { true, false }) {
            ReadableSignal<Boolean> present = () -> matches.get().stream().anyMatch(op -> ModelSite.input(op) == input);
            ui.heading(root, input ? "site_inputs" : "site_operations").bind(NodeBinding.value(present, SceneNode::visible));
            SceneNode group = ui.grid(7).bind(NodeBinding.value(present, SceneNode::visible));
            root.add(group);
            for (ModelOp op : options) {
                if (ModelSite.input(op) != input) continue;
                ui.button(group, () -> GraphWorkspace.operation(op), ActionStyle.STANDARD,
                    editor.command(() -> editor.add(op, null, "")))
                    .bind(NodeBinding.value(() -> matches.get().contains(op), SceneNode::visible));
            }
        }
    }

    void assets() {
        editor.tasks.list(this::assetList);
    }

    private void assetList(List<Path> files) {
        SceneNode root = panel("graph_assets");
        field(root, draft.name, () -> text("graph_name"), value -> {});
        SceneNode actions = ui.actions(root);
        editor.button(actions, "graph_save", () -> save(false));
        editor.button(actions, "graph_bundle", () -> save(true));
        ui.label(root, "graph_file_hint", true);
        ui.heading(root, "graph_models");
        entries(root, files, 0);
    }

    private void save(boolean bundle) {
        editor.tasks.save(bundle, file -> {
            if (bundle) draft.archives.add(file);
            assets();
            editor.feedback.set(text("graph_saved", ModelFiles.name(file)));
        });
    }

    private void entries(SceneNode root, List<Path> files, int offset) {
        if (files.isEmpty()) ui.label(root, "graph_no_files", true);
        int end = Math.min(offset + 12, files.size());
        for (int i = offset; i < end; i++) {
            Path file = files.get(i);
            String name = ModelFiles.name(file);
            ui.ellipsis(root, () -> name, false);
            SceneNode actions = ui.actions(root);
            ui.rowAction(actions, "graph_open", () -> text("graph_open") + " · " + name,
                editor.command(() -> editor.tasks.open(file, graph -> editor.install(GraphValues.importGraph(graph, editor.samples), name))));
            ui.rowAction(actions, "graph_insert", () -> text("graph_insert") + " · " + name,
                editor.command(() -> editor.tasks.open(file, graph -> editor.add(ModelOp.GROUP, GraphValues.importGraph(graph, editor.samples), name))));
        }
        SceneNode pages = ui.actions(root);
        if (offset > 0) {
            editor.button(pages, "graph_prev", () -> entries(panel("graph_models"), files, offset - 12));
        }
        if (end < files.size()) {
            editor.button(pages, "graph_next", () -> entries(panel("graph_models"), files, end));
        }
    }
}
