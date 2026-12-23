# P080 · 旋转/镜像/阵列/第一角与控制器落点

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P080 · 旋转/镜像/阵列/第一角与控制器落点 |
| 模块 / 源集 | `rtsArchCore`（纯；零 MC/Forge/GT/Gson/旧代码） |
| 重要度 / 波次 / 并行组 | P0 / W4 / W4-A |
| 前置包 | P006（`api.blueprint`/`api.build`）、P079（锚点/角色/键集/摘要） |
| 后继包 | P081、P083、P087、P089、P093、P095、P100、P101、P112 |
| 写集 | 见 §3（`archcore/blueprint/transform` 与 `rtsPureTest/.../archcore/blueprint`） |
| 完成后仓库状态 | 192 组合、第一角/锚点公式、阵列展开/冲突、控制器落点、几何状态变换可编译并通过纯测试；无 MC/NBT/放置 |

## 1. 目的与四层边界

- **做什么**：实现 C06 §3 唯一公式：`T=R·F`（先镜像后旋转，24 朝向 × 8 镜像 = 192）、`FirstCorner`/`A,B,size`/局部↔世界换算、锚点偏移 `C=W−T(P−A)`、`world(p,k)=C+T(p−A)+T(d(k))`、`controllerWorld(k)=C+T(c−A)+T(d(k))`、`A=(0,0,0)` 局部原点语义；阵列含首份/负步长/零轴拒绝/重叠共享或冲突/限额；`transform` 的 `targetMin/Max`、`controllerWorlds`、逐 copy 控制器；几何属性按 `T` 变换、未知 props 拒绝（`002`）、多方块镜像默认拒绝（`003`）；`Blueprint` 级变换与 `TransformedBlueprint`/`ArrayLayout` 输出供 P081/P101/UI 复用。
- **不做什么**：不做模型/锚点默认/角色/隐私/版本/摘要（P079）；不做差异/材料表/放置计划/占用/保护（P081/P086）；不做结构模板/成型（P084/P085）；不做格式/NBT/方向 metadata 归一（P082/P093）；不做世界读写/放置/拆除/布线/MM；不另写偏移、不解释 `meta` 方向位、不做“点击格=控制器/底边中心”；不含团队/服务端/网络/权限、不做 UI 手柄/相机。
- **以什么形式**：`com.gtnhrts.rts.archcore.blueprint.transform` 纯类；输入 `Blueprint`/`Transform`/`ArraySpec`/`FirstCorner`/`GridPos`/`Face`/`Pivot`；输出不可变 `TransformedBlueprint`/`ArrayLayout`/`ArrayPlacement`/`OverlapDecision`/`PositionResult`；坐标/乘加一律 `long` 中间量；失败返回 `RTS-BLD-*` issues，不夹取、不环绕；取消用 `CancelToken`（`com.gtnhrts.rts.api.core.CancelToken`）检查点，取消→`CancellationException`，不产生半成品。
- **做到什么程度**：`compileRtsArchCoreJava` 与六个纯测试通过；C06 向量 A01/A02/A03、B01/B02、`X01`（24+8 穷举）、`X03`（阵列坐标/材料去重）可由测试断言；不声称施工/放置/MM/实机可用。

## 2. 上下文与接缝

只读：`C06` §3、§4.2、§5、§6（#1–#8、#22）、§7；`P006` §4；`P079`（`AnchorResolver`/`BlueprintRoles`/`BlueprintKeys`/`BlueprintDigest`）；`P001`、`04` §2–§5、`09` ADR-10；不读旧代码与研究长文。
- **P079**：`AnchorResolver` 已保证 `pivot`/`controllerCell` 合法且与角色一致；`BlueprintRoles.isMultiblock` 决定默认镜像拒绝；`BlueprintKeys` 是几何/非几何键的冻集；`Blueprint` 的 `cells` 以局部坐标（原点 0）存储，本包 `A=(0,0,0)`。
- **P081**：消费 `TransformedBlueprint`/`ArrayLayout`/`AnchorFormula`；每世界格唯一、重叠代表、`valid=false` 即拒绝；`PlacementCell.sourceLocal` 取 `ArrayPlacement.sourceLocal`，`local` 取变换后局部；`expectedMeta` 由 P082 `StateNormalizer` 编码（P081 注入 `MetaEncoder`）。
- **P082/P093**：1.7.10 方向 metadata↔`props` 的归一/还原由 MC 层负责；P080 只变换 `BlueprintKeys` 几何键；`meta` 原样保留；属表外几何语义→`002`，不猜。
- **P100/P101**：`MmGuide` 的 `A`/`C`/变换/`arraySpan=count−1`/源-目标同维由 `ArrayLayout`、`controllerWorlds`、`Transform` 提供；P080 不写 NBT、不调 MM、不模拟右键。
- **P083/P095/UI**：只读 `TransformedBlueprint`/`ArrayLayout` 做预览/手柄/层裁剪；选择层显式裁剪，不由本包丢层。

