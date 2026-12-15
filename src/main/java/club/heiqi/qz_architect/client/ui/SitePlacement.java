package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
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
    private String problem = "";
    private String measurement = "";
    private List<long[]> line;
    private RoutePreviewMesh mesh;
    private ModelDelivery delivery;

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

    static void begin(ClientRuntime client, String name, ModelRecipe recipe, List<Path> archives,
        Interpretation[] palette, Consumer<SiteSample> sample, Consumer<String> failed) {
        Minecraft mc = Minecraft.getMinecraft();
        GuiScreen origin = mc.currentScreen;
        SitePlacement route = new SitePlacement(client, name, recipe, archives, palette, sample);
        client.enqueueUi(() -> {
            if (mc.currentScreen != origin) return;
            if (!route.current()) {
                failed.accept(ToolText.text("site_tool"));
                return;
            }
            mc.displayGuiScreen(null);
            if (mc.currentScreen != null) return;
            client.toolController().beginDrawing(route);
            if (route.site.path) route.worker.execute(route::prepare);
            else route.ready = true;
        });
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
                ready = true;
            });
        } catch (RuntimeException error) {
            client.post(() -> {
                if (current()) problem = reason(error);
            });
        }
    }

    public boolean preserveHeight() {
        return !site.path && (site.points || site.surface);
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
        return !site.path && !site.points && count >= 2;
    }

    public String next(int count) {
        if (complete(count)) return ToolText.text("site_confirm");
        if (arc) return ToolText.text("site_arc_" + count);
        return ToolText.text((count == 0 ? "site_start_" : "site_next_") + SiteSample.gesture(site));
    }

    public String controls(int count) {
        if (count == 0) return ToolText.text("site_begin");
        String finish = sample == null ? "site_finish" : "site_apply";
        String keys = ToolText.text("site_keys");
        if (enough(count)) keys = ToolText.text(finish) + "  ·  " + keys;
        return complete(count) ? keys : ToolText.text("site_add") + "  ·  " + keys;
    }

    public void cancel() {
        if (!submitting && sample != null) sample.accept(null);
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
        long ticket = ++revision;
        worker.getQueue().clear();
        line = null;
        problem = "";
        measurement = "";
        if (!enough(points.size())) {
            mesh = null;
            updating = false;
            return;
        }
        SiteSample input;
        try {
            input = new SiteSample(site, points);
            if (site.usesEndpoints()) measurement = SiteSample.measure(site, input.dx, input.dz);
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
            Evaluation result = compiler.evaluate(recipe.graph, GraphDraft.relative(input.points, input.origin),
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
                    if (sample != null) sample.accept(input);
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
        delivery = new ModelDelivery(client, this::current, this::fail);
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

    public String status(int points, boolean candidate) {
        String state = next(points);
        if (arc) state += "  ·  " + ToolText.text("route_arc", points);
        else if (site.path || site.points) state += "  ·  " + ToolText.text("site_count", points);
        else if (!measurement.isEmpty()) state += "  ·  " + measurement;
        if (!problem.isEmpty()) state = problem;
        else if (!ready) state = ToolText.text("loading");
        else if (submitting) {
            state = ToolText.text(delivery != null && delivery.placing() ? "placing" : "model_preparing");
            if (delivery != null && delivery.progress() >= 0) state += " " + delivery.progress() + "%";
        } else if (updating) state += "  ·  " + ToolText.text("graph_preview_loading");
        else if (mesh != null) {
            String label = candidate ? "site_candidate" : "model_blocks";
            state += "  ·  " + ToolText.text(mesh.clipped ? "route_local" : label, mesh.blocks);
        }
        String title = sample == null ? name : ToolText.text("site_sample", name);
        return title + "  ·  " + state;
    }

    @Override
    public void close() {
        revision++;
        worker.shutdownNow();
        if (delivery != null) delivery.close();
    }
}
