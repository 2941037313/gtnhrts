# rewrite-v2 追赶第一步（step1）施工交接

**日期：** 2026-12-29（UTC）/ 2026-12-30（Asia/Hong_Kong）
**计划依据：** `audit/GTNH-RTS-rewrite-v2-追赶第一步计划任务书-2026-12-29.md`
**行为基线（只读参照）：** `new` = `b15852cfbae727f2fa9ec0276aa14695a33e60e0`（v0.2.8）
**施工基线：** `rewrite-v2` = `b8a986a8f17a471588f488af401a5367ac1999c5`（0.2.0.4 / VERSION 0.2.0.5）
**本步代码提交：** `1ea287882c334ae4cff16c487214ae6a4c48f34b`（最终 tip；实现 `2583a96c` + rearm 收紧 `1ea28788`；`w/catchup-step1` → `rewrite-v2`）
**状态：** 无头逻辑门禁 **PASS_L**；**实机门禁 S01–S10 全部 NOT_RUN**；未打包、未安装、未打标签、未 push。**不宣称追平 0.2.8。**

---

## 1. 本步交付范围（只做“能真实完成一单普通物品合成”）

| 工作包 | 结果 | 主要位置 |
|---|---|---|
| W1a 真实点击回执 + 工作台窗口 | 完成（无头） | `rtsAutoCore/.../autocore/window/ClickReceiptObserver.java`、`rtsAutomation/.../interact/window/{WindowReceiptHook,McWindowGameBridge,WindowExecutor}.java`、`main/.../forge/mixin/window/MixinWindowClickReceipt.java`、`mixins.gtnhrts.rts.window.json`、`storage/vanilla/{VanillaKind,VanillaSlotLayouts,VanillaContainerLookup,VanillaStorageProvider}.java` |
| W1b 输入归属/接管 | 完成（无头） | `main/.../forge/input/{ForgeInputHost,ForgeInputConfig,ForgeInputSinks}.java`、`rtsAutomation/.../input/{LiveInputOwnership,ForgeInputAdapter,PhysicalInputPolicy,AdditiveInputSinks}.java`、`PlayerTakeoverController` 增量 |
| W2 站点/仓储发现 | 完成（无头） | `rtsAutomation/.../step1/world/{Step1WorldService,Step1WorldDiscovery,Step1WorldStatus}.java` |
| W3 仓储检查/取放接线 | 完成（无头） | `rtsAutomation/.../step1/storage/**`（`Step1StorageService`、`Step1StorageWiring`、`Step1StorageCommands`、`InventoryCheckDriver`、`StorageTransferDriver` 等） |
| W4 真实 3×3 配方 + 计划/命令 | 完成（无头） | `rtsAutomation/.../recipe/vanilla/VanillaCraftingIndex.java`、`CraftingIngredientResolver.java`、`step1/plan/**`、`forge/ui/RecipeUiBridge.java` |
| W5 合成驱动 + 顺序队列 + 恢复 | 完成（无头） | `rtsAutomation/.../step1/order/**`（`CraftOrderDriver`、`OrderQueueRuntime`、`WindowCraftWorkbenchPort`、`OrderFetchSync` 等） |
| W6 Commander UI 接线 | 完成（无头） | `rtsUi/.../page/recipe/{RecipeOrderFlow,RecipePage,RecipeTerminal,RecipeActions,RecipePreviewView}.java`、`page/storage/{Step1StockPanel,StoragePage,StorageInputConsumer}.java`、`page/tasks/{Step1OrderQueue,OrderQueueLabels,Tasks*}.java`、`forge/ui/{Step1UiBridge,Step1UiWiring}.java` |
| W7 live 总装/生命周期/状态 | 完成（装配；实机未跑） | `rtsAutomation/.../step1/Step1Runtime.java`、`AutomationModule`、`AutomationRuntime`、`forge/{R2Boot,R2Runtime}.java`、`forge/ui/UiModule.java` |
| W8 门禁/独立复核/文档 | 本文件 + 证据目录 + 独立复核 | `docs/r2/progress/step1-catchup.md`、`docs/r2/acceptance/evidence/step1-catchup-2026-12-29/` |

