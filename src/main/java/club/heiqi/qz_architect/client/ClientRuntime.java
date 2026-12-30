package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;

import club.heiqi.qz_architect.client.item.ToolMotion;
import club.heiqi.qz_architect.client.ui.ToolText;
import club.heiqi.qz_architect.client.ui.WorkbenchPreferences;
import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.model.ModelFiles;
import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;
import club.heiqi.qz_architect.platform.forge.remote.ClientPeer;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;

/** 客户端输入/准备/绘制装配。预览与配置各有有界工作者，平台材质与 GL 工作回客户端线程。 */
public final class ClientRuntime {

    private ToolSession toolsSession;
    private ClientPeer remote;
    private final Path cardRoot;
    private final ToolMotion toolMotion = new ToolMotion();
    private final ToolController toolController = new ToolController(this);
    private final InstanceShortcuts shortcuts = new InstanceShortcuts(this);
    private PreviewCoordinator previews;
    private ClientInstanceWorkspace workspace;
    private SiteProjection projection;
    private SiteHud siteHud;
    private PlacementAssist placementAssist;
    private BlueprintCovers covers;
    private CaptureScene captureScene;

    public CaptureScene openCaptureScene() {
        if (captureScene != null) captureScene.close();
        captureScene = new CaptureScene(this);
        return captureScene;
    }

    void release(CaptureScene scene) {
        if (captureScene == scene) captureScene = null;
    }

    public BlueprintCovers covers() {
        return covers;
    }

    public ClientInstanceWorkspace workspace() {
        return workspace;
    }

    public SiteProjection projection() {
        return projection;
    }

    PreviewSession instancePreview(java.util.UUID instance) {
        return previews.instance(instance);
    }

    private PreviewSession visibleSession(InstanceFacts current) {
        return current != null && current.id.equals(workspace.selected().get()) ? matchingSession(current) : null;
    }

    /** 工作台配置先变化，预览按预算轮转同步。两者未对齐时不能使用旧分层或已经隐藏的格网。 */
    private PreviewSession matchingSession(InstanceFacts current) {
        if (current == null || !current.contentAvailable() || toolsSession == null || !toolsSession.ready()
            || current.id.equals(workspace.hidden()) || toolsSession.instances().find(current.id) != current) {
            return null;
        }
        InstanceView view = workspace.view(current.id);
        PreviewSession preview = previews.instance(current.id);
        if (view == null || !view.enabled || view.opacity == 0 || preview == null || preview.view != view
            || preview.facts != current || !preview.active || preview.closed || preview.failed || preview.transform == null) {
            return null;
        }
        return preview;
    }

