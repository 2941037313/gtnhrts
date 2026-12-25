# P130 · AI 对话状态机、工具注册、审批与取消 — 交接（部分实现，需总控裁决范围）

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `37a0695`，总控语言命名空间修复 `1df7ca6`**（最终 clean 分支 `pkg/P130-ai-core @ e72eca4`，提交 `8689706`/`1394d76`/`bd299e8`/`6de1e97`/`e72eca4`；2026-12-25 09:24 总控复核合入；独立 ASCII 镜像在含 P016 ArchUnit/CI、P024/P030 等最新主线实际运行 `compileRtsAddonsJava r2Check --no-daemon` BUILD SUCCESSFUL 1m6s，**564 PASSED / 0 FAILED** = 纯测试518（既有，123纯套件bad0）+ r2Test46（既有29 + P130新增17：AiCore6回归/ToolRequestMachine2/ApprovalBinding2/CancelService1/Idempotency2/Redaction3/ToolRegistry1，16 r2Test套件全绿）；compileRtsAddonsJava/compileTestJava通过。**总控发现并修复 P016 语言守卫阻断**：原 ai.core.lang 的24键均用 `rts.ai.*` 前缀、被 `LanguageFragmentTest` 以 `rts.ai.core.*`所有权拒绝；总控将 en/zh 全24键与 AiStore/ToolCircuitBreaker 中消息键引用统一改名 `rts.ai.core.*`（修复提交1df7ca6），重跑整树 r2Check全绿，未放宽任何门禁。原PARTIAL回执以下为历史过程，最终整改范围/证据见文末及本状态。**残余caveat（非阻断）**：真实Provider/HTTP/30工具映射/UI/P150不在P130；rtsAddons未入pureOutputs构建缺口仍在，P130六类/回归17项暂放src/test由r2Test执行，NEED_SHARED_CHANGE交P001/P016/P130另案；append旧版本不自动清理；物理损坏文件由P009恢复交互未单测（用DataStore故障注入覆盖）；自动持久化hook存储失败仅诊断不覆盖旧版/不回滚内存；AiCoreConfig读取适配器未在Gateway强制enabled门，P014/P132须集成检查；真实模块启用/缺token/MC测试留P014/P147；未实机/未联网/未打包，不声称完整r2Check由作者运行（由总控代跑）)。
- 分支 / worktree：`pkg/P130-ai-core` @ `.agents/worktrees/P130-ai-core`，基线本地 `rewrite-v2 @ 3e0500c`（已含 P018 合入，晚于派工 `2a46c1e` 仅其它包/文档）
- 执行者：豆沙（dsh-2）
- 交付文件：`src/rtsApi/java/com/gtnhrts/rts/api/ext/ai/**` 10 文件（package-info + ToolRisk/ToolRequestState/ConversationState/ToolCallRequest/ApprovalBinding/ApprovalDecision/AiToolSpec/LegacyToolMapping/CancelReceipt）；`src/rtsAddons/java/com/gtnhrts/rts/addons/ai/core/**` 9 文件（package-info + ToolRegistry/ApprovalService/ToolRequestMachine/CancelService/ConversationController/ToolGateway/AiStore/AiConversation）；`src/test/java/com/gtnhrts/rts/addons/ai/core/AiCoreTest.java` 1 个测试类6用例；本交接。共21文件（生产19+测试1+文档1）。未改既有/API/构建/P008/P025/P145/P009/P010，未新增 lang。

## 已实现

