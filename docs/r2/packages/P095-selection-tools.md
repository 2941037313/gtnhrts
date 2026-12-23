# P095 · 框选、区域、手柄、尺寸与层工具

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P095 · 框选、区域、手柄、尺寸与层工具 |
| 模块 / 源集 | `architect`；`rtsArchitect`（`architect.select`；纯选择状态/几何，零 MC/Forge/GT/Gson/旧代码 import）；测试 `r2Test` |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-G |
| 前置包 | P029（世界快照/加载态/修订）、P079（选区模型语义/角色）、P094（相机/输入模式）、P006（`FirstCorner`/`Bounds`） |
| 后继包 | P093（捕获）、P089（施工计划）、P112/P113（UI/覆盖层）、P103（诊断） |
| 写集 | 见 §3（`architect/select` 与 `r2Test/.../architect/select`） |
| 完成后仓库状态 | 框选/区域/手柄/尺寸/层/吸附/撤销/工具工作区可无头测；只改选择状态，不改 `BuildPlan`/任务；无相机/UI/捕获/渲染 |
| 引用不重定义 | API `api.blueprint.{GridPos,FirstCorner,Bounds,Face,BlueprintLimits}`、`api.world.{WorldQuery,WorldSnapshot,BlockView}`、`api.nav.{InputEvent,InputOwner}`；相机/拾取/输入路由归 P094/P107；不定义相机、输入、蓝图、计划类型 |

## 1. 四层边界
- **做什么**：在 `architect.select` 实现选择工具状态机与几何：点选/框选（第一角保留、`A/B/size` 用 P006 `FirstCorner.normalize()`，禁 `minY+1`）、区域（x/z 足迹+层范围）、手柄（8 角+6 面拖拽）、尺寸（x/y/z 数值+锚点）、层（ALL/CURRENT/RANGE/EXCLUDE_BOTTOM，显式裁剪底层）、吸附（块/相邻面/选区面）、仅选择级撤销重做、工具工作区（切工具清该工具选择/钉选、`Enter` 只作用当前选择）、`SelectCameraPort`/`SelectInputGate` 接缝；输出 `SelectionClip`/`SelectionSnapshot` 给 P093/P089/P112/P113。
- **不做什么**：不做相机/缩放/旋转/射线（P094）、输入所有权/快捷键/IME（P107/P104）、框选渲染/覆盖层/手柄绘制（P088/P113）、捕获/方块实体读取（P093）、差异/材料/计划/投影/拆除/布线（P081/P087/P089–P098）；不写/改 `BuildPlan`/任务/预留/世界/物品/文件；不抢 UI/焦点/玩家控制；不推断整机/控制器边界（P079/P093）；不新增 `RTS-BLD-*`。
- **以什么形式**：`com.gtnhrts.rts.architect.select` 下不可变 record/枚举 + 无状态纯工具 + 单实例主线程 `SelectionWorkspace`；只依赖 API/JDK，不 import MC；输入仅 `api.nav.InputEvent` 与 `SelectCameraPort` 的命中；变更输出不可变 `SelectionSnapshot`/`SelectionClip`；拒绝用 `SelectionRejection(reason, rtsCode, at, detail)`，`rtsCode` 仅 C06 既有 `001/006/007/015/016`，其余为内部 `SEL_*` token，不替代 C06 码、不作玩家文案。
- **做到什么程度**：`compileRtsArchitectJava` 与 4 个 `r2Test` 测试类通过；反向框选、拖角、尺寸、层裁剪、撤销、切工具、Enter、输入归属由 fake 相机/输入/世界探针覆盖；P093/P089 可直接消费 `SelectionClip`；真实相机/键鼠/渲染由 P094/P107/P113 实机串联，本包**未实机**。