## 3. 精确写集

```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/blueprint/transform/{package-info,TransformMath,OrientationTable,TransformOptions,StateTransform,BlueprintTransformer,TransformedBlueprint,FirstCornerMath,AnchorFormula,PositionResult,ArraySpecValidator,ArrayExpander,ArrayLayout,ArrayPlacement,OverlapDecision}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/blueprint/{TransformExhaustiveTest,AnchorFormulaTest,ArraySpecTest,StateTransformTest,BlueprintTransformerTest,ControllerPlacementTest}.java
```
- 共 15 个生产文件 + 6 个测试文件；不新增/不改其它文件、不建资源目录；禁止修改：`src/rtsApi/**`、`src/rtsArchCore` 其它包、`build.gradle.kts`、P001–P079 及他人文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约、类型与错误码

- API 类型（P006 提供，不重定义）：`Blueprint`/`BlueprintCell`/`BlueprintAnchor`/`Pivot`/`Transform(Face forward, Face up, int mirrorMask)`/`ArraySpec(countX,countY,countZ,step,allowOverlap)`/`Face`/`FirstCorner`/`Bounds`/`GridPos`/`BlueprintIssue`/`Severity`。`CancelToken` = `com.gtnhrts.rts.api.core.CancelToken`（`isCancelled()`/`none()`）；本包在长操作入口接收并检查，不重定义。常量取 API：`ArraySpec.MAX_ARRAY_AXIS=256`、`MAX_ARRAY_COPIES=4096`、`MAX_ARRAY_PLACEMENTS=1048576`。
- 本包类型：`TransformMath`（`T=R·F`、`apply`/`faceAfter`/`axisAfter`/`invert`/`validate`）；`OrientationTable`（24 组 `(forward,up)` 穷举/索引/恒等 `(SOUTH,UP)`）；`TransformOptions`（`mirrorAllowed`，默认 `false`）；`StateTransform`（几何键→`BlueprintCell`；结果含 issues）；`BlueprintTransformer`/`TransformedBlueprint`（`size`/`cells`/`sourceLocals`/`anchor`/`valid`/`issues`）；`FirstCornerMath`（`normalize`/`origin`/`toLocal`/`toWorld`/`isReverse`/目标盒）；`AnchorFormula`/`PositionResult`（`origin`/`world`/`controllerWorld`/`targetBounds`，`long` 溢出→`001`）；`ArraySpecValidator`（计数/零轴/限额/`copies`）；`ArrayExpander`/`ArrayLayout`/`ArrayPlacement`/`OverlapDecision`（展开/去重/冲突/`targetMin/Max`/`controllerWorlds`/`valid`）。
- 错误码只用 C06 §5：`001` ANCHOR_OUT_OF_BOUNDS（含坐标溢出）、`002` TRANSFORM_UNSUPPORTED、`003` MIRROR_FORBIDDEN、`004` ARRAY_ZERO_AXIS、`005` CONFLICT_OVERLAP、`006` BOUNDS_INVALID、`007` LIMIT_EXCEEDED；不新增 `RTS-BLD-*`；警告只用 P079 `WARN_*`（本包不使用未定义码）。
- 结果约定：任一 `BLOCKER` → `TransformedBlueprint.valid=false`、`cells`/`sourceLocals` 为空；`ArrayLayout.valid=false`、`uniquePlacements` 为空、`placements` 可保留诊断；`issues` 完整；不返回可被误执行的半成品。

## 5. 实现规格

