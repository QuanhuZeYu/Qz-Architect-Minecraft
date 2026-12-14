package club.heiqi.qz_architect.platform.forge.remote;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureProgress;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Diagnostic;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Statistics;
import club.heiqi.qz_architect.core.construction.MaterialUsage;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.tool.ToolSession.CaptureStatus;

/** 实例与作业的不可变快照；不传输执行器、作业资源和现场引用。 */
public final class StateCodec {

    private StateCodec() {}

    private static boolean flag(DataInput in) throws IOException {
        int value = in.readUnsignedByte();
        if (value > 1) throw new IOException("非法状态标志");
        return value == 1;
    }

    private static long count(DataInput in) throws IOException {
        long value = in.readLong();
        if (value < 0) throw new IOException("状态计数不能为负");
        return value;
    }

    public static void config(DataOutput out, ConstructionConfig value) throws IOException {
        Wire.enumeration(out, value.axis);
        out.writeBoolean(value.reverse);
        out.writeBoolean(value.chunkSlices);
        out.writeBoolean(value.force);
        out.writeBoolean(value.retainConnections);
        Wire.enumeration(out, value.tracking);
        out.writeByte(value.initialContents.key());
    }

    public static ConstructionConfig config(DataInput in) throws IOException {
        Axis axis = Wire.enumeration(in, Axis.values());
        boolean reverse = flag(in), slices = flag(in), force = flag(in), connections = flag(in);
        ConstructionConfig.Tracking tracking = Wire.enumeration(in, ConstructionConfig.Tracking.values());
        int key = in.readUnsignedByte();
        if ((key & ~7) != 0) throw new IOException("非法初装配置");
        ConstructionConfig.InitialContents initial = new ConstructionConfig.InitialContents(
            (key & 1) != 0, (key & 2) != 0, (key & 4) != 0);
        return new ConstructionConfig(axis, reverse, slices, force, connections, tracking, initial);
    }

    public static void transform(DataOutput out, SpatialTransform value) throws IOException {
        for (Axis axis : Axis.values()) out.writeLong(value.anchor(axis));
        for (int axis : value.basis()) out.writeByte(axis);
    }

    /** 变换请求只提交世界锚点与姿态。ServerRuntime 按权威尺寸重建局部锚点并核对整个范围。 */
    public static SpatialTransform transform(DataInput in) throws IOException {
        return transform(in, 1, 1, 1);
    }

    private static SpatialTransform transform(DataInput in, long sx, long sy, long sz) throws IOException {
        long x = in.readLong(), y = in.readLong(), z = in.readLong();
        int[] basis = { in.readByte(), in.readByte(), in.readByte() };
        try {
            return SpatialTransform.restore(sx, sy, sz, x, y, z, basis);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("非法实例变换", invalid);
        }
    }

    public static void instance(DataOutput out, InstanceFacts value) throws IOException {
        Wire.uuid(out, value.id);
        Wire.uuid(out, value.owner);
        Wire.identity(out, value.content);
        out.writeInt(value.dimension);
        out.writeLong(value.sizeX);
        out.writeLong(value.sizeY);
        out.writeLong(value.sizeZ);
        out.writeLong(value.revision);
        transform(out, value.transform);
        Wire.enumeration(out, value.display);
        out.writeFloat(value.opacity);
        out.writeBoolean(value.contentProblem != null);
        if (value.contentProblem != null) Wire.text(out, value.contentProblem);
        config(out, value.construction);
    }

    public static InstanceFacts instance(DataInput in) throws IOException {
        UUID id = Wire.uuid(in), owner = Wire.uuid(in);
        BlueprintIdentity content = Wire.identity(in);
        int dimension = in.readInt();
        long sx = in.readLong(), sy = in.readLong(), sz = in.readLong(), revision = in.readLong();
        SpatialTransform transform = transform(in, sx, sy, sz);
        InstanceFacts.Display display = Wire.enumeration(in, InstanceFacts.Display.values());
        float opacity = in.readFloat();
        String problem = flag(in) ? Wire.text(in) : null;
        try {
            return new InstanceFacts(id, owner, content, dimension, sx, sy, sz, revision, transform, display, opacity,
                problem, config(in));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("非法实例状态", invalid);
        }
    }