    public SiteInspection.Cell pointed(InstanceFacts facts) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) return null;
        return ClientInstancePicking.pointed(facts, visibleSession(facts), mc.thePlayer.getPosition(1),
            mc.thePlayer.getLook(1), mc.objectMouseOver, distance);
    }

    /** 只接受网格中真正存在的投影或检查描边，不能用投影包围盒内的现场占位顶替。 */
    public boolean pinPivot(InstanceFacts current) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) return false;
        PreviewSession preview = visibleSession(current);
        PreviewPicking.Hit hit = ClientInstancePicking.projected(current, preview, mc.thePlayer.getPosition(1),
            mc.thePlayer.getLook(1), mc.objectMouseOver, distance, false);
        if (hit == null) return false;
        workspace.pin(current, hit.local);
        return true;
    }

    /** 世界快捷键只在已显示的投影网格中选最近的一格。先核实格位，再切工作对象。 */
    boolean pinTarget() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.objectMouseOver != null && mc.objectMouseOver.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY) {
            return false;
        }
        Vec3 eye = mc.thePlayer.getPosition(1), look = mc.thePlayer.getLook(1);
        double reach = mc.playerController.getBlockReachDistance();
        InstanceFacts picked = null;
        PreviewPicking.Hit nearest = null;
        for (PreviewSession preview : previews.visible()) {
            InstanceFacts item = preview.facts;
            if (item == null || item.dimension != mc.thePlayer.dimension || matchingSession(item) != preview) continue;
            PreviewPicking.Hit hit = ClientInstancePicking.projected(item, preview, eye, look, mc.objectMouseOver, reach, false);
            if (hit == null || nearest != null && (hit.distance > nearest.distance
                || hit.distance == nearest.distance && !item.id.equals(workspace.selected().get()))) continue;
            nearest = hit;
            picked = item;
        }
        if (picked == null) return false;
        workspace.select(picked.id);
        workspace.pin(picked, nearest.local);
        return true;
    }

    private long[] pivotCell;

    private long[] visiblePivot() {
        InstanceSnap snap = toolController.snap();
        if (snap != null && !snap.targeted()) return null;
        InstanceFacts current = workspace.facts().get();
        ClientInstanceWorkspace.Pivot pivot = workspace.pivot(current);
        if (pivot == null) return null;
        PreviewSession preview = visibleSession(current);
        if (preview == null) return null;
        PreviewPart.Key key = pivot.local;
        if (!preview.visibleCell(key.x, key.y, key.z) || !preview.inspectable(key)) return null;
        return pivot.world(preview.transform);
    }

    private long nextContentPoll;
    private boolean pollingContent;

    public club.heiqi.qz_architect.core.tool.ToolSession session() {
        return toolsSession;
    }

    public ToolController toolController() {
        return toolController;
    }

    public ToolMotion toolMotion() {
        return toolMotion;
    }

    /** 后台回执入队，UI 状态与节点由客户端状态域更新。 */
    public void post(Runnable action) {
        returned.add(action);
    }

    /** 只在后台按身份读取节点源与归档目录；游戏世界、工具和材料在回到客户端后绑定。 */
    public void loadModel(ToolSession expected, BlueprintIdentity id, BiConsumer<ModelRecipe, List<Path>> opened,
        Consumer<String> failure) {
        try {
            worker.execute(() -> {
                try {
                    ModelRecipe recipe = ModelRecipe.open(expected.cardFile(id), id, expected::ready);
                    List<Path> archives = ModelFiles.related(recipe.graph, imports.resolveSibling("models"),
                        expected::cardFile, expected::ready);
                    post(() -> opened.accept(recipe, archives));
                } catch (IOException | RuntimeException error) {
                    String reason = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                    post(() -> failure.accept(reason));
                }
            });
        } catch (RejectedExecutionException busy) {
            failure.accept("后台工作队列繁忙，请稍后重试");
        }
    }

    public ReadableSignal<Boolean> diagnosticsSaving() {
        return diagnosticsSaving;
    }

    /** 游戏级配置独立保存；后台写入配置事实源，回执在客户端域释放全局在途状态。 */
    public void configureDiagnostics(boolean debug, boolean efficiency, int toolReach, Consumer<Outcome<Void>> reply) {
        saveSettings(() -> ArchitectDiagnostics.save(debug, efficiency, toolReach, () -> true), reply);
    }

    private interface SaveSettings {
        void write() throws IOException;
    }

    public WorkbenchPreferences workbench() {
        return workbench;
    }

    private void saveSettings(SaveSettings settings, Consumer<Outcome<Void>> reply) {
        java.util.Objects.requireNonNull(reply, "配置回执");
        if (diagnosticsSaving.get()) throw new IllegalStateException("配置正在保存，请稍后重试");
        diagnosticsSaving.set(true);
        try {
            clientWriter.execute(() -> {
                Outcome<Void> result;
                try {
                    settings.write();
                    result = Outcome.ok(null);
                } catch (IOException | RuntimeException error) {
                    org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                        .error("建筑师配置保存失败", error);
                    result = Outcome.failed(
                        error.getMessage() == null ? error.getClass()
                            .getSimpleName() : error.getMessage());
                }
                Outcome<Void> fixed = result;
                post(() -> {
                    diagnosticsSaving.set(false);
                    reply.accept(fixed);
                });
            });
        } catch (RejectedExecutionException error) {
            diagnosticsSaving.set(false);
            throw new IllegalStateException("后台工作队列繁忙，请稍后重试", error);
        }
    }

    public ClientPeer remote() {
        return remote;
    }

    private void closeRemote() {
        if (remote != null) remote.close();
        remote = null;
    }

    private ToolSession currentSession(Minecraft mc) {
        if (mc.theWorld == null || mc.thePlayer == null) return null;
        if (mc.isSingleplayer()) {
            closeRemote();
            return club.heiqi.qz_architect.QzArchitect.proxy.session();
        }
        net.minecraft.network.NetworkManager connection = mc.thePlayer.sendQueue.getNetworkManager();
        if (!connection.isChannelOpen() || connection.isLocalChannel()) return null;
        if (remote == null || !remote.belongsTo(connection)) {
            closeRemote();
            remote = new ClientPeer(connection, cardRoot, this::post, covers::captured, ClientRuntime::tell, previews::changed);
        }
        remote.tick();
        return remote.session();
    }

    private void reconcileWorldPreviews(Minecraft mc, long deadline) {
        ToolSession available = currentSession(mc);
        if (available != null && !available.active()) available = null;
        if (available != toolsSession) {
            previews.clearWorld();
            closeAll();
            toolController.disconnected();
            toolsSession = available;
            covers.session(available);
        }
        workspace.update(toolsSession, mc.theWorld, mc.thePlayer,
            mc.thePlayer == null ? Integer.MIN_VALUE : mc.thePlayer.dimension);
        previews.reconcile(mc, distance, deadline);
    }

    /** 更新本地预览变换；平移复用网格，姿态变化由预览会话使模型失效，实例事实归服务器。 */
    void previewTransform(java.util.UUID instance, SpatialTransform transform) {
        PreviewSession preview = previews.instance(instance);
        if (preview != null) preview.transform = transform;
        previews.changed();
    }

    double[] grabPoint(java.util.UUID instance, net.minecraft.util.Vec3 eye, net.minecraft.util.Vec3 look) {
        PreviewSession preview = previews.instance(instance);
        return preview == null ? null : PreviewPicking.cell(preview, eye, look);
    }

    @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST, receiveCanceled = true)
    public void moveMouse(net.minecraftforge.client.event.MouseEvent event) {
        // 先观察本方释放，再仅接纳未取消的新输入；同步进入状态域决定消费，避免跨域读 Signal。
        uiDomain.execute(() -> handleMouse(event));
    }

    private void handleMouse(net.minecraftforge.client.event.MouseEvent event) {
        // 释放先于取消状态与滚轮早退归还本方按下；上游取消仍阻止一切新输入接纳。
        if (event.button >= 0 && !event.buttonstate && placementAssist.mouseInput(event.button, false)) {
            event.setCanceled(true);
        }
        if (event.isCanceled()) return;
        // Forge 鼠标事件早于原版按键登记，绘制动作按玩家的实际绑定接管。
        if (event.button >= 0 && event.buttonstate && toolController.drawingInput(event.button - 100)) {
            event.setCanceled(true);
            return;
        }
        if (event.dwheel != 0 && toolController.moveScroll(event.dwheel)) {
            event.setCanceled(true);
            return;
        }
        if (event.button == 1 && event.buttonstate && toolController.moveSubmit()) {
            event.setCanceled(true);
            return;
        }
        if (event.button >= 0 && event.buttonstate && placementAssist.mouseInput(event.button, true)) event.setCanceled(true);
    }

    @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST)
    public void assistKey(cpw.mods.fml.common.gameevent.InputEvent.KeyInputEvent event) {
        // 键盘保留原版 KeyBinding 接纳后的入口，与 Forge 鼠标共用按下归属和单次意图生命周期。
        uiDomain.execute(() -> {
            shortcuts.input();
            if (org.lwjgl.input.Keyboard.getEventKeyState()
                && toolController.drawingInput(org.lwjgl.input.Keyboard.getEventKey())) return;
            placementAssist.keyInput();
        });
    }

    @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST)
    public void shortcutMouse(cpw.mods.fml.common.gameevent.InputEvent.MouseInputEvent event) {
        uiDomain.execute(shortcuts::input);
    }

    @SubscribeEvent
    public void moveScreen(net.minecraftforge.client.event.GuiOpenEvent event) {
        uiDomain.execute(() -> {
            shortcuts.screenChanged();
            if (event.gui == null) return;
            toolController.cancelMove();
            placementAssist.cancel();
            workspace.clearMarker();
        });
    }

    /** 与抓取一样延后至宿主切屏边界；只标记世界格，不转动视角或移动工作对象。 */
    public void locate(ConstructionReport report, ConstructionIssue issue) {
        uiDomain.execute(() -> workspace.locate(report, issue));
        showMarker("issue_marker");
    }

    public void locate(InstanceFacts target, SiteInspection.Cell cell) {
        uiDomain.execute(() -> workspace.locate(target, cell));
        showMarker("materials_use_marker");
    }

    private void showMarker(String message) {
        Minecraft mc = Minecraft.getMinecraft();
        ClientInstanceWorkspace.CellMarker marker = workspace.marker();
        if (marker == null) return;
        StringJoiner offset = new StringJoiner(" · ");
        direction(offset, marker.x, mc.thePlayer.posX, "position_west", "position_east");
        direction(offset, marker.z, mc.thePlayer.posZ, "position_north", "position_south");
        direction(offset, marker.y, mc.thePlayer.boundingBox.minY, "issue_below", "issue_above");
        mc.displayGuiScreen(null);
        tell(ToolText.text(message, marker.x, marker.y, marker.z,
            offset.length() == 0 ? ToolText.text("issue_here") : offset.toString()));
    }

    private static void direction(StringJoiner offset, long cell, double player, String negative, String positive) {
        long delta = cell - (long) Math.floor(player);
        if (delta != 0) offset.add(ToolText.text(delta < 0 ? negative : positive) + " " + Math.abs(delta));
    }

    /** 文件事件与 stamp 校验由后台处理，回执在客户端帧释放查询状态。 */
    private void pollContentChanges() {
        long now = System.nanoTime();
        if (pollingContent || now < nextContentPoll) return;
        pollingContent = true;
        nextContentPoll = now + 250_000_000L;
        try {
            worker.execute(() -> {
                try {
                    content.pollChanges();
                } finally {
                    returned.add(() -> pollingContent = false);
                }
            });
        } catch (RejectedExecutionException error) {
            pollingContent = false;
        }
    }

    private final SharedContentAccess content;
    private final ThreadPoolExecutor worker;
    // 配置和导出各允许一次在途，另预留一项用于清理导出临时文件。
    private final ThreadPoolExecutor clientWriter = new ThreadPoolExecutor(
        1,
        1,
        0,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(3),
        r -> {
            Thread thread = new Thread(r, "Qz-Architect client writer");
            thread.setDaemon(true);
            return thread;
        });
    private boolean exporting;

    public MaterialExport beginExport(java.util.UUID instance) {
        if (exporting) throw new IllegalStateException("上一次导出仍在收尾，请稍后再试");
        exporting = true;
        return new MaterialExport(this, clientWriter, instance, () -> exporting = false);
    }

    private final ConcurrentLinkedQueue<Runnable> returned = new ConcurrentLinkedQueue<>();
    // 读片回执仍占用原流水槽。帧间只接收这条队列，不提前执行交互、文件或世界回调。
    private final ConcurrentLinkedQueue<Runnable> previewReturned = new ConcurrentLinkedQueue<>();
    private final Map<Integer, PreviewSession> sessions = new LinkedHashMap<>();
    private final PreviewPlanner planner = new PreviewPlanner();
    private final PreviewBackend backend = new PreviewBackend();

    public double[] handleView(double[] previous) {
        return backend.handleView(previous);
    }
    private final ReactiveDomain uiDomain = ReactiveDomain.direct();
    private club.heiqi.uilib.ui.reactive.Signal<Integer> resourceRevision;
    private club.heiqi.uilib.ui.reactive.Signal<Integer> previewRevision;
    private Signal<Boolean> diagnosticsSaving;
    private WorkbenchPreferences workbench;
    private long appearanceRevision;
    private final IResourceManagerReloadListener reload = manager -> returned.add(() -> {
        backend.invalidateShaders();
        resourceRevision.set(resourceRevision.get() + 1);
        invalidatePreviews();
    });

    /** stitch 完成后再淘汰旧 UV；资源 reload 的通知可能早于图集重排。 */
    @SubscribeEvent
    public void texturesStitched(net.minecraftforge.client.event.TextureStitchEvent.Post event) {
        if (event.map.getTextureType() == 0) invalidatePreviews();
    }

    private void invalidatePreviews() {
        covers.invalidate();
        if (captureScene != null) captureScene.invalidate();
        for (PreviewSession preview : sessions.values()) preview.invalidate();
    }

    /** 注册版本是变化信号；每个客户端机会只比较标量，变化时统一释放旧网格。 */
    private void refreshAppearanceCapabilities() {
        club.heiqi.qz_architect.client.extension.ArchitectClientExtensions.publishResources();
        long revision = backend.appearanceRevision();
        if (revision == appearanceRevision) return;
        appearanceRevision = revision;
        invalidatePreviews();
    }

    public club.heiqi.uilib.ui.reactive.ReadableSignal<Integer> resourcesRevision() {
        return resourceRevision;
    }

    public club.heiqi.uilib.ui.reactive.ReadableSignal<Integer> previewRevision() {
        return previewRevision;
    }

    public String previewProblem(java.util.UUID instance) {
        previewRevision.get();
        PreviewSession preview = previews.instance(instance);
        if (preview == null) return "";
        if (preview.failed) return preview.status;
        StringBuilder text = new StringBuilder();
        if (preview.workset.limited()) text.append("图形工作集已达容量，已保留近处结果");
        else if (preview.workset.hasOutlines()) text.append("远景已简化，优先显示近处细节");
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (PreviewPart.Key key : preview.workset.visibleParts()) {
            PreviewBackend.Mesh mesh = preview.meshes.get(key);
            if (mesh == null) continue;
            for (PreviewBackend.Problem issue : mesh.reasons.values()) {
                String line = "orientation".equals(issue.stage) ? issue.reason : issue.identity + "：" + issue.reason;
                if (!seen.add(line)) continue;
                if (text.length() > 0) text.append("\n");
                text.append(line);
                if (seen.size() >= 3) return text.toString();
            }
        }
        return text.toString();
    }

    public boolean previewFailed(java.util.UUID instance) {
        previewRevision.get();
        PreviewSession preview = previews.instance(instance);
        return preview != null && preview.failed;
    }

    void previewChanged() {
        previewRevision.set(previewRevision.get() + 1);
    }

    public void retryPreview(java.util.UUID instance) {
        if (toolsSession == null || !toolsSession.ready()) throw new IllegalStateException("工具会话已关闭");
        PreviewSession preview = previews.instance(instance);
        if (preview == null || preview.closed) return;
        preview.invalidate();
        if (preview.lease != null) {
            retireLease(preview.lease);
            preview.lease = null;
        }
        preview.failed = false;
        preview.status = "等待准备";
        previewRevision.set(previewRevision.get() + 1);
    }

    void previewFailed(PreviewSession preview, String reason) {
        preview.failed = true;
        preview.active = false;
        preview.invalidate();
        if (preview.lease != null) {
            retireLease(preview.lease);
            preview.lease = null;
        }
        preview.status = reason;
        previewRevision.set(previewRevision.get() + 1);
        tell("预览 " + preview.id + " " + reason);
    }

    private final ConcurrentLinkedQueue<Runnable> uiActions = new ConcurrentLinkedQueue<>();

    public ReactiveDomain uiDomain() {
        return uiDomain;
    }

    /** 延后切页，保持原开页资格核验，并让输入事件先完成自身结算。 */
    public void enqueueUi(Runnable action) {
        uiActions.add(action);
    }

    private int nextId;

    int nextPreviewId() {
        return ++nextId;
    }

    void registerPreview(PreviewSession preview) {
        sessions.put(preview.id, preview);
        previews.added(preview);
    }

    private boolean cacheClearPending;
    private PreviewPreparation preparation;
    private static final int ACQUIRE_LIMIT = 16;
    // 新租约受在途上限与关闭积压背压；可见用途独立保留，关闭积压来自既有租约和已提交任务。
    private int acquiringLeases, retiringLeaseCount;
    private boolean closingLeases;
    private final java.util.ArrayDeque<SharedContentAccess.Lease> retiringLeases = new java.util.ArrayDeque<>();
    private double distance = 96;
    private long budgetNanos = 2_000_000;
    private long frameRemainder;
    public final Path imports;

    public ClientRuntime(Path directory) throws IOException {
        club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.installTextures();
        uiDomain.execute(() -> {
            resourceRevision = uiDomain.signal(0);
            previewRevision = uiDomain.signal(0);
            diagnosticsSaving = uiDomain.signal(false);
            workbench = new WorkbenchPreferences(uiDomain, ArchitectDiagnostics.dark(), ArchitectDiagnostics.opacity(),
                ArchitectDiagnostics.MIN_OPACITY, (dark, opacity, finished) -> saveSettings(
                    () -> ArchitectDiagnostics.saveAppearance(dark, opacity),
                    result -> finished.accept(result.success() ? "" : result.error)));
            projection = new SiteProjection(this);
            siteHud = new SiteHud(uiDomain, toolController);
            workspace = new ClientInstanceWorkspace(uiDomain, () -> {
                pivotCell = null;
                previews.changed();
            }, () -> {
                pivotCell = null;
                shortcuts.deselected();
                projection.stop();
            });
        });
        Files.createDirectories(directory);
        imports = directory.resolve("qz-architect/imports");
        Files.createDirectories(imports);
        cardRoot = directory.resolve("qz-architect/cards");
        content = new SharedContentAccess(cardRoot);
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), r -> {
            Thread thread = new Thread(r, "Qz-Architect preview reader");
            thread.setDaemon(true);
            return thread;
        });
        uiDomain.execute(() -> covers = new BlueprintCovers(this, worker, content, planner, backend));
        preparation = new PreviewPreparation(
            worker,
            previewReturned::add,
            planner,
            backend,
            this::previewFailed,
            this::previewChanged);
        previews = new PreviewCoordinator(this, backend, preparation);
        placementAssist = new PlacementAssist(this, worker);
        appearanceRevision = backend.appearanceRevision();
        club.heiqi.qz_architect.client.ui.ToolText.install(resourcesRevision());
        ((IReloadableResourceManager) Minecraft.getMinecraft()
            .getResourceManager()).registerReloadListener(reload);
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance()
            .bus()
            .register(this);
    }

    public int open(Path file) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) throw new IllegalStateException("需要进入客户端世界");
        if (sessions.size() >= 16) throw new IllegalStateException("开发会话上限16，请先关闭会话");
        PreviewSession s = new PreviewSession(++nextId, mc.thePlayer.dimension);
        s.source = file.toAbsolutePath()
            .normalize();
        registerPreview(s);
        long x = (long) Math.floor(mc.thePlayer.posX), y = (long) Math.floor(mc.thePlayer.posY),
            z = (long) Math.floor(mc.thePlayer.posZ);
        s.openingAnchor = new long[] { x, y, z };
        acquire(s, x, y, z);
        return s.id;
    }

    void acquire(PreviewSession session) {
        if (session.transform == null) {
            acquire(session, session.openingAnchor[0], session.openingAnchor[1], session.openingAnchor[2]);
        } else {
            acquire(session, session.transform.anchor(SpatialTransform.Axis.X),
                session.transform.anchor(SpatialTransform.Axis.Y), session.transform.anchor(SpatialTransform.Axis.Z));
        }
    }

    private void acquire(PreviewSession s, long x, long y, long z) {
        if (s.opening || acquiringLeases >= ACQUIRE_LIMIT || retiringLeaseCount != 0) return;
        s.opening = true;
        acquiringLeases++;
        Path acquiredSource = s.source;
        try {
            worker.execute(() -> {
                SharedContentAccess.Lease lease = null;
                try {
                    lease = content.acquirePreview(acquiredSource);
                    long[] size = lease.read(r -> new long[] { r.sizeX(), r.sizeY(), r.sizeZ() });
                    if (s.expectedContent != null && (!s.expectedContent.equals(lease.identity()) || size[0] != s.sx
                        || size[1] != s.sy
                        || size[2] != s.sz)) throw new IOException("本体身份或尺寸与实例事实不一致");
                    SharedContentAccess.Lease result = lease;
                    lease = null;
                    returned.add(() -> {
                        acquiringLeases--;
                        s.opening = false;
                        // 文件租约归用途与来源路径所有，mode/reload 改变外观代次后仍可接收同一来源的租约。
                        if (s.closed || sessions.get(s.id) != s || !acquiredSource.equals(s.source)) {
                            retireLease(result);
                            return;
                        }
                        if (!result.valid()) {
                            retireLease(result);
                            previewFailed(s, "取得期间文件变化，请在蓝图浏览器重新读取预览");
                            return;
                        }
                        if (s.transform == null) s.opened(result, size, x, y, z);
                        else {
                            s.lease = result;
                            s.status = "局部准备中";
                        }
                        debugTell(
                            "预览 " + s.id + "：" + result.identity() + "，范围 " + size[0] + "×" + size[1] + "×" + size[2]);
                    });
                } catch (Exception e) {
                    if (lease != null) {
                        closeLeaseNow(lease);
                        lease = null;
                    }
                    String reason = e.getMessage();
                    boolean missing = java.nio.file.Files.notExists(acquiredSource);
                    if (!missing) org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                        .error("预览本体打开失败 session=" + s.id + " source=" + acquiredSource, e);
                    returned.add(() -> {
                        acquiringLeases--;
                        s.opening = false;
                        if (s.closed || sessions.get(s.id) != s || !acquiredSource.equals(s.source)) return;
                        if (missing && remote != null && s.expectedContent != null) {
                            remote.sourceRemoved(s.expectedContent, acquiredSource);
                            close(s.id);
                        } else {
                            previewFailed(s, "失败：" + reason);
                        }
                    });
                } finally {
                    if (lease != null) closeLeaseNow(lease);
                }
            });
        } catch (RejectedExecutionException e) {
            acquiringLeases--;
            s.opening = false;
            s.status = "等待准备";
        }
    }

    public PreviewSession session(int id) {
        PreviewSession s = sessions.get(id);
        if (s == null) throw new IllegalArgumentException("不存在的预览会话");
        return s;
    }

    public void close(int id) {
        PreviewSession s = sessions.remove(id);
        if (s != null) {
            previews.removed(s);
            s.closed = true;
            s.invalidate();
            if (s.lease != null) {
                retireLease(s.lease);
                s.lease = null;
            }
            preparation.discardObsolete();
        }
        if (sessions.isEmpty()) {
            backend.close();
            cacheClearPending = true;
            submitCacheClear();
        }
    }

    private void closeAll() {
        for (Integer id : new ArrayList<>(sessions.keySet())) close(id);
        preparation.discardObsolete();
    }

    private void submitCacheClear() {
        if (!cacheClearPending) return;
        try {
            worker.execute(planner::clear);
            cacheClearPending = false;
        } catch (RejectedExecutionException e) {/* 保留清理需求，下个客户端帧重新提交后台缓存清理。 */}
    }

    public void configureDistance(double value) {
        if (!Double.isFinite(value) || value <= 0 || value > 512) throw new IllegalArgumentException("展示距离需在(0,512]内");
        distance = value;
        previews.changed();
    }

    public void configureBudget(double ms) {
        if (!Double.isFinite(ms) || ms <= 0 || ms > 50) throw new IllegalArgumentException("准备预算需在(0,50]毫秒内");
        // 正预算至少给首通道一次推进机会，零只表示本帧已耗尽。
        budgetNanos = Math.max(1L, (long) (ms * 1_000_000));
    }

    @SubscribeEvent
    public void disconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        returned.add(() -> {
            if (remote != null && !remote.belongsTo(event.manager)) return;
            closeRemote();
            previews.clearWorld();
            closeAll();
            toolsSession = null;
            covers.session(null);
            workspace.update(null, null, null, Integer.MIN_VALUE);
            shortcuts.deselected();
            placementAssist.cancel();
            toolController.disconnected();
            backend.clearSelection();
        });
    }

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        // 切屏位于状态域外：旧页 close 的顶层清理必须完成，才能同步 initGui 取得下一页原生输入桥。
        // 本轮消费起点已有动作；切页或状态回调追加的动作在下一 tick 执行。
        for (int count = uiActions.size(); count > 0; count--) {
            Runnable action = uiActions.poll();
            if (action != null) action.run();
        }
        uiDomain.execute(this::advanceClient);
    }

    private void advanceClient() {
        long deadline = System.nanoTime() + budgetNanos;
        submitLeaseClosures();
        submitCacheClear();
        pollContentChanges();
        long receiving = System.nanoTime();
        receiveReturned(receiving + Math.max(0, deadline - receiving) / 4);
        refreshAppearanceCapabilities();
        Minecraft mc = Minecraft.getMinecraft();
        long now = System.nanoTime();
        reconcileWorldPreviews(mc, now + Math.max(0, deadline - now) / 4);
        toolController.tick();
        toolMotion.prune();
        shortcuts.tick();
        placementAssist.tick();
        prepareToolSelection(mc);
        siteHud.tick();
        if (mc.theWorld == null || mc.thePlayer == null) {
            pivotCell = null;
            projection.stop();
            previews.clearWorld();
            if (!sessions.isEmpty()) closeAll();
            return;
        }
        long start = System.nanoTime();
        if (captureScene != null) {
            captureScene.advance(backend, start + Math.max(0, deadline - start) / 2);
            start = System.nanoTime();
        }
        covers.advance(start + Math.max(0, deadline - start) / 2);
        long previewDeadline = projection.running() ? deadline - Math.max(0, deadline - System.nanoTime()) / 4 : deadline;
        previews.advance(mc, distance, previewDeadline, () -> receiveReturned(previewDeadline));
        projection.tick(deadline);
        pivotCell = visiblePivot();
    }

    private void receiveReturned(long deadline) {
        receive(returned, deadline);
        // 即使世界已关闭，也要让在途读片归还槽位。
        receive(previewReturned, deadline);
    }

    private static void receive(ConcurrentLinkedQueue<Runnable> queue, long deadline) {
        // 各队至少接收一条已排队回执，避免租约或流水槽被耗尽的预算长期卡住。
        Runnable next;
        do {
            next = queue.poll();
            if (next == null) return;
            next.run();
        } while (System.nanoTime() < deadline);
    }

    private void prepareToolSelection(Minecraft mc) {
        EntityLivingBase eye = mc.renderViewEntity;
        if (mc.theWorld == null || mc.thePlayer == null || eye == null) {
            backend.clearSelection();
            return;
        }
        int range = (int) Math.max(16, Math.min(distance, mc.gameSettings.renderDistanceChunks * 16L));
        ModelSurvey survey = toolController.survey();
        if (survey != null) {
            survey.preview(mc, backend, toolController, range);
            return;
        }
        net.minecraft.item.ItemStack held = mc.thePlayer.getHeldItem();
        boolean selecting = held != null
            && held.getItem() == club.heiqi.qz_architect.platform.forge.ArchitectTools.CAPTURE;
        if (!selecting && toolController.captureState() == ToolController.CaptureState.EDITING) {
            backend.clearSelection();
            return;
        }
        club.heiqi.qz_architect.core.capture.CaptureProgress progress = null;
        java.util.UUID captureId = toolController.captureId();
        if (toolsSession != null && captureId != null)
            for (club.heiqi.qz_architect.core.tool.ToolSession.CaptureStatus status : toolsSession.captures())
                if (captureId.equals(status.id)) {
                    progress = status.progress;
                    break;
                }
        // 格网窗口跟随预览配置与宿主可视距离；已处理前缀的区域轮廓保持完整。
        backend.prepareSelection(toolController.previewSelection(), progress, eye.posX, eye.posY, eye.posZ, range);
    }

    /** 已有网格的排序和上传优先。每个绘制帧只将剩余准备预算交给有效租约上的局部任务。 */
    @SubscribeEvent
    public void renderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            // 同一帧可能有多个世界绘制通道。尚无通道时不在帧末建模。
            frameRemainder = -1;
            return;
        }
        long available = frameRemainder;
        frameRemainder = 0;
        if (available > 0 && captureScene != null) {
            long stop = System.nanoTime() + available;
            uiDomain.execute(() -> captureScene.advance(backend, stop));
            available = stop - System.nanoTime();
        }
        if (available <= 0 || !returned.isEmpty() || !previews.canAdvanceFrame()) return;
        if (previewReturned.isEmpty() && !preparation.hasFrameWork()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) return;
        long deadline = System.nanoTime() + available;
        uiDomain.execute(() -> previews.advanceFrame(deadline, () -> receive(previewReturned, deadline)));
    }

    @SubscribeEvent
    public void renderHand(RenderHandEvent event) {
        ModelSurvey survey = toolController.survey();
        if (survey != null && survey.drawing()
            && (survey.owns(Minecraft.getMinecraft().currentScreen) || survey.viewing())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void render(RenderWorldLastEvent event) {
        EntityLivingBase eye = Minecraft.getMinecraft().renderViewEntity;
        if (eye == null) return;
        double t = event.partialTicks;
        double x = eye.lastTickPosX + (eye.posX - eye.lastTickPosX) * t;
        double y = eye.lastTickPosY + (eye.posY - eye.lastTickPosY) * t;
        double z = eye.lastTickPosZ + (eye.posZ - eye.lastTickPosZ) * t;
        backend.selection(x, y, z);
        long available = frameRemainder < 0 ? budgetNanos : frameRemainder;
        frameRemainder = backend.render(previews.visible(), workspace.hidden(), x, y, z, available);
        if (workspace.hidden() != null) return;
        backend.site(projection.overlay(), x, y, z);
        boolean visible = backend.pivot(pivotCell, x, y, z);
        InstanceSnap snap = toolController.snap();
        if (snap != null) snap.displayed(visible ? pivotCell : null);
        backend.marker(workspace.marker(), x, y, z);
    }

    public String inspect(int id) {
        // 客户端命令不自动进入状态域；现有direct域同步执行整段按需诊断。
        String[] result = new String[1];
        uiDomain.execute(() -> result[0] = inspectInDomain(id));
        return java.util.Objects.requireNonNull(result[0], "预览诊断未在所属状态域同步完成");
    }

    private String inspectInDomain(int id) {
        uiDomain.checkAccess();
        PreviewSession s = session(id);
        return s.id + " "
            + s.status
            + " mode="
            + s.mode
            + " opacity="
            + s.opacity
            + "，资源 resourceRevision="
            + resourceRevision.get()
            + " appearanceRevision="
            + backend.appearanceRevision()
            + " "
            + s.inspectResources()
            + "，"
            + preparation.inspect()
            + "，"
            + backend.inspect();
    }

    void retireLease(SharedContentAccess.Lease lease) {
        retiringLeases.addLast(lease);
        retiringLeaseCount++;
        submitLeaseClosures();
    }

    private void submitLeaseClosures() {
        if (closingLeases || retiringLeases.isEmpty()) return;
        List<SharedContentAccess.Lease> closing = new ArrayList<>(retiringLeases);
        try {
            worker.execute(() -> {
                try {
                    for (SharedContentAccess.Lease lease : closing) closeLeaseNow(lease);
                } finally {
                    post(() -> {
                        retiringLeaseCount -= closing.size();
                        closingLeases = false;
                        submitLeaseClosures();
                    });
                }
            });
            closingLeases = true;
            retiringLeases.clear();
        } catch (RejectedExecutionException error) {/* 保留租约所有权，下轮重试关闭；关闭回执归还后恢复取得新租约。 */}
    }

    private static void closeLeaseNow(SharedContentAccess.Lease lease) {
        try {
            lease.close();
        } catch (IOException | RuntimeException e) {
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                .error("关闭蓝图读取失败", e);
        }
    }

    private static void debugTell(String text) {
        if (club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics.debugEnabled()) tell(text);
    }

    static void tell(String text) {
        if (Minecraft.getMinecraft().thePlayer != null)
            Minecraft.getMinecraft().thePlayer.addChatMessage(new ChatComponentText(text));
    }
}
