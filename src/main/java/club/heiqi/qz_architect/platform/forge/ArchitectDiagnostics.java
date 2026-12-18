package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** 文件工作者负责保存设置；客户端与宿主共享即时发布的不可变快照。 */
public final class ArchitectDiagnostics {

    public static final int DEFAULT_TOOL_REACH = 64;
    public static final int MIN_TOOL_REACH = 1;
    public static final int MAX_TOOL_REACH = 96;
    public static final int DEFAULT_OPACITY = 100;
    public static final int MIN_OPACITY = 40;

    private static final class Settings {

        final boolean debug, efficiency;
        final int toolReach;
        final boolean dark;
        final int opacity;
        final long revision, efficiencyRevision;

        Settings(boolean debug, boolean efficiency, int toolReach, boolean dark, int opacity, long revision,
            long efficiencyRevision) {
            this.debug = debug;
            this.efficiency = efficiency;
            this.toolReach = toolReach;
            this.dark = dark;
            this.opacity = opacity;
            this.revision = revision;
            this.efficiencyRevision = efficiencyRevision;
        }
    }

    private static volatile Settings settings = new Settings(false, false, DEFAULT_TOOL_REACH, true, DEFAULT_OPACITY, 0, 0);
    private static Path file;

    private ArchitectDiagnostics() {}

    public static boolean debugEnabled() {
        return settings.debug;
    }

    public static boolean efficiencyEnabled() {
        return settings.efficiency;
    }

    public static int toolReach() {
        return settings.toolReach;
    }

    public static int opacity() {
        return settings.opacity;
    }

    public static boolean dark() {
        return settings.dark;
    }

    public static Integer parseToolReach(String raw) {
        if (raw == null) return null;
        try {
            int distance = Integer.parseInt(raw.trim());
            return validToolReach(distance) ? distance : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static boolean validToolReach(int distance) {
        return distance >= MIN_TOOL_REACH && distance <= MAX_TOOL_REACH;
    }

    public static long revision() {
        return settings.revision;
    }

    public static long efficiencyRevision() {
        return settings.efficiencyRevision;
    }

    public static synchronized void initialize(Path path) throws IOException {
        file = path.toAbsolutePath()
            .normalize();
        Properties values = new Properties();
        if (Files.exists(file)) try (InputStream in = Files.newInputStream(file)) {
            values.load(in);
        }
        boolean efficiency = flag(values, "buildEfficiencyProbe");
        Integer reach = parseToolReach(values.getProperty("toolReach"));
        int opacity = DEFAULT_OPACITY;
        try {
            int stored = Integer.parseInt(values.getProperty("panelOpacity", Integer.toString(DEFAULT_OPACITY)).trim());
            if (stored >= MIN_OPACITY && stored <= 100) opacity = stored;
        } catch (NumberFormatException invalid) {
            // 旧配置或手工输入有误时仍可打开界面恢复默认。
        }
        settings = new Settings(
            flag(values, "debugProbes"),
            efficiency,
            reach == null ? DEFAULT_TOOL_REACH : reach,
            !"false".equalsIgnoreCase(values.getProperty("panelDark", "true").trim()),
            opacity,
            settings.revision + 1,
            settings.efficiencyRevision + (settings.efficiency == efficiency ? 0 : 1));
    }

    private static boolean flag(Properties values, String key) throws IOException {
        String value = values.getProperty(key, "false")
            .trim();
        if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false"))
            throw new IOException("诊断配置必须为 true/false：" + key);
        return Boolean.parseBoolean(value);
    }

    public static synchronized void save(boolean debug, boolean efficiency, int toolReach,
        java.util.function.BooleanSupplier active) throws IOException {
        save(debug, efficiency, toolReach, settings.dark, settings.opacity, active);
    }

    public static synchronized void saveAppearance(boolean dark, int opacity) throws IOException {
        save(settings.debug, settings.efficiency, settings.toolReach, dark, opacity, () -> true);
    }

    private static void save(boolean debug, boolean efficiency, int toolReach, boolean dark, int opacity,
        java.util.function.BooleanSupplier active) throws IOException {
        if (opacity < MIN_OPACITY || opacity > 100) throw new IOException("界面不透明度超出范围");
        if (!validToolReach(toolReach)) throw new IOException("选点距离超出范围");
        if (!active.getAsBoolean()) throw new IOException("诊断配置会话已关闭");
        if (file == null) throw new IOException("诊断配置尚未初始化");
        Files.createDirectories(file.getParent());
        Properties values = new Properties();
        values.setProperty("debugProbes", Boolean.toString(debug));
        values.setProperty("buildEfficiencyProbe", Boolean.toString(efficiency));
        values.setProperty("toolReach", Integer.toString(toolReach));
        values.setProperty("panelDark", Boolean.toString(dark));
        values.setProperty("panelOpacity", Integer.toString(opacity));
        Path staged = Files.createTempFile(file.getParent(), ".qz-architect-settings-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(staged)) {
                values.store(out, "Qz Architect settings");
            }
            if (!active.getAsBoolean()) throw new IOException("诊断配置会话已关闭");
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            Settings previous = settings;
            settings = new Settings(
                debug,
                efficiency,
                toolReach,
                dark,
                opacity,
                previous.revision + 1,
                previous.efficiencyRevision + (previous.efficiency == efficiency ? 0 : 1));
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