1. **变换定义**：`F` 对局部轴取反（`mirrorMask` 位 X=1、Y=2、Z=4；越界位→`002`）；`R` 为 `R(Z)=forward`、`R(Y)=up`、`R(X)=up×forward`；`T(p)=R(F(p))`；`forward`/`up` 必须为 6 向且互相垂直（同轴/反向→`002`）；24 朝向、8 镜像恰好 192 个唯一 `T`；恒等 = `forward=SOUTH, up=UP, mirrorMask=0`；`T` 是带符号轴置换，`invert` 可逆。
2. **第一角**：`FirstCorner.normalize()`（P006）为唯一 `A/B/size` 实现，`first` 保留；`FirstCornerMath` 只做 `origin=A`、`toLocal=world−A`、`toWorld=A+local`、`isReverse`（`first` 任一轴 > `second`）；正/反向与跨轴选择得到同 `Bounds`/`Blueprint`/`C`/`ArrayLayout`；不隐式丢最低层（`minY+1` 废弃）。若 P006 未实现 `normalize()`→`BLOCKED`，不自行改 API。
3. **锚点公式**：`P` 为源 `Blueprint.anchor().pivot()`（局部）；`W` 为 `anchorCell`；`C=W−T(P−A)`，`A=(0,0,0)` 故 `C=W−T(P)`；默认 `P=A⇒C=W`。`targetMin/Max` 按逐轴 min/max：`C+T(d(k))` 与 `C+T(d(k))+T(size−1)`（`T` 含负轴，`C` 不必然是 min；单份恒等时 `targetMin=C`、`targetMax=C+T(size−1)`）；阵列再并入全部 `k`；不用 `C+T(size−1)` 直接当 max。
4. **阵列/控制器**：`k=(kx,ky,kz)`，`0≤k<count`；`d(k)=(kx·stepX,ky·stepY,kz·stepZ)`；`count=1` 时 `d=0`；`copies=countX·countY·countZ`；`count` 各轴 `1..256`，`copies≤4096`，`copies×|cells|≤1048576`（否则 `007`）；`count<1`→`004`；`count>1` 且任一 `step` 分量为 0→`004`（不折叠、不叠同坐标）；负步长合法。`world(p,k)=C+T(p−A)+T(d(k))`；`controllerWorld(k)=C+T(c−A)+T(d(k))`（`c` 取源 `controllerCell`；无则 `Optional.empty`）；`pivot=c` 时首份 `controllerWorld(0)=W`；一般 `controllerWorld(0)=W+T(c−P)`；EBF `c=(0,0,0)`、Railcraft 焦炉 `c=(0,1,−1)`；不存在“点击=控制器”隐式。
5. **重叠/去重**：世界格按 `(kz,ky,kx)` 字典序展开（`copyIndex=kx+countX·(ky+countY·kz)`）；同预期（`blockId+meta+props+config+beFields` 全等，`roles` 不参与）共享一次，代表取最低 `copyIndex`，无 issue；不同预期且 `allowOverlap=false`→`005` BLOCKER、`valid=false`；`allowOverlap=true`→`005` WARNING、代表取最高 `copyIndex`（后份覆盖）、世界格只落一次、不双扣料；同预期/不同预期均不改写源 `Blueprint`。每世界格仅一个 `uniquePlacements` 项。
6. **溢出**：所有 `C`、`T(p)`、`T(d(k))`、`world`、`controllerWorld`、`targetMin/Max` 以 `long` 计算；任一结果或中间 `C` 超 `int`→`001` BLOCKER（`valid=false`、`uniquePlacements` 空）；不夹取、不环绕、不静默丢格。
7. **几何状态变换**：`props` 中 `BlueprintKeys` 几何键按 `T` 变换：单面键 `facing`/`frontfacing`/`upwards_facing`/`cover_face`/`ae_facing`/`output_face`；面集合 `cover_faces`/`connections`（逗号分隔，输出按 `DOWN,UP,NORTH,SOUTH,WEST,EAST` 排序）；`conn_<face>` 布尔键改名为变换后面；`axis` 由 `R(轴)` 重映射；`half` 视为局部 `UP/DOWN` 面，变换后若落到水平面→`002`；非几何白名单（`BlueprintKeys.NON_GEOMETRIC`）原样保留；`props` 表外键→`002`。`config`/`beFields` 仅变换几何键，其它键原样保留；`meta` 原样保留；P080 不解释 `meta` 方向位。
8. **镜像策略**：`mirrorMask!=0` 且 `BlueprintRoles.isMultiblock(blueprint)` 且 `!TransformOptions.mirrorAllowed`→`003` BLOCKER；单块/普通蓝图（无 `CONTROLLER/CASING/HATCH/COIL` 且无 `controllerCell`）允许镜像；`mirrorAllowed=true` 时多方块镜像放行，不改变 `meta`；镜像先于旋转（`R·F`）。
9. **Blueprint 级变换**：`TransformedBlueprint`：`local'=T(p)`、`size'` 逐轴 `abs(T(size−1))+1`、`pivot'=T(P)`、`controller'=T(c)`（存在时）、`sourceLocals[local']=p`；`roles` 保留；`source` 指向原蓝图；任一 BLOCKER 不产出可执行结果；`CancelToken` 每格/每 copy 检查，取消抛 `CancellationException` 且不落半成品。
10. **ArrayLayout**：字段 `transformed`、`anchorCell`、`targetOrigin(C)`、`targetMin`、`targetMax`、`array`、`copies`、`placements`（每 copy×cell）、`uniquePlacements`、`overlaps`、`controllerWorlds`（长度=copies，`Optional<GridPos>`）、`issues`、`valid`；`targetMin/Max` 用目标盒而非仅已落格（允许蓝图空洞）；`arraySpan` 由 P101 取 `count−1`（负步长保符号）；本包不写 `MmGuide`。

