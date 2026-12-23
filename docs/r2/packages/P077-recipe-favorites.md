# P077 · 收藏、常用方案、手选与导入导出

| 字段 | 值 |
|---|---|
| 包 ID | P077 |
| 名称 | 收藏、常用方案、手选与导入导出 |
| 模块 | `rtsAutoCore` + `rtsAutomation` |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-L |
| 顺序 | 见 `03` |
| 前置包 | P009、P050、P056 |
| 后继影响 | P064、P110、P144、P148 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/favorite/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/favorite/**`；测试；lang `automation.favorite.lang` |
| 完成后仓库状态 | 收藏/常用方案/手选可保存/匹配/导入导出；版本化/兼容报告；不自动开工；不把个人数据带进别人基地；旧收藏可迁移（P144） |

## 1. 目的与四层边界

**做什么**：管理“我的常用方案/收藏/手选/固定路线”：目标物品/流体、工艺特征（RecipeId/机器/替代/条件/概率/布局）、手选分支；多选导出为文件；导入逐条兼容报告（完全匹配/名称变化/唯一等价/字段变化/缺模组/多候选/格式过新/损坏/同名）；不自动启用/开工；旧收藏经 P144 导入；UI 只读/命令。

**不做什么**：不写 AE2 样板；不改配方；不自动把收藏应用到运行中订单（仅显式选择/策略）；不导入机器坐标/账号/网络身份/存档私有数据；不把收藏当库存；不覆盖同名不同内容；不引入第三方库；不写团队/服务端。

**以什么形式**：`FavoriteEntry`（id/name/target/recipe/selection/checksum/formatVersion/tags）；`FavoriteStore`（DataStore scope/global+player）；`FavoriteMatcher`（按 RecipeId/特征/等价唯一/多候选）；`FavoriteExport/Import`（JSON/R2 自有格式，版本/校验）；`FavoriteImportReport`（逐条状态/差异/候选/可操作）；`FavoritePolicy`（手选/常用优先，仅作用于规划策略）；UI 经 P110/P064；不直接开工。

**做到什么程度**：收藏/常用/手选保存与匹配稳定；导出多选；导入逐条报告/差异/修复；完全匹配批量导入；缺模组/多候选/损坏/过新不覆盖现有；同名不同内容保留双方；导入只增收藏不自动开工；旧数据 P144；不泄隐私；版本/校验/大小；UI 只读/命令。

## 2. 上下文与接口

- `C04`（Recipe/RecipeId/PlanPolicy pins）、`C02`（资源键）、`C07`（UI/搜索）、`C09`（数据/格式/导入/隐私）、`09` ADR-16；`P050` 配方、`P056` 方向、`P064` 计划策略、`P110` UI、`P144` 迁移、`P009` 存储。
- 类型：`FavoriteEntry(id, name, targetKey, RecipeId, RecipeSelectionSnapshot, selectionMode, tags, formatVersion, checksum, ownerScope)`；`FavoriteList`；`FavoriteImportFormat`（R2 JSON；可选旧格式）；`FavoriteImportItem(sourceIndex,name,matchStatus,diff,resolvedRecipe,actions)`；`FavoriteImportReport(accepted,rebound,needsRepair,skipped,rejected,diffs)`。
- 匹配：按 RecipeId + 配方特征（输入/输出/机器/条件/量子/概率/布局）首选；名称变化不影响；RecipeId 变更但唯一等价可重绑（需确认）；多候选/缺模组/字段变化 → 待修复/逐字段差异；不按产物名猜；不自动选。
- 导出：选多条；带 formatVersion、目标、工艺特征、手选分支、替代、校验；**不含**机器坐标、玩家/账号、服务器地址、网络身份、蓝图/库存/任务私有数据；导出前预览；大小上限；文件写用户选定路径（显式）；不自动上传。
- 导入：读取/版本/校验/上限；逐条报告；完全匹配批量；唯一等价需确认；字段变化按行改选；缺模组/删除/多候选保留待修复；格式过新/损坏/超限不覆盖现有；同名不同内容都保留（追加序号）；完全相同去重；导入完成只增收藏/不自动开工；可回退上一版收藏（P009 备份）。
- 手选/常用：`pins`/偏好只影响规划（C04 `PlanPolicy`）；不改变库存/权限/安全；运行中订单不自动改选（新订单/显式重算）；与 P064 策略合并；冲突/优先级明确。
- 旧收藏：P144 导入旧格式；本包提供新格式匹配/修复；旧 ID 不直接启用。
- 数据：global/player scope；不跨玩家/服务器泄漏；导入来源/所有者标记；备份/回退；删除单条/恢复。
- 测试：匹配/差异/同名/缺模组/多候选/格式过新/损坏/大小/去重/隐私/不自动开工；实机：UI/导入导出；未实机标注。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 完全匹配 | 批量导入；不覆盖同名不同内容 |
| 2 | 只改显示名 | 直接匹配；不改配方 |
| 3 | RecipeId 变更/唯一等价 | 报新旧；需确认重绑；不自动选 |
| 4 | 字段变化（机器/概率/布局） | 逐字段差异；按行改选；其他照常 |
| 5 | 缺模组/配方删除/多候选 | 保留待修复；不猜；不启用 |
| 6 | 格式过新/损坏/超限 | 拒绝/保留原件；不覆盖现有；报告 |
| 7 | 同名不同内容 | 双方保留；自动序号 |
| 8 | 完全相同 | 去重；不重复 |
| 9 | 导入完成 | 只增收藏；不自动开工/不改运行中订单 |
| 10 | 导出/导入隐私 | 无坐标/账号/地址/网络/私有；跨基地不带 |
| 11 | 多选/大文件 | 预览/上限/确认；不 OOM/不阻塞 |
| 12 | 回退 | 恢复上一版收藏；导入失败不破坏现有 |

## 4. 验证与交付

- 纯测试：匹配/差异/唯一等价/多候选/同名/去重/过新/损坏/上限/不自动开工/导出隐私；不依赖 MC。
- MC 测试：旧收藏导入（P144 fixtures）；UI 导入/导出；实机：真实配方/缺模组；记录版本/未实机。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.recipe.favorite.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.favorite.*" --console=plain
```
- GitHub 交付：分支 `pkg/P077-recipe-favorites`；PR `[P077] 收藏/常用/手选/导入导出`；标签 `r2` `wave-3` `priority-p1` `module-automation`；不改 API/build/CI/旧代码；不写 AE2 样板；不自动开工；不写团队/服务端；缺 API 写 BLOCKED。回执：匹配/导入报告/隐私/测试/未实机项。
