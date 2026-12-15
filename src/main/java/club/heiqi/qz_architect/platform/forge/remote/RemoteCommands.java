package club.heiqi.qz_architect.platform.forge.remote;

import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.construction.SiteReview;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.core.library.BlueprintMarks;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.core.tool.ToolSession.LibraryPage;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;
import club.heiqi.qz_architect.core.tool.ToolSession.Query;
import club.heiqi.qz_architect.platform.forge.LocalCards;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;

/** 每个连接独占请求序列。取消只释放查询，已提交的写操作仍由原会话裁决。 */
public final class RemoteCommands {

    private static final int REQUEST = 40, CANCEL = 41, RESULT = 42, FAILURE = 43, CHANGED = 44;
    private static final int MAX_PENDING = 32;
    private static final String BUSY = "操作过多，请稍后重试";

    private RemoteCommands() {}

    private enum Method {
        CAPTURE, PLACE, TRANSFORM, CONFIGURE, REMOVE, RESTORE, BUILD, STOP,
        DEMAND, INSPECT, WATCH, REVIEW, PREPARATION, MATERIALS,
        REPLENISH, WITHDRAW, FILL, WITHDRAW_ALL, REPLENISH_ALL, USE, PRESENTATION, USAGE
    }

    private interface Reader<T> {
        T read(DataInput in) throws IOException;
    }

    private interface Encoder<T> {
        void write(DataOutput out, T value) throws IOException;
    }

    private static void optional(DataOutput out, String text) throws IOException {
        out.writeBoolean(text != null);
        if (text != null) Wire.text(out, text);
    }

    private static String optional(DataInput in, int max) throws IOException {
        return in.readBoolean() ? limited(in, max) : null;
    }

    private static String limited(DataInput in, int max) throws IOException {
        String text = Wire.text(in, max * 3);
        if (text.length() > max) throw new IOException("请求文本过长");
        return text;
    }

    private static void discard(DataInput in) throws IOException {
        if (in instanceof DataInputStream) in.skipBytes(((DataInputStream) in).available());
    }

    private static void point(DataOutput out, long[] values) throws IOException {
        if (values.length != 3) throw new IOException("需要三个坐标分量");
        for (long value : values) out.writeLong(value);
    }

    private static long[] point(DataInput in) throws IOException {
        return new long[] { in.readLong(), in.readLong(), in.readLong() };
    }

    private static long revision(DataInput in) throws IOException {
        long value = in.readLong();
        if (value < 0) throw new IOException("版本号无效");
        return value;
    }

    private static final class Changes implements SiteInspection.Changes {
        private boolean dirty;

        @Override
        public Predicate<SiteInspection.Cell> drain() {
            if (!dirty) return null;
            dirty = false;
            return cell -> true;
        }
    }

    private static final class Pending<T> {
        final Reader<T> reader;
        final Consumer<Outcome<T>> reply;
        Changes changes;

        Pending(Reader<T> reader, Consumer<Outcome<T>> reply) {
            this.reader = reader;
            this.reply = reply;
        }

        void deliver(DataInput in) throws IOException {
            T value = reader.read(in);
            if (value instanceof Changes) changes = (Changes) value;
            reply.accept(Outcome.ok(value));
        }
    }

    public static final class Client implements ToolSession.Backend {
        private final Wire.Sender sender;
        private final LocalCards local;
        private final BiConsumer<BlueprintIdentity, Consumer<Outcome<BlueprintIdentity>>> ensureUploaded;
        private final Map<Long, Pending<?>> pending = new HashMap<>();
        private final List<Long> cancelling = new ArrayList<>();
        private final Set<Object> uploading = new HashSet<>();
        private long sequence;
        private boolean closed;

        public Client(Wire.Sender sender, LocalCards local,
            BiConsumer<BlueprintIdentity, Consumer<Outcome<BlueprintIdentity>>> ensureUploaded) {
            this.sender = sender;
            this.local = local;
            this.ensureUploaded = ensureUploaded;
        }

        private boolean available() {
            return !closed && pending.size() + cancelling.size() + uploading.size() < MAX_PENDING;
        }