## 6. 算法预置

- **24×8 穷举**：`forward∈6`，`up∈4` 个垂直向 → 24；`mirrorMask∈0..7` → 192；`apply` 对 8 个盒角/单位轴验证 `T(e_x)=up×forward`、`T(e_y)=up`、`T(e_z)=forward`；`T⁻¹(T(p))=p`；非法 `(forward,up)`（同/反）与 mask 位→`002`；同一 `T` 不重复。
- **镜像/旋转顺序**：`T(p)=R(F(p))`；例：`mirrorMask=1`（X 翻转）先 `x→−x` 再旋转；方向属性先镜像再旋转；不得先旋后镜。
- **控制器/锚点**：`C=W−T(P)`；`pivot=c` 时 `C=W−T(c)`，`controllerWorld(0)=C+T(c)=W`；EBF `c=(0,0,0)` → `controllerWorld(0)=C`；Railcraft `c=(0,1,−1)` → `controllerWorld(0)=C+T(0,1,−1)`；`controllerWorld(k)` 逐 copy 加 `T(d(k))`；不得把 `W` 当控制器/底边中心/包围盒中心。
- **阵列材料语义**：每世界格仅一个 `uniquePlacements`；`copies` 只影响坐标，不直接乘材料；材料由 P081 按最终动作计一次；同预期共享/`allowOverlap` 不双扣；`count=3` 必得 `k=0,1,2` 三份；`step=0` 且 `count>1` 不得折叠成一份。
- **边界盒**：`targetMin/Max` 对 `C + T(d(k)) + {T(0), T(size−1)}` 逐轴 min/max；`T` 含负轴时 `C` 可能不是 min；`count=1` 时退化为 `C` 与 `C+T(size−1)` 逐轴归一。

## 7. 边界表（12 行）