- API 值模型：风险枚举及派生审批要求（MUTATING/DESTRUCTIVE 必须，READ_ONLY/CONTROL 不需）；8态 `ToolRequestState`；9态对话枚举；请求/绑定/工具规格/旧工具映射/取消回执不可变记录及基本校验。
- `ApprovalService`：`hashCanonical(Map<String,String>)` 键排序 UTF-8 SHA-256（复用 P009 `ImportCodec.sha256`）；`bind` 生成含 approvalId/requestId/tool/target/quantity/scope/planHash/argsHash/player/session/expires 的绑定；`createPending`；`decide(...,humanChannel,now)` 仅 humanChannel=true 可批准/拒绝，过期/已用/重放拒绝；`consume` 原子单次，先查状态/过期，重算绑定逐字段 equals，不匹配 `APPROVAL_MISMATCH` 不消耗，成功后标记 USED，二次 `APPROVAL_REPLAY`。
- `ToolRegistry`：owner 前缀命名约束、拒绝 null/重复/未授权；注入 `Predicate<AiToolSpec>` 授权器，默认 deny-all；**未直接绑定 P025 PermissionService**（可把 `permissions.checkModule(new ModuleCheck(...)).allowed()` 包装为 predicate，但本包未写该适配器）。
- `ToolRequestMachine`：requestId 幂等（已有返回原状态，不重复建/不改审批）；read/control 自动 APPROVED 无审批；write 需 `requestWithApproval(req,approvalId,expires)` 建 PENDING，缺失/重复 approvalId 拒绝；只有 PENDING 经人工决定可 APPROVED/DENIED；模型/工具结果 `humanChannel=false` 无法自批；`beginExecute` 仅 APPROVED，写工具必须匹配原 approvalId 并原子消费绑定成功才 EXECUTING，read/control 直接 EXECUTING；只有 EXECUTING 可凭真实 terminal receipt SUCCEEDED/FAILED/UNCERTAIN 完成，迟到/重复回执丢弃，终态不再执行。
- `CancelService`：PENDING/APPROVED→CANCELLED（不提交），取消幂等；EXECUTING 仅置 cancelRequested、保持 EXECUTING，不撤回已发动作，后续真实回执仍可转终态；已终态不产生新动作返回 `ALREADY_TERMINAL`；未知请求空回执。
- `ToolGateway`：`CommandGateway.submit(request,requestId)` 注入端口；无网关→EXECUTING 后 FAILED `GATEWAY_UNAVAILABLE`；submit 抛异常/null→UNCERTAIN `GATEWAY_OUTCOME_UNKNOWN` 不重试不重发；明确拒绝→FAILED；accepted 但仅 HTTP202/EXECUTING→UNCERTAIN，只有回执明确 SUCCEEDED/FAILED/UNCERTAIN 才结束；不直接访问任务/预留/世界。
- `ConversationController`：IDLE→CALLING_PROVIDER→STREAMING→WAITING_APPROVAL/EXECUTING_TOOL→COMPLETED/CANCELLED/FAILED；工具轮次有界 `maxToolRounds`；stream partial 追加有界（65536字符）、`partialReply`、中断/取消保留已收部分且不标 COMPLETED；审批等待→批准→执行；工具成功后未达上限回 CALLING_PROVIDER，达上限 COMPLETED；失败/取消不再收分片。
- `AiStore`：仅内存投影，保存 requestId/tool/脱敏目标ref/quantity/scope/argsHash/planHash/state，不保留原始 args/plan/目标控制字符；`AiConversation` 仅摘要状态/轮数/partial 标志/哈希，不含 prompt/结果明文。
- 无 MC/HTTP/UI/真实线程/网络/System.out/随机/系统时钟；时间全部外部 `long nowMs` 注入。

## 验证

- ASCII 镜像 `%TEMP%\wt-p130-build`：`compileRtsApiJava compileRtsAddonsJava` **BUILD SUCCESSFUL in 2m12s**；后修订 ConversationController 再次编译通过。
- 测试实际放 `src/test/java/com/gtnhrts/rts/addons/ai/core/AiCoreTest.java`（见偏离）；`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.ai.core.*" --console=plain` → **BUILD SUCCESSFUL in 35s，6/6 PASSED / 0 FAILED**：风险/默认拒绝/读工具生命周期；写工具人工审批+逐字段绑定不符+过期/重放/拒绝；网关缺失/异常/202/终态回执；取消未提交/已提交/终态/重复；会话轮次上限/部分回复/取消保存；内存投影/摘要无原始敏感 args/plan。
- 未跑全量 rtsPureTest/r2Test（本包0纯测；全量基线由总控复核）；未 r2Check、未打包、未实机、无真实 provider/HTTP。

## 显著缺口 / NEED_SHARED_CHANGE（不可称完整 P130）

