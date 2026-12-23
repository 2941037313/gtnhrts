# P003 · API 世界、交互与寻路

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P003 · API 世界、交互与寻路 |
| 模块 / 源集 | `api` / `rtsApi`（纯契约；只依赖 JDK，零 MC/Forge/Gson/旧代码） |
| 重要度 / 波次 / 并行组 | P0 / W0 / W0-B |
| 前置 / 契约 | P002（`api.core`）；**C03**（23:33 终稿，已与 C01 对齐）；**C01**（23:30 控制/租约）；C02 仅作仓储/预留边界衔接（本包不引用其类型） |
| 写集 | 新增 `src/rtsApi/java/com/gtnhrts/rts/api/{world,interact,nav}/` 共 **47** 个 `.java`（§4，只含 API） |
| 后继影响 | P004–P007、P019、P029、P033、P039–P041、P044、P046、P107 |
| 完成后状态 | `compileRtsApiJava` 通过；C03 类型/状态/错误码冻结；窗口、点击、寻路只暴露只读值对象与回执，无 MC 对象；不含团队/服务端类型 |
| 说明文件 | `docs/r2/packages/P003-api-world-interaction.md`（索引旧名 `P003-api-world.md`，由总控统一） |

## 1. 四层边界

- **做什么**：冻结世界快照、交互目标/窗口/点击/关闭回执、寻路请求/路径/句柄、玩家控制与输入所有权；让 P029–P049、P107 只通过本包类型协作。
- **不做什么**：不写实现（P019/P029/P033/P039–P041/P044/P046/P107）；不定义仓储/预留（P004）、配方/机器能力（P005）、建筑（P006）、UI 页面（P007）；不实现网络、服务端、团队、会话或权限；不定义非开窗动作（使用/放置/拆除/攻击）的专用回执。
- **以什么形式**：只新增 `rtsApi` 下 `record`/`enum`/`interface`/常量与 `static` 工厂签名；无方法体（`OpenPolicy.standard()`、`MovementPolicy.standard()` 仅声明，默认值见 §5）；无资源、无测试、无构建改动。
- **做到什么程度**：C03 的 18 条边界在 P019/P029/P033/P039–P041/P044/P046 有对应测试并全部走 `RTS-INT-xxx`；本包验收为签名字面 + `rtsApi` 编译 + ArchUnit 零 MC/零 Gson。**本包无实机验证**。

## 2. 契约对齐（必读）

- **以 C03 为准**：世界/交互/寻路类型、状态名、字段与错误码逐字采用 C03 §2–§7。C03 已取代 W0 初始草图：**没有** `OpenResult`/`InteractionSpec`/`TargetKind`；`open()` 非阻塞返回 `InteractionSession`（`OPENING→CONFIRMED`），`read()` 取 `WindowSnapshot`，`click()` 用 `ClickOp/ClickReceipt`。
- **控制/输入按 C01+C03 终稿**：`ControlOwner`、`ControlLease`、`PlayerControlState`、`PlayerControl` 逐字按 C01（`api.nav`）；`InputOwner`、`InputKind`、`InputEvent`、`SyntheticInputPort` 按 C03 终稿也在 `api.nav`（C03 §1 已更新）。C03 不重定义 `PlayerControl`；UI 打开/接管统一走 `requestPlayerOwnership(GUI_OPEN/MANUAL_INPUT, tick)`，`P`/`Shift+P` 走 `requestPause(USER_PAUSE)`/`requestEmergencyStop`，不设 `playerTookOver/pause/uiOpened` 等别名。
- `CloseReason` 在 C03 被 `close()` 引用但未展开，本包补为 `NORMAL/YIELD/ERROR/TIMEOUT`；此外不新增 C03 未列类型。

## 3. 上下文包（只读）

- `02` §2、§6–§7、§10、§14；`04` §2–§4；`09` ADR-06/07/12/13/14；研究 `内部研究备忘录 02` §2、§5–§7、§9.3、§9.6–§9.7、§10。
- 契约 `C03`、`C01`；P001 的 `rtsApi`/`rtsPureTest` 约定；C02/C04 仅在引用处对齐。旧 `TaskManager`/`HeadlessContainerHelper`/`NavigationEngine` 只作反例，不照抄。

