package club.heiqi.qz_architect.platform.forge.remote;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import net.minecraft.network.NetworkManager;

import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.core.tool.ToolSession.CaptureStatus;
import club.heiqi.qz_architect.core.tool.ToolSession.Outcome;
import club.heiqi.qz_architect.platform.forge.LocalCards;
import club.heiqi.qz_architect.core.model.ModelBlueprint;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;

/** 客户端只在独立服发来问候后打开本地目录。下载和界面通知随当前连接一起失效。 */
public final class ClientPeer extends SessionPeer {
    private final NetworkManager manager;
    private final BlueprintIndex cards;
    private BlueprintIndex projections;
    private final Consumer<Runnable> post;
    private final BiConsumer<ToolSession, BlueprintIdentity> captured;
    private final Consumer<String> notice;
    private final Runnable changed;
    private final Set<BlueprintIdentity> missing = new HashSet<>();
    private final Map<UUID, BlueprintIndex.Entry> missingLocal = new HashMap<>();
    private final Set<BlueprintIdentity> missingProjection = new HashSet<>();
    private final Map<BlueprintIdentity, Long> retry = new HashMap<>();
    private long tick;
    private boolean joining;
    private final Map<UUID, CaptureStatus> completed = new HashMap<>();
    private final Map<UUID, BlueprintIdentity> receiving = new HashMap<>();
    private final ArrayDeque<Wire.Writer> receipts = new ArrayDeque<>();
    private ToolSession session;
    private LocalCards local;
    private RemoteCommands.Client commands;
    private CardTransfer transfer;

    public ClientPeer(NetworkManager manager, Path directory, Consumer<Runnable> post,
        BiConsumer<ToolSession, BlueprintIdentity> captured, Consumer<String> notice, Runnable changed) {
        super(ForgeLink.open(manager, null));
        this.manager = manager;
        this.cards = new BlueprintIndex(directory);
        this.post = post;
        this.captured = captured;
        this.notice = notice;
        this.changed = changed;
    }

    public boolean belongsTo(NetworkManager expected) {
        return manager == expected;
    }

    public ToolSession session() {
        return closed ? null : session;
    }

    public RemoteCommands.Client commands() {
        return commands;
    }

    public void publishModel(ModelBlueprint model, LocalCards.Destination destination,
        Consumer<Outcome<BlueprintIdentity>> reply) {
        local.publishModel(model, destination == LocalCards.Destination.PLACEMENT ? projections : cards, reply);
    }

    public String instanceName(BlueprintIdentity identity) {
        BlueprintIndex.Entry entry = cards.find(identity.id);
        if (entry != null && identity.equals(entry.identity)) return entry.name;
        entry = projections == null ? null : projections.find(identity.id);
        return entry != null && identity.equals(entry.identity) ? entry.name : "";
    }

    public void publishCover(BlueprintIdentity content, int side, byte[] rgba, Consumer<Outcome<BlueprintIdentity>> reply) {
        try {
            local.publishCover(content, side, rgba, reply);
        } catch (IllegalArgumentException | IllegalStateException error) {
            reply.accept(Outcome.failed(error.getMessage()));
        }
    }

    public int uploadProgress(BlueprintIdentity identity) {
        return transfer == null ? -1 : transfer.progress(identity, true);
    }

    public void tick() {
        if (closed) return;
        try {
            pumpLink();
            if (joining) {
                introduce(JOIN);
                joining = false;
            }
            if (!retry.isEmpty() && retry.values().removeIf(time -> time <= tick)) changed.run();
            tick++;
            if (ready) {
                commands.tick();
                transfer.tick();
                downloadProgress();
                if (!receipts.isEmpty()) {
                    try {
                        send(RECEIPT, receipts.element());
                        receipts.remove();
                    } catch (java.util.concurrent.RejectedExecutionException busy) {
                        // 入库已经完成，保留确认帧直到网络恢复。
                    }
                }
            }
        } catch (RuntimeException failure) {
            close();
            ServerRuntime.LOG.error("独立服工具会话中断", failure);
            if (manager.isChannelOpen()) notice.accept("建筑师：" + failure.getMessage());
        }
    }

