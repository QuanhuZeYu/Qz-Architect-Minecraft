package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import club.heiqi.qz_architect.client.SiteProjection;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.SiteInspection.Cell;
import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.construction.SiteReview;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 只在玩家点选时固定世界格；刷新重查原格，不随准星或实例悄悄改换目标。 */
final class SiteInspectionModel {

    final Signal<Cell> cell;
    final Signal<Result> result;
    final Signal<String> error;
    final Signal<Boolean> loading, missed;
    private final InstanceInteraction instance;
    private final InstancePort port;
    private SingleplayerSession.Query query = SingleplayerSession.Query.NONE;
    private InstanceFacts expected;
    private long generation;
    private final Signal<Boolean> scanning, stopped;
    private final Signal<String> reviewError;
    private final Signal<SiteReview> lastReview;
    private SingleplayerSession.Query survey = SingleplayerSession.Query.NONE;
    private AtomicReference<SingleplayerSession.Outcome<SiteReview>> replies;
    private InstanceFacts origin;
    private ConstructionStatus round;

    SiteInspectionModel(ScenePageContext page, InstanceInteraction instance, InstancePort port) {
        this.instance = instance;
        this.port = port;
        cell = page.domain().signal(null);
        result = page.domain().signal(null);
        error = page.domain().signal("");
        loading = page.domain().signal(false);
        missed = page.domain().signal(false);
        scanning = page.domain().signal(false);
        stopped = page.domain().signal(false);
        reviewError = page.domain().signal("");
        lastReview = page.domain().signal(null);
    }

    ConstructionStatus record() {
        return instance.constructionSource();
    }

    boolean canReview() {
        return instance.actionable() && instance.facts.get().contentAvailable() && !instance.constructionBusy()
            && !reviewing();
    }

    boolean reviewing() {
        return scanning.get();
    }

    boolean stoppedReview() {
        return stopped.get();
    }

    String reviewProblem() {
        return reviewError.get();
    }

    SiteReview reviewed() {
        return lastReview.get();
    }

    void review() {
        instance.poll();
        if (!canReview()) return;
        clearReview();
        origin = instance.facts.get();
        round = record();
        scanning.set(true);
        // 每次申请独占一个回执槽。页面只取最新进度，取消后迟到的旧快照没有接收者。
        AtomicReference<SingleplayerSession.Outcome<SiteReview>> inbox = new AtomicReference<>();
        replies = inbox;
        try {
            survey = port.session().reviewSite(instance.id, origin.revision, inbox::set);
        } catch (IllegalStateException unavailable) {
            finishReview();
            reviewError.set(unavailable.getMessage());
        }
    }

    void cancelReview() {
        pollReview();
        if (!reviewing()) return;
        finishReview();
        stopped.set(true);
    }

    private void finishReview() {
        survey.close();
        survey = SingleplayerSession.Query.NONE;
        replies = null;
        scanning.set(false);
    }

    private void clearReview() {
        finishReview();
        origin = null;
        round = null;
        stopped.set(false);
        reviewError.set("");
        lastReview.set(null);
    }

    private void pollReview() {
        if (origin == null) return;
        if (!instance.current() || !port.session().ready() || port.session().instances().find(instance.id) != origin
            || round != port.session().constructions().get(instance.id)) {
            clearReview();
            return;
        }
        if (!reviewing()) return;
        SingleplayerSession.Outcome<SiteReview> outcome = replies.getAndSet(null);
        if (outcome == null) return;
        if (!outcome.success()) {
            finishReview();
            reviewError.set(outcome.error);
            return;
        }
        lastReview.set(outcome.value);
        if (outcome.value.processed == outcome.value.total) finishReview();
    }

    boolean available() {
        return instance.actionable() && instance.facts.get().contentAvailable() && !loading.get();
    }

    boolean supportsProjection() {
        return port.projection() != null;
    }

    private boolean projectionSelected() {
        return instance.current() && supportsProjection() && instance.id.equals(port.workspace().selected().get());
    }

    boolean projecting() {
        return projectionSelected() && port.projection().active(instance.id);
    }

    SiteProjection.Summary summary() {
        return projecting() ? port.projection().summary() : null;
    }

    boolean canToggleProjection() {
        if (!projectionSelected()) return false;
        return port.projection().active(instance.id) || instance.actionable() && instance.facts.get().contentAvailable();
    }

    void toggleProjection() {
        if (!canToggleProjection()) return;
        if (projecting()) {
            port.projection().stop();
        } else {
            port.projection().start(instance.id);
        }
    }

    void refreshProjection() {
        if (projecting()) port.projection().refresh();
    }

    void filter(SiteProjection.Filter next) {
        if (projecting()) port.projection().filter(next);
    }

    void pointed() {
        if (available()) inspect(port.pointed(instance.facts.get()));
    }

    void anchor() {
        if (!available()) return;
        long[] point = instance.facts.get().transform.anchorCell();
        inspect(new Cell(point[0], point[1], point[2]));
    }

    void refresh() {
        if (available() && cell.get() != null) inspect(cell.get());
    }

    private void inspect(Cell selected) {
        clearCell();
        if (selected == null) {
            missed.set(true);
            return;
        }
        expected = instance.facts.get();
        cell.set(selected);
        loading.set(true);
        long token = generation;
        try {
            query = port.session().inspectSite(instance.id, expected.revision, Collections.singletonList(selected),
                outcome -> port.post(() -> accept(token, outcome)));
        } catch (IllegalStateException unavailable) {
            loading.set(false);
            error.set(unavailable.getMessage());
        }
    }

    private void accept(long token, SingleplayerSession.Outcome<List<Result>> outcome) {
        if (generation != token) return;
        synchronize();
        if (generation != token) return;
        query.close();
        query = SingleplayerSession.Query.NONE;
        loading.set(false);
        if (!outcome.success()) {
            error.set(outcome.error);
            return;
        }
        if (outcome.value.size() != 1 || !outcome.value.get(0).cell.equals(cell.get())) {
            throw new IllegalStateException("单格检查回执与请求不符：" + instance.id);
        }
        result.set(outcome.value.get(0));
    }

    void synchronize() {
        pollReview();
        if (expected == null) return;
        if (!instance.current() || !port.session().ready() || port.session().instances().find(instance.id) != expected) {
            clearCell();
        }
    }

    void clear() {
        clearReview();
        clearCell();
    }

    void clearCell() {
        generation++;
        query.close();
        query = SingleplayerSession.Query.NONE;
        expected = null;
        loading.set(false);
        missed.set(false);
        cell.set(null);
        result.set(null);
        error.set("");
    }
}