复用既有底座（未另起第二套）：P017/P020/P021 任务/指令/调度；P033/P041/P042/P043 窗口/转移/取放；P050–P064 配方/计划；P065 队列模型（本步只取单活动有序任务列表）；P104–P111 UI；P019/P044 控制/输入；C10/P016 边界。

## 2. 玩家路径（已接线，实机待验证）

1. **B** 打开现有指挥官（保留 R2 主题/布局/IME/NEI/焦点行为；不迁回旧 UI）。
2. **仓储页**：“检查库存”/“取 N”/“放 N”：命令 `step1.storage.check`、`step1.storage.fetch`、`step1.storage.deposit` 创建真实任务；库存只认 W1 开窗读回的真实槽位（精确 `ItemKey`/NBT），未知不显示 0。
3. **配方页**：真实 `VanillaCraftingIndex` 搜索/树；数量（1..16，命令层 1..64）；`recipe.preview` 显示材料/缺口/无工作台/库存未知/过期；确认框（P108）→ `recipe.order` 带 `confirmToken`，校验指纹/陈旧后 `PlanService.submit` 重算 READY，再经 `Step1OrderIntake` 建单（同一 `planId` 幂等）。
4. **任务页**：订单队列（活动/等待/暂停/已请求继续/RECOVERING/失败原因/阶段）；`task.pause/resume/cancel` 路由到队列协调器（取消仍需确认）；RECOVERING 只允许核对后取消/放弃并重下，无继续按钮。
5. **执行**：`CraftOrderDriver` 取料（真实 `automation.fetch`）→ 走到工作台 → 开窗/校验 46 槽与空格/空光标 → 按布局 PICKUP/PLACE（右击逐格）→ 读回网格/结果 → 点击结果槽（QUICK_MOVE）→ 读回背包/网格/结果/光标 → 关窗 → 守恒校验 → 完成；失败/不确定/拒绝/超时立即停手保留现场，不重放。
6. **控制权**：B 打开界面对自动控制让权（`WAITING_PLAYER`）；界面内确认订单/仓储动作记录“显式开始意图”，关屏后仅对该意图重新入 AUTO；手动移动/开窗/关窗/暂停/急停不会自动恢复；Shift+P 与界面内 `stop` 为急停路径；Esc 在容器内拦截不在本步范围（计划已列限制）。

## 3. 门禁与证据（无头 L）

所有命令在 ASCII 工作目录（`subst R: <worktree>`）执行，`GRADLE_USER_HOME` 使用本地离线缓存，`--offline --no-daemon`。

| 门禁 | 命令 | 结果 |
|---|---|---|
| 全量无头门禁 | `r2Check` | **BUILD SUCCESSFUL**；`rtsPureTest` **1435 tests / 0 fail**；`r2Test` **1749 tests / 0 fail**（合计 3184，0 skip） |
| 纯门禁 | `rtsPureTest` | 1435/0（含 `ForgeShellSourceTest`、`LanguageFragmentTest`、`SourceRulesTest`、`ClickReceiptObserverTest`、`GesturePlannerTest`） |
| R2 无头 | `r2Test` | 1749/0（新增 ~202 项：step1 133、input 20、window/crafting 18、recipe/plan 129、UI 等） |
| 开发 JAR 校验（非交付包） | `jar` | `gtnhrts-0.2.0.5-dev.jar`：`MixinConfigs: mixins.gtnhrts.rts.window.json`；含 `mixins.gtnhrts.refmap.json`、`MixinWindowClickReceipt.class`、`com/gtnhrts/rts/automation/step1/**`；refmap 含 4 个 `NetHandlerPlayClient` 方法映射；SHA-256 `10AE72317010C2EA355280F3D565FB8F41E4FC50707EC557DAAD7E2F8AC054DC`（仅构建产物校验，未打包/安装） |
| 实机 S01–S10 | 未执行 | **全部 NOT_RUN**（见证据目录）；未获打包/安装/实机授权，无隔离实例副本 |

