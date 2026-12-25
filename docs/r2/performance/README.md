# P142 · 性能基准与预算回归（README）

本目录是 R2 性能测量与预算回归的入口，**不是实机性能宣称**。P142 只新增独立 `rtsBench` 源集与性能文档，不修改业务实现、API、build、测试断言或共享进度 README。

- [method.md](method.md)：固定输入/种子、预热与样本、p50/p95/max、原始样本、环境记录、各场景真实/合成边界、复现命令。
- [baseline.md](baseline.md)：本次基于 `rewrite-v2@2f6750bb`（代码 `59e2e3b1`）的 8 场景无头基线、环境、原始样本与每场景限制。
- [targets.md](targets.md)：07 性能目标逐项测量方法、当前证据、达成/未测/差距；未把无头数值写成已达成实机目标。

## 可复现命令

```powershell
.\gradlew.bat r2Bench --offline --console=plain --no-watch-fs
.\gradlew.bat r2Bench --offline --console=plain --no-watch-fs --args="--scenario B1,B4 --format csv"
.\gradlew.bat r2Bench --offline --console=plain --no-watch-fs --args="--out build/p142-report --format md"
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.performance.*" --offline --console=plain --no-watch-fs
.\gradlew.bat r2Check --offline --console=plain --no-watch-fs
```

`r2Bench` 是 P001 已定义的独立纯 classpath JavaExec（无 MC/Forge）；默认 stdout Markdown，`--format json|csv|md` 只选 stdout 格式，`--out <dir>` 同时写 `rts-bench.{md,json,csv}`。`--scenario` 支持 `B1`..`B8` 逗号列表；`--warmup`/`--measure` 可选但低于 3/10 拒绝。

## 证据等级（读报告先读）

| 标签 | 含义 |
|---|---|
| **真实纯模块** | 调用已合入的 P060/P061/P062/P076/P080/P081/P097 等真实代码与输入 |
| **合成输入** | 固定 JSON/夹具生成，不复用玩家世界、存档、账号或真实游戏资源 |
| **HARNESS-ONLY** | 仅基准自有几何/模型，不是业务实现或产品性能（B7） |
| **未实机** | 无 Minecraft 客户端/服务端/Forge/真实 tick/GPU/网络测量；不能当帧率或游戏内验收 |

## 已知范围裁剪（必须如实给 P147/发布门禁）

- B1 是 `ProbabilityPlanPass` 的 PTFE 形合成流体/替代/概率/批量子，真实实现；**不是 GregTech 真实 PTFE 配方链**。
- B2 是真实 P061 `RouteRanker/CostModel` 的 pin/回收/不可行候选排序；**P057 回溯次数/循环搜索计数未公开，当前不是求解器完整基准**。
- B3/B8 是真实 P062 `PlanBudgetGuard` 节点耗尽/取消；**不是完整 P057 搜索器或 P104 投影**；无后台线程可泄漏。
- B4 真实 P076 10k 物品 + 64 流体 + 64 机器索引，注入**测试用**拼音首字母映射（非完整授权拼音表）；查询含中英/首字母混合。
- B5 真实 P080 旋转+镜像与 P081 对空场地差异，固定 100×10×10=10,000 格；**默认不跑 50k 格、阵列 count>1、真实世界/保护/内存峰值**（仅粗粒度内存差）。
- B6 真实 P097 100×100×20 loaded 场地，但可走 3×3 y/z 走廊并在 (50,10,10) 单障碍，端点距离 20；**无旧线复用/大障碍地图/无解路由压力**，router 内部节点数未暴露（报告口径 path length）。
- **B7 是 HARNESS-ONLY 合成布局/命中几何**：500 任务/100 队列/10k 库存/256 合成树节点；当前基线无产品 UI 大列表布局/命中 API 可在纯 classpath 测量，故不能据此声称 UI 帧预算或 P104/P106 性能。
- CI 硬门禁只有确定性测试（节点/深度/候选/备选/时间零预算/取消/哈希/无部分 stages）；`r2Bench` 墙钟值**不参与** `r2Check` 通过/失败，不用于不同机器硬比较。

## 未做/后续

未测真实 MC 客户端/服务端、GPU、真实 tick、实际 GT 配方或真实 JEI/UI；未做 50k 格、长阵列、大障碍/复用布线、完整 P057 求解器计数、真实机器/容器/投影端到端、P147 验收证据。P142 的纯逻辑自验和整树结果以交接/最终回执为准；未改 API/build/CI/业务代码，未打包。
