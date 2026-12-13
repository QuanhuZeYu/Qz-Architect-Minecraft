package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.UUID;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.InventoryConstruction;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.storage.construction.CompletionPages;
import club.heiqi.qz_architect.storage.construction.ConstructionPreparation;
import club.heiqi.qz_architect.storage.construction.InventoryPreparation;

/** 只共享目标解释与版本边界；静态执行记录和动态宿主事实由各自系统拥有。 */
abstract class InstanceDemandSelection implements MaterialDemandResolver.Selection {

    protected static final long MAX_BYTES = 16L * 1024 * 1024;
    protected final InstanceFacts facts;
    protected final ForgeBlockContent content;
    protected final club.heiqi.qz_architect.core.content.ContentSemantics targetSemantics;
    protected final Runnable wake;
    protected volatile long unsupported;
    protected volatile boolean changed, closed, finished;
    private final MaterialDemandResolver.Snapshot resolver;
    private final LongSupplier currentResolverRevision, currentContentRevision;
    private final long semanticRevision, contentRevision;
    final club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies.Snapshot supplies;
    private final String key = UUID.randomUUID().toString(), basis;
    private final ConstructionPreparation preparation = new ConstructionPreparation();
    private final InventoryPreparation inventoryPreparation = new InventoryPreparation();
    private final club.heiqi.qz_architect.storage.construction.EntityTargetPreparation entityPreparation =
        new club.heiqi.qz_architect.storage.construction.EntityTargetPreparation();
    protected boolean readingPreparation;
    protected long entityRecords;

    InstanceDemandSelection(InstanceFacts facts, Path progressRoot, MaterialDemandResolver.Snapshot resolver,
        LongSupplier currentResolverRevision, LongSupplier currentContentRevision, Runnable wake) {
        supplies = club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies.snapshot();
        this.facts = facts;
        this.resolver = resolver;
        this.currentResolverRevision = currentResolverRevision;
        this.currentContentRevision = currentContentRevision;
        contentRevision = currentContentRevision.getAsLong();
        this.wake = wake;
        basis = CompletionPages.file(progressRoot, facts).toString();
        semanticRevision = club.heiqi.qz_architect.core.content.ContentSemantics.currentRevision();
        content = ForgeBlockContent.snapshot();
        targetSemantics = content.semantics().forProjection(facts).forConstruction(facts.construction.initialContents);
    }

    @Override
    public final String key() { return key; }
    @Override
    public final String basis() { return basis + ":" + tracking() + ":" + facts.construction.initialContents.key(); }
    @Override
    public final long unsupported() { return unsupported; }
    @Override
    public boolean invalid() {
        return closed || changed || !supplies.current()
            || currentResolverRevision.getAsLong() != resolver.revision
            || currentContentRevision.getAsLong() != contentRevision
            || semanticRevision != club.heiqi.qz_architect.core.content.ContentSemantics.currentRevision();
    }

    boolean closed() { return closed; }
    boolean scanning() { return !finished && !closed; }
    boolean reusable(InstanceFacts current, Path progressRoot) {
        return finished && !invalid() && tracking() == current.construction.tracking
            && facts.construction.initialContents.equals(current.construction.initialContents)
            && basis.equals(CompletionPages.file(progressRoot, current).toString());
    }
    boolean progressReady() { return true; }
    protected boolean accepts() { return true; }

    @Override
    public final Resolution select(ContentReader reader, long x, long y, long z, Unit unit, Resolution full)
        throws IOException {
        if (closed) throw new IOException("实例材料用途已关闭");
        if (!accepts()) return null;
        ConstructionData.Prepared prepared = preparation.prepare(reader,
            new ConstructionData.Target(x, y, z, unit.content.ref), MAX_BYTES, ConstructionPreparation.TARGET_BYTES,
            targetSemantics, facts.transform, System.nanoTime() + 2_000_000L);
        readingPreparation = prepared.targets.isEmpty();
        if (readingPreparation) {
            if (prepared.minimum > MAX_BYTES) throw new IOException("单个材料解释超过有界工作集");
            return null;
        }
        ConstructionData.Target target = prepared.targets.get(0);
        // 自由组合的叶沿实际格位去重；伴随成员只供解释与观察，保留原材料能力的唯一计数权威。
        ConstructionData.Target materialTarget = !target.members.isEmpty() && target.interpretation != null
            && !target.interpretation.hasCompanion
                ? new ConstructionData.Target(x, y, z, target.ref, target.content, Collections.emptyList(),
                    target.semanticBytes, target.interpretation) : target;
        Resolution contextual = resolver.resolveAt(reader, x, y, z,
            new Unit(unit.content, Collections.emptyList(), materialTarget));
        return select(target, contextual);
    }

