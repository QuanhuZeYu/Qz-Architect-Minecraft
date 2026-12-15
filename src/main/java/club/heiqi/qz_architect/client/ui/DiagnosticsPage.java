package club.heiqi.qz_architect.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.proxy.ClientProxy;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.control.SceneSlider;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.settings.SettingsFields;
import club.heiqi.uilib.ui.settings.SettingsTemplate;

/**
 * 配置草稿归页面；保存独立于世界与页面，回执更新范围限于仍在前台的同一页。
 * 工具选点与运行诊断共用设置模板和保存草稿。
 */
public final class DiagnosticsPage {

    private DiagnosticsPage() {}

    static void open(ClientRuntime client) {
        Minecraft mc = Minecraft.getMinecraft();
        GuiScreen parent = mc.currentScreen;
        client.enqueueUi(() -> { if (mc.currentScreen == parent) mc.displayGuiScreen(new Screen(client, parent)); });
    }

    /** Forge 通过公开的 GuiScreen 父页构造器反射进入，与浏览器入口共用整个页面。 */
    public static final class Screen extends MinecraftSceneScreen {

        private final Surface[] surface;

        public Screen(GuiScreen parent) {
            this(((ClientProxy) QzArchitect.proxy).clientRuntime(), parent);
        }

        private Screen(ClientRuntime client, GuiScreen parent) {
            this(client, parent, new Surface[1]);
        }

        private Screen(ClientRuntime client, GuiScreen parent, Surface[] surface) {
            super(client.uiDomain(), page -> new Surface(page, client, parent, surface));
            this.surface = surface;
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
        private final GuiScreen parent;
        private final Signal<Boolean> debug, efficiency;
        private final Signal<String> toolReach;
        private final Signal<String> message;
        private String problem = "";
        private boolean closed, leaving, edited;

        Surface(ScenePageContext page, ClientRuntime client, GuiScreen parent, Surface[] surface) {
            // 先登记 Surface 身份，供挂载时立即求值的 enabled 绑定核验。
            this.client = client;
            this.parent = parent;
            surface[0] = this;
            page.own(this);
            debug = page.domain()
                .signal(ArchitectDiagnostics.debugEnabled());
            efficiency = page.domain()
                .signal(ArchitectDiagnostics.efficiencyEnabled());
            toolReach = page.domain()
                .signal(Integer.toString(ArchitectDiagnostics.toolReach()));
            message = page.domain()
                .signal("");
            // 保存中的页面可关闭并重开；新页未编辑时，在共享保存完成后接收最新事实。
            page.domain()
                .effect(page.scope(), () -> {
                    if (!client.diagnosticsSaving()
                        .get() && !edited) {
                        debug.set(ArchitectDiagnostics.debugEnabled());
                        efficiency.set(ArchitectDiagnostics.efficiencyEnabled());
                        toolReach.set(Integer.toString(ArchitectDiagnostics.toolReach()));
                    }
                });
            new SettingsTemplate(() -> ToolText.trackedText("settings_title"))
                .labels(() -> ToolText.trackedText("close"), () -> ToolText.trackedText("settings_sections"))
                .section("picking", () -> ToolText.trackedText("settings_picking"),
                    () -> ToolText.trackedText("settings_picking_hint"), SceneIconButton.Symbol.SLIDERS, this::picking)
                .section("diagnostics", () -> ToolText.trackedText("settings_diagnostics"),
                    () -> ToolText.trackedText("settings_hint"), SceneIconButton.Symbol.SLIDERS, this::fields)
                .notice(status())
                .action(() -> ToolText.trackedText("settings_defaults"), SceneCommand.of(this::editable, this::defaults), false)
                .action(() -> ToolText.trackedText("cancel"), SceneCommand.of(this::current, this::leave), false)
                .action(saveLabel(), SceneCommand.of(this::canSave, this::save), true)
                .onClose(this::leave)
                .build(page);
        }

        private SceneNode picking(ScenePageContext page) {
            int min = ArchitectDiagnostics.MIN_TOOL_REACH;
            int max = ArchitectDiagnostics.MAX_TOOL_REACH;
            ReadableSignal<String> label = () -> ToolText.trackedText("settings_tool_reach");
            ReadableSignal<Integer> reach = () -> ArchitectDiagnostics.parseToolReach(toolReach.get());
            // 滑杆与精确输入共用距离草稿，输入中的无效值不交给滑杆修正。
            SceneNode input = new SettingsFields(page).text(label, () -> ToolText.trackedText("settings_tool_reach_hint"),
                toolReach, next -> edit(toolReach, next), this::editable,
                () -> reach.get() == null ? ToolText.trackedText("settings_tool_reach_error", min, max) : "");
            SceneNode slider = SceneSlider.create(page, () -> {
                Integer value = reach.get();
                return new SceneSlider.Model(min, max, 1, value == null ? min : value, editable() && value != null);
            }, value -> edit(toolReach, Long.toString(Math.round(value))), value -> {})
                .bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(label.get()).build()));
            return PanelStyle.column().add(input).add(slider);
        }

