package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ModelSurvey;
import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.qz_architect.core.model.Bounds;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelCompiler.Evaluation;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelGraph.Pin;
import club.heiqi.qz_architect.core.model.ModelGroups;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.qz_architect.core.model.ModelReplacements;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 节点视图与参数视图只切换呈现；两者共享图、编辑历史和同一次求值。 */
final class GraphWorkspace implements GraphCanvas.Actions {
    final ScenePageContext page;
    final PanelStyle ui;
    final ClientRuntime client;
    final GraphDraft draft;
    final GraphTasks tasks;
    final ModelParameters site;
    final ModelSamples samples;
    final GraphVariables variables;
    final Signal<Boolean> busy;
    final Signal<String> feedback;
    final Consumer<Boolean> survey;
    private final Consumer<ModelSurvey.PathEdit> editPath;
    private final GraphCanvas canvas;
    private SceneNode focusAfterMount;
    private final Signal<List<SceneNode>> detail;
    private final Signal<Boolean> parameters;
    private final int height;
    private final GraphInspector inspector;

    GraphWorkspace(ScenePageContext page, PanelStyle ui, ClientRuntime client, GraphDraft draft,
        ModelParameters site, ModelSamples samples, Signal<Boolean> busy, Signal<String> feedback,
        Signal<Integer> progress, int height, BiConsumer<Geometry, String> publish, Consumer<Boolean> survey,
        Consumer<ModelSurvey.PathEdit> editPath, Consumer<Boolean> sample, SceneNode panel) {
        this.page = page;
        this.ui = ui;
        this.client = client;
        this.draft = draft;
        this.site = site;
        this.samples = samples;
        this.busy = busy;
        this.feedback = feedback;
        this.survey = survey;
        this.editPath = editPath;
        this.height = height;
        this.tasks = new GraphTasks(page, client, draft, site, samples, busy, feedback);
        variables = new GraphVariables(this);
        inspector = new GraphInspector(this);
        detail = page.domain().signal(Collections.emptyList());
        parameters = page.domain().signal(draft.parameters);
        SceneNode workspace = ui.inset(PanelStyle.full(PanelStyle.column())).gap(6);
        panel.add(workspace);
        canvas = new GraphCanvas(page, draft, busy, this, variables, ui.opacity());
        controls(ui.actions(workspace));
        SceneNode body = PanelStyle.full(PanelStyle.row(workspace)).gap(6);
        body.add(canvas.root.bind(NodeBinding.value(() -> !parameters.get(), SceneNode::visible))
            .size(Size.fill(3), Size.fill(1)));
        SceneNode right = PanelStyle.full(PanelStyle.column()).gap(6).bind(NodeBinding.value(() -> {
            int width = PanelStyle.panelWidth(page);
            return parameters.get() ? Size.fill(1) : Size.fixed(Math.min(width / 2,
                Math.max(width / 4, PanelStyle.em(page) * 23)));
        }, (node, width) -> node.size(width, Size.fill(1))));
        right.bind(NodeBinding.value(() -> parameters.get() ? SceneNode.Axis.ROW : SceneNode.Axis.COLUMN,
            SceneNode::axis));
        body.add(right);
        SceneNode preview = GraphPreview.create(page, tasks.preview, client.session(), draft::dependencies,
            samples, tasks.previewError::set, client::post);
        SceneNode output = PanelStyle.full(PanelStyle.column());
        output.add(preview.bind(NodeBinding.value(() -> !hasIssue(), SceneNode::visible)));
        output.add(issuePanel());
        right.add(ui.workspace(output).bind(NodeBinding.value(() -> {
            if (parameters.get()) return Size.fill(1);
            return Size.fixed(Math.max(60, Math.min(PanelStyle.em(page) * 15, page.viewportHeight().get() / 4)));
        }, (node, size) -> node.size(Size.fill(1), size))));
        right.add(ui.workspace(PanelStyle.full(PanelStyle.column()).bind(NodeBinding.ownedChildren(detail))));
        SceneNode footer = ui.footer(panel);
        ui.progress(footer, "blueprint_upload", progress);
        SceneNode actions = ui.bar(footer);
        ui.ellipsis(PanelStyle.cell(actions), this::status, false);
        ui.button(actions, () -> text("site_try"), ActionStyle.STANDARD,
            SceneCommand.of(() -> !busy.get() && valid(), () -> sample.accept(false)))
            .bind(NodeBinding.value(() -> draft.graph.get().site().supported(), SceneNode::visible));
        ui.button(actions, () -> text("site_adjust"), ActionStyle.STANDARD,
            SceneCommand.of(() -> !busy.get() && valid(), () -> sample.accept(true)));
        ui.button(actions, () -> {
            if (draft.dynamic.get() && draft.graph.get().site().supported()) {
                boolean road = draft.graph.get().site().path;
                if (draft.variant) return text(road ? "graph_save_route_copy" : "site_save_copy");
                return text(road ? "graph_save_route" : "site_save");
            }
            return text(draft.variant ? "graph_save_variant" : "model_preview");
        }, ActionStyle.PRIMARY,
            SceneCommand.of(() -> !busy.get() && valid(), () -> {
                String name = draft.name.text().get().trim();
                publish.accept(tasks.geometry.get(), name.isEmpty() ? text("graph_editor") : name);
            }));
        if (draft.showPoints) {
            draft.showPoints = false;
            inspector.editPoints();
        } else {
            showSelection();
        }
    }

