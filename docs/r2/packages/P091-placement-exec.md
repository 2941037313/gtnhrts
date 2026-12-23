# P091 · 普通放置、替换与回执

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P091 · 普通放置、替换与回执（placement-exec） |
| 模块 / 源集 | `architect` / `rtsArchitect`（实现）；`src/test`、`src/minecraftTest`（测试） |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-F |
| 前置包 | P036（AE2 供料）、P041（窗口执行器/统一指令）、P046（交互动作）、P086（安全/保护/占用）；契约 P006/C06、C01/C03 |
| 后继包 | P090（驱动调用）、P092（复用目标复核）、P103（回执诊断）、P112（只读展示） |
| 写集 | 新增 `src/rtsArchitect/java/com/gtnhrts/rts/architect/build/place/**` 与 §3 测试；共 13 文件 |
| 完成后仓库状态 | 逐格/整机放置、替换、回执、目标复核与重试限制可编译可用；不改 API/计划/驱动/安全模块 |
| 引用不重定义 | `BuildPlan`/`BuildStep`/`PlacementCell`/`CellAction`/`BlockIdentity`/`BuildWorldView`/`ProtectionPolicy` 取 P006/C06；统一指令/回执与 `InteractionPort` 取 C01/C03；不定义计划、任务、保护或占用类型 |

## 1. 目的与四层边界
- **做什么**：在 `architect.build.place` 执行 `BuildPlan.steps` 中 `PLACE`/`REPLACE`/`CONFIGURE` 的逐格与整机动作：动作前复核目标/维度/区块/保护/占用/基线，经 `InteractionPort` 与统一指令派发，回读确认后产出回执；处理已匹配/保留幂等与重试上限。
- **不做什么**：不生成/改写/重算 `BuildPlan`/`planHash`（P089），不调度阶段（P090），不实现保护/占用/依赖扫描（P086），不拆除（P092）、不布线（P096–P098）、不捕获（P093），不直接读写世界/背包/容器/AE 库存，不自行扣料，不写团队/服务端/网络，不改 API/build/CI/旧代码。
- **以什么形式**：`PlacementExecutor` 以 step 为单位消费计划、站点、只读世界视图与保护策略，产出不可变 `PlacementReceipt`；副作用只经 C01/C03 统一指令/`InteractionPort`；错误以 C06 码与字段表达，不以异常文本/玩家文案判断。
- **做到什么程度**：`compileRtsArchitectJava` 与 `r2Test` 通过；边界表 9 条逐条有测试；目标不符→`019`、保护→`017/018`、跨维→`015`、未加载→`016`、缺料→`033`、过期→`035`、重试耗尽→`034`；回执定位 `planId/stepIndex/cell/attempt/errorCode/evidence`；不重复放置、不重复扣料。

## 2. 上下文包与接缝
| 接缝 | 本包提供/约束 | 对方职责（不得另写同名类型） |
|---|---|---|
| P089 / P090 | 只执行传入 step；按 `planId+stepIndex` 回传回执 | 计划构造/`planHash`/重算；tick、暂停、取消、阶段推进 |
| P041 / P046 | `InteractionPlacementBridge` 映射请求与回执；不直接写世界 | 统一指令事务/回执、窗口内交互动作 |
| P036 | 只请求指令级供料，不访问 AE 网络 | AE 物品抽取/存入与失败分类；P091 不自行扣库存 |
| P086 | 每次副作用前调用 `ProtectionPolicy.check` 与显式 `Occupancy` | 保护裁决、占用登记；`DENY>UNKNOWN>ALLOW`、未知按拒绝 |
| P092 / P103 | 复用 `PlaceBlockMatcher`、`PlaceRetryPolicy`、复核顺序；回执带 `errorCode`/世界格/证据 | 拆除/修复单（P092）、诊断与 UI 只读展示（P103/P112）；不得回写计划 |

