# P117 · 矿脉/油田数据、证据与扫描

| 字段 | 值 |
|---|---|
| 包 ID | P117 |
| 名称 | 矿脉/油田数据、证据与扫描 |
| 模块 | 可选 `exploration` |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-A |
| 顺序 | 见 `03` |
| 前置包 | P002、P004、P009、P029 |
| 后继影响 | P118、P119、P120、P144 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/exploration/{package-info,data/**,scan/**}`；`src/test/java/com/gtnhrts/rts/addons/exploration/data/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/exploration/**`；lang `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/exploration.lang` |
| 完成后仓库状态 | `exploration` 默认关；可记录实测矿块/矿脉/油田/证据等级/扫描区域/耗尽；预测与实测分开；不依赖种子；数据版本化 |

## 1. 目的与四层边界

**做什么**：给自动挖矿/地图/种子工具共用的调查数据：实测矿块与矿面、矿脉簇/油田、证据等级（已见/推断/预测）、维度/坐标/时间/置信度、扫描区域、耗尽/复查；提供对活动区块的只读扫描与可见矿面查询。**不做什么**：不自动挖（P118）、不做预测算法（P120）、不写地图渲染（P119）、不读未加载区块、不把种子预测当实测、不使用种子生成矿点。

**以什么形式**：纯数据模型（`SurveyStore`/`OreEvidence`/`Deposit`/`ScanResult`）在 `rtsAddons/exploration/data`；MC 扫描器在 `exploration/scan`；只读 `WorldSnapshot`/区块；持久化经 `DataStore`（scope+`modules/exploration/survey`）；无全局静态。

**做到什么程度**：实测/预测/推断三态不可混；坐标/维度/世界归属准确；扫描只读、限活动区、不强制加载；证据可追溯（来源/时间/玩家/样本数）；耗尽需复查；数据版本/导出；不依赖种子。

## 2. 上下文与接口

- `02` §11、`C01`（任务/数据）、`C02`（资源键）、`C03`（快照）、`C09`（数据）；`P029` 世界快照、`P030` 物品键、`P118` 挖矿、`P119` UI、`P120` 种子、`P144` 旧矿脉缓存导入。
- 关键类型（本包定义；放 `api` 或本模块？跨模块 P118/P119/P120/P144 使用，放 `src/rtsAddons/.../exploration/data` 且不跨模块？P118/P119 同模块；P120 种子同模块；P144 可依赖。为遵守跨模块 API，公共类型放 `src/rtsApi/.../api/exploration/**` 由本包写，FQCN `com.gtnhrts.rts.api.exploration.*`）。注意 P144 迁移可用。
- `SurveyStore` 接口：`snapshot(scope,dim,box)`, `recordMeasured`, `recordInferred`, `markDepleted`, `needsRecheck`。
- `OreVision`：`visibleOres(snapshot, box)` 返回可见矿面/矿块（不透视墙）；不强制加载。

## 3. 写集

```text
src/rtsApi/java/com/gtnhrts/rts/api/exploration/{package-info,SurveyStore,SurveySnapshot,OreEvidence,EvidenceGrade,Deposit,DepositKind,ScanRequest,ScanResult,ScanScope}.java
src/rtsAddons/java/com/gtnhrts/rts/addons/exploration/data/{SurveyStoreImpl,SurveyCodec,SurveyMigrator}.java
src/rtsAddons/java/com/gtnhrts/rts/addons/exploration/scan/{WorldOreScanner,VisibleOreFinder,ChunkActivityGate}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/exploration/{SurveyStoreTest,EvidenceGradeTest}.java
src/test/java/com/gtnhrts/rts/addons/exploration/scan/{VisibleOreFinderTest,ChunkActivityGateTest}.java
src/main/resources/assets/gtnhrts/rtslang/en_US/exploration.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/exploration.lang
```

**禁止**：不改 P029/P030/P118/P119/P120 实现；不写团队/服务端；不把预测标实测；不强制加载区块；不使用种子（P120 专属，且结果不写日志/协作包）；不写地图渲染；不改 build/CI。

## 4. 数据与规则

- `EvidenceGrade { MEASURED, INFERRED, PREDICTED, DEPLETED, UNKNOWN }`；`MEASURED` 必须有实际方块观察/掉落/坐标/时间；`INFERRED` 来自相邻/矿脉规则；`PREDICTED` 仅种子工具；`DEPLETED` 需复查；`UNKNOWN` 不参与目标。
- `Deposit(kind=VEIN|OIL_FIELD, dimension, bounds, oreKey/fluidKey, grade, samples, firstSeen, lastSeen, source)`；油田记录流体/压力/产量（实测/推断分开）。
- 扫描：`ScanRequest(scope, dim, box, includeLoadedOnly=true, maxBlocks)`；只读当前已加载区块；不加载/不生成；返回命中/跳过/未加载/预算耗尽；超限显式诊断。
- `VisibleOreFinder`：只返回从可达/暴露面或已见方块（不透视墙）；用于 P118 选择矿面；被遮挡的矿不算“已见”。
- 耗尽：`markDepleted(depositId, reason, tick)` 前必须复查；未加载/不可达不是采空；`needsRecheck` 定期/进入区域时。
- 持久化：`DataStore` `SurveySnapshot`；scope/dim；版本；导入旧 `oresim` 只作为 `PREDICTED/历史`（P144），不自动变 `MEASURED`。
- 种子相关：本包不读种子；`PREDICTED` 只能由 P120 写入，且必须在 UI/数据上可区分。

## 5. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 预测矿点 | 标 PREDICTED；不能被挖矿当实测目标 |
| 2 | 未加载区块 | 不扫描/不标记采空；返回未加载 |
| 3 | 被墙遮挡矿块 | 不列为可见矿面/已见 |
| 4 | 区块卸载 | 扫描停止/预算结束；不加载 |
| 5 | 大范围/超限 | 预算/分块；诊断；不 OOM/不卡主线程 |
| 6 | 跨维度/跨存档 | 按 scope/dim 隔离；不串 |
| 7 | 油田 | 记录证据/时间；预测与实测分开 |
| 8 | 耗尽后复查 | 需重新观察；未加载不算采空 |
| 9 | 旧 oresim 导入 | 作为历史/预测；不升为实测 |
| 10 | 数据损坏/过新 | 保留原件/报告；不覆盖 |
| 11 | 模块禁用 | 数据保留；重启用核对现场 |
| 12 | 种子缺失 | 挖矿仍可用实测；不阻塞 |

## 6. 验证与交付

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.exploration.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.exploration.*" --console=plain
```
- 纯测试：证据等级/作用域/耗尽/预算；MC 测试：可见矿面/未加载/不透视（用 fake world/snapshot，不真实存档）。
- 实机：在测试存档观察可见矿/未加载/跨维；不把实机未做写成完成。
- GitHub 交付：PR `[P117] 矿脉/油田证据与扫描`；分支 `pkg/P117-explore-data`；不写团队/服务端；不读种子。回执：数据/扫描测试、未实机项、预算；缺 API 写 BLOCKED。