        private <T> Query request(Method method, Wire.Writer args, Reader<T> reader, Consumer<Outcome<T>> reply) {
            if (!available()) {
                reply.accept(Outcome.failed(closed ? "工具会话已关闭" : BUSY));
                return Query.NONE;
            }
            long id = ++sequence;
            pending.put(id, new Pending<>(reader, reply));
            try {
                sender.send(REQUEST, out -> {
                    out.writeLong(id);
                    Wire.enumeration(out, method);
                    args.write(out);
                });
            } catch (RejectedExecutionException | IllegalStateException failure) {
                pending.remove(id);
                reply.accept(Outcome.failed(failure.getMessage()));
                return Query.NONE;
            }
            return () -> {
                if (pending.remove(id) != null) {
                    cancelling.add(id);
                    tick();
                }
            };
        }

        public void tick() {
            Iterator<Long> iterator = cancelling.iterator();
            while (iterator.hasNext()) {
                long id = iterator.next();
                try {
                    sender.send(CANCEL, out -> out.writeLong(id));
                    iterator.remove();
                } catch (RejectedExecutionException busy) {
                    return;
                } catch (IllegalStateException disconnected) {
                    // 查询已从 pending 摘除，断线后无需再投递取消。
                    cancelling.clear();
                    return;
                }
            }
        }

        public void receive(int opcode, DataInput in) throws IOException {
            long id = in.readLong();
            Pending<?> call = pending.get(id);
            if (call == null) {
                // 取消前已在途的回执仍可到达，只丢弃这一帧。
                discard(in);
                return;
            }
            switch (opcode) {
                case RESULT:
                    if (in.readBoolean()) pending.remove(id);
                    call.deliver(in);
                    break;
                case FAILURE:
                    pending.remove(id);
                    call.reply.accept(Outcome.failed(Wire.text(in)));
                    break;
                case CHANGED:
                    if (call.changes == null) throw new IOException("未知现场观察");
                    call.changes.dirty = true;
                    break;
                default:
                    throw new IOException("未知操作回执");
            }
        }

        public void close() {
            closed = true;
            pending.clear();
            cancelling.clear();
            uploading.clear();
        }

        @Override
        public Query library(String query, boolean favoritesOnly, UUID cursor,
            Consumer<Outcome<LibraryPage>> reply) {
            return library(query, favoritesOnly, null, cursor, reply);
        }

        @Override
        public Query library(String query, boolean favoritesOnly, BlueprintKind kind, UUID cursor,
            Consumer<Outcome<LibraryPage>> reply) {
            return local.library(query, favoritesOnly, kind, cursor, reply);
        }

        @Override
        public void renameBlueprint(BlueprintIdentity content, String name,
            Consumer<Outcome<BlueprintIdentity>> reply) {
            local.renameBlueprint(content, name, reply);
        }

        @Override
        public void markBlueprint(BlueprintIdentity content, BlueprintMarks expected, BlueprintMarks marks,
            Consumer<Outcome<BlueprintIdentity>> reply) {
            local.markBlueprint(content, expected, marks, reply);
        }

        @Override
        public void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply) {
            local.deleteBlueprint(content, reply);
        }

        @Override
        public void capture(int dimension, long[] first, long[] second, String name,
            Consumer<Outcome<UUID>> reply) {
            request(Method.CAPTURE, out -> {
                out.writeInt(dimension);
                point(out, first);
                point(out, second);
                Wire.text(out, name);
            }, Wire::uuid, reply);
        }

        @Override
        public void place(BlueprintIdentity content, int dimension, long[] target, double[] look,
            Consumer<Outcome<InstanceFacts>> reply) {
            if (!available()) {
                reply.accept(Outcome.failed(closed ? "工具会话已关闭" : BUSY));
                return;
            }
            Object ticket = new Object();
            uploading.add(ticket);
            try {
                ensureUploaded.accept(content, result -> {
                    if (!uploading.remove(ticket)) return;
                    if (!result.success()) {
                        reply.accept(Outcome.failed(result.error));
                        return;
                    }
                    request(Method.PLACE, out -> {
                        Wire.identity(out, result.value);
                        out.writeInt(dimension);
                        point(out, target);
                        if (look.length != 3) throw new IOException("需要三个视线分量");
                        for (double value : look) out.writeDouble(value);
                    }, StateCodec::instance, reply);
                });
            } catch (RejectedExecutionException busy) {
                if (uploading.remove(ticket)) reply.accept(Outcome.failed(BUSY));
            }
        }

