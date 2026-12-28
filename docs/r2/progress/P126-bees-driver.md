# P126 · bees-driver（养蜂任务驱动与蜂箱检查）— 交接收口

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P009/P043/P046/C02/P125runtime/P016测试路径)**
- 分支/worktree：`pkg/P126-bees-driver` @ `.agents/worktrees/P126-bees-driver`；WIP 基线 `97f40b03`，交付前 fast-forward 对齐最新主线 `6ab3ff76`（含 P009/P090/P072/P065/P124 hotfix）；提交 `58a87827` feat、`907fbe9d` test、docs 提交见最终回执；未自行 merge/push `rewrite-v2`。
- **最终写集（总控山楂 a14 裁决）**：**20 个源路径 + handoff = 21**：
  - `src/rtsAddons/java/com/gtnhrts/rts/addons/bees/driver/` **9 生产**：`BeeTaskKinds`、`BeeTaskDriver`、`BeeDriverParams`、`BeeRunState`、`BeeHiveInspector`、`BeePlanCursor`、`BeeWaitPolicy`、`BeeReplanPolicy`、`BeeDriverDiagnostics`。
  - `.../bees/driver/data/` **3 生产**：`BeeRunRecord`、`BeeRunCodec`、`BeeInspectionStore`。
  - `src/test/java/com/gtnhrts/rts/addons/bees/driver/` **6 测试类 29 @Test**：`BeeTaskDriverTest`(7)、`HiveInspectionTest`(5)、`BeeWaitTest`(4)、`BeeLastSourceTest`(4)、`ProbabilityNoPromiseTest`(3)、`BeeResumeRecoveryTest`(6)。原 WIP 的 2 个 fixture（`BeeTestSupport`/`FakeBeeWorld`）已改为 `BeeTaskDriverTest` 内嵌套静态类并删除独立文件；不新增其它测试文件。
  - 双语 `rtslang/{en_US,zh_CN}/bees.driver.lang` 各 **17 同键**（UTF-8 无 BOM）；标题键 `rts.bees.task.run` 按 P126 §4 保留在 `BeeTaskKinds.TITLE_KEY`（与 P124 `rts.crops.task.run` 同惯例，不在 `rts.bees.driver.*` 片段内；P016 语言配对全绿）。
  - 未改 API/P125/P018/P043/P046/P009/P044/P029/P054/build/CI/旧码/他包；未打包/未安装/未实机/未启动客户端。
- **测试路径例外（已获 a14 明确批准）**：原 P126 §3 把 6 测试放 `src/rtsPureTest/.../test/addons/bees/driver`，但 `rtsPureTest` classpath 不含 `rtsAddons`，无法真实编译调用生产；特准迁移到 `src/test/java/com/gtnhrts/rts/addons/bees/driver/` 作为 test-only classpath 例外。不得冒称原 pure 路径测试；记 `NEED_SHARED_CHANGE(P016/build)`。fixture 为文件内静态嵌套辅助，无独立 fixture 文件。

## 验证结果

- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.bees.driver.*" --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**；**6 类 / 29 tests / 0 fail / 0 err / 0 skip**。
- 最新主线 `6ab3ff76` 上最终 fresh ASCII 镜像整树：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 48s**；`rtsPureTest` **324 XML / 1380 tests / 0 fail/0 err/0 skip**；`r2Test` **281 XML / 1320 tests / 0 fail/0 err/0 skip**；合计 **2700 PASSED / 0 FAILED / 0 ERROR / 0 SKIPPED**。P016 ArchUnit/语言配对/源规则全绿；P126 六套件全绿（4/6/7/4/5/3=29）。
- 静态：生产位于 rtsAddons，不 import MC/Forge/LWJGL/rtsAutomation/rtsUi/Gson/旧 `com.gtnhrts.*`；无线程/墙钟/文件/网络/随机/static mutable；仅实例字段与不可变记录；无直点开窗/容器/库存写入/区块强制加载。

## 实现

