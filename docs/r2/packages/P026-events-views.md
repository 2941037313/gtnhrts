# P026 · 事件总线、只读状态视图与订阅

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P026 · 事件总线、只读状态视图与订阅 |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java；零 MC/Forge/GT/LWJGL/Gson/旧代码；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P1 / W1 / W1-F |
| 顺序 / 前置 | 顺序 26；前置 P002（`TaskId`/`InstructionId`/`CommandId` 等稳定 id 可作 aggregateId）、P007（`ModuleId`/`Severity`/诊断边界）；不依赖 P018/P020/P021 实现 |
| 后继影响 | P027（`async` 事件）、P028（模块健康事件/视图）、P064（计划视图）、P109/P113（任务/覆盖层只读）、P130（AI 状态）、P141（回放/采集） |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/event/**`、`.../core/view/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/event/**`、`.../test/core/view/**`；修改：无（不新增语言片段：无玩家可见文案） |
| 完成后状态 | 领域事件发布/去重/顺序/隔离、只读视图修订/CAS/类型、订阅去重/退订/异常隔离与关闭语义可纯测；无静态可变状态、无后台线程、无时钟；诊断脱敏/导出仍归 P010，命令/任务/账本归 P015–P025 |
| 契约引用 | C01 §3/§4/§5（任务/指令/控制事件与 `revision`、迟到结果 `007`）、C07 §4 M6/U11/U12、`04` §3.3 K4/K8、`04` §4、`05` §4/§5、`09` ADR-17、P002、P007、`index/packages.csv` P026 行 |

## 1. 四层边界

- **做什么**：`core.event` 提供领域事件信封（`EventDraft`/`DomainEvent`）、`EventBus` 的发布去重、按 `(topic, aggregateId)` 的修订单调、订阅注册/退订/去重、回调异常隔离、重入排队/有界队列与关闭；`core.view` 提供只读状态视图注册表（`ViewKey`/`ViewSnapshot`/`ViewStore`）的修订 CAS、旧/重复/冲突/类型判定、订阅通知、异常隔离与关闭。
- **不做什么**：不发诊断、不脱敏、不落盘/轮转/导出（P010）；不解析领域载荷、不执行命令/任务/指令/预留（P015–P025）；不读世界/仓储/任务存储，不写 `UiState`（P104）；不定义 `TaskView`/`Plan`/`DiagnosticView` 等载荷类型（由各域提供）；不做回放/采集（P141）；不建线程/时钟/定时器/网络；不写团队/服务端。
- **以什么形式**：`com.gtnhrts.rts.core.event` 与 `core.view` 下不可变 record/枚举、接口、单实例线程安全实现；`DomainEventBus`/`ViewStore` 由 P014 在 `ServiceRegistry`/`RtsServices` 注册；载荷只允许不可变值（API record/不可变集合/标量）或 `null` 用于无载荷标记，禁止 live 世界/容器对象；事件 `fields` 只放稳定短值，不放 token/密钥/聊天/种子/精确坐标/地址。
- **做到什么程度**：同一 `(topic, aggregateId, revision)` 至多投递一次、迟到/重复/关闭均有稳定结果码；视图旧/重复/冲突/类型不匹配不覆盖新值；订阅按 id 去重、退订幂等、回调失败不影响其它订阅者与后续事件；无 UI/无诊断 sink 时仍可独立运行。

## 2. 上下文与接缝（只读）

- 只读：`02` §6/§14、`04` §3.3 K4/K8、`04` §4、`05` §4/§5、`09` ADR-17、C01 §3–§5、C07 §4 M6/U11/U12、P002、P007、P023、`index/packages.csv` P026 行；不读旧代码/研究。
- **P002**：`aggregateId` 直接取 `TaskId`/`InstructionId`/`CommandId` 的 `canonical()` 或模块稳定 id；`revision` 取 `TaskView.revision`/组修订/视图修订；P026 不解析其语义。**P007/P010**：事件不是诊断事件；P026 不做 `Redactor`/脱敏/严重度/导出，仅在信封层做字段键/长度/数量护栏；失败回调 `EventFailureHandler`/`ViewFailureHandler` 由 P014 接到 P010，回调抛异常被吞。**P014**：创建 `InMemoryEventBus`/`InMemoryViewStore` 并注册；`close()` 在停机时先于模块卸载调用。**P027**：在结果终态时向 `EventTopics.ASYNC` 发布事件（每 operationId 至多一次）；不向总线发布敏感结果。**P028/P064/P109/P113/P130/P141**：只经 `DomainEventBus`/`ViewStore` 接口发布与订阅，不 import `InMemory*`。
- **与 P015/P023 的边界**：`CommandBus` 幂等、任务诊断与 `DiagnosticSink` 不归本包；P026 的重复/迟到丢弃结果只经 `PublishResult`/`ViewPublishResult` 返回，调用方转诊断，P026 不自行 emit。**缺接缝处理**：若需要新增共享 API 类型或修改 P002/P007/P014，按 `04` §5.4 停工报 `NEED_SHARED_CHANGE`/`BLOCKED`。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/event/{package-info,EventCodes,EventTopics,EventDraft,DomainEvent,PublishOutcome,PublishResult,SubscriptionId,EventSubscriber,EventFailureHandler,DomainEventBus,InMemoryEventBus}.java
src/rtsCore/java/com/gtnhrts/rts/core/view/{package-info,ViewKey,ViewSnapshot,ViewPublishOutcome,ViewPublishResult,ViewSubscriptionId,ViewSubscriber,ViewFailureHandler,ViewStore,InMemoryViewStore}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/event/{EventBusTest,EventSubscriptionTest,EventFailureIsolationTest}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/view/{ViewStoreTest,ViewSubscriptionTest}.java
```
- 只新增上列文件；不新增语言文件（事件/视图/结果码非玩家文案，UI 文案由 P109/P113 等按 `EventTopics`/`reasonCode` 映射）。禁止修改：`build.gradle.kts`、`rtsApi/**`、`core/task|ledger|sched|action|control|perm|async/**`、`core/diag/**`、`core/store/**`、旧源码/旧测试、`docs/r2` 其它文件、`VERSION`、CI。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.core.event` / `core.view`；引用不重定义：`api.core.{TaskId,InstructionId,CommandId,TaskState}`、`api.diag.{Severity,DiagnosticEvent}` 仅作字段值说明，`ModuleId` 仅作字段值）

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `event.EventCodes` / `event.EventTopics` | `RTS-EVT-001`…`008`；主题常量 `task`、`instruction`、`queue`、`control`、`module`、`plan`、`build`、`storage`、`async` | 稳定结果码；主题为小写稳定 id；模块自定义主题须匹配 `[a-z][a-z0-9-]{0,31}` 且不与既有冲突 |
| `event.EventDraft` / `event.DomainEvent` | `record EventDraft(long tick, String topic, String aggregateId, long revision, Map<String,String> fields)`；`record DomainEvent(long seq, long tick, String topic, String aggregateId, long revision, Map<String,String> fields)` | 不可变；`tick>=0`、`revision>=1`、主题/聚合 id 格式合法、`fields` 非 null/不可变、≤32 项、键 `[a-z][a-z0-9._-]{0,47}`、值非 null 且 ≤256 字符；键含 `token/secret/password/apikey/authorization/cookie/chat/seed/serveraddress/playername`（不区分大小写、按词/子串护栏）→ 拒绝；`seq` 由总线分配且 `>=1`；校验失败抛 `IllegalArgumentException`（消息含 `RTS-EVT-001`），不分配 seq、不改去重状态 |
| `event.PublishOutcome` / `event.PublishResult` | `{ACCEPTED, DUPLICATE, STALE, REJECTED}`；`record PublishResult(PublishOutcome outcome, long seq, String code)`；`delivered()` | `ACCEPTED`：已分配 seq 并按序投递（`code=""`、`seq>=1`）；`DUPLICATE`：同 `(topic,aggregateId,revision)` 已存在（`seq=0`、`code=""`，不投递）；`STALE`：revision 小于已接受值（`seq=0`、`code="RTS-EVT-004"`）；`REJECTED`：队列满/已关闭（`seq=0`、`code="RTS-EVT-005"`） |
| `event.SubscriptionId` / `EventSubscriber` / `EventFailureHandler` | `record SubscriptionId(String value)`（非空 `[A-Za-z0-9._:-]{1,64}`）；`@FunctionalInterface EventSubscriber { void onEvent(DomainEvent event); }`；`@FunctionalInterface EventFailureHandler { void onFailure(SubscriptionId id, DomainEvent event, Throwable failure); }` | 订阅 id 在单总线内唯一；`onFailure` 由发布线程调用；`failureHandler` 可空（空时仅吞异常不记录） |
| `event.DomainEventBus` / `event.InMemoryEventBus` | 接口：`PublishResult publish(EventDraft)`、`void subscribe(SubscriptionId, Set<String> topics, EventSubscriber)`、`boolean unsubscribe(SubscriptionId)`、`long lastSeq()`、`void close()`、`boolean isClosed()`；实现构造 `(int maxPending, EventFailureHandler)`（`maxPending<1` 抛 `IllegalArgumentException`；默认 256） | 线程安全；`subscribe`：`topics` 非空且均合法、`subscriber` 非空；同 id 同 topics 内容且同 subscriber 实例→幂等无操作，同 id 不同绑定→`IllegalArgumentException`（消息含 `RTS-EVT-002`）；`unsubscribe` 幂等返回是否存在；`close` 幂等 |
| `view.ViewKey` / `view.ViewSnapshot` | `record ViewKey(String domain, String id)`（domain `[a-z][a-z0-9-]{0,31}`、id `[A-Za-z0-9._:-]{1,128}`）；`record ViewSnapshot<T>(ViewKey key, long revision, long tick, T value)`（`revision>=1`、`tick>=0`、`value` 非 null） | 只读快照；`value` 为不可变载荷；`key` 稳定，不随显示名/修订变化 |
| `view.ViewPublishOutcome` / `ViewPublishResult` / `ViewSubscriptionId` / `ViewSubscriber` / `ViewFailureHandler` | 结果枚举 `{APPLIED, DUPLICATE, STALE, CONFLICT, TYPE_MISMATCH, REJECTED}`；`record ViewPublishResult(ViewPublishOutcome outcome, long revision, String code)`；`record ViewSubscriptionId(String value)`；`@FunctionalInterface ViewSubscriber<T> { void onView(ViewSnapshot<T> snapshot); }`；`@FunctionalInterface ViewFailureHandler { void onFailure(ViewSubscriptionId id, ViewKey key, Throwable failure); }` | `APPLIED`：已替换并通知（当前新修订）；`DUPLICATE`：同修订同值（`code=""`、不通知）；`STALE`：`RTS-EVT-004`；`CONFLICT`：同修订不同值 `RTS-EVT-006`；`TYPE_MISMATCH`：同 key 不同类型 `RTS-EVT-007`；`REJECTED`：`RTS-EVT-005`（关闭/重入过深）/`RTS-EVT-008`（视图数超限）；`revision` 为生效后/当前值 |
| `view.ViewStore` / `view.InMemoryViewStore` | 接口：`<T> ViewPublishResult publish(Class<T>, ViewKey, long revision, long tick, T value)`、`<T> Optional<ViewSnapshot<T>> find(Class<T>, ViewKey)`、`List<ViewKey> keys()`、`<T> void subscribe(ViewSubscriptionId, Class<T>, ViewKey, ViewSubscriber<T>)`、`boolean unsubscribe(ViewSubscriptionId)`、`void close()`、`boolean isClosed()`；实现构造 `(int maxViews, ViewFailureHandler)`（默认 4096） | 线程安全；`keys()` 按 `domain`、`id` 升序不可变；`find` 类型不符抛 `IllegalArgumentException`（消息含 `RTS-EVT-007`）；`subscribe` 同 id 同 `(type,key,subscriber)` 幂等、冲突 `IllegalArgumentException`（`RTS-EVT-002`）；关闭后 `find`/`keys` 仍可读，`publish` 返回 `REJECTED`，`subscribe` 抛 `IllegalArgumentException`（`RTS-EVT-005`） |

## 5. 实现规格（状态/输入输出/错误/并发/幂等）

- **事件总线状态/顺序**：每总线维护 `seq`（从 0 起递增）、`(topic,aggregateId)→lastRevision`、订阅表、待投递 FIFO；`publish` 校验→查重（`revision==last`→`DUPLICATE`、`<last`→`STALE`、`>last` 或首次→接受；允许跳号，订阅方以视图/快照补齐）→容量检查（待投递+处理中 ≥ `maxPending` 或已关闭→`REJECTED`，不改 seq/去重）→分配 seq、更新 lastRevision、入队；首个发布线程成为 drainer，按 seq 顺序投递直至队列空后返回；其它线程发布仅入队即返；重入发布入队，在当前事件投递完后按 seq 继续，故重入事件在本次 `publish` 返回前投递；投递开始时的订阅快照逐一调用，已退订（当前表中不存在）者跳过，分发中新增订阅从下一事件生效；单订阅抛任意 `Throwable` 被捕获→调 `failureHandler`（其再抛也被吞）→继续其余订阅，结果仍 `ACCEPTED`；`close` 置关闭、拒绝新发布、清空待投递（丢弃且不再通知）、保留当前事件完成；`lastSeq` 为最近分配值；订阅不重放历史事件（新订阅者先 `find` 视图再订阅，避免空洞由调用方按 revision 判重）。
- **视图存储状态/通知**：每 `ViewKey` 存 `Class<?>` 与最新 `ViewSnapshot<?>`；`publish` 依次判：类型不符→`TYPE_MISMATCH`；新 key 且已存 key 数 ≥ `maxViews`→`REJECTED/008`；`rev<current`→`STALE`；`rev==current` 且 `Objects.equals(old.value,value)`→`DUPLICATE`，不等→`CONFLICT`；`rev>current`→`APPLIED`，替换后按注册顺序通知该 `(type,key)` 订阅者各一次；回调异常隔离→`failureHandler`；分发中退订者跳过、新增订阅下一次生效；重入 `publish` 允许，嵌套深度上限 16，超限返回 `REJECTED/005` 且不改状态；`close` 幂等：拒绝发布/新订阅、清订阅，当前通知完成，已存快照仍可 `find`。
- **错误/输入输出**：调用方错误（null、非法 key/topic/字段、重复订阅 id 冲突）抛 `IllegalArgumentException`/`NullPointerException`，消息带 `RTS-EVT-001/002/005/007` 便于测试；运行期状态结果（重复/迟到/冲突/关闭/满）只用 `PublishResult`/`ViewPublishResult` 返回，不抛；不产出 `DiagnosticEvent`、不写日志/文件；`fields`/`value` 不复制深结构（调用方须传不可变值；P026 不克隆 live 对象）。
- **并发/幂等**：实现持单把 `ReentrantLock`，回调在发布线程、持锁期间执行（重入安全），故订阅者不得阻塞/等待其它线程；订阅者不会被并发调用；`publish`/`find`/`keys`/`subscribe`/`unsubscribe`/`close` 线程安全；无后台线程、无定时器、无静态可变状态、无 `ThreadLocal`；重复发布/重复订阅/重复退订/重复关闭均幂等且无额外通知；同一输入 + 同一状态得到同一结果；`close` 后结果稳定（`isClosed=true`、`publish=REJECTED`）。

## 6. 边界条件表（8 条）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 发布 `task` rev 1；同事件再发布；发布 rev 0 或非法主题/字段 | 首次 `ACCEPTED`、seq=1、订阅者各收 1 次；重复 `DUPLICATE` 不投递、seq 不变；非法抛 `IllegalArgumentException`（`RTS-EVT-001`）且不耗 seq | `EventBusTest` |
| 2 | 已接受 rev 3 后发布 rev 2（同主题/聚合） | `STALE`、`code="RTS-EVT-004"`、不投递、lastRevision 仍 3；随后 rev 5 可接受（跳号由订阅方以视图补齐） | `EventBusTest` |
| 3 | 两个订阅者订阅同主题，其一抛异常；`failureHandler` 也抛 | 另一订阅者仍收到；失败回调恰好 1 次；`publish` 返回 `ACCEPTED`；后续事件仍投递 | `EventFailureIsolationTest` |
| 4 | 同 `SubscriptionId` 重复 `subscribe`（同绑定）；同 id 不同主题/订阅者；`unsubscribe` 两次 | 首次幂等不重复投递；冲突抛 `IllegalArgumentException`（`RTS-EVT-002`）且原订阅不变；退订返回 true 后 false | `EventSubscriptionTest` |
| 5 | 订阅者 `onEvent` 内重入 `publish`；分发中退订/新增订阅 | 重入事件在当前事件后按 seq 投递、外层返回前完成；退订者在本次被跳过；新增订阅从下一事件生效 | `EventSubscriptionTest` |
| 6 | 待投递达 `maxPending` 时重入/并发发布；`close` 后发布、重复 `close` | `REJECTED` `RTS-EVT-005`，不耗 seq/不改去重；关闭后 `REJECTED`、不再投递、待投递丢弃；重复 close 无异常 | `EventBusTest`、`EventFailureIsolationTest` |
| 7 | 视图 rev 1→rev 2；rev 3 缺席时发布 rev 4；rev 3 后发 rev 2；同 rev 同值/不同值；同 key 换类型 | 前两者 `APPLIED`；依次 `STALE`、`DUPLICATE`（不通知）、`CONFLICT` `RTS-EVT-006`（旧值保留、不通知）、`TYPE_MISMATCH` `RTS-EVT-007`（旧值保留） | `ViewStoreTest` |
| 8 | 视图订阅者：rev 1 后订阅→rev 2 收 1 次；回调抛异常；回调内退订；关闭后 `find`/`subscribe`；超 `maxViews`；重入嵌套 >16；`find` 错类型；`keys` 顺序；敏感字段键 | 仅收订阅后修订且每修订 1 次；异常隔离、其余订阅者仍收；退订者被跳过；`find` 仍可读、`subscribe` 抛 `IllegalArgumentException`（`RTS-EVT-005`）；超限 `REJECTED/008`；嵌套超限 `REJECTED/005` 状态不变；错类型 `IllegalArgumentException`（`RTS-EVT-007`）；`keys` 按 domain/id 升序；敏感键抛 `IllegalArgumentException`（`RTS-EVT-001`）且无事件 | `ViewSubscriptionTest`、`ViewStoreTest`、`EventBusTest` |

## 7. 施工步骤

1. 读 C01/C07、P002/P007、P023 与 P027/P028 行；确认 `TaskId`/`TaskView.revision`/`DiagnosticSink` 边界；不改 API、不新增共享类型。
2. 写 `core.event`：`EventCodes`/`EventTopics`→`EventDraft`/`DomainEvent`（含字段护栏）→`PublishOutcome`/`PublishResult`/`SubscriptionId`/`EventSubscriber`/`EventFailureHandler`→`DomainEventBus`→`InMemoryEventBus`（先顺序/去重/隔离，再重入/容量/关闭）。
3. 写 `core.view`：`ViewKey`/`ViewSnapshot`→结果枚举/`ViewPublishResult`/订阅类型→`ViewStore`→`InMemoryViewStore`（先 CAS/冲突/类型，再通知/隔离/关闭）；写 5 个测试类覆盖 §6（固定事件/视图值，用线程 + 有界 `CountDownLatch` 测并发，不 sleep 赌时序，不读时钟/磁盘）；跑 §8 命令与静态检查，记录输出提交 PR；缺接缝按 §2 报 `NEED_SHARED_CHANGE`/`BLOCKED`。

## 8. 验证命令（可复制）
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.event.*" --tests "com.gtnhrts.rts.test.core.view.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\event,src\rtsCore\java\com\gtnhrts\rts\core\view -Filter *.java -Recurse) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|core\.diag|core\.task\.model|core\.sched|core\.ledger"
```
期望：前两条 `BUILD SUCCESSFUL`；5 个测试类全通过、0 failed；最后一条无匹配。若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。本包不跑 `r2Test`/实机（纯核心，无 MC 运行面）。

## 9. GitHub 交付

- 分支 `pkg/P026-events-views`（从含 P002/P007 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-event): add domain event bus and read-only view store`、`test(r2-event): cover dedup, ordering, isolation and view revisions`；不合并、不 force push。PR 标题 `[P026] 事件总线、只读状态视图与订阅`；标签 `r2` `wave-1` `priority-p1` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、`RTS-EVT-001..008` 与结果枚举、去重/修订/冲突规则、订阅去重与异常隔离、重入/容量/关闭、与 P010/P014/P027/P028/P109/P141 的接缝、测试输出、未实机、偏离/未解决项。

## 10. 红线与回执

- 红线：只写 §3；不写诊断事件/日志/脱敏/导出/文件/配置/线程/时钟；不解析领域载荷、不执行命令/任务/账本写、不写 `UiState`；不定义载荷类型或共享 API 类型；不把 `DomainEvent` 当 `DiagnosticEvent`；不在事件/视图放 token/密钥/聊天/种子/精确坐标/地址/异常文本；无静态可变状态、无 `ThreadLocal`；不写团队/服务端；无语言文件。回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`（需改 P002/P007/P014 或新增 API 时 `BLOCKED`+`NEED_SHARED_CHANGE`）；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决；给后继：P014 创建并注册 `DomainEventBus`/`ViewStore`、注入失败处理器并在停机时 `close()`；P027 向 `EventTopics.ASYNC` 发布终态事件；P028/P064/P109/P113 只经接口读 `ViewStore` 并以 `ViewKey` 约定发布；P141 订阅总线记录事件但不得回放写操作。
