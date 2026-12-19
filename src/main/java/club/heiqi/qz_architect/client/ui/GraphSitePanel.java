package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ModelSurvey;
import club.heiqi.qz_architect.client.ModelSurvey.PathEdit;
import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.qz_architect.core.model.Bounds;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.qz_architect.core.model.ModelSite;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 仅游戏页面装配现场面板，持有当前会话的选点、取样和交付动作。 */
final class GraphSitePanel implements GraphPort.Site {
    private final GraphWorkspace editor;
    private final GraphDraft draft;
    private final PanelStyle ui;
    private final int height;
    private final ReadableSignal<Integer> progress;
    private final BiConsumer<Geometry, String> publish;
    private final Consumer<Boolean> survey, sample;
    private final Consumer<PathEdit> editPath;

    GraphSitePanel(GraphWorkspace editor, int height, ReadableSignal<Integer> progress,
        BiConsumer<Geometry, String> publish, Consumer<Boolean> survey, Consumer<PathEdit> editPath,
        Consumer<Boolean> sample) {
        this.editor = editor;
        this.draft = editor.draft;
        this.ui = editor.ui;
        this.height = height;
        this.progress = progress;
        this.publish = publish;
        this.survey = survey;
        this.editPath = editPath;
        this.sample = sample;
    }

    @Override
    public boolean fits(Bounds bounds) {
        return GraphDraft.fits(bounds, editor.site.start, height);
    }

    @Override
    public void choosePoints() {
        survey.accept(true);
    }

    private boolean valid() {
        Geometry geometry = editor.tasks.geometry.get();
        return !editor.tasks.compiling.get() && geometry != null && fits(geometry.bounds)
            && editor.tasks.previewError.get().isEmpty();
    }

    @Override
    public void footer(SceneNode footer) {
        ui.progress(footer, "blueprint_upload", progress);
        SceneNode actions = ui.bar(footer);
        ui.ellipsis(PanelStyle.cell(actions), editor::status, false);
        ui.button(actions, () -> editor.text("site_try"), ActionStyle.STANDARD,
            SceneCommand.of(() -> !editor.busy.get() && valid(), () -> sample.accept(false)))
            .bind(NodeBinding.value(() -> draft.graph.get().site().supported(), SceneNode::visible));
        ui.button(actions, () -> editor.text("site_adjust"), ActionStyle.STANDARD,
            SceneCommand.of(() -> !editor.busy.get() && valid(), () -> sample.accept(true)));
        ui.button(actions, () -> {
            if (draft.dynamic.get() && draft.graph.get().site().supported()) {
                boolean road = draft.graph.get().site().path;
                if (draft.variant) return editor.text(road ? "graph_save_route_copy" : "site_save_copy");
                return editor.text(road ? "graph_save_route" : "site_save");
            }
            return editor.text(draft.variant ? "graph_save_variant" : "model_preview");
        }, ActionStyle.PRIMARY,
            SceneCommand.of(() -> !editor.busy.get() && valid(), () -> {
                String name = draft.name.text().get().trim();
                publish.accept(editor.tasks.geometry.get(), name.isEmpty() ? editor.text("graph_editor") : name);
            }));
    }

    @Override
    public void inspect(SceneNode root, Node node) {
        if (ModelSite.input(node.op) || node.op == ModelOp.OUTPUT || node.group != null) binding(root);
        if (node.op == ModelOp.PATH || node.op == ModelOp.SITE_POINTS) path(root);
        else if (ModelSite.input(node.op)) corner(root);
        if (node.op == ModelOp.SURFACE || node.op == ModelOp.DRAPE) terrain(root);
    }

    @Override
    public void parameters(SceneNode root, ModelSite site) {
        binding(root);
        if (site.path || site.points) path(root);
        if (site.usesEndpoints()) corner(root);
        if (site.surface) terrain(root);
    }

    @Override
    public void show() {
        SceneNode root = editor.inspector.panel("graph_site");
        long[] start = editor.site.start;
        ui.label(root, "model_origin", true, start[0], start[1], start[2]);
        binding(root);
        path(root);
        pathOptions(root, draft.pathNode());
        corner(root);
        terrain(root);
    }

    private void terrain(SceneNode parent) {
        ui.text(parent, () -> editor.text(draft.surface.get() == null ? "graph_ground_hint" : "graph_ground_ready"), true);
        editor.button(ui.actions(parent), "graph_ground", () -> {
            sampleSurface(draft, editor.site.start);
            if (draft.surface.get() != null) editor.feedback.set(editor.text("graph_ground_ready"));
        });
    }

    // 现场选点可直接改所有未接线的路径端口；参数页则只展示眼睛开启的端口。
    private void pathOptions(SceneNode root, Node node) {
        if (node == null) return;
        for (Socket socket : node.sockets()) {
            if (node.inputs.containsKey(socket.key)) continue;
            editor.inspector.port(root, node, socket, () -> editor.title(node) + " · " + editor.port(node, socket), true);
        }
    }

