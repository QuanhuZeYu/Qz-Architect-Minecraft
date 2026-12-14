package club.heiqi.qz_architect.client.ui;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.client.ClientInstanceWorkspace.Pivot;
import club.heiqi.qz_architect.client.InstanceSnap;
import club.heiqi.qz_architect.client.InstanceView;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 页面持有交互状态；关闭释放页面，建造作业由服务器继续管理，停止通过显式命令执行。 */
final class InstanceInteraction implements AutoCloseable {

    final UUID id;
    final HorizontalFacing forward;
    final PositionDraft position;
    final Signal<InstanceFacts> facts;
    final Signal<ConstructionStatus> construction;
    final Signal<Boolean> ready, creative, operating, confirm, removeConfirm;
    final Signal<String> problem, notice;
    final Signal<Frame> transformFrame;
    private final Signal<String> availability;
    private final InstancePort port;
    private final PanelText text;
    private final ToolSession session;
    private final int dimension;
    private InstanceSnapshot instanceSnapshot;
    private Map<UUID, ConstructionStatus> constructionSnapshot;
    private ConstructionStatus sourceStatus;
    private final Signal<Long> constructionSourceVersion;
    private boolean closed;

    InstanceInteraction(ScenePageContext page, InstancePort port, UUID id, PanelText text) {
        this.port = port;
        this.text = text;
        this.id = id;
        forward = port.forward();
        dimension = port.dimension();
        session = port.session();
        facts = page.domain()
            .signal(null);
        construction = page.domain()
            .signal(null);
        constructionSourceVersion = page.domain().signal(0L);
        ready = page.domain()
            .signal(false);
        creative = page.domain()
            .signal(false);
        operating = page.domain()
            .signal(false);
        confirm = page.domain()
            .signal(false);
        removeConfirm = page.domain()
            .signal(false);
        problem = page.domain()
            .signal("");
        notice = page.domain()
            .signal("");
        availability = page.domain()
            .signal("");
        transformFrame = page.domain()
            .signal(Frame.WORLD);
        position = new PositionDraft(page, this, text);
        poll();
    }

    boolean current() {
        return !closed && port.current() && session != null && session.active();
    }

    void poll() {
        if (!current()) return;
        boolean nextCreative = port.creative();
        if (creative.get() != nextCreative) cancelConfirm();
        ready.set(session.ready());
        creative.set(nextCreative);
        availability.set(session.problem());
        InstanceSnapshot instances = session.instances();
        if (instanceSnapshot != instances) {
            instanceSnapshot = instances;
            InstanceFacts next = instances.find(id);
            if (next != null && next.dimension != dimension) {
                next = null;
            }
            InstanceFacts previous = facts.get();
            if (previous == null ? next != null : next == null || previous.revision != next.revision) {
                facts.set(next);
                position.synchronize();
                cancelConfirm();
            }
        }
        Map<UUID, ConstructionStatus> statuses = session.constructions();
        if (constructionSnapshot != statuses) {
            constructionSnapshot = statuses;
            ConstructionStatus next = statuses.get(id);
            if (sourceStatus != next) {
                sourceStatus = next;
                constructionSourceVersion.set(constructionSourceVersion.get() + 1);
            }
            if (!Objects.equals(construction.get(), next)) {
                construction.set(next);
                cancelConfirm();
            }
        }
        if (!canStart()) confirm.set(false);
        if (!canRemove()) removeConfirm.set(false);
    }

    /** 数字仍按值发布；仅显示查询另行跟踪原状态引用，识别统计相同的新作业。 */
    ConstructionStatus constructionSource() {
        constructionSourceVersion.get();
        return sourceStatus;
    }

    boolean running() {
        ConstructionStatus status = construction.get();
        return status != null && status.canStop();
    }

    boolean constructionBusy() {
        ConstructionStatus status = construction.get();
        return status != null && status.busy();
    }

    boolean actionable() {
        return current() && ready.get() && facts.get() != null && !operating.get();
    }

    boolean currentReport(ConstructionReport report) {
        ConstructionStatus status = constructionSource();
        return actionable() && status != null && status.report == report && facts.get().contentAvailable()
            && report.matches(facts.get());
    }

    boolean canLocate(ConstructionReport report) {
        return currentReport(report) && port.canLocate() && id.equals(port.workspace().selected().get());
    }

    void locate(ConstructionReport report, ConstructionIssue issue) {
        poll();
        if (canLocate(report)) port.locate(report, issue, this::current);
    }

    boolean originalOrientation() {
        InstanceFacts item = facts.get();
        return item != null && item.transform.isTranslation();
    }

