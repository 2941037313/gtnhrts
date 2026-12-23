# P094 · 俯视相机、输入与模式

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P094 · 俯视相机、输入与模式（camera-topdown） |
| 模块 / 源集 | `architect` / `rtsArchitect`（实现）；`src/test`、`src/minecraftTest`（测试） |
| 重要度 / 波次 / 并行组 | P0 / W4 / W4-G |
| 前置包 | P029（只读世界快照/世界边界/区块加载状态）、P044（输入桥/键鼠与焦点路由）；契约 P006/C06（相机只改 Workspace、不改计划）、C01/C03（玩家控制/输入与 Workspace 状态） |
| 后继包 | P095（框选/选择/手柄读取相机投影与输入所有权）、P112（UI 打开时让出）、P113（overlay/HUD 只读相机状态） |
| 写集 | 新增 `src/rtsArchitect/java/com/gtnhrts/rts/architect/camera/**` 与 §3 测试；共 14 文件 |
| 完成后仓库状态 | 俯视相机可进入/退出、缩放/旋转/平移与焦点夹取；输入仅在相机拥有时生效，UI 打开立即让出；退出/切维/死亡/登出恢复玩家视角；不改计划/任务/UI |
| 引用不重定义 | `GridPos`/`Face` 取 P006；`Workspace`/玩家控制/输入与焦点类型取 C01/C03/C07 与 P044；P029 只读快照；不定义计划、任务、指令、预留、选择、保护、相机 API 类型；不接入 `BuildPlan`/`BuildDriver`/`Task` |

## 1. 目的与四层边界
- **做什么**：在 `architect.camera` 提供客户端俯视相机：进入/退出俯视、缩放/偏航/俯仰/平移、焦点夹取、`TOPDOWN`/`PLAYER_VIEW` 模式切换、输入所有权与让出、玩家视角保存/恢复；输入只经 P044 输入桥路由；只改客户端相机/工作台状态。
- **不做什么**：不改/不读回 `BuildPlan`、`ProjectionState`、`BuildDriver`、任务、指令、预留，不暂停/取消/重排施工；不框选/选择/手柄（P095）、不放置/拆除（P091/P092）、不渲染投影/覆盖层（P088/P113）；不读/写世界、不强制加载区块、不发网络包、不连服务端/团队；不打开/关闭/替换/抢焦点任意 Screen；不写 NBT/MM、不模拟右键；不改 API/build/CI/旧代码。
- **以什么形式**：`TopdownCameraController` 维护 `CameraState`（模式、激活、dimension、焦点、yaw/pitch/zoom、`InputOwner`），`CameraInputHandler` 经 `CameraInputBindings` 与 P044 消费/丢弃输入；`CameraUiGate` 判定让出；`PlayerViewRestore` 保存/恢复；变化只落在 `CameraWorkspaceState`（工作台相机切片）与客户端视图。
- **做到什么程度**：`compileRtsArchitectJava` 与 `r2Test` 通过；边界表 9 条逐条有测试；UI 打开即让出且不抢焦点/不吞点击；退出/切维/死亡/登出/断线恢复玩家视角且不残留输入；施工运行中开关相机不改变计划/任务/回执；焦点夹取且不强制加载区块。

## 2. 上下文包与接缝
| 接缝 | 本包提供/约束 | 对方职责（不得另写同名类型） |
|---|---|---|
| P029 | 只读世界边界/高度/快照用于焦点夹取与诊断；不查/不强制加载区块 | 世界快照、世界边界与区块加载状态；不因相机改变加载 |
| P044 | `CameraInputHandler`/`CameraInputBindings` 仅在相机拥有输入时消费；UI/玩家态直接放行 | 输入桥、键鼠/焦点路由与键位注册；不得被相机吞掉 UI/玩家输入 |
| P095 | 暴露模式、焦点、yaw/pitch/zoom、`InputOwner` 与投影输入；不定义选择/钉选 | 框选/点选/手柄与坐标换算；切工具时清选择/钉选（P095/工作台） |
| P112 / P113 | 让出后不再消费输入；渲染/overlay 只读相机状态 | UI 打开/关闭与焦点管理；HUD/覆盖层渲染；相机不打开/关闭 Screen |
| P089 / P090 / 施工链 | 只存在客户端相机与工作台状态；不 import/不调用计划、驱动、任务、指令、保护、回执 | 计划/施工/任务状态与回执；相机开关前后保持完全不变 |

