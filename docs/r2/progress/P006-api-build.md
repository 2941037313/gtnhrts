# P006 · API 建筑、蓝图与布线 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `c02c104`**（包分支 `f45d8af`/`f6af25a`/`d4f98e1`；2026-12-24 17:42 总控合入，17:43 独立 ASCII 镜像总控复核 `r2Check` BUILD SUCCESSFUL 1m25s：92 PASSED / 0 FAILED，纯测试 91 + r2Test 1；新增 API 产出 class 61 = blueprint 18 + build 34 + wire 9）
- 分支 / worktree：`pkg/P006-api-build` @ `.agents/worktrees/P006-api-build`（从 `rewrite-v2` 的 P005 合入提交 `838a4f4` 拉出）
- 最后更新：2026-12-24 17:31（Asia/Hong_Kong）
- 执行者：杏仁（dsh-l2nba）
- 前置与当前依赖是否已合入：P001、P002、P004、P005 已合入 `rewrite-v2`（基线 `838a4f4`，含 P003/P012/P019）；`CancelToken` 取 P002 已冻结的 `com.gtnhrts.rts.api.core.CancelToken`，`ItemKey` 取 P004 的 `com.gtnhrts.rts.api.resource.ItemKey`。
- 源码提交：`f45d8af feat(r2-api): freeze blueprint, build and wiring contracts`（61 个新增 API 源文件，1286 行）；本交接与进度总览随 docs 提交。
- 实际写集：仅新增 `src/rtsApi/java/com/gtnhrts/rts/api/{blueprint,build,wire}/**` 的 61 个 `.java`；另加本交接与 `docs/r2/progress/README.md`。未改构建、P001–P005、其它 API 包、旧源码/旧测试、`VERSION`、`package.ps1`、`.github/**` 或契约文档。

> 总控收尾裁决（2026-12-24 17:43）：① P099 文档 §5 的 `readOnly=true` 且 `canExecute=true` 与 C06/P006 的 `readOnly=true ⇒ canExecute=false` 冲突，**以更高优先的 C06/P006 为准**；P006 当前校验正确、不放宽。P099 实现时必须用 `canExecute=false` 表示只读工具不可由 RTS 直接执行，并用 `deniedReasons.isEmpty()` + 独立探测/验证作为是否允许原生引导的判据；若坚持 `canExecute=true` 须先正式修订 C06/P006，不在下游实现中私改。② 独立复核：年糕对 `f45d8af`/`b7934e7`/P006 分支只读复核 APPROVE（61 文件与 §3 一致、无越界、C06 签名/常量核对、独立编译+r2Check 通过）；总控在自己独立 ASCII 镜像复核合入后整树，61 类型输出与 92 PASSED/0 FAILED 均吻合。③ 保留 P006 对“语义校验归对应实现包”的披露：P089 等实现在产出/消费前须强制合法计划字段与步骤连续性；API 只做结构不变量/防御性拷贝，不伪造成功。

## 已完成

