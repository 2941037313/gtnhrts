# P026 · 事件总线、只读状态视图与订阅 — 交接

> **后续兼容修复（2026-12-24 18:41，总控裁决 P027 CONTRACT-GAP；修复提交 `b3e68f0`，合入 `608fdd5`，已推送）**：P027 §2/§5 冻结的终态事件 fields 含 camelCase 键 `operationKey/submittedTick/completedTick/elapsedMs`，与本包初版 `EventDraft` 键正则仅小写冲突。总控裁决：保留 P027 冻结键名，放宽 P026 `EventDraft` 键正则为 `[a-z][A-Za-z0-9._-]{0,47}`（仍仅小写开头、≤48 chars、敏感词不区分大小写护栏不变）；新增 `EventBusTest` 回归覆盖 `operationKey,state,code,label,submittedTick,completedTick,elapsedMs` 整组接受、首字母大写仍拒、混合大小写敏感词仍拒；`core.event.*` 13/13 PASSED。除该兼容放宽外本交接其余实现与验证结论不变。

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `3a4d12c`**（包分支 `0ff88a5`/`6d227b4`/`13e652f`；2026-12-24 18:24 山楂自验后合入；整树 `r2Check --no-daemon` BUILD SUCCESSFUL 53s：**144 PASSED / 0 FAILED** = 纯测试 143（既有 121 + P026 22）+ `r2Test` 1）
- 分支 / worktree：`pkg/P026-events-views` @ `.agents/worktrees/P026-events-views`（从 `rewrite-v2` @ `06e8ace` 独立拉出，不占共享 worktree）
- 最后更新：2026-12-24 18:24（Asia/Hong_Kong）
- 执行者：山楂（dsh；原拟分配年糕，但派工后无 worktree/回复，已通知改由山楂接）
- 前置：P002/P007 已合入（并已有 P012/P019/P105/P011）；本包不依赖 P018/P020/P021 实现。
- 实际写集：严格 P026 §3 共 **27 个新文件** = `core/event/` 12 文件（`package-info`+11 类型）+ `core/view/` 10 文件（`package-info`+9 类型）+ 5 个纯测试类；无构建/API/他人文件/语言资源改动。

## 已完成

### `com.gtnhrts.rts.core.event`（12 文件）
- `EventCodes`：`RTS-EVT-001..008` 字符串常量（001 INVALID_EVENT、002 SUBSCRIPTION_CONFLICT、003 TOPIC_UNSUPPORTED 预留未使用、004 STALE、005 REJECTED、006 CONFLICT、007 TYPE_MISMATCH、008 VIEW_CAPACITY）。
- `EventTopics`：稳定常量 `task/instruction/queue/control/module/plan/build/storage/async` + 只读列表；`isValid` 接受 `[a-z][a-z0-9-]{0,31}`（含自定义小写主题）。
- `EventDraft(tick,topic,aggregateId,revision,fields)`：不可变；`tick>=0`、主题合法、aggregateId `[A-Za-z0-9][A-Za-z0-9._:-]{0,127}`、`revision>=1`；fields 不可 null、≤32 项、保序不可变拷贝；键 `[a-z][a-z0-9._-]{0,47}`、值非 null ≤256 字符；敏感键护栏（忽略大小写/`_-.` 分隔后包含 `token/secret/password/apikey/authorization/cookie/chat/seed/serveraddress/playername` 任一即拒绝）；所有校验失败 `IllegalArgumentException` 消息含 `RTS-EVT-001`，不分配 seq、不改状态。
- `DomainEvent(seq,tick,topic,aggregateId,revision,fields)`：总线分配 `seq>=1`；其余同 EventDraft 校验并保留不可变 fields。
- `PublishOutcome{ACCEPTED,DUPLICATE,STALE,REJECTED}`、`PublishResult(outcome,seq,code)` + `delivered()`（仅 ACCEPTED）：ACCEPTED seq≥1/code=""；DUPLICATE seq=0/code=""；STALE seq=0/code=`RTS-EVT-004`；REJECTED seq=0/code=`RTS-EVT-005`；构造器校验非法组合。
- `SubscriptionId`（`[A-Za-z0-9._:-]{1,64}`）、`@FunctionalInterface EventSubscriber`、`@FunctionalInterface EventFailureHandler`、`DomainEventBus` 接口（publish/subscribe/unsubscribe/lastSeq/close/isClosed）。
- `InMemoryEventBus`（默认 maxPending=256、failureHandler 可空）：
  - `publish` 顺序：校验/已关闭→同 `(topic,aggregateId)` 修订比较（`==last` DUPLICATE、`<last` STALE、`>last`/首次接受，允许跳号）→容量（`待投递队列 + 当前处理中 >= maxPending` → REJECTED，不耗 seq/不改 lastRevision）→分配 seq、更新 lastRevision、入 FIFO；单 drainer 按 seq 同步投递。
  - 重入发布由同一线程持可重入锁入队，外层 drainer 在当前事件投递完后继续投递，嵌套事件在外层 publish 返回前完成；其他线程在锁上串行等待（与 §5“回调在发布线程、持锁期间执行”一致），不会并发回调订阅者。
  - 投递按开始时订阅快照顺序；分发中已退订或同 id 改绑的捕获项跳过；新增订阅下一事件生效；单订阅抛任意 `Throwable` 被捕获，调用 failureHandler（其再抛也被吞），继续其余订阅，仍 ACCEPTED；不重放历史事件。
  - `subscribe`：topics 非空且每个合法、subscriber 非空；同 id+同 topics 集合内容+同 subscriber 实例幂等；同 id 不同绑定 IAE 消息含 `RTS-EVT-002`；关闭后新订阅 IAE 含 `RTS-EVT-005`；`unsubscribe` 幂等返回是否存在；`close` 幂等清待投递、拒绝新发布、保留当前事件完成对已捕获且仍绑定订阅者的通知，finally 清订阅；`lastSeq` 保留；无静态可变/线程/时钟/日志/诊断。

