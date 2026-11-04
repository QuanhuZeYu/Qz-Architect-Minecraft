package club.heiqi.qz_architect.platform.forge.extension;

import club.heiqi.qz_architect.platform.forge.content.VanillaCaptureAdapter;
import club.heiqi.qz_architect.platform.forge.content.VanillaEntityCapture;

/** 提供者构造保持轻量；明确生命周期先装配能力，再建立业务快照。 */
public interface ArchitectHostExtension {
    default void initialize(Object mod) {}
    default void loadComplete() {}
    default void capture(VanillaCaptureAdapter blocks, VanillaEntityCapture entities) {}
}