        @Override
        public void transform(UUID instance, long revision, SpatialTransform transform,
            Consumer<Outcome<UUID>> reply) {
            request(Method.TRANSFORM, out -> {
                Wire.uuid(out, instance);
                out.writeLong(revision);
                StateCodec.transform(out, transform);
            }, Wire::uuid, reply);
        }

        @Override
        public void configureConstruction(UUID instance, ConstructionConfig config, Consumer<Outcome<UUID>> reply) {
            request(Method.CONFIGURE, out -> {
                Wire.uuid(out, instance);
                StateCodec.config(out, config);
            }, Wire::uuid, reply);
        }

        @Override
        public void remove(UUID instance, Consumer<Outcome<UUID>> reply) {
            request(Method.REMOVE, out -> Wire.uuid(out, instance), Wire::uuid, reply);
        }

        @Override
        public void restore(UUID instance, Consumer<Outcome<UUID>> reply) {
            request(Method.RESTORE, out -> Wire.uuid(out, instance), Wire::uuid, reply);
        }

        @Override
        public void build(UUID instance, Consumer<Outcome<UUID>> reply) {
            request(Method.BUILD, out -> Wire.uuid(out, instance), Wire::uuid, reply);
        }

        @Override
        public void stopRestore(UUID instance, Consumer<Outcome<UUID>> reply) {
            request(Method.STOP, out -> Wire.uuid(out, instance), Wire::uuid, reply);
        }

        @Override
        public Query materialDemand(UUID instance, String query, String cursor,
            Consumer<Outcome<MaterialDemand.Page>> reply) {
            return request(Method.DEMAND, out -> {
                Wire.uuid(out, instance);
                optional(out, query);
                optional(out, cursor);
            }, QueryCodec::demand, reply);
        }

        @Override
        public Query inspectSite(UUID instance, long revision, List<SiteInspection.Cell> cells,
            Consumer<Outcome<List<SiteInspection.Result>>> reply) {
            return request(Method.INSPECT, out -> {
                Wire.uuid(out, instance);
                out.writeLong(revision);
                out.writeInt(cells.size());
                for (SiteInspection.Cell cell : cells) QueryCodec.cell(out, cell);
            }, in -> {
                int count = Wire.count(in, SiteInspection.MAX_CELLS);
                if (count != cells.size()) throw new IOException("现场检查回执数量不符");
                List<SiteInspection.Result> results = new ArrayList<>(count);
                for (int i = 0; i < count; i++) results.add(QueryCodec.inspection(in));
                return Collections.unmodifiableList(results);
            }, reply);
        }

        @Override
        public Query watchSite(UUID instance, long revision, Consumer<Outcome<SiteInspection.Changes>> reply) {
            return request(Method.WATCH, out -> {
                Wire.uuid(out, instance);
                out.writeLong(revision);
            }, in -> new Changes(), reply);
        }

        @Override
        public Query reviewSite(UUID instance, long revision, Consumer<Outcome<SiteReview>> reply) {
            return request(Method.REVIEW, out -> {
                Wire.uuid(out, instance);
                out.writeLong(revision);
            }, QueryCodec::review, reply);
        }

        private Wire.Writer preparation(UUID instance, String query, MaterialPreparation.Filter filter,
            String cursor) {
            return out -> {
                Wire.uuid(out, instance);
                optional(out, query);
                Wire.enumeration(out, filter);
                optional(out, cursor);
            };
        }