- **`BeeTaskKinds` / `BeeDriverParams`**：`KIND="bees.run"`、`TITLE_KEY="rts.bees.task.run"`、`Mode{BREED,COLLECT,CHECK}`。严格 11 个规范键（`mode,hives,targetSpecies,targetKind,productKey,count,maxRounds,maxWaitTicks,keepLastPrincess,keepLastDrone,allowUseLastSource`；移除了 WIP 擅自增加的 `traceKey` 并拒绝未知键/未知模式）；仅 `mode,hives` 必需，其他有界默认。`hives` 采用 `id@dimension:x,y,z` 逗号列表的**锚定正则**解析（分享同一逗号语法、拒绝尾逗/空段/重复 id 或坐标/越界，y∈[0,4095]、dim≥0）；hive 列表按 dimension/x/y/z/id 稳定排序。参数非法统一 `RTS-BEES-201`，不在解析前读世界/写记录。`sourcePolicy` 将 `keepLastPrincess/keepLastDrone` 与 strict queen/species 保护组合为 P125 `BeeSourcePolicy`，`waitPolicy` 由 `maxWaitTicks` 构造。
- **`BeeHiveInspector`**：只读 P125 `BeeHiveModel`→`HiveInspection(hiveId,pos,dim,loaded,kind,state,unitCounts,products,issues,sourceStatus,observedAtTick,confidence,diagnostics,conclusion)`。顺序：loaded→block/kind/state/source→unit（仅 actionable 且 identityKnown 计；未识别物种 actionable unit 记 `UNREADABLE` 且不计；不把未知当空）→products/conditions/slot→protection→conclusion。UNKNOWN>BLOCKED(occupied/SLOT_FULL/CONDITION_BLOCKED/LAST_SOURCE/NO_SOURCE)>READY_COLLECT(已观测产物)>READY_BREED(EMPTY)>WAIT；UNKNOWN 不当空/可收/可放。`NO_SOURCE` 只在箱内无可执行蜂单位且外部 combined stock 也无可用单位时出现（修复原 WIP 把带蜂后的巢误标 NO_SOURCE 阻塞）；`LAST_SOURCE` 依 combined stock+policy 最小保留；occupied/不可读始终阻断。产品按 canonical/unit/amount 排序；`unitTotal`/`productAmount` 只读。
- **`BeeTaskDriver`**（C01 `TaskDriver`，kind=`bees.run`，实例状态 `BeeRunState`）：
  - `onStart`：重置本驱动 per-run 字段；严格解析→缺参/未知→201；经 `BeeInspectionStore` 读取本次 `runKey=taskId.canonical()` 的版本化记录；`CORRUPT/TOO_NEW/FAILED`→`RTS-BEES-210` 且世界读/写 0；OK 且 mode/runKey 匹配→恢复 rounds/replans/collected（重登不重置等待预算）；refresh 世界快照+检查所有参数蜂箱（参数坐标顺序），tick 不符→202；全 UNKNOWN→202；`CHECK` 只读完成并写检查摘要，不做动作；其它模式持久化后等待/首次 tick 规划，不自动创建/START 任务。`onStart` 不写世界动作。
  - `onTick`：同驱动实例无墙钟；暂停/恢复(未 ACTIVE)/终态不执行；WAITING 时在 wakeAt 前不打读，醒来按 `tick-waitStartedTick` 累计 waited（防重登重置预算）；每次重读 `WorldReader.read(tick)`，tick 不匹配失败；全不可知→202；按模式 CHECK/COLLECT/BREED 执行。无 static/thread/sleep/Random。
  - **COLLECT**：按稳定 hive 顺序选首个 `READY_COLLECT`；观测不到目标产物不预测/不按概率/不猜周期；请求量=`min(remaining, observedAmount)`；`ActionPort.perform` 同步收据后**必须再 refresh 重读**，按实际当前产物核对 receipt；`APPLIED/PARTIAL` 只累计 `confirmedAmount`（0→206，>请求→208）；`FAILED/UNAVAILABLE`→206；`UNCERTAIN`→209；回读不可用→209；回读剩余比 `observed-confirmed` 多→208；`collected>=count` 才 complete 并报告 `TaskProgress(done,total=count)`。无产物时：有 WAIT 蜂箱→按有界 wait；仅占用→208；仅槽满/条件阻塞→206；无其他→204。数量保留真实 confirmed，不把请求/已发当到账。COLLECT 不因最后种源保护阻断产物收取（不消耗蜂源）；不改箱内蜂/槽，只通过 ActionPort。
  - **BREED**：`goalObserved()` 只看实际 stock+可读 hive 中已观测且 identity 已知的目标 `(targetSpecies,targetKind)`；出现才 complete，绝不从 chance/周期预测。真实调用 P125 `BeeCatalog`/`BeeRoutePlanner`/`BeeSourceGuard`/`BeeSourcePolicy`；catalog 不可用→202；无可执行路线→204；guard 不 executable 或非显式 allow 且非 ALLOW→207（不消耗最后种源）；`allowUseLastSource=true` 仅在 P125 guard executable 时允许 confirm，不绕过 BLOCK/未来后代依赖，不承诺结果。从实际 `state.lastStock.actionableUnits` 选择 princess+drone（不猜身份/不取未来 offspring），目标 hive 取首个 READY_BREED；先 `provision(princess)`（ActionPort→receipt APPLIED confirmed1→refresh→hive 实际包含该 unit）才进入 `PLACED_PRINCESS`；下一 tick 检查已放 princess 仍在，必要时按 `BeeReplanPolicy` 重规划；放 drone 前**再次** `BeeSourceGuard` 校验 combined stock（stock+可读 hive），再 provision drone→refresh→确认；配对后进入有界 wait。放成功只由收据+P125 重读证明；失败/不确定/回读不符→稳定码，不重放。
  - **等待/预算**：`scheduleWait` 检查 `rounds < maxRounds`、`remaining=maxWaitTicks-totalWaitedTicks >0`，取 `BeeWaitPolicy.forDriver(remaining)`，`wakeAt` 由 `waitStarted+minCheck` 窗口/`now+maxCheck` 上限/`waitStarted+maxWaitTicks` 截止饱和计算；rounds++、phase WAITING、持久化后 `ctx.await(reasonKey,wake)`；到点重读重排。无进展达轮次/等待预算→205，附稳定 detail `roundsExhausted`/`waitBudgetExhausted`；不无限等、不按 chance 加量。
  - **暂停/恢复/取消/重登**：`onPause` 只置 PAUSED/停新动作/保存，不撤回已放蜂/已确认产物；`onResume` 清 pending/cursor→refresh 重读、all unknown→202、置 ACTIVE 并持久化，不在 resume 回调内直接动作（下一 tick 重排）；`onCancel` 置 CANCELLED 并保存，不自动取回蜂或清数据；`onRecover` 只读加载/校验摘要（仅 ABSENT/OK，否则210）、恢复记录计数→置 RECOVERED、报告有 unconfirmed 时 lastCode=209、refresh 后持久化；不发动作/不自动 RESUME/不重放；终态/已恢复的 onTick 不执行。`onInstructionResult` 仅将 UNCERTAIN 标记为209，不重放；本包不发指令（见 caveat）。
  - **失败与记录**：`fail` 稳定 `TaskFailure(code,messageKey,{detail},retryable=false)`，异常文本不入诊断；只在记录已建立（load OK 或首次 save 成功）后 best-effort 保存 FAILED/lastCode，初始校验/缺箱/损坏记录/读失败不写任何文件，破坏/过新记录保持只读不被覆盖；`BeeInspectionStore` CAS 冲突不覆盖。
  - 进度：CHECK `(hiveCount,hiveCount)`、COLLECT `(min(collected,count),count)`、BREED `(pending/pair进度,-1)`、完成 `(1,1)`，detailKey 全为 `rts.bees.driver.progress.*` 冻结键；中断/失败不伪增大。
