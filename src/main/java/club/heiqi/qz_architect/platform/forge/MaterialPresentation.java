package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialSupplies;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 当前备料页的宿主显示事实；数量、精确身份与操作资格仍由原Core页承担。 */
public final class MaterialPresentation {
    private MaterialPresentation() {}

    public static final class Descriptor {
        public final MaterialDemand.Row material, displayItem;
        public final String label, unit, problem;

        private Descriptor(MaterialDemand.Row material, String label, String unit, MaterialDemand.Row displayItem, String problem) {
            this.material = Objects.requireNonNull(material);
            this.label = Objects.requireNonNull(label);
            this.unit = Objects.requireNonNull(unit);
            this.displayItem = displayItem;
            this.problem = Objects.requireNonNull(problem);
        }
    }

    public static final class Page {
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

        /** 摘要键只供UI绑定；描述归属仍比较完整资料，不按数量或显示名匹配。 */
        public Descriptor find(MaterialDemand.Row material) {
            for (Descriptor value : descriptors) if (value.material.compareItem(material) == 0) return value;
            return null;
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
        long bytes = 0;
        // 每行描述对象的固定占用先计入；回退不再分配icon或复制完整身份资料。
        for (MaterialPreparation.Item row : page.rows) bytes = Math.addExact(bytes, row.material.memoryBytes() + 96L);
        if (bytes > MaterialDemand.MAX_PAGE_BYTES) throw new IllegalArgumentException("材料描述来源超过显示页工作集");
        List<Descriptor> values = new ArrayList<>(page.rows.size());
        for (MaterialPreparation.Item row : page.rows) {
            Descriptor value;
            try {
                String label = Objects.requireNonNull(supplies.label(row.material));
                String unit = Objects.requireNonNull(supplies.unit(row.material));
                if (label.length() > MaterialDemand.MAX_IDENTITY_LENGTH || unit.length() > 128)
                    throw new IOException("材料名称或单位超过显示额度");
                MaterialDemand.Row icon = supplies.displayItem(row.material);
                if (icon != null) {
                    if (icon.count != 1 || ForgeStoredItems.restore(icon) == null) throw new IOException("材料图标不是可精确重建的真实单件物品");
                }
                long additional = 2L * (label.length() + unit.length()) + (icon == null ? 0 : icon.memoryBytes());
                if (additional > MaterialDemand.MAX_PAGE_BYTES - bytes) throw new IOException("材料图标与文字超过显示页工作集");
                bytes += additional;
                value = new Descriptor(row.material, label, unit, icon, "");
            } catch (IOException | RuntimeException failure) {
                value = new Descriptor(row.material, row.material.identity, "", null, "材料显示资料不可用");
            }
            values.add(value);
        }
        return new Page(page, scopeToken, supplies.revision(), Collections.unmodifiableList(values));
    }
}
