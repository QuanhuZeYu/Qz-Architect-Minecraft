package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.MaterialUsage;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 按所属业务快照产生一页宿主显示事实；数量与精确身份仍由原Core页承担。 */
public final class MaterialPresentation {
    private MaterialPresentation() {}

    public static final class Descriptor {
        public final MaterialDemand.Row material, displayItem;
        public final String label, unit, problem;

        public Descriptor(MaterialDemand.Row material, String label, String unit, MaterialDemand.Row displayItem, String problem) {
            this.material = Objects.requireNonNull(material);
            this.label = Objects.requireNonNull(label);
            this.unit = Objects.requireNonNull(unit);
            this.displayItem = displayItem;
            this.problem = Objects.requireNonNull(problem);
        }
    }

    /** 各工作面独立持有窗口；共同显示合同不持有或修改Core业务页。 */
    public interface Window {
        List<Descriptor> descriptors();

        default Descriptor find(MaterialDemand.Row material) {
            for (Descriptor value : descriptors()) if (value.material.compareItem(material) == 0) return value;
            return null;
        }
    }

    public static final class Page implements Window {
        public final MaterialPreparation.Page page;
        public final String scopeToken;
        public final long suppliesRevision;
        public final List<Descriptor> descriptors;

        private Page(MaterialPreparation.Page page, String scopeToken, long suppliesRevision, List<Descriptor> descriptors) {
            this.page = Objects.requireNonNull(page);
            this.scopeToken = Objects.requireNonNull(scopeToken);
            this.suppliesRevision = suppliesRevision;
            this.descriptors = descriptors;
        }

        public static Page restore(MaterialPreparation.Page page, String token, long revision, List<Descriptor> descriptors) {
            if (descriptors.size() > page.rows.size()) throw new IllegalArgumentException("材料描述超过当前页行数");
            return new Page(page, token, revision, Collections.unmodifiableList(new ArrayList<>(descriptors)));
        }

        @Override public List<Descriptor> descriptors() { return descriptors; }

        /** 只重排同一轮的呈现结果。完整度、库存版本和存取资格仍取自宿主回执。 */
        public Page window(List<MaterialPreparation.Item> rows, List<Descriptor> descriptions, String next) {
            MaterialPreparation.Page result = new MaterialPreparation.Page(rows, page.containerRevision, page.unresolved,
                page.locked, next, page.complete, page.revision, page.processedCells, page.totalCells, page.processedExtras,
                page.totalExtras, page.processedMergeRows, page.tracking, page.remaining, page.unverified, page.unloaded,
                page.conflicts, page.unsupported, page.refreshing, page.resetPage);
            return new Page(result, scopeToken, suppliesRevision, Collections.unmodifiableList(new ArrayList<>(descriptions)));
        }
    }

    public static final class UsagePage implements Window {
        public final UUID instance, round;
        public final ConstructionStatus source;
        public final MaterialUsage.Snapshot usage;
        public final long usageRevision, suppliesRevision;
        public final int firstRow;
        public final String problem;
        public final List<Descriptor> descriptors;

        private UsagePage(ConstructionStatus source, UUID round, int firstRow, long suppliesRevision, List<Descriptor> descriptors, String problem) {
            this.source = Objects.requireNonNull(source);
            instance = source.instance;
            this.round = round;
            usage = source.statistics.materialUsage;
            usageRevision = usage.revision;
            this.firstRow = firstRow;
            this.problem = problem;
            this.suppliesRevision = suppliesRevision;
            this.descriptors = descriptors;
        }

        @Override public List<Descriptor> descriptors() { return descriptors; }

        public boolean matches(ConstructionStatus expected, int firstRow) {
            return source == expected && usage == expected.statistics.materialUsage
                && usageRevision == expected.statistics.materialUsage.revision && instance.equals(expected.instance)
                && this.firstRow == firstRow;
        }

        public static UsagePage restore(ConstructionStatus source, UUID round, int firstRow, long suppliesRevision,
            List<Descriptor> descriptors, String problem) {
            validateUsage(source, firstRow);
            if (descriptors.size() > Math.min(MaterialDemand.MAX_ROWS, source.statistics.materialUsage.rows - firstRow)) {
                throw new IllegalArgumentException("施工材料描述超过当前页行数");
            }
            return new UsagePage(source, round, firstRow, suppliesRevision,
                Collections.unmodifiableList(new ArrayList<>(descriptors)), problem);
        }
    }

    /** 旧宿主与参考总需不具备供应快照，明确保留无描述的兼容回执。 */
    public static Page plain(MaterialPreparation.Page page) {
        return new Page(page, "", -1, Collections.emptyList());
    }