    public static void capture(DataOutput out, CaptureStatus value) throws IOException {
        Wire.uuid(out, value.id);
        Wire.text(out, value.name);
        Wire.enumeration(out, value.state);
        Wire.enumeration(out, value.waiting);
        Wire.text(out, value.detail);
        out.writeLong(value.completedCells);
        out.writeLong(value.totalCells);
        out.writeLong(value.capturedEntities);
        out.writeBoolean(value.content != null);
        if (value.content != null) Wire.identity(out, value.content);
        CaptureProgress progress = value.progress;
        out.writeLong(progress.minX);
        out.writeLong(progress.minY);
        out.writeLong(progress.minZ);
        out.writeLong(progress.sizeX);
        out.writeLong(progress.sizeY);
        out.writeLong(progress.sizeZ);
        out.writeLong(progress.completedUnits);
        out.writeLong(progress.startedUnits);
    }

    public static CaptureStatus capture(DataInput in) throws IOException {
        UUID id = Wire.uuid(in);
        String name = Wire.text(in);
        CaptureJob.State state = Wire.enumeration(in, CaptureJob.State.values());
        CaptureJob.Waiting waiting = Wire.enumeration(in, CaptureJob.Waiting.values());
        String detail = Wire.text(in);
        long completed = count(in), total = count(in), entities = count(in);
        BlueprintIdentity content = flag(in) ? Wire.identity(in) : null;
        try {
            CaptureProgress progress = new CaptureProgress(in.readLong(), in.readLong(), in.readLong(), in.readLong(),
                in.readLong(), in.readLong(), in.readLong(), in.readLong());
            long cells = Math.multiplyExact(Math.multiplyExact(progress.sizeX, progress.sizeY), progress.sizeZ);
            if (completed > total || total != cells) throw new IOException("捕获格数与范围不符");
            return new CaptureStatus(id, name, state, waiting, detail, completed, total, entities, content, progress);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new IOException("非法捕获进度", invalid);
        }
    }

    public static void construction(DataOutput out, ConstructionStatus value) throws IOException {
        Wire.uuid(out, value.instance);
        Wire.enumeration(out, value.mode);
        Wire.enumeration(out, value.state);
        Wire.enumeration(out, value.stage);
        out.writeLong(value.completed);
        out.writeLong(value.total);
        statistics(out, value.statistics);
        out.writeInt(value.diagnostics.size());
        for (Diagnostic diagnostic : value.diagnostics) {
            Wire.enumeration(out, diagnostic.kind);
            Wire.text(out, diagnostic.context);
            Wire.text(out, diagnostic.message);
        }
        out.writeBoolean(value.report != null);
        if (value.report != null) report(out, value.report);
    }

