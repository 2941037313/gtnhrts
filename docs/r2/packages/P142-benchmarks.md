# P142 · 性能基准与预算回归

| 字段 | 值 |
|---|---|
| 包 ID | P142 |
| 名称 | 性能基准与预算回归 |
| 模块 | 质量/基准 |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-L |
| 顺序 | 见 `03` |
| 前置包 | P016、P057、P058、P060、P097 |
| 后继影响 | P147、P151 |
| 写集 | `src/rtsBench/java/com/gtnhrts/rts/bench/**`；`src/rtsBench/resources/**`；`docs/r2/performance/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/performance/**`（确定性预算） |
| 完成后仓库状态 | `r2Bench` 可运行并输出固定输入基准报告；规划/搜索/布线/布局预算有可重复测量；不把墙钟当所有 PR 硬门禁；性能目标与已知限制落盘 |

## 1. 目的与四层边界

**做什么**：为纯模块/规划/布线/布局提供固定输入、固定种子、预热、p50/p95/最大值与节点/内存计数；建立 `docs/r2/performance/` 基线报告；对确定性预算（节点/深度/时长上限/搜索截断/投影分块）做 CI 宽松硬门禁；记录游戏内测量方法；为 07 性能验收提供证据。

**不做什么**：不引入 JMH/额外依赖；不做微基准替代正确性测试；不把不同机器/冷热/首次加载的墙钟硬比较；不把性能目标写成“已达成”；不修改业务算法来“刷分”；不测服务端/团队（延期）；不生成真实玩家存档数据。

**以什么形式**：`rtsBench` 源集（P001 已定义）主类 `RtsBenchmarkMain`；固定 JSON 输入/种子；输出 CSV/JSON/Markdown（到 stdout/指定文件）；`docs/r2/performance/` 报告；`rtsPureTest` 的确定性预算测试（不依赖墙钟的节点/大小上限优先）。

**做到什么程度**：`.\gradlew.bat r2Bench` 可在无 MC 的纯 classpath 上运行（JDK 17）；覆盖规划（PTFE/替代/循环/预算耗尽）、搜索、蓝图变换/差异、布线 A*、UI 布局；固定输入可复现；报告含环境/JVM/参数/冷热/原始样本；07 的性能目标逐项有测量方法/当前结果/是否达成（未达成写未达成）；CI 只有确定性预算硬门禁，墙钟仅报告/趋势。

## 2. 上下文包

- `07` §4（性能目标/测量）、`08` §7（现状不足）、`09` ADR-17、`04` §3.3/§5（工具/CI）、`C10`（rtsBench 源集/测试分层）。
- `P057–P062`（规划/预算）、`P076`（搜索）、`P080/P081/P097`（变换/差异/布线）、`P104/P106`（布局/命中）、`P147`（验收证据）。
- 不读旧性能日志作为 2.0 结论；可参考其测量方法。

## 3. 精确写集

```text
src/rtsBench/java/com/gtnhrts/rts/bench/{package-info,RtsBenchmarkMain,BenchmarkScenario,BenchmarkResult,BenchmarkFormat,PlanningBench,SearchBench,BlueprintBench,WiringBench,UiLayoutBench}.java
src/rtsBench/resources/bench/{planning/*.json,blueprint/*.json,wiring/*.json}
src/rtsPureTest/java/com/gtnhrts/rts/test/performance/{DeterministicBudgetTest,PlanBudgetGuardTest}.java
docs/r2/performance/{README.md,baseline.md,method.md,targets.md}
```

**禁止**：不改 P001 的 `r2Bench` 定义（需要参数/property 可在 P142 文档说明；如必须改 build，停工报告）；不引入 JMH/额外依赖；不改业务实现/测试断言；不把 benchmark 结果写进玩家数据；不测团队/服务端；不编造数据。

## 4. 基准场景（写死）

| 场景 | 输入 | 指标 |
|---|---|---|
| B1 PTFE 规划 | 目标 1000 mB/等价物品；含替代/回收/概率/流体 | 节点数、耗时 p50/p95、计划阶段、预算状态 |
| B2 替代料/循环 | 多替代槽 + 循环边 + 不可做路线 | 分配正确性、回溯次数、耗时 |
| B3 预算耗尽 | 极小/大图；maxNodes/时间 | 是否返回 BUDGET_EXHAUSTED、是否误报缺料、取消响应 |
| B4 搜索索引 | 10k 物品/中英/拼音/首字母/流体/机器混合查询 | 95% 查询耗时、命中/排序稳定性 |
| B5 蓝图变换/差异 | 10k~50k 格蓝图；旋转/镜像/阵列；现场差异 | p50/p95、内存峰值/分块、材料表 |
| B6 布线路由 | 100×100×20 网格；多端点/障碍/复用旧线/交叉 | p50/p95、节点数、是否超预算/可取消 |
| B7 UI 布局/命中 | 任务 500/队列 100/仓库 10k/合成树大图 | 布局/命中 p95、帧预算/分页 |
| B8 长任务/取消 | 大规划/大投影中途取消 | 取消响应 tick/耗时；不残留结果 |