    static Page describe(MaterialPreparation.Page page, String scopeToken, ForgeMaterialSupplies.Snapshot supplies, Page previous) {
        if (page.rows.size() > MaterialDemand.MAX_ROWS) throw new IllegalArgumentException("材料描述超过当前页行数");
        if (previous != null && previous.scopeToken.equals(scopeToken) && previous.suppliesRevision == supplies.revision()
            && previous.descriptors.size() == page.rows.size()) {
            boolean same = true;
            for (int i = 0; i < page.rows.size(); i++) if (previous.descriptors.get(i).material.compareItem(page.rows.get(i).material) != 0) {
                same = false; break;
            }
            if (same) return new Page(page, scopeToken, supplies.revision(), previous.descriptors);
        }
        List<MaterialDemand.Row> rows = new ArrayList<>(page.rows.size());
        for (MaterialPreparation.Item row : page.rows) rows.add(row.material);
        return new Page(page, scopeToken, supplies.revision(), describeRows(rows, supplies));
    }

    /** 不具备固定作业供应的宿主保留数字页，明确没有描述。 */
    public static UsagePage plainUsage(ConstructionStatus source, int firstRow) {
        validateUsage(source, firstRow);
        return new UsagePage(source, null, firstRow, -1, Collections.emptyList(), "");
    }

    static UsagePage describeUsage(ConstructionStatus source, UUID round, int firstRow, ForgeMaterialSupplies.Snapshot supplies) {
        validateUsage(source, firstRow);
        MaterialUsage.Snapshot usage = source.statistics.materialUsage;
        int end = firstRow + Math.min(MaterialDemand.MAX_ROWS, usage.rows - firstRow);
        List<MaterialDemand.Row> rows = new ArrayList<>(end - firstRow);
        long bytes = 0;
        String problem = "";
        for (int index = firstRow; index < end; index++) {
            club.heiqi.qz_architect.core.construction.ConstructionData.Material material = usage.valueAt(index).keyMaterial;
            byte[] data = material.data();
            long rowBytes = 192L + material.identity.length() * 2L + (data == null ? 0 : data.length);
            if (rowBytes > MaterialDemand.MAX_PAGE_BYTES - bytes) {
                problem = "部分施工材料显示资料超过当前页额度";
                continue;
            }
            rows.add(new MaterialDemand.Row(material.identity, material.damage, 1, data));
            bytes += rowBytes;
        }
        return new UsagePage(source, Objects.requireNonNull(round), firstRow, supplies.revision(), describeRows(rows, supplies), problem);
    }

    private static void validateUsage(ConstructionStatus source, int firstRow) {
        Objects.requireNonNull(source);
        int rows = source.statistics.materialUsage.rows;
        if (source.mode != ConstructionStatus.Mode.SURVIVAL || firstRow < 0 || firstRow % MaterialDemand.MAX_ROWS != 0
            || (rows == 0 ? firstRow != 0 : firstRow >= rows)) throw new IllegalArgumentException("施工材料描述页已变化");
    }

    private static List<Descriptor> describeRows(List<MaterialDemand.Row> rows, ForgeMaterialSupplies.Snapshot supplies) {
        if (rows.size() > MaterialDemand.MAX_ROWS) throw new IllegalArgumentException("材料描述超过当前页行数");
        long bytes = 0;
        // 完整行与描述固定占用共同计费；显示额度不足仅撤元数据，不阻断原统计数字页。
        for (MaterialDemand.Row row : rows) bytes = Math.addExact(bytes, row.memoryBytes() + 96L);
        List<Descriptor> values = new ArrayList<>(rows.size());
        for (MaterialDemand.Row row : rows) {
            Descriptor value;
            try {
                if (bytes > MaterialDemand.MAX_PAGE_BYTES) throw new IOException("材料描述来源超过显示页工作集");
                String label = Objects.requireNonNull(supplies.label(row));
                String unit = Objects.requireNonNull(supplies.unit(row));
                if (label.length() > MaterialDemand.MAX_IDENTITY_LENGTH || unit.length() > 128)
                    throw new IOException("材料名称或单位超过显示额度");
                MaterialDemand.Row icon = supplies.displayItem(row);
                if (icon != null) {
                    if (icon.count != 1 || ForgeStoredItems.restore(icon) == null) throw new IOException("材料图标不是可精确重建的真实单件物品");
                }
                long additional = 2L * (label.length() + unit.length()) + (icon == null ? 0 : icon.memoryBytes());
                if (additional > MaterialDemand.MAX_PAGE_BYTES - bytes) throw new IOException("材料图标与文字超过显示页工作集");
                bytes += additional;
                value = new Descriptor(row, label, unit, icon, "");
            } catch (IOException | RuntimeException failure) {
                value = new Descriptor(row, row.identity, "", null, "材料显示资料不可用");
            }
            values.add(value);
        }
        return Collections.unmodifiableList(values);
    }
}