**关键无头覆盖（非实机）：**
- W1：真实 `WindowExecutor` + fake bridge：ACCEPTED/PARTIAL/REJECTED（S32+S30+S2F(-1,-1)）/TIMEOUT/UNKNOWN-006/窗口替换/丢窗/连接切换/takeover/重放不重发/手动点击不串扰；工作台 46 槽、layout digest、block-only 识别、provider fail-closed；P016 混合门禁（只允许 `forge/mixin/<area>/` + config↔class 一致性）。
- W1b：物理输入→PLAYER+releaseAll 不自动恢复；手动/自动窗口分类与玩家窗口不被抢关；B/P/Shift+P 不被物理转发；合成键释放不破坏物理按住；加载屏/瞬态屏不误让权。
- W2：箱/双箱/陷阱箱/漏斗/熔炉/工作台发现、目标/站位/触距、未扫描/未加载/不可达/未知/截断区分、刷新/跨世界无泄漏、`container` provider 别名。
- W3：真实 `WindowExecutor`+真实 `StorageFlowWiring`/`TransferExecutor`/ledger 链路：检查库存真实回填（含 NBT 精确 key 不合并）、64→取7→放3 守恒（箱 57→60、背包 7→4、光标 0）、半栈/半目标槽、满包/满箱、光标占用、拒绝/超时/丢窗不重放、未知不伪造、幂等；`Step1StorageRecoveryTest` 覆盖 RECOVERING 取消释放预留/只释放归属本任务/存储命令侧订单互斥（订单侧 `BLOCK_STORAGE` 提升阻塞由代码与 W5 语义覆盖，未单列测试）。
- W4：`VanillaCraftingIndex`（熔炉 8 圆石 3×3 布局、缓存/revision、矿辞/wildcard、NBT fail-closed）、快照源（未知库存不填 0、目标从库存排除、站点/库存/目录/世界指纹）、`recipe.preview` 各状态、`recipe.order` 确认/幂等/过期/非 READY/无 intake、PlanService 真实适配。
- W5：`CraftOrderFlowTest`（8 圆石→1 熔炉、多批、等待、暂停/继续/取消、S05 语义）、`CraftOrderFailureTest`（缺料/无站/网格非空/拒绝/超时/UNCERTAIN/丢窗/满包/关窗失败，不重放不假成功）、`OrderQueueSemanticsTest`（单活动、暂停不自动唤醒、显式继续不抢占、取消隔离、重启 RECOVERING 只取消、解阻）；`OrderFetchStockSyncTest` 用真实 flow+ledger+WindowExecutor（fake bridge）验证 fetch 后库存更新与预留结算。
- W6：UI 全量回归 225/0；新增订单流程/库存面板/队列/桥测试；同步命令集与 4 参 `registerPages` 兼容。
- W7：`Step1RuntimeAssemblyTest`（注册一次/无重复、PlanService 为真实 facade、激活/退出/重入、无世界时命令 fail-closed、状态行不泄密）；legacy `RegistrationTest` 保持绿。

**独立复核：** 见 §8（W8 复核结论与未决项）。

## 4. 关键设计决定与范围外修复

