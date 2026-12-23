# P102 · MM 智能复制、原生计划引导与降级

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P102 · MM 智能复制、原生计划引导与降级 |
| 模块 / 源集 | `rtsArchitect`（MC 兼容层；`architect.mm.native`；只读/引导/降级；零旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 | P2 / W4 / W4-J |
| 前置包 | P054（机型/机器身份）、P100（MmState/能力）、P101（映射/引导/验收） |
| 后继包 | P103（诊断/报告）、P112（UI 确认）、P147（实机验收） |
| 精确写集 | 见 §3 |
| 完成后仓库状态 | 智能复制/链接/样板/原生计划的能力边界、单 owner、禁止数据、二次确认、降级 RTS 原生/手工可断言；不写 NBT/不调内部包/不模拟右键 |

## 1. 目的与四层边界
- **做什么**：在 P100/P101 上只读识别 MM 原生智能复制/链接/样板/原生计划能力；划清 RTS 计划与 MM 原生计划的执行/回读/扣料边界；玩家用 MM 原生能力执行时只引导+回读验收；MM 不可用/不可回读/含禁止数据/变换不齐/权限或范围不允许时，按确定性策略降级为 RTS 原生施工或手工引导。
- **不做什么**：不写 NBT、不调 MM 内部类/网络包、不模拟右键/不驱动输入；不把 MM 原生“完成/计划/链接”当 RTS 收据；不承诺 MM 原生计划可暂停/续跑/撤销；不与 RTS 原生同时执行/双扣料；不做蓝图/变换/计划生成；不改 P054 机型表；无团队/服务端。
- **以什么形式**：`architect.mm.native` 原生能力/计划/绑定/确认/回读/降级/手工引导包；消费 P054 `BlockIdentity`/机型、P100 `MmState`/`ToolCapability`、P101 `MmMapping`/`MmGuide`/`MmAcceptance`；输出 `MmNativePlan`/`MmNativeResult`/`MmDegradeDecision`/`MmManualGuide`；错误用 C06 既有码。
- **做到什么程度**：`compileRtsArchitectJava` 与 4 个 `r2Test` 测试类通过；能力边界、单 owner、禁止数据、二次确认、降级决定可断言；实机另列。

