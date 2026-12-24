# P005 · API 配方、机器与规划 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `838a4f4`**（包分支 `ccb1a80`/`a632823`/`b7934e7`，2026-12-24 17:26 总控合入；17:39 独立 ASCII 镜像复核 `r2Check` BUILD SUCCESSFUL：92 PASSED / 0 FAILED = 纯测试 91 + r2Test 1）
- 分支 / worktree：`pkg/P005-api-recipe-plan` @ `.agents/worktrees/P005-api-recipe-plan`（从 `rewrite-v2` @ `ad63071` 独立拉出，不占共享 worktree）
- 提交：`ccb1a80 feat(r2-api): freeze recipe, machine and planning contracts`、`a632823 test(r2-api): cover recipe, machine and plan contracts`
- 最后更新：2026-12-24 17:24（Asia/Hong_Kong）
- 执行者：年糕（dsh-3）
- 前置：P002、P004 已合入基线 `ad63071`；另复用 P003 `api.world` 的 `WorldPos`/`Observation`/`TriState`。

## 已完成（实际写集）

- **生产 API 43 个文件**（40 个顶层 public 类型 + 3 个 `package-info.java`，无内部/匿名/合成 class）：
  - `src/rtsApi/java/com/gtnhrts/rts/api/recipe/`（13）：`recipe` 12 类型 + `package-info`。
  - `src/rtsApi/java/com/gtnhrts/rts/api/machine/`（11）：`machine` 10 类型 + `package-info`。
  - `src/rtsApi/java/com/gtnhrts/rts/api/plan/`（19）：`plan` 18 类型 + `package-info`。
- **纯契约测试 3 个文件**（38 个 `@Test`）：
  - `RecipeModelContractTest`（15）、`MachineModelContractTest`（10）、`PlanModelContractTest`（13），位于 `src/rtsPureTest/java/com/gtnhrts/rts/test/api/recipeplan/`。
- 另加本交接文档与进度总览。未改 P001–P004/P012/P019、构建/CI/版本/旧源码，未新增 API 之外的业务实现。

### 类型清单

- **`api.recipe`（12）**：`RecipeId`、`RecipeKind`、`RecipeFlag`、`Recipe`、`Ingredient`、`IngredientUse`、`OutputSpec`、`OutputRole`、`RecipeConditions`、`FuelSpec`、`RecipeCatalog`、`RecipeSource`。
- **`api.machine`（10）**：`MachineSpec`、`MachineCapability`、`Evidence`、`StationId`、`Station`、`PortId`、`PortKind`、`PortRef`、`SharedPortGroup`、`PortTopology`。
- **`api.plan`（18）**：`Goal`、`PlanMode`、`CostTerm`、`PlanPolicy`、`PlanBudget`、`PlanRequest`、`PlanId`、`PlanStatus`、`PlanEdge`、`EdgeKind`、`StageFlag`、`PlanStage`、`Plan`、`ShortageProof`、`ShortageCause`、`PlanDiagnostic`、`PlanSeverity`、`PlanService`。

## 契约落地要点

- FQCN、record 组件顺序/类型、枚举常量顺序、接口签名逐项照 **C04 §2–§4** 与 P005 §3 清单；`PlanService` 只声明 4 个方法，不实现求解器/会话。
- **配方**：`RecipeId` 为单冒号 `namespace:path`（无空白），`parse`/`canonical` 往返；`OutputSpec` 的 item/fluid 恰一项非空、`count>0`、`chanceBp∈[0,10000]`、`guaranteed()` 仅 `chanceBp==10000`；`Recipe` 至多一个 `PRIMARY`；`Ingredient` 的 `anyOfItems/anyOfFluids` 至少一项、保序不可变，`CONSUME`（count>0）/`CIRCUIT`（count=0）及 `TOOL/CATALYST` 规则按 C04/P005：**TOOL 与 CATALYST 都只预留不消耗，二者均允许 `toolUsesPerBatch>=0`，仅拒绝负值**；非 `CONSUME` 的 `consumeChanceBp` 必须为 0；`batchQuantum>0` 必须整除正 `count`；`FuelSpec` 非空时至少一个替代且用量/燃烧值 >0；`RecipeCatalog` 提供只读 `byOutput`/`byId` 简单查找并保留诊断。
- **机器/端口**：`Station` 直接引用 **`com.gtnhrts.rts.api.world.TriState`（YES/NO/UNKNOWN）**，无 `api.machine.TriState`；`MachineSpec`/`MachineCapability` 的槽位、容量、tier、heatK 非负、集合法定不可变；`PortRef`/`SharedPortGroup`/`PortTopology` 所有 Set/List/Map 保序不可变，`PortTopology.attachments` 深拷贝内层 `Set<PortId>`；API 只存显式 `groups`，不从相邻/共墙推断共享。
- **规划**：`PlanBudget.standard()` = **48 / 120000 / 6000ms / 2048 / 300 / 64**，六项允许 0（零预算）但拒绝负值；`PlanPolicy` 拒绝 null/重复/空 `costOrder` 且末项必须 `RECIPE_ID`，`tieBreakVersion` 只接受 `"v1"`（P061）；`Goal.amount>0`、`PlanRequest.confirmedStock>=0`（P057）；`PlanStage` 保序不可变 map/set/list，`Optional<StationId>` 非空（可 empty）；`Plan` 仅 `READY` 可带 stages、仅 `NO_SOLUTION` 可带 shortages；`ShortageProof`/`PlanDiagnostic` 浅层不可变且拒绝 null 键/元素；`previewOf`、`fuel`、`fluidFilter` 可空。
- **边界**：生产源码 `import` 仅 `java.util.*` 与 `com.gtnhrts.rts.api.{resource,world,recipe,machine,plan}`；无 MC/Forge/LWJGL/Gson/JUnit/旧 `com.gtnhrts` 引用，无静态可变状态、无 IO/日志/线程。

