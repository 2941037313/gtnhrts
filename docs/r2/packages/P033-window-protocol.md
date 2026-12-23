# P033 · 窗口会话协议

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P033 · 窗口会话协议（身份/打开序号/同步/游标/关闭/让出） |
| 模块 / 源集 | `automation` / `rtsAutoCore`（纯 Java 状态机；零 MC/Forge/Gson/旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 / 顺序 / 前置 | P0 / W2 / W2-C / 33；P003（C03 类型）、P029（观察/世界 tick）、P030（itemToken 规范键） |
| 后继影响 | P034、P035（布局/容器类型）、P041（InteractionPort 执行）、P048（证据/诊断）、P049（恢复） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/window/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/window/WindowSessionProtocolTest.java`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.windowproto.lang` |
| 完成后状态 | 纯状态机给出开窗/重试/同步/可点/拒绝/游标归还/让出/关闭决策；P041 照决策发包并生成收据；不读世界、不发包 |
| 契约引用 | C03 §2–§7、§9（`WindowIdentity/WindowSnapshot/ClickOp/ClickReceipt/CloseReceipt`、`SessionState`、`ClickStatus`、`CloseStatus/Reason`、`RTS-INT-*`）、`02 §7`、`04 §4`、`09 ADR-07` |
## 1. 四层边界
- **做什么**：每个交互会话一个纯状态机：`OPENING→CONFIRMED→CLOSING→CLOSED` 与 `YIELDED/FAILED`；每次 open/重试递增 `openSeq`；校验六元组窗口身份；以“新读数+已同步”判定确认；管理点击 `opId` 账本与读后屏障；给出关窗/让出前的游标归还计划与关闭门禁。
- **不做什么**：不发包、不读世界/容器/玩家、不点击、不关窗、不读时钟；不实现 `InteractionPort`/`InteractionSession` 或收据对象（P041）；不解析 itemToken/NBT（P030）；不判可达/站位/寻路（P039/P040）；不实现输入/PlayerControl（P019/P044/P107）；不新增 API 类型/错误码。
- **以什么形式**：`com.gtnhrts.rts.autocore.window` 下每会话一个 `WindowProtocol`（主线程调用、非线程安全）+ 不可变决策/账本 record；消费 C03 类型，返回稳定码；P041 是唯一执行者与收据产出者。
- **做到什么程度**：`WindowSessionProtocolTest` 覆盖 §7 的 11 条边界；同事实序列结果确定；**未实机**；真实开窗/点击/游标/关闭由 P041 按 `04 K10` 实机验证，本包不把无头测试当实机。
## 2. 上下文与接缝（只读）
- 只读：C03 全文（尤其 §3 身份/同步/游标/让出、§6 状态机、§7 错误码、§9 边界）、C02 §2（`itemToken` 仅透传）、`02 §7`、`04 §3–§4`、`09 ADR-07`；P003、P029、P030、P034、P035、P041；不读旧 `GuiClickDriver`/`WalkAndOpenAction` 或研究。
- **P041**：实现 `InteractionPort/InteractionSession`；每会话创建本包 `WindowProtocol(seed, config)`，把只读 `WindowSnapshot` 交给 `onSnapshot`/`tick`/`onWindowLost`；只有 `authorizeClick` 返回 `allowed` 才可发点击；`markSent` 必须在实际发出后调用；`recordResult` 以服务端回执/读回为准；收据与 `diagnosticCode` 由 P041 组装。
- **P034/P035/P031**：提供 `containerType`（稳定注册 ID，如 `vanilla.chest`）、`expectedLayoutDigest`、槽位 `role/maxStack` 与 `WindowSnapshot`；P041 只把与当前尝试对应的服务端开窗/同步证据标为当前 `openSeq`，旧窗口/旧读数保留旧 `openSeq`；未知容器类型不 open，或由本协议判 `005`。
- **缺口处理**：C03 未定义独立“服务端开窗事件”字段，本协议以 `WindowSnapshot.fullySynced==true` + `Observation.confidence∈{CONFIRMED,OBSERVED}` + `observedAtTick>=当前尝试 startedAtTick` + 身份全等作为确认证据；固定 tick 永不作为证据。若 P041/P034 无法提供 `windowId/openSeq/layoutDigest` 或新鲜读数 → 停报 `BLOCKED`，不由本包猜。
## 3. 精确写集（只新增；其余禁止）
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/window/{WindowPhase,WindowProtocolConfig,OpenAttempt,WindowOpenDecision,WindowReadDecision,ClickDecision,ClickLedgerEntry,CursorRestoreStep,WindowCloseDecision,WindowYieldDecision,WindowTickDecision,WindowProtocol}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/window/WindowSessionProtocolTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.windowproto.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.windowproto.lang
```
- 语言片段只放 `rts.automation.windowproto.code.<NNN>`（004/005/006/007/008/010/011/016/018），双语言同键、UTF-8 无 BOM；不改其它 `automation.*.lang`、配置/语言总表。禁止：改 `build.gradle.kts`/`rtsApi`/P003/P029/P030/P034/P035/P041/P048/P049/旧源码/旧测试/CI/`VERSION`/`docs/r2` 其它文件；新增依赖或跨模块类型；纯模块 import MC/Forge/Gson；直接持有 `Container/GuiContainer`。
## 4. 契约与类型（FQCN = `com.gtnhrts.rts.autocore.window`）
引用不重定义：C03 `InteractionTarget/OpenPolicy/WindowIdentity/WindowSnapshot/WindowSlot/CursorView/SlotRole/ClickOp/ClickKind/ClickStatus/CloseReason/CloseStatus`、`api.world.Observation/Confidence`；不 import `automation.*`/MC。

| 类型 | 字段/签名 | 语义 |
|---|---|---|
| `enum WindowPhase` | `IDLE, OPENING, CONFIRMED, CLOSING, CLOSED, YIELDED, FAILED` | 会话状态；与 C03 `SessionState` 同值域（`IDLE` 为本协议初态，未 open 不进 C03 会话） |
| `record WindowProtocolConfig(int maxTrackedOps, int maxCursorSteps)` | `defaults()`=`256/8`；均 >0 | 会话级上限；超限 fail closed |
| `record OpenAttempt(long openSeq, InteractionTarget target, OpenPolicy policy, String expectedLayoutDigest, long startedAtTick, int attemptNumber)` | `openSeq>0`；`attemptNumber>=1`；`expectedLayoutDigest` 非空；`startedAtTick>=0` | 当前打开尝试；重试换新 `openSeq`/`startedAtTick` |
| `record WindowOpenDecision(WindowPhase phase, long openSeq, int attemptNumber, boolean retryOpen, String code, String messageKey)` | `code` 可空；`messageKey` 可空 | `beginOpen`/`tick` 结果；`retryOpen=true` 时 P041 须用新 `openSeq` 重发开窗 |
| `record WindowReadDecision(WindowPhase phase, boolean clickable, boolean fresh, boolean identityMatched, boolean synced, WindowIdentity identity, String code, String messageKey)` | `identity` 可空 | 一次读数/窗口丢失的结果；只有 `phase==CONFIRMED && clickable` 可点 |
| `record ClickDecision(boolean allowed, boolean replay, String code, String messageKey, String opId, WindowIdentity expectedWindow)` | `replay=true` 仅 `018` | 点击预检结果；`allowed=false` 时 P041 回 `NOT_SENT` 收据并带 `code` |
| `record ClickLedgerEntry(String opId, boolean sent, ClickStatus status, int acceptedCount, long atTick)` | 不可变 | 每 `opId` 一条；`NOT_SENT`=未发；`UNKNOWN`=已发无证据；首结果为准 |
| `record CursorRestoreStep(int windowSlot, SlotRole role, int amount, int maxStack)` | `windowSlot>=0`、`amount>0` | 关窗前合法的 PLACE 归还步；P041 用新 `opId` 执行并回读 |
| `record WindowCloseDecision(CloseStatus status, boolean closeAllowed, boolean cursorPending, String code, String messageKey, List<CursorRestoreStep> restorePlan)` | 集合不可变 | `close`/`onClosed`/`onWindowLost` 结果；`closeAllowed=true` 才可发关窗 |
| `record WindowYieldDecision(WindowPhase phase, String trigger, boolean abortedPending, boolean cursorPending, boolean cursorBlocked, String code, String messageKey)` | `trigger` 为 `player_takeover/esc/ui_open/pause/emergency` 短标记 | 让出结果；不点击/不关窗；`cursorBlocked` 记 `010` 证据 |
| `record WindowTickDecision(WindowPhase phase, boolean retryOpen, long openSeq, String code, String messageKey)` | `retryOpen` 同前 | `tick` 超时/重试结果 |
| `final class WindowProtocol` | `WindowProtocol(long initialOpenSeq, WindowProtocolConfig config)`；`beginOpen(InteractionTarget, OpenPolicy, String expectedLayoutDigest, long tick)`；`tick(long)`；`onSnapshot(WindowSnapshot, long)`；`onWindowLost(long)`；`authorizeClick(ClickOp, long)`；`markSent(String, long)`；`recordResult(String, ClickStatus, int, long)`；`yieldToPlayer(String, long)`；`close(CloseReason, long)`；`onClosed(long, CursorView)`；只读访问 `phase/openSeq/identity/policy/attempt/ledger/latestSnapshot` | 每会话一实例；`initialOpenSeq` 由 P041 以进程内单调种子传入（新会话必须大于旧值）；`beginOpen` 后首个 `openSeq=seed+1`；`onWindowLost` 返回 `WindowReadDecision(FAILED,006)` |
- 方法语义：`markSent` 仅对已授权且未发的 `opId` 生效（置 `sent=true/status=UNKNOWN`）；`recordResult` 仅对已发且 `status==UNKNOWN` 的首个结果生效，重复/未知/未发返回 false 且不改账本；`onClosed` 仅 `CLOSING` 生效。`beginOpen` 仅 `IDLE` 可调用；空值/非法参数抛 `IllegalArgumentException`，其余环境失败一律返回决策码、不抛。
## 5. 实现规格
- **输入输出**：输入为 C03 值对象/事实与调用方 tick；输出为不可变决策/record；不读系统时钟、随机、文件、网络；`tick` 由 P041 传入（同事实序列可重放）。
- **状态**：`phase`、`attempt`、`openSeq`、`confirmedIdentity`、`latestSnapshot`、`openedAtTick`（当前尝试首次见到服务端窗口）、`lastSentTick`、`awaitingRead`、`failureCode/yieldTrigger`、`ledger`（有界）；无静态可变字段；`ledger/restorePlan` 返回副本。
- **算法**：`beginOpen` 校验并进入 `OPENING`（attempt=1）；`tick` 仅在 `OPENING` 结算超时并可重试；`onSnapshot` 按 §6 身份/新鲜/同步判定确认或失败，`CONFIRMED` 下只更新读数并清读后屏障；`authorizeClick` 按固定顺序预检并登记 `opId`（先登记后判断，任何被拒 `opId` 也已烧毁，不可重放）；`close` 按游标门禁产出 `CLOSING` 或归还计划；`yieldToPlayer` 立即 `YIELDED`。
- **错误**：`004` 未确认/同步超时/开窗超时/预测窗口；`005` 身份不符/错窗/槽越界/布局或槽数不符；`006` 窗口丢失/已关闭后操作；`007` 读数过期/未同步/槽内容与期望不符/读后屏障未清；`008` 本地点击前置不合法（游标、目标槽角色/容量、按钮/种类不支持）；`010` 游标无合法位/步数上限；`011` 已让出；`016` 容器类型/布局未验证（P041 传入空 `expectedLayoutDigest` 或 adapter 报不支持时由 P041 映射，本协议不猜）；`018` 同 `opId` 重复/账本满；不新增错误码；`messageKey=rts.automation.windowproto.code.<code>`。
- **线程**：`WindowProtocol` 全部方法 `@MainThread`（P041 主线程调用）；纯数据、无阻塞、无后台线程；不保存 `Container/GuiContainer/ItemStack`；会话结束/让出后实例可丢弃，恢复必须新实例/新 `openSeq`/重读。
## 6. 算法预置（窗口身份/同步/游标/关闭）
- **窗口身份**：六元组全等 `(target, containerType, windowId, openSeq, slotCount, layoutDigest)`；`target`=维度+坐标+面；`containerType` 必须等于 `target.expectedType()`；`layoutDigest` 必须等于 `expectedLayoutDigest`；`slotCount>0` 且等于 `snapshot.slots().size()`；`windowId!=0`；`openSeq==当前 attempt.openSeq`。任一不符：`OPENING` 中若 `identity.openSeq<当前 openSeq` 且读数新鲜 → 视为旧窗口残留，按 `007` 忽略不确认；`identity.openSeq>当前` 或其它字段不符 → `FAILED(005)`；`CONFIRMED` 后任一不符 → `FAILED(005)`（`windowId==0` → `FAILED(006)`）。身份变化立即不可点、清 `awaitingRead`、不关闭他人窗口。
- **同步**：确认证据=`observedAtTick>=attempt.startedAtTick` 且 `Observation.confidence∈{CONFIRMED,OBSERVED}` 且 `fullySynced==true` 且身份全等；固定 tick、`fullySynced=false`、预测窗口（`windowId==0`）、旧读数均不确认。首次见到合法服务端窗口但未同步记 `openedAtTick`；`tick` 时 `tick-openedAtTick>syncTimeoutTicks` 走同步超时，`tick-startedAtTick>openTimeoutTicks` 走开窗超时；两者均在该尝试 `attemptNumber<maxOpenAttempts` 时递增 `openSeq` 并以 `retryOpen=true` 开新尝试，用尽 → `FAILED(004)`（detail `openTimeout/syncTimeout` 进 P041 诊断）。
- **游标**：`cursor.count==0`（空 token 归一为空串）才可关窗；有物时只生成合法 `PLACE` 归还步：候选槽 `role∈{PLAYER,HOTBAR,NORMAL}`（排除 `RESULT/CRAFT_OUT/CRAFT_IN/OUTPUT/ARMOR/FLUID/UNKNOWN`）；可放条件：空槽 `count==0 && token为空`，或同 token 且 `count<maxStack`；顺序 `(PLAYER/HOTBAR 同 key 有餘量 → PLAYER/HOTBAR 空槽 → NORMAL 同 key 有餘量 → NORMAL 空槽)`，各组 windowSlot 升序；每步 `amount=min(remaining, maxStack-count)`，最多 `maxCursorSteps` 步；总容量不足或步数超限 → `CURSOR_PENDING`+`010`（不关窗、不丢地、不产生 `DROP`/`-999`）；容量足够且步数内 → `CURSOR_PENDING`+`restorePlan`、`closeAllowed=false`、状态留 `CONFIRMED`；P041 逐步 `PLACE` 后**重新读**再 `close`。让出（`yieldToPlayer`）永不点击：游标有物只记 `cursorPending=true`（`cursorBlocked` 由上述容量计算得出），不视为已存。
- **关闭**：`close` 仅在 `CONFIRMED` 且最新读数身份全等、新鲜、`fullySynced`、游标为空时 `closeAllowed=true` 并转 `CLOSING`；读数过期/未同步 → `CURSOR_PENDING`+`007`、不关窗；身份不符 → `WRONG_WINDOW`（`006`/`005`，必要时转 `FAILED`）；`CLOSING` 中 `onClosed(tick, cursor)` → `CLOSED`，若观测游标仍有物 → `cursorPending=true`+`010`（不记成功/不记已存，P048 记录证据）；重复 `close`（`CLOSING/CLOSED`）→ `ALREADY_CLOSED`、不重复发包；对 `YIELDED/FAILED/OPENING/IDLE` → `NOT_OWNED`，绝不关闭玩家自己的窗口。
## 7. 边界表（11 条；`WindowSessionProtocolTest` 逐条覆盖）
| # | 输入/触发 | 必须结果 |
|---:|---|---|
| 1 | `beginOpen` 后先喂入 `observedAt<startedAt` 的旧读数；再喂固定 tick/`fullySynced=false`；最后喂新鲜全等且同步完成读数 | 旧读数按 `007` 忽略、不失败；未同步不确认、不可点；新鲜同步后 `CONFIRMED/clickable=true` |
| 2 | 只有 `windowId==0` 的预测窗口；或超时无窗口 | 预测窗口永不确认/不可点（`004` detail `predicted`）；`tick` 超 `openTimeoutTicks` → `retryOpen=true` 且 `openSeq` 递增；第 `maxOpenAttempts` 次耗尽 → `FAILED(004)` |
| 3 | 服务端窗已出现但 `fullySynced=false`，一直不同步 | 记 `openedAtTick`；超 `syncTimeoutTicks` → 新 `openSeq` 重试；重试用尽 → `FAILED(004)`；期间 `clickable=false`、`authorizeClick` 拒绝 |
| 4 | 六元组任一字段不符：target/type/windowId/openSeq/slotCount/layoutDigest；`OPENING` 收到旧 `openSeq` 读数；`CONFIRMED` 后收到旧 `openSeq` | `OPENING` 旧 `openSeq` 按 `007` 忽略；其余不符 → `FAILED(005)`、不可点、`awaitingRead` 清；`CONFIRMED` 后收到任何不符 → `FAILED(005)` |
| 5 | `CONFIRMED` 后读数 `windowId==0`/窗口消失；`onWindowLost` | `FAILED(006)`；已发未结 `opId` 保持 `UNKNOWN/TIMEOUT` 不重放；`close` 返回 `NOT_OWNED`；后续点击 `006` |
| 6 | 未 `CONFIRMED` 点击；`awaitingRead=true` 时新 `opId`；`expectedWindow` 不符；槽越界；期望 token/count 与当前槽不符 | 依次 `004`、`007`（detail `readRequired`）、`005`、`005`、`007`（detail `slotChanged`）；均 `NOT_SENT`、不发送、`opId` 已登记；同 `opId` 再提交 → `018`、`replay=true`、不发送 |
| 7 | 正常点击：授权→`markSent`→`recordResult(ACCEPTED/PARTIAL)`；未读回再点；读回后再点 | 首结果记入账本（`PARTIAL` 记实际 `acceptedCount`）；未读回时新点击 `007`；读回 `observedAtTick>=lastSentTick` 后清屏障，新 `opId` 可点；`TIMEOUT/UNKNOWN` 不记成功 |
| 8 | 重复结果/未知 `opId` 结果/未发 `opId` 结果；账本超 `maxTrackedOps` | 返回 false、首结果不被覆盖、不改账本；账本满时新 `opId` 拒绝 `018`（detail `ledgerFull`）、不发包、不挤掉旧账 |
| 9 | 关窗前游标 16，玩家槽有 16 空位；`close` → 执行 `PLACE`+回读游标空 → 再 `close` | 首次 `CURSOR_PENDING`、`closeAllowed=false`、`restorePlan` 指向该玩家槽、状态仍 `CONFIRMED`；回读为空后 `closeAllowed=true/CLOSING`；`onClosed` → `CLOSED` |
| 10 | 游标 64，窗口只有 `OUTPUT/RESULT/ARMOR/FLUID/UNKNOWN`/满槽；或容量足够但需超过 `maxCursorSteps` | 均 `CURSOR_PENDING`+`010`、不关窗、`closeAllowed=false`；归还计划排除禁用角色、绝不产生 `DROP`/`-999`；顺序为玩家同 key→玩家空槽→容器同 key→容器空槽，同组 index 升序 |
| 11 | `CONFIRMED` 下 `yieldToPlayer`（有未发/已发点击、游标有物）；`CLOSING` 重复 `close`、`CLOSED` 再 `close`、`YIELDED/FAILED/OPENING` 调 `close`；关窗时读数过期；`onClosed` 观测游标有物 | 让出：立即 `YIELDED`、未发丢弃、已发保持未知、不点击不关窗、`cursorPending` 如实（无位 `cursorBlocked` 记 `010`），之后点击 `011`、`close`→`NOT_OWNED`，恢复须新实例/新 `openSeq`/重读。关闭：重复/已关→`ALREADY_CLOSED` 不重发包；非己窗→`NOT_OWNED`；过期→`CURSOR_PENDING`+`007` 不关窗；`onClosed` 见游标有物→`CLOSED`+`cursorPending`+`010` 不记成功/已存 |
## 8. 施工步骤
1. 读 C03 §3/§6/§7/§9 与 P003/P034/P035/P041 落盘说明；若 `WindowSnapshot` 缺 `fullySynced`/`Observation` 字段或 P041 无法提供 `expectedLayoutDigest`/当前 `openSeq` 证据 → 停报 `BLOCKED`/`NEED_SHARED_CHANGE`，不改契约。
2. 落 `WindowPhase`/`WindowProtocolConfig`/`OpenAttempt` 与各决策 record；先写 `WindowIdentity` 全等与状态迁移表。
3. 实现 `WindowProtocol`：open/retry → sync/read → click ledger → cursor/close → yield；固定检查顺序（§5），把超时注入 tick，不用墙钟。
4. 写 `WindowSessionProtocolTest`（正常链路→身份/同步/重试/点击重放→游标/让出/关闭；用构造的 C03 值对象，不依赖 MC/屏幕/文件/随机），落双语 `automation.windowproto.lang`，运行 §9，记录输出后提交 PR；实机未做（纯状态机）。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.window.WindowSessionProtocolTest" --console=plain
```
期望：`BUILD SUCCESSFUL`；`WindowSessionProtocolTest` 全部通过、0 failed；`rtsPureTest` classpath 无 MC/Forge；`rtsAutoCore` 无 Gson/旧代码 import。
## 10. GitHub 交付
- 分支 `pkg/P033-window-protocol`（从含 P003/P029/P030 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-window): add pure window session protocol`、`test(r2-window): cover identity, sync, cursor and close boundaries`。
- PR 标题 `[P033] 窗口会话协议`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2` 列出写集、状态机/决策表、测试输出、未实机、给 P041 的调用顺序与 `WindowIdentity` 标记规则、遗留接缝（P034/P035 布局、P048 证据）。
## 11. 红线与回执
- 红线：只写 §3；不改 C03/P003/P029/P030/P034/P035/P041/P048/P049；不改构建/CI/旧代码/他人语言片段；不新增 API/错误码/状态枚举值；不读世界/时钟/随机/磁盘，不发包/不点击/不关窗/不关玩家窗口；不把固定 tick 当同步证据、不重放旧 `opId`、不把光标物品当已存、不丢地/`-999`、不猜身份/槽位。
- 回执（`04 §5.4`）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过/失败数；实机未做（纯状态机）；偏离/未解决（含 C03 同步证据缺口时的 `BLOCKED`、P041 标记 `openSeq` 规则）；给后继：P041 只按决策执行；P034/P035 提供 `containerType/expectedLayoutDigest/WindowSnapshot`；P048 只读决策码与账本证据，不另造窗口状态。
