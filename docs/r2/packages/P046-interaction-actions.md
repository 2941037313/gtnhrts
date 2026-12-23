# P046 · 交互动作：使用、放置、破坏、攻击与机器配置

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P046 · 交互动作（统一方块/机器/工具动作与回执、目标面、所需工具） |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；不新增 `rtsAutoCore`/API 类型） |
| 重要度 / 波次 / 并行组 | P1 / W2 / W2-J |
| 顺序 / 前置包 | 46 / P029（世界快照/修订）、P040（目标解析/站位/射线）、P041（`InteractionPort` 窗口执行器）、P045（移动到站位） |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/actions/**`、`src/test/java/com/gtnhrts/rts/automation/interact/actions/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.interact.actions.lang` |
| 完成后状态 | 5 个 `Instruction` kind（`automation.use/place/break/attack/configure`）可被 core 调度；目标面/触距/工具/保护校验与读回收据可无头验证；窗口/机器配置只经 `InteractionPort`；世界动作只经 P044 合成输入；未确认不重放 |
| 引用不重定义 | `api.core.Instruction`/`InstructionHandler`/`InstructionContext`/`InstructionResult`/`InstructionPolicy`；`api.interact.InteractionPort`/`InteractionTarget`/`OpenPolicy`/`WindowIdentity`/`ClickOp`/`ClickReceipt`/`ClickKind`/`CloseReason`；`api.nav.PlayerControl`/`InputEvent`/`SyntheticInputPort`/`NavigationService`/`NavigationHandle`；`api.world.WorldQuery`/`BlockPos`/`BlockFace`；`api.build.ProtectionPolicy`/`ProtectionDecision`/`GridPos`；不定义窗口/输入/保护新类型 |

## 1. 四层边界

- **做什么**：实现 5 类 `InstructionHandler`：校验可序列化参数；按 P040 解析目标面/站位并核对眼到面射线与触距；需要时经 P045 走到站位；核对手持工具（类别/等级/耐久/AoE）与保护；执行单次动作并读回世界/槽位/实体；输出 `InstructionResult` 与证据；提供只读 `reconcile`；玩家接管/暂停/急停时立即停止并让出。
- **不做什么**：不实现窗口状态机/点击协议（P041）、不实现寻路/移动键（P045）、不实现输入注入（P044）、不做目标解析/站位候选算法（P040）、不做库存转移/取料/投料/规划/预留（P043/P049/P066）、不做蓝图/施工计划/拆除影响清单（P081/P086/P091/P092）、不自行裁决保护（`api.build.ProtectionPolicy` 唯一来源，P047/P086 提供）、不做 AoE/连锁挖掘、不自动换工具/开背包、不攻击玩家或已驯服实体。
- **以什么形式**：`automation.interact.actions` 下 `ActionInstructionHandler` 注册 5 个 kind；每个 kind 一次 `Instruction` 只处理**一个目标/一次槽位配置**（多格/多槽由上层拆多条指令）；对外只暴露 `Instruction` 与 `InstructionResult`；包内 `ActionReceipt`/`ActionEvidence` 不进入 API；错误用 `RTS-ACT-xxx` 与 C03 `RTS-INT-xxx` + `MessageKey`/诊断。
- **做到什么程度**：`r2Test` 用 fake `WorldQuery`/`InteractionPort`/`SyntheticInputPort`/`ProtectionPolicy`/`PlayerControl` 覆盖正常、边界、失败/恢复；真实方块交互、真实窗口、工具耐久、攻击与保护由实机手册验证，本包**未实机**。

## 2. 上下文（只读）

- `02 §6.2/§7/§8/§14`、`04 §1–§5`、`09 ADR-06/07/17/19`、`08 §4.2–§4.4`（旧动作缺口作反例）；`C03 §3/§4/§6/§7/§8/§9`（目标/窗口/收据/让出/边界）、`C01 §3/§4`（指令/INTENT/UNCERTAIN/恢复）、`C06 §3/§5`（`ProtectionPolicy`/`ProtectionSource`/`GridPos`）、`C07 §4 U3`（输入 owner）。
- 只读 P029（快照）、P040（`TargetResolver`/`StandingSpot`）、P041（`InteractionPort` 实现与 `OpenPolicy.standard()`）、P044（`SyntheticInputPort` 合成键鼠）、P045（移动执行）、P086/P091（保护与施工上层）、P047（被动保护经 `ProtectionPolicy`）；不读旧 `BlockPlaceAction`/`MineBlockAction`/`GuiClickDriver` 照抄，不沿用其“当前窗口=目标”假设。

## 3. 精确写集（新增；其它路径一律禁止）

```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/actions/
  ActionKind.java ActionRequest.java ActionReceipt.java ActionStatus.java ActionEvidence.java
  ActionState.java ActionCodes.java ActionInstructionKinds.java ActionInstructionHandler.java
  ActionDriver.java ActionContext.java ActionRecovery.java ActionDiagnostics.java
  TargetAimVerifier.java HeldToolProbe.java HeldToolView.java ToolRequirement.java ToolChecker.java
  BlockActionPort.java SyntheticBlockActionPort.java UseBlockAction.java PlaceBlockAction.java
  BreakBlockAction.java AttackAction.java ConfigureMachineAction.java ActionProtectionGuard.java
src/test/java/com/gtnhrts/rts/automation/interact/actions/
  ActionHandlerContractTest.java UsePlaceBreakActionTest.java AttackActionTest.java
  ConfigureMachineActionTest.java ActionYieldRecoveryTest.java ProtectionGuardTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.interact.actions.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.interact.actions.lang
```

- 语言键：`rts.automation.interact.actions.invalidArgs`、`unsupported`、`targetChanged`、`toolRequired`、`toolUnsafe`、`rejected`、`unconfirmed`、`windowUnusable`、`protectionDenied`、`targetForbidden`、`yielded`；双语言同键、UTF-8 无 BOM。
- 禁止：修改 `build.gradle.kts`/CI/旧源码/旧测试/P029/P040/P041/P044/P045 写集/P086/P091；不 `import` `rtsUi`/`rtsArchitect`/`main`/旧代码；不新增 API/`InteractionPort` 方法/指令 kind 之外的动作入口。

## 4. 契约与类型

- **指令 kind 与参数（`Instruction.kind`；`args` 为字符串键值，严格校验，未知键拒绝）**：公共 `dim/x/y/z/face`（`BlockFace` 名）、`expectedBlockId`/`expectedStateKey`、`maxReachMm`、`autoMove`（默认 `true`）。`automation.use`：`hand`（`MAIN`/`OFF`）、`sneak`；仅用于不开窗的世界使用。`automation.place`：`itemToken`（可空，非空时与手持物字面比较）、`sneak`；单格。`automation.break`：`toolClass`、`minHarvestLevel`、`minDurability`、`maxBreakTicks`；单格。`automation.attack`：`entityId`（UUID/稳定 id）、`entityType`、`maxSwings`、`swingCooldownTicks`；仅非玩家/非已驯服实体。`automation.configure`：`containerType`、`slot`、`expectedItemToken`、`expectedCount`、`targetItemToken`、`targetCount`、`clickKind`（`PICKUP`/`PLACE`/`QUICK_MOVE`/`SWAP_HOTBAR`）、`button`；一次只做一个槽位操作。
- **回执与状态**：`ActionStatus{NOT_SENT,SENT,ACCEPTED,PARTIAL,REJECTED,TIMEOUT,UNKNOWN}`；`ActionReceipt(actionId,kind,status,evidence,observedAtTick,code)`；`ACCEPTED` 必须读回确认，`PARTIAL` 记实际量，`REJECTED` 仅已确认拒绝，`TIMEOUT/UNKNOWN` 不记成功。`ActionState{INIT,MOVING,AIMING,READY,SENT,VERIFYING,DONE,FAILED,YIELDED,CANCELLED}`；映射到 `InstructionResult`：`COMPLETED/PARTIAL/FAILED/CANCELLED/UNCERTAIN`，证据放 `evidence`（`block_before/after`、`slot_before/after`、`item_before/after`、`entity_health`、`tool_durability`、`window_id` 等）。
- **与 `InteractionPort` 的边界（重要）**：`configure` 只走 `InteractionPort.open/read/click/close/abortPending`（窗口身份/同步/点击/游标/关窗规则全按 C03）。C03 `InteractionPort` 只冻结窗口操作，P003 明确不定义非开窗动作（use/place/break/attack）专用回执；本包不新增 API、不私改 C03，非开窗动作由 `BlockActionPort`（`SyntheticBlockActionPort`，包内唯一实现）经 P044 `SyntheticInputPort` 发合成鼠标键并在 P029 读回；若总控要求它们也必须是 `InteractionPort` 的冻结方法 → 按 §10 停工报 `BLOCKED(CONTRACT-GAP, C03)`，不绕过。
- **保护**：`place`/`break` 每次副作用前必须从 `RtsServices` 取得 `api.build.ProtectionPolicy` 并 `check(new GridPos(x,y,z), "PLACE"|"BREAK"|"CONFIGURE", revision)`；无策略、`UNKNOWN` 或 `DENY` → `RTS-ACT-010`，不发动作（`place/break` fail-closed）；`use/configure` 若策略已注册同样核对。工作区/仓储白黑名单不是保护，本包不拿 P047 的访问规则冒充保护。
- **工具**：`HeldToolProbe` 只读主手物品与工具属性；`ToolChecker` 按 `ToolRequirement` 校验工具类别/采集等级/剩余耐久/AoE 标志；未知工具/未知 AOE 能力 fail-closed（`RTS-ACT-005`）；不自动换手、不消耗/修复工具，耐久变化只作证据；`itemToken` 仅作字面比较，不重造 `ItemKey`/NBT 规范化。

## 5. 实现规格（状态、输入输出、错误、线程、幂等）

- **输入/准备**：`begin` 校验参数与 kind（未知/缺参 → `RTS-ACT-001`/`002`，不写世界）；读取 P029 快照与 P040 解析目标/站位；目标不存在 `RTS-INT-001`，站位不可达 `RTS-INT-002`；`autoMove=true` 且不在触距内时，经 P045 `NavigationService.start` 走到候选站位，`AT_STANDING` 后重新解析并核对目标面（变化 `RTS-ACT-003`/`RTS-INT-007`）；`begin` 返回 `RUN` 或已确认失败终态，不发送任何动作。
- **目标面与触距**：目标面须真实暴露（面外一格非实心阻挡）、眼到面射线无遮挡、在 `maxReachMm`/`StandingSpot.eyeReach` 内、不在目标碰撞内；不满足 → `RTS-INT-003`，换候选站位或 `002`；**每次发送前重新核对**当前位置/视线/方块身份；不“右键硬试”。
- **执行分路**：`use` 经 P044 发右键并读回方块/手持变化；若发现窗口打开（`PlayerView.openWindowId != 0` 或 owner 变化）立即停手、不点窗口，报 `RTS-ACT-002`/`RTS-INT-016` 并保留 `UNKNOWN`（容器/机器请走 `configure`）。`place` 核对 `face` 邻格可替换、手持物匹配、保护通过后发右键，读回新方块并核对物品消耗；单格、不 AoE、不替换液体/不可替换块。`break` 每 tick 核对目标身份/工具/保护后按住左键，至多 `maxBreakTicks`，中断/换块/工具断裂即停并释放；读回空气/可替换并记录耐久证据；不把掉落当已入库。`attack` 核对实体身份/类型（非玩家、非已驯服）、射线/触距后每次至多一击（`swingCooldownTicks`），读回生命/消失；目标消失 `RTS-INT-001`，无伤害变化且达上限 → `RTS-ACT-006/007`，不无限连击、不 AoE。
- **`configure` 流程**：`open(target, OpenPolicy.standard())` → 轮询 `read` 等 `CONFIRMED`，核对 `windowId!=0`、`fullySynced`、`WindowIdentity` 六元组与 `containerType`（不符 `RTS-INT-004/005/006`，立即停点并解绑）→ 核对槽位 `expectedItemToken/expectedCount` → 生成新 `opId`（`instructionId + "#cfg"`，永不复用）发一次 `ClickOp` → 读回收据与槽位（`ACCEPTED` 须读回，`PARTIAL` 记实际，`REJECTED/TIMEOUT/UNKNOWN` 不重放，旧 `opId` 再提交返回原收据或 `RTS-INT-018`）→ 光标非空只经合法 `PLACE` 放回；无位 `CURSOR_PENDING`/`RTS-INT-010`，不关窗、不丢地 → 关窗（`NORMAL`/`YIELD`）后返回。布局不支持/非配置窗口 → `RTS-ACT-008`，不猜槽位、不点。
- **让出/取消/恢复**：`ctx.cancelRequested`、`PlayerControl` 非 AUTO、`InputOwner!=WORLD`（IME/UI/NEI/页面）或玩家接管时：停止未发输入与点击；`configure` 调 `abortPending`，光标空时 `close(YIELD)`，玩家窗口不关、不抢焦点；已发未确认保留 `UNCERTAIN`/`RTS-INT-011/014`，未发 `CANCELLED`/`RTS-INT-017`。**不重放**：`reconcile` 只读核对（P029 当前方块/实体/手持；`configure` 仅在已有匹配窗口时 `read`，不 `open/close/click`），返回 `COMPLETED/PARTIAL/FAILED/CANCELLED` 或 `UNCERTAIN`；不能核对 → `UNCERTAIN`，由上层转 `NEEDS_ATTENTION`。恢复后不续用旧 `opId`/旧会话/旧快照；新动作必须新 `Instruction`、新 `openSeq`、新 `opId`。
- **线程/预算/幂等**：全部 `@MainThread`；每 tick 至多一次点击（`configure`）或一批 ≤4 个合成事件；不阻塞/不 sleep/不建线程/不读墙钟；超时由 `InstructionPolicy.timeoutTicks` 与本地 tick 上限（`maxBreakTicks`/`maxSwings`/开关窗预算）控制，超时即停并判 `UNCERTAIN`/`FAILED`；同一 `InstructionId` 只执行一次，重复 `begin` 拒绝 `RTS-INT-018`；`opId`/`ActionReceipt` 只记录，不重发。
- **错误码**：`RTS-ACT-001` 参数非法；`002` 动作/目标不支持（含 use 开窗）；`003` 目标/槽位/实体身份变化；`004` 缺少所需工具；`005` 工具不安全（等级/耐久/AoE/未知）；`006` 动作被拒（游戏/服务端确认）；`007` 动作未确认（超时/无证据）；`008` 窗口不可配置；`010` 保护拒绝/未知/无策略；`011` 目标禁止（玩家/已驯服/液体/不可破坏/脚下）；`RTS-INT-001/002/003/004/005/006/007/008/009/010/011/012/013/014/016/017/018` 按 C03 语义复用；诊断字段仅 id/kind/位置/错误码/证据摘要，不放聊天/玩家坐标全量。

## 6. 边界表（12 条；每条至少 1 个无头测试）

| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 未知 kind/缺参/未知 arg/非法坐标 | `RTS-ACT-001`/`002`；不写 INTENT 之外的副作用、不发输入/不开窗 | `ActionHandlerContractTest` |
| 2 | 目标面被挡/超触距/视线不通/站立无候选 | `RTS-INT-003`/`002`；移动或失败；不右键硬试 | `UsePlaceBreakActionTest` |
| 3 | 解析后目标被替换/状态变化/方块消失 | `RTS-ACT-003`/`RTS-INT-007`；停手、重解析；不按旧快照发动作 | `UsePlaceBreakActionTest` |
| 4 | 工具缺失/类别不符/等级不足/耐久不足/AoE 或未知工具 | `RTS-ACT-004`/`005`/`011`；不发送；不自动换工具、不猜 AOE | `ActionHandlerContractTest` |
| 5 | `use` 目标是容器/机器并打开窗口 | 不点窗口；`RTS-ACT-002`；窗口不归本包、不关玩家窗口；容器走 `configure` | `UsePlaceBreakActionTest` |
| 6 | `place`/`break` 保护 `DENY`/`UNKNOWN`/策略缺失 | `RTS-ACT-010`；不发动作；工作区/名单不能放行；每次副作用前按当前 revision 重查 | `ProtectionGuardTest` |
| 7 | 破坏中工具断裂/方块被替换/读回未变 | 停输入；`RTS-ACT-003`/`006/007`；读回为准，掉落不记入库，不重试 | `UsePlaceBreakActionTest` |
| 8 | `configure` 本地预测窗口/`windowId==0`/未同步/错窗/错槽位 | `RTS-INT-004`/`005`/`007`；停点解绑；不点预测窗口、不复用旧 `openSeq` | `ConfigureMachineActionTest` |
| 9 | `configure` 点击 PARTIAL/REJECTED/TIMEOUT/重复 `opId`/光标有物 | `PARTIAL` 记实际；`RTS-INT-008/009/018`；不重放；光标有物 `RTS-INT-010`+`CURSOR_PENDING`；不丢地、不关窗 | `ConfigureMachineActionTest` |
| 10 | 动作中玩家输入/UI/IME/暂停/急停/切维 | 立即停合成键/点击并 `abortPending`；`RTS-INT-011`/`014`；不关玩家窗口、不抢回；已发未确认 `UNCERTAIN` | `ActionYieldRecoveryTest` |
| 11 | 已发动作后崩溃/重登/恢复核对 | `reconcile` 只读；`COMPLETED/PARTIAL/FAILED/UNCERTAIN`；不重开窗/不重点击/不重发输入；`UNCERTAIN`→待核对 | `ActionYieldRecoveryTest` |
| 12 | 攻击玩家/已驯服实体/目标消失/无伤害达上限 | 拒绝 `RTS-ACT-011`；目标消失 `RTS-INT-001`；达上限 `RTS-ACT-006/007`；不连击、不 AoE | `AttackActionTest` |

## 7. 施工步骤

1. 落 `ActionKind`/`ActionCodes`/`ActionInstructionKinds`/`ActionRequest`/`ActionReceipt`/`ActionEvidence`/`ActionState` 与参数校验、`ActionInstructionHandler` 注册骨架；写 `ActionHandlerContractTest`（#1、#4）与 fake `InstructionContext`。
2. 落 `TargetAimVerifier`（接 P040/P029）与 `HeldToolProbe`/`ToolRequirement`/`ToolChecker`；接 P045 移动到站位与到站重解析；写 `UsePlaceBreakActionTest`（#2、#3、#7）。
3. 落 `SyntheticBlockActionPort` 与 `Use/Place/Break/Attack` 四个动作（只经 P044 合成输入 + P029 读回）；写 `AttackActionTest`（#12）；接 `ActionProtectionGuard`（从 `RtsServices` 取 `api.build.ProtectionPolicy`，不存在即 place/break fail-closed）；写 `ProtectionGuardTest`（#6）。
4. 落 `ConfigureMachineAction` 接 P041 `InteractionPort`；写 `ConfigureMachineActionTest`（#8、#9），覆盖预测窗口、错窗、部分点击、游标阻塞、`opId` 不重放。
5. 落 `ActionRecovery`/`ActionYieldRecoveryTest`（#10、#11）与 `ActionDiagnostics`/`automation.interact.actions.lang`；核对无 `rtsUi`/`rtsArchitect`/`main`/旧代码 import。若要求非开窗动作走冻结 `InteractionPort` 方法而 C03 无此方法 → 停工报 `BLOCKED(CONTRACT-GAP, C03)`，不私改契约/不绕过。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））

```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.interact.actions.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.interact.*" --tests "com.gtnhrts.rts.automation.nav.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：6 个测试类全绿，边界表逐行正/反例；`r2Check` 通过；无旧代码/`rtsUi`/`rtsArchitect`/`main` import；**实机：未做**（真实放置/破坏/攻击/工具耐久/机器配置窗口/保护拒绝须在独立 GTNH 实例按 `04 K10` 记录实例/版本/存档/步骤/日志；无头测试不得冒充实机）。

## 9. GitHub 交付

- 分支 `pkg/P046-interaction-actions` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-interact): add use/place/break/attack/configure instruction handlers`；PR 标题 `[P046] 交互动作：使用、放置、破坏、攻击与机器配置`；标签 `r2` `wave-2` `priority-p1` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2`，列出 26 个源文件 + 6 个测试 + 2 个语言片段、指令 kind/参数表、C03 边界映射、命令输出、未实机声明、`InteractionPort` 边界与 P086/P091 保护接缝。

## 10. 红线与回执

- 只写 §3；不新增 API/动作专用收据类型/`InteractionPort` 方法；不直接调用 Minecraft 点击/开窗/放置/破坏 API（窗口/机器配置只走 `InteractionPort`，世界键鼠只经 P044 `SyntheticInputPort`）；不重放/不猜槽位/不丢地/不 AoE/不自动换工具/不攻击玩家；不裁决保护、不把工作区/名单当保护；不建线程/不阻塞/不读墙钟；**C03 非开窗动作缺口**按 §7 第 5 步报 `BLOCKED`，不改 C03/P041/P044/P045。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增文件；`r2Test` 命令与通过/失败数；实机未做；偏离（无/列表）；未解决（`InteractionPort` 非开窗动作契约缺口、P040 目标面/站位签名、P041 点击收据、P086 `ProtectionPolicy` 注册时机、P045 移动到站）；给后继接口：5 个 `Instruction` kind + `ActionCodes`；P066/P091/P092 只提交 `Instruction`，P086/P047 注册 `api.build.ProtectionPolicy`，P041 提供 `InteractionPort`，P044 提供 `SyntheticInputPort`。