## 2. 上下文与接缝
只读：C06 §3.6/§4.9/§5/§6(#10/#11/#12/#19–#21)/§7、09 ADR-09、P006 §4、P054、P100、P101；不读旧 MM 源码与研究长文。
- **P100/P101**：`MmState`/`ToolCapability` 是能力唯一来源；`MmMapping`/`MmGuide`/`MmAcceptance` 是引导/验收唯一路径；P102 不重读 NBT、不另写映射/验收；MM 原生计划只是 MM 侧意图，不回写 RTS 计划/进度。
- **P054**：`BlockIdentity(blockId,meta,machineId)` 与机型清单只读；智能复制源格按 identity 核对；同型不同机必须区分；不在本包扩充机型/方块表。
- **P112/P103/P147**：二次确认由 UI 呈现但语义在本包；P103 汇总降级/剩余证据；实机由 P147 场景记录；本包不写 UI 文案、不自动开始 RTS 任务（交 P089/P090 新任务）。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/mm/native/{package-info,MmNativeFeature,MmNativePlan,MmNativePlanMapper,MmSmartCopyPolicy,MmNativeBinding,MmNativeSession,MmNativePhase,MmNativeConfirmations,MmNativeReadback,MmNativeResult,MmFallback,MmDegradeReason,MmDegradeDecision,MmDegradePolicy,MmManualGuide,MmNativeAdapter}.java
src/test/java/com/gtnhrts/rts/architect/mm/native/{MmNativePlanTest,MmSmartCopyTest,MmDegradeTest,MmBoundaryTest}.java
```
- 共 17 个生产文件 + 4 个测试文件；不新增资源/语言文件、不改其它文件；禁止修改：`api.*`、`src/rtsArchCore/**`、`build.gradle.kts`、P001–P101 及他人文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约与类型
- API 类型（P006 提供，不重定义）：`BuildPlan`/`BuildStep`/`PlacementCell`/`BuildSite`/`BuildWorldView`、`BlockIdentity`、`MmState`/`ToolCapability`、`MmGuide`/`MmAcceptance`、`FormationState`/`FormationResult`/`FormationVerifier`、`ProtectionPolicy`、`GridPos`/`Transform`/`ArraySpec`。
- 本包类型：`MmNativeFeature{SMART_COPY,LINK,TEMPLATE,NATIVE_PLAN}`；`MmNativePlan`（planId/planHash、placeMode、features、源 A/B、目标 C、arraySpan、transform、维度、worldRevision、requireReadback、confirmations）；`MmNativePlanMapper`；`MmSmartCopyPolicy`（允许/禁止数据/回读要求）；`MmNativeBinding`（owner/修订/有效期，单 owner）；`MmNativeSession`/`MmNativePhase`（PREPARED/GUIDED/NATIVE_RUNNING/READBACK/DEGRADED/COMPLETE/PARTIAL/UNVERIFIED/BLOCKED）；`MmNativeConfirmations`（MODIFY_SOURCE/BULK_DEMOLISH/CANCEL_EXISTING/REPLACE_OWNER+确认状态/时刻）；`MmNativeReadback`；`MmNativeResult`；`MmFallback{RTS_NATIVE,MANUAL_GUIDE,BLOCKED}`；`MmDegradeReason`；`MmDegradeDecision`；`MmDegradePolicy`；`MmManualGuide`；`MmNativeAdapter`。
- 错误码只用 C06 §5：`027` 不可用/版本、`028` 能力/对齐、`029` 超距/未加载/跨维、`030` 中断、`031` 验收未证实、`015/016/017/018`、`032` 冲突/阻塞、`035` 计划过期；不新增码；MM 原生“完成”不产生成功码。

## 5. 实现规格
1. **原生能力/计划**：仅当 P100 读出 MM 可用、模式/版本/升级匹配，且 `MmNativeFeature` 被只读观测证实（不凭版本号假定支持）才生成 `MmNativePlan`；未知/不可读→不生成，`027/028`；不写 MM 设置、不改 RTS 计划。
2. **RTS/MM 边界**：`MmNativeBinding` 记录 `planId/planHash`、owner（`RTS_NATIVE`/`MM_GUIDED`/`MM_NATIVE`/`MANUAL`）、worldRevision、tick；同一计划/格/材料只一个 owner；RTS 驱动或 P101 引导活跃时不开原生计划（`032`）；切换 owner 需 `REPLACE_OWNER` 确认+新修订；MM 原生计划不是 RTS 收据。
3. **智能复制**：源 A/B 显式且与目标同维；按 P054 `BlockIdentity` 核对源格；允许复制的状态/配置/朝向/阵列由 `MmSmartCopyPolicy` 判定；库存/能量/私人网络/AE 存储/玩家数据不纳入 RTS 验收、不承诺复制，发现即标 `UNVERIFIED`/降级；配置/朝向/阵列须世界回读确认；不写 NBT、不强制 MM 模式。
4. **链接/样板/原生计划**：只读识别 MM 链接/样板/原生计划能力（以 `MmState`/版本/模式为准）；只映射源/目标/变换/阵列/材料并给引导；MM 原生计划生命周期与暂停/续跑/撤销由 MM 所有，RTS 不承诺；取消既有计划/改源机器/批量拆除须二次确认；未确认不继续。
5. **回读/验收**：`MmNativeReadback` 逐格读世界+MM 状态；`matched/remaining/unknown`；成型由 P101 注入的 verifier 确认；智能复制内容差异（配置/朝向）未回读→`UNVERIFIED`；断能/松手/中断/部分→`030`，`NOT_APPLIED`/`PARTIAL` 不 `COMPLETE`；不自动重放。
6. **降级**：`MmDegradePolicy` 按确定性条件决策：不可用/版本→`027`；能力/权限/对齐→`028`；范围/未加载/跨维→`029`；未证实/不可回读/禁止数据→`031`；阻塞/冲突→`032`；过期→`035`；每个失败映射到 `RTS_NATIVE`（交 P089/P090 显式新任务、按差异重算剩余）或 `MANUAL_GUIDE`（逐步手工步骤+确认），写 `MmDegradeDecision` 证据；不静默停手、不伪造进度、不自动开始 RTS 任务。
7. **二次确认**：`MODIFY_SOURCE`/`BULK_DEMOLISH`/`CANCEL_EXISTING`/`REPLACE_OWNER` 默认未确认；`MmNativeConfirmations` 记录用户显式确认的 tick/来源；UI 经 P112 呈现；确认前不执行/不切换/不取消；确认只对当次操作有效，世界变化后失效；不模拟确认。
8. **隔离/证据**：只读、无 NBT 写/内部调用/网络包/右键/输入注入；MM 访问只经 P100；证据含 `modVersion`/`placeMode`/`features`/`planHash`/revision/tick；供 P103 消费；无团队/服务端。

## 6. 算法预置
- **原生/降级决策树**：P100 可用且版本匹配 → 计划有效/未过期 → 源 A/B 显式同维+逐块范围+保护 → 特性已被只读证实 → 数据策略允许 → 变换/阵列对齐 → 生成 `MmNativePlan`；任一失败按 `MmDegradePolicy` 映射 `RTS_NATIVE`/`MANUAL_GUIDE`/`BLOCKED`，给原因与证据。
- **降级映射**：`027`/版本→RTS 可用则 `RTS_NATIVE`，否则 `MANUAL_GUIDE`；`028`/`029`→不引导 MM、降级；`031` 不可回读/禁止数据→`RTS_NATIVE` 或 `MANUAL_GUIDE` 并标未验证；`030` 中断→保留已完成/剩余，需新计划/确认；`032` 冲突→停且不双扣料；`035` 过期→新计划；禁止“MM 已执行”推断。
- **单 owner**：绑定表按 `planHash` 唯一；RTS 驱动/MM 引导/MM 原生/手工互斥；活跃 owner 存在时其他入口返回 `032`；切换必须 `REPLACE_OWNER` 确认+新修订；材料只由当前 owner 扣一次；MM 原生不回写 RTS 进度。
- **智能复制边界**：源格身份 `blockId+meta+machineId` 必须匹配 P054；禁止数据/未知机型/不可回读→不承诺；回读比较配置/朝向/阵列；差异→`UNVERIFIED`/`031`；不自动拆改、不自动重放。

## 7. 边界表（8 行）
| # | 边界输入 | 必须结果 | 错误码/证据 | 对应测试 |
|---|---|---|---|---|
| 1 | MM 不可用/版本不符/模式未知 | 不生成原生计划；按策略降级 RTS 原生或手工；留证据 | `027/028` | `MmDegradeTest` |
| 2 | 智能复制/链接/样板/原生计划可读且可回读 | 单 owner；映射+引导+回读；MM 完成不当 RTS 收据 | 证据：planHash/revision | `MmNativePlanTest` |
| 3 | 智能复制含禁止数据/未知机型/不可回读 | 不承诺内容；回读差异标未验证并降级 | `031` | `MmSmartCopyTest` |
| 4 | 改源机器/批量拆除/取消既有计划/换 owner | 二次确认；未确认不继续；确认仅当次有效、世界变化失效 | 确认证据 | `MmBoundaryTest` |
| 5 | 源/目标跨维、未加载、超距、保护 | 前置拒绝；不静默丢块、不部分接收 | `015/016/017/018/029` | `MmNativePlanTest` |
| 6 | 断能/松手/中断/部分完成 | 报已完成/剩余；`PARTIAL`/`NOT_APPLIED` 不 `COMPLETE`；不自动重放 | `030/031` | `MmDegradeTest` |
| 7 | RTS 驱动、MM 引导、MM 原生计划并存 | 单 owner；冲突 `032` 阻塞；不双扣料/不同时执行 | `032` | `MmBoundaryTest` |
| 8 | 智能复制/链接语义未知或新版本 | 不猜、不生成原生计划；降级并记录版本/模式 | `027/028` | `MmSmartCopyTest` |

## 8. 施工步骤
1. 核对 P054 `BlockIdentity`/机型、P100 `MmState`/`ToolCapability`、P101 `MmMapping`/`MmAcceptance` 与 API `BuildPlan`/`FormationVerifier`；缺字段/冲突→`BLOCKED`，不改 API/契约。
2. 写 `MmNativeFeature`/`MmNativePlan`/`MmNativePlanMapper`/`MmSmartCopyPolicy`；固定能力观测、源格 identity、禁止数据策略。
3. 写 `MmNativeBinding`/`MmNativeSession`/`MmNativePhase`/`MmNativeConfirmations`/`MmNativeReadback`/`MmNativeResult`；单 owner 与确认门。
4. 写 `MmFallback`/`MmDegradeReason`/`MmDegradeDecision`/`MmDegradePolicy`/`MmManualGuide`/`MmNativeAdapter`；降级不自动开始 RTS。
5. 落盘 4 个测试覆盖 §7；跑 §9；非 ASCII 路径先 `ASCII 映射路径`；实机另列；自检无 NBT 写/内部调用/右键/输入注入/旧代码。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.mm.native.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；4 个测试类全通过（0 failed/0 skipped）；能力边界/单 owner/确认/降级断言可复现。实机另列：MM 0.1.77 版本/存档/步骤（智能复制、链接/样板/原生计划、改源/批量拆/取消确认、不可用/不可回读降级）；无头测试不标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P102-mm-native`（从最新 `rewrite-v2` 拉出；依赖未合并时栈式 PR 并注明）；提交 `feat(r2-mm): add native plan guidance and degradation`；PR 标题 `[P102] MM 智能复制/原生计划引导与降级`；标签 `r2` `wave-4` `priority-p2` `module-architect` `mm`；里程碑 `R2 W4`。
- 正文：17+4 文件、智能复制/链接/样板/原生计划边界、单 owner、禁止数据、二次确认、降级决策树、无 NBT 写/无内部包/无右键证据、与 P100/P101/P103/P112 接缝、实机步骤与未实机项；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写 NBT、不调 MM 内部类/网络包、不模拟右键、不在 RTS 相机下驱动输入；不把 MM 原生完成/计划/链接当 RTS 收据；不自动拆改/回滚/重放；不双 owner/双扣料；无团队/服务端。
- 缺 `MmState`/`BuildPlan`/`BlockIdentity` 字段、P101 接口或与 C06 冲突→`BLOCKED`；不自行改契约。
- 回执：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；§9 命令与通过数；边界 1–8 证据；实机步骤与结果或未实机项；偏离/未解决；不声称实机通过。
