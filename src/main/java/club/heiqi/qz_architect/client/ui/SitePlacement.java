package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.RoutePreviewMesh;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.model.Geometry;
import club.heiqi.qz_architect.core.model.ModelBlueprint;
import club.heiqi.qz_architect.core.model.ModelCompiler;
import club.heiqi.qz_architect.core.model.ModelCompiler.Evaluation;
import club.heiqi.qz_architect.core.model.ModelFiles;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelHandles;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.model.ModelSite;
import club.heiqi.qz_architect.core.model.ModelSources;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.LocalCards.Destination;
import club.heiqi.qz_architect.platform.forge.ToolItem;

/** 准星只产生候选几何；收笔以已确认点求值，交给实例工作台或返回编辑器作为样例。 */
public final class SitePlacement implements AutoCloseable {
    private final ClientRuntime client;
    private final ToolSession session;
    private final EntityPlayer player;
    private final World world;
    private final int dimension, height, slot;
    private final ItemStack tool;
    private final String name;
    private final ModelRecipe recipe;
    private final ModelSite site;
    private final Consumer<SiteSample> sample;
    private final List<Path> archives;
    private final Interpretation[] palette;
    private final ModelCompiler compiler = new ModelCompiler();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1), task -> {
            Thread thread = new Thread(task, "Qz-SitePreview");
            thread.setDaemon(true);
            return thread;
        });
    private volatile long revision;
    private boolean ready, arc, submitting, updating;
    private boolean viewing;
    boolean pickHeight;
    private String problem = "";
    private String measurement = "";
    private List<long[]> line;
    private RoutePreviewMesh mesh;
    private ModelHandles evaluated;
    private ModelGraph curveVersion;
    private ModelDelivery delivery;
    private Runnable completion;
    private SiteEdits edits;
    private final long[] firstOffset = new long[3];

    private SitePlacement(ClientRuntime client, String name, ModelRecipe recipe, List<Path> archives,
        Interpretation[] palette, Consumer<SiteSample> sample) {
        this.client = client;
        this.sample = sample;
        site = recipe.graph.site();
        this.name = name;
        this.recipe = recipe;
        this.archives = archives;
        this.palette = palette;
        session = client.session();
        player = Minecraft.getMinecraft().thePlayer;
        world = player.worldObj;
        dimension = player.dimension;
        height = world.getHeight();
        slot = player.inventory.currentItem;
        tool = player.getHeldItem();
    }

    /** 非空起点表示就地调整已有样例；普通取点始终从空白开始。 */
    static void start(ClientRuntime client, String name, ModelRecipe recipe, List<Path> archives,
        Interpretation[] palette, Consumer<SiteSample> sample, Consumer<String> failed, long[] origin) {
        Minecraft mc = Minecraft.getMinecraft();
        GuiScreen screen = mc.currentScreen;
        SitePlacement route = new SitePlacement(client, name, recipe, archives, palette, sample);
        try {
            List<long[]> initial = origin == null ? Collections.emptyList() : route.initial(origin);
            route.edits = new SiteEdits(new ModelHandles(recipe.graph, initial), route.height);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            route.close();
            failed.accept(reason(invalid));
            return;
        }
        client.enqueueUi(() -> {
            if (mc.currentScreen != screen || !route.current()) {
                route.close();
                if (mc.currentScreen == screen) failed.accept(ToolText.text("site_tool"));
                return;
            }
            mc.displayGuiScreen(null);
            if (mc.currentScreen != null) {
                route.close();
                return;
            }
            client.toolController().beginDrawing(route);
            if (route.site.path) route.worker.execute(route::prepare);
            else route.ready = true;
            if (origin != null) route.edit();
        });
    }

    private List<long[]> initial(long[] origin) {
        if (site.path || site.points) {
            List<long[]> points = recipe.pathAt(origin);
            // 旧样例的首点可偏离局部原点。调整时保持组合图中其他几何与路径的相对位置。
            if (!points.isEmpty()) {
                long[] first = points.get(0);
                for (int i = 0; i < 3; i++) firstOffset[i] = Math.subtractExact(first[i], origin[i]);
            }
            return points;
        }
        if (!site.usesEndpoints()) return Collections.singletonList(origin);
        long[] end = { Math.addExact(origin[0], recipe.cornerX), origin[1], Math.addExact(origin[2], recipe.cornerZ) };
        return Arrays.asList(origin, end);
    }

    public ModelHandles model() {
        return edits.model();
    }

    public void append(long[] point) {
        edits.append(point);
    }

    // 观察和取点都在世界中进行，只有取点会把准星作为候选输入。
    void view() {
        viewing = true;
    }

    public boolean viewing() {
        return viewing;
    }

    public void undo() {
        if (viewing) return;
        if (!submitting) edits.history(false);
    }

    public void edit() {
        if (submitting || !viewing && model().points.isEmpty() && !edits.available(true)) return;
        client.enqueueUi(() -> {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.currentScreen == null && current() && !submitting) {
                mc.displayGuiScreen(new SiteHandlePage(client, this, edits));
                if (owns(mc.currentScreen)) viewing = false;
            }
        });
    }

    public boolean owns(GuiScreen screen) {
        return screen instanceof SiteHandlePage && ((SiteHandlePage) screen).placement == this;
    }

    boolean inserting() {
        return site.path && !arc;
    }

    boolean canFinish(ModelHandles value) {
        return !updating && !submitting && mesh != null && evaluated == value && enough(value.points.size());
    }

    String finishKey() {
        return sample == null ? "site_create_instance" : "site_accept_sample";
    }

    public boolean current() {
        Minecraft mc = Minecraft.getMinecraft();
        return !worker.isShutdown() && client.session() == session && session.ready() && mc.theWorld == world
            && mc.thePlayer == player && player.dimension == dimension && player.isEntityAlive()
            && tool != null && tool.getItem() instanceof ToolItem && player.inventory.currentItem == slot
            && player.getHeldItem() != null && player.getHeldItem().getItem() == tool.getItem();
    }

    // 曲线形式可由节点连线和组参数决定，不能读面板上某个节点的默认值。
    private void prepare() {
        try {
            Evaluation example = compiler.evaluate(recipe.graph, recipe.pathAt(new long[3]), recipe.cornerX,
                recipe.cornerZ, recipe.surface);
            client.post(() -> {
                if (!current()) return;
                arc = example.arc;
                curveVersion = recipe.graph;
                ready = true;
            });
        } catch (RuntimeException error) {
            client.post(() -> {
                if (current()) problem = reason(error);
            });
        }
    }

    public boolean preserveHeight() {
        return site.path ? pickHeight : site.points || site.surface;
    }

    public boolean sameCell() {
        return !site.path && !site.points && !site.axis && !site.radius;
    }

    public boolean enough(int count) {
        if (arc) return count >= 3;
        if (site.path || site.usesEndpoints()) return count >= 2;
        return count >= 1;
    }

    public boolean complete(int count) {
        if (arc) return count >= 3;
        if (!site.supported()) return count > 0;
        return !site.path && !site.points && count >= 2;
    }

    public String next(int count) {
        if (viewing) return ToolText.text("site_view");
        if (complete(count)) return ToolText.text("site_confirm");
        if (!site.supported()) return ToolText.text("site_start_origin");
        if (arc) return ToolText.text("site_arc_" + count);
        return ToolText.text((count == 0 ? "site_start_" : "site_next_") + SiteSample.gesture(site));
    }

    public String controls(int count) {
        GameSettings settings = Minecraft.getMinecraft().gameSettings;
        String use = key(settings.keyBindUseItem);
        String undo = key(settings.keyBindAttack);
        String adjust = key(settings.keyBindPickBlock);
        if (viewing) return ToolText.text("site_view_keys", use, adjust, undo);
        if (count == 0) return ToolText.text("site_begin", use, undo);
        String finish = sample == null ? "site_finish" : "site_apply";
        String edit = complete(count) ? ToolText.text("site_edit_full", use, adjust) : ToolText.text("site_edit_key", adjust);
        String keys = edit + "  ·  " + ToolText.text("site_keys", undo, undo);
        if (enough(count)) keys = ToolText.text(finish, use) + "  ·  " + keys;
        return complete(count) ? keys : ToolText.text("site_add", use) + "  ·  " + keys;
    }

    private static String key(KeyBinding binding) {
        int code = binding.getKeyCode();
        if (code == -100) return ToolText.text("site_left");
        if (code == -99) return ToolText.text("site_right");
        if (code == -98) return ToolText.text("site_middle");
        return GameSettings.getKeyDisplayString(code);
    }

    public void cancel() {
        if (!submitting && sample != null) sample.accept(null);
    }

    public boolean handOff() {
        if (completion == null) return false;
        Runnable next = completion;
        completion = null;
        next.run();
        return true;
    }

    public boolean ready() {
        return ready;
    }

    public boolean submitting() {
        return submitting;
    }

    public RoutePreviewMesh mesh() {
        return mesh;
    }

    public List<long[]> line(List<long[]> fallback) {
        if (line != null) return line;
        return site.path || site.axis || site.radius ? fallback : Collections.emptyList();
    }

    public void request(List<long[]> points, boolean finish) {
        if (!ready || submitting) return;
        ModelHandles snapshot = model();
        evaluated = points == snapshot.points ? snapshot : null;
        long ticket = ++revision;
        worker.getQueue().clear();
        line = null;
        problem = "";
        measurement = "";
        // 仅余两点时也能把三点圆弧改回折线；让新图的真实求值更新约束。
        boolean checkShape = !finish && arc && curveVersion != snapshot.graph && points.size() == 2;
        if (!enough(points.size()) && !checkShape) {
            mesh = null;
            updating = false;
            return;
        }
        SiteSample input;
        try {
            input = new SiteSample(snapshot.graph, points, firstOffset);
            if (site.path) measurement = input.elevation();
            else if (site.usesEndpoints()) measurement = SiteSample.measure(site, input.dx, input.dz);
        } catch (RuntimeException error) {
            fail(reason(error));
            return;
        }
        if (finish) {
            mesh = null;
            line = null;
        }
        submitting = finish;
        updating = true;
        worker.execute(() -> compute(ticket, input, finish));
    }

    private void compute(long ticket, SiteSample input, boolean finish) {
        BooleanSupplier active = () -> revision == ticket && !Thread.currentThread().isInterrupted();
        try {
            Evaluation result = compiler.evaluate(input.graph, GraphDraft.relative(input.points, input.origin),
                input.dx, input.dz, input.surface);
            if (!active.getAsBoolean()) return;
            if (!GraphDraft.fits(result.geometry.bounds, input.origin, height)) {
                client.post(() -> {
                    if (ticket == revision) fail(ToolText.text("bounds"));
                });
                return;
            }
            if (finish) {
                client.post(() -> {
                    if (ticket != revision || !current()) return;
                    if (sample != null) completion = () -> sample.accept(input);
                    else submit(result.geometry, input.origin);
                });
                return;
            }
            List<long[]> guide = input.guide(site, result);
            RoutePreviewMesh preview;
            try (ModelFiles files = new ModelFiles(session::cardFile, archives, active);
                ModelSources sources = new ModelSources(files, active, GraphDraft::transparent)) {
                sources.palette(palette);
                preview = RoutePreviewMesh.build(result.geometry, sources, input.origin, input.end(), active);
            }
            if (preview == null || !active.getAsBoolean()) return;
            client.post(() -> {
                if (ticket != revision || !current()) return;
                arc = result.arc;
                curveVersion = input.graph;
                line = guide;
                mesh = preview;
                updating = false;
            });
        } catch (IOException | RuntimeException error) {
            if (active.getAsBoolean()) client.post(() -> {
                if (ticket == revision) fail(reason(error));
            });
        }
    }

    private void submit(Geometry geometry, long[] origin) {
        ModelBlueprint model = new ModelBlueprint(player.getUniqueID(), name, geometry, palette, session::cardFile,
            archives, GraphDraft.PRESERVE, GraphDraft::transparent);
        if (recipe.pathBased()) model.pathProjection();
        delivery = new ModelDelivery(client, this::current, this::fail,
            id -> completion = () -> ToolPanels.openInstance(client, id, ""));
        delivery.place(model, Destination.PLACEMENT, GraphDraft.target(geometry.bounds, origin));
    }

    private static String reason(Exception error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private void fail(String reason) {
        if (delivery != null) delivery.close();
        delivery = null;
        mesh = null;
        submitting = false;
        updating = false;
        problem = reason;
    }

    public boolean hudProblem() {
        return !problem.isEmpty();
    }

    public String hudMode() {
        return next(model().points.size());
    }

    public String hudSummary(int points, boolean candidate) {
        return status(points, candidate, false);
    }

    String status(int points, boolean candidate) {
        return status(points, candidate, true);
    }

    private String status(int points, boolean candidate, boolean includeMode) {
        String title = sample == null ? name : ToolText.text("site_sample", name);
        String state = title;
        if (includeMode) state += "  ·  " + next(points);
        if (arc) state += "  ·  " + ToolText.text("route_arc", points);
        else if (site.path || site.points) state += "  ·  " + ToolText.text("site_count", points);
        if (!measurement.isEmpty()) state += "  ·  " + measurement;
        if (!problem.isEmpty()) return title + "  ·  " + problem;
        if (!ready) return title + "  ·  " + ToolText.text("loading");
        if (submitting) {
            String progress = ToolText.text(delivery != null && delivery.placing() ? "placing" : "model_preparing");
            if (delivery != null && delivery.progress() >= 0) progress += " " + delivery.progress() + "%";
            return title + "  ·  " + progress;
        }
        if (updating) return state + "  ·  " + ToolText.text("graph_preview_loading");
        if (mesh == null) return state;
        String label = candidate ? "site_candidate" : "model_blocks";
        return state + "  ·  " + ToolText.text(mesh.clipped ? "route_local" : label, mesh.blocks);
    }

    @Override
    public void close() {
        revision++;
        worker.shutdownNow();
        if (delivery != null) delivery.close();
    }
}
