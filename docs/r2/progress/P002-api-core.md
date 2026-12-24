# P002 · API 核心：任务、指令、控制与命令 — 交接

> 后续更新（2026-12-24 16:29）：本包已随 `rewrite-v2` 推送到 `origin`；下文“仅本地/未推送”为合入当时记录，现远端已包含 P002。

- 状态：**DONE · 已合入本地 `rewrite-v2`**（分支提交 `98bceaf`、`d5b5b98`；合并提交 `e74fd6a`，2026-12-24 16:24）
- 分支：`pkg/P002-api-core`（从含 P001 的 `rewrite-v2` @ `6d22c23` 拉出）
- 最后更新：2026-12-24 16:20（Asia/Hong_Kong）
- 前置：P001 已合入；后继 P003–P007、P015、P017–P028、P104 等直接依赖本包 API
- 实际写集：`src/rtsApi/java/com/gtnhrts/rts/api/core/` 新增 31 个文件（1 个 `package-info.java` + 30 个公共类型，含 `CancelToken`）；另加本交接与总览（用户要求的进度文档）。未改任何构建/实现/旧代码文件。

## 交付内容

- **任务域**：`TaskId`、`TaskKind`、`TaskState`、`TaskSpec`、`TaskProgress`、`TaskFailure`、`TaskView`、`TaskAction`、`TaskOutcome`、`TaskGroup`、`TaskFilter`、`TaskContext`、`TaskDriver`、`TaskService`。
- **指令域**：`InstructionId`、`InstructionPolicy`、`Instruction`、`InstructionStatus`、`InstructionProgress`、`InstructionResult`、`InstructionContext`、`InstructionHandler`、`CancelToken`。
- **命令/恢复域**：`CommandId`、`CommandOrigin`、`RtsCommand`、`CommandContext`、`CommandResult`、`RtsServices`、`RecoveryReport`。
- FQCN、record 组件、枚举常量及顺序、全部接口方法签名与 C01 §2 逐字一致；接口只声明签名（`CancelToken.none()` 返回恒 false 的 lambda）。
- 值对象实现 C01/P002 §4 冻结的非运行时语义：UUID 严格 8-4-4-4-12 解析/小写 canonical；`isTerminal`/`isConfirmed`；`TaskFilter.all()`；`InstructionPolicy.query/world` 校验 `timeoutTicks>0`；`InstructionResult.running/terminal` 的状态/证据约束；record 构造非空/范围校验；Map 用 `LinkedHashMap` + `unmodifiableMap`、Set 用 `LinkedHashSet` + `unmodifiableSet` 保留迭代顺序，List 用 `List.copyOf`；全部拒绝 null 元素/值。
- **未写**：任务/指令/控制状态机、调度、账本、命令总线、恢复协调器、诊断/i18n、任何业务实现或测试替身；未新增测试源文件、未新增 `api.core` 以外的类型。

## 验证证据（无头）

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 纯 API 编译 | ASCII 镜像 `gradlew.bat compileRtsApiJava --console=plain` | `> Task :compileRtsApiJava`；`BUILD SUCCESSFUL in 24s`；`rtsApi` 输出 32 个 `.class`（`api/package-info`、`api/core/package-info` + 30 个公共类型，无匿名/内部类） |
| 公共签名清点 | `javap -classpath build/classes/java/rtsApi -public ...` 全部 30 类型 | 30 个顶层 public 类型 = 19 个 record + 4 个 enum + 7 个 interface（含 `CancelToken`）；无额外公共类型/内部类 |
| 依赖边界 | 检查 `api/core` 全部 `import` | 仅 `java.util.*`（54 行 import，全部 JDK）；无 MC/Forge/GTNH/旧 `com.gtnhrts`/Gson/JUnit/ArchUnit |
| 值对象行为探针 | TEMP 中临时 `Probe.java`，以 Microsoft JDK17 仅针对 `build/classes/java/rtsApi` 编译运行（未入库） | `P002 probe OK: 7 task actions, 30 core types`；覆盖 ID 非法格式/NPE、枚举终态/确认、Map 顺序与不可变、Set 顺序、TaskProgress/InstructionPolicy/InstructionResult 拒非法、TaskOutcome/CommandResult/RecoveryReport 构造 |
| 快速门禁 | ASCII 镜像 `gradlew.bat r2Check --console=plain` | `ScaffoldSmokeTest > pureClasspathHasNoMinecraft() PASSED`；`ScaffoldMcTest > minecraftClasspathAvailable() PASSED`；`BUILD SUCCESSFUL in 1m` |
| 实机 | — | **未实机**（纯 API 契约，无运行时/MC 行为；不启动游戏） |

> 按 P002 §8，`core.*` 业务测试归 P015/P017–P028 等实现包；当前仓库尚无 `com.gtnhrts.rts.test.core.*` 测试类，未伪造通过记录。TEMP 探针只作本包值对象自检。

## 回执

```text
P002 完成回执
- 结论：DONE
- 写集：31 个 api/core 文件（30 类型 + package-info）+ 进度交接文档；无越界源码
- 验证：compileRtsApiJava BUILD SUCCESSFUL；r2Check 2 个 scaffold 测试 PASSED；JDK-only imports；临时值对象探针通过
- 实机：未实机（纯契约无运行时）
- 偏离：无契约/签名偏离；按 §4 实现了必要的值对象构造校验与 static 工厂/枚举辅助方法
- 未解决：无；远端 GitHub 推送仍受凭据/网络限制，待有权限环境推送本地 rewrite-v2
- 后继接口：com.gtnhrts.rts.api.core 的 30 个类型；PlayerControl 系列在 api.nav（P003），SupplyClaim/Reservation 在 P004
```
