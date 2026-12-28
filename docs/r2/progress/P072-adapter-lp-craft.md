# P072 · LP 取料/订单、恢复与不撤单 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE（真实 LP 环境/发单/物理 `.order` 文件宿主适配）**；待山楂终审，不自行 merge/push。
- 执行者：豆沙；分支/worktree `pkg/P072-adapter-lp-craft` @ `.agents/worktrees/P072-adapter-lp-craft`，创建基线 `9c777a48`（含 P037/P042/P043/P048/P049/P064/P067/P070/P071 等），已无冲突 rebase 至最终验证基线 `ef7d7462`（含 P089）；提交见 git log 与最终回执。
- 写集严格按 P072 §3：**21 代码/测试/语言路径 + 本交接 =22 新增文件**，无既有修改：纯 `autocore.production.lp` 7（package-info/LpEnvGate/LpOrderTracker/LpOrderFile/LpArrivalPolicy/LpRestartPlanner/LpNoCancelPolicy）；automation `automation.production.lp` 6（package-info/LpRequestPort/LpTableReader/LpOrderFileStore/LpArrivalVerifier/LpEvidence）；纯测4（LpOrderState5/LpOrderFile4/LpRestart4/LpNoCancel4 =17 @Test）；r2测2（RequestTableOrderFile5/LpOrderRecovery6 =11 @Test）；en_US/zh_CN `automation.production.lp.lang` 各8同键；本交接。不改 API/P037/P064/P042/P043/P048/P009/build/CI/旧码/旧 RequestTable*/Orders/旧订单目录/他包。

## 1. 已实现（A 级 neutral 端口/fake/fail-closed）
- `LpEnvGate`：仅六事实 lpLoaded/sourceDrawer/ordinarySolid/workspaceAllowed/connectedSupplyPipe/requestTableLoaded 全 true 才 allowed；null/任一false→`RTS-EXEC-021`，不写文件不发包。
- `LpOrderFile`：纯 RTS-neutral `.order` 模型（orderId/worldKey/playerKey/itemKey/remaining/tablePos/createdAtTick），校验控制字符/长度/remaining≥0；v1 Base64 字段编码/严格8段解码，未知版本/字段/非法Base64/坐标/负数拒绝；`from/matches`按所有身份/remaining/createdAt匹配；**不声明现有LP能消费**，不调用真实文件IO，无 delete/cancel/write 方法。
- `LpArrivalPolicy`：冻结 `QUIET_TICKS=4/INSUFFICIENT_QUIET_TICKS=20/TIMEOUT_TICKS=600/SLOT_COUNT=27`；`arrival`只接受 receiptConfirmed且delta>0、delta≤remaining，否则不扣或`RTS-RES-017/RTS-EXEC-008/009`；确认量后remaining减、归零FULFILLED，否则PARTIAL（满包RES016）；零进展不产收据/不扣减；`tick` SUBMITTED满4→AWAITING、PARTIAL非满包满4可回AWAITING、提交/最近进展后满600→TIMEOUT保留remaining、20tick标insufficient；无CANCELLED。
- `LpOrderTracker`：单订单纯 reducer；RECORDED→SUBMITTED→AWAITING→PARTIAL↔AWAITING→FULFILLED；只 `markSubmitted` 一次（二发030）；到货仅确认增量才变更record；满包已取>0→PARTIAL停手；TIMEOUT保留全字段；窗丢失→WINDOW_INTERRUPTED；`recover(true)`只恢复原orderId/remaining/created/lastConfirmed和originalCount→AWAITING/PARTIAL，不新建不重发；无 cancel/delete/resend/resubmit/replay 方法。
- `LpRestartPlanner`：匹配 persisted `LpOrder` 与 `LpOrderFile`+sameWorld/samePlayer/sameTable/orderEvidencePresent；缺失/损坏/身份不符→recoverable false `RTS-EXEC-021`保留原单不猜；env/table不可用→WINDOW_INTERRUPTED保留原单；AWAITING/PARTIAL/WINDOW_INTERRUPTED恢复AWAITING/PARTIAL同remaining；RECORDED无发送证据→STALE/023绝不补发；FULFILLED/TIMEOUT/STALE保持terminal；`resubmit/newOrder/deleteFile`恒false。
- `LpNoCancelPolicy`：取消/暂停/急停请求仅`newActionsStopped=true/orderRetained=true`，在途AWAITING/PARTIAL等保留原state/remaining且needsAttention；`ORDER_OUTSTANDING=RTS-EXEC-023`；无 CANCELLED 枚举/无删除撤单/不伪完成。
- `LpRequestPort implements LpPort`：只经注入 neutral `Environment/Transport/ArrivalSource/Supplies`+`LpOrderFileStore.AtomicFiles`+只读 `LpTableReader`，**不 import/调用真实LP网络/MainProxy/PacketHandler/RequestSubmitPacket/旧RequestTable*，不写物理文件/不读旧订单目录**。
  - `draftFromPlan(Plan)` 只读 P064 落盘 `Plan.status()==READY`、`plan.goal().key()/amount()`直接构造RECORDED；不合格返回Optional.empty，不重算/不改Plan。
  - `submit(draft)` 仅RECORDED；已有在途（SUBMITTED/AWAITING/PARTIAL/WINDOW_INTERRUPTED）拒绝第二单`RTS-EXEC-023`且不写不发；环境未过→STALE021零文件零发送；先 `LpOrderFileStore.write` 注入原子写+读回验证→可选 Supplies.reserve→`tracker.markSubmitted`→`Transport.submit`一次；文件写/读回/transport失败→STALE021留文件证据，不补发；成功后记录唯一active。
  - `poll(orderId)` 用注入tick（无墙钟/线程），经 `LpTableReader.observe` 只读P037 Gateway；27槽/windowConfirmed/windowId/slotCount/diagnostic全确认才算可用，否则 tracker.onTableLost→WINDOW_INTERRUPTED/021；恢复仅重核环境+tracker.recover，不再写文件、不transport、不重复reserve；到货经 `ArrivalSource` →`LpArrivalVerifier`确认增量→tracker.onArrival→可选 Supplies.confirm一次；未确认/零/负增量不扣；满包停；timeout由tracker tick置TIMEOUT022保留；不自动删文件/撤单/重发；terminal后同一orderId poll返回原结果。