- `api.blueprint`（18 文件 = 17 类型 + `package-info`）：`GridPos`、`Bounds`、`Face`、`FirstCorner`（含 `normalize()`）、`Pivot`、`BlueprintAnchor`、`Transform`、`ArraySpec`、`StructureRole`、`BlueprintFormat`、`Severity`、`BlueprintIssue`、`BlueprintMeta`、`BlueprintCell`、`Blueprint`、`BlueprintCodec`、`BlueprintLimits`。17 类型 = 12 record + 4 enum + 1 interface。
- `api.build`（34 文件 = 33 类型 + `package-info`）：`StructureSpec`、`StructurePart`、`FormationState`、`FormationResult`、`FormationIssue`、`BuildSite`、`BuildStep`、`BuildStepKind`、`PlacementCell`、`CellAction`、`BuildPlan`、`ProjectionState`、`ProjectionStatus`、`ProtectionDecision`、`ProtectionSource`、`ProtectionVerdict`、`Occupancy`、`OccupancyKind`、`BlockIdentity`、`DemolitionTarget`、`DemolitionOrder`、`RepairCell`、`RepairOrder`、`ToolKind`、`ToolCapability`、`MmState`、`MmGuide`、`MmAcceptance`、`BuildWorldView`、`BuildPlanner`、`BuildDriver`、`FormationVerifier`、`ProtectionPolicy`。33 类型 = 20 record + 8 enum + 5 interface。
- `api.wire`（9 文件 = 8 类型 + `package-info`）：`WiringFamily`、`LoadState`、`WireEndpoint`、`WireConstraints`、`WiringSpec`、`WireRoute`、`WireResult`、`WiringRouter`。8 类型 = 5 record + 2 enum + 1 interface。
- 合计 **61 文件 = 58 顶层类型（37 record + 14 enum + 7 interface）+ 3 `package-info`**；FQCN、组件名/顺序/类型、枚举常量顺序、接口签名逐项照 P006 §4 / C06 §2。未新增任何测试文件（写集只含 API，C06 §7 的纯/无头/MC 兼容测试归 P079–P103 实现包）。
- 冻结常量 `public static final int` 挂在 C06/P006 指定的已有类型上，未新增顶层常量类型：
  - `BlueprintLimits`：`R2_BLUEPRINT_FORMAT_VERSION=1`、`MAX_BLUEPRINT_BYTES=16777216`、`MAX_CELLS=262144`、`MAX_DIM=512`、`MAX_NBT_DEPTH=32`。
  - `ArraySpec`：`MAX_ARRAY_AXIS=256`、`MAX_ARRAY_COPIES=4096`、`MAX_ARRAY_PLACEMENTS=1048576`。
  - `WireConstraints`：`WIRE_MAX_NODES=4096`、`WIRE_MAX_LENGTH=1024`、`WIRE_MAX_BENDS=256`。
  - `BuildDriver`：`MAX_STEP_RETRIES=2`、`STEP_RETRY_BACKOFF_TICKS=20`；`DemolitionOrder`：`MAX_CHAIN_REMOVE=512`。
- `FirstCorner.normalize()` 是唯一实现的方法体：逐轴 `A=min(first,second)`、`B=max`，用 `long` 计算 `size=B−A+1` 并生成正尺寸 `Bounds`；保留 `first`，正/反向框选同结果，不丢最低层；跨度超 `int` 时抛 `IllegalArgumentException`（不静默回绕）。
- 其余类型均为不可变值载体/纯接口：集合字段用 `List.copyOf`/`Map.copyOf`/`Set.copyOf`（拒绝 null 元素并做防御性拷贝）；无不必要算法、无可变静态、无 IO/时钟/随机/线程；`BuildPlanner`/`BuildWorldView`/`BuildDriver`/`FormationVerifier`/`ProtectionPolicy`/`WiringRouter` 只声明 C06 签名，`CancelToken` 用 API 核心类型，API 不依赖 `rtsCore`。

### 值对象校验边界

- 引用字段非 null（`Optional` 本身非 null、允许 empty）；`BlockIdentity.machineId` 与 `WireResult` 成功分支的 `failure*`/`detail` 按契约允许 null。
- 不变量强制：`Bounds.size` 各轴 `>=1`；`BlueprintLimits` 各限值 `>=0`；`BuildSite` 的 `targetMin<=targetMax` 各轴且 `worldRevision/observedAtTick>=0`；`BuildStep.index>=0`、`dependsOn` 仅引用严格更小 index、材料量 `>=0`；`PlacementCell.copyIndex>=0`；`ProjectionState.required/available/missing` 值非负；`Occupancy.ownerId` 非空且 `revision>=0`；`BlockIdentity.blockId` 非空；`MmState.charge>=0` 且 `observedAtTick>=0`（`detected=false` 时可用空串/空集合/0 的非 null 占位）；`MmGuide.steps` 与 `confirmations` 非空；`WireRoute.connections` 与 `materialCost` 值非负；`WireResult` 严格二选一（有 route 时 `failureCode/failureAt/detail` 全 null；无 route 时 `failureCode` 非空、`failureAt/detail` 可 null）。
- `ToolCapability`：按 P006 §4 强制 `readOnly=true ⇒ canExecute=false`；并把“`deniedReasons` 非空时不得忽略”落为 `deniedReasons` 非空 ⇒ `canExecute=false`。
- **语义校验留给对应实现包，API 载体可承载被诊断的非法/过期输入**（避免用构造异常吞掉本应返回 `RTS-BLD-*` 的情形）：`Transform` 不校验 forward/up 正交或 mirrorMask 位（P080 `TransformMath/OrientationTable` 报 `002`）；`ArraySpec` 不校验 count 范围、零轴或限额（P080 `ArraySpecValidator` 报 `004/007`）；`BlueprintMeta`/`BlueprintCell`/`Blueprint` 保留声明值，`meta.cellCount/missingCount/version` 与内容一致性、BE 白名单等归 P079 校验并出 `BlueprintIssue`；`BuildPlan` 不强制 `planId/planHash/sourceHash` 非空或 steps 连续，`ProjectionState` 不重算 `missing=max(0,required−available)`，由 P081/P087 输出诊断（含空 `planId/planHash` 的 `stale=true`+`035`）；**P089 规划器必须保证合法计划的 `planId/sourceHash/planHash` 非空、`steps.index` 从 0 连续且呈拓扑序、`materialCost` 非负并与各 step 合计一致、`worldRevision>=0`**（本载体只做非 null 校验与防御拷贝，便于 P087/P090 对异常/过期计划结构化报错而不抛构造异常）；`WireEndpoint.cableId`/`WiringSpec` 标识、`WireConstraints` 数值不预拒绝，由 P096/P097 返回 `022/023/024`，不静默夹取。