## 4. 写集（全部新增；每类型一个同名 `.java`；仅 API 文件；均位于 `src/rtsApi/java/com/gtnhrts/rts/api/` 下）

```text
world/ BlockFace.java BlockPos.java BlockView.java Confidence.java MachineView.java Observation.java PlayerView.java TriState.java ViewScope.java WorldPos.java WorldQuery.java WorldSnapshot.java
interact/ ClickKind.java ClickOp.java ClickReceipt.java ClickStatus.java CloseReason.java CloseReceipt.java CloseStatus.java CursorView.java InteractionPort.java InteractionSession.java InteractionTarget.java OpenPolicy.java SessionState.java SlotRole.java TargetResolver.java WindowIdentity.java WindowSlot.java WindowSnapshot.java
nav/ ControlLease.java ControlOwner.java InputEvent.java InputKind.java InputOwner.java MoveKind.java MovementPolicy.java NavigationHandle.java NavigationRequest.java NavigationService.java NavigationStatus.java Path.java PathNode.java PlayerControl.java PlayerControlState.java StandingSpot.java SyntheticInputPort.java
```

合计 **12（world）+ 18（interact）+ 17（nav）= 47 个文件**。不创建实现、测试、`package-info`、资源或构建文件；不改 P001/P002；`api.core` 由 P002 独占。

## 5. 类型签名与语义

