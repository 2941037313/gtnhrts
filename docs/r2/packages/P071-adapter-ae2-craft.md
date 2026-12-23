# P071 · AE2 网络代工、请求跟踪与续取

| 字段 | 值 |
|---|---|
| 包 ID | P071 |
| 名称 | AE2 网络代工、请求跟踪与续取 |
| 模块 | `automation`（纯逻辑 `rtsAutoCore`，MC 适配 `rtsAutomation`） |
| 重要度 | P1 |
| 波次 / 并行组 | W3-I |
| 顺序 | 71（见 `03`） |
| 前置包 | P036、P064 |
| 后继影响 | P073、P074 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/ae2/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/production/ae2/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/ae2/**`；`src/test/java/com/gtnhrts/rts/automation/production/ae2/**`；`automation.production.ae2.lang` |
| 完成后仓库状态 | `Ae2Port` 可提交/轮询 AE2 请求；先记账后发送、同 id 不重发；空网络保守、权限显式失败、断窗续取可验；未确认不计可用 |

## 1. 目的与四层边界
**做什么**：实现 C05 的 AE2 执行侧：经终端读取已同步库存与可制作项；按 `Ae2Request` 记账、提交、等待、部分到货续取、超时与断窗处理；区分空网络、未知、权限、电量、范围与接入点；只在 `craftable` 已确认时发 `CRAFT_REQUEST`。
**不做什么**：不做配方/规划（C04/P050/P064）、不改 `Plan`；不选站、不驱动阶段、不收料（P067/P073）；不建账本（C02/P017）；不写 AE2 样板、不规划 CPU、不合并网络、不改 AE2 配置；不写旧 AE2/合成代码，不写团队/服务端。
**以什么形式**：`autocore.production.ae2.*` 纯 JDK 做空网络判定、权限判定、请求状态归约、续取决策与代工闸门；`automation.production.ae2.*` 实现 C05 `Ae2Port`，只经 C02 仓储/账本、C03 窗口与 AE2 终端适配读/发；类型取 C05/C02/C03，MC 对象不进入纯层。
**做到什么程度**：C05 §6 边界 14–16、E09、X03/X04 的 AE2 部分逐条有正/反例；未同步/空/未知不自信；权限/电量/范围/接入点/连续断窗显式失败；未确认不重发、不计数、不换源（手动）；真实终端交互另列实机步骤与结果。

## 2. 上下文与接缝
- 契约：C05 §2（`Ae2Request`、`Ae2RequestKind`、`Ae2RequestState`、`Ae2Port`）、§3 AE2 状态机、§4.6/§4.9/§4.10、§5 错误码、§6 边界 14–16、§7 E09/X03/X04、§8 测试；C02（`StorageSnapshot`/`StorageEntry`/`Confidence`/`Source.AE2_TERMINAL`、`SupplyClaim`、`ReservationLedger`、空网络/缓存规则）；C03（`WindowSnapshot`/`ClickReceipt`/`InteractionPort`、`Observation`）；C04（`Plan`/`RecipeCatalog` 只读）；P005。
- 上游：P036 提供终端库存/可制作项读取与 `gridIdentity`；P064 给出可执行 `Plan`；P029 提供 `Observation`；P017 账本与 `SUPPLY` 预留；P067/P073 把请求结果接进阶段与收料。
- 下游：P073 经 `Ae2Port.submit/poll` 驱动等待、续取与换仓；P074 读 `Ae2Request.state/evidence` 生成失败证据与重规划原因。
- 不读旧 AE2/合成源码；不改 C02/C03/C04/C05、`api.*`、build/CI；缺 `Ae2Port`/仓储/账本签名写 `BLOCKED`，跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/ae2/
  package-info.java Ae2RequestTracker.java Ae2NetworkGate.java Ae2ContinuationPlanner.java Ae2CraftGate.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/ae2/
  package-info.java Ae2TerminalReader.java Ae2RequestPort.java Ae2WindowVerifier.java Ae2RequestEvidence.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/ae2/
  Ae2RequestStateTest.java Ae2EmptyNetworkTest.java Ae2ContinuationTest.java
src/test/java/com/gtnhrts/rts/automation/production/ae2/
  Ae2WithdrawalTest.java Ae2CraftRequestTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.production.ae2.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.production.ae2.lang
```
**禁止**：不改 `api.*`、C04 规划、`automation.production.actions.*`（P066）、`collect.*`（P067）、`shared.*`（P068）、`line.*`（P069/P070）、`driver.*`（P073）、旧 AE2/合成代码、build/CI；不新增样板/CPU 规划逻辑；不写团队/服务端。

## 4. 契约与类型
- 实现 C05 `Ae2Port`：`Ae2Request submit(Ae2Request draft)`（draft 为 `DRAFT`，返回 `RECORDED` 或显式失败）与 `Ae2Request poll(String requestId)`；不增改 C05 类型、字段、枚举、错误码。
- 请求字段：`requestId`、`orderId`、`stageId`、`continuationOf`、`kind`、`gridIdentity`、`terminalRef`、`key`、`requested`、`confirmed`、`state`、`submittedTick`、`evidence`；`key` 用 C02 `ResourceKey.canonical()`；`gridIdentity` 只取终端确认值，不按坐标或显示名猜。
- `WITHDRAW_EXISTING` 只用已同步库存；`CRAFT_REQUEST` 只在终端可制作项/网络能力确认 `craftable >= requested` 时发，不写样板、不规划 CPU。
- 在途登记：先写请求记录与收据意图，并以 C02 `SUPPLY` 登记，再 `submit`；到货确认后才 `confirm` 或转 `OUTPUT`；未确认/未知不计可用、不算到账；账本由 P017 实现，本包只调用。
- `evidence` 存稳定错误码与证据引用（`gridIdentity`、终端、槽/窗口、收据、tick）；不存 UI 文案；`EMPTY_CONFIRMED` 仅作读取结论证据，不新增 `Ae2RequestState`。
- 缺 C05 `Ae2Port` 或 C02 仓储/账本接口：不复制类型，写 `BLOCKED`；跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 5. 实现规格
- **只读已同步终端**：从终端已同步 `ItemRepo` 与已知 `gridIdentity` 读；`fullySynced=false`、`Observation` 过期、无终端、多终端身份不明 → `UNKNOWN`，不合并未知网络、不覆盖旧快照、不据此扣可用；空 `StorageSnapshot` 仅 `Confidence.CONFIRMED`、稳定同步 ≥`ae2SyncStableTicks`（16）且距同步 ≥`ae2SyncMinTicks`（25）才判 `EMPTY_CONFIRMED`，否则 `UNKNOWN`（`017`）。
- **提交与跟踪**：`AWAITING` 期间按固定节拍 `poll`；`submittedTick` 起 `ae2UnconfirmedTicks`（120）无到账 → `STORAGE_UNAVAILABLE`（`019`），自动执行可换仓储，手动执行显式失败；`TIMEOUT` 保留请求与已确认量，不重发同 id；`PARTIAL` 只记已确认量，余量走续取。
- **续取**：新 `requestId`，`continuationOf=原 requestId`，`requested=原 requested−confirmed`；`confirmed` 以收据/仓库实读为准，不按请求量；续取前重读终端库存与网络身份；原请求置终态或留证。
- **断窗**：窗口丢失、被抢占或被玩家关闭 → `WINDOW_INTERRUPTED`（`020`）；先 `poll`/实读确认在途请求结果，再决定续取或失败；连续 2 次中断 → 失败并留证，不无限重试。
- **权限/电量/范围/接入点**：安全终端拒绝、无权、越界、能量不足、接入点不满足 → `PERMISSION_DENIED`/`STORAGE_UNAVAILABLE`（`018/019`）显式失败；记录终端、网络与原因；不静默降级、不换网络、不绕权限。
- **手动 vs 自动**：手动取料失败不悄悄换源，只报失败与证据；自动执行只在 `STORAGE_UNAVAILABLE` 时换仓，换仓写 `PlanDeviation`/证据交 P073 复算，不换权限与网络身份；`CRAFT_REQUEST` 无权限即失败，不转样板。
- **不重发**：同 `requestId` 永不重发；`AWAITING`/`PARTIAL` 未确认不重放；重启/重登只按记录 `poll` 核对在途，`UNKNOWN` 进待核对；已发未确认交 P073 进 `NEEDS_ATTENTION`。
- **收据**：提交、到货、续取、超时、失败各写收据与稳定错误码；`CONFIRMED`/`PARTIAL` 才计数；`UNCONFIRMED` 保留未知；不由本包直接改 `MachineRun`/`StageRun`。

## 6. 算法预置
- **空网络（不自信）**：输入 = 终端 `fullySynced`、稳定同步时长、`gridIdentity`、`StorageSnapshot.confidence/entries`、`Observation`。仅“已同步 + 稳定 ≥16t + 距同步 ≥25t + `CONFIRMED` + 空 entries” → `EMPTY_CONFIRMED`；任一缺失 → `UNKNOWN`（`017`）。`EMPTY_CONFIRMED` 只说明该网络此刻无货/不可达，不删除其他网络缓存、不合并网络、不清未归属订单的 `SUPPLY`；旧缓存仍只读；未知不是 0，不据此报缺料或完成。
- **权限**：输入 = 终端安全状态、玩家/自动化权限、范围与距离、能量、接入点、`gridIdentity` 一致性。任一不满足 → `PERMISSION_DENIED`（`018`）或 `STORAGE_UNAVAILABLE`（`019`，能量/接入点），立即停发并留证；同请求不重试；手动不换源；自动换仓仅限存储不可用，必须新记录/新证据并交 P073 复算，不换 `gridIdentity`。
- **续取**：`AWAITING` 到账 `PARTIAL` → `confirmed += 实收`，`remaining = requested − confirmed`；`remaining>0` 时生成新 `requestId`、`continuationOf=原 id`、`requested=remaining`，先记账再发；原 id 终结并留证；断窗前先核对在途，不得同时开第二笔；连续 2 次 `WINDOW_INTERRUPTED` 或 120t 无到账按失败处理，不再循环。
- **代工闸门**：仅 `CRAFT_REQUEST` 且可制作项/网络能力已确认 `craftable >= requested`；未确认或未知不“先发再等”；不写样板、不规划 CPU；代工与取现共用请求跟踪、超时与续取。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 空网络但未稳定同步或未 `CONFIRMED` | 判 `UNKNOWN`，不判 `EMPTY_CONFIRMED`；不清旧缓存、不覆盖旧快照、不当缺料 | 017 |
| 2 | 稳定同步后 `CONFIRMED` 空网络 | 仅该网络此刻确认为空；其他网络/未知不受影响；旧货不得当本单可用 | 017 |
| 3 | 未同步、无终端、多终端身份不明 | 返回 `UNKNOWN`；不合并未知网络、不覆盖旧快照、不据此扣可用 | 017 |
| 4 | 权限、越界、电量或接入点不满足 | 显式失败并留证；不重试、不换网络、不绕权限 | 018/019 |
| 5 | 120t 无到账 | 置 `STORAGE_UNAVAILABLE`；自动换仓或手动失败；保留已确认量，不重发 | 019 |
| 6 | 部分到货 | 只记已确认 `confirmed`；续取用新 id、`continuationOf`、`requested=remaining`；原 id 不重发 | 008/009 |
| 7 | 窗口中断 | 先核对在途再续取/失败；连续 2 次失败；不并发第二笔 | 020 |
| 8 | 手动失败与自动换仓 | 手动不悄悄换源；自动换仓留证据并交 P073 复算；均不换网络身份 | 017/019 |
| 9 | 可制作项未确认 | 不发 `CRAFT_REQUEST`；不写样板、不规划 CPU；未知不是 0 | 017 |
| 10 | 重登、重启或取消 | 只核对已发请求；未确认进 `NEEDS_ATTENTION` 不重放；取消不撤回已发生动作 | 008/025/027 |

## 8. 施工步骤与验证命令
1. 核对 C05 `Ae2Port`/`Ae2Request*`、C02 仓储/账本、C03 窗口接口；缺则 `BLOCKED`，不复制类型。
2. 写 `autocore.production.ae2.*`：空网络判定、权限判定、请求状态归约、续取计划、代工闸门；纯 JDK，无 MC/Gson/旧代码。
3. 写 `automation.production.ae2.*`：终端读取适配、`Ae2Port` 实现、窗口与收据核对、账本登记；只走冻结端口。
4. 写测试：纯测试 `Ae2RequestStateTest`、`Ae2EmptyNetworkTest`、`Ae2ContinuationTest`；R2 测试 `Ae2WithdrawalTest`、`Ae2CraftRequestTest`；覆盖边界 14–16、E09、X03/X04。
5. 运行：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.ae2.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.ae2.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
6. AE2 实机步骤另列：终端同步、空网络、权限拒绝、断窗、代工；无头测试不冒充实机；未实机项如实记“未实机”。

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P071-adapter-ae2-craft`；PR `[P071] AE2 网络代工、请求跟踪与续取`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): add AE2 request tracking and continuation`、`test(r2-production): cover AE2 empty network permission and resume`。
- 红线：不把空/未同步/未知当空网络；不覆盖旧快照、不合并网络；不重发同 `requestId`；权限/电量/范围不静默降级；手动不悄悄换源；不写样板、不规划 CPU；未确认不计到账；不改 API/build/CI/旧代码；不写团队/服务端。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；边界 14–16、E09、X03 证据；实机步骤与结果或未实机项；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
