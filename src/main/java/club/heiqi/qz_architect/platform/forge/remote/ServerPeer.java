package club.heiqi.qz_architect.platform.forge.remote;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.entity.player.EntityPlayerMP;

import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.core.tool.ToolSession.CaptureStatus;
import club.heiqi.qz_architect.platform.forge.DedicatedRules;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;

/** 只观察当前玩家的不可变版本；入队成功才推进发布位置，拥塞期间保留最新事实。 */
public final class ServerPeer extends SessionPeer {
    private final UUID partition;
    private final ServerRuntime runtime;
    private BlueprintIdentity recovering;
    private boolean offered;
    private final ToolSession session;
    private final CardTransfer transfer;
    private final RemoteCommands.Server commands;
    private InstanceSnapshot instances = InstanceSnapshot.empty();
    private InstanceSnapshot publishing;
    private int position;
    private final Map<UUID, ConstructionStatus> sent = new java.util.HashMap<>();
    private List<CaptureStatus> captures = Collections.emptyList();
    private Map<UUID, ConstructionStatus> construction = Collections.emptyMap();
    private boolean hello, joined, failed;

    public ServerPeer(EntityPlayerMP player, UUID partition, ServerRuntime runtime, BlueprintIndex index,
        Consumer<Runnable> post, Supplier<DedicatedRules> rules) {
        super(ForgeLink.open(player.playerNetServerHandler.netManager, player));
        this.partition = partition;
        this.runtime = runtime;
        session = runtime.session();
        commands = new RemoteCommands.Server(this, runtime);
        transfer = new CardTransfer(true, index, this, post, () -> rules.get().upload,
            () -> rules.get().uploadMiB * DedicatedRules.MIB, () -> rules.get().storageMiB * DedicatedRules.MIB);
    }

    public void receive() {
        if (!hello && link.ready()) {
            introduce(HELLO);
            hello = true;
        }
        pumpLink();
    }

    @Override
    void decode(int opcode, DataInputStream in) throws IOException {
        if (hello && !joined && opcode == JOIN) {
            verify(in);
            joined = true;
        } else if (!ready || !session.ready()) {
            throw new IOException("服务端会话尚未就绪");
        } else if (opcode == RECEIPT) {
            BlueprintIdentity identity = Wire.identity(in);
            boolean saved = in.readBoolean();
            if (in.available() != 0) throw new IOException("捕获回执包含多余数据");
            if (saved) runtime.delivered(identity);
            if (identity.equals(recovering)) {
                recovering = null;
                offered = false;
            }
        } else if (opcode >= 20 && opcode < 40) {
            transfer.receive(opcode, in);
        } else if (opcode >= 40 && opcode < 80) {
            commands.receive(opcode, in);
        } else throw new IOException("无效的客户端消息");
        if (in.available() != 0) throw new IOException("客户端消息包含多余数据");
    }

    public void publish() {
        if (!joined || failed) return;
        try {
            if (!session.problem().isEmpty()) {
                send(FAILED, out -> Wire.text(out, session.problem()));
                failed = true;
                return;
            }
            if (!session.ready()) return;
            if (!ready) {
                send(READY, out -> Wire.uuid(out, partition));
                ready = true;
                ServerRuntime.LOG.info("独立服工具会话就绪");
            }
            if (instances != session.instances()) publishInstances(session.instances());
            publishCaptures();
            if (instances == session.instances() && construction != session.constructions()) {
                publishConstruction(session.constructions());
            }
            commands.tick(instances == session.instances());
            if (recovering == null) recovering = runtime.nextUndelivered();
            if (recovering != null && !offered) {
                send(RECOVER, out -> Wire.identity(out, recovering));
                offered = true;
            }
            transfer.tick();
        } catch (RejectedExecutionException busy) {
            // 队列满时仅重试尚未入队的部分。
        }
    }

    /** 新任务会替换列表里的终态。先交付上一批完成事实，再允许宿主移除它们。 */
    public void retainCompletedCaptures() {
        if (captures == session.captures()) return;
        for (CaptureStatus value : session.captures()) {
            if (value.content != null) {
                publishCaptures();
                return;
            }
        }
    }

    private void publishCaptures() {
        List<CaptureStatus> next = session.captures();
        if (captures == next) return;
        send(CAPTURES, out -> {
            out.writeInt(next.size());
            for (CaptureStatus entry : next) StateCodec.capture(out, entry);
        });
        captures = next;
    }

    // 按持久快照顺序先删后增。每条存档记录至多含一个 writeUTF 说明，限制每帧记录数和每次扫描量。
    private void publishInstances(InstanceSnapshot next) {
        if (publishing == null) publishing = next;
        int end = instances.size() + publishing.size();
        int cursor = position;
        List<InstanceFacts> added = new java.util.ArrayList<>();
        List<UUID> removed = new java.util.ArrayList<>();
        while (cursor < end && cursor - position < 512 && added.size() + removed.size() < 64) {
            if (cursor < instances.size()) {
                InstanceFacts old = instances.get(cursor);
                if (publishing.find(old.id) == null) removed.add(old.id);
            } else {
                InstanceFacts value = publishing.get(cursor - instances.size());
                if (instances.find(value.id) != value) added.add(value);
            }
            cursor++;
        }
        if (!removed.isEmpty() || !added.isEmpty()) {
            send(INSTANCES, out -> {
                for (UUID id : removed) {
                    out.writeByte(1);
                    Wire.uuid(out, id);
                }
                for (InstanceFacts value : added) {
                    out.writeByte(2);
                    StateCodec.instance(out, value);
                }
                out.writeByte(0);
            });
        }
        position = cursor;
        if (position == end) {
            instances = publishing;
            publishing = null;
            position = 0;
        }
    }

    private void publishConstruction(Map<UUID, ConstructionStatus> next) {
        java.util.Iterator<ConstructionStatus> previous = sent.values().iterator();
        while (previous.hasNext()) {
            ConstructionStatus old = previous.next();
            if (next.containsKey(old.instance)) continue;
            send(FORGET, out -> {
                Wire.uuid(out, old.instance);
                Wire.enumeration(out, old.mode);
            });
            previous.remove();
        }
        for (ConstructionStatus value : next.values()) {
            if (sent.get(value.instance) == value) continue;
            send(CONSTRUCTION, out -> StateCodec.construction(out, value));
            sent.put(value.instance, value);
        }
        construction = next;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        commands.close();
        transfer.close();
        link.close();
    }
}