```java
package com.gtnhrts.rts.api.world;
public record WorldSnapshot(long revision, int dimension, long tick, Observation observation, PlayerView player, List<BlockView> blocks, List<MachineView> machines) {}  // 不可变；同一决策只用一个 revision
public record Observation(long observedAtTick, long worldRevision, String source, Confidence confidence) {}
public enum Confidence { CONFIRMED, SYNCED, ESTIMATED, UNKNOWN }  // 未知≠0/空/成功
public record BlockPos(int x, int y, int z) {}  public record WorldPos(int dimension, BlockPos pos) {}
public enum BlockFace { DOWN, UP, NORTH, SOUTH, WEST, EAST }  public enum TriState { YES, NO, UNKNOWN }
public record ViewScope(int dimension, WorldPos center, int radius) {}
public record BlockView(BlockPos pos, String blockId, String stateKey, boolean loaded, boolean passable, boolean standable, boolean blocksSight, boolean canBreak, boolean canPlace, Set<String> tags, Observation observation) {}  // loaded=false 不参与碰撞/视线/寻路
public record PlayerView(WorldPos eye, WorldPos feet, BlockFace facing, boolean onGround, boolean canFly, long openWindowId) {}  // 仅状态；背包/光标走 C02
public record MachineView(WorldPos pos, String machineId, int tier, TriState formed, TriState maintenanceDue, TriState powered, Observation observation) {}
public interface WorldQuery { WorldSnapshot snapshot(ViewScope scope); long revision(); }  // snapshot @MainThread；P029 实现

package com.gtnhrts.rts.api.interact;
public record InteractionTarget(WorldPos pos, BlockFace face, String expectedType, Set<String> requiredCapabilities, long maxReachMm) {}  // 只能由快照+射线解析，不得由“当前窗口”猜
public record OpenPolicy(long openTimeoutTicks, long syncTimeoutTicks, int maxOpenAttempts, boolean allowReuse, boolean yieldOnPlayerInput) { public static OpenPolicy standard(); }  // standard: 100/40/3/false/true；超时只报错
public record WindowIdentity(WorldPos target, String containerType, int windowId, long openSeq, int slotCount, String layoutDigest) {}  // 身份六元组；containerType 为稳定注册 ID
public enum SlotRole { NORMAL, RESULT, CRAFT_IN, CRAFT_OUT, PLAYER, HOTBAR, ARMOR, FLUID, OUTPUT, UNKNOWN }
public record WindowSlot(int index, SlotRole role, String itemToken, int count, int maxStack) {}  public record CursorView(String itemToken, int count) {}
public record WindowSnapshot(WindowIdentity identity, List<WindowSlot> slots, CursorView cursor, boolean fullySynced, Observation observation) {}  // 只读；不暴露 Container/GuiContainer
public enum ClickKind { PICKUP, PLACE, QUICK_MOVE, SWAP_HOTBAR, DROP, PICKUP_ALL }
public record ClickOp(String opId, WindowIdentity expectedWindow, int slot, ClickKind kind, int button, String expectedItemToken, int expectedCount) {}  // opId 唯一；重复→原收据/018
public enum ClickStatus { ACCEPTED, PARTIAL, REJECTED, TIMEOUT, NOT_SENT, UNKNOWN }  // UNKNOWN=已发无证据，不记成功
public record ClickReceipt(String opId, ClickStatus status, int acceptedCount, WindowIdentity window, Observation observed, String diagnosticCode) {}  // 一 op 一收据
public enum CloseStatus { CLOSED, CURSOR_PENDING, NOT_OWNED, WRONG_WINDOW, ALREADY_CLOSED }  public enum CloseReason { NORMAL, YIELD, ERROR, TIMEOUT }
public record CloseReceipt(String sessionId, CloseStatus status, CursorView cursor, Observation observed, String diagnosticCode) {}
public enum SessionState { OPENING, CONFIRMED, YIELDED, CLOSING, CLOSED, FAILED }
public interface InteractionSession { String sessionId(); InteractionTarget target(); SessionState state(); WindowIdentity identity(); long openedAtTick(); }  // P033/P041 实现；不持 MC 引用
public interface InteractionPort { InteractionSession open(InteractionTarget target, OpenPolicy policy); WindowSnapshot read(InteractionSession session); ClickReceipt click(InteractionSession session, ClickOp op); CloseReceipt close(InteractionSession session, CloseReason reason); void abortPending(InteractionSession session, String reason); }  // open 非阻塞、每次 openSeq++；click 仅服务端确认窗口
public interface TargetResolver { Optional<InteractionTarget> resolve(WorldSnapshot view, WorldPos origin, BlockPos target, BlockFace preferredFace); List<StandingSpot> standingSpots(WorldSnapshot view, InteractionTarget target, MovementPolicy policy); }
package com.gtnhrts.rts.api.nav;
public enum InputOwner { IME_COMPOSING, TEXT_FIELD, MODAL, POPUP, OVERLAY, NEI, PAGE, WORLD, AUTOMATION_GUARD }  // 优先级从左到右递减
public enum InputKind { KEY, CHAR, MOUSE_BUTTON, MOUSE_MOVE, SCROLL, TEXT }
public record InputEvent(long tick, InputKind kind, InputOwner owner, int keyCode, int mouseButton, double cursorX, double cursorY, boolean synthetic) {}
public enum MoveKind { WALK, JUMP, FALL, LADDER, DOOR, SWIM, FLY }  // 永不含 DIG/PLACE/BRIDGE
public record StandingSpot(WorldPos feet, BlockFace facing, double aimX, double aimY, double aimZ, double eyeReach, double cost) {}  // 碰撞/支撑/视线/触距均须成立
public enum NavigationStatus { PLANNED, MOVING, AT_STANDING, FAILED, YIELDED, CANCELLED }  public record PathNode(WorldPos pos, MoveKind move, int ticks, double cost) {}
public record NavigationRequest(String requestId, long generation, WorldSnapshot snapshot, WorldPos start, InteractionTarget target, MovementPolicy policy) {}
public record Path(String pathId, long generation, long worldRevision, NavigationStatus status, List<PathNode> nodes, StandingSpot standingSpot, InteractionTarget target, Observation observation, String diagnosticCode) {}
public record MovementPolicy(Set<MoveKind> allowedMoves, int maxNodes, long maxMillis, int maxRecalculations, int stuckTicks, double maxDeviation, boolean requireLineOfSight) { public static MovementPolicy standard(); }  // 20000/250/3/40/1.5/true
public interface NavigationService { Path plan(NavigationRequest request); NavigationHandle start(NavigationRequest request, Path path); void cancel(String requestId); }  // plan 只读快照；start/tick/cancel @MainThread
public interface NavigationHandle { String requestId(); NavigationStatus status(); void tick(); void cancel(); Path currentPath(); }
public enum ControlOwner { AUTO, PLAYER, WAITING_PLAYER, PAUSED, STOPPED }
public record ControlLease(long leaseId, TaskId taskId, long acquiredAtTick, long worldRevision) {}  // worldRevision 变化即失效
public record PlayerControlState(ControlOwner owner, PlayerControl.Reason reason, long sinceTick, long revision, ControlLease lease) {}  // lease 仅 AUTO 非空
public interface PlayerControl {
  enum Reason { NONE, USER_PAUSE, EMERGENCY_STOP, MANUAL_INPUT, GUI_OPEN, DIMENSION_CHANGE, WORLD_EXIT, SESSION_LOST, RECOVERY }
  ControlOwner owner(); Reason reason(); long sinceTick(); boolean canAutoRun();  // canAutoRun == (owner()==AUTO)
  PlayerControlState state();
  void requestPlayerOwnership(Reason reason, long tick); void requestPause(Reason reason, long tick); void requestResume(long tick);
  void requestEmergencyStop(long tick); void requestAutoAfterPlayer(long tick);
  ControlLease acquireAuto(TaskId taskId, long tick); boolean releaseAuto(ControlLease lease, long tick);
}  // P019 实现；不得另建输入所有权状态
public interface SyntheticInputPort { boolean send(InputEvent event, PlayerControl control); void releaseAll(String reason); }  // 仅 InputBridge 实现
```
- **窗口/点击**：`target+containerType+windowId+openSeq+slotCount+layoutDigest` 任一不符即 `RTS-INT-005` 并解绑；`windowId==0` 永不确认、不可点击；2×2 背包合成不走 `click`。仅 `state==CONFIRMED && windowId!=0 && fullySynced` 且身份全等才可点击；`ACCEPTED` 以读回证据确认，`PARTIAL` 记实际 `acceptedCount`，`UNKNOWN` 表示已发无证据；`REJECTED/TIMEOUT/NOT_SENT/UNKNOWN` 不自动重放，续作前重新 `read()` 并生成新 `opId`。
- **关窗/让出**：`cursor.count>0` 只能经合法 `PLACE` 放回背包/快捷栏/容器位；无位则 `CURSOR_PENDING`（`RTS-INT-010`），不得关窗。玩家接管/`Esc`/开 UI/暂停时 `abortPending`，会话 `YIELDED`，不关玩家窗口、不抢焦点；恢复用新会话、新 `openSeq`、重读。`AT_STANDING` 只表示“可尝试右键”，到站必须再由 `InteractionPort` 的 `CONFIRMED` 与 `WindowIdentity` 核对。
- **寻路/控制**：A* 只基于不可变快照与真实碰撞；仅 `PlayerView.canFly && allowedMoves.contains(FLY)` 可飞；永不挖/搭/垫脚。偏离/卡住/改道超限 → `FAILED`；每 tick 先核对控制，不满足 → `YIELDED`；迟到结果按 `generation/worldRevision/requestId` 丢弃。`AUTO` 才可发合成输入；`acquireAuto` 仅 `AUTO` 可获取、同一时刻至多一个租约；玩家真实输入/UI/`Esc`/暂停/急停 → 立即 `abortPending` + 清未发合成输入并释放租约；`resume` 前必须重核；`STOPPED` 只能显式恢复；`InputOwner != WORLD` 时不得发世界合成输入（`RTS-INT-014`），`InputBridge` 每 tick 核对 `canAutoRun`/有效租约/`InputOwner==WORLD`/`state().revision()`。快照不含库存/预留/控制所有权；组合读取须核对 `observedAtTick/worldRevision`，不得跨 tick 拼接。

