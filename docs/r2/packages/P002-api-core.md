# P002 · API 核心：任务、指令、控制与命令

| 字段 | 值 |
|---|---|
| 包 ID | P002 |
| 名称 | API 核心：任务、指令、控制与命令 |
| 模块 | `api`（`rtsApi` 纯契约 source set） |
| 重要度 | P0 |
| 波次 / 并行组 | W0 / W0-B |
| 实现顺序 | 2 |
| 前置包 | P001 |
| 后继影响 | P003–P007、P015、P017–P028、P104、P117 及所有引用 `api.core` 的包 |
| 写集 | 新增 `src/rtsApi/java/com/gtnhrts/rts/api/core/` 下的 `package-info.java` 与 30 个类型源文件（§3，含 `CancelToken`） |
| 完成后状态 | 任务/指令/控制/命令的值对象、服务接口、常量、错误码与边界冻结；`rtsApi` 仅依赖 JDK 可编译；C01 §2 的 FQCN/签名/常量可被 P003–P028 直接引用 |

## 1. 四层边界

- **做什么**：把 `docs/r2/contracts/C01-核心运行时与任务契约.md`（下称 C01）冻结的 30 个类型（含 `CancelToken`）落盘到 `com.gtnhrts.rts.api.core`，为任务生命周期、唯一指令执行、玩家控制让出、命令幂等与恢复交接提供唯一公共类型；冻结常量顺序、record 字段、接口签名与 `RTS-CORE-xxx` 错误码。
- **不做什么**：不写实现类（任务调度/指令执行器/账本/状态机/命令总线/恢复协调器/诊断/国际化分别归 P015、P017–P028、P007、P010、P011）；不定义 `PlayerControl` 及其 `ControlOwner`/`ControlLease`/`PlayerControlState`（`api.nav`，P003 写集，P002 不 import）；不定义 `SupplyClaim`/`Reservation`（P004）、世界/交互/配方/蓝图/UI 类型；不定义团队/服务端类型（延期，D01–D07）；不写持久化 codec、测试或构建脚本。
- **以什么形式**：`src/rtsApi/java/com/gtnhrts/rts/api/core/` 下每个 `public` 顶层类型一个 `.java` 文件（文件名 = 类型名），字段/方法/枚举常量与 C01 §2 逐字一致；record 只声明组件与 C01 冻结的静态方法签名，接口只声明方法；不写方法体、私有字段、内部类；不写 Gson 注解、`Serializable`、`@Nullable` 外挂注解；不写 `sealed`、text block 或 Java 18+ API。
- **做到什么程度**：`compileRtsApiJava` 仅以 JDK 为 classpath 通过；29 个 FQCN 存在且签名/常量顺序可被 `javap`/P016 ArchUnit 核对；`rtsApi` 无 `net.minecraft.*`、`cpw.mods.*`、`net.minecraftforge.*`、旧 `com.gtnhrts.*`、Gson、JUnit import；C01 §7 测试类在实现包落地时直接对本包签名编译；本包不做运行时验证、不代替实现包测试。

## 2. 上下文（只读这些）

- `contracts/C01-核心运行时与任务契约.md`（最高优先：FQCN、字段、签名、枚举顺序、状态迁移、不变量、错误码、边界表、测试类名均以它为准；冲突时停工报告 `CONFLICT(P002, C01)`，不自行改名或增删）。
- `02-目标架构与模块边界.md` §2、§6、§14；`05-共享契约总览.md` §2、§4、§5；`04-施工规范、工具链与GitHub协作.md` §2–§5；`09-决策记录.md` ADR-06、ADR-07、ADR-17；`index/packages.csv` 的 P002 行；P001 脚手架（source set/依赖方向、任务/指令/控制/预留、`RtsServices` 注册表、写集/工具链/风格、Git/PR）。
- 边界引用：`api.nav.PlayerControl`/`ControlOwner`/`ControlLease`/`PlayerControlState`（P003 写集，P019 实现）、`SupplyClaim`/`Reservation`（P004）、`Diagnostic`/`MessageKey`（P007/P011）只在语义/错误码层衔接，不 import、不重复定义；其余源码不用读。

## 3. 精确写集

目录固定为 `src/rtsApi/java/com/gtnhrts/rts/api/core/`；共 31 个文件（1 个 `package-info.java` + 30 个类型），均为**新增**、文件名即类型名；`package-info.java` 只放包声明与一行说明：

