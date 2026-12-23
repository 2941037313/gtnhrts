# P126 · 养蜂任务驱动与蜂箱检查

| 字段 | 值 |
|---|---|
| 包 ID | P126 |
| 名称 | 养蜂任务驱动与蜂箱检查 |
| 模块 | 可选 `bees`（默认关；`addons/bees/driver`） |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-D |
| 顺序 | 见 `03` |
| 前置包 | P018、P043、P046、P125 |
| 后继影响 | P147 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/bees/driver/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/bees/driver/**`；lang `rtslang/{en_US,zh_CN}/bees.driver.lang` |
| 完成后仓库状态 | `bees.run` 任务可驱动：检查蜂箱、放公主/雄蜂/蜂后、等待、收产物、最后种源保护；概率不承诺；暂停恢复/不自动开始；数据版本化 |

## 1. 目的与四层边界

- **做什么**：实现 `bees` 的 `TaskDriver`（kind `bees.run`，模式 `BREED`/`COLLECT`/`CHECK`）：蜂箱检查（P125 模型）、按 P125 路线选公主/雄蜂/蜂后、经 P043/P046 指令放置/取出/收产物、等待繁殖与产物周期、按实际观测重规划、最后种源保护；实现暂停/恢复/取消/恢复钩子；经 `DataStore` 维护运行记录与检查摘要。
- **不做什么**：不直接点击/开窗/放置/破坏/读背包（经 P043/P046/C03/C02）、不定义任务状态（C01/P018）、不重写蜂种模型/路线（P125）、不预测突变/产物/周期/概率、不猜物种/蜂箱内容、不强制加载区块、不消耗最后种源、不自动创建/启动/恢复任务、不写 UI/命令/团队/服务端、不改 API/build/CI/旧代码。
- **以什么形式**：`TaskDriver` 经 `TaskContext`（C01）；纯逻辑+API，无 MC/Forge import、无自建线程/定时器/全局静态；检查只读 P125；世界动作只申请 P043/P046 已冻结指令 kind 与其收据，本包不新增世界动作 handler；运行数据经 `DataStore`（P009）`modules/bees/**`。
- **做到什么程度**：3 模式、蜂箱检查、放蜂/收产物、等待、最后种源、概率不承诺、多蜂箱、暂停恢复/不自动开始可纯测；等待/轮次/重规划有界；失败/不确定/未读取有稳定诊断；不无限等、不把未确认当成功。

## 2. 上下文与接口

- 契约/依赖：`C01`（`TaskDriver`/`TaskContext`/`await`/`wake`/`Instruction`/`InstructionResult`/`RecoveryReport`/`PlayerControl`/`ControlLease`）、`C02`（`StorageService`/`ReservationLedger`/`Reservation`/`SupplyClaim`）、`C03`（`WorldQuery`/`WorldSnapshot`/`InteractionPort`）、`C07`（诊断/语言）、`C09`（`DataStore`）；`P018` 任务模型与存储、`P125` `BeeCatalog`/`BeeHiveModel`/`BeeRoute`/`BeeStock`/`BeeSourcePolicy`/`BeeSourceGuard`/`BeeDiagnostics`、`P043` 取放、`P046` 使用/放置/破坏、`P029` 快照、`P030` 物品身份、`P147` 验收。
- 任务与边界：任务仅由玩家经命令/UI 创建并显式 `START`；模块装载/启用、进世界、重登、恢复均不创建/启动/恢复任务；蜂箱/蜂种/产物只以 P125 观测与 C02 实际库存为准；`P043`/`P046` 指令 kind/args 缺签名为 `BLOCKED`，不直连端口、不自造点击。

## 3. 精确写集

```text
src/rtsAddons/java/com/gtnhrts/rts/addons/bees/driver/{BeeTaskKinds,BeeTaskDriver,BeeDriverParams,BeeRunState,BeeHiveInspector,BeePlanCursor,BeeWaitPolicy,BeeReplanPolicy,BeeDriverDiagnostics}.java
src/rtsAddons/java/com/gtnhrts/rts/addons/bees/driver/data/{BeeRunRecord,BeeRunCodec,BeeInspectionStore}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/bees/driver/{BeeTaskDriverTest,HiveInspectionTest,BeeWaitTest,BeeLastSourceTest,ProbabilityNoPromiseTest,BeeResumeRecoveryTest}.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/bees.driver.lang
```

- **禁止**：不改 `rtsApi`、P018/P029/P030/P043/P046/P125、构建/CI/旧代码；不写 P125 反射/模型/路线；不写世界动作/窗口/仓储；不写 UI/命令；不写团队/服务端；数据只在 `modules/bees` 命名空间。

## 4. 契约与类型

- 任务 kind `bees.run`（字符串稳定），模式 `BREED`（培育目标蜂种/蜂后）、`COLLECT`（收产物）、`CHECK`（只读检查，不改世界）；标题键 `rts.bees.task.run`；参数（`TaskSpec.params` 规范键）：`mode,hives,targetSpecies,targetKind,productKey,count,maxRounds,maxWaitTicks,keepLastPrincess,keepLastDrone,allowUseLastSource`；`BeeDriverParams` 严格解析校验，非法→`201`。
- 类型：`BeeTaskKinds`、`BeeDriverParams`、`BeeRunState`（内部：蜂箱/路线/轮次/等待/重规划计数，非任务状态）、`BeeHiveInspector`（P125 模型→检查结论）、`BeePlanCursor`（路线步骤/配对/等待预算）、`BeeWaitPolicy(minCheckTicks,maxCheckTicks,maxWaitTicks)`、`BeeReplanPolicy(maxReplans)`、`BeeRunRecord`（`schemaVersion`）、`BeeInspectionStore`、`BeeDriverDiagnostics`；复用 P125 类型、P043/P046 指令 kind/args、C01/C02 类型；不另造模型/收据/任务状态。
- 检查结论：`HiveInspection(hiveId,pos,dim,loaded,kind,state,unitCounts,products,issues,sourceStatus,observedAtTick,confidence,diagnostics)`；`issues` 含 `UNLOADED/UNREADABLE/NO_SOURCE/SLOT_FULL/CONDITION_BLOCKED/LAST_SOURCE/OCCUPIED`；`UNKNOWN` 不作为 `EMPTY`/可收/可放。
- 指令：只申请 P043/P046 已冻结的取放/使用/放置 kind（按 hive/物品/槽位/数量）；先 C02 预留蜂单位/产物/工具与槽位，再执行；结果只认收据+重读 P125 蜂箱；`PARTIAL` 记实际确认量；未确认→`UNCERTAIN`；不重放旧 `opId`。
- 诊断码（仅追加）：`201` 参数/模式/目标非法；`202` 缺蜂箱/未加载/不可读/无可用蜂箱；`203` 缺种源（公主/雄蜂/蜂后）；`204` 无可执行路线/配对；`205` 轮次/等待预算耗尽或目标未出现（不承诺概率）；`206` 收产物失败/槽位或容器不符/未确认；`207` 最后种源保护；`208` 蜂箱被占用/现场不符；`209` 暂停/恢复/取消/恢复后未重核；`210` 运行记录损坏或过新。

## 5. 实现规格

- **onStart/蜂箱检查**：校验参数/模式；加载 P125 目录（缺失/不可用→`202`）；创建/读取运行记录；不执行世界动作；`CHECK` 模式只读检查、不申请世界指令；`BeeHiveInspector` 对每个参数蜂箱：P029 已加载/方块→P125 模型（源状态 `READY/PARTIAL/UNAVAILABLE`）→槽位/蜂/产物/条件→结论；未读/未加载保持 `UNKNOWN` 并报 `202`；每 tick 检查有界、按坐标稳定排序；不读其他蜂箱、不强制加载。
- **培育/放置**：按 P125 `BeeRoute` 选公主+雄蜂（或蜂后）步骤；先 `BeeSourceGuard` 校验最后种源；C02 预留实际蜂单位（EXACT `ItemKey`）→P043 取至热栏→P046/P043 放入蜂箱槽位→收据+P125 重读确认；未确认→`PARTIAL/UNCERTAIN`；不把“已发”当已放；不跨蜂箱并写。
- **等待/概率不承诺**：繁殖/产物周期无承诺；`wakeAt = min(最早可复查, tick+maxCheckTicks)` 且不超 `maxWaitTicks`，`ctx.await` 后重读全部蜂箱，未加载不假设周期推进；连续无进展/目标未出现达预算→`205` 报实际观测；不按 tick 猜已产出；不计算/不承诺突变、产物、性别、周期成功率或次数，P125 `chance`/`expected` 只可展示；不因概率高加量、复用亲本或无限等待。
- **收产物/多蜂箱**：只收 P125 标为产物槽的已观测产物；经 P043 取放/窗口收据并重读确认；部分按实际；不取蜂框/蜂/展示物/他人物品；满槽/未成熟不硬取；多蜂箱按“可收>可放>可等”优先，同一时刻仅 1 条在途指令（C01），全部无可执行才 `await`；醒来重读重排。
- **暂停/恢复/取消/重登/不自动开始**：停发新指令；在途由 core 处理（INTENT 取消、RUN 取消核对、未确认→`UNCERTAIN`/`NEEDS_ATTENTION`）；暂停/取消不自动移除已放蜂、不取回最后种源；释放未占用预留、保留已确认/在途；`onResume`/`onRecover` 先重读蜂箱与库存再规划，不自动 RESUME、不重放；模块启用/世界加载/重登/恢复后无任务创建、无 `START`。
- **数据/失败**：仅在 P125 检查/收据确认后写检查摘要/运行记录（`modules/bees/<scope>/runs`，`schemaVersion`）；损坏/过新→隔离只读+`210`、不覆盖、不据此执行；模块禁用数据保留、重启用先核对；异常在边界转 `TaskFailure`/`InstructionResult`+稳定码，异常文本不进 UI；重试只由玩家新任务/新指令发起。

## 6. 算法预置

- **蜂箱检查顺序（固定）**：`loaded→block/kind→源状态→蜂/槽位→产物→条件/问题→结论`；按参数蜂箱坐标/ID 稳定排序；结论 `READY_COLLECT`（有已观测产物）/`READY_BREED`（可用公主+雄蜂、路线可行、保护通过）/`WAIT`（周期未到且无阻塞）/`BLOCKED`（缺种/满槽/条件/保护/占用）/`UNKNOWN`；`CHECK` 只输出不动作。
- **等待/收产物/唤醒**：`await` 仅在全部蜂箱为 `WAIT`/不可执行时使用；`wakeAt = min(下次检查, 最早周期/产物预估)`，上限 `maxWaitTicks` 与 `maxRounds`；醒来重检；连续无进展→`205`；不按概率或墙钟触发；收产物只对已观测产物槽逐槽确认，不取蜂/框/他物，部分按实际。
- **最后种源/配对**：按 `(species,kind)` 统计实际库存+箱内；保护路线/目标必需的最后一份公主/雄蜂/蜂后；放置/取出/消耗前先 `BeeSourceGuard`；`BLOCK`→`207` 并停；`allowUseLastSource` 仅显式参数+创建时确认且不依赖未发生结果；不自动用最后一份试概率。
- **重规划/多蜂箱/确定性**：观测与计划不符（无目标后代、产物不同、蜂箱阻塞/被占用、条件变化、暂停恢复）→重读+重算路线（`maxReplans` 用尽→`204`）；就绪蜂箱优先（收>放>等），同级按坐标/ID 稳定；同观测+同路线+同参数→同指令顺序/等待点；只用 `ctx.tick()`，无墙钟/随机/全局静态。

## 7. 边界表（9 条）

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 蜂箱未加载/不可见 | 不读、不强制加载、不当空箱；`UNKNOWN/202`；不等待离线周期 |
| 2 | 蜂箱内容读不到/反射失败/版本不符 | 不猜、不动作；`UNKNOWN/202`；其余可判定蜂箱继续；不把未知当空/满 |
| 3 | 目标路线需最后一只公主/雄蜂/蜂后，或只剩一只雄蜂/公主但有蜂后 | `207` 拒绝/不自动取出/不自动放；保留种源；需显式确认或补种；不静默消耗 |
| 4 | 到点未出目标/产物（概率性） | 不重放、不无限等；按预算 `205` 报实际；不承诺概率/次数 |
| 5 | 收产物只收到部分/窗口丢失 | `PARTIAL/UNCERTAIN`；不重发；不把未确认计入；以实际为准 |
| 6 | 蜂箱槽满/未成熟/条件不适/产物错 | 不硬取硬放；`206/202`；等待或重规划；不破坏蜂箱、不取他物 |
| 7 | 蜂箱被他任务/玩家占用或现场不符 | `208`；不抢、不并写；重读后重规划 |
| 8 | 暂停/取消/恢复/重登时有在途 | 核心管状态；不自动移除已放蜂；未确认→`NEEDS_ATTENTION`；玩家核对/ACK/RESUME 后重检；不重放 |
| 9 | 模块禁用/重启用/记录损坏/指令 UNCERTAIN | 不自动开始/恢复；记录隔离+`210`、数据保留；UNCERTAIN→`NEEDS_ATTENTION`，不重发 |

## 8. 施工步骤

1. 核对 C01/P018 `TaskDriver`、P043/P046 指令 kind/args 与收据、P125 模型/路线/保护；缺→`BLOCKED`。
2. 定义 `bees.run` 的 `BREED`/`COLLECT`/`CHECK` 参数、诊断码、lang；先写参数校验与稳定排序。
3. 写 `BeeHiveInspector`/`BeePlanCursor`/`BeeWaitPolicy`/`BeeReplanPolicy`（输入 P125 模型+路线+库存→检查结论/可执行步骤/等待点，纯逻辑）。
4. 写 `BeeTaskDriver`（onStart/onTick/onInstructionResult/onPause/onResume/onCancel/onRecover）与 `BeeRunRecord`/`BeeInspectionStore`（DataStore、版本化、损坏隔离、不覆盖）。
5. 纯测试 fake `TaskService`/P125 目录/蜂箱/收据覆盖 3 模式/检查/放蜂/等待/收产物/最后种源/概率不承诺/暂停恢复/9 边界；实机（P147）真实蜂箱放蜂/收产物/等待/重启，未做标“未实机”。

## 9. 验证命令

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.bees.driver.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 10. GitHub 交付

- 分支 `pkg/P126-bees-driver`；PR `[P126] 养蜂任务驱动与蜂箱检查`；标签 `r2` `wave-6` `priority-p2` `module-addons`；提交仅含写集，不改 API/build/CI/旧代码/其它包，PR 列 `bees.run` 参数/模式、指令来源、诊断码、测试结果、边界覆盖、未实机项、概率/周期不承诺声明；回滚 revert 分支/提交即可，数据保留 `modules/bees`（版本化，不销毁），不动 P125 文件。

## 11. 红线与回执

- 红线：不自动创建/启动/恢复任务；不直接点击/开窗/取放；不把概率/期望当结果；不消耗最后种源；不猜蜂箱/蜂种；不强制加载区块；不重放未确认；不写团队/服务端；不写占位、不二选一、不写工期。
- 缺 API/回执：P018 `TaskDriver`、P043/P046 指令入口、P125 模型/路线任一未落盘或签名不符→不猜，回执 `BLOCKED`（缺项/期望签名/影响）并停；回执列写集、任务 kind/模式/参数、指令来源、诊断码、测试命令与结果、边界覆盖、数据版本与命名空间、实机状态、未决项及概率/周期不承诺声明。