- **`BeeWaitPolicy`/`BeeReplanPolicy`/`BeePlanCursor`/`BeeRunState`**：等待策略只按注入 tick 饱和运算，窗口/截止见上；重规划默认 max2、计数 ledgers；cursor 仅 found route、advance/nextRound/addWait/有界 replan；RunState 只含 per-run 有限计数、最后观测模型/检查/相位与 pending 蜂，不是任务状态/不持久化运行中计划。
- **`BeeDriverDiagnostics`/data**：追加-only `RTS-BEES-201..210` 与对应 `rts.bees.driver.diag.*` 17键之一；detail 仅稳定 token 正则，不含异常文本。`BeeRunRecord` schema1 只存摘要：runKey/mode/rounds/replans/collected/phase/lastCode/updatedAtTick + 每 hive 的 id/dim/x/y/z/loaded/kind/state/conclusion/issues/unitTotal/observedProductsCount/observedAtTick（不存库存/能量/私密数据）；checks 按坐标/id 排序、有界32。`BeeRunCodec` 严格 key=value 行格式、字段集合/重复/类型/范围/未知字段验证，`schemaVersion>1`→TOO_NEW，否则 CORRUPT；无 Gson/文件 IO。`BeeInspectionStore(Backing,scope)` namespace=`modules/bees/<scope>/runs`，名称 bounded token，load ABSENT/OK/CORRUPT/TOO_NEW/FAILED，save CAS expectedRaw（create expected null；conflict/blocked/failed），损坏/过新记忆只读绝不覆盖/删除；`Backing` 为 neutral 持久化 seam（见 caveat）。

