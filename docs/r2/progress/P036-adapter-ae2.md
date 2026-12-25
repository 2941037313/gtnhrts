# P036 · AE2 终端仓储适配 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `7c9f1ec`**（最终clean分支 `pkg/P036-adapter-ae2 @ 1a34023`，基7c16178，提交 `f6ca4e6` feat / `ba8ca55` test / `1a34023` docs；2026-12-25 13:43 总控复核合入；最新含P099/P055/P093/P083/P076/P080/P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 1m54s，**1316 PASSED/0 FAILED** = 纯测试815（既有190套件bad0）+ r2Test501（既有483+P03618：Ae2EmptyNetwork3/Ae2GridIdentity4/Ae2PermissionAndRange4/Ae2SyncWindow3/Ae2TerminalProvider4；全部bad0；P016 ArchUnit/语言/源规则全绿）；与面包旧基线803+480=1283一致无回归。diff20路径=automation.storage.ae2 14生产+src/test5类18+交接，仅本包无语言/资源/build/API/旧源。实现：只读ae2.terminal provider/probe/cache/catalog/bridge；grid/world作用域StorageId同网多终端共享、WindowIdentity/bindingSeq校验旧会话失效、仅CONFIRMED入缓存+确认空只清本grid+高水位防旧复活、每次read重读gateway、UNKNOWN不清缓存不作证、旧confirmed revision不覆盖、bridge纯tick25/16/40状态机且API缺失/异常保守UNAVAILABLE003、Ae2Codes集中。**总控裁决/接受披露**：①§5.4聚合SlotRef(storageId,-1)与§4 entries不重复SlotRef冲突：接受全部聚合仓储虚拟引用为 `SlotRef(storageId,-1)`、每ItemKey一条去重求和排序；`-1`虚拟引用不可点击，P071必须按仓储聚合非真实槽处理，不合成index、不改AE2例外；②非确认状态Observation.identity可null接受；③Bridge超时按C03 open会话>40tick始终生效：稳定后晚于40tick的内容变化仍判超时，调用方须关闭/重开新sync会话继续，不隐式重置；④未实机：无真实AE2/GT/MC/runClient；公开类名探测未经真实jar校准，真实AE2读取/窗口/权限/安全/远程/重登待P147 TerminalSource与实机；18测试仅fake无头不冒称真实适配验证；⑤Provider未绑定目录仍调gateway使Bridge首读可绑定接受；⑥P031注册由上层StorageRegistry完成非本包写集；无语言/新码；未实机/未打包/无独立reviewer仅总控复核)
- 执行者：面包（dsh-4rxv8）；总控山楂派工并同步豆沙
- 分支/worktree：`pkg/P036-adapter-ae2` @ `.agents/worktrees/P036-adapter-ae2`
- 基线：`rewrite-v2 @ 7c16178`（代码 `b81c6e3`，63 包 1265/0）；工作树基线祖先确认
- 提交：feat `src/rtsAutomation/.../storage/ae2` 14 生产文件；test `src/test/.../storage/ae2` 5 测试类 18 用例；本交接 docs（提交 hash 见最终回执/git log）。工作树最终 clean。
- 写集：严格 §3 的 14 生产 + 5 测试 = 19 个新增文件（无语言/资源/构建/API/旧源/他包改动）；另新增本交接。未 import 旧 `com.gtnhrts.*`、未 import `main`；未改 P031/P033/P034/P041/P071、C02/C03/C05、`rtsApi`、build/CI。

## 1. 实现

### 1.1 值类型与冻结映射

- `Ae2Codes`：`PROVIDER_ID="ae2.terminal"`、`ITEM_TERMINAL_TYPE="ae2.terminal.item"`（唯一支持的终端类型，真实适配层需把 item terminal 归一成此值；fluid/gas 等→`UNAVAILABLE/RTS-RES-003`）；码常量只复用 `RTS-RES-003/005/013` 与 `RTS-EXEC-017/018/020`，无新增码；`defaultDiagnostic(state)` 与 `snapshotDiagnosticCodes(state, explicit)`：
  - `UNBOUND/OPENING/SYNCING` → `RTS-RES-013`，快照额外附 `RTS-EXEC-017`（P071 网络未知/未同步门）；
  - `PERMISSION_DENIED` → `RTS-EXEC-018`；`OUT_OF_RANGE` → `RTS-RES-013`；`WINDOW_INTERRUPTED` → `RTS-EXEC-020`；`UNAVAILABLE` → `RTS-RES-003`；`STABLE/EMPTY_CONFIRMED` → 无诊断码。
