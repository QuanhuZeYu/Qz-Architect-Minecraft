# 维护入口

代码承载实现与局部契约，按下列入口沿生产调用链阅读。跨模块保持三条原则：核心语义独立于宿主；预览、材料与施工共享目标解释；流式工作集有界，宿主操作遵守线程归属。

| 职责 | 源码入口 |
| --- | --- |
| 宿主内容与来源映射 | [ForgeBlockContent](../src/main/java/club/heiqi/qz_architect/platform/forge/content/ForgeBlockContent.java)、[ForgeSourceInput](../src/main/java/club/heiqi/qz_architect/platform/forge/content/ForgeSourceInput.java) |
| 材料有效结果与现场施工 | [InstanceDemandSelections](../src/main/java/club/heiqi/qz_architect/platform/forge/InstanceDemandSelections.java)、[ForgeConstructionWorld](../src/main/java/club/heiqi/qz_architect/platform/forge/construction/ForgeConstructionWorld.java)、[ForgeBlockInstallation](../src/main/java/club/heiqi/qz_architect/platform/forge/construction/ForgeBlockInstallation.java) |
| 独立适配生命周期 | [ArchitectHostExtension](../src/main/java/club/heiqi/qz_architect/platform/forge/extension/ArchitectHostExtension.java)、[ArchitectClientExtension](../src/main/java/club/heiqi/qz_architect/client/extension/ArchitectClientExtension.java) |
| 实例选择与显示隔离 | [ClientInstanceWorkspace](../src/main/java/club/heiqi/qz_architect/client/ClientInstanceWorkspace.java)、[InstanceView](../src/main/java/club/heiqi/qz_architect/client/InstanceView.java) |
| 预览生命周期与原版交互 | [PreviewSession](../src/main/java/club/heiqi/qz_architect/client/PreviewSession.java)、[ClientPlacementInteraction](../src/main/java/club/heiqi/qz_architect/client/ClientPlacementInteraction.java) |

语义注册、材料解算、施工调度与存储合同由独立 Qz-Architect Maven 核心维护；第三方内容实现归 Qz-Architect-GTNH。使用、存储位置和构建见[项目入口](../README.md)；协作与验收边界见[AGENTS.md](../AGENTS.md)。