    private boolean hasIssue() {
        return !tasks.problem.get().isEmpty() || !tasks.previewError.get().isEmpty();
    }

    private SceneNode issuePanel() {
        SceneNode panel = PanelStyle.full(PanelStyle.column()).padding(8)
            .bind(NodeBinding.value(this::hasIssue, SceneNode::visible));
        SceneNode content = ui.scrollContent(panel);
        ui.strong(content, () -> text(needsPoints() ? "graph_path_missing" : "graph_preview_failed"), 1);
        ui.text(content, this::issue, true);
        SceneNode actions = ui.actions(content);
        ui.button(actions, () -> text("site_choose_points"), ActionStyle.STANDARD,
            command(() -> survey.accept(true)))
            .bind(NodeBinding.value(this::needsPoints, SceneNode::visible));
        ui.button(actions, () -> text("graph_locate"), ActionStyle.STANDARD, command(() -> {
            Integer id = tasks.failedNode.get();
            if (id != null) locate(id);
        })).bind(NodeBinding.value(() -> !needsPoints() && tasks.failedNode.get() != null, SceneNode::visible));
        return panel;
    }

    private boolean needsPoints() {
        Integer failed = tasks.failedNode.get();
        return failed != null && draft.graph.get().nodes.stream()
            .anyMatch(node -> node.id == failed && node.op == ModelOp.PATH) && site.points.get().size() < 2;
    }

    private String issue() {
        if (tasks.problem.get().isEmpty()) return tasks.previewError.get();
        return needsPoints() ? text("model_no_path") : tasks.problem.get();
    }

    private void controls(SceneNode bar) {
        SceneNode modes = ui.tabs(bar);
        ui.choice(modes, () -> text("graph_nodes"), () -> !parameters.get(), command(() -> mode(false)));
        ui.choice(modes, () -> text("graph_parameters"), parameters, command(() -> mode(true)));
        tool(bar, "graph_add", "Shift A", () -> search(true));
        tool(bar, "graph_outline", "Ctrl F", () -> search(false));
        button(bar, "graph_presets", inspector::presets);
        button(bar, "graph_assets", inspector::assets);
        button(bar, "graph_site", inspector::site);
        SceneNode history = ui.tabs(bar);
        ui.tool(history, EditorTool.UNDO, SceneCommand.of(() -> !busy.get() && draft.undoable.get(), () -> history(false)));
        ui.tool(history, EditorTool.REDO, SceneCommand.of(() -> !busy.get() && draft.redoable.get(), () -> history(true)));
    }

    private void tool(SceneNode bar, String key, String shortcut, Runnable action) {
        SceneNode button = ui.button(bar, () -> text(key), ActionStyle.STANDARD, command(action));
        SceneTooltip.attach(page, button, () -> SceneTooltip.Content.text(text(key), shortcut));
    }

    @Override
    public void search(boolean add) {
        canvas.cancel();
        if (parameters.get()) mode(false);
        if (add) inspector.palette();
        else inspector.outline();
    }

    void locate(int id) {
        draft.select(id, Collections.singleton(id));
        mode(false);
        canvas.frameSelection();
        focusAfterMount = canvas.surface;
    }

    @Override
    public void history(boolean redo) {
        if (busy.get() || !(redo ? draft.redoable : draft.undoable).get()) return;
        canvas.cancel();
        feedback.set("");
        draft.history(redo);
        showSelection();
    }

    void editPath(ModelSurvey.PathEdit edit) {
        editPath.accept(edit);
    }

    void mode(boolean parameterView) {
        canvas.cancel();
        draft.parameters = parameterView;
        parameters.set(parameterView);
        showSelection();
    }

    private boolean valid() {
        Geometry geometry = tasks.geometry.get();
        return !tasks.compiling.get() && geometry != null && GraphDraft.fits(geometry.bounds, site.start, height)
            && tasks.previewError.get().isEmpty();
    }