- `Ae2SyncState`：`UNBOUND, OPENING, SYNCING, STABLE, EMPTY_CONFIRMED, PERMISSION_DENIED, OUT_OF_RANGE, WINDOW_INTERRUPTED, UNAVAILABLE`。
- `Ae2GridKey(worldKey,gridIdentity)`：确认、trim 非空 token（≤256 可打印、无空白/控制）；拒绝 `unknown/unconfirmed/null/unconfirmed:*/predicted:*`；`confirmed(...)` 返回 Optional；worldKey 参与身份，同 gridIdentity 不同 worldKey 不同键；不使用显示名。
- `Ae2TerminalRef(terminalType,pos)`：类型+世界位置（位置只用于窗口核对）；校验类型非空可打印；`supported()` 仅 item terminal。
- `Ae2TerminalIdentity(storageId,grid,terminal,bindingSeq)`：`storageIdFor(grid,terminalType)` 用长度前缀规范串：`ae2.terminal:<len world>:<world>:<len grid>:<grid>:<len type>:<type>`；同一 grid/world/type 不同 terminal 位置共享 StorageId；构造校验 storageId 与 grid/type 一致、bindingSeq>0。
- `Ae2Entry(key,count,observedAtTick)`：key 来自 P030 `ItemKey`（COUNT），count≥0、tick≥0。
- `Ae2TerminalObservation(identity,state,observedAtTick,revision,entries,stable,emptyConfirmed,diagnosticCode)`：不可变、entries 按 `ItemKey.canonical()` 去重求和（溢出拒绝）、去零、确定性排序；仅 `STABLE`（identity 非空、stable=true、有空之外的 entries、diag 空）与 `EMPTY_CONFIRMED`（identity 非空、stable=true、emptyConfirmed=true、entries 空、diag 空）为已确认；其余状态 stable/emptyConfirmed 必须 false、diagnostic 为空或允许码、entries 空；**非确认/未绑定状态 identity 允许为 null**（契约字段非 Optional，但 UNBOUND/不可用时尚无绑定身份；见 §2 偏离）；`unknown(...)`、`confirmed(...)`（全零/空→emptyConfirmed）、`emptyConfirmed(...)` 工厂。
- `Ae2TerminalGateway`：`observe(ref,tick)→Optional<Ae2TerminalObservation>`、`matches(ref,identity)`；只读、主线程；无点击/取料/请求/写样板。

### 1.2 目录、缓存、Provider、Probe

- `Ae2TerminalCatalog`：内存单写者绑定目录，无静态状态。`bind(terminal,grid,bindingSeq,WindowIdentity)` → `BindResult(identity?,code)`：
  - terminal 不支持→`RTS-RES-003`；`windowId<=0/openSeq<=0/slotCount<=0/layoutDigest 空白或>256或控制字符/target≠terminal.pos/containerType≠terminalType/bindingSeq<=0`→`RTS-RES-005`；
  - 同 StorageId 已绑定：`bindingSeq < 已有`（旧会话）→005；`==` 且 terminal/grid 相同→幂等返回已有 identity，否则（同 seq 不同 terminal）→005；`>`→同 StorageId 新 identity（terminal 位置更新、bindingSeq 更新、旧观察失效）；
  - 新 StorageId 建立 identity；`find/identityFor(ref)`（providerId 必须 ae2.terminal）、`bindings()` 副本、`size/invalidate/clear`。
