# P067 · 主产物/必得副产物/余料收尾与释放

| 字段 | 值 |
|---|---|
| 包 ID | P067 |
| 名称 | 主产物/必得副产物/余料收尾与释放 |
| 模块 | `automation`（纯逻辑 `rtsAutoCore`，MC 适配 `rtsAutomation`） |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-G |
| 顺序 | 67（见 `03`） |
| 前置包 | P021、P030、P042、P043、P066 |
| 后继影响 | P070、P073、P074 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/collect/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/production/collect/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/collect/**`；`src/test/java/com/gtnhrts/rts/automation/production/collect/**`；`automation.production.collect.lang` |
| 完成后仓库状态 | `MachineRunPort.collect` 依 `OutputPolicy` 收主产物/必得 extras/概率 extras、清余料并给出释放闸门；未收齐/未清空/余料未决/输出阻塞不释放；概率欠产保留已收并交重规划 |

## 1. 目的与四层边界
**做什么**：实现 C05 的输出收料与释放规则：按 `OutputSpec` 区分主产物、必得 extras、概率 extras；按 `OutputPolicy` 收料/记数/留证；处理余料/尾料/催化剂；输出口与共享输出确认清空后释放。
**不做什么**：不做装料/配置/启动/等待（P066）与共享组占用（P068）；不选站/不规划/不改 `Plan`（C04/P058/P078）；不定义绑定或基线增量（P069/P070）；不做 AE2/LP/匠魂；不持久化计划；不写团队/服务端。
**以什么形式**：`autocore.production.collect.*` 纯 JDK 决策（分类、增量、策略、释放闸门、余料决策）；`automation.production.collect.*` 只经 C02 仓储/C03 窗口收据读输出口、取料、回源、排空并写 `Receipt`；类型取 C05/C04/C02/C03，零 MC 纯逻辑、无静态可变状态。
**做到什么程度**：C05 §7 的 E06–E08、X02 收料部分与 §6 边界 5–9、19 逐条有正反例；主产物与必得 extras 都成完成条件；概率产出不当保证；余料未清、输出口未空、背包阻塞不释放；未确认不重放、不计数。

## 2. 上下文与接缝
- 契约：C05 §2（`MachineRun`、`OutputPolicy`/`OutputDisposition`/`TailingsDisposition`、`CollectionResult`、`Receipt`/`ReceiptKind`/`ReceiptStatus`、`OutputOwner`、`MachineRunPort.collect`）、§3、§4.2/§4.3/§4.4/§4.9、§6（边界 5–9/19、E06–E08、X02）、§10 数值；C04（`Recipe`、`OutputSpec`、`OutputRole`、`chanceBp`、`guaranteed()`）；C02（`StorageSnapshot`、`SlotRef`、`Confidence`、`ReservationLedger.available`）；C03（窗口/点击收据）；P005。
- 上游：P066 装料/配置/启动/等待后交 `MachineRun`（`WAIT/COLLECT/DRAIN/RELEASE`）、`Receipt` 与 `OutputPolicy`；P042/P043 提供取/存动作；P021 任务取消/暂停；P030 物品身份；P067 只消费这些冻结值。
- 下游：P068 提供 `PortScheduler`/`PortClaim`/`OutputOwner`；P070 复用本包收料与释放闸门处理外置 IO/独立输出箱；P073 读 `CollectionResult` 与 `blockerCode`，按 `maxLocalTopUps`/`maxOrderReplans` 补投/重算；P074 写诊断证据。
- 不读旧 `ProductionPlanner`/收料源码；不改 C04/C05/P066/P068、`api.*`、build/CI。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/collect/
  package-info.java OutputClassifier.java CollectionPlan.java OutputDelta.java ReleaseGate.java TailingsDecision.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/collect/
  package-info.java MachineRunCollector.java MachineOutputReader.java TailingsDrainer.java ReleaseVerifier.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/collect/
  OutputPolicyTest.java OutputReleaseGateTest.java TailingsResolutionTest.java
src/test/java/com/gtnhrts/rts/automation/production/collect/
  MachineCollectReceiptTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.production.collect.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.production.collect.lang
```
**禁止**：不改 `automation.production.actions.*`（P066）、`autocore.production.shared.*`（P068）、`automation.production.line.*`（P070）、`api.*`；不另造 `Output` 类型（统一 C04 `OutputSpec`）；不写旧代码/build/CI；不写团队/服务端。

## 4. 契约与类型
- 直接实现 C05 `MachineRunPort.collect(MachineRun run, OutputPolicy policy)`，返回 `CollectionResult(complete, receipts, blockerCode)`；不新增/改名/换包 C05 字段与枚举。
- 输入投影：`expectedOutputs`/`receivedOutputs`/`receivedExtras` 归 `MachineRun`；`OutputSpec.item/fluid` 恰一项非空；`role=PRIMARY` 为主产物、`EXTRA` 为副产物；`chanceBp==10000` 必得、`<10000` 概率；`OutputSpec` 与 `Plan` 类型取 C04，不重复定义。
- 输出：每次取/回源/排空/释放写 `Receipt`（`COLLECT`/`RETURN`/`DRAIN`/`RELEASE`）；`CONFIRMED`/`PARTIAL` 才计数；`UNCONFIRMED`/`STALE` 只作阻塞证据；`blockerCode` 取 C05 `RTS-EXEC-xxx`。
- 缺 C05 执行侧 API 或与 C04 冲突时：不私自补类型，写 `BLOCKED`；跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 5. 实现规格
- **收料前重读**：每轮读机器输出槽/输出口（`StorageSnapshot`/`WindowSnapshot`）取基线 `before`；未知/未同步 ≠ 0，记 `UNCONFIRMED` 阻塞；基线前旧货只取增量；同一总线只查一次（与 P068 共用 `OutputOwner`）。
- **分类**：`OutputClassifier` 按 `role` + `guaranteed()` 分主产物/必得 extras/概率 extras；逐项独立计数；主产物期望数取计划投影 `expectedOutputs`。
- **默认策略**：`main=COLLECT_AND_COUNT`、`guaranteedExtras=COLLECT_AND_COUNT`、`chancedExtras=COLLECT_OBSERVED`、`tailings=RETURN_TO_SOURCE`、`releaseRequiresEmptyPorts=true`、`maxLocalTopUps=8`、`maxOrderReplans=10`；与 C05 §10 一致，可配置覆盖但默认与测试向量不得变。
- **计数**：主产物与必得 extras 按实收 `CONFIRMED` 累加 `receivedOutputs`；概率 extras 只记 `receivedExtras` 实收、不设达标线；`PARTIAL` 记实收并继续；不得把概率产出当保证。
- **释放闸门**：主产物达 `expectedOutputs`、必得 extras 全达、概率 extras 按策略（`COLLECT_OBSERVED` 收完或 `LEAVE_EXPLICIT` 留证）、余料按 `TailingsDisposition` 处理完、催化剂/工具收回、输出口/总线读回确认空、无 `outputBlockedByInventory`、共享组全员收齐（P068）、机器停稳；否则 `complete=false` + `blockerCode`（`011/013/012/006`），不得进入 `RELEASING`。
- **释放**：闸门通过后写 `RELEASE` 收据并交 P068 `beginRelease`/`confirmReleased`；释放后不再收本单增量；`LEAVE_EXPLICIT` 须显式留证并读回确认，不等于跳过。
- **未确认/失败**：`UNCONFIRMED` 不重放、不推进度；输出阻塞/箱满显式阻塞，不无限等待、不丢地、不覆盖旧货；取消/暂停保留已收，不撤回已发生动作。
- **概率主产物欠产**：每次补投前重读来源，按 `available=observed−reserved−inFlight` 计算；本地补投 ≤ `maxLocalTopUps`，仍不足交 P073 整单重规划 ≤ `maxOrderReplans`；保留已收，不以 2/3 判完成。

## 6. 算法预置
- **主产物**：`PRIMARY`；`guaranteed()` 决定是否必得；达标是完成条件；概率主产物按最坏备料、按实收推进，欠产先本地补投再整单重规划；期望与实收分账，不互相覆盖。
- **必得 extras**：`role=EXTRA` 且 `chanceBp==10000`；一律进完成条件并提供给下游，不设关闭开关；默认 `COLLECT_AND_COUNT`；`LEAVE_EXPLICIT` 仅显式策略且须留证核实；未处理不释放。
- **余料**：`RETURN_TO_SOURCE` 回源并记 `RETURN`/`DRAIN`；`STORE_TO_OUTPUT` 入输出箱并记 `COLLECT`/`DEPOSIT`；`LEAVE_CONFIRMED` 读回确认残留并留证；三种均须收据确认；未决报 `013 TAILINGS_UNRESOLVED`；共享流体仓异种先排空（P068）。
- **释放**：见 §5 闸门；未满足不得 `RELEASING`；释放需 `releaseRequiresEmptyPorts` 为真时逐口确认空；共享输出等全员收齐并逐口确认空后交接。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 概率主产物 80% 期望 3 实收 2 | 不判完成；保留已收；本地补投 ≤8 次；仍不足转整单重规划 ≤10 次 | 009/011 |
| 2 | 概率主产物提前收齐、机器未停 | 达量但机器未停稳/输出口未空不释放；确认后收尾 | 011 |
| 3 | 必得 extras 未收齐 | 必得 extras 是完成条件；补齐或核实机器停稳前不释放 | 011 |
| 4 | 概率 extras 未出现 | 只记实收，不设达标线、不补投、不阻释放（策略允许时） | 009 |
| 5 | 余料/催化剂未清 | 按 `RETURN_TO_SOURCE`/`STORE_TO_OUTPUT`/`LEAVE_CONFIRMED` 处理；未决不释放 | 013 |
| 6 | 输出口/总线残料、背包阻塞 | 输出口未确认空/`outputBlockedByInventory` 时不释放 | 013/011 |
| 7 | 输出口/箱旧货（基线前已有） | 只收本单增量；旧货不计本单产出、不混记 | 012 |
| 8 | 共享输出未全员收齐/未确认空 | 归属 `OutputOwner`；等全员收齐并逐口确认空后交接；同一总线只查一次 | 012/013 |
| 9 | 收料回执 `UNCONFIRMED`/`PARTIAL`/`STALE` | 未确认不计数、不重放；`PARTIAL` 只记实收；重读两端后决定 | 008/009/010 |
| 10 | 取消/暂停/急停/重登 | 保留已收与在途机器；未确认进 `NEEDS_ATTENTION`；先收料/清尾再释放，不重放 | 008/013/025 |

## 8. 施工步骤与验证命令
1. 核对 C05 §2 执行侧 API 与 C04 `OutputSpec` 可用；缺则 `BLOCKED`，不复制类型。
2. 写 `autocore.production.collect.*`：分类、增量、处置策略、释放闸门、余料决策；零 MC/Gson/旧代码。
3. 写 `automation.production.collect.*`：读输出口/槽、执行取/回源/排空、写收据、核实空口；只经 C02/C03 端口与 `MachineRunCollector` 入口。
4. 写纯测试与 R2 收据测试；覆盖 E06–E08、X02 与边界表全部 10 行。
5. 运行验证：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.collect.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.collect.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P067-output-collection`；PR `[P067] 主产物/必得副产物/余料收尾与释放`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): collect primary/guaranteed extras/tailings`、`test(r2-production): cover output policy and release gate`。
- 红线：不把概率产出当保证；不跳过必得 extras 与余料；不把未确认/旧缓存当已收；闸门未过不释放；不重放旧 `opId`；不改 API/build/CI/旧代码；不写团队/服务端；不留未决项。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；E06–E08/X02 证据；未实机项；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