    boolean canStart() {
        InstanceFacts item = facts.get();
        return actionable() && !constructionBusy() && item.contentAvailable();
    }

    boolean canStop() {
        ConstructionStatus status = construction.get();
        return actionable() && status != null && status.canStop();
    }

    boolean canConfigure() {
        return actionable() && !constructionBusy() && !confirming();
    }

    boolean canRemove() {
        return actionable() && !constructionBusy();
    }

    boolean confirming() {
        return confirm.get() || removeConfirm.get();
    }

    boolean direction(Axis axis, boolean reverse) {
        InstanceFacts item = facts.get();
        return item != null && item.construction.axis == axis && item.construction.reverse == reverse;
    }

    String feedback() {
        String unavailable = availability.get();
        if (!ready.get()) return !unavailable.isEmpty() ? unavailable
            : text.text(session == null || !session.active() ? "disabled" : "preparing");
        if (facts.get() == null) return text.text("interaction_removed");
        if (!problem.get()
            .isEmpty()) return problem.get();
        if (!facts.get()
            .contentAvailable()) return facts.get().contentProblem;
        return "";
    }

    void askRestore() {
        poll();
        if (canStart()) {
            cancelConfirm();
            problem.set("");
            notice.set("");
            confirm.set(true);
        }
    }

    void askRemove() {
        poll();
        if (canRemove()) {
            cancelConfirm();
            problem.set("");
            notice.set("");
            removeConfirm.set(true);
        }
    }

    void cancelConfirm() {
        confirm.set(false);
        removeConfirm.set(false);
    }

    void start() {
        poll();
        if (!confirm.get() || !canStart()) return;
        if (creative.get()) submit("restore_submitting", "", reply -> session.restore(id, reply));
        else submit("survival_submitting", "", reply -> session.build(id, reply));
    }

    void stop() {
        poll();
        if (canStop()) submit("restore_stopping", "", reply -> session.stopRestore(id, reply));
    }

    void remove() {
        poll();
        if (removeConfirm.get() && canRemove())
            submit("interaction_removing", "interaction_remove_done", reply -> session.remove(id, reply));
    }

    boolean canMove() {
        return canConfigure();
    }

    boolean canGrab() {
        return canMove() && port.canGrab()
            && facts.get()
                .contentAvailable();
    }

    void move(long[] anchor, Consumer<ToolSession.Outcome<UUID>> completed) {
        InstanceFacts expected = facts.get();
        poll();
        if (!canMove() || expected == null) {
            completed.accept(ToolSession.Outcome.failed(text.text("position_locked")));
            return;
        }
        submit(
            "position_saving",
            "position_saved",
            reply -> session
                .transform(id, expected.revision, expected.transform.move(anchor[0], anchor[1], anchor[2]), reply),
            completed);
    }

    boolean canPin() {
        return canMove() && facts.get().contentAvailable() && id.equals(port.workspace().selected().get());
    }

    boolean hasPivot() {
        return port.workspace().pivot(facts.get()) != null;
    }

    String pivotLabel() {
        InstanceFacts current = facts.get();
        Pivot pivot = port.workspace().pivot(current);
        if (pivot == null) return text.text("position_no_pivot");
        long[] world = pivot.world(current.transform);
        return text.text("position_pivot", world[0], world[1], world[2]);
    }

    void pin() {
        poll();
        if (!canPin()) return;
        notice.set("");
        problem.set(port.pinPivot(facts.get()) ? "" : text.text("site_missed"));
    }

    void unpin() {
        if (!canMove() || !hasPivot()) return;
        port.workspace().clearPivot();
        problem.set("");
        notice.set("");
    }

    void rotate(Axis axis, int turns) {
        orient(transform -> transform.rotate(axis, turns, transformFrame.get()), turns);
    }

    void turnHorizontal(int turns) {
        // 快捷转向始终绕世界竖轴，不改动精细编辑器的局部坐标系偏好。
        orient(transform -> transform.rotate(Axis.Y, turns, Frame.WORLD), turns);
    }

    void mirror(Axis axis) {
        orient(transform -> transform.mirror(axis, transformFrame.get()), 0);
    }

    void resetOrientation() {
        orient(SpatialTransform::resetOrientation, 0);
    }

    private void orient(java.util.function.UnaryOperator<SpatialTransform> change, int turns) {
        poll();
        if (!canMove()) return;
        InstanceFacts expected = facts.get();
        SpatialTransform next = port.workspace().oriented(expected, change.apply(expected.transform));
        submit(
            "transform_saving",
            "transform_saved",
            reply -> session.transform(id, expected.revision, next, reply),
            result -> {
                if (result.success() && (turns == 1 || turns == -1)) port.turned(turns);
            });
    }

