# P142 · 性能基准基线报告（无头实测）

- 运行时间：2026-12-25 22:14 +08:00；分支 `pkg/P142-benchmarks` 基于 `rewrite-v2@2f6750bb`（代码 `59e2e3b1`）。
- 运行命令：`.\gradlew.bat r2Bench --offline --console=plain --no-watch-fs --args="--out build/p142-report --format json"`；输出含 `rts-bench.csv`/`rts-bench.json`/`rts-bench.md`。
- 环境（原始记录）：`jvm=17.0.21.1/Azul Systems, Inc.;os=Windows 11/amd64;processors=8;maxMemoryBytes=8568963072;args=--out build/p142-report --format json;timer=System.nanoTime;samples=wall-clock/informational-only`。
- 结果边界：**仅无头合成纯模块基准，不含 Minecraft/Forge 客户端、世界、真实配方/玩家数据或实机帧率**；墙钟随宿主机负载/冷热变化，**只报告/趋势，不是每题 PR 硬门禁**。未达成/未测目标见 `targets.md`。
- 参数：每个场景 warmup=3 轮、measure=10 轮（B4 每轮 32 个查询，共 320 个查询样本）；百分位为 nearest-rank p50/p95；原始样本为每轮/每查询 `System.nanoTime` 纳秒差；全量实测逻辑正确性断言通过。

## 汇总

| 场景 | warmup | 样本数 | min ns | p50 ns | p95 ns | max ns | 计数/路径/节点 | 逻辑 | 粗粒度内存差 byte |
|---|---:|---:|---:|---:|---:|---:|---:|---|---:|
| B1 PTFE planning / alternatives / probability / fluid | 3 | 10 | 517300 | 658400 | 804600 | 804600 | 3 | PASS | 2523128 |
| B2 Cost ranking alternatives, recycle and infeasible routes | 3 | 10 | 80900 | 118300 | 128300 | 128300 | 5 | PASS | 507984 |
| B3 Planning budget exhaustion (nodes / time) | 3 | 10 | 32200 | 34000 | 84000 | 84000 | 32 | PASS | 504352 |
| B4 Search index and mixed queries (10k items + fluids/machines) | 3 | 320 | 3901200 | 7919600 | 14534200 | 20641400 | 320 | PASS | 63748912 |
| B5 Blueprint transform / array / site diff | 3 | 10 | 236684900 | 278005600 | 330043700 | 330043700 | 10000 | PASS | 195114480 |
| B6 Wiring route on 100x100x20 site with obstacle | 3 | 10 | 18456700 | 25114800 | 31829900 | 31829900 | 23 | PASS | 0 |
| B7 Synthetic UI layout and hit model (500 tasks / 100 queue / 10k stock) | 3 | 10 | 7440800 | 17594900 | 23092900 | 23092900 | 10856 | PASS | 6291184 |
| B8 Long task cooperative cancellation and frozen snapshot | 3 | 10 | 11800 | 14000 | 33100 | 33100 | 8 | PASS | 0 |

内存差是运行前后 `Runtime.totalMemory()-freeMemory()` 粗粒度差值（不是精确峰值，GC 可使其为 0 或偏小）；JVM 参数为 Gradle 工具链默认，未固定额外 `-Xms`；`-Xmx` 上限见环境 `maxMemoryBytes`。

## 每场景说明与未覆盖

- **B1**（PTFE planning / alternatives / probability / fluid；单次样本单位：ns/plan）：real ProbabilityPlanPass; 3-item anyOf selection=plastic-b, chance-bp steam, 200 batches, 1000mB PTFE; not actual GregTech recipe。
- **B2**（Cost ranking alternatives, recycle and infeasible routes；单次样本单位：ns/rank）：real P061 RouteRanker/CostModel; recycle+pin+infeasible fixed candidates; backtracks=0 (P057 solver instrumentation not available); no cycle search。
- **B3**（Planning budget exhaustion (nodes / time)；单次样本单位：ns/guard-run）：real P062 PlanBudgetGuard, maxNodes=32 with fixed zero clock; nodes exhausted with no shortage/partial stages; no solver attached。
- **B4**（Search index and mixed queries (10k items + fluids/machines)；单次样本单位：ns/query）：real P076 SearchIndexBuilder/SearchIndex; 10,000 items + 64 fluids + 64 machines; injected pinyin initials (not licensed full table); query-level samples=320; stable unique hit order。
- **B5**（Blueprint transform / array / site diff；单次样本单位：ns/workload）：real P080 BlueprintTransformer rotate+mirror and P081 BlueprintDiffer against empty-air site; 100x10x10=10,000 cells; single array only, 50k/array expansion not default; memory coarse。
- **B6**（Wiring route on 100x100x20 site with obstacle；单次样本单位：ns/route）：real P097 WireRoutingPlanner/WireCostModel; 100x100x20 loaded site, 3x3 y/z corridor with single AVOID at (50,10,10), endpoints (40,10,10)->(60,10,10); no old-wire reuse; router internal nodes not exposed, count=path length。
- **B7**（Synthetic UI layout and hit model (500 tasks / 100 queue / 10k stock)；单次样本单位：ns/layout）：HARNESS-ONLY synthetic layout/hit geometry: tasks=500 queue=100 stock=10,000 craftNodes=256; no P104/UI widget layout/hit implementation benchmarked, no viewport/frame or client FPS claim。
- **B8**（Long task cooperative cancellation and frozen snapshot；单次样本单位：ns/cancel-run）：real P062 PlanBudgetGuard cooperative cancel token threshold 8; no threads, residual stages or partial plan; cancellation response in token checks (not game ticks)。

