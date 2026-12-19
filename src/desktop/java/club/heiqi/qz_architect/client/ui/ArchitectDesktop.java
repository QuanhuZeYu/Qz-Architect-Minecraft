package club.heiqi.qz_architect.client.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.uilib.host.desktop.DesktopPageServices;
import club.heiqi.uilib.host.desktop.DesktopWindow;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.localization.LocalizationBinding;
import club.heiqi.uilib.ui.scene.localization.LocalizationFlow;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsPage;

/** 本地模型与实例示例共用正式桌面宿主，文件和编辑历史归当前窗口。 */
public final class ArchitectDesktop {

    private ArchitectDesktop() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("请在建筑师桌面工作台中选择模型文件。");
        Path directory = Paths.get("architect-preview")
            .toAbsolutePath();
        Path models = Paths.get(System.getProperty("architect.models", "models")).toAbsolutePath().normalize();
        Files.createDirectories(directory);
        Files.createDirectories(models);
        ArchitectDiagnostics.initialize(directory.resolve("workbench.properties"));
        ContentSemantics semantics = ContentSemantics.snapshot();
        ClassLoader loader = ArchitectDesktop.class.getClassLoader();
        String languageCode = System.getProperty("architect.language", "zh_CN");
        try (LocalizationFlow language = new LocalizationFlow(
            languageCode,
            Locale.forLanguageTag(languageCode.replace('_', '-')),
            selected -> {
                java.io.InputStream input = loader
                    .getResourceAsStream("assets/qz_architect/lang/" + selected + ".lang");
                if (input == null) throw new java.io.FileNotFoundException("Architect language: " + selected);
                return input;
            })) {
            Preview[] screen = new Preview[1];
            try (DesktopWindow window = DesktopWindow.openWithServices(
                directory.resolve("desktop.yaml"),
                services -> screen[0] = new Preview(services, language, directory, models, semantics))) {
                while (!window.shouldClose()) {
                    window.frame();
                    if (screen[0] != null) screen[0].poll(window);
                }
            }
        }
    }

    private static final class Preview implements ScenePage {

        private enum Page {
            HOME,
            MODEL,
            INSTANCE,
            SETTINGS
        }

        private final DesktopPageServices services;
        private final LocalizationFlow language;
        private final Path directory;
        private final Path models;
        private final ContentSemantics semantics;
        private Signal<Page> selected;
        private Signal<Boolean> loadingLanguage;
        private Signal<List<SceneNode>> instance;
        private Signal<List<SceneNode>> model;
        private WorkbenchPreferences preferences;
        private DesktopGraph graph;
        private DesktopInstanceExample example;
        private InstancePanel panel;
        private ScenePageContext page;
        private PanelText text;
        private club.heiqi.uilib.ui.reactive.ReadableSignal<String> languageId;
        private SettingsPage settings;
        private boolean closed, closeRequested;
        private final java.util.concurrent.ExecutorService resources = new java.util.concurrent.ThreadPoolExecutor(
            1,
            1,
            0,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(2),
            task -> {
                Thread thread = new Thread(task, "architect-desktop-resources");
                thread.setDaemon(true);
                return thread;
            },
            new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

        Preview(DesktopPageServices services, LocalizationFlow language, Path directory, Path models,
            ContentSemantics semantics) {
            this.services = services;
            this.language = language;
            this.directory = directory;
            this.models = models;
            this.semantics = semantics;
        }

        @Override
        public void build(ScenePageContext page) {
            this.page = page;
            LocalizationBinding labels = page.localization(language);
            languageId = labels.language();
            loadingLanguage = page.domain().signal(false);
            text = (key, arguments) -> labels.snapshot()
                .get()
                .format("qz_architect.tools." + key, arguments);
            selected = page.domain()
                .signal(Page.HOME);
            instance = page.domain()
                .signal(Collections.emptyList());
            model = page.domain().signal(Collections.emptyList());
            preferences = new WorkbenchPreferences(page.domain(), ArchitectDiagnostics.dark(),
                ArchitectDiagnostics.opacity(), ArchitectDiagnostics.MIN_OPACITY, this::saveAppearance);
            PanelStyle ui = new PanelStyle(page, text, null, false, preferences);
            page.theme(this::theme);
            SceneNode menu = PanelStyle.full(PanelStyle.column());
            ui.surface(menu);
            Runnable close = () -> closeRequested = true;
            ui.header(menu, "desktop_title", "desktop_hint", close);
            SceneNode body = ui.scroll(menu);
            ui.button(body, () -> text.text("graph_editor"), PanelStyle.ActionStyle.PRIMARY,
                SceneCommand.of(() -> !closed, () -> edit(labels))).size(Size.fill(1), Size.natural());
            ui.heading(body, "desktop_examples");
            SceneNode examples = ui.grid(18);
            body.add(examples);
            ui.button(
                examples,
                () -> text.text("desktop_position"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(
                    () -> !closed,
                    () -> choose(DesktopInstanceExample.Scenario.CREATIVE, InstancePanel.Section.POSITION)))
                .size(Size.fill(1), Size.natural());
            ui.button(
                examples,
                () -> text.text("desktop_materials"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(
                    () -> !closed,
                    () -> choose(DesktopInstanceExample.Scenario.SURVIVAL, InstancePanel.Section.MATERIALS)))
                .size(Size.fill(1), Size.natural());
            for (DesktopInstanceExample.Scenario scenario : DesktopInstanceExample.Scenario.values()) {
                String key = "desktop_" + scenario.name()
                    .toLowerCase(Locale.ROOT);
                ui.button(
                    examples,
                    () -> text.text(key),
                    PanelStyle.ActionStyle.STANDARD,
                    SceneCommand.of(() -> !closed, () -> choose(scenario))).size(Size.fill(1), Size.natural());
            }
            SceneNode footer = ui.actions(ui.footer(menu));
            ui.button(
                footer,
                () -> text.text("desktop_settings"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> !closed, () -> selected.set(Page.SETTINGS)));
            ui.button(
                footer,
                () -> "中文 / English",
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand
                    .of(() -> !closed && !loadingLanguage.get(),
                        () -> selectLanguage("zh_CN".equals(languageId.get()) ? "en_US" : "zh_CN")));
            SceneNode home = ui.window(menu, close);
            home.bind(NodeBinding.value(() -> selected.get() == Page.HOME, SceneNode::visible));
            settings = new SettingsPage(services.settings(), this::home);
            SceneNode configuration = settings.create(page);
            configuration.bind(NodeBinding.value(() -> selected.get() == Page.SETTINGS, SceneNode::visible));
            SceneNode active = PanelStyle.full(PanelStyle.column())
                .gap(0)
                .bind(NodeBinding.value(() -> selected.get() == Page.INSTANCE, SceneNode::visible))
                .bind(NodeBinding.ownedChildren(instance));
            SceneNode workspace = PanelStyle.full(PanelStyle.column())
                .gap(0)
                .bind(NodeBinding.value(() -> selected.get() == Page.MODEL, SceneNode::visible))
                .bind(NodeBinding.ownedChildren(model));
            page.mountOwned(
                PanelStyle.full(PanelStyle.column())
                    .gap(0)
                    .add(home)
                    .add(configuration)
                    .add(workspace)
                    .add(active));
            services.onCloseRequested(
                complete -> page.domain()
                    .execute(() -> {
                        if (selected.get() == Page.SETTINGS) settings.requestClose(() -> closeWindow(complete));
                        else closeWindow(complete);
                    }));
            services.onReloadRequested(
                reload -> page.domain()
                    .execute(() -> {
                        selectLanguage(languageId.get());
                        if (selected.get() == Page.SETTINGS) settings.requestReload();
                        else reload.run();
                    }));
            page.own(() -> {
                closed = true;
                resources.shutdown();
                if (example != null) example.close();
            });
        }

        private SceneTheme theme() {
            Page current = selected.get();
            return current == Page.HOME || current == Page.MODEL ? SceneTheme.workbench(preferences.dark.get())
                : page.themeMode().get().sceneTheme();
        }

        private void edit(LocalizationBinding labels) {
            if (graph == null) {
                graph = new DesktopGraph(page, text, labels, models, semantics, preferences, this::home);
                model.set(Collections.singletonList(graph.root));
                // 节点工作台设置了自己的主题。恢复页面路由，让设置和实例示例仍跟随 UILib。
                page.theme(this::theme);
            }
            selected.set(Page.MODEL);
        }

        private void closeWindow(Runnable complete) {
            if (graph == null || !graph.needsAttention()) {
                complete.run();
                return;
            }
            if (selected.get() == Page.INSTANCE) home();
            selected.set(Page.MODEL);
            graph.requestClose(complete);
        }

        private void saveAppearance(boolean dark, int opacity, Consumer<String> done) {
            Consumer<String> finish = result -> page.domain().enqueue(() -> {
                if (!closed) done.accept(result);
            });
            resources.execute(() -> {
                try {
                    ArchitectDiagnostics.saveAppearance(dark, opacity);
                    finish.accept("");
                } catch (java.io.IOException failure) {
                    finish.accept(failure.toString());
                }
            });
        }

        private void poll(DesktopWindow window) {
            if (closeRequested && !window.shouldClose()) {
                closeRequested = false;
                window.requestClose();
                return;
            }
            if (closed || graph == null || !graph.editor.pending()) return;
            // 桌面事件与页面域由窗口线程驱动。挂载后再导航，空闲帧不进入状态域。
            page.domain().execute(() -> {
                if (!closed && selected.get() == Page.MODEL) graph.editor.poll();
            });
        }

        private void selectLanguage(String selected) {
            if (closed || loadingLanguage.get()) return;
            // 语言与工作台外观各自只保留一次在途请求，共用有界资源队列。
            loadingLanguage.set(true);
            CompletableFuture.runAsync(() -> {
                try {
                    language.select(selected);
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }, resources)
                .whenComplete(
                    (ignored, failure) -> page.domain()
                        .enqueue(() -> {
                            if (closed) return;
                            loadingLanguage.set(false);
                            if (failure != null) throw new IllegalStateException("桌面语言加载失败：" + selected, failure);
                            if (example != null) {
                                example.refreshLanguage();
                                if (panel != null) panel.poll();
                            }
                        }));
        }

        private void choose(DesktopInstanceExample.Scenario scenario) {
            choose(scenario, InstancePanel.Section.BUILD);
        }

        private void choose(DesktopInstanceExample.Scenario scenario, InstancePanel.Section initial) {
            if (example != null) example.close();
            example = new DesktopInstanceExample(page, directory, scenario, text, services.images());
            panel = new InstancePanel(page, example, example.id, text, this::home, initial);
            instance.set(Collections.singletonList(panel.node()));
            selected.set(Page.INSTANCE);
            panel.poll();
        }

        private void home() {
            if (example != null) {
                example.close();
                example = null;
            }
            panel = null;
            instance.set(Collections.emptyList());
            selected.set(Page.HOME);
        }
    }
}
