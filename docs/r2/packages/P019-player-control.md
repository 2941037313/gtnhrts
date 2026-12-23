# P019 · 玩家控制所有权状态机

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P019 · 玩家控制所有权状态机 |
| 模块 / 源集 | `core` · `rtsCore`（纯 Java；零 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts.*`；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P0 / W1 / W1-C |
| 前置包 / 写集 | P002、P003、P012；新增 `src/rtsCore/java/com/gtnhrts/rts/core/control/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/control/**`，不改既有文件 |
| 完成后状态 | `PlayerControl` 唯一状态机可编译、可纯测：AUTO/PLAYER/WAITING_PLAYER/PAUSED/STOPPED、唯一租约、`worldRevision` 失效、让出/恢复与合成输入放行判据冻结；不触 MC、不读世界、不写任务/账本/输入 |
| 引用不重定义 | `api.nav.PlayerControl/ControlOwner/PlayerControlState/ControlLease/InputOwner`（P003）、`api.core.TaskId`（P002）、`RTS-CORE-011`（C01）；不另建输入所有权或控制状态 |

## 1. 四层边界
- **做什么**：实现 C01 `PlayerControl` 状态机 `ControlStateMachine`（唯一写者，主线程）：管理唯一 `ControlLease`、按 `worldRevision` 失效、把玩家接管/开 UI/维度变化/退出/会话/恢复/暂停/急停映射为 `ControlOwner`+`Reason`；提供纯 `InputGate` 判定合成输入是否放行；暴露迁移记录供 P021 记诊断、供纯测试核对。
- **不做什么**：不路由键鼠、不判 IME/界面类名、不读屏幕（P104/P107/P044）；不调用 `SyntheticInputPort.releaseAll` 或发送合成输入（P044 `InputBridge` 每 tick 核对后清理）；不持有/修改任务、队列、指令、预留、账本；不读写世界/背包/窗口；不决定当前任务（P021）；不持久化（状态仅会话内）；不发诊断、不写日志。
- **以什么形式**：`com.gtnhrts.rts.core.control` 纯 Java 类/枚举/record；`ControlStateMachine implements PlayerControl`；`PlayerControlState` 为不可变快照；无静态可变、无单例、无 `ThreadLocal`、无锁（主线程单写者）；非法参数抛 `IllegalArgumentException`/`NullPointerException`，被拒迁移返回稳定码 `RTS-CORE-011`，不抛玩家文案。
- **做到什么程度**：`compileRtsCoreJava` 通过；`PlayerControlStateMachineTest`、`InputOwnershipOrderTest`、`ControlLeaseLifetimeTest` 全绿；覆盖 C03 §9 的 #4/#17/#18 控制侧与 §6 控制不变量；P021 可直接接入；P044/P107 只经 `PlayerControl` API；**未实机**（纯状态机，无输入/界面运行面）。

## 2. 上下文与接缝
- 只读：`02` §6.3/§10/§14、`04` §3–§4、`05` §4/§5、`09` ADR-06/07/12、C01 §2–§6、C03 §4/§6/§7/§9、P002/P003/P012/P023；`index/packages.csv` P019 行；不读旧相机/输入/任务源码。
- 接缝（P021 每 tick 调 `onWorldRevision`，据 `canAutoRun()`/租约选任务并 `acquireAuto`/`releaseAuto`；`P`/`Shift+P` 经 P107/热键桥直接调 `requestPause(USER_PAUSE)`/`requestEmergencyStop`，本包不自建热键；P022 在恢复开始时调 `requestPlayerOwnership(RECOVERY)`；P044/P107 用 `PlayerControl` API 与 `InputGate` 同判据核对 `InputOwner==WORLD`、租约与修订，不满足即 `releaseAll` 报 `RTS-INT-014`）。`InputOwner` 与全部控制类型取自 `api.nav`；若 P003 未落盘 `InputOwner`/控制类型 → `BLOCKED(P019, P003/C01)`，不自建别名。

## 3. 精确写集
```text
src/rtsCore/java/com/gtnhrts/rts/core/control/
  package-info.java ControlCause.java ControlTransition.java ControlStateMachine.java
  InputGateDecision.java InputGate.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/control/
  PlayerControlStateMachineTest.java InputOwnershipOrderTest.java ControlLeaseLifetimeTest.java
```
- 上列 6 个生产文件 + 3 个测试全部**新增**；禁止修改 `build.gradle.kts`、`rtsApi/**`、P001–P018/P020–P028 文件、其它 `core.*` 包、`SyntheticInputPort`/P044、UI/数据/资源、旧源码/旧测试、`VERSION`、CI、其它包说明。无语言文件、无配置键。

## 4. 契约与类型
- 冻结引用：`api.nav.PlayerControl`（`Reason{NONE,USER_PAUSE,EMERGENCY_STOP,MANUAL_INPUT,GUI_OPEN,DIMENSION_CHANGE,WORLD_EXIT,SESSION_LOST,RECOVERY}`）、`ControlOwner`、`PlayerControlState(owner,reason,sinceTick,revision,lease)`、`ControlLease(leaseId,taskId,acquiredAtTick,worldRevision)`、`InputOwner`；`api.core.TaskId`；`RTS-CORE-011`（C01 §5）；`RTS-INT-014` 只作 P044 对接说明，本包不产生。

| 本包类型（`core.control`） | 签名/语义 |
|---|---|
| `ControlStateMachine implements PlayerControl` | `ControlStateMachine(long initialWorldRevision)`；初始 `AUTO/NONE/sinceTick=0/revision=0/lease=null`；实现全部接口方法；追加 `boolean onWorldRevision(long worldRevision, long tick)`（租约失效返回 true）、`ControlTransition lastTransition()`、`long worldRevision()`、`ControlLease currentLease()`；所有方法 `@MainThread` |
| `ControlCause` | 枚举：`INIT, PLAYER_OWNERSHIP, PAUSE, RESUME, EMERGENCY_STOP, AUTO_AFTER_PLAYER, LEASE_ACQUIRED, LEASE_RELEASED, LEASE_INVALIDATED, NOOP, REJECTED` |
| `ControlTransition` | `record(fromOwner, toOwner, fromReason, toReason, cause, accepted, code, tick, revision, leaseChanged)`；`accepted=false` 表示被拒/无变化；`code` 无错时为空串；不可变；每次调用后 `lastTransition()` 为最终结果 |
| `InputGate` | `static InputGateDecision evaluate(PlayerControlState state, InputOwner inputOwner, long worldRevision)`；`static boolean allowed(...)`；纯函数、非 null 入参；不修改 state；对非主线程调用无状态副作用 |
| `InputGateDecision` | 枚举：`ALLOWED, NOT_AUTO, NO_LEASE, INPUT_NOT_WORLD, LEASE_STALE`（判定顺序从左到右） |

## 5. 实现规格
**状态迁移表**（当前 `owner` → 事件 → 新 `owner`；租约一律先于新状态原子清空或创建；被接受的有效变化 `revision+1`、`sinceTick=tick`，被拒/幂等 no-op 不改变 `revision`/`sinceTick`）：

| 当前 | 事件 | 结果 | 码/说明 |
|---|---|---|---|
| AUTO | `requestPlayerOwnership(MANUAL_INPUT)` | `PLAYER`，清租约 | 接受；reason=MANUAL_INPUT |
| AUTO | `requestPlayerOwnership(GUI_OPEN/DIMENSION_CHANGE/WORLD_EXIT/SESSION_LOST/RECOVERY)` | `WAITING_PLAYER`，清租约 | 接受；reason 取入参 |
| AUTO | `requestPause(USER_PAUSE)` | `PAUSED`，清租约 | 接受 |
| 非 STOPPED | `requestEmergencyStop()` | `STOPPED`，清租约 | 接受；reason=EMERGENCY_STOP；STOPPED 重复为 no-op |
| PLAYER/WAITING_PLAYER | `requestPlayerOwnership(合法)` | MANUAL_INPUT→`PLAYER`，其余→`WAITING_PLAYER`；已同 owner+reason 为 no-op | 接受；不抢回、不关窗 |
| PLAYER/WAITING_PLAYER | `requestAutoAfterPlayer()` | `AUTO`，租约保持空 | 接受；调用方须先重核现场；须再 `acquireAuto` |
| PAUSED/STOPPED | `requestResume()` | `AUTO`，租约保持空 | 接受；STOPPED 仅此显式恢复；reason=NONE |
| AUTO | `requestResume()` | 不变 | 接受 no-op；无 rev |
| PLAYER/WAITING_PLAYER | `requestResume()` | 不变 | 拒绝 `RTS-CORE-011`：须先重核再 `requestAutoAfterPlayer` |
| AUTO / PAUSED / STOPPED | `requestAutoAfterPlayer()` | 不变 | 拒绝 `RTS-CORE-011`：仅 PLAYER/WAITING_PLAYER 接受（PAUSED/STOPPED 用 `requestResume`） |
| PAUSED/STOPPED | `requestPlayerOwnership(合法)` / `requestPause(USER_PAUSE)` | 不变（PAUSED/STOPPED 保持；STOPPED 不被暂停降级） | 接受 no-op；无 rev |
| AUTO（无租约） | `acquireAuto(taskId, tick)` | `AUTO`，新建租约（`leaseId` 单调、绑定当前 `worldRevision`） | 接受；已有租约/非 AUTO/同刻第二租约→返回 null，`RTS-CORE-011` |
| AUTO | `releaseAuto(lease, tick)` | `AUTO`，当前租约清空 | 接受；非当前/无租约→false，`RTS-CORE-011`；重复释放无效 |
| 任意 | `onWorldRevision(rev, tick)` | owner 不变；若租约 `worldRevision != rev`→清空租约、`revision+1` | 返回是否失效；同值 no-op；AUTO 无租约仍 `canAutoRun()==true` 但 `InputGate` 为 `NO_LEASE` |
| 非 AUTO / 非法参数 | `acquireAuto` | 不变 | null + `RTS-CORE-011`；null 参数 NPE、非法 reason/tick<0/rev<0 抛 IAE，均无副作用 |

- **输入/输出**：`state()` 每次返回新的不可变 `PlayerControlState`；`canAutoRun()==(owner()==AUTO)`；`lastTransition()` 仅诊断/测试用；`requestPlayerOwnership` 仅接受 6 个合法 reason（MANUAL_INPUT/GUI_OPEN/DIMENSION_CHANGE/WORLD_EXIT/SESSION_LOST/RECOVERY），`requestPause` 仅接受 USER_PAUSE，其余抛 IAE；tick 只由参数传入，不读墙钟。
- **错误码**：本包仅产生 `RTS-CORE-011`（非 AUTO/无租约阻止自动执行、释放/获取失败、错误状态下请求回 AUTO/恢复）；`RTS-CORE-003` 不在此产生（任务状态归 P018）；`001/004/006/007/010/012` 归 P018/P020/P022。
- **并发**：单写者、主线程调用；不加锁、不建线程/定时器、不 sleep；`state()` 快照可交给主线程 UI/诊断；后台线程不得调用；不读静态时间/随机。
- **幂等**：同状态同 reason 的 `requestPlayerOwnership`、重复 `PAUSED` 的 pause、重复 `STOPPED` 的 emergency、AUTO 下的 `requestResume` 均为 no-op 无 rev；`releaseAuto` 同租约第二次 false 无 rev；`acquireAuto` 同 tick 第二次 null 无 rev；`onWorldRevision` 同值无 rev。
- **恢复**：状态不持久化；会话重载后构造为初始 `AUTO/NONE/rev=0/lease=null`；P022 必须在任何任务运行前 `requestPlayerOwnership(RECOVERY)`（或 SESSION_LOST）进入 `WAITING_PLAYER`，恢复期与玩家确认前保持非 AUTO；玩家重核后经 `requestAutoAfterPlayer` 或 `requestResume` 显式回 AUTO，P019 不自动回；急停不跨会话保留，重载后由任务 PAUSED/NEEDS_ATTENTION + P022 门禁阻止自动运行。

## 6. 算法预置（迁移判定、租约失效与输入放行）
1. **判定顺序**：先参数校验（null/NPE、非法枚举/负 tick/负 revision→IAE）；再按上表判吸收（`PAUSED` 吸收 `requestPlayerOwnership`/`requestPause`，`STOPPED` 吸收一切非 `requestResume`，`AUTO` 吸收 `requestResume`，`PLAYER/WAITING_PLAYER` 吸收同映射 `requestPlayerOwnership`）；再判拒绝（`PLAYER/WAITING_PLAYER` 的 `requestResume`、非玩家态的 `requestAutoAfterPlayer`、`acquireAuto` 前置不满足、`releaseAuto` 不匹配）；最后原子应用：清/建租约→更新 owner/reason/sinceTick→`revision+1`→写 `lastTransition`。每调用只产生一次迁移；不合法 reason 直接 IAE，不捕获成码。
2. **租约**：`leaseId` 从 1 单调递增永不复用；`acquireAuto` 仅在 `owner==AUTO && lease==null` 成功；`releaseAuto` 按 record 值等于当前租约判定，清除后 owner 不变（仍 AUTO）；离开 AUTO 的迁移与 `onWorldRevision` 失效都先清租约；`worldRevision` 变化只使租约失效、不改 owner/reason，不自动重新获取，须由 P021 重核后重新 `acquireAuto`。
3. **输入放行**：`InputGate.evaluate` 顺序 `NOT_AUTO`（`owner!=AUTO`）→ `NO_LEASE`（`lease==null`）→ `INPUT_NOT_WORLD`（`inputOwner!=WORLD`，含 `IME_COMPOSING/TEXT_FIELD/MODAL/POPUP/OVERLAY/NEI/PAGE/AUTOMATION_GUARD`）→ `LEASE_STALE`（`lease.worldRevision()!=worldRevision`）→ `ALLOWED`；仅 `ALLOWED` 允许 P044 发送合成输入。`releaseAll` 由 P044 在下一 tick 发现非 `ALLOWED` 后执行；本包不触碰 `SyntheticInputPort`。

## 7. 边界表（10 条，每条至少 1 个纯测试）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 初始 `AUTO`、无租约，玩家按 `P`/`Shift+P` 前 | `canAutoRun()==true`；`InputGate` 为 `NO_LEASE`；不据此发指令/合成输入 | `InputOwnershipOrderTest` |
| 2 | 非 AUTO 下 `acquireAuto`；AUTO 已有租约再 `acquireAuto`（同/异 task） | 返回 null、`RTS-CORE-011`、rev 不变、原租约保留 | `ControlLeaseLifetimeTest` |
| 3 | `releaseAuto` 当前租约；重复释放/传非当前租约 | 首次 true、租约清空、rev+1；之后 false、011、无变化 | `ControlLeaseLifetimeTest` |
| 4 | 持租约期间 `worldRevision` 变化；随后同值重报 | 租约失效、owner 不变、rev+1；同值返回 false 无 rev；失效后 `InputGate=NO_LEASE`；新 `acquireAuto` 绑定新修订 | `ControlLeaseLifetimeTest` |
| 5 | `AUTO` 下玩家手动输入/开容器（`MANUAL_INPUT`/`GUI_OPEN`） | →`PLAYER`/`WAITING_PLAYER`，清租约，rev+1；`canAutoRun()==false`；不自动回 AUTO | `PlayerControlStateMachineTest` |
| 6 | 维度变化/退出/会话丢失/恢复（`DIMENSION_CHANGE/WORLD_EXIT/SESSION_LOST/RECOVERY`） | →`WAITING_PLAYER`，清租约；任务状态不被本包改动；不自动 PAUSED | `PlayerControlStateMachineTest` |
| 7 | `AUTO`/`PLAYER` 下 `P`；`STOPPED` 下 `P` | 前者→`PAUSED`、清租约；后者保持 `STOPPED`（no-op 无 rev） | `PlayerControlStateMachineTest` |
| 8 | `PLAYER/WAITING_PLAYER` 下 `requestResume`；`PAUSED/STOPPED` 下 `requestAutoAfterPlayer` | 均拒绝 `RTS-CORE-011`、状态/租约/rev 不变；前者须重核后 `requestAutoAfterPlayer`，后者须 `requestResume` | `PlayerControlStateMachineTest` |
| 9 | `PAUSED` 下开容器；`STOPPED` 下 `P`/开容器/`requestAutoAfterPlayer`；`STOPPED` 下 `requestResume` | 前两者吸收 no-op 且保持原状态；最后→`AUTO`、示例：仅显式恢复；回 AUTO 后租约为空 | `PlayerControlStateMachineTest` |
| 10 | `InputGate`：非 AUTO、无租约、非 WORLD（含 `IME_COMPOSING`/`AUTOMATION_GUARD`）、租约修订过期、全部满足 | 依次 `NOT_AUTO`/`NO_LEASE`/`INPUT_NOT_WORLD`/`LEASE_STALE`/`ALLOWED`；仅 `ALLOWED` 放行；null 参数 NPE | `InputOwnershipOrderTest` |

## 8. 施工步骤
1. 读 C01/C03 与 P002/P003/P012 落盘签名，确认 `api.nav` 控制与 `InputOwner` 存在且与本节一致；缺失即 `BLOCKED(P019, P003/C01)`。
2. 先写 `ControlCause`/`ControlTransition`/`InputGateDecision`/`InputGate`（纯判定），再写 `ControlStateMachine`（迁移表逐行实现）；`lastTransition` 每次调用更新、无副作用 no-op 不改 rev。
3. 写 3 个测试类，按 §7 每行正反例覆盖，含拒绝/幂等/租约失效/输入优先级；不依赖时钟/随机/线程/磁盘；断言入参 `PlayerControlState` 未被修改。
4. 运行 §9 命令与静态检查，记录通过数与输出；提交 PR，不改本包外文件。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.control.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\control -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|com\.google\.gson"
```
- 期望：前两条 `BUILD SUCCESSFUL`，3 个测试类全通过、0 failed；静态检查无匹配；全量 `rtsPureTest` 不被破坏。**实机：未做**（纯状态机，无输入法/窗口/游戏运行面；真实键盘/容器接管由 P044/P107/P147 验证）。

## 10. GitHub 交付
- 分支 `pkg/P019-player-control`（从含 P002/P003/P012 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-control): add player control ownership state machine`、`test(r2-control): cover ownership, lease and input gate`；不合并、不 force push。
- PR 标题 `[P019] 玩家控制所有权状态机`；标签 `r2` `wave-1` `priority-p0` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、迁移表、租约/修订失效与输入放行、接缝（P021/P044/P107/P022）、命令输出、未实机、回执。

## 11. 红线与回执
- 红线：只写 §3；不改 `api.nav` 控制/输入类型或另建 `InputOwner`/控制状态/第二租约；不路由键鼠/不开屏/不读界面类名、不调用 `SyntheticInputPort`；不读写世界/任务/账本/预留/持久化；不引入 MC/Forge/Gson/旧代码；不建线程/定时器/静态可变/`ThreadLocal`；不写日志/诊断/语言片段；不新增错误码；越界即停。
- 回执（`04` §5.4）：结论 `DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件（6 生产 + 3 测试）；命令与通过/失败数；实机未做；偏离/未解决；给后继：P021 用 `ControlStateMachine.onWorldRevision/acquireAuto/releaseAuto/lastTransition`，P044/P107 用 `PlayerControl` API + `InputGate` 判据，P022 用 `requestPlayerOwnership(RECOVERY)`。