## 3. 写集（精确，逐文件）
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/build/place/{package-info,PlacementExecutor,PlacementRequest,PlacementReceipt,PlacementOutcome,PlacementReceiptSink,PlaceTargetRecheck,PlaceBlockMatcher,PlaceRetryPolicy,InteractionPlacementBridge}.java
src/test/java/com/gtnhrts/rts/architect/build/place/{PlacementRulesTest,PlacementReceiptTest}.java
src/minecraftTest/java/com/gtnhrts/rts/architect/build/PlacementTest.java
```
- 共 13 个文件（10 实现 + 3 测试）；禁止修改：`build.gradle.kts`、`src/rtsApi/**`、`src/rtsCore/**`、`src/rtsArchCore/**`、P089/P090/P086/P036/P041/P046 文件、旧 `com.gtnhrts.building.*` 与旧测试、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 契约与类型
- 输入：`BuildPlan`（`planId`/`planHash`/`dimension`/`anchorCell`/`steps`/`materialCost`/`worldRevision`）、`BuildStep`（`index`/`kind`/`cells`/`dependsOn`/`atomic`/`materialCost`）、`PlacementCell`（`target`/`sourceLocal`/`copyIndex`/`action`/`expectedBlockId`/`expectedMeta`/`expectedConfig`/`role`/`group`）、`BuildSite`、`BuildWorldView`、`ProtectionPolicy`/`ProtectionVerdict`、`Occupancy`。
- 动作：`PLACE`/`REPLACE`/`CONFIGURE` 由本包执行；`ALREADY_MATCHED`/`KEEP` 只回读确认、零副作用、零材料；`REMOVE` 不属本包，误入按 `032` 停止并交 P092。
- 回执模型（architect 内部，不写 API）：`planId`、`planHash`、`stepIndex`、`target`、`copyIndex`、`action`、`expectedBefore`（内部基线）、`expectedAfter`（`BlockIdentity`+`expectedConfig`）、`outcome`、`attempt`、`observedRevision`、`errorCode`、`evidence`、`atTick`；终态 `APPLIED/ALREADY_MATCHED/KEPT/BLOCKED/FAILED/SKIPPED`。
- 判定码：跨维 `015`；未加载 `016`；保护 `017/018`；目标/基线不符 `019`；缺料 `033`；重试耗尽 `034`；计划过期 `035`；锚点越界 `001`；占用/基线不可得/动作不支持 `032`。
- 基线：`PlacementCell` 只冻结动作后预期（`expected*`）；替换前基线由计划/驱动提供的世界快照经 `PlacementRequest.expectedBefore` 承接，不新增 API 字段；基线缺失或世界修订已变时不执行，按 `019/035` 回执。
- 常量引用：`MAX_STEP_RETRIES=2`、`STEP_RETRY_BACKOFF_TICKS=20` 取 P006 `BuildDriver` 冻结值，不重定义、不新增 `RTS-BLD-*` 码；`InteractionPort`/统一指令/回执/`CancelToken` 的 FQCN 取 C01/C03 冻结值。

## 5. 实现规格
1. **执行单元**：`PlacementExecutor.execute(plan, site, step, world, protection, baseline, sink)`；一次只处理一个 step；step 内按计划原序，不重排、不跨 step 预取；`dependsOn` 由 P090 保证已满足。
2. **逐格复核**：每格先复核再派发；顺序固定：计划未过期（`world.revision()==plan.worldRevision`，否则 `035`）→ 维度 `015` → 区块 `016` → 保护当前 revision `017/018` → 显式占用 `032` → 身份/基线 `019` → 材料 `033` → 工具/交互能力 `032`；任一失败只发失败回执，无副作用。
3. **整机**：`BuildStep.atomic=true` 时先完成全部格复核，全部通过才映射为一次统一指令/事务提交（P041）；批内任一失败不提交整批；批次部分送达时逐格回读、各自回执，不重发已送达格。
4. **替换**：仅当目标为计划基线中的可替换方块且非受保护、非未知/危险方块时执行；基线不可得时只允许对 `isReplaceable` 且非保护的明确目标执行，否则 `032`；绝不把非空方块当空气，不覆盖未知方块。
5. **回执与幂等**：每次尝试恰一条终态回执；无回读不判 `APPLIED`；回执只进 `PlacementReceiptSink`（P090/P103），不改计划、不写世界、不代 P090 推进阶段；`APPLIED` 以回读 `blockId/meta/config` 匹配 `expected*` 为准；幂等键 `planId+stepIndex+target+copyIndex`，已 `APPLIED`/`ALREADY_MATCHED`/`KEPT` 在同修订内不重发，重复 tick 只重试 `FAILED` 且复核通过的格。
6. **重试**：`PlaceRetryPolicy` 只分类与计数，不 sleep、不起线程、不占 tick；只重试瞬时类（指令总线忙/瞬时拒绝/区块刚加载/回读暂不可得）；`017/018/019/015/016/035/032` 不重试；第 3 次仍失败（超过 `MAX_STEP_RETRIES=2`）→ `034`，退避由 P090 按 `20` tick 调度；每次重试前重走完整复核。
7. **材料/取消**：材料由 P041/P036 经统一指令按预留扣减；`ALREADY_MATCHED/KEEP` 不发供料请求；缺料 `033` 立即停本步，不重试为成功；P091 不直接读写库存/AE；`CancelToken`/暂停由 P090 在 tick 间检查，P091 在每格副作用前后各检查一次，已送达格不撤回、如实回执。

## 6. 算法预置
1. **单步流程**：取 step → 含 `REMOVE`/不支持动作则 `032` 停 → `atomic` 先全量复核 → 逐格或整批映射 `PlacementRequest` → 派发 → 回读 → 分类 → 回执入 sink。
2. **复核快路径**：先读 `BuildWorldView.revision()` 对照 `plan.worldRevision`、维度、区块，失败即短回路回执；保护用当前 revision 调 `ProtectionPolicy.check(pos, action, revision)`；占用只用显式 `Occupancy`，不造推断占用。
3. **回读判定**：`blockId` 与 `expectedMeta` 全比；`expectedConfig` 逐键比（缺键/多键/值不符即不符）；`REPLACE` 额外确认动作前基线；不一致记 `019` 并附世界格与差异键，不静默成功。
4. **整批降级/回执排序**：统一指令返回批量结果时按格拆分；成功格 `APPLIED`，未执行格 `BLOCKED`/`FAILED`，已执行但回读未通过的格 `FAILED(019)`；批次失败原因只作证据，不替代逐格判定；step 内按格原序输出回执，`evidence` 不含玩家隐私与完整容器内容，`atTick` 只作观测、不参与计划哈希。

## 7. 边界表（9 条）
| # | 边界输入 | 必须结果 | 测试 |
|---|---|---|---|
| 1 | 普通放置/替换，目标与基线相符 | 复核通过→统一指令一次→回读匹配→`APPLIED`；材料一次 | `PlacementTest` |
| 2 | 目标已是预期方块（`ALREADY_MATCHED`） | 不派发、不扣料、零副作用，回执 `ALREADY_MATCHED` | `PlacementRulesTest` |
| 3 | 目标被替换/身份不符/`machineId` 不同 | `019`；不覆盖、不重试、不静默成功 | `PlacementTest` |
| 4 | 保护 `DENY`/`UNKNOWN`，含执行中变更 | 每次副作用前按当前 revision 重查；`017/018`，停发 | `PlacementRulesTest` |
| 5 | 跨维/未加载/世界修订变化 | `015`/`016`/`035`；不派发、不扣料、不跳过 | `PlacementRulesTest` |
| 6 | 替换目标被占/不可替换/基线不可得 | `032`/`019`；不破坏、不把非空当空气 | `PlacementTest` |
| 7 | 统一指令部分成功/回读不符 | 逐格回执；已成功格不重发；回读不符 `019`/`034` 带证据 | `PlacementTest` |
| 8 | 重试上限 | 第 3 次仍失败→`034`；保护/身份/过期/材料类不重试 | `PlacementReceiptTest` |
| 9 | `KEEP`/`REMOVE` 动作 | `KEEP` 零副作用且预期相符；`REMOVE` 不由本包执行→`032` 交 P092 | `PlacementRulesTest` |

## 8. 施工步骤
1. 建 `place` 包骨架与内部值对象（请求/回执/终态/重试策略/回执汇），只依赖 C01/C03 接口与 P006 API，不 import 旧 `com.gtnhrts.building.*`。
2. 实现 `PlaceTargetRecheck` 与 `PlaceBlockMatcher`：维度/过期/区块/保护/占用/身份/基线/材料顺序与回读比较；保护只经 `ProtectionPolicy`，不内嵌保护规则。
3. 实现 `InteractionPlacementBridge`：把 `PlacementRequest` 映射为统一指令/`InteractionPort` 调用并接 P041/P046 回执；不直接写 World/背包。
4. 实现 `PlacementExecutor` 与 `PlaceRetryPolicy`：逐格、原子批、幂等、重试分类、回执汇出；不 sleep、不起线程、不改计划；接 P086 当前 revision 重查与显式占用。
5. 写测试：`PlacementRulesTest`/`PlacementReceiptTest` 用假视图/假指令验证规则与回执；`PlacementTest` 在 MC 兼容环境验证统一指令与回读；再在 `runClient`（GTNH 2.9.3 存档）复核普通放置、替换、已匹配与保护格，记录版本、存档、步骤与结果。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.build.*" --console=plain
```
- 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档），CI 用 ASCII 路径；期望两条 `BUILD SUCCESSFUL`，`PlacementTest` 与 `place.*` 用例全过；实机复核用 `.\gradlew.bat runClient --console=plain` 在 GTNH 2.9.3 执行并记录版本、存档、步骤与结果；无头测试不得标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P091-placement-exec`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-architect): execute placement and replacement with receipts`；PR 标题 `[P091] 普通放置、替换与回执`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文：13 个新文件、逐条对应 C06 §4.4 与边界 10（跨维）、11（未加载）、12（保护）及 `015/016/017/018/019/032/033/034/035`，证据为仅经统一指令/`InteractionPort`、无直接世界写、无 API/构建/CI/旧代码改动、逐格回执与目标复核测试向量；不合并、不 force push；缺 API/契约→回执 `BLOCKED`，不改契约或包外文件。

## 11. 红线与回执
- 红线：只写 §3 文件；不改 `src/rtsApi/**`、`rtsCore`、`rtsArchCore`、构建/CI/旧代码/其它 docs；不写计划/驱动/保护/拆除/布线/MM/捕获；不直接触碰世界、玩家背包、容器、AE 网络、服务端/团队/网络包；不绕过统一指令/`InteractionPort`；不伪造回执、不重复扣料、不把未回读当成功；不写悬置项、不做备选取舍、不估算排期。
- 回执（按 04 §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 13 文件；命令与通过数；实机记录；偏离与缺口；未解决项与后继（P092 复用复核、P103 诊断、P112 展示）；缺 API/契约时停在 `BLOCKED`，不自行造类型。