### `com.gtnhrts.rts.core.view`（10 文件）
- `ViewKey(domain,id)`：domain `[a-z][a-z0-9-]{0,31}`、id `[A-Za-z0-9._:-]{1,128}`，实现 `Comparable` 按 domain 再 id 字典序。
- `ViewSnapshot<T>(key,revision,tick,value)`：key/value 非 null、revision≥1、tick≥0 的不可变只读快照（不深拷贝 payload，调用方传不可变值）。
- `ViewPublishOutcome{APPLIED,DUPLICATE,STALE,CONFLICT,TYPE_MISMATCH,REJECTED}`（枚举顺序冻结）、`ViewPublishResult(outcome,revision,code)`：APPLIED/DUPLICATE revision≥1 code=""；STALE=`RTS-EVT-004`；CONFLICT=`RTS-EVT-006`；TYPE_MISMATCH=`RTS-EVT-007`（均返回当前 revision）；REJECTED 为 `RTS-EVT-005`（关闭/重入超限，返回当前修订或新键0）或 `RTS-EVT-008`（容量，revision=0）。
- `ViewSubscriptionId`（同订阅 id 正则，失败 `RTS-EVT-002`）、`@FunctionalInterface ViewSubscriber<T>`、`@FunctionalInterface ViewFailureHandler`、`ViewStore` 接口。
- `InMemoryViewStore`（默认 maxViews=4096、failureHandler 可空）：
  - `publish(type,key,revision,tick,value)` 按序：参数校验→关闭→重入深度≥16→同 key 旧类型不符 TYPE_MISMATCH→新 key 且条目数≥maxViews REJECTED/008→`rev<current` STALE→`rev==current` 同值 `Objects.equals` DUPLICATE / 不同值 CONFLICT（旧值保留不通知）→`rev>current` APPLIED（可跳号），替换后同步通知该 `(type,key)` 注册顺序订阅者各一次。
  - 回调异常隔离并调用 failureHandler（其再抛被吞），继续其余订阅者；分发中退订跳过；分发中新增订阅从下一事件生效；嵌套重入 publish 允许，最多 16 层同时活动 publish，第17层返回 REJECTED/005 且不改状态。
  - `find(type,key)`：不存在 Optional.empty；存在但类型不符 IAE 消息含 `RTS-EVT-007`；关闭后仍可读；`keys()` 每次按 domain/id 升序返回不可变快照；`close` 幂等：拒绝新发布/新订阅、清订阅，当前通知完成后清订阅，不删快照；`subscribe` 同 id 同绑定幂等、冲突 IAE/002、关闭后 IAE/005；`unsubscribe` 幂等；无静态可变/线程/时钟/IO。

## 偏离 / 设计裁决披露

1. **同一文档内并发语义取舍**：P026 §5 同时写“其它线程发布仅入队即返”与“实现持单把 ReentrantLock，回调在发布线程、持锁期间执行”。二者在回调期间无法同时成立；本包按更具体的实现规格采用 **单 ReentrantLock 覆盖 publish+drain+回调**，因此其它线程发布在排空后返回（不会并发回调）；同线程重入 publish 仍按规格立即入队、嵌套事件在外层返回前投递。这样保证单写者顺序/无并发回调/无死锁竞态，性能代价仅并发发布串行等待。若未来需要真正非阻塞多线程发布，应另立契约修订为无锁队列+单 drainer；本包不自行改 API/文档。
2. `EventCodes.TOPIC_UNSUPPORTED` (`RTS-EVT-003`) 仅冻结常量；P026 §4/§5 未给该码任何触发路径（非法主题按 `RTS-EVT-001`），故实现保留常量不使用，未杜撰行为。
3. `EventDraft` 敏感键护栏采用**失败关闭**的保守子串匹配（去分隔符后包含敏感词即拒），可能误伤包含 `seed/chat/token` 的合法业务键；调用方应改用非敏感摘要键，不以放宽护栏绕过。
4. `SubscriptionId`/`ViewSubscriptionId` 无效输入用 IllegalArgumentException（含 `RTS-EVT-002`）；EventBus `subscribe(null)` 等调用方错误也用 IAE 而非 NPE，符合 §5 “IAE/NPE 且消息带码”；正常运行期状态只经结果对象返回，不抛。
5. `ViewPublishResult` 对 REJECTED 仅接受 code `RTS-EVT-005` 或容量 `RTS-EVT-008`（容量 rev=0）；重入嵌套通知为直接递归（事件视图订阅者回调在锁内同步执行），达到深度16后拒绝不改变最新快照/修订。

