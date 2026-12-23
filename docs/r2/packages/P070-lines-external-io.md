# P070 · 被动产线、外置 IO 绑定与收料

| 字段 | 值 |
|---|---|
| 包 ID | P070 |
| 名称 | 被动产线、外置 IO 绑定与收料 |
| 模块 | `automation`（纯逻辑 `rtsAutoCore`，MC 适配 `rtsAutomation`） |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-I |
| 顺序 | 70（见 `03`） |
| 前置包 | P066、P067、P069 |
| 后继影响 | P073、P074、P111 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/line/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/production/line/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/line/**`；`src/test/java/com/gtnhrts/rts/automation/production/line/**`；`automation.production.line.lang` |
| 完成后仓库状态 | 外置 IO/独立输出箱按基线增量收主产物与必得 extras；旧货不计；箱满显式；被动线只读不预测；`predictable` 恒 false；不把未来/被动产量当库存 |

## 1. 目的与四层边界
**做什么**：实现 `autocore.production.line.*` 纯逻辑与 `automation.production.line.*` 适配：按 `ExternalIoBinding` 基线算增量、收主产物与必得 extras、检测输出箱满、记录被动线只读观察与显式收据、向 P067 交收据与释放判定；覆盖 `PROXY`/`BLACK_BOX`/`PASSIVE` 三模式。
**不做什么**：不定义/不持久化绑定与基线存取（P069）；不重算计划、不选站、不改 `Plan`、不做动态改派（P078）；不做 AE2/LP（P071/P072）与匠魂；不把被动线/未来产量/旧货当库存或供给；不无限等待、不丢地、不覆盖旧货、不重放旧动作；不写团队/服务端。
**以什么形式**：`autocore.production.line.*` 纯 JDK 决策（`ExternalIoDelta`、`LineBaseline`、`PassiveLineGuard`、`OutputBoxGate`、`LineCollectPlan`）；`automation.production.line.*` 只经 C02 仓储/C03 窗口端口读输出口/箱、执行取/存/回源并写 `Receipt`；输入取 C05/C04/C02/C03；零 MC 纯逻辑、无静态可变状态。
**做到什么程度**：C05 §7 E03–E05、E08、X05 相关、§6 边界 8–10/19 与 D01–D05 产线部分逐条正反例通过；旧货/增量/箱满/外置 extras/被动不预测全部有证据；无头测试与实机分开记录，不把无头测试写成实机通过。

## 2. 上下文与接缝
- 契约：C05 §2（`ExternalIoBinding`、`PassiveLine`、`LineBinding`、`IoRole{INPUT,OUTPUT,PASSIVE_OUTPUT}`、`LineMode`、`OutputOwner`、`Receipt`、`CollectionResult`）、§4.3/§4.5、§6（E03–E05/E08、边界 8–10/19）、§10（`retryBackoffTicks=60`、`machineWaitTimeoutTicks=2400`）；C04 §5/P069 接缝（只供已确认绑定；未确认产出/被动产量不当现货）；C02（`StorageSnapshot`/`Confidence`/`SlotRef`/`ReservationLedger.available`）；C03（`InteractionPort`/窗口收据）；C06 `GridPos`。
- 上游：P066 机器动作；P067 `OutputPolicy`/收料/释放闸门；P069 提供已确认 `LineBinding`/`ExternalIoBinding`/`PassiveLine` 与持久化基线；P068 提供共享输出 `OutputOwner`/占用。
- 下游：P073 消费收据/`blockerCode` 推进/重规划；P074 写诊断证据；P111 只读展示绑定/被动线状态；P078 将 `BOUND_STATION` 当不可换约束。
- 不读旧产线/外置 IO 源码；不改 C04/C05/P067/P068/P069、`api.*`、build/CI。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/line/
  package-info.java ExternalIoDelta.java LineBaseline.java PassiveLineGuard.java OutputBoxGate.java LineCollectPlan.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/line/
  package-info.java ExternalIoCollector.java LineOutputReader.java OutputBoxSink.java PassiveLineObserver.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/line/
  LineDeltaTest.java PassiveLineGuardTest.java
src/test/java/com/gtnhrts/rts/automation/production/line/
  ExternalIoTest.java PassiveLineReadOnlyTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.production.line.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.production.line.lang
```
**禁止**：不改 `automation.production.line.store.*`（P069）、`autocore.production.shared.*`（P068）、`automation.production.collect.*`（P067）、`api.*`；不重定义 C05 类型；不以缓存/预测当库存；不改 P066/build/CI/旧代码；不写团队/服务端。

## 4. 契约与类型
- 直接使用 C05：`ExternalIoBinding(bindingId, lineId, role, portPos, baseline, observedAt)`、`PassiveLine(lineId, recipeRef, outputKeys, predictable /*恒 false*/)`、`LineBinding`、`LineMode`、`IoRole`；收料类型 `CollectionResult`/`Receipt`/`OutputPolicy`/`OutputOwner`；`OutputSpec` 取 C04；`ItemKey`/`FluidKey` 取 C02。
- 基线：`baseline: Map<String,Integer>` 为开工/绑定确认时读到输出箱/口各键量；增量只由当前 `StorageSnapshot` 与 `baseline` 求差；键用 C02 `canonical` 稳定排序。
- 只读投影：`PassiveLine.predictable` 恒 `false`；被动输出不得进入 `confirmedStock`/`available`/`PlanStage` 未来产出；只有已确认绑定与显式收据可作执行依据。
- 缺 C05 类型、`GridPos` 或 P069 接口时 `BLOCKED`；不自行补 `predictable=true`、不复制类型。

## 5. 实现规格
- **重读与未知**：每次读输出口/箱前重读两端（`StorageSnapshot`，仅 `CONFIRMED/OBSERVED` 可用）；未知/未同步 ≠ 0，报 `015 EXTERNAL_IO_UNSTABLE` 并有限重试，不把未知当空、不当已收。
- **基线**：仅来自 P069 持久化或开工即时观察；基线内旧货不计本单产出；公共库存/相邻箱/独立输出箱旧货不记本单；中途不改基线；重绑/停用/新单才由 P069/P070 重建基线。
- **增量**：`delta(key)=max(0, current[key]−baseline[key])`；只取正增量，负向不回补、不记负产出；`current<baseline` 视为不稳定/旧货被取走，不据此扣本单；多批以已确认收据之和为准，不只看终点差，`observedDelta` 与收据和不一致以收据为准并报 `015`。
- **外置 IO extras**：主产物与必得 extras 都收；规划信用 extras 时执行必须收齐，否则不释放并报 `011`；规划不信用 extras 时不承诺；概率 extras 只记实收、不设达标线。
- **独立输出箱**：只收增量；存入前查剩余空间/容量；箱满 → 显式 `011`/`015` 阻塞与诊断，有限重试后失败，不无限等待、不丢地、不覆盖旧货/他人物品；存入后读回确认再记 `COLLECT`/`DEPOSIT` 收据。
- **模式**：`PROXY` 走绑定机器/端口（复用 P066/P067）；`BLACK_BOX` 只按协议投/收并记收据，不假设内部库存；`PASSIVE` 只读，产出仅记观察与显式收据。
- **输出归属/释放**：共享输出走 P068 `OutputOwner`，只收本单/本线增量；未确认清空/归属不明 → `012`/`013`；同一总线只查一次；释放交 P067 闸门，收齐且输出口确认空后才释放。
- **被动线**：`predictable` 恒 `false`；被动输出永不作可用库存、供给、批次输入或他单完成条件；不驱动批次、不触发补投；被当供给/完成条件时拒绝并报 `016 PASSIVE_LINE_EXPECTED`。
- **恢复**：重登/重载从 P069 读绑定与基线；先重读现场再收；旧基线不直接当现库存；未确认/漂移出诊断且不收、不释放；已收部分以收据为准，不重放未确认动作。

## 6. 算法预置
- **基线**：按 `(bindingId, key)` 冻结；取 `observedAt` 时读到的量；基线只读、不随收料递减；新单/重绑重建；旧货与他人物品不计。
- **增量**：`max(0, observed−baseline)`；未知/不稳定不产 delta；与已确认收据交叉核对，差异报 `015` 并以收据为准；增量只归本单。
- **外置 IO extras**：主产物 + 必得 extras 入完成条件；默认 `COLLECT_AND_COUNT`；概率 extras `COLLECT_OBSERVED`；缺 extras 不释放；规划未信用 extras 时不虚报。
- **被动不预测**：`predictable=false` 强制；被动线产物不参与 `confirmedStock`/`available`/计划供给/完成条件；任何“预计被动产量”请求直接拒绝；观察可展示但标非预测。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 相邻箱/独立输出箱旧货 | 只收基线增量；旧货不计本单产出、不混记 | 012/015 |
| 2 | 当前量不高于基线 | `delta=0`；不记负、不扣本单；核对是否被他人取走 | 015 |
| 3 | 输出箱满/空间不足 | 显式阻塞与诊断；有限重试后失败；不无限等、不丢地 | 011/015 |
| 4 | 外置 IO 主产物+必得 extras | 二者都收；规划信用 extras 时必须收齐，否则不释放 | 011 |
| 5 | 外置 IO 概率 extras | 只记实收；不承诺、不设达标线、不阻释放（策略允许时） | 009 |
| 6 | 黑盒机器输出 | 只经协议收/投并记收据；不假设/不读内部库存 | 015 |
| 7 | 被动线输出 | 只读、`predictable=false`；不当库存/供给/批次/他单完成条件 | 016 |
| 8 | 被动线被当供给或完成条件 | 拒绝；不驱动批次；不据此补投 | 016 |
| 9 | 外置 IO 与共享输出 | 归属 `OutputOwner`；只收增量；等全员收齐并确认空 | 012/013 |
| 10 | 未知/未同步输出口 | 不读为 0、不增量、不收；重读或显式失败 | 015 |
| 11 | 重登/恢复 | 先重读现场；基线不直接当库存；已收以收据为准，不重放 | 015 |
| 12 | 停用/重绑后的旧基线 | 旧基线失效；重建前不收、不释放 | 014/015 |

## 8. 施工步骤与验证命令
1. 核对 C05 类型、P069 绑定/基线接口、P067 收料闸门与 `GridPos` 可用；缺则 `BLOCKED`。
2. 写 `autocore.production.line.*`：基线、增量、输出箱闸门、被动守卫、收料计划；零 MC/Gson/旧代码。
3. 写 `automation.production.line.*`：读输出口/箱、取/存、回源、被动观察、写收据；只经 C02/C03 端口与 P069/P067 接缝。
4. 写纯测试（C05 §8 冻结名 `LineDeltaTest` 必须存在）与 R2 测试（含 `ExternalIoTest`）；覆盖 E03–E05、E08 与边界表 12 行。
5. 运行验证：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.line.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.line.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P070-lines-external-io`；PR `[P070] 被动产线、外置 IO 绑定与收料`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): external IO baseline delta and passive line guard`、`test(r2-production): cover external IO extras and passive non-prediction`。
- 红线：不把旧货/未来产量/被动产量当本单产出或库存；不预测被动线；不无限等箱满；不丢地/覆盖旧货；不重放未确认动作；不把无头测试写成实机通过；不改 P067/P068/P069/API/build/CI/旧代码；不写团队/服务端；不留未决项。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；E03–E05/E08 证据；未实机项；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
