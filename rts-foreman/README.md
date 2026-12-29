# RTS Foreman

面向 GTNH 2.9.x（Minecraft 1.7.10 / Forge）的 RTS 助手模组（暂定名）。

## 当前状态（2026-12-24 23:50：gtnhrts 内核已并入）

**一个 jar = rtsforeman 新外壳 + 原 gtnhrts 内核（整树并入、包名改成 `com.rtsforeman.legacy`）。**
mods 里只有 `rtsforeman-0.0.3.jar`（24,503,923 B，sha256 `C32F00AC5994B3056BA2A41ADCF825C7B109E62309DFBFA3EC939ADF6624E7E0`）；
gtnhrts 原 jar 仍在备份里、hot/classes 为空。**合并构建成功、已装 mods；未启动游戏实测。**

- 唯一 `@Mod` = `com.rtsforeman.RtsForeman`（modid `rtsforeman`，版本 0.0.3）；它在 preInit/init/postInit 里
  把生命周期转给旧的 `com.rtsforeman.legacy.GtnhRtsMod`（原 gtnhrts 入口，`@Mod` 注解已去掉）。
- `com.rtsforeman.*` = 12-24 写的新外壳：相机视角 `/rtsforeman view`、右键走路+指挥线、HUD 壳、站点账本
  （`ForemanStations` + 精简 `MachineInspector`）、25576 遥测、`/rtsforeman` 命令。
- `com.rtsforeman.legacy.*` = **gtnhrts 3a9d404 的整棵树**（1676 java，按 regex 改包名；**1675/1676 与源逐字节一致**，
  只有 `GtnhRtsMod.java` 去掉 `@Mod`）：合成树/仿真、生产队列/执行、craftorder、workflow、建造/维护/电力/
  农业/采矿/AI、25575 API、原 gtnhrts 的 G 俯视与界面……都回来了（12-24 的状态，含已知 bug）。
- 内建依赖：`dependencies.gradle` = gtnhrts 的依赖表（GT5U/AE2/NEI/…）+ MUI2 2.3.99（给 rtsforeman 自己的 UI host）；
  `libs/sqlite-jdbc-3.46.1.3.jar` 嵌进 jar；`build.gradle.kts` 带 uiCore/uiKit sourceSets、excludes、manifest
  `MixinConfigs=mixins.rtsforeman.json,mixins.gtnhrts.json,mixins.rtsbuilding_gtnh_early.json`。
- 合并来源/白名单改动/对拍结果/行为差异/照搬的已知怪逻辑：见 [docs/merge-provenance.md](docs/merge-provenance.md)。

### 合并后已知待验/差异

- **两套相机**：gtnhrts 旧 G 俯视 + rtsforeman `/rtsforeman view`（默认关）都在；输入是否互抢待实机。
- **两套站点**：gtnhrts `StationRegistry` 自动扫描（回来了）与 rtsforeman 账本各自独立，不注入不拦截。
- 25575 API 与 8787 网页控制台恢复；25576 遥测仍是 rtsforeman 自有字段（无 gtnhrts taskReport/queue 等）。
- legacy 代码里按旧 modid 查容器（帮助/知识库版本文字）会显示 `unknown`（null 已处理，不崩）。
- `src/test`、`src/minecraftTest`、`docs/`、`autobuild-web/` 未搬（留在 `.work/gtnhrts-src`）；`gradlew build -x test`。
- 已知「写错/怪」逻辑**照搬未修**（W6 take 口径、craftGoal 重试差额、fluidConflict、AutoInputGuard drain 等）——
  清单在 docs/merge-provenance.md。
## 遥测（127.0.0.1:25576）

| 路径 | 内容 |
| --- | --- |
| `/` | 遥测面板（单文件 HTML，由模组提供） |
| `/rtsforeman/v1/health` | 存活 / 版本 |
| `/rtsforeman/v1/snapshot` | 完整快照 JSON |
| `/rtsforeman/v1/status` | 同 snapshot（别名） |
| `/rtsforeman/v1/map/tiles?layer=day` | JourneyMap 区域瓦片列表 |
| `/rtsforeman/v1/map/tile?dim=0&layer=day&rx=0&rz=0` | JourneyMap 区域 PNG 瓦片 |

