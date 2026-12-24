# P029 · 世界快照、区块与方块/实体查询 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `f3c90d6`**（包分支 `330d6cf`/`bd9c3bc`/`8509658`；2026-12-24 20:29 总控复核合入；独立 ASCII 镜像 `compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 1m14s，**367 PASSED / 0 FAILED** = 纯测试341（既有314+P01727，rtsPureTest UP-TO-DATE无回归）+ r2Test26（原3 + P029新增23：Contract5/Bounds6/Revision3/Entity5/Collision4），7个r2Test套件全绿；生产27文件+8测试/fake与交接一致，未实机）
- 分支 / worktree：`pkg/P029-world-snapshot` @ `.agents/worktrees/P029-world-snapshot`（从 `rewrite-v2@5136db5` 独立拉出）
- 最后更新：2026-12-24 20:25（Asia/Hong_Kong）
- 执行者：杏仁（dsh-l2nba）
- 前置：P003（`api.world`）与 P010（诊断）已合入；`5136db5` 亦含 P013 testkit 等已验基线。本包未改任何既有文件。
- 提交：`330d6cf feat(r2-world): add immutable world snapshot, revision and queries`（27 个生产文件）；`bd9c3bc test(r2-world): cover loaded state, bounds, entities and collisions`（5 测试类 + 3 fakes）；本交接与 README 随 docs 提交。
- 实际写集：仅新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/world/**` 27 文件与 `src/test/java/com/gtnhrts/rts/automation/world/**` 8 文件，另加本交接/总览。未改 `rtsApi`、build/CI、旧源码/旧测试、其它 automation 包、`main`、`VERSION`、`package.ps1`、语言/配置。

## 已完成

### 生产（`com.gtnhrts.rts.automation.world`，27 文件）

- **值对象/端口**：`Box`（有限、min<=max）、`RawBlock`、`RawPlayer`、`RawTile`、`RawEntity`、`EntityOccupancy`、`TileEntityIdentity`、`BlockCollision`、`MachineObservation`、`WorldQueryPolicy`、`WorldChangeSink`、`MachineClassifier`、`WorldEntityQuery`、`WorldTileEntityQuery`、`WorldCollisionQuery`、`WorldReadSource`、`BlockStateKeys`。
  - 全部纯值只含 JDK/API 值；集合防御复制不可变；`RawPlayer.facing` 仅水平四向、`openWindowId>=0`；`MachineObservation(machineId,tier,formed,maintenanceDue,powered)` 三态为 `api.world.TriState`，`tier>=0`；`BlockCollision loaded=false` 强制两盒空。
  - `WorldQueryPolicy(maxRadius,maxBlocks,maxEntities,maxTiles)` 四值必须 `>0`，`standard()=16/40000/512/1024`。
  - `WorldReadSource` 的固定只读方法：`worldIdentity/dimension/chunkLoaded/readPlayer/readBlock/readTiles/readEntities`；另增 **两个包内部默认钩子** `collisionBoxes(x,y,z)`、`selectionBoxes(x,y,z)`（缺省空），仅由 `WorldCollisionQueryImpl` 对已加载且 `readBlock` 成功的格调用；`ForgeWorldReadSource` 覆写返回真实 MC AABB，fakes 覆写测试（见偏离 1）。
  - `MachineClassifier.classify(RawBlock block, RawTile tile, long tick) -> Optional<MachineObservation>`：供 P054 实现/注册；空=不命中，不猜 `machineId/tier/三态`。
- **世界修订**：`WorldRevisionTracker implements WorldChangeSink`：会话内初值0；`observe(identity,dimension,fingerprint,tick)` 首次有效观察→1；同身份+维度+指纹幂等返回旧值；任一变化→`+1`；`invalidate(reason,tick)`/`onWorldChanged` 每次显式 `+1`；切回旧世界仍继续递增、不持久化/不回退；溢出抛 `IllegalStateException`；非法空串/负 tick 抛 `IllegalArgumentException` 且不改状态。
- **诊断**：`WorldSnapshotDiagnostics` 只发 `RTS-INT-007`，`DiagnosticEvent(seq=0,atMs=0,moduleId="automation.world",operationId="world.snapshot",sessionId="world")`，`fields` 严格四键 `reason/dimension/count/radius`（无精确坐标/方块/玩家数据）；`reason` 仅 `no-world/no-player/unloaded-chunk/block-read-failed/classifier-failed`；部分观察 WARN、无世界/无玩家 ERROR；sink 抛异常被吞。
- **组装核心**：`WorldSnapshotAssembler.snapshot(source,scope,policy,classifiers,tracker,tick)` 不引用任何 MC 类型。
  - 先验证 policy/scope：维度不符、半径超 `maxRadius`、体积超 `maxBlocks`→`IllegalArgumentException`，零 block/tile/entity 读取、无诊断、修订不变。范围 `x,z∈[cx−r,cx+r]`、`y∈[max(0,cy−r),min(255,cy+r)]`，全部 `long` 防溢出；块按 `(x,y,z)` 字典序（x 外层、y 中层、z 内层），数量=体积。
  - 世界身份缺失→`RTS-INT-007 no-world` ERROR 后抛 `IllegalStateException`；玩家缺失→`no-player` ERROR 后抛；均发生在块读取前、修订不前进。`worldIdentity` 调用一次、`readPlayer` 一次。
  - 每格先 `chunkLoaded(x>>4,z>>4)`；未加载→不调用 `readBlock`，输出 `BlockView(pos,"","",loaded=false,全false,{"rts:unloaded"},Observation(tick,rev,"world.unloaded",UNKNOWN))`。已加载才 `readBlock`；null/任意 Throwable→仅该格 `rts:read-failed` 占位（`loaded=false`、`Observation("world.read-failed",UNKNOWN)`），其它格继续。`chunkLoaded` 抛异常按失败格计。加载成功按 RawBlock 原样携带 flags/tags，`air=true` 时确保 tags 含 `rts:air`。
  - 观察：全部格加载成功且无分类器失败→整体 `world.live`/`OBSERVED`（永不产 CONFIRMED）；任一未加载/块失败/分类器失败→`world.partial`/`UNKNOWN`。加载成功的正常格及所有 `MachineView` 使用整体 Observation；未加载/失败格用各自占位 Observation。`WorldSnapshot.tick==observation.observedAtTick`、`revision==observation.worldRevision==tracker.current()`。
  - `readTiles(scope)` 结果再按范围+已加载区块过滤（不加载区块、不读库存内容），稳定排序 `(x,y,z,typeId,blockId,inventoryLike)`；过滤后数量超 `policy.maxTiles`→`IllegalArgumentException`（不截断、不产快照、不更新修订）。
  - 对每个已加载且有成功 RawBlock 的 RawTile，按注册顺序调用 classifier；首个 `Optional.of` 终止；`Optional.empty` 继续下一个；抛任意异常或返回 null→仅略过该 TE、该 TE 计一次 `classifier-failed` 诊断（count=1）并终止该 TE 的其余分类器，其它 TE 继续。观察 `partial`（整体 UNKNOWN）。三态/机型不在本包推导。
  - 指纹=SHA-256 hex，规范串含 worldIdentity、dimension、全部格 `(loaded,blockId,stateKey)`、排序后 tiles `(pos,typeId,inventoryLike)`、排序后机器 `(pos,machineId,tier,formed,maintenanceDue,powered)`；**不含玩家、实体、tick**。玩家/实体变化只更新字段不增修订；内容一致重复调用返回同修订。诊断不参与指纹。
  - 实现无缓存/无静态可变/无线程/无墙钟/无文件/无实体读取（snapshot 不调 `readEntities`）。`readTiles` 抛异常原样上报（非本包单格隔离范围）。
- **查询实现（主线程现读，不缓存、不强制加载）**
  - `WorldQueryImpl`：`snapshot(scope)` 委托 assembler；`revision()`=tracker.current()。主构造 `(source,tracker,policy,List<MachineClassifier>,DiagnosticSink,LongSupplier tickSource)`；便利重载省略 classifier 或 tick（零 tick）。`tickSource.getAsLong()` 为调用方注入 tick，负值 `IllegalArgumentException` 在读前。
  - `WorldEntityQueryImpl`：构造 `(source,tracker,policy,[classifiers,]sink)`；`entitiesIn(scope,tick)` 先 bounds/负 tick 检查、worldIdentity 缺失发 `no-world` 后抛 ISE；`readEntities(scope)` 后仅保留 anchor 同维度、anchor 在三维 scope 内且所在区块 `chunkLoaded=true` 的项；转 `EntityOccupancy(anchor,box,typeId,player)`，稳定排序 `(dimension,anchor.x,y,z,typeId,player)`（同键保持源顺序）；数量>maxEntities→`IllegalArgumentException` 不截断。`tick` 仅校验非负不缓存。
  - `WorldTileEntityQueryImpl`：`tilesIn(scope,tick)` 同样校验/缺世界抛 ISE；`readTiles` 后过滤已加载+在范围，转 `TileEntityIdentity(pos,blockId,typeId,inventoryLike)`，稳定排序 `(x,y,z,typeId,blockId,inventoryLike)`；数量>maxTiles→`IllegalArgumentException`；不读方块/库存/不调分类器。
  - `WorldCollisionQueryImpl`：`collisionsIn(scope,tick)` 按与快照相同顺序遍历全部 scope 格；未加载→`BlockCollision(pos,false,[],[])` 且零读取；已加载先 `readBlock` 成功才取 `collisionBoxes/selectionBoxes`，任一抛/null→该格 `loaded=false`、空盒、计失败；结束后若失败数>0 发一条 `block-read-failed` count=N WARN。盒为绝对坐标原始值，保留多碰撞箱（半砖/楼梯/围栏/门/水等由 Forge 分类器/read hooks 提供）；实心/空/多 AABB 不合并。结果不可变按位置序。不读 TileEntity/Entity。
- **MC 适配（仅 `ForgeWorldReadSource` 与 `WorldBlockClassifier` 引用 MC；纯值/assembler/查询 impl 零 MC import）**
  - `ForgeWorldReadSource` 不保存 `World/EntityPlayer`，每次 `Minecraft.getMinecraft().theWorld/thePlayer` 现取；`worldIdentity=Optional.of(worldName+"|"+dimension+"|"+identityHashCode(world))`；`chunkLoaded` 只用 `world.getChunkProvider().chunkExists(cx,cz)`（不取 chunk、不生成/加载）；`dimension=world.provider.dimensionId`。
  - `readPlayer`：eye/feet 均绝对坐标（feet.y 取 boundingBox.minY 向下取整，eye.y=posY+eyeHeight 向下取整）、facing 由 rotationYaw 映射四向（默认 SOUTH）、onGround、canFly=`capabilities.allowFlying`、openWindowId=当前非 `inventoryContainer` 且 `windowId>0` 的打开容器号否则0；不读背包/光标/名称。
  - `readBlock`→`WorldBlockClassifier.classify`：`blockId=Block.blockRegistry.getNameForObject`（空时 `legacy:<numeric>`），`stateKey="m"+world.getBlockMetadata`；`passable`=真实碰撞箱空；`standable`=任一碰撞箱相对顶面 `(0,1.0]` 的保守提示；`blocksSight`=`isOpaqueCube()` 或整格碰撞且 `getLightOpacity()>0`；`canBreak`=非空气/非液体且 `getBlockHardness>=0`；`canPlace`=空气或 `isReplaceable`；`air/liquid/door/slab/stairs/fence/replaceable` tags 按 Block/Material/类型；全部属性读取单独 try/catch 保守回退。`getLightOpacity`/`isReplaceable` 等 MC 映射仅在自动化 MC 源集，未在纯源集引用。
  - `collisionBoxes`：用 `addCollisionBoxesToList` 对扩大 1e-4 的整格 mask 收集真实多 AABB，空则回退 `getCollisionBoundingBoxFromPool`；`selectionBoxes` 用 `getSelectedBoundingBoxFromPool`。返回 `List<Box>` 绝对坐标；异常返回空（`WorldCollisionQueryImpl` 对 `readBlock` 失败仍标未知）。
  - `readTiles`：快照遍历 `world.loadedTileEntityList`，按 x/y/z→BlockPos、`blockId`、`typeId= tile.getClass().getName()`、`inventoryLike= tile instanceof IInventory`；只读这些身份字段，不读槽位/内容；单 TE 异常跳过。`readEntities`：遍历 `world.loadedEntityList`，只读 `boundingBox/pos/class`；`typeId` 普通实体=类名、玩家=`"minecraft:player"`；`player` 标志；不返回实体 id/名称/装备/背包；无 AABB/异常跳过该实体。均按 scope 与已加载区块过滤。

### 测试（`src/test/java/com/gtnhrts/rts/automation/world`，5 类 + fakes 3）

- `WorldSnapshotContractTest`（5）：已加载空气显式 `rts:air` 非未知、整体/逐格观察、玩家字段映射、不可变；实心 flags/stateKey 原样；缺失世界/玩家→ERROR 007+ISE+修订不动+零块读取；诊断字段仅四键不含身份/坐标；值对象非法输入/复制/不可变。
- `WorldSnapshotBoundsTest`（6）：inclusive scope、y 裁剪 0..255、100/18 格 `(x,y,z)` 顺序；超体积/超半径/维度不符在读取前 IAE 修订不变且 radius0 仍可；跨未加载区块 27 格=12 已加载+15 显式 unloaded、未加载格零 `readBlock`、整体 partial/UNKNOWN、unloaded-chunk count15、重复稳定；单格读失败只影响该格并恢复后修订+1；分类器异常只跳过该 TE、整体 partial、一条 diagnostic、清除后恢复 live；maxTiles 超限 IAE 不截断。
- `WorldRevisionTest`（3）：tracker 首次/幂等/指纹/维度/身份/切回/失效/onWorldChanged/非法参数；玩家/实体移动不改修订但字段现读、块/元数据/tile/machine 改变递增、显式 invalidate 后稳定、共享 tracker；切维/换世界再返回单调递增不复用。
- `WorldEntityQueryTest`（5）：实体仅已加载、范围内、同维；稳定排序 anchor/typeId/player；player 标志、无实体 id/名称/不读块/不可变/无缓存/负 tick 与维度异常；tile 查询已加载排序、inventoryLike 保留、无块/库存读取、无缓存；仅已加载 tile 被分类；缺世界两查询 007 前零读取；实体/方块数量超策略 IAE 不截断。
- `WorldCollisionQueryTest`（4）：27 格全部输出、未加载格零读取空盒、已加载盒原样；半砖/楼梯/围栏/门/水盒向量、多盒保留、不可变、非法 tick/维度；读失败→未知空盒+一条 007 count1+下次恢复；缺世界零读取。
- fakes：`FakeWorldReadSource`（内存块/失败注入/chunk 集合/碰撞选择盒/实体/计数与读取位置）、`FakeMachineClassifier`（位置映射、异常注入、调用/ tick 记录）、`RecordingSink`。仅测试源集，不进产物、不依赖 P013。

## 验证证据（命令 + 结果）

> 无头；TEMP 纯 ASCII 构建镜像 `p029-build-ascii` + ASCII `GRADLE_USER_HOME`，daemon JDK25、编译/测试工具链 JDK17。未启动客户端、未实机、未打包/安装、未改 `VERSION`。

| 验证 | 命令 | 结果 |
|---|---|---|
| P029 定向无头合同测试 | `gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.world.*" --console=plain` | 最终代码整树运行中执行；P029 五类 **23/23 PASSED / 0 FAILED**：Contract 5、Bounds 6、Revision 3、Entity 5、Collision 4。 |
| 自动化编译 + 全树门禁（最终代码） | `gradlew.bat compileRtsAutomationJava r2Check --console=plain` | `> Task :compileRtsAutomationJava` 执行；`BUILD SUCCESSFUL in 25s`；JUnit XML：`rtsPureTest` **63 classes / 241 tests / 0 failures / 0 errors / 0 skipped**（基线不变），`r2Test` **7 classes / 26 tests / 0 failures / 0 errors / 0 skipped**（基线 3 + P029 23）；合计 **267 PASSED / 0 FAILED**。 |
| 产物 | 检查 `build/classes/java/rtsAutomation/.../automation/world` | 30 个 `.class`（27 顶层 + 嵌套值/内部类）；测试类5个均产生 JUnit XML。 |
| 静态边界 | 逐文件清单、import/模式扫描 | 生产 27 + 测试/fakes 8 与 §3 名单逐项一致；纯值/assembler/查询实现零 `net.minecraft/cpw/forge` import；MC import 仅 `ForgeWorldReadSource`、`WorldBlockClassifier`；无旧 `com.gtnhrts.*`/R2 ui/architect/addons/forge import；生产 Java 全 ASCII；无 Gson/网络/线程/文件/系统输出；`git diff --cached --check` 通过。 |
| 实机 | — | **未实机**。`ForgeWorldReadSource`/`WorldBlockClassifier` 只经 `compileRtsAutomationJava` 编译验证；无头测试只用 fake read source，不能证明真实客户端读取/flags/AABB。实机步骤见下，未把测试写成实机通过。 |

## 偏离 / 裁量 / 回执

```text
P029 完成回执
- 结论：DONE_WITH_CAVEAT（实现/无头合同测试/整树门禁通过，待总控复核合入）
- 写集：27 个 automation.world 生产文件 + 5 个 src/test 测试类 + 3 个 fakes = 35 个新增源码；另加本交接/README；无越界/无既有文件修改
- 测试：P029 r2Test 23/23；整树 r2Check BUILD SUCCESSFUL 25s，纯测试 241/0（63类）、r2Test 26/0（7类），合计267/0
- 实机：未做（MC 适配仅编译；纯无头 fake 测试不冒充实机）
- 偏离/裁量：
  1) WorldReadSource 表列七方法外增加两个 default 只读钩子 collisionBoxes/selectionBoxes，使 WorldCollisionQueryImpl 不接触 MC 也能取得真实多 AABB；ForgeWorldReadSource 实现真实读取，fakes 提供测试盒。AABB 原始不合并；addCollisionBoxesToList 以扩大 mask 收集并用 getCollisionBoundingBoxFromPool 兜底。
  2) WorldQuery.snapshot(ViewScope) 接口无 tick 参数而 §5 要求调用方注入 tick：WorldQueryImpl 主构造增加 LongSupplier tickSource（便利重载默认零 tick）；P014 装配时提供当前世界 tick 即可（例如 world.getTotalWorldTime() 的 supplier）。四实现均提供共享 tracker/classifiers 兼容构造与精简构造；Entity/Tile query 的 tick 只校验非负。
  3) 指纹的具体规范串由本包自定（length-prefixed SHA-256，覆盖文档列出的 blocks/tiles/machines 字段，不含玩家/实体/tick），未另立公开 API；同状态同修订、变化才 +1 的合同已测。整体 Observation 用 world.partial/UNKNOWN 时，部分快照中加载成功的格与机器也携带整体 Observation（保守标 UNKNOWN），未加载/失败格分别用 world.unloaded/world.read-failed Observation；分区字段与 tags 按 §5。
  4) 诊断聚合：unloaded-chunk/block-read-failed 每次 snapshot 各一条含 count；classifier-failed 按“该 TE +1 条”每异常一条 count=1。无世界/无玩家 ERROR，其余 WARN。Collision query 仅对已加载但读失败格发 block-read-failed；未加载格由 loaded=false 显式表达，不发诊断。实体稳定排序同键保持 readEntities 返回顺序（不再加入未约定 tie-break）。
  5) Forge 适配映射：实体 typeId 用类名（玩家固定 "minecraft:player"），TE typeId 用类名，inventoryLike= instanceof IInventory；worldIdentity 含世界名|维|world identityHash；canFly=allowFlying；blockId fallback legacy:<id>。这些为内部只读表示，不承诺跨版模组稳定 id 命名；P054/P031 只应消费结构字段。Forge 真实运行时行为未验证，若实机发现某 MC 映射/模组 AABB 异常应按 04 K10 记实机问题再修订，不在纯包绕世界。
  6) 策略超限：构造仅接受四值全 >0（文档未给硬上限，未自造魔法上限）；调用时 radius/volume/maxTiles/maxEntities 超注入策略→IllegalArgumentException 不截断。maxBlocks 体积校验在任何读取前；maxTiles 在读取/过滤后、观察/修订前判定；maxEntities 在查询过滤后判定。
- 未解决：无契约缺口/阻塞。P014/P054 接入真实客户端尚未做；P054 需实现 MachineClassifier(RawBlock,RawTile,tick)、P031 用 WorldTileEntityQuery/WorldQuery、P039/P040 用快照/WorldCollisionQuery/WorldEntityQuery。
- 给后继接口：WorldQueryImpl；WorldEntityQueryImpl/WorldTileEntityQueryImpl/WorldCollisionQueryImpl；WorldSnapshotAssembler；WorldRevisionTracker；WorldSnapshotDiagnostics(RTS-INT-007 fields reason/dimension/count/radius)；RawBlock/RawTile/RawEntity/Box/RawPlayer；MachineClassifier/MachineObservation；Box/BlockCollision/EntityOccupancy/TileEntityIdentity；WorldQueryPolicy.standard()；ForgeWorldReadSource；BlockStateKeys.TAG_*。
```

## 未完成 / 下一步（实机与装配）

- 待总控独立复核并合入 `rewrite-v2`，本包不自行合并/推送。
- **P014/装配**：创建 `WorldRevisionTracker` 与会话级 `ForgeWorldReadSource`；向 `WorldQueryImpl` 提供当前世界 tick 的 `LongSupplier` 与已注册的 `List<MachineClassifier>`（P054 实现）；把 `WorldQuery`、三查询按需注入模块/服务；世界卸载/切维事件可调用 tracker.invalidate 或依赖下次指纹变化；不需要也不应写 `main` 文件由本包完成。所有方法只从客户端主线程调用。
- **真实客户端未实机**，后续 P039/P040/P041 联调步骤（待执行）：进入单人/联机存档 → 在已加载区放置石头/箱子/熔炉/半砖/楼梯/围栏/门/水，跨到未加载区块边缘 → 通过调试命令/测试夹具调用 `WorldQuery.snapshot(scope)` 与三查询，核对 `loaded/passable/standable/blocksSight/canBreak/canPlace/tags`、真实 AABB、TE identity/inventoryLike、实体占据、`world.partial`/`RTS-INT-007`、修订在块变化时 +1 而仅玩家/实体移动不变；记录实例、模组版本、存档、tick/坐标（仅受控诊断）、日志位置；在此之前保持“未实机”。
- 后继 P031 只需 `WorldTileEntityQuery.tilesIn` 的 `TileEntityIdentity.inventoryLike`；P054 的 `MachineClassifierImpl` 应实现 `classify(RawBlock,RawTile,long)` 并注册到装配列表；P040 可直接使用 `WorldCollisionQuery.collisionsIn` 与 `WorldEntityQuery.entitiesIn`（非玩家实体过滤 `player==false`）。