## 首轮 23 失败的根因与修复（未弱化边界断言）

1. **真实生产 bug：hive 参数解析错误**。WIP `parseHives` 用 `.split(",")` 把 `id@dim:x,y,z` 的坐标逗号拆散，导致几乎所有合法参数都抛异常→201、`state==null`、后续 NPE/错码；改为锚定正则逐条 `id@dim:x,y,z` + 精确逗号分隔/尾逗拒绝/坐标范围校验，保留11参数严格键集，删除非规范 `traceKey`。
2. **真实生产 bug：NO_SOURCE 误判/UNREADABLE 缺口**。WIP 只要 combined stock 空就给可读蜂箱加 NO_SOURCE，带蜂后等待或 COLLECT 等待巢误判 BLOCKED→204 而非等待/205，多个 wait/probability 测试失败；现仅当箱内 0 可执行蜂且外部 stock 也空才 NO_SOURCE；未识别物种 actionable unit 记 UNREADABLE；结论优先级修复为 blocked 先于 READY_COLLECT；COLLECT 不再注入最后种源保护问题（BREED仍保护）。另在放 pending drone 前补做 BeeSourceGuard 复核，避免绕过最后种源保护。
3. **真实生产 bug：等待策略窗口错位**。WIP 以 `now+minCheck` 计算早检，导致唤醒漂移；改为 `waitStart+minCheck` 下限、`now+maxCheckTicks` 上限、`waitStart+maxWaitTicks` 截止（饱和加法）；修正两处错误期望（`wakeAt(100,950,5000)`/`wakeAt(100,1000)` 改为相对预算截止 1100，`exhausted(100,1100)=true` 保持一致）。
4. **真实生产 bug：失败码未落记录**。WIP `fail` 未保存 lastCode，导致 FAILED 后摘要仍为空；现只在 `recordEstablished` 后 best-effort 保存 FAILED 摘要，初始缺箱/记录损坏仍零写、记录损坏/过新仍只读；保证 uncertain/mismatch 失败摘要可恢复审计。另 `onStart` 重入时清空本次驱动运行态。
5. **测试断言/夹具错误修正（仍保留全部场景与边界）**：`failing.load("another")` 断言改为 `.status()`（原误把 LoadResult 比导致类型错）；partial 回读最后 tick 期望从 2 改为实际注入 `ctx.tick=1`；上述两处等待期望按 relative deadline 改正。未删除/跳过任何测试或安全断言；仍 **29 tests 全执行 0 skip**。辅助 fixture 由独立2文件并入 `BeeTaskDriverTest` 嵌套静态类，断言语义不变。