        @Override
        public Query materialPreparation(UUID instance, String query, MaterialPreparation.Filter filter, String cursor,
            Consumer<Outcome<MaterialPreparation.Page>> reply) {
            return request(Method.PREPARATION, preparation(instance, query, filter, cursor),
                QueryCodec::preparation, reply);
        }

        @Override
        public void materials(UUID instance, String cursor, Consumer<Outcome<Materials.Page>> reply) {
            request(Method.MATERIALS, out -> {
                Wire.uuid(out, instance);
                optional(out, cursor);
            }, QueryCodec::materials, reply);
        }

        private void transfer(Method method, UUID instance, String key, long amount, long revision,
            Consumer<Outcome<Materials.Result>> reply) {
            request(method, out -> {
                Wire.uuid(out, instance);
                Wire.text(out, key);
                out.writeLong(amount);
                out.writeLong(revision);
            }, QueryCodec::result, reply);
        }

        @Override
        public void replenishMaterial(UUID instance, String key, long amount, long revision,
            Consumer<Outcome<Materials.Result>> reply) {
            transfer(Method.REPLENISH, instance, key, amount, revision, reply);
        }

        @Override
        public void withdrawMaterial(UUID instance, String key, long amount, long revision,
            Consumer<Outcome<Materials.Result>> reply) {
            transfer(Method.WITHDRAW, instance, key, amount, revision, reply);
        }

        @Override
        public void fillMaterial(UUID instance, int slot, String key, long revision,
            Consumer<Outcome<Materials.Result>> reply) {
            request(Method.FILL, out -> {
                Wire.uuid(out, instance);
                out.writeInt(slot);
                Wire.text(out, key);
                out.writeLong(revision);
            }, QueryCodec::result, reply);
        }

        @Override
        public void withdrawMaterial(UUID instance, String key, long revision,
            Consumer<Outcome<Materials.Result>> reply) {
            request(Method.WITHDRAW_ALL, out -> {
                Wire.uuid(out, instance);
                Wire.text(out, key);
                out.writeLong(revision);
            }, QueryCodec::result, reply);
        }

        @Override
        public void replenishMaterials(UUID instance, long revision, Consumer<Outcome<Materials.Result>> reply) {
            request(Method.REPLENISH_ALL, out -> {
                Wire.uuid(out, instance);
                out.writeLong(revision);
            }, QueryCodec::result, reply);
        }

        public Query materialUse(ToolSession expected, UUID instance, long revision, MaterialDemand.Row material,
            Consumer<Outcome<SiteInspection.Cell>> reply) {
            return request(Method.USE, out -> {
                Wire.uuid(out, instance);
                out.writeLong(revision);
                QueryCodec.row(out, material);
            }, in -> in.readBoolean() ? QueryCodec.cell(in) : null, reply);
        }

        public Query materialPreparationPresentation(ToolSession expected, UUID instance, String query,
            MaterialPreparation.Filter filter, String cursor, Consumer<Outcome<MaterialPresentation.Page>> reply) {
            return request(Method.PRESENTATION, preparation(instance, query, filter, cursor),
                QueryCodec::presentation, reply);
        }