1. **测试命令与构建类路径缺口**：P130 §5 要求 `rtsPureTest --tests com.gtnhrts.rts.test.addons.ai.core.*`，但 `build.gradle.kts` 的 `pureOutputs` 仅 rtsApi/rtsCore/rtsAutoCore/rtsArchCore/rtsUiCore/rtsUiKit，**不含 rtsAddons**；放 rtsPureTest 编译找不到 addons 类。禁止改构建，故将6用例放 `src/test/java/com/gtnhrts/rts/addons/ai/core/AiCoreTest.java` 用 r2Test 跑绿；纯测试命令无法执行。需总控立构建变更（把 rtsAddons 加入 pureOutputs）或接受 r2Test 验收。
2. **P025 权限只到可注入 predicate，未完成真实适配**：P025 实际有 `core.perm.Capabilities.AI_TOOL`、`ModuleCheck`、`PermissionService.checkModule`，但无 P130 §2 所称 `api.ext.sec.ModulePermission/ModuleGrant`；本包写集不含 api.ext.sec，未自造。`ToolRegistry` 默认全拒，集成层须适配 P025 grant（含 AI_TOOL 白名单扩展）注入 predicate；未做完整 owner namespace 策略/动态 grant 变更验证。
3. **持久化未接 DataStore**：`AiStore` 仅内存脱敏投影，不写 `modules/ai/<scope>/` 数据信封、无 P009 Codec/恢复/跨进程/禁用保留重载；未使用 P009/P010。`AiConversation` 仅值摘要，无真实 provider/streaming 接入。
4. **未实现 P131–P133 外围**：无 ProviderClient/provider HTTP、ToolSink/CommandGateway 实现、30旧工具真实映射表（仅 `LegacyToolMapping` 值类型）、HTTP token≥128bit 校验、配置 key 声明/读取、`ai.core.lang` 语言键、UI/审批入口、命令桥接、审计 P150。已裁决 P145 四段键 `rts.ai.core.*` 未被本包消费；无配置默认关加载逻辑。未实现连续失败3次/60秒工具熔断、诊断 sink 上报、队列/线程有界（因无真实队列/线程）。无 P132 的 GET 写拒绝业务。
5. **旧工具映射仅 API 值类型**：未提供30工具表/未知拒绝/写入审批分类映射，归 P132 明确职责；`CancelService` 不调用 machine.cancelRequested getter，取消期间回执状态以真实完成保留；取消后的审批记录不退券/不删，仅不提交。
6. **测试仅1类6用例**：未拆 P130 §5 列出的 ToolRequestMachineTest/ApprovalBindingTest/CancelServiceTest/IdempotencyTest/RedactionTest/ToolRegistryTest 六类，未覆盖并发线程安全压力、DataStore恢复、真实P025授权、provider流式分片真实形态、MC默认关/启用/缺token测试。

## 回执