## 边界覆盖（P126 §7 九条）

| # | 覆盖测试/证据 |
|---:|---|
| 1 未加载/不可见不猜空 | `HiveInspectionTest.unloadedUnreadable...`；driver `refresh` 未加载→UNKNOWN/202、stale tick→202；不读无关 hive/不强制加载（无加载 API/行为） |
| 2 内容不可读/未知 unit/混合可读 | `HiveInspectionTest.countsOnlyActionableKnownUnits...`（unknown→UNREADABLE/0计数）；`BeeTaskDriverTest.occupiedOrPartiallyVisibleHives...` 混合 h1可收+h2UNKNOWN继续 |
| 3 最后种源 | `BeeLastSourceTest` 4测：只1对/缺种→207零动作；2对各1允许；显式 allow 可确认但不承诺结果/不把未来 offspring 当父本；无路线不造放置；pending drone 前 guard 复核 |
| 4 到点未出目标/产物不无限等 | `BeeWaitTest`（wake窗口/截止/长睡超预算）；`ProbabilityNoPromiseTest` 2测（chance=1仍等待并预算耗尽205、不重放）；观察目标后才完成 |
| 5 收产物部分/窗口丢失 | `BeeTaskDriverTest.partialReceipt...`（2/3确认→仅收 confirmed2、下一 tick 再收1）；`uncertainOrMismatched...` UNCERTAIN→209不重试、回读无变化→208不重放 |
| 6 槽满/未成熟/条件/产物错 | `HiveInspectionTest.observedProductsWinExcept...`（occupied/slot full/condition→BLOCKED不READY_COLLECT）；COLLECT source null → 只按观测产物；无观测→等待不硬取 |
| 7 占用/现场不符 | `BeeTaskDriverTest.occupiedOrPartially...` occupied→208零动作；`uncertainOrMismatched` readback mismatch→208；pending hive condition/slot/occupied replan 有界 |
| 8 暂停/恢复/取消/在途 | `BeeResumeRecoveryTest.pauseStops...` 暂停不撤销已放蜂、tick不读不动作、resume只重读不自动动作、cancel保留数据/蜂；UNCERTAIN标记/不重放（neutral action 同步，真实在途见 caveat） |
| 9 禁用/重启用/记录损坏/UNCERTAIN | `BeeResumeRecoveryTest`（CORRUPT/TOO_NEW 210只读不覆盖、FAILED 读取、seed rounds 恢复防重登重置预算、recover只读等待显式RESUME）；未知/210/209 稳定码 |

## Caveats / 未解决 / 后继接线