| # | 边界输入 | 必须结果 | 对应测试 |
|---|---|---|---|
| 1 | 24 朝向 × 8 镜像 | 24×8=192 个唯一可逆 `T`；`T(e_x)=up×forward`；非法 `forward/up`/mask→`002`；恒等 `(SOUTH,UP,0)` | `TransformExhaustiveTest` |
| 2 | 绕 pivot 旋转（Y/X/Z） | `W` 固定；`C=W−T(P)`；`world(p,k)` 精确；几何键按 `T`；未知 props→`002`；`meta` 原样 | `TransformExhaustiveTest`、`StateTransformTest` |
| 3 | 镜像（X/Y/Z + 旋转） | 先镜后旋；普通蓝图方向翻转正确；多方块默认 `003`；`mirrorAllowed=true` 放行；`meta` 不变 | `TransformExhaustiveTest`、`BlueprintTransformerTest` |
| 4 | 反向/跨轴框选 | `first` 保留；`A/B` 归一；正/反向同 `C`/`ArrayLayout`/摘要；不丢最低层 | `AnchorFormulaTest` |
| 5 | 阵列含首份/负步长 | `count=3` 得 3 份；`count=1` 仅首份；负步长合法；`copies`/限额正确 | `ArraySpecTest` |
| 6 | 零长度轴 | `count>1` 且 step 分量 0→`004`；`count<1`→`004`；不折叠、不叠同坐标 | `ArraySpecTest` |
| 7 | 重叠/共墙 | 同预期共享一次（最低 copy）；不同预期→`005` 拒绝；`allowOverlap=true`→`005` WARNING、最高 copy、只落一次 | `ArraySpecTest` |
| 8 | 控制器落点 | `controllerWorld(k)=C+T(c)+T(d(k))`；`pivot=c` 首份=`W`；EBF `(0,0,0)`/Railcraft `(0,1,−1)`；无点击=控制器 | `ControllerPlacementTest`、`AnchorFormulaTest` |
| 9 | 溢出/越界 | `long` 中间量；结果或 `C` 超 `int`→`001`；不夹取/不环绕；超限→`007` | `AnchorFormulaTest`、`ArraySpecTest` |
| 10 | 几何键变换 | 单面/面集/`conn_*`/`axis`/`half` 按 `T`；`half` 落水平→`002`；`props` 表外→`002`；非几何白名单原样；`meta` 不变 | `StateTransformTest` |
| 11 | 变换蓝图 | `size'`/`local'`/`pivot'`/`controller'` 正确；`sourceLocals` 双向；任一 BLOCKER→`valid=false`、空 cells；不半成品 | `BlueprintTransformerTest` |
| 12 | 目标盒/控制器列表/MM 映射 | `targetMin/Max` 逐轴 min/max（负轴旋转时 `C` 非 min）；`controllerWorlds` 长=copies；`arraySpan=count−1`；`A/C/T` 与 P101 一致 | `AnchorFormulaTest`、`ControllerPlacementTest` |

## 8. 施工步骤

1. 读 §2；核对 P006 `Transform`/`ArraySpec`/`FirstCorner`/`Pivot` 字段与 `CancelToken`；缺字段/签名→`BLOCKED`，不改 API。
2. 写 `TransformMath`/`OrientationTable`/`TransformOptions` 并先在测试中固定 192 组合与恒等定义。
3. 写 `FirstCornerMath`、`AnchorFormula`/`PositionResult`、`ArraySpecValidator`、`ArrayExpander`/`ArrayLayout`/`ArrayPlacement`/`OverlapDecision`。
4. 写 `StateTransform`（键表/`002`）、`BlueprintTransformer`/`TransformedBlueprint`（`003`、`local'`/`sourceLocals`、无半成品）。
5. 落盘 6 个测试覆盖 §7；跑 §9；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径；记录输出。
6. 自检无 MC/Gson/旧代码、无新偏移公式/隐式锚点；提交 PR。

## 9. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsArchCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.blueprint.TransformExhaustiveTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.AnchorFormulaTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.ArraySpecTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.StateTransformTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.BlueprintTransformerTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.ControllerPlacementTest" --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；6 个测试类全部通过（0 skipped/0 failed）；192 组合穷举与 A01–A03/B01–B02/X01 公式断言通过。本包不跑 `r2Test`、不做实机。

## 10. GitHub 交付

- 分支 `pkg/P080-blueprint-transform`（基于最新 `rewrite-v2`；P079 未合并时栈式 PR 并注明依赖）；提交 `feat(r2-blueprint): add transform, array and controller placement math`。
- PR 标题 `[P080] 旋转/镜像/阵列/第一角与控制器落点`；标签 `r2` `wave-4` `priority-p0` `module-archcore` `blueprint`；里程碑 `R2 W4`。
- 正文：15+6 文件、`T=R·F`/第一角/锚点/阵列/控制器公式、192 穷举、重叠/零轴/溢出/镜像策略、`meta` 归 P082/P093、与 P081/P101 接缝；不合并、不 force push。

## 11. 红线与回执

- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写 MC/NBT/格式/方向 metadata/差异/材料/计划/占用/保护/放置/布线/MM；不写团队/服务端/网络/权限。
- 不新增 `RTS-BLD-*`；不“尽量猜”未知属性；不解释/改写 `meta`；不引入“点击=控制器/底边中心”或第二套偏移；不夹取/不折叠/不静默丢格；不做半成品。
- 缺 API/字段/`FirstCorner.normalize()` 实现或与 C06/P006 冲突→`BLOCKED`，附差异；不自行改契约/P079。
- 回执：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；§9 命令与输出；覆盖向量/边界行；偏离与未解决；不声称施工/放置/MM/实机通过。
