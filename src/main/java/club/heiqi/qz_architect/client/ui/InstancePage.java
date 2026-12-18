package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.InstanceSnap;
import club.heiqi.qz_architect.client.MaterialExport;
import club.heiqi.qz_architect.client.SiteProjection;
import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageSource;

/** 游戏入口保留点选身份与屏幕生命周期，呈现复用同一 InstancePanel。 */
final class InstancePage {

    private InstancePage() {}

    static void open(ClientRuntime client, UUID instance, String feedback, ItemStack held, boolean picked) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null || !mc.thePlayer.isEntityAlive()) return;
        GuiScreen origin = mc.currentScreen;
        World world = mc.theWorld;
        EntityPlayer player = mc.thePlayer;
        int dimension = player.dimension;
        ToolSession session = client.session();
        client.enqueueUi(() -> {
            if (mc.currentScreen != origin || mc.theWorld != world
                || mc.thePlayer != player
                || !player.isEntityAlive()
                || player.dimension != dimension
                || client.session() != session
                || session == null
                || !session.ready()) return;
            if (held != null && player.getHeldItem() != held) return;
            Screen screen = new Screen(client, instance, feedback);
            mc.displayGuiScreen(screen);
            if (picked && mc.currentScreen == screen) {
                client.uiDomain().execute(() -> {
                    if (instance.equals(client.workspace().selected().get())) {
                        client.toolMotion().play(ToolAction.PICK);
                    }
                });
            }
            if (held != null) client.post(() -> {
                if (mc.currentScreen == screen && screen.surface[0] != null && player.getHeldItem() == held) {
                    screen.surface[0].panel.findHeld();
                }
            });
        });
    }

    static InstancePanel panel(ScenePageContext page, ClientRuntime client, UUID instance, Runnable back,
        Runnable close, InstancePanel.Section initial) {
        client.workspace().select(instance);
        return new InstancePanel(page, new GamePort(client), instance, ToolText::trackedText, back, close, initial,
            client.workbench());
    }

    private static final class Screen extends MinecraftSceneScreen {

        private final ClientRuntime client;
        private final Surface[] surface;

        Screen(ClientRuntime client, UUID instance, String feedback) {
            this(client, instance, feedback, new Surface[1]);
        }

        private Screen(ClientRuntime client, UUID instance, String feedback, Surface[] surface) {
            super(client.uiDomain(), page -> surface[0] = new Surface(page, client, instance, feedback));
            this.client = client;
            this.surface = surface;
        }

        @Override
        public void updateScreen() {
            if (ToolPanels.leaveDeadScreen(this)) return;
            super.updateScreen();
            client.post(() -> { if (surface[0] != null) surface[0].poll(); });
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

    private static final class Surface implements AutoCloseable {

        private final ClientRuntime client;
        private final InstancePanel panel;

        Surface(ScenePageContext page, ClientRuntime client, UUID instance, String feedback) {
            this.client = client;
            panel = InstancePage.panel(page, client, instance, this::leave, this::leave, InstancePanel.Section.BUILD);
            // 关屏由 scene scope 在状态域内释放；GuiScreen 回调中直接清理会在 Signal 写入时中断关屏。
            page.own(this);
            page.mountOwned(panel.node());
            panel.poll();
            panel.feedback(feedback);
        }

        void poll() {
            panel.poll();
        }

        private void leave() {
            client.enqueueUi(() -> {
                GuiScreen active = Minecraft.getMinecraft().currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) Minecraft.getMinecraft()
                    .displayGuiScreen(null);
            });
        }

        @Override
        public void close() {
            panel.close();
        }
    }

    /** 固定本次点选的世界、玩家、维度与会话身份，旧页面回执在身份失效后丢弃。 */
    private static final class GamePort implements InstancePort {

        private final ClientRuntime client;
        private final ToolSession session;
        private final World world;
        private final EntityPlayer player;
        private final int dimension;
        private final HorizontalFacing forward;
        private final Map<String, MaterialDisplay> materials = new LinkedHashMap<>(16, .75f, true);
        private long materialBytes;
        private final Signal<MaterialPresentation.Window> presentation;
        private final club.heiqi.uilib.ui.reactive.ReadableSignal<club.heiqi.qz_architect.core.construction.ConstructionStatus> constructionSource;

        GamePort(ClientRuntime client) {
            this.client = client;
            Minecraft mc = Minecraft.getMinecraft();
            world = mc.theWorld;
            player = mc.thePlayer;
            dimension = player.dimension;
            session = client.session();
            presentation = client.uiDomain().signal(null);
            constructionSource = null;
            forward = HorizontalFacing.fromYaw(player.rotationYaw);
        }

        private GamePort(GamePort parent,
            club.heiqi.uilib.ui.reactive.ReadableSignal<club.heiqi.qz_architect.core.construction.ConstructionStatus> source) {
            client = parent.client; session = parent.session; world = parent.world; player = parent.player;
            dimension = parent.dimension; forward = parent.forward;
            presentation = client.uiDomain().signal(null);
            constructionSource = source;
        }

        @Override
        public InstancePort materialScope(
            club.heiqi.uilib.ui.reactive.ReadableSignal<club.heiqi.qz_architect.core.construction.ConstructionStatus> source) {
            return new GamePort(this, source);
        }

        @Override
        public ToolSession session() {
            return session;
        }

        @Override
        public club.heiqi.qz_architect.client.ClientInstanceWorkspace workspace() {
            return client.workspace();
        }

        @Override
        public boolean canAssist() { return current(); }

        @Override
        public boolean hasWorldView() { return true; }

        @Override
        public String instanceName(InstanceFacts facts) {
            return club.heiqi.qz_architect.QzArchitect.proxy.instanceName(session, facts.content);
        }

        @Override
        public void turned(int turns) {
            client.toolMotion().play(turns > 0 ? ToolAction.TURN : ToolAction.REVERSE);
        }

        @Override
        public int dimension() {
            return dimension;
        }

        @Override
        public boolean current() {
            Minecraft mc = Minecraft.getMinecraft();
            return mc.theWorld == world && mc.thePlayer == player
                && player.dimension == dimension
                && client.session() == session;
        }

        @Override
        public boolean creative() {
            return player.capabilities.isCreativeMode;
        }

        @Override
        public void post(Runnable action) {
            client.post(action);
        }

        @Override
        public boolean supportsExport() { return true; }

        @Override
        public MaterialExport beginExport(UUID instance) {
            return client.beginExport(instance);
        }

        @Override
        public ToolSession.Query materialPreparationPresentation(UUID instance, String query,
            club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
            java.util.function.Consumer<ToolSession.Outcome<MaterialPresentation.Page>> reply) {
            if (!current()) throw new IllegalStateException("材料查询页面所属世界已变化");
            return club.heiqi.qz_architect.QzArchitect.proxy.materialPreparationPresentation(session, instance, query, filter, cursor, reply);
        }

        @Override
        public ToolSession.Query constructionPresentation(UUID instance,
            club.heiqi.qz_architect.core.construction.ConstructionStatus source, int firstRow,
            java.util.function.Consumer<ToolSession.Outcome<MaterialPresentation.UsagePage>> reply) {
            if (!current()) throw new IllegalStateException("材料查询页面所属世界已变化");
            return club.heiqi.qz_architect.QzArchitect.proxy.constructionPresentation(session, instance, source, firstRow, reply);
        }

        @Override
        public void presentMaterials(MaterialPresentation.Window value) {
            MaterialPresentation.Window previous = presentation.get();
            if (previous == value) return;
            // 数量叠合复用描述list，不因同页库存刷新丢弃图标；换页或供给代次则撤销旧显示缓存。
            if (previous == null || value == null || previous.descriptors() != value.descriptors()) {
                materials.clear();
                materialBytes = 0;
            }
            presentation.set(value);
        }

        private MaterialPresentation.Descriptor descriptor(MaterialDemand.Row material) {
            MaterialPresentation.Window current = presentation.get();
            if (constructionSource != null && current instanceof MaterialPresentation.UsagePage
                && ((MaterialPresentation.UsagePage) current).source != constructionSource.get()) return null;
            return current == null ? null : current.find(material);
        }

        @Override
        public Object materialVisualRevision(MaterialDemand.Row material) {
            return descriptor(material);
        }

        @Override
        public int materialLanguage() {
            return client.resourcesRevision().get();
        }

        @Override
        public boolean supportsHeldMaterial() { return true; }

        @Override
        public Materials.Source heldMaterial() throws IOException {
            if (!current()) return null;
            ItemStack stack = player.getHeldItem();
            MaterialContainer.Key key = ForgeStoredItems.key(stack);
            return key == null ? null : new Materials.Source(player.inventory.currentItem, key.key, key.identity,
                key.damage, key.tag(), key.identity, stack.stackSize);
        }

        @Override
        public String materialName(MaterialDemand.Row material) {
            ToolText.track();
            MaterialPresentation.Descriptor descriptor = descriptor(material);
            if (descriptor != null && !"item".equals(descriptor.unit)) return descriptor.label;
            MaterialDisplay display = materialDisplay(material);
            if (display.stack == null) return display.problem.isEmpty() ? material.identity + ":" + material.damage
                : MaterialItemView.fallbackName(material, display.problem);
            try {
                return display.stack.getDisplayName();
            } catch (RuntimeException failure) {
                return MaterialItemView.fallbackName(material, displayFailure(material, "物品名称读取失败", failure));
            }
        }

        @Override
        public String materialTooltip(MaterialDemand.Row material) {
            ToolText.track();
            MaterialPresentation.Descriptor descriptor = descriptor(material);
            if (descriptor != null && (!"item".equals(descriptor.unit) || !descriptor.problem.isEmpty())) {
                String unit = descriptor.unit.isEmpty() ? ToolText.text("construction_material_unit_unknown")
                    : "mb".equals(descriptor.unit) ? "mB" : descriptor.unit;
                return descriptor.label + "\n" + ToolText.text("construction_material_unit") + "：" + unit
                    + (descriptor.problem.isEmpty() ? "" : "\n" + descriptor.problem);
            }
            MaterialDisplay display = materialDisplay(material);
            if (display.stack == null) return display.problem.isEmpty() ? material.identity + ":" + material.damage
                : MaterialItemView.fallbackName(material, display.problem);
            try {
                Minecraft mc = Minecraft.getMinecraft();
                StringBuilder text = new StringBuilder();
                for (Object line : display.stack.getTooltip(player, mc.gameSettings.advancedItemTooltips)) {
                    if (text.length() > 0) text.append('\n');
                    // 卡片与背包组件接收纯文字；图标原生格式仍由 UILib 图片服务维护。
                    text.append(net.minecraft.util.StringUtils.stripControlCodes(String.valueOf(line)));
                }
                return text.toString();
            } catch (RuntimeException failure) {
                return MaterialItemView.fallbackName(material, displayFailure(material, "物品提示读取失败", failure));
            }
        }

        @Override
        public String materialUnit(MaterialDemand.Row material) {
            MaterialPresentation.Descriptor descriptor = descriptor(material);
            if (descriptor != null) return descriptor.unit;
            Object item = Item.itemRegistry.getObject(material.identity);
            return item instanceof Item && material.identity.equals(Item.itemRegistry.getNameForObject(item)) ? "item" : "";
        }

        /** 只缓存精确物品，不缓存语言文字；工作集有界，数量与语言更新复用宿主栈。 */
        private MaterialDisplay materialDisplay(MaterialDemand.Row material) {
            String key = material.key();
            MaterialPresentation.Descriptor descriptor = descriptor(material);
            MaterialDisplay existing = materials.get(key);
            if (existing != null && existing.descriptor == descriptor
                && (existing.material == material || existing.material.compareItem(material) == 0)) {
                existing.material = material;
                return existing;
            }
            if (existing != null) {
                materials.remove(key);
                materialBytes -= existing.material.memoryBytes();
            }
            MaterialDisplay display;
            try {
                // 描述只交付真实图标物品；没有displayItem的资源保持无图标，不按单位伪造容器。
                MaterialDemand.Row icon = descriptor == null ? (materialUnit(material).isEmpty() ? null : material) : descriptor.displayItem;
                ItemStack stack = icon == null ? null : ForgeStoredItems.restore(icon);
                String problem = descriptor == null ? "" : descriptor.problem;
                display = new MaterialDisplay(material, stack, stack == null
                    ? MaterialItemView.unavailable(material, descriptor == null ? material.identity + ":" + material.damage : descriptor.label)
                    : new MinecraftItemSource(stack), problem);
            } catch (IOException | RuntimeException failure) {
                String problem = displayFailure(material, "物品资料恢复失败", failure);
                display = new MaterialDisplay(material, null, MaterialItemView.unavailable(material, problem), problem);
            }
            display.descriptor = descriptor;
            Iterator<MaterialDisplay> oldest = materials.values()
                .iterator();
            int limit = MaterialDemand.MAX_ROWS + Materials.MAX_ROWS + Materials.MAX_SOURCES + 1;
            long byteLimit = MaterialDemand.MAX_PAGE_BYTES + Materials.MAX_PAGE_BYTES + MaterialDemand.MAX_DATA_BYTES;
            while (oldest.hasNext()
                && (materials.size() >= limit || materialBytes + material.memoryBytes() > byteLimit)) {
                MaterialDisplay removed = oldest.next();
                materialBytes -= removed.material.memoryBytes();
                oldest.remove();
            }
            materials.put(key, display);
            materialBytes += material.memoryBytes();
            return display;
        }

        private String displayFailure(MaterialDemand.Row material, String stage, Exception failure) {
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                .error(
                    stage + " identity=" + material.identity + " damage=" + material.damage + " key=" + material.key(),
                    failure);
            return stage + "："
                + failure.getClass()
                    .getSimpleName()
                + (failure.getMessage() == null ? "" : "：" + failure.getMessage());
        }

        private static final class MaterialDisplay {

            MaterialDemand.Row material;
            MaterialPresentation.Descriptor descriptor;
            final ItemStack stack;
            final ImageSource image;
            final String problem;

            MaterialDisplay(MaterialDemand.Row material, ItemStack stack, ImageSource image, String problem) {
                this.material = material;
                this.stack = stack;
                this.image = image;
                this.problem = problem;
            }
        }

        @Override
        public club.heiqi.uilib.ui.scene.image.ImageService images() {
            return MinecraftImageServices.shared()
                .images();
        }

        @Override
        public ImageSource materialImage(MaterialDemand.Row material) {
            return materialDisplay(material).image;
        }

        @Override
        public HorizontalFacing forward() {
            return forward;
        }

        @Override
        public String previewProblem(UUID instance) {
            return client.previewProblem(instance);
        }

        @Override
        public boolean previewFailed(UUID instance) {
            return client.previewFailed(instance);
        }

        @Override
        public void retryPreview(UUID instance) {
            client.retryPreview(instance);
        }

        @Override
        public SiteInspection.Cell pointed(InstanceFacts facts) {
            return current() ? client.pointed(facts) : null;
        }

        @Override
        public boolean supportsPivot() {
            return true;
        }

        @Override
        public boolean pinPivot(InstanceFacts facts) {
            return current() && client.pinPivot(facts);
        }

        @Override
        public SiteProjection projection() {
            return client.projection();
        }

        @Override
        public boolean canLocate() {
            return current() && player.isEntityAlive();
        }

        @Override
        public void locate(ConstructionReport report, ConstructionIssue issue, java.util.function.BooleanSupplier active) {
            locate(active, () -> client.locate(report, issue));
        }

        @Override
        public ToolSession.Query materialUse(InstanceFacts target, MaterialDemand.Row material,
            java.util.function.Consumer<ToolSession.Outcome<SiteInspection.Cell>> reply) {
            return club.heiqi.qz_architect.QzArchitect.proxy
                .materialUse(session, target.id, target.revision, material, reply);
        }

        @Override
        public void locate(InstanceFacts target, SiteInspection.Cell cell, java.util.function.BooleanSupplier active) {
            locate(active, () -> client.locate(target, cell));
        }

        private void locate(java.util.function.BooleanSupplier active, Runnable show) {
            Minecraft mc = Minecraft.getMinecraft();
            GuiScreen origin = mc.currentScreen;
            client.enqueueUi(() -> {
                if (!active.getAsBoolean() || !canLocate() || mc.currentScreen != origin) return;
                show.run();
            });
        }

        @Override
        public boolean canGrab() {
            return current() && client.toolController()
                .canGrab();
        }

        @Override
        public void grab(InstanceFacts instance, InstanceSnap snap, java.util.function.BooleanSupplier active,
            java.util.function.Consumer<String> failure) {
            Minecraft mc = Minecraft.getMinecraft();
            GuiScreen origin = mc.currentScreen;
            client.enqueueUi(() -> {
                if (!active.getAsBoolean() || !current() || mc.currentScreen != origin) return;
                try {
                    client.toolController()
                        .beginMove(instance, snap);
                    mc.displayGuiScreen(null);
                } catch (IllegalArgumentException | IllegalStateException error) {
                    client.post(
                        () -> { if (current() && mc.currentScreen == origin) failure.accept(error.getMessage()); });
                }
            });
        }
    }
}
