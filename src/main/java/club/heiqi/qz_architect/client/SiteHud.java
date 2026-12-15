package club.heiqi.qz_architect.client;

import net.minecraft.client.Minecraft;

import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneHud;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneLabel;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.hud.SceneHud;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 现场绘制的只读浮层。取点后更新提示，正式宿主负责屏幕显隐和世界资源。 */
final class SiteHud {
    private static final SceneHudPlacement TOP =
        new SceneHudPlacement(SceneHudPlacement.Anchor.TOP_CENTER, 0, 12, 1);
    private static final SceneHudPlacement COMPACT =
        new SceneHudPlacement(SceneHudPlacement.Anchor.TOP_CENTER, 0, 4, .8f);

    private final ReactiveDomain domain;
    private final ToolController tools;
    private final Signal<String> mode, summary, controls;
    private final Signal<Boolean> problem;
    private MinecraftSceneHud hud;
    private ModelSurvey active;

    SiteHud(ReactiveDomain domain, ToolController tools) {
        this.domain = domain;
        this.tools = tools;
        mode = domain.signal("");
        summary = domain.signal("");
        controls = domain.signal("");
        problem = domain.signal(false);
    }

    void tick() {
        ModelSurvey survey = tools.survey();
        Minecraft mc = Minecraft.getMinecraft();
        if (survey == null || !survey.drawing() || mc.theWorld == null || mc.thePlayer == null) {
            active = null;
            if (hud != null) {
                MinecraftSceneHud closing = hud;
                hud = null;
                closing.close();
            }
            return;
        }
        if (mc.currentScreen != null || mc.gameSettings.hideGUI) return;
        survey.hints(this);
        active = survey;
        if (hud == null) {
            hud = new MinecraftSceneHud(domain, this::mount, () -> active == tools.survey()).register();
        }
    }

    void update(String mode, String summary, String controls, boolean problem) {
        this.mode.set(mode);
        this.summary.set(summary);
        this.controls.set(controls);
        this.problem.set(problem);
    }

    private void mount(ScenePageContext page) {
        SceneAppearance ui = new SceneAppearance(page, page.theme());
        // 小窗给两侧常驻信息和小地图留出余量，不随每次候选点的数字位数缩放。
        ReadableSignal<Boolean> compact = () -> {
            float em = page.theme().get().textStyle.logicalEm;
            return page.viewportWidth().get() < 64 * em || page.viewportHeight().get() < 34 * em;
        };
        SceneNode heading = SceneLayouts.wrap(10).size(Size.natural(), Size.natural());
        heading.add(SceneLabel.create(page, mode, () -> ui.colors.get().theme(1, 0xff65efd2, 0)));
        heading.add(SceneLabel.create(page, summary,
            () -> ui.colors.get().theme(1, problem.get() ? 0xffffb18c : 0xfff5f9ff, 0)));
        SceneNode body = SceneLayouts.centeredColumn(() -> compact.get() ? 2 : 4).add(heading);
        body.add(SceneLabel.create(page, controls, () -> ui.colors.get().theme(.86f, 0xffc3d5e3, 0))
            .bind(NodeBinding.value(() -> !controls.get().isEmpty(), SceneNode::visible)));
        SceneNode panel = ui.card(body, () -> 0xde101c29).own(ui.scope)
            .bind(NodeBinding.value(() -> compact.get() ? 5 : 9, SceneNode::padding))
            .size(Size.natural(), Size.natural());
        page.mountOwned(SceneHud.create(page, panel, () -> compact.get() ? COMPACT : TOP, SceneHud.Fit.CONTAIN));
    }
}
