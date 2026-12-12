package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintMarks;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/** 共享目录的管理写入由当前会话发布；会话替换使在途任务的发布权限失效。 */
final class BlueprintManagement {

    private static final Map<Path, BlueprintManagement> OWNERS = new HashMap<>();
    private final BlueprintIndex index;
    private final Path directory;
    private boolean closed;

    BlueprintManagement(BlueprintIndex index) {
        this.index = index;
        directory = index.directory();
        synchronized (OWNERS) {
            OWNERS.put(this.directory, this);
        }
    }

    private void requireOwner() throws IOException {
        if (closed || OWNERS.get(directory) != this) throw new IOException("蓝图管理会话已关闭或被替换");
    }

    private boolean active() {
        synchronized (OWNERS) {
            return !closed && OWNERS.get(directory) == this;
        }
    }

    PngCardRewriter.RewriteSession beginRename(BlueprintIdentity identity, String name) throws IOException {
        return PngCardRewriter.beginRename(index.file(identity.id), identity, name,
            (staged, source) -> publish(staged, source, identity, name));
    }

    PngCardRewriter.RewriteSession beginCover(BlueprintIdentity identity, int side, byte[] pixels) throws IOException {
        return PngCardRewriter.beginCover(index.file(identity.id), identity, side, side, pixels,
            (staged, source) -> publish(staged, source, identity, null));
    }

    private void publish(Path staged, Path source, BlueprintIdentity identity, String name) throws IOException {
        synchronized (OWNERS) {
            requireOwner();
            index.replace(staged, source, identity, name);
        }
    }

    void updateMarks(BlueprintIdentity content, BlueprintMarks expected, BlueprintMarks marks) throws IOException {
        index.updateMarks(content, expected, marks, commit -> {
            synchronized (OWNERS) {
                requireOwner();
                commit.run();
            }
        });
    }

    void delete(BlueprintIdentity identity, Path file) throws IOException {
        synchronized (OWNERS) {
            requireOwner();
        }
        // 来源读取在所有权锁外执行，退出世界可立即交接；删除校验头部身份，正文损坏的卡片仍可清理。
        try (PngCardReader card = PngCardReader.openStreaming(file, this::active)) {
            if (!card.identity()
                .equals(identity)) throw new IOException("蓝图身份已变化，请刷新列表");
        }
        synchronized (OWNERS) {
            requireOwner();
            String warning = index.delete(identity, file);
            if (!warning.isEmpty()) ServerRuntime.LOG.warn(warning);
        }
    }

    void close() {
        synchronized (OWNERS) {
            closed = true;
            if (OWNERS.get(directory) == this) OWNERS.remove(directory);
        }
    }
}
