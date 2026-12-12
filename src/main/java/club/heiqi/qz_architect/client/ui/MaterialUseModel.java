package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialPreparation.Item;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Query;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 定位只解释蓝图用途；读取期间换格、换材料或退出详情均撤销跳转意图。 */
final class MaterialUseModel {

    final Signal<Boolean> reading;
    final Signal<String> problem;
    private final InstancePort port;
    private final InstanceInteraction instance;
    private final MaterialPreparationModel model;
    private long version;
    private Query query = Query.NONE;

    MaterialUseModel(ScenePageContext page, InstancePort port, InstanceInteraction instance, MaterialPreparationModel model) {
        this.port = port;
        this.instance = instance;
        this.model = model;
        reading = page.domain().signal(false);
        problem = page.domain().signal("");
    }

    void cancel() {
        version++;
        query.close();
        query = Query.NONE;
        reading.set(false);
        problem.set("");
    }

    private boolean current(long request, InstanceFacts target, Item item) {
        Item selected = model.selected.get();
        return version == request && model.available() && port.canLocate() && selected != null
            && selected.key.equals(item.key) && port.session().instances().find(instance.id) == target;
    }

    void toggle(PanelText text) {
        boolean stop = reading.get();
        cancel();
        if (stop || !model.canRead() || !port.canLocate()) return;
        InstanceFacts target = instance.facts.get();
        Item item = model.selected.get();
        long request = version;
        if (item == null || !current(request, target, item)) return;
        reading.set(true);
        try {
            Query opened = port.materialUse(target, item.material, outcome -> port.post(() -> {
                if (version != request) return;
                reading.set(false);
                if (!current(request, target, item)) return;
                if (!outcome.success()) problem.set(outcome.error);
                else if (outcome.value == null) problem.set(text.text("materials_no_use"));
                // 切屏在状态域外；换行和离页都会推进版本，不能在切屏守卫里回读信号。
                else port.locate(target, outcome.value, () -> request == version && instance.current());
            }));
            if (version == request) query = opened;
            else opened.close();
        } catch (IllegalArgumentException | IllegalStateException failure) {
            reading.set(false);
            problem.set(failure.getMessage());
        }
    }
}