1. **neutral 世界/动作端口非真实 P043/P046/C02**：本包 §3 内 `BeeTaskDriver.WorldReader` 返回 `WorldSnapshot(catalog, stock, hives)`；`ActionPort.perform(Action,tick)` 同步返回 `ActionReceipt(APPLIED/PARTIAL/UNCERTAIN/FAILED/UNAVAILABLE,confirmedAmount,evidenceToken)`，动作仅有 `PROVISION_BEE`/`COLLECT_PRODUCT`。真实 P043 取放/P046 使用放置指令 kind/args/窗口收据与 C02 `ReservationLedger` 预留蜂单位/产物/工具/槽位尚未接线：驱动不调用 TaskContext.requestInstruction，也未执行 reserve/confirm/release；`onInstructionResult` 仅记录 UNCERTAIN→209，不会重放。宿主必须提供桥接（真实执行仍由 P043/P046 指令层），缺口记 `NEED_SHARED_CHANGE(C02/P043/P046/P126)` + `BLOCKED_MC_TEST_HARNESS`；不冒充实机。
2. **neutral 持久化 `BeeInspectionStore.Backing` 非真实 P009 `DataStore`/`Codec`**：namespace 字符串按 `modules/bees/<scope>/runs` 组织，但 WIP 没有直接依赖/构造 P009 `DataStore`、`StoreHandle`、`EnvelopeCodec`，`BeeRunCodec` 是自包含严格 key=value v1 文本格式（schemaVersion/TOO_NEW/CORRUPT），不是 C09 P009 envelope。真实文件路径/同 P009 注册/重启恢复由 host 以 `Backing` 适配 DataStore；真实 DataStoreImpl 磁盘重载未端到端测试（P009 自己测），记 `NEED_SHARED_CHANGE(P009/P126)`；未绕 P009 写文件/无 IO 代码。
3. **P125 真实模型但运行事实注入**：实际使用真实 P125 `BeeCatalog`/`BeeHiveModel`/`BeeRoutePlanner`/`BeeSourceGuard`/`BeeSourcePolicy`/`BeeStock`/`BeeUnit` 等在测试构造的模型/森林; 真实 Forestry/Gendustry/GT/MC 蜂箱/蜂种/槽位/物品/路由/条件/库存读取未接，`WorldReader`/`ActionPort` 全 fake；未读 `BeeHiveModel` 真世界 tile、无强制加载、无开窗/容器/实体/物品栏访问；未实机/未启动客户端/未打包。
4. **未实现真实 P018 任务创建/START/RESUME**：`BeeTaskDriver` 只是 `TaskDriver`，需宿主/P018/P021 调度调用；模块启用/世界加载/重登不自动创建/启动/恢复任务（无任务服务调用），`onRecover` 只读不自动恢复动作；真实 P020/P021 `TaskContext`/RecoveryReport 调度未端到端，测试 fake `FakeTaskContext`。`onResume` 只重读并置 ACTIVE，动作仅下一 tick；暂停/取消不会移除已放蜂/清数据。
5. **动作/预留语义缺口**：无实际 C02 reservation/claim 或 slot/tool 可用性检查；`ActionPort` 假设 host 原子执行/预留；`provision` 只对 princess/drone 执行，尚未单独实现放蜂后；COLLECT 仅收已观测 product 槽，不处理工具耐久、满包仍由 host 收据给实际 confirmed；实际点击/窗口异常仅映射稳定码，不重放。`BeeReplanPolicy` 只在 pending 配对失配/蜂箱变化时计数；每 tick route 由 P125 planner 重算，`maxReplans` 非参数键（按标准2）；参数/模式/目标校验与边界已测但真实运行后 re-plan 全路径有限。
6. **未实机/测试边界**：6 测试类29测均为无头 fake WorldReader/ActionPort + 同名真实 P125 模型与真实 driver codec/store facade；无真实 MC/GT/LP/AE2/作物/蜜蜂方块/Entity/UI/窗口/网络/磁盘文件；未验证真实服务器 tick 调度/重登/保存竞争；未跑 runClient/未安装 JAR。无独立 reviewer；P016 只在整树实测中通过。
7. **范围/路径 caveat**：§3 原把测试列在 rtsPureTest，实际按山楂 a14 裁决落 src/test（6类），2 fixture 嵌套在 `BeeTaskDriverTest`；总源文件20+handoff，不修改 build/CI/API/他包。标题键 `rts.bees.task.run` 留给任务系统/后续语言入口，未伪加入 `rts.bees.driver.*` 片段（P016全绿）。

## 验证命令

```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.bees.driver.*" --offline --console=plain --no-watch-fs
.\gradlew.bat r2Check --offline --console=plain --no-watch-fs
```

- 定向：6类29/29；整树（对齐 `6ab3ff76`）：BUILD SUCCESSFUL 48s，纯1380/0/0/0（324 XML），r2 1320/0/0/0（281 XML），合计 **2700/0/0/0**；P126套件4/6/7/4/5/3全绿。
