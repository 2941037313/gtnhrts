# P122 · 育种规划、扩种、杂交、提属性、批量

| 字段 | 值 |
|---|---|
| 包 ID | P122 |
| 名称 | 育种规划、扩种、杂交、提属性、批量 |
| 模块 | 可选 `crops` |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-C |
| 顺序 | 见 `03` |
| 前置包 | P004、P050、P057、P121 |
| 后继影响 | P123、P124、P144 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/crops/plan/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/plan/**`；lang `crops.plan.lang` |
| 完成后仓库状态 | 可按目标作物/模式生成可解释的亲本/田地/轮次/材料计划；不承诺随机结果；不自动开始；与 P121 农田模型/P124 驱动对接 |

## 1. 目的与四层边界

**做什么**：为 CropsNH 模式（获取新品种、杂交并提属性、仅提属性、批量繁殖）生成纯计划：目标物种/属性、已有亲本/植株/种子、田地数/优先级、每轮配亲本/扩种/等待、缺亲本/缺田/缺材料、最大轮次/不确定提示、批量目标数量。**不做什么**：不直接种植/收获（P123）、不驱动任务（P124）、不读实时世界（用 P121 快照）、不把种子库历史当库存、不保证随机突变/属性/掉落、不承诺固定轮次、不自行开始。

**以什么形式**：纯 Java 规划器（`autocore` 无 MC；放 `rtsAddons/.../crops/plan` 但不得 import MC）；输入 `CropGoal/CropStock/CropFieldModel/CropPolicy`；输出 `BreedingPlan` + `CropPlanDiagnostic` + 每轮步骤；计划不产生预留/世界副作用；与 P121 的数据类型。

**做到什么程度**：4 种模式语义与 P147 场景一致；亲本/种子/植株/田/材料/轮次/不确定说明清楚；缺亲本/缺田/缺种子有诊断；同一输入/策略稳定输出；不预测随机；不把“概率高”写成保证；“需要扩种”先列扩种轮；批量按目标总数/亲本保留；不可行时给出缺什么/为什么。

## 2. 上下文与接口

- `02` §11、`C04`（计划/预算/诊断概念）、`C09`（数据）、`P121`（CropSpecies/FieldModel/SeedKey/PlantState）、`P123`（执行所需步骤）、`P124`（driver 调用）、`P120`（种子工具不参与）。
- 类型（本包/ `rtsApi`? 跨 P123/P124/P119 使用；放 `src/rtsApi/.../api/crops/**` 由 P121 或本包定义；若 P121 已定义则复用。P122 若需新增共享类型，放 `api.crops` 并注明；不得与 P121 冲突）。
- 输入：`CropGoal(target, mode, count, stats)`, `CropStock(seeds/plants/parents by species/stat)`, `FieldModel`（P121）, `CropPolicy(maxRounds, keepLastParents, allowExpansion, fieldPriority, mutationUncertainty)`, `CropPlanRequest`。
- 输出：`BreedingPlan(goal, status, rounds, steps, missing, uncertainties, diagnostics, budget)`，`Round`（parents/pairs, field, action, expected-not-guaranteed, seeds/plants, wait）.
- 不使用种子工具（P120）预测；不依赖世界种子。

## 3. 规划规则（写死）

- **模式**：`ACQUIRE_NEW`（缺目标种：先补亲本/扩种，再按突变/杂交路线；收到目标即停）；`CROSS_AND_RAISE`（已有原种/植株：先杂交得目标，再提属性）；`RAISE_ONLY`（只提目标已有种）；`BATCH`（按目标总数繁殖/保留亲本）。
- **亲本/种源**：优先已有目标物种/属性合格植株；其次种子；最后才扩种；同一袋种子不能同时给两块田；保留最后种源（`keepLastParents`）；亲本不足先扩种/等成熟。
- **田地**：按 P121 的可用田/优先级/7×7/多田；一块田可用两株亲本；多田并行时按字段/优先级分配；不超田容量；不拆合法亲本组合。
- **轮次**：每轮明确父母本/田/操作/等待/可能产出（`expected` 不保证）；突变/属性/种子掉落按“未验证/随机”标注；不把概率当确定；达到 `maxRounds` 报 `UNCERTAIN/STOP`；可要求玩家扩田/换策略，不自行改目标。
- **批量**：目标总数含现有种子/植株/库存？只对可计数目标（种子/植株）计算；目标为“属性达标”用属性阈值/亲本组合；不把历史种子库当库存。
- **缺口**：缺亲本/缺种/缺田/缺材料/缺关键方块（土/水/光）→ 计划状态 `BLOCKED` 与 `missing`；不是缺料就乱做；扩种可行则先扩种。
- **随机/不确定性**：`MUTATION_UNCERTAIN`, `STAT_UNCERTAIN`, `DROP_UNCERTAIN`, `PARENT_LOSS_RISK`；计划必须说明为什么仍需试；不保证次数；失败后由 P124 重规划。
- **预算/稳定**：`maxRounds`、`maxNodes`、`maxFields`；同输入同计划（按物种/田/ID 稳定排序）；无墙钟/随机影响。
- **不自动开工**：计划只读；由 P124 在玩家确认后执行。

## 4. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 缺目标种且无亲本 | 先扩种/补种计划；不可行报缺；不空造 |
| 2 | 只有一袋亲本、两田 | 先扩种；不把同一袋分两田 |
| 3 | 所需亲本同时用于两块田 | 按优先级/轮次串行或扩种；不重复占 |
| 4 | 亲本属性不足 | 提属性/杂交计划；不直接批量 |
| 5 | 突变不确定 | 标不确定；不承诺轮次/结果 |
| 6 | 叶/果掉落/抗性/铲耐久 | 标风险；不假设必掉 |
| 7 | 田不足/土壤/水/光不符 | 计划阻塞/先建田；不忽略条件 |
| 8 | 批量目标含历史种子库 | 历史不计库存；只计可访问种子/植株 |
| 9 | 随机失败/无进展 | 重规划/降低目标/报不确定；不无限循环 |
| 10 | 目标为属性阈值 | 属性计算按 P121 规则；不靠名称猜 |
| 11 | 多田优先级冲突 | 明确顺序；不并行抢同一亲本 |
| 12 | 计划超预算 | 部分/未算完；不当作无解/不执行 |

## 5. 验证与交付

- 纯测试：4 模式、缺亲本/扩种/多田/保留种源/批量/属性/预算/稳定排序/随机不确定；不依赖 MC/世界。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.crops.plan.*" --console=plain
```
- 实机：用测试存档田/亲本/作物；记录实际 vs 计划不确定性；不把未实机写成保证。
- GitHub 交付：分支 `pkg/P122-crop-planner`；PR `[P122] 育种规划`；标签 `r2` `wave-6` `priority-p2` `module-addons`；不改 API/build/CI/旧代码；不写团队/服务端；不承诺随机；缺 P121 类型写 BLOCKED。回执：模式/边界/测试/未实机项、随机不确定性声明。