- `Ae2TerminalCache`：以 `Ae2GridKey` 为键；`commit(identity,snapshot)` 仅接受 `source=AE2_TERMINAL && confidence=CONFIRMED && snapshot.id==identity.storageId`；每 grid 维护 revision 高水位，`snapshot.revision < highWater` 拒收；非空确认快照替换该 grid；确认空（entries 空）移除该 grid 快照并提升高水位，旧 revision 不能在空后复活；`get(grid/identity)`、`contains`、`size`、`grids()` 排序、`clear`。UNKNOWN/权限/范围/断窗/超时/其他来源永不覆盖/清空；其他 grid 不受影响。缓存仅 UI/probe 用，不作执行/到账依据。
- `Ae2TerminalProvider implements StorageProvider`（`providerId="ae2.terminal"`）：
  - 构造 `(gateway,catalog,cache)`；`catalog()/cache()/probe()`；`supports(ref)` 仅 providerId 正确、目录有绑定且 terminal 支持、`gateway.matches(ref,bound)` 为真（异常 false）；不改任何外部状态。
  - `read(ref,tick)`（synchronized 主线程单写者）：每次重新 `gateway.observe(ref,tick)`，绝不以缓存填 UNKNOWN。无效 ref/provider/tick<0/Observation 为空/桥异常→UNKNOWN 空 entries+冻结码（003/013），不提升 revision、不写缓存。否则：
    - 有效身份检查：gateway 可在 observe 中绑定目录（bridge 场景），确认态前 refresh `catalog.find(id)`；确认态身份必须 storageId 相同、grid/type 与绑定相同、bindingSeq≥目录绑定且 `gateway.matches(ref,identity)`；不符→UNKNOWN（005/013）不写缓存。
    - 确认态 `STABLE`：生成 `StorageSnapshot(id, observedAtTick, ++revision, AE2_TERMINAL, CONFIRMED, entries, [])`；`EMPTY_CONFIRMED`：CONFIRMED 空快照并仅清该 grid 缓存（高水位保护）；然后 `cache.commit`；若缓存拒收（更旧/更高水位）则返回 UNKNOWN、不报 CONFIRMED。
    - 确认态陈旧观察（observation.revision < 本 StorageId 上次接受的 observation revision）→UNKNOWN（013，revision 不增）、不覆盖缓存。
    - 非确认态（UNBOUND/OPENING/SYNCING/PERMISSION_DENIED/OUT_OF_RANGE/WINDOW_INTERRUPTED/UNAVAILABLE）：返回 UNKNOWN 空 entries、`diagnosticCodes=Ae2Codes.snapshotDiagnosticCodes(state,obs.diagnosticCode)`；接受其 observation 则 snapshot revision 单调 +1 并记录 probe 状态；不写缓存；旧 revision 的 UNKNOWN 仍允许（只会保守降级 probe，绝不清缓存）。
    - `revision` 仅对已接受的新 observation 单调 +1（Long.MAX 不再增加，返回 UNKNOWN）；gateway 空/异常保留原 revision；旧确认观察不覆盖新。
    - entries 转换：每个聚合 `Ae2Entry`→`StorageEntry(SlotRef(id,-1), key, count, key.unit()=COUNT, slotCapacity=0, CONFIRMED, observedAtTick)`；见 §2 SlotRef 口径。
- `Ae2TerminalProbe`：包装 provider 只读 `syncState(id)`（默认 UNBOUND）、`canWithdrawExisting(id,tick)`（仅 state==STABLE、tick>=stateTick、目录绑定且 terminal 支持、缓存有该 grid 的 CONFIRMED 非空快照（identity 匹配）、`gateway.matches(ref,bound)` 为真；EMPTY/UNKNOWN/异常/旧 tick→false）、`emptyConfirmed(id)`（仅 state==EMPTY_CONFIRMED）；不提交请求、不点击、不取料、不重放/不换源。

### 1.3 `Ae2TerminalBridge`（唯一 AE2-facing 类）

