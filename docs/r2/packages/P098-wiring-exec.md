# P098 · 布线放置、验证与负载待核实

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P098 · 布线放置、验证与负载待核实 |
| 模块 / 源集 | `architect`；`rtsArchitect`（`architect.wire.exec`；MC 触碰仅 `ForgeWireTypeCatalog`/`ForgeWireSignalReader`，其余只经 API/P029 快照）；测试 `r2Test` |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-H |
| 前置包 | P041（`InteractionPort`）、P042（`TransferExecutor`）、P046（`automation.*` 指令/回执）、P097（路由）；并消费 P029/P030/P096 的 API/身份/规则（随 P097 传递） |
| 后继包 | P112（布线页/任务发起）、P103（诊断）、P092（失败后拆除/修复）、P147（验收） |
| 写集 | 见 §3（`architect/wire/exec`、`r2Test/.../architect/wire`、`architect.wire.lang`） |
| 完成后仓库状态 | 布线任务可经统一指令逐段放置、回读验证连接位、交叉不连、未确认不重放、负载未知标 `UNVERIFIED`；无 UI/无直接 MC 放置/无负载伪造 |
| 引用不重定义 | `api.wire.*`、`api.build.{BuildWorldView,BlockIdentity,ProtectionPolicy,ProtectionVerdict,BuildDriver}`、`api.world.{WorldQuery,WorldSnapshot,BlockView}`、`api.core.{TaskDriver,TaskContext,Instruction,InstructionPolicy,InstructionResult}`、`api.storage.{TransferPlan,TransferReceipt}`、`api.resource.ItemKey`；P096/P097 类型；不定义 `WiringRouter`/线缆/上载新 API 类型 |

## 1. 四层边界
- **做什么**：在 `architect.wire.exec` 提供 `WiringTaskDriver`（C01 `TaskDriver`，kind `architect.wire`）与 `WiringExecutor`：参数→`WiringSpec` 严格编解码、调用 P097 路由（失败零放置）、预检（加载/保护/占用/端点/材料/主手/世界修订）、经 P042/P041 回执取料、按支持顺序逐格提交 P046 `automation.place`（每格一条、单在途）、消费 `InstructionResult`、每格/终局回读并交 P096 `WireGraphValidator` 验证连接位/交叉不连/端点/所需件、标记 `loadStates`（仅显式证据可 `VERIFIED`，否则 `UNVERIFIED`+`026`“已连线，负载待核实”）、输出回执与 `PARTIAL`/`UNCERTAIN`；`onRecover`/`reconcile` 只读。
- **不做什么**：不实现路由/成本/复用规则（P097）、不实现族/连接位/图/复用/接头规则（P096）、不造 `cableId`/`ItemKey`/显示名（`ForgeWireTypeCatalog` 只按注册名+meta；身份按 P030）、不直接调用 MC 放置/破坏/开窗/点击/合成输入（放置只用统一指令，窗口/取料只经 P042/P041；`automation.configure` 仅当某族确需窗口配置时经 P046，不猜）、不裁决保护（`api.build.ProtectionPolicy` 唯一来源，每次副作用前按当前 revision 重查）、不做 UI/渲染/任务调度（P112/P104）、不自动回滚已确认放置、不伪造负载/容量/频道、不写 NBT/MM/团队/服务端。
- **以什么形式**：`WiringTaskDriver` 为主线程驱动；`WiringExecutor` 为每任务状态机；`WireWorldView` 实现 `BuildWorldView`+P096 `WireObservedView`（P029 快照+`WireSignalReader` 回读连接位/型号+`WireSiteScanner` 分类）；`WireMaterialPort` 抽象取料/主手/余料；指令 kind 只用 P046 已有 `automation.place`（必要时 `automation.configure`）；回执/证据为不可变 record；错误只用 C06 既有 `RTS-BLD-*`，不新增码。
- **做到什么程度**：`compileRtsArchitectJava` 与 4 个 `r2Test` 测试类通过；用 fake `WorldQuery`/`Instruction` 结果/`InteractionPort`/`TransferExecutor`/`WireLoadVerifier` 覆盖预检、放置顺序、回读、`025`、`026`、重试、`PARTIAL`/`UNCERTAIN`、恢复只读；真实 GT/AE/OC 线缆放置、连接位与负载由实机手册验证，本包按 `04 K10` 记**未实机**。

