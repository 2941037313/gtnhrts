# P072 · LP 取料/订单、恢复与不撤单

| 字段 | 值 |
|---|---|
| 包 ID | P072 |
| 名称 | LP 取料/订单、恢复与不撤单 |
| 模块 | `automation`（纯逻辑 `rtsAutoCore`，MC 适配 `rtsAutomation`） |
| 重要度 | P1 |
| 波次 / 并行组 | W3-I |
| 顺序 | 72（见 `03`） |
| 前置包 | P037、P064 |
| 后继影响 | P073、P074 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/lp/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/production/lp/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/lp/**`；`src/test/java/com/gtnhrts/rts/automation/production/lp/**`；`automation.production.lp.lang` |
| 完成后仓库状态 | `LpPort` 可写订单文件、提交与轮询 LP 请求；唯一在途、超时保留、满包部分成功、重启复用原单、不撤单不删 `.order` 可验；未到货不计完成 |

## 1. 目的与四层边界
**做什么**：实现 C05 的 LP 执行侧：核对 LP 环境（LP 已加载、源为抽屉、普通固体、工作区允许、相连供货管道、请求桌已加载）；先写 `.order` 再发包；跟踪唯一在途订单、到货确认、部分到货、满包、超时与窗口中断；重启/重登按原订单恢复；全程不撤单、不自动删订单文件。
**不做什么**：不实现抽屉/工作区/管道/请求桌（P031/P037）、不做配方规划或改 `Plan`（C04/P064）；不选站、不驱动阶段、不做机器收料（P067/P073）；不建账本（P017）；不自动清 `.order`、不撤单、不重新下单；不写旧 LP 代码、团队/服务端。
**以什么形式**：`autocore.production.lp.*` 纯 JDK 做环境闸门、订单状态归约、订单文件校验、到货/超时判定、重启恢复与不撤单决策；`automation.production.lp.*` 实现 C05 `LpPort`，只经 C02 仓储/账本、C03 窗口/收据、P037 LP 适配读写；类型取 C05/C02/C03，MC 对象不进纯层。
**做到什么程度**：C05 §6 边界 17–18、E10、X04 的 LP 部分逐条有正/反例；先写文件后发包、一笔在途、27 槽、600t 超时保留、满包部分成功、零进展失败、重启复用原桌原量、RTS 不撤单不删文件全部可断言；真实 LP/请求桌另列实机步骤与结果。

## 2. 上下文与接缝
- 契约：C05 §2（`LpOrder`、`LpOrderState`、`LpPort`）、§3 LP 状态机、§4.7/§4.9/§4.10、§5 错误码 `021/022/023`、§6 边界 17–18、§7 E10/X04、§8 测试；C02（`SUPPLY` 预留、`SupplyClaim`、缓存/重启规则、`TransferReceipt`、`ReservationLedger`）；C03（`WindowIdentity`/`WindowSnapshot`/`ClickReceipt`/`CloseReceipt`/`InteractionPort`、`Observation`）；C04（`Plan` 只读）；P005。
- 上游：P037 提供 LP 已加载状态、抽屉/请求桌/27 槽读取与订单文件读写的底层适配；P064 给出目标数量；P031/P047 提供抽屉与工作区归属；P017 账本；P041/P042 提供窗口/转移执行；P072 只定义订单与文件的语义、写入时机与核对，不重写 LP 适配。
- 下游：P073 经 `LpPort.submit/poll` 驱动下单、等待、恢复与取消处理；P074 读 `LpOrder.state/remaining/orderFileRef` 生成失败证据与重规划原因。
- 不读旧 LP 源码；不改 C02/C03/C04/C05、`api.*`、build/CI；缺 `LpPort`、LP 适配或账本签名写 `BLOCKED`，跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/lp/
  package-info.java LpEnvGate.java LpOrderTracker.java LpOrderFile.java LpArrivalPolicy.java LpRestartPlanner.java LpNoCancelPolicy.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/lp/
  package-info.java LpRequestPort.java LpTableReader.java LpOrderFileStore.java LpArrivalVerifier.java LpEvidence.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/lp/
  LpOrderStateTest.java LpOrderFileTest.java LpRestartTest.java LpNoCancelTest.java
src/test/java/com/gtnhrts/rts/automation/production/lp/
  RequestTableOrderFileTest.java LpOrderRecoveryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.production.lp.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.production.lp.lang
```
**禁止**：不改 `api.*`、C04 规划、`actions.*`（P066）、`collect.*`（P067）、`shared.*`（P068）、`line.*`（P069/P070）、`driver.*`（P073）、旧 LP/请求桌代码、build/CI；不实现自动清理 `.order`/撤单/自动重发；不写团队/服务端。

## 4. 契约与类型
- 实现 C05 `LpPort`：`LpOrder submit(LpOrder draft)`（draft 为 `RECORDED`；返回 `SUBMITTED`/显式失败）与 `LpOrder poll(String orderId)`；不增改 C05 类型、字段、枚举、状态、错误码。
- `LpOrder` 字段：`orderId`、`worldKey`、`playerKey`、`itemKey`、`remaining`、`tablePos`、`state`、`createdAtTick`、`lastConfirmedTick`、`orderFileRef`；`itemKey` 取 C02 `canonical()`；`tablePos` 取 C06 `GridPos`；`worldKey/playerKey` 用于恢复匹配。
- 订单文件：每单一文件（`.order`），`orderFileRef` 指向它；内容记录 `orderId/worldKey/playerKey/itemKey/remaining/tablePos/createdAtTick`；先原子写入并读回核对，再 `submit`；文件不被另一单覆盖；RTS 更新 `remaining` 但**不删除文件**，清理只由玩家按手册手动完成。
- 在途登记：发包前以 C02 `SUPPLY` 登记，未到账不计可用、不当现货；到货确认才 `confirm`；账本由 P017 实现，本包只调用；`SupplyClaim` 结束按 C02 规则，不重复计账。
- 状态机只用 C05：`RECORDED → SUBMITTED → AWAITING → PARTIAL → AWAITING | FULFILLED`；`AWAITING → TIMEOUT | WINDOW_INTERRUPTED`；无 `CANCELLED` 迁移。
- 缺 `LpPort`、LP 适配、订单文件读写或账本签名：不复制类型，写 `BLOCKED`；跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 5. 实现规格
- **环境闸门**：仅当 LP 已加载、源为抽屉、普通固体、工作区允许、存在相连供货管道且请求桌已加载时启用；任一不满足 → `LP_TABLE_UNAVAILABLE`（`021`）或显式不适用，不写 `.order`、不发包；未知状态不当允许；发前与恢复时重核。
- **唯一在途**：每个请求桌同时仅一笔在途；已有 `AWAITING/PARTIAL` 订单时不得再下单，报 `LP_ORDER_OUTSTANDING`（`023`）；27 槽与单笔约束在执行前核对；不合并多单、不拆单重发。
- **先文件后发包**：`RECORDED` 时先写 `.order` 并读回验证；写失败或读回不符 → 不发送、显式失败、留证；验证通过后写 `SUBMITTED` 并发包；窗口/桌上仍未出现时保持 `AWAITING`，不重发同单。
- **等待与到货**：以抽屉减少、桌上出现、背包增加三处实读的确认收据为准；`lpQuietTicks`（4）内无变化不误判；`lpInsufficientQuietTicks`（20）无有效进展视为本次不足；自提交或最近一次确认到账起 `lpTimeoutTicks`（600）无新增确认 → `TIMEOUT`（`022`），保留订单与 `remaining`；未到货不计完成、不扣减。
- **部分/满包**：每次只按确认到账量扣减 `remaining`（先记收据再扣）；满包且已取 >0 → 记实收、置 `PARTIAL` 并停手，不重复下单；零进展按失败处理；已取部分不丢、不回滚、不伪造成全量。
- **窗口中断/重进**：请求桌窗口丢失、被关闭或被玩家接管 → `WINDOW_INTERRUPTED`；保留订单与文件，重进后按原单续等，不新建订单、不重发；窗口恢复不重复扣减已确认量。
- **重启/重登恢复**：加载后扫描 `.order`，按 `worldKey/playerKey/tablePos/itemKey/orderId` 匹配并核对；恢复为 `AWAITING`（或 `PARTIAL`）、沿用原桌与原 `remaining`；重新核对 LP/桌/抽屉/管道环境；不重复下单、不重复扣减；文件缺失/损坏/身份不符时显式失败并留证，不猜、不新建、不删文件。
- **不撤单**：无取消迁移；暂停/急停/取消只停新动作，保留订单与文件，在途不撤回，未确认进 `NEEDS_ATTENTION`；`CancelReport` 记 `LP_ORDER_OUTSTANDING`（`023`）；不自动清理 `.order`。
- **证据与收据**：下单、到货、部分、超时、中断、恢复核对各写收据与稳定错误码；`UNCONFIRMED` 不计数；本包不直接改 `StageRun`/`MachineRun`。

## 6. 算法预置
- **不撤单**：状态集合不含 `CANCELLED`；输入事件 = 提交被接受、到货确认、超时、窗口中断、取消/暂停/急停请求、重启。取消事件只产生“停新动作 + 记 `LP_ORDER_OUTSTANDING` + 保留订单与 `.order`”，不改变订单的 `AWAITING/PARTIAL/TIMEOUT/FULFILLED` 事实；已在途订单继续按原单核对，未确认不重放；清理文件与抽屉残留只由玩家手动，RTS 不写删除操作、不撤单、不重发、不把未到货记为完成。
- **重启**：恢复输入 = 持久化的 `.order` 文件、订单记录、抽屉/桌面/背包基线快照、P017 已确认收据。步骤：读文件 → 校验格式与 `worldKey/playerKey/tablePos/itemKey` → 核对环境 → 以最新快照减基线、只计确认增量 → 恢复 `remaining` 与状态 → 复用原桌与原单继续等待。禁止：再次 `submit`、新建 `orderId`、重复扣减、删除未完成或已完成文件、把文件内容直接当已到账；桌/文件缺失按 `021` 或显式失败留证，保留现场。
- **到货判定**：三处观察（抽屉减少、桌上出现、背包增加）分别写收据；只以确认变化计数；`lpQuietTicks=4` 内静默确认，`lpInsufficientQuietTicks=20` 判本次无进展；累计 600t 无新增确认 → `TIMEOUT`；满包时已确认 >0 → `PARTIAL` 部分成功并停手，零进展 → 失败；未确认与点击不计。
- **环境/容量**：27 槽、单笔在途、普通固体、抽屉源、工作区允许、相连管道、请求桌已加载；不满足不启用、不写文件；已存在在途时拒绝第二单（`023`）；环境消失时保留订单并按 `021` 留证，不重新下单。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | LP 未加载、源非抽屉、非普通固体、工作区不允许、无相连管道或请求桌未加载 | 不启用；不写 `.order`、不发包；未知不当允许，显式留证 | 021 |
| 2 | 已有在途订单再请求 | 拒绝第二单，不新建订单、不重复下单；等待或核对原单 | 023 |
| 3 | `.order` 写入失败或读回不一致 | 不发送；显式失败并留证；不先发后补文件 | 021 |
| 4 | 600t 无新增确认 | 置 `TIMEOUT`；保留订单与 `remaining`；不撤单、不删文件、不重发 | 022 |
| 5 | 请求 10 到 4 | 只扣确认的 4，`remaining=6`；按实收记；不按请求量记完成 | 009 |
| 6 | 满包且已取 >0 / 零进展 | 已取 >0 记实收并置 `PARTIAL` 部分成功、停手；零进展失败；均不重复下单 | 022 |
| 7 | 请求桌窗口中断或重进 | 保留订单与文件；按原单续等；不重发、不重复扣减 | 021 |
| 8 | 取消、暂停或急停 | 不撤单；只停新动作并记 `LP_ORDER_OUTSTANDING`；在途保留，未确认进 `NEEDS_ATTENTION`；不删 `.order` | 023/027 |
| 9 | 重启或重登 | 读 `.order` 按世界/玩家/桌/物品匹配；恢复 `AWAITING`/`PARTIAL` 原桌原量；不重复下单；缺失或损坏显式失败、不猜、不删 | 021 |
| 10 | 请求桌被拆、缺失或被占用 | 保留订单与文件；按 `LP_TABLE_UNAVAILABLE` 留证；不重新下单、不删文件 | 021 |
| 11 | 仅点击/未读回、未确认变化 | 不计到账、不扣 `remaining`、不判 `FULFILLED`；保持等待并留证 | 008/009 |

## 8. 施工步骤与验证命令
1. 核对 C05 `LpPort`/`LpOrder*`、C02 账本/`SUPPLY`、C03 窗口、P037 LP 适配；缺则 `BLOCKED`，不复制类型。
2. 写 `autocore.production.lp.*`：环境闸门、订单状态归约、`.order` 模型/校验、到货与超时策略、重启计划、不撤单策略；纯 JDK。
3. 写 `automation.production.lp.*`：LP 环境/桌/抽屉读取、订单文件落盘与读回、`LpPort` 实现、到货核对与证据；只走冻结端口。
4. 写测试：纯测试 `LpOrderStateTest`、`LpOrderFileTest`、`LpRestartTest`、`LpNoCancelTest`；R2 测试 `RequestTableOrderFileTest`、`LpOrderRecoveryTest`；覆盖边界 17–18、E10、X04。
5. 运行：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.lp.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.lp.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
6. LP 实机步骤另列：请求桌+抽屉+管道下单、`.order` 生成、超时保留、满包部分、重进/重启恢复、取消不撤单；无头测试不冒充实机，未实机项如实记“未实机”。

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P072-adapter-lp-craft`；PR `[P072] LP 取料/订单、恢复与不撤单`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): add LP order file and recovery`、`test(r2-production): cover LP no-cancel timeout and restart`。
- 红线：不先发后写文件；不多单并行/重复下单；不撤单、不自动删 `.order`、不重发；未到货/仅点击不计到账；满包不伪造成全量；重启不重复扣减；不改 API/build/CI/旧代码；不写团队/服务端。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；边界 17–18、E10、X04 证据；实机步骤与结果或未实机项；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