    boolean canSnap() {
        if (!canGrab() || !hasPivot()) return false;
        InstanceView view = port.workspace().view(id);
        return view != null && view.enabled && view.opacity > 0;
    }

    void snap(InstanceSnap.Mode mode) {
        poll();
        if (!canSnap()) return;
        InstanceFacts current = facts.get();
        startMove(current, new InstanceSnap(mode, port.workspace().pivot(current), current));
    }

    void grab() {
        poll();
        if (!canGrab()) return;
        startMove(facts.get(), null);
    }

    private void startMove(InstanceFacts current, InstanceSnap snap) {
        try {
            port.grab(current, snap, this::current, message -> {
                if (current()) problem.set(message);
            });
        } catch (IllegalArgumentException | IllegalStateException error) {
            problem.set(error.getMessage());
        }
    }

    void configure(Axis axis, boolean reverse) {
        poll();
        if (!canConfigure() || direction(axis, reverse)) return;
        // 方向使用世界轴，其余配置沿用最新服务器事实。
        ConstructionConfig previous = facts.get().construction;
        ConstructionConfig next = previous.withOrder(axis, reverse);
        submit("order_saving", "order_saved", reply -> session.configureConstruction(id, next, reply));
    }

    void tracking(ConstructionConfig.Tracking tracking) {
        poll();
        if (!canConfigure() || facts.get().construction.tracking == tracking) return;
        ConstructionConfig config = facts.get().construction.withTracking(tracking);
        submit("order_saving", "order_saved", reply -> session.configureConstruction(id, config, reply));
    }

    boolean projectChannels() {
        return facts.get() != null && facts.get().construction.retainConnections;
    }

    void projectChannels(boolean enabled) {
        poll();
        if (!canConfigure() || projectChannels() == enabled) return;
        ConstructionConfig next = facts.get().construction.withConnections(enabled);
        submit("channels_saving", "channels_saved", reply -> session.configureConstruction(id, next, reply));
    }

    boolean fillInventory() { return facts.get() != null && facts.get().construction.initialContents.inventory; }
    boolean fillFluids() { return facts.get() != null && facts.get().construction.initialContents.fluids; }
    boolean fillEnergy() { return facts.get() != null && facts.get().construction.initialContents.energy; }

    void fillInventory(boolean enabled) {
        contents(previous -> previous.withInitialContents(new ConstructionConfig.InitialContents(
            enabled, previous.initialContents.fluids, previous.initialContents.energy)));
    }
    void fillFluids(boolean enabled) {
        contents(previous -> previous.withInitialContents(new ConstructionConfig.InitialContents(
            previous.initialContents.inventory, enabled, previous.initialContents.energy)));
    }
    void fillEnergy(boolean enabled) {
        contents(previous -> previous.withInitialContents(new ConstructionConfig.InitialContents(
            previous.initialContents.inventory, previous.initialContents.fluids, enabled)));
    }
    private void contents(java.util.function.UnaryOperator<ConstructionConfig> change) {
        poll();
        if (!canConfigure()) return;
        ConstructionConfig previous = facts.get().construction, next = change.apply(previous);
        if (previous.initialContents.equals(next.initialContents)) return;
        submit("contents_saving", "contents_saved", reply -> session.configureConstruction(id, next, reply), result -> {
            if (result.success() && (facts.get() == null
                || !next.initialContents.equals(facts.get().construction.initialContents))) {
                notice.set("");
                problem.set(text.text("contents_changed"));
            }
        });
    }

    private void submit(String pending, String success, Consumer<Consumer<ToolSession.Outcome<UUID>>> action) {
        submit(pending, success, action, result -> {});
    }

    private void submit(String pending, String success, Consumer<Consumer<ToolSession.Outcome<UUID>>> action,
        Consumer<ToolSession.Outcome<UUID>> completed) {
        cancelConfirm();
        operating.set(true);
        problem.set("");
        notice.set(pending);
        Consumer<ToolSession.Outcome<UUID>> reply = result -> port.post(() -> {
            if (!current()) return;
            // 事实以服务端快照为准，失败时展示原因；页面或世界失效后丢弃回执。
            operating.set(false);
            poll();
            notice.set(result.success() ? success : "");
            if (!result.success()) problem.set(result.error);
            completed.accept(result);
        });
        try {
            action.accept(reply);
        } catch (IllegalArgumentException | IllegalStateException error) {
            operating.set(false);
            notice.set("");
            problem.set(error.getMessage());
            completed.accept(ToolSession.Outcome.failed(error.getMessage()));
        }
    }

    @Override
    public void close() {
        closed = true;
    }
}
