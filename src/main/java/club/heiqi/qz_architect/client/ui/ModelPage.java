package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ModelSurvey;
import club.heiqi.qz_architect.client.ToolReach;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelBlueprint;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.model.ModelCurve;
import club.heiqi.qz_architect.core.model.ModelForms;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.model.ModelShape;
import club.heiqi.qz_architect.core.model.ModelSite;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.LocalCards.Destination;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 快速铺设直接投影选定形体；几何节点显式保存可编辑的蓝图。两者共用现场坐标与建材。 */
final class ModelPage {

    private final ClientRuntime client;
    private final ToolSession session;
    private final World world;
    private final EntityPlayer player;
    private final int dimension;
    private final ModelParameters parameters;
    private final MinecraftSamples samples;
    private GraphDraft draft;
    private final Signal<Boolean> nodes;
    private int cornerX, cornerZ;

    private ModelPage(ClientRuntime client, Minecraft mc, MovingObjectPosition hit, long[] target) {
        this.client = client;
        session = client.session();
        world = mc.theWorld;
        player = mc.thePlayer;
        dimension = player.dimension;
        nodes = client.uiDomain().signal(false);
        samples = new MinecraftSamples(client.uiDomain(), player, hit);
        parameters = new ModelParameters(client.uiDomain(), target, ToolText::trackedText);
    }

    static void open(ClientRuntime client, MovingObjectPosition hit) {
        Minecraft mc = Minecraft.getMinecraft();
        long[] point = ModelSurvey.outside(hit);
        ModelPage model = new ModelPage(client, mc, hit, point == null ? client.toolController().placementTarget() : point);
        if (point != null && mc.thePlayer.isSneaking()) model.pick(false);
        else model.show();
    }

    static long[] adjustmentOrigin(MovingObjectPosition hit, long[] target) {
        long[] outside = ModelSurvey.outside(hit);
        return outside != null && hit.blockX == target[0] && hit.blockY == target[1] && hit.blockZ == target[2]
            ? outside : target.clone();
    }