```text
package-info.java
TaskId.java CancelToken.java TaskKind.java TaskState.java TaskSpec.java TaskView.java TaskProgress.java TaskAction.java TaskOutcome.java
TaskFailure.java TaskDriver.java TaskContext.java TaskService.java TaskGroup.java TaskFilter.java
InstructionId.java Instruction.java InstructionPolicy.java InstructionHandler.java InstructionContext.java InstructionProgress.java
InstructionStatus.java InstructionResult.java
CommandId.java CommandOrigin.java CommandContext.java RtsCommand.java CommandResult.java RtsServices.java RecoveryReport.java
```

- 禁止新增/修改：`build.gradle.kts`、`src/rtsApi/java/com/gtnhrts/rts/api/package-info.java`（P001）、P003–P007 的任何文件、`src/rtsCore/**` 及任何实现/测试/资源/文档（`docs/r2/packages/P002-api-core.md` 本身除外）；不新增 `api.core` 之外的公共类型、`Impl`/`Default*`/`*Factory`/`*Codec`/`*Util` 或测试替身。

## 4. 类型规格

以下声明均 `public`（省略修饰符）；字段/方法/常量以 C01 §2 为准，本包只补空值、不可变性与序列化口径。

```java
record TaskId(UUID value) { static TaskId of(UUID v); static TaskId parse(String text); String canonical(); }  record TaskKind(String id) { static TaskKind of(String id); }
enum TaskState { DRAFT, READY, RUNNING, WAITING, PAUSED, NEEDS_ATTENTION, RECOVERING, COMPLETED, FAILED, CANCELLED; boolean isTerminal(); }
record TaskSpec(TaskKind kind, String titleKey, TaskId parent, Map<String,String> params) {}  record TaskProgress(int done, int total, String detailKey) {}
record TaskFailure(String code, String messageKey, Map<String,String> args, boolean retryable) {}  record TaskView(TaskId id, TaskSpec spec, TaskState state, TaskProgress progress, long revision, TaskFailure failure, List<TaskId> children, InstructionId activeInstruction) {}
enum TaskAction { CREATE, START, PAUSE, RESUME, CANCEL, ACKNOWLEDGE, REORDER }  record TaskOutcome(boolean accepted, TaskId taskId, TaskAction action, TaskState state, long revision, TaskFailure failure) {}
record TaskGroup(TaskId parentId, List<TaskId> orderedChildren, long revision) {}  record TaskFilter(Set<TaskState> states, TaskKind kind, TaskId parent, boolean topLevelOnly) { static TaskFilter all(); }
interface TaskContext {
  TaskId taskId(); TaskSpec spec(); TaskView view(); long tick(); RtsServices services(); InstructionId newInstructionId(); boolean requestInstruction(Instruction instruction);
  void reportProgress(TaskProgress p); void await(String reasonKey, long wakeAtTick); void wake(); void complete(); void fail(TaskFailure f);
}
interface TaskDriver {
  TaskKind kind(); void onStart(TaskContext c); void onTick(TaskContext c); void onInstructionResult(TaskContext c, InstructionResult r);
  void onPause(TaskContext c); void onResume(TaskContext c); void onCancel(TaskContext c); void onRecover(TaskContext c, RecoveryReport report);
}
interface TaskService {
  TaskOutcome create(TaskSpec spec); TaskOutcome apply(TaskId id, TaskAction action, long expectedRevision); TaskOutcome reorder(TaskId parentOrNull, List<TaskId> orderedChildren, long expectedRevision);
  Optional<TaskView> find(TaskId id); List<TaskView> list(TaskFilter filter); TaskGroup rootGroup(); TaskGroup group(TaskId parentId);
}
```

```java
record InstructionId(UUID value) { static InstructionId of(UUID v); static InstructionId parse(String text); String canonical(); }
record InstructionPolicy(boolean worldMutating, int timeoutTicks, boolean cancelOnYield) { static InstructionPolicy query(int timeoutTicks); static InstructionPolicy world(int timeoutTicks, boolean cancelOnYield); }
record Instruction(InstructionId id, TaskId taskId, String kind, Map<String,String> args, InstructionPolicy policy) {}  enum InstructionStatus { INTENT, RUN, COMPLETED, PARTIAL, FAILED, CANCELLED, UNCERTAIN; boolean isTerminal(); boolean isConfirmed(); }
record InstructionProgress(int done, int total, String detailKey) {}  record InstructionResult(InstructionId instructionId, InstructionStatus status, String code, String messageKey, Map<String,String> evidence, long observedAtTick) {
  static InstructionResult running(InstructionId id, String messageKey, long tick); static InstructionResult terminal(InstructionId id, InstructionStatus s, String code, String key, Map<String,String> evidence, long tick); }
interface InstructionContext { InstructionId instructionId(); TaskId taskId(); long tick(); boolean cancelRequested(); RtsServices services(); void reportProgress(InstructionProgress p); <T> T state(Class<T> type); void state(Object value); }
interface InstructionHandler { String kind(); InstructionResult begin(InstructionContext c, Instruction i); InstructionResult tick(InstructionContext c); InstructionResult reconcile(InstructionContext c, Instruction i); }
```

