# P142 · 测量方法

## 固定输入与复现

- 资源文件（P142 写集）：`src/rtsBench/resources/bench/planning/ptfe.json`、`blueprint/grid.json`、`wiring/grid.json`。保存固定输入说明、种子/尺寸/轮数；`RtsBenchmarkMain` 读取并校验三个 schema，据此取默认 warmup=3、measure=10。工作负载几何在 `PlanningBench`/`BlueprintBench`/`WiringBench`/`SearchBench`/`UiLayoutBench` 中以同一文件记录的确切常量构造并在逻辑断言中校验；改资源参数必须同步修改并重新审阅。
- 不读真实世界、存档、玩家数据、NBT、网络或文件（除读取自身 classpath 资源与 `--out` 写报告）；B1 合成配方/候选由纯 API record 构造，B4 10,000 物品/128 辅助记录由固定文本模板生成，B5 10,000 格蓝图由坐标环生成，B6 场地/走廊/单障碍固定，B7 合成矩形几何固定。
- 固定 seed 记录在 JSON（B1 14201、B5 14205、B6 14206）；当前工作负载不依赖随机数，seed 为审计标签；未使用随机结果生成基准。
- 运行：`.\gradlew.bat r2Bench --offline --console=plain --no-watch-fs [--args="--scenario B1,... --warmup 3 --measure 10 --format md|csv|json --out build/p142-report"]`；任务/JDK17/独立 classpath 来自 P001 build，未改 build。`--warmup<3` 或 `--measure<10` 拒绝；`--format` 默认 Markdown。

## 计时、样本和统计

- 计时仅 `System.nanoTime()`；不使用墙钟判断正确性、不 `Thread.sleep`、不依赖环境固定阈值。每个场景先 warmup 3 轮（不计样本），再 measure 10 轮；B4 每轮运行 32 条混合查询，因此原始样本 n=320，其余 n=10。一次测量内断言逻辑结果错误就抛 `AssertionError`，不产生 PASS 报告。
- 原始样本逐条保存在 stdout/CSV/JSON/`baseline.md`；报告 min、nearest-rank p50/p95、max 和样本数，不只用平均值。百分位实现：排序后 `ceil(p/100*n)` 的 1-based 样本；p50/p95 不是插值。
- 内存只报告每场景运行前后的 `Runtime.totalMemory()-freeMemory()` 粗粒度差值与 `maxMemory` 环境，非精确峰值；未固定额外 JVM `-Xms/-Xmx`，使用 Gradle Java17 工具链默认/上限。JVM 版本/供应商、OS/arch、CPU 数、参数和 warmup/measure 写入格式报告；冷热/负载/服务器其他进程可能影响数字，跨机器/首次加载不可直接比较。
- 采样方法不将 `r2Bench` 接入 `r2Check`；错误工具有 `--rerun-tasks` 可全量重编，报告仍只供趋势。

## 各场景逻辑正确性断言与边界

| 场景 | 真实调用（代码） | 每轮逻辑断言 | 采用的指标与限制 |
|---|---|---|---|
| B1 | P060 `ProbabilityPlanPass.plan(input, selection)` / `ChanceProvisioning` | feasible=true、200 批 1000 mB PTFE 必得、Tar chanced=200、塑料 200/ steam provision 202/ coal 200、PROBABILISTIC；无随机模拟 | 3 输入槽合成配方，PTFE 形；非真实 GT 链/fuel/tool/recycle |
| B2 | P061 `RouteRanker.rank` + `CostModel` | pin 回收优先、非回收候选按 MATERIAL/RECIPE_ID 顺序、不可行过滤、输出 4 条固定序列、稳定 | 固定 5 候选；`backtracks=0` 只是未测占位说明，P057 求解回溯/环搜索未接入 |
| B3 | P062 `PlanBudgetGuard.beginNode` | maxNodes=32 精确耗尽、outcome=NODES_EXHAUSTED、nodes=32、stages=0；无缺料/无部分阶段（guard 层） | 固定零时钟/无 solver；不是完整搜索器时间预算或内存 |
| B4 | P076 `SearchIndexBuilder.build` + `SearchIndex.search` | 索引 ≥10000、每个查询结果 key 唯一、首查询跨轮排序稳定、非 null 结果 | 10k 物品+64 流体+64 机器；测试注入拼音首字母（非完整表）；查询级 320 样本 |
| B5 | P080 `BlueprintTransformer.transform` (rotate+mirror mask1) + P081 `BlueprintDiffer.diff` | transformed.valid、diff.summary.total>0；10,000 格固定坐标 | 100×10×10 单阵列；空场地；非 50k/阵列 count>1/真实世界内存峰值 |
| B6 | P097 `WireRoutingPlanner.route(WireCostModel.standard,catalog)` | route present、起点/终点/路径≤512、loadStates 全 UNVERIFIED、100×100×20 loaded 3×3 走廊/单 AVOID | 无旧线复用/交叉压力/无解基准；nodesVisited 未暴露，报告路径长度=23 |
| B7 | **仅 harness 合成布局几何**（非产品代码） | 10,856 个矩形、400 探测点自检、hits>0、无生产 API 声明 | **HARNESS-ONLY**；不能证明 P104/P106/MC 帧预算/命中/滚动性能 |
| B8 | P062 `PlanBudgetGuard` + cancel token | 阈值 8 次查询后 CANCELLED、快照冻结、节点≤8、stages=0、无残留；无线程 | 取消响应是协作检查点/纯逻辑，不是游戏 tick 延迟；非大投影/真实长任务 |

## CI 确定性预算门禁（硬门禁，不依赖墙钟）

`src/rtsPureTest/java/com/gtnhrts/rts/test/performance/`：

- `DeterministicBudgetTest`（4）：节点上限截断可重复；零时间预算不消费；取消 sticky 且不再计节点；P061 policy/budget hash canonical 稳定且对 budget 字段敏感。
- `PlanBudgetGuardTest`（4）：深度限制/重置冻结；stages/candidates/alternatives 上限不扣错误计数；零 nodes 直接 NODES_EXHAUSTED 非缺料/异常；已取消 token 优先且不消费。
- 这些测试不读取 `baseline.md` 数值、不调用 `System.nanoTime` 作断言阈值；只断言预算/取消/哈希等确定性不变量。全树 `r2Check` 仍包含既有 P016 ArchUnit/源规则与既有纯测试；未修改任何既有断言。

## 游戏内测量（未做）

按 P142 §4/§5，实机应由 P147 在固定 MC 实例/世界/输入、开关 RTS 对照、F3/采样记录最慢帧/积压/内存/取消，并在独立报告标明实例/模组/硬件/冷热。本轮**未启动 MC/未实机/未打包**；无头 B1–B8 不能当客户端帧率或服务端性能验收。未达成/未测项目在 `targets.md` 明列。
