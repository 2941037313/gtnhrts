# P044 · 输入桥：合成输入、玩家接管、输入隔离与 IME 让出

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P044 · 输入桥（合成键鼠/视角输入、玩家接管、自动输入守卫、与 UI/IME 的让出） |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；不写 `rtsAutoCore`，不定义 API 类型） |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-I |
| 顺序 / 前置包 | 44 / P003（`api.nav` 输入与控制类型）、P019（`PlayerControl` 实现）、P029（`WorldQuery` 快照与修订） |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/input/**`、`src/test/java/com/gtnhrts/rts/automation/input/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.input.lang` |
| 完成后状态 | 合成输入只经 `InputBridge` 下发；每 tick 核对 `PlayerControl`/租约/`InputOwner`/世界修订；玩家真实输入/UI/IME/暂停/急停即时 `releaseAll` 并让出；P045/P046 可经 `SyntheticInputPort` 发移动键、视角与鼠标键 |
| 引用不重定义 | `api.nav.PlayerControl`/`ControlLease`/`ControlOwner`/`InputOwner`/`InputKind`/`InputEvent`/`SyntheticInputPort`（C01/C03/P003）；`api.world.WorldQuery`（P029）；不新增输入枚举、优先级链或第二套控制状态 |

## 1. 四层边界

- **做什么**：实现 `SyntheticInputPort`：在 `PlayerControl` 授权下把移动键、视角增量与左右鼠标键转成 MC 合成输入；每 tick 守卫并释放；消费主线程转发的真实物理输入，发现世界层手动输入/`Esc`/自动窗口被玩家接管时调 `PlayerControl.requestPlayerOwnership` 并让出；把 UI/IME/NEI/页面 owner 变化视为 `InputOwner != WORLD`，立即清合成输入。
- **不做什么**：不做 UI 输入路由/IME 组合/文本上屏/弹层顺序（P104/P107）；不做窗口开/点/关（P041/P046）；不做寻路/站位/瞄准决策（P039/P040/P045）；不做任务暂停/急停/恢复（P019/P021）；不直接发广播包/网络/服务端；不抢玩家按键、不关玩家窗口、不自动抢回控制。
- **以什么形式**：`automation.input` 下的实现类与包内小接口；`InputBridge implements SyntheticInputPort`；`InputOwner` 只读自 P107 路由结果经 `main` 平台端口暴露的 `InputOwnerSource`（当前事件路由值，不是控制状态）；玩家可见文本用 `MessageKey`，错误用 `RTS-INT-xxx` + 诊断；不新增 `rtsApi` 类型。
- **做到什么程度**：`InputBridgeContractTest` 等无头测试覆盖守卫、接管、IME/UI 让出、释放与幂等；C03 §4/§6/§9 的 #4/#17/#18 与 §8 P044/P045 接缝由本包锁定；真实 IME/NEI/窗口/键位冲突由 P107/P147 实机验证，本包**未实机**。

## 2. 上下文（只读）

- `02 §5/§6.3/§7/§10/§14`、`04 §1–§5`、`09 ADR-06/07/12/17/19`、`10 §R12`；`C03 §4/§6/§7/§8/§9`（输入优先级、让出、`RTS-INT-014`）、`C01 §3/§4`（`PlayerControl`、租约、暂停/急停/恢复）、`C07 §4 U3/U4、§5`（IME/输入路由）、`P003`（`api.nav` 类型）。
- 只读 P019（`PlayerControl` 实际实现/状态查询）、P029（快照修订）、P107 接缝说明（只路由真实输入并报告 owner）、P045/P046（调用方：移动与鼠标动作）；不读旧 `KeyBinding`/`GuiClickDriver`/旧输入实现照抄，不沿用全局静态按键表。

## 3. 精确写集（新增；其它路径一律禁止）

```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/input/
  InputBridge.java InputGuard.java GuardVerdict.java InputOwnerSource.java InputRouteView.java
  PhysicalInputListener.java PlayerTakeoverController.java ImeYieldPolicy.java
  SyntheticKeySender.java SyntheticMouseSender.java SyntheticLookSender.java PressedInputRegistry.java
  InputBridgeConfig.java InputBridgeDiagnostics.java InputBridgeService.java
src/test/java/com/gtnhrts/rts/automation/input/
  InputBridgeContractTest.java InputOwnershipGuardTest.java PlayerTakeoverYieldTest.java
  ImeYieldRoutingTest.java SyntheticInputReleaseTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.input.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.input.lang
```

- 语言键：`rts.automation.input.ownershipConflict`、`rts.automation.input.yielded`、`rts.automation.input.cancelled`、`rts.automation.input.unsupported`、`rts.automation.input.replayForbidden`、`rts.automation.input.released`；双语言同键、UTF-8 无 BOM。
- 禁止：修改 `build.gradle.kts`/CI/旧源码/旧测试/P003/P019/P029/P107 文件/P045/P046 写集；不定义 `InputOwner`/`InputEvent`/`SyntheticInputPort`/`ControlLease` 别名；`rtsAutomation` 不得 import `rtsUi` 实现（含 `ui.host.InputRouter`）、`rtsAutoCore` 新类型或 `main` 实现。

## 4. 契约与类型

- 只引用冻结类型：`PlayerControl`、`PlayerControlState`、`ControlLease`、`ControlOwner`、`PlayerControl.Reason`（`MANUAL_INPUT`/`GUI_OPEN`）、`InputOwner`、`InputKind`、`InputEvent`、`SyntheticInputPort`、`TaskId`；`WorldQuery.revision()`；`MessageKey`/诊断经 P010/P007。
- 本包实现类型（非 API）：`InputBridge` 持有 `PressedInputRegistry` 与注入的发送器；`InputGuard` 返回 `GuardVerdict(allowed, code, messageKey)`；`InputOwnerSource.currentOwner()` 由 main 绑定 P107 路由/PlayerInputPort，缺省 `WORLD`；`InputRouteView` 是 `InputOwnerSource` 的只读快照（`owner`+`epoch`+`tick`）；`InputBridgeService` 供 main 转发物理事件/owner 变化与取回 `SyntheticInputPort`。
- `send(InputEvent, PlayerControl)`：`synthetic` 必须为 `true`；`owner` 必须为 `WORLD`；`kind` 仅允许 `KEY`/`MOUSE_BUTTON`/`MOUSE_MOVE`；`KEY` 仅允许移动相关键（前进/后退/左右/跳/潜行/冲刺，由 `InputBridgeConfig` 从当前绑定解析，禁止背包、聊天、Esc、暂停/急停、页面/NEI 开关键）；`MOUSE_BUTTON` 仅 0/1（左/右）；`MOUSE_MOVE` 的 `cursorX/cursorY` 按合成视角增量（yaw/pitch，度）解释并限幅；`CHAR`/`TEXT`/`SCROLL` 拒绝。`releaseAll(reason)` 释放 `PressedInputRegistry` 中全部按下项。

## 5. 实现规格（状态、输入输出、错误、线程、幂等）

- **守卫（每 tick 与每次 `send` 前）**：依次核对 主线程 → `control != null` → `canAutoRun()` → `state().lease() != null` → `lease.worldRevision() == worldQuery.revision()` → `ownerAt(tick) == WORLD`；任一不满足即 `releaseAll("guard")`、返回 `false` 并出 `RTS-INT-014`（非 AUTO/暂停/停止时 `RTS-INT-011`，已停止/显式取消时 `RTS-INT-017`）；同一 `(tick,code)` 只记一条诊断，避免每 tick 刷屏。
- **物理输入接管**：`PlayerTakeoverController.onPhysicalInput(InputEvent real)` 忽略 `synthetic=true`；仅当 `control.owner()==AUTO` 且属世界层手动输入（或自动化窗口打开时按 `Esc`）时调 `requestPlayerOwnership(MANUAL_INPUT, tick)`（自动窗口 `Esc` 用 `GUI_OPEN` 语义由 P041/P107 接线）并 `releaseAll("player_takeover")`；不拦截、不改写、不吞掉玩家的按键；`P`/`Shift+P` 等归 core，本包不处理；`STOPPED` 只能由玩家显式恢复，本包不调用 `requestResume`/`requestAutoAfterPlayer`。
- **UI/IME 让出**：`InputOwner != WORLD`（`IME_COMPOSING`/`TEXT_FIELD`/`MODAL`/`POPUP`/`OVERLAY`/`NEI`/`PAGE`）时不发任何合成输入；`ImeYieldPolicy` 将 IME 组合/文本焦点视为最高优先拦截，`Enter` 只由 P104/P107 上屏，本包绝不合成 `Enter`/字符；`onOwnerChanged` 在 owner 离开 `WORLD` 当 tick 释放全部合成输入；不抢焦点、不关屏、不调 `requestPlayerOwnership`（UI 打开由 P107/P019 发起），若此时 `control` 仍为 AUTO 只释放并报 `RTS-INT-014`，等待 P019 收敛。
- **合成发送**：`SyntheticKeySender` 只对允许键调用按键状态/释放（按下集合去重，重复按下不重复计数）；`SyntheticMouseSender` 只发左右键按下/释放，不触发任何 GUI 点击；`SyntheticLookSender` 仅向玩家视角施加限幅增量；所有输入在主线程当 tick 生效，**每 tick 最多 4 个合成事件**（`InputBridgeConfig.maxEventsPerTick`，超限丢弃并报 `RTS-INT-014`）；不写世界、不开窗、不调用 `InteractionPort`。
- **线程与执行**：`send`/`releaseAll`/`onPhysicalInput`/`onOwnerChanged` 全部 `@MainThread`；非主线程调用拒绝并报诊断，不排队；无自建线程/定时器/全局可变静态；不读墙钟，只用 tick/`WorldQuery.revision()`。
- **幂等与恢复**：`releaseAll` 幂等，重复调用只清一次并保留最后原因；键抬起无对应按下时忽略并记诊断，不制造“残留按住”；已让出/取消后迟到调用仍拒绝；恢复不续用旧事件/旧租约：P019 重核并 `requestResume`/`requestAutoAfterPlayer` 后，调用方须重新读取快照并用新的 `InputEvent.tick`；本包无持久化数据。
- **错误与诊断**：`RTS-INT-014` 输入所有权冲突（owner 非 WORLD/租约失效/世界修订变化/非主线程）；`RTS-INT-011` 已让出；`RTS-INT-016` 不支持的合成键/类型；`RTS-INT-017` 已取消；`RTS-INT-018` 重放禁止；诊断字段仅 `tick/kind/owner/leaseId/revision/reason`，不放真实按键内容/坐标/聊天。

## 6. 边界表（12 条；每条至少 1 个无头测试）

| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | AUTO 下玩家按移动键/手动输入 | `requestPlayerOwnership(MANUAL_INPUT)`；`releaseAll`；之后无合成输入；玩家输入原样生效 | `PlayerTakeoverYieldTest` |
| 2 | 玩家开背包/容器/NEI/页面或按 `Esc` | owner 变非 WORLD；当 tick 清未发合成输入；`RTS-INT-014`；不关玩家窗口、不抢焦点 | `ImeYieldRoutingTest` |
| 3 | IME 组合态 `Enter`/字符 | owner=`IME_COMPOSING`，本包不合成 `Enter`/字符；只上屏由 P104/P107；自动层尝试报 `RTS-INT-014` | `ImeYieldRoutingTest` |
| 4 | 租约缺失/失效/`worldRevision` 变化 | 不发送；`releaseAll`；`RTS-INT-014`；不自动补发旧事件 | `InputOwnershipGuardTest` |
| 5 | `PAUSED`/`STOPPED`/`WAITING_PLAYER`/`PLAYER` | `canAutoRun()==false` → 不发送；`RTS-INT-011`/`017`；`STOPPED` 不自动恢复 | `InputOwnershipGuardTest` |
| 6 | 暂停/急停时正按住移动键/鼠标键 | 当 tick 释放全部按下项；无残留“按住”；不关窗/不点击 | `SyntheticInputReleaseTest` |
| 7 | 同 tick 重复 `send` 或超每 tick 上限 | 同键按下去重；超限丢弃并报 `RTS-INT-014`；不重复发第二次动作 | `SyntheticInputReleaseTest` |
| 8 | 非主线程/非合成事件/非法键（背包、聊天、Esc、页面键） | 拒绝并报 `RTS-INT-014`/`016`；无 MC 调用；无事件排队 | `InputBridgeContractTest` |
| 9 | `releaseAll` 连续调用、键抬起无按下 | 释放幂等；无异常/无残留；诊断不重复刷屏 | `SyntheticInputReleaseTest` |
| 10 | 玩家结束 UI 后仍为 AUTO 的旧状态/旧租约 | 不自动续发；须 P019 重核后 `requestAutoAfterPlayer`；本包不调用 recovered 旧事件；不抢回 | `PlayerTakeoverYieldTest` |
| 11 | 急停/停用/会话丢失期间 `send` 迟到 | 拒绝 `RTS-INT-017`/`011`；不写世界；不重放 | `InputBridgeContractTest` |
| 12 | P107 路由 owner 缺失/超时未更新 | 按非 WORLD 处理（fail-closed）；`releaseAll`；`RTS-INT-014`；不得默认 WORLD 抢输入 | `InputOwnershipGuardTest` |

## 7. 施工步骤

1. 先落 `InputOwnerSource`/`InputRouteView`/`InputGuard`/`GuardVerdict` 与 `InputBridgeConfig`，写 `InputOwnershipGuardTest`（边界 #3–#5、#8、#11、#12），用 fake `PlayerControl`/`WorldQuery`/`InputOwnerSource`，不碰 MC。
2. 落 `PressedInputRegistry`/`SyntheticKeySender`/`SyntheticMouseSender`/`SyntheticLookSender` 与 `InputBridge.send`/`releaseAll`，补 `SyntheticInputReleaseTest`（#6、#7、#9）与 `InputBridgeContractTest`（#8、#11）。
3. 落 `PlayerTakeoverController`/`InputBridgeService` 与 `ImeYieldPolicy`，接 `PlayerControl` 请求与 owner 变化监听，写 #1、#2、#10；确保 `releaseAll` 在让出当 tick 生效。
4. 补 `automation.input.lang` 双语键与 `InputBridgeContractTest` 的 C03 #17/#18 用例；核对无 `rtsUi`/`main`/旧代码 import、无新 API 类型。
5. 若 `PlayerInputPort`/P107 路由结果未提供 owner 或物理输入入口，停工报 `CONTRACT-GAP(P044, P014/P107)`；若 P019 的 `PlayerControl.state().lease()` 不可用，报 `NEED_SHARED_CHANGE(P019)`，不自行缓存租约。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））

```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.input.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.nav.*" --tests "com.gtnhrts.rts.automation.interact.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：本包 5 个测试类全绿，边界表逐行有正/反例；`r2Check` 通过；无旧代码/`rtsUi`/`.ui.` import；**实机：未做**（真实键位、IME 组合、NEI 抢键、Esc/焦点/窗口让出须由 P107/P147 在独立 GTNH 实例按 `04 K10` 验证并记录实例/版本/步骤/日志）。

## 9. GitHub 交付

- 分支 `pkg/P044-input-bridge` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-input): add synthetic input bridge with guard, takeover and IME yield`；PR 标题 `[P044] 合成输入、接管、输入隔离与 IME 让出`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2`，列出 15 个源文件 + 5 个测试 + 2 个语言片段、C03 边界 #4/#17/#18 映射、命令输出、未实机声明与 P107/P019 接缝。

## 10. 红线与回执

- 只写 §3；不定义第二套输入优先级/控制状态，不绕过 `PlayerControl` 发合成输入，不直接调用 MC 点击/开窗/放置/破坏 API，不抢/吞/重放玩家输入，不关玩家窗口，不自动 `requestResume`/`requestAutoAfterPlayer`；不新增全局静态/线程/网络/服务端/团队类型；缺 owner/lease API 按 §7 第 5 步停工报 `BLOCKED`/`CONTRACT-GAP`，不改 P003/P019/P029/P107/C03。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增文件；`r2Test` 命令与通过/失败数；实机未做；偏离（无/列表）；未解决（P107 路由 owner 接线、P019 租约查询、P014 物理输入转发）；给后继接口：`SyntheticInputPort`（`InputBridge`）、`InputBridgeService`、`InputOwnerSource`、`PressedInputRegistry`，P045/P046 只经 `SyntheticInputPort.send/releaseAll`，P107/main 只报告 owner 与物理事件。
