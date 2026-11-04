package club.heiqi.qz_architect.platform.forge.extension;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import club.heiqi.qz_architect.platform.forge.content.VanillaCaptureAdapter;
import club.heiqi.qz_architect.platform.forge.content.VanillaEntityCapture;

/** 服务发现只负责生命周期，具体职责仍由现有 ContentRegistry 维护冲突与版本。 */
public final class ArchitectHostExtensions {
    private static final List<ArchitectHostExtension> PROVIDERS = new ArrayList<>();
    private static boolean initialized;
    private ArchitectHostExtensions() {}
    public static synchronized void initialize(Object mod) {
        if (initialized) return;
        for (ArchitectHostExtension provider : ServiceLoader.load(ArchitectHostExtension.class, ArchitectHostExtension.class.getClassLoader())) {
            try { provider.initialize(mod); PROVIDERS.add(provider); }
            catch (RuntimeException | LinkageError error) { throw new IllegalStateException("宿主扩展初始化失败：" + provider.getClass().getName(), error); }
        }
        initialized = true;
    }
    public static void loadComplete() { for (ArchitectHostExtension provider : PROVIDERS) {
        try { provider.loadComplete(); }
        catch (RuntimeException | LinkageError error) { throw new IllegalStateException("宿主扩展加载完成失败：" + provider.getClass().getName(), error); }
    } }
    public static void capture(VanillaCaptureAdapter blocks, VanillaEntityCapture entities) {
        for (ArchitectHostExtension provider : PROVIDERS) provider.capture(blocks, entities);
    }
}
