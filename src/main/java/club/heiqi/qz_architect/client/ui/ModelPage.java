package club.heiqi.qz_architect.client.ui;

import java.util.concurrent.RejectedExecutionException;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.content.ModelShape;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ModelBlueprint;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 建模只创建普通卡片与投影。材料、变换及施工始终由实例工作台接管。 */
final class ModelPage {

    private final ClientRuntime client;
    private final ToolSession session;
    private final World world;
    private final EntityPlayer player;
    private final int dimension;
    private final long[] target;
    private final ModelSamples samples;

    private ModelPage(ClientRuntime client, Minecraft mc, MovingObjectPosition hit) {
        this.client = client;
        session = client.session();
        world = mc.theWorld;
        player = mc.thePlayer;
        dimension = player.dimension;
        samples = new ModelSamples(player, hit);
        if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK) {
            ForgeDirection face = ForgeDirection.getOrientation(hit.sideHit);
            target = new long[] { hit.blockX + face.offsetX, hit.blockY + face.offsetY, hit.blockZ + face.offsetZ };
        } else {
            target = client.toolController().placementTarget();
        }
    }

    static void open(ClientRuntime client, MovingObjectPosition hit) {
        Minecraft mc = Minecraft.getMinecraft();
        ModelPage model = new ModelPage(client, mc, hit);
        client.enqueueUi(() -> {
            if (mc.currentScreen == null && model.current()) mc.displayGuiScreen(model.new Screen());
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

    private final class Surface implements AutoCloseable {

        private final ModelParameters parameters;
        private final ReadableSignal<ModelSamples.Sample> selected;
        private final Signal<Boolean> busy;
        private final Signal<String> feedback;
        private final Signal<Integer> progress;
        private ModelBlueprint generating;
        private BlueprintIdentity placing;
        private boolean closed;

        Surface(ScenePageContext page) {
            page.own(this);
            busy = page.domain().signal(false);
            feedback = page.domain().signal("");
            progress = page.domain().signal(-1);
            PanelStyle ui = new PanelStyle(page, ToolText::trackedText);
            SceneNode panel = PanelStyle.full(PanelStyle.column());
            ui.surface(panel);
            ui.header(panel, "model", "model_hint", this::leave);
            SceneNode body = ui.scroll(panel);
            SceneNode layout = PanelStyle.row(body);
            layout.bind(NodeBinding.value(() -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 42
                ? SceneNode.Axis.COLUMN : SceneNode.Axis.ROW, SceneNode::axis));
            SceneNode edit = ui.card(PanelStyle.cell(layout, 3));
            parameters = new ModelParameters(page, ui, edit, busy);
            selected = samples.picker(page, ui, edit, busy);
            SceneNode preview = ui.card(PanelStyle.cell(layout, 2));
            preview.add(ModelDiagram.create(page, parameters.shape));
            ui.text(preview, () -> {
                ModelShape shape = parameters.shape.get();
                return shape == null ? "" : ToolText.trackedText("size", shape.sizeX, shape.sizeY, shape.sizeZ);
            }, false);
            ui.text(preview, () -> {
                ModelShape shape = parameters.shape.get();
                return shape == null ? "" : ToolText.trackedText("model_blocks", ConstructionText.count(shape.blocks));
            }, false);
            ui.label(preview, "model_target", true, target[0], target[1], target[2]);
            SceneNode footer = ui.footer(panel);
            ui.text(footer, () -> validExtent() ? feedback.get() : ToolText.trackedText("bounds"), false);
            ui.progress(footer, progress);
            ui.button(ui.actions(footer), () -> ToolText.trackedText("model_preview"), PanelStyle.ActionStyle.PRIMARY,
                SceneCommand.of(() -> !busy.get() && selected.get() != null && parameters.shape.get() != null
                    && validExtent(), this::submit));
            page.mountOwned(PanelStyle.frame(page, panel).onEscape(() -> {
                leave();
                return true;
            }));
        }

        private boolean validExtent() {
            ModelShape shape = parameters.shape.get();
            if (shape == null) return true;
            long x = target[0] - shape.sizeX / 2, z = target[2] - shape.sizeZ / 2;
            return target[1] >= 0 && target[1] + shape.sizeY <= world.getHeight()
                && x >= -29999999 && x + shape.sizeX <= 30000000 && z >= -29999999 && z + shape.sizeZ <= 30000000;
        }

        private void submit() {
            if (closed || !current()) return;
            ModelShape shape = parameters.shape.get();
            ModelSamples.Sample sample = selected.get();
            String name = ToolText.text("model_name", parameters.name(), shape.sizeX, shape.sizeY, shape.sizeZ, sample.name());
            generating = new ModelBlueprint(player.getUniqueID(), name, shape, sample.material);
            busy.set(true);
            feedback.set(ToolText.text("model_saving"));
            try {
                QzArchitect.proxy.publishModel(session, generating, result -> client.post(() -> saved(result)));
                client.toolMotion().play(ToolAction.MODEL);
            } catch (IllegalArgumentException | IllegalStateException | RejectedExecutionException error) {
                failed(error.getMessage());
            }
        }

        private void saved(ToolSession.Outcome<BlueprintIdentity> result) {
            if (closed || !current()) return;
            generating = null;
            if (!result.success()) {
                failed(result.error);
                return;
            }
            placing = result.value;
            feedback.set(ToolText.text("placing"));
            progress.set(-1);
            try {
                // 沿用放置协议的正 Y 对齐：目标格为底面中心，不让玩家俯仰影响建模尺寸。
                session.place(placing, dimension, target, new double[] { 0, 1, 0 },
                    outcome -> client.post(() -> placed(outcome)));
            } catch (IllegalArgumentException | IllegalStateException error) {
                failed(error.getMessage());
            }
        }

        private void placed(ToolSession.Outcome<InstanceFacts> result) {
            if (closed || !current()) return;
            if (!result.success()) {
                failed(result.error);
                return;
            }
            client.covers().captured(session, placing);
            ToolPanels.openInstance(client, result.value.id, "");
        }

        private void failed(String reason) {
            feedback.set(placing == null ? reason : ToolText.text("model_saved_error", reason));
            generating = null;
            placing = null;
            progress.set(-1);
            busy.set(false);
        }

        void poll() {
            if (closed) return;
            if (!current()) {
                leave();
                return;
            }
            if (generating != null) progress.set(generating.percent());
            else if (placing != null && client.remote() != null) progress.set(client.remote().uploadProgress(placing));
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
            if (generating != null) generating.cancel();
        }
    }
}