## 验证证据（无头纯测试）

> 纯 ASCII 构建镜像 + 独立 ASCII `GRADLE_USER_HOME`，daemon JDK25、编译/测试工具链 JDK17，`--no-daemon`。未实机、未打包/安装、未改 `VERSION`。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 生产编译 | `gradlew.bat compileRtsCoreJava --console=plain --no-daemon` | `> Task :compileRtsCoreJava` 成功（`BUILD SUCCESSFUL`，见整树门禁） |
| P026 纯测试（最终代码） | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.event.*" --tests "com.gtnhrts.rts.test.core.view.*" --console=plain --no-daemon` | `BUILD SUCCESSFUL in 18s`；**22/22 PASSED / 0 FAILED**：`EventBusTest` 7、`EventSubscriptionTest` 3、`EventFailureIsolationTest` 3、`ViewStoreTest` 4、`ViewSubscriptionTest` 5 |
| 全量纯测试 + 无头门禁 | `gradlew.bat r2Check --console=plain --no-daemon` | `BUILD SUCCESSFUL in 53s`；**144 PASSED / 0 FAILED** = 纯测试 **143**（既有 121 = P011 15 + P105 15 + P005 38 + runtime 31 + control 21 + scaffold 1，新增 P026 22）+ `r2Test` 1 |
| 边界覆盖矩阵 | 5 测试类 | §6 八条：①接受/重复/非法输入与 seq；②STALE/跳号；③订阅者异常+failureHandler 也抛仍隔离；④订阅幂等/冲突/退订；⑤重入发布/分发中退订新增；⑥容量含 in-flight REJECTED、close 后 REJECTED/丢弃/幂等/当前事件完成；⑦视图 APPLIED/STALE/DUPLICATE/CONFLICT/TYPE_MISMATCH；⑧订阅读后修订每修订一次、异常隔离、回调退订/新增、关闭后 find/keys 可读+subscribe 拒、超 maxViews 008、重入深度16后 REJECTED/005 状态不变、find 错类型 007、keys 排序、敏感键 001。另覆盖并发发布 4线程×50 唯一连续 seq、字段不可变/边界32项/256字符/敏感词变体、结果对象非法组合 |
| 依赖/红线扫描 | 生产源码 import 与模式搜索 | event：仅 JDK `java.util.*` + `java.util.concurrent.locks.ReentrantLock`；view：仅 JDK + `core.event.EventCodes`；无 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts`/`core.diag`/`core.task.model`/`core.sched`/`core.ledger`/`System.out`/`ThreadLocal`/sleep/墙钟；无静态可变状态 |
| 实机 | — | **未做**（纯内存事件/视图核心，无 MC/UI/线程池运行面；P014 注册、P027/P028/P064/P109/P113/P141 消费属后续实机/实现包） |

## 回执

```text
P026 完成回执
- 结论：DONE_WITH_CAVEAT（实现/22测试/整树 r2Check 144通过，待总控合入；caveat=§5 内“其它线程仅入队即返”与“持锁执行回调”冲突，按具体实现约束采用单锁同步 drain，已在交接披露）
- 写集：12 个 core.event + 10 个 core.view 源文件 + 5 纯测试 = 27 新文件；另加交接/总览；无越界/无 API/无语言资源
- 测试：P026 22/22 PASSED；整树 r2Check BUILD SUCCESSFUL 53s，144 PASSED / 0 FAILED（纯测试143 + r2Test1）
- 实机：未做（纯核心）
- 偏离：并发语义按单 ReentrantLock 实现规格取舍；RTS-EVT-003 预留常量未触发；其余字段/枚举/接口/码与 P026 §4/§5/§6 一致；无契约缺口（未新增共享 API）
- 未解决：本分支待总控复核合入；后续 P014 创建并注册 DomainEventBus/ViewStore、停机先 close；P027 终态事件用 EventTopics.ASYNC；其他域只依赖接口
- 给后继接口：DomainEventBus/InMemoryEventBus(int,EventFailureHandler)、EventDraft/DomainEvent/EventTopics/EventCodes/PublishResult；ViewStore/InMemoryViewStore(int,ViewFailureHandler)、ViewKey/ViewSnapshot/ViewSubscriber/ViewFailureHandler/ViewPublishResult；只经接口与结果码，不 import InMemory*
```