- **无直接 `appeng.*` import**；唯一出现 `appeng` 字符串的是本类 `detectPublicApi()`：仅 `Class.forName(..., false, loader)` 探测公开类型 `appeng.api.AEApi`、`appeng.api.networking.IGrid`、`appeng.api.storage.ITerminalHost`（不加载内部类、不调用 AE2 方法）；缺失/异常/版本不识别→false→`observe` 返回 `UNAVAILABLE/RTS-RES-003`，不绑定。构造可注入 `ApiProbe` 供无头测试；生产默认 `detectPublicApi`。
- 只读 `TerminalSource.read(ref,tick)→TerminalRead`：由 MC/P147 集成通过 AE2 公开 API/服务端已确认窗口提供 neutral facts（不传 World/TileEntity/NBT 句柄；本包不直接读 AE2 数据/不开窗/不点击/不写 NBT/不发包）。`TerminalRead(serverConfirmed, faultState?, worldKey, gridIdentity, target, containerType, windowId, openSeq, slotCount, layoutDigest, openedAtTick, contentRevision, entries)`，`fault(state)`/`healthy(...)` 工厂；条目 observed tick≤当前 tick。
- `observe(ref,tick)`：非 ae2.terminal 或无效 ref/tick<0→UNKNOWN；ApiProbe false/source null/抛非致命异常→UNAVAILABLE/003；`TerminalRead.faultState`→对应状态（UNBOUND/PERMISSION_DENIED/OUT_OF_RANGE/WINDOW_INTERRUPTED/UNAVAILABLE，默认码映射）；非 `ae2.terminal.item`→UNAVAILABLE/003；`serverConfirmed=false` 或窗口 `windowId<=0/openSeq<=0/slotCount<=0/layoutDigest` 空白/超长/控制→UNBOUND/005；grid 未确认→UNBOUND/013；`storageIdFor(grid,type)!=ref.id`→UNBOUND/005；`catalog.bind(terminal,grid,bindingSeq=read.openSeq(),window)` 失败→UNBOUND/该绑定码；成功后用 identity 构建 observation。
- **同步状态机**（纯 tick，无墙钟/无线程/无 sleep）：按 StorageId 维护 session `(openSeq, openedAtTick, contentRevision, stableSinceTick)`；新 openSeq 或首次→新 session，`openedAt = read.openedAtTick>=0 ? openedAtTick : tick`（openedAt 未暴露时保守从首次观测起算）；同 openSeq 且 contentRevision 变化→`stableSinceTick=tick`（重新计时），revision 不变不重置。规则：
  - `tick - openedAt > SYNC_TIMEOUT_TICKS(40)` → `WINDOW_INTERRUPTED` + `RTS-EXEC-020`（`UNKNOWN`；即使已稳定后晚到变化超过打开超时也按冻结 C03 OpenPolicy `syncExpired` 口径超时；见 §2）；
  - `tick - openedAt >= SYNC_MIN_TICKS(25)` 且 `tick - stableSinceTick >= SYNC_STABLE_TICKS(16)`：entries 全空/零→`EMPTY_CONFIRMED`（stable=true,emptyConfirmed=true,identity 保留）；否则→`STABLE`（identity、聚合排序 entries、stable=true,emptyConfirmed=false）；
  - 否则 `tick - openedAt <= 0`→`OPENING`，其余→`SYNCING`，entries 置空、stable/empty=false、`diagnosticCode=RTS-RES-013`；不确认、不暴露未稳定条目。
  - 平台缺失/异常/无证据均不确认；无真实 AE2 读写，无阻塞等待。
- `matches(ref,identity)`：providerId 正确、ref.id==identity.storageId、identity.terminal 支持、目录有该绑定且 grid 和 terminalType 相同、identity.bindingSeq≥目录 bindingSeq；否则 false。

## 2. 偏离/口径与待披露

