# P074 · 生产诊断、失败证据与重规划

| 字段 | 值 |
|---|---|
| 包 ID | P074 |
| 名称 | 生产诊断、失败证据与重规划 |
| 模块 | `automation`（纯逻辑 `rtsAutoCore`，MC 适配 `rtsAutomation`） |
| 重要度 | P1 |
| 波次 / 并行组 | W3-J |
| 顺序 | 74（见 `03`） |
| 前置包 | P010、P048、P063、P073 |
| 后继影响 | P075、P078 与诊断/回执 UI 消费方 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/diag/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/production/diag/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/diag/**`；`src/test/java/com/gtnhrts/rts/automation/production/diag/**`；`automation.production.diag.lang` |
| 完成后仓库状态 | 生产失败/阶段/收据/偏差/缺口/重规划原因可读；证据含 stage/pos/receipt/tick 且不误报；只读投影，不改 `Plan`/收据/世界，不重放动作 |

## 1. 目的与四层边界
**做什么**：实现 C05 的生产诊断与失败证据：把 P073 的订单/阶段/机器/收据/偏差/取消事实、P067 `blockerCode`、P071/P072 请求证据、P063 `PlanDiagnostic`/`ShortageProof`、P048 交互收据、P010 诊断通道，投影成可核对的失败证据链、阶段差异、缺口证据与重规划原因；明确区分缺料、站点/端口、收据未确认、输出未收齐、AE2、LP、取消与恢复待处理。
**不做什么**：不执行动作、不派发/换站、不收料、不发 AE2/LP、不撤单、不改 `Plan`/收据/`StageRun`、不写世界或库存、不重放旧动作；不替代 P010/P048/P063 的诊断通道；不做 UI 渲染；不新建证据账本；不写团队/服务端。
**以什么形式**：`autocore.production.diag.*` 纯 JDK 做证据归一、失败分类、重规划原因推导、阶段差异与稳定排序；`automation.production.diag.*` 只读采集 P073/端口事件并发布诊断，不持有世界写权限；冻结类型取 C05/C04/C02/C03/C01，内部 `FailureEvidence`/`ReplanReason`/`StageDiff` 仅供本包投影，不进 `api.*`。
**做到什么程度**：C05 §5 错误码与 §6 边界 1–19 的诊断部分、E06–E10、X01–X05 逐条可断言；缺料不误报、预算耗尽不当缺料、未知不当 0、权限/空网络不混因、取消不冒充失败；同一输入稳定同序同结果；真实机器证据另列实机步骤与结果。

## 2. 上下文与接缝
- 契约：C05 §2（`Receipt`/`ReceiptKind`/`ReceiptStatus`、`StageRun`/`StageState`、`PlanDeviation`、`OutputOwner`、`CancelReport`、`Ae2Request`、`LpOrder`、`CollectionResult`）、§3、§4、§5 错误码 `RTS-EXEC-001..030`、§6 边界、§7 向量、§8；C04 §5/§6（`PlanDiagnostic`、`PlanSeverity`、`ShortageProof`、`ShortageCause`、`RTS-PLAN-001..018`）；C02（`TransferReceipt`、`ReceiptState`、`RTS-RES-xxx`）；C03（`ClickReceipt`/`CloseReceipt`/`Observation`、`RTS-INT-xxx`）；C01（`TaskId`/`CancelToken`、任务诊断）；P005。
- 上游：P073 产生订单/阶段/机器/收据/偏差/取消报告；P067 给 `CollectionResult.blockerCode`；P071/P072 给 `Ae2Request`/`LpOrder` 的 `state/evidence`；P068 给 `PortClaim`；P063 给计划诊断；P048 给交互诊断；P010 提供诊断通道与展示/留存策略。
- 下游：P075/P078 与诊断 UI 只读消费本包输出；本包不反向依赖它们；证据留存与重启读取沿用 P010/P073 的既有策略。
- 不读旧诊断/失败日志源码；不改 C05/C04/C02/C03、`api.*`、build/CI；缺 `Receipt`/`PlanDiagnostic`/`ShortageProof`/`CancelReport` 等冻结字段或诊断通道写 `BLOCKED`；跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/diag/
  package-info.java FailureEvidence.java EvidenceChain.java FailureClassifier.java
  ReplanReason.java StageDiff.java EvidenceOrder.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/diag/
  package-info.java ProductionDiagnosticCollector.java ReceiptEvidenceReader.java
  PlanGapProjector.java CancelReportProjector.java DiagPublisher.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/diag/
  FailureEvidenceTest.java ReplanReasonTest.java EvidenceOrderTest.java
src/test/java/com/gtnhrts/rts/automation/production/diag/
  ProductionDiagnosticsContractTest.java FailureEvidenceContractTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.production.diag.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.production.diag.lang
```
**禁止**：不改 `api.*`、C04、`driver.*`（P073）、`collect.*`（P067）、`actions.*`（P066）、`queue.*`（P065）、`shared.*`（P068）、`line.*`（P069/P070）、`ae2.*`（P071）、`lp.*`（P072）、旧代码、build/CI；不自建持久化账本/诊断通道；不写团队/服务端。

## 4. 契约与类型
- 不新增冻结公共类型；`FailureEvidence`/`EvidenceChain`/`ReplanReason`/`StageDiff` 仅为本包内部只读投影，不替代、不改名 C05 `Receipt`/`StageRun`/`CancelReport` 或 C04 `PlanDiagnostic`/`ShortageProof`。
- 证据字段：`orderId`、`stageIndex/stageId`、机器/站点、动作/`Receipt` 引用、`code`（C05/C04/C02/C03/C01 既有错误码）、`evidenceRef`、`tick`、`dedupeKey`；无证据的字段显式标缺失，不填默认站点/坐标/数量。
- 重规划原因字段：触发原因、旧/新 `planGeneration`、`PlanId`、路线/数量是否变化、`PlanDeviation`、`ShortageProof` 引用、保留收据、重规划计数；与 C04 `RTS-PLAN-006/016/018` 和 C05 §4.9 对齐。
- 错误码只引用既有 `RTS-EXEC-xxx`/`RTS-PLAN-xxx`/`RTS-RES-xxx`/`RTS-INT-xxx` 与 C01 任务码；不改号、不另造替代码；玩家文本用 `MessageKey` + `lang`，判断只看结构化字段/代码，不看文案。
- 所有输出只读；若需要新增冻结码或字段，停工回执 `NEED_CONTRACT_CHANGE`，不自行扩契约。

## 5. 实现规格
- **只读采集**：只读 P073 已产出的订单/阶段/机器/收据/偏差/取消报告、P067 `CollectionResult`、P068 `PortClaim`、P071/P072 `state/evidence`、P063 `PlanDiagnostic`/`ShortageProof`、P048 交互收据与 P010 诊断；不重读世界做判断、不执行动作、不重放旧 `opId`；重启只读既有持久化证据，不补造历史。
- **证据链完整**：失败证据必须能追到订单 → 阶段 → 机器/站点 → 动作/收据 → 错误码 → 证据引用与 tick；缺任一环标“证据不完整”，输出 `RTS-EXEC-008` 或对应源码，不猜站点/坐标/原因；`UNCONFIRMED` 不判成功也不当已失败确定量。
- **失败分类**：先看结构化字段（订单/阶段/机器/收据/端口/请求状态/计划状态），再取冻结错误码，最后落内部类别；不得用文案/显示名/异常消息分类；同类去重并保留最早证据与最新状态。
- **禁止误报**：缺料只在 `ShortageProof`/确认缺口证据成立时输出；`BUDGET_EXHAUSTED`（`016`）不报缺料；`STOCK_UNKNOWN`（`001`）不报缺料；权限（`018`）、空网络（`017`）、窗口中断（`020`）、LP 超时/订单在途（`022/023`）各有自身码，不并入缺料；取消不等于失败。
- **计划缺口**：只引用 C04 `PlanDiagnostic`/`ShortageProof` 的码与证明，不改 `Plan`；`NO_SOLUTION` 才可有缺口；`BUDGET_EXHAUSTED` 无缺口；缺口与站点/端口/工具/燃料/量子原因按 C04 §6 区分，重规划交 `PlanService`。
- **偏差与取消**：`PlanDeviation` 输出 from/to/reasonCode/tick；`CLAIMED` 后换站或改 `Plan` 的证据按契约违例标 `RTS-EXEC-030` 并上报，不静默修正；`CancelReport` 逐项投影 `releasedClaims`/`inFlightUnconfirmed`/`machineLeftovers`/`outstandingOrders`/`recoveryRequired`，LP 订单保留、AE2 已发只核对，不自动撤单/删文件。
- **排序/去重/展示**：按 `(tick, orderId, stageIndex, receiptId, code, evidenceRef)` 稳定排序；同收据同码同阶段去重；展示层用 `MessageKey` 与严重级，不把 raw NBT/类名/异常栈/内部路径给玩家；诊断对象不可变、无静态可变状态、无随机/墙钟影响。
- **线程**：采集与发布在主线程入口；纯归类/排序无副作用；迟到/旧代次证据按 `generation`/`orderId` 丢弃，不计入当前失败结论。

## 6. 算法预置
- **失败证据**：输入 = P073 阶段/机器/收据/偏差/取消 + 各端口状态 + 计划诊断 + 交互/账本收据。管线：收集事实 → 校验证据环 → 取源错误码 → 归类 → 附订单/阶段/机器/收据/tick 引用 → 去重与稳定排序 → 定严重级与 `MessageKey` → 只读发布。类别至少覆盖：缺料（`001/002/003` 与 C04 `003/007/008/009/010/012/013`）、站点/能力（`004/005/020/021` 与 C04 `004/005`）、端口/归属（`006/007/012/015`）、收据/等待（`008/009/010/011/024`）、输出/余料（`011/013/014/015/016` 与 `011/013`）、AE2（`017/018/019/020`）、LP（`021/022/023`）、恢复/取消（`025/027/028`）、契约违例（`029/030`），并保留 `RTS-RES-*`/`RTS-INT-*`/C01 源码。缺证据时只报“证据不完整”并指向缺环，不猜原因；`UNKNOWN`/未同步/未确认不得落成缺料或成功；预算耗尽/权限/空网络/取消各有独立类别。
- **重规划原因**：输入 = P073 触发记录、旧/新 `Plan` 代次与哈希、`PlanDeviation`、`ShortageProof`、概率欠产证据与次数。输出：触发（开始/阶段完成或失败/恢复/库存或站点或钉选或配方索引变化/概率欠产/材料缺口）、旧→新代次、路线/数量差异、保留的已确认收据、未完成阶段、重规划计数（`maxOrderReplans=10`、`maxMaterialReplans=12`、`maxLocalTopUps=8`）与下一步（执行新计划/等待玩家/失败）。原因必须由结构化证据支持；无原因不编造、不报缺料；`BUDGET_EXHAUSTED` 不是缺料；不比较市场价/随机因素；计划诊断按 `PlanDiagnostic`/`ShortageProof` 原码引用，重规划只回 `PlanService`。
- **阶段差异与取消/恢复投影**：比较旧/新计划或恢复前后阶段：以配方/资源/阶段语义对齐，列出保留的已确认收据、作废阶段、变化数量与代次；旧代次结果不计当前进度；已收不重复计、不丢。取消报告不是失败：`CANCELLED`、`PAUSED`、`NEEDS_ATTENTION`、`FAILED` 分开投影；未确认动作仅作恢复待核对证据（`008/025`），不重放；AE2 已发与 LP 在途保留，LP `023` 单独列未结订单，不自动清理。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 预算耗尽/库存未知/无证明却报缺料 | 不报缺料；预算耗尽归 `BUDGET_EXHAUSTED`，未知标 `STOCK_UNKNOWN`，仅有完整 `ShortageProof` 才报缺料 | 001/016/003 |
| 2 | 收据未确认/证据环缺失 | 标“证据不完整”；不判成功、不猜原因、不填默认站点/坐标；不重放 | 008/009 |
| 3 | 概率主产物欠产 | 证据含期望/实收、补投与重规划次数、保留收据；不把概率产出记必得、不把欠产误报缺料 | 009/011 |
| 4 | 必得 extras/余料/输出口未清 | 输出未收齐与余料未决分别留证并指明缺项/策略；不判完成、不释放 | 011/013 |
| 5 | 计划站点被占/改派/契约违例 | 记录 `PlanDeviation` 的 from/to/reason/tick；`CLAIMED` 后换站或改 `Plan` 按契约违例上报，不静默修正 | 004/005/006/030 |
| 6 | 共享端口/旧货/外置 IO/被动线 | 冲突、归属、旧货、输出箱满、被动不预测分别落码；不把旧货计本单产出 | 007/012/015/016 |
| 7 | AE2 空网络/权限/超时/断窗 | `017/018/019/020` 各归其因；权限与空网络不报缺料；手动不换源、不写样板 | 017/018/019/020 |
| 8 | LP 超时/在途/取消 | `022/023` 单列；订单与 `.order` 保留；不自动撤单/删文件；未到货不计完成 | 022/023 |
| 9 | 取消、急停、恢复待核对 | 投影 `CancelReport` 与未确认项；不把取消当失败；`NEEDS_ATTENTION` 只待核对、不重放 | 025/027/028 |
| 10 | 计划过期/预算/无解 | 原样引用 `PlanDiagnostic`/`ShortageProof` 码；预算无缺口；不编辑 `Plan`；重规划回 `PlanService` | 006/016/018 |
| 11 | 重规划原因与旧代次 | 记录旧/新代次、触发、路线/数量变化与保留收据；无原因不猜；旧代次/迟到证据丢弃 | 006/018 |
| 12 | 排序、去重、展示与重启 | 稳定排序去重；玩家文本用 `MessageKey`，不回显 raw NBT/类名/栈；重启不补造历史证据 | 008/030 |

## 8. 施工步骤与验证命令
1. 核对 C05 §5 错误码/§6 边界、C04 `PlanDiagnostic`/`ShortageProof`、C02/C03 收据与 P073 输出、P010/P048/P063 通道；缺则 `BLOCKED`，不复制/改名类型。
2. 写 `autocore.production.diag.*`：证据归一与完整性校验、失败分类、重规划原因、阶段差异、稳定排序；纯 JDK，无 MC/Gson/旧代码。
3. 写 `automation.production.diag.*`：只读采集 P073/端口/计划/交互事实、证据读取、`CancelReport` 投影、`PlanDiagnostic` 引用与 `DiagPublisher`；不写世界/库存/`Plan`，不重放。
4. 写测试：纯测试 `FailureEvidenceTest`、`ReplanReasonTest`、`EvidenceOrderTest`；R2 `ProductionDiagnosticsContractTest`、`FailureEvidenceContractTest`；覆盖 C05 §6 边界诊断部分、E06–E10、X01–X05 与上表 12 行。
5. 运行（非 ASCII 路径按 `04 §3.1` 改用纯 ASCII 工作副本/映射路径后执行）：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.diag.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.diag.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
6. 真实失败场景（缺料、站点占用、端口冲突、AE2 权限/空网络、LP 超时、取消）另列实机步骤与证据截图/日志；无头测试不冒充实机，未实机项如实记“未实机”。

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P074-production-diagnostics`；PR `[P074] 生产诊断、失败证据与重规划`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): add failure evidence and replan reasons`、`test(r2-production): cover diagnostic boundaries and ordering`。
- 红线：不执行/不重放/不换站/不收料/不撤单；不改 `Plan`/收据/世界/库存；不误报缺料、不把预算/权限/空网络/取消当缺料或失败；不修改/另造错误码；不用文案判断；不编造证据、不填默认位置；不给玩家 raw NBT/类名/栈；不自建账本/通道；不改 API/build/CI/旧代码；不写团队/服务端。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；边界表 12 行与 E/X 向量证据；实机步骤与结果或未实机项；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