快照（schema 1）顶层：`schema, modVersion, generatedAt, inWorld, player{name,x,y,z,yaw,pitch,dim,dimName,health,food},
stations[], counts{stations}, rtsBridge{ledgerStations,ledgerStationsAllDimensions,registryStations,activeStations,
lastSyncAttemptAt,lastSyncAt,lastSyncError}`。`stations[]` 每项：`dim, online, type, machineId, name, tier, metaTileId,
configuredCircuit, heatCapacity, insideCleanroom, underpowered, updatedAt, binding, boundAt, rtsRegistered, rtsActive,
inStorageContents, pos[3], inputBuses[], outputBuses[], inputHatches[], outputHatches[]`。
只读，无写操作。

## 站点地图底图

`JourneyMapStore` 直接读取 `journeymap/data/sp/<存档>/DIM<dim>/<layer>/<rx>,<rz>.png`
（512×512 方块/瓦片），页面用 Canvas 铺底图 + 叠玩家/站点标记。支持 day/night/topo 图层下拉。

## 构建

```powershell
$env:JAVA_HOME = '<JDK 25 的路径>'
.\gradlew.bat build --no-daemon -Porg.gradle.java.installations.paths=<JDK25 路径>,<JDK17 路径>
```

- Gradle daemon 用 JDK 25（`gradle/gradle-daemon-jvm.properties`）；编译 toolchain 用 17
  （`forceToolchainVersion = 17`，`enableModernJavaSyntax = modern`）。
- `dependencies.gradle`：`compileOnly` GT5U 5.09.54.265-dev + Applied-Energistics-2-Unofficial rv3-beta-1095-GTNH-dev
  + ModularUI2 2.3.99-1.7.10（加 AE2 是因为 GT5U 的 `RecipeMap` 引用 `appeng.api.crafting.ICraftingIconProvider`，
  javac 读 `MTEBasicMachine/MTEMultiBlockBase` 签名需要它）。
- 产物：`build/libs/rtsforeman-<version>.jar`。

## 热部署（开发用）

开发实例的 JBR 25 + HotSwapAgent + UniMixins Mixin 热交换与 Gradle 热输出工具见
[`tools/hot-deploy/README.md`](tools/hot-deploy/README.md)。**注意**：实例 `instance.cfg` 的 JvmArgs 通过 HSA
`extraClasspath` 指向 `.work/hot-deploy/hot/classes`；2026-12-24 移除 gtnhrts 后该目录已清空（3572 个旧 class
在 `.work/backup/2026-12-24-remove-gtnhrts-before/hot-classes-removed/`）。新增类 / mixin 配置改动需重启。

## 迁移背景 / 备注

- 本仓库独立、不是 gtnhrts 的 fork。2026-12-24 起目标改为**逐步用 rtsforeman 取代 gtnhrts**：
  P0 基线+冻结 → P1a 自有世界模型+gtnhrts 适配桥 → **M1（22:25）精简自立并移除 gtnhrts jar**；
  之后：P1b 全量识别（高保真 GT/仓室/欠电/炉温/超净间/匠魂/RCl/抽屉/AE2/数字箱…）→ P1c 自有库存读取
  （`StockStore`：开箱采样/HoloInventory/抽屉/AE2）→ P3 配方+合成树+仿真 → P4 执行引擎 → P5 工单/工作流
  → P6 HTTP API+web 控制台+UI → P7 建造等 → P8 清理。
- 详细记录在仓库外 `.work/briefs/`：`2026-12-24-remove-gtnhrts-m1-report.md`（本轮）、
  `2026-12-24-replace-gtnhrts-roadmap.md`、`2026-12-24-replace-gtnhrts-p0-p1-lineplan.md`、
  `2026-12-24-replace-gtnhrts-tracker.md`、`2026-12-24-replace-p1a-report.md`、`2026-12-24-replace-p1a-gapscan.md`。
- 旧 `HANDOFF.md`（v0.0.3 交接）写于依赖 gtnhrts 时期，仅作历史参考；以本 README 为准。
