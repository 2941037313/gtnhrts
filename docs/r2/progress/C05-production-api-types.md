# C05 §2 · 执行侧公共 API 类型落盘（前置整改，不计编号包数）

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `8ca8d980`（公共契约前置整改，不新增编号包数）**；最终clean分支 `pkg/C05-production-api-types @ 06fe02a8`（基9e31ec0d；提交 `af1adb9f` feat 44类型/`8024d85d` test/`140b2886`+`06fe02a8` docs）；旧分支不动；2026-12-25 22:43 总控复核合入。总控fresh ASCII镜像实际 `compileRtsApiJava compileRtsPureTestJava r2Check --no-daemon` BUILD SUCCESSFUL 2m7s，**1842 PASSED/0 FAILED** = 纯1080（既有1076+C05 ProductionApiContractTest4；251纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test762（既有含P039 hotfix7/P107/P041/P142等）；与面包旧基1068+743+4=1815一致无回归（差为已合主线增量）。相对合并基线46路径全新增=44 rtsApi api.plan顶层public类型（20 record+18 enum+6 interface）+1 rtsPureTest契约测试4+Pure+本交接；无既有C04类型/API签名/实现/build/他包修改。**唯一erratum经总控批准并写入C05契约**：`DispatchDecision(Optional<String> stationId, boolean waitRequired, String reasonCode)`，原名wait非法（record accessor与Object.wait冲突）；字段位序/boolean类型/其余stationId/reasonCode/MachineRunPort.dispatch签名不改；下游一律waitRequired()。其余43类型按C05 §2无改名/无遗漏；验证reflection 44/4测试/不可变copyOf/非空非负/一致性/PassiveLine.predictable true拒绝/Ae2Request.confirmed>requested拒绝/nullable与Optional规则全绿；仅契约数据/接口，无状态机/错误码/实现、未实机/未打包/无独立reviewer仅总控复核。后续P068/P069等消费本公共类型不再缺类；未实现业务不计完成。
- 最终工作基线：本地/远端 **`rewrite-v2@9e31ec0d`**（最新；含 P041/P107/P142 等合入，最新文档/docs治理同 tip；代码含 `6d96a188`）。初始工作基线为 `a166b817`（含 P041），终验前已 rebase 到最新基线，无冲突；`a166b817..9e31ec0d` 未改 C05/api.plan 既有类型或本任务新增文件。
- 来源：`docs/r2/contracts/C05-生产执行、产线、AE2-LP契约.md` §2 冻结类型。仅新增 `src/rtsApi/java/com/gtnhrts/rts/api/plan/**` 44 个顶层 public 类型 + `src/rtsPureTest/java/com/gtnhrts/rts/test/api/plan/ProductionApiContractTest.java`；不改既有 C04 类型/API签名/实现/build/他包。
- 类型清单（一文件一顶层 public 类型）：
  - 20 records：ProductionQueue、QueueEntry、ProductionOrder、StageRun、MachineRun、PlanDeviation、OutputOwner、Receipt、OutputPolicy、SharedGroup、PortClaim、LineBinding、ExternalIoBinding、PassiveLine、Ae2Request、LpOrder、ToolJob、CancelReport、DispatchDecision、CollectionResult。
  - 18 enums：QueueEntryState、OrderState、StageState、MachinePhase、ReceiptKind、ReceiptStatus、OutputDisposition、TailingsDisposition、SharedKind、ClaimKind、ClaimState、LineMode、IoRole、Ae2RequestKind、Ae2RequestState、LpOrderState、ToolOperation、ToolJobState。
  - 6 interfaces：QueueService、ProductionDriver、PortScheduler、MachineRunPort、Ae2Port、LpPort。
- 校验口径：字段顺序/类型与 C05 §2 一致；record 全部拒绝 null 必填字段并 `List.copyOf`/`Map.copyOf`/`Set.copyOf` 防外部可变引用；字符串码/ID非空、计数/tick/index/version 非负、map 数值非负；`PassiveLine.predictable` 必须 false；`Ae2Request.confirmed<=requested`；`selectedEntryId`/`continuationOf`/`fluidKeyOrNull`/`blockerCode` 可为 null；Optional 字段要求非 null 容器。无新增契约字段、无别名、无新实现类。

## 契约歧义/裁决（已获总控批准）

- C05 §2 写 `record DispatchDecision(Optional<String> stationId, boolean wait, String reasonCode)`；record 组件名 `wait` 被 javac 拒绝（“记录组件名称 wait 非法”，与 `Object.wait()` final void 冲突）。**无法以 record 原样保留 `wait`**。已向总控山楂早报；**总控裁决（a125 回复）接受改为 `boolean waitRequired`**：字段顺序保持 `Optional<String> stationId, boolean waitRequired, String reasonCode`；其余 `stationId/reasonCode`、接口方法签名、record 语义均按 C05 原样，不改 final class/不删字段/不改顺序。**P078/P073 等下游一律用 `waitRequired()`**；待 C05 文档正式修订。测试反射清单与交接明确记录此 erratum；其余 43 类型无改名。
- 其他 43 类型与 C05 §2 逐项名称/字段核对无缺漏；无其它编译冲突。

## 验证（独立 ASCII 镜像 `%TEMP%\r2-c05-api`，离线共享 cache，基线 a166b817）

- 定向：`rtsPureTest --offline --tests "com.gtnhrts.rts.test.api.plan.ProductionApiContractTest"` → **BUILD SUCCESSFUL，4 tests/0 fail/0 err/0 skip**（覆盖44类型存在与record字段顺序/枚举常量顺序/接口方法签名、代表record不可变性/防御copy/null元素、代表非空非负一致性校验、Optional/nullable语义）。
- 整树：`r2Check --offline --no-daemon --console=plain` → **BUILD SUCCESSFUL in 4m49s，1815 PASSED / 0 FAILED**：`rtsPureTest` 249类/1072（基线248/1068 + 本任务1类4）+ `r2Test` 170类/743（基线不变）；P016 ArchUnit/语言/源守卫全绿。
- 未实机/未打包/未改 build/CI/共享契约文件/其他API；未自行 merge/push。未做 C05 §3 状态机/实现/错误码；仅契约类型前置。