1. **真实 AE2 公开 API 读取未实现/未实机**：本包只提供 `TerminalSource` neutral 只读端口与公开类存在性探测，`detectPublicApi` 的类名（`appeng.api.AEApi`、`appeng.api.networking.IGrid`、`appeng.api.storage.ITerminalHost`）未经真实 GTNH/AE2 jar 验证，版本差异/混淆可能误报 UNAVAILABLE；真实读取终端 `ItemRepo`/grid identity/窗口 `openSeq`/slotCount/layoutDigest/服务端确认/权限/range/AE 网络列表的集成需 P147/真实适配提供 `TerminalSource` 并把 AE2 item terminal 归一为 `ae2.terminal.item`。本包无任何真实 AE2/GT/MC 类引用、无 `runClient`、全部测试用 fake gateway 或 bridge fake TerminalSource，**不得称实机通过**。
2. **`Ae2TerminalObservation.identity` 可为 null**：绑定/已确认 STABLE/EMPTY_CONFIRMED 必须非 null；UNBOUND/OPENING/SYNCING/权限/range/断窗/不可用/不可读状态允许 null（这些状态没有可确认身份），以表达“不绑定、不产生可用 StorageId”；`Ae2TerminalGateway.observe` 用 `Optional.empty()` 表示无可用观察，provider 将其映射 UNKNOWN/RES-013。
3. **`SlotRef(storageId,-1)` 与“entries 不重复 SlotRef”冲突**：§5.4 明确要求聚合网络条目 `SlotRef(storageId,-1)`、slotCapacity=0；§4 又写 `StorageSnapshot.entries` 永不出现同一 SlotRef 两条。AE2 网络多 ItemKey 聚合无法同时满足两者：本包按 §5.4 明确条目口径，所有网络条目为 `SlotRef(storageId,-1)` 仓储级虚拟引用（不可直接点击），按 ItemKey canonical 确定性排序、count 求和。**请总控/P071 裁决**：若坚持唯一 SlotRef，则需改为合成 index 0..n-1（不再为 -1）或明确 AE2 例外；本包测试只断言 -1、slotCapacity0、单位 COUNT、去重求和，不断言 SlotRef 唯一。
4. **同步超时口径**：`Ae2TerminalBridge` 按 C03 `WindowProtocol` 冻结公式 `tick-openedAt > syncTimeoutTicks(40)` 判 WINDOW_INTERRUPTED，打开超时在每次 observe 都生效；因此“先 STABLE、之后内容变化”若已距打开超过 40 tick，会先超时而不是重新等待 16 tick 再稳定（测试稳定重计时在打开 20 tick 内容变化、36 tick 达 25/16 稳定）。若产品要求已稳定会话的内容变化可在 40 tick 外继续 re-sync，需总控裁决并把 timeout 限定为首次稳定前；当前按 C03 冻结 open-session 超时实现，P071 注意读取时机。
5. **bridge 绑定与 provider 首次观察**：provider 在目录未绑定时仍调用 gateway.observe（bridge 会在其中核验窗口并 `catalog.bind`）；首次 OPENING/SYNCING 为 UNKNOWN，不产确认快照；确认态前 refresh 目录绑定。测试 fake gateway 先用 `catalog.bind` 预置绑定（与窗口/网格流程等价）；真实 bridge 测试走 provider 首读触发绑定。P041/P071 若直接用假 gateway，应先经 `Ae2TerminalCatalog.bind` 建立绑定。真实 `Ae2TerminalBridge.observe` 每次都会 bind（同 openSeq 幂等、新 openSeq 更新 bindingSeq）。
6. **终态诊断码映射**：UNKNOWN 状态不写缓存。`UNKNOWN/SYNCING/OPENING` 默认包含 `RTS-RES-013` + `RTS-EXEC-017`；`PERMISSION_DENIED` 默认 `RTS-EXEC-018`；`OUT_OF_RANGE` 默认 `RTS-RES-013`；`WINDOW_INTERRUPTED` `RTS-EXEC-020`；`UNAVAILABLE` `RTS-RES-003`；显式 `diagnosticCode` 只接受六个允许码（否则 observation 构造拒绝）；无 UI 文案/网络地址/玩家/库存明细。
7. **只读边界**：无开窗/点击/关窗/提交 AE2 请求/取料/续取/写样板/判 craftable/CPU；无预留/账本/可用量；无线程/定时器/墙钟/Thread.sleep/网络/服务端/团队；无文件/NBT/日志/System.out；无静态可变；所有入口主线程单写者（代码不强制线程断言，但文档/契约如此）；不修改冻结 API/build/旧代码，未新增 `rtsApi` 类型、未新增 `RTS-*` 码。
8. **写集无语言文件**：§3 仅 14 生产 + 5 测试，本包无语言 key/资源（无 UI 文案，诊断只发码）；兼容 P016 语言守卫。
9. **空网/旧 revision 语义**：只有 `EMPTY_CONFIRMED`（且 provider 身份/gateway/cache 接受）返回 CONFIRMED 空快照并清该 grid 缓存；`SYNCING` 空/缺观察/权限/range/断窗/异常都是 UNKNOWN 空 entries，**不清缓存**。Provider 确认空后高水位阻止旧 revision 复活。缓存只供 UI/probe；`canWithdrawExisting` 需 STABLE+缓存非空+gateway.matches；不提供自动换源/取料。
10. **`supports(ref)` 依赖目录绑定**：未绑定/非 ae2.terminal/无 match 返回 false；provider read 未绑定时会尝试 gateway.observe 以允许 bridge 绑定，但 fake/unavailable 场景仍返回 UNKNOWN/RES-013。

