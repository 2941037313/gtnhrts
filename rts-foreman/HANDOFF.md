# RTS Foreman 交接文档（v0.0.3）

写于 2026-12-22。给“换一台电脑继续开发”用：这里记下现状、环境、怎么构建、哪些是没验证过的、以及坑在哪里。

## 0. 一句话现状

现在只有一个模块：**只读遥测 + 玩家放置站点账本（取代 gtnhrts 自动扫描） + JourneyMap 底图**。
**还没做**：工单、建造、平地、区域、植树、调度。不要把它当成已经能“自动建造”的东西。

- 版本：`0.0.3`（`VERSION`）
- git HEAD：`1b892ef`（`chore` → 遥测 → 玩家放置站点账本），干净工作区
- 本机仓库：`C:\Users\10067\Desktop\rts-foreman`（已含 `.git`，完整历史）
- 依赖的 gtnhrts：`v0.1.14`，参考源码 commit `f5edf04`（2026-12-22 的 main），
  `libs/gtnhrts-0.1.14.jar` 已提交进仓库（compileOnly）。参考源码另见压缩包里的
  `reference/gtnhrts-f5edf04-src.zip`。

## 1. 压缩包里有什么

```
rts-foreman/            ← 完整仓库（含 .git；src / libs / gradle 脚手架 / README / 本文件）
dist/
  rtsforeman-0.0.3.jar        构建好的 mod（≈50 KB，可直接装）
  rtsforeman-0.0.3-sources.jar
reference/
  gtnhrts-f5edf04-src.zip     参考用的 gtnhrts 源码（不参与构建，只读对照）
  gtnhrts-0.1.14.jar          也放一份，方便装进游戏/参考
game/
  PrismLauncher/              GTNH 2.9.3 的 Prism 便携版（含实例、Java 运行时、assets、库、两个存档）
  optional-mods/              之前下载的 NHUtilities / EasyTechnology（未安装，可选）
  GAME-README.txt             → 解压后怎么把游戏跑起来的说明
```

## 2. 上一台机器的环境（供参考）

- **GTNH 2.9.3**（MC 1.7.10 / Forge）Prism 12.0.0 便携版：
  - 启动器：`C:\Users\10067\GTNH\PrismLauncher\prismlauncher.exe`
  - 实例：`C:\Users\10067\GTNH\PrismLauncher\instances\GT_New_Horizons_2.9.3_Java_17-26`
  - 实例 `mods/` 里有 244 个包内 mod + `gtnhrts-0.1.14.jar` + `rtsforeman-0.0.3.jar`
  - 实例的 JavaPath 是 Prism 自带 `java/java-runtime-epsilon/bin/javaw.exe`
- 开发 JDK：
  - Gradle daemon / wrapper 用 **JDK 25**：`C:\Users\10067\.jdks\jdk-25.0.4.1+1`（Temurin 25.0.4.1）
  - 编译 toolchain 用 **JDK 17**：`C:\Users\10067\.jdks\ms-17.0.15`
  - （另装过 Temurin 25 的 zip，解压在 `.jdks` 下，不需要系统级安装）
- 代理：Clash Verge，`http://127.0.0.1:7897`（系统代理 + env 都有设置）

## 3. 在新电脑上构建

前置：JDK 25（跑 Gradle daemon）、JDK 17（编译）、可访问 GTNH Maven / GitHub 的网络。
GTNH Maven 需要能访问 `https://nexus.gtnewhorizons.com/repository/public/` 和 Mojang 元数据等。

```powershell
# 在 rts-foreman 目录
$env:JAVA_HOME = '<JDK 25 路径>'
.\gradlew.bat build --no-daemon `
  -Porg.gradle.java.installations.paths=<JDK25 路径>,<JDK17 路径>
```

- 第一次会下载 Gradle 9.7.1（wrapper）、Minecraft/Forge/MCP 映射、Mixin 等，耗时几分钟，
  产物在 `build/libs/rtsforeman-0.0.3.jar`（另有 `-sources.jar`、`-dev.jar`，别装 dev）。
- 网络与代理：Gradle 的 JVM 不自动继承系统代理；本机是显式添加的
  （如 `-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7897 -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897`）。
  也可以写入 `%USERPROFILE%\.gradle\gradle.properties` 的 `systemProp.http(s).proxyHost/Port`。
- 不需要额外 `chmod +x`；Windows 用 `gradlew.bat`。
- 如果 Gradle 自动下载 toolchain 失败：把自己装的 JDK 25 / 17 路径通过上面的
  `-Porg.gradle.java.installations.paths=...` 指给它（本机就是这么用的）。
- `gradle.properties` 关键项：`enableModernJavaSyntax = modern`、`forceToolchainVersion = 17`、
  `usesMixins = true`、`mixinsPackage = mixin`、`disableSpotless = true`、`disableCheckstyle = true`、
  `org.gradle.configuration-cache = false`。

产物装回 GTNH：

1. 确认 GTNH 实例的 `.minecraft/mods/` 里有 `gtnhrts-0.1.14.jar`（必需，硬依赖 `required-after:gtnhrts`）。
2. 把 `rtsforeman-0.0.3.jar` 放进去；**只留一个 rtsforeman jar**（不能同时有 0.0.2 和 0.0.3）。
3. 重启游戏，进入世界；浏览器开 `http://127.0.0.1:25576/`。