    public static ConstructionStatus construction(DataInput in) throws IOException {
        UUID id = Wire.uuid(in);
        ConstructionStatus.Mode mode = Wire.enumeration(in, ConstructionStatus.Mode.values());
        ConstructionStatus.State state = Wire.enumeration(in, ConstructionStatus.State.values());
        ConstructionStatus.Stage stage = Wire.enumeration(in, ConstructionStatus.Stage.values());
        long completed = count(in), total = count(in);
        try {
            Statistics statistics = statistics(in);
            // 两类作业均只保留首个单项异常与作业失败。
            int size = Wire.count(in, 2);
            List<Diagnostic> diagnostics = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                Diagnostic.Kind kind = Wire.enumeration(in, Diagnostic.Kind.values());
                diagnostics.add(new Diagnostic(kind, Wire.text(in), Wire.text(in)));
            }
            ConstructionReport report = flag(in) ? report(in) : null;
            return new ConstructionStatus(id, mode, state, stage, completed, total, statistics, diagnostics, report);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("非法施工状态", invalid);
        }
    }

    private static void statistics(DataOutput out, Statistics value) throws IOException {
        out.writeLong(value.completedRows);
        out.writeLong(value.placedActions);
        out.writeLong(value.satisfiedOnCheck);
        out.writeLong(value.missing);
        out.writeLong(value.conflicts);
        out.writeLong(value.unsupported);
        out.writeLong(value.errors);
        out.writeLong(value.references);
        MaterialUsage.Snapshot usage = value.materialUsage;
        // 只有未提供身份的旧式计数不能由材料行推导。
        boolean totalsOnly = value.materialTotalsAvailable && usage.rows == 0;
        out.writeBoolean(totalsOnly);
        if (totalsOnly) {
            out.writeLong(value.usedMaterials);
            out.writeLong(value.returnedMaterials);
            out.writeLong(value.uncertainMaterials);
            return;
        }
        out.writeLong(usage.revision);
        out.writeBoolean(usage.limited);
        out.writeInt(usage.rows);
        for (int i = 0; i < usage.rows; i++) {
            MaterialUsage.Row row = usage.valueAt(i);
            QueryCodec.material(out, row.keyMaterial);
            out.writeLong(row.used);
            out.writeLong(row.returned);
            out.writeLong(row.uncertain);
            out.writeBoolean(row.overflow);
        }
    }

    private static Statistics statistics(DataInput in) throws IOException {
        long completed = count(in), placed = count(in), satisfied = count(in), missing = count(in);
        long conflicts = count(in), unsupported = count(in), errors = count(in), references = count(in);
        if (flag(in)) {
            return new Statistics(completed, placed, satisfied, missing, conflicts, unsupported, errors, references,
                count(in), count(in), count(in));
        }
        long revision = count(in);
        boolean limited = flag(in);
        int rows = Wire.count(in, MaterialUsage.MAX_ROWS);
        MaterialUsage.Snapshot.Builder builder = new MaterialUsage.Snapshot.Builder();
        for (int i = 0; i < rows; i++) {
            builder.add(QueryCodec.material(in), count(in), count(in), count(in), flag(in));
        }
        return new Statistics(completed, placed, satisfied, missing, conflicts, unsupported, errors, references,
            builder.build(revision, limited));
    }

    private static void report(DataOutput out, ConstructionReport value) throws IOException {
        instance(out, value.origin);
        Wire.uuid(out, value.round);
        out.writeLong(value.otherBlocked);
        out.writeLong(value.unlocated);
        out.writeInt(value.issues.size());
        for (ConstructionIssue issue : value.issues) {
            Wire.enumeration(out, issue.status);
            Wire.text(out, issue.identity);
            Wire.text(out, issue.reason);
            out.writeLong(issue.count);
            out.writeLong(issue.x);
            out.writeLong(issue.y);
            out.writeLong(issue.z);
            long[] world = issue.worldCell();
            out.writeBoolean(world != null);
            if (world != null) {
                for (long coordinate : world) out.writeLong(coordinate);
            }
        }
    }

    private static ConstructionReport report(DataInput in) throws IOException {
        InstanceFacts origin = instance(in);
        UUID round = Wire.uuid(in);
        long other = count(in), unlocated = count(in);
        int groups = Wire.count(in, 32);
        List<ConstructionIssue> issues = new ArrayList<>(groups);
        for (int i = 0; i < groups; i++) {
            ConstructionData.Status status = Wire.enumeration(in, ConstructionData.Status.values());
            String identity = Wire.text(in, 160 * 3), reason = Wire.text(in, 256 * 3);
            long occurrences = count(in), x = in.readLong(), y = in.readLong(), z = in.readLong();
            long[] world = flag(in) ? new long[] { in.readLong(), in.readLong(), in.readLong() } : null;
            issues.add(new ConstructionIssue(status, identity, reason, occurrences, x, y, z, world));
        }
        return new ConstructionReport(origin, round, issues, other, unlocated);
    }
}