## 验证证据（无头；纯 ASCII 镜像）

> 环境：TEMP 纯 ASCII 镜像（源码从 worktree 同步，不在镜像提交）、真实 ASCII `GRADLE_USER_HOME`（复制 Gradle caches/wrapper/JDKs）、Gradle 9.4.0、daemon JDK 25、编译/测试工具链 Azul Zulu JDK 17。未打正式包/未安装。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| API 编译 | `.\gradlew.bat compileRtsApiJava --console=plain --no-watch-fs` | `BUILD SUCCESSFUL`；三包共 43 个 `.class`（40 顶层 public + 3 `package-info`），无内部类/合成类 |
| 公共签名清点 | `javap -classpath build/classes/java/rtsApi -public` 对 40 顶层类型 | C04/P005 FQCN/字段/枚举/接口逐项核对一致；`PlanBudget.standard` 数值、`OutputSpec.guaranteed`、`RecipeCatalog` 两个查找、`PlanService` 四方法均核对 |
| P005 纯契约测试 | `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.api.recipeplan.*" --console=plain --no-watch-fs` | `BUILD SUCCESSFUL in 21s`；**38 passed / 0 failed / 0 errors / 0 skipped**：Recipe 15、Machine 10、Plan 13 |
| 全量 R2 快速门禁 | `.\gradlew.bat compileRtsApiJava r2Check --console=plain --no-watch-fs` | `BUILD SUCCESSFUL in 31s`；`rtsPureTest` **91 passed / 0 failed / 0 errors / 0 skipped**（既有 53 + P005 38）；`r2Test` **1/1 passed** |
| 静态卫生 | `git diff --check`、逐文件 UTF-8/BOM/ASCII、import/禁止别名扫描 | 无空白错误、无 BOM；无 MC/Forge/Gson/旧包 import；无 `StockKey`/`RecipeKey`/`PlanPreview`/`PlanCommit` 等旧草稿类型；`api.machine.TriState` 不存在 |
| 独立只读评审 | 子代理逐项对 C04/P005 审查，含一轮 REQUEST_CHANGES 后复审 | 首轮发现 `Ingredient` 把 TOOL/CATALYST 耐久约束写反、已修正为二者均允许 `toolUsesPerBatch>=0` 并补测；复审 **APPROVE**，无剩余阻断项 |
| 总控与独立复核收尾（17:40） | 桃酥对最终 `b7934e7` 的 46 文件（43 API + 3 测试）逐文件 SHA-256 对齐并在独立 ASCII 镜像跑完整 `r2Check`；总控在独立 ASCII 镜像 + ASCII `GRADLE_USER_HOME` 跑 `r2Check --no-daemon` | 桃酥：`BUILD SUCCESSFUL` 42s，`rtsPureTest` 12 classes / 91 tests / 0 fail/error/skip（既有 53 + 新增 38），`r2Test` 1/1，API/纯测试重新编译通过；总控：`BUILD SUCCESSFUL` 2m22s，92 PASSED / 0 FAILED（纯测试 91 + r2Test 1），与年糕自验一致 |

### 测试覆盖口径（重要，不夸大）

