package club.heiqi.qz_architect.platform.forge.remote;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.construction.SiteReview;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation.Descriptor;

/** 只传递已完成的查询窗口和回执；不跨端持有扫描器、供应快照或宿主对象。 */
public final class QueryCodec {

    private static final int IDENTITY_BYTES = MaterialDemand.MAX_IDENTITY_LENGTH * 3;
    private static final int BRIEF_BYTES = SiteInspection.MAX_BRIEF * 3;
    private static final int USAGE_DATA_BYTES = 128 * 1024;

    private QueryCodec() {}

    private static void data(DataOutput out, byte[] value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) Wire.bytes(out, value);
    }

    private static byte[] data(DataInput in, int limit) throws IOException {
        return in.readBoolean() ? Wire.bytes(in, limit) : null;
    }

    static void material(DataOutput out, Material value) throws IOException {
        byte[] bytes = value.data();
        if (value.identity.length() > USAGE_DATA_BYTES || bytes != null && bytes.length > USAGE_DATA_BYTES) {
            throw new IOException("施工用量材料超过额度");
        }
        Wire.text(out, value.identity);
        out.writeInt(value.damage);
        out.writeLong(value.count);
        data(out, bytes);
    }

    static Material material(DataInput in) throws IOException {
        return new Material(Wire.text(in, USAGE_DATA_BYTES * 3), in.readInt(), in.readLong(),
            data(in, USAGE_DATA_BYTES));
    }

    public static void row(DataOutput out, MaterialDemand.Row value) throws IOException {
        Wire.text(out, value.identity);
        out.writeInt(value.damage);
        out.writeLong(value.count);
        data(out, value.data());
    }

    public static MaterialDemand.Row row(DataInput in) throws IOException {
        return new MaterialDemand.Row(Wire.text(in, IDENTITY_BYTES), in.readInt(), in.readLong(),
            data(in, MaterialDemand.MAX_DATA_BYTES));
    }

    private static void cursor(DataOutput out, String next) throws IOException {
        out.writeBoolean(next != null);
        if (next != null) Wire.text(out, next);
    }

    private static String cursor(DataInput in) throws IOException {
        return in.readBoolean() ? Wire.text(in) : null;
    }

    public static void demand(DataOutput out, MaterialDemand.Page page) throws IOException {
        out.writeInt(page.rows.size());
        for (MaterialDemand.Row item : page.rows) row(out, item);
        out.writeBoolean(page.more);
        cursor(out, page.nextCursor);
        out.writeLong(page.unresolved);
        out.writeBoolean(page.complete);
        out.writeLong(page.revision);
        out.writeLong(page.processedCells);
        out.writeLong(page.totalCells);
        out.writeLong(page.processedExtras);
        out.writeLong(page.totalExtras);
        out.writeLong(page.processedMergeRows);
        Wire.enumeration(out, page.tracking);
        out.writeBoolean(page.remaining);
        out.writeLong(page.unverified);
        out.writeLong(page.unloaded);
        out.writeLong(page.conflicts);
        out.writeLong(page.unsupported);
    }

    public static MaterialDemand.Page demand(DataInput in) throws IOException {
        int size = Wire.count(in, MaterialDemand.MAX_ROWS);
        List<MaterialDemand.Row> rows = new ArrayList<>(size);
        for (int i = 0; i < size; i++) rows.add(row(in));
        return new MaterialDemand.Page(rows, in.readBoolean(), cursor(in), in.readLong(), in.readBoolean(),
            in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong(),
            Wire.enumeration(in, ConstructionConfig.Tracking.values()), in.readBoolean(),
            in.readLong(), in.readLong(), in.readLong(), in.readLong());
    }

    public static void preparation(DataOutput out, MaterialPreparation.Page page) throws IOException {
        out.writeInt(page.rows.size());
        for (MaterialPreparation.Item item : page.rows) {
            row(out, item.material);
            Wire.text(out, item.key);
            out.writeLong(item.stored);
            out.writeLong(item.available);
            out.writeBoolean(item.complete);
        }
        out.writeLong(page.containerRevision);
        out.writeLong(page.unresolved);
        out.writeBoolean(page.locked);
        cursor(out, page.nextCursor);
        out.writeBoolean(page.complete);
        out.writeLong(page.revision);
        out.writeLong(page.processedCells);
        out.writeLong(page.totalCells);
        out.writeLong(page.processedExtras);
        out.writeLong(page.totalExtras);
        out.writeLong(page.processedMergeRows);
        Wire.enumeration(out, page.tracking);
        out.writeBoolean(page.remaining);
        out.writeLong(page.unverified);
        out.writeLong(page.unloaded);
        out.writeLong(page.conflicts);
        out.writeLong(page.unsupported);
        out.writeBoolean(page.refreshing);
        out.writeBoolean(page.resetPage);
    }

    public static MaterialPreparation.Page preparation(DataInput in) throws IOException {
        int size = Wire.count(in, MaterialDemand.MAX_ROWS);
        List<MaterialPreparation.Item> rows = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            rows.add(new MaterialPreparation.Item(row(in), Wire.text(in), in.readLong(), in.readLong(),
                in.readBoolean()));
        }
        return new MaterialPreparation.Page(rows, in.readLong(), in.readLong(), in.readBoolean(), cursor(in),
            in.readBoolean(), in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong(),
            Wire.enumeration(in, ConstructionConfig.Tracking.values()), in.readBoolean(),
            in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readBoolean(), in.readBoolean());
    }

    public static void materials(DataOutput out, Materials.Page page) throws IOException {
        Wire.uuid(out, page.instance);
        out.writeLong(page.containerRevision);
        out.writeLong(page.factsRevision);
        out.writeBoolean(page.more);
        out.writeBoolean(page.hasItems);
        out.writeBoolean(page.locked);
        Wire.text(out, page.nextCursor);
        out.writeInt(page.rows.size());
        for (Materials.Row item : page.rows) {
            Wire.text(out, item.key);
            Wire.text(out, item.identity);
            out.writeInt(item.damage);
            out.writeLong(item.need);
            out.writeLong(item.stored);
            out.writeBoolean(item.hasTag);
            if (item.hasTag) data(out, item.data());
        }
        out.writeInt(page.sources.size());
        for (Materials.Source source : page.sources) {
            out.writeInt(source.slot);
            Wire.text(out, source.key);
            Wire.text(out, source.identity);
            out.writeInt(source.damage);
            Wire.text(out, source.name);
            out.writeInt(source.available);
            out.writeBoolean(source.hasTag);
            if (source.hasTag) data(out, source.data());
        }
    }

    public static Materials.Page materials(DataInput in) throws IOException {
        UUID instance = Wire.uuid(in);
        long container = in.readLong();
        long facts = in.readLong();
        boolean more = in.readBoolean();
        boolean hasItems = in.readBoolean();
        boolean locked = in.readBoolean();
        String next = Wire.text(in);
        int size = Wire.count(in, Materials.MAX_ROWS);
        List<Materials.Row> rows = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            String key = Wire.text(in);
            String identity = Wire.text(in, IDENTITY_BYTES);
            int damage = in.readInt();
            long need = in.readLong();
            long stored = in.readLong();
            boolean hasTag = in.readBoolean();
            byte[] bytes = hasTag ? data(in, Materials.MAX_DATA_BYTES) : null;
            rows.add(bytes == null ? new Materials.Row(key, identity, damage, hasTag, need, stored)
                : new Materials.Row(key, identity, damage, bytes, need, stored));
        }
        int slots = Wire.count(in, Materials.MAX_SOURCES);
        List<Materials.Source> sources = new ArrayList<>(slots);
        for (int i = 0; i < slots; i++) {
            int slot = in.readInt();
            String key = Wire.text(in);
            String identity = Wire.text(in, IDENTITY_BYTES);
            int damage = in.readInt();
            String name = Wire.text(in);
            int available = in.readInt();
            boolean hasTag = in.readBoolean();
            byte[] bytes = hasTag ? data(in, Materials.MAX_DATA_BYTES) : null;
            sources.add(bytes == null ? new Materials.Source(slot, key, identity, damage, hasTag, name, available)
                : new Materials.Source(slot, key, identity, damage, bytes, name, available));
        }
        return new Materials.Page(instance, container, facts, more, hasItems, locked, next, rows, sources);
    }

    public static void result(DataOutput out, Materials.Result value) throws IOException {
        Wire.uuid(out, value.instance);
        Wire.enumeration(out, value.code);
        out.writeBoolean(value.total != null);
        if (value.total != null) {
            out.writeLong(value.total.actualMoved);
            out.writeLong(value.total.requested);
        }
        out.writeLong(value.containerRevision);
        out.writeLong(value.unresolved);
        out.writeBoolean(value.reconstructionUnavailable);
        Wire.text(out, value.diagnostic);
    }

    public static Materials.Result result(DataInput in) throws IOException {
        UUID instance = Wire.uuid(in);
        Materials.Code code = Wire.enumeration(in, Materials.Code.values());
        Materials.TransferTotal total = in.readBoolean()
            ? new Materials.TransferTotal(in.readLong(), in.readLong()) : null;
        return new Materials.Result(instance, code, total, in.readLong(), in.readLong(), in.readBoolean(),
            Wire.text(in));
    }

    public static void cell(DataOutput out, SiteInspection.Cell cell) throws IOException {
        out.writeLong(cell.x);
        out.writeLong(cell.y);
        out.writeLong(cell.z);
    }

    public static SiteInspection.Cell cell(DataInput in) throws IOException {
        return new SiteInspection.Cell(in.readLong(), in.readLong(), in.readLong());
    }

    private static void side(DataOutput out, SiteInspection.Side side) throws IOException {
        out.writeBoolean(side != null);
        if (side == null) return;
        Wire.text(out, side.identity);
        out.writeInt(side.fields.size());
        for (Map.Entry<String, String> field : side.fields.entrySet()) {
            Wire.text(out, field.getKey());
            Wire.text(out, field.getValue());
        }
    }

    private static SiteInspection.Side side(DataInput in) throws IOException {
        if (!in.readBoolean()) return null;
        String identity = Wire.text(in, BRIEF_BYTES);
        int size = Wire.count(in, SiteInspection.MAX_FIELDS);
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            if (fields.put(Wire.text(in, SiteInspection.MAX_FIELD_KEY * 3), Wire.text(in, BRIEF_BYTES)) != null) {
                throw new IOException("现场描述字段重复");
            }
        }
        return SiteInspection.Side.restore(identity, fields);
    }

    public static void inspection(DataOutput out, SiteInspection.Result value) throws IOException {
        cell(out, value.cell);
        Wire.enumeration(out, value.status);
        side(out, value.target);
        side(out, value.actual);
        Wire.text(out, value.problem);
    }

    public static SiteInspection.Result inspection(DataInput in) throws IOException {
        return new SiteInspection.Result(cell(in), Wire.enumeration(in, SiteInspection.Status.values()),
            side(in), side(in), Wire.text(in, BRIEF_BYTES));
    }

    public static void review(DataOutput out, SiteReview value) throws IOException {
        out.writeLong(value.total);
        out.writeLong(value.matching);
        out.writeLong(value.missing);
        out.writeLong(value.occupied);
        out.writeLong(value.different);
        out.writeLong(value.unchecked);
        out.writeLong(value.unsupported);
        out.writeBoolean(value.example != null);
        if (value.example != null) inspection(out, value.example);
    }

    public static SiteReview review(DataInput in) throws IOException {
        return SiteReview.restore(in.readLong(), in.readLong(), in.readLong(), in.readLong(), in.readLong(),
            in.readLong(), in.readLong(), in.readBoolean() ? inspection(in) : null);
    }

    public static void presentation(DataOutput out, MaterialPresentation.Page value) throws IOException {
        preparation(out, value.page);
        Wire.text(out, value.scopeToken);
        out.writeLong(value.suppliesRevision);
        descriptors(out, value.descriptors, value.page.rows);
    }

    public static MaterialPresentation.Page presentation(DataInput in) throws IOException {
        MaterialPreparation.Page page = preparation(in);
        return MaterialPresentation.Page.restore(page, Wire.text(in), in.readLong(), descriptors(in, page.rows));
    }

    public static void usage(DataOutput out, MaterialPresentation.UsagePage page) throws IOException {
        Wire.uuid(out, page.instance);
        out.writeLong(page.usageRevision);
        out.writeBoolean(page.round != null);
        if (page.round != null) Wire.uuid(out, page.round);
        out.writeInt(page.firstRow);
        out.writeLong(page.suppliesRevision);
        descriptors(out, page.descriptors, null);
        Wire.text(out, page.problem);
    }

    /** 描述附着于发起请求时的客户端对象；重建状态会使 UsagePage.matches 失效。 */
    public static MaterialPresentation.UsagePage usage(DataInput in, ConstructionStatus source) throws IOException {
        if (!Wire.uuid(in).equals(source.instance) || in.readLong() != source.statistics.materialUsage.revision) {
            throw new IOException("施工材料描述来源已变化");
        }
        UUID round = in.readBoolean() ? Wire.uuid(in) : null;
        return MaterialPresentation.UsagePage.restore(source, round, in.readInt(), in.readLong(),
            descriptors(in, null), Wire.text(in));
    }

    private static void descriptors(DataOutput out, List<Descriptor> values, List<MaterialPreparation.Item> rows)
        throws IOException {
        if (values.size() > MaterialDemand.MAX_ROWS) throw new IOException("材料描述超出页限制");
        out.writeInt(values.size());
        for (int i = 0; i < values.size(); i++) {
            Descriptor value = values.get(i);
            // 同页缓存可复用物品身份，但描述来源的数量可能与当前备料行不同。
            boolean shared = rows != null && i < rows.size() && value.material.compareItem(rows.get(i).material) == 0;
            out.writeBoolean(shared);
            if (shared) out.writeLong(value.material.count);
            else row(out, value.material);
            Wire.text(out, value.label);
            Wire.text(out, value.unit);
            out.writeBoolean(value.displayItem != null);
            if (value.displayItem != null) row(out, value.displayItem);
            Wire.text(out, value.problem);
        }
    }

    private static List<Descriptor> descriptors(DataInput in, List<MaterialPreparation.Item> rows) throws IOException {
        int size = Wire.count(in, rows == null ? MaterialDemand.MAX_ROWS : rows.size());
        List<Descriptor> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            MaterialDemand.Row material;
            if (in.readBoolean()) {
                if (rows == null) throw new IOException("缺少材料描述对应的备料行");
                material = rows.get(i).material.withCount(in.readLong());
            } else {
                material = row(in);
            }
            String label = Wire.text(in, IDENTITY_BYTES);
            String unit = Wire.text(in, 128 * 3);
            MaterialDemand.Row icon = in.readBoolean() ? row(in) : null;
            values.add(new Descriptor(material, label, unit, icon, Wire.text(in)));
        }
        return values;
    }
}