- 固定：seed、输入文件、JVM 参数（`-Xms/-Xmx` 至少记录）、JDK 版本、CPU/OS、冷/热；每个场景 warmup ≥3 轮、measure ≥10 轮（小场景可更多）；报告原始样本与 p50/p95/max，不只报平均。
- 计时用 `System.nanoTime`；内存用粗粒度 `Runtime`/`-Xmx` 观察；不得用墙钟做正确性判断。
- 每个场景同时断言逻辑正确性（计划可执行/不可误报/布线连接/布局不重叠）；错结果的速度无效。
- 游戏内测量：按 07 §4（固定实例/世界/输入；开关 RTS 对照；F3/API 采样；记录最慢帧/积压/内存/取消）；不把无头基准当游戏帧率。

## 5. 目标与门禁

- 目标（来自 07/初版；待测，不预填通过）：空闲 `<0.2 ms/tick`；正常生产 `<1 ms/tick`、95% `<2 ms`；搜索 95% `<50 ms`；配方切换当帧展开、普通订单预览 `<250 ms`；500 机器/1000 容器/10000 库存/50000 格投影。
- CI 硬门禁（宽松/确定性）：规划节点/深度/时间预算不超；预算耗尽不误报缺料；`BUDGET_EXHAUSTED` 可取消；搜索索引条目/排序稳定；投影分块/内存上限不爆；布线预算上限；测试不依赖墙钟。墙钟基准（`r2Bench`）只报告/趋势，不阻断每个 PR。
- 报告：`docs/r2/performance/baseline.md` 每次候选版本更新；记录“目标/实测/是否达成/差距/证据”；不达成写未达成与后续包；变更硬件/输入时标不可直接比较。
- 验收：P147 引用性能报告；P148 发布门禁只要求报告存在/门禁通过，不用不同机器硬比。

## 6. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 不同机器/冷热 | 报告环境；不可直接比较；结论标条件 |
| 2 | 只报平均 | 拒绝；必须 p50/p95/max/样本数 |
| 3 | 结果错但快 | 无效；正确性断言失败 |
| 4 | 预算耗尽 | 不误报缺料；不进入执行 |
| 5 | 取消 | 在预算检查点停止；无残留结果/无后台泄漏 |
| 6 | 大蓝图 50k | 分帧/分块；不 OOM；报告峰值 |
| 7 | 大搜索/索引 | 95% 目标或记录差距；不重复条目 |
| 8 | 布线无解 | 终止并报告；不无限搜索 |
| 9 | UI 大任务/队列 | 分页/虚拟滚动；不卡主线程（实机） |
| 10 | 新依赖/工具 | 拒绝；仅 JDK+现有测试；不改 P001 定义 |
| 11 | 数据/存档 | 不使用真实玩家数据；输入脱敏/合成 |
| 12 | 实机性能 | 单独报告；无头不冒充实机 |

## 7. 施工步骤与验证

1. 实现 `BenchmarkScenario/Result/Format` 与 B1–B8；输入 JSON 放 `src/rtsBench/resources`；主类支持 `--scenario`/`--out`（可选）。
2. 固定种子/输入/轮数；输出 CSV/Markdown；记录环境。
3. 写确定性预算测试（`rtsPureTest`）：节点上限、取消、误报缺料、分块/内存上限（宽松）。
4. 运行：
```powershell
.\gradlew.bat r2Bench --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.performance.*" --console=plain
```
5. 生成 `baseline.md`/`method.md`/`targets.md`；P147 游戏内测量另记。
6. 不修改 P001 定义；若缺少依赖/任务参数，停工报告。

## 8. GitHub / 红线

- 分支 `pkg/P142-benchmarks`；PR `[P142] 性能基准与预算回归`；标签 `r2` `wave-6` `priority-p2` `module-quality`；里程碑 `R2 W6`。
- 不引入 JMH/新依赖；不改业务/CI 规则/测试断言；不编造数据；不把墙钟当硬门禁；不测团队/服务端；不写玩家数据。回执：场景/环境/样本/结果、确定性门禁、未达成项、实机未做项。
