# Qz-Architect-Minecraft

Minecraft 1.7.10 Forge／GTNH 蓝图工具，支持未开放局域网的单人世界和独立服务器。局域网房间不启用建筑师会话。

## 安装

把 `qz_architect` 主模组放进 `mods`。它已内置建筑师核心。GTNH 2.9.0 另装 [Compat 1.0.0-beta3](https://github.com/QuanhuZeYu/Qz-UILib-Compat/releases/download/1.0.0-beta3/qz_uilib_compat-1.0.0-beta3.jar)。

移除旧版 UILib 组件。解压 [UILib 5.0.0-beta5 的 Forge 1.7.10 完整包](https://github.com/QuanhuZeYu/Qz-UILib/releases/download/5.0.0-beta5/qz-uilib-minecraft-5.0.0-beta5-1.7.10.zip)，把里面的全部 JAR 放进 `mods`，不要直接放 ZIP。保留一份 [UniMixins 0.3.1](https://github.com/LegacyModdingMC/UniMixins/releases/tag/0.3.1) 的 `+unimixins-all` 包。

按内容选装 `qz_architect_gtnh`（工业设备与管线）或 `qz_architect_building`（建材与装饰），也可同时安装。两端保持同一套组合。首次使用建议新建存档。

## 独立服务器

客户端和专服安装相同版本的主模组、Qz-UILib 及所用内容扩展。GTNH 环境的两端还要安装配套的 GTNH 与建筑内容模组。游戏连接建立后，两端核对建筑师协议和扩展版本。

- 玩家各自管理蓝图、实例和材料。工作台只显示本人的实例，施工结果写入共同世界。两项施工的范围重叠时，后提交的一项需等前一项收尾。
- 浏览和改名在本地进行。放置时按卡内身份复用服务器已有副本，缺少才上传。服务器副本独立于本地文件。
- 捕获由服务端执行，客户端校验入库后才显示已完整保存。回传中断时，下次连接会重新取回已完成的捕获。
- 显示投影时缺少的卡片按需补回，只进入 `qz-architect/projections/` 下按服务器、存档和玩家隔离的缓存，不加入个人图库。
- 专服在 `<world>/qz-architect/players/<玩家 UUID>/` 保存个人卡片、实例和进度。玩家退出后停止其在途作业，已完成的世界改动保留。
- 首次启动生成 `config/qz-architect-server.properties`。`capture`、`upload`、`survival`、`creative` 控制各项功能；创造施工和创造补料默认还要求管理员权限（`creativeOperatorsOnly`）。现场访问检查玩家、维度、原版保护和已安装的 ServerUtilities 领地权限。
- `instancesPerPlayer`、`capturesPerPlayer`、`uploadMiB`、`storageMiB` 限制个人实例、并发捕获、单次上传和图库容量。`activeCaptures`、`activeBuilds`、`chunkTickets`、`tickMillis`、`snapshotMiB` 控制全服并发与资源预算。管理员用 `/qz_architect reload` 应用新配置，`/qz_architect status` 查看连接、施工、收尾与调度状态。

## 使用

四种工具都能在背包的 2×2 合成栏里无序合成。先放木棍、木板、燧石各一份，最后一格放**木棍**得到捕获工具，放**木板**得到浏览工具，放**燧石**得到实例交互工具，放**纸**得到参数建模器。木棍和木板支持 Forge 矿物词典。创造模式也可从 **Qz Architect** 标签取得。

- **捕获（CAPTURE）**：右键选两个角点。右侧实景默认多显示框外一格，半透明方块仅作参照，不计入尺寸和捕获。
  - **视角**：拖空白处旋转，滚轮以指针位置为中心缩放，按住 Shift 拖动平移。「复位视角」可恢复全景。
  - **改角**：拖动角点调整水平范围，切到「高度」后上下拖动。角点重叠时用「角 1 / 8」轮换，用 ±X、±Z 或 ±Y 逐格调整。点选角点后也可用 Shift + 滚轮升降。「撤销」只回退选区改动。
  - 选区包含首尾两格。大范围的实景会抽样，实际捕获以坐标为准。确认名称和范围后开始，收到保存完成回执后蓝图可用。关闭面板保留草稿，重新选区会重置草稿。
- **浏览（LIBRARY）**：右键固定目标，点卡片上的「放置」直接预览并进入工作台。点封面或名称查看详情、改名或删除；当前世界有实例引用时保留蓝图，其他世界的引用在删除后失去内容来源。
- **交互（INTERACT）**：右键选中可见投影，未命中时打开已放实例。点「进入」打开工作台，点实例卡片可切换显隐或直达材料、变换。工作台顶部可随时开关投影，建造页可水平转向并核对覆盖范围。
- **参数建模（MODEL）**：右键方块，以所点面外侧一格为起点。在「建材」里选主材和辅材，来源包括快捷栏、主背包及所点方块。候选按方块状态去重，支持可独立还原的楼梯、台阶等建材，换背包物品后重开面板刷新。选材不消耗物品。快速铺设点「预览铺设」直接进入工作台。
  - **地板**：潜行右键定起角，再右键对角，两格都算在内。也可在面板点「选择对角」，或直接输入尺寸。地板和墙体可居中或从角点向指定方向展开。
  - **铺装**：平铺用一种方块。包边、棋盘、横纹、纵纹、斜纹和错缝可选主辅材，调整花纹大小或包边宽度。辅材只铺顶层，下面各层用主材。
  - **道路**：进入「道路 → 布设路点」，右键逐点延伸，潜行右键收笔。可撤回末点、继续布点或调整路宽、厚度与镶边宽度（0 关闭）。交叉处合并，路外保留原方块。
  - **路径形式**：快速道路和「现场路径」都能切换折线、平滑曲线与三点圆弧。平滑曲线穿过所选各点；圆弧按起点、经过点、终点依次选取，三点不能共线，打开「闭合路径」就是整圆。现场方框标出控制点，连线随准星预览。
  - **定位**：地板与道路沿首点高度水平铺设。「升降 · Y」调整整个模型的底面高度，例如在平地上点顶面，厚度 1、升降 −1 可与地面齐平。选点时切换工具可取消。
  - **墙体与圆柱**：墙体可调长度、高度、厚度和朝向；圆柱可调半径、高度与空心壁厚。内孔和轮廓外的方块保留。

## 蓝图库与几何节点

浏览工具将捕获的建筑、产线等放在「常规蓝图」，将节点建模保存的作品放在「几何节点蓝图」。快速铺设只生成当前投影，不往图库加卡。两类蓝图可分别搜索和筛选收藏。旧版建模卡可以投影，但没有可还原的节点图。

清理仍被引用的卡片：退出存档后把 PNG 从 `qz-architect/cards` 移入其下的 `archived` 目录。旧投影和模型仍能读取，卡片不再出现在图库或选卡页。要恢复显示，把文件移回原目录后重新进入存档。

在参数建模器顶部点「几何节点」。首次进入把当前样式变成可编辑的图，之后可从「预设」重新导入快速建模参数。调参时只更新预览，不会反复向蓝图库写入卡片。

- **连线**：右侧输出接左侧同类型输入，拖动或依次点击。点输入旁的 × 断开，也可用属性面板的「输入连线」选择来源。拖动空白平移，滚轮缩放，「居中适配」看全图。
- **字段**：「预设 → 字段棋盘」用局部 X、Z 坐标、除法、取整和取余控制换材。点的序号从 0 开始，格位按 X、Z、Y 由快到慢编号。「建材」列出本次可用材料槽，0 是主材，1 是辅材。
- **已有蓝图**：「预设 → 沿路布灯」中选择图库卡片，再进「选区与路径」布点。每个选中点使用蓝图底面中心定位，默认隔一个采样点放置一次。合并时 B 覆盖 A，空气与保留格透明；不支持的实体或被切断的组成关系会报告错误。
- **修改路线**：「现场路径 → 编辑路点」按编号重选、后插或删除。重选和后插时右键确认，潜行右键取消。「重画路径」用新起点开始，潜行右键收笔；不足两点（圆弧不足三点）时保留原路径。
- **闭环布灯**：沿路布灯的「参数」中开启「闭合路径」，或把末点选回首点。采样间距按整圈调整，布灯周期同时控制环路分段和筛选。「跟随路径转向」按行进方向取最近的四向，转向值在此基础上叠加。
- **现场**：「现场试绘」重新取点，「现场调整」从当前控制点开始。点「调整视角」后可以走动，按屏幕提示返回编辑。背包和暂停菜单不会结束绘制。组合图的选区和路径共用首尾点。
- **地表**：把「地表高度」接到「偏移点」的 Y，可按现场的相对地表高度放置。修改选区后重新点「采样地表」，快照只读取已载入的区块，不随世界自动更新。
- **复用**：在端口旁点「公开」即可从「参数」调整。把节点加入选集，选中最终出口点「以此为出口成组」；可展开继续编辑。
- **保存**：「模型库」将可编辑模型保存到 `qz-architect/models`。保存引用依赖本机图库，打包保存会附带引用蓝图。重新打开或作为节点组插入时，世界选点、地表和材料槽按当前现场绑定。

预览用方块近似色表示材质，超大范围按格位抽样。底栏的实例数是按条件筛选后的数量，合并时的覆盖不改变此数。

几何节点的保存按钮会新建卡片，随后按模型设置直接预览或进入现场绘制。要改成品，在「几何节点蓝图」中点「编辑参数」，按新锚点还原路线、节点图、地表和材料槽。另存不覆盖原卡或既有投影。施工仍需在实例工作台确认。

成品可以单独投影；继续编辑引用了其他卡片的图时，需要本机图库中的原素材或含该素材的打包模型。

旋转和镜像按整图移动格位。不能倒装或侧放的方块保留可用朝向，现场核对标注「姿态部分支持」。预览、材料与施工共用这一结果。例如，倒置的铁轨仍能预览；若蓝图中轨道下方是空气，创造复原会报告缺少支撑，继续处理其他格位。

放置实例只生成预览，确认施工后才写入世界。创造复原覆盖目标区域（含空气）并新增可恢复实体，重复执行可能再次新增实体。生存建造消耗实例材料，在宿主允许的位置安装。静态系统依据自身执行记录续建，动态系统按当前现场选择动作；显示分层不改变材料总需和施工范围。

进度条显示已处理量占当前已读总量的比例。缺料、冲突和不支持的项目也计入处理量；生存建造的完成项、安装动作和缺料单独显示。点「查看缺料」可直接核对当前缺口。关闭页面保留作业，停止或退出保留已执行部分。

开始施工后，建筑师会按进度加载目标区块和必要的邻区，未探索的地形由服务器生成，不需要玩家先走图。**复核整实例**也会逐个加载目标区块。两者只保留当前工作窗口，停止或退出后释放；仅显示投影、点查和检查可见投影不会主动生成地形。

**建造 → 内部连接 → 投影频道设置** 随实例保存，默认关闭。开启后，施工按当前实例重建蓝图中确认内连的频道；越界、未配对或缺少闭环证据的端点只保留非频道设置。切换不追改已建成的设备。

材料页可直接筛选尚未备齐、背包可补或已备齐的材料。点物品图标或名称可查看详情、按数量补料或取回，悬停名称可核对注册名、数据值和标签标识。切到「蓝图总需（参考）」只看材料、单位和总需。

摘要按当前结果页的种类计数，背包可补属于缺料的一部分。统计中显示已确认下界，现场未核实时标出估量。补料等待统计完成并由服务端复核，从背包转入或在创造模式生成。「一键补充所需」覆盖所有分页和筛选外的材料。移除实例前停止作业并确认，剩余物品按种类掉落到移除发起者位置。

GT 初装默认关闭。流体和储能补入后不能取回，有余额时也不能移除实例。建议保持这两项关闭。

辅助放置在工作台显式开启：右键可见目标，从背包选择材料并发起单次原版玩家交互，实际结果由游戏服务端裁决；特殊安装能力缺口单独提示。

## 数据与配置

蓝图库位于游戏根 `qz-architect/cards/`，PNG 卡片跨世界共享。单人实例保存在 `<save>/qz-architect/singleplayer-instances.dat`，材料保存在 `<save>/data/qz-architect-instance-materials.dat`，执行记录随世界保存。原地演进保持协议版本和已有资料；旧 `instances.dat` 及库存资料继续保留，读取失败保留原资料并报告原因。

单人捕获默认保存为 `蓝图名称.png`，重名时加短标识。专服传回的卡片按 `UUID.png` 存放，库中仍显示蓝图名称。改名会同步修改文件名，旧卡可在 **管理 → 同步文件名** 单独整理。外部改名或复制后刷新蓝图库，按卡内身份识别。蓝图可能包含容器内的物品。分享前请检查内容并保留原始 PNG，图片编辑器另存时可能丢失蓝图数据。

捕获完成后，客户端根据蓝图原始方向生成等距预览图，自动写入同一张 PNG。蓝图库中点击详情图片可查看大图；没有预览图的旧卡按需补绘，选中后点 **管理 → 更新预览图** 才会写入文件，也可用此操作按当前资源包重新生成。

主菜单 **Qz Architect → Config** 与游戏内配置共用设置页，保存后写入 `config/qz-architect.properties` 生效。取消或 Esc 丢弃未提交草稿。`debugProbes` 控制开发诊断，`buildEfficiencyProbe` 控制新施工作业的效率采集，默认关闭。

## 构建与维护

本仓维护 Minecraft／Forge 宿主、原版内容与工作台，沿用 `qz_architect` 主 Mod 身份。核心由 `asia.quanhuzeyu.architect:core:<architectCoreVersion>` 消费，正式宿主 Jar 包含核心运行实现。GTNH 内容另装独立的 Qz-Architect-GTNH Mod；两种适配入口分别负责纯语义与宿主能力。自有代码使用 [MIT](LICENSE)。

使用 JDK 25 与仓库 Gradle Wrapper，Mod 产物为 Java 8 bytecode。自身版本由统一 Git helper 派生，`versionInfo` 显示实际值；精确数字 tag 使用 tag 名，后续提交带距离与哈希，dirty 附内容指纹，无数字 tag 使用 `0.0.0-dev-g<sha>`。自身 `architectHostVersion` 和环境版本覆盖已废除；上游版本继续按[属性](gradle.properties)声明。正式发布先执行 `verifyReleaseVersion -PreleaseTag=<tag>`，要求 clean、精确 annotated 数字 tag。核心与 UILib 按所选版本发布到 Maven 后构建：

```text
./gradlew build publishWorkspace -ParchitectRepository=<Architect Maven URI> -PuilibRepository=<UILib Maven URI>
./gradlew desktopCheck -ParchitectRepository=<Architect Maven URI> -PuilibRepository=<UILib Maven URI>
```

`publishWorkspace` 发布 `asia.quanhuzeyu.architect:minecraft-host:<宿主版本>:development-java8`；目标由 `architectPublicationRepository` 选择，缺省为本仓 `build/maven`。开发接口只包含本仓编译输出，下游显式声明核心依赖。

仓库优先使用 `-ParchitectRepository` / `ARCHITECT_REPOSITORY`、`-PuilibRepository` / `UILIB_REPOSITORY`；兼容已忽略的 `addon.local.gradle` 配置。工作站默认发现根 `build/architect-maven` 与 `build/uilib-maven`，不存在时再查 `.local/maven`、`build/maven`。独立 UILib 宿主仓使用 `uilibHostRepository` / `UILIB_HOST_REPOSITORY`。外部 CI 必须配置 `ARCHITECT_REPOSITORY`、`UILIB_REPOSITORY` 仓库变量，并在需要时配置 `UILIB_HOST_REPOSITORY`；这些仓库须包含属性声明的未发布制品。

`build` 检查并打包 Mod；`desktopCheck` 使用 Java 21 编译和检查桌面预览，`desktopGallery` 打开示例。代码职责与契约见下方维护入口。游戏行为与性能在目标实例单独验收，游戏启动、部署及发布沿独立授权执行。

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

语义注册、材料解算、施工调度与存储合同见 [Qz-Architect](../Qz-Architect/README.md)，第三方内容实现见 [Qz-Architect-GTNH](../Qz-Architect-GTNH/README.md)。