## 4. 代码结构（都在 `src/main/java/com/rtsforeman/`）

| 文件 | 作用 |
| --- | --- |
| `RtsForeman.java` / `ClientProxy.java` / `CommonProxy.java` | 模组入口；`preInit` 里注册 Forge 事件、读配置、启动 HTTP；`@Mod dependencies = "required-after:gtnhrts"` |
| `telemetry/TelemetryConfig.java` | `config/rtsforeman.cfg`：`telemetry.enabled / port / snapshotIntervalMs` |
| `telemetry/TelemetryServer.java` | JDK 自带 `HttpServer`，只绑 `127.0.0.1`；`/`、`/rtsforeman/v1/health`、`/snapshot`、`/status`、`/map/tiles`、`/map/tile` |
| `telemetry/TelemetrySampler.java` | 在客户端线程用 gtnhrts public getter 组装 JSON 快照（volatile 保存） |
| `telemetry/JourneyMapStore.java` | 只读读取 JourneyMap 5.2 的 512×512 区域 PNG；解析 DIM 目录 / 图层 / 瓦片 |
| `mixin/MixinTaskManager.java` | 注入 gtnhrts `TaskManager.onClientTick` 的 TAIL：先 `ForemanStations.onClientTick()` 再 `TelemetrySampler.onGtnhrtsTick()`（只观察） |
| `mixin/MixinStationRegistry.java` | 拦掉 gtnhrts 自动扫描：`scanAroundPlayer`→返回账本数量；`createIncrementalScanTask`→null；`refreshSyncedMachines`/`refreshController`→cancel；`hasRecentStationScan`→true |
| `mixin/StationRegistryAccess.java` | Mixin interface：`@Accessor` 拿 `allDiscoveredStations` / `stations` map；`@Invoker` 调 private `classifyTileEntity` |
| `scan/ForemanStations.java` | 站点账本：事件入队、延迟 inspect、每秒校验已加载区块、删不存在、JSON 持久化、注入/清理 gtnhrts 的站点 map、给遥测提供快照 |
| `scan/StationEvents.java` | `@SubscribeEvent` 的 `BlockEvent.PlaceEvent` / `MultiPlaceEvent` / `BreakEvent` |
| `src/main/resources/assets/rtsforeman/telemetry.html` | 单文件遥测面板（暗色；每秒 fetch snapshot；Canvas 画 JourneyMap 瓦片 + 站点标记） |
| `src/main/resources/mixins.rtsforeman.json` | Mixin 配置（`client` 列表里 4 个类；`refmap`: `mixins.rtsforeman.refmap.json`） |

`libs/gtnhrts-0.1.14.jar`：只做 compileOnly 编译依赖，不打进 rtsforeman jar。
`libs/README.md` 记了版本与 SHA256。

## 5. 关键行为（已写，未充分实测）

### 5.1 账本（替掉自动扫描）

- PlaceEvent 到达后延迟 ~3 tick，用 `GtMachineInspector.inspectTileEntity(world, te, pos)`（public）
  或 `@Invoker classifyTileEntity` 判断；只收 `GT_SINGLEBLOCK` / `GT_MULTIBLOCK` / `STORAGE`。
  其它站点类型（工作台、熔炉之类）目前忽略。
- `WorldStation` 每次重新 inspect 得到（含全新 `inputBuses` / `outputBuses` / `inputHatches` / `outputHatches`），
  把结果写入 `Entry`（持久化字段）。多方块在快照里就是一台机器，带 4 个坐标数组。
- 每 20 tick 校验当前维度账本里已加载区块的条目；`inspectAt == null` → 删除；
  区块未加载 → 保留记录。
- 持久化：`<mcDataDir>/config/rtsforeman/stations-<worldKey>.json`。
  `worldKey` 来自 gtnhrts 的 `StorageCacheStore.resolveCurrentWorldKey(mc)`（`sp_…` / `mp_…`）。
- 每秒把 live WorldStation 放回 gtnhrts 的 map：`allDiscoveredStations.put(pos, ws)`；
  `StorageAccessConfig.get().isPublicStationPermitted(ws, feet)` 为真才放 `stations` map。
  并用 `StorageAccessConfig.get().ensureLoadedFor(worldKey, dim)` 每次确保读到了访问配置
  （因为我们禁了它的扫描，它本应在扫描里加载）。
