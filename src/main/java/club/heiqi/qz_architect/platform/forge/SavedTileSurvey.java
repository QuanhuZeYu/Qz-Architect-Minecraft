package club.heiqi.qz_architect.platform.forge;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.BitSet;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/** 后台只读扫描主世界及同级维度。回调只借用当前区块资料，整次扫描成功后证据才有效。 */
public final class SavedTileSurvey {
    private static final Pattern REGION = Pattern.compile("r[.](-?[0-9]+)[.](-?[0-9]+)[.]mca");
    private static final int SECTOR = 4096;

    private SavedTileSurvey() {}

    public static void scan(Path root, BooleanSupplier active, BiConsumer<Path, NBTTagCompound> visitor) throws IOException {
        try {
            check(active);
            if (!attributes(root).isDirectory()) throw new IOException("存档根目录无效：" + root);
            dimension(root, active, visitor);
            try (DirectoryStream<Path> children = Files.newDirectoryStream(root)) {
                for (Path child : children) {
                    check(active);
                    if (attributes(child).isDirectory()) dimension(child, active, visitor);
                }
            }
        } catch (DirectoryIteratorException error) {
            throw error.getCause();
        } catch (SecurityException error) {
            throw new IOException("无法检查存档目录", error);
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        BasicFileAttributes value = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (value.isSymbolicLink() || value.isOther()) throw new IOException("存档路径类型不确定：" + path);
        return value;
    }

    private static void check(BooleanSupplier active) throws IOException {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean()) throw new InterruptedIOException("存盘调查取消");
    }

    private static void dimension(Path directory, BooleanSupplier active, BiConsumer<Path, NBTTagCompound> visitor)
        throws IOException {
        Path region = directory.resolve("region");
        try {
            if (!attributes(region).isDirectory()) throw new IOException("region 目录无效：" + region);
        } catch (NoSuchFileException absent) {
            return;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(region, "*.mca")) {
            for (Path file : files) {
                check(active);
                region(directory, file, active, visitor);
            }
        }
    }

    private static void region(Path directory, Path file, BooleanSupplier active, BiConsumer<Path, NBTTagCompound> visitor)
        throws IOException {
        Matcher name = REGION.matcher(file.getFileName().toString());
        BasicFileAttributes before = attributes(file);
        if (!before.isRegularFile() || !name.matches()) throw new IOException("区域文件无效：" + file);
        try (FileChannel input = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            int rx = Math.multiplyExact(Integer.parseInt(name.group(1)), 32);
            int rz = Math.multiplyExact(Integer.parseInt(name.group(2)), 32);
            if (input.size() < 2 * SECTOR || input.size() % SECTOR != 0) throw new IOException("区域文件长度异常：" + file);
            sectors(directory, file, input, rx, rz, active, visitor);
        } catch (RuntimeException error) {
            throw new IOException("无法确认区域内容：" + file, error);
        }
        BasicFileAttributes after = attributes(file);
        if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
            || !java.util.Objects.equals(before.fileKey(), after.fileKey())) throw new IOException("扫描期间区域变化：" + file);
    }

    private static void sectors(Path directory, Path file, FileChannel input, int rx, int rz, BooleanSupplier active,
        BiConsumer<Path, NBTTagCompound> visitor) throws IOException {
        ByteBuffer locations = read(input, 0, SECTOR);
        BitSet used = new BitSet();
        for (int slot = 0; locations.hasRemaining(); slot++) {
            check(active);
            int entry = locations.getInt();
            if (entry == 0) continue;
            int first = entry >>> 8, end = first + (entry & 255);
            int overlap = used.nextSetBit(first);
            if (first < 2 || first == end || (long) end * SECTOR > input.size() || overlap >= 0 && overlap < end)
                throw new IOException("区块扇区无效：" + file + " #" + slot);
            used.set(first, end);
            NBTTagList tiles = chunk(input, first, end, rx + slot % 32, rz + slot / 32);
            for (int i = 0; i < tiles.tagCount(); i++) visitor.accept(directory, tiles.getCompoundTagAt(i));
        }
    }

    private static ByteBuffer read(FileChannel input, long offset, int size) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(size);
        input.position(offset);
        while (data.hasRemaining()) {
            if (input.read(data) <= 0) throw new IOException("区域文件读取不完整");
        }
        data.flip();
        return data;
    }

    private static NBTTagList chunk(FileChannel input, int first, int end, int x, int z) throws IOException {
        long offset = (long) first * SECTOR;
        ByteBuffer header = read(input, offset, 5);
        int length = header.getInt(), format = header.get();
        if (length <= 1 || length > (end - first) * SECTOR - 4 || format != 1 && format != 2)
            throw new IOException("区块长度或压缩格式无效");
        ByteArrayInputStream bytes = new ByteArrayInputStream(read(input, offset + 5, length - 1).array());
        try (InputStream decoded = format == 1 ? new GZIPInputStream(bytes) : new InflaterInputStream(bytes);
             DataInputStream data = new DataInputStream(new java.io.BufferedInputStream(decoded))) {
            NBTTagCompound root = CompressedStreamTools.func_152456_a(data, new NBTSizeTracker(16L * 1024 * 1024));
            NBTTagCompound level = root.getCompoundTag("Level");
            if (data.read() != -1 || !level.hasKey("xPos", 3) || level.getInteger("xPos") != x
                || !level.hasKey("zPos", 3) || level.getInteger("zPos") != z || !level.hasKey("TileEntities", 9))
                throw new IOException("存盘区块位置或方块实体列表无效");
            NBTTagList tiles = (NBTTagList) level.getTag("TileEntities");
            if (tiles.tagCount() != 0 && tiles.func_150303_d() != 10) throw new IOException("方块实体列表类型无效");
            for (int i = 0; i < tiles.tagCount(); i++) {
                NBTTagCompound tile = tiles.getCompoundTagAt(i);
                if (!tile.hasKey("id", 8) || tile.getString("id").isEmpty() || !tile.hasKey("y", 3)
                    || !tile.hasKey("x", 3) || tile.getInteger("x") >> 4 != x
                    || !tile.hasKey("z", 3) || tile.getInteger("z") >> 4 != z) throw new IOException("方块实体身份或位置无效");
            }
            return tiles;
        }
    }
}
