# P041 · 窗口点击执行器与防误操作

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P041 · 窗口点击执行器与防误操作（`P041-window-executor`） |
| 模块 / 源集 | `automation`；仅 `rtsAutomation`（MC 适配；无纯源集新增）；测试 `r2Test`（MC classpath、不启动客户端） |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-G |
| 顺序 / 前置 | 顺序 41；前置 P033（`autocore.window` 会话协议）、P034（原版容器/背包/光标）、P035（模组容器）、P036（AE2 终端）、P037（LP 请求桌） |
| 契约 / 索引 | C03 §3/§4/§6/§7/§9；C01 暂停/急停/让出；C02 §3 收据；`04` K4/K5/K10；`index/packages.csv` P041 行；`P003-api-world-interaction.md` |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/window/**`、`src/test/java/com/gtnhrts/rts/automation/interact/WindowExecutorContractTest.java`、`src/test/java/com/gtnhrts/rts/automation/interact/window/**`；修改：无；不改语言/构建/契约 |
| 后继影响 | P042（转移执行）、P046（动作）、P048（诊断）、P049（恢复核对）、P066、P091、P098 |
| 完成后状态 | `InteractionPort` 由唯一 MC 实现提供：打开/等待/点击/回执/关闭/让出；仅服务端确认且身份全等时可点；拒绝/超时/未知不重放；玩家接管不抢窗；游标不丢地；未确认不记成功 |
| 说明文件 | `docs/r2/packages/P041-window-executor.md` |

## 1. 四层边界

- **做什么**：在 `automation.interact.window` 实现 `api.interact.InteractionPort`（`open/read/click/close/abortPending`），并给同模块提供 `openStorage(StorageRef, OpenPolicy)`；把 P033 协议 + P034–P037 适配器 + MC 窗口/点击/关闭桥接成可测试执行器。
- **不做什么**：不重写窗口协议/身份/重放/游标判定（P033）；不做容器读法/槽位角色/布局摘要（P034–P037）；不规划站位/射线（P040）；不做使用/放置/拆除/攻击（P046）；不读配方/库存预留/账本（P017/P032）；不实现输入所有权与合成输入（P019/P044/P107）；不写 `main`/Mixin/Forge 事件/网络通道；不做团队/服务端。
- **以什么形式**：`WindowExecutor` 为无静态状态的主线程执行器；`WindowGameBridge` 隔离唯一 MC 触碰点（`McWindowGameBridge`），测试用 fake bridge+fake 适配器；不持跨 tick 的 `Container`/`GuiContainer` 引用，只持不可变身份/快照与 `openSeq`/`opId` 记录。
- **做到什么程度**：`WindowExecutorContractTest` 覆盖 §6 全部 11 条边界；`r2Test` 通过；真实客户端开窗/点击/游标/关窗按 `04 K10` 标注“未实机”并给出步骤，不用无头测试冒充。

## 2. 上下文与接缝（只读）

- 只读：C03、`P033`、`P034`–`P037` 落盘说明与 `P003`；`02` §7/§14、`04` K4/K5/K10、`09` ADR-07/19；P012 `Ticker`/`TickPipeline`、P019 `PlayerControl`、P029 `WorldQuery`。不读旧代码，不照抄旧点击/开窗逻辑。
- **P033**：会话 `OPENING/CONFIRMED/CLOSED/FAILED/YIELDED`、`openSeq`、op 准入、身份全等、重放/游标判定以 P033 纯协议为准；P041 只做 MC 侧执行与证据采集，不复制第二套状态机；P033 缺少对“点击准入/重放/游标归位”的纯判定出口时按 `04` §5.4 报 `NEED_SHARED_CHANGE`/`BLOCKED`。
- **P034–P037**：提供 `containerType`/`layoutDigest`/槽位角色、当前窗口与光标快照、点击确认/回滚证据、`StorageRef→InteractionTarget` 映射（含 AE2 终端/LP 请求桌 27 槽与同步条件）；P041 不解析 NBT、不读模组内部类。
- **P029/P019/P012**：`Observation.observedAtTick` 取 `Ticker`、`worldRevision` 取 `WorldQuery.revision()`；`PlayerControl` 只读（`canAutoRun()`、`state().lease()`）；P041 不获取/释放租约、不调 `requestAuto*`。
- **P042/P043/P046/P048**：唯一世界窗口入口为 `InteractionPort`；`openStorage` 供 P042/P043 按 `StorageRef` 打开容器；P046 以 `open`/`click`/`close` 组装动作；P048 只消费收据与证据；P041 不反向依赖它们。

## 3. 精确写集

```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/window/
  package-info.java WindowExecutor.java WindowExecutorPolicy.java WindowSessionRecord.java
  WindowGameBridge.java McWindowGameBridge.java StorageWindowDirectory.java WindowEvidence.java
src/test/java/com/gtnhrts/rts/automation/interact/WindowExecutorContractTest.java   # C03 冻结类名，包 com.gtnhrts.rts.automation.interact
src/test/java/com/gtnhrts/rts/automation/interact/window/WindowExecutorUnitTest.java
```
- 只新增上列文件；不新增语言文件（`RTS-INT-*` 的玩家文案由 P010/P011 统一映射）；`McWindowGameBridge` 是唯一可引用 `Minecraft`/`playerController`/`GuiContainer`/`Container` 的类；禁止改 `rtsApi/**`、P033–P037/P040/P042/P046 文件、`main`、`build.gradle.kts`、旧源码/旧测试。

## 4. 契约与类型

引用不重定义：`api.interact.InteractionPort/InteractionSession/InteractionTarget/OpenPolicy/WindowIdentity/WindowSnapshot/WindowSlot/ClickOp/ClickReceipt/ClickStatus/ClickKind/CloseReceipt/CloseStatus/CloseReason/SessionState`、`api.world.Observation/Confidence/WorldQuery`、`api.nav.PlayerControl`、`api.storage.StorageRef`、`core.runtime.Ticker`、`api.diag` 诊断（经 P010）。

| 类型 | 关键签名/字段 | 语义 |
|---|---|---|
| `WindowExecutor` | `implements InteractionPort`；`open/read/click/close/abortPending`；`openStorage(StorageRef, OpenPolicy)`；`void poll(long tick)`；`boolean owns(InteractionSession)`；`@MainThread` | 每玩家单活动会话；同一时刻至多一个非终态会话；`poll` 由持有者每 tick 调用推进超时 |
| `WindowExecutorPolicy` | `clickTimeoutTicks=20`、`closeTimeoutTicks=10`、`maxSnapshotAgeTicks=2`、`maxSeenOps=256`、`defaultMaxReachMm=4500` | 全部 tick 计数；`OpenPolicy` 的 `openTimeoutTicks=100`/`syncTimeoutTicks=40`/`maxOpenAttempts=3` 以入参为准 |
| `WindowSessionRecord` | `sessionId`、`target`、`state`、`identity`、`openedAtTick`、`openAttempts`、`lastSnapshot`、`receiptByOpId`、`resyncRequired` | 未确认/失败时 `identity` 为 `windowId=0` 占位；`opId` 收据只增不改 |
| `WindowGameBridge` | 发送激活、发送点击、读取实时窗口/槽位/游标、读取实时 GUI/容器标识、关闭自己打开的界面、取适配器证据 | 纯接口；fake 供合同测试；`McWindowGameBridge` 唯一 MC 实现 |
| `StorageWindowDirectory` | `Optional<InteractionTarget> targetFor(StorageRef)` | 由 P033–P037 适配器按 `StorageRef` 解析坐标/面/类型，不猜坐标 |

- **点击映射**：`PICKUP`→mode 0（button 0 左/1 右）；`PLACE`→mode 0（0/1）；`QUICK_MOVE`→mode 1；`SWAP_HOTBAR`→mode 2（button 0..8）；`DROP`→mode 4；`PICKUP_ALL`→mode 6。P041 仅执行 `ClickOp`，不决定业务上该不该点；不使用 `-999`。
- **`expectedItemToken`/`expectedCount`**：被点击槽位在点击前的期望内容（空槽=`""`/0）；须与最近一次 `read` 缓存及实时槽位一致，否则 `NOT_SENT`（`005`/`007`）。`PLACE` 的游标一致性由“最近 `read` 的游标 vs 实时游标 + `maxSnapshotAgeTicks`”校验。
- **`acceptedCount` 语义**：PICKUP=拾起数、PLACE=放入数、QUICK_MOVE=移动数、SWAP_HOTBAR=交换数、DROP=丢弃数（P041 不主动用）、PICKUP_ALL=拾起数；证据不足时不得给 `ACCEPTED`。

## 5. 实现规格

**状态机**：会话 `OPENING → CONFIRMED → CLOSING → CLOSED`；`OPENING → FAILED`；`CONFIRMED → YIELDED`；`CONFIRMED → FAILED`（窗口丢失/身份变化 `006`/`005`）；`CLOSING` 仅在 close 调用内瞬态；游标未归位时保持 `CONFIRMED` 返回 `CURSOR_PENDING`。点击：`CREATED → NOT_SENT | SENT → ACCEPTED | PARTIAL | REJECTED | TIMEOUT | UNKNOWN`；后四类封存 `opId`，只能 `read` 后新 `opId`。关闭：`CLOSED/CURSOR_PENDING/NOT_OWNED/WRONG_WINDOW/ALREADY_CLOSED`；`YIELD` 仅在会话尚未被玩家接管时安全关闭自己的窗口。

**打开/等待**：`open` 先校验目标（`loaded`、类型与适配器 `containerType` 一致、眼到目标中心距离 ≤ `min(target.maxReachMm, policy.defaultMaxReachMm)`、`PlayerControl.canAutoRun()` 且有效租约、无其它活动会话；否则不发送，返回 `FAILED` 会话并记 `001/003/005/011`）。每次尝试：`openSeq++` → 新 `sessionId` → 经 bridge 发送一次方块激活（不连点、不重发同一 `openSeq`）→ 等服务端确认的稳定窗口 + 适配器槽位同步 + `windowId!=0` + 身份六元组全等（坐标/`containerType`/`windowId`/`openSeq`/`slotCount`/`layoutDigest`）→ `CONFIRMED`，否则按 `openTimeoutTicks`/`syncTimeoutTicks` 在 `maxOpenAttempts` 内以新 `openSeq` 重试；用尽或身份不符 → `FAILED`（`004`/`005`/`006`），不点击。`allowReuse=true` 仅复用本执行器已确认的同目标会话，不接管玩家打开的窗口。窗口打开后若发现是其它容器：不点击、记录 `005`，自己打开的关闭，玩家/他人打开的不关并 `YIELDED`。

**点击/回执**：`click` 顺序：① 取当前 tick，先推进超时；② 会话必须 `CONFIRMED`、`windowId!=0`、`fullySynced`、身份全等、实时 GUI/窗口仍属本会话；③ 最近 `read` 存在且年龄 ≤ `maxSnapshotAgeTicks`、无 `resyncRequired`；④ `PlayerControl.canAutoRun()` 且租约有效、无玩家接管；⑤ `opId` 未见过、槽位在界、`expectedItemToken/expectedCount` 与槽位一致；任一不满足 → 不发包，返回 `NOT_SENT` 收据（码 `004/005/006/007/011`），计入 `opId` 封存。通过后发送一次点击并记录 `SENT`；在 `clickTimeoutTicks` 内用适配器证据 + 实时读回判定：槽位/游标变化符合 `ClickOp` → `ACCEPTED`（实际 `acceptedCount`）；只完成部分 → `PARTIAL`（`015`）；有明确服务端拒绝/回滚且无变化 → `REJECTED`（`008`）；无变化且无拒绝证据、或窗口丢失 → 到期 `TIMEOUT`/`UNKNOWN`（`009`；窗口丢失时 `006` 并 `FAILED`）。`ACCEPTED` 也须有读回证据。收据封存后任何再次提交同 `opId` 返回原收据并记 `RTS-INT-018`，绝不发第二次包；`REJECTED/TIMEOUT/UNKNOWN/PARTIAL` 后置 `resyncRequired=true`，必须 `read` 成功后才可新 `opId`。

**防误操作/让出/关闭**：每 tick `poll` 与每次 `read/click/close` 都核对：窗口身份、`fullySynced`、当前 GUI 是否本会话、`PlayerControl`。玩家 `Esc`/开背包/NEI/切窗/接管或 `canAutoRun()==false` → `abortPending`：未发点击不生成包（若已构造则 `NOT_SENT`）、在途点击保留 `UNKNOWN/TIMEOUT` 待读回、会话 `YIELDED`（`011`），不关玩家窗口、不抢焦点、不清玩家游标；恢复须新会话/新 `openSeq`/重读。`close`：仅当实时窗口仍等于本会话身份且本执行器拥有该窗口时可关；关前游标 `count>0` 必须先经合法 `PLACE` 放回背包/快捷栏/本次容器允许格（优先原槽/合法空格），无位 → `CURSOR_PENDING`（`010`）且不关窗、不丢地；关闭后核验窗口已消失/回到玩家背包，返回 `CLOSED`；重复关闭 → `ALREADY_CLOSED`；会话 `YIELDED`/窗口被玩家换成别的 → `NOT_OWNED`/`WRONG_WINDOW`（`011`/`005`），不关玩家窗口。`abortPending` 幂等；对已终态会话重复关闭返回 `ALREADY_CLOSED`。

**错误/线程/证据/幂等**：错误码只用 `RTS-INT-001/003/004/005/006/007/008/009/010/011/014/015/016/018`（`014` 仅表示“已有活动会话/所有权冲突”，不另造码）；`RTS-INT-016` 用于不支持的点击/容器/适配器；不产生 `012/013/017`（归 P039/P044/P021）。全部 `@MainThread`；不建线程、不 sleep、不网络、不落盘；超时只用 tick；不持有静态可变、不跨玩家共享；同一输入事件/opId 幂等；桥/适配器抛异常在边界转 `FAILED`/`NOT_SENT`/`UNKNOWN` 收据 + 诊断，不当作成功。证据键稳定（`session.id`、`window.id/seq/type`、`click.opId/kind/status`、`slot`、`count`、`tick`），不放玩家坐标、聊天、token。

## 6. 边界条件表（11 条，对应 C03 §9 #1/#2/#4–#9/#11/#12/#18）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 本地预测窗口/`windowId==0` 出现 | 不确认、不点击；等待服务端确认；超时 `004`；不用预测窗口开点 | `WindowExecutorContractTest` |
| 2 | 坐标/类型/窗口号/序号/槽位数/布局任一不符 | `005`，立即停止点击并解绑会话；不把当前窗口当目标容器 | `WindowExecutorContractTest` |
| 3 | 玩家 `Esc`/开背包/NEI/切窗/接管 | `abortPending`；未发不发包，在途留 `UNKNOWN/TIMEOUT`；`YIELDED`（`011`）；不关/不抢玩家窗口 | `WindowExecutorContractTest` |
| 4 | 对方关窗/超时未开/窗口丢失 | 已发点击留 `UNKNOWN`，会话 `FAILED`（`006`）；新会话/新 `openSeq`/新 `opId`，不重放 | `WindowExecutorContractTest` |
| 5 | 服务端明确拒绝/槽位条件不满足 | `REJECTED`（`008`）；不重试旧点击；`read` 后新 `opId` | `WindowExecutorContractTest` |
| 6 | 点击已发但无回执/无变化证据 | 到期 `TIMEOUT`/`UNKNOWN`（`009`）；不记成功、不自动补发；窗口丢失则 `006` | `WindowExecutorUnitTest` |
| 7 | 同 `opId` 再次提交 | 返回原收据并记 `018`；不产生第二个包/第二次计数 | `WindowExecutorContractTest` |
| 8 | 关窗/让出前游标有物 | 合法 `PLACE` 归位；无位 `CURSOR_PENDING`（`010`）且不关窗；禁止丢地/`-999` | `WindowExecutorUnitTest` |
| 9 | 快速移动/整组只成功一部分 | `PARTIAL`（`015`）记实际 `acceptedCount`；余量重读后新 `opId`，不伪装全量 | `WindowExecutorUnitTest` |
| 10 | 槽位未同步/最近 `read` 过期/游标变化 | `007`/`004`；`NOT_SENT`；不按旧快照点击 | `WindowExecutorContractTest` |
| 11 | 暂停/急停/玩家接管时仍有在途点击；已有活动会话时再 `open` | 先停发/封存已发，`017`/`011` 不重放；第二个 `open` 不发送、`FAILED`（`014`），旧会话不变 | `WindowExecutorContractTest` |

## 7. 施工步骤

1. 读 P033–P037 落盘说明与 C03；确认 P033 协议出口（op 准入/身份/游标/重放）与适配器契约（槽位角色/`layoutDigest`/`containerType`/证据信号/`StorageRef→target`）；缺任一 → `BLOCKED`/`NEED_SHARED_CHANGE`。
2. 写 `WindowExecutorPolicy`、`WindowSessionRecord`（收据封存/`resyncRequired`/`openSeq`）、`WindowEvidence`；先定义 `WindowGameBridge` 接口。
3. 写 `WindowExecutor`：`open/poll/read/click/close/abortPending/openStorage`；先接 P033 协议，再接适配器与 bridge；`McWindowGameBridge` 最后写且只在此类触碰 MC。
4. 写 `WindowExecutorContractTest`（fake bridge + fake 适配器/PlayerControl/Ticker/WorldQuery，覆盖 §6 11 条）与 `WindowExecutorUnitTest`（收据/超时/游标/重放）；不启动游戏。
5. 跑 §8；实机按 `04 K10` 记录（未做则写“未实机”+步骤）；提 PR，不改写集外文件。

## 8. 验证命令（可复制）

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。

```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.interact.WindowExecutorContractTest" --tests "com.gtnhrts.rts.automation.interact.window.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsAutomation\java\com\gtnhrts\rts\automation\interact\window -Filter *.java) -Pattern "playerController|GuiContainer|windowClick|closeScreen|currentScreen" | Where-Object { $_.Filename -ne "McWindowGameBridge.java" }
```
期望：前两条 `BUILD SUCCESSFUL`、0 failed；第三条无匹配（MC 触碰仅在 `McWindowGameBridge`）；`rtsPureTest` 不被本包改动；**实机：未做**（无头不启动客户端；真实打开箱子/点击/拒绝/游标/关窗按 PR 手动步骤复核，不得以无头测试冒充）。

## 9. GitHub 交付

- 分支 `pkg/P041-window-executor`（从含 P033–P037 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-window): add mc window executor with identity, click receipts and yield safety`、`test(r2-window): cover replay, takeover, cursor and close boundaries`；不合并、不 force push。
- PR 标题 `[P041] 窗口点击执行器与防误操作`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集；`InteractionPort`/`openStorage` 接缝；点击映射与收据判定；拒绝不重放/让出/游标/关闭规则；P033/P034–P037 接缝；命令输出；未实机+步骤；偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不改 `rtsApi`、P033–P037/P040/P042/P046、`main`/Forge 事件/Mixin/网络、构建/CI/旧代码；不复制窗口协议/身份/重放/游标判定；不绕过 `InteractionPort` 对外暴露点击；不使用 `-999`/丢地/强关玩家窗口/抢输入；不在 `ACCEPTED` 无证据时记成功；不重放旧 `opId`；不读账本/预留/配方；不写团队/服务端；不把 `014` 用于输入所有权以外的新语义（仅会话冲突）。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做+步骤；偏离/未解决（含 P033 协议出口或 P034–P037 证据信号不足时的 `NEED_SHARED_CHANGE`）；给后继：P042/P043 用 `openStorage` 与 `InteractionPort`，P046 用 `open/click/close`，P048 消费收据证据，P049 只做只读恢复、不重放 `opId`。