## 6. 跨包引用与依赖方向

- 依赖：`rtsApi` 仅 JDK；本包→P002 仅 `com.gtnhrts.rts.api.core.TaskId`（`ControlLease`），不引用 `InstructionId/CommandId`。P004 不引用本包类型（`api.storage.Confidence` 独立于 `api.world.Confidence`），仅 `WindowSlot.itemToken` 透传其规范键字符串。
- 被引用：P005 用 `WorldPos/BlockFace/MachineView`；P006 用 `InteractionTarget/WorldPos`；P007 用 `Observation/Confidence/InputOwner`；P019 实现 `PlayerControl`；P029 实现 `WorldQuery`；P033/P041 实现 `InteractionPort`；P039 实现 `NavigationService`；P040 实现 `TargetResolver`；P044 实现 `SyntheticInputPort`；P046 组合开窗动作；P107 只路由真实输入并调用 `requestPlayerOwnership(GUI_OPEN, tick)`。
- 反向禁止：本包不得 import `core/autocore/automation/architect/ui/addons/main`；实现包不得改本包签名；`WorldSnapshot` 不内嵌 C02 `StorageView`，`WindowSlot.itemToken` 是 C02 规范键的透传字符串，C03 不解析 NBT。

## 7. 状态、不变量与错误码