    protected abstract Resolution select(ConstructionData.Target target, Resolution full) throws IOException;

    @Override
    public final Resolution extra(ContentReader reader, Unit unit, Resolution full, long retainedBytes) throws IOException {
        if (ContentRecord.ENTITY.equals(unit.content.ref.partition)) {
            long shared = 192L + 2L * (unit.content.contract.length() + unit.content.ref.partition.length())
                + unit.content.value.memoryBytes();
            return selectEntity(reader, unit.content, full, Math.max(0, retainedBytes - shared));
        }
        ConstructionData.Target projected = unit.target;
        if (projected == null
            || !InventoryConstruction.CONTRACT.equals(projected.content.contract)) {
            return extra(full);
        }
        if (!facts.construction.initialContents.inventory) return Resolution.empty();
        if (!accepts()) return null;
        long available = Math.max(0, MAX_BYTES - retainedBytes);
        ConstructionData.Prepared prepared = inventoryPreparation.prepare(reader, projected.content,
            projected.x, projected.y, projected.z, available, targetSemantics, facts.transform,
            System.nanoTime() + 2_000_000L);
        readingPreparation = prepared.targets.isEmpty();
        if (prepared.minimum > available) {
            inventoryPreparation.clear();
            readingPreparation = false;
            return extra(full);
        }
        if (readingPreparation) return null;
        Resolution selected = selectContents(prepared.targets.get(0), full);
        if (selected != null) inventoryPreparation.clear();
        return selected;
    }

    private Resolution selectEntity(ContentReader reader, club.heiqi.qz_architect.core.content.ContentRecord record,
        Resolution full, long otherHeld) throws IOException {
        if (!accepts()) return null;
        entityRecords = ((club.heiqi.qz_architect.storage.binary.BodyReader) reader).recordCount();
        // SOURCE目标和full仍由外层持有；实例解释用于现场观察，正文按同一身份共享一次。
        long available = Math.max(0, MAX_BYTES - otherHeld);
        ConstructionData.Prepared prepared = entityPreparation.prepare(reader, record, available,
            ConstructionPreparation.TARGET_BYTES, targetSemantics, facts.transform, System.nanoTime() + 2_000_000L);
        readingPreparation = prepared.targets.isEmpty();
        if (prepared.minimum > available) {
            entityPreparation.clear();
            readingPreparation = false;
            unsupported++;
            return full.uncertain();
        }
        if (readingPreparation) return null;
        Resolution selected = select(prepared.targets.get(0), full);
        if (selected != null) entityPreparation.clear();
        return selected;
    }

    protected abstract Resolution selectContents(ConstructionData.Target target, Resolution full) throws IOException;

    @Override
    public final boolean acceptsEmptyAttachment(String contract) {
        // 只有静态来源凭据沿无投影的 extra(full) 原样返回；动态观察仍消费原正文路径。
        return tracking() == club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC
            && ("forge:creative_block_source".equals(contract) || "forge:block_source".equals(contract));
    }

    @Override
    public final Resolution extra(Resolution full) {
        if (full.rows.isEmpty() && full.resolved) return full;
        unsupported++;
        return full.uncertain();
    }

    @Override
    public final void finished() { observationsFinished(); finished = true; }

    protected void observationsFinished() {}

    void pump(long deadline) { if (closed) closeHost(); }

    /** 完成快照归有界缓存拥有；关闭一页只停止扫描，事实失效仍由所属系统监听。 */
    void retireHost() {
        if (finished) return;
        changed = true;
        closed = true;
        closeHost();
        wake.run();
    }

    void invalidateHost() {
        changed = true;
        closed = true;
        closeHost();
        wake.run();
    }

    void closeHost() {}

    @Override
    public void close() throws IOException {
        closed = true;
        preparation.clear();
        inventoryPreparation.clear();
        entityPreparation.clear();
    }
}