```text
P130 部分交付回执（豆沙）
- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `37a0695`，总控语言命名空间修复 `1df7ca6`**（最终 clean 分支 `pkg/P130-ai-core @ e72eca4`，提交 `8689706`/`1394d76`/`bd299e8`/`6de1e97`/`e72eca4`；2026-12-25 09:24 总控复核合入；独立 ASCII 镜像在含 P016 ArchUnit/CI、P024/P030 等最新主线实际运行 `compileRtsAddonsJava r2Check --no-daemon` BUILD SUCCESSFUL 1m6s，**564 PASSED / 0 FAILED** = 纯测试518（既有，123纯套件bad0）+ r2Test46（既有29 + P130新增17：AiCore6回归/ToolRequestMachine2/ApprovalBinding2/CancelService1/Idempotency2/Redaction3/ToolRegistry1，16 r2Test套件全绿）；compileRtsAddonsJava/compileTestJava通过。**总控发现并修复 P016 语言守卫阻断**：原 ai.core.lang 的24键均用 `rts.ai.*` 前缀、被 `LanguageFragmentTest` 以 `rts.ai.core.*`所有权拒绝；总控将 en/zh 全24键与 AiStore/ToolCircuitBreaker 中消息键引用统一改名 `rts.ai.core.*`（修复提交1df7ca6），重跑整树 r2Check全绿，未放宽任何门禁。原PARTIAL回执以下为历史过程，最终整改范围/证据见文末及本状态。**残余caveat（非阻断）**：真实Provider/HTTP/30工具映射/UI/P150不在P130；rtsAddons未入pureOutputs构建缺口仍在，P130六类/回归17项暂放src/test由r2Test执行，NEED_SHARED_CHANGE交P001/P016/P130另案；append旧版本不自动清理；物理损坏文件由P009恢复交互未单测（用DataStore故障注入覆盖）；自动持久化hook存储失败仅诊断不覆盖旧版/不回滚内存；AiCoreConfig读取适配器未在Gateway强制enabled门，P014/P132须集成检查；真实模块启用/缺token/MC测试留P014/P147；未实机/未联网/未打包，不声称完整r2Check由作者运行（由总控代跑）)。
- 分支/提交：pkg/P130-ai-core，基线3e0500c，提交见git log（本文件同提交/后续docs）
- 实际文件：API ext.ai 10 + addons.ai.core 9 + r2Test AiCoreTest 1 + 本交接 =21；无既有/构建修改，无lang
- 验证：compileRtsApiJava compileRtsAddonsJava成功；r2Test --tests com.gtnhrts.rts.addons.ai.core.* 6/6 PASSED；rtsPureTest未能编译addons测试因pureOutputs不含rtsAddons
- 已实现：风险/审批绑定SHA256/人工单次原子消费/状态机/取消/网关fail-closed/对话界/内存脱敏投影
- 未完成：真实P025授权适配与ai白名单、P009 DataStore持久化、Provider/Gateway实现、P145四段配置消费、lang、熔断/诊断、六类测试拆分等（见handoff缺口）
- 实机：未做；未联网/真实provider/HTTP；未打包
- 给后继：P131/P132注入Gateway/Provider并适配P025 PermissionService：permissions.checkModule(new ModuleCheck(new ModuleId(spec.owner()),Capabilities.AI_TOOL, owner+"/ai-tools/"+name)).allowed()包装ToolRegistry predicate；迁移AiStore到P009信封；补全核心职责后再申请完整验收
```

## 2026-12-24 21:33 追加整改（状态 PARTIAL_IN_PROGRESS）

- 总控裁决：子集不按完整P130验收、不回退、不合并为完成；保留有效基础，要求补齐①P025真实授权②P009持久化+P010③熔断④配置/语言/模块边界⑤六类测试。P131/P132/P133/P150真实Provider/HTTP/30工具映射/UI不属P130缺失。
- **已完成优先① P025真实授权适配**：`ToolRegistry` 不再使用可注入 Predicate；主构造 `ToolRegistry(PermissionService)` 通过真实P025 `DefaultPermissionService.checkModule(new ModuleCheck(new ModuleId(spec.owner()), Capabilities.AI_TOOL, namespace))` 授权。`ai` owner 使用基线已有 namespace `rts.ai/tools/<name>`，其他模块使用 `<owner>/ai.tools/<name>`；注册前还强制工具名以 `<owner>.` 开头、拒绝 null/重复名（不覆盖），未注入PermissionService时默认拒绝。记录稳定 `denialCodes()`（P025 reason codes，无原始参数/异常文本）。默认无参 `ToolRegistry()` 全拒。
- **测试证据更新**：`AiCoreTest.riskRegistryAndReadToolLifecycle` 改用真实 `PermissionPolicyAssembler` + `DefaultPermissionService`、known modules core/ai/exploration；验证 ai 的4个工具获 AI_TOOL 成功注册；unknown module `RTS-PERM-002` 拒绝、无AI_TOOL授权的 exploration `RTS-PERM-001` 拒绝、owner前缀不匹配拒绝、重复名不覆盖返回false、默认无服务全拒。定向 `r2Test --tests com.gtnhrts.rts.addons.ai.core.*` → **BUILD SUCCESSFUL in 48s，6/6 PASSED**（仍单一 AiCoreTest 类，测试拆分待补）。
- **仍未完成（继续在同分支）**：②AiStore接P009 DataStore信封/恢复/scope隔离/损坏写失败fail-closed/P010诊断；③注入Clock连续3次或60s熔断/诊断/新requestId只读重试策略；④P145四段配置纯适配（`rts.ai.core.enabled/model/maxToolRounds/port`默认关、secret仅代称）、en_US/zh_CN `ai.core.lang`、模块禁用/卸载CANCELLED/UNCERTAIN注入逻辑；⑤拆 Six 测试类覆盖 §4 全边界。构建缺口仍为 NEED_SHARED_CHANGE：`pureOutputs` 不含 rtsAddons，测试暂置于 `src/test/.../addons/ai/core/**` 用 r2Test，不改 build。未实机/未联网/未打包/未全量r2Test/未r2Check；不可按完整P130验收。