```java
record CommandId(UUID value) { static CommandId of(UUID v); static CommandId parse(String text); String canonical(); }  enum CommandOrigin { PLAYER_UI, HOTKEY, CHAT, AI_HTTP, MODULE, RECOVERY, TEST }
record RtsCommand(CommandId id, String name, Map<String,String> args, CommandOrigin origin, String actor) {}  record CommandContext(CommandId id, CommandOrigin origin, String actor, long tick, Map<String,String> attributes) {}
record CommandResult(CommandId id, boolean accepted, String code, String messageKey, Map<String,String> data, long revision) {}  interface RtsServices { <T> Optional<T> find(Class<T> type); <T> T require(Class<T> type); boolean has(Class<?> type); }
record RecoveryReport(long observedAtTick, List<TaskId> tasksToPause, List<TaskId> tasksNeedingAttention, List<InstructionId> unconfirmedInstructions, List<String> diagnosticCodes) {}
```

**通用约束**：除 C01/本节注明可空者外，字段、参数、返回值均非 null；null 入参抛 `NullPointerException`，非法值抛 `IllegalArgumentException`；`Map`/`List`/`Set` 入参复制为不可变集合并保留迭代顺序，拒绝 null 元素；空集合/空串为合法值，不得用 null 代替。仅含 JDK 值类型（UUID/String/boolean/int/long/不可变集合），无 Gson 注解、不实现 `Serializable`；持久化/日志由 P009/P015/P018/P020 用显式 codec（Gson 2.2.4 兼容 API）按 record 字段名读写，字段名即稳定键，不持久化运行期对象/MC 引用。`titleKey`/`messageKey`/`detailKey`/`reasonKey` 均为 P011 消息键字符串（`MessageKey` 的规范文本）；`canonical()` 为 36 位小写 UUID 文本，`parse` 只接受标准 8-4-4-4-12 形式，非法抛 `IllegalArgumentException`；ID 永不复用、按值比较。

