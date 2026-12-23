# P093 · 方块实体、机器配置与覆盖板捕获

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P093 · 方块实体、机器配置与覆盖板捕获（blueprint-capture） |
| 模块 / 源集 | `architect` / `rtsArchitect`（实现）；`src/test`、`src/minecraftTest`（测试） |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-G |
| 前置包 | P029（只读世界快照/区块加载）、P030（物品身份/排除清单）、P054（机器目录/真实型号/配置键）、P079（蓝图模型/锚点/BE 白名单/捕获规格）；契约 P006/C06、C02/C03 |
| 后继包 | P080（变换/锚点公式）、P081（差异/材料表）、P082（编解码/导出）、P083（蓝图库）、P112（捕获 UI） |
| 写集 | 新增 `src/rtsArchitect/java/com/gtnhrts/rts/architect/blueprint/capture/**` 与 §3 测试；共 15 文件 |
| 完成后仓库状态 | 可对真实机器/方块实体/覆盖板做只读捕获并产出 `Blueprint` + `BlueprintIssue` + 证据；隐私排除、BE 白名单、未知 missing、方向/锚点/限制生效；不改蓝图模型/编解码/库/放置/拆除 |
| 引用不重定义 | `Blueprint`/`BlueprintCell`/`BlueprintMeta`/`BlueprintAnchor`/`Pivot`/`BlueprintIssue`/`StructureRole`/`BlueprintLimits`/`Face`/`GridPos` 取 P006/C06；`ItemKey` 取 C02/P030；快照与目录取 P029/P054；不定义蓝图模型/变换/编解码/库类型 |

## 1. 目的与四层边界
- **做什么**：在 `architect.blueprint.capture` 对真实选区做只读捕获：方块身份/meta/属性、白名单 `beFields`、真实机器型号/朝向/配置与各面覆盖板、控制器锚点/结构角色；产出 P079 `Blueprint` + `BlueprintIssue` + 内部证据；未知方块保留 `missing`，隐私/危险字段排除。
- **不做什么**：不实现蓝图模型/锚点公式/变换（P079/P080）、差异/材料表（P081）、编解码与导出（P082）、蓝图库（P083）；不放置/拆除（P091/P092）；不写 NBT、不调 MM 内部包、不模拟右键、不读 MM 状态；不直接写世界/文件/库，不读库存/容器内容/能量/流体/私有网络/AE 存储/玩家数据/聊天；不写团队/服务端/网络；不改 API/build/CI/旧代码。
- **以什么形式**：`BlueprintCapture` 消费 `CaptureRequest`（维度、第一/二角、源名、限制）与 P029 只读快照、P054 机器目录，逐格映射为 P006/P079 类型；未知/危险/隐私由 `CapturePrivacyFilter` 与 `CaptureIssueCollector` 处理；不新增 API 字段、不重定义枚举/公式/错误码。
- **做到什么程度**：`compileRtsArchitectJava` 与 `r2Test` 通过；边界表 9 条逐条有测试；`CaptureTest` 在 MC 兼容环境捕获真实机器/覆盖板；隐私零泄漏；BE 仅白名单；未知方块 `011` 且不当空气；方向/锚点不猜；未加载 `016`、超限 `007`、反向选区与正向同结果。

## 2. 上下文包与接缝
| 接缝 | 本包提供/约束 | 对方职责（不得另写同名类型） |
|---|---|---|
| P079 | 按 P079 捕获规格填 `Blueprint`/`BlueprintCell`/`BlueprintAnchor`/`BlueprintMeta` 与键名；不新增键/枚举 | 蓝图模型、结构角色、锚点/pivot、BE 白名单与捕获规格；不在此实现公式 |
| P029 / P030 | 只经只读快照读方块/实体/加载状态；物品身份仅用于排除 | 世界快照/revision/区块加载；物品/容器/能量/网络的只读边界；P093 不直接读 World |
| P054 | 用目录识别真实机器 `machineId`/型号/tier/配置与方向 | 机器目录、配置键、覆盖板/朝向定义；未知即回 `014`，不猜 |
| P080 / P081 | 捕获原样世界方向与各面覆盖板；不预旋转、不算材料 | 变换 `T`、阵列、差异/材料表；材料只由内容推导 |
| P082 / P083 | 只产出内存 `Blueprint`；不写文件/库/原文件 | 编解码、导出、持久化、蓝图库；原文件与现有库不覆盖 |
| P112 | 提供只读结果/证据/清单 | 捕获选区与结果 UI；不直接写蓝图或世界 |

