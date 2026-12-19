package club.heiqi.qz_architect.client.ui;

import java.util.List;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ui.PanelStyle.ActionStyle;
import club.heiqi.qz_architect.core.model.ModelHandles;
import club.heiqi.qz_architect.core.model.RoadFootprint;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 释放鼠标，在原世界帧之上编辑。走动与拖柄只是同一次放置的两种输入方式。 */
final class SiteHandlePage extends MinecraftSceneScreen {
    final SitePlacement placement;
    private final ClientRuntime client;
    private final Controls controls;
    private double[] view;

    SiteHandlePage(ClientRuntime client, SitePlacement placement, SiteEdits edits) {
        this(client, placement, new Controls(placement, edits, client.workbench()));
    }

    private SiteHandlePage(ClientRuntime client, SitePlacement placement, Controls controls) {
        super(client.uiDomain(), controls::mount);
        this.client = client;
        this.placement = placement;
        this.controls = controls;
        controls.screen = this;
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        double[] next = client.handleView(view);
        if (view != next) {
            view = next;
            client.uiDomain().execute(() -> controls.camera.set(next));
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    public void updateScreen() {
        if (ToolPanels.leaveDeadScreen(this)) return;
        if (!placement.current()) {
            if (mc.currentScreen == this) mc.displayGuiScreen(null);
            return;
        }
        super.updateScreen();
        client.uiDomain().execute(controls::sync);
    }

    private void leave(Runnable next) {
        client.enqueueUi(() -> {
            if (mc.currentScreen != this || !placement.current()) return;
            mc.displayGuiScreen(null);
            if (next != null && mc.currentScreen == null && placement.current()) client.uiDomain().execute(next);
        });
    }

    private static final class Controls implements SiteCanvas.Actions {
        private final WorkbenchPreferences preferences;
        private final SitePlacement placement;
        private final SiteEdits edits;
        private SiteHandlePage screen;
        private PanelStyle ui;
        private Signal<ModelHandles> model;
        private Signal<double[]> camera;
        private Signal<Integer> active;
        private Signal<Boolean> all, canUndo, canRedo, canFinish, canDraw, insertable, exact;
        private List<long[]> shown;
        private int pointIndex;
        private Signal<String> status, error;

        Controls(SitePlacement placement, SiteEdits edits, WorkbenchPreferences preferences) {
            this.preferences = preferences;
            this.placement = placement;
            this.edits = edits;
        }

        void mount(ScenePageContext page) {
            ui = new PanelStyle(page, ToolText::trackedText, ToolMark.MODEL, true, preferences);
            model = page.domain().signal(edits.model());
            camera = page.domain().signal(null);
            active = page.domain().signal(edits.selected());
            canUndo = page.domain().signal(false);
            canRedo = page.domain().signal(false);
            canFinish = page.domain().signal(false);
            canDraw = page.domain().signal(false);
            insertable = page.domain().signal(false);
            all = page.domain().signal(edits.whole);
            page.domain().effect(page.scope(), () -> edits.whole = all.get());
            Signal<String> parameter = page.domain().signal(edits.parameter);
            page.domain().effect(page.scope(), () -> edits.parameter = parameter.get());
            exact = page.domain().signal(false);
            status = page.domain().signal("");
            error = page.domain().signal("");
            sync();
            SceneNode root = ui.own(PanelStyle.full(PanelStyle.column())).gap(0);
            SceneNode header = ui.footer(root).padding(7);
            SceneNode title = PanelStyle.column().gap(1);
            ReadableSignal<String> summary = () -> error.get().isEmpty() ? status.get() : error.get();
            ReadableSignal<String> hint = () -> ToolText.trackedText(insertable.get() ? "site_drag_path" : "site_drag_hint");
            ui.strong(title, summary, 1);
            ui.ellipsis(title, hint, true);
            SceneTooltip.attach(page, title, () -> SceneTooltip.Content.text(summary.get() + "\n" + hint.get()));
            SceneNode top = SceneLayouts.wrap(8).size(Size.natural(), Size.natural());
            header.add(SceneLayouts.split(title, top, () -> new SceneLayouts.SplitOptions(PanelStyle.em(page) * 21, 6)));
            button(top, "graph_undo", ActionStyle.QUIET, canUndo, () -> undo(false));
            button(top, "graph_redo", ActionStyle.QUIET, canRedo, () -> undo(true));
            button(top, "cancel", ActionStyle.QUIET, () -> true,
                () -> screen.leave(() -> screen.client.toolController().discardDrawing(placement)));
            button(top, "site_view", ActionStyle.STANDARD, () -> true, () -> screen.leave(placement::view));
            ui.button(top, () -> ToolText.trackedText("site_resume"), ActionStyle.STANDARD,
                SceneCommand.of(() -> true, () -> screen.leave(null)))
                .bind(NodeBinding.value(canDraw, SceneNode::visible));
            button(top, placement.finishKey(), ActionStyle.PRIMARY, canFinish,
                () -> screen.leave(() -> placement.request(placement.model().points, true)));

            root.add(SiteCanvas.create(page, () -> model.get().points, active, camera, insertable, this));
            SceneNode footer = ui.footer(root).padding(7).gap(4);
            SceneNode navigation = PanelStyle.row(6);
            SceneNode tools = SceneLayouts.wrap(6).size(Size.natural(), Size.natural());
            footer.add(SceneLayouts.split(navigation, tools,
                () -> new SceneLayouts.SplitOptions(PanelStyle.em(page) * 24, 6)));
            ReadableSignal<Boolean> many = () -> model.get().points.size() > 1;
            button(navigation, "site_prev_point", ActionStyle.QUIET, many, () -> cycle(-1));
            ui.button(navigation, this::coordinates, ActionStyle.STANDARD,
                SceneCommand.of(() -> active.get() >= 0, () -> exact.set(!exact.get())))
                .size(Size.fill(1), Size.natural());
            button(navigation, "site_next_point", ActionStyle.QUIET, many, () -> cycle(1));
            SceneNode modes = ui.tabs(tools);
            ui.choice(modes, () -> ToolText.trackedText("site_one"), () -> !all.get(),
                SceneCommand.of(() -> true, () -> all.set(false)));
            ui.choice(modes, () -> ToolText.trackedText("site_all"), all, SceneCommand.of(many, () -> all.set(true)));
            if (model.get().graph.site().path) {
                Signal<Boolean> height = page.domain().signal(placement.pickHeight);
                SceneNode pick = ui.button(tools, () -> ToolText.trackedText(height.get() ? "site_pick_y" : "site_flat_y"),
                    ActionStyle.STANDARD, SceneCommand.of(canDraw, () -> {
                        placement.pickHeight = !height.get();
                        height.set(placement.pickHeight);
                    })).bind(NodeBinding.value(canDraw, SceneNode::visible));
                SceneTooltip.attach(page, pick, () -> SceneTooltip.Content.text(ToolText.trackedText("site_height_hint")));
            }
            button(tools, "site_turn", ActionStyle.STANDARD, many,
                () -> change(() -> apply(model.get().rotate(active.get(), 1))));
            button(tools, "site_smaller", ActionStyle.STANDARD, many,
                () -> change(() -> apply(model.get().scale(active.get(), .8))));
            button(tools, "site_larger", ActionStyle.STANDARD, many,
                () -> change(() -> apply(model.get().scale(active.get(), 1.25))));
            ui.button(tools, () -> ToolText.trackedText("site_split"), ActionStyle.STANDARD, SceneCommand.of(many, this::split))
                .bind(NodeBinding.value(insertable, SceneNode::visible));
            button(tools, "site_delete", ActionStyle.DANGER, many, this::remove);
            coordinates(page, footer);
            footer.add(SitePorts.create(page, ui, () -> model.get().graph, parameter,
                graph -> change(() -> apply(model.get().graph(graph)))));
            page.own(edits::cancelDrag);
            page.mountOwned(root.onEscape(() -> {
                if (exact.get()) exact.set(false);
                else screen.leave(placement::view);
                return true;
            }));
        }

        private void button(SceneNode parent, String label, ActionStyle style, ReadableSignal<Boolean> enabled,
            Runnable action) {
            ui.button(parent, () -> ToolText.trackedText(label), style, SceneCommand.of(enabled, action));
        }

        private void coordinates(ScenePageContext page, SceneNode footer) {
            Signal<Boolean> open = exact;
            SceneNode row = ui.bar(footer).bind(NodeBinding.value(open, SceneNode::visible));
            SceneEditState[] values = new SceneEditState[3];
            for (int i = 0; i < values.length; i++) {
                String label = "XYZ".substring(i, i + 1);
                SceneEditState field = new SceneEditState(page.domain(), "");
                values[i] = field;
                PanelStyle.cell(row).add(ui.field(field, () -> new SceneField.Labels(label, "", ""),
                    () -> active.get() < 0, input -> field.accept(input, input.text)));
            }
            button(row, "site_apply_point", ActionStyle.STANDARD, () -> active.get() >= 0, () -> change(() -> {
                long[] target = new long[3];
                for (int axis = 0; axis < 3; axis++) {
                    try {
                        target[axis] = Integer.parseInt(values[axis].text().get().trim());
                    } catch (NumberFormatException invalid) {
                        throw new IllegalArgumentException(ToolText.trackedText("site_integer"));
                    }
                }
                edits.drag(active.get(), target, all.get(), true);
                open.set(false);
            }));
            button(row, "cancel", ActionStyle.QUIET, () -> true, () -> open.set(false));
            page.domain().effect(page.scope(), () -> {
                if (open.get() && active.get() >= 0) {
                    List<long[]> points = model.get().points;
                    if (shown == points && pointIndex == active.get()) return;
                    shown = points;
                    pointIndex = active.get();
                    long[] cell = points.get(pointIndex);
                    for (int i = 0; i < values.length; i++) values[i].reset(Long.toString(cell[i]));
                } else {
                    shown = null;
                }
            });
        }

        private String coordinates() {
            int index = active.get();
            List<long[]> points = model.get().points;
            if (index < 0 || index >= points.size()) return ToolText.trackedText("site_empty");
            long[] point = points.get(index);
            return ToolText.trackedText("site_point_at", index + 1, points.size(), point[0], point[1], point[2]);
        }

        private void sync() {
            ModelHandles next = edits.model();
            int count = next.points.size();
            model.set(next);
            active.set(edits.selected());
            if (count < 2) all.set(false);
            canUndo.set(edits.available(false));
            canRedo.set(edits.available(true));
            canFinish.set(placement.canFinish(next));
            canDraw.set(!placement.complete(count) && count < RoadFootprint.MAX_POINTS);
            insertable.set(placement.inserting() && count < RoadFootprint.MAX_POINTS);
            status.set(placement.status(count, false));
        }

        private void change(Runnable action) {
            if (!placement.current() || placement.submitting()) return;
            try {
                action.run();
                error.set("");
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                error.set(invalid.getMessage());
            }
            sync();
        }

        private void apply(ModelHandles value) {
            edits.apply(value, active.get());
        }

        private void split() {
            List<long[]> points = model.get().points;
            int right = Math.min(active.get() + 1, points.size() - 1);
            if (right > 0) insert(right, SiteEdits.midpoint(points.get(right - 1), points.get(right)));
        }

        private void cycle(int direction) {
            select(Math.floorMod(active.get() + direction, model.get().points.size()));
        }

        @Override
        public void select(int index) {
            change(() -> edits.select(index));
        }

        @Override
        public void drag(int index, long[] target, boolean finish) {
            change(() -> edits.drag(index, target, all.get(), finish));
        }

        @Override
        public void cancelDrag() {
            change(edits::cancelDrag);
        }

        @Override
        public void nudge(int axis, int steps) {
            if (active.get() < 0) return;
            long[] target = model.get().points.get(active.get());
            target[axis] += steps;
            drag(active.get(), target, true);
        }

        @Override
        public void insert(int index, long[] point) {
            if (!insertable.get()) return;
            change(() -> edits.apply(model.get().insert(index, point), index));
        }

        @Override
        public void remove() {
            if (model.get().points.size() > 1) change(() -> apply(model.get().remove(active.get())));
        }

        @Override
        public void undo(boolean redo) {
            change(() -> edits.history(redo));
        }
    }
}