- `TaskId` / `InstructionId` / `CommandId` / `TaskKind`：前三个为不透明稳定标识，`of` 拒绝 null，不得用序号/玩家名/坐标拼接；`TaskKind` 稳定 id 形如 `<module>.<name>`（小写、点分隔，如 `automation.craft`），`of` 拒绝空/非法格式，注册后不可变；`create` 遇未知 kind 拒绝 `001`；指令 kind 未注册拒绝 `017`。
- `TaskState`：顺序冻结；`isTerminal()` 仅 `COMPLETED`/`FAILED`/`CANCELLED` 为 true；其余（含 `NEEDS_ATTENTION`、`RECOVERING`、`PAUSED`）为非终态。
- `TaskSpec`：`kind` 非空；`titleKey` 为非空 `rts.*` 键（不存玩家自由文本）；`parent` 可空（null=顶层）；`params` 非空不可变、键值非空（core 不解释，driver 解析）；`create` 校验 kind/父约束/参数，非法 `001`/`005`。
- `TaskProgress`：`done>=0`；`total<0` 表示未知；`total>=0` 时 `0<=done<=total`；`detailKey` 非空串（可为 `""`）；初始 `(0,-1,"")`；提交时校验，非法 `001`。
- `TaskFailure`：`code` 匹配 `RTS-<AREA>-<NNN>`（本包 `RTS-CORE-xxx`）；`messageKey` 非空；`args` 不可变，不得放密钥/token/服务器地址/聊天/精确坐标；`retryable=true` 表示可另建新任务/子任务重试（新 `TaskId`），绝不重放旧指令。
- `TaskView`：不可变只读快照；`progress` 非空；`failure` 可空（仅失败/需注意时非空）；`children` 不可变、为直接子任务 id 且按组队列序；`activeInstruction` 可空（INTENT/RUN 时非空）；`revision` 见 §5；UI/模块不得改其内容或据其直接改状态。
- `TaskAction` / `TaskOutcome`：`TaskAction` 顺序冻结，`CREATE` 是 `create` 的结果动作、`REORDER` 只能走 `reorder`，对 `apply` 传二者均拒绝 `003`，`START` 由核心/调度器产生；`TaskOutcome` 为每次写调用的唯一结果，`accepted` 表示是否生效，`taskId` 可空（根队列 REORDER；被拒 CREATE 无任务），`state` 非空（接受时为生效后状态，拒绝时为当前状态，任务未建立时为 `DRAFT`），`revision` 为生效后修订、拒绝时为当前修订；CREATE 成功时 `state=DRAFT`、`revision=1`；REORDER 成功时 `revision`=该组 `TaskGroup.revision`；`failure` 仅拒绝时非空；拒绝不产生任务/队列/预留/指令副作用。
- `TaskGroup`：`parentId=null` 表示根队列；`orderedChildren` 为组内全部直接成员的显式队列顺序（不可变、不重不漏）；`revision` 为组修订号（成员或顺序变化单调递增，REORDER 成功返回该值）；`rootGroup()` 返回根队列组，`group(parentId)` 返回该父的直接子任务组，未知父返回空组 `(parentId, [], 0)`。
- `TaskFilter`：`states` 非空集合、空集=不限；`kind`、`parent` 可空（null=不限）；`parent!=null` 时只返回该父直接子任务且 `topLevelOnly` 必须为 false（否则 `IllegalArgumentException`）；`topLevelOnly=true` 只返回 `spec.parent==null` 的任务；`all()`=`(Set.of(), null, null, false)`，即全部任务（含子任务），按根先序（根队列序；子任务按各自组队列序）。
- `TaskContext`：仅在 `TaskDriver` 回调内、主线程有效的任务句柄；`view()` 为当前已提交快照；`services()` 取 API 服务；`newInstructionId()` 每次返新 id；`requestInstruction` 仅在 RUNNING、本 tick 未申请、无在途指令、`PlayerControl` 为 AUTO 且持有 `ControlLease`、kind 已注册时接受并返回 true，否则 false 且无任何副作用（同 tick 第二次/已有在途 `006`；非 AUTO/无租约 `011`；未注册 kind `017`）；`reportProgress` 写进度；`await` 使 RUNNING→WAITING（`wakeAtTick==0` 无定时），`wake` 使 WAITING→RUNNING；`complete` 要求无在途指令且无非终态子任务（否则 `008`/`005`，无副作用）→COMPLETED；`fail` 要求无在途指令（否则 `008`）→FAILED，父进入终态级联 CANCEL 非终态子任务。
- `TaskDriver`：模块实现的领域驱动；一个 kind 一个注册；`onStart` 首次进入 READY 前调用一次；`onTick` 仅 RUNNING 每 tick；`onInstructionResult` 在指令终态交付后、下一次 tick 前；`onPause`/`onResume`/`onCancel` 在对应动作生效时；`onRecover` 在恢复核对时携带 `RecoveryReport`；只通过 `TaskContext` 申请指令、报进度、等待、唤醒、终结、取服务；不得直接改状态/队列/预留/世界，不得阻塞或重计算（走 P027），不得直接调 MC 的点击/开窗/放置/拆除/库存 API。
- `TaskService`：每玩家/Scope 一个实例，唯一公共写入口（装配层提供；模块只取接口）；`create` 成功返回 `CREATE` 的 DRAFT 结果（`revision=1`）；`apply` 只接受 START/PAUSE/RESUME/CANCEL/ACKNOWLEDGE 并按 §5 迁移；`reorder` 要求 `orderedChildren` 恰为当前组成员的一个排列（不重不漏、同组同玩家同 Scope），否则 `005` 且无副作用；所有 CAS 用 `expectedRevision` 与当前 `TaskView.revision` 精确比较，不匹配 `004` 且无副作用；非法状态/动作 `003`、未知任务/组 `002`、持久化或 codec 失败 `016`；`find` 缺失返回 `Optional.empty()`；`list` 按 `TaskFilter` 返回不可变快照列表；`rootGroup`/`group` 返回不可变组；不得从 driver/handler 回调内重入（拒绝且无副作用，驱动改用 `TaskContext`）。
- `InstructionPolicy`：`timeoutTicks>0`（否则 `IllegalArgumentException`）；`worldMutating=true` 为改变世界的动作（先落 INTENT 再执行），`false` 为只读查询（仍走同一执行器串行、不改世界、不写预留）；`cancelOnYield` 控制 `PlayerControl` 非 AUTO 时 RUN 指令是发取消并核对（true）还是允许已发送步骤完成确认、不再发新动作（false）；`query(t)`=`(false,t,true)`；`world(t, cancelOnYield)`=`(true,t,cancelOnYield)`。
- `Instruction`：`kind` 为已注册 `InstructionHandler` 的稳定键（`<area>.<action>`，如 `automation.move_to`）；`args` 非空不可变、键值非空（driver/handler 解析，core 不解释），不得含密钥/token/服务器地址/聊天原文/精确玩家坐标；`policy` 非空；`taskId` 必须等于当前任务；`id` 永不重用；未注册 kind `017`，同 id 重放或复用 `010`。
- `InstructionStatus` / `InstructionProgress`：`InstructionStatus` 顺序冻结，`isTerminal()` 仅 `COMPLETED`/`PARTIAL`/`FAILED`/`CANCELLED`/`UNCERTAIN`，`isConfirmed()`=终态且非 `UNCERTAIN`，`INTENT`/`RUN` 非终态，`CANCELLED` 仅用于确认未产生世界动作；`InstructionProgress` 的 `done>=0`、`total<0` 表示未知、`total>=0` 时 `0<=done<=total`，同一指令内 `done` 不回退，`detailKey` 非空串（可为 `""`），`reportProgress` 仅接受本次指令、主线程调用。
- `InstructionResult`：`status` 只能是 RUN 或终态（不得 INTENT）；RUN 时 `code=""`、`evidence` 可为空；`COMPLETED`/`PARTIAL`/`CANCELLED` 的 `code` 可为 `""`，`FAILED`/`UNCERTAIN` 必须带非空 `code` 与 `messageKey`；`COMPLETED`/`PARTIAL`/`FAILED`/`UNCERTAIN` 的 `evidence` 必须非空且可核对（观察前后、窗口/槽位、收据、差量等稳定键值，不放敏感数据）；`observedAtTick` 为观察 tick；`UNCERTAIN` 不计成功、不可重放，只能只读核对。
- `InstructionHandler`：按 kind 注册、同 kind 全局唯一（重复 `017`）；`begin` 在 INTENT 已落盘后调用，返回 RUN 或终态；`tick` 仅 RUN 时每 tick；`reconcile` 仅恢复期只读核对，不发新动作、不点击、不重放，返回终态或 `UNCERTAIN`；handler 在主线程、不得阻塞；异常/超时/窗口丢失且无确认证据→`UNCERTAIN`（`009`）且任务→`NEEDS_ATTENTION`；每玩家任一时刻至多一条非终态指令；迟到/重复/不匹配结果按 id 与 task 丢弃并记 `007`。
- `InstructionContext`：单次指令运行期视图；`tick()` 为当前 tick；`cancelRequested()` 在暂停/取消/急停/让出/超时后为 true，handler 必须停止发送新世界动作并完成安全收尾（关窗、归还游标、停输入）；`state(Class)`/`state(Object)` 是单次运行期内存状态（不持久化、不跨指令/玩家、不放 MC 对象；无值返回 null、类型不符抛 `ClassCastException`）；`reportProgress` 写进度；`services()` 取 API 服务。
- `CommandOrigin`：顺序冻结；`PLAYER_UI`/`HOTKEY`/`CHAT` 为玩家来源；`AI_HTTP` 为 AI 工具/本地 HTTP（写操作须经 P015 审批/幂等）；`MODULE` 为模块/API 调用；`RECOVERY` 为恢复/系统核对；`TEST` 仅纯测试；不定义 `TEAM`/`SERVER`（延期，D01–D07）。
- `RtsCommand` / `CommandContext`：`RtsCommand.id` 为幂等键；`name` 非空稳定命令名（`<area>.<action>`）；`args` 非空不可变、键值非空；`origin`/`actor` 非空（actor 为玩家 UUID 文本、`system`、`module:<id>`、`ai` 或 `http`）；`CommandContext` 由命令总线每次执行时构造，`id` 同 `RtsCommand.id`，`tick` 为执行 tick，`attributes` 非空不可变、只放审计/审批字段（确认令牌、计划哈希、幂等键），不得当作任务/世界状态；命令不直接改世界。
- `CommandResult`：`accepted=false` 时 `code`/`messageKey` 非空且无任务/世界/预留副作用；`accepted=true` 时 `code` 可为 `""`；`data` 非空不可变（返回视图/结果键值，不含密钥与敏感坐标）；`revision` 为该命令对应的最新任务/视图修订，无关联时为 0；同一 `CommandId` 同规范参数只执行一次并复用首个结果（含重登，P015 持久化）；同 id 不同参数 `014`；未知命令/非法参数 `013`；未授权 `015`。
- `RtsServices` / `RecoveryReport`：`RtsServices` 为装配层（P008/P021）提供的只读服务定位视图，`find` 缺失返回 `Optional.empty()`、`require` 缺失抛 `IllegalStateException`（装配错误，不作为玩家消息）、`has` 判存在；只返回 `rtsApi` 接口，不暴露实现类，不提供注册/卸载；`TaskContext.services()`/`InstructionContext.services()` 返回同一视图。`RecoveryReport` 为恢复协调器只读核对结果；`unconfirmedInstructions` 为已发送未确认指令（只读核验、不得重放）；`tasksToPause` 为核对后转 `PAUSED` 的任务，`tasksNeedingAttention` 为转 `NEEDS_ATTENTION` 的任务；`diagnosticCodes` 可为空、非空项为 `RTS-*` 或模块稳定码；`observedAtTick` 为核对 tick；列表不可变；传给 `TaskDriver.onRecover` 与玩家确认界面。

