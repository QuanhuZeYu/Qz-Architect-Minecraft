package club.heiqi.qz_architect.client.ui;

import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Query;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation.Page;

/** 逐页消费宿主的原始材料流。只保留当前订阅，跨页时重核需求快照和库存归属。 */
abstract class MaterialWalk implements Query {

    static final class Scope {

        final String token;
        final long supplies, inventory;

        Scope(Page source) {
            token = source.scopeToken;
            supplies = source.suppliesRevision;
            inventory = source.page.containerRevision;
        }

        boolean matches(Page source) {
            return token.equals(source.scopeToken) && supplies == source.suppliesRevision
                && inventory == source.page.containerRevision;
        }
    }

    final InstancePort port;
    private final UUID instance;
    private final Tracking reference;
    private Query reading = Query.NONE;
    private long version;
    private boolean closed;
    private Scope scope;

    MaterialWalk(InstancePort port, UUID instance, Tracking reference) {
        this.port = port;
        this.instance = instance;
        this.reference = reference;
    }

    final void read(String cursor) {
        if (closed) return;
        long request = ++version;
        reading.close();
        Consumer<Outcome<Page>> reply = result -> port.post(() -> {
            if (!current(request)) return;
            if (!result.success()) {
                failed(result.error);
                return;
            }
            Page source = result.value;
            // 已完成的磁盘缓存也会按工作片回送部分页，续页等待当前游标完成即可。
            if (cursor != null && !source.page.complete && !source.page.resetPage) return;
            if (scope != null && (!scope.matches(source) || source.page.refreshing
                || source.page.resetPage && cursor != null)) {
                invalidated();
                return;
            }
            if (scope == null && source.page.complete && !source.page.refreshing) scope = new Scope(source);
            accept(source, cursor != null);
        });
        try {
            // 必须从第一张原始页固定背包和库存基线；由宿主先跳过空筛选页会漏掉跳页期间的拾取。
            Query opened = reference == null
                ? port.materialPreparationPresentation(instance, "", MaterialPreparation.Filter.ALL, cursor, reply)
                : MaterialReferenceQuery.open(port.session(), instance, "", cursor, reference,
                    result -> reply.accept(result.success() ? Outcome.ok(MaterialPresentation.plain(result.value))
                        : Outcome.failed(result.error)));
            if (current(request)) reading = opened;
            else opened.close();
        } catch (IllegalArgumentException | IllegalStateException error) {
            if (current(request)) failed(error.getMessage());
        }
    }

    private boolean current(long request) {
        return !closed && version == request && port.current();
    }

    final boolean active() { return current(version); }

    abstract void accept(Page source, boolean continuation);

    abstract void invalidated();

    abstract void failed(String message);

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        reading.close();
        reading = Query.NONE;
    }
}