- `BreakEvent` 直接删除条目。

### 5.2 遥测 endpoints

- `GET /rtsforeman/v1/snapshot` JSON 顶层：`schema`(1)、`modVersion`、`generatedAt`、`inWorld`、
  `player{name,x,y,z,yaw,pitch,dim,dimName,health,food}`、`autoActive`、`runningQueue`、
  `hasRecoverableJob`、`taskReport{state,task,step,reason,advice,detail}`、`queue[]`、
  `activeJob`（阶段/依赖/投料/缺料/完成状态）、`stations[]`、`counts{stations,queue,projections,demolitions,readableStorage}`、
  `lastNotice`、`recoverySummary`、`storageConfig`。
- `stations[]` 每项（来自账本）：`dim, online, pos[3], type, machineId, name, tier, metaTileId,
  configuredCircuit, heatCapacity, insideCleanroom, underpowered, updatedAt,
  inputBuses[], outputBuses[], inputHatches[], outputHatches[]`（坐标数组的数组）。
- `GET /rtsforeman/v1/map/tiles?layer=day` → `{dim, layer, available, layers[], tiles[{rx,rz,url}]}`；
  tile url = `/rtsforeman/v1/map/tile?dim=0&layer=day&rx=0&rz=0`。
- JourneyMap 文件约定：`<mcDataDir>/journeymap/data/{sp,mp}/<world>/DIM<dim>/<layer>/<rx>,<rz>.png`，
  每张 512×512，像素=方块（世界 x = rx*512+px，z = rz*512+py）。`JourneyMapStore` 目前挑
  “该维度下最近有瓦片更新的 world 目录”。只用 `day/night/topo` 等合法名字的目录。

## 6. 已知风险 / 没做完的地方（重要）

1. **0.0.3 还没在真实游戏进程中验证过**。0.0.2 的遥测在游戏里跑通过（17:15 重启后端口 25576 有数据）。
   0.0.3 是游戏关闭后改的、只做过 `gradlew build` 通过 + 用 mock 数据在浏览器里验证 HTML。
   下次开游戏第一件事：确认 Mixin 全部 apply 成功、账本有文件。
2. **PlaceEvent / BreakEvent 只在单人（整合服同 JVM）能收到**。在真正的多人服务器上客户端收不到
   Forge 的 server-side 放置事件，账本会一直是空的。需要另一个纯客户端方案（比如比较区块变化、
   或手动登记命令 / UI 按钮）。
3. **旧的已放置设备不在账本里**：v0.0.3 之前扫描到的箱子/机器（之前遥测里有 9 个 STORAGE）
   不会被迁移；要重新放一次，或以后加“登记准星处”的入口。目前没有做迁移逻辑。
4. **`scanAroundPlayer` 被整体拦掉，连带储物箱内容自动扫描也停了**：gtnhrts 的箱子库存读取
   （HoloInventory 快照导入、客户端同步储物等）也在这个函数里。现在箱内物品自动读取会变弱；
   打开过箱子仍可能由 gtnhrts 自己的逻辑记录。如果这影响自动取料，可改成“只拦机器注册”，
   保留原扫描的一部分（要仔细看 `StationRegistry.scanAroundPlayer` / `registerScannedTile`）。
5. **对 gtnhrts 内部字段名/API 的强耦合**：`@Accessor("allDiscoveredStations")`、`@Accessor("stations")`、
   `@Invoker("classifyTileEntity")`、被 cancel/redirect 的方法名都是 v0.1.14 的。升级 gtnhrts 必须重测，
   可能要改 Mixin。`mixin` 的 `defaultRequire: 1` 会让找不到注入点时启动失败（有日志可查）。
6. **`hasRecentStationScan` 被强制 true**：让 gtnhrts 不再以为需要扫描，配合上面的取消；如果其他
   gtnhrts 流程依赖它重新扫描，可能行为异常。
7. 遥测里 `counts.readableStorage` 仍来自 `StationRegistry.getReadableStorageCount()`（storageContents map），
   因为扫描停了，它可能长期是 0 / 旧值；`counts.stations` 已改成账本数量。
8. HTML 地图：`MIN_SPAN = 128` 防止只有玩家时放得过大；当时最后一次改页面只验证到“加载了 JM 瓦片”为止，
   最新微调（span）之后的整页截图没有再看。页面不急着改，先放着。
9. JSON 账本不是 SQLite（用户说“缓存或 sqlite”二选一，先用 JSON）。文件写入是 .tmp + rename。
10. 没有单元测试。构建的 `test` 任务是 NO-SOURCE。