- automation辅助：`LpTableReader`只读包装 P037 `LpRequestTableGateway`，resolver全部注入，异常/空→Optional.empty；`LpOrderFileStore`只有 read/write+读回，拒绝覆盖不同订单内容/同内容幂等，无 delete；`LpArrivalVerifier`从三处注入实读增量(receiptConfirmed+drawerDrop/tableRise/playerRise)验证，取min(drawerDrop,max(tableRise,playerRise))，未确认008/零009/负RES017，不将点击或假设计到货；`LpEvidence`稳定键清洗+同orderId/tick/delta SHA-256去重ID（不存原payload），无日志/IO。

## 2. 验证

- 定向纯 `rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.lp.*"`：**17/17 PASSED**（LpOrderState5/LpOrderFile4/LpRestart4/LpNoCancel4）。
- 定向 r2 `r2Test --tests "com.gtnhrts.rts.automation.production.lp.*"`：修正600tick边界fixture后 **11/11 PASSED**（RequestTableOrderFile5/LpOrderRecovery6；真实 P037 Gateway类型/P037 order/Plan类型，全neutral fake Environment/Transport/Arrivals/Supplies/AtomicFiles/Gateway；无真实LP/磁盘）。
- 生产真实编译：`compileRtsAutoCoreJava compileRtsAutomationJava` BUILD SUCCESSFUL（基9c777a48镜像）。
- 整树最终验证（rebase `ef7d7462` 后只读同步WIP到当前可写镜像，`r2Check --offline --no-daemon --console=plain`）：**BUILD SUCCESSFUL in 7m22s exit0**；`rtsPureTest` **319 suites / 1352 tests / 0 fail/error/skip**，`r2Test` **265 suites / 1246 tests / 0 fail/error/skip**，合计 **2598 PASSED / 0 FAILED**；相对main基线2570/0净增28（纯17+r2 11），P016 ArchUnit/语言8键/源规则全绿。未实机/未打包。

