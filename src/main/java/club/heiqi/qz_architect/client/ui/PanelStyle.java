package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControlMetrics;
import club.heiqi.uilib.ui.scene.control.SceneDensity;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneGrid;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.control.SceneLabel;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneSlider;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTextPolicy;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.geometry.SceneShape;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.EntranceOptions;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.text.FontStyle;

/** 页面共用的视觉层级与空间规则；输入、绘制和动效仍由 UILib 标准控件负责。 */
final class PanelStyle {

    enum ActionStyle {
        STANDARD,
        PRIMARY,
        DANGER,
        QUIET
    }

    private static final FontStyle HEADING = new FontStyle(600, FontStyle.Posture.NORMAL);
    private final ScenePageContext page;
    private final SceneAppearance appearance;
    final PanelText text;
    private final Signal<Boolean> peeking;
    private final ToolMark tool;
    private final boolean sceneAvailable;
    private final WorkbenchPreferences preferences;
    private final Signal<Boolean> styling;
    private final ReadableSignal<Integer> opacity;
    private final SceneNode opacitySlider;

    PanelStyle(ScenePageContext page, PanelText text) {
        this(page, text, null, false, null);
    }

    PanelStyle(ScenePageContext page, PanelText text, ToolMark tool, boolean sceneAvailable, WorkbenchPreferences preferences) {
        this.page = page;
        this.tool = tool;
        this.sceneAvailable = sceneAvailable;
        this.preferences = preferences;
        styling = page.domain().signal(false);
        if (preferences != null) page.theme(() -> SceneTheme.workbench(preferences.dark.get()));
        peeking = page.domain().signal(false);
        this.text = java.util.Objects.requireNonNull(text);
        // 按舒适密度的基准字号判断，避免密度变化反过来触发自己的断点。
        page.density(() -> {
            float em = page.themeMode().get().sceneTheme().textStyle.logicalEm;
            boolean compact = page.viewportHeight().get() < em * 40 || page.viewportWidth().get() < em * 52;
            return compact ? SceneDensity.COMPACT : SceneDensity.COMFORTABLE;
        });
        appearance = new SceneAppearance(page, page.theme());
        if (preferences == null) {
            opacitySlider = null;
            opacity = () -> 100;
        } else {
            opacitySlider = SceneSlider.create(page, () -> new SceneSlider.Model(preferences.minimum, 100, 1,
                preferences.opacity.get(), true), value -> {},
                value -> preferences.apply(preferences.dark.get(), (int) Math.round(value)))
                .bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text.text("panel_opacity")).build()));
            ReadableSignal<SceneSlider.Preview> preview = SceneSlider.preview(opacitySlider);
            opacity = page.domain().computed(appearance.scope, () -> preview.get().active
                ? (int) Math.round(preview.get().value) : preferences.opacity.get());
        }
    }

    ReadableSignal<Integer> opacity() {
        return opacity;
    }

    static SceneNode column() {
        return new SceneNode().size(Size.fill(1), Size.natural())
            .gap(6);
    }

    // 普通行通过节点 axis 动态换轴，复用同一组子节点。
    static SceneNode row(int gap) {
        return column().axis(SceneNode.Axis.ROW)
            .gap(gap);
    }

    static SceneNode row(SceneNode parent) {
        SceneNode node = row(8);
        parent.add(node);
        return node;
    }

    static SceneNode cell(SceneNode parent) {
        return cell(parent, 1);
    }

    static SceneNode cell(SceneNode parent, int weight) {
        SceneNode node = column().size(
            Size.fill(weight)
                .bounds(1, Integer.MAX_VALUE),
            Size.natural());
        parent.add(node);
        return node;
    }

    static SceneNode full(SceneNode node) {
        return node.size(node.width(), Size.fill(1));
    }

    static int em(ScenePageContext page) {
        return Math.max(
            1,
            Math.round(
                page.theme()
                    .get().textStyle.logicalEm));
    }

    static NodeBinding viewportClip(ScenePageContext page) {
        return NodeBinding.value(() -> page.theme().get().metrics(SceneControlMetrics.Kind.CARD).radius,
            (node, radius) -> node.clip(SceneShape.roundRect(radius)));
    }

    // 宿主尺寸为 framebuffer 像素；安全边距同时跟随窗口和字号，所有页面共用同一内容宽度。
    private static int inset(ScenePageContext page, int available, int percent) {
        return Math.min(available / 4, Math.max(Math.max(8, em(page) * 3 / 4), available * percent / 100));
    }

    static boolean shortViewport(ScenePageContext page) {
        return page.viewportHeight()
            .get() < em(page) * 48;
    }

    static int panelWidth(ScenePageContext page) {
        int width = page.viewportWidth()
            .get();
        return Math.max(1, width - 2 * inset(page, width, 2));
    }

    private static int panelHeight(ScenePageContext page) {
        int height = page.viewportHeight()
            .get();
        return Math.max(1, height - 2 * inset(page, height, 3));
    }

    private SceneNode pane(SceneNode content) {
        return PanelSurface.card(appearance, content, opacity);
    }

    SceneNode workspace(SceneNode content) {
        return full(pane(content));
    }

    /** 浮层盖在正文之上，保留独立衬底，避免下方的参数透进候选列表。 */
    SceneNode popup(SceneNode content) {
        return full(appearance.card(inset(content), () -> appearance.colors.get().background,
            () -> appearance.colors.get().border)).bind(viewportClip(page));
    }

    <K> SceneNode pages(ReadableSignal<List<SceneTabs.Tab<K>>> tabs, ReadableSignal<K> selected, Consumer<K> change) {
        return SceneTabs
            .create(page, tabs, selected, change, new SceneTabs.Options().variant(SceneTabs.Variant.SEGMENTED))
            .node();
    }

    /** 仅收起工作面，保留草稿、滚动位置和当前页；世界仍由游戏屏幕管理。 */
    SceneNode window(SceneNode content, Runnable close) {
        return window(content, () -> false).onEscape(() -> {
            if (!resume()) close.run();
            return true;
        });
    }

    boolean resume() {
        if (!peeking.get() && styling.get()) {
            styling.set(false);
            return true;
        }
        if (!peeking.get()) return false;
        peeking.set(false);
        return true;
    }

    SceneNode window(SceneNode content, ReadableSignal<Boolean> naturalHeight) {
        SceneNode normal = frame(page, content, naturalHeight, opacity)
            .bind(NodeBinding.value(() -> !peeking.get(), SceneNode::visible));
        SceneNode reveal = column()
            .bind(NodeBinding.value(() -> panelWidth(page), (node, width) -> node.size(Size.fixed(width), node.height())))
            .bind(NodeBinding.value(() -> panelHeight(page), (node, height) -> node.size(node.width(), Size.fixed(height))));
        SceneNode bar = bar(reveal);
        cell(bar);
        button(bar, () -> text.text("resume_editing"), ActionStyle.PRIMARY, SceneCommand.of(peeking::get, this::resume));
        return SceneLayouts.overlay().add(normal).add(SceneLayouts.center(reveal)
            .bind(NodeBinding.value(peeking, SceneNode::visible)));
    }

    static SceneNode frame(ScenePageContext page, SceneNode content) {
        return frame(page, content, () -> false, () -> 100);
    }

    /** 材料表有最小高度；极短窗口保留工作区高度，超出部分由外层滚动。 */
    private static SceneNode frame(ScenePageContext page, SceneNode content, ReadableSignal<Boolean> naturalHeight,
        ReadableSignal<Integer> opacity) {
        content.bind(
            NodeBinding.value(
                () -> {
                    int height = Math.max(em(page) * 26, panelHeight(page) - 2);
                    // 材料区的工具栏与最小表格预算共同参与自然测量，超出窗口时交给既有整页滚动。
                    return naturalHeight.get() ? Size.natural().bounds(height, Integer.MAX_VALUE) : Size.fixed(height);
                },
                (node, height) -> node.size(Size.fill(1), height)));
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        SceneNode surface = PanelSurface.panel(appearance, content, opacity)
            .padding(1)
            .own(appearance.scope);
        SceneNode viewport = SceneScrollArea.create(page, surface)
            .node();
        viewport.bind(
            NodeBinding.value(() -> panelWidth(page), (node, width) -> node.size(Size.fixed(width), node.height())));
        viewport.bind(
            NodeBinding.value(() -> panelHeight(page), (node, height) -> node.size(node.width(), Size.fixed(height))));
        viewport.bind(
            SceneMotion.enter(
                () -> new EntranceOptions(
                    page.theme()
                        .get().spatialMotion,
                    page.theme()
                        .get().feedbackMotion,
                    0,
                    em(page))));
        return full(column()).gap(0)
            .add(SceneLayouts.center(viewport));
    }

    static String shortId(UUID id) {
        String value = id.toString();
        return value.substring(0, 8) + "…" + value.substring(value.length() - 4);
    }

    // 主背景统一由 frame 负责；内部 pane 在同一表面上叠加轻量分区。
    void surface(SceneNode node) {
        own(node).gap(0);
    }

    SceneNode own(SceneNode node) {
        return node.own(appearance.scope);
    }

    private SceneNode attach(SceneNode parent, SceneNode node) {
        parent.add(node);
        return node;
    }

    private SceneNode nonempty(SceneNode node, ReadableSignal<String> text) {
        return node.bind(
            NodeBinding.value(
                () -> !text.get()
                    .isEmpty(),
                SceneNode::visible));
    }

    SceneNode text(SceneNode parent, ReadableSignal<String> text, boolean muted) {
        return attach(parent, nonempty(appearance.label(text, muted ? .9f : 1, muted), text));
    }

    SceneNode text(SceneNode parent, String text, boolean muted) {
        return text(parent, () -> text, muted);
    }

    SceneNode ellipsis(SceneNode parent, ReadableSignal<String> text, boolean muted) {
        // 自然宽会把长标题铺到相邻的操作区；省略号以分配给正文的实际列宽为准。
        return attach(parent, nonempty(appearance.ellipsis(text, muted ? .9f : 1, muted), text)
            .size(Size.fill(1), Size.natural()));
    }

    SceneNode label(SceneNode parent, String key, boolean muted, Object... args) {
        return text(parent, () -> text.text(key, args), muted);
    }

    SceneNode heading(SceneNode parent, String key) {
        return strong(parent, () -> text.text(key), 1.05f).size(Size.natural(), Size.natural());
    }

    SceneNode card(SceneNode parent) {
        SceneNode content = inset(column()).bind(NodeBinding.value(() -> Math.max(6, em(page) / 2), SceneNode::gap));
        attach(parent, pane(content));
        return content;
    }

    /** 网格先测量每列内容，再让同一行的底板一起延伸到最高列。 */
    SceneNode gridCard(SceneNode grid) {
        SceneNode content = inset(column()).gap(12);
        grid.add(workspace(content));
        return content;
    }

    /** 分栏的底板共用外边线；滚动只发生在底板内，栏间不重复预留页边距。 */
    SceneNode scrollingPane(SceneNode parent, int weight) {
        SceneNode pane = full(column());
        parent.add(workspace(pane).size(Size.fill(weight), Size.fill(1)));
        return scroll(pane);
    }

    SceneNode tile(SceneNode parent) {
        SceneNode content = column().gap(6).padding(12);
        attach(parent, pane(content));
        return content;
    }

    SceneNode button(SceneNode parent, ReadableSignal<String> text, ActionStyle style, SceneCommand command) {
        SceneNode node;
        if (style == ActionStyle.DANGER) {
            SceneNode content = SceneLabel.create(
                page,
                text,
                () -> appearance.colors.get()
                    .theme(1, appearance.colors.get().error, 0));
            node = appearance.action(text, content, command, SceneAppearance.Role.OUTLINE, () -> false);
        } else node = appearance.action(
            text,
            (SceneIconButton.Symbol) null,
            command,
            style == ActionStyle.PRIMARY ? SceneAppearance.Role.PRIMARY
                : style == ActionStyle.QUIET ? SceneAppearance.Role.GHOST : SceneAppearance.Role.OUTLINE);
        return attach(parent, node);
    }

    /** 行尾显示短动词，键盘与悬停提示包含本行目标。 */
    void rowAction(SceneNode parent, String key, ReadableSignal<String> name, SceneCommand command) {
        SceneNode label = appearance.label(() -> text.text(key), 1, false);
        SceneNode action = appearance.action(name, label, command, SceneAppearance.Role.OUTLINE, () -> false)
            .bind(NodeBinding.value(() -> page.theme().get().gap, SceneNode::padding));
        SceneTooltip.attach(page, action, () -> SceneTooltip.Content.text(name.get()));
        parent.add(SceneLayouts.center(action).size(Size.natural(), Size.fill(1)));
    }

    /** 分栏控件各测各的自然高度；给同排坐标和动作使用相同字号与内距。 */
    SceneNode rowText(ReadableSignal<String> value) {
        return appearance.label(value, 1, false)
            .bind(NodeBinding.value(() -> page.theme().get().gap, SceneNode::padding));
    }

    void toggle(SceneNode parent, ReadableSignal<String> title, ReadableSignal<Boolean> value,
        ReadableSignal<Boolean> busy, Consumer<Boolean> change) {
        parent.add(SceneSwitch.create(page, value, title, page.theme(), change)
            .bind(NodeBinding.value(() -> !busy.get(), SceneNode::enabled)));
    }

    SceneNode projectionSwitch(ReadableSignal<Boolean> visible, ReadableSignal<Boolean> enabled, Consumer<Boolean> change) {
        return SceneSwitch.create(page, visible, () -> text.text("view_enabled"), page.theme(), change)
            .size(Size.natural(), Size.natural())
            .bind(NodeBinding.value(enabled, SceneNode::enabled));
    }

    SceneNode grid(int minColumnEm) {
        return SceneGrid.create(page, () -> {
            int gap = shortViewport(page) ? 8 : 12;
            return new SceneGrid.Policy(em(page) * minColumnEm, gap, gap);
        });
    }

    void metric(SceneNode parent, String key, ReadableSignal<Long> value, boolean problem) {
        SceneNode cell = column().gap(2);
        label(cell, key, true);
        cell.add(SceneLabel.create(page, () -> ConstructionText.count(value.get()), () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            return colors.theme(1.2f, problem && value.get() > 0 ? colors.error : colors.text, 0);
        }).size(Size.fill(1), Size.natural()));
        parent.add(cell);
    }

    void progress(SceneNode parent, String nameKey, ReadableSignal<Integer> percent) {
        parent.add(appearance.progress(() -> text.text(nameKey), percent)
            .bind(NodeBinding.value(() -> percent.get() >= 0, SceneNode::visible)));
    }

    SceneNode retainedButton(SceneNode parent, ReadableSignal<String> label, ActionStyle style,
        ReadableSignal<Boolean> present, SceneCommand command) {
        return attach(
            parent,
            appearance
                .action(
                    label,
                    (SceneIconButton.Symbol) null,
                    command::tryExecute,
                    style == ActionStyle.PRIMARY ? SceneAppearance.Role.PRIMARY : SceneAppearance.Role.OUTLINE)
                .bind(NodeBinding.value(present, SceneNode::enabled)));
    }

    SceneNode choice(SceneNode parent, ReadableSignal<String> label, ReadableSignal<Boolean> selected,
        SceneCommand command) {
        // 选中状态只改变颜色，不额外加高按钮或使相邻控件跳动。
        SceneNode content = SceneLabel.create(page, label, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            return colors.theme(1, selected.get() ? accent() : colors.text, 0);
        });
        return entry(parent, label, content, selected, command);
    }

    SceneNode tool(SceneNode parent, EditorTool symbol, SceneCommand command) {
        return attach(parent, symbol.button(page, appearance, text, command, () -> false));
    }

    private int accent() {
        SceneAppearance.Palette colors = appearance.colors.get();
        if (colors.source.workbench) return colors.accent;
        return tool == null ? colors.text : tool.accent(colors);
    }

    void check(SceneNode row, ReadableSignal<Boolean> selected) {
        row.add(SceneIconButton.graphic(page, () -> SceneIconButton.Symbol.CHECK,
            () -> appearance.colors.get().theme(1, accent(), 0))
            .bind(NodeBinding.value(() -> em(page), (node, size) -> node.size(Size.fixed(size), Size.fixed(size))))
            .bind(NodeBinding.value(selected, SceneNode::visible)));
    }

    SceneNode entry(SceneNode parent, ReadableSignal<String> name, SceneNode content, ReadableSignal<Boolean> selected,
        SceneCommand command) {
        return attach(parent, appearance.action(name, content, command, SceneAppearance.Role.ENTRY, selected));
    }

    /** 连续操作保持条目焦点；临时忙碌只影响命令资格，条目消失才结束节点交互资格。 */
    SceneNode retainedAction(SceneNode parent, ReadableSignal<String> name, SceneNode content,
        ReadableSignal<Boolean> present, SceneCommand command) {
        return retainedAction(parent, name, content, present, command, SceneAppearance.Role.ENTRY);
    }

    SceneNode retainedAction(SceneNode parent, ReadableSignal<String> name, SceneNode content,
        ReadableSignal<Boolean> present, SceneCommand command, SceneAppearance.Role role) {
        return attach(
            parent,
            appearance.action(name, content, command::tryExecute, role, () -> false)
                .bind(NodeBinding.value(present, SceneNode::enabled)));
    }

    SceneNode tabs(SceneNode parent) {
        SceneNode tabs = SceneLayouts.wrap(2).size(Size.natural(), Size.natural());
        attach(parent, pane(tabs).size(Size.natural(), Size.natural()));
        return tabs;
    }

    SceneNode options(SceneNode parent, String key, ReadableSignal<Boolean> show) {
        SceneNode row = bar(parent).bind(NodeBinding.value(show, SceneNode::visible));
        label(row, key, true).bind(NodeBinding.value(() -> em(page) * 4,
            (node, width) -> node.size(Size.natural().bounds(width, Integer.MAX_VALUE), Size.natural())));
        return actions(row);
    }

    /** 操作按实际文字宽度换行，随翻译、字号与可用空间调整。 */
    SceneNode actions(SceneNode parent) {
        return attach(parent, SceneLayouts.wrap(8));
    }

    SceneNode section(SceneNode parent, String title, String description) {
        SceneNode section = column().bind(NodeBinding.value(() -> Math.max(8, em(page) * 3 / 4), SceneNode::gap));
        parent.add(section);
        heading(section, title);
        if (description != null) label(section, description, true);
        return section;
    }

    void header(SceneNode panel, String titleKey, String hintKey, Runnable close) {
        titleBar(panel, () -> text.text(titleKey), () -> text.text(hintKey), null, close);
    }

    void titleBar(SceneNode panel, ReadableSignal<String> title, ReadableSignal<String> subtitle,
        SceneNode tools, Runnable close) {
        SceneNode header = inset(column());
        panel.add(appearance.panel(header, PanelSurface.toolbarBackground(appearance, opacity), () -> 0));
        SceneNode top = bar(header);
        if (tool != null) top.add(tool.node(page, appearance));
        SceneNode titles = cell(top).gap(2);
        strong(titles, title, 1.25f);
        if (subtitle != null) {
            SceneNode context = nonempty(appearance.ellipsis(subtitle, .9f, false), subtitle)
                .size(Size.fill(1), Size.natural());
            titles.add(context);
        }
        if (tools != null) top.add(tools);
        if (preferences != null) {
            SceneCommand toggle = SceneCommand.of(() -> true, () -> styling.set(!styling.get()));
            top.add(EditorTool.THEME.button(page, appearance, text, toggle, styling));
            appearanceControls(header);
        }
        if (tool != null && sceneAvailable) {
            button(top, () -> text.text("peek_world"), ActionStyle.QUIET,
                SceneCommand.of(() -> !peeking.get(), () -> peeking.set(true)));
        }
        SceneNode closeButton = appearance.action(
            () -> text.text("close"),
            appearance.icon(SceneIconButton.Symbol.CLOSE),
            close,
            SceneAppearance.Role.GHOST,
            () -> false);
        closeButton.bind(NodeBinding.value(() -> em(page) * 2,
            (node, size) -> node.size(Size.fixed(size), Size.fixed(size))));
        SceneTooltip.attach(page, closeButton, () -> SceneTooltip.Content.text(text.text("close")));
        top.add(closeButton);
        panel.add(appearance.line());
    }

    private void appearanceControls(SceneNode parent) {
        SceneNode settings = column().bind(NodeBinding.value(styling, SceneNode::visible));
        parent.add(settings);
        SceneNode row = bar(settings);
        ReadableSignal<Boolean> ready = () -> true;
        SceneNode themes = tabs(row);
        choice(themes, () -> text.text("panel_dark"), preferences.dark,
            SceneCommand.of(ready, () -> preferences.apply(true, preferences.opacity.get())));
        choice(themes, () -> text.text("panel_light"), () -> !preferences.dark.get(),
            SceneCommand.of(ready, () -> preferences.apply(false, preferences.opacity.get())));
        label(row, "panel_opacity", false);
        cell(row).add(opacitySlider);
        appearancePercent(row);
        button(row, () -> text.text("settings_defaults"), ActionStyle.QUIET,
            SceneCommand.of(ready, () -> preferences.apply(true, 100)));
        text(settings, () -> preferences.error.get().isEmpty() ? ""
            : text.text("settings_save_failed", preferences.error.get()), false);
    }

    private void appearancePercent(SceneNode row) {
        text(row, () -> opacity.get() + "%", false).bind(NodeBinding.value(() -> em(page) * 3,
            (node, width) -> node.size(Size.fixed(width), Size.natural())));
    }

    /** 工具栏的短控件按共同中线排列；可变长信息放在可收缩的 cell 中。 */
    SceneNode bar(SceneNode parent) {
        return attach(parent, SceneAppearance.row(8));
    }

    SceneNode inset(SceneNode node) {
        return node.bind(NodeBinding.value(() -> {
            if (page.theme().get().workbench) return Math.max(6, em(page) / 2);
            return shortViewport(page) ? 7 : em(page);
        }, SceneNode::padding));
    }

    SceneNode strong(SceneNode parent, ReadableSignal<String> title, float scale) {
        SceneNode label = SceneLabel.create(page, title, () -> {
            SceneAppearance.Palette palette = appearance.colors.get();
            return palette.theme(scale, palette.text, 0).withTextStyle(palette.textStyle
                .withEm(palette.textStyle.logicalEm * scale).withColor(palette.text).withFontStyle(HEADING));
        }, SceneTextPolicy.ELLIPSIS_SINGLE_LINE).size(Size.fill(1), Size.natural());
        return attach(parent, label);
    }

    void separator(SceneNode parent) {
        parent.add(appearance.line());
    }

    SceneNode scroll(SceneNode parent) {
        return inset(scrollContent(parent));
    }

    /** 已由页签或主从布局统一留边时，不再给滚动区叠加内边距。 */
    SceneNode scrollContent(SceneNode parent) {
        SceneNode content = column().gap(12);
        attach(
            parent,
            SceneScrollArea.create(page, content)
                .node());
        return content;
    }

    SceneNode footer(SceneNode parent) {
        SceneNode footer = inset(column());
        attach(parent, PanelSurface.bar(appearance, footer, opacity));
        return footer;
    }

    static String error(SceneEditState state) {
        String error = state.snapshot()
            .get().error;
        return error == null ? "" : error;
    }

    SceneNode field(SceneEditState state, ReadableSignal<SceneField.Labels> labels, ReadableSignal<Boolean> readonly,
        Consumer<SceneEditState.Submission> submit) {
        return field(state, labels, readonly, submit, () -> "");
    }

    SceneNode field(SceneEditState state, ReadableSignal<SceneField.Labels> labels, ReadableSignal<Boolean> readonly,
        Consumer<SceneEditState.Submission> submit, ReadableSignal<String> placeholder) {
        SceneNode editor = editor(state, readonly, submit, SceneTextField.SubmitPolicy.INPUT, placeholder);
        return SceneField.create(page, page.theme(), labels, new SceneField.Content(fieldBox(editor), editor, null))
            .size(Size.fill(1), Size.natural());
    }

    SceneNode numberBox(SceneNode input, SceneEditState field, ReadableSignal<String> label,
        ReadableSignal<Boolean> busy, IntUnaryOperator clamp, IntegerDrag.Change change) {
        SceneNode row = SceneAppearance.row(3);
        cell(row).add(fieldBox(input));
        row.add(IntegerDrag.create(page, appearance, text, field, label, busy, clamp, change));
        return row;
    }

    SceneNode dimension(SceneEditState field, ReadableSignal<SceneField.Labels> labels, ReadableSignal<Boolean> busy,
        Consumer<SceneEditState.Submission> submit, IntUnaryOperator clamp) {
        SceneNode input = inputEditor(field, busy, submit);
        SceneNode row = numberBox(input, field, () -> labels.get().name, busy, clamp, (value, phase) -> {});
        return SceneField.create(page, page.theme(), labels, new SceneField.Content(row, input, null))
            .size(Size.fill(1), Size.natural());
    }

    SceneNode fieldBox(SceneNode editor) {
        return appearance.field(editor).size(Size.fill(1), Size.natural());
    }

    SceneNode inputEditor(SceneEditState state, ReadableSignal<Boolean> readonly,
        Consumer<SceneEditState.Submission> submit) {
        return editor(state, readonly, submit, SceneTextField.SubmitPolicy.INPUT, () -> "");
    }

    SceneNode confirmEditor(SceneEditState state, ReadableSignal<Boolean> readonly,
        Consumer<SceneEditState.Submission> submit) {
        return editor(state, readonly, submit, SceneTextField.SubmitPolicy.CONFIRM, () -> "");
    }

    private SceneNode editor(SceneEditState state, ReadableSignal<Boolean> readonly,
        Consumer<SceneEditState.Submission> submit, SceneTextField.SubmitPolicy policy, ReadableSignal<String> placeholder) {
        // 输入内核使用无框样式，外层统一绘制边框、焦点与横向滚动槽。
        return SceneTextField.create(page, state, () -> appearance.colors.get().editorTheme(), readonly, submit,
            policy, placeholder, false)
            .size(Size.fill(1), Size.natural());
    }
}