    private String status() {
        if (draft.graph.get().site().surface && !draft.surfaceProblem.get().isEmpty()) {
            return draft.surfaceProblem.get();
        }
        if (hasIssue()) return "";
        if (!feedback.get().isEmpty()) return feedback.get();
        Geometry geometry = tasks.geometry.get();
        if (geometry == null) return text("graph_preview_loading");
        if (!GraphDraft.fits(geometry.bounds, site.start, height)) return text("bounds");
        Bounds b = geometry.bounds;
        String size = text("size", b.sizeX(), b.sizeY(), b.sizeZ());
        Evaluation output = tasks.result.get();
        if (output != null && output.candidates > 0) {
            return size + "   ·   " + text("graph_instances", output.candidates, output.instances);
        }
        int path = site.points.get().size();
        return draft.graph.get().site().path && path > 1 ? size + "   ·   " + text("model_points", path) : size;
    }

    static String text(String key, Object... args) {
        return ToolText.trackedText(key, args);
    }

    static String operation(ModelOp op) {
        return text("graph_op_" + op.name().toLowerCase(Locale.ROOT));
    }

    @Override
    public String title(Node node) {
        if (node.op.readsVariable()) {
            Integer id = node.inputs.get("variable");
            if (id != null) {
                for (Node variable : draft.graph.get().variables) {
                    if (variable.id == id) return nodeTitle(variable);
                }
            }
        }
        return nodeTitle(node);
    }

    static String nodeTitle(Node node) {
        if (!node.name.isEmpty()) return node.name;
        if (node.card != null) return node.card.name;
        return operation(node.op);
    }

    @Override
    public String port(Node node, Socket socket) {
        if (socket.kind == ModelOp.Kind.MATERIAL && node.group == null && (node.op == ModelOp.ROAD
            || node.op == ModelOp.FLOOR)) return GraphValues.role(node, socket.key);
        return portLabel(node, socket);
    }

    void poll() {
        variables.poll();
        if (focusAfterMount == null) return;
        if (focusAfterMount.destroyed()) focusAfterMount = null;
        else if (focusAfterMount.runtime() == page.runtime()) {
            page.runtime().focusRouter().navigateTo(page.runtime().captureMount(focusAfterMount));
            focusAfterMount = null;
        }
    }

    void focus(SceneNode node) {
        focusAfterMount = node;
    }

    private static String portLabel(Node node, Socket socket) {
        if (node.op == ModelOp.REPLACE && socket.kind == ModelOp.Kind.MATERIAL) {
            for (int i = 0; i < ModelReplacements.count(node); i++) {
                if (ModelReplacements.from(i).equals(socket.key)) return text("material_from", i + 1);
                if (ModelReplacements.to(i).equals(socket.key)) return text("material_to", i + 1);
            }
        }
        if (socket.key.equals("b")) {
            if (node.op == ModelOp.MODULO || node.op == ModelOp.DIVIDE) return text("graph_divisor");
            if (node.op == ModelOp.EQUAL) return text("graph_target");
        }
        if (node.group != null) {
            for (Pin pin : node.group.exposed) {
                if (pin.key().equals(socket.key)) return pinLabel(node.group, pin);
            }
        }
        return text("graph_port_" + socket.key);
    }

    static String pinLabel(ModelGraph graph, Pin pin) {
        if (!pin.name.isEmpty() && !pin.name.equals(pin.port)) return pin.name;
        Node node = graph.node(pin.node);
        return portLabel(node, node.socket(pin.port));
    }

    SceneCommand command(Runnable action) {
        return SceneCommand.of(() -> !busy.get(), () -> run(action));
    }

    void run(Runnable action) {
        if (busy.get()) return;
        feedback.set("");
        try {
            action.run();
        } catch (IllegalArgumentException | ArithmeticException error) {
            feedback.set(error.getMessage());
        }
    }

    void button(SceneNode parent, String key, Runnable action) {
        ui.button(parent, () -> text(key), ActionStyle.STANDARD, command(action));
    }

    void show(SceneNode node) {
        variables.collapse();
        detail.set(Collections.singletonList(node));
    }

    void showSelection() {
        if (parameters.get()) inspector.parameters();
        else inspector.inspect(draft.current());
    }

    @Override
    public void select(int id, Set<Integer> ids, int dx, int dy) {
        run(() -> {
            draft.translate(id, ids, dx, dy);
            showSelection();
        });
    }

    @Override
    public void connect(int source, int target, String input) {
        run(() -> {
            ModelGraph graph = draft.graph.get();
            ModelGraph next = source < 0 ? GraphValues.detach(graph, samples, target, input)
                : graph.with(graph.node(target).link(input, source));
            draft.change(next, target);
            showSelection();
        });
    }

