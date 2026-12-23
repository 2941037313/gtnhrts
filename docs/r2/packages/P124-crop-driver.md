# P124 · 农业任务驱动、等待、多田调度与数据

| 字段 | 值 |
|---|---|
| 包 ID | P124 |
| 名称 | 农业任务驱动、等待、多田调度与数据 |
| 模块 | 可选 `crops`（默认关；`addons/crops/driver`） |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-D |
| 顺序 | 见 `03` |
| 前置包 | P018、P121、P122、P123 |
| 后继影响 | P147 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/crops/driver/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/driver/**`；lang `rtslang/{en_US,zh_CN}/crops.driver.lang` |
| 完成后仓库状态 | `crops.run` 驱动可执行 P122 计划与 P123 指令：4 模式/轮次/等待成熟/多田/重规划；暂停恢复/切任务/种子库非库存/不自动开始；数据版本化 |

## 1. 目的与四层边界

- **做什么**：实现 `crops` 的 `TaskDriver`（kind `crops.run`）：解析模式/目标/数量/田/轮次参数，取得 P122 `BreedingPlan`，按轮次申请 P123 指令、等待成熟、调度多田、按实际观测重规划；实现暂停/恢复/取消/恢复钩子；经 `DataStore` 维护种子库与运行记录。
- **不做什么**：不做世界动作（P123）、不生成计划（P122）、不定义任务状态/迁移（C01/P018）、不建任务（玩家命令/UI）、不预测突变/属性/掉落/成熟、不把种子库当库存、不自动创建/启动/恢复任务、不写 UI/命令/团队/服务端、不改 API/build/CI/旧代码。
- **以什么形式**：`TaskDriver` 经 `TaskContext`（C01）；纯逻辑+API，无 MC/Forge import、无自建线程/定时器/全局静态；运行记录/种子库经 `DataStore`（P009）`modules/crops/**`；不改任务引擎。
- **做到什么程度**：4 模式、多田、等待、重规划、切任务、种子库、暂停恢复、不自动开始可纯测；随机结果只作观测；等待/重规划/轮次有界；缺料/不可行/无进展有稳定诊断；不无限循环、不把未确认当成功。

## 2. 上下文与接口

- 契约/依赖：`C01`（`TaskDriver`/`TaskContext`/`await`/`wake`/`Instruction`/`InstructionResult`/`RecoveryReport`/`PlayerControl`/`ControlLease`）、`C02`（`StorageService`/`ReservationLedger`/`SupplyClaim`）、`C09`（`DataStore` 作用域/版本）、`C07`（诊断/语言）；`P018` 任务模型与存储、`P121` 作物/农田模型、`P122` `BreedingPlan`/`CropPolicy`、`P123` 指令 kind/args/证据、`P009` 数据、`P015` 命令（任务创建不在本包）。
- 任务与种子库：任务仅由玩家经命令/UI 创建并显式 `START`；模块装载/启用、进世界、重登、恢复均不创建/启动/恢复任务（C01 恢复只到 PAUSED/NEEDS_ATTENTION）；种子库只记录已确认获得的种子/来源证据，是血缘视图，可用库存只来自 C02 观察/预留与现场植株。

## 3. 精确写集

```text
src/rtsAddons/java/com/gtnhrts/rts/addons/crops/driver/{CropTaskKinds,CropTaskDriver,CropDriverParams,CropRunState,CropRoundScheduler,FieldQueue,CropWaitPolicy,CropReplanPolicy,CropSeedBankView,CropDriverDiagnostics}.java
src/rtsAddons/java/com/gtnhrts/rts/addons/crops/driver/data/{CropRunRecord,CropRunCodec,CropSeedBankStore,CropSeedBankCodec}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/driver/{CropTaskDriverTest,MultiFieldScheduleTest,WaitWakeTest,ReplanTest,SeedBankNotStockTest,ResumeRecoveryTest}.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/crops.driver.lang
```

- **禁止**：不改 `rtsApi`、P018–P123、构建/CI/旧代码；不写 P122 规划/P123 handler/世界动作/窗口/仓储实现；不写 UI/命令；不写团队/服务端；数据只在 `modules/crops` 命名空间。

## 4. 契约与类型

- 任务 kind `crops.run`，标题键 `rts.crops.task.run`；参数（`TaskSpec.params` 规范键）：`mode,targetSpecies,targetCount,targetStats,fieldIds,maxRounds,keepLastParents,maxReplans,planId`；`CropDriverParams` 严格解析校验，非法→`201`，不部分建任务。
- 模式（与 P122 冻结语义一致）：`ACQUIRE_NEW`、`CROSS_AND_RAISE`、`RAISE_ONLY`、`BATCH`；驱动不改模式/目标/阈值，变更须新任务或新参数。
- 类型：`CropTaskKinds`、`CropDriverParams`、`CropRunState`（田队列/轮次/等待/重规划计数，非任务状态）、`CropRoundScheduler`、`FieldQueue`、`CropWaitPolicy(minCheckTicks,maxCheckTicks,maxWaitTicks)`、`CropReplanPolicy(maxReplans,noProgressRounds)`、`CropSeedBankView`、`CropRunRecord`、`CropSeedBankStore`、`CropDriverDiagnostics`；复用 P122 `BreedingPlan`/`Round`、P121 模型、P123 kind/args、C01/C02 类型，不另造计划/收据/任务状态。
- 诊断码与数据：`201` 参数/模式非法；`202` 计划不可行/缺亲本/种子/田/材料；`203` 轮次或等待预算耗尽未达目标；`204` 重规划预算耗尽；`205` 田/槽/亲本被占用或现场不符；`206` 种子库/运行记录损坏或过新；`207` 保留亲本/最后种源保护；`208` 种子库与实测库存不一致（以实测为准）；数据写 `modules/crops/<scope>/runs/<taskId>`（运行记录，`schemaVersion`）与 `.../seedbank`（种子库），经 `DataStore` 作用域，不写任务状态/库存/预留账本，不写密钥/聊天/坐标到日志。

## 5. 实现规格

- **onStart**：校验参数/模式；加载 P121 数据与运行记录（若有）；不执行世界动作；首个 `onTick` 才取快照/库存并请求 P122 `plan`；计划 `BLOCKED`（缺料/缺田/缺亲本）→`fail(retryable=true)` 报 `202` 及缺项，不建半成品现场。
- **轮次**：`准备田→种亲本→等待生长→收获/收产物→核对实况→重规划/下一轮`；轮次仅在确认收获/交付后递增；`maxRounds` 到顶未达→`203` 报实际观测；不按计划预期记账、不把 `expected` 当结果。
- **多田/切任务/等待**：`FieldQueue` 按计划优先级/最早就绪选田；同一时刻仅 1 条在途指令（C01）；不同田不共用未预留种子/亲本；仅当所有田均无可执行步骤才 `ctx.await(reasonKey, wakeAt)`，`wakeAt = min(各田最早可复查/可收获时刻, tick+maxCheckTicks)`；醒来重读全部田与 P121 `PlantState`，不按 tick 猜成熟、未加载/离线不假设生长；等待时让出调度、不持窗口/游标/输入/租约；不因一田等待阻塞其它田，连续无进展达预算→`203`，不忙轮询。
- **重规划**：触发集固定——醒来现场不符、指令 PARTIAL/UNCERTAIN、收获/产物与预期不同、亲本丢失、工具/田损坏、水光破坏、库存变化、他任务占用；用最新快照+实测库存+实际植株重调 P122，新计划替换旧计划；`maxReplans` 用尽→`204`；同观测不反复调 P122。
- **暂停/恢复/取消/重登**：停发新指令；在途由 core 处理（INTENT 取消、RUN 取消核对、未确认→UNCERTAIN/`NEEDS_ATTENTION`）；释放未占用预留、保留已确认/在途；`onResume`/`onRecover` 先重读现场/库存/计划，不自动 RESUME、不重放；`onCancel` 保留数据与现场。
- **种子库/数据/不自动开始**：仅在 P123 收据确认种子到手/入仓后追加记录（`ItemKey`/物种/来源/证据/时间），按 key+来源去重；损坏/过新→隔离只读+`206`、不覆盖、不据此执行；模块禁用数据保留、重新启用先核对现场；模块启用/世界加载/重登后无任务创建、无 `START`、无自动 `RESUME`。

## 6. 算法预置

- **模式策略**：`ACQUIRE_NEW` 缺目标种先补亲本/扩种再选育；`CROSS_AND_RAISE` 先杂交得目标再提属性；`RAISE_ONLY` 只对已有目标种提属性；`BATCH` 按目标总数繁殖并留亲本；模式只经 P122 计划与轮次推进生效，不绕过 P122/P123。
- **轮次推进**：每个动作/轮次以已确认观测为唯一进度来源；`完成判定`仅当目标数量/属性阈值由实际种子/植株/入仓满足；未达且未到预算→下一轮；无可行动作→重规划/失败；`expected` 只作参考不入账。
- **等待/多田/重规划**：等待按 P121 生长谓词与可观测进度估最早复查，`await` 仅用于“当前无可执行步骤”，醒来必重读、`UNKNOWN` 重查/保守等待、连续停滞→`203`；就绪田优先（收获>补亲本>种植>建田），同级按计划顺序/田 id 稳定；跨田共享资源先到先预留，冲突跳过并重规划；`noProgressRounds`（默认 3）无已确认收获/入库→`203`，`maxReplans`（默认 3）→`204`。
- **种子库/保护/确定性**：种子库只读视图供计划/UI，不参与预留与可用量；实际不足按实测重规划；消耗最后种源前拒绝（`207`）并交玩家确认；同参数+同观测+同计划→同指令顺序/等待点，排序按 fieldId/pos/slot；只用 `ctx.tick()`，无墙钟/随机/全局静态。

## 7. 边界表（10 条）

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 计划需 2 袋种子、实际只有 1 | 只按实测 1 执行/重规划；不种 2；报 `208` |
| 2 | 种子库有历史记录、现场无种子 | 不种、不自动开工；报 `202`/缺项；记录不计库存 |
| 3 | 作物未成熟或水/光被破坏 | `await` 后重读；不抢收青苗、不按 tick 猜；超预算→`203` |
| 4 | 多田：A 等待、B 可种 | 先做 B；全部无可执行才 `await`；同一时刻仅 1 条指令 |
| 5 | 两田抢同一亲本/种子 | 先预留先得；另一田重排/重规划；不重复占用 |
| 6 | 收获/产物与计划不同（突变/无掉落/属性不达标） | 记实际；重规划；不按计划记账、不承诺概率 |
| 7 | 指令 UNCERTAIN/窗口丢失 | 任务→`NEEDS_ATTENTION`；不重发；玩家核对/RESUME 后重读再规划 |
| 8 | 暂停/取消/切任务/玩家接管 | 停发新指令；不占窗口/游标/输入；恢复先重核现场；不续用旧 plan |
| 9 | 重规划/轮次/等待超预算或无进展 | `203`/`204`；报实际观测与缺项；不无限循环 |
| 10 | 重登/重启/模块禁用/记录损坏 | 不自动启动/恢复；记录损坏→隔离+`206`；数据保留；以现场为准 |

## 8. 施工步骤

1. 核对 C01/P018 `TaskDriver`/`TaskContext`、P122 plan/policy、P121 模型、P123 kind/args；缺→`BLOCKED`。
2. 定义 `crops.run` 参数/模式/诊断码/lang；先写参数校验与稳定排序。
3. 写 `FieldQueue`/`CropRoundScheduler`/`CropWaitPolicy`/`CropReplanPolicy`（输入快照+计划→就绪/等待/重规划，纯逻辑）。
4. 写 `CropTaskDriver`（onStart/onTick/onInstructionResult/onPause/onResume/onCancel/onRecover）与 `CropRunRecord`/`CropSeedBankStore`（DataStore、版本化、损坏隔离、不覆盖）。
5. 纯测试 fake `TaskService`/快照/库存/指令结果覆盖 4 模式/多田/等待/重规划/种子库/暂停恢复/10 边界；实机（P147）多田/长等待/重登/禁用重启，未做标“未实机”。

## 9. 验证命令

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.crops.driver.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 10. GitHub 交付

- 分支 `pkg/P124-crop-driver`；PR `[P124] 农业任务驱动、等待、多田调度与数据`；标签 `r2` `wave-6` `priority-p2` `module-addons`；提交仅含写集，不改 API/build/CI/旧代码/其它包，PR 列 `crops.run` 参数/模式、诊断码、测试结果、边界覆盖、未实机项、概率/成熟不承诺声明；回滚 revert 分支/提交即可，数据保留 `modules/crops`（版本化，不销毁），不动 P121–P123 文件。

## 11. 红线与回执

- 红线：不自动创建/启动/恢复任务；不把种子库/运行记录当库存或权威状态；不预测成熟/突变/属性/掉落；不绕过 C01/C02 直接操作世界/库存；不重放未确认；不写团队/服务端；不写占位、不二选一、不写工期。
- 缺 API/回执：P018 `TaskDriver`、P121 模型、P122 计划、P123 指令任一未落盘或签名不符→不猜，回执 `BLOCKED`（缺项/期望签名/影响）并停；回执列写集、参数/模式/诊断码、测试命令与结果、边界覆盖、数据版本与命名空间、实机状态、未决项及概率/成熟不承诺声明。
