# 种植区 v1 设计（2026-12-23 定稿）

> **用户口径**：种植区**直接在页面（autobuild-web）上配置**，**一个区一个作物**；
> **不允许使用骨粉**（也不施肥、不催熟）；**是否补光、是否锄地由作物性质决定**；光照默认用**火把**。
> **种植 ≠ 杂交**：种植区只做「单作物：播种 → 自然成熟 → 收割 → 补种」；
> 杂交 / 突变 / 提属性是另一套功能（`CropsNhAutoController`、`crops_preview_mutation`），不进种植区。
> 约束沿用：不加游戏内 UI，操作走外部页面 → 本地 HTTP API；持久化进 SQLite。

## 1. 数据模型（SQLite，schema 升到 v8）

新表 `farm_zones`（一个区一行）：

| 列 | 说明 |
|---|---|
| `id` | TEXT PK（uuid） |
| `world_key`, `dim` | 同其它表 |
| `name` | 显示名 |
| `min_x`, `max_x`, `min_z`, `max_z` | 矩形（同现有 `CropsFarmZone`） |
| `crop_y` | 作物架/玩家脚所在的 Y（土壤在 y-1，底块层 y-2） |
| `crop_id` | **单个** CropsNH 作物 id。唯一；保存时校验存在 |
| `enabled` | 0/1（暂停） |
| `status` | DRAFT / BUILDING / READY / PAUSED / BROKEN |
| `order_id` | 建田工单 id（可空） |
| `light_mode`, `hoe_mode` | 默认 `AUTO`：由作物性质算；也可人工强制 `ON/OFF`（覆盖 AUTO，页面显示） |
| `created_at`, `updated_at` | |

不存的派生值（每次查询用 `CropsNhRegistryBridge` 现场算）：
`soilSpec = getSoilSpecForCrop(cropId)` → `needsHoe`、`soilBlock`；
`lightRange = getLightRangeForCrop(cropId)` → `{min,max}`（默认 `{0,15}` = 不限）；
`subSoils = getRequiredSubSoilsForCrop(cropId)`（有要求的要在 y-2 放指定底块）。

**迁移**：现有 `CropsFarmZoneStore`（`config/gtnhrts/crops_zones/<world>.properties`）首次加载时把已存在的区
导入 `farm_zones`（旧种田数据不丢）。旧 `CropsUiApi` 不再扩，页面以外不动。

## 2. 页面（autobuild-web 新「种植区」tab）

- **列表**：名称 / 范围（x1..x2, z1..z2, y）/ 作物（icon + 名）/ **光照范围** / **锄地?** / 状态 / 操作。
- **新建 / 编辑**：
  - 名称、坐标（数值输入，或在「地图」tab 拖矩形带过来）、crop_y。
  - **作物选择器：单选**。搜索框复用 `autobuild_items` 的 NEI 全表（图标用 `autobuild_item_icon`），
    选一个后显示「作物性质卡片」：
    - 土壤：`耕地（需要锄地）` / `泥土（不锄）` / `自定义：灵魂沙…`
    - 光照：`0–15 不限` / `需要光照 9–15 → 要补光` / `≤ 7（要遮光）`
    - 底块需求（若有）：`y-2 需要 …`
  - 固定提示：**不使用骨粉 / 肥料 / 催熟**。
- **按钮**：保存 / 预览 / 建田 / 暂停·继续 / 删除。
- **地图 tab**：把种植区画成矩形（颜色按状态），标作物名/图标；点矩形 = 选中该区。
- 保存 → 重新预览（zones 数据变了自动刷）。

## 3. 工具（`AutoBuildTools` 新增 `autobuild_farm_*`，走同一套 HTTP API）

| 工具 | 作用 |
|---|---|
| `autobuild_farm_zones` | 列表（带派生属性、状态），只读 |
| `autobuild_farm_zone_save` | 新建/改：`{id?, name, x1,z1,x2,z2, cropY, cropId, lightMode?, hoeMode?}`；校验作物存在、≥3×3、y 范围；写 SQLite，返回派生属性 |
| `autobuild_farm_zone_delete` | 删区（不拆世界方块） |
| `autobuild_farm_plan` | 预览：布局格数（水坑/土/作物格）、**是否锄地 / 是否补光**及理由、材料清单、警告；不改世界 |
| `autobuild_farm_build` | 建田（见 §5），派发任务 |
| `autobuild_farm_control` | `pause/resume/disable`（长驻阶段用） |

## 4. 作物性质 → 决策（核心规则）

全部读现成的 `CropsNhRegistryBridge`，不在页面/代码里手写作物表。
CropsNH 的 growth requirement 只有 `MinLightLevelGrowthRequirement` / `MaxLightLevelGrowthRequirement` /
`MachineOnlyGrowthRequirement` / `SubSoilRequirement` 这几种——**没有 water requirement**。

### 4.1 锄地与土壤
```java
SoilSpec s = CropsNhRegistryBridge.getSoilSpecForCrop(cropId);
if (s.needsHoe)            → 规划 HOE_SOIL（锄成耕地）
else if (s.isDirtBased())  → DIRT，不锄
else                       → CUSTOM(s.soilBlock)（例：地狱疣 → 灵魂沙）
```
- `needsHoe == false` 时规划器**绝不能**生成 `HOE_SOIL` 步骤。
- 有 `getRequiredSubSoilsForCrop` 的 → 在 y-2 逐格放对应底块（不在区外动方块）。

