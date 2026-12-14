package club.heiqi.qz_architect.platform.forge;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.content.BuiltinContentSemantics;
import club.heiqi.qz_architect.content.ModelShape;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.ContentAssembler;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.storage.binary.BodyWriter;

/** 仅图库工作线程持有写入器。输入已脱离游戏对象，每片从下一空间页、正文封口或 PNG 发布处续行。 */
public final class ModelBlueprint implements Closeable {

    private static final int PAGE = BodyWriter.PAGE_SIZE;
    private final ModelShape shape;
    private final Interpretation material, trim;
    private final CaptureRequest request;
    private Path directory;
    private BodyWriter writer;
    private BlueprintLibrary.Publication publication;
    private RecordRef block, accent, preserve;
    private int x, y, z;
    private volatile long written;
    private volatile boolean cancelled;

    public ModelBlueprint(UUID owner, String name, ModelShape shape, Interpretation material, Interpretation trim) {
        this.shape = shape;
        this.material = material;
        this.trim = trim;
        request = new CaptureRequest(owner, "qz:model", name, 0, 0, 0, shape.sizeX - 1, shape.sizeY - 1, shape.sizeZ - 1);
    }

    public void cancel() {
        cancelled = true;
    }

    boolean cancelled() {
        return cancelled;
    }

    public int percent() {
        return (int) (written * 100.0 / ((long) shape.sizeX * shape.sizeY * shape.sizeZ));
    }

    BlueprintIdentity published() {
        return publication == null ? null : publication.publishedIdentity();
    }

    BlueprintIdentity advance(BlueprintIndex index, long deadline, BooleanSupplier active) throws IOException {
        if (writer == null) {
            directory = Files.createTempDirectory(index.directory(), ".model-");
            writer = new BodyWriter(directory, shape.sizeX, shape.sizeY, shape.sizeZ);
            ContentAssembler entries = new ContentAssembler(writer);
            block = entries.content(material.identity, material.localState);
            if (shape.accents > 0) accent = entries.content(trim.identity, trim.localState);
            if (shape.blocks < (long) shape.sizeX * shape.sizeY * shape.sizeZ) {
                preserve = entries.content(BuiltinContentSemantics.PRESERVE, SemanticValue.properties());
            }
            entries.finish();
        }
        while (x < shape.sizeX) {
            if (!active.getAsBoolean() || System.nanoTime() >= deadline) return null;
            writePage();
        }
        if (publication == null) {
            Path body = writer.finish(deadline, active);
            if (body == null) return null;
            publication = new BlueprintLibrary(index).beginPublish(body, request);
        }
        return publication.advance(deadline, active);
    }

    private void writePage() throws IOException {
        int dx = Math.min(PAGE, shape.sizeX - x);
        int dy = Math.min(PAGE, shape.sizeY - y);
        int dz = Math.min(PAGE, shape.sizeZ - z);
        RecordRef[] cells = new RecordRef[dx * dy * dz];
        for (int i = 0; i < dx; i++) {
            int start = i * dy * dz;
            for (int k = 0; k < dz; k++) {
                cells[start + k] = shape.contains(x + i, z + k) ? block : preserve;
            }
            for (int j = 1; j < dy; j++) {
                System.arraycopy(cells, start, cells, start + j * dz, dz);
            }
            if (accent != null && y + dy == shape.sizeY) {
                int top = start + (dy - 1) * dz;
                for (int k = 0; k < dz; k++) {
                    if (cells[start + k] == block && shape.accent(x + i, z + k)) cells[top + k] = accent;
                }
            }
        }
        writer.appendPage(x / PAGE, y / PAGE, z / PAGE, cells);
        written += cells.length;
        z += dz;
        if (z == shape.sizeZ) {
            z = 0;
            y += dy;
            if (y == shape.sizeY) {
                y = 0;
                x += dx;
            }
        }
    }

    @Override
    public void close() throws IOException {
        try (BodyWriter body = writer; BlueprintLibrary.Publication card = publication) {
            // Windows 下先释放正文与发布会话，再清理临时目录。
        } finally {
            if (directory != null) CaptureJob.deleteTemporary(directory);
        }
    }
}