## 5. 状态、顺序与不变量

- **任务迁移（以 C01 §3 为准）**：`CREATE→DRAFT`；`START: DRAFT→READY`（READY 上幂等接受）；`READY→RUNNING`（调度器选中、`PlayerControl` 为 AUTO 且持有该任务的 `ControlLease`）；`RUNNING→WAITING`（`await`）；`WAITING→RUNNING`（`wake`/定时/子任务变化/指令结果）；`PAUSE: READY|RUNNING|WAITING→PAUSED`；`RESUME: PAUSED→READY`；`CANCEL: 任意非终态→CANCELLED`；`ACKNOWLEDGE: NEEDS_ATTENTION→PAUSED`；`RUNNING|WAITING→COMPLETED|FAILED`（仅 `complete`/`fail` 且无在途指令）；`RUNNING|WAITING|PAUSED→NEEDS_ATTENTION`（指令 UNCERTAIN、恢复发现未确认、需玩家核对）；加载→`RECOVERING→PAUSED|NEEDS_ATTENTION`（不自动 READY/RUNNING），不可恢复→FAILED（`012`）；其余组合拒绝 `003`。终态不可迁出；不提供删除；不自动重试，重试另建新任务/子任务（新 `TaskId`）。
- **队列与父子**：每任务在所属组（根队列或父任务子组）内有唯一位置；`START` 入组尾，`reorder` 显式改序，`PAUSE`/`RESUME`/`ACKNOWLEDGE` 保持原位置；调度器按组 `orderedChildren` 顺序选任务；两任务同 tick 竞争世界动作时至多一个进入 INTENT，另一个保持原状下 tick 重试。子任务经 `TaskSpec.parent` 指向同玩家/同 Scope 的已有任务；禁止成环、每任务至多一个父；子任务完成/失败/取消唤醒等待父任务；父 `complete()` 时必须无在途指令且无非终态子任务（`005`）；父进入终态级联 CANCEL 非终态子任务；父不代子记账，子任务产出只经 `SupplyClaim` 交父（P004/P017）。
- **唯一世界动作与未确认**：同一玩家任一时刻至多一条非终态指令（INTENT/RUN）；世界动作先落 INTENT 再发送；`worldMutating=true` 即世界动作，由全局唯一执行器串行；每任务每 tick 至多申请一条指令；在途指令未终结前不得申请、替换、丢弃后重发；结果按 id 与 task 校验，迟到/重复结果丢弃（`007`）；未确认（UNCERTAIN）不计成功、不计到账、永不自动重放；已发生的世界改动不因暂停/取消/急停回滚；无有效 `ControlLease` 的任务不得进入 RUNNING 或发指令。
- **暂停/急停/接管**：`P` 暂停当前任务：INTENT→CANCELLED；RUN 指令发取消并核对，未确认→UNCERTAIN 且任务 NEEDS_ATTENTION，确认→PAUSED；`Shift+P` 急停：`PlayerControl` 进入 STOPPED，全部任务停发新指令、不自动切下一项；有未确认指令的任务→NEEDS_ATTENTION，其余→PAUSED；玩家手动输入/开容器/背包/Esc/切维度/退出：`PlayerControl` 进入 PLAYER/WAITING_PLAYER 并释放租约，INTENT 取消，不抢窗；`cancelOnYield` 的 RUN 进入取消核对，未确认→UNCERTAIN→NEEDS_ATTENTION；其余任务保持原状态但不发新指令；玩家结束并重核现场后才可回 AUTO。
- **恢复**：非终态任务重载后必为 `RECOVERING`；恢复协调器（P022）只读核对意图日志、世界、背包、容器、机器并产出 `RecoveryReport`，不自动重发任何指令；INTENT 未发送→CANCELLED；RUN/UNCERTAIN→`reconcile` 只读核验，确认→COMPLETED/PARTIAL/FAILED/CANCELLED，否则保持 UNCERTAIN；有未确认→NEEDS_ATTENTION，否则→PAUSED；两者均须玩家 `ACKNOWLEDGE` 后 `RESUME` 才继续；`reconcile` 可把 UNCERTAIN 结为已确认终态，不得回到 INTENT/RUN。
- **修订与事件**：`TaskView.revision` 在 CREATE 成功时为 1，此后每次已提交的视图变化（状态、指令、进度、失败、子任务、队列顺序）使 `revision+1`；被拒/无副作用调用不改变 revision；所有写调用按 `expectedRevision` 做 CAS，失败 `004`；`TaskGroup.revision` 为组修订号，成员/顺序变化后单调递增；P026 事件/视图关联 `(TaskId, revision)`，旧 revision 丢弃、同 revision 幂等，不把旧快照当新事实。
- **重入与回调**：driver/handler 在 core 回调中同步执行；回调内可调用 `TaskContext`/`InstructionContext`；不得从回调内重入 `TaskService.create/apply/reorder`（拒绝且无副作用）；`requestInstruction` 同 tick 重复/重入只接受第一条（`006`）；handler 的跨 tick 状态只放 `InstructionContext.state`，不得放全局静态或跨指令复用。