## 2. 上下文与接缝
- 只读：C06 §2–§4.9/§4.10、§6 #6、`P029`（维度/加载/修订）、`P079`（锚点/角色语义）、`P080`（第一角/层裁剪接缝）、`P094`、`04 §3 K3/K10`、`09` ADR-10；不读旧代码/研究。
- **P094/P107**：P094 提供相机激活态、屏幕→格命中与格→屏幕投影（实现本包 `SelectCameraPort`）；P107/P094 拥有键鼠/焦点/IME/`Enter` 路由，P095 只处理已归属 `InputOwner.WORLD` 且相机选择态的事件；P094 未落盘该端口时本包在 select 包保留接口并用 fake 测试，集成标 `DONE_WITH_CAVEAT`，不改 P094。
- **P029**：只读 `WorldQuery`/`WorldSnapshot` 的 dimension、`BlockView.loaded`、世界高度、revision；不强制加载、不把未加载当空气；选区记录 `dimension`/`worldRevision`/`observedAtTick`，维度或修订变化即 `stale`。
- **P079/P080/P093/P089**：归一用 `FirstCorner.normalize()`（P080 唯一实现），P095 不另写 `A/B/size`、不丢最低层；`SelectionClip.includedLayers` 是唯一显式层裁剪，P093 按 clip 捕获、P089 按 clip 规划，均不得自行 `minY+1`；整机/控制器边界由 P079 角色与 P093 捕获确认，`SelectionPin` 只存显式 anchor/size/sourceId，不推断。
- **P112/P113/P103**：只读 `SelectionSnapshot`/`SelectionClip`/`SelectionRejection` 显示尺寸/层/手柄/提示；手柄与框线绘制归 P113/P088；P095 不注册 Forge 事件/命令/网络，不实现投影。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/select/{package-info,SelectionTool,SelectionState,SelectionBox,SelectionRegion,LayerSelection,SelectionClip,SelectionSize,SizeAnchor,HandleKind,SelectionHandle,SelectionHandles,SnapMode,SelectionSnap,SelectionLimits,SelectionHistory,SelectionPin,SelectionRejection,SelectionSnapshot,SelectionWorkspace,SelectCameraPort,SelectInputGate,SelectionCode}.java
src/test/java/com/gtnhrts/rts/architect/select/{SelectionBoxTest,SelectionHandleTest,SelectionLayerHistoryTest,SelectionWorkspaceTest}.java
```
- 23 个生产文件 + 4 个测试文件；不建资源/语言片段（玩家文案由 P112/P113/P103 提供）；禁止修改：`rtsApi/**`、`rtsArchitect` 其它包、`build.gradle.kts`、P029/P079/P080/P094 文件、旧源码/旧测试、资源总表、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 契约、类型与错误码
- 引用不重定义：`GridPos`/`Face`/`FirstCorner(first, second)`/`Bounds(min, size)`/`BlueprintLimits.MAX_DIM=512`/`MAX_CELLS=262144`；`WorldQuery`/`WorldSnapshot`/`BlockView.loaded`；`InputEvent`/`InputOwner`；P094 相机、P107 输入所有权、P079/P080 归一公式不复制。
- 本包类型：`SelectionTool{POINT,BOX,REGION,HANDLE,SIZE,LAYER}`；`SelectionState{IDLE,PICKING,DRAGGING,READY,STALE}`；`SelectionBox(FirstCorner corner)`（`normalize()`、`reverse()`、`size()`、`contains()`、`withSecond`、`dragCorner`、`dragFace`）；`SelectionRegion(int minX,int maxX,int minZ,int maxZ,int baseY,LayerSelection layers)`；`LayerSelection(LayerMode mode,int a,int b)`、`LayerMode{ALL,CURRENT,RANGE,EXCLUDE_BOTTOM}`；`SelectionClip(GridPos first,GridPos second,Bounds bounds,List<Integer> includedLayers,Map<Integer,Integer> perLayer,int cellCount,boolean empty,boolean stale)`；`SelectionSize(int x,int y,int z)`+`SizeAnchor{MIN,CENTER,MAX}`；`HandleKind{CORNER,FACE_MIN_X,FACE_MAX_X,FACE_MIN_Y,FACE_MAX_Y,FACE_MIN_Z,FACE_MAX_Z}`、`SelectionHandle(HandleKind,GridPos pos,Face normal)`、`SelectionHandles.handles(box)`/`drag(...)`；`SnapMode{BLOCK,FACE_ADJACENT,SELECTION_EDGE}`、`SelectionSnap`；`SelectionLimits(maxDim,maxCells)`（`standard()`=512/262144）；`SelectionHistory`（≤64）；`SelectionPin(pinId,sourceId,anchor,size,tool)`；`SelectionSnapshot`/`SelectionRejection`；`SelectionWorkspace`；`SelectCameraPort`（`selectionActive()`、`Optional<Hit> pick(x,y)`、`Optional<ScreenPoint> project(pos)`，嵌套 `Hit(pos,face,loaded)`）；`SelectInputGate`；`SelectionCode`。
- 错误/拒绝：仅复用 C06 `001`（越界/超世界高度）、`006`（盒/尺寸非法）、`007`（超 `MAX_DIM`/`MAX_CELLS`）、`015`（维度不符）、`016`（未加载）；内部 token 只有 `SEL_UI_OWNED`、`SEL_CAMERA_INACTIVE`、`SEL_NO_SELECTION`、`SEL_STALE`、`SEL_LAYER_EMPTY`、`SEL_SYNTHETIC_INPUT`；不新增 `RTS-BLD-*`，不把内部 token 当 C06 码。
- 字段绑定：`SelectionBox.first` 永不静默改写；`A/B/size` 取 `FirstCorner.normalize()`；`SelectionClip.first/second` 为原始两角、`bounds` 为归一盒；`perLayer` 键升序、值=该层格数、合计=`cellCount`；`empty` 当且仅当 `cellCount==0`；`stale=true` 的 clip 不得被 P093/P089 消费。

## 5. 实现规格
1. **框选/区域**：首次命中设 `first=second=hit`，再次命中设 `second`，第三次点击开始新框；拖拽实时更新 `second`；正/反向/跨轴只改 `second`、`first` 保留，`normalize()` 得同一 `Bounds`/`size`/`cellCount`。`REGION` 用两次 x/z 命中生成足迹，y 范围由 `LayerSelection` 对世界高度解析（`ALL`=全列、`CURRENT`=当前层、`RANGE`、`EXCLUDE_BOTTOM`=去最低 y），不默认单层；默认层 `ALL`，**不隐式丢最低层**。
2. **手柄**：`handles(box)` 返回 8 角（`CORNER`）与 6 面（`FACE_*`，`normal` 指向外侧），按 `(kind,pos)` 稳定排序；拖角只改该角对应的原始角（`first` 或 `second`），另一角固定，允许越过另一角（随后归一）；拖面只改该轴对应边界；`first` 只有在拖到 `first` 角时才变；非法/越界拖拽保留原状态并返回拒绝，不产生半更新。
3. **尺寸**：x/y/z 逐轴 `1..512` 且体积 `≤262144`；`SizeAnchor` 决定保持最小角/中心/最大角；结果须在世界高度内；非法（0/负/超限/越界）→`006`/`007`，不夹取、不截断；只改选择，不生成蓝图/计划。
4. **层**：`ALL` 保留全部 Y；`CURRENT` 仅当前层；`RANGE` 闭区间；`EXCLUDE_BOTTOM` 仅去掉归一后 `A.y` 这一层（其余全保留），不是 `minY+1` 捕获规则；clip 计算逐层格数与总格数；层选择为空/裁后为空→`SEL_LAYER_EMPTY`（`empty=true`），不自动扩层。
5. **撤销/重做**：每个已提交的框/区域/层/尺寸/手柄结果压栈，上限 64；`undo`/`redo` 只恢复选择快照，不动世界/计划/任务；新提交清空 redo；切工具清空该工具选择、钉选与历史；连续相同快照不重复压栈；`cancel` 丢弃未提交拖拽，不入栈。
6. **吸附**：`BLOCK`=命中格；`FACE_ADJACENT`=命中格沿 `face` 外移一格；`SELECTION_EDGE`=目标轴坐标距当前盒某面 ≤1 时吸附到该面，否则等价 `BLOCK`；拖拽与拾取共用；吸附后仍须通过世界高度/加载/限额校验，不加载未加载区块。
7. **工作区/Enter/钉选**：`switchTool(next)` 取消当前拖拽，清空 `next` 工具的旧选择/钉选/历史，当前选择置空；其它工具已存钉选不属于当前工具、不继承也不显示为当前；`confirm()` 只作用于当前工具当前选择；无选择/`stale`/空 clip→`SEL_NO_SELECTION`/`SEL_STALE`/`SEL_LAYER_EMPTY`，不回调、不确认；`Enter` 绑定由 P094/P107 完成，仅 `InputOwner.WORLD` 且非 IME/模态时调用 `confirm()`；`pin` 只接受显式 anchor/size/sourceId，切工具清该工具 pin；全程不写 `BuildPlan`/任务/世界。
8. **输入/相机/UI 归属**：`SelectInputGate.accepts(event, cameraActive)` 仅当 `event.owner()==InputOwner.WORLD`、非 `event.synthetic()`、`cameraActive==true` 时接收；UI/IME/NEI/模态/页面、相机未激活、合成输入一律拒绝（`SEL_UI_OWNED`/`SEL_CAMERA_INACTIVE`/`SEL_SYNTHETIC_INPUT`）；P095 不申请输入所有权、不开屏、不改焦点、不写 `PlayerControl`；UI 打开或让出时取消未提交拖拽。
9. **修订/过期**：`onWorldSnapshot` 只在维度/revision/加载态变化时更新；维度变化清空当前选择并标 stale；revision 变化或所选角未加载→`stale=true` 并给 `015`/`016`；`confirm` 对 stale 拒绝；`SelectionSnapshot`/`SelectionClip` 全部不可变，调用方改集合抛 `UnsupportedOperationException`。

## 6. 算法预置
- **归一/层**：`A=min(first,second)`、`B=max`、`size=B−A+1`、`cellCount=(long)sx*sy*sz`；反向/跨轴只改 `second`，不影响 `first` 保留；`EXCLUDE_BOTTOM` 以归一后 `A.y` 为唯一被排除层。
- **手柄/尺寸**：角在 min/max 组合中按原始 `first`/`second` 标记；拖拽目标先吸附再校验；`FACE_*` 只改该轴边界；任意顺序拖拽后再 `normalize()`；尺寸 `MIN` 保持 `A`、`MAX` 保持 `B`、`CENTER` 保持几何中心（新 min=旧中心−新 size/2，向下取整），均须在世界高度与限额内。
- **撤销栈**：元素=当前工具 `(SelectionBox/SelectionRegion, LayerSelection)` 不可变快照；`undo`/`redo` 可重放；超 64 丢最旧；pin 不在历史内。
- **吸附/计数**：`FACE_ADJACENT` 位移取 `Face` 单位向量；`SELECTION_EDGE` 逐轴只在 `{A.axis,B.axis}` 候选且距离 ≤1 时吸附；格数与逐层计数用 `long` 后转 `int`，超限→`007`，不扫描世界。

## 7. 边界表（9 行）
| # | 边界输入 | 必须结果 | 对应测试 |
|---|---|---|---|
| 1 | 正向/反向/跨轴框选 | `first` 保留；同一 `Bounds`/`size`/`cellCount`；`ALL` 含最低层；无 `minY+1` | `SelectionBoxTest` |
| 2 | 反向拖角/拖面、越过另一角 | 只改被拖角对应原始角或该轴边界；`first` 不静默改写；归一后尺寸/格数正确 | `SelectionHandleTest` |
| 3 | 尺寸 0/负/超 512/超 262144/越世界高度 | `006`/`007`/`001`；原选择不变、不夹取不截断、不写计划 | `SelectionHandleTest` |
| 4 | 层 ALL/CURRENT/RANGE/EXCLUDE_BOTTOM、裁后为空 | ALL 不丢层；EXCLUDE_BOTTOM 只去 `A.y`；空→`SEL_LAYER_EMPTY`；逐层计数合计=总格数 | `SelectionLayerHistoryTest` |
| 5 | 撤销/重做/分支/超 64/切工具 | 只恢复选择；新提交清 redo；上限 64；切工具清该工具选择/钉选/历史；不动世界/计划/任务 | `SelectionLayerHistoryTest` |
| 6 | 吸附/超世界高度/未加载命中 | `BLOCK`/`FACE_ADJACENT`/`SELECTION_EDGE` 正确；越界 `001`；未加载 `016`；不加载区块、不当空气 | `SelectionBoxTest`、`SelectionHandleTest` |
| 7 | 切工具/钉选/Enter | 清“切入工具”旧选择/钉选；其它工具 pin 不继承/不当前；`confirm` 只作用当前选择；无选择不确认、不改计划/任务 | `SelectionWorkspaceTest` |
| 8 | 输入归属/相机/UI：owner≠WORLD、合成事件、相机未激活、UI/IME/NEI 打开、相机切模式 | 拒绝且无选择变更；拖拽取消不提交；不申请所有权、不开屏、不改焦点；UI 让出后不抢回 | `SelectionWorkspaceTest` |
| 9 | 维度切换、revision 变化、选中角未加载 | 标 stale 并给 `015`/`016`；`confirm` 拒绝；旧 clip 不得被消费；无世界/计划写入 | `SelectionWorkspaceTest` |

## 8. 施工步骤
1. 读 §2；核对 P094 相机端口、P029 `WorldQuery`/`BlockView.loaded`、P006 `FirstCorner.normalize()` 实际签名；缺入口→`BLOCKED`，不改 API/P094。
2. 写 `SelectionCode`/`SelectionLimits`/`SelectionBox`/`SelectionRegion`/`LayerSelection`/`SelectionClip`/`SelectionSize`/`SizeAnchor`；归一与显式层裁剪只此一处。
3. 写 `HandleKind`/`SelectionHandle`/`SelectionHandles`/`SnapMode`/`SelectionSnap`/`SelectionHistory`/`SelectionPin`/`SelectionRejection`/`SelectionSnapshot`/`SelectionWorkspace`/`SelectCameraPort`/`SelectInputGate`；接 P029 修订/加载与 P094 端口；`confirm()` 只产出 `SelectionClip`。
4. 写 4 个测试（fake 相机/输入/世界探针），逐行覆盖 §7；跑 §9；相机/键鼠/手柄/层显示按 P094/P107/P113 实机串联并记“未实机”；提交 PR。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.select.*" --console=plain
.\gradlew.bat r2Check --console=plain
Select-String -Path (Get-ChildItem src\rtsArchitect\java\com\gtnhrts\rts\architect\select -Filter *.java) -Pattern "net\.minecraft|net\.minecraftforge|cpw\.mods|org\.lwjgl|com\.gtnhrts\.(?!rts)|JsonParser\.parse(String|Reader)"
```
期望：编译/`r2Test`/`r2Check` 通过、0 failed；第 4 条无匹配（零 MC/旧代码/Gson 新 API）；`rtsPureTest` 不受影响。**实机：未做**；真实相机拾取、拖柄、Enter、层显示由 P094/P107/P113 在 GTNH 客户端按 `04 K10` 记录实例/版本/存档/步骤/日志，无头测试不冒充实机。

## 10. GitHub 交付
- 分支 `pkg/P095-selection-tools`（从含 P029/P079/P094 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-select): add box, region, handles, size and layer selection tools`；PR 标题 `[P095] 框选、区域、手柄、尺寸与层工具`；标签 `r2` `wave-4` `priority-p1` `module-architect` `build`；里程碑 `R2 W4`；正文按 `04 §5.2`：23+4 文件、第一角/显式层裁剪/手柄/尺寸/撤销/吸附规则、切工具与 Enter/输入归属、P094/P029/P093/P089/P112 接缝、命令输出、未实机+步骤、偏离/未解决；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不做相机/渲染/UI/输入所有权/捕获/计划/世界写入；不隐式丢层、不恢复 `minY+1`；反向框选不得产生不同选区；撤销不得声称撤销世界；钉选/选择不得跨工具继承；`Enter` 不得越过 UI/IME；不新增 `RTS-BLD-*`；不写团队/服务端/网络/权限；不写占位选择/备选方案/排期。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；命令与通过数；实机未做+步骤；偏离/未解决（P094 `SelectCameraPort` 未落盘、P029 世界高度/加载探针不足、P093 未消费 clip → `CONTRACT-GAP`）；给后继：`SelectionWorkspace.confirm()→SelectionClip` 是 P093/P089 唯一选区入口，`SelectionSnapshot` 供 P112/P113，`SelectInputGate` 供 P094/P107 接线；不写计划/世界。