## 验证证据（命令 + 结果）

> 无头验证，均在 TEMP 的纯 ASCII 构建镜像（本会话 `p006-build-ascii` + ASCII 副本 `p006-gradle-home-ascii`，daemon JDK 25、编译/测试工具链 JDK 17）运行；实际任务为 `gradlew.bat ... --console=plain`。未打正式包、未安装 JAR、未改版本号。

| 验证 | 命令 / 方式 | 结果 |
|---|---|---|
| API 编译 + 纯测试回归 | `gradlew.bat compileRtsApiJava rtsPureTest --console=plain`（分支 `f45d8af` 的完整源码） | `> Task :compileRtsApiJava` 执行；`BUILD SUCCESSFUL in 27s`；`rtsPureTest` **91 PASSED / 0 FAILED / 0 SKIPPED**（P005 合入基线既有：scaffold 1 + runtime 31 + control 21 + P005 recipe/machine/plan 38；P006 无新增测试）。 |
| 快速门禁 | `gradlew.bat r2Check --console=plain` | `BUILD SUCCESSFUL in 1m 36s`；`rtsPureTest` UP-TO-DATE（JUnit XML `tests=91 failures=0 errors=0`）、`r2Test` 执行（`ScaffoldMcTest > minecraftClasspathAvailable() PASSED`，JUnit XML `tests=1 failures=0 errors=0`）；`compileRtsApiJava` UP-TO-DATE。 |
| 产出类清点 | 检查 `build/classes/java/rtsApi/com/gtnhrts/rts/api/{blueprint,build,wire}` | `blueprint` 18、`build` 34、`wire` 9 个 `.class`（含各 `package-info.class`，P001 `-Xpkginfo:always` 生效），共 61。 |
| 独立 JDK 17 编译 | `javac --release 17 -Xlint:all` 对同一 61 文件 + 引用的 `core.CancelToken`、`resource.{ItemKey,ResourceKey,ResourceKind,Unit}` | 退出码 0，零 warning/error（Jabel 语法未超出标准 Java 17）。 |
| 值对象临时探针 | TEMP 中 `P006Probe.java`（未入库，针对编译产物运行） | `P006_PROBE_OK`：14 个冻结常量值、枚举声明顺序、`FirstCorner.normalize()` 正/反向/单格/保留 first、集合不可变、`Transform`/`ArraySpec`/空 ID `BuildPlan` 可承载以待校验、依赖必须指向更小 index、负数投影/材料被拒、`MmGuide` 非空 steps/confirmations、可空 `machineId`、`WireResult` 合法/非法组合全部断言通过。 |
| 写集/边界静态核对 | 逐文件对照 P006 §3；扫描 import、编码、空白 | 实际 61 文件与 §3 名单逐项一致（无缺、无多）；import 仅 `java.util.*` 与 `com.gtnhrts.rts.api.{core,resource}`，零 MC/Forge/LWJGL/Gson/JUnit/旧代码/IO/网络；源码均 ASCII、UTF-8 无 BOM、LF；`git diff --cached --check` 退出码 0。 |
| 实机 | — | **未实机**（纯 API 契约，无运行面；GT/StructureLib/全息/MM/AE/OC 的真实交互与回读属 P098–P102 等，按 `04 K10` 另行记录，不把逻辑测试标成实机）。 |

## 偏离与回执

