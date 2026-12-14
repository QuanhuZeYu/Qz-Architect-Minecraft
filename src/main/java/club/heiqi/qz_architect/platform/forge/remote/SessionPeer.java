package club.heiqi.qz_architect.platform.forge.remote;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataInput;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;

import club.heiqi.qz_architect.QzArchitect;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;

/** 只有独立服发起业务握手。握手固定实际装载的主模组与内容扩展，不借用其他连接的能力。 */
abstract class SessionPeer implements Wire.Sender, AutoCloseable {
    static final int HELLO = 1, JOIN = 2, READY = 3, FAILED = 4, INSTANCES = 5, CAPTURES = 6,
        CONSTRUCTION = 7, FORGET = 8, RECOVER = 9, RECEIPT = 10;
    private static final int VERSION = 2;
    final ForgeLink link;
    boolean ready, closed;

    SessionPeer(ForgeLink link) {
        this.link = link;
    }

    private static Map<String, String> extensions() {
        Map<String, String> versions = new TreeMap<>();
        for (ModContainer mod : Loader.instance().getActiveModList()) {
            String name = mod.getModId();
            if (name.equals(QzArchitect.MOD_ID) || name.startsWith(QzArchitect.MOD_ID + "_"))
                versions.put(name, mod.getVersion());
        }
        return versions;
    }

    final void introduce(int opcode) {
        send(opcode, out -> {
            out.writeInt(VERSION);
            Map<String, String> mods = extensions();
            out.writeInt(mods.size());
            for (Map.Entry<String, String> entry : mods.entrySet()) {
                Wire.text(out, entry.getKey());
                Wire.text(out, entry.getValue());
            }
        });
    }

    static void verify(DataInput in) throws IOException {
        if (in.readInt() != VERSION) throw new IOException("建筑师协议版本不一致");
        Map<String, String> expected = extensions();
        int count = Wire.count(in, 256);
        if (count != expected.size()) throw new IOException("建筑师内容扩展不一致");
        for (int i = 0; i < count; i++) {
            String mod = Wire.text(in, 256);
            if (!Wire.text(in, 1024).equals(expected.remove(mod))) throw new IOException("建筑师或内容扩展版本不一致");
        }
    }

    @Override
    public final void send(int opcode, Wire.Writer payload) {
        if (opcode > FORGET) {
            link.send(Wire.encode(opcode, payload));
            return;
        }
        byte[] message;
        try {
            message = Wire.encode(opcode, payload);
        } catch (java.util.concurrent.RejectedExecutionException invalid) {
            throw new IllegalStateException("无法编码建筑师会话状态", invalid);
        }
        link.send(message);
    }

    final void pumpLink() {
        link.tick(frame -> {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(frame))) {
                decode(in.readUnsignedByte(), in);
            } catch (IOException error) {
                throw new IllegalStateException(error.getMessage(), error);
            }
        });
    }

    abstract void decode(int opcode, DataInputStream in) throws IOException;

    @Override
    public abstract void close();
}