## 3. 写集（精确，逐文件）
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/camera/{package-info,CameraMode,CameraState,CameraWorkspaceState,TopdownCameraController,CameraInputHandler,CameraInputBindings,CameraUiGate,PlayerViewRestore,CameraDiagnostics,CameraFocusBounds}.java
src/test/java/com/gtnhrts/rts/architect/camera/{CameraStateTest,CameraUiGateTest}.java
src/minecraftTest/java/com/gtnhrts/rts/architect/camera/CameraInputTest.java
```
- 共 14 个文件（11 实现 + 3 测试）；禁止修改：`build.gradle.kts`、`src/rtsApi/**`、`src/rtsCore/**`、`src/rtsArchCore/**`、P029/P044/P089/P090/P095/P112/P113 文件、旧 `com.gtnhrts.building.*` 与旧测试、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 契约与类型
- 内部模型：`CameraMode { TOPDOWN, PLAYER_VIEW }`；`InputOwner { CAMERA, UI, PLAYER }`；`CameraState`（`mode`、`active`、`dimension`、`focus: GridPos`、`yaw`、`pitch`、`zoomDistance`、`owner`、`restoreSnapshot`）；`CameraWorkspaceState`（工作台相机切片，不持久化、不跨会话）；`CameraDiagnostics`（模式/焦点/角度/缩放/让出原因/revision/atTick）。
- 外部类型：`GridPos`/`Face` 取 P006；`Workspace`、玩家控制与输入类型取 C01/C03/C07 与 P044 冻结定义；只读世界边界/高度/加载状态取 P029；相机状态不写入 `BuildPlan`/`ProjectionState`/任务/指令/预留/回执。
- 包内冻结值（写入测试、非 API 常量）：缩放距离 4–64 格；俯仰 30°–90°；偏航整周归一；焦点夹在世界边界与高度范围内；相机位置由焦点+偏移导出，不落到世界下方；无 Screen/UI 时才允许 `InputOwner=CAMERA`。
- 诊断：不新增、不借用 `RTS-BLD-*` 错误码；让出/不可用/夹取以 `CameraDiagnostics` 的原因枚举与只读证据表达；`atTick` 仅观测，不参与任何计划/任务判定。

## 5. 实现规格
1. **进入/退出**：进入 `TOPDOWN` 时保存玩家当前视角快照（yaw/pitch/perspective，仅当相机修改过的 FOV 才记录 FOV），焦点取当前工作台焦点或玩家位置并夹取；若当前有 Screen/UI，则记录请求但不抢输入（`InputOwner=UI`，不激活输入）。退出回 `PLAYER_VIEW`：恢复快照一次、释放输入、清焦点/相机状态；进入/退出幂等。
2. **输入所有权**：只有 `InputOwner=CAMERA` 且 `CameraUiGate` 无 Screen/聊天/暂停/RTS 面板时才消费滚轮（缩放）、拖拽（旋转/平移）与重置/退出键；其他态输入原样放行；不注册抢占式全局键位、不吞 UI/玩家输入；所有权变更时取消进行中的拖拽、清 pending，防卡键。
3. **UI 让出**：`CameraUiGate` 发现任意 Screen 打开或 UI 接管输入→立即置 `InputOwner=UI`、取消拖拽、停止缩放/旋转/平移；不关闭/不替换/不新建 Screen、不抢焦点、不吞点击；相机渲染可继续但不消费输入；UI 关闭后不自动抢回相机输入，需用户显式再次激活。
4. **视角恢复**：`PlayerViewRestore` 进入时只保存一次（重复进入不覆盖已保存快照），退出时恢复一次并清理；切维/死亡/重生/登出/断线在状态清理前恢复；只恢复客户端视角字段，不改玩家位置/速度/背包/状态；相机从未拥有过视角时不恢复；不跨会话/不持久化。
5. **模式与工具**：`PLAYER_VIEW` 等于退出+恢复；再切 `TOPDOWN` 时以玩家当前视角重新保存快照；切工具/离开工作台时释放相机输入并保留/清理相机切片，选择/钉选清理由 P095/工作台执行；任何模式切换不修改计划/任务/驱动状态。
6. **焦点/边界**：`CameraFocusBounds` 用 P029 只读边界/高度夹取焦点；相机位置由焦点与 yaw/pitch/zoom 导出，`zoom`/`pitch` 夹取；不落到世界下方、不强制加载区块、不写/不读方块内容作为副作用；越界只夹取并记诊断，不移动玩家。
7. **不抢不改**：本包不打开/关闭 Screen、不发网络包、不写世界/文件/日志外状态、不调用计划/驱动/任务/指令/保护/MM/NBT；相机开关前后 `BuildPlan`/施工任务/回执/预留不变；不暂停/取消/重排施工。
8. **诊断**：让出原因（`UI_OPEN`/`PLAYER_VIEW`/`INPUT_UNAVAILABLE`/`FOCUS_CLAMPED`）、模式、焦点、角度、缩放、revision、atTick 只读记录；不携带玩家隐私/服务端数据；异常输入按忽略处理，不抛到 UI/世界线程。

## 6. 算法预置
1. **进入**：清旧 restore 快照 → 若 UI 打开则记录请求、owner=UI、结束 → 否则保存玩家视角快照、焦点取工作台/玩家并夹取、mode=TOPDOWN、owner=CAMERA。
2. **tick/输入**：先过 `CameraUiGate`（Screen/聊天/暂停/RTS 面板→owner=UI 并取消拖拽）；若 owner=CAMERA 才应用缩放/偏航/俯仰/平移/重置，逐项夹取到包内边界；否则丢弃输入，不排队到将来的帧。
3. **让出**：状态优先级 `UI > CAMERA`；UI 打开瞬间取消拖拽并停止缩放/旋转/平移；相机状态保留但不消费；UI 关闭后 owner 保持 UI/PLAYER，直到显式激活，避免“抢回”输入。
4. **恢复**：快照只保存一次、恢复一次；恢复顺序为清相机输入→还原玩家视角→清焦点/dimension；切维/死亡/断线先恢复再清理；重复调用幂等，不覆盖玩家后续手动视角。
5. **模式/工具与副作用边界**：`PLAYER_VIEW`=恢复+释放；`TOPDOWN`=新快照+夹取焦点+申请 CAMERA；工具切换由工作台/P095 清选择，相机只释放输入；所有写入限于 `CameraWorkspaceState`/客户端视图/`CameraDiagnostics`；无区块加载、无世界写、无网络包、无 Screen 增删；诊断只读观测。

## 7. 边界表（9 条）
| # | 边界输入 | 必须结果 | 测试 |
|---|---|---|---|
| 1 | 进入俯视 | 保存玩家视角快照；激活相机；焦点夹取；玩家位置/背包不变 | `CameraStateTest` |
| 2 | 退出/切 `PLAYER_VIEW` | 恢复快照一次并释放输入；无残留相机/输入占用；幂等 | `CameraStateTest` |
| 3 | 滚轮/拖拽/旋转 | 缩放 4–64、偏航整周、俯仰 30–90、平移夹取；仅经 P044；不移动玩家 | `CameraInputTest` |
| 4 | 打开任意 UI（聊天/背包/RTS 面板/暂停） | 立即 `owner=UI`；取消拖拽/停止缩放旋转平移；不吞点击、不关/不替 UI、不抢焦点；关闭后不自动抢回 | `CameraUiGateTest` |
| 5 | 切维/死亡/登出/断线 | 恢复玩家视角并清理焦点/dimension/输入；不跨维复用焦点；无卡键 | `CameraStateTest` |
| 6 | 工具切换/离开工作台 | 释放相机输入；选择/钉选由 P095/工作台清除；不改计划/任务 | `CameraStateTest` |
| 7 | 施工运行中开关相机 | `BuildPlan`/`Task`/`BuildDriver`/回执/预留不变；不暂停/取消/重排 | `CameraUiGateTest` |
| 8 | 焦点越界/未加载区块 | 焦点夹到边界/高度；不强制加载区块；相机不落到世界下方；不读写世界 | `CameraStateTest` |
| 9 | 输入桥不可用/无 UI 可让出 | 降级为保持 `PLAYER_VIEW`/不激活，记诊断；不抛错、不抢 UI、不消费输入 | `CameraUiGateTest` |

## 8. 施工步骤
1. 建 `camera` 包骨架与 `CameraMode`/`CameraState`/`CameraWorkspaceState`/`CameraDiagnostics`；只依赖 P006 的 `GridPos`/`Face`、P029 只读与 P044 接口，不 import 计划/驱动/任务/指令。
2. 实现 `TopdownCameraController` 与 `CameraFocusBounds`：进入/退出/模式切换、快照保存恢复、焦点与角度/缩放夹取；不触碰世界/玩家。
3. 实现 `CameraInputHandler`、`CameraInputBindings`、`CameraUiGate`：P044 路由、所有权判定、拖拽取消、UI 让出与不自动抢回；不注册抢占式全局键位。
4. 实现 `PlayerViewRestore` 与诊断：单次保存/恢复、切维/死亡/断线清理、幂等与只读证据；接客户端 tick/事件入口但不改计划/任务/UI。
5. 写测试：`CameraStateTest`/`CameraUiGateTest` 用假输入桥与假 Screen 状态验证 9 条边界；`CameraInputTest` 在 MC 客户端环境验证输入消费/让出/视角恢复；再在 `runClient`（GTNH 2.9.3 存档）实机复核进入、拖拽、缩放、打开 UI、退出与切维，记录版本、存档、步骤与结果。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.camera.*" --console=plain
```
- 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档），CI 用 ASCII 路径；期望两条 `BUILD SUCCESSFUL`，`CameraInputTest` 与 `camera.*` 用例全过；实机复核用 `.\gradlew.bat runClient --console=plain` 并记录版本、存档、步骤与结果；无头测试不得标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P094-camera-topdown`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-architect): add top-down camera, input modes and view restore`；PR 标题 `[P094] 俯视相机、输入与模式`；标签 `r2` `wave-4` `priority-p0` `module-architect`；里程碑 `R2 W4`；正文：14 个新文件、对应 C06 §4.10 与边界 10 的相机/Workspace 约束及本包 9 条边界，证据为 UI 让出、不抢焦点、视角恢复、不改计划/任务、无网络/世界/UI 增删、无 API/构建/CI/旧代码改动；不合并、不 force push；缺 API/契约→回执 `BLOCKED`，不改契约或包外文件。

## 11. 红线与回执
- 红线：只写 §3 文件；不改 `src/rtsApi/**`、`rtsCore`、`rtsArchCore`、构建/CI/旧代码/其它 docs；不写计划/驱动/任务/指令/保护/放置/拆除/布线/MM/捕获；不打开/关闭/替换/抢焦点 Screen、不吞 UI/玩家输入、不自动抢回输入；不写 NBT、不发网络包、不服务端/团队、不强制加载区块、不写世界/玩家状态；不写悬置项、不做备选取舍、不估算排期。回执（按 04 §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 14 文件；命令与通过数；实机记录；偏离与缺口；未解决项与后继（P095 选择/手柄、P112 UI 让出、P113 overlay）；缺 API/契约时停在 `BLOCKED`，不自行造类型。
