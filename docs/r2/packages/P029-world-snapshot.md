# P029 · 世界快照、区块与方块/实体查询
| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P029 · 世界快照、区块与方块/实体查询 |
| 模块 / 源集 | `automation`：`rtsAutomation`（MC 适配；不依赖 `main`/旧代码、不写 `main`）；测试 `r2Test`（`src/test/java/com/gtnhrts/rts/automation/world/`，不启动客户端） |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-A |
| 顺序 / 前置 | 顺序 29；前置 P003（`api.world`）、P010（诊断）；契约 C03 §2/§5/§7/§8/§9、C01 §3/§6 |
| 后继影响 | P030/P031/P039/P040/P044/P046/P048/P054/P079/P081/P094/P107/P116/P117；本包不写这些包 |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/world/**`；新增 `src/test/java/com/gtnhrts/rts/automation/world/**`；修改：无 |
| 完成后仓库状态 | `WorldQuery` 产出不可变 `WorldSnapshot`；`WorldEntityQuery`/`WorldTileEntityQuery`/`WorldCollisionQuery` 提供只读纯事实；P039/P040/P031/P054/P030 可消费；无 UI/无服务端仍成立 |
| 契约引用 | C03 §2/§5/§7/§8/§9、C01 §3/§6、C07（诊断）、`04` §3（K1–K10）/§4 |
## 1. 四层边界
- **做什么**：实现 `api.world.WorldQuery`；主线程读取实时世界并产出不可变 `WorldSnapshot`（玩家/方块/机器/观察）；维护世界修订（内容指纹+显式失效）；提供包内只读 `WorldEntityQuery`/`WorldTileEntityQuery`/`WorldCollisionQuery` 与 `MachineClassifier` 接缝；处理未加载区块、维度、预算、读取失败与 `RTS-INT-007` 诊断。
- **不做什么**：不实现交互/窗口/点击（P041）、站姿/寻路（P039/P040）、仓储目录/容器分类/权限（P031/P047）、物品/流体身份与显示（P030）、机器能力/配方（P050/P054）；不读容器/背包/库存；不写世界/实体/玩家/文件；不注册 Forge 事件/`@SubscribeEvent`/Mixin（`main`/P014）；不改 `rtsApi`；不做 UI/团队/服务端。
- **以什么形式**：`com.gtnhrts.rts.automation.world` 下 MC 适配类 + 包内只读端口/不可变 record；`WorldSnapshotAssembler` 只依赖 `WorldReadSource` 与纯记录；MC 类型仅在 `ForgeWorldReadSource`/`WorldBlockClassifier` 内，输出不暴露 `World`/`Entity`/`Block`/`TileEntity`。
- **做到什么程度**：`compileRtsAutomationJava` 通过；`WorldSnapshotContractTest` 覆盖快照/加载态/观察/修订/实体/碰撞/失败；P039/P040/P031/P054 可直接消费；真实客户端读取为实机项，按 `04 K10` 记“未实机”与手动步骤，不把无头测试写成实机通过。
## 2. 上下文与接缝（只读）
- 只读：`02` §7/§14、`04` §3–§4、`09` ADR-06/07、`C03` §2/§5/§7/§8/§9、`C01` §3/§6、`C07` §3、`P003`、`P010`、`index/packages.csv` P029 行；不读旧代码/研究。
- **P003/C03**：逐字引用 `WorldSnapshot/BlockView/PlayerView/MachineView/Observation/Confidence/ViewScope/BlockPos/WorldPos/BlockFace/TriState` 与 `WorldQuery`；不重定义、不新增 API 类型；`Confidence` 只用 `api.world.Confidence`；快照不含库存/预留/控制所有权。
- **P010**：经注入 `DiagnosticSink` 只报 C03 `RTS-INT-007`（`reason=no-world|no-player|unloaded-chunk|block-read-failed|classifier-failed`）；字段仅 `reason/dimension/count/radius`，精确坐标不入日志/导出（必要时 `sensitive=true`）；不写文件、不分配 `seq`/`atMs`。
- **P030/P031/P039/P040/P054**：同属 `rtsAutomation`，可 import 本包包内接口（非跨模块 API）；P030 只读快照；P031 用方块+TE 做目录发现；P039/P040 用碰撞箱/实体占据/加载态；P054 注册机器分类器；纯 `autocore.*` 只接收投影后的不可变数据，不 import 本包/MC。
- **P014/main/P013**：世界/区块/维度事件转发是可选的 `WorldChangeSink` 优化，未接时由指纹在下次 `snapshot` 自行发现变化，不写 `main`；P041 确认世界改动后可 `invalidate`；测试自备 `fakes/`，不依赖 P013。
## 3. 精确写集
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/world/
  package-info.java  WorldQueryPolicy.java  WorldQueryImpl.java  WorldReadSource.java
  RawBlock.java  RawPlayer.java  RawTile.java  RawEntity.java  Box.java
  WorldBlockClassifier.java  BlockStateKeys.java  ForgeWorldReadSource.java
  WorldSnapshotAssembler.java  WorldRevisionTracker.java  WorldChangeSink.java  WorldSnapshotDiagnostics.java
  WorldEntityQuery.java  EntityOccupancy.java  WorldEntityQueryImpl.java
  WorldTileEntityQuery.java  TileEntityIdentity.java  WorldTileEntityQueryImpl.java
  WorldCollisionQuery.java  BlockCollision.java  WorldCollisionQueryImpl.java
  MachineClassifier.java  MachineObservation.java
src/test/java/com/gtnhrts/rts/automation/world/
  WorldSnapshotContractTest.java  WorldSnapshotBoundsTest.java  WorldRevisionTest.java
  WorldEntityQueryTest.java  WorldCollisionQueryTest.java
  fakes/{FakeWorldReadSource.java,FakeMachineClassifier.java,RecordingSink.java}
```
- 只新增上列文件；同目录只允许同族小类型；不写 `automation.storage/item/nav/interact/**`、`core/**`、`main/**`、`rtsApi/**`。
- 禁止修改：`build.gradle.kts`、P003/P010/P014 文件、其它源集、旧源码/旧测试、资源、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.rts.automation.world`）
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `WorldQueryPolicy` | `int maxRadius,maxBlocks,maxEntities,maxTiles`；`standard()`=`16/40000/512/1024` | 非正或超限抛 `IllegalArgumentException`；超策略显式报错，不静默截断 |
| `WorldReadSource` | `Optional<String> worldIdentity()`；`int dimension()`；`boolean chunkLoaded(cx,cz)`；`Optional<RawPlayer> readPlayer()`；`RawBlock readBlock(x,y,z)`；`List<RawTile> readTiles(scope)`；`List<RawEntity> readEntities(scope)` | 全部 `@MainThread` 只读；`readBlock` 仅对已加载区块调用；不返回 MC 对象；`worldIdentity` 空=不在世界 |
| `RawBlock/RawPlayer/RawTile/RawEntity` | `RawBlock(blockId,stateKey,passable,standable,blocksSight,canBreak,canPlace,air,tags)`；`RawPlayer(eye,feet,facing,onGround,canFly,openWindowId)`；`RawTile(pos,blockId,typeId,inventoryLike)`；`RawEntity(anchor,box,typeId,player)` | 纯记录；`blockId` 为 `modid:name`，`stateKey="m"+meta`；`facing` 只取水平四向；`openWindowId` 为当前非背包容器窗口号否则 0（仅观察，非确认）；`typeId` 为稳定 TE/实体类型 id |
| `Box` / `EntityOccupancy` / `TileEntityIdentity` / `BlockCollision` | `Box(minX,minY,minZ,maxX,maxY,maxZ)`；`EntityOccupancy(anchor,box,typeId,player)`；`TileEntityIdentity(pos,blockId,typeId,inventoryLike)`；`BlockCollision(pos,loaded,collisionBoxes,selectionBoxes)` | 不可变；`Box` 有限且 `min<=max`；`BlockCollision` 与 scope 体积等长且按位置排序；`loaded=false` 时盒为空，调用方须按 `loaded` 判未知 |
| `WorldEntityQuery`/`WorldTileEntityQuery`/`WorldCollisionQuery` | `entitiesIn(scope,tick)`；`tilesIn(scope,tick)`；`collisionsIn(scope,tick)` | 全 `@MainThread` 只读、现读不缓存；不强制加载/不改世界；`tick` 仅作观察时间 |
| `MachineClassifier` / `MachineObservation` | `Optional<MachineObservation> classify(block,tile,tick)`；`(machineId,tier,formed,maintenanceDue,powered)` | P054 等注册；无分类器/未命中→不产 `MachineView`；不猜 machineId/tier/三态 |
| `WorldRevisionTracker` / `WorldChangeSink` | `current()`；`observe(worldIdentity,dimension,fingerprint,tick)`；`invalidate(reason,tick)`；`onWorldChanged(reason,tick)` | 单调递增（初 0，首次有效快照→1）；同身份+同指纹返回旧值；身份/维度/指纹变化或失效 `+1`；会话内不回退、不持久化 |
| `WorldQueryImpl` 等四个实现 | 注入 `WorldReadSource`、`WorldRevisionTracker`、`WorldQueryPolicy`、`List<MachineClassifier>`、`DiagnosticSink`；共享同一 tracker | 无缓存/静态；`WorldQueryImpl.snapshot` 是唯一产出 `WorldSnapshot` 的入口 |
## 5. 实现规格
- **状态/输入输出**：仅 `WorldRevisionTracker` 持有 `worldIdentity+dimension+fingerprint+revision`；`observe` 在完整读取后比较，首次/身份/维度/指纹变化/`invalidate` 才 `+1`；`ForgeWorldReadSource` 不缓存 `World`/`EntityPlayer`，每次按当前客户端世界读取，空则 `Optional.empty`；新会话新建 tracker。输入=`ViewScope`+`WorldQueryPolicy`+`WorldReadSource`+分类器+tick；输出=不可变 `WorldSnapshot`/三查询结果，全部只读、不写世界/实体/玩家/文件。
- **范围/顺序/指纹**：scope 为 `x,z∈[c-r,c+r]`、`y∈[max(0,cy-r),min(255,cy+r)]` 的裁剪立方，体积 `<=maxBlocks`；`dimension` 不符/`radius<0`/超预算→`IllegalArgumentException`、零读取；`blocks` 按 `(x,y,z)` 且数量=体积（未加载/失败也占位）；`machines` 按 `(x,y,z,machineId)`；`tiles`/`entities`/`collisions` 按位置/`(anchor,typeId,player)` 稳定排序；指纹=SHA-256（JDK `MessageDigest`）覆盖 `worldIdentity|dimension|` 排序后的 `(loaded,blockId,stateKey)`+`(tile pos,typeId,inventoryLike)`+`(machine pos,machineId,tier,三态)`，**不含玩家与实体**（其变化只更新字段/查询，不使世界修订抖动）。
- **观察/错误**：`WorldSnapshot.tick==observation.observedAtTick`（调用方注入 tick，不用墙钟）；`observation.worldRevision==revision`；全部已加载且无失败→`source="world.live"`、`Confidence.OBSERVED`（本包不产 `CONFIRMED`）；任一未加载/失败→`"world.partial"`、`UNKNOWN`、`RTS-INT-007`；未加载位置 `loaded=false,blockId="",tags={rts:unloaded},Observation(...,"world.unloaded",UNKNOWN)`；读取失败 `tags={rts:read-failed}`；空气是 `loaded=true, blockId="minecraft:air"`，不是未知；世界/玩家缺失→`RTS-INT-007` 后抛 `IllegalStateException`，不返回零坐标/空快照、不递增修订，调用方禁止动作；单格异常仅影响该格；分类器异常仅略过该 TE+1 条诊断。
- **字段判定**：`passable`=碰撞箱为空；`standable`=碰撞顶面高度在 `(0,1.0]`（提示，精确用 `WorldCollisionQuery`）；`blocksSight`=`isOpaqueCube()` 或整格碰撞且 `getLightOpacity()>0` 的保守近似（P040 须用射线/碰撞复核，不把 `false` 当必然可看穿）；`canBreak`=已加载、非空气/液体、`hardness>=0`；`canPlace`=已加载且可替换；两者仅能力提示，权限/保护/工具由 P046/P047 判；`tags` 限 `rts:air|liquid|replaceable|door|slab|stairs|fence|unloaded|read-failed`，不写 ore/物品语义。
- **线程/幂等/预算**：`snapshot`/`revision`/三查询/tracker 全部 `@MainThread`；纯算法可后台只读已返回的不可变记录，不得后台触 MC；无后台线程/定时器/异步缓存；同状态重复 `snapshot` 内容相等、修订不变；`observe` 幂等、`invalidate` 单调；单次 `snapshot` O(体积)，默认 16 半径约 3.6 万格仅由调用点显式传入范围后调用，不每 tick 全量扫描；查询每次现读、不强制加载区块（先 `chunkLoaded`）。
## 6. 边界条件表（9 条）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 已加载空气 | `loaded=true, blockId="minecraft:air", stateKey="m0", passable=true, standable=false, blocksSight=false, tags 含 rts:air`；不是未知 | `WorldSnapshotContractTest` |
| 2 | scope 跨未加载区块 | 占位 `loaded=false, blockId="", tags={rts:unloaded}`；不调用 `readBlock`/不强制加载；`world.partial`+`UNKNOWN`+`RTS-INT-007`；不得当空气/空箱 | `WorldSnapshotBoundsTest` |
| 3 | scope 超策略/负半径/维度不符 | `IllegalArgumentException`；零读取、无部分快照、修订不变 | `WorldSnapshotBoundsTest` |
| 4 | 不在世界/玩家为空 | 发 `RTS-INT-007` 后抛 `IllegalStateException`；不返回零坐标/空快照；修订不变；调用方不得动作 | `WorldSnapshotContractTest` |
| 5 | 切换维度/世界身份变化 | 下一有效快照 `revision` 严格大于旧值；新旧不混用；切回仍单调、不回退/复用 | `WorldRevisionTest` |
| 6 | 两次快照间仅玩家/实体移动 | 修订不变；`player` 取当前值；实体每次查询现读；块变化才使指纹变化并 `+1` | `WorldRevisionTest`、`WorldEntityQueryTest` |
| 7 | 单方块读取抛异常 | 该位置 `loaded=false, tags={rts:read-failed}`；其余完整；`partial/UNKNOWN`+`RTS-INT-007`；不崩 tick | `WorldSnapshotBoundsTest` |
| 9 | 未加载区块内 TE/实体；实体重叠 | 不读取/不列出/不产机器与占据，不触发加载；`EntityOccupancy` 给真实 AABB+`player` 标记、稳定排序，不含实体 id/名称 | `WorldSnapshotBoundsTest`、`WorldEntityQueryTest` |
| 10 | 半砖/楼梯/围栏/门/水；分类器异常/未命中；结果被修改 | `WorldCollisionQuery` 返回真实碰撞/选择箱，`loaded=false` 时为空，P039/P040 据此判定；分类器异常仅略过该 TE+1 条诊断，不伪造 `machineId/tier/三态`；结果不可变、修改抛 `UnsupportedOperationException` | `WorldCollisionQueryTest`、`WorldSnapshotContractTest` |
## 7. 施工步骤
1. 核对 P003/P007 落盘 `api.world`/`api.diag` 签名与 C03 §2/§7；不改 API。
2. 写 `Box`/`Raw*`/`WorldQueryPolicy`/`WorldReadSource`/`WorldBlockClassifier`/`ForgeWorldReadSource`（只读当前世界、先查加载、异常隔离）。
3. 写 `WorldRevisionTracker`/`WorldChangeSink`/`WorldSnapshotDiagnostics`/`WorldSnapshotAssembler`/`WorldQueryImpl`；固定排序、占位、指纹与观察语义；再写三查询及实现、`MachineClassifier`/`MachineObservation`（主线程、无强制加载、无 MC 泄漏）。
4. 写 fake 源与 5 个测试类，逐行覆盖 §6 与 C03 §9（1/13/14、加载态、`RTS-INT-007`、不可变、单调修订）；断言未加载格零读取、入参不被修改；跑 §8 命令与静态检查，记录输出并提交 PR，缺口/冲突写回执。
## 8. 验证命令（可复制）
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.world.*" --console=plain
.\gradlew.bat r2Check --console=plain
Select-String -Path (Get-ChildItem src\rtsAutomation\java\com\gtnhrts\rts\automation\world -Filter *.java) -Pattern "com\.gtnhrts\.(?!rts)|com\.gtnhrts\.rts\.(ui|architect|addons|forge)"
```
期望：均 `BUILD SUCCESSFUL`；5 个测试类全通过、0 failed；最后一条无匹配；`rtsPureTest` 不受影响。**实机：未做**；无头测试仅用 fake 源，不启动客户端；真实读取由 P039/P040/P041 实机串联（进入存档→放置箱子/半砖/楼梯/围栏/门/液体/生物→用 P040/P048 输出核对 `loaded/passable/standable/blocksSight`、碰撞箱、实体占据，记录实例/版本/存档/日志到 PR）。
## 9. GitHub 交付
- 分支 `pkg/P029-world-snapshot`（从含 P003/P010 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-world): add immutable world snapshot, revision and queries`、`test(r2-world): cover loaded state, bounds, entities and collisions`；不合并、不 force push。
- PR 标题 `[P029] 世界快照、区块与方块/实体查询`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集；范围/排序/观察/修订规则；与 P003/P010/P030/P031/P039/P040/P054 接缝；未加载不强制加载与失败隔离证据；命令输出；实机未做+步骤；偏离/未解决。
## 10. 红线与回执
- 红线：只写 §3；不改 `rtsApi`/C03、不另建 `WorldSnapshot/Observation/Confidence` 别名；不读未加载区块/不强制加载/不返回零坐标默认快照；不把未加载当空气、不把失败当空；不读库存/预留/NBT/显示名；不点击/开窗/寻路/放置；不注册 Forge 事件/写 `main`/旧代码/UI/团队/服务端；不建线程/静态可变缓存；不写占位选择、不写工期。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令/通过数；实机未做+步骤；偏离/未解决；`NEED_SHARED_CHANGE` 仅当 P003/P010 落盘签名不足或 P014 声称接管但无查询装配位时上报。给后继：P031/P039/P040 只读 `WorldQuery` 与三查询并按 `loaded` 判未知；P030 只读快照；修订仅在内容/身份/维度变化或 `invalidate` 时递增，P021/P039/P040 按 revision/tick 判陈旧。