    static void edit(ClientRuntime client, BlueprintSummary card, long[] target, Consumer<String> failure) {
        Minecraft mc = Minecraft.getMinecraft();
        GuiScreen origin = mc.currentScreen;
        MovingObjectPosition hit = ToolReach.hit(mc);
        ModelPage model = new ModelPage(client, mc, hit, adjustmentOrigin(hit, target));
        client.loadModel(model.session, card.identity, (recipe, archives) -> {
            if (mc.currentScreen != origin || !model.current()) return;
            try {
                model.samples.restore(recipe);
                List<long[]> points = recipe.pathAt(model.parameters.start);
                if (!points.isEmpty()) model.parameters.points.set(points);
                model.cornerX = recipe.cornerX;
                model.cornerZ = recipe.cornerZ;
                GraphDraft draft = new GraphDraft(client.uiDomain(), GraphValues.importGraph(recipe.graph, model.samples),
                    card.name, model.parameters);
                draft.archives.addAll(archives);
                draft.cornerX = recipe.cornerX;
                draft.cornerZ = recipe.cornerZ;
                draft.surface.set(recipe.surface);
                draft.dynamic.set(!recipe.graph.site().supported() || recipe.dynamic);
                draft.parameters = true;
                draft.variant = true;
                model.draft = draft;
                model.nodes.set(true);
                model.show(origin);
            } catch (RuntimeException error) {
                failure.accept(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
            }
        }, failure);
    }

    private ModelSurvey.PathEdit route(ModelSurvey.PathEdit edit) {
        if (!nodes.get()) return edit.onPath(parameters.curve.get(), parameters.closed.get());
        ModelSite site = draft.graph.get().site();
        if (site.points && !site.path) return edit.atPoints();
        ModelGraph.Node path = draft.graph.get().pathNode();
        return edit.onPath(draft.pathForm(), path != null && "1".equals(path.value("closed")));
    }

    private void pick(boolean road) {
        List<long[]> points = road ? parameters.points.get() : Collections.singletonList(parameters.start);
        ModelSurvey.PathEdit edit = road ? route(ModelSurvey.PathEdit.APPEND) : ModelSurvey.PathEdit.CORNER;
        if (!road && nodes.get()) {
            ModelSite site = draft.graph.get().site();
            if (site.axis || site.radius) edit = ModelSurvey.PathEdit.ENDPOINT;
        }
        client.toolController().beginSurvey(edit, points, result -> {
            if (!current()) return;
            if (road) parameters.points.set(result);
            else if (result.size() == 2) {
                long[] end = result.get(1);
                parameters.opposite(end);
                cornerX = Math.toIntExact(end[0] - parameters.start[0]);
                cornerZ = Math.toIntExact(end[2] - parameters.start[2]);
                if (draft != null) {
                    draft.cornerX = cornerX;
                    draft.cornerZ = cornerZ;
                    draft.surface.set(null);
                    draft.surfaceProblem.set("");
                    if (nodes.get() && draft.graph.get().site().surface) {
                        GraphSitePanel.sampleSurface(draft, parameters.start);
                    }
                }
            }
            show();
        });
    }

    private ModelRecipe recipe(Interpretation[] palette) {
        return new ModelRecipe(draft.graph.get(), GraphDraft.relative(parameters), draft.dx(),
            draft.dz(), draft.surface.get(), palette, draft.dynamic.get());
    }

    private void applySample(ModelRecipe source, SiteSample input) {
        if (!current()) return;
        if (input != null) {
            if (input.graph != draft.graph.get()) draft.change(input.graph, draft.selected.get());
            parameters.start = input.origin;
            ModelSite inputTypes = draft.graph.get().site();
            // 当前图未消费路径时只平移旧样例，切回道路或撤销预设后仍可编辑原来的点。
            parameters.points.set(inputTypes.path || inputTypes.points ? new ArrayList<>(input.points)
                : source.pathAt(input.origin));
            if (inputTypes.usesEndpoints() && !draft.sharedEndpoints()) {
                cornerX = input.dx;
                cornerZ = input.dz;
                draft.cornerX = input.dx;
                draft.cornerZ = input.dz;
            }
            if (inputTypes.surface) {
                draft.surface.set(input.surface);
                draft.surfaceProblem.set("");
            }
        }
        show();
    }

    private void show() {
        show(null);
    }

    private void show(GuiScreen origin) {
        client.enqueueUi(() -> {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.currentScreen == origin && current()) mc.displayGuiScreen(new Screen());
        });
    }