    @Override
    public void disconnect(int target, String input) {
        connect(-1, target, input);
    }

    /** 组只能有一个输出。没有外连时由活动节点决定，有外连时沿用原出口。 */
    Integer groupOutput() {
        Set<Integer> ids = draft.selection.get();
        ModelGraph graph = draft.graph.get();
        Integer output = ids.contains(graph.output) ? graph.output : null;
        for (Node node : graph.nodes) {
            if (ids.contains(node.id)) continue;
            for (Integer source : node.inputs.values()) {
                if (!ids.contains(source)) continue;
                if (output != null && !output.equals(source)) return null;
                output = source;
            }
        }
        return output == null ? draft.selected.get() : output;
    }

    void pack(int id) {
        Set<Integer> ids = draft.selection.get();
        ModelGraph graph = draft.graph.get();
        ModelGraph result = ModelGroups.pack(graph, ids, id, title(graph.node(id)) + " · " + operation(ModelOp.GROUP));
        draft.change(result, id);
        showSelection();
    }

    void unpack(int id) {
        ModelGraph result = ModelGroups.unpack(draft.graph.get(), id);
        draft.change(result, result.output);
        showSelection();
    }

    void installSite(ModelGraph graph, String name) {
        // 给未选过对角的新草稿提供一个可直接预览的样例。已选的点、材料和地形沿用草稿。
        if (draft.cornerX == 0 && draft.cornerZ == 0 && !graph.site().points && !graph.site().path) {
            draft.cornerX = 8;
            draft.cornerZ = 6;
            draft.surface.set(null);
        }
        draft.dynamic.set(true);
        preset(graph, name);
        if (graph.site().surface && draft.surface.get() == null) {
            draft.sampleSurface();
        }
        mode(true);
    }

    void install(ModelGraph graph, String name) {
        draft.change(graph, GraphDraft.focus(graph));
        draft.select(draft.selected.get(), Collections.singleton(draft.selected.get()));
        canvas.resetView();
        draft.name.reset(name);
        mode(false);
    }

    @Override
    public void read(int variable, int x, int y) {
        ModelGraph graph = draft.graph.get();
        Node definition = graph.node(variable);
        Node reader = Node.create(graph.nextId(), definition.op.reader(), x, y).link("variable", variable);
        draft.change(graph.with(reader), reader.id);
        showSelection();
    }

    @Override
    public void invalidLink() {
        feedback.set(text("graph_link_invalid"));
    }

    @Override
    public void invalidVariable() {
        feedback.set(text("variable_mismatch"));
    }

    @Override
    public String portValue(Node node, Socket socket) {
        ModelGraph graph = draft.graph.get();
        Integer source = node.inputs.get(socket.key);
        if (source != null) {
            Node from = graph.node(source);
            if (from.op == ModelOp.BLOCK_VALUE) return blockName(samples.current(from));
            if (from.op.variable()) return node.op.readsVariable() ? display(from) : nodeTitle(from);
            return null;
        }
        if (socket.kind == ModelOp.Kind.MATERIAL) return blockName(samples.fixed(node.value(socket.key)));
        String value = node.value(socket.key);
        if (value == null) return null;
        if (socket.kind == ModelOp.Kind.BOOLEAN) return text("1".equals(value) ? "variable_on" : "variable_off");
        if (socket.key.equals("curve")) return text("model_curve_" + PathControls.form(value).name().toLowerCase(Locale.ROOT));
        return GraphInspector.choice(socket.key, value);
    }

    private String blockName(ModelSamples.Sample sample) {
        return sample == null ? text("material_choose") : samples.compact(sample);
    }

    private String display(Node node) {
        if (node.op.storesBlock()) return blockName(samples.current(node));
        if (node.kind() == ModelOp.Kind.BOOLEAN) return text("1".equals(node.value("value")) ? "variable_on" : "variable_off");
        return node.value("value");
    }

    void preset(ModelGraph graph, String name) {
        install(GraphValues.preset(graph, samples), name);
    }

    void add(ModelOp op, ModelGraph group, String name) {
        ModelGraph graph = draft.graph.get();
        Node anchor = draft.current();
        int x = anchor.x;
        int y = anchor.y + 120 + anchor.sockets().size() * 30;
        int id = graph.nextId();
        for (Node node : graph.operations) {
            if (Math.abs(node.x - x) < 200) y = Math.max(y, node.y + 120 + node.sockets().size() * 30);
        }
        Node node = group == null ? Node.create(id, op, x, y) : Node.group(id, group, x, y, name);
        draft.change(GraphValues.defaults(graph.with(node), samples, node.id), node.id);
        mode(false);
        canvas.frameSelection();
        focusAfterMount = canvas.surface;
    }
}