### 21:37 追加：②AiStore P009 投影（未完成验收）

- `AiStore` 已增加主构造 `AiStore(DataStore, ScopeId, DiagnosticSink)`，通过 P009 `DataStore.handle(new DataKey(scope, NO_DIMENSION, "ai-state", "req-<sha256前32>"), CODEC)` 持久化脱敏 `StoredRequest`（requestId/tool/targetRef派生哈希/quantity/scope/argsHash/planHash/state），**不保存原始 args/plan/prompt/result/token**；`reload()` 经 `DataStore.list(scope,NO_DIMENSION,"ai-state")` 重建投影，遇到加载异常/损坏记录记录 corruptNames；保存使用上一成功checksum CAS，失败/损坏记录拒绝写并仅发稳定诊断 `RTS-AI-001/002/003`（P010 `DiagnosticSink.emit`，messageKey/脱敏record名，seq/atMs由sink填），不更新内存投影。无参 `AiStore()` 保留纯内存旧测试兼容，集成必须用P009构造。
- **限制/未完成**：仅编译与既有6用例回归通过（BUILD SUCCESSFUL 28s），**尚未补P009持久化roundtrip/重启/作用域隔离/失败注入测试**；`reload()` 后没有当前 envelopes checksum，重启后首次更新已存在request会按CAS fail-closed发RTS-AI-001（不覆盖旧数据，但需后续用P009 checksum/备份API或恢复入口解决可更新性）；`reload()` checksum/save失败路径未经实测，可能存在实现缺陷。`AiStore` 仍未被 `ToolRequestMachine` 自动调用，需要集成层显式save各状态。故②只算进行中，不宣称完成。③④⑤仍未实现。定向 r2Test 6/6；未实机/未全量。
- 上述 checksum/可更新性 WIP 限制已在本轮通过 append-only version key 解决，见下节。

## 2026-12-25 09:10 整改完成回执（DONE_WITH_CAVEAT · 待总控复核）

按总控范围裁决补齐①–⑤，保留原有效基础；分支 `pkg/P130-ai-core` 基于 `6de1e97` 追加提交（新建/改测试与类，不改已提交历史）。

