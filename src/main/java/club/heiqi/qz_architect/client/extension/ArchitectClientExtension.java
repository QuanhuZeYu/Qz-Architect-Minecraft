package club.heiqi.qz_architect.client.extension;

import club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance;

/** 仅客户端阶段加载；实例装配与异步资源发布共同参与外观版本。 */
public interface ArchitectClientExtension {
    default void initialize() {}
    default void appearance(VanillaBlockAppearance models) {}
    default void publishResources() {}
    default long revision() { return 0; }
}