```text
P006 完成回执
- 结论：DONE_WITH_CAVEAT
- 写集：61 个新增 api/{blueprint,build,wire} API 文件（37 record + 14 enum + 7 interface + 3 package-info）+ docs/r2/progress/P006-api-build.md + 进度总览；零越界源码
- 验证：compileRtsApiJava BUILD SUCCESSFUL；r2Check BUILD SUCCESSFUL；JUnit XML rtsPureTest 91/0、r2Test 1/0；61 个 class 输出（18/34/9）；javac --release 17 -Xlint:all 零告警；临时探针 P006_PROBE_OK
- 实机：未做（纯 API，无运行面）
- 偏离/说明：
  1) 包说明 §10 CONTRACT-GAP 的 CancelToken FQCN 在 P012/P079/P080 已明确为 com.gtnhrts.rts.api.core.CancelToken，本包按该 FQCN 引用并编译通过，无缺口。
  2) 14 个冻结常量按 P006 §4 挂到 BlueprintLimits/ArraySpec/WireConstraints/BuildDriver/DemolitionOrder，均为 public static final int（接口字段隐式 public static final）。
  3) 值对象仅强制结构不变量与明确冻结关系；P079/P080/P087/P096/P097 等需对非法输入产出诊断的字段保持可构造，校验责任见上节，不含业务算法、不伪造成功。
  4) P006 §4 的 readOnly=true ⇒ canExecute=false 已强制；但 P099 文档 §5 写全息 readOnly=true 且全部校验通过时 canExecute 可为真。此为 P099 实现前的跨包口径冲突，已报总控，待裁决，不在 P006 内自行改契约。
- 未解决：无（P099 口径已由总控裁决维持 C06/P006，见上方收尾裁决；P006 本身无契约/工具阻塞）；已随 `rewrite-v2` 推送到 `origin`。
```

## 未完成 / 下一步

- 待总控独立复核并合入本地 `rewrite-v2`（本包不自行合并、不 force push、不改 `main`）。合入后 P007 等依赖 P006 的 API/实现包即可从最新 `rewrite-v2` 建各自独立 worktree。
- 给后继包的直接接口：
  - P079–P083/P093：`Blueprint`/`BlueprintCell`/`BlueprintMeta`/`BlueprintIssue`/`BlueprintAnchor`/`BlueprintFormat`/`Severity`/`BlueprintLimits`（含 R2 版本与标准限额常量）；`CancelToken` 来自 `api.core`。
  - P080/P084/P085：`FirstCorner.normalize()`、`Bounds`、`Face`、`Pivot`、`Transform`、`ArraySpec`、`StructureSpec`、`StructurePart`、`StructureRole`、`FormationState`/`Result`/`Issue`、`FormationVerifier`。`GridPos` 等位于 `com.gtnhrts.rts.api.blueprint`。
  - P086–P092/P103：`BuildSite`、`BuildPlan`、`BuildStep`、`BuildStepKind`、`PlacementCell`、`CellAction`、`ProjectionState`、`ProjectionStatus`、`ProtectionPolicy`/`Verdict`/`Decision`/`Source`、`Occupancy`/`Kind`、`BlockIdentity`(machineId 可 null)、`DemolitionOrder`/`Target`（`MAX_CHAIN_REMOVE`）、`RepairOrder`/`Cell`、`BuildWorldView`、`BuildDriver`（重试常量）。其中 **P089 产出计划前负责校验 `planId/sourceHash/planHash` 非空、步骤索引连续/拓扑依赖、材料非负与合计、修订非负**；`BuildStep` 已强制 index≥0、dependsOn 仅指向更小 index、材料项非负，但 `BuildPlan` 载体故意不重复拒绝，以供 P087 投影/P090 恢复诊断空 ID 或非连续步骤的异常/过期计划。
  - P099–P102：`ToolKind`、`ToolCapability`、`MmState`、`MmGuide`、`MmAcceptance`；`MmState` 的 `coordA/B/C` 为 `Optional<GridPos>`，其余字段检测不到时也须非 null 占位；`MmGuide.steps/confirmations` 非空。
  - P096–P098：`WiringFamily`、`LoadState`、`WireEndpoint`、`WiringConstraints`、`WiringSpec`、`WireRoute`、`WireResult`、`WiringRouter`；端点/族/型号/约束不猜，跨线不互连，负载不可确认一律 `UNVERIFIED`，非法/失败路由由 P097 以 `WireResult` 结构化返回，失败不部分放置、不扣料。