    private void open() {
        local = new LocalCards(cards, post, this::session);
        transfer = new CardTransfer(false, cards, this, post);
        commands = new RemoteCommands.Client(this, local, (identity, reply) -> {
            BlueprintIndex.Entry source = projections == null ? null : projections.find(identity.id);
            BlueprintIndex store = source != null && identity.equals(source.identity) ? projections : cards;
            transfer.upload(store, identity, reply);
        });
        session = new ToolSession(cards, post, post, commands);
        local.open(outcome -> {
            if (closed) return;
            if (outcome.success()) joining = true;
            else session.failed(outcome.error);
        });
    }

    @Override
    void decode(int opcode, DataInputStream in) throws IOException {
        if (opcode == HELLO && session == null) {
            verify(in);
            open();
        } else if (session == null) {
            throw new IOException("缺少独立服握手");
        } else if (opcode == FAILED) {
            throw new IOException(Wire.text(in));
        } else if (opcode == READY && !ready) {
            String scope = manager.getSocketAddress() + ":" + Wire.uuid(in);
            UUID key = UUID.nameUUIDFromBytes(scope.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            projections = new BlueprintIndex(cards.directory().resolveSibling("projections").resolve(key.toString()));
            ready = true;
            session.ready(true);
            ServerRuntime.LOG.info("建筑师已连接独立服务器");
        } else if (!ready) {
            throw new IOException("连接尚未就绪");
        } else if (opcode == INSTANCES) {
            instances(in);
        } else if (opcode == RECOVER) {
            BlueprintIdentity identity = Wire.identity(in);
            BlueprintIndex.Entry localCard = cards.find(identity.id);
            boolean present = localCard != null && identity.equals(localCard.identity);
            transfer.download(cards, identity, result -> {
                if (closed) return;
                receipt(identity, result.success());
                if (result.success() && !present) {
                    captured.accept(session, identity);
                    notice.accept("已取回上次捕获的蓝图");
                } else if (!result.success()) {
                    notice.accept("暂未取回上次的捕获：" + result.error);
                }
            });
        } else if (opcode == CAPTURES) {
            captures(in);
        } else if (opcode == CONSTRUCTION) {
            ConstructionStatus status = StateCodec.construction(in);
            if (session.instances().find(status.instance) != null) session.publishConstruction(status);
        } else if (opcode == FORGET) {
            session.removeConstruction(Wire.uuid(in), Wire.enumeration(in, ConstructionStatus.Mode.values()));
        } else if (opcode >= 20 && opcode < 40) {
            transfer.receive(opcode, in);
        } else if (opcode >= 40 && opcode < 80) {
            commands.receive(opcode, in);
        } else throw new IOException("未知的独立服消息");
    }

    private void instances(DataInputStream in) throws IOException {
        InstanceSnapshot next = session.instances();
        for (int kind = in.readUnsignedByte(); kind != 0; kind = in.readUnsignedByte()) {
            if (kind == 1) {
                UUID id = Wire.uuid(in);
                if (next.find(id) != null) next = next.remove(id);
            } else if (kind == 2) {
                InstanceFacts facts = StateCodec.instance(in);
                next = next.find(facts.id) == null ? next.append(facts) : next.replace(facts);
                if (next.size() > 65536) throw new IOException("专服实例数量超限");
            } else throw new IOException("未知实例变更");
        }
        session.publishInstances(next);
    }

    /** 后台租约打开确认文件已移走。只撤下对应路径，不在渲染线程检查文件系统。 */
    public void sourceRemoved(BlueprintIdentity identity, Path path) {
        BlueprintIndex.Entry entry = cards.find(identity.id);
        if (entry != null && path.equals(entry.file)) missingLocal.put(identity.id, entry);
        else if (projections != null && path.equals(projections.file(identity.id))) missingProjection.add(identity);
        changed.run();
    }

    /** 个人图库中已存在的完整身份可复用。远程补齐的投影只读当前服务器、存档与玩家的缓存。 */
    public Path source(BlueprintIdentity identity) {
        BlueprintIndex.Entry entry = cards.find(identity.id);
        if (entry != null && entry != missingLocal.get(identity.id) && identity.equals(entry.identity)) return entry.file;
        if (missingProjection.contains(identity)) return null;
        entry = projections == null ? null : projections.find(identity.id);
        return entry != null && identity.equals(entry.identity) ? entry.file : null;
    }

    /** 实例元信息到达不触发批量下载；只有当前要显示的实例按需补齐本地内容。 */
    public boolean available(BlueprintIdentity identity) {
        if (source(identity) != null) return true;
        if (!ready || retry.containsKey(identity) || !missing.add(identity)) return false;
        transfer.download(projections, identity, result -> {
            if (closed) return;
            missing.remove(identity);
            if (result.success()) {
                missingProjection.remove(identity);
                changed.run();
            } else {
                // 不在拥塞时每帧重发。到期后只通知当前投影重新判定是否还需要该卡。
                retry.put(identity, tick + 600);
                notice.accept("投影蓝图下载失败：" + result.error);
            }
        });
        return false;
    }

    private void captures(DataInputStream in) throws IOException {
        int count = Wire.count(in, 8);
        List<CaptureStatus> next = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            CaptureStatus status = StateCodec.capture(in);
            if (status.state != CaptureJob.State.COMPLETE || status.content == null) {
                next.add(status);
                continue;
            }
            if (!completed.containsKey(status.id)) {
                completed.put(status.id, pending(status, CaptureJob.State.PUBLISHING, "正在下载蓝图"));
                receiving.put(status.id, status.content);
                transfer.download(cards, status.content, result -> received(status, result));
            }
            next.add(completed.get(status.id));
        }
        completed.keySet().removeIf(id -> next.stream().noneMatch(row -> row.id.equals(id)));
        session.publishCaptures(next);
    }