1. **保留 R2 UI**；不迁回 `LiquidCommanderScreen`/旧执行栈。第一步只接真实回执、真实窗口、真实执行与最小 UI。
2. **回执观察器**只旁观 `NetHandlerPlayClient` 的 C0E/S32/S30/S2F；不修改/重放/伪造包；接受需 S32(true)+读回一致；拒绝需完整 S32(false)+S30+光标 S2F；超时/窗口/连接切换失效。P016 对齐 C10：只允许 `forge/mixin/<area>/`，并新增 config↔class 一致性断言（不放宽其它门禁）。
3. **单活动订单**：订单任务创建为 DRAFT；协调器在 scheduler 前每 tick 最多提升一个；`resumePending` 仅内存，重启丢失；RECOVERING 只允许取消；`ACKNOWLEDGE` 支持但本步未给 UI 按钮（NEEDS_ATTENTION 走取消+重下）。
4. **控制权与显式开始**：打开指挥官/手动操作让权且不自动恢复；界面内点击“检查/取/放/下单”记录显式意图，关屏后（`currentScreen==null`）才重新入 AUTO；急停拒绝新命令；暂停时命令排队等显式恢复。
5. **库存事实**：`readStockFresh` 读玩家+所有已发现可达箱；未知/不完整/不可达一律 unknown（不填 0）；订单 fetch 终态由 `OrderFetchSync`→`Step1StorageService.syncAfterOrderFetch` 刷新/失效并结算本任务 STOCK 预留（此时 fetch 指令已终态）；订单终态由 `Step1Runtime.afterSchedulerTick` refresh/invalidate 并按需结算，且仅在 `!executor.isBusy()`（无在途指令）时执行，避免取消/在途竞态；不存在对在途指令的立即取消结算。
6. **串行化窗口**：W3 存储命令在订单活动时拒绝；W5 订单在 W3 存储任务活动（或任一 RECOVERING 任务）时不提升；W3 驱动遇已有窗口主动等待；UI 显示 `storage_active`。
7. **范围外最小修复（本步发现，已保留）：**
   - P042 `GesturePlanner` 半栈右键 PICKUP 的 `expectedCount` 改为点击前槽位数量（原误用取走量，导致所有半栈取料被 P033/W1 拒绝 RTS-INT-007）。
   - P043 `StorageFlowOrchestrator` 非 FETCH 的多步同 key `noteInFlight` 汇总为一次（原按 step 调用，部分目标槽拆两步触发 RTS-RES-010）。
   - P043 `StorageFlowOrchestrator` 对容器端点使用 `"container"` provider；W2 `targetFor` 接受该别名（仅解码后的块类型；其它 provider 仍拒）。
   - W3 `Step1StorageService.finishTransfer`/`syncAfterOrderFetch` 结算 fetch STOCK 预留（loaded→CONFIRMED，未确认→release；UNCERTAIN 保留待核对），避免完成后占用可用量。
8. **显式开始的重入收紧**：关屏后仅当控制权仍为 `WAITING_PLAYER + GUI_OPEN` 且 `currentScreen == null` 时才按显式意图重入 AUTO；若玩家关屏同时已手动接管（`PLAYER/MANUAL_INPUT`），手动输入优先、不覆盖。

## 5. 已知限制 / 未验证（诚实声明）

**实机未验证（全部 NOT_RUN）：**
- 真实 Mixin 应用/refmap、真实服务端回执顺序（接受分支可能不逐槽 S2F；`SlotCrafting` 跳过 S2F）、真实开箱/点击/光标/工作台 3×3 摆放与取结果、真实 GTNH 工作台方块是否为原版 `BlockWorkbench`（若是模组替换则 fail-closed）。
- 真实附近扫描/未加载区块/实体占位/导航到达站位/鼠标键盘注入/焦点/NEI/IME/加载屏与转场、真实按键绑定与 `GuiOpenEvent` 时序。
- 真实 `CraftingManager` 扫描、矿辞/wildcard 展开、NBT 配方 fail-closed、真实配方与客户端线程。
- 真实 S01–S10 全流程（见证据目录，逐项 NOT_RUN）。

**功能/UX 限制：**
- 只支持单活动订单的顺序队列；无并行、无 ETA、无完整生产队列/多机/流体/多方块/AE2/LP/魔法/建筑/探索/农业/AI 等（后续步骤，不在本步验收）。
- 工作台仅原版 3×3 有序/无序配方（含矿辞替代与 2×2 布局）；熔炉烧炼、2×2 背包合成、模组工作台/动态 `IRecipe` 不在本步；NBT 配方 fail-closed；wildcard 无法展开时显式诊断并跳过。
- 数量：预览允许 1..64，但 UI 与 `OrderQueueRuntime` 上限 16（17..64 会在 intake 被拒 RTS-STEP1-034）；无自动拆单。
- 合成完成后由终态刷新更新库存；订单 fetch/失败/取消按上述规则刷新/失效；若用户绕过 UI 直接改箱/背包，W3 视图可能陈旧，需重新“检查库存”（预览/下单有指纹/年龄检查，失败时拒绝而非误下单）。
- `inventory_check` 要求 W2 扫描完整且所有已发现支持容器可达；否则失败为未知（保守）。W3 只统计 6 种原版存储，不统计模组容器。
- 失败/UNCERTAIN/被保留现场（parked）会阻塞后续订单提升，直到工作台场景安全清空；RECOVERING（任意任务）会阻塞自动执行，需核对后取消。
- 仓储任务与合成订单通过上述互斥避免抢窗；`step1.storage.*` 在订单活动时返回 not-ready（先等订单结束）。
- 无 UI 的 `task.acknowledge` 按钮：NEEDS_ATTENTION 目前只提供取消+重下；W5 支持 ACK 但未注册命令。
- Esc 在容器内不拦截（FML 1.7.10 不提供该事件）；急停路径为关屏后 Shift+P 或界面内 `rts2.stop`。
- 手动鼠标移动（视角）默认不触发接管（避免误触中止）；可用策略开启；手动按键/点击/移动键会接管且不自动恢复。
- 暂未做正式打包/安装/回退演练；`VERSION` 未改（0.2.0.5）；无新磁盘格式（沿用 P009/P017/P020 既有 Journal/任务存储；预览/队列意图为世界作用域内存）。

