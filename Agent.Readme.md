# 建筑师 Minecraft 维护索引

[安装与使用](README.md) · [上游版本](gradle.properties) · [构建](build.gradle.kts)

## 开发接口与联调

开发环境默认使用 GTNH 2.9.3，可用 `-PgtnhVersion=<版本>` 切换整合包清单。主模组只依赖公共宿主接口，第三方内容适配由 [GTNH 扩展](https://github.com/QuanhuZeYu/Qz-Architect-GTNH)提供。

本仓消费 `asia.quanhuzeyu.architect:core:<architectCoreVersion>`，正式模组内置核心。运行下界由 [宿主版本](gradle/uilib-runtime.gradle.kts) 生成。核对配置与制品时分别查看 `uilibCoreVersion`、`uilibPlatformVersion` 和 `uilibHostVersion`。

`publishWorkspace` 发布 `asia.quanhuzeyu.architect:minecraft-host:<宿主版本>:development-java8`；目标由 `architectPublicationRepository` 选择，缺省为本仓 `build/maven`。开发接口只包含本仓编译输出，下游显式声明核心依赖。

仓库优先使用 `-ParchitectRepository` / `ARCHITECT_REPOSITORY`、`-PuilibRepository` / `UILIB_REPOSITORY`；兼容已忽略的 `addon.local.gradle` 配置。工作站默认发现根 `build/architect-maven` 与 `build/uilib-maven`，不存在时再查 `.local/maven`、`build/maven`。独立 UILib 宿主仓使用 `uilibHostRepository` / `UILIB_HOST_REPOSITORY`。外部 CI 必须配置 `ARCHITECT_REPOSITORY`、`UILIB_REPOSITORY` 仓库变量，并在需要时配置 `UILIB_HOST_REPOSITORY`；这些仓库须包含属性声明的未发布制品。

`versionInfo` 给出实际版本。`desktopCheck` 检查独立预览，`desktopGallery` 打开桌面示例。游戏行为和性能在目标实例单独验收，投影需覆盖跨存档场景。

`debugProbes` 控制开发诊断，`buildEfficiencyProbe` 控制新施工作业的效率采集，默认关闭。

## 维护入口

核心语义独立于宿主；预览、材料与施工共享目标解释；流式工作集有界，宿主操作遵守线程归属。

**后续性能方向（暂缓）**：优先降低创造复原尾段邻居通知的单刻占用，再看批次交接空等和超出内存窗口后的附件随机读。以澜港工业环线 256 × 16 × 256 为对照，同时复测总耗时、服务端 tick P95/P99 和最长施工片；世界自动保存单独归因。保持每格通知与现有时间预算。

| 职责 | 源码入口 |
| --- | --- |
| 宿主内容与来源映射 | [ForgeBlockContent](src/main/java/club/heiqi/qz_architect/platform/forge/content/ForgeBlockContent.java)、[ForgeSourceInput](src/main/java/club/heiqi/qz_architect/platform/forge/content/ForgeSourceInput.java) |
| 材料有效结果与现场施工 | [InstanceDemandSelections](src/main/java/club/heiqi/qz_architect/platform/forge/InstanceDemandSelections.java)、[ForgeConstructionWorld](src/main/java/club/heiqi/qz_architect/platform/forge/construction/ForgeConstructionWorld.java)、[ForgeBlockInstallation](src/main/java/club/heiqi/qz_architect/platform/forge/construction/ForgeBlockInstallation.java) |
| 独立适配生命周期 | [ArchitectHostExtension](src/main/java/club/heiqi/qz_architect/platform/forge/extension/ArchitectHostExtension.java)、[ArchitectClientExtension](src/main/java/club/heiqi/qz_architect/client/extension/ArchitectClientExtension.java) |
| 实例选择与显示隔离 | [ClientInstanceWorkspace](src/main/java/club/heiqi/qz_architect/client/ClientInstanceWorkspace.java)、[InstanceView](src/main/java/club/heiqi/qz_architect/client/InstanceView.java) |
| 预览生命周期与原版交互 | [PreviewSession](src/main/java/club/heiqi/qz_architect/client/PreviewSession.java)、[ClientPlacementInteraction](src/main/java/club/heiqi/qz_architect/client/ClientPlacementInteraction.java) |