- 会话：`OPENING → CONFIRMED → CLOSING → CLOSED`；`OPENING → FAILED`；`CONFIRMED → YIELDED`；`CONFIRMED → FAILED`（窗口丢失）。点击：`NOT_SENT | SENT → ACCEPTED | PARTIAL | REJECTED | TIMEOUT | UNKNOWN`。控制：`AUTO ↔ WAITING_PLAYER/PLAYER/PAUSED`（`resume` 前重核），`STOPPED` 仅显式恢复；`AUTO` 且持租约才可发合成输入。寻路：`PLANNED → MOVING → AT_STANDING`，任意态可 `FAILED/YIELDED/CANCELLED`。
- 不变量：每 `opId` 唯一收据；拒绝/超时/未知/游标阻塞不自动补发；光标物品不丢地；未知显式 `UNKNOWN`；快照/窗口身份/同步不满足 fail closed；合成输入仅由 `InputBridge` 发送（C03 §4）；世界动作只经 `InteractionPort` 与 C02 `StorageService` 等统一端口。
- 错误码（C03 §7，本包只引用）：`001 TARGET_NOT_FOUND`、`002 TARGET_UNREACHABLE`、`003 AIM_BLOCKED`、`004 WINDOW_NOT_CONFIRMED`、`005 WRONG_WINDOW`、`006 WINDOW_LOST`、`007 SNAPSHOT_STALE`、`008 CLICK_REJECTED`、`009 CLICK_TIMEOUT_UNKNOWN`、`010 CURSOR_BLOCKED`、`011 YIELDED`、`012 NO_PATH`、`013 STUCK`、`014 INPUT_OWNERSHIP_CONFLICT`、`015 PARTIAL`、`016 UNSUPPORTED`、`017 CANCELLED`、`018 REPLAY_FORBIDDEN`；仅字符串常量，由 P007/P010 映射为 `Diagnostic`，本包不定义 `Diagnostic`。
- 线程：`WorldQuery.snapshot`、`NavigationService.start/tick/cancel`、`InteractionPort.open/read/click/close` 只在主线程；`NavigationService.plan` 可后台但只读快照；任何迟到结果按 `generation/worldRevision/requestId` 丢弃，不写世界。

## 8. 边界条件表（15 条；完整 18 条见 C03 §9，由实现包逐条测试）

