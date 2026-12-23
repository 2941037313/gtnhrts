# P081 · 蓝图差异、材料表、放置计划与占用

| 字段 | 值 |
|---|---|
| 包 ID | P081 |
| 名称 | 蓝图差异、材料表、放置计划与占用 |
| 模块 | `rtsArchCore` |
| 重要度 | P1 |
| 波次 / 并行组 | W4 / W4-B |
| 顺序 | 见 `03` |
| 前置包 | P004、P029、P079、P080 |
| 后继影响 | P086、P087、P089、P091、P147 |
| 写集 | `src/rtsArchCore/java/com/gtnhrts/rts/archcore/blueprint/diff/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/blueprint/diff/**`；lang `architect.diff.lang` |
| 完成后仓库状态 | 给定蓝图+现场快照+锚点/变换，可产出逐格差异（匹配/放置/替换/拆除/保留/受阻/配置不符）、材料表、占用与放置计划；纯 Java；不写世界 |

## 1. 目的与四层边界

**做什么**：比较目标蓝图（经 P080 变换/阵列）与现场快照（P029）：逐格状态（MATCH/KEEP/PLACE/REPLACE/REMOVE/CONFIG/BLOCK/UNKNOWN）、理由（已有/不同方块/机器配置/方向/库存设备/保护/占用/未加载）、材料需求（放置/替换/配置）、拆除清单、放置计划（按层/结构/依赖排序）、占用/保护交叉；输出不可变 `BlueprintDiff` + `MaterialBill` + `PlacementPlan` + `BuildProjection` 数据；不写世界/不执行。

**不做什么**：不捕获/导入/绘制（P082/P083/P093/P088）；不判断真实机器配置 NBT（用快照/配置摘要）；不执行放置/拆除（P091）；不做保护/占用最终裁决（P086 用其数据）；不凭显示名；不读未加载；不把未知当空气；不修改蓝图；不写团队/服务端。

**以什么形式**：纯 `BlueprintDiffer`：输入 `Blueprint`/`Transform`/`ArraySpec`/`WorldSiteView`/`ProtectionOracle`/`OccupancyView`/策略；输出逐格/汇总/材料/计划/诊断；`CellKey` 稳定排序；分块/预算；不依赖 MC。**做到什么程度**：旋转/镜像/阵列后逐格正确；已有同型号/同配置/方向正确=匹配；只差配置/方向=CONFIG/REPLACE；未知/未加载=UNKNOWN 不当空气；材料按放置/替换/拆除/配置分类；批量/分块；稳定排序；无副作用。

## 2. 差异语义（写死）

- **MATCH/KEEP**：目标格已是同方块+meta/状态+必要配置+方向；不放置/不消耗；可标记“保留”。
- **PLACE**：目标格为空气/可替换（草/雪等由策略）；需材料；来源可为库存/AE/生产。
- **REPLACE**：目标格为其它方块，且策略允许替换；记录旧方块/是否可回退（不承诺自动回退）；旧设备/库存/保护 → 不可替换（`BLOCKED`）或需确认。
- **REMOVE**：蓝图明确需要拆除/替换；进入拆除清单；受 P086/保护约束；不可撤回。
- **CONFIG**：方块同型号但方向/设置/覆盖板/仓室不符；只配置不改方块（若可安全配置）；配置失败→REPLACE/受阻；记录差异字段。
- **BLOCKED**：保护/占用/库存设备/被动线/不可替换/未授权/世界边界/跨维度；原因结构化；不静默跳过。
- **UNKNOWN**：未加载/不可读/未知模组方块/配置不可读；不是空气；不得自动放置/覆盖；需确认/重载。
- **材料**：按 `PLACE`/`REPLACE`/`CONFIG` 汇总；物品/流体/机器/仓室/线圈/工具/附件；不把已有 `MATCH` 计入；不把拆除产物当可用库存（除非明确回收策略/后续）；材料需求交 P089/P064/SupplyClaim。
- **占用/保护**：输入 `ProtectionOracle`/`OccupancyView`（P086/P047/P031）；每格可能多原因；默认拒绝越权；`UNKNOWN` 不放置。
- **放置计划**：按结构/层/依赖（基座→外壳→仓室→控制器/功能块→附件；控制器/朝向最后；需要支撑的先）；逐格动作/顺序号/依赖；分块/预算；不跨结构抢序；阵列按份/锚点。
- **稳定/预算**：`CellKey(dim,pos)` 排序；同输入相同计划；大蓝图分块/预算/取消；结果不可变；不依赖墙钟/随机。
- **输出**：`BlueprintDiff(cells, summary, materials, removals, unknown, blocked, budget)`；`MaterialBill(items, fluids, tools, total)`；`PlacementPlan(steps, anchor, array)`；`ProjectionState`（P087 用）；每格/每原因可追溯。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 已有同方块/方向/配置 | MATCH；不放置/不扣料 |
| 2 | 同方块不同方向/配置 | CONFIG/REPLACE；记录差异；不盲目拆 |
| 3 | 目标格为其它方块 | REPLACE 仅策略允许；否则 BLOCKED |
| 4 | 空气/可替换 | PLACE；材料计入 |
| 5 | 未加载/未知模组 | UNKNOWN；不当空气；不放置 |
| 6 | 保护/占用/库存设备 | BLOCKED；不自动拆/覆盖 |
| 7 | 旋转/镜像/阵列 | 逐格/锚点/控制器落点正确（P080） |
| 8 | 材料重复/已有 | 不重复计；已有不扣；不把拆产物当现货 |
| 9 | 依赖/层序 | 基座→结构→控制器/附件；不违反支撑 |
| 10 | 大蓝图/预算 | 分块/预算/取消；部分不当完整；不 OOM |
| 11 | 同输入/稳定 | 相同计划/排序；可复现 |
| 12 | 冲突/未知原因 | 结构化诊断；不静默；不猜测 |

## 4. 验证与交付

- 纯测试：匹配/替换/配置/受阻/未知/材料/依赖/旋转/阵列/大图/预算/稳定；不依赖 MC。
- 实机：蓝图 vs 现场（已有机器/方向/覆盖板/仓室/库存设备/未加载）；记录未实机。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.blueprint.diff.*" --console=plain
```
- GitHub 交付：分支 `pkg/P081-blueprint-diff`；PR `[P081] 蓝图差异与材料`；标签 `r2` `wave-4` `priority-p1` `module-architect`；不改 API/build/CI/旧代码；不写世界/不写团队/服务端；缺 API 写 BLOCKED。回执：差异状态/材料/计划/测试/未实机、与 P086/P091 边界。
