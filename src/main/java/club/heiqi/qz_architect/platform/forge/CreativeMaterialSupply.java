package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Supplier;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;

/**
 * 创造补料从服务端需求逐页生成精确库存，背包保持原值。
 * 后台只持有一页需求；宿主复用共享截止时间逐项入库，每次恢复都复核权限、内容与库存版本。
 * 终止保留已经生成的库存并报告实际数量，后续补齐由新的用户操作触发。
 */
final class CreativeMaterialSupply implements JobScheduler.Job {

    private final ForgeMaterialSupplies.Snapshot supplies;
    private final MaterialDemandService demands;
    private final InstanceMaterialData data;
    private final JobScheduler scheduler;
    private final Supplier<InstanceFacts> current;
    private final InstanceFacts fixed;
    private final Path card;
    private final InstanceDemandSelection selection;
    private final String selected;
    private final long maximum, resolverRevision, contentRevision;
    private final Consumer<Outcome<Materials.Result>> reply;
    private MaterialDemandService.PreparedPage page;
    private MaterialDemandService.Subscription reading;
    private String cursor, problem = "";
    private long revision, moved, requested, unresolved;
    private int index;
    private boolean waiting, finished, found, unavailable, quantitative, changed;

    CreativeMaterialSupply(MaterialDemandService demands, InstanceMaterialData data, JobScheduler scheduler,
        Supplier<InstanceFacts> current, Path card, InstanceDemandSelection selection, String selected, long maximum, long revision,
        Consumer<Outcome<Materials.Result>> reply) {
        this.demands = demands;
        this.data = data;
        this.scheduler = scheduler;
        this.current = current;
        this.card = card;
        this.selection = selection;
        this.supplies = selection.supplies;
        this.selected = selected;
        this.maximum = maximum;
        this.revision = revision;
        this.reply = reply;
        fixed = current.get();
        resolverRevision = demands.resolver()
            .revision();
        contentRevision = demands.contentRevision();
        validate();
    }

    void start() {
        scheduler.add(this);
    }

    private MaterialContainer validate() {
        if (!supplies.current()) throw new IllegalArgumentException("材料供给能力已变化，请重新创造补料");
        InstanceFacts facts = current.get();
        if (facts.revision != fixed.revision || !facts.content.equals(fixed.content) || !facts.contentAvailable())
            throw new IllegalArgumentException("实例或蓝图内容已变化，请刷新后创造补料");
        if (resolverRevision != demands.resolver()
            .revision() || contentRevision != demands.contentRevision())
            throw new IllegalArgumentException("材料需求已变化，请刷新后创造补料");
        if (selection.invalid()) throw new IllegalArgumentException("现场校验已失效，请重新读取剩余需求后补料");
        MaterialContainer container = data.container(fixed.id);
        if (container.revision() != revision) throw new IllegalArgumentException("实例库存已变化，请刷新后创造补料");
        return container;
    }

    @Override
    public JobStep advance(long deadline) {
        if (finished) return JobStep.DONE;
        try {
            MaterialContainer container = validate();
            if (!problem.isEmpty()) return finish(problem);
            if (page == null) {
                if (!waiting) read();
                return JobStep.WAIT;
            }
            if (!page.current() || page.demand.unverified != 0 || page.demand.unloaded != 0)
                throw new IllegalArgumentException("仍有待校验或未加载内容，保留库存并等待完整校验");
            while (index < page.demand.rows.size() && System.nanoTime() < deadline) {
                int rowIndex = index++;
                String key = page.keys.get(rowIndex);
                if (selected != null && !selected.equals(key)) continue;
                found = true;
                create(container, page.demand.rows.get(rowIndex), key);
                if (selected != null) return finish("");
            }
            if (index < page.demand.rows.size()) return JobStep.CONTINUE;
            cursor = page.demand.nextCursor;
            page = null;
            if (cursor == null) return finish(selected != null && !found ? "该材料已不在蓝图需求中，请刷新" : "");
            return JobStep.CONTINUE;
        } catch (IOException failure) {
            ServerRuntime.LOG.error("创造补料失败 instance=" + fixed.id, failure);
            return finish("创造补料失败：" + failure.getMessage());
        } catch (IllegalArgumentException failure) {
            return finish(failure.getMessage());
        } catch (ArithmeticException failure) {
            return finish("材料总量或库存版本超出可表示范围");
        } catch (RuntimeException failure) {
            ServerRuntime.LOG.error("创造供给异常 instance=" + fixed.id, failure);
            return finish("创造供给异常，保留已入账量：" + failure);
        }
    }

    private void read() {
        waiting = true;
        MaterialDemandService.Subscription subscription = demands
            .remaining(card, fixed.content, selection, "", cursor, true, outcome -> {
                if (finished) return;
                waiting = false;
                reading = null;
                if (outcome.success()) {
                    if (!outcome.value.demand.complete) problem = "创造补料收到未完成材料需求";
                    else { page = outcome.value; index = 0; unresolved = page.demand.unresolved; }
                } else problem = outcome.error;
                scheduler.wake(this);
            });
        if (finished || !waiting) subscription.close();
        else reading = subscription;
    }

    private void create(MaterialContainer container, MaterialDemand.Row row, String key) throws IOException {
        MaterialContainer.Entry stored = container.entry(key);
        long need = Math.min(maximum, Math.max(0, row.count - (stored == null ? 0 : stored.count)));
        if (need == 0) return;
        boolean itemUnits = "item".equals(supplies.unit(row));
        quantitative |= !itemUnits;
        long nextRequested = itemUnits ? Math.addExact(requested, need) : requested;
        MaterialContainer.Key item = supplies.key(row);
        if (!supplies.creativeProblem(row).isEmpty()) {
            requested = nextRequested;
            unavailable = true;
            return;
        }
        long nextMoved = itemUnits ? Math.addExact(moved, need) : moved;
        container.add(item, need);
        changed = true;
        data.markDirty();
        revision = container.revision();
        moved = nextMoved;
        requested = nextRequested;
    }

    private JobStep finish(String failure) {
        finished = true;
        if (failure.isEmpty()) selection.retireHost(); else selection.invalidateHost();
        page = null;
        if (reading != null) {
            reading.close();
            reading = null;
        }
        boolean successful = failure.isEmpty() && !unavailable && unresolved == 0;
        if (quantitative) failure = failure.isEmpty() ? "数量按各材料单位入账，本次不合计件数"
            : failure + "；数量按各材料单位入账，本次不合计件数";
        if (!failure.isEmpty() && !changed && !quantitative) {
            reply.accept(Outcome.failed(failure));
            return JobStep.DONE;
        }
        reply.accept(
            Outcome.ok(
                new Materials.Result(
                    fixed.id,
                    successful ? Materials.Code.OK : Materials.Code.PARTIAL,
                    quantitative ? 0 : moved,
                    quantitative ? 0 : requested,
                    data.container(fixed.id)
                        .revision(),
                    unresolved,
                    unavailable,
                    failure)));
        return JobStep.DONE;
    }
}
