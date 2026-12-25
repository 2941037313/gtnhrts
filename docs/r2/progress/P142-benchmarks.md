# P142 · 性能基准与预算回归 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `6d96a188`**（最终clean分支 `pkg/P142-benchmarks @ 7d13cec0`，基2f6750bb并merge主线a166b817/68245e74；提交 `30c2b989` feat/`cc71926c` test/`99e8df20`+`936c5e8d` docs/`047bb497`+`7d13cec0` merges；2026-12-25 22:33 总控复核合入；最新含P107/P041/P094等93包主线 fresh ASCII镜像实际 `compileRtsBenchJava compileRtsPureTestJava r2Check --no-daemon` BUILD SUCCESSFUL 1m38s，**1831 PASSED/0 FAILED** = 纯测试1076（既有1068+P142新增8：DeterministicBudgetTest4/PlanBudgetGuardTest4；250纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test755（既有，含P10712/P04114）；与年糕旧基1068+743+8=1819一致无回归（diff含P041/P107等后主线增项）。总控另实际运行 `r2Bench --offline --no-daemon --args=\"--out <temp>/p142-lead-bench --format json\"` BUILD SUCCESSFUL30s，独立生成 rts-bench.json/csv/md 三格式，JSON results=8、全部correctnessPassed=true，固定样本/环境/notes输出可解析，8场景均可运行。**diff相对其合并基线68245e74 20路径全新增仅§3写集**：`src/rtsBench/java/com/gtnhrts/rts/bench` 10源（package-info,RtsBenchmarkMain,BenchmarkScenario,BenchmarkResult,BenchmarkFormat,PlanningBench,SearchBench,BlueprintBench,WiringBench,UiLayoutBench）+ `src/rtsBench/resources/bench` 3固定JSON（planning/ptfe,blueprint/grid,wiring/grid）+ `src/rtsPureTest/.../performance` 2测试8 + `docs/r2/performance` 4（README/method/baseline/targets）+本交接；无P001 build改动（r2Bench源集P001冻结已存在）/业务/旧断言/CI/共享README/lang/他包/依赖（无JMH/Gson业务外新依赖，仅既有build bench Gson）。**总控接受如实范围caveat/不称目标达成**：①B7 UI布局/命中为HARNESS-ONLY合成几何（纯classpath无产品UI布局API），不冒称P104/P106/MC帧率/实际UI性能；②B2真实P061 RouteRanker/CostModel固定pin/recycle/infeasible5候选但backtracks=0仅未提供P057回溯/环solver计数，不是完整solver基准；③B3/B8真实P062 PlanBudgetGuard maxNodes32 NODES_EXHAUSTED/取消阈值8，非完整搜索/投影；④B5真实P080/P081 100×10×10=10000单阵列空site非50k/array>1/真实世界；⑤B6真实P097小走廊单AVOID/路径23，不是大障碍复用/无解；⑥B1真实P060 ProbabilityPlanPass合成PTFE形（200批/1000mB/3项anyOf/steam5000bp/chanced tar）非真实GT链，B4真实P076 SearchIndexBuilder 10k物品64流体64机器/32×10=320 samples但测试拼音注入非真实整合pack/授权full table；⑦**07性能目标七项（空闲/正常生产tick/订单预览/500机器1000容器10000库存50000投影）全未测/未达成**，B4 p95记录仅无头合成样本≠目标达成；CI硬门禁仅8确定性预算/哈希，无墙钟阈值；无MC/Forge/GPU/真实世界/线程/玩家数据/实机/打包；未用基准刷分，目标/局限写入docs/r2/performance；无独立reviewer仅总控复核。后续若要测50k真实UI/P057 solver/实机性能须另派扩展，不在本包冒称完成。
- 分支/worktree：`pkg/P142-benchmarks` @ `.agents/worktrees/P142-benchmarks`
- 基线：从总控指定最新 `rewrite-v2@2f6750bb`（代码 `59e2e3b1`，含 P130/P132 hardening 等）新建；后 merge 最新主线 `rewrite-v2@a166b817`（P041/P094 等）于 `047bb497`；最终 HEAD 见回执。
- 执行者：年糕（dsh-3）；按总控紧急改派完成最小完整可验收切片，工作至 22:20+。

## 写集（严格 §3，仅新增 19 文件 + 本交接）

