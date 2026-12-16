package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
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
    private BlockPicker search;

    GraphInspector(GraphWorkspace editor) {
        this.editor = editor;
        ui = editor.ui;
        page = editor.page;
        draft = editor.draft;
    }

    private SceneNode panel(ReadableSignal<String> title, boolean back) {
        SceneNode container = PanelStyle.full(PanelStyle.column());
        SceneNode content = ui.scroll(container);
        SceneNode heading = ui.bar(content);
        ui.strong(PanelStyle.cell(heading), title, 1.05f);
        if (back) editor.button(heading, "graph_back", editor::showSelection);
        ui.separator(content);
        editor.show(container);
        return content;
    }

    private SceneNode panel(String title) {
        return panel(() -> text(title), true);
    }

    void inspect(Node node) {
        int id = node.id;
        SceneNode root = panel(() -> "#" + id + "   " + editor.title(node), false);
        if (node.op == ModelOp.BLUEPRINT) card(root, node);
        if (node.op == ModelOp.MATERIAL_PARAMETER) {
            parameterName(root, new SceneEditState(page.domain(), node.name),
                value -> draft.edit(draft.graph.get().node(id).name(value), "name"));
            parameterRow(root, node, false);
        }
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
                editor.marked.remove(id);
                draft.change(next, next.output);
                editor.showSelection();
            }));
        }
        if (!node.sockets().isEmpty()) editor.button(actions, "graph_links", () -> links(node));
        if (node.group != null) editor.button(actions, "graph_unpack", () -> editor.unpack(id));
        editor.button(actions, editor.marked.contains(id) ? "graph_unmark" : "graph_mark", () -> {
            if (!editor.marked.add(id)) editor.marked.remove(id);
            editor.showSelection();
        });
        if (!editor.marked.isEmpty()) {
            ui.text(root, text("graph_marked", editor.marked.toString()), true);
            editor.button(ui.actions(root), "graph_pack", () -> editor.pack(id));
        }
        if (node.op == ModelOp.MATERIAL_PARAMETER) return;
        SceneEditState name = new SceneEditState(page.domain(), node.name);
        field(root, name, () -> text("graph_alias"), value -> draft.edit(draft.graph.get().node(id).name(value), "name"));
    }

    void poll() {
        if (search != null) search.poll();
    }

    private void resize(int id, int count) {
        draft.change(ModelReplacements.resize(draft.graph.get(), id, count), id);
        editor.showSelection();
    }

    private void parameterName(SceneNode root, SceneEditState name, Consumer<String> change) {
        SceneNode row = ui.bar(root);
        ui.label(row, "material_name", true);
        SceneNode input = ui.inputEditor(name, editor.busy, submission(name, change));
        input.bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text("material_name")).build()));
        PanelStyle.cell(row).add(ui.fieldBox(input));
    }

    private String materialLabel(ModelGraph graph, Node node, String port) {
        Integer source = node.inputs.get(port);
        if (source != null) {
            Node linked = graph.node(source);
            return editor.title(linked);
        }
        String value = node.value(port);
        try {
            int slot = Integer.parseInt(value);
            ModelSamples.Sample current = editor.samples.at(slot);
            if (current != null) return editor.samples.label(current) + "  ·  " + slot;
        } catch (NumberFormatException pending) {
            // 未输入完整的槽号仍允许从建材列表直接选取。
        }
        return text("material_slot", value);
    }

    private void materialPort(int id, Socket socket, ReadableSignal<String> title) {
        Node target = draft.graph.get().node(id);
        String port = socket.key;
        SceneNode root = panel(title, true);
        Integer linked = target.inputs.get(port);
        if (linked != null) {
            Node source = draft.graph.get().node(linked);
            if (source.op == ModelOp.MATERIAL_PARAMETER) parameterRow(root, source, true);
        }
        List<Node> existing = new ArrayList<>();
        for (Node node : draft.graph.get().nodes) {
            if (node.op == ModelOp.MATERIAL_PARAMETER && !Integer.valueOf(node.id).equals(linked)) existing.add(node);
        }
        if (!existing.isEmpty()) {
            ui.label(root, "material_use", true);
            SceneNode options = ui.grid(9);
            root.add(options);
            for (Node parameter : existing) {
                ui.button(options, () -> editor.title(parameter), ActionStyle.STANDARD,
                    editor.command(() -> editor.connect(parameter.id, id, port)));
            }
        }
        ui.heading(root, "material_new");
        String suggested = suggestedName(target, title.get());
        SceneEditState state = new SceneEditState(page.domain(), suggested);
        parameterName(root, state, value -> {});
        ui.label(root, "material_new_hint", true);
        chooseMaterial(root, () -> null, sample -> {
            if (!state.snapshot().get().composing) {
                editor.parameter(id, port, state.text().get(), sample);
            }
        });
        if (linked == null && target.value(port) != null) {
            SceneEditState value = new SceneEditState(page.domain(), target.value(port));
            field(root, value, () -> text("material_manual"), input -> {
                Node latest = draft.graph.get().node(id);
                draft.edit(latest.value(port, input.trim()), port);
            });
        }
    }

    private String suggestedName(Node target, String portName) {
        String base = editor.title(target);
        if (target.sockets().stream().filter(input -> input.kind == ModelOp.Kind.MATERIAL).count() > 1) {
            base += " · " + portName;
        }
        for (Node node : draft.graph.get().nodes) {
            if (node.op == ModelOp.MATERIAL_PARAMETER && node.name.equals(base)) {
                return base + " #" + draft.graph.get().nextId();
            }
        }
        return base;
    }

    private void parameterRow(SceneNode root, Node parameter, boolean showName) {
        ModelSamples.Sample sample = editor.samples.resolve(parameter.parameter);
        ReadableSignal<String> label = () -> {
            String name = sample != null ? editor.samples.label(sample) : text("material_choose");
            return showName ? editor.title(parameter) + "  ·  " + name : name;
        };
        SceneNode row = sample == null ? PanelStyle.column()
            : ModelSamples.sampleRow(page, ui, sample, label);
        if (sample == null) ui.ellipsis(row, label, false);
        ui.entry(root, label, row, () -> false, editor.command(() -> {
            // 单独编辑节点时，提交参数名可先于选材发生，须沿用刚提交的名称。
            Node selected = showName ? parameter : draft.graph.get().node(parameter.id);
            SceneNode pane = panel(() -> editor.title(selected), true);
            chooseMaterial(pane, () -> sample, value -> {
                ModelGraph active = draft.graph.get();
                ModelGraph graph = active.materialParameters.containsKey(selected)
                    ? active.parameter(selected, value.binding())
                    : active.with(active.node(selected.id).parameter(value.binding()));
                draft.change(graph, draft.selected.get());
                editor.showSelection();
            });
        })).size(Size.fill(1), Size.natural());
    }

    private void chooseMaterial(SceneNode root, ReadableSignal<ModelSamples.Sample> selected,
        Consumer<ModelSamples.Sample> choose) {
        search = new BlockPicker(page, ui, editor.samples, root, editor.busy);
        search.rows(root, selected, editor.samples::label, sample -> text("material_select", editor.samples.label(sample)),
            sample -> editor.run(() -> choose.accept(sample)));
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
        SceneNode eye = simple ? null : exposure(node.id, key, title);
        SceneNode group = PanelStyle.column();
        parent.add(group);
        SceneNode row = SceneAppearance.row(8);
        SceneNode cell = PanelStyle.cell(row);
        if (socket.kind == ModelOp.Kind.MATERIAL && (source == null
            || draft.graph.get().node(source).op == ModelOp.MATERIAL_PARAMETER)) {
            group.add(row);
            ui.ellipsis(cell, title, true);
            // 端口删减和撤销会先换图、后卸载旧行。行标题只能访问创建该行时的图和端口。
            ModelGraph owner = draft.graph.get();
            ui.button(row, () -> materialLabel(owner, node, key), ActionStyle.STANDARD,
                editor.command(() -> materialPort(node.id, socket, title)));
            if (source != null) editor.button(row, "graph_cut", () -> editor.disconnect(node.id, key));
        } else if (source != null || initial == null) {
            group.add(row);
            ui.ellipsis(cell, () -> title.get() + (source == null ? "  —" : "  ← #" + source), true);
            editor.button(row, source == null ? "graph_link" : "graph_cut", () -> {
                if (source == null) {
                    choose(node, socket);
                } else {
                    editor.disconnect(node.id, key);
                }
            });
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
                draft.edit(current.value(key, inputText.trim()), key);
            }));
            // 标题和错误留给字段；图标只与输入框共用中线，窄窗也不拆行。
            cell.add(ui.fieldBox(input));
            group.add(SceneField.create(page, page.theme(),
                () -> new SceneField.Labels(title.get(), "", PanelStyle.error(value)),
                new SceneField.Content(row, input, null)));
        }
        if (eye != null) {
            row.add(eye);
        }
    }

    private SceneNode exposure(int id, String key, ReadableSignal<String> title) {
        ReadableSignal<Boolean> exposed = () -> draft.graph.get().exposed(id, key);
        ReadableSignal<String> name = () -> text(exposed.get() ? "graph_unpin" : "graph_pin") + " · " + title.get();
        // 只切换公开状态，不替换侧栏，保留滚动位置和键盘焦点。
        return VisibilityButton.create(page, exposed, name, editor.command(() -> {
            draft.change(draft.graph.get().toggle(new Pin(id, key, key)), id);
        }));
    }

    private String choice(String key, String value) {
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
            if (source.id == target.id || source.kind() != socket.kind) continue;
            ui.button(root, () -> "#" + source.id + "   " + editor.title(source), ActionStyle.STANDARD,
                editor.command(() -> editor.connect(source.id, target.id, socket.key)));
        }
    }

    void parameters() {
        SceneNode root = panel(() -> text("graph_parameters"), false);
        ModelGraph graph = draft.graph.get();
        ModelSite site = graph.site();
        binding(root);
        if (site.path || site.points) path(root);
        if (site.usesEndpoints()) corner(root);
        if (site.surface) terrain(root);
        for (Node node : graph.nodes) {
            if (node.op == ModelOp.BLUEPRINT) card(root, node);
        }
        if (!graph.materialParameters.isEmpty()) {
            ui.heading(root, "material_parameters");
            for (Node parameter : graph.materialParameters.keySet()) parameterRow(root, parameter, true);
        } else if (graph.exposed.isEmpty() && !site.supported()) {
            ui.label(root, "graph_empty_parameters", true);
        }
        for (Pin pin : graph.exposed) {
            Node node = graph.node(pin.node);
            if (node.inputs.containsKey(pin.port)) continue;
            port(root, node, node.socket(pin.port),
                () -> editor.title(node) + " · " + editor.pinLabel(graph, pin), true);
        }
    }

    void materials() {
        SceneNode root = panel("model_material");
        editor.samples.picker(page, ui, root, editor.busy, () -> true, true);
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
        editor.button(root, "graph_from_quick", () -> editor.install(GraphPresets.from(editor.site), editor.site.name()));
        editor.button(root, "graph_checker", () -> editor.install(GraphPresets.checker(), text("graph_checker")));
        editor.button(root, "graph_blank", () -> editor.install(GraphDraft.empty(), text("graph_blank")));
    }

    void outline() {
        SceneNode root = panel("graph_outline");
        ModelGraph graph = draft.graph.get();
        for (Node node : graph.nodes) {
            String prefix = "#" + node.id + " · ";
            ui.button(root, () -> prefix + editor.title(node),
                node.id == graph.output ? ActionStyle.PRIMARY : ActionStyle.STANDARD, editor.command(() -> {
                    draft.selected.set(node.id);
                    editor.mode(false);
                }));
        }
    }

    void palette() {
        SceneNode root = panel("graph_add");
        SceneEditState search = new SceneEditState(page.domain(), "");
        field(root, search, () -> text("graph_search"), input -> {});
        ui.heading(root, "site_inputs");
        SceneNode inputs = ui.grid(7);
        root.add(inputs);
        ui.heading(root, "site_operations");
        SceneNode operations = ui.grid(7);
        root.add(operations);
        for (ModelOp op : ModelOp.values()) {
            if (op == ModelOp.GROUP) continue;
            SceneNode options = ModelSite.input(op) ? inputs : operations;
            ui.button(options, () -> GraphWorkspace.operation(op), ActionStyle.STANDARD,
                editor.command(() -> editor.add(op, null, "")))
                .bind(NodeBinding.value(() -> {
                    String query = search.text().get().trim();
                    return GraphWorkspace.operation(op).contains(query)
                        || op.name().contains(query.toUpperCase(java.util.Locale.ROOT));
                }, SceneNode::visible));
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
                editor.command(() -> editor.tasks.open(file, graph -> editor.install(graph, name))));
            ui.rowAction(actions, "graph_insert", () -> text("graph_insert") + " · " + name,
                editor.command(() -> editor.tasks.open(file, graph -> editor.add(ModelOp.GROUP, graph, name))));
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