| # | 场景 | 必须行为（错误码） |
|---:|---|---|
| 1 | 本地预测窗口/`windowId==0` | 不可点击；等确认；超时 `004`，不用预测窗口开点 |
| 2 | 目标/容器类型/窗口号/打开序号/槽位数/布局任一不符 | `005`，停点并解绑；不得把当前窗口当目标容器 |
| 3 | 视线被挡、超触距或碰撞范围 | `003`，换候选站位或重规划；不右键硬试 |
| 4 | 点击时玩家 `Esc`/开背包/NEI/接管 | 清未发、停合成输入，会话 `YIELDED`（`011`）；不关/不抢玩家窗口 |
| 5 | 对方关窗/玩家切窗/超时未开 | 已发点击保留 `UNKNOWN`，会话 `FAILED`（`006`）；读回/重开用新 `opId` |
| 6 | 服务端明确拒绝（锁槽/条件/槽位变化） | `008`；不重试旧点击；重读后再决定 |
| 7 | 点击已发但无回执/证据 | 到期 `009`；`UNKNOWN` 不记成功、不自动补发 |
| 8 | 同 `opId` 再提交/上层要求“再点一次” | 返回原收据或 `018`；不得发第二次包 |
| 9 | 关窗/让出前光标有物品 | 放合法位置；无位 `010`+`CURSOR_PENDING`；禁止丢地 |
| 10 | 整组/快速移动只成功一部分 | `015`/`PARTIAL` 记实际数；余量重读后新 `opId` |
| 11 | 快照过期/槽位未同步 | `007` 或 `004`；`fullySynced=false` 不可当可点 |
| 12 | 当前窗口非目标却准备记账到目标 | `005`；不得把任意窗口库存写进目标缓存（防 C-F-11） |
| 13 | 无站位/被实体占据/不可达 | `002`；不穿墙/瞬移；给候选与证据 |
| 14 | 需挖/搭/垫脚或飞行但无能力 | `012`；不规划挖搭/作弊飞行 |
| 15 | 路径走完但没开会目标窗/开了别处 | 不算到站（`005`）；换站位/重规划；到站必须配正确窗口确认；卡住 `013` |

## 9. 测试类与命令

- 本包只冻结 API，**不写测试文件**；C03 §10 冻结类名由实现包补齐：`autocore.window.WindowSessionProtocolTest`、`autocore.nav.NavigationPlannerTest`、`autocore.interact.TargetReachabilityTest`（P033/P039/P040）；`core.control.PlayerControlStateMachineTest`、`core.control.InputOwnershipOrderTest`（P019）；`automation.world.WorldSnapshotContractTest`、`automation.interact.TargetResolverContractTest`、`automation.interact.WindowExecutorContractTest`、`automation.nav.PathExecutionContractTest`、`automation.input.InputBridgeContractTest`、`ui.host.InputOwnershipRoutingTest`（P029/P040/P041/P045/P044/P107）。
- API 冻结包不写实现；上述测试类由对应实现包在自身写集内新增，P003 的验收仅为编译、签名与 ArchUnit（P016）。
- 可复制验收（ASCII 映射盘或 CI 根）：`.\gradlew.bat compileRtsApiJava --console=plain`；实现包落地后 `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.control.*" --tests "com.gtnhrts.rts.test.autocore.window.*" --console=plain`。实机：**未做**；真实开窗、点击、游标归还与寻路执行由 P041/P045 按 `04 K10` 记录，不得以无头测试冒充。

## 10. GitHub 交付

- 分支 `pkg/P003-api-world`（从最新 `rewrite-v2` 拉出，只含 §4 写集）；提交 `feat(r2-api): freeze world, interaction, navigation and control contracts`；PR 标题 `[P003] API 世界、交互与寻路`；标签 `r2` `wave-0` `priority-p0` `module-api`；里程碑 `R2 W0`。
- PR 正文：写集 47 文件；`compileRtsApiJava` 输出；`C03/C01` §2 对齐说明；测试未做、实现归后继包、实机未做；`docs/r2/packages/P003-api-world-interaction.md` 为说明文件。

## 11. 红线与回执

- 不改 C01/C03、不改 P001/P002 文件、不改其它包说明；不新增 MC/Forge/Gson/旧代码 import；不写实现、不写测试、不改构建；不定义 team/server/网络/会话类型；与 C03/C01 不可调和时 → `NEED_CONTRACT_CHANGE` 停工报告，不私造别名。
- 回执：`DONE`；写集 47 个 API 文件；测试：`compileRtsApiJava` 通过（无实现/测试）；实机：未做；偏离：`CloseReason` 由本包补全（C03 引用未展开）；未解决：无（P004 不引用本包；C03 已同步 `api.nav` 输入类型）。