- `src/rtsBench/java/com/gtnhrts/rts/bench/` **10 源文件**：`package-info, RtsBenchmarkMain, BenchmarkScenario, BenchmarkResult, BenchmarkFormat, PlanningBench, SearchBench, BlueprintBench, WiringBench, UiLayoutBench`。
- `src/rtsBench/resources/bench/` **3 固定输入 JSON**：`planning/ptfe.json`、`blueprint/grid.json`、`wiring/grid.json`（对应 §3 `planning/*.json,blueprint/*.json,wiring/*.json`）。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/performance/` **2 测试类 8 @Test**：`DeterministicBudgetTest` 4（节点截断/零时间/取消 sticky/policy+budget hash canonical）、`PlanBudgetGuardTest` 4（深度/重置/ stages/candidates/alternatives/零 nodes/已取消优先）。
- `docs/r2/performance/` **4 文档**：`README.md, method.md, baseline.md, targets.md`。
- 本交接 1 文件：`docs/r2/progress/P142-benchmarks.md`。
- **未修改** P001 `build.gradle.kts` / `r2Bench` 定义/API/业务实现/既有测试断言/CI gate/共享 README/其它 docs/语言资源/旧代码/他包；无新依赖/JMH/MC/Forge/Gson 新导入（bench 仅用 P001 已提供的 Gson 2.2.4 API 读取自身 JSON；纯测试只依赖既有 P062/P061 纯类）；未读真实世界/玩家数据/NBT/网络/玩家存档。

## 实现摘要

- `BenchmarkScenario` B1..B8 固定标识/标题/单位；`BenchmarkResult` 保存原始 ns 样本、nearest-rank p50/p95、min/max、warmup/measure、nodes/计数、粗内存差、正确性 true；构造强制 warmup≥3、measure≥10、样本非负且一致；错误结果抛 AssertionError 不产 PASS。`BenchmarkFormat` 输出 CSV/JSON/Markdown，自带环境（JVM/vendor/OS/arch/CPU/maxMemory/args）、原始样本、说明；JSON 修复为合法逗号数组并实测可 `ConvertFrom-Json`。`RtsBenchmarkMain` 读固定 JSON 校验三个 schema 取默认 3/10；CLI `--scenario B1,..`、`--format md|csv|json`、`--out <dir>`（同时写 `rts-bench.{md,json,csv}`）、`--warmup/--measure`（<3/<10 拒绝）；stdout 输出所选格式。不接 r2Check 作墙钟门禁。
- **B1 真实 P060 `ProbabilityPlanPass`**：合成 PTFE 形配方（200 批，输出 1000 mB PTFE 必得 + chance Tar 2500bp，3 项 anyOf 选 plastic-b，steam chance 5000bp，coal），断言 feasible/必得/chanced/consumed（实际 steam provision 202，按 P060 公式舍入）、PROBABILISTIC；真实纯实现、**非真实 GT 配方链/fuel/tool/recycle**。
- **B2 真实 P061 `RouteRanker/CostModel`**：固定 5 候选（pinned recycle、alternate、normal、recycle、infeasible），断言 pin/回收/材料排序、不可行排除；仅排序基准，**未接 P057 solver backtrack/循环搜索计数**（notes 写 backtracks=0 只是未提供）。
- **B3 真实 P062 `PlanBudgetGuard`**：maxNodes=32 固定零时钟，断言循环在 32 节点 NODES_EXHAUSTED、stages=0、无 shortage/partial（guard 层）；非完整搜索器。
- **B4 真实 P076 `SearchIndexBuilder/SearchIndex`**：10,000 物品 + 64 流体 + 64 机器，固定文本模板+注入测试拼音首字母（非完整授权拼音表），32 混合中英/数字/首字母查询×10 轮=320 样本；断言查询 key 唯一/首查询排序稳定/非 null；**合成记录非真实整合包数据**。
- **B5 真实 P080 `BlueprintTransformer` rotate(mask=1)+mirror + P081 `BlueprintDiffer`**：100×10×10=10,000 格固定蓝图，对 empty-air `WorldSiteView` diff，断言 transform valid、summary total>0；**仅单阵列/10k，不含 50k 格/array>1/真实世界/精确内存峰值**。
- **B6 真实 P097 `WireRoutingPlanner`**：100×100×20 loaded 固定场地，可走 3×3 y/z 走廊并在 (50,10,10) 单 AVOID，端点(40,10,10)->(60,10,10)，真实 route 通过、起点/终点/长度≤512/loadStates 全 UNVERIFIED，路径长度=23；**小走廊 fixture，不含旧线复用/大障碍/无解压力，router 内部节点未暴露，计数为 path length**。
- **B7 HARNESS-ONLY 合成 UI 布局/命中几何**：500 任务/100 队列/10k 库存/256 树节点，共 10,856 矩形+400 探测点自检；notes/README/method/targets 明示**无产品 UI 布局/命中 API 基准，不代表 P104/P106/MC 帧预算或滚动性能**。
- **B8 真实 P062 `PlanBudgetGuard` 取消**：cancel token 第 8 次检查后 CANCELLED，断言节点≤8/stages=0/快照冻结/无残留；无线程/真实 tick。

## 自验结果（均为本机 ASCII 镜像 `%TEMP%\gtnhrts-p087-ascii`，JDK25 工具链 / Gradle Java17 测试）

- 编译 `compileRtsBenchJava compileRtsPureTestJava --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL 42s**（修 4 处 API 名称后）。
- 定向 `rtsPureTest --tests "com.gtnhrts.rts.test.performance.*" --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL 33s，8/8 PASSED**（DeterministicBudget4 + PlanBudgetGuard4）。
- `r2Bench --offline --console=plain --no-watch-fs --args="--out build/p142-report --format json"`：**BUILD SUCCESSFUL 41s**；8/8 场景逻辑 PASS；JSON 实际解析成功（8 results，B4 samples=320）；CSV/JSON/Markdown 输出均生成；stdout 报告见运行日志。
- 基线自验 `r2Check --offline --console=plain --no-watch-fs`：BUILD SUCCESSFUL in 3m20s；纯 1076/1076 PASSED（250 套件 bad0，新增8；基线 1068）+ r2Test 716/716 PASSED（165 类）=总 1792/1792 PASSED；含 P016 ArchUnit/语言/源规则全绿。
- **merge 最新主线后最终 `r2Check --offline --console=plain --no-watch-fs`：BUILD SUCCESSFUL in 2m8s**；XML：纯 **1076/1076 PASSED**（250 套件 bad0）+ `r2Test` **743/743 PASSED**（170 类，含主线新增 P041/P094 等）=总 **1819/1819 PASSED**；P142 性能测试 4+4 全绿。`r2Bench` 结果/源码不受主线 merge 影响，未重写报告数字。
- 基线报告 `baseline.md` 记录一次实际 8 场景完整运行的环境/参数/统计/原始样本（B1 p50 658400ns/B4 p50 7919600ns p95 14534200ns/B5 p50 278005600ns 等，具体见报告）；两次运行数值随负载变化，未编造/未固定阈值。

## 明确未达成/未测（见 `docs/r2/performance/targets.md`）

- 无头/无 MC/Forge/GPU/客户端/服务端/真实 tick；07 目标中空闲<0.2ms/tick、正常<1ms 95%<2ms、配方切换/订单预览<250ms、500机器/1000容器/10000库存/50000格投影均**未达成或未测**；B4 合成搜索 p95=14.53ms 低于 50ms 仅是本次无头样本，**不宣布实机目标达成**。
- B2 非完整求解器回溯；B3/B8 guard 非实际 solver/projection；B5 无 50k/阵列；B6 无复用/复杂障碍；B7 仅合成几何；B1 非真实 GT 配方链；B4 非授权拼音/真实数据；内存仅 Runtime 粗差；JVM 未固定 `-Xms`，未做冷启动/多机对比。
- 无语言资源新增（§3 无 lang）；未打包、未实机、无独立 reviewer；待豆沙预复核/山楂终审。范围裁剪及 targets 未测是如实 caveat，不把无头报告冒充分帧率/生产性能；若总控要求 50k/实机/真实 P057 solver 压力另派或由 P147 补。

## 复现与后继

- 运行 `r2Bench` 默认 Markdown stdout；`--out` 写三格式；`r2Check` 只跑确定性门禁，wall-clock 仅趋势。
- P147 引用 `docs/r2/performance/baseline.md`/`method.md`/`targets.md`，在独立报告补固定实机实例证据；P148 只要求报告存在/确定性门禁通过，不硬比墙钟。
- P142 自有 8 确定性测试已纳入 r2Check；既有 P062/P061 行为未改；后续若接完整 P057 回溯、真实 P104/P106 UI 布局、50k 投影/复用布线可扩展本基准，保留现有 fixture 与报告。
