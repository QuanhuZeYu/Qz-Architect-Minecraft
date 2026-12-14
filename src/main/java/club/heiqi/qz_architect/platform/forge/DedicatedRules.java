package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** 管理员一次发布整组策略；读取失败时继续沿用前一版本。 */
public final class DedicatedRules {

    public static final long MIB = 1024L * 1024;
    public final boolean capture;
    public final boolean upload;
    public final boolean survival;
    public final boolean creative;
    public final boolean creativeOperatorsOnly;
    public final int instancesPerPlayer;
    public final int capturesPerPlayer;
    public final int activeCaptures;
    public final int activeBuilds;
    public final int chunkTickets;
    public final int tickMillis;
    public final int snapshotMiB;
    public final int uploadMiB;
    public final int storageMiB;

    private DedicatedRules(Properties data) throws IOException {
        capture = flag(data, "capture", true);
        upload = flag(data, "upload", true);
        survival = flag(data, "survival", true);
        creative = flag(data, "creative", true);
        creativeOperatorsOnly = flag(data, "creativeOperatorsOnly", true);
        instancesPerPlayer = number(data, "instancesPerPlayer", 256, 1, 65536);
        capturesPerPlayer = number(data, "capturesPerPlayer", 2, 1, 8);
        activeCaptures = number(data, "activeCaptures", 8, 1, 1024);
        activeBuilds = number(data, "activeBuilds", 8, 1, 1024);
        chunkTickets = number(data, "chunkTickets", 128, 0, 65536);
        tickMillis = number(data, "tickMillis", 12, 1, 1000);
        snapshotMiB = number(data, "snapshotMiB", 32, 1, 32768);
        uploadMiB = number(data, "uploadMiB", 1024, 0, 1048576);
        storageMiB = number(data, "storageMiB", 4096, 0, 1048576);
    }

    static DedicatedRules load(Path file) throws IOException {
        if (Files.notExists(file)) {
            Files.createDirectories(file.getParent());
            Files.write(file, java.util.Arrays.asList(
                "# 建筑师独立服配置。修改后执行 /qz_architect reload 生效。",
                "capture=true",
                "upload=true",
                "survival=true",
                "creative=true",
                "creativeOperatorsOnly=true",
                "instancesPerPlayer=256",
                "capturesPerPlayer=2",
                "activeCaptures=8",
                "activeBuilds=8",
                "chunkTickets=128",
                "tickMillis=12",
                "snapshotMiB=32",
                "uploadMiB=1024",
                "storageMiB=4096"), StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        Properties values = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            values.load(reader);
        }
        return new DedicatedRules(values);
    }

    private static boolean flag(Properties data, String key, boolean fallback) throws IOException {
        String value = data.getProperty(key, Boolean.toString(fallback)).trim();
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new IOException(key + " 必须为 true 或 false");
    }

    private static int number(Properties data, String key, int fallback, int min, int max) throws IOException {
        try {
            int value = Integer.parseInt(data.getProperty(key, Integer.toString(fallback)).trim());
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException error) {
            throw new IOException(key + " 必须为整数", error);
        }
        throw new IOException(key + " 超出范围：" + min + ".." + max);
    }
}