## 2. 上下文与接缝
- 只读：C06 §3、§4.7–§4.10、§5、§6 #16–#18、§7；P006 §4；P029（`WorldQuery`/快照/修订）；P030（`ItemKey` 规范）；P041（`InteractionPort`/收据）、P042（`TransferExecutor`/`TransferReceipt`）、P046（`automation.place/configure` 参数/回执/保护/重试语义）、P096/P097；`04 K4/K5/K8/K10`；不读旧代码/研究。
- **P096/P097**：路由结果与图/连接位/所需件/复核以 P096 为准；P097 `WireRouter` 为唯一 `WiringRouter` 实现；本包装配时把 P097 `WireRouter` 注册为 `WiringRouter` 服务并注入 `WireTypeCatalog`；失败码 `022/023/024/025` 原样映射，不重定义；`loadStates` 由本包在回读后决定，P097 只给 `UNVERIFIED`。
- **P041/P042/P046**：取料/余料只经 P042 `TransferExecutor`（窗口/光标/收据由 P041 `InteractionPort` 保证；本包不新增窗口操作、不直接 open/click/读容器）；逐格放置只提交 P046 `automation.place` 指令并由 `InstructionResult` 推进；保护在每次放置前由 P046 重查、本包预检与回读也查 `ProtectionPolicy`（`DENY`/`UNKNOWN`/无策略→`017/018/032`，不绕过）；主手就绪由 `WireMaterialPort.selectForPlacement` 经 P042/P041 回执完成；若 P034/P042 无“选中快捷栏槽”入口（P046 不自动换手），报 `BLOCKED(NEED_SHARED_CHANGE, P034/P042)`，不直接发合成按键、不写背包、不空手放置。
- **P029/P030**：`WireWorldView` 只读 `WorldQuery.snapshot` 与 `revision`，不强制加载；`ForgeWireSignalReader` 只读方块/实体数据取连接位与型号，失败→未知（回读 `UNVERIFIED`/`022`），不猜、不写 NBT；`ItemKey` 按 P030 规范构造，不用显示名/图标。
- **P112/P103/P147/P092**：P112/P108 以 `TaskKind("architect.wire")` 创建任务并传参（不直接改世界）；P103 只读回执/失败码/证据；P147 用回执验收；失败后拆除/修复是 P092 新任务，本包不自动回滚、不声称已回滚。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/wire/exec/{package-info,WiringTaskDriver,WiringTaskKinds,WireSpecCodec,WireExecRequest,WireExecPhase,WireExecOutcome,WireExecReceipt,WireExecEvidence,WireExecCodes,WirePlacementPlan,WirePlacementStep,WirePlacementPlanner,WireWorldView,ForgeWireTypeCatalog,WireSignalReader,ForgeWireSignalReader,WireSiteScanner,WireMaterialPort,TransferWireMaterialPort,WireLoadVerifier,WireLoadVerification,WireReadbackVerifier,WireReadbackResult,WireExecMessages,WiringServiceWiring}.java
src/test/java/com/gtnhrts/rts/architect/wire/{WireExecTest,WirePlacementPlanTest,WireReadbackTest,WireLoadStateTest}.java
src/main/resources/assets/gtnhrts/rtslang/en_US/architect.wire.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/architect.wire.lang
```
- 26 个生产文件 + 4 个测试 + 2 个语言片段；语言键仅 `rts.architect.wire.*`（`loadUnverified`=“已连线，负载待核实”、`partial`、`materialShortage`、`uncertain`、`crossNotConnected`、`reused`、`loadVerified`），双语言同键 UTF-8 无 BOM；禁止修改：`rtsApi/**`、`rtsArchCore/**`、`rtsAutomation/**`、`src/main/**`、P029/P041/P042/P046/P096/P097 文件、`build.gradle.kts`、CI、旧源码/测试、资源总表、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 契约、类型与错误码
- 引用不重定义：`WiringSpec`/`WireEndpoint`/`WireConstraints`/`WiringFamily`/`WireRoute`/`WireResult`/`LoadState`/`WiringRouter`；`BuildWorldView`/`BlockIdentity`/`ProtectionPolicy`/`ProtectionVerdict`/`BuildDriver.MAX_STEP_RETRIES=2`/`STEP_RETRY_BACKOFF_TICKS=20`；`WorldQuery`/`WorldSnapshot`/`BlockView`；`TaskDriver`/`TaskContext`/`Instruction`/`InstructionPolicy`/`InstructionResult`/`TaskFailure`；`TransferPlan`/`TransferReceipt`；`ItemKey`；P096 `WireTypeCatalog`/`WireObservedView`/`WireGraph`/`WireGraphValidator`/`WireGraphBuilder`/`WireFamilyRules`/`WireConnections`；P097 `WireRouter`/`WireRoutingPlanner`。不新增 API/族/连接位/负载类型。
- 本包类型：`WiringTaskDriver`（`kind()=architect.wire`；`onStart/onTick/onInstructionResult/onPause/onResume/onCancel/onRecover`）；`WiringTaskKinds`（kind、参数键：`wiringId/dimension/family/cableId/endpoints/constraints/junctionAllowed/reuseExisting/via/sourceStorage`）；`WireSpecCodec`（严格编解码，未知键/缺键/非法值→`024`，不截断）；`WireExecRequest(spec,via,materialSource,expectedRevision)`；`WireExecPhase{PREFLIGHT,SUPPLY,HAND,PLACING,VERIFYING,LOAD_CHECK,DONE,STOPPED}`；`WireExecOutcome{COMPLETED,PARTIAL,FAILED,CANCELLED,UNCERTAIN}`；`WireExecReceipt(wiringId,taskId,dimension,routeHash,placedCells,reusedCells,alreadyMatchedCells,verifiedCells,loadStates,materialsUsed,leftover,failureCode,failureAt,detail,loadVerified,evidence,observedAtTick,worldRevision)`；`WireExecEvidence`（稳定 `key=value`，不含玩家坐标/聊天/密钥）；`WireExecCodes`（只映射 C06 既有码，内部 token 仅 `WIRE_*`）；`WirePlacementPlan`/`WirePlacementStep(pos,support,face,piece,itemToken,reused,alreadyMatched,expectedMask,instructionArgs)`/`WirePlacementPlanner`；`WireWorldView`（实现 `BuildWorldView`+`WireObservedView`）；`ForgeWireTypeCatalog`；`WireSignalReader`/`ForgeWireSignalReader`；`WireSiteScanner`；`WireMaterialPort`（`prepare/ensureHand/returnLeftover`）与 `TransferWireMaterialPort`；`WireLoadVerifier`/`WireLoadVerification`（`Map<GridPos,LoadState> states,boolean loadVerified,String evidence`）；`WireReadbackVerifier`/`WireReadbackResult`（`mismatches,crossViolations,primaryCode,failureAt,detail`）；`WireExecMessages`；`WiringServiceWiring`（装配/注册）。
- 错误码：只用 C06 既有 `RTS-BLD-*`：`016` 未加载、`017`/`018` 保护 `DENY`/`UNKNOWN`、`019` 目标/期望过期、`022` 无路/被占/缺失/回读不符/预算、`023` 不支持族/型号/拓扑、`024` 端点/参数非法、`025` 异线共格/交叉连接/连接位违规、`026` 负载待核实（诊断/告警，不判失败）、`033` 缺料、`034` 重试耗尽（仅已确认失败无副作用）、`032` 其他阻塞；不新增码；`instruction` 级失败码取自 `InstructionResult.code` 并以 `WIRE_*` detail 归类；`loadStates` 中 `VERIFIED` 只由 `WireLoadVerifier` 显式证据产生。

## 5. 实现规格
1. **参数/路由**：`onStart` 用 `WireSpecCodec` 解析 `WiringSpec`/via/材料源，校验 `WireEndpointValidator` 与 `WireTypeCatalog`（未知型号→`023`）；`WireWorldView` 取当前快照与修订；调用 P097 `WireRouter`（via 用 `WireRoutingPlanner`）得 `WireResult`；route 为空→任务失败（码/`failureAt`/`detail` 原样），**零放置、零取料、零扣料**；route 存于任务运行态，绑定开局 `worldRevision`。
2. **预检**：逐路径格检查 `loaded`（否则 `016`）、`ProtectionPolicy.check(pos,"PLACE",revision)`（`DENY`/`UNKNOWN`/无策略→`017/018/032`，每次放置前 P046 再查）、占用/异线（`025`/`022`）、目标当前状态（已匹配→`alreadyMatched` 跳过；可替换/空→待放；其他→`019`/`025`）、端点端口格可读（`024`）、材料（`033`）、主手/工具能力（`023`/`024`）；任一失败→零放置、零扣料、不部分取料（已取料返回或留背包并记录，不扣作已用）。
3. **取料/主手**：`required = route.materialCost`；`WireMaterialPort.prepare` 经 P042/P041 回执把所需件移入背包（已有则不动；不足→`033` 零放置）；逐件 `ensureHand(piece)` 在放置前经 P042/P041 回执把该件就绪到当前主手槽（不直接写背包/不空手/不猜槽位）；无法就绪→`BLOCKED(NEED_SHARED_CHANGE, P034/P042)`；余料仅在显式 `returnLeftover` 时经回执回存，不自动回滚；所有移动以 `TransferReceipt` 为准。
4. **放置顺序/指令**：`WirePlacementPlanner` 从端点向树展开（多端点先接主树/分叉格），每格支撑=`pos+δ(side)` 端口格或已放/已复用/已匹配的 6 邻格，优先沿路径来向；无支撑→`022`（`no-support`），不凭空放；复用的既有格与 `alreadyMatched` 格跳过放置；`automation.place` 每格一条，参数按 P046 契约（`dim/x/y/z/face` 指向被点击支撑/端口格及其面，目标=其 `face` 邻格；`expectedBlockId/expectedStateKey` 取目标期望；`itemToken` 取待放件；`sneak=false`），`InstructionPolicy.world(timeoutTicks,true)`；无支撑/多件同格按 P096 优先级；P046 参数语义不符→`BLOCKED`，不猜。
5. **结果推进/重试**：每 tick 至多 `requestInstruction` 一次，单在途；`COMPLETED`→以 `evidence`+回读确认该格（未确认不得计已放）；`FAILED`（确认无副作用）→按 `BuildDriver.MAX_STEP_RETRIES=2`、`STEP_RETRY_BACKOFF_TICKS=20` 同格新生 `InstructionId` 重试，耗尽→`034`/`022`；`PARTIAL`→停新放置、按已确认部分记 `PARTIAL`，不重放该 `InstructionId`；`UNCERTAIN`→立即停在途、任务进 `NEEDS_ATTENTION`、不重放、只读核对；`CANCELLED`→停在途、记已确认部分；每格放置前重读该格与保护；`PlayerControl`/让出由 core 处理，本包不发合成输入。
6. **回读/交叉不连**：全部放置后（或每次确认后）取新 `WorldQuery` 快照重建 `WireObservedView`，`WireReadbackVerifier` 调 P096 `WireGraphValidator`：逐格核对 `blockId/meta/cableId/mask`（新格严格；复用格=既有|路径；`AUTO` 族邻接连接允许；端点端口位；拐角/接头/端点件；交叉接头 `connectsNetworks=false` 不得合并网络；全端点同网连通）；缺块/缺端口/异线共格/多连分别归 `022`/`024`/`025`；回读不符时已确认放置保留、如实 `PARTIAL`（“失败不部分放置”仅适用于路由/预检/取料/主手就绪失败；运行中已确认的放置不自动回滚，拆除/修复为 P092 新任务），不重放、不把未放格扣料。
7. **负载/频道**：`WireLoadVerifier.verify(spec,route,observed,readback)` 逐格给 `LoadState`；默认全部 `UNVERIFIED`；仅当显式证据（已知线型容量、已声明/可测负载、电压匹配或 AE 频道边界已确认的 `basis`）才可 `VERIFIED`；缺能力/未知/冲突→`UNVERIFIED`，不得由 `cableId` 推断；任一 `UNVERIFIED`→`receipt.loadVerified=false`、诊断 `026`、消息键 `rts.architect.wire.loadUnverified`，UI/诊断显示“已连线，负载待核实”；AE 不承诺频道/P2P/逻辑网络，不自动选压/选型；`026` 不使已连通的布线任务失败，但计入回执与验收。
8. **回执/任务结论**：`WireExecReceipt` 记录放置/复用/已匹配/验证格、`materialCost` 实扣、余料、失败码/位置/详情、`loadStates`、`loadVerified`、世界修订与 `observedAtTick`；`COMPLETED`=全部格经回读确认且无 `025`/缺失（`loadVerified=false` 仍可完成并带 `026`）；`PARTIAL`=有已确认放置但未完成/回读部分失败；`FAILED`=零放置或零已确认且有明确失败码；`CANCELLED`/`UNCERTAIN` 按 C01；不把投影/计划完成当已连接，不把 `loadStates` 默认值当已核实。
9. **恢复/让出/线程**：`onRecover`/`reconcile` 只读：重算 `WireWorldView`，用同一 spec+`reuseExisting=true` 只读重路由作预期，逐格回读；全端点连通且与预期件一致→`COMPLETED`，部分→`PARTIAL`，无法重建预期/不一致→`UNCERTAIN`，绝不 open/click/place/重放旧 `InstructionId`；`onPause`/`onCancel` 停发新指令、不撤回已放格、不回滚；`onResume` 重做预检后只对未完成格发新指令（新 `InstructionId`）；全部 `@MainThread`（纯算法可 `@AnyThread` 读不可变输入）；不建线程/定时器/sleep/墙钟；不改世界除 `automation.place`/（确需的）`automation.configure`。
## 6. 算法预置
- **放置顺序**：路径按端点/树遍历；每格支撑候选=端口格（端点格）或路径已处理邻格/既有同缆复用格/已匹配格；取路径来向优先，次选 `(x,y,z)` 最小；无候选→预检失败 `no-support`；分叉格在树中先于子路径；同格多件按 P096 优先级取一件。
- **状态/重试**：每格状态 `PENDING→PLACING→CONFIRMED|FAILED|UNCERTAIN`；仅 `FAILED` 且回读证明目标未变、无副作用可重试，重试 ≤2、退避 20 tick（`BuildDriver` 常量）；`UNCERTAIN` 永不再发同格；`PARTIAL` 不自动续发，等上层新指令/新任务。
- **连接位/交叉判定**：新格 `expectedMask`=路径边位+端点 `side` 位+接头位；复用格=既有位|路径位；`AUTO` 族允许观测到邻接同型额外位；观测到异型位/异网合并/交叉接头被连→`025`；端口位缺失→`024`；块/元数据/cableId 不符→`022`；未加载→`016`；`loadStates` 与连接验证分离，不因连接成功推定负载。
- **预检失败原子性**：路由/预检/取料/主手就绪失败发生在第一条放置指令前→零放置、零扣料；取料已发生但放置未开始→记录已取/已退回，非“已用”，任务失败不扣材料成本；运行中失败→`PARTIAL` 如实记已确认格与已扣材料，不自动回滚。
- **负载证据**：`WireLoadVerifier` 返回 `Map<GridPos,LoadState>` 与 `basis`；只有带 `basis`（容量/负载/电压/频道来源）的格可 `VERIFIED`；`basis` 缺失或 `UNKNOWN`→`UNVERIFIED`；`loadVerified` 仅在全部路径格 `VERIFIED` 时为真；否则 `false`+`026`。

## 7. 边界表（9 行）
| # | 边界输入 | 必须结果 | 对应测试 |
|---|---|---|---|
| 1 | 正常 2 端点放置（含拐角/复用/端点仓） | 按支撑顺序逐格 `automation.place`；每格回读确认；`connections`/所需件一致；`loadStates=UNVERIFIED`+`026` 时仍可 `COMPLETED` 且 `loadVerified=false` | `WireExecTest` |
| 2 | 路由失败/未加载/保护 `DENY`/`UNKNOWN`/缺料/主手不可就绪 | `022`/`016`/`017`/`018`/`033`/`BLOCKED`；**零放置、零扣料**；不部分取料、不空手放 | `WireExecTest`、`WirePlacementPlanTest` |
| 3 | 放置顺序/支撑：端点邻端口、路径邻已放、无支撑、复用格、已匹配格 | 支撑合法；无支撑→`022`；复用/已匹配格不发指令、不扣料；分叉先接树 | `WirePlacementPlanTest` |
| 4 | 指令结果：`COMPLETED` 未回读确认、`FAILED`、`PARTIAL`、`UNCERTAIN`、`CANCELLED` | 未确认不计已放；`FAILED` 仅无副作用时同格重试 ≤2/退避 20，耗尽 `034`；`PARTIAL` 停发；`UNCERTAIN` 停且不重放→`NEEDS_ATTENTION`；`CANCELLED` 停发 | `WireExecTest` |
| 5 | 回读交叉：异线共格、交叉接头被连、多连/缺端口、块/cableId 不符 | 异线/交叉违规→`025`；缺端口→`024`；缺块/不符→`022`；已确认放置保留并如实 `PARTIAL`；不自动回滚/不重放 | `WireReadbackTest` |
| 6 | 负载：无证据/未知、部分有证据、全部显式证据、AE 频道 | 默认全 `UNVERIFIED`+`026`；仅显式证据格 `VERIFIED`；全部才 `loadVerified=true`；不由 `cableId` 推断、不伪造容量/频道；AE 不承诺频道/P2P | `WireLoadStateTest` |
| 7 | 主手/取料：P034/P042 无选中快捷槽入口、物品不足、已有件、余料 | 无法就绪→`BLOCKED(NEED_SHARED_CHANGE,P034/P042)`，不直接发合成按键/不写背包；不足 `033` 零放置；已有件不重复取；余料仅显式回存 | `WireExecTest`、`WirePlacementPlanTest` |
| 8 | 暂停/取消/让出/重登恢复 | 停发新指令；已放保留；`onResume` 新 `InstructionId` 只补未完成格；`onRecover` 只读重路由比对，全对 `COMPLETED`/部分 `PARTIAL`/无法确认 `UNCERTAIN`；不 open/click/place/重放 | `WireExecTest` |
| 9 | 内容/隐私/边界：任务参数未知键、非法坐标/端点、重复任务、`loadVerified` 误用 | 参数非法→`024` 零动作；重复/迟到结果按 C01 丢弃；回执不含玩家坐标/聊天/密钥；不把 `loadStates` 默认或连接成功写成 `VERIFIED`；不写世界除指令 | `WireExecTest`、`WireLoadStateTest` |
## 8. 施工步骤
1. 读 §2；核对 P041/P042/P046/P097 落盘签名（`InteractionPort`/`TransferExecutor`/`automation.place` 参数/`WiringRouter`）、P029 `WorldQuery`、P030 `ItemKey`、P096 图校验；缺入口→`BLOCKED`，不改 API/对端。
2. 写 `WiringTaskKinds`/`WireSpecCodec`/`WireExecRequest`/`WireExecPhase`/`WireExecOutcome`/`WireExecEvidence`/`WireExecCodes`/`WireExecMessages`；严格参数校验与稳定 token。
3. 写 `WireSignalReader`/`ForgeWireSignalReader`/`ForgeWireTypeCatalog`/`WireSiteScanner`/`WireWorldView`；MC 触碰只限 `ForgeWire*`，失败降级、不猜、不写 NBT。
4. 写 `WirePlacementPlanner`/`WirePlacementStep`/`WirePlacementPlan`/`WireMaterialPort`/`TransferWireMaterialPort`/`WireReadbackVerifier`/`WireReadbackResult`/`WireLoadVerifier`/`WireLoadVerification`/`WiringExecutor`/`WiringTaskDriver`/`WiringServiceWiring`；接 P046 指令与 P042/P041 回执、P097 路由、P096 校验；写 4 个 `r2Test`（fake 端口/世界/指令结果）与双语 `architect.wire.lang`；跑 §9；真实放置/连接位/负载按 `04 K10` 记“未实机”+步骤；提交 PR。

## 9. 验证命令
> 在项目根执行；若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.wire.*" --console=plain
.\gradlew.bat r2Check --console=plain
Select-String -Path (Get-ChildItem src\rtsArchitect\java\com\gtnhrts\rts\architect\wire\exec -Filter *.java) -Pattern "net\.minecraft|net\.minecraftforge|cpw\.mods|org\.lwjgl|com\.gtnhrts\.(?!rts)|JsonParser\.parse(String|Reader)" | Where-Object { $_.Filename -notmatch "^ForgeWire" }
```
期望：编译/`r2Test`/`r2Check` 通过、4 个测试类 0 failed；`rtsPureTest` 不受影响；第 4 条无匹配（MC 触碰仅 `ForgeWireTypeCatalog`/`ForgeWireSignalReader`）。**实机：未做**；真实 GT 电缆/流体管/激光、AE/OC 线缆的放置、连接位、拐角镜、端点仓、交叉不连、负载待核实与恢复由 GTNH 客户端按 `04 K10` 记录实例/版本/存档/步骤/日志，不把无头测试写成实机通过。

## 10. GitHub 交付
- 分支 `pkg/P098-wiring-exec`（从含 P041/P042/P046/P097 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-wire): add receipted wiring placement, readback verification and load unverified state`；PR 标题 `[P098] 布线放置、验证与负载待核实`；标签 `r2` `wave-4` `priority-p1` `module-architect` `wire`；里程碑 `R2 W4`；正文按 `04 §5.2`：26+4+2 文件、任务/参数/放置顺序/回执/回读/交叉/负载/恢复规格、P041/P042/P046/P097/P096 接缝、`025`/`026` 区分、命令输出、未实机+步骤、偏离/未解决；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不直接调 MC 放置/破坏/开窗/点击/合成输入、不写背包/NBT、不模拟右键；不绕过 P041/P042/P046/P097/P096；不新增 `RTS-BLD-*` 或 API 类型；不猜 `cableId`/端口/槽位/主手；不自动回滚已确认放置、不重放未确认/旧 `InstructionId`；不把路由/预检失败做成部分放置或扣料；不把交叉当互连、不把未核实负载写成 `VERIFIED`、不承诺 AE 频道/P2P/逻辑网；不写团队/服务端/网络/权限/MM；不写占位选择/备选方案/排期。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；命令与通过数；实机未做+步骤；偏离/未解决（`P041/P042/P046` 主手就绪入口缺失→`BLOCKED(NEED_SHARED_CHANGE)`；`TaskDriver` 注册入口缺失→`BLOCKED(NEED_SHARED_CHANGE, P018/P021/P008)`；`BuildWorldView` 无方向连接位已由 `WireSignalReader` 补齐；`loadStates` 证据源缺失则恒 `UNVERIFIED`）；给后继：P112/P108 以 `TaskKind("architect.wire")` 建任务；P103 读回执；P147 用回执验收；P092 接失败后拆除/修复（新任务，不自动回滚）；P096/P097 不得被绕过。
