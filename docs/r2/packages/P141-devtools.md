# P141 · 回放、故障注入、确定性运行与诊断采集

| 字段 | 值 |
|---|---|
| 包 ID | P141 |
| 名称 | 回放、故障注入、确定性运行与诊断采集 |
| 模块 | 可选 DevTools |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-L |
| 顺序 | 见 `03` |
| 前置包 | P010、P013、P022、P026 |
| 后继影响 | P147（诊断/场景复现）、P150（安全）、P142（基准） |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/devtools/**`；`src/rtsCore/java/com/gtnhrts/rts/core/replay/**`（纯回放模型）；`src/rtsPureTest/java/com/gtnhrts/rts/test/core/replay/**`；`src/test/java/com/gtnhrts/rts/addons/devtools/**`；`docs/r2/devtools/**` |
| 完成后仓库状态 | `devtools` 默认关闭；可记录/回放事件/指令/收据/诊断；可注入时钟/故障/断网；不改变正常生产路径；不自动上传 |

## 1. 目的与四层边界

**做什么**：为 R2 提供开发/支持工具：记录脱敏事件流（任务/指令/收据/窗口/诊断/模块）；按固定时钟/随机/ID 回放；注入故障（文件写失败、窗口延迟/拒绝/复用、网络超时、磁盘满、取消/断开）；输出可读轨迹与差异；支持确定性复现测试夹具。

**不做什么**：不改变正常执行路径（仅 `devtools` 模块启用时挂接）；不提供玩家作弊/加速/自动点；不记录密钥/服务器地址/聊天/种子/精确坐标（遵守脱敏）；不自动上传；不替代 P010 诊断导出；不测/实现团队/服务端；不在生产默认开启；不绕过指令/预留/收据直接造成功。

**以什么形式**：`core.replay` 纯模型（事件/轨迹/时钟/故障计划）；`addons.devtools` 采集/回放/注入/查看；`devtools` 模块默认关；数据写 `config/gtnhrts/r2/modules/devtools/`；轨迹导出脱敏；回放默认只读/不执行世界动作（可替换平台端口用于测试）。

**做到什么程度**：事件有序/可校验哈希；回放可复现相同任务/指令结果；故障注入导致预期失败/暂停/未知，不假成功；不注入真实网络/真实破坏；轨迹不含敏感；可在无头测试中复现“窗口复用/部分完成/重登/取消”；开关关闭时无采集开销/线程。

## 2. 上下文包

- `02` §14（线程/失败隔离）、`04` §3.3（测试夹具/故障）、`C01/C03/C08/C09`（事件/窗口/脱敏/数据）、`09` ADR-15/16、`08` 测试缺口。
- `P010` 诊断、`P013` 测试夹具、`P022` 恢复、`P026` 事件、`P029–P049` 交互/仓储、`P050–P078` 生产、`P147` 场景。
- 不读旧 `dev/` 作为实现；只参考场景。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/replay/{package-info,ReplayEvent,ReplayTrace,ReplayClock,ReplayPlan,ReplayPlayer,FaultSpec,FaultKind,TraceRedactor,TraceDiff}.java
src/rtsAddons/java/com/gtnhrts/rts/addons/devtools/{package-info,DevtoolsModule,TraceRecorder,ReplayController,FaultInjector,DevtoolsCommand,DevtoolsView}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/replay/{ReplayTraceTest,ReplayPlayerTest,FaultDeterminismTest}.java
src/test/java/com/gtnhrts/rts/addons/devtools/{DevtoolsModuleTest,TraceRecorderTest}.java
docs/r2/devtools/{README.md,scenarios.md}
```

**禁止**：不改生产模块行为/默认路径；不默认开启；不写真实玩家数据；不记录敏感；不注入真实网络/破坏；不绕过 `InteractionPort`；不新增依赖；不改 build/CI；不写团队/服务端。

## 4. 设计要点

- **事件**：`ReplayEvent(seq, tick, kind, source, target, payloadDigest, redactedFields)`；只记录结构性/脱敏字段；不存原始 token/服务器地址/种子/聊天/精确坐标；敏感值替换为 `***`；`TraceRedactor` 统一规则与 P010/C09 一致。
- **采集**：Devtools 安装时订阅 `DomainEvents`/诊断；仅记录事件元数据；有界环形缓冲（默认 10k 事件）；导出为 JSON/JSONL（脱敏）；关闭时零订阅/零线程。
- **回放**：`ReplayPlayer` 用记录事件/固定时钟/固定 ID/顺序随机源驱动纯状态机或 fake 端口；不执行真实世界动作；断言任务/指令/收据/诊断与记录一致（或差异可解释）；对未知事件/版本过新报错。
- **故障**：`FaultKind`：文件写失败/磁盘满/读损坏、窗口延迟/拒绝/错窗/窗口号复用/游标变化、容器部分变化/未确认、网络超时/断连、取消/急停、模块缺类/版本不符；`FaultSpec(atTick, kind, target, count)`；只在测试/回放/显式 devtools 会话生效；不随机不可控。
- **确定性**：固定 `ReplayClock`/`IdGenerator`/`RandomSource`/`DirectExecutor`；事件顺序按 tick/seq；不依赖真实墙钟/线程调度；同一轨迹回放结果稳定。
- **命令/查看**：`/rts2 dev record|stop|export|replay|fault ...`（仅 devtools 启用；权限）；导出需确认；不在普通玩家默认暴露。
- **数据**：`modules/devtools/traces/<id>.jsonl` 脱敏；`/rts2 dev` 不写任务/库存；不自动清理（用户显式删）。
- **与 P147**：场景失败时附轨迹（脱敏）+ 复现步骤；不把轨迹当实机证据（unless 真实采集）。

## 5. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 默认关闭 | 无采集/无线程/无命令暴露；核心照常 |
| 2 | 开启后 | 仅记录脱敏元数据；有界缓冲；可停 |
| 3 | 轨迹含敏感 | 脱敏/拒绝导出；不写地址/token/种子/聊天/精确坐标 |
| 4 | 回放真实世界 | 不执行；仅 fake/纯状态；避免破坏存档 |
| 5 | 回放版本过新/缺事件 | 报错；不猜测/不静默补 |
| 6 | 注入窗口错窗/复用 | 操作拒绝/不确定；不重放；任务进 NEEDS_ATTENTION |
| 7 | 注入文件失败/磁盘满 | 不覆盖/不丢数据；报告；回滚 |
| 8 | 注入取消/急停 | 未确认不重放；已发送只核对 |
| 9 | 事件过多 | 环形/丢弃有计数；不 OOM；不阻塞主线程 |
| 10 | 导出/查看 | 脱敏、确认、大小上限；不自动上传 |
| 11 | 默认构建/发布 | devtools 可禁用；不参与正常路径；JAR 可含代码但默认不加载 |
| 12 | 轨迹当证据 | 真实采集可作辅助；回放/注入不是实机证据 |

## 6. 施工步骤与验证

1. 写 `core.replay` 纯模型/回放/fault/脱敏/差异。
2. 写 devtools 模块（默认关）、采集/命令/导出/回放/注入；事件订阅只在启用时。
3. 纯测试：记录/回放确定性、故障注入（窗口/文件/取消）、脱敏、版本过新；MC 测试：模块启停/命令/无敏感输出。
4. 命令：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.replay.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.devtools.*" --console=plain
```
5. 不用真实玩家存档/网络；实机采集仅测试实例，证据脱敏。

## 7. GitHub / 红线

- 分支 `pkg/P141-devtools`；PR `[P141] 回放、故障注入与诊断采集`；标签 `r2` `wave-6` `priority-p2` `module-addons`；里程碑 `R2 W6`。
- 不默认开启；不改生产；不写真实数据/敏感；不执行真实世界回放；不自动上传；不测/实现团队/服务端；不绕过指令/收据。回执：事件/故障类型、脱敏证据、测试命令/数量、未实机项、默认关闭验证。