## 7. 下次怎么验证（建议按顺序）

1. 启动 GTNH（带 0.0.3 jar），进存档，等几秒；看 `logs/latest.log`：
   - `RTS Foreman initializing`、`Telemetry listening on http://127.0.0.1:25576/`
   - 若有 Mixin 报错/`injection failed` 会在这里；
   - `Registered placed station ...` 在放置机器后出现。
2. `curl http://127.0.0.1:25576/rtsforeman/v1/snapshot`，看 `stations`、`counts.stations`。
   确认旧的 9 个 STORAGE 没了（若账本为空，`stations=[]`）。
3. 在游戏里放一个机器（或箱子/储物桶）→ 再看 snapshot 应出现该坐标；`config/rtsforeman/stations-sp_*.json`
   应被创建。挖掉 → 一秒后应消失；走远（区块卸载）→ 记录保留、`online` false。
4. `curl http://127.0.0.1:25576/rtsforeman/v1/map/tiles?layer=day` 应有 tiles；浏览器打开
   `http://127.0.0.1:25576/` 看底图与站点标记是否对齐（玩家/箱子的坐标应与真实位置一致）。
5. 不要急着测 gtnhrts 的自动合成（箱内库存现在可能读不到）。如果要测，先决定 #4 的取舍。

## 8. 下一步可能的方向（都还没开始）

- 给账本加“准星登记 / 手动登记”入口（处理升级前已放置的设备和多人服务器）。
- 权衡“扫描”取舍：机器账本化 OK，但储物箱的自动内容读取是否保留原逻辑。
- 实现工单（`BUILD_MACHINE` / `LEVEL_AREA` / `PLANT_AREA`）、区域（Zone）、`EnsureCapability` 等。
  这部分只有早期讨论，没写进文档（之前写过草稿又删了）。
- 把 JSON 账本换 SQLite（或保持 JSON）由后续决定。

## 9. 包里的 game/：GTNH 2.9.3 便携游戏环境

`game/PrismLauncher/` 是从上一台机器的 `C:\Users\10067\GTNH\PrismLauncher` 复制的
完整 Prism 12.0.0 便携版（`portable.txt` 在，数据都在本目录内）：

- 实例：`instances/GT_New_Horizons_2.9.3_Java_17-26/`（244 个包内 mod + `gtnhrts-0.1.14.jar` + `rtsforeman-0.0.3.jar`）
- 两个存档：`.minecraft/saves/新的世界`、`新的世界 (1)`（就是开发测试时那两个）
- 自带 Java：`java/java-runtime-epsilon/`（Prism 自动管理的 Java 25 运行时）
- `assets/`、`libraries/`、`versions/` 等运行所需文件都在。

**没打进去的东西（重要）：**

- `accounts.json`：里面有你的 Microsoft 登录 token，**故意没带**。新电脑上打开 Prism 用
  自己的 Microsoft 账号重新登录即可。
- `PrismLauncher/logs/`、`.minecraft/logs/`、`cache/`：运行时日志/缓存，体积大且可能含
  用户名、路径、聊天/服务器信息，没打进去。要排查时在新机器上重新生成即可。
- 最初下载的 `GT_New_Horizons_2.9.3_Java_17-26.zip` 安装包（754 MB）：Prism 实例已经解好，
  不需要再带一份（需要时从 gtnewhorizons.com 下载）。
- `optional-mods/`（NHUtilities、EasyTechnology）在 `game/optional-mods/` 里，没装进 mods。

**到新电脑上：**

1. 把整个 `game` 解压到任意**不带中文/空格**的路径，例如 `D:\GTNH\`（与原路径不同也没关系）。
2. 运行 `PrismLauncher\prismlauncher.exe`。因为 `accounts.json` 没带，重新加 Microsoft 账号。
3. 选中实例 `GT_New_Horizons_2.9.3_Java_17-26`。
4. **Java 路径**：原 `instance.cfg` 里的 `JavaPath` 写着旧机器的绝对路径
   `C:/Users/10067/GTNH/PrismLauncher/java/java-runtime-epsilon/bin/javaw.exe`。
   打包时我已经把副本里的 `instance.cfg` 改成 `OverrideJavaLocation=false` 并清掉了
   `JavaPath`/`JavaVersion` 等缓存字段，让 Prism 使用它自带的 `java/` 目录；如果启动器仍报
   Java 找不到，就在 实例右键 → Settings → Java 里手动选
   `<game>\PrismLauncher\java\java-runtime-epsilon\bin\javaw.exe`（Windows）。
5. 物品/存档数据都在 `.minecraft/saves/`；JourneyMap 数据在 `.minecraft/journeymap/`。

存档里有之前建的箱子、机器等（如果它们是在 0.0.3 之前放置的，就不在站点账本里——见第 6 节）。