        public Query constructionPresentation(ToolSession expected, UUID instance, ConstructionStatus source,
            int firstRow, Consumer<Outcome<MaterialPresentation.UsagePage>> reply) {
            if (source == null || expected.constructions().get(instance) != source) {
                reply.accept(Outcome.failed("施工作业已变化"));
                return Query.NONE;
            }
            // 进度可能快于往返延迟。运行中立即交付同源数字页，版本仍一致才补充物品描述。
            if (source.busy()) reply.accept(Outcome.ok(MaterialPresentation.plainUsage(source, firstRow)));
            return request(Method.USAGE, out -> {
                Wire.uuid(out, instance);
                out.writeLong(source.statistics.materialUsage.revision);
                out.writeInt(firstRow);
            }, in -> QueryCodec.usage(in, source), reply);
        }
    }

    private interface Invocation {
        void run(Call call);
    }

    /** 宿主监听整个世界。只对本次观察中已获准检查的格发失效信号，不发送原始世界事件。 */
    private static final class Watch {
        final UUID instance;
        final long revision;
        final Set<SiteInspection.Cell> observed = new HashSet<>();
        final Map<Call, List<SiteInspection.Cell>> checking = new HashMap<>();
        SiteInspection.Changes changes;
        boolean dirty;

        Watch(UUID instance, long revision) {
            this.instance = instance;
            this.revision = revision;
        }

        void drain() {
            Predicate<SiteInspection.Cell> changed = changes.drain();
            if (changed == null) return;
            // 检查分批读世界，结果到达前的变化也要保留；失败或取消不能泄露变动。
            checking.forEach((call, cells) -> {
                if (!call.changed && cells.stream().anyMatch(changed)) call.changed = true;
            });
            if (!dirty && observed.stream().anyMatch(changed)) dirty = true;
        }

        void accept(Call call) {
            List<SiteInspection.Cell> cells = checking.remove(call);
            if (cells == null || dirty) return;
            observed.addAll(cells);
            // 前端只报告新增检查，不报告移出窗口的格。超过额度时撤下旧窗口后重新收集。
            if (call.changed || observed.size() > 4096) dirty = true;
        }
    }

    /** 宿主在命令队列或 pumpHost 中交付。每个查询只保留最新快照，由连接 tick 统一发送。 */
    private static final class Call {
        final long id;
        final boolean changesInstances;
        Query query;
        Watch watch;
        Wire.Writer response;
        String error;
        boolean terminal, changed, encoding;

        Call(long id, Method method) {
            this.id = id;
            changesInstances = method == Method.PLACE || method == Method.TRANSFORM
                || method == Method.CONFIGURE || method == Method.REMOVE;
        }

        <T> Consumer<Outcome<T>> once(Encoder<T> encoder) {
            return stream(encoder, value -> true);
        }

        <T> Consumer<Outcome<T>> stream(Encoder<T> encoder, Predicate<T> done) {
            return outcome -> {
                if (terminal) return;
                if (!outcome.success()) {
                    fail(outcome.error);
                    return;
                }
                T value = outcome.value;
                terminal = done.test(value);
                response = out -> encoder.write(out, value);
            };
        }

        void watch(Outcome<SiteInspection.Changes> outcome) {
            if (!outcome.success()) {
                fail(outcome.error);
                return;
            }
            watch.changes = outcome.value;
            response = out -> {};
        }

        void fail(String message) {
            terminal = true;
            response = null;
            error = message == null || message.isEmpty() ? "请求失败" : message;
            if (error.length() > 4096) error = "请求失败，诊断信息过长";
        }

        boolean flush(Wire.Sender sender) {
            if (error != null) {
                sender.send(FAILURE, out -> {
                    out.writeLong(id);
                    Wire.text(out, error);
                });
                return true;
            }
            if (response != null) {
                try {
                    sender.send(RESULT, out -> {
                        encoding = true;
                        out.writeLong(id);
                        out.writeBoolean(terminal);
                        response.write(out);
                        encoding = false;
                    });
                } catch (RejectedExecutionException failure) {
                    // 只有编码过程中被拒才改回有界错误；队列满时保留原回执。
                    if (!encoding) throw failure;
                    fail(failure.getMessage());
                    return false;
                }
                response = null;
            }
            if (watch != null && watch.changes != null) {
                watch.drain();
                if (watch.dirty) {
                    sender.send(CHANGED, out -> out.writeLong(id));
                    watch.dirty = false;
                    watch.observed.clear();
                }
            }
            return terminal;
        }

        void close() {
            terminal = true;
            if (query != null) query.close();
        }
    }

    public static final class Server {
        private final Wire.Sender sender;
        private final ServerRuntime runtime;
        private final Map<Long, Call> calls = new LinkedHashMap<>();
        private Watch active;
        private long lastRequest;
        private boolean closed;

        public Server(Wire.Sender sender, ServerRuntime runtime) {
            this.sender = sender;
            this.runtime = runtime;
        }

        public void receive(int opcode, DataInput in) throws IOException {
            if (closed) return;
            long id = in.readLong();
            if (opcode == CANCEL) {
                end(in);
                Call call = calls.get(id);
                if (call != null && call.query != null) {
                    calls.remove(id);
                    release(call);
                }
                return;
            }
            if (opcode != REQUEST || id <= lastRequest) throw new IOException("无效或重复的请求");
            lastRequest = id;
            if (calls.size() >= MAX_PENDING) throw new IOException(BUSY);
            ToolSession session = runtime.session();
            Method method = Wire.enumeration(in, Method.values());
            Call call = new Call(id, method);
            calls.put(id, call);
            Invocation action;
            try {
                action = decode(session, method, in);
            } catch (IOException | IllegalArgumentException invalid) {
                // 已识别的请求独占一帧。参数越界只拒绝本次操作。
                discard(in);
                call.fail(invalid.getMessage());
                return;
            }
            end(in);
            if (session == null || !session.ready()) {
                call.fail("工具会话正在准备或已关闭");
                return;
            }
            try {
                action.run(call);
            } catch (IllegalArgumentException | IllegalStateException | RejectedExecutionException failure) {
                call.fail(failure.getMessage());
            }
        }

        private static void end(DataInput in) throws IOException {
            if (in instanceof DataInputStream && ((DataInputStream) in).available() != 0)
                throw new IOException("请求包含多余数据");
        }

        public void tick(boolean instancesSent) {
            Iterator<Call> iterator = calls.values().iterator();
            while (iterator.hasNext()) {
                Call call = iterator.next();
                // 工作台收到写入成功时必须已能选中对应版本；其他回执不等待实例扫描。
                if (call.changesInstances && call.error == null && !instancesSent) continue;
                try {
                    if (call.flush(sender)) {
                        iterator.remove();
                        release(call);
                    }
                } catch (RejectedExecutionException busy) {
                    return;
                }
            }
        }

        private void release(Call call) {
            if (active != null) {
                active.checking.remove(call);
                if (call.watch == active) active = null;
            }
            call.close();
        }

        public void close() {
            closed = true;
            active = null;
            for (Call call : calls.values()) call.close();
            calls.clear();
        }

        private Invocation decode(ToolSession session, Method method, DataInput in) throws IOException {
            if (method == Method.CAPTURE) {
                int dimension = in.readInt();
                long[] first = point(in), second = point(in);
                String name = limited(in, 4096);
                return call -> session.capture(dimension, first, second, name, call.once(Wire::uuid));
            }
            if (method == Method.PLACE) {
                BlueprintIdentity content = Wire.identity(in);
                int dimension = in.readInt();
                long[] target = point(in);
                double[] look = { in.readDouble(), in.readDouble(), in.readDouble() };
                for (double value : look) {
                    if (!Double.isFinite(value) || Math.abs(value) > 1) throw new IOException("视线方向无效");
                }
                return call -> session.place(content, dimension, target, look, call.once(StateCodec::instance));
            }

            UUID instance = Wire.uuid(in);
            switch (method) {
                case TRANSFORM: {
                    long revision = revision(in);
                    SpatialTransform transform = StateCodec.transform(in);
                    return call -> session.transform(instance, revision, transform, call.once(Wire::uuid));
                }
                case CONFIGURE: {
                    ConstructionConfig config = StateCodec.config(in);
                    return call -> session.configureConstruction(instance, config, call.once(Wire::uuid));
                }
                case REMOVE:
                    return call -> session.remove(instance, call.once(Wire::uuid));
                case RESTORE:
                    return call -> session.restore(instance, call.once(Wire::uuid));
                case BUILD:
                    return call -> session.build(instance, call.once(Wire::uuid));
                case STOP:
                    return call -> session.stopRestore(instance, call.once(Wire::uuid));
                case DEMAND: {
                    String query = optional(in, 4096), cursor = optional(in, 256);
                    return call -> call.query = session.materialDemand(instance, query, cursor,
                        call.stream(QueryCodec::demand, page -> page.complete));
                }
                case INSPECT: {
                    long revision = revision(in);
                    int count = Wire.count(in, SiteInspection.MAX_CELLS);
                    List<SiteInspection.Cell> cells = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) cells.add(QueryCodec.cell(in));
                    return call -> {
                        if (active != null && active.instance.equals(instance) && active.revision == revision) {
                            active.checking.put(call, cells);
                        }
                        Consumer<Outcome<List<SiteInspection.Result>>> deliver = call.once((out, results) -> {
                            out.writeInt(results.size());
                            for (SiteInspection.Result result : results) QueryCodec.inspection(out, result);
                        });
                        call.query = session.inspectSite(instance, revision, cells, outcome -> {
                            if (active != null && outcome.success()) active.accept(call);
                            deliver.accept(outcome);
                        });
                    };
                }
                case WATCH: {
                    long revision = revision(in);
                    return call -> {
                        if (active != null) throw new IllegalArgumentException("已有现场观察");
                        call.watch = new Watch(instance, revision);
                        active = call.watch;
                        call.query = session.watchSite(instance, revision, call::watch);
                    };
                }
                case REVIEW: {
                    long revision = revision(in);
                    return call -> call.query = session.reviewSite(instance, revision,
                        call.stream(QueryCodec::review, review -> review.processed == review.total));
                }
                case PREPARATION:
                case PRESENTATION: {
                    String query = optional(in, 4096);
                    MaterialPreparation.Filter filter = Wire.enumeration(in, MaterialPreparation.Filter.values());
                    String cursor = optional(in, 256);
                    // 完整页仍订阅后续库存和现场变化，直到前端取消。
                    if (method == Method.PREPARATION) {
                        return call -> call.query = session.materialPreparation(instance, query, filter, cursor,
                            call.stream(QueryCodec::preparation, page -> false));
                    }
                    return call -> call.query = runtime.queryMaterialPreparation(session, instance, query, filter,
                        cursor, call.stream(QueryCodec::presentation, page -> false));
                }
                case MATERIALS: {
                    String cursor = optional(in, 256);
                    return call -> session.materials(instance, cursor, call.once(QueryCodec::materials));
                }
                case REPLENISH:
                case WITHDRAW: {
                    String key = limited(in, 4096);
                    long amount = in.readLong(), revision = revision(in);
                    if (amount <= 0) throw new IOException("材料数量无效");
                    if (method == Method.REPLENISH) {
                        return call -> session.replenishMaterial(instance, key, amount, revision,
                            call.once(QueryCodec::result));
                    }
                    return call -> session.withdrawMaterial(instance, key, amount, revision,
                        call.once(QueryCodec::result));
                }
                case FILL: {
                    int slot = Wire.count(in, Materials.MAX_SOURCES - 1);
                    String key = limited(in, 4096);
                    long revision = revision(in);
                    return call -> session.fillMaterial(instance, slot, key, revision,
                        call.once(QueryCodec::result));
                }
                case WITHDRAW_ALL: {
                    String key = limited(in, 4096);
                    long revision = revision(in);
                    return call -> session.withdrawMaterial(instance, key, revision, call.once(QueryCodec::result));
                }
                case REPLENISH_ALL: {
                    long revision = revision(in);
                    return call -> session.replenishMaterials(instance, revision, call.once(QueryCodec::result));
                }
                case USE: {
                    long revision = revision(in);
                    MaterialDemand.Row row = QueryCodec.row(in);
                    return call -> call.query = runtime.queryMaterialUse(session, instance, revision, row,
                        call.once((out, cell) -> {
                            out.writeBoolean(cell != null);
                            if (cell != null) QueryCodec.cell(out, cell);
                        }));
                }
                case USAGE: {
                    long revision = revision(in);
                    int firstRow = Wire.count(in, Integer.MAX_VALUE);
                    return call -> {
                        ConstructionStatus source = session.constructions().get(instance);
                        if (source == null || source.statistics.materialUsage.revision != revision) {
                            call.fail("施工材料统计已变化");
                            return;
                        }
                        call.query = runtime.queryConstructionPresentation(session, instance, source, firstRow,
                            call.once(QueryCodec::usage));
                    };
                }
                default:
                    throw new IOException("未知操作");
            }
        }
    }
}
