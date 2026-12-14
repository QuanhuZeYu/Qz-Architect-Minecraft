package club.heiqi.qz_architect.platform.forge.remote;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CancellationException;

import org.apache.logging.log4j.LogManager;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/** 单次传输的磁盘端。句柄与游标只交给串行的后台步骤；主线程只更新许可和取消位。 */
final class CardFile {

    private final BlueprintIndex index;
    private final BlueprintIdentity identity;
    private final Path directory;
    private FileChannel channel;
    private Path staged;
    private long size;
    private volatile boolean cancelled;
    private volatile long temporaryLimit;
    private volatile long storageLimit;

    CardFile(BlueprintIndex index, BlueprintIdentity identity) {
        this.index = index;
        this.identity = identity;
        directory = index.directory();
    }

    void limits(long temporary, long storage) {
        temporaryLimit = temporary;
        storageLimit = storage;
    }

    void cancel() {
        cancelled = true;
    }

    private boolean active() {
        return !cancelled && (staged == null || size <= temporaryLimit && size <= storageLimit);
    }

    private void checkActive() {
        if (!active()) throw new CancellationException("蓝图传输已取消或超过额度");
    }

    private void scan() throws IOException {
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("蓝图库目录无效");
        try (BlueprintIndex.Scan scan = index.scan()) {
            while (!scan.advance(Long.MAX_VALUE, this::active)) {}
        }
    }

    private Path existing() throws IOException {
        BlueprintIndex.Entry entry = index.find(identity.id);
        if (entry == null) return null;
        if (!identity.equals(entry.identity) || !directory.equals(entry.file.getParent())
            || !Files.isRegularFile(entry.file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("本库同 UUID 卡片冲突或不可用");
        }
        return entry.file;
    }

    boolean reuse() throws IOException {
        scan();
        Path file = existing();
        if (file == null) return false;
        verify(file);
        return file.equals(existing());
    }

    private String verify(Path file) throws IOException {
        PngCardRewriter.verify(file, identity, this::active);
        try (PngCardReader card = PngCardReader.openStreaming(file, this::active);
            BodyReader body = new BodyReader(card, 0, this::active)) {
            if (!identity.equals(card.identity())) throw new IOException("蓝图身份不符");
            body.verifyStructure(64L * 1024 * 1024);
            return card.name();
        }
    }

    long read(long offset, byte[] window) throws IOException {
        if (channel == null) {
            scan();
            Path file = existing();
            if (file == null) throw new IOException("本库没有指定蓝图");
            channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            size = channel.size();
            try (PngCardReader card = PngCardReader.openStreaming(file, this::active)) {
                if (!identity.equals(card.identity())) throw new IOException("蓝图来源已变化");
            }
        }
        if (offset != channel.position() || offset >= size) throw new IOException("读取位置错误");
        ByteBuffer data = ByteBuffer.wrap(window, 0, (int) Math.min(size - offset, window.length));
        while (data.hasRemaining()) {
            checkActive();
            if (channel.read(data) < 0) throw new IOException("源卡片提前结束");
        }
        return size;
    }

    void write(long offset, long length, byte[] window) throws IOException {
        if (channel == null) {
            size = length;
            checkActive();
            index.checkCapacity(size, this::active);
            if (size > Files.getFileStore(directory).getUsableSpace()) throw new IOException("蓝图库空间不足");
            staged = Files.createTempFile(directory, ".transfer-", ".tmp");
            channel = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        }
        if (offset != channel.position() || length != size) throw new IOException("写入位置错误");
        ByteBuffer data = ByteBuffer.wrap(window, 0, (int) Math.min(size - offset, window.length));
        while (data.hasRemaining()) {
            checkActive();
            channel.write(data);
        }
        if (channel.position() < size) return;
        channel.force(true);
        channel.close();
        String name = verify(staged);
        scan();
        index.publishVerified(staged, identity, name, this::active);
        staged = null;
    }

    void close() {
        try {
            try {
                if (channel != null) channel.close();
            } finally {
                if (staged != null) Files.deleteIfExists(staged);
            }
        } catch (IOException error) {
            LogManager.getLogger(CardFile.class).warn("蓝图传输临时文件清理失败", error);
        }
    }
}
