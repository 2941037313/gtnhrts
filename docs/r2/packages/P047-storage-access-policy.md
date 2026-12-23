# P047 · 工作区、黑白名单、被动保护与权限数据

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P047 · 仓储访问策略（区域/名单规则、冲突优先级、被动保护、权限数据与迁移） |
| 模块 / 源集 | `automation`：`rtsAutoCore`（纯规则/评估/迁移）+ `rtsAutomation`（持久化/命令/`ProtectionPolicy` 适配）；纯模块零 MC/Forge/Gson/旧 `com.gtnhrts.*` |
| 重要度 / 波次 / 并行组 | P1 / W2 / W2-K |
| 顺序 / 前置包 | 47 / P009（`DataStore`/`StoreHandle`/`Codec`/C09 信封与隔离）、P025（权限/能力鉴权）、P031（仓储目录/`StorageService`/`StorageId`/`StorageRef`） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/policy/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/policy/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/policy/**`、`src/test/java/com/gtnhrts/rts/automation/storage/policy/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.policy.lang` |
| 完成后状态 | `storage-rules`/`passive-blacklist` 两类规则可按世界+维度持久化；工作区/黑白名单/只取只存/禁存取、AE2 无线/LP 开关、被动保护区域可评估；冲突按优先级裁定并出诊断；`api.build.ProtectionPolicy` 的被动保护可被 P086/P046 查询；P111 可经 `rts.policy.*` 命令编辑；旧规则经纯映射器导入 |
| 引用不重定义 | `api.build.ProtectionPolicy`/`ProtectionVerdict`/`ProtectionDecision`/`ProtectionSource`/`GridPos`（C06）；`api.storage.StorageService`/`StorageSnapshot`/`StorageId`/`StorageRef`（C02）；`RtsServices`/`CommandBus`/`CommandResult`（C01）；`DiagnosticSink`（C07）；P009 `DataKey`/`Codec`/`StoreHandle`；不新增 API 类型、`Workspace`/`Blacklist` 别名或第二套保护裁决 |

## 1. 四层边界

- **做什么**：在 `autocore.policy` 定义不可变规则模型（区域、名单、方向权限、远程开关、被动保护）、优先级/冲突评估、快照修订、严格 Codec 与纯迁移映射；在 `automation.storage.policy` 接 P009 持久化 `storage-rules`/`passive-blacklist`、注册 `rts.policy.*` 命令与只读查询、实现 `api.build.ProtectionPolicy`（`PASSIVE`/`PASSIVE_LINE`）、接 P025 鉴权与 P031 目录。
- **不做什么**：不写团队/服务端/网络/共享占用/跨玩家规则（2.0 纯客户端，规则仅本机世界+维度）；不做保护来源合成（`DENY > UNKNOWN > ALLOW` 由 P086 合成，本包只贡献被动来源）；不实现仓储存取/转移执行（P031/P043/P066）、寻路/交互（P045/P046）、建筑/拆除（P086/P091/P092）、UI 页面（P111）；不读旧 `.properties`/旧源码、不迁移端口绑定/废液罐（归 P055/P144）；不把工作区/名单当保护。
- **以什么形式**：纯侧 `record`/`enum`/不可变 `PolicySnapshot`/纯评估函数/`PolicyCodec`/`LegacyPolicyMapper`；MC 侧 `PolicyStore`/`PolicyRepository`/`PolicyCommands`/`PassiveProtectionPolicy`/`PolicyViewSource`；错误用 `RTS-POL-xxx` 与底层 `RTS-DATA-*`/`RTS-CORE-015` + `MessageKey`/诊断，不把异常文本给 UI。
- **做到什么程度**：`rtsPureTest` 覆盖规则优先级/冲突/工作区/被动保护/迁移/编解码/不变量；`r2Test` 覆盖持久化/隔离/CAS/命令/`ProtectionPolicy` 与 P031/P025 fake；真实存取拦截与 UI 编辑由后续集成/实机验证，本包**未实机**。

## 2. 上下文（只读）

- `02 §6.4/§7/§9/§12/§13/§14`、`04 §1–§5`、`09 ADR-06/07/16/17/19`、`06 §2.3/§4`（旧 `storage_filter`/`blacklist` 数据映射与 `machineMode` 缺省 `LINKED`，仅作迁移输入）；`C06 §3/§5`（保护来源/裁决）、`C09 §2–§7`（`storage-rules`/`passive-blacklist`、QUARANTINE、作用域、原子写/备份/CAS）、`C02 §3/§4`（未知≠0、配额/工作区边界）、`C01 §3/§4`（命令幂等/权限/诊断）、`C07 §4 U1/M5/M6`、`C05 §4`（被动产线不作可用库存、LP 工作区允许）。
- 只读 P009（`DataStore`/`Codec`/`StoreHandle` 实际签名）、P025（权限校验入口；未落盘则按 §10 处理）、P031（目录/`StorageService`）、P086/P111（`ProtectionPolicy` 与命令消费）、P069/P055（产线绑定/端口绑定归属）；不读旧 `StorageAccessConfig` 实现照抄。

## 3. 精确写集（新增；其它路径一律禁止）

```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/policy/
  PolicyCodes.java PolicyBox.java PolicyRegion.java RegionKind.java TargetMask.java ListMode.java
  AccessMode.java PolicySettings.java StorageRule.java MachineRule.java PolicyRules.java PolicySnapshot.java
  PolicyVerdict.java PolicyConflict.java PolicyEvaluator.java PolicyCodec.java PolicyMigration.java
  LegacyPolicyMapper.java LegacyPolicyResult.java PolicyImportIssue.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/policy/
  PolicyStore.java PolicyRepository.java PolicyCommands.java PolicyCommandHandler.java
  PassiveProtectionPolicy.java PolicyViewSource.java PolicyDiagnostics.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/policy/
  PolicyPriorityTest.java PolicyWorkspaceTest.java PolicyPassiveProtectionTest.java
  PolicyConflictTest.java PolicyMigrationTest.java PolicyCodecTest.java
src/test/java/com/gtnhrts/rts/automation/storage/policy/
  PolicyStoreQuarantineTest.java PolicyCommandTest.java PassiveProtectionPolicyTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.policy.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.policy.lang
```

- 语言键：`rts.automation.policy.denied`、`unknown`、`conflict`、`readOnly`、`writeBlocked`、`permissionDenied`、`invalidRule`、`unmappedLegacy`、`passiveProtected`；双语言同键、UTF-8 无 BOM。
- 禁止：修改 `build.gradle.kts`/CI/旧源码/旧测试/P009/P025/P031/P086/P111 写集；不 `import` `rtsUi`/`rtsArchitect`/`main`/旧代码；不新增 API、不改 C02/C06/C09/C01；不直接 `Files.write` 数据目录、不读旧配置文件。

## 4. 契约与类型

- **规则模型（纯侧；不可变集合，供 P086/P111/自动化消费）**：`RegionKind{WORKSPACE, AREA_LIST, PASSIVE_PROTECTION, PASSIVE_LINE}`；`TargetMask{MACHINE, STORAGE, BOTH}`；`ListMode{NONE, WHITELIST, BLACKLIST}`；`AccessMode{FULL, FETCH_ONLY, DEPOSIT_ONLY, NONE}`。`PolicyRegion{id, kind, dimension, PolicyBox(minX..maxZ 闭区间), targetMask, listMode, enabled}`；`StorageRule{storageKey/dim, listMode, accessMode}`；`MachineRule{machineKey/dim, listMode}`；`PolicySettings{dimension, allowAe2Wireless=false, allowLpRequestTable=false, legacyMachineMode=LINKED}`；`PolicyRules` 聚合区域/存储规则/机器规则/设置；`PolicySnapshot{rules, revision, readOnly, loadedAtTick}`。`PolicyBox` 必须 `min<=max`、维度合法、坐标有界；id/键重复或非法 → `RTS-POL-002`。
- **语义（规则优先级冻结）**：① 被动保护/被动线（`PASSIVE_PROTECTION`/`PASSIVE_LINE`）永不因工作区/白名单放行，评估得 `DENY`；② 黑名单/`NONE`/方向禁止 > 白名单/区域名单；同一目标同时命中白名单与黑名单 → `DENY` + `RTS-POL-007` 冲突诊断；③ 目标专属规则 > 区域名单；④ 工作区是自动化**范围不是保护**：某 `TargetMask` 存在至少一个启用 `WORKSPACE` 时目标必须落在任一区域内，否则 `DENY`（`RTS-POL-010`）；无该类工作区时不受限；⑤ 白名单模式（该类存在至少一条 `WHITELIST`）下未命中任何允许规则 → `DENY`；⑥ 未知/未加载/不可核对/修订不符 → `UNKNOWN`（调用方按拒绝处理，`RTS-POL-008`）；⑦ 无任何规则且工作区不受限 → `ALLOW`（默认不限制）。`PolicyVerdict{decision ALLOW/DENY/UNKNOWN, reason, code, policyRevision, conflictIds}`；`revision` 变化后旧裁决不得复用。
- **远程/权限数据**：`allowAe2Wireless` 默认 `false`，仅白名单模式且显式开启才允许 AE2 无线终端；`allowLpRequestTable` 默认 `false`（C05 要求“工作区允许”）；不因存在白名单自动放行；规则编辑前调用 P025 的权限/能力校验（P025 落盘入口），无权限 → `RTS-CORE-015`/`RTS-POL-006`，不落盘。2.0 不定义玩家角色/团队/服务端权限，也不做服务端强制；客户端规则只约束本客户端自动化，不约束其他玩家/管道。
- **被动保护（`api.build.ProtectionPolicy` 唯一裁决面）**：`PassiveProtectionPolicy` 按 `(worldScope, dimension)` 构造；`check(GridPos pos, String action, long revision)`：只对 `PASSIVE_PROTECTION`/`PASSIVE_LINE` 区域返回 `DENY`（`ProtectionSource.PASSIVE`/`PASSIVE_LINE`，reason=`passiveProtected`）；区域外返回 `ALLOW`；动作未知/空、坐标越界、策略不可读、`revision` 与快照不符 → `UNKNOWN`（拒绝优先）；不合成其他来源，不与工作区/名单混用。P086 负责与其他来源合成 `DENY > UNKNOWN > ALLOW` 并在每次副作用前按当前 revision 重查；P046 在 place/break/configure 前查同一注册策略。
- **数据与作用域（C09）**：`storage-rules`（工作区、区域名单、存储/机器名单、设置）与 `passive-blacklist`（被动保护/被动线区域）均 world+dimension 级；经 P009 `DataStore`/`StoreHandle` 读写，`PolicyCodec dataVersion=1` 严格字段/集合排序/上限（单文件 ≤1 MiB）；QUARANTINE：损坏/过新/超限保留原件、隔离副本、只读空默认+横幅，确认前不写；未知字段拒绝；不覆盖旧文件、不把损坏当空后写回；备份/原子写/CAS 由 P009 负责。
- **命令与只读查询**：`rts.policy.*`（`workspace.add/remove`、`list.add/remove`、`storageRule.set/remove`、`machineRule.set/remove`、`passive.add/remove`、`settings.set`）经 `CommandBus`，`CommandId` 幂等、`origin=PLAYER_UI/AI_HTTP`、P025 鉴权、`expectedRevision` CAS；请求带 `expectedRevision` 不匹配 → `RTS-POL-004` 不覆盖；成功返回新 revision；失败不改内存/文件。`PolicyViewSource` 提供只读快照/冲突/迁移报告，供 P111 经命令与视图投影消费；P111 不 import 本包实现、不读文件。`PassiveProtectionPolicy.check` 纯读、无副作用、幂等。

## 5. 实现规格（状态、输入输出、错误、线程、幂等）

- **加载/保存状态**：`UNLOADED → LOADING → READY | READ_ONLY | FAILED`；`READ_ONLY`（隔离/过新/无权限）下拒绝所有写命令并提示“数据已保留”，不自动重建/覆盖；`FAILED` 仅该策略不可用，其它模块继续。保存：内存候选 → 严格编码/校验 → P009 原子写（临时+fsync+替换+备份）→ 成功才替换快照并 `revision+1`；失败保留旧快照返回 `RTS-POL-004`，不部分生效。`PolicySnapshot.revision` 单调递增，读取/比较/评估均带 revision；旧 revision 的评估结果与写命令拒绝。
- **评估输入/输出**：输入 `(PolicySnapshot, dimension, targetKind, targetKey/pos, action=FETCH|DEPOSIT|CONFIGURE|PLACE|BREAK, revision, worldLoaded)`；输出 `PolicyVerdict`（含 `reason`、`code`、`policyRevision`、冲突 id）或 `ProtectionVerdict`；未知目标类型、未加载、未缓存但需核对的实体 → `UNKNOWN`；不返回“默认允许”；不读缓存当事实；评估是纯函数、`@AnyThread`、无 IO/无锁/无全局静态。
- **权限/鉴权**：每条编辑先过 P025；`READ_ONLY`/无权限/非法参数/重复 id/越界/未知字段分别 `RTS-POL-003/006/001/002/004`，无副作用；诊断字段仅 kind/id/维度/选择器哈希/规则代码，不放精确玩家坐标/全量规则内容；冲突诊断 `RTS-POL-007` 只报告 id/原因，不暴露其他玩家数据（本机客户端无团队数据）。
- **线程**：`PolicyEvaluator`/`PolicyCodec`/`LegacyPolicyMapper` 纯函数可任意线程；`PolicyStore` 单写者（主线程或 P009 I/O 单线程），`PolicyRepository` 串行 CAS；命令处理与快照替换在主线程快速完成，磁盘/大文件不在主线程阻塞；不建线程/定时器、不读墙钟；规则热更新以新快照替换，不修改旧快照对象。
- **幂等/冲突**：同 `CommandId` 重复提交返回首个 `CommandResult`（C01）；同 id 重复添加同内容幂等，不同内容 → `RTS-POL-002`；并发写由 CAS 拒绝后者并保留前者；不静默覆盖；`reload` 重读后 revision 仅在内容变化时递增；`check`/`evaluate` 幂等无副作用；旧快照/旧 revision 的裁决被拒绝或丢弃并记诊断。
- **迁移**：`PolicyMigration` 负责 `dataVersion` 链（当前 v1，预留 v1→v2 纯函数；过新 `RTS-DATA-002` 只读）；`LegacyPolicyMapper` 只接收 P144 解析后的旧键值行（`storage_filter`/`blacklist` 的名单、机器名单、工作区、`noFetch/noDeposit`、`machineMode`），输出 `PolicyRules`+`PolicyImportIssue`：旧 `machineMode` 缺省 `LINKED`，未知值/未知键/坏条目进 `unmapped` 报告（`RTS-POL-009`），不猜测、不稳默丢弃；`gtPorts.*`/废液罐不归本包（交 P055/P144）；源文件只读、不改源、不自动启用/开工。P144 的依赖索引未列 P047 → 回执报 `NEED_SHARED_CHANGE(03/packages.csv)`；本包 mapper 自包含，不阻塞自身落盘。

## 6. 边界表（12 条；每条至少 1 个纯/无头测试）

| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 无工作区/工作区外/多个工作区重叠 | 无区域不受限；有区域时须落任一内，否则 `DENY` `RTS-POL-010`；重叠按并集，不重复计数 | `PolicyWorkspaceTest` |
| 2 | 同目标同时白名单+黑名单/方向冲突 | 黑名单与更严方向胜；`DENY` + `RTS-POL-007` 冲突诊断；不静默选一 | `PolicyConflictTest` |
| 3 | 白名单模式未命中/区域名单 vs 目标规则 | 未命中允许规则 → `DENY`；目标专属规则优先于区域名单；白名单不放行被动保护 | `PolicyPriorityTest` |
| 4 | 被动保护/被动线区域内放置、破坏、配置 | `DENY` `PASSIVE`/`PASSIVE_LINE`；工作区/白名单不能放行；区域外 `ALLOW`；未知动作 `UNKNOWN` | `PolicyPassiveProtectionTest` |
| 5 | 策略文件损坏/过新/超限/缺失 | 损坏/过新/超限：原件保留、只读、`RTS-POL-003`/`RTS-DATA-*`、不覆盖；缺失：默认不限制而非“未知”；自动化遇 `UNKNOWN` 拒绝 | `PolicyStoreQuarantineTest` |
| 6 | 规则 revision 变化/读取旧快照/动作中途改规则 | 旧 revision 裁决/写入拒绝或丢弃；每次副作用前按当前 revision 重查；变化立即生效 | `PassiveProtectionPolicyTest`、`PolicyPriorityTest` |
| 7 | 未知目标/未知容器/未加载区块/未缓存机器 | `UNKNOWN`（`RTS-POL-008`）；自动化按拒绝处理；不填默认允许/空 | `PolicyPriorityTest` |
| 8 | AE2 无线/LP 未显式允许或非白名单模式 | `DENY` `RTS-POL-010`；白名单不自动允许远程；LP 默认关；规则不放行时提示原因 | `PolicyPriorityTest` |
| 9 | 未授权编辑/非法参数/重复 id/越界区域/未知字段 | `RTS-CORE-015`/`RTS-POL-001/002`；无内存/文件改动；无诊断泄露敏感字段 | `PolicyCommandTest` |
| 10 | 并发编辑/CAS 不符/保存失败/重复命令 | 后写 `RTS-POL-004`；旧快照与文件保持；同命令幂等；不部分生效 | `PolicyCommandTest` |
| 11 | 旧规则迁移：缺 `machineMode`、未知键、坏条目、`gtPorts.*` | 缺省 `LINKED`；未知/坏进 `unmapped`（`RTS-POL-009`）；`gtPorts.*` 不归本包；源只读、不自动开工 | `PolicyMigrationTest` |
| 12 | 团队/服务端场景（共享规则/跨玩家占用/远程读取） | 不支持；不创建共享数据/网络/服务端规则；本机世界+维度隔离 | `PolicyWorkspaceTest` |

## 7. 施工步骤

1. 先落纯侧 `PolicyBox`/`PolicyRegion`/`RegionKind`/`TargetMask`/`ListMode`/`AccessMode`/`PolicySettings`/`StorageRule`/`MachineRule`/`PolicyRules`/`PolicySnapshot`/`PolicyVerdict`/`PolicyConflict` 与 `PolicyEvaluator`；写 `PolicyWorkspaceTest`/`PolicyPriorityTest`/`PolicyConflictTest`（#1–#3、#6–#8）与不变量测试，全部 fake 输入、固定字节向量。
2. 落 `PolicyCodes`/`PolicyCodec`/`PolicyMigration`/`LegacyPolicyMapper`；写 `PolicyCodecTest`/`PolicyMigrationTest`（#5、#11），固定旧键值夹具（不读旧文件/旧代码）。
3. 落 `PassiveProtectionPolicy implements api.build.ProtectionPolicy`，按 `(worldScope, dimension)` 构造，写 `PolicyPassiveProtectionTest`/`PassiveProtectionPolicyTest`（#4、#6）；核对与 P086 合成语义只贡献被动来源、不越权。
4. 落 `PolicyStore`/`PolicyRepository`/`PolicyCommands`/`PolicyCommandHandler`/`PolicyViewSource`，接 P009（`DataStore`/`Codec`/QUARANTINE/CAS/原子写）、P025 鉴权、P031 目录校验；写 `PolicyStoreQuarantineTest`/`PolicyCommandTest`（#5、#9、#10）；补 `automation.policy.lang`。
5. 核对接缝：P086 注册并合成 `ProtectionPolicy`；P111 经 `rts.policy.*` 命令与只读投影消费（不 import 实现）；若 P025 无权限入口或要求把规则强制接入 P031/P043/P066 存取路径而 C02 无策略 API → 按 §10 报 `BLOCKED`，不改 C02/C06/C09/P025/P031/P043/P066/P111。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.policy.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.policy.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：纯测试 6 类 + 无头 3 类全绿，边界表逐行正/反例；`r2Check` 通过；纯模块无 MC/Forge/Gson/旧代码 import；**实机：未做**（P111 区域/名单页面编辑、P086/P046 在真实世界按保护拒绝、被动线绑定与增量收取由 P086/P091/P069/P111/P147 实机验证并按 `04 K10` 记录）。

## 9. GitHub 交付

- 分支 `pkg/P047-storage-access-policy` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-policy): add workspace, list and passive protection rules with priority and migration`；PR 标题 `[P047] 工作区、黑白名单、被动保护与权限数据`；标签 `r2` `wave-2` `priority-p1` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2`，列出 16 个纯侧 + 7 个适配源文件、测试与语言片段、优先级表、C09 kind/策略映射、命令与迁移报告样例、命令输出、未实机声明与 P086/P111/P144 接缝。

## 10. 红线与回执

- 只写 §3；不写团队/服务端/网络/跨玩家规则；不新增 API/不私改 C02/C06/C09/C01；不把工作区/名单当保护、不绕过 `ProtectionPolicy`、不覆盖其他保护来源；不直接 `Files.write`/不读旧 `.properties` 运行时/不自动迁移旧文件/不启用模块；未知 fail-closed、损坏不覆盖、旧 revision 不复用；不把异常文本给 UI。
- **BLOCKED/CONTRACT-GAP（不自行补 API）**：① 若验收要求在 P031/P043/P046/P066 的实际存取/动作路径强制应用工作区/名单，而 C02/C03 无冻结策略服务 API、且这些包不在本包写集/依赖 → 该集成点 `BLOCKED(CONTRACT-GAP, C02/P031/P043/P066)`，需总控新增 API 或接线包；② P025 若未暴露可调用鉴权入口 → `BLOCKED(NEED_SHARED_CHANGE, P025)`；③ P111 若要求直接读取本包只读模型 → 需冻结视图 API 或由 P026 投影，否则 `BLOCKED`；④ P144 依赖索引未列 P047 → `NEED_SHARED_CHANGE(03/packages.csv)`；⑤ 旧 `machineMode` 值域超出 `LINKED` 且影响语义 → `BLOCKED(CONTRACT-GAP, P047/P144)`。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增文件；`rtsPureTest`/`r2Test` 命令与通过/失败数；实机未做；偏离（无/列表）；未解决（P025 鉴权入口、P086 合成时序、P111 视图、P031/P043 强制点、P144 映射接线、`machineMode` 值域）；给后继接口：`PolicySnapshot`/`PolicyEvaluator`/`PolicyVerdict` 纯类型、`PolicyStore` 的 `storage-rules`/`passive-blacklist`、`PassiveProtectionPolicy`、`rts.policy.*` 命令与冲突/迁移报告。