## 3. 测试与验证

测试（5 类 / 18 `@Test`，全为 headless fake；无真实 AE2）：
- `Ae2GridIdentityTest` 4：world/grid confirmed 校验拒绝 unknown/predicted/空/空白；StorageId 仅 world+grid+type 不依赖 terminal 位置；同 grid 不同类型/世界不同 Id；目录绑定要求真实 window（windowId/openSeq/slotCount/layoutDigest/target/containerType）、bindingSeq 单调/幂等/冲突/旧会话拒绝、隔离/失效/清空、不支持终端 003、BindResult 不变量。
- `Ae2SyncWindowTest` 3：bridge `OPENING`(tick0)→`SYNCING`(24<25)→`STABLE`（26 tick，25+稳定16）；内容 revision 变化重置稳定钟（20 改变、35 未满、36 达 16 稳定）、聚合去重排序；`tick 41 > 40` 超时 `WINDOW_INTERRUPTED/EXEC-020`、serverConfirmed=false 本地预测 005 不绑定、source null→UNAVAILABLE/003。
- `Ae2EmptyNetworkTest` 3：SYNCING 空→UNKNOWN（含 RES-013+EXEC-017）不报空、不清 A/B 缓存；`EMPTY_CONFIRMED` 清 A 缓存保留 B、CONFIRMED 空、probe empty true/canWithdraw false、旧 revision 不能复活（provider stale + cache 高水位）；bridge 从 0/24 tick 未确认→25 tick 确认空并清旧缓存（带 pending cache 保留断言）。
- `Ae2PermissionAndRangeTest` 4：PERMISSION_DENIED/OUT_OF_RANGE/WINDOW_INTERRUPTED/UNAVAILABLE/显式 018→UNKNOWN 空 entries，码映射正确，A/B 缓存不变，probe 非 STABLE 禁取料，其他网络不串；gateway empty/throws 不改缓存/不增 revision/不泄异常文本，invalid ref/provider/tick/未绑定→UNKNOWN 003/013；supports/probe canWithdraw 仅绑定+稳定+非空+gateway match+tick≥stateTick，EMPTY/UNKNOWN/异常/tick 倒退 false；bridge API 缺失/source 抛异常/fluid 类型 UNAVAILABLE/003、预测窗口 UNBOUND/005、无绑定。
- `Ae2TerminalProviderTest` 4：cache 只接受 CONFIRMED AE2_TERMINAL 且 id 匹配；UNKNOWN/ESTIMATED/wrong source/wrong id 不覆盖；同 grid 两 terminal 同 StorageId 同缓存条目、新 revision 替换、旧 revision 拒绝、同 grid 确认空只清 A 保留 B 且高水位防复活；STABLE 快照聚合重复 ItemKey 求和（3+4=7、金2）、单位 COUNT、slot -1、slotCapacity0、observedAt/Confidence/Source 正确、不可变；每次 read 重新 observe（无缓存替代 UNKNOWN；空 gateway 返回 UNKNOWN 且 revision 不变；新 STABLE rev2 替换 cache；旧 obs rev1→UNKNOWN 不覆盖；UNKNOWN obs rev2 更新 probe/revision3 不清 cache；observe 次数/ticks 精确）；同 world 两 terminal 共享 StorageId/一份缓存不双计，一 terminal UNKNOWN 不清共享缓存，其他 world 同 gridId 独立 StorageId/cache。

