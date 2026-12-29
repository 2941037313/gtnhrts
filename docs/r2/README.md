# GTNH RTS 2.0 · 最终文档与交付索引

> **第一步追赶（rewrite-v2 catch-up step 1，2026-12-29）**：已落盘真实回执/工作台窗口/仓储检查取放/原版 3×3 计划下单/单活动顺序队列/最小恢复/UI 接线（代码提交 `2583a96c`）。无头门禁 `r2Check` 全绿（`rtsPureTest` 1435/0、`r2Test` 1749/0）；**实机 S01–S10 全部 NOT_RUN**，未打包/未安装，不宣称追平 0.2.8。详见 [progress/step1-catchup.md](progress/step1-catchup.md)、[acceptance/evidence/step1-catchup-2026-12-29/](acceptance/evidence/step1-catchup-2026-12-29/README.md) 与 [known-limits.md](known-limits.md) §0。以下 P151 状态仍为未发布/未实机，本步不改变发布结论。

> **交付状态（P151 收口）**：R2 源码与工程包已整合为 **144 个有效工程包 + 7 个延期候选**（P134–P140 不在有效交付内）；本包 P151 仅做文档收口，不改实现/测试/发布脚本。**当前仍为未发布/未实机验收状态：`VERSION=0.1.15.1`，`0.2.0.0` 未发布、未打包、未安装、未打标签。** P147 的 S01–S18 实机证据 **0/18 已通过（全部 NOT_RUN）**、10 条发布门禁 PENDING，发布建议 **NO-GO / 未验证**；P150 安全审计为 `DONE_WITH_CAVEAT`、存在未修/未接受 Medium/Low 残余，不是安全认证或发布批准。不得把本索引当作发布许可证。
- **P151 总控复核合入（2026-12-28）**：最终clean `pkg/P151-final-docs @ 5f9bc318`（基50973b39）→ 合入 `rewrite-v2 @253e4d8f`；8文档写集（README.md/DEVELOPMENT.md/UI_API_REFERENCE.md/docs/r2/README.md/known-limits.md/operations/player-guide.md/operations/migration-guide.md/acceptance/support-matrix.md）。总控fresh `r2Check --rerun-tasks --offline --no-daemon` BUILD SUCCESSFUL5m16s：**2951 PASSED/0 FAILED=纯1419+r2Test1532**（334纯/327 r2套件bad0；P147验收契约20在P151改docs后复跑全绿；P016/语言/源规则全绿）；未改实现/测试/脚本/CI/VERSION。最终有效工程包 **144/144**（延期候选仍7，不视为2.0能力）；**VERSION保持0.1.15.1、0.2.0.0未发布/未打包/未安装/未打标签；P147 S01–S18实机0/18 NOT_RUN、发布建议NO-GO/未验证**；各实现包DONE_WITH_CAVEAT/BLOCKED_MC_TEST_HARNESS/NEED_SHARED_CHANGE按各自handoff/known-limits保留，未实机能力不写支持。

## 从这里开始

| 读者 | 入口 | 内容 |
|---|---|---|
| 玩家/使用者 | [README.md](../../README.md) | R2 状态、安装入口、按键入口、模块、数据/回退、已知限制 |
| 操作手册 | [operations/player-guide.md](operations/player-guide.md)、[migration-guide.md](operations/migration-guide.md) | 玩家按键/数据导入/备份、迁移/回退步骤 |
| 运维/发布 | [install-uninstall-rollback.md](operations/install-uninstall-rollback.md)、[backup-and-restore.md](operations/backup-and-restore.md)、[release-checklist.md](operations/release-checklist.md) | P149 安装/卸载/备份/恢复/打包门禁（仅手册/静态自测，未真实演练） |
| 验收与支持 | [acceptance/README.md](acceptance/README.md)、[support-matrix.md](acceptance/support-matrix.md) | P147 场景/证据规则、四态支持矩阵；当前全部实机未验证/NO-GO |
| 安全 | [security/release-signoff.md](security/release-signoff.md)、[findings.md](security/findings.md)、[checklist.md](security/checklist.md) | P150 审计发现、残余风险、发布限制 |
| 发布说明 | [docs/releases/v0.2.0.0.md](../../docs/releases/v0.2.0.0.md) | 0.2.0.0 待发布说明（不是发布记录） |
| 已知限制 | [known-limits.md](known-limits.md) | 未实机/未支持/延期/隐私/性能/危险边界 |
| 开发者 | [DEVELOPMENT.md](../../DEVELOPMENT.md)、[UI_API_REFERENCE.md](../../UI_API_REFERENCE.md) | source set/构建测试/模块/数据/排障，R2 UI/AI 安全口径 |
| 设计与契约 | [00-执行摘要.md](00-执行摘要.md) 至 [10-风险与应对.md](10-风险与应对.md) | 产品目标、架构、工具链、契约、数据迁移、验收、基线、ADR、风险 |
| 工程包 | [packages/](packages/)、[index/packages.csv](index/packages.csv) | 144 份有效包施工/交接说明与机器索引 |
| 延期候选 | [index/deferred.csv](index/deferred.csv) | 仅 7 个延期候选（团队/服务端），不计入 144 有效包、2.0 能力、验收或发布门禁 |
| 契约 | [contracts/](contracts/) | C01–C10：任务/仓储/交互/规划/生产/建筑/UI/AI/数据/构建 |

