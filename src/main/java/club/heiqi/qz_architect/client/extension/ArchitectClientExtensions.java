package club.heiqi.qz_architect.client.extension;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance;

public final class ArchitectClientExtensions {
    private static final List<ArchitectClientExtension> PROVIDERS = new ArrayList<>();
    private static boolean initialized;
    private ArchitectClientExtensions() {}
    public static synchronized void initialize() {
        if (initialized) return;
        for (ArchitectClientExtension provider : ServiceLoader.load(ArchitectClientExtension.class, ArchitectClientExtension.class.getClassLoader())) {
            try { provider.initialize(); PROVIDERS.add(provider); }
            catch (RuntimeException | LinkageError error) { throw new IllegalStateException("客户端扩展初始化失败：" + provider.getClass().getName(), error); }
        }
        initialized = true;
    }
    public static void appearance(VanillaBlockAppearance models) { for (ArchitectClientExtension provider : PROVIDERS) provider.appearance(models); }
    public static void publishResources() { for (ArchitectClientExtension provider : PROVIDERS) provider.publishResources(); }
    public static long revision() { long revision = 0; for (ArchitectClientExtension provider : PROVIDERS) revision = Math.addExact(revision, provider.revision()); return revision; }
}
