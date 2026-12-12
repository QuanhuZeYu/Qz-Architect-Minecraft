package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;

/** 工作台按页交接不可变文字。文件只由客户端串行写队列操作，末页写完才公布正式文件。 */
public final class MaterialExport implements AutoCloseable {

    private final ClientRuntime client;
    private final Executor writer;
    private final Runnable release;
    private final Path directory;
    private final String name;
    private Path staged;
    private volatile boolean closed;
    private boolean writing;

    MaterialExport(ClientRuntime client, Executor writer, UUID instance, Runnable release) {
        this.client = client;
        this.writer = writer;
        this.release = release;
        directory = client.imports.resolveSibling("exports");
        name = "shortages-" + instance.toString().substring(0, 8) + "-" + System.currentTimeMillis() + ".txt";
    }

    /** 回执到达后才能读取下一页；无需持有跨页文件句柄。 */
    public void append(String page, boolean last, Consumer<Outcome<String>> reply) {
        if (closed || writing) throw new IllegalStateException("导出写入状态无效");
        writing = true;
        writer.execute(() -> {
            if (closed) return;
            Outcome<String> result;
            try {
                if (staged == null) {
                    Files.createDirectories(directory);
                    staged = Files.createTempFile(directory, ".shortages-", ".part");
                }
                Files.write(staged, page.getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
                if (closed) return;
                if (last) {
                    Files.move(staged, directory.resolve(name));
                    staged = null;
                }
                result = Outcome.ok(last ? "qz-architect/exports/" + name : "");
            } catch (IOException | SecurityException error) {
                result = Outcome.failed(error.toString());
            }
            Outcome<String> fixed = result;
            client.post(() -> {
                writing = false;
                if (!closed) reply.accept(fixed);
            });
        });
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        writer.execute(() -> {
            try {
                if (staged != null) Files.deleteIfExists(staged);
            } catch (IOException | SecurityException failure) {
                org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("缺口清单临时文件清理失败", failure);
            } finally {
                client.post(release);
            }
        });
    }
}
