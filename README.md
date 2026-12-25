# GTNH RTS Commander (`gtnhrts`)

> Pure client-side RTS automation, multi-stage crafting, 3D building, Tinkers' Construct & ore prospecting for **Minecraft 1.7.10 / GregTech: New Horizons (GTNH) 2.9.x** (Java 17–26).
> 面向 **GT: New Horizons 2.9.x**（Java 17–26）的纯客户端 RTS 自动化指挥、多阶段合成、3D 上帝视角建造与种子雷达模组。

[![Build & Test](../../actions/workflows/ci.yml/badge.svg)](../../actions/workflows/ci.yml)
[![License: LGPL v3](https://img.shields.io/badge/License-LGPL_v3-blue.svg)](LICENSE)

---

## 核心特性 / Key Features

- **纯客户端免服务端依赖**：无任何服务端类/发包耦合，所有自动化均通过原版玩家点击与界面协议完成。
- **多阶段全自动合成调度（Production Planner & Queue）**
  - 支持可解析的 GT5u 单方块和多方块配方、工作台、熔炉、匠魂加工和 Railcraft 焦炉。装配线不开放自动下单。电路组装线和细菌培养缸需要预先配置控制器，无法确认时会停止投料。
  - 直接调度的 GT 多方块收齐主产物后，会逐个检查本单关联的输出总线，收取余料和副产物，确认空槽后再释放机器。同一总线只查一次，背包满会先尝试卸货。相邻箱子只按本单增量取货。独立绑定的产线沿用自己的端口规则。
  - 单方块岩破机读取实际配方，支持带电路、每轮消耗一件输入物的路线，放料前核对上下和四周方块。树场需要一个独立输入总线、输出总线和预先放好普通树苗的控制器。每轮投入工具，检测到启动或等待 40 tick 后收回。按实际收货量决定是否再投。暂不自动处理林业基因树苗和无耗材连续造石。
  - 机器容量造成的分块可以独立调度。超过 2,048 道原始工序时请拆单。概率产物按实际收货量结算。概率消耗优先按每批都消耗备料，备料不足且有其他固定消耗限制批数时可按估算值规划，实际消耗较多时需补料。
  - 对 GT 要求精确 NBT 的已登记带标签物品核对标签。自定义工作台配方需有静态产物、可识别的材料和明确布局。工作台工具按库存中可读的剩余耐久估算，执行时仍需核对实际工具。
  - 匠魂熔液订单按可用冶炼炉内的存量计数。焦炉剩余不足一桶的杂酚油需要能部分装液的容器。共墙机器独立进液时，如果无法按整单元分配，会减少同时进料的控制器数量。
  - 排队列表按存档或服务器保存到游戏实例的 `config/gtnhrts/queues/<世界标识>.json`，包含数量、顺序、手选配方和工具升级选择。重进后保留队列，启动时重新核对库存和剩余任务。
  - [仓储取物与库存同步](docs/storage.md)按背包实收量在多个来源之间续取。AE2 按已核实的网络身份计数。客户端无法确认网络身份时，同种物品保守计一次，其他入口仍可用作备选。切换无线网络后请重新巡查。
  - 运行中可追加独立订单，开启队列后自动衔接。预览和轮到该单时核对材料，执行中按实际库存复核。熔炉按 GTNH 燃烧时间计算，开窗后核对起炉燃料。匠魂冶炼炉需准备燃料，合成树不包含自动制造燃料的步骤。
  - AE2 通过后台打开已绑定的无线终端并等待库存同步来读写物品，需要可用电量、网络覆盖及权限。
  - 结构预览和批量投影支持可解析的 GT5u 控制器及内置的 Railcraft 模板，暂不支持匠魂冶炼炉结构。外壳占位需要核对仓室、线圈及朝向。StructureLib 生存自动建造另需全息投影仪、无线 AE2 和材料，投影入队后仍需确认结构成型。
- **总览与终端**
  - 总览显示当前任务、机器状态和常用配方。窗口较窄时，任务与机器可以切换查看。
  - 终端左侧是库存和背包，右侧可以查看我的配方、合成队列和合成树。拖动分隔线调整大小，双击还原。点顶栏的锁可以固定布局。
  - 合成树支持拖动、缩放、收放分支和切换配方。可以把原料、缺少的材料或配方导出到 NEI 书签。
- **任务提示**
  - 在游戏画面里查看当前步骤、等待原因和进度。打开 **设置 → 任务提示** 可以调整显示内容。
- **NEI 联动**
  - 点 NEI 配方旁的**小锤子**，输入数量，按这张配方合成。从物品列表下单则自动选择配方。
  - 从合成树进入 NEI 后，点**绿色对勾**选用这张配方。按住 Alt 点 **+**，可把配方导入 **终端 → 我的配方**。
- **3D RTS 上帝视角建造（内置 Hcrab / RTSbuilding）**
  - 按下并松开 `G` 切换俯视。单格右键沿命中面追加投影。可展开整机或已选蓝图用右键钉选，按 `R` 旋转，再次右键或按 `Enter` 确认，按 `Esc` 取消。默认 `P` 控制自动任务，`Shift+P` 急停。隐藏投影时，已排队建造仍受自动建造开关控制。
  - 电力高炉预览使用白铜线圈和 LV 消声仓，真空冷冻机采用防冻机械方块。橙色位置用外壳占位，请按产线需要安排仓室。整批存在位置冲突时不会覆盖旧任务。
  - 拆除队列按维度、方块、元数据和 GT 机型复核目标。默认避开已识别的范围工具。暂停拆除会中断当前操作，无法撤回已经送达服务器的点击。被动保护可阻止拆除。取料权限在工作区管理。
  - 在 **工作区** 中移除或恢复机器和仓储。点齿轮可限定基地范围。外置箱、持续供货、按批加工和多方块仓室调整都从[工作区与产线](docs/workspace.md)进入。
- **生态与辅助子系统**
  - **CropsNH 农业育种 & 林业/Gendustry 养蜂**、**Thaumcraft 4 研究台自动解题**。
  - **匠魂定制工坊**优先升级手持或背包中的旧工具，只制作需要更换的部件，也可选择新造。
  - **矿脉和油田雷达**核对 RWG 与 RWG2 地形，结合已探明的矿种和高度复核预测。油田预测需要完整世界种子。
  - **种子反推**按存档或服务器、维度分别保存[扫描记录](DEVELOPMENT.md#种子反推的扫描记录)。重连后可以继续采样。核验失败时，在「已扫矿点」查看示例候选与实测矿种、高度的差异。同一地址的服务器换地图后，请清除本维度的旧样本。
  - **本地 HTTP+JSON AI API（端口 `127.0.0.1:25575`）**：参见 [UI_API_REFERENCE.md](UI_API_REFERENCE.md)。

---

## 让 CropsNH 按目标育种

1. 打开 **工具 → 农业与研究 → 作物杂交**。在 **农田** 里用 **3D 框选** 指定范围，或者站在平地上点 **脚下 7×7**。选择作物架所在的高度。每个世界和维度分别保存选择。
2. 勾选允许使用的田，点名称可设优先田。只给一块田也能按顺序育种。圈进来的土地会用于建田，程序可能更换土壤、挖开下层或开挖水坑，请把建筑和展示作物留在范围外。
3. 选择目标作物，打开 **农田安排** 查看亲本、预计轮次和材料。默认 **获取新品种**，点 **开始育种** 后会自动补前置，收到目标种子即停。也可选 **杂交并提属性**、**仅提属性** 或 **批量繁殖**。后两项需要已有原种或植株，批量数量指背包里的目标总数。
4. 保持农田区块加载，备好作物架、园艺铲和背包空位。按提示补齐缺少的种子、土壤或关键方块。光照不合适时需要调整遮光或照明。**暂停并保存** 可以恢复，**停止** 会清除任务进度。

例如要培育盆栽橡胶树，可从盆栽橡树、藤蔓和南瓜开始。有两块田但只有一袋盆栽橡树时，会先扩种，再分别培育盆栽丛林树和盆栽云杉，最后用这两种亲本杂交。程序每轮都核对背包、可访问的仓储和已选田里的植株，种子库里的历史记录只供查询。

作物架下第一层 `Y-1` 是土壤，第二层 `Y-2` 是关键方块。每株亲本和中间杂交位分别检查。例如铁齿蕨可以用石质土壤，下方还需铁类方块。固定配方仍可能出现亲本扩散。突变池的产物随机，同品种两株也能参与。低抗性作物用强化园艺铲可能需要多次收获才会掉种。带刺作物附近请留出安全空地供角色离开。

开发者可查看[育种调用顺序与回归场景](docs/crops.md)。

## 从查看库存到设置产线

第一次打开主面板会进入 **总览**，之后会记住上次打开的页面。顶栏依次是 **总览、终端、工作区、工具**。建造、蓝图、世界探索、农业与研究、匠魂工坊和 AI 助手都在 **工具** 里，最多可以固定三个。

1. 在 **终端** 按名称、拼音或 `@模组` 搜索物品。仓库里有的物品，左键取一组，右键取一个。中键或 Shift + 右键可以选择合成数量。只显示配方或样板的物品，直接点击就能填写数量。
2. 在合成预览里查看材料。空闲时可选 **立即开始合成** 或 **加入队列（暂不开始）**。有任务正在执行时，点 **排入队列末尾**。在 **终端 → 合成队列** 查看进度、取消任务或打开合成树。
3. 工作范围内的普通机器和仓储会自动参与。打开 **工作区 → 机器** 或 **仓储**，选择不想用的设备并点 **移除机器** 或 **移除仓储**。需要重新使用时，在 **已移除** 中点 **恢复使用**。旧存档里只能取出或只能存入的限制会保留。
4. 已经接好专用运输时，选择机器并点 **设置产线**。可以单独添加进料口或出料口。选点时左键选择、右键撤销，Tab 切换俯视，Enter 确认。返回编辑器后点 **保存**。

例如一台装配机用物品管道进料，液体由角色直投，成品送到出料箱。将两只箱子分别设为进料和出料，流体通道留空。若已接好供液管，另在这台机器上添加对应的管道供液。先试投一批，确认管道方向、供能和抽取设置正确。

- 机器使用原有配方。GT 多方块自动识别仓室，有误时在编辑器里修正。可加入同类型控制器，是否并行仍取决于仓室、原料和产物。
- 只想领取已有产物时，从 **工作区 → 产线 → 新建产线** 选择输出箱或储罐，再添加持续产物。需要按批投料时，加上进料口和每批配方。也可以只框选保护区域。
- 按批加工会先记录出料口旧库存，再投料、验收新增量。大箱两半按同一容器处理。多台机器可以共用物品输出箱，产物可能互相混淆时会错开加工。请避免其他管道或玩家同时增减同种货物。
- 暂停产线会保留设备和端口保护。删除产线会解除该产线的保护。运行中暂存的更改只保留在当前世界会话，离开前请确认 **待生效** 标记已经消失。

### 网络延迟与开箱重试

在 `config/gtnhrts.cfg` 的 `execution` 分组调整 `I:storageOpenTimeoutTicks=40`（首次等待 10–200 tick）和 `I:storageOpenRetries=3`（额外重试 0–5 次）。默认四次分别等待 40、80、120、160 tick，单次最多 200 tick。仅在没有收到窗口时重试开箱。收到窗口后等待物品同步，保留原有点击核对。储物箱仍打不开时先检查距离、遮挡与权限。

### 机器还有余液时怎么补空容器

把空通用流体单元、普通空单元或兼容的桶放在允许取料的仓库或 ME 中，背包留些空位。开工前按订单需要估算空容器，缺少通用单元且可合成时会尝试补做。单方块、多方块或焦炉收液时若发现容器不够，角色会尝试补取，再回原机读取液量。已给其他配方留作材料的单元会保留。

如果提示等待容器，按提示的液体和余量补好兼容容器，再按暂停键继续（默认 P）。已经投过料的工序不会为了补容器重新开一单。若提示窗口或操作尚未确认，请先核对背包、光标和机器内的物品。

### 配方需要 18 L，容器里有 30 L 怎么办

用可回抽的空输入槽和能接回零头的容器时，RTS 可以直接倒入 30 L。机器消耗 18 L，角色在收货时核对液位、接回 12 L。无需预调容量烧瓶，也不会自动摆放、拆除中转罐。

如果容器里有 36 L，而机器只要液体就能连续加工两批，RTS 会寻找更小的容器。若消耗性固体能限制批数，则可以在确认能收回余液后多倒。常驻模具不限制批数。输入槽已有液体、只能进不能出或液位与预期不符时，按界面提示检查现场。外置进料罐无法确认机器消耗了多少，只会按本批剩余需求投放。

默认保留副产液。在机器产线里指定 **废液处理** 的去处和液体种类，使用垃圾桶还需确认销毁。旧版全局销毁名单不会自动授权。

## 飞行时指定落点

角色已经在飞时，俯视模式下默认按 **Ctrl + 右键** 移动，低处目标会保持当前飞行高度，高处目标会尝试爬升。**Ctrl + 双击右键** 指定落点。自动降落需要目标处有安全支撑。

“允许自动起飞”默认关闭。开启后，角色需要有飞行权限或可用的喷气背包，头顶也要有足够空间。启用仅步行限制时仍然走地面。遇到没有落脚点的空中目标，请确认装备已供能并能保持飞行。

## 自动选方和一次性工具

自动模式会一起比较上游材料、可用机器、工序和耗时。能用耐用工具时优先用耐用工具。若手选了一次性工具，做四批、每批用一把锯的配方就需要四把。想固定加工路线时，也可以手选中间产物的配方。大订单的候选比较有时间和次数上限。

## 通过 LogisticsPipes 请求桌取料

在 `config/gtnhrts.cfg` 的 `scanner` 分组设置 `B:useLpRequestTable=true`，重启客户端。默认关闭，只建议在自己管理的管网中开启。

- 把供货管道或带供货模块的底盘直接接到抽屉。RTS 根据客户端可见的双向连接，在同一管网中选择最近的可读请求桌。实际供货由 LP 服务端决定，客户端无法验证供货模块的过滤配置。
- 只处理普通物品。未加载的连接、无法核对的控制器和远程桥、无权取料的抽屉等情况会让 RTS 放弃这条 LP 路线。没有在途订单时会沿用普通取料。工作范围、设备移除记录和旧存档限制仍然生效。
- 暂停或取消 RTS 任务不会撤销 LP 订单。重新取料会优先等待原桌到货，背包满时自动合成会先腾空间。不要让其他玩家或管道同时取走桌上的货。
- 若已手动取走货物或确定 LP 拒绝了请求，先核实没有在途物品，再退出游戏，备份并移走 `config/gtnhrts/lp_orders/` 下对应的 `.order` 文件。首行是请求桌 X、Y、Z 和未收数量，第二行是物品标识。误清记录可能造成重复下单。

自动合成卡住时，可以先看[如何核对取料和恢复进度](docs/production-handoff.md)。选择配方和判断缺料见[合成规划](docs/crafting-planning.md)，机器投料、收货与共墙规则见[合成执行](docs/crafting-execution.md)。

## 运行环境与安装 / Requirements & Installation

- [下载正式版](https://github.com/2941037313/gtnhrts/releases/latest) · [v0.1.17 更新说明](docs/releases/v0.1.17.md) · [历史版本](https://github.com/2941037313/gtnhrts/releases)
- **游戏版本**：Minecraft 1.7.10 — **GTNH 2.9.0 – 2.9.2+**（LWJGL3ify / Java 17–26）
- **界面依赖**　开发版主面板使用 ModularUI2，当前开发环境使用 2.3.94-1.7.10。客户端需装有 ModularUI2。
- **安装方式**　退出游戏，把旧版移出客户端的 `.minecraft/mods/`，再放入 [`gtnhrts-0.1.17.jar`](https://github.com/2941037313/gtnhrts/releases/download/v0.1.17/gtnhrts-0.1.17.jar)。只保留一个版本，服务端无需安装。

---

## 从源码构建与测试 / Build & Headless Tests

Gradle 守护进程使用 **Java 25**，项目编译工具链和测试进程使用 **Java 17**。详见[中文开发指南](DEVELOPMENT.md)。

```bash
# Linux / macOS
./gradlew test build --no-daemon

# Windows PowerShell
.\gradlew.bat test build --no-daemon
```

- 构建产物位于 `build/libs/`，版本号默认读取 [VERSION](VERSION)。
- `src/test/java` 下的 JUnit 5 测试为**无头纯 Java 回归测试**，无需启动游戏客户端即可验证规划器、队列调度、寻路、燃油数学、多方块模板与 HTTP API 集成测试。

---

## 仓库目录结构 / Repository Structure

```text
gtnhrts/
├── src/main/java/com/gtnhrts/       # 模组入口、代理和全局配置
│   ├── client/                     # 快捷键、输入保护、事件注册和数据预热
│   ├── world/                      # 通用坐标、机器识别、工作站和仓储
│   ├── navigation/                 # 寻路目标、路径计算、移动控制和路线绘制
│   ├── production/                 # recipe 规划配方，execution 执行任务，lines 管理产线
│   ├── building/                   # topdown 俯视建造，projection 投影和拆除
│   ├── features/                   # mining 矿脉和挖矿，crops 作物，bees 蜜蜂，thaumcraft 神秘时代
│   ├── ui/                         # 指挥界面、叠加提示、主题和动画
│   ├── api/ui/                     # 界面调用各项功能的公开接口
│   ├── ai/                         # 指挥官和本地工具接口
│   ├── compat/                     # 外部模组适配和可选注入加载器
│   ├── mixin/                      # early 启动时注入，late 按模组加载情况注入
│   ├── network/                    # 网络接口
│   └── dev/                        # 开发调试和实机测试
├── src/uiCore/java/com/gtnhrts/ui/core/  # 通用界面基础能力
├── src/uiKit/java/com/gtnhrts/ui/kit/    # 可复用界面组件和布局
├── src/main/resources/              # Mixin 配置、mcmod.info、zh_CN / en_US 本地化文件
├── src/test/java/com/gtnhrts/       # 无头 JUnit 5 回归测试套件
├── ui-template/                     # UI 设计稿原型与样式参考
└── UI_API_REFERENCE.md              # UI & HTTP API 接口参考文档
```

从具体功能找代码，可以从这些入口读起。下表中的包都位于 `src/main/java/com/gtnhrts/`。

| 想看什么 | 从哪里开始 |
| --- | --- |
| 游戏启动和事件监听 | 从 [ClientProxy](src/main/java/com/gtnhrts/ClientProxy.java) 进入 [ClientEventRegistrar](src/main/java/com/gtnhrts/client/lifecycle/ClientEventRegistrar.java)。俯视建造由 [BuildingModule](src/main/java/com/gtnhrts/building/topdown/BuildingModule.java) 单独初始化。两个入口共用 Forge 的 `ASMDataTable`，分开注册各自的 `@SubscribeEvent` 监听器。 |
| 点击坐标后发生了什么 | [WorldNavUiApi](src/main/java/com/gtnhrts/api/ui/WorldNavUiApi.java) 和 [AiToolExecutor](src/main/java/com/gtnhrts/ai/AiToolExecutor.java) 都调用 `TaskManager.walkTo`。半径为零时走到目标格，有半径时到附近即可。 |
| 玩家如何找路、沿路移动 | [NavigationEngine](src/main/java/com/gtnhrts/navigation/NavigationEngine.java) 是入口，[AStarPathFinder](src/main/java/com/gtnhrts/navigation/pathing/AStarPathFinder.java) 算路，[PathExecutor](src/main/java/com/gtnhrts/navigation/pathing/PathExecutor.java) 执行每一步。 |
| 地上的蓝色引路线 | [PathRenderer](src/main/java/com/gtnhrts/navigation/render/PathRenderer.java) 读取当前路线和执行进度，[GuideRibbon](src/main/java/com/gtnhrts/navigation/render/GuideRibbon.java) 负责圆角、线宽、颜色和流光。 |
| 仓储取料 | [ChestIndexAction](src/main/java/com/gtnhrts/production/execution/actions/ChestIndexAction.java) 负责巡查，[DirectFetchAction](src/main/java/com/gtnhrts/production/execution/actions/DirectFetchAction.java) 负责跨仓续取，[StorageFetchAction](src/main/java/com/gtnhrts/production/execution/actions/StorageFetchAction.java) 核对单个来源的转移。 |
| 生产计划和任务调度 | [用一笔合成订单读懂代码](DEVELOPMENT.md) 介绍各模块和测试入口。[ProductionPlanner](src/main/java/com/gtnhrts/production/recipe/ProductionPlanner.java) 规划生产，[TaskManager](src/main/java/com/gtnhrts/production/execution/TaskManager.java) 管理执行。 |
| 矿脉预测 | [features/mining](src/main/java/com/gtnhrts/features/mining) 包含预测逻辑，从 `MiningManager` 开始读。 |
| 蜜蜂、作物、神秘时代和匠魂 | [features](src/main/java/com/gtnhrts/features) 按玩法拆为 `bees`、`crops`、`thaumcraft`；[compat/tinkers](src/main/java/com/gtnhrts/compat/tinkers) 对接匠魂。 |
| 指挥界面 | [ui/screen](src/main/java/com/gtnhrts/ui/screen) 负责页面和交互，规划树布局在 [ui/planner](src/main/java/com/gtnhrts/ui/planner)。 |

---

## 反馈 Bug 与参与贡献 / Bug Reports & Contributing

欢迎通过 GitHub **Issues** 提交 Bug 复现、优化建议或直接提交 **Pull Request**！

在启动器里打开出问题的游戏实例目录，进入 `logs/gtnhrts/`。首次记录任务失败或合成连续重试时，客户端会创建 `failures.log`。还可以在 `sessions/` 下按任务查找操作记录，在 `world-sessions/` 下核对切换窗口前后发生了什么。详见[物品保护与本地诊断](docs/item-safety.md)。日志按约 8 MiB 轮换，旧记录依次保存在 `failures.1.log` 到 `failures.3.log`。

按出错时间找到对应记录，从带有时间和 `GTNH-RTS` 的首行复制到下一条记录前。寻路记录包含起点、目标和重算位置。合成记录包含当时的配方树和工序依赖，可以按 `parent` 找到上级节点，按工序号核对实际投料和收货。规划提前中断时可能还没有树。日志会包含世界坐标和物品名称，公开提交前请检查要分享的内容。

- 提交 Bug 时，请尽量使用 Issue 模板并提供以下信息。
  1. GTNH 版本及 `gtnhrts` JAR 版本或构建 SHA。
  2. 对应的完整失败记录。没有生成该文件时，可提供 `logs/fml-client-latest.log` 的相关片段。
  3. 触发步骤、配方、机器、截图或短视频。
- 开发和测试方法见[中文开发指南](DEVELOPMENT.md)，自动检查项见 [CI 工作流](.github/workflows/ci.yml)。

---

## 开源协议与致谢 / License & Credits

- 本项目采用 **GNU Lesser General Public License v3.0 (LGPL-3.0)** 开源，详见 [LICENSE](LICENSE)。选用 LGPL-3.0 以保持与内置的 [Hcrab/RTSbuilding](https://github.com/Hcrab/RTSbuilding)（LGPL-3.0）及 GTNH 官方社区协议完全兼容。
- **Credits**：
  - [Hcrab / JerryLunar](https://github.com/Hcrab/RTSbuilding) — 原版 *RTS Building: Build From Above* 模组与俯视建造设计；
  - [GTNewHorizons](https://github.com/GTNewHorizons) — GTNH 2.9.0 整合包、Forge/Mixin/RFB 构建链与开源社区；
  - [Kiwi233/Translation-of-GTNH](https://github.com/Kiwi233/Translation-of-GTNH) — GTNH 中文译名参考标准。
