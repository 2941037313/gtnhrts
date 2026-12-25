# DevTools（P141）— 回放、故障注入与脱敏轨迹

> 状态：DONE_WITH_CAVEAT（纯模型/可注入 devtools 会话），待总控复核；默认关闭，无真实世界动作/网络/破坏。

## 边界与组成

- `core.replay`（纯 Java，无 MC/线程/墙钟/IO）：
  - `ReplayEvent(seq,tick,kind,source,target,payloadDigest,redactedFields)`、`ReplayTrace`：版本1 JSONL、内容摘要、严格序号/单调 tick；`fromJsonl` 过新版本/未知事件/序号缺口/损坏拒绝。
  - `ReplayClock`：手工 epoch/tick/nanos；`ReplayPlan(scenarioId,seed,faults,initialEpochMillis)` + 固定 ID/种子序列。
  - `TraceRedactor`：P010/C09 风格确定脱敏；敏感键（token/secret/password/apiKey/auth/cookie/credential/chat/message/seed/player/username/address/server/host/ip/坐标）值或键遮挡，坐标键直接移除；URL/IP/邮箱/绝对路径/Bearer/私钥标记值→`***`；`messageKey`/`operationKey` 保留；字段按 key 排序哈希。
  - `ReplayPlayer`：只读折叠轨迹成确定性结果；真实回执才结束，迟到回执丢弃；取消仅未提交/已提交标记，不复活；未知事件拒绝。`TraceDiff` 输出有序人类可读差异。
  - `FaultKind` 16种、`FaultSpec(atTick,kind,target,count)`：按 tick/target/exhaust budget 注入，文件/磁盘失败回滚且保留状态、网络超时/断连→UNCERTAIN、窗口错/复用/游标→NEEDS_ATTENTION、取消/急停不重放、模块缺类/版本不符拒绝，不制造假成功。
- `addons.devtools`：
  - `DevtoolsModule`：默认关闭；关闭时无 recorder/无订阅/无线程；`enable()` 才 attach DomainEventBus，`disable()` unsubscribe 并清空 recorder 引用；`emitDiagnostic` 关闭时丢弃不采集。
  - `TraceRecorder`：有界环形缓冲（默认10k），溢出丢最旧并计数；`attach/detach/snapshot/clear`；实现 P010 `DiagnosticSink` 桥接为 diagnostic 事件；只记录脱敏元数据/哈希；不写盘、不上传。
  - `ReplayController`：显式 `export(traceId,confirmed)` 要求确认+大小上限返回脱敏 JSONL 字符串（默认1MiB）；`replay` 仅纯 Player。不自动落盘/上传。
  - `FaultInjector`：显式故障预算消耗；不打开套接字、不破坏真实文件/世界。
  - `DevtoolsView` 只读缓冲状态；`DevtoolsCommand` 纯 `/rts2 dev` 解析（record/stop/export/replay/fault），关闭返回 `DEVTOOLS_DISABLED`，export 无确认返回 `CONFIRM_REQUIRED`；未注册 Forge 命令、无 UI。

## 数据/隐私

- 轨迹只存结构化元数据、字段白名单过滤后的脱敏值、SHA-256 摘要；原始 token/地址/种子/聊天/坐标/消息/玩家名不进圆环或 JSONL。
- 无持久化写路径；若集成层将 `export` 返回的 JSONL 写入 `modules/devtools/traces/<id>.jsonl`，须显式确认/大小上限/保留策略由 P147/P014 接线。
- 真实采集仅辅助证据；`ReplayPlayer` 的纯模型回放/注入结果不是实机证据。

## 已实现验证 / 未实机

- 纯测试：`ReplayTraceTest` 3、`ReplayPlayerTest` 3、`FaultDeterminismTest` 3，共9。
- r2Test：`DevtoolsModuleTest` 2（默认关无订阅/开启采集/诊断脱敏/醒停/确认/大小上限/命令隐藏）、`TraceRecorderTest` 2（环形丢弃计数/脱敏/确定预算），共4。
- 命令见下；所有验证为ASCII镜像无MC运行/无真实玩家存档/无网络/无真实文件破坏；未实机、未打包、未跑r2Check。

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.replay.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.devtools.*" --console=plain
```

## 后续接缝 / 已知限制

- P141 写集无语言文件；`DevtoolsCommand` 返回的 `rts.devtools.*` messageKey 尚未有 en_US/zh_CN 文本（需 P011/总控另配语言所有权文件或后续映射）。
- 无 addons 的 Forge 模块注册/真实模块默认开关 manifest；`DevtoolsModule` 为纯生命周期对象，默认关闭由装配层不创建/不 enable 实现，未改生产/boot/命令分发/权限；真实 `/rts2 dev` 管理员权限和确认 UI 留后继。
- `ReplayPlayer` 仅纯元数据状态机/fake 语义，不驱动真实 P018 TaskService/P020 InstructionExecutor/P022 recovery；未验证真实任务/指令与记录结果完全一致（需P147集成场景）。故障注入为纯模型/显式预算，不实际注入磁盘/网络/窗口。
- `DevtoolsModuleTest` 用真实 `InMemoryEventBus` 验证订阅/退订与诊断桥；无MC实例、无真实玩家数据、无自动化实机采集。
- `core.replay` 新类无静态可变状态；`TraceRecorder` 同步锁内只做有界内存操作/哈希，无后台线程/定时器/网络/IO。
