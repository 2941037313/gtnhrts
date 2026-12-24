# P019 · 玩家控制所有权状态机 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `8fb44e9`**（分支提交 `10cd4e8`/`2e14b54`/`a683b5c`；2026-12-24 16:31 总控合入并推送）

> 总控合入复核：对集成树运行 `r2Check` → `BUILD SUCCESSFUL`，实际 **54 PASSED / 0 FAILED**；其中纯测试 53 = control 21（JUnit XML：`ControlLeaseLifetimeTest` 6、`InputOwnershipOrderTest` 8、`PlayerControlStateMachineTest` 7）+ runtime 31 + scaffold 1，`r2Test` 1。原回执所写 control “22/22”为计数笔误，以 JUnit XML 实测 21 为准；代码/测试全部通过无失败。
- 分支 / worktree：`pkg/P019-player-control` @ `.agents/worktrees/P019-player-control`（从 `rewrite-v2` @ `bf16505` 拉出）
- 提交：`10cd4e8 feat(r2-control): add player control ownership state machine`、`2e14b54 test(r2-control): cover ownership, lease and input gate`
- 最后更新：2026-12-24 16:28（Asia/Hong_Kong）
- 前置：P002、P003、P012 均已合入基线；实现未改既有文件。

## 已完成（写集 6 生产 + 3 测试）

- 生产 `src/rtsCore/java/com/gtnhrts/rts/core/control/`：`package-info.java`、`ControlCause.java`、`ControlTransition.java`、`InputGateDecision.java`、`InputGate.java`、`ControlStateMachine.java`。
- 测试 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/control/`：`PlayerControlStateMachineTest.java`、`InputOwnershipOrderTest.java`、`ControlLeaseLifetimeTest.java`。
- `ControlStateMachine implements api.nav.PlayerControl`：初始 `AUTO/NONE/sinceTick=0/revision=0/lease=null`；按 P019 迁移表实现玩家接管、等待玩家、暂停、急停、显式恢复及 `RTS-CORE-011` 拒绝；`lastTransition` 记录最终实际结果；非法参数校验不产生状态/迁移副作用。
- 唯一自动租约：`leaseId` 自 1 单调不复用，绑定取得时 `worldRevision`；非 AUTO/已有租约/已释放再获取拒绝；只有当前租约可按值释放；`onWorldRevision` 对绑定旧修订的租约失效而不改 owner/reason，不自动重发。
- `InputGate.evaluate` 严格按 `NOT_AUTO → NO_LEASE → INPUT_NOT_WORLD → LEASE_STALE → ALLOWED`；`allowed` 仅 `ALLOWED` 为真。无 I/O、线程、时钟、静态可变状态。

## 验证证据（无头；ASCII 镜像 `C:\Users\jiran\AppData\Local\Temp\dsh-CdFyxs\wt-p019`，物理 ASCII `GRADLE_USER_HOME`，JDK25 daemon + Azul JDK17 编译/测试）

- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.control.*" --console=plain` → **BUILD SUCCESSFUL in 22s**；3 个测试类共 **22/22 PASSED**、0 failed。
- 全量 `.\gradlew.bat rtsPureTest --console=plain` → **BUILD SUCCESSFUL in 20s**，**53 PASSED / 0 failed**（含脚手架、P012 与本包）。
- 静态依赖检查：生产 `core.control` 无 `net.minecraft`/`cpw.mods`/`net.minecraftforge`/`org.lwjgl`/旧 `com.gtnhrts`/`com.gtnhrts.forge`/Gson import；只引用 `java.util.Objects` 与 P002/P003 冻结 API。
- 实机：**未做**（纯主线程状态机，无按键/界面/输入桥运行面；真实路由由 P044/P107 验证）。
- 正式打包/安装：未做（按仓库规则日常编译单测不打包）。

## 说明与未解决

- `lastTransition` 约定：真实迁移为对应 `ControlCause`；接受但无变化的幂等调用记 `NOOP`（accepted=true, code=""）；拒绝记 `REJECTED`（accepted=false, code="RTS-CORE-011"）；构造初始值记 `INIT`。
- `onWorldRevision` 收到不同世界修订且当前无租约时只更新 `worldRevision()`（下一次 `acquireAuto` 绑定新值），控制状态 `revision`/`sinceTick` 不变，返回 `false`，迁移记录 `NOOP`；仅实际使当前租约失效时 `revision+1` 并记 `LEASE_INVALIDATED`。
- 未自行推送 GitHub（本环境 gh 未登录；总控已另报远端推送状态）；待总控评审并合入。

## 回执

```text
P019 完成回执
- 结论：DONE_WITH_CAVEAT（实现与自验完成；独立分支待评审合入，未推远端）
- 写集：新增 6 生产 + 3 测试，共 9 文件；无既有文件修改
- 测试：rtsPureTest --tests core.control.* = 22/22 PASSED；全量 rtsPureTest = 53/53 PASSED；compileRtsCoreJava 成功
- 实机：未做
- 偏离：无契约/写集偏离；对 NOOP/REJECTED 的 ControlCause 选择及无租约时 onWorldRevision 的 revision 语义见上
- 未解决：等待总控审核/合入
- 给后继接口：P021 用 ControlStateMachine.onWorldRevision/acquireAuto/releaseAuto/lastTransition；P044/P107 用 PlayerControl + InputGate.evaluate/allowed；P022 用 requestPlayerOwnership(RECOVERY)
```