## 原始样本（纳秒，按采集顺序；不是平均替代）

### B1（10 样本）
```text
804600,658400,683100,680300,651800,725300,676000,634700,517300,656200
```

### B2（10 样本）
```text
127100,128300,95300,80900,81000,118300,125200,115500,127000,124600
```

### B3（10 样本）
```text
84000,32200,34000,33600,50500,33900,35000,39400,44200,33900
```

### B4（320 样本）
```text
9512900,9185200,10781900,7705200,9351400,7613900,13215500,13871400,12669200,14422600,8399200,13724900,9720300,14433700,11912800,16073400,12882600,15893100,14661000,20641400,16048600,18179600,17022000,16144900,14921600,16061200,11337500,11957400,18478800,18906400,14450500,14659800,13162100,11020000,13558200,12036100,11373800,10505100,11333700,10329200,8802700,10339100,6256000,7595000,7554600,7761100,6146800,9605200,9227900,7542200,9124400,10181500,10620300,12910700,12258000,7194700,8430900,7712300,5170200,7261800,12864300,14010000,12211600,12867800,8236200,9665600,11409200,10434600,11794800,12262400,11070900,10836500,10246100,11404700,9352600,7856500,6801900,8148000,6726200,15468800,13778000,9291600,10538100,12136500,20367100,12866600,10596400,8429000,11445900,10116500,8733900,11649400,11935400,15124200,13932300,12152800,12126200,10476000,10950900,7392300,8444200,11102600,13530800,12826800,9518700,12337800,9983500,12216100,10799600,14534200,6126400,8288300,6481200,5531900,7981000,10192300,8585000,8643000,7925100,6447400,7116400,5733300,4095900,4404700,8081700,8381300,7934200,6795400,6513700,6621200,5124600,5064200,6030500,6694100,10532800,7745500,6294300,5898300,4780400,6321300,5896900,10308900,7377400,14463300,8679600,8576200,8188200,10423500,10692200,11405300,8392800,10276500,5599600,7239800,8003300,6911300,6495500,8048500,8316000,6174300,5280300,4280900,5736700,4963300,4852600,6437400,9022000,7604900,6899900,8642400,4249100,5196900,4913700,5176600,4573100,6928400,5416500,5653100,7822600,7637200,7326800,8309300,8022000,6519100,7124900,6039700,4774300,6447400,8134600,8402400,8509200,8223100,6843300,5634200,5026500,6743100,6416200,6585900,8691300,7601800,5765300,8310300,6343100,6312800,5526000,7629700,6408700,9263500,7821800,6899200,7607700,9881800,8591500,8798700,8003200,6427900,7445100,7321600,5288200,6406700,9003800,8464500,13495300,8912900,7502800,6670200,6682500,6074600,5008600,5789500,6859400,8412900,7919600,6907700,6884300,6787600,6343400,7628700,5596600,9624100,7575500,7496600,8225800,11207500,9368800,7202300,8854100,6848100,7710800,6370700,3901200,6742800,8481000,9817800,8125100,7711100,8089700,6441800,6196700,4788200,5390000,4029200,6705100,5477900,4710300,6524300,4371200,4618800,5103700,5412700,4202500,7114000,5369100,5319000,7442600,8571400,8285100,7687200,6564100,4973200,6575200,5911000,4166800,5471600,6817700,11670200,8873200,8195000,8096800,6525100,4915700,6496900,4154200,4273700,8059800,6613400,7573600,7229700,4996200,6444500,5664700,7316700,6209900,10044700,5582800,4741100,6183500,8961300,6569300,5584700,5392000,8486300,8440200,7991400,5265000,7245600,6615800,7920500,7386300,8021200
```

### B5（10 样本）
```text
236684900,278005600,276701900,268444900,322187500,268498400,297545900,297194800,329248300,330043700
```

### B6（10 样本）
```text
31829900,25114800,28053900,18456700,21621700,23736000,24165000,26532300,25220000,29984900
```

### B7（10 样本）
```text
22291900,23092900,7795500,22147900,15659300,17594900,18190500,18291000,7440800,7764200
```

### B8（10 样本）
```text
14500,13200,12200,11800,11900,26200,21200,30300,33100,14000
```

## 环境/冷热条件

- 固定输入/种子在 `src/rtsBench/resources/bench/{planning/ptfe.json,blueprint/grid.json,wiring/grid.json}`；几何/查询/合成键全部由测试夹具生成，不读取玩家世界/存档。
- 本次为 Gradle daemon 复用后的 JVM 运行；B4 先构建索引一次（不计入单查询样本），B5/B6 每轮复用预构建夹具，B7 仅测 harness 几何。不同宿主机/负载/首次加载/预热条件不可直接比较，仅同环境趋势参考。
- `rtsPureTest --tests "com.gtnhrts.rts.test.performance.*"` 的 8 个确定性断言/预算门禁另见 `method.md`，不读取这里的墙钟数值。


