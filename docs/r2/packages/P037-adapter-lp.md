# P037 · LP 请求桌适配

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P037 · LP 请求桌适配 |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；不 import 旧 `com.gtnhrts.*`，不改 `main`/构建/API） |
| 重要度 / 波次 / 并行组 | P1 / W2 / W2-D |
| 前置 | P031（仓储目录/注册）、P033（窗口身份/协议）、P034（容器/槽位/光标适配）；P030（物品键）、P009（`DataStore`、kind `lp-orders`）；契约 C02、C05 §LP、C09 |
| 后继影响 | P041 窗口执行、P042/P043 到货/取料编排、P049 恢复核对、P072 LP 订单与续等、P144 旧 `.order` 只读导入 |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/lp/**`；新增 `src/test/java/com/gtnhrts/rts/automation/storage/lp/**`（§3） |
| 完成后状态 | 请求桌可发现/绑定并按 27 槽读取；订单记录先落盘后发送、等待/超时/部分到货/恢复/不撤单可判定；无自动撤单/删单/重发；真实 LP 未实机则明确“未实机” |

## 1. 四层边界

- **做什么**：发现并绑定已加载、已确认的 LP 请求桌；以 `StorageProvider` 读取其 27 槽；以 P009 `DataStore` 持久化 RTS 订单记录（先写后发、CAS、原子写、备份）；实现 `RECORDED → SUBMITTED → AWAITING → PARTIAL → FULFILLED/TIMEOUT/WINDOW_INTERRUPTED/STALE` 的等待、超时（600 tick）、部分到货与恢复；持久保留未结订单，不撤单、不自动删单、不重发。
- **不做什么**：不向 LP 发请求包、不点击/开窗/取料（P072/P041/P042）；不实现生产订单/配方/队列（P064–P078）；不实现抽屉、普通箱、GT 容器（P034/P035）；不建预留/可用量/收据账本（P017）；不自动清理 `.order`/订单记录；不做服务端/网络/团队协作。
- **以什么形式**：`automation.storage.lp` 内 `LpOrderRecord`/`LpOrderPhase`/`LpArrivalEvidence` 不可变值、`LpOrderCodec implements Codec<LpOrderRecord>`、`LpOrderStore`（只封装 P009 `DataStore`）、`LpOrderTracker` 状态机、`LpRequestTableProvider implements StorageProvider`（`providerId=lp.request_table`）与唯一 MC 桥 `LpRequestTableBridge`；不新增 `rtsApi` 类型。
- **做到什么程度**：`compileRtsAutomationJava` 与 `r2Test` 通过；C02 #12/#13、C05 #17/#18 的存储侧逐条有测试；订单文件损坏/过新/写入失败 fail closed；真实 LP 请求桌/管网/到货/重登按 §8 实机步骤复核，无头测试不冒充实机。

## 2. 上下文与接缝（只读）

- `02` §6.4/§7/§14；`04` §1–§4（K4/K8/K10）；`09` ADR-07/16/19；`C02` §3/§4/#12–#13（LP 在途/超时/重启/不撤单、未到账不计可用）；`C05` §2/§6/§8（`LpOrderState`、`lpQuietTicks=4`、`lpInsufficientQuietTicks=20`、`lpTimeoutTicks=600`、27 槽、一次一笔在途、先写 `.order` 再发包、满包部分成功、`RTS-EXEC-021/022/023`）；`C09`/P009（`DataEnvelope`、`lp-orders` 为 PLAYER+维、FAIL_CLOSED、原子写/备份/CAS/隔离）；P003/P004/P009/P030/P031/P033/P034/P072 公开面；不读旧代码/研究。

| 接缝 | 本包提供 | 对方职责 |
|---|---|---|
| P009 | `LpOrderStore`/`LpOrderCodec` 只用 `DataStore.handle(DataKey, Codec)`、`load/save(expectedChecksum)` | 已登记 `lp-orders`（PLAYER+维，FAIL_CLOSED）；若未登记或 `ScopeId.player` 不适用→`BLOCKED(P037,P009/C09)`，不改 P009/C09 |
| P031 | `LpRequestTableProvider`（`lp.request_table`）与绑定目录 | 目录登记/发现、`StorageService` 路由、权限/工作区策略；缺注册入口→`BLOCKED(P037,P031)` |
| P033/P034/P041 | 以 `WindowIdentity`/槽位快照确认请求桌与 27 槽 | 开窗、等待同步、点击与光标归还；P037 不点击/不关窗 |
| P072 | 订单记录/阶段机/先写后发、等待/超时/恢复、不撤单 | 提交 LP 请求、续等、到货证据采集；P072 映射到 C05 `LpOrder`/`LpOrderState`，不另造状态机 |
| P042/P043/P049 | 订单记录与只读表快照 | 采集抽屉/请求桌/背包确认证据并去重；恢复时只核对、不重放 |

## 3. 精确写集

```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/lp/
  package-info.java LpCodes.java LpRequestTableRef.java LpOrderPhase.java LpOrderRecord.java
  LpArrivalEvidence.java LpRecoveryCheck.java LpOrderCodec.java LpOrderStore.java LpOrderTracker.java
  LpRequestTableGateway.java LpRequestTableProvider.java LpRequestTableBridge.java
src/test/java/com/gtnhrts/rts/automation/storage/lp/
  LpOrderFileTest.java LpOrderStateMachineTest.java LpRequestTableDiscoveryTest.java
  LpRecoveryNoResendTest.java LpNoCancelTest.java
```

- 共 13 个生产文件 + 5 个测试文件，全部新增；`LpRequestTableBridge` 是本包唯一可引用 LP/MC 具体类的类；`LpOrderStore` 不直接 `Files.write`，一律经 P009 `DataStore`。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P003/P004/P009/P030/P031/P033/P034/P041/P072 文件、旧源码/旧测试、资源、`VERSION`、CI、其它包说明。
- 若 `StorageProvider`/`Codec`/`DataStore` 签名或 `lp-orders` kind 与预期不符，停止并回执 `BLOCKED`，不自行改契约/共享类型或直写文件绕过。

## 4. 契约与类型（包内；不新增 API）

- 复用 C02/C03/C09：`StorageProvider`、`StorageSnapshot`、`StorageEntry`、`SlotRef`、`Source.LP_REQUEST_TABLE`、`Confidence`、`ItemKey`、`WindowIdentity`、`DataKey`、`Codec`、`DataStore`、`StoreHandle`；错误码复用 `RTS-EXEC-020/021/022/023/030`、`RTS-RES-005/010/011/013/016/017`、`RTS-DATA-001/003/004/005`，映射集中在 `LpCodes`。
- `LpRequestTableRef(StorageId storageId, WorldPos pos, String tableType)`；`LpOrderPhase { RECORDED, SUBMITTED, AWAITING, PARTIAL, FULFILLED, TIMEOUT, WINDOW_INTERRUPTED, STALE }`，阶段名与 C05 `LpOrderState` 一一对应（P072 负责映射，不新增/改名 API 常量，无 `CANCELLED`）。
- `LpOrderRecord(String orderId, String worldKey, UUID playerId, String itemKey, int originalCount, int remaining, int baselineObserved, String tableRef, LpOrderPhase phase, long createdAtTick, long submittedAtTick, long lastConfirmedTick, String evidenceRef)`：只存意图/基线/已确认进度/订单文件引用；**不存实时计划、站点、库存明细**；`remaining=originalCount−max(0,currentObserved−baselineObserved)`。
- `LpArrivalEvidence(String dedupId, long tick, long confirmedDelta, long currentObserved, long baselineObserved, Confidence confidence, boolean inventoryFull, List<String> evidenceRefs)`：仅 `CONFIRMED/OBSERVED` 有效；`confirmedDelta>=0`；`evidenceRefs` 非空且为去重后的抽屉/请求桌/背包确认收据；同一 `dedupId` 重复提交不双计。
- `LpRecoveryCheck(long tick, boolean sameWorld, boolean sameTable, boolean tableConfirmed, boolean orderEvidencePresent)`；`LpOrderStore` 只含 `load(orderId)`、`save(record, expectedChecksum)`、`dataKey(orderId)`；`LpOrderTracker` 只读/改订单记录，不提供 `cancel`/`delete`/`resend`。
- `LpRequestTableGateway { Optional<LpTableObservation> observe(StorageRef ref, long tick); }`（`LpTableObservation` 含身份、窗口确认、27 槽快照、诊断）；`LpRequestTableProvider` 仅经 gateway 读，返回 `StorageSnapshot`（`source=LP_REQUEST_TABLE`、`CONFIRMED` 才可执行；未确认/断窗→`UNKNOWN`）。

## 5. 实现规格（输入输出/状态/算法/错误/线程）

1. **发现与读取**：仅在 LP 已加载、请求桌所在区块已加载、存在相连供货管道、位于允许工作区、且窗口身份确认（坐标/类型/`windowId!=0`/`openSeq`/槽位全等，C03）时绑定；任一不满足→不绑定，`RTS-EXEC-021`；未确认/预测窗口/断窗→`UNKNOWN`，不读为 0/空。槽位固定 27（index 0..26），数量或布局不符→`RTS-RES-005`；不猜槽位、不跨桌合并。
2. **先写订单再发送**：`begin(draft, tick)` 生成稳定 `orderId`，阶段 `RECORDED`，用 `LpOrderStore.save(record, null)` 原子落盘成功后才返回可发送；落盘失败/冲突→不发送，`RTS-DATA-004/005`（或 `RTS-EXEC-023` 说明未结），不写半订单。`markSubmitted(orderId,tick)` 仅 `RECORDED→SUBMITTED`；非法迁移→`RTS-EXEC-030`，无副作用。发送动作归 P072/P041，P037 不发送。
3. **等待/超时**：按 tick 推进；`SUBMITTED` 后静默 `lpQuietTicks=4` 且无到货→`AWAITING`；`AWAITING/PARTIAL` 自 `submittedAtTick` 起达 `lpTimeoutTicks=600` 未满足→`TIMEOUT`，保留订单与 `remaining`，报 `RTS-EXEC-022`；不撤单、不删单、不重发。`lpInsufficientQuietTicks=20` 内零/不足进展只报 `RTS-EXEC-023`，不改阶段；不用墙钟。
4. **到货与部分完成**：`onArrival(orderId, evidence)` 校验证据 tick/置信度/`dedupId`/单调性；`arrivedTotal = min(originalCount, max(已确认到货, max(0, currentObserved−baselineObserved)))`；`remaining=originalCount−arrivedTotal`；差值 `>remaining`、`currentObserved<baselineObserved` 或同 `dedupId` 重复→无状态变化并 `RTS-RES-010/017`。`remaining>0`→`PARTIAL`（满包且已有确认到货按部分成功）；`remaining==0`→`FULFILLED`；均先持久化成功再对外报告。到货确认前不计可用、不计完成（`RTS-RES-011/013`）。
5. **恢复与不撤单**：`recover(loaded, check, tick)`：`RECORDED` 无发送证据→`STALE`（绝不自动补发）；`SUBMITTED/AWAITING/PARTIAL` 且 `sameWorld/sameTable/tableConfirmed/orderEvidencePresent` 均真→`AWAITING`，复用原订单、原桌、原量、原基线，不新建订单、不重复下单；否则→`STALE`/`WINDOW_INTERRUPTED`，保留待核对。`TIMEOUT/FULFILLED/STALE` 不被恢复改成可发送态。任何恢复路径都不删除记录、不重放、不发送；未结一律 `RTS-EXEC-023`。
6. **断窗/取消语义**：玩家关窗/`Esc`/接管/切窗/维度变化→`WINDOW_INTERRUPTED`，保留订单与 `remaining`（`RTS-EXEC-020`）；RTS 任务暂停/取消/急停/退出**不撤单、不删 `.order`/订单记录**，只报 `RTS-EXEC-023`；清理由玩家按手册手动确认；本包没有取消/删除方法。
7. **持久化**：`LpOrderCodec` 严格编解码（未知字段/类型/超限拒绝），`dataVersion=1`；`DataKey(scope.player(playerId), dim, "lp-orders", orderId)`；`FAIL_CLOSED`：损坏/过新/超限→P009 隔离/只读阻塞，不覆盖、不删原件、不当空（`RTS-DATA-001/002/003`）；CAS 冲突→`RTS-DATA-005` 不覆盖；旧 `config/gtnhrts/lp_orders/*.order` 只读导入归 P144，本包不读不写。
8. **线程**：`read`、发现、`begin/markSubmitted/onArrival/onTick/onTableLost/recover`、`LpOrderStore` 均 `@MainThread`；单写者、主线程串行；订单记录小文件原子写；不建线程/定时器/网络等待/`Thread.sleep`；后台只可读不可变记录副本；超时/静默全部用 tick 计数，不用系统时间。

## 6. 边界表（11 条，逐条 `r2Test`）

| # | 场景 | 必须行为（码） |
|---:|---|---|
| 1 | 请求桌未加载/无供货管道/工作区不允许/无窗口确认 | 不绑定、不读为确认快照；`RTS-EXEC-021`；不写订单不发送 |
| 2 | 预测窗口/坐标或类型不符/槽位不是 27/`windowId==0` | `RTS-RES-005`；不读桌、不点击；重开新会话后重读 |
| 3 | `begin` 写盘失败/已有同 id 订单 | 不发送、不覆盖；`RTS-DATA-004/005`；无半订单、无重复订单 |
| 4 | 写盘成功但发送前崩溃/重登 | 记录为 `RECORDED` 无发送证据→恢复后 `STALE`；不自动补发；保留订单 |
| 5 | 发送后 4 tick 内无变化，到 600 tick 仍无到货 | `SUBMITTED→AWAITING` 后 `TIMEOUT`；保留 `remaining`；`RTS-EXEC-022`；不撤单/不删/不重发 |
| 6 | 10 件到 4 件（确认证据） | `PARTIAL`、`remaining=6`；只按确认量；`RTS-EXEC-023` 仍未结；不重复计同一件 |
| 7 | 10 件到齐 | `FULFILLED`；不自动删除订单记录；后续同 `dedupId`/旧证据不双计 |
| 8 | 同一物品从请求桌移到背包/重复回执/证据倒退 | 去重后只算一次；`RTS-RES-010/017`；状态不变；不虚增到货 |
| 9 | 重登：`SUBMITTED/AWAITING/PARTIAL` 且原世界/原桌/原订单可确认 | 恢复 `AWAITING`、复用原订单原量原基线；不新建、不重发；`RTS-EXEC-023` |
| 10 | 玩家关窗/断窗/接管；或 RTS 任务取消/暂停/急停 | `WINDOW_INTERRUPTED` 或保持未结；订单保留；`RTS-EXEC-020/023`；不撤单、不删 `.order`、无重发 |
| 11 | 满包且已到 >0 / 零进展；或订单数据损坏/过新 | 前者 `PARTIAL`（`RTS-RES-016`）并保留未结；后者 fail closed 隔离/只读、`RTS-DATA-001/002/003`、不发送不覆盖 |

## 7. 施工步骤

1. 从最新 `rewrite-v2` 拉 `pkg/P037-adapter-lp`；核对 C02/C05/C09、P009 `Kinds` 的 `lp-orders`、P031/P033/P034 落盘面；缺 `lp-orders`/注册入口→`BLOCKED`；先写 `LpCodes` 与值类型 `LpRequestTableRef`/`LpOrderPhase`/`LpOrderRecord`/`LpArrivalEvidence`/`LpRecoveryCheck`，确认阶段名与 C05 对应、无 `CANCELLED`。
2. 写 `LpOrderCodec`、`LpOrderStore`：只用 P009 `DataStore`/`Codec`；`FAIL_CLOSED`、CAS、`dataVersion=1`、不存实时计划；写代码前先读 P009 落盘签名。
3. 写 `LpOrderTracker`：先写后发、4/20/600 tick、部分/到齐、恢复不重发、无取消/删除/重发方法；每个迁移先持久化再报告。
4. 写 `LpRequestTableGateway`/`Bridge`（唯一 LP/MC 桥）、`Provider`：27 槽、窗口身份、未确认→`UNKNOWN`；不点击/不发送；缺 LP/版本不识别→`UNAVAILABLE`。
5. 写 5 个 `r2Test` 类（fake trap/桥、固定 tick、内存 `DataStore` 或测试夹具；不依赖真实 LP/磁盘根目录）；跑 §8；真实 LP 未测则 PR 写“未实机”与步骤；提交 PR。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。

```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.lp.*" --console=plain
.\gradlew.bat r2Test --console=plain
Select-String -Path (Get-ChildItem src\rtsAutomation\java\com\gtnhrts\rts\automation\storage\lp -Filter *.java) -Pattern "com\.gtnhrts\.(?!rts)|Files\.write|System\.out|Thread\.sleep|logisticspipes"
```

- 验收线：前两条 `BUILD SUCCESSFUL`、`lp.*` 通过且失败 0；`r2Test` 不因本包失败；静态检查无旧代码/直接 `Files.write`/`System.out`/睡眠；LP 具体类引用仅在 `LpRequestTableBridge`（`Select-String -Pattern "logisticspipes|LogisticsPipes"` 复核）。
- 真实 LP 实机（未做，PR 必填步骤）：GTNH 实例 + 真实存档；放置请求桌并连供货管道；提交订单；观察 4/10 部分到货；断窗/退出重登复核恢复不重复下单；满包场景；超时 600 tick；取消 RTS 任务后确认订单仍在且 `.order` 未删；记录订单记录、阶段、日志与截图路径。无实机证据不得写“实机通过”。

## 9. GitHub 交付

- 分支 `pkg/P037-adapter-lp`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-lp): add request table adapter, order records and no-cancel recovery` 与 `test(r2-lp): cover write-before-send, timeout, partial arrival and recovery`。
- PR 标题 `[P037] LP 请求桌适配`；标签 `r2` `wave-2` `priority-p1` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集文件数；`lp-orders` 数据格式与 FAIL_CLOSED 策略；4/20/600 tick 与恢复/不撤单语义；`lp.request_table` 只读边界；与 P009/P031/P041/P072/P144 的接缝；`r2Test` 输出；实机“未实机”及步骤；偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不改 C02/C05/C09、API、构建、CI、旧代码、P009/P031/P033/P034/P072；不向 LP 发送/点击/开窗；不撤单、不自动删 `.order`/订单记录、不重发、不新建重复订单；不把未到账/缓存/意图当可用或完成；不直写 `Files` 绕 P009；不引入依赖/新线程/墙钟；不读旧 `config/gtnhrts/lp_orders`（P144 负责）。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件（13+5）；命令与通过/失败数；实机“未做（需真实 LP；步骤见 §8）”；偏离；未解决；给后继：P072 用 `LpOrderTracker` 的 `begin→markSubmitted→onArrival/onTick→recover`，不提供取消接口；P042/P043 提供去重后的 `LpArrivalEvidence`；P144 只读导入旧 `.order`。