## 6. 回滚 / 禁用

- 模块禁用：`automation` 模块 `onDisable` 停用 Step1 会话（关窗/释放输入/清内存队列/计划预览），现有 `core`/UI 仍可打开只读页面；`rts2.status` 的 `step1.*` 能力行变为 `DISABLED` 并给原因。输入服务由 `core` 持有，禁用 `automation` 不会遗留失管主机；如运行时被销毁则 `R2Runtime.close()` 释放。
- 数据：无新增持久格式；已被任务/账本记录的状态继续由 P009/P017/P020 读取；旧版本回退不读取 Step1 内存状态（重启即丢弃）；已发生的世界动作不可撤回。
- 代码回退：本步为 `rewrite-v2` 上独立提交，可整体 revert；不涉及 build/CI/VERSION 改动。

## 7. 复现与排障

```powershell
# 在 ASCII 镜像（subst R: <worktree>）执行；GRADLE_USER_HOME 指向离线缓存
.\gradlew.bat r2Check --offline --no-daemon --console=plain
.\gradlew.bat r2Test --offline --no-daemon --console=plain --tests "com.gtnhrts.rts.step1.*"
.\gradlew.bat rtsPureTest --offline --no-daemon --console=plain --tests "com.gtnhrts.rts.test.arch.*"
```
- 非 ASCII 路径会导致 Gradle 项目路径/测试 classpath 失败：必须用 ASCII 镜像；测试 `java.io.tmpdir` 必须为 ASCII（本次用 Gradle init.d 注入）。
- 无头 `Step1Runtime` 无法初始化 Minecraft/LWJGL；`Step1RuntimeAssemblyTest` 断言“会话存在但 live 链缺失时诚实降级、状态行说明原因”，实机链需真实客户端验证。
- 常见失败：`RTS-STEP1-*`（订单/窗口/现场）、`RTS-PLAN-*`（计划/过期/缺料/无站）、`RTS-RES-*`/`RTS-INT-*`（仓储/交互）、`RTS-CMD-002`（无会话/未就绪/互斥/急停）。恢复现场：按 UI 提示关闭工作台/核对容器，再取消 RECOVERING/重新检查库存。

## 8. 独立复核（W8）

- 复核者：独立 `w8-reviewer`（未参与实现；只读代码 + 独立跑门禁）。
- 复核对象：冻结树 `2583a96c`（后追加 1 行 rearm 收紧 `1ea28788`，并由 lead 重跑全量门禁）。
- 复核结论：**PASS_WITH_BLOCKERS**——开发门禁与已审代码通过；**唯一开放的阻断门禁是实机 §6.2：S01–S10 全部 NOT_RUN**（未打包/未安装/未启动客户端）。无未关闭的代码级阻断项；复核期间发现的 4 个阻断级问题（UI 打开时仓储命令被拒、S04 订单 fetch 未刷新库存、RECOVERING 取消泄露预留、订单/仓储抢窗）均已在冻结前修复并由复核者独立复查。
- 未实机残余（Major/风险，均 fail-closed 且已在 `known-limits.md` 披露）：W3 转移/守恒读客户端箱/背包 provider 快照而非 W1 开窗快照（外部改动后可能判 UNCERTAIN，不假成功）；`rearmAfterExplicitOrder` 无头不可测；真实 Mixin/回执顺序/工作台右击/Shift 取结果/输入/焦点/NEI/IME/重启待实机。
- 完整意见、场景结论与 §6.3/§6.4 逐项答复见 `docs/r2/acceptance/evidence/step1-catchup-2026-12-29/REVIEW.md`。