## 当前真实状态（不得夸大）

- **包与代码**：P151 为最后的文档包；有效包说明 `docs/r2/packages/*.md` = 144，`index/packages.csv` = 144 行有效包，`index/deferred.csv` = 7 行延期候选（P134–P140）；不得删包说明/索引/契约/历史。多个实现包交接为 `DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE`：真实 MC 宿主/UI/网络/世界动作/外部 IO/性能等未实机；具体余缺以各包交接与 [known-limits.md](known-limits.md) 为准。
- **逻辑验证 vs 实机验收**：无头 `rtsPureTest`/`r2Test`/`test build` 通过只算逻辑 L 证据，**不替代 P147 实机 R**；支持矩阵当前全部“未验证”。没有 PASS_R 记录；不得把逻辑测试通过写成实机支持。
- **发布/版本**：P148 发布流水线、P149 打包安装脚本/文档已落盘但未经真实发布/打包/安装/回退演练；`VERSION` 保持 `0.1.15.1`，`docs/releases/v0.2.0.0.md` 明确“待发布/未打包”。P151 不改 `VERSION`/发布脚本/发布说明。
- **P150 安全**：原审计和后续 hardened 记录均保留；Medium/Low 残余、AI 真实接线/审批/取消、真实 JAR/发布尚未证明；不能写“绝对安全/已安全验收”。发布前须按 P147/P149/P150/P148 证据和授权流程关闭门禁。
- **模块与延期**：标准 automation/architect/ui 与可选 exploration/seed/crops/bees/research/quest/ai/devtools 默认关闭/缺模组降级为设计目标；实机可用性未验证。团队协作/服务端增强（D01–D07，P134–P140）**EXPLICITLY DEFERRED**：未获明确许可不做，不进入 2.0 能力、验收或发布门禁；不开放服务端网络/协议。
- **文档清理**：旧 v0.1 README/DEVELOPMENT/UI_API_REFERENCE 中旧入口、旧类、旧截图、旧 HTTP/无审批/默认开启等当前时态已移除或标历史；历史 `docs/releases/`、`LICENSE`、致谢、翻译与第三方许可保留。

## 施工与验证命令

```powershell
.\gradlew.bat rtsPureTest --console=plain
.\gradlew.bat r2Test --console=plain
.\gradlew.bat r2Check --offline --no-daemon --console=plain
.\gradlew.bat test build --no-daemon --console=plain
```

- `07-验收与发布.md` 的 `r2PureTest` 是文档笔误，真实任务名 `rtsPureTest`（见 `build.gradle.kts` 与 `acceptance/README.md`）。非 ASCII 路径使用纯 ASCII 镜像；不要把镜像/缓存提交进 worktree。
- 文档核对：`docs/r2/packages` 应有 144 个 `.md`；`index/deferred.csv` 仅 7 行 P134–P140；下表链接逐项存在；旧承诺关键词只允许出现在历史/延期/迁移说明。
- 实机验收：仅按 [acceptance/manual.md](acceptance/manual.md) 与 [scenarios.md](acceptance/scenarios.md) 在独立实例执行并回填证据，不伪造；当前 [acceptance/evidence/README.md](acceptance/evidence/README.md) 无真实证据。

## 文档一致性声明

本索引由 P151 更新；`P151` 仅写 8 个文档（README/DEVELOPMENT/UI_API_REFERENCE、known-limits、operations/player-guide、operations/migration-guide、acceptance/support-matrix、docs/r2/README），不改代码/测试/脚本/CI/VERSION/release.yml/package.ps1/验收证据/安全报告/发布说明。任何发布/`VERSION`/实机 GO 结论必须由对应 P147/P148/P149/P150 与总控授权另行给出，本页始终保持如实 NO-GO / 未验证直到证据齐备。