1. **真实P025授权（已完成）**：`ToolRegistry(PermissionService)` 真实 `checkModule(AI_TOOL, namespace)`，ai=`rts.ai/tools/<name>`、其他=`<owner>/ai.tools/<name>`；强制owner前缀、重复/越权/未知模块/无AI_TOOL拒绝、默认全拒、`denialCodes`稳定码。真实 `PermissionPolicyAssembler+DefaultPermissionService` 测试覆盖4工具获准、RTS-PERM-001/002、前缀不匹配、重复不覆盖；无自造 api.ext.sec。
2. **P009持久化/脱敏/P010诊断（已完成并测试）**：`AiStore(DataStore,ScopeId,DiagnosticSink)` 使用 `ai-state` kind，append-only版本键 `req-<sha256(requestId)前32>-<8位版本>`；每状态变更保存新版本，避免 reload 后当前checksum不可得问题，失败不覆盖旧版本；`reload/list` 恢复最新有效版本，按 scope/kind 隔离，损坏或加载异常hash标记 fail-closed 拒绝该hash后续写入；保存异常/不可用拒绝写且不更新投影；P010 `DiagnosticSink.emit` 仅稳定诊断 `RTS-AI-001/002/003`、messageKey、request hash，无原始值/异常文本。`ToolRequestMachine` 增加可选 `(ToolRegistry,ApprovalService,AiStore)` 构造，并在创建/审批/开始执行/完成/取消/模块禁用状态变化后自动 `store.save`（存储失败只发诊断不覆盖旧值，内存状态照常迁移，存储一致收敛由上层读取最新成功版本/重试）。
3. **熔断/失败隔离（已完成并测试）**：新增 `ToolCircuitBreaker(Clock,DiagnosticSink)`，每工具60s窗口连续3次失败开启60s（`allow/isOpen/opensUntil/failuresInWindow/recordSuccess/recordFailure`），注入 `java.time.Clock` 无墙钟/线程；开闸发 P010 诊断 `RTS-AI-004` 仅一次。`ToolGateway` 增加可选 breaker 构造：开闸前不启动提交/不消费审批，返回 `CIRCUIT_OPEN`；网关异常/null→UNCERTAIN计失败；拒绝→FAILED计失败；真实回执 SUCCEEDED→clear failure；其他工具/审批不受影响；无自动重试，已UNCERTAIN/FAILED终态拒绝重复执行。写工具需新approval+新requestId由机器约束；只读新requestId由调用方创建，未实现自动重试队列。
4. **配置/语言/模块边界（已完成并测试）**：`AiCoreConfig(ConfigService)` 只读 P145 已裁四段键：`rts.ai.core.enabled`(默认false)、`model`(默认gpt-4o-mini)、`maxToolRounds`(默认6，范围1–16收敛)、`port`(默认25575，合法1024–65535否则默认)；secret仅 `secretConfigured("rts.ai.apiKey"/"rts.ai.token")` 布尔，不读取明文；配置异常 fail-closed 返回默认关闭。`ToolRequestMachine.setModuleEnabled(false)`：PENDING/APPROVED→CANCELLED；EXECUTING→UNCERTAIN仅供核对；终态保持；禁用期间新请求返回CANCELLED不登记；`setModuleEnabled(true)` 仅恢复接收新请求，不复活旧任务；输出 `states()` 供核对。语言 `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ai.core.lang` 各24键（审批/工具/取消/不确定/partial/存储/熔断/模块禁用），键集与U+同键，全量纯测包含语言守卫通过。真实模块生命周期/配置注入留P014/P115；本包只提供纯适配器/注入状态逻辑。
5. **测试拆分与覆盖**：`src/test/java/com/gtnhrts/rts/addons/ai/core/`：`ToolRequestMachineTest`(2)、`ApprovalBindingTest`(2)、`CancelServiceTest`(1)、`IdempotencyTest`(2)、`RedactionTest`(3，含P009 roundtrip/新实例恢复/scope隔离/磁盘无明文扫描/故障注入/熔断时窗/配置适配)、`ToolRegistryTest`(1)，加保留的原回归 `AiCoreTest`(6) 与 helper `AiTestFixtures`。定向 `r2Test --tests "com.gtnhrts.rts.addons.ai.core.*"`：**17/17 PASSED**，BUILD SUCCESSFUL；全量 `r2Test`：**46 PASSED/0 FAILED**（原29+本包17，16套件全绿）；全量 `rtsPureTest`：**381 PASSED/0 FAILED**（96套件，含双语语言守卫，无回归）。
- **仍披露/非阻断限制**：测试用真实P009 DataStoreImpl+NioStoreFileOps+@TempDir但无真实MC/网络/Provider/UI；真实Provider/HTTP/30工具映射归P131/P132/P133/P150不补。`AiStore` append-only 旧版本不自动清理（保留审计/恢复，未来可P009 prune）；损坏物理文件时P009自身恢复/quarantine与AiStore重载交互未用真实损坏文件单测（本轮用DataStore代理注入加载/保存失败验证 fail-closed 与旧投影保留）；自动持久化 hook 在存储失败时不回滚内存状态机，但不会把失败状态写入覆盖旧版本。熔断是工具级失败次数窗口，不计模型/provider token失败；只读工具新requestId重试由调用方发起、无自动重试线程。配置适配器提供读取但未强制ToolGateway在enabled=false时拒绝（由P014/P132集成层调用enabled gate）；MC默认关/缺token/真实模块接线未测，留P016/P014/P150。构建 `pureOutputs` 缺口仍 NEED_SHARED_CHANGE，测试全放 src/test 用 r2Test，不改 build。未实机/未联网/未打包/未跑r2Check；不虚称r2Check通过。