- 38 个测试是 **API 值模型层**静态契约：P005 §6 的 #1–#7（概率边界/必得、item/fluid 互斥、至多一个 PRIMARY、跨物品流体替代、整批量子整除、TOOL/CATALYST 不消耗数量、概率消耗字段边界）以及 §6 #11/#12 的**数据建模侧**（未知 TriState 可存、拓扑只存显式组不推断）和 Plan 状态组合/不可变/工厂/枚举顺序等。
- **不覆盖**求解/选择/执行行为：#8 最坏备料公式、#9 回收路线策略、#10 非 CONFIRMED 站点不可执行、#13 预算耗尽搜索、#14 提交复算 STALE、#15 同输入同计划哈希、#16 缺料证明生成。这些按 C04 §8 归 P050、P054–P058、P060–P064 等实现包测试；本轮未伪造通过。`chanceConsumptionProvisionsWorstCase` 仅证明 `consumeChanceBp=5000` 字段可存、范围受校验，不证明最坏备料计算。
- **未实机**：纯 API/值对象契约，未启动客户端、未读取真实配方/机器/容器；真实读取/端口/规划效果由实现包按 `04 K10` 记录。

## 偏离、缺口与注意事项

1. **P005 §4.2 的本地 `TriState` 伪代码与 §3/C04/P003/P054 冲突**：§4.2 代码块残留 `enum TriState { NO, YES, UNKNOWN }`；§3/C04 已明确 `TriState` 唯一在 `api.world`（实际值顺序 YES/NO/UNKNOWN）。本包按更高优先的 C04 + §3 引用 `api.world.TriState`，未定义 `api.machine.TriState`。
2. **C04 §1 清单漏列 `ShortageCause`，但 C04 §4 与 P005 §3 明确要求**：已落盘 `api.plan.ShortageCause`（10 常量，顺序按 C04 §4）。
3. **P005 的“无方法体”与必要契约方法**：按 P005 §7 实现 `PlanBudget.standard`、`OutputSpec.guaranteed`、`RecipeCatalog.byOutput/byId`、`RecipeId.parse/canonical` 及 record 紧凑构造校验/不可变拷贝；不含业务求解逻辑。
4. **防御性校验较严格（按下游契约来源）**：`Goal.amount>0`、库存值/计划量非负来自 P057/P062；`PlanPolicy` 的 `costOrder` 非空/无重复/末项 `RECIPE_ID` 与 `tieBreakVersion=="v1"` 来自 P061；`MachineSpec.recipeKinds` 非空与计数非负来自 P054；`PlanEdge.amount>0`、`PlanStage.batches>0`、`PlanDiagnostic` 的 `stageIndex>=-1` 等为值域约束。若实现包需要构造“非法对象”单测校验器，应在断言内构造并预期 `IllegalArgumentException`/`NullPointerException`。
5. **P050 包文档与本包的 CATALYST 耐久口径**：本包按最高优先 C04 §2/P005 §4.1，允许 `CATALYST` 带 `toolUsesPerBatch>=0`（TOOL 亦允许 0 或正值）；P050 文档行内若写“CATALYST 必须 toolUsesPerBatch==0”属下游校验口径收紧，请总控/P050 以 C04 为准核对，勿将 API 合法值静默拒绝；如确需收紧应先修订契约。
6. 未改 `docs/r2/packages/P005-api-recipe-plan.md` 或 C04 本身；仅在交接中报告文档偏差。

## 回执

```text
P005 完成回执
- 结论：DONE_WITH_CAVEAT（契约/类型/测试完成，待总控合入；caveat 为文档残留 TriState/ShortageCause 与防御校验口径，见上）
- 写集：43 个生产 API 文件（recipe 13、machine 11、plan 19）+ 3 个纯测试文件 + 进度文档；无越界源码
- 测试：rtsPureTest api.recipeplan.* = 38/38 PASSED（15/10/13）；全量 r2Check = 纯测试 91/91 PASSED + r2Test 1/1；compileRtsApiJava/r2Check BUILD SUCCESSFUL
- 实机：未做（纯 API 值模型，无运行面/无真实配方机器读取）
- 偏离：无公共签名/字段/枚举偏离；文档残留见 §偏离 1–2；额外校验见 §偏离 4–5
- 未解决：本分支待评审合入；求解/站点/预算/提交/哈希/证明行为测试归 P050–P064
- 给后继接口：api.recipe.*（13 文件）、api.machine.*（11）、api.plan.*（19，含 ShortageCause/PlanService）；Station 使用 api.world.TriState；实现包只读这些类型，不回写 rtsApi
```

## 未完成 / 下一步

- 等待总控将 `ccb1a80`、`a632823` 及本交接文档提交合入 `rewrite-v2`（不改主链 `main`）。
- 合入后 P006/P007 等 API 包及 P050/P054/P057–P064 等实现包可按各自前置开工；请实现包按 C04 §8 补齐配方/机器/规划行为测试与实机（或明确未实机）记录。