ASCII 镜像验证（`%TEMP%\\r2-p036-ae2` + 真实 ASCII `GRADLE_USER_HOME`，JDK25 启动/工具链 JDK17；未改项目构建脚本）：
1. `.\gradlew.bat compileRtsAutomationJava --no-daemon --console=plain` → `BUILD SUCCESSFUL in 2m 32s`（初跑；之后 provider 绑定修正由最终全树重编译通过）。未单独再跑 compile 但 `r2Check` 包含编译。
2. `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.ae2.*" --no-daemon --console=plain` → `BUILD SUCCESSFUL in 30s`；**5 类 / 18 tests / 0 failures / 0 errors / 0 skipped**（4+3+4+3+4）。
3. `.\gradlew.bat r2Check --no-daemon --console=plain`（最终代码/测试）→ `BUILD SUCCESSFUL in 1m 19s`；JUnit XML：`rtsPureTest` **189 classes / 803 tests / 0 failures / 0 errors / 0 skipped**；`r2Test` **107 classes / 480 tests / 0 failures / 0 errors / 0 skipped**；合计 **1283 PASSED / 0 FAILED**（基线 `7c16178` 实测 1265 = 803+462，加本包 18 = 1283）；P016 ArchUnit/语言/源码规则全绿。
4. 静态：生产包无 `com.gtnhrts.(?!rts)`、无旧 building、无 `System.out`、无 `Thread.sleep`/新线程、无 `java.io`/文件、无 MC/Forge/Gson import；`appeng` 字符串仅出现在 `Ae2TerminalBridge.java`（API 探测）。未新增语言/资源；未打包/安装/联网/push/合并；未 `runClient`。

## 4. 未实机与后继

- **未实机（必须披露）**：无真实 AE2 模组/终端窗口/ItemRepo/grid/network/权限/安全终端/远程终端/断网/重登；`Ae2TerminalBridge` 只有公开类名探测与 `TerminalSource` 状态机，无真实 `appeng` API 调用；未运行 GTNH 2.9.3 `runClient`；未写实机步骤截图/记录。§8 实机步骤（打开/关闭真实 AE2 终端、同步完成前读库存、取空网络等稳定、安全终端/无权限/远程/断网、退出重登，记录 StorageSnapshot state/confidence/diagnosticCode/日志/截图）全部待 P147/实机完成，不能由这 18 个 headless 测试替代。
- **给 P147/真实 MC 适配**：提供 `Ae2TerminalBridge.TerminalSource` 实现，仅通过 `appeng.api.*` 公开接口读已同步 item repo/grid identity/服务端确认 window/openSeq/slotCount/layoutDigest/openedAt/权限/范围/终态；真实 item terminal 类型归一为 `Ae2Codes.ITEM_TERMINAL_TYPE`；不读内部类、不写 NBT、不点击/不取料/不发请求；版本缺失或字段不可读→`TerminalRead.fault(UNAVAILABLE)` 或返回 null，不猜。实际 AE2 API 名称/版本需按真实 jar 校准 `detectPublicApi` 类名（不能由本包假测试保证）。
- **给 P041/P071/P042/P043/P049**：通过 `Ae2TerminalProvider`（`providerId=ae2.terminal`）读 `StorageSnapshot`；`Confidence.CONFIRMED` + `EMPTY_CONFIRMED` 空快照才是确认空，`UNKNOWN` 空 entries 永不当零；`Ae2TerminalProbe.syncState/canWithdrawExisting/emptyConfirmed` 仅作只读前置条件；请求/取料/续取/断窗/换仓归 P071，本包不提交/不点击/不重放/不自动换源；缓存 `Ae2TerminalCache` 只供 UI/probe/待核对，不作执行/到账依据；重登/恢复先 UNKNOWN 再重新稳定。`SlotRef(-1)` 冲突见 §2.3 待裁决，P071 消费时暂按仓储级聚合、不把 -1 当可点击槽。
- **未解决**：真实 AE2/GT 适配与实机；`SlotRef(-1)` 冲突裁决；超时对稳定后内容变化的策略若需变更需总控裁决；真实 `Ae2TerminalBridge` 窗口绑定/权限/安全终端/远程终端的实机验证；P031 注册入口实际存在（`StorageRegistry.registerProvider(provider,descriptor,ownerModule)`），本包提供 provider/descriptor 所需 `providerId` 但不自行注册/改动 P031；`StorageProviderDescriptor` 注册（category `AE2_TERMINAL`、maxAccess `READ_ONLY`、capabilities `READ/NETWORK`、networkScoped/requiresNetworkIdentity true）由上层 P031 注册，非本包写集。
- 本包未自行 merge/push；保持 clean，等待豆沙预复核并转山楂终审。