最终状态：**DONE_WITH_CAVEAT（P130纯逻辑/范围整改完成，待总控独立复核合入；仍不计已合入直到复核通过）**。

## 安全加固补记 · P150 F-150-11 token兼容别名一致性（2026-12-25 晚班，同包整改不计新包，待终审/独立复审）

- 分支 `pkg/P130-token-alias-fix`，创建基线 `045abb3e`（代码含P132安全加固canonical优先/legacy回退与P010 Redactor加固）；提交见 git log。只改原P130 `src/rtsAddons/java/com/gtnhrts/rts/addons/ai/core/AiCoreConfig.java` + 同包 `src/test/java/com/gtnhrts/rts/addons/ai/core/TokenAliasConfigTest.java` 3 @Test + 本补记。未改P132/API interface/build/P009/他包/语言；不写/打印token值。
- **改动**：新增常量 `LOCAL_TOKEN_KEY="rts.ai.token"`、`LEGACY_HTTP_TOKEN_KEY="rts.ai.httpToken"`。`localTokenConfigured()` 仅表达存在性，不验证强度：ConfigService-only路径先查canonical再查legacy，任一`secretConfigured`为true则true；secret探测异常单独catch不泄异常，并可继续回退legacy（apiKey existence同样独立catch）。新增可选构造 `AiCoreConfig(ConfigService, SecretStore)` 精确探测实际SecretStore（客户端可注入与P132同一store）：canonical读取非null且非`isBlank`→true；否则读legacy，仅非null非blank→true；读取异常按缺失；canonical弱值非blank仍计configured=true（存在性）但不声称强，P132据强度决定是否启动；空白canonical不遮蔽legacy回退。
- **测试3**：`configOnlyPresenceChecksCanonicalAndLegacyAliasWithoutClaimingStrength`覆盖canonical only/legacy only/both/空canonical+legacy/weak canonical+legacy/absent/empty legacy；`exactSecretProbeMatchesP132StartupForCanonicalLegacyBothBlankWeakAndAbsent`使用同一Store同时驱动AiCoreConfig与真实AiHttpServer.start/port，逐例验证 absent(cfg false,不bind)、canonical强(true,启动)、legacy强(true,启动)、both(true,启动)、canonical空白+legacy(true,回退启动)、empty canonical+legacy(true,启动)、weak canonical+strong legacy(true存在但不启动，未被legacy救)、weak canonical only(true存在但不启动)、whitespace canonical only(false,不bind)、empty legacy false；Settings.toString无token值。`secretReadFailureFallsBackWithoutLeakingOrDeletingOtherConfig` canonical读取异常回退legacy，不泄漏异常/值。既有 `RedactionTest`3保留含原`configAdapterUsesAdjudicatedFourSegmentKeysDefaultsClosedAndSecretExistenceOnly`通过。
- **验证**：定向 `r2Test --tests "com.gtnhrts.rts.addons.ai.core.RedactionTest" --tests "com.gtnhrts.rts.addons.ai.core.TokenAliasConfigTest"` 6/6 PASSED（Redaction3+新3，BUILD SUCCESSFUL 26s）。最终整树见回执（rebase最新主线后 `r2Check --no-daemon`）。
- **Caveat/NEED_SHARED_CHANGE(API)**：`ConfigService`只暴露`secretConfigured`布尔且`ConfigServiceImpl`底层`SecretStore.isConfigured`对空白串按非空视为true；仅用单参`AiCoreConfig(ConfigService)`无法区分“canonical为空白/纯空白且legacy不存在”与“canonical真实存在”，因此该单参路径是保守存在性（canonical boolean优先），精确空白语义须用新增双参构造注入实际SecretStore（已测）；未改ConfigService/SecretStore接口或P145实现。P132实际读取不做强度验证的强度反例仍为P150复审F-150-06残余，本hotfix不关闭。未实机/未打包；API新增常量/重载供审查。
