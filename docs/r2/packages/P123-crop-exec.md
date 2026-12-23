# P123 · 建田、种植、收获、补亲本执行

| 字段 | 值 |
|---|---|
| 包 ID | P123 |
| 名称 | 建田、种植、收获、补亲本执行 |
| 模块 | 可选 `crops`（默认关；`addons/crops/exec`） |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-C |
| 顺序 | 见 `03` |
| 前置包 | P029、P043、P044、P046、P121 |
| 后继影响 | P124、P147 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/crops/exec/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/exec/**`；lang `rtslang/{en_US,zh_CN}/crops.exec.lang` |
| 完成后仓库状态 | 建田/种植/收获/补亲本/清理可由收据驱动的指令执行；只走 C03/C02 端口；不破坏建筑/展示作物；不猜随机；缺 P121 类型写 BLOCKED |

## 1. 目的与四层边界

- **做什么**：对 `crops` 农田执行有界世界动作——建田（土壤、水、光、关键方块、危险空地判定）、种植、收获、补亲本、清理与铲耐久核对；每步先核对现场与库存，再经端口动作，按收据与重读判定结果。
- **不做什么**：不生成计划（P122）、不建任务/调度（P124）、不读种子库当库存、不预测突变/属性/掉落、不直接点击/开窗/放置/破坏/读背包、不拆建筑或展示作物、不清理非计划区、不自动开工、不改 API/build/CI/旧代码、不写团队/服务端。
- **以什么形式**：按 kind 注册唯一 `InstructionHandler`（C01），由 `crops` 模块装配点注册；无自建线程/定时器/全局缓存、无 MC import；世界效果由 P029/P040/P041/P043/P044/P046 适配器完成，本包只经 API 端口与 P121 模型决策。
- **做到什么程度**：INTENT 后每个动作都有收据/证据；部分成功按确认量记；未确认→`UNCERTAIN` 不重放；缺料/危险/耐久不足/最后种源受保护即停并报稳定诊断；不把“已发”当“已成”。

## 2. 上下文与接口

- 契约：`C01`（`InstructionHandler`/`InstructionContext`/`InstructionResult`/`InstructionPolicy`）、`C02`（`StorageService`/`ReservationLedger`/`Reservation`/`TransferReceipt`/`SupplyClaim`）、`C03`（`WorldQuery`/`BlockView`/`OpenPolicy`/`InteractionPort`/`ClickReceipt`）、`C07`（诊断/语言）；`P029` 快照、`P043` 取放、`P044` 输入让出、`P046` 使用/放置/破坏、`P121` 农田/作物模型、`P122` 计划语义、`P124` 发起方。
- 端口与现场：世界动作经 P046/P043 动作层落到 C03 `InteractionPort` 与 C02 仓储端口（StoragePort，`StorageService`/`ReservationLedger`），不新增第二套收据/库存缓存、不绕过端口；每步取新 `WorldSnapshot` 与新 C02 观察并绑定 `worldRevision/observedAtTick`，过期/未加载/未知即重读或中止，`UNKNOWN` 不当作满足；P121 模型或 P043/P046 入口缺签名时写 `BLOCKED`，不猜签名、不自造点击。

## 3. 精确写集

```text
src/rtsAddons/java/com/gtnhrts/rts/addons/crops/exec/{CropExecKinds,CropExecArgs,CropExecEvidence,CropExecHandler,FieldSiteVerifier,CropWorldActions,CropStockActions,ToolDurabilityGuard,CropExecSafety,CropExecDiagnostics}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/exec/{BuildFieldHandlerTest,PlantHandlerTest,HarvestHandlerTest,ReplenishParentHandlerTest,ClearHandlerTest,ToolDurabilityTest,FieldSafetyTest}.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/crops.exec.lang
```

- **禁止**：不改 `rtsApi`、P029/P043/P044/P046/P121/P122/P124、构建/CI/旧代码；不写模块注册/启停（由 `crops` 模块装配点负责）；不写持久化数据（P121/P124 管）；不写 UI/命令；不写团队/服务端。

## 4. 契约与类型

- 指令 kind（本包定义；字符串稳定；同 kind 仅 1 个 handler）：`crops.build_field`（田块/土/水/光/关键方块）、`crops.plant`（种子→格位）、`crops.harvest`（成熟植株→产物）、`crops.replenish_parent`（补亲本）、`crops.clear`（计划内清理/铲除）。
- 类型：`CropExecKinds`（kind、args、evidence 键）、`CropExecArgs`（解析后的不可变入参）、`CropExecEvidence`、`FieldSiteVerifier`、`CropWorldActions`、`CropStockActions`、`ToolDurabilityGuard`、`CropExecSafety`、`CropExecDiagnostics`；复用 P121 `CropFieldModel`/`PlantState`/`SeedKey`、P030 `ItemKey`、C02 `SlotRef`/`StorageId`、C03 `WorldPos`/`BlockPos`/`BlockFace`，不另造物种/种子身份。
- 入参 args 规范键：`fieldId,origin,radius,requirementSet,pos,seedToken,parentSlot,expectedSpecies,collectTo,reason,allowShovel`；evidence 键：`fieldId,checked,placed,planted,harvested,seedKey,species,dropsSeen,stored,cleared,toolRemaining,confirmedAmount,lostAmount,receiptIds`；缺键=非法。
- 结果/诊断：只返回 C01 `InstructionResult`；`code` 用本模块段 `RTS-CROPS-1xx`（`101` 非计划目标/建筑/展示作物；`102` 土/水/光/关键方块不满足；`103` 种子/材料/工具不足或不可用；`104` 危险场地/无站位/超触距/未加载；`105` 工具耐久不足或不可读；`106` 收据未确认/窗口丢失；`107` 产物未到账/空间不足；`108` 最后种源保护）或透传 C02 `RTS-RES-*`/C03 `RTS-INT-*`；异常文本不进 `messageKey`/UI；`reconcile` 只读核对，不重发旧 `opId`。

## 5. 实现规格

- **每 handler**：`begin` 先只读校验参数/政策/现场/库存，失败直接终态 `FAILED`（零世界动作）；通过后按计划发起端口动作；`tick` 有界推进、不睡不阻塞；超时/取消由 core；`reconcile` 重读现场，确认→终态，否则 `UNCERTAIN`。
- **建田**：`FieldSiteVerifier` 以 P121 `CropFieldModel` 核对 7×7/多田、土壤、水、光、关键方块，逐项 `OK/MISSING/UNKNOWN`；清理仅限计划内、`canBreak` 且非建筑/展示/他任务占用；材料/桶/光源按 C02 整取整放并预留；危险位置报 `104`，不冒险。
- **种植/补亲本**：经 C02 预留 EXACT 种子（P030 `ItemKey`，`SeedKey` 映射）→P043 取至热栏→对计划格位使用/放置→以重读 P121 `PlantState` 确认株数；种子库记录不参与可用量；补亲本先比对存活亲本差量，消耗后不得低于 `keepLastParents`，否则 `108` 拒绝；不消耗最后种源。
- **收获/清理/耐久**：只收计划内、成熟且物种匹配的植株，不误收邻株/展示作物；掉落以实际到手/入仓收据为准，未拾取记 PARTIAL/`107`；任何破坏前经 C02 `TOOL` 预留并读耐久，耐久不可读则不做耗耐久动作（`105`），将损/已损即停，不丢工具。
- **收据/安全/异常**：每步写确认量/丢失量与收据 id；`PARTIAL` 只记已确认；未确认→`UNCERTAIN` 不重放；不跨维度/跨 scope，不操作他任务预留/占用槽与田；不破坏建筑/展示作物；每指令预算固定（≤1 田块、≤32 方块改动、≤64 端口调用，超限 PARTIAL/终态），不跨 tick 无界循环；端口异常/未知响应在边界转 `InstructionResult` + 诊断码；重试只由 P124 发新 `InstructionId`（新 opId），handler 不自行重试、不写日志文件、不建线程/静态缓存。

## 6. 算法预置

- **建田顺序（固定）**：`verify` → 缺口分类 `soil/water/light/keyBlock/obstruction` → 预算内修补（先清计划内障碍→土→水→光/关键方块）→ 复查；每步确认后才下一步；缺料/危险即停。
- **格位/种植**：按 P121 7×7/多田布局与优先级稳定排序（田→坐标→槽位）；一格至多一株/一袋；先亲本位再扩种位；同一袋种子/同一工具不得同时归属两处；不并发、不跨田抢占。
- **补亲本**：`补种数 = 计划所需亲本 − 观测存活亲本`，仅补差量；`剩余库存 − 补种数 < keepLastParents` 时不补并报 `108`；不凭种子库记录补种。
- **铲耐久**：`剩余 = 当前耐久 − 本次代价`；代价取 P121/数据而非猜测；不可读→不破坏；剩余低于阈值或工具已损→`105` 并更新观测；不假设耐久会恢复。
- **安全/稳定**：`UNSAFE`（岩浆/虚空/坠落/实体/无站位）> `BLOCKED`（缺料/未知/他任务占用）> `READY`；任何 `UNKNOWN` fail closed，不猜随机结果/掉落/耐久；同现场+同参数+同计划→同动作序列与同排序，不依赖墙钟/随机/Map 迭代序；超预算返回 PARTIAL/终态，交 P124 重规划。

## 7. 边界表（9 条）

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 目标格为建筑/展示作物/计划外方块，或田在岩浆/虚空/无站位/实体占据 | 不破坏、不换目标、不冒险；报 `101/104`；计划标不可用 |
| 2 | 土/水/光/关键方块缺且材料不足 | 预留失败→`103`；不空手放、不用等价物顶替 |
| 3 | 快照 UNKNOWN/过期/未加载 | 不动作；重读或 `104/106`；UNKNOWN≠空≠0 |
| 4 | 种子库有记录、实际库存不足 | 只按 C02 实测/预留；不种；报缺交重规划 |
| 5 | 播种点击已发无确认/窗口丢失 | 不重发；`UNCERTAIN` 或只读重读；不双种 |
| 6 | 收获误指邻株/展示作物，或掉落未拾取 | 不误收；只收计划内成熟株；未到账记 PARTIAL/`107`；不把地面掉落当库存 |
| 7 | 工具耐久未知/将损/已损 | `105` 停；不猜耐久、不继续破坏、不丢工具 |
| 8 | 补亲本会消耗最后种源 | `108` 拒绝；保留种源；交 P124 重规划/需玩家确认 |
| 9 | 他任务/玩家占用同一田/槽；或暂停/取消时有在途 | 不抢占；按 C01 停发新动作；已发未确认→`UNCERTAIN`/只读 `reconcile` |

## 8. 施工步骤

1. 核对 C01/C02/C03 冻结面、P121 模型、P122 步骤语义、P043/P046 入口；缺任一→写 `BLOCKED`。
2. 定义 `CropExecKinds`/args/evidence、`RTS-CROPS-1xx`、lang 中英同键；先写参数与键校验。
3. 写 `FieldSiteVerifier`/`CropExecSafety`/`ToolDurabilityGuard`（只读快照+模型，纯逻辑），先测。
4. 写 `CropWorldActions`/`CropStockActions`（只经 C03/C02/P043/P046），再写 5 个 handler 与 `reconcile`。
5. 纯测试用 fake 快照/端口/收据覆盖 9 条边界与正常/部分/未确认/恢复；实机（P147）验证真实田/作物/工具耐久/危险场地，未做标“未实机”，不得用逻辑测试替代。

## 9. 验证命令

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.crops.exec.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 10. GitHub 交付

- 分支 `pkg/P123-crop-exec`；PR `[P123] 建田、种植、收获、补亲本执行`；标签 `r2` `wave-6` `priority-p2` `module-addons`；提交仅含写集，不改 API/build/CI/旧代码/其它包，PR 列指令 kind、诊断码、测试结果、边界覆盖、未实机项、随机/耐久不承诺声明；回滚 revert 分支/提交即可，本包无持久化数据与迁移，不动 P121/P122/P124 文件。

## 11. 红线与回执

- 红线：不绕过 C03/C02 直连 MC；不猜随机/耐久/窗口；不伪造收据、不重放未确认；不破坏建筑/展示作物；不消耗最后种源；不把种子库当库存；不自动开工；不写团队/服务端；不写占位、不二选一、不写工期。
- 缺 API/回执：P121 类型、P029 快照、P043/P044/P046 端口任一未落盘或签名不符→不猜，回执 `BLOCKED`（缺项/期望签名/影响）并停；回执列写集、kind/参数/证据键、诊断码、测试命令与结果、边界覆盖、实机状态、未决项与随机/耐久不承诺声明。
