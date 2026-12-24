# P003 · API 世界、交互与寻路 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `bf16505`**（分支提交 `dbc1bc6`/`1e61785`；2026-12-24 16:26 由总控复核合入；复核 `r2Check` 33 PASSED / 0 FAILED）
- 分支 / worktree：`pkg/P003-api-world-interaction` @ `.agents/worktrees/rewrite-v2`
- 最后更新：2026-12-24 16:21（Asia/Hong_Kong）
- 前置与当前依赖是否已合入：P001、P002 已合入 `rewrite-v2`（基线 `c2f446c`）
- 执行者：桃酥（dsh-4）
- 实际写集：仅新增 `src/rtsApi/java/com/gtnhrts/rts/api/{world,interact,nav}/` 的 47 个 `.java`；另加本交接与进度总览（流程要求的进度文档）。未改构建、P001/P002、旧代码、契约或其它包文件。

## 交付内容

- `api.world`（12）：`BlockFace`、`BlockPos`、`BlockView`、`Confidence`、`MachineView`、`Observation`、`PlayerView`、`TriState`、`ViewScope`、`WorldPos`、`WorldQuery`、`WorldSnapshot`。
- `api.interact`（18）：`ClickKind`、`ClickOp`、`ClickReceipt`、`ClickStatus`、`CloseReason`、`CloseReceipt`、`CloseStatus`、`CursorView`、`InteractionPort`、`InteractionSession`、`InteractionTarget`、`OpenPolicy`、`SessionState`、`SlotRole`、`TargetResolver`、`WindowIdentity`、`WindowSlot`、`WindowSnapshot`。
- `api.nav`（17）：`ControlLease`、`ControlOwner`、`InputEvent`、`InputKind`、`InputOwner`、`MoveKind`、`MovementPolicy`、`NavigationHandle`、`NavigationRequest`、`NavigationService`、`NavigationStatus`、`Path`、`PathNode`、`PlayerControl`（含嵌套 `Reason`）、`PlayerControlState`、`StandingSpot`、`SyntheticInputPort`。
- FQCN/record 组件/枚举顺序/接口签名按 **C03 终稿**（§2–§5）与 **C01 §2** 控制块落盘：25 个 record、14 个顶层 enum + 1 个嵌套 enum、8 个 interface。
- `OpenPolicy.standard()` = `100/40/3/false/true`；`MovementPolicy.standard()` = 全部 `MoveKind` + `20000/250/3/40/1.5/true`（`FLY` 仍由使用方按 `PlayerView.canFly && allowedMoves.contains(FLY)` 双重门禁）。
- record 只做值对象自保：非空引用/非负计数校验、`List.copyOf`、`LinkedHashSet` + `Collections.unmodifiableSet` 保序不可变、拒绝 null 元素；接口只声明方法，不写实现/状态机。

## 验证证据（命令 + 结果）

> 均为无头验证，在 TEMP 的纯 ASCII 构建镜像（真实 ASCII 目录副本 + ASCII `GRADLE_USER_HOME`）运行；实际任务为 `gradlew.bat ... --console=plain`。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 纯 API 编译（最终代码） | `gradlew.bat compileRtsApiJava rtsPureTest --console=plain` | `> Task :compileRtsApiJava`；`ScaffoldSmokeTest > pureClasspathHasNoMinecraft() PASSED`；`BUILD SUCCESSFUL in 24s` |
| 现有纯测试回归 | 同上（仅 P001 scaffold；P002/P003 无实现测试） | 1 个测试通过，失败 0 |
| 公共签名清点 | JDK `javap -classpath build/classes/java/rtsApi -p` 对 47 个顶层类型 | 47 个顶层 public 类型 = 25 record + 14 enum + 8 interface；`api.nav.PlayerControl$Reason` 为唯一嵌套 enum；产物 48 个 `.class`（47 + 嵌套），字段/访问器/方法签名与 C03/C01 一致 |
| 依赖边界 | 检查 `api/{world,interact,nav}` 全部 `import` | 仅 `java.util.*` 与 `com.gtnhrts.rts.api.{core,world,nav,interact}.*`；无 MC/Forge/LWJGL/Gson/JUnit/旧 `com.gtnhrts.*` |
| 值对象临时探针 | TEMP 中临时 `P003Smoke.java`（JDK 25 运行于纯 API classes，未入库） | `P003_SMOKE_OK`：standard 默认值、枚举顺序、集合不可变、未加载占位 `blockId=""`、空槽 `("",0)`、`Path.standingSpot=null` 失败路径、`NOT_SENT` 收据可空诊断码、`PAUSED` 不得带 lease、快照/策略集合不可变 |
| 静态卫生 | `git diff --check`、逐文件 BOM/UTF-8 与 import 扫描 | 无空白错误、无 BOM；源文件仅 ASCII |
| 实机 | — | **未实机**（纯 API 契约，无运行时/窗口/寻路行为；真实开窗/点击/游标/寻路归 P041/P045 等按 `04 K10` 记录） |

## 偏离与回执

```text
P003 完成回执
- 结论：DONE_WITH_CAVEAT
- 写集：47 个 api/{world,interact,nav} API 文件 + 进度交接文档；无越界源码
- 验证：compileRtsApiJava BUILD SUCCESSFUL；rtsPureTest 1 PASSED；javap 47 顶层类型签名核对；临时值对象探针 P003_SMOKE_OK
- 实机：未实机（纯契约，无运行时）
- 偏离：
  1) 包说明 §5 早期草图写 Confidence{SYNCED}，C03 终稿(§2)及 P029 实现口径均为 Confidence{OBSERVED}；按最高优先的 C03 落盘 CONFIRMED/OBSERVED/ESTIMATED/UNKNOWN。
  2) 包说明 §1 写“无方法体”，C03 §3/§5 明确给出 OpenPolicy.standard() 与 MovementPolicy.standard() 的工厂体；按 C03 实现两个 static 工厂。
  3) C03/P003 未逐一枚举 standard().allowedMoves；取全部 7 个 MoveKind，FLY 使用仍须 canFly 且策略包含 FLY。
  4) 按 P002 先例为值对象增加防御性拷贝与基本构造校验；对未确认/失败占位保持宽容（WindowIdentity.windowId=0/空描述串、WindowSlot/CursorView 空串 0、Path.standingSpot=null、diagnosticCode 可空）。
- 未解决：无契约缺口；总控已于 2026-12-24 16:28 通过 SSH 将含本包的 `rewrite-v2` 推送到 `origin`（`8a99c0e..b7305a8`）。
```

## 未完成 / 下一步

- 已在本地包分支提交；待总控合入 `rewrite-v2` 后，P004/P007/P012/P019/P029/P033/P039–P041/P044 等即可只依赖本包冻结 API 开工。
- 本包不写实现/测试；C03 §10 冻结的纯/无头/实机测试由对应实现包补齐。
- 给后继包：`api.world.*`、`api.interact.*`、`api.nav.*`；`PlayerControl`/`ControlLease`/`PlayerControlState`/`ControlOwner` 在 `api.nav`（P003），`TaskId` 仍来自 `api.core`（P002）。
