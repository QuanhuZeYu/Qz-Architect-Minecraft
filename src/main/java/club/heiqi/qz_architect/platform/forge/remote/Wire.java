package club.heiqi.qz_architect.platform.forge.remote;

import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 协议只表达业务值；集合、文本和整条消息在分配之前分别限制长度。 */
public final class Wire {

    static final int LIMIT = 8 * 1024 * 1024;
    private static final int MAX_TEXT = 1024 * 1024;

    private Wire() {}

    public interface Writer {
        void write(DataOutput out) throws IOException;
    }

    public interface Sender {
        void send(int opcode, Writer payload);
    }

    static byte[] encode(int opcode, Writer payload) {
        if (opcode < 0 || opcode > 255) throw new IllegalArgumentException("无效消息类型");
        Frame frame = new Frame();
        try (DataOutputStream out = new DataOutputStream(frame)) {
            out.writeByte(opcode);
            payload.write(out);
            return frame.toByteArray();
        } catch (IOException error) {
            throw new RejectedExecutionException("消息编码失败：" + error.getMessage(), error);
        }
    }

    private static final class Frame extends ByteArrayOutputStream {
        private void reserve(int length) {
            if (length > LIMIT - count) throw new RejectedExecutionException("消息超过传输上限");
        }

        @Override
        public void write(int value) {
            reserve(1);
            super.write(value);
        }

        @Override
        public void write(byte[] value, int offset, int length) {
            reserve(length);
            super.write(value, offset, length);
        }
    }

    public static void uuid(DataOutput out, UUID value) throws IOException {
        out.writeLong(value.getMostSignificantBits());
        out.writeLong(value.getLeastSignificantBits());
    }

    public static UUID uuid(DataInput in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    public static void identity(DataOutput out, BlueprintIdentity value) throws IOException {
        uuid(out, value.id);
        out.write(value.hash());
    }

    public static BlueprintIdentity identity(DataInput in) throws IOException {
        UUID id = uuid(in);
        byte[] hash = new byte[32];
        in.readFully(hash);
        return new BlueprintIdentity(id, hash);
    }

    public static void text(DataOutput out, String value) throws IOException {
        if (value.length() > MAX_TEXT) throw new IOException("文本超过传输上限");
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        if (encoded.length > MAX_TEXT) throw new IOException("文本超过传输上限");
        bytes(out, encoded);
    }

    public static String text(DataInput in) throws IOException {
        return text(in, MAX_TEXT);
    }

    public static String text(DataInput in, int maxBytes) throws IOException {
        byte[] encoded = bytes(in, Math.min(MAX_TEXT, maxBytes));
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(encoded)).toString();
    }

    public static void bytes(DataOutput out, byte[] value) throws IOException {
        out.writeInt(value.length);
        out.write(value);
    }

    public static byte[] bytes(DataInput in, int maxBytes) throws IOException {
        int size = count(in, Math.min(LIMIT, maxBytes));
        if (in instanceof java.io.DataInputStream && size > ((java.io.DataInputStream) in).available())
            throw new IOException("字段超出当前消息");
        byte[] data = new byte[size];
        in.readFully(data);
        return data;
    }

    public static int count(DataInput in, int max) throws IOException {
        int value = in.readInt();
        if (value < 0 || value > max) throw new IOException("消息数量越界");
        return value;
    }

    public static void enumeration(DataOutput out, Enum<?> value) throws IOException {
        text(out, value.name());
    }

    public static <T extends Enum<T>> T enumeration(DataInput in, T[] values) throws IOException {
        String name = text(in, 128);
        for (T candidate : values) if (candidate.name().equals(name)) return candidate;
        throw new IOException("无法识别的枚举值");
    }
}