## 3. 如实缺口/偏离

1. **真实 LP 环境/发单/物理 `.order` 文件宿主未落盘 NEED_SHARED_CHANGE**：虽然 `rtsAutomation` compileClasspath可见 LogisticsPipes 1.5.39-GTNH jar（LPConstants/LogisticsSolidTileEntity/IGuiOpenControler/PacketHandler/RequestSubmitPacket/MainProxy实际存在），但 P037 只提供 neutral `LpRequestTableGateway/Provider`只读27槽和P009 `LpOrderStore/Tracker`记录，未提供真实LP已加载/抽屉源/普通固体/工作区允许/相连管道/请求桌环境、实际发单/撤回（本包不撤）、物理 `.order` 真实语法/路径/原子写读回/LP消费、抽屉-桌面-背包基线实读。P072坚持A级neutral+fake/failclosed：真实 LpRequestPort Transport/Environment/ArrivalSource/Supplies/AtomicFiles 必须由后继P147/真实宿主适配；缺失→环境021不写不发，或注入fake仅无头验证，不冒称真实LP可下单/实机。`LpRequestPort`无真实LP import/无网络副作用/无磁盘写。
2. **P037记录映射未直接接线**：本包读取真实P037 Gateway类型；未构造P037 `LpOrderStore/Tracker`（P009记录非`.order`）也不重定义其类型；`LpEvidence.dedupId(orderId,tick,delta)`提供稳定去重键。真实宿主需要把P037 LpOrderRecord与P072 LpOrder同orderId映射：同tid/dedup不双计、只取确认增量；该映射与P042/P043持久执行未真实接入，属host集成缺口。
3. **ReservationLedger真实SUPPLY仅接口预留**：`LpRequestPort.Supplies`是neutral reserve/confirm薄端口，测试fake计数；未直接实例化 `api.ledger.ReservationLedger.createClaim/deliverClaim/consumeClaim`（需要在真实任务上下文注入 parent/child/TaskId/claimId/ResourceKey/单位；本包不改API），真实宿主薄委托未落盘。提交前reserve失败→不发包；到货只按确认增量confirm；不写账本自身。
4. 真实 P037 `LpOrderStore/Tracker` 的P009 CAS已有自己dedup/恢复规则（其20tick不足仅常量/EXEC023），P072 ArrivalPolicy/Reaper是冻结常量独立策略，**不保证与P037 tracker的quiet/partial→awaiting细节逐项等价**；真实host若选P037 tracker作为底层需协调映射，本包不调用/不改P037。LpOrderFileStore的改文件编码为RTS-neutral v1，不是旧LP格式，不声明LP可消费。
5. `LpRequestPort.poll`仅以注入transport成功返回作为已发包（neutral transport负责真实宿主发送成功证明）；无真实server ack。`LpArrivalVerifier`只以注入三处实读确认增量为准，未接真实抽屉/背包/桌面读取。取消/暂停/急停只能经 `LpNoCancelPolicy`调用，不在LpPort接口；不自动回滚/不自动取消/不删除文件/不新建重发；无真实app层task取消接线。
6. P064仅消费公开Plan.goal/READY做draft；未调用planService.preview/submit/recompute/cancel、不改Plan、不重建计划；P064新增真实target/替代视图未逐项接线。无新RTS错误码/API/语言外资源；未实机/未打包/无独立reviewer。

## 4. 实机/后继步骤（未做）

P147/真实宿主实现 neutral 端口：校验LP加载/抽屉/固体/工作区/管道/请求桌；仅通过真实LP公开安全发送封装（不复制旧RequestTable*/MainProxy内部逻辑）发一次请求，真实 `.order` 仅由宿主原子写+读回+不覆盖/不删除；三处实读确认抽屉减/桌面出现/背包增；真实600t超时/满包部分/断窗/重登/取消不撤单；连续观察无头仅fake不能替代。