### 4.2 光照（补光 / 遮光 / 不管）——光源用火把
```java
int[] r = getLightRangeForCrop(cropId);   // [min,max]，默认 {0,15}
```
- `min<=0 && max>=15`：**不限光照** → 不加灯、不遮光。
- `min>0`：**需要照明** → 按 range 在区内**插火把**（默认光源 `minecraft:torch`，设置项可改 glowstone 等）。
  火把 blockLight 中心 14、每格 -1；按 `getLightRangeForCrop` 的 [min,max] 模拟算放哪，
  直到每个作物格 `blockLight ∈ [min,max]`；每格用 `CropBed.lightProblem(...)` 同一判定复核，预览显示每格预计光照。
- `max<15`：**需要遮光**（盖顶/围挡挡住天空光）→ 规划遮光步骤，不放火把。
- 若某作物 `min > 14`（火把够不到）→ 换更强光源（glowstone 等），规划器提示。
- 光照不足/过头时的修复步骤：`PLACE_LIGHT` / `PLACE_COVER`（新 StepType，写进建田计划）。
- `lightMode=AUTO` 是上面这套；`ON/OFF` 是人工强制覆盖（页面显示）。

### 4.3 水（水坑 / 湿润）
- **水坑是布局的一部分**：已有 `CropsFarmBuilderPlanner.computeLayout(zone)` 算 `waterPits`（每个耕地格到水坑
  Chebyshev ≤4）；BOM 有 `waterBucketsNeeded`，步骤有 `DIG_WATER_PIT / POUR_WATER / CAP_WATER_PIT`。直接复用。
- CropsNH 作物架的 `waterStorage`（ExU 浇水壶、工业农场加的水）是**生长速度加成**，不是必需；v1 不去加。
- **原版甘蔗方块**（必须邻水）不是 CropsNH 作物卡，v1 不管；要的话得单独做「原版作物」分支。

### 4.4 禁止骨粉
- 新种植区流程里**没有**施肥/催熟步骤，也不把骨粉/堆肥/肥料算进材料清单。
- 不调用 `CropCare`（它会给作物架施肥）与 `CropsNhAutoController` 的施肥分支。
- 生长只等 `成熟 watcher`（自然生长）；这作为不变量用测试卡住：
  `BuildStep`/材料清单里出现任何 fertilizer 物品 → 测试失败。

## 5. 建田流程（复用 CropsFarmBuilderPlanner）

- 复用 `CropsFarmBuilderPlanner` 的 `BlockInspector` + `computeLayout(zone)`：
  waterPits / farmlandSoilPositions / 作物格（所有作物格种同一个 `cropId`）。
  **只用普通种植格**：不生成亲本/交叉位，不跑 CropsNH 的杂交、突变、提属性逻辑。
- 步骤：清障 → 水坑/倒水 → 铺土 → **需要才锄地** → 放作物架 → 播种 → **按性质补光/遮光**。
- 材料清单 BOM：泥土、水桶、作物架、种子、锄（工具不消耗）、火把…
- 已有 `CropsFarmBuilderAction` 是游戏内自动建田（吃肥料）；新流程只取 planner 的布局/步骤，不套它的施肥部分。
- 仍然守「只动种植区边界内的方块」。

## 6. 长驻（后续：FARM 工作流）

- WorkOrder `template=farm`、`params{zoneId, cropId}`：节点 = 成熟 watcher → HARVEST → 补种（replant）。
- 没有产物、没有 DONE（v1.5），只能暂停/取消；区被拆 → BROKEN(`NO_TARGET`)。
- 不施肥：新 executor 只有 HARVEST / PLANT / REPLANT。

## 7. 分阶段

1. **v1a（先做）**：`farm_zones` 表 + `autobuild_farm_zones/zone_save/zone_delete/farm_plan` 工具 + 页面「种植区」tab 的列表/表单/预览 + 地图矩形。
   （能存区、能看作物性质与决策理由，不动世界。）
2. **v1b**：`autobuild_farm_build`：按 §4/§5 建田（含锄地/光照决策），进度回报。
3. **v1c**：长驻 FARM：成熟 watcher → 收割 → 补种。

## 8. 作物核对样例（读 CropsNH 2.0.143 代码）

| 作物 | 土壤 (`getSoilTypes`) | 锄地 | 光照 (`getLightRangeForCrop`) | 补光/遮光 |
|---|---|---|---|---|
| **小麦** `CropWheat`（继承 `CropFood`） | 默认 `CropsNHSoilTypes.farmland` → `SoilSpec.FARMLAND` | **要锄地** | `CropFood` 构造里 `addGrowthRequirement(new MinLightLevelGrowthRequirement(9))` → **{9,15}** | **火把补光**（≥9），不遮光；另有水坑保湿 |
| **地狱疣** `CropNetherwart` | `CropsNHSoilTypes.soulsand` → 灵魂沙（`SoilSpec.custom`） | **不锄地** | 没有 Min/Max 光照要求 → 默认 **{0,15}** | 不补光、不遮光（只 addLikedBiomes(NETHER) 群系偏好，非硬条件） |
| **甘蔗** `CropSugarCane` | `CropsNHSoilTypes.sugarcane` = `sand ∪ dirtGrass` | **不锄地**（沙/泥土/草，不是耕地） | 无光照要求 → {0,15} | 不补光、不遮光；CropsNH 无 water requirement |

- 小麦种植区 = 耕地 + 水坑 + 锄地 + 火把补光 + 播种。
- 地狱疣 = 灵魂沙 + 作物架 + 播种（不锄地、不点灯、不遮光）。
- 甘蔗 = 沙/泥土 + 作物架 + 播种（不锄地、不点灯、不遮光，不需邻水）。

## 9. 待定 / 风险
- 遮光的具体做法（盖顶高度）。
- 室外自然光够不够（`blockLight` 判定 vs 露天直射）——按现有 `CropBed.lightProblem` 的 blockLight 判定。
- 旧 `CropsNhAutoController` 与新流程并存：新流程不调用它；旧 UI 的施肥设定对种植区无效。