        private SceneNode fields(ScenePageContext page) {
            SettingsFields fields = new SettingsFields(page);
            SceneNode content = PanelStyle.column()
                .bind(NodeBinding.value(() -> PanelStyle.em(page), SceneNode::gap));
            content.add(toggle(fields, "settings_debug", debug));
            content.add(toggle(fields, "settings_efficiency", efficiency));
            return content;
        }

        private SceneNode toggle(SettingsFields fields, String key, Signal<Boolean> value) {
            return fields.toggle(() -> ToolText.trackedText(key), () -> ToolText.trackedText(key + "_hint"),
                value, next -> edit(value, next), this::editable, () -> "");
        }

        private ReadableSignal<String> saveLabel() {
            return () -> ToolText.trackedText(
                client.diagnosticsSaving()
                    .get() ? "settings_saving" : "settings_save");
        }

        private ReadableSignal<String> status() {
            return () -> {
                if (client.diagnosticsSaving()
                    .get()) return ToolText.trackedText("settings_saving");
                String current = message.get();
                return current.isEmpty() ? "" : ToolText.trackedText(current, problem);
            };
        }

        private <T> void edit(Signal<T> value, T next) {
            if (editable()) {
                edited = true;
                value.set(next);
                message.set("");
            }
        }

        private boolean current() {
            GuiScreen active = Minecraft.getMinecraft().currentScreen;
            return !closed && !leaving && active instanceof Screen && ((Screen) active).surface[0] == this;
        }

        private boolean editable() {
            return current() && !client.diagnosticsSaving()
                .get();
        }

        private void defaults() {
            if (!editable()) return;
            edited = true;
            debug.set(false);
            efficiency.set(false);
            toolReach.set(Integer.toString(ArchitectDiagnostics.DEFAULT_TOOL_REACH));
            message.set("settings_defaults_pending");
        }

        private boolean canSave() {
            return editable() && ArchitectDiagnostics.parseToolReach(toolReach.get()) != null;
        }

        private void save() {
            Integer reach = ArchitectDiagnostics.parseToolReach(toolReach.get());
            if (!editable() || reach == null) return;
            message.set("");
            try {
                client.configureDiagnostics(debug.get(), efficiency.get(), reach, result -> {
                    if (!current()) return;
                    if (result.success()) {
                        edited = false;
                        message.set("settings_saved");
                    } else {
                        problem = result.error;
                        message.set("settings_save_failed");
                    }
                });
            } catch (IllegalStateException error) {
                problem = error.getMessage();
                message.set("settings_save_failed");
            }
        }

        private void leave() {
            if (!current()) return;
            leaving = true;
            client.enqueueUi(() -> {
                GuiScreen active = Minecraft.getMinecraft().currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) Minecraft.getMinecraft()
                    .displayGuiScreen(parent);
            });
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
