package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;

/** 服务端先登记捕获意图，再发布卡片。客户端确认本地校验通过后才撤下标记；断线不撤销交付。 */
final class CaptureInbox {
    private final Path directory;
    private final BlueprintIndex cards;
    private final Set<UUID> pending = ConcurrentHashMap.newKeySet();
    private final ArrayDeque<BlueprintIdentity> restored = new ArrayDeque<>();
    private DirectoryStream<Path> stream;
    private Iterator<Path> files;
    private boolean loaded;

    CaptureInbox(Path root, BlueprintIndex cards) {
        directory = root.resolve("pending-captures");
        this.cards = cards;
    }

    // 与初次打开个人索引共用元数据工作者和时间片；此时尚未受理本次连接的操作。
    boolean load(long deadline) throws IOException {
        if (loaded) return true;
        if (stream == null) {
            Files.createDirectories(directory);
            stream = Files.newDirectoryStream(directory);
            files = stream.iterator();
        }
        do {
            if (!files.hasNext()) {
                closeScan();
                loaded = true;
                return true;
            }
            Path file = files.next();
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
            UUID id;
            try {
                id = UUID.fromString(file.getFileName().toString());
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            if (!file.equals(directory.resolve(id.toString()))) continue;
            BlueprintIndex.Entry entry = cards.find(id);
            if (entry == null) {
                // 只登记了意图、尚未发布即中止的捕获没有可交付内容。
                Files.deleteIfExists(file);
            } else if (entry.identity != null && pending.add(id)) {
                restored.addLast(entry.identity);
            }
        } while (System.nanoTime() < deadline);
        return false;
    }

    void closeScan() throws IOException {
        if (stream != null) stream.close();
        stream = null;
        files = null;
    }

    void prepare(UUID id) throws IOException {
        Files.createFile(directory.resolve(id.toString()));
        pending.add(id);
    }

    BlueprintIdentity next() {
        return restored.pollFirst();
    }

    void delivered(BlueprintIdentity identity, SessionWorker worker) {
        BlueprintIndex.Entry entry = cards.find(identity.id);
        if (entry != null && identity.equals(entry.identity)) remove(identity.id, worker);
    }

    void cancelled(UUID id, SessionWorker worker) {
        if (cards.find(id) == null) remove(id, worker);
    }

    private void remove(UUID id, SessionWorker worker) {
        if (!pending.remove(id)) return;
        try {
            worker.execute(() -> {
                try {
                    Files.deleteIfExists(directory.resolve(id.toString()));
                } catch (IOException failure) {
                    ServerRuntime.LOG.warn("捕获回执未能保存，下次连接重新核验：" + id, failure);
                }
            });
        } catch (RejectedExecutionException busy) {
            // 重连时按身份复用已入库的文件，不覆盖本地副本。
            ServerRuntime.LOG.warn("捕获回执等待下次连接核验：{}", id);
        }
    }
}