## 3. 写集（精确，逐文件）
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/blueprint/capture/{package-info,BlueprintCapture,CaptureRequest,CaptureResult,CaptureIssueCollector,BlockEntityCapture,MachineConfigCapture,CoverCapture,MachineCatalogLookup,CaptureOrientationResolver,CaptureAnchorResolver,CapturePrivacyFilter}.java
src/test/java/com/gtnhrts/rts/architect/blueprint/capture/{CapturePrivacyTest,CaptureAnchorTest}.java
src/minecraftTest/java/com/gtnhrts/rts/architect/blueprint/capture/CaptureTest.java
```
- 共 15 个文件（12 实现 + 3 测试）；禁止修改：`build.gradle.kts`、`src/rtsApi/**`、`src/rtsCore/**`、`src/rtsArchCore/**`、P079/P080/P081/P082/P083/P029/P030/P054 文件、旧 `com.gtnhrts.building.*` 与旧测试、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 契约与类型
- 输入：`CaptureRequest`（内部：`dimension`、`firstCorner`/`secondCorner`、`sourceName`、`BlueprintLimits`）；`BlueprintLimits`（`maxBytes`/`maxCells`/`maxDimension`/`maxNbtDepth`）；P029 只读快照（`revision`/`chunkLoaded`/方块与 BE 只读视图）；P054 机器目录；`ItemKey` 仅用于排除判断。
- 输出：`CaptureResult`（内部：`Blueprint`、`CaptureEvidence`、`failureCode`；失败时无部分蓝图）；`Blueprint` 的 `cells`/`anchor`/`meta`/`issues` 用 P006 冻结字段；`BlueprintMeta.sourceName` 仅文件/区域名，`missingCount` 为未知/缺项数；`CaptureEvidence` 只进诊断，含 revision、计数、码与选区，不进 `Blueprint`/导出、不含玩家数据/容器值。
- 捕获内容：`BlueprintCell` 的 `blockId`/`meta`/`props`、`config`（真实机器配置/方向/覆盖板按键名）、`beFields`（白名单）、`roles`（P079/P054 结构角色）；控制器/锚点用 `BlueprintAnchor(pivot, controllerCell)`；`Pivot`/`Face`/`GridPos` 取 P006。
- 错误码：锚点越界 `001`；方向/属性不支持 `002`；边界无效 `006`；超限 `007`；未知方块 `011`（保留 `missing`）；机器/控制器/覆盖板/未知 BE 字段不可读或不支持 `014`；未加载 `016`；捕获不新增 `RTS-BLD-*` 码、不改码义。
- 常量：`MAX_CELLS=262144`、`MAX_DIM=512` 在捕获侧校验；`MAX_BYTES`/`MAX_NBT_DEPTH` 由 P082 编解码校验；不重定义常量，不写 NBT；`R2_BLUEPRINT_FORMAT_VERSION=1` 属 P082 导出。

## 5. 实现规格
1. **选区与一致快照**：`first` 保留、`second` 为对角；`A=min`、`B=max`、`size=B−A+1`，局部 `p=world−A`，中间量用 `long`；正向/反向得到同一 `Bounds`/`Blueprint`/锚点。校验维度一致、选区在界内（`006`）、尺寸/格数不超 `MAX_DIM`/`MAX_CELLS`（`007` 整体拒绝、不截断）；任一选中区块未加载→`016`，不把缺块当空气、不静默跳过；全选区固定在同一 P029 revision 读取，捕获中 revision 变化则中止并在新 revision 重取，不混合修订；不强制加载区块、不写世界。
3. **方块/未知**：逐格读 `blockId`/`meta`/`props`；未知或不支持方块保留原始 `blockId` 于 cell 并记 `011`、`missingCount++`，绝不当空气；已知方块才映射 P079 角色/属性。
4. **BE 白名单**：`beFields` 只填 P079 白名单键；白名单外不读取/不转储；未知或危险字段丢弃并记 `BlueprintIssue`（`014`，`detail` 只写字段名与原因、不含值）；隐私字段按排除清单丢弃，只在证据记数量，不记值。
5. **机器/方向/配置**：经 P054 目录识别真实 `machineId`/型号/tier 与配置键；方向只从真实方块 facing/属性映射到 `Face`，读不到或不在 6 面→`002`，绝不默认 NORTH；目录不认识/控制器不可读→保留原始方块并记 `014`，不猜机型/不写默认配置。
6. **覆盖板**：按真实面逐个读取 coverId/tier/配置并记入 `config`（键名取 P079 捕获规格）；支持的面/覆盖板才记录，不支持或不可读→丢弃该字段并记 `014`；不读覆盖板/机器容器/网络；捕获的是世界朝向，旋转/镜像由 P080 的 `T` 统一施加，不预旋转。
7. **锚点/角色**：从真实结构/P054 取控制器格与 `pivot`，填 `BlueprintAnchor`；控制器不在选区或不可读→`014`，不发明锚点；无控制器时按 P079 默认 `P=A`；不出现“点击格=控制器格”。角色仅由目录/结构得出，不猜。
8. **隐私/源名**：不读取或输出库存/物品/流体/能量/私有网络/AE 存储/玩家数据/聊天/世界坐标；`cells` 只含局部坐标；`sourceName` 清洗为文件/区域名，不含玩家名/坐标；issue/证据不含上述值；不信任任何文件自带材料表（捕获不产生材料表）。
9. **确定性与输出**：格/问题按局部坐标确定性排序；同一 revision+选区产出同一 `Blueprint`；不写文件/不写 NBT/不出版本化编码；导出/入库由 P082/P083 负责且不覆盖原件；失败（`006/007/016`）不返回部分蓝图。

## 6. 算法预置
1. **流水线**：选区归一 → 前置门（维度/界限/限制/区块）→ 固定 revision 快照 → 逐格方块与 BE 白名单 → 机器目录/方向/配置/覆盖板 → 角色与锚点 → 隐私过滤与问题归并 → `BlueprintMeta`（含 `missingCount`）→ `CaptureResult`。
2. **选区归一**：`first`/`second` 保留；`A`/`B` 逐轴归一；反向与正向产出同一局部坐标与锚点；证据保留原始第一角仅作诊断。
3. **白名单判定**：P079 白名单为唯一 allow-list；命中才读值并写入 `beFields`/`config`；未命中分三类——隐私类静默丢弃并只计数；未知/危险类丢弃并记 `014`（只字段名）；不支持的机器/覆盖板记 `014` 并保留原始方块。
4. **方向/配置**：真实 facing→`Face` 用 P054/P079 固定映射；无默认值、无推断；配置键值逐项校验白名单与类型，失败即丢弃+`014`；覆盖板按面记录，不合并/不猜测缺失面。
5. **锚点与限制**：控制器真实位置相对 `A` 得 `controllerCell`，`pivot` 按 P079；控制器不可读/不在选区→`014` 且不产出猜测锚点；正反选区同锚点；不写世界坐标到 `Blueprint`。`MAX_CELLS`/`MAX_DIM` 于捕获前校验，越限 `007` 且不截断；未加载 `016`、边界 `006`、锚点越界 `001` 均整体失败并附证据；`MAX_BYTES`/`MAX_NBT_DEPTH` 留给 P082；不产生部分蓝图、不写临时文件。

## 7. 边界表（9 条）
| # | 边界输入 | 必须结果 | 测试 |
|---|---|---|---|
| 1 | 真实机器（EBF/Railcraft 焦炉/带覆盖板） | 真实 blockId/meta/方向/机型号/tier/配置/各面覆盖板；原样世界朝向交 P080 变换，不猜 | `CaptureTest` |
| 2–3 | 方向读不到/不在 6 面；机器目录不认识/控制器不可读 | `002`/`014` issue；保留原始方块，不猜朝向/机型、不写默认配置、不默认北 | `CaptureTest` |
| 4 | 覆盖板各面/不同 tier/配置/不支持覆盖板 | 按面记录 coverId/tier/配置；不支持→丢弃+`014`；不读容器/网络 | `CaptureTest` |
| 5 | 锚点/控制器/结构角色 | `controllerCell`/`pivot` 来自真实位置；反向选区同锚点；不“点击=控制器” | `CaptureAnchorTest` |
| 6 | 隐私：库存/能量/流体/网络/AE/玩家数据/坐标/聊天 | 零泄漏；不读取/不转储/不写 NBT；证据不含值 | `CapturePrivacyTest` |
| 7 | BE 白名单/未知/危险字段 | 仅白名单入 `beFields`；未知/危险丢弃+`014` 仅字段名；不整份 NBT 转储 | `CapturePrivacyTest` |
| 8 | 未知方块/未加载区块/超限 | 未知保留 `missing`+`011` 不当空气；`016` 不跳过；`007` 整体拒绝不截断 | `CaptureTest` |
| 9 | 反向选区/原文件与库/材料 | 第一角保留证据；正反同 `Blueprint`/`Bounds`/锚点；不改世界/原文件/现有库；不含文件自带材料表 | `CaptureAnchorTest` |

## 8. 施工步骤
1. 建 `capture` 包骨架与内部值对象（`CaptureRequest`/`CaptureResult`/`CaptureEvidence`/`CaptureIssueCollector`）；只依赖 P006/P079 类型与 P029/P030/P054 只读接口，不写 NBT/不直接 World。
2. 实现 `BlockEntityCapture`、`CoverCapture`、`MachineConfigCapture`、`CapturePrivacyFilter`、`MachineCatalogLookup`、`CaptureOrientationResolver`、`CaptureAnchorResolver`：白名单、隐私排除、未知/危险问题、机器配置与各面覆盖板、P054 目录识别、真实方向→`Face`、控制器/pivot/角色；不猜、不读容器/网络，未知/方向问题走 `014`/`002`。
4. 实现 `BlueprintCapture` 流水线：选区归一、限制/区块/revision 门、逐格映射、确定性与失败整体拒绝；不预旋转、不算材料、不写文件。
5. 写测试：`CapturePrivacyTest`/`CaptureAnchorTest` 用假快照验证白名单/排除/锚点/反向选区；`CaptureTest` 在 MC 兼容环境捕获真实机器；再在 `runClient`（GTNH 2.9.3 存档）复核 EBF、Railcraft 焦炉与覆盖板机器，记录版本、存档、步骤与结果。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.blueprint.*" --console=plain
```
- 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档），CI 用 ASCII 路径；期望两条 `BUILD SUCCESSFUL`，`CaptureTest` 与 `capture.*` 用例全过；实机复核用 `.\gradlew.bat runClient --console=plain` 并记录版本、存档、步骤与结果；无头测试不得标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P093-blueprint-capture`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-architect): capture block entities, machine configs and covers`；PR 标题 `[P093] 方块实体、机器配置与覆盖板捕获`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文：15 个新文件、对应 C06 §4.1 与边界 6–8 及 `001/002/006/007/011/014/016`，证据为真实机器/方向/覆盖板/锚点捕获、隐私零泄漏、未知 `missing`、无 NBT/世界/文件写、无 API/构建/CI/旧代码改动；不合并、不 force push；缺 API/契约→回执 `BLOCKED`，不改契约或包外文件。

## 11. 红线与回执
- 红线：只写 §3 文件；不改 `src/rtsApi/**`、`rtsCore`、`rtsArchCore`、构建/CI/旧代码/其它 docs；不写蓝图模型/变换/编解码/库/放置/拆除/布线/MM；不写 NBT、不调 MM 内部包、不模拟右键、不读容器/库存/能量/流体/网络/AE/玩家数据；不猜未知方块/机型/方向，不把缺块当空气，不信任材料表，不覆盖原文件/现有库；不写悬置项、不做备选取舍、不估算排期。
- 回执（按 04 §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 15 文件；命令与通过数；实机记录；偏离与缺口；未解决项与后继（P080 变换、P081 差异/材料、P082 编解码、P083 库、P112 UI）；缺 API/契约时停在 `BLOCKED`，不自行造类型。