    private boolean current() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc.theWorld == world && mc.thePlayer == player && player.dimension == dimension
            && player.isEntityAlive() && client.session() == session && session.ready();
    }

    private final class Screen extends MinecraftSceneScreen {

        private final Surface[] surface;

        Screen() {
            this(new Surface[1]);
        }

        private Screen(Surface[] surface) {
            super(client.uiDomain(), page -> surface[0] = new Surface(page));
            this.surface = surface;
        }

        @Override
        public void updateScreen() {
            if (ToolPanels.leaveDeadScreen(this)) return;
            super.updateScreen();
            if (surface[0] != null) client.post(surface[0]::poll);
        }

        @Override
        public boolean doesGuiPauseGame() {
            return false;
        }

        @Override
        public void drawDefaultBackground() {
            if (Minecraft.getMinecraft().theWorld == null) super.drawDefaultBackground();
        }
    }

    private final class Surface implements AutoCloseable, GraphPort {

        private final ScenePageContext page;
        private final PanelStyle ui;
        private final Signal<List<SceneNode>> graph;
        private GraphWorkspace workspace;
        private BlockPicker quickBlocks;
        private final ReadableSignal<ModelPlacement> placement;
        private final Signal<Boolean> busy;
        private final Signal<String> feedback;
        private final Signal<Integer> progress;
        private ModelDelivery delivery;
        private boolean closed;

        Surface(ScenePageContext page) {
            page.own(this);
            busy = page.domain().signal(false);
            feedback = page.domain().signal("");
            progress = page.domain().signal(-1);
            this.page = page;
            ui = new PanelStyle(page, ToolText::trackedText, ToolMark.MODEL, true, client.workbench());
            placement = parameters.placement(page);
            SceneNode panel = PanelStyle.full(PanelStyle.column());
            ui.surface(panel);
            SceneNode tools = SceneAppearance.row(6).size(Size.natural(), Size.natural());
            SceneNode modes = ui.tabs(tools);
            ui.choice(modes, () -> ToolText.trackedText("graph_quick"), () -> !nodes.get(),
                SceneCommand.of(() -> !busy.get(), () -> switchView(false)));
            ui.choice(modes, () -> ToolText.trackedText("graph_editor"), nodes,
                SceneCommand.of(() -> !busy.get(), () -> switchView(true)));
            ui.titleBar(panel, () -> ToolText.trackedText("model"), () -> nodes.get() ? draft.name.text().get().trim()
                : ToolText.trackedText("model_origin", parameters.start[0], parameters.start[1], parameters.start[2]),
                tools, this::leave);
            SceneNode quick = PanelStyle.full(PanelStyle.column()).gap(0);
            panel.add(quick.bind(NodeBinding.value(() -> !nodes.get(), SceneNode::visible)));
            buildQuick(quick);
            graph = page.domain().signal(Collections.emptyList());
            panel.add(PanelStyle.full(PanelStyle.column()).gap(0).bind(NodeBinding.ownedChildren(graph))
                .bind(NodeBinding.value(nodes, SceneNode::visible)));
            if (nodes.get()) ensureGraph();
            page.mountOwned(ui.window(panel, this::leave));
        }

        private void buildQuick(SceneNode panel) {
            SceneNode layout = ui.inset(PanelStyle.full(PanelStyle.row(panel))).gap(12);
            layout.bind(NodeBinding.value(() -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 42
                ? SceneNode.Axis.COLUMN : SceneNode.Axis.ROW, SceneNode::axis));
            Signal<Boolean> materials = page.domain().signal(false);
            SceneNode tabs = ui.pages(() -> Arrays.asList(
                new SceneTabs.Tab<>(false, () -> ToolText.trackedText("model_parameters"), () -> quickEditor(false)),
                new SceneTabs.Tab<>(true, () -> ToolText.trackedText("model_material"), () -> quickEditor(true))),
                materials, materials::set);
            layout.add(ui.workspace(ui.inset(tabs)).size(Size.fill(3), Size.fill(1)));
            SceneNode preview = ui.scrollingPane(layout, 2);
            ui.heading(preview, "model_view");
            preview.add(ModelDiagram.create(page, this::shape, samples)
                .bind(NodeBinding.value(() -> shape() != null, SceneNode::visible)));
            ui.strong(preview, () -> {
                ModelShape shape = shape();
                return shape == null ? parameters.name() : ToolText.trackedText("size", shape.sizeX, shape.sizeY, shape.sizeZ);
            }, 1.1f);
            ui.text(preview, () -> placement.get() == null ? "" : placement.get().bounds(ui.text), true);
            ui.text(preview, () -> shape() == null ? problem() : "", true);
            ui.text(preview, () -> material(false), false);
            ui.text(preview, () -> material(true), false);
            SceneNode footer = ui.footer(panel);
            ui.text(footer, () -> shape() == null || problem().isEmpty() ? feedback.get() : problem(), false);
            ui.progress(footer, "blueprint_upload", progress);
            SceneNode actions = ui.bar(footer);
            ui.ellipsis(PanelStyle.cell(actions), () -> {
                ModelShape shape = shape();
                return shape == null ? "" : parameters.name() + "   ·   "
                    + ToolText.trackedText("model_blocks", ConstructionText.count(shape.blocks));
            }, false);
            ui.button(actions, () -> ToolText.trackedText("model_place"), PanelStyle.ActionStyle.PRIMARY,
                SceneCommand.of(() -> !busy.get() && placement.get() != null && problem().isEmpty(), this::submit));
        }

        private SceneNode quickEditor(boolean materials) {
            SceneNode pane = PanelStyle.full(PanelStyle.column());
            if (!materials) {
                new ModelEditor(parameters, ui, ui.scrollContent(pane), busy,
                    () -> survey(parameters.form.get() == ModelParameters.Form.ROAD));
                return pane;
            }
            Signal<Boolean> accent = page.domain().signal(false);
            ReadableSignal<Boolean> detail = () -> parameters.needsTrim() && accent.get();
            SceneNode parts = ui.actions(pane);
            ui.choice(parts, () -> part(false), () -> !detail.get(),
                SceneCommand.of(() -> !busy.get(), () -> accent.set(false)));
            ui.choice(parts, () -> part(true), detail, SceneCommand.of(() -> !busy.get(), () -> accent.set(true)))
                .bind(NodeBinding.value(parameters::needsTrim, SceneNode::visible));
            quickBlocks = new BlockPicker(page, ui, samples, pane, busy);
            quickBlocks.rows(pane, () -> (detail.get() ? samples.inlay : samples.surface).get(), () -> true,
                sample -> ToolText.trackedText("material_select", samples.label(sample)),
                sample -> (detail.get() ? samples.inlay : samples.surface).set(sample));
            return pane;
        }

        private String part(boolean accent) {
            switch (parameters.form.get()) {
                case ROAD:
                    return ToolText.trackedText(accent ? "part_curb" : "part_road");
                case FLOOR:
                    return ToolText.trackedText(accent ? "part_inlay" : "part_floor");
                case WALL:
                    return ToolText.trackedText("model_wall");
                case CYLINDER:
                    return ToolText.trackedText("part_column");
                default:
                    throw new AssertionError(parameters.form.get());
            }
        }

        private ModelShape shape() {
            return placement.get() == null ? null : placement.get().shape;
        }

        private String material(boolean secondary) {
            ModelShape shape = shape();
            ModelSamples.Sample sample = (secondary ? samples.inlay : samples.surface).get();
            if (sample == null || shape == null || secondary && !parameters.needsTrim()) return "";
            long count = secondary ? shape.accents : shape.blocks - shape.accents;
            return ToolText.trackedText("model_part", part(secondary),
                samples.compact(sample), ConstructionText.count(count));
        }

        private String problem() {
            if (parameters.form.get() == ModelParameters.Form.ROAD && placement.get() == null) {
                if (parameters.curve.get() == ModelCurve.Form.ARC) return ToolText.trackedText("model_curve_arc_hint");
                return ToolText.trackedText(parameters.points.get().size() < 2 ? "model_no_path" : "model_curve_invalid");
            }
            if (placement.get() == null) return "";
            if (!placement.get().fits(world.getHeight())) return ToolText.trackedText("bounds");
            if (samples.surface.get() == null) return ToolText.trackedText("model_empty");
            if (parameters.needsTrim()) {
                if (samples.inlay.get() == null) return ToolText.trackedText("model_no_trim");
                if (shape().accents == 0 || shape().accents == shape().blocks / shape().sizeY)
                    return ToolText.trackedText("model_no_pattern");
            }
            return "";
        }

        private void survey(boolean road) {
            if (closed || !current() || busy.get()) return;
            pick(road);
            leave();
        }

        private void editPath(ModelSurvey.PathEdit edit) {
            if (closed || !current() || busy.get()) return;
            client.toolController().beginSurvey(route(edit), parameters.points.get(), result -> {
                if (!current()) return;
                parameters.points.set(result);
                draft.showPoints = true;
                show();
            });
            leave();
        }

        private void switchView(boolean editGraph) {
            if (closed || !current() || busy.get() || editGraph == nodes.get()) return;
            // 同一屏幕只切正文，页签和鼠标始终在原处，同时保留画布、滚动与撤销栈。
            if (editGraph) ensureGraph();
            feedback.set("");
            nodes.set(editGraph);
        }

        private void ensureGraph() {
            if (!graph.get().isEmpty()) return;
            if (draft == null) {
                draft = new GraphDraft(client.uiDomain(), GraphValues.preset(GraphPresets.from(parameters), samples),
                    parameters.name(), parameters);
                draft.cornerX = cornerX;
                draft.cornerZ = cornerZ;
            }
            SceneNode panel = PanelStyle.full(PanelStyle.column()).gap(0);
            workspace = new GraphWorkspace(page, ui, this, draft, parameters, samples, busy, feedback, panel);
            graph.set(Collections.singletonList(panel));
        }

        @Override
        public Path models() {
            return client.imports.resolveSibling("models");
        }

        @Override
        public Path cardFile(BlueprintIdentity identity) {
            return session.cardFile(identity);
        }

        @Override
        public boolean ready() {
            return session.ready();
        }

        @Override
        public void post(Runnable action) {
            client.post(action);
        }

        @Override
        public void chooseCard(Consumer<ModelCard> chosen) {
            workspace.show(GraphCardPicker.create(page, ui, client, session, chosen, workspace::showSelection));
        }

        @Override
        public GraphPort.Site site(GraphWorkspace editor) {
            return new GraphSitePanel(editor, world.getHeight(), progress, this::publish, this::survey, this::editPath,
                this::sample);
        }

        private void submit() {
            ModelPlacement plan = placement.get();
            if (closed || !current() || busy.get() || plan == null || !problem().isEmpty()) return;
            ModelShape shape = plan.shape;
            String name = ToolText.text("model_name", parameters.name(), shape.sizeX, shape.sizeY, shape.sizeZ,
                samples.surface.get().name());
            // 直接消费右栏已核对的截面与落点，不再另编一张节点图重新计算坐标。
            Geometry geometry = ModelForms.shape(shape, 0, 0, 0, (x, y, z, i) -> 0, (x, y, z, i) -> 1);
            ModelBlueprint model = new ModelBlueprint(player.getUniqueID(), name, geometry, samples.quickPalette(),
                session::cardFile, Collections.emptyList(), GraphDraft.PRESERVE, GraphDraft::transparent);
            begin("model_preparing");
            delivery.place(model, Destination.PLACEMENT, plan.target());
        }

        private void sample(boolean adjust) {
            if (closed || !current() || busy.get()) return;
            Interpretation[] palette = samples.palette(draft.graph.get());
            ModelRecipe source = recipe(palette);
            SitePlacement.start(client, draft.name.text().get(), source, draft.dependencies(), palette,
                input -> applySample(source, input), feedback::set, adjust ? parameters.start : null);
        }

        private void publish(Geometry geometry, String name) {
            if (closed || !current() || busy.get()) return;
            if (!GraphDraft.fits(geometry.bounds, parameters.start, world.getHeight())) {
                feedback.set(ToolText.text("bounds"));
                return;
            }
            Interpretation[] palette = samples.palette(draft.graph.get());
            ModelRecipe recipe = recipe(palette);
            // 独立换材保留原图要求清空的格位。多源拼接仍按节点编辑器的透明规则合成。
            boolean replacement = GraphPresets.replacesSingleCard(recipe.graph);
            ModelBlueprint model = new ModelBlueprint(player.getUniqueID(), name, geometry, palette, session::cardFile,
                draft.dependencies(), GraphDraft.PRESERVE, replacement ? GraphDraft.PRESERVE::equals : GraphDraft::transparent,
                recipe);
            begin("model_saving");
            if (recipe.dynamic) {
                delivery.template(model, () -> SitePlacement.start(client, name, recipe, draft.dependencies(),
                    palette, null, this::failed, null));
            } else {
                delivery.place(model, Destination.LIBRARY, GraphDraft.target(geometry.bounds, parameters.start));
            }
        }

        private void begin(String message) {
            busy.set(true);
            feedback.set(ToolText.text(message));
            delivery = new ModelDelivery(client, ModelPage.this::current, this::failed,
                id -> ToolPanels.openInstance(client, id, ""));
        }

        private void failed(String reason) {
            feedback.set(reason);
            delivery.close();
            delivery = null;
            progress.set(-1);
            busy.set(false);
        }

        void poll() {
            if (closed) return;
            if (!current()) {
                leave();
                return;
            }
            if (workspace != null && nodes.get()) workspace.poll();
            if (quickBlocks != null && !nodes.get()) quickBlocks.poll();
            if (delivery != null) {
                progress.set(delivery.progress());
                if (delivery.placing()) feedback.set(ToolText.text("placing"));
            }
        }

        private void leave() {
            close();
            client.enqueueUi(() -> {
                Minecraft mc = Minecraft.getMinecraft();
                GuiScreen active = mc.currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) mc.displayGuiScreen(null);
            });
        }

        @Override
        public void close() {
            closed = true;
            if (delivery != null) delivery.close();
        }
    }
}