## 6. 错误码与诊断

`RTS-CORE-001`–`017` 全部在 C01 §5 冻结，P002 不新增、不改码、不删码；错误码可出现在 `TaskFailure.code`、`InstructionResult.code`、`CommandResult.code`、`RecoveryReport.diagnosticCodes`：

- `001` TaskSpec 非法/未知 TaskKind/标题或参数非法；`002` 任务/组/指令不存在；`003` 当前状态不允许该动作或转换（含对 REORDER 调 apply）；`004` `expectedRevision` 不匹配（CAS 失败）；`005` 父子约束违反（跨玩家/作用域、成环、父完成时有非终态子任务）；`006` 指令申请被拒（非 RUNNING、本 tick 已申请、已有在途指令、非 AUTO/无租约）；`007` 指令结果与当前指令/任务不匹配（迟到、重复或已终结）；`008` 有在途指令时试图 complete/fail/终结任务；`009` 指令超时/异常/窗口丢失且无确认证据→UNCERTAIN。
- `010` 试图重放未确认指令或复用 InstructionId；`011` PlayerControl 非 AUTO 或无租约阻止自动执行/让出失败；`012` 恢复核对失败、数据不可恢复或确认后仍不一致；`013` 命令未知或参数非法；`014` 命令幂等冲突（同 CommandId 不同参数）；`015` 命令/动作未授权（细码由 P025 映射，仍归本表）；`016` 任务/指令/命令记录持久化或编解码失败（不覆盖旧记录）；`017` 指令 kind 未注册或 handler 重复注册。