    private CaptureStatus pending(CaptureStatus source, CaptureJob.State state, String detail) {
        return new CaptureStatus(source.id, source.name, state, CaptureJob.Waiting.BACKGROUND, detail,
            source.completedCells, source.totalCells, source.capturedEntities, null, source.progress);
    }

    private void downloadProgress() {
        if (completed.isEmpty()) return;
        for (CaptureStatus value : session.captures()) {
            if (value.state != CaptureJob.State.PUBLISHING || !completed.containsKey(value.id)) continue;
            BlueprintIdentity identity = receiving.get(value.id);
            if (identity == null) continue;
            int percent = transfer.progress(identity, false);
            if (percent < 0) continue;
            String detail = percent == 100 ? "正在校验蓝图" : "正在下载蓝图：" + percent + "%";
            if (!detail.equals(value.detail)) {
                updateCapture(pending(value, CaptureJob.State.PUBLISHING, detail));
            }
            return;
        }
    }

    private void receipt(BlueprintIdentity identity, boolean saved) {
        receipts.addLast(out -> {
            Wire.identity(out, identity);
            out.writeBoolean(saved);
        });
    }

    private void received(CaptureStatus status, Outcome<BlueprintIdentity> result) {
        receiving.remove(status.id);
        if (closed) return;
        receipt(status.content, result.success());
        if (result.success()) captured.accept(session, status.content);
        else notice.accept("捕获蓝图下载失败：" + result.error);
        if (!completed.containsKey(status.id)) return;
        CaptureStatus current = result.success() ? status : pending(status, CaptureJob.State.FAILED, result.error);
        updateCapture(current);
    }

    private void updateCapture(CaptureStatus current) {
        completed.put(current.id, current);
        List<CaptureStatus> values = new ArrayList<>(session.captures());
        values.replaceAll(value -> value.id.equals(current.id) ? current : value);
        session.publishCaptures(values);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (session != null) session.close();
        if (commands != null) commands.close();
        if (transfer != null) transfer.close();
        if (local != null) local.close();
        link.close();
        completed.clear();
        receiving.clear();
        receipts.clear();
        missing.clear();
        missingLocal.clear();
        missingProjection.clear();
        retry.clear();
    }
}
