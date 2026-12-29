# W8 独立复核记录 · rewrite-v2 第一步追赶

**复核者：** `w8-reviewer`（独立于实现者；只读代码 + 独立跑门禁；未改产品/测试/构建/文档；未打包/安装/提交）
**复核对象：** `w/catchup-step1` @ `2583a96ccdbf619683bde4afda6c131f4d074640`（冻结于 2026-12-30 00:06:31 HKT；最后产品/测试编辑 00:04:43）
**当前最终 tip：** `1ea287882c334ae4cff16c487214ae6a4c48f34b`（= `2583a96c` + 1 行 rearm 收紧，见下“复核后追加”）
**结论：** **PASS_WITH_BLOCKERS**

> 唯一开放的阻断门禁是**实机门禁（计划 §6.2）**：S01–S10 全部 `NOT_RUN`（未打包/未安装/未启动 GTNH 客户端）。因此本步不能宣称“真实闭环完成/已实机/已追平 0.2.8”；文档已如实标注。冻结树上**未发现未关闭的代码级阻断项**。

## 1. 复核时的门禁读数（冻结树）

| 命令（workdir `R:\`） | 时间 HKT | 结果 | 计数 |
|---|---|---|---|
| `r2Check --offline --no-daemon --console=plain`（复核者 fresh） | 00:08:58–00:09:50 | BUILD SUCCESSFUL | rtsPureTest fresh **1435 / 0 fail**；r2Test UP-TO-DATE（lead 00:05:35–00:06:31 同树运行） |
| `r2Test --tests 'com.gtnhrts.rts.*' --tests 'com.gtnhrts.forge.ui.*'`（复核者强制 fresh） | 00:09:58–00:10:52 | BUILD SUCCESSFUL | **1749 / 0 fail / 0 error / 0 skip**（363 suites） |
| `r2Test --tests 'com.gtnhrts.rts.step1.*'` | 23:46–23:47 | BUILD SUCCESSFUL | 14 classes / **115 / 0 fail** |

复核者注：00:07–00:08 一度出现 `ClassNotFoundException`（与同目录另一个 `jar`/Gradle 构建并发竞争 `build/` 输出），属环境并发而非断言失败；干净复跑全绿。lead 在最终 tip 上再次全量 `r2Check`（00:13:50–00:15:23）：**BUILD SUCCESSFUL，rtsPureTest 1435/0，r2Test 1749/0**。

## 2. 复核期间发现并已修复的阻断级问题（均独立复查）

1. **UI 打开时仓储命令被拒（S01/S02 不可达）**：打开指挥官触发 `GuiOpenEvent` → `WAITING_PLAYER`；原 `readySession` 要求 AUTO。修复：`Step1StorageService.commandAllowed()`（AUTO/PLAYER/WAITING_PLAYER/PAUSED 可受理，STOPPED 拒绝）；`Step1StorageCommands.onAccepted` → `Step1Runtime.markExplicitStart`；`rearmAfterExplicitOrder` 仅在关屏后重入 AUTO。测试 `Step1StorageCommandsTest` 更新并通过。
2. **S04 订单 fetch 不刷新 W3 库存**：`automation.fetch` 是普通 flow 指令（非 `step1.storage_transfer` 任务），`playerStock` 保持取料前 → 重复取料/耗尽 `MAX_FETCH_ROUNDS`。修复：`OrderFetchSync` → `Step1StorageService.syncAfterOrderFetch`（confirmed-class 读回+`applyStock`；UNCERTAIN invalidate；结算 STOCK 预留）；`CraftOrderDriver.onInstructionResult` 调用；`Step1Runtime.afterSchedulerTick` 在订单终态 refresh/invalidate。新增 `OrderFetchStockSyncTest`（真实 flow/WindowExecutor(fake bridge)/ledger）：player 7 / chest 57 / 预留 remaining 0，通过。
3. **RECOVERING 取消泄露持久化 STOCK 预留**：`ttl=0` 预留经 Journal 恢复；取消遗留单只取消任务。修复：`Step1StorageService.settleTaskReservations`（loaded→CONFIRMED、未确认→release、仅本任务）；`Step1Runtime.afterSchedulerTick` 在 executor 空闲时结算终态任务。`Step1StorageRecoveryTest` 4/0（完整/部分/他任务不动/命令互斥）。
4. **订单与仓储抢窗**：两驱动共用单一 `WindowExecutor`。修复：存储命令在订单活动时拒绝（`hasActiveCraftOrder`）；`OrderQueueRuntime.blockReason` 增加 `storage_active`（W3 任务活动或任一 RECOVERING 任务）；W3 驱动遇已有窗口等待；`OrderQueueLabels`/`ui.step1.lang` 增加 `storage_active` 标签。

另确认已修：`GesturePlanner` 半栈 `expectedCount` 改为点击前源槽数量；`StorageFlowOrchestrator` 多步同 key `noteInFlight` 按 key 汇总；P016 仅按 C10 例外放行 `forge/mixin/<area>/` 并加 config↔class 一致性断言。

## 3. 未关闭发现（开放项）

**Blocking（门禁级，非代码缺陷）**
- **B1 — §6.2 实机门禁 NOT_RUN**：S01–S10 全部 NOT_RUN；未打包/未安装/未启动客户端。未验证：mixin/refmap 实际应用与真实 C0E/S32/S30/S2F 顺序；46 槽工作台右击逐格/Shift 取结果；真实导航/输入/事件/关屏后 rearm 时序；真实重启与取消预留结算；真实 S01–S10 负例。按 §6.2/§6.4，未获实机证据前不能宣告“第一步完成/真实闭环”。

**Major（live-only 风险，fail-closed，已披露）**
- **M1 — W3 转移前置/后置守恒读客户端 tile/背包 provider 快照，而非 W1 开窗快照**：`readStockFresh`/`finishTransfer`/`StorageTransferDriver.prepare`/`VanillaStorageProvider.read` 读客户端实体；真实“检查库存”后已同步，引导路径 S02 应可用；若箱在检查后被外部改动，真实成功的转移可能被判 UNCERTAIN；未检查/未同步的箱可能读为 0/短缺。fail-closed（不假成功/不丢物），已在 known-limits 披露；建议后续用 W1 窗口快照做守恒或实机验证。

**Minor / Nit**
1. 复核时点曾见“取消立即结算”的旧实现/行号；最终代码已无 `settleCancelledTask`，`afterSchedulerTick` 由 `!executor.isBusy()` 保护，fetch 终态在指令终态后由 driver 同步；无在途立即结算。
2. **已修（`1ea28788`）**：rearm 原仅检查 owner+屏幕，未检查 `reason==GUI_OPEN`；关屏同 tick 手动接管可能被覆盖。现要求 `WAITING_PLAYER + GUI_OPEN`；`PLAYER/MANUAL_INPUT` 优先。
3. 测试缺口：`OrderFetchStockSyncTest` 用 fixture driver 调 `syncAfterOrderFetch`（非经 `CraftOrderDriver` 全链）；`afterSchedulerTick` 的 refresh/invalidate/settle 接线、`orderAction` 取消路径、订单侧 `BLOCK_STORAGE` 未单列测试；rearm 依赖 `Minecraft.currentScreen`，无头不可测。已在 progress §3/§8 如实标注。
4. `RecipePlanSession.order` 对 null/blank origin 默认 `PLAYER_UI`；`RecipePlanCommands` 仍强制 `PLAYER_UI` + 非空 confirmToken；confirmToken 一次性/新鲜度由 UI P108 对话框与 `RecipeActions` 保证（受信 UI 出口，已记录）。
5. `StorageFlowOrchestrator` 为共享 P043 文件，本步仅 15 行 per-key `noteInFlight` 聚合修复；已在 progress §4.7 记录。
6. `Step1Runtime.VERSION="0.2.0.4"` 仅作 status 回退版本，无功能影响。
7. 文档：本次已补 `REVIEW.md`、修正 progress §8 链接与 §4.5 措辞、`storage_active` 测试表述；docs 已随最终提交落盘。

## 4. §6.3 复核点逐项

1. **回执真实？** 结构上真实（S32 接受 + 读回；拒绝需 S32(false)+S30+光标 S2F；预测不算确认；无重放）；**实机 C0E/S32/S30/S2F 顺序未验证（NOT_RUN）**。
2. **W1 观察器越界？** 否——有界只读、observe-only mixin（仅 `forge/mixin/window`）、config/refmap 一致、P016 仅按 C10 例外 + 加检查；不改包/不重放/不读世界。
3. **命令/handler/driver 真注册？** 是——注册一次、owner 明确、无重复；`PlanService` 为真实 session facade；同步命令集完整（`recipe.preview/order`、`step1.storage.check/fetch/deposit`）。
4. **第二执行栈/旧代码？** 否——单一 TaskService/Scheduler/InstructionExecutor/WindowExecutor/输入主机；无旧 TaskManager/旧 Commander UI。
5. **负例不重放/不丢物？** 无头覆盖内：是（拒绝/超时/丢窗/光标/满包/缺料/异格/取消/RECOVERING/预留）；无假成功。残余：M1 读快照、实机负例 NOT_RUN。
6. **未验证/后续步骤写成已完成？** 否——文档明确 NOT_RUN 与后续范围；不宣称 0.2.8。

## 5. §6.4 失败条件判定

- 回执缺失/观察器被禁却称通过：**未触发**（已实现；不称实机）。
- 工作台不支持却称合成通过：**未触发**（46 槽窗口/挂接 + 无头测试；实机 NOT_RUN）。
- 假库存/陈旧预览下单：**未触发**（unknown→UNSUPPORTED；指纹/年龄/submit；测试覆盖）。
- 双击/重试重复下单/点击/丢物：**未触发**（planId/CommandId 幂等、一次性确认、无重放；实机未验）。
- 重启/切世界自动重放/跨世界：**未触发**（RECOVERING 阻断、会话世界作用域、预留结算；测试覆盖；实机未验）。
- 无实机证据却写“已实机/已追平”：**未触发**（文档如实；但实机门禁 NOT_RUN，完成态未成立）。
- 放宽门禁/删测试/恢复旧 UI：**未触发**（P016 扩展；旧本地投影测试随实现替换为真实索引/预览测试；无旧 UI；全门禁绿）。

## 6. 建议收口动作

1. 取得用户对“隔离 GTNH 实例 + 打包/安装”的授权；执行 S01–S10 并回填真实证据（重点：UI 打开→命令排队→关屏 rearm；真实 mixin/refmap 与 S32/S30/S2F；46 槽右击/Shift 取结果；订单 fetch 库存同步；重启/取消预留释放；转移守恒 vs W1 窗口读回；P/Shift+P/`rts2.stop`）。
2. 若需在实机前继续加固：加一个 `CraftOrderDriver` 全链 + 真实 flow/ledger 的无头测试、`afterSchedulerTick`/取消路径测试、`BLOCK_STORAGE` 订单侧测试；W3 转移守恒改用 W1 窗口快照。
3. 实机 PASS_R 前保持本目录与 known-limits 的 NOT_RUN 口径。