- 玩家可见文本一律 `messageKey` + `args`/`data`，由 P011 解析；不得把异常文本、`toString()` 或键名直接显示给玩家；缺键回退英文并记诊断。
- 诊断事件、严重度、脱敏与导出归 P007/P010：`TaskFailure.args`、`InstructionResult.evidence`、`CommandResult.data` 与 `RecoveryReport.diagnosticCodes` 只放可脱敏字段，不含密钥/token/服务器地址/聊天/精确玩家坐标；失败只记录稳定码与证据，不泄露敏感数据。

## 7. 边界条件表（15 条）

| # | 输入/触发 | 期望行为 |
|---:|---|---|
| 1 | driver 同一 tick 连续两次 `requestInstruction`（含回调内重入） | 只接受第一条；第二条 false 并记 `RTS-CORE-006`，无第二条意图 |
| 2 | 上一指令处于 INTENT/RUN，driver 再次申请或替换 | 拒绝 `RTS-CORE-006`；不排队第二条、不替换在途指令 |
| 3 | 指令超时、窗口身份失效、handler 抛异常 | 指令→`UNCERTAIN`；任务→`NEEDS_ATTENTION`；不重放、不计成功 |
| 4 | 急停时指令仅 INTENT 未发送 | →`CANCELLED`；无世界动作；对应任务→`PAUSED` |
| 5 | 急停时指令已发送未确认 | →`UNCERTAIN`；任务→`NEEDS_ATTENTION`；不自动切换队列下一项 |
| 6 | 暂停时游标有物、窗口打开、合成输入按住 | handler 取消/安全收尾（归还游标、关窗、清合成输入）；确认→`PAUSED`，未确认→`NEEDS_ATTENTION` |
| 7 | 玩家打开背包/容器或按 Esc | `PlayerControl`→PLAYER/WAITING_PLAYER 并释放租约；INTENT 取消；不抢窗；未确认→`NEEDS_ATTENTION`；结束后重核才回 AUTO |
| 8 | 子任务完成并产出 | 产出以 `SupplyClaim` 交父任务；父消费前其它任务不可占用；父仍 WAITING 直至被唤醒 |
| 9 | 父任务 `complete()` 时仍有非终态子任务 | 拒绝 `RTS-CORE-005`；父保持 RUNNING/WAITING；不改变子任务 |
| 10 | 两个任务同 tick 都想发世界动作 | 按队列顺序至多一个进入 INTENT；另一个无指令，下 tick 重试 |
| 11 | 任务取消后旧指令结果迟到（旧 revision/旧事件） | 按 id/revision 不匹配丢弃并记 `RTS-CORE-007`；不得把已取消任务改回运行态；旧 revision 事件丢弃 |
| 12 | 同 CommandId 同参数重复提交（重入或重登） | 返回首个结果，不重复执行；同 id 不同参数→`RTS-CORE-014` 且不执行 |
| 13 | 重登加载 RUNNING 且有 RUN/UNCERTAIN 指令 | 任务→`RECOVERING`；只读 `reconcile`；确认→`PAUSED`，未确认→`NEEDS_ATTENTION`；不重发；玩家 `ACKNOWLEDGE`+`RESUME` 后才继续 |
| 14 | 申请未注册 kind 的指令 | 拒绝 `RTS-CORE-017`；不写 INTENT、无世界动作；任务状态不变 |
| 15 | 指令返回 PARTIAL（部分到账） | 只记录已确认量/收据；任务保持 RUNNING；driver 据部分结果决定下一步，不重放未确认部分 |