    private void binding(SceneNode parent) {
        ModelSite site = draft.graph.get().site();
        if (!site.supported()) return;
        ui.toggle(parent, () -> editor.text(site.path ? "graph_draw_path" : "graph_bind_site"),
            draft.dynamic, editor.busy, draft.dynamic::set);
        ui.text(parent, () -> editor.text(draft.dynamic.get() ? "site_hint_" + SiteSample.gesture(site)
            : "graph_path_fixed"), true);
        if ((site.path || site.points) && site.usesEndpoints()) ui.label(parent, "site_combined", true);
    }

    private boolean individual() {
        ModelSite site = draft.graph.get().site();
        return site.points && !site.path;
    }

    private String pointCount() {
        return editor.text(individual() ? "site_count" : "model_points", editor.site.points.get().size());
    }

    private void redraw(SceneNode actions) {
        editor.button(actions, individual() ? "site_redraw" : "model_redraw_path",
            () -> editPath.accept(PathEdit.REDRAW));
    }

    private void path(SceneNode parent) {
        ui.text(parent, this::pointCount, true);
        SceneNode actions = ui.actions(parent);
        editor.button(actions, individual() ? "site_edit" : "model_edit_points", this::editPoints);
        redraw(actions);
        ui.button(actions, () -> editor.text(individual() ? "site_more" : "model_add_points"), ActionStyle.STANDARD,
            SceneCommand.of(this::canInsert, () -> survey.accept(true)));
        ui.button(actions, () -> editor.text("model_undo"), ActionStyle.QUIET,
            SceneCommand.of(() -> !editor.busy.get()
                && editor.site.points.get().size() > 1, editor.site::undoPoint));
        editor.button(actions, "graph_clear_path",
            () -> editor.site.points.set(Collections.singletonList(editor.site.start)));
    }

    private boolean canInsert() {
        return !editor.busy.get() && editor.site.points.get().size() < ModelSurvey.limit(draft.pathForm());
    }

    @Override
    public void editPoints() {
        SceneNode root = editor.inspector.panel(individual() ? "site_edit" : "model_edit_points");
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
        ui.rowAction(actions, "model_replace_point", () -> editor.text("model_replace_point") + " · " + label.get(),
            SceneCommand.of(() -> !editor.busy.get() && index.get() >= 0,
                () -> editPath.accept(PathEdit.replace(index.get()))));
        ui.rowAction(actions, "model_insert_point", () -> editor.text("model_insert_point") + " · " + label.get(),
            SceneCommand.of(() -> canInsert() && index.get() >= 0,
                () -> editPath.accept(PathEdit.insertAfter(index.get()))));
        ui.rowAction(actions, "model_delete_point", () -> editor.text("model_delete_point") + " · " + label.get(),
            SceneCommand.of(() -> !editor.busy.get() && editor.site.canDeletePoint(index.get()),
                () -> editor.site.deletePoint(index.get())));
        SceneNode row = PanelStyle.column();
        ui.separator(row);
        return row.add(SceneLayouts.split(info, actions, () -> new SceneLayouts.SplitOptions(PanelStyle.em(editor.page) * 16, 6)));
    }

    private void corner(SceneNode parent) {
        ModelSite site = draft.graph.get().site();
        ui.text(parent, () -> {
            ToolText.track();
            return SiteSample.measure(site, draft.dx(), draft.dz());
        }, true);
        if (draft.sharedEndpoints()) return;
        String key = site.radius ? "site_pick_radius" : site.axis ? "site_pick_axis" : "model_pick_corner";
        editor.button(ui.actions(parent), key, () -> survey.accept(false));
    }

    @Override
    public void presets(SceneNode root) {
        ui.heading(root, "site_presets");
        editor.button(root, "site_paving", () -> installSite(GraphPresets.paving(), editor.text("site_paving")));
        editor.button(root, "site_terrain", () -> installSite(GraphPresets.terrain(), editor.text("site_terrain")));
        editor.button(root, "site_span", () -> installSite(GraphPresets.span(), editor.text("site_span")));
        editor.button(root, "site_circle", () -> installSite(GraphPresets.circle(), editor.text("site_circle")));
        editor.button(root, "site_posts", () -> installSite(GraphPresets.posts(), editor.text("site_posts")));
        editor.button(root, "graph_avenue", () -> installSite(GraphPresets.avenue(editor), editor.text("graph_avenue")));
        ui.separator(root);
        editor.button(root, "graph_from_quick", () -> editor.preset(GraphPresets.from(editor.site), editor.site.name()));
    }

    private void installSite(ModelGraph graph, String name) {
        // 给未选过对角的新草稿提供一个可直接预览的样例。已选的点、材料和地形沿用草稿。
        if (draft.cornerX == 0 && draft.cornerZ == 0 && !graph.site().points && !graph.site().path) {
            draft.cornerX = 8;
            draft.cornerZ = 6;
            draft.surface.set(null);
        }
        editor.preset(graph, name);
        draft.dynamic.set(true);
        if (graph.site().surface && draft.surface.get() == null) {
            sampleSurface(draft, editor.site.start);
        }
        editor.mode(true);
    }

    static void sampleSurface(GraphDraft draft, long[] origin) {
        try {
            draft.surface.set(SurfaceSample.read(origin, draft.dx(), draft.dz()));
            draft.surfaceProblem.set("");
        } catch (IllegalArgumentException unavailable) {
            draft.surface.set(null);
            draft.surfaceProblem.set(unavailable.getMessage());
        }
    }
}
