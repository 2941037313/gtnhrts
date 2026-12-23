# P036 · AE2 终端仓储适配

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P036 · AE2 终端仓储适配 |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；不 import 旧 `com.gtnhrts.*`，不改 `main`/构建/API） |
| 重要度 / 波次 / 并行组 | P1 / W2 / W2-D |
| 前置 | P031（仓储目录/注册）、P033（窗口身份/协议）、P034（容器/槽位适配）；物品键经 P030 规范化；契约 C02、C03，并按 C05 对齐消费端语义 |
| 后继影响 | P041 窗口执行、P042/P043 取料/存仓、P049 恢复核对、P071 AE2 请求/代工/续取 |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/ae2/**`；新增 `src/test/java/com/gtnhrts/rts/automation/storage/ae2/**`（§3） |
| 完成后状态 | `ae2.terminal` 只读 provider 可按网络身份绑定并稳定产出 `CONFIRMED`/`UNKNOWN` 快照；空网、权限、范围、断窗、超时与按网缓存有测试；不点击、不取料、不写样板；真实 AE2 未实机则明确“未实机” |

## 1. 四层边界

- **做什么**：把已确认的 AE2 终端/网络身份映射为稳定 `StorageId` 与 `Ae2TerminalIdentity`；读取终端物品仓库（只看 `appeng.api.*` 暴露的已同步视图），判定稳定同步与确认空网络；按网络维护只读确认缓存；把权限、范围、断窗、超时、版本缺失显式表达为 `UNKNOWN`/诊断；向 P041/P071 提供只读观察与取料前置条件。
- **不做什么**：不打开/点击/关闭窗口（P033/P041）；不提交 AE2 请求、不点包取料、不续取、不写样板、不判定 `craftable`/CPU（P071/C05）；不创建预留或可用量（P017/C02）；不实现通用容器/抽屉/GT 罐（P034/P035）；不建网络通道、服务端或团队协作。
- **以什么形式**：`automation.storage.ae2` 内不可变值对象、`StorageProvider` 实现、只读 probe、按网格缓存与唯一 MC 桥 `Ae2TerminalBridge`；桥只走 AE2 公开 API/版本探测，缺失或异常降级为 `UNAVAILABLE`，不硬链接内部类；本包不新增 `rtsApi` 类型。
- **做到什么程度**：`compileRtsAutomationJava` 与 `r2Test` 通过；C02 #8/#10/#11 与 C05 #14 的存储侧逐条有测试；`StorageSnapshot` 只暴露不可变值；真实 AE2 的窗口同步、包序、权限、空网与重登按 §8 实机步骤复核，不能由无头测试替代。

## 2. 上下文与接缝（只读）

- `02` §6.4/§7/§14（事实优先、AE2 身份、缓存非事实）；`04` §1–§4（K4/K5/K8/K10）；`09` ADR-07/08/19；`C02` §2–§6（`StorageProvider`/`StorageSnapshot`/`Confidence`/`Source.AE2_TERMINAL`/`RTS-RES-*`）；`C03` §2–§3/§6/§9（窗口身份、未确认不可点）；`C05` §6/§8（`ae2SyncStableTicks=16`、`ae2SyncMinTicks=25`、空网/权限/断窗语义与 `RTS-EXEC-017/018/020`）；`index/packages.csv` P036 行；P003/P004/P030/P031/P033/P034 与 P071 的公开面；不读旧代码/研究。

| 接缝 | 本包提供 | 对方职责 |
|---|---|---|
| P031 | `Ae2TerminalProvider implements StorageProvider`（`providerId=ae2.terminal`）与绑定目录 | 目录登记/发现、`StorageService` 路由、权限/工作区策略；缺注册入口→`BLOCKED(P036,P031)`，不改 P031 |
| P033/P041 | 以 `WindowIdentity`/`openSeq` 确认终端窗口，产出 `Ae2TerminalObservation` | 开窗、等待服务端确认、点击与关闭；P036 不碰窗口输入 |
| P030 | 经其 `ItemKey` 规范化入口转换 AE2 堆叠 | 提供 `itemId/meta/normalizedNbt`；P036 不自行排序 NBT、不依赖 `.toString()` |
| P071 | 只读 probe（能否确认、当前同步态、确认空）与稳定快照 | 提交 `WITHDRAW_EXISTING`/`CRAFT_REQUEST`、续取、超时与换仓；P036 不判代工 |
| P042/P043/P049 | 快照/诊断/缓存只读视图 | 取料执行、预留/收据、恢复重读；缓存不得当执行依据 |

## 3. 精确写集

```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/ae2/
  package-info.java Ae2Codes.java Ae2GridKey.java Ae2TerminalRef.java Ae2TerminalIdentity.java
  Ae2Entry.java Ae2SyncState.java Ae2TerminalObservation.java Ae2TerminalGateway.java
  Ae2TerminalCache.java Ae2TerminalCatalog.java Ae2TerminalProvider.java Ae2TerminalProbe.java Ae2TerminalBridge.java
src/test/java/com/gtnhrts/rts/automation/storage/ae2/
  Ae2GridIdentityTest.java Ae2SyncWindowTest.java Ae2EmptyNetworkTest.java Ae2PermissionAndRangeTest.java Ae2TerminalProviderTest.java
```

- 共 14 个生产文件 + 5 个测试文件，全部新增；`Ae2TerminalBridge` 是本包唯一可引用 `appeng.*` 的类，其余类型不 import AE2/MC 具体类（测试用 fake gateway）。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P003/P004/P030/P031/P033/P034/P041/P071 文件、旧源码/旧测试、资源、`VERSION`、CI、其它包说明。
- 若 P031 注册入口或 `StorageProvider` 签名与预期不符，停止并回执 `BLOCKED(P036, P031/C02)`，不自行改契约/共享类型。

## 4. 契约与类型（包内；不新增 API）

- 冻结输入输出全部复用 C02/C03：`StorageRef(StorageId, providerId)`、`StorageSnapshot`、`StorageEntry`、`SlotRef`、`Source.AE2_TERMINAL`、`Confidence`、`ItemKey`、`Unit.COUNT`、`WindowIdentity`、`WorldPos`、`Observation`；错误码复用 `RTS-RES-003/005/013` 与 `RTS-EXEC-017/018/020`，映射集中在 `Ae2Codes`，不定义第二套协议。
- `Ae2GridKey(String worldKey, String gridIdentity)`：网络身份只在服务端确认后由网格/终端视图产生；为空/未确认/多网络不明→不绑定；不跨世界复用；不取显示名。
- `Ae2TerminalRef(String terminalType, WorldPos pos)` 与 `Ae2TerminalIdentity(StorageId storageId, Ae2GridKey grid, Ae2TerminalRef terminal, long bindingSeq)`：`StorageId` 按“作用域+网格身份+类型”生成，**同一网格的多个终端共享同一 `StorageId`**，避免同网多终端重复计数；终端位置只用于窗口核对；`bindingSeq` 递增，旧会话/旧观察失效。
- `Ae2Entry(ItemKey key, long count, long observedAtTick)`（聚合后的网络物品量；`SlotRef(storageId,-1)` 仓储级条目）；`Ae2SyncState { UNBOUND, OPENING, SYNCING, STABLE, EMPTY_CONFIRMED, PERMISSION_DENIED, OUT_OF_RANGE, WINDOW_INTERRUPTED, UNAVAILABLE }`。
- `Ae2TerminalObservation(Ae2TerminalIdentity identity, Ae2SyncState state, long observedAtTick, long revision, List<Ae2Entry> entries, boolean stable, boolean emptyConfirmed, String diagnosticCode)`；`Ae2TerminalGateway { Optional<Ae2TerminalObservation> observe(StorageRef ref, long tick); boolean matches(StorageRef ref, Ae2TerminalIdentity identity); }`；`Ae2TerminalProvider implements StorageProvider`；`Ae2TerminalProbe { Ae2SyncState syncState(StorageId id); boolean canWithdrawExisting(StorageId id, long tick); boolean emptyConfirmed(StorageId id); }`（均只读，不提交、不点击）。
- 列表/Map 一律 `List.copyOf`/`Map.copyOf`；`StorageSnapshot.entries` 永不出现同一 `SlotRef` 两条；`Ae2TerminalCache` 只保存 `CONFIRMED` 快照，按网格隔离；`StorageService.cached` 如需读取由 P031 调本包只读缓存，缓存不得作执行/到账依据。

## 5. 实现规格（输入输出/状态/算法/错误/线程）

1. **绑定与身份**：输入为终端窗口/网格观察与作用域；输出绑定或 `UNBOUND`。先核验窗口坐标、终端类型、`windowId!=0`、`openSeq`、`slotCount`、`layoutDigest`（C03）；再取服务端确认的网格身份。身份缺失、来自预测窗口或与上次窗口不一致→不绑定、不产生 `StorageId`、不合并读数，记 `RTS-RES-005`/`RTS-RES-013`。
2. **同步状态机**：`UNBOUND → OPENING → SYNCING → STABLE | EMPTY_CONFIRMED`；任一态遇权限/范围/断窗/不可用→对应终态并输出 `UNKNOWN`。`SYNCING` 必须同时满足：服务端开窗确认、终端身份全等、自本次 `openSeq` 起至少 `ae2SyncMinTicks=25` tick、仓库 revision/内容连续 `ae2SyncStableTicks=16` tick 未变；固定 tick 本身不是证据。超过 C03 `OpenPolicy.syncTimeoutTicks`（默认 40）仍未稳定→`WINDOW_INTERRUPTED`/`UNKNOWN`（`RTS-EXEC-020`）。
3. **空网络语义**：`entries` 为空但未满足稳定条件→仍为 `SYNCING`/`UNKNOWN`，不得报空、不得清缓存（`RTS-RES-013`、`RTS-EXEC-017`）；只有服务端确认并连续稳定、`entries` 为空→`EMPTY_CONFIRMED`，输出 `CONFIRMED` 空快照，才清除该网格旧缓存；其他网格不受影响。超时、无权限、范围外、断窗、AE2 缺失→`UNKNOWN`（空 `entries` 但不是确认空）。
4. **读取与聚合**：`read(ref, tick)` 每次重新观察，不读缓存充数；受支持且稳定→`StorageSnapshot`（`source=AE2_TERMINAL`、`confidence=CONFIRMED`、条目按 `ItemKey` 去重求和、`SlotRef(storageId,-1)`、`unit=COUNT`、`slotCapacity=0`）；未稳定/异常→`UNKNOWN` 快照（空 entries + `diagnosticCodes`）。`revision` 仅在提交新观察时单调加一；旧 revision 不覆盖新；AE2 流体/气体终端不识别→`RTS-RES-003`，不把流体单元当 mB 双计。
5. **缓存**：`Ae2TerminalCache` 以 `Ae2GridKey` 为键；仅 `CONFIRMED`（含确认空）替换；`UNKNOWN`/权限/范围/断窗/超时永不覆盖或清空；确认空清该网格条目；缓存只读给 UI/probe，`read` 与执行不得以缓存作确认；重登/恢复先 `UNKNOWN`，待重新稳定，P049 只把缓存当“待核对”。
6. **取料边界**：`Ae2TerminalProbe.canWithdrawExisting` 仅在 `STABLE`、窗口身份已确认、终端/网络权限与活动终端能力已确认时为 true；`EMPTY_CONFIRMED` 为 false；它只给前置判断，不发起取料。取料/续取/超时/换仓归 P071；P036 不提交请求、不发包、不重放；手动取料失败时也不提供“自动换源”。
7. **错误与诊断**：`RTS-RES-003` AE2 缺失/版本不识别/终端类型不支持；`RTS-RES-005` 终端/窗口身份不符；`RTS-RES-013` 网络未知、未同步、确认空未成立、权限/范围/断窗、缓存不可用；`RTS-EXEC-017` 网络未知（P071 消费）；`RTS-EXEC-018` 权限/安全终端拒绝；`RTS-EXEC-020` 窗口中断/超时。诊断不含网络地址/玩家/精确库存明细；只放状态与码。
8. **线程与边界**：`read`、`observe`、`supports`、probe 与缓存读写均 `@MainThread`；`Ae2TerminalBridge` 只在主线程触碰 AE2/窗口对象，禁止阻塞等待与 `Thread.sleep`；`Ae2TerminalObservation`/`StorageSnapshot` 不可变，可被后台只读；本包不建线程/定时器/网络；超时用 tick 计数（由 `read` 的 tick 或 C03 会话 tick 驱动），不用墙钟；`Ae2TerminalCache` 单写者，主线程串行。

## 6. 边界表（10 条，逐条 `r2Test`）

| # | 场景 | 必须行为（码） |
|---:|---|---|
| 1 | 终端窗口 `windowId==0`/本地预测/坐标或类型不符 | 不绑定、不读为 `CONFIRMED`；`RTS-RES-005`/`013`；不用预测窗口开点 |
| 2 | 网格身份缺失/为 null/多终端指向不同网络 | 不绑定、不合并、不猜镜像；`RTS-RES-013`；同网多终端共享一个 `StorageId` 只计一次 |
| 3 | 开窗 24 tick（未到 25）或仓库 15 tick 未变（未到 16） | 保持 `SYNCING`/`UNKNOWN`；空 entries 不得报空；不清缓存 |
| 4 | 仓库变化后重新计时，达 25/16 tick 且稳定 | 转 `STABLE`；`CONFIRMED` 快照替换缓存；旧 revision 不覆盖新 |
| 5 | 空仓库在 `SYNCING` 中 | `UNKNOWN`，不清旧缓存；不得把“暂时空”当空网（`RTS-EXEC-017`） |
| 6 | 空仓库稳定且确认（`EMPTY_CONFIRMED`） | 清该网格缓存；`CONFIRMED` 空快照；其他网格保留；`available` 不再含旧值 |
| 7 | 无权限/安全终端拒绝/范围外/电量或终端不可用 | `UNKNOWN`；`RTS-EXEC-018` 或 `RTS-RES-013`；不降级到其他网络/终端；缓存不变 |
| 8 | 玩家 `Esc`/切窗/关闭终端/玩家接管 | `WINDOW_INTERRUPTED`/`UNKNOWN`（`RTS-EXEC-020`）；缓存保留；不点击、不重放；重开用新 `openSeq` |
| 9 | 同一网格两终端同时读到相同库存 | 同一 `StorageId`，一份缓存/一份快照，不双计；任一方 `UNKNOWN` 不清缓存 |
| 10 | AE2 缺失/版本不识别/桥抛异常；或 P071 待取料 | 返回 `UNAVAILABLE`/`UNKNOWN`（`RTS-RES-003`/`013`），不影响其他 provider；probe 只读；不提交/不写样板 |

## 7. 施工步骤

1. 从最新 `rewrite-v2` 拉 `pkg/P036-adapter-ae2`；核对 C02/C03/C05、P031/P033/P034 落盘面与 P030 的 `ItemKey` 入口；缺入口即回执 `BLOCKED`。
2. 先写纯值类型与 `Ae2TerminalCache`/状态判定：`Ae2GridKey`、`Ae2TerminalRef`/`Identity`、`Ae2Entry`、`Ae2SyncState`、`Ae2TerminalObservation`、`Ae2Codes`；状态判定只用 tick 与观察，不碰 MC。
3. 写 `Ae2TerminalGateway`、`Ae2TerminalCatalog`、`Ae2TerminalProvider`、`Ae2TerminalProbe`：`supports/read` 只经 gateway；缓存只在 `CONFIRMED` 提交；空网清除只作用于本网格。
4. 写 `Ae2TerminalBridge`（唯一 AE2/MC 桥）：公开 API/版本探测；缺失/反射失败/异常→`UNAVAILABLE`，不硬链接内部类；不点击、不发包。
5. 写 5 个 `r2Test` 类（fake gateway、固定 tick、无真实 AE2）；逐条覆盖 §6；核对 `ae2` 包无旧 `com.gtnhrts.*`、无 `main` 反向引用、无 `System.out`。
6. 跑 §8 命令并记录输出；真实 AE2 未测则在 PR 写“未实机”与实机步骤；提交 PR，不改写集外文件。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。

```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.ae2.*" --console=plain
.\gradlew.bat r2Test --console=plain
Select-String -Path (Get-ChildItem src\rtsAutomation\java\com\gtnhrts\rts\automation\storage\ae2 -Filter *.java) -Pattern "com\.gtnhrts\.(?!rts)|net\.minecraft|System\.out|Thread\.sleep"
```

- 验收线：前两条 `BUILD SUCCESSFUL`、`ae2.*` 通过且失败 0；`r2Test` 不因本包失败；静态检查无旧代码/`System.out`/睡眠；`appeng` 引用仅出现在 `Ae2TerminalBridge`（用 `Select-String -Pattern "appeng"` 复核）。
- 真实 AE2 实机（未做，PR 必填步骤）：GTNH 实例 + 真实存档；打开/关闭 AE2 终端；在同步完成前读库存；取空网络并等待稳定；切到安全终端/无权限/远程终端/断网；退出重登；记录 `StorageSnapshot` 的 state/confidence/diagnosticCode、日志与截图路径。无实机证据不得写“实机通过”。

## 9. GitHub 交付

- 分支 `pkg/P036-adapter-ae2`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-ae2): add read-only terminal storage adapter and sync/empty-network semantics` 与 `test(r2-ae2): cover identity, cache, permissions and empty network`。
- PR 标题 `[P036] AE2 终端仓储适配`；标签 `r2` `wave-2` `priority-p1` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集文件数；`ae2.terminal` 只读边界与 `StorageId`/缓存规则；空网/权限/断窗/超时的错误码映射；与 P031/P033/P041/P071 的接缝；`r2Test` 输出；实机“未实机”及步骤；偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不改 C02/C03/C05、API、构建、CI、旧代码、P031/P033/P034/P041/P071；不在 P036 点击/取料/发请求/写样板/判 `craftable`；不把 `UNKNOWN`/未同步/空 `entries` 当空网络或 0；不缓存当可用；不合并不同网络/终端；不硬链接 AE2 内部类；不引入依赖或新线程/墙钟等待。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件（14+5）；命令与通过/失败数；实机“未做（需真实 AE2；步骤见 §8）”；偏离；未解决；给后继：`Ae2TerminalProvider`/probe 供 P041/P042/P071，稳定/空网判断以 `Ae2TerminalObservation` 为准，`StorageId` 以网格为单位，缓存仅 UI/probe。
