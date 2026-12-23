# P118 · 自动挖矿任务、安全与撤退

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P118 · 自动挖矿任务、安全与撤退 |
| 模块 / 源集 | 可选 `exploration.mining`（默认关）；实现 `rtsAddons` 的 `addons/exploration/mining`，纯逻辑与 MC 适配分层；测试 `rtsPureTest` + `r2Test` |
| 重要度 / 波次 / 并行组 | P2 / W6 / W6-A |
| 顺序 / 前置 | 顺序 118；前置 P018（任务）、P043（取料/存仓/回仓）、P044（合成输入）、P046（动作与回执）、P117（实测数据）；契约 C01/C02/C03/C07 |
| 后继影响 | 只向 P144 的实测/耗尽导入提供兼容证据；本包不写 P117、P119、P120、P144 或其它包 |
| 写集 | 仅 §3；模块无自有数据格式，任务状态归 P018，实测/耗尽证据归 P117，余料/回仓归 P043 |
| 完成后仓库状态 | 默认关；仅在 AUTO 且有有效租约时执行；只挖 P117 的 `MEASURED` 暴露矿面；安全/撤退/无进展可停；不依赖种子 |
| 契约引用 | C01 §2/§3/§4/§6（任务、指令、恢复）；C02 §3/§4（存仓/余料）；C03 §2/§4/§5/§6/§9（快照、控制、寻路、交互）；C07 §3/§4（模块、输入、UI 边界） |
## 1. 四层边界
- **做什么**：把“实测矿床”变成可执行、可停的挖矿任务；用 P117 可见矿面选目标，核对可达、工具、背包、危险与退路；经 P018 任务/指令门发动作，经 P043 回仓，处理无进展与恢复。
- **不做什么**：不实现世界读取、寻路/寻路执行、破坏/放置、开窗点击、背包移动或存储逻辑（归 P029/P039/P040/P041/P043/P046）；不做地图/UI（P119）、种子预测（P120）、农田（P121）；不挖预测/推断矿、不探矿、不挖通道/搭桥/垫脚、不自动合成/修理/附魔工具；不写日志/导出/协作包/团队/服务端。
- **以什么形式**：`MiningTaskDriver` 实现 C01 `TaskDriver`；`MiningPorts` 只注入 C03/P043/P046 的冻结端口与回执；`OreFaceSelector`/`MiningSafetyGuard`/`RetreatPlanner`/`NoProgressGuard`/`InventoryGuard`/`ToolGuard` 为纯策略；MC 仅出现在测试/接线边界，不直接触 `Minecraft` 类。
- **做到什么程度**：仅 AUTO+租约下推进；每步先核现场再选面；待发、已发、确认三态分开；危险、无安全退路、工具不足、背包/存仓受阻、无进展均停而不重放；恢复只读核对；实机项按“未实机+步骤”交付，不把无头 fake 测试写成实机。
## 2. 上下文与接口（只读）
- **P018/C01**：任务只经 `TaskService` 创建/变更；driver 只经 `TaskContext` 报告进度/完成/失败；世界动作只经 `requestInstruction`，一次仅一条在途指令；`TaskId`/`InstructionId` 不复用；暂停、急停、让出、重登按 C01 状态机，不另造任务状态。
- **P043/P046/P044**：回仓、余料、背包查看走 P043 的冻结端口；破坏/移动/使用/工具需求与回执走 P046 的 action/instruction kind；需合成键鼠时只由 P044 `InputBridge` 发送，本包不直接按键/点击。端口缺失或所需 kind 未注册时按 `BLOCKED` 上报，不私建 handler。
- **P117/P029/P039/P041**：P117 `SurveyStore`/`OreVision` 提供实测矿床、`MEASURED` 证据、暴露面与复查；P029/C03 提供加载态/方块事实；P039 给可达站位与路线；P041 给交互身份与收据。未加载/被遮挡不算已见，不作为目标，也不据此标采空。
- **种子边界**：本包不读种子、不调用 P120、不接受种子参数；只消费 P117 `MEASURED`；`PREDICTED`/`INFERRED`/`UNKNOWN` 不进入开挖集合；预测数据再多也不能让任务变可行。
- **控制/恢复**：每 tick 核对 C03 `PlayerControl.canAutoRun()` 与有效 `ControlLease`；非 AUTO、暂停、急停、玩家输入/开窗即停发新动作；重登后只读 `reconcile`/`RecoveryReport`，未确认指令→`NEEDS_ATTENTION`，不自动继续、不自动回仓、不自动重进矿点。
## 3. 精确写集
```text
src/rtsAddons/java/com/gtnhrts/rts/addons/exploration/mining/
  package-info.java  MiningModule.java  MiningTaskDriver.java  MiningTaskRequest.java  MiningPolicy.java
  MiningStopReason.java  MiningProgress.java  OreFaceSelector.java  MiningSafetyGuard.java  RetreatPlanner.java
  NoProgressGuard.java  InventoryGuard.java  ToolGuard.java  MiningPorts.java  MiningDiagnostics.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/exploration/mining/
  OreFaceSelectorTest.java  SafetyRetreatTest.java  NoProgressGuardTest.java  MiningTaskDriverTest.java  fakes/
src/test/java/com/gtnhrts/rts/addons/exploration/mining/MiningModuleSmokeTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/exploration.mining.lang
```
- 只新增上列文件；同目录只允许同族小类型/端口。禁止修改：`build.gradle.kts`、`src/rtsApi/**`、P018/P043/P044/P046/P117 文件、`main`/旧代码、其它源集、共享语言、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.rts.addons.exploration.mining`）
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `MiningTaskRequest` | `depositId, dimension, maxOreBlocks, returnStorage, policy` | 由 `TaskSpec.params` 严格解码；矿点存在且为 `MEASURED`，维度/作用域一致；`returnStorage` 必须可解析；非法创建即拒、零动作；不接收种子/预测 id |
| `MiningPolicy` | `maxOreBlocks=64, maxTicks=12000, noProgressTicks=200, maxNoProgressWindows=3, minFreeSlots=4, toolDurabilityReserve=8, maxRechecks=3, retreatTimeoutTicks=600`；`standard()` | 非正/越界即拒绝；运行中不可变；所有阈值来自策略，不散落魔数；`maxTicks` 仅是任务安全上限 |
| `MiningTaskDriver` | `kind()="exploration.mining.mine"`；`onStart/onTick/onInstructionResult/onPause/onResume/onCancel/onRecover` | 只当编排器；现场不足时暂停/请求核对，不凭旧数据挖；无 `ControlLease` 不发指令；只记账 C01 确认结果 |
| `MiningPorts` | 注入 `WorldPort`（快照/加载/危险/站位/可达）、`InventoryPort`（空位/工具/耐久，只读）、`ActionPort`（P046/P043 指令 kind 与回执）、`ReturnPort`（P043 存仓/余料） | 全部只读查询或经 C01 指令发动作；端口实现由既有包/装配提供；本包不持有 `World`/`EntityPlayer`/`ItemStack`/`Container` 引用，不写库存/世界 |
| `OreFaceSelector` | `select(request, snapshot, survey, policy)` → `Optional<OreFace>` 或拒绝原因 | 只在目标矿床、`MEASURED`、已加载区块内选暴露矿面；矿块须有至少一个非实心可接近面/可见面；被墙遮挡、未加载、已空气、非目标矿种不选；稳定排序，无随机 |
| `MiningSafetyGuard` / `RetreatPlanner` / `NoProgressGuard` / `InventoryGuard` / `ToolGuard` | `evaluate(...)`、`planRetreat(...)`、`observe(receipt/tick)`、`canBreak/add` | 安全判定只看已加载事实与已确认回执；`UNSAFE` 禁止开挖；退路只用可行走路线；无进展/空位不足/工具不足显式返回停因，不默认放行 |
| `MiningStopReason` / `MiningProgress` / `MiningDiagnostics` | `NO_MEASURED_TARGET, DEPOSIT_STALE, NO_EXPOSED_FACE, UNREACHABLE, NO_SAFE_ROUTE, HAZARD, TOOL_MISSING, TOOL_LOW, INVENTORY_FULL, STORAGE_BLOCKED, DEPOSIT_UNCONFIRMED, NO_PROGRESS, CONTROL_LOST, CANCELLED, DEPLETED`；进度=`confirmedBroken/confirmedCollected/positionProgress/deposits` | 停止原因与进度为稳定枚举/记录；诊断 reason 段 `EXPLORATION.MINING.<REASON>`，仅带 `dimension/reason/count/limit`，不带种子、NBT、背包明细、玩家名或精确坐标；消息只给 MessageKey |
## 5. 实现规格
- **状态与入口**：无持久自有状态/无全局静态。任务参数、任务阶段、当前目标、在途指令 id、已确认进度与安全状态保存在 driver 会话/task 数据（经 P018）；重登由 `onRecover` 从只读核对重建，禁止从旧字段续发。任务新建时校验请求并只创建 `TaskSpec`；创建失败零副作用。
- **主循环**：每 tick 仅在 AUTO+租约下运行；先核对控制与超时；有在途指令则等待回执，不叠发；否则计算安全/退路/空位/工具，选一个动作经 P018 发出；动作种类限 P046/P043/P039 已注册指令；一动作一收据；`PARTIAL` 只记确认量；`UNCERTAIN` 保留在途未知，转 `NEEDS_ATTENTION`，不重放。
- **目标与确认**：目标矿床必须 `MEASURED` 且未 `DEPLETED`；`needsRecheck` 先复查。每步动作前重读目标面/站位/危险，变化即丢弃候选并重选（最多 `maxRechecks`）；破坏确认以 P046 收据+读回为准；仅确认后才向 P117 记实测或标耗尽。未加载、不可达、工具不足、背包满不是采空，不标 `DEPLETED`。
- **破坏/工具/背包**：只用要求工具与耐久余量足够的工具，绝不用错工具/空手挖矿；低于储备或工具消失即停；不自动制作/修理/附魔。每次动作前查空位；空位不足先回仓；不得丢地、销毁、超堆叠或把未确认存入当完成。存仓以 P043 收据为准，部分成功只记部分，余料保留并重试/暂停。
- **安全与撤退**：每步破坏前必须有当前站位到安全撤退点/存仓点的可行走路线；不得挖脚下方块/承重支撑、不得挖穿液体/岩浆/流沙砾石/悬空落物、不得在水/岩浆/窒息/坠落危险中作业；不得挖非矿块开路、搭桥、垫脚或飞行。危险出现时取消未发动作、等待已发回执、按退路撤；无安全路线→原地停、`NO_SAFE_ROUTE`/`NEEDS_ATTENTION`，绝不挖路逃生。
- **无进展/恢复/线程**：进度只认确认破坏、确认位移≥1 格、确认存仓，不认点击/挥动；窗口内无进展先复读复选，连续 `maxNoProgressWindows` 次仍无进展则停；在途超时按 C01 转未知。全部入口主线程；不建线程/定时器/异步缓存；无头测试不得启动客户端；真实动作由后续实机接线验证。
- **错误**：不新增全局错误码；任务拒绝对话用既有 `TaskFailure`/`RTS-CORE-*`/`RTS-INT-*`，模块诊断按上表 reason；异常文本只进诊断（脱敏），不进玩家消息；不因单次读取异常崩 tick；禁用模块先停任务、取消未发、保留数据，重启用需重新核对现场。
## 6. 算法预置
- **候选准入**：`MEASURED` > 其余一律拒；矿面必须位于目标矿床实测边界、已加载、可见/可接近；从 `visibleOres` 与站位候选求交；排除被遮挡面、未加载面、流体/危险邻面、会暴露岩浆或流体的面。
- **排序**：安全优先（无危险、无落物、退路存在）→ 可达（路径最短、站位稳定）→ 视线/触距有效 → 距离与 `(x,y,z)` 字典序；无随机/无“最近但危险”的例外；目标块变化则丢弃并重算，不盲挖旧坐标。
- **危险档**：相邻/下方岩浆、火、其他伤害流体；目标面开启会流入水/岩浆；上方落沙/砾石/可疑承重；站位头部/脚部受阻、坠落高度>3、末地虚空边；玩家/实体占据站位按 C03 事实；命中任一即 `HAZARD`，不得先挖后看。
- **撤退预置**：优先回到 `returnStorage` 安全站位，其次最近已确认安全站位/地表；只允许真实可行走移动，路径步数与时间受策略限制；途中出现新危险在最近安全格停并核对，不继续穿越；回仓/撤退优先于继续挖矿；未确认在途动作时先核对再退。
- **回仓预置**：`freeSlots<=minFreeSlots`、背包达到容量阈值、任务完成、危险/暂停且安全可达时触发；P043 存仓前核对存储身份/容量/守卫；部分存入按收据记余料；存储满、无权限、未确认→保留物品并暂停，不丢地换空间。
- **无进展预置**：仅三个确认信号推进；`noProgressTicks` 内无信号→复读/重选/重核退路；重试次数耗尽→停止并保留任务与证据；在途指令未回时不判“卡死”，按 C01 超时处理；停机后不自动重启、不自动换矿点。
- **无种子**：不派生、不查询、不缓存种子预测；任务参数中任何 seed/预测 id 一律非法；P117 的 `INFERRED`/`PREDICTED` 仅可在 UI 展示，不能进 `OreFaceSelector`。
## 7. 边界表（10 条）
| # | 输入/触发 | 期望行为 |
|---:|---|---|
| 1 | 目标为 `PREDICTED`/`INFERRED` 或任务参数带种子/预测 id | 拒绝创建或 `NO_MEASURED_TARGET`；零动作；不把预测写实测 |
| 2 | 目标矿全部被遮挡、在未加载区块或不可达 | 不选面、不挖通道；保持原证据；不标 `DEPLETED`；给出 `NO_EXPOSED_FACE`/`UNREACHABLE` |
| 3 | 无合适工具、错误工具、耐久低于储备 | 不破坏、不空手挖；停/回仓；工具不因疏忽损坏；无自动合成/修理 |
| 4 | 背包空位不足、存仓满/部分成功/回执未确认 | 先回仓；部分只记确认量并保留余料；不丢地/不销毁/不超堆叠；无法存入则暂停 |
| 5 | 目标面邻接岩浆/水/落沙砾石，或站位/退路被堵 | 不破坏；取消未发动作、等待已发回执；沿安全退路撤；无退路原地停并请求核对 |
| 6 | 反复点击/攻击但无确认破坏，或路径上无进展 | 不算进度；复读重选；超过窗口停止，不循环点击、不换旧指令重放 |
| 7 | 玩家接管、开窗、暂停、急停或租约失效 | 立即停发新动作；按 C01 取消/核对；不抢回输入；不自动恢复或自动回仓 |
| 8 | 重登/崩溃恢复时有未确认破坏或存仓指令 | 只读 `reconcile`；确认部分才算；未确认→`NEEDS_ATTENTION`；不重发、不继续挖、不自动存仓 |
| 9 | 任务中矿床被标记耗尽/边界变化/矿块变空气或液体 | 丢弃旧候选；重读 P117；仅以确认证据记实测/耗尽；不按旧坐标继续 |
| 10 | 模块运行中禁用/卸载或依赖不可用 | 停任务、取消未发、保留任务与证据；重启用不自动开工；P117/ P018 数据不删；缺端口/指令 kind 报 `BLOCKED` |
## 8. 施工步骤
1. 核对 P018 的 `TaskDriver`/指令注册与 P043/P046/P044/P117 实际落盘签名；列出可用 instruction kind 与端口；缺任一项写 `BLOCKED` 回执，不造平行任务/动作系统。
2. 写 `MiningTaskRequest`/`MiningPolicy`/`MiningStopReason`/`MiningProgress`/`MiningPorts`/`MiningDiagnostics`；完成参数校验与脱敏诊断映射。
3. 写 `OreFaceSelector`、`MiningSafetyGuard`、`RetreatPlanner`、`ToolGuard`、`InventoryGuard`、`NoProgressGuard`，先锁定纯函数边界与确定性排序。
4. 写 `MiningTaskDriver`/`MiningModule`，接入 C01 生命周期与 P018 `TaskService`，再补 `MiningModuleSmokeTest`（fake 端口；不启动客户端、不真实点击）。
5. 写 §7 全表纯测试与 fake 回执测试；跑 §9 命令与静态边界检查；补实机步骤/结果到 PR；不把无头通过写成实机通过。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAddonsJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.exploration.mining.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.exploration.mining.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望 `BUILD SUCCESSFUL`、测试 0 failed；fake 端口下覆盖 §7 十行与目标选择/回执/恢复；静态检查 `addons/exploration/mining` 不直接 import `Minecraft`/Forge 事件/其它模块实现/旧代码，不出现 `seed` 读取。**实机：未做**；在 GTNH 实例用岩浆边矿、头顶沙砾、满包、满仓、工具耗尽、玩家中途接管、断线重登逐项核对停因与恢复，记录实例/版本/存档/日志到 PR；实机未做不得写“已通过”。
## 10. GitHub 交付
- 分支 `pkg/P118-mining-driver`（从含 P018/P043/P044/P046/P117 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-mining): add measured-ore mining task driver and guardrails`、`test(r2-mining): cover exposure, safety, retreat, return and no-progress`；不合并、不 force push。
- PR 标题 `[P118] 自动挖矿任务、安全与撤退`；标签 `r2` `wave-6` `priority-p2` `module-addons`；里程碑 `R2 W6`。
- 正文按 `04` §5.2：写集；实测目标/暴露面/工具/背包/回仓/危险/退路/无进展规则；与 P018/P043/P044/P046/P117 接缝；§7 测试证据与命令输出；实机未做+步骤；偏离/未解决/`BLOCKED`。
- 回执（`04` §5.4）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增文件；测试通过数与命令结果；实机未做及步骤；偏离/未解决；`NEED_SHARED_CHANGE` 仅当任务/指令/存取/动作/证据 API 不足时上报。
## 11. 红线与回执
- 红线：只写 §3；不改 `rtsApi`/P018/P043/P044/P046/P117 或 `main`/build/CI/旧代码；不直接读世界/库存/容器/发键鼠/点击；不挖预测、不探矿、不挖通道/搭桥/垫脚/飞行；不丢地/销毁/超堆叠；不以不可达/未加载标采空；不重放未确认指令、不自动恢复/回仓/续挖；不写日志/团队/服务端；不写悬置项、并列备选或时限承诺。
- 回执：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；命令/通过数；实机未做+步骤；偏离；`BLOCKED` 条件：P018 无任务/指令接缝、P043 无回仓/余料端口、P046 无动作/工具/回执接缝、P117 无实测/耗尽接口、P039 无可达/退路或 P029 无加载态事实；`NEED_SHARED_CHANGE` 只报告，不自行扩 API。