## 8. 测试类与命令

- 本包写集只含 API 源文件，**不新增/不修改测试类**；C01 §7 已冻结测试类名，由实现包落地：`core.task.TaskLifecycleTest`、`core.task.TaskGroupOrderTest`（P018/P024）、`core.action.InstructionLifecycleTest`、`core.action.InstructionReconcileTest`（P020）、`core.sched.SingleInstructionGateTest`（P021）、`core.control.PlayerControlStateMachineTest`（P019）、`core.recovery.RecoveryReportTest`（P022）、`core.command.CommandIdempotencyTest`（P015）；每类须覆盖正常、边界与失败/恢复路径，使用 `FakeClock`、确定性 `IdGenerator`、内存存储，不依赖墙钟/随机/真实存档，断言本包类型与 C01 §3–§6 一致、不新增第二套类型；P002 合并验收在 P001 合入后执行：

```powershell
.\gradlew.bat compileRtsApiJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：`compileRtsApiJava` 成功且 classpath 仅 JDK；`rtsPureTest` 的 `core.*` 在实现包合入后全绿；`r2Check` 通过（含 P016 ArchUnit 对 `rtsApi` 的纯边界检查）。P002 自身不为这些测试的通过负责；发现 C01 缺类型/签名矛盾时停工并报告 `BLOCKED`/`CONFLICT(P002, C01)`，不自行加类型。

## 9. GitHub 交付

- 分支 `pkg/P002-api-core`（从含 P001 的最新 `rewrite-v2` 拉出）；提交 `feat(r2-api): freeze core task, instruction, control and command contracts`（只含 §3 的 30 个文件；可拆“任务/指令/命令”小步，每步可编译）；PR 标题 `[P002] API 核心：任务、指令、控制与命令`；标签 `r2`、`wave-0`、`priority-p0`、`module-api`；里程碑 `R2 W0`；正文：写集清单；C01 对齐说明（类型/枚举顺序/字段/签名/错误码）；`compileRtsApiJava` 输出；未新增测试的原因与测试归属；未实机（纯 API，无运行时行为）；未解决项；回执。

## 10. 红线与回执

- 只写 §3 的 30 个文件；不改 C01、P001/P003–P007、`rtsCore`/`rtsAutomation` 等实现、构建/CI/发布脚本、其它包说明与索引；需要改共享文件或契约时停工报 `BLOCKED`，不先改。
- 不得引入 MC/Forge/GT/AE2/LP/旧 `com.gtnhrts.*`/Gson/JUnit/ArchUnit 依赖或 import；不得用 `sealed`、text block、record 解构、虚拟线程、Java 18+ API；不得写实现代码、codec、调度/状态机逻辑、测试替身或静态可变状态。
- 不得改 C01 冻结的 FQCN、枚举常量及顺序、record 字段、方法签名、错误码；不得新增 `api.core` 公共类型/常量/错误码；不得把团队/服务端类型带入；不得在 `args`/`data`/`evidence` 中放敏感数据。
- 回执（PR 末尾与最终消息）：

```text
P002 完成回执
- 结论：DONE / DONE_WITH_CAVEAT / BLOCKED
- 写集/验证：30 个文件与 §3 一致；compileRtsApiJava 输出；29 类型/常量/签名核对；无 MC/Gson import
- 测试/偏离：未新增（纯契约包）；C01 §7 归属；偏离/未解决：无 / 列表（契约冲突写 CONFLICT(P002, C01) + 位置）
- 后继接口：api.core 29 类型 + PlayerControl(api.nav)/SupplyClaim(P004) 边界
```
