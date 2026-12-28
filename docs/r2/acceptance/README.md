# R2 验收（P147）— 端到端验收场景与实机测试手册（交接）

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · 验收框架/手册/无头契约回归已落盘 · 已合入本地 `rewrite-v2` @ `45ced1f2`**；S01–S18 实机全部 NOT_RUN（0/18），当前发布建议：**NO-GO / 未验证**。最终clean候选 `pkg/P147-acceptance @ 3b5b9cd2`（基61720d10）；提交3062f932 test/3b5b9cd2 docs；总控2026-12-28独立复核：首次整树因构建镜像未同步docs→Acceptance tests read docs失败11（环境非验收逻辑），同步docs/r2后定向acceptance 20/20绿；再fresh `r2Check --offline --no-daemon` BUILD SUCCESSFUL2m33s **2899 PASSED/0 FAILED=纯1407+r2Test1492**（331纯/313 r2套件bad0；P147 acceptance4类20全绿；P016/语言/源规则全绿）；14路径=6 docs/r2/acceptance/**（README/evidence/README/manual/scenarios/support-matrix/templates/result）+6 src/test/java/.../acceptance/**（4测试类+AcceptanceTestSupport）+3 src/test/resources/acceptance/{evidence-example,gates,scenarios}.psv；无实现/API/build/CI/07标准/VERSION/总览/他包改；handoff即acceptance/README.md，不新增progress文档。**caveat**：仅验收矩阵/人工实机手册/证据模板/门禁checklist/脱敏合成fixtures/无头契约测试（只测台账/证据规则）；全部S01–S18 R实机证据NOT_RUN/BLOCKED、未打包/未安装/未启动客户端/未执行真实验收；真实宿主/UI/世界/AE2/LP/性能/安装回退未验证，不得将L当R或据无头结果建议GO。**后续状态（2026-12-28 文档一致性更新）**：P144/P146/P148/P149/P150/P151 均已合入/落盘（见“当前结论”与“真实缺口”更新），但实机仍全部未执行、NO-GO/未验证保持。
- 分支 / worktree：`pkg/P147-acceptance` @ `.agents/worktrees/P147-acceptance`，基线 `rewrite-v2 @ 61720d10`（docs；代码 `e5635a03`）。
- 写集仅三处：`docs/r2/acceptance/**`、`src/test/java/com/gtnhrts/rts/acceptance/**`、`src/test/resources/acceptance/**`。本交接即 `docs/r2/acceptance/README.md`（在写集内；按总控裁决不额外创建 progress 文件）。不改实现/API/build/CI/`07-验收与发布.md`/VERSION/总览。
- 本轮只写验收文档、合成脱敏 fixtures 与无头契约回归；**未打包、未安装、未启动客户端、未做任何实机场景**。

## 当前结论（战情板）

- **当前没有 PASS_R 记录；18/18 场景的实机证据均为 NOT_RUN（0/18 已通过）**，支持矩阵所有实机列均为“未验证”。
- **发布建议：NO-GO / 未验证。** 10 条发布门禁均为 `PENDING`；不得把本框架落盘当成发布通过，也不得把无头测试/契约回归写成实机通过。
- 事实背景（**2026-12-28 后续一致性更新；P147 审计时点为历史快照**）：P144（`5a0ad19d`）、P146（`468df34e`）、P148（`48feb6d1`）、P149（`27564388`）、P150（`d5f8cfd3`）、P151（`253e4d8f`）均已合入 `rewrite-v2`，有效工程包 **144/144** 已合入、文档收口完成；不再存在“P144 未合/P146 未做/P148–P151 未完成”。已合入的 P073/P074/P075/P103/P111/P112/P116 等包交接仍为 `DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS`（真实宿主/UI 源/命令 handler 仍未接）。当前仍没有可执行的 `0.2.0.0` 发布候选（`VERSION=0.1.15.1`，未打包/未发布）与真实场景证据。**S01–S18 实机仍 0/18 NOT_RUN，10 门禁 PENDING，NO-GO/未验证不变。**
- 本包交付的是**验收框架与执行手册**：P144/P146 已合入，待真实宿主具备后，按 `manual.md` 在独立实例逐项执行并回收脱敏证据，再由总控/复核者更新 README 与 `support-matrix.md`。P147 不修业务；发现失败只记 FAIL/BLOCKED 并开修复包。

## 文件导航

| 文件 | 用途 |
|---|---|
| `README.md` | 本交接：状态、证据规则、发布门禁 checklist、范围声明 |
| `scenarios.md` | S01–S18 逐场景手册：前置/步骤/必须结果/失败判据/涉及包/L 回归点/实机必须点/证据路径 |
| `manual.md` | 实机执行手册：独立实例、备档、候选冻结、脱敏、证据包结构与判定 |
| `support-matrix.md` | 逻辑/实机/未验证/不支持四态支持矩阵（当前全为未验证） |
| `evidence/README.md` | 证据目录约定：尚无真实证据；禁止伪造 |
| `templates/result.md` | 每场景结果记录模板（必须填写才算证据） |

## 证据状态与发布判定

| 状态 | 含义 | 允许作为发布证据吗 |
|---|---|---|
| `PASS_L` | 只在候选提交上有逻辑证据（`rtsPureTest`/`r2Test`/`test build`/`r2Bench` 原始输出）；不含实机 | 否；只可写“逻辑测试通过” |
| `PASS_R` | 该场景的 `L` 通过 + 有该候选上的真实可复现实机证据（由 `result.md` 指向；S18 另需 M） | 仅在同场景所有必须结果均满足且复核通过时，作为 R |
| `FAIL` | 实机或逻辑不满足必须结果；必须挂 issue/修复包引用，保留现场 | 否；阻断发布 |
| `BLOCKED` | 受真实环境/缺模组/前置缺失等阻塞；必须写原因与补跑条件 | 否；阻断发布 |
| `NOT_RUN` | 尚未执行；必须写原因/补跑条件 | 否；阻断发布 |

- **L 不替代 R**：`r2PureTest`/`r2Test`/`minecraftTest`/`r2Bench` 即使跑绿也只算逻辑/基准证据，不能记为实机通过；`r2Test` 带 MC/Forge classpath 也不启动游戏，不打开真实窗口/容器/网络。
- **发布判定**：仅当 S01–S18 每一场景都同时满足 07 要求的 `L`、`R`（S18 还要 `M`），且下方 10 条门禁全部 `PASS`，才可建议 GO；任一必须项未达 `PASS_R` 或门禁有 FAIL/PENDING → `NO_GO`。当前全部 NOT_RUN/PENDING，故 NO-GO。
- 证据字段：候选提交 SHA、候选 JAR 名与 SHA-256、独立实例与模组版本表、存档副本标识、步骤、实际结果、截图/日志路径（脱敏）、执行者/日期、复核者；按 `templates/result.md`。无证据不得写通过。

## 标准无头命令

```powershell
.\gradlew.bat rtsPureTest --console=plain
.\gradlew.bat r2Test --console=plain
.\gradlew.bat test build --no-daemon --console=plain
.\gradlew.bat r2Bench --console=plain
```

> 注：`07-验收与发布.md` §6 示例里写的 `r2PureTest` 是笔误；本仓库实际 Gradle 任务名是 `rtsPureTest`（见 `build.gradle.kts`，纯测试任务 `tasks.register<Test>("rtsPureTest")`）。本手册所有可执行命令均使用真实任务名。

## 发布门禁 checklist（07 §6，10 条；当前均 PENDING）

| 门禁 | 检查项 | 当前状态 | 必须证据/负责 |
|---|---|---|---|
| G01 | 构建与边界 | PENDING | 候选提交 `rtsPureTest`/`r2Test`/构建全绿；ArchUnit/静态检查；P016/P001 |
| G02 | 旧路径清理 | PENDING | P146 回执、启动日志、JAR 清单 |
| G03 | 验收场景 | PENDING | S01–S18 全部达到 R（S18 含 M）、L；`docs/r2/acceptance/` 证据包、非作者复核 |
| G04 | 导入与回退 | PENDING | S11/S17 证据、源哈希不变、失败保留原件、旧 JAR 可读旧数据 |
| G05 | 性能 | PENDING | S16 通过；r2Bench 报告+游戏内 perf；例外须书面已知限制 |
| G06 | 安全与隐私 | PENDING | P150 审计关闭；AI 默认关/本机/token/CORS/审批/取消/脱敏；无外部 relay/上传 |
| G07 | 发布同源 | PENDING | 标签/VERSION/JAR 名/mcmod.info/说明同名；SHA256SUMS/latest.json 对实际 JAR；标签提交 CI 重跑 |
| G08 | 安装/卸载/回退演练 | PENDING | S18 在干净受支持实例通过；单版本；可回退且数据完整 |
| G09 | 文档与支持清单 | PENDING | README/DEVELOPMENT/支持矩阵/已知限制/迁移回退说明齐备；不把未实机写成已支持 |
| G10 | 范围 | PENDING | 纯客户端；无团队/服务端注册/数据；P016/P150 |

门禁状态只允许由具名证据改为 `PASS`/`FAIL`；`PENDING` 不是通过。证据路径与格式见 README 下部与 `evidence/README.md`。

## P147 自身的无头契约回归

`src/test/java/com/gtnhrts/rts/acceptance/`（由 `r2Test` 执行，包名 `com.gtnhrts.rts.acceptance.*`；只测 P147 验收契约/台账/证据规则，不重实现业务）：

- `AcceptanceMatrixTest`：fixture 与 07 的 S01–S18 名称/证据级别/标志/涉及包一致；`scenarios.md` 18 节含全部必备字段、路径与 NOT_RUN；10 门禁与 07/README 对齐；基线 NO-GO。
- `AcceptanceEvidencePolicyTest`：状态规则（PASS_L/PASS_R/FAIL/BLOCKED/NOT_RUN）、PASS_R 需 L+R+SHA+脱敏+执行者/日期/环境、S18 另需 M、FAIL 需 issue、GO 需 18/18 全 PASS_R 且 10 门禁 PASS、L 不能释放发布。
- `AcceptanceScopeRedactionTest`：延期项只出现在 README 的“明确不计入默认验收”段，不进场景/门禁/支持矩阵；fixtures 合成脱敏、无密钥/主机路径；支持矩阵保持未验证；实机手册含备份/SHA-256/脱敏/执行者/复核者。
- `AcceptanceCommandManifestTest`：文档命令对应真实 Gradle 任务；说明 07 的 `r2PureTest` 笔误；无头仅作 L、不替代 R。

合成 fixtures 位于 `src/test/resources/acceptance/`：`scenarios.psv`、`gates.psv`、`evidence-example.psv`（仅合成示例，不是实际验收记录，不指向真实证据文件）。

## 明确不计入默认验收（团队/服务端延期项）

以下延期项**不进入**任何 S 场景、测试矩阵、发布门禁或支持矩阵，也不得在 P147 写集/手册中作为验收项或预埋：

- D01：团队模型、邀请、身份与加密原语
- D02：P2P 安全传输与房间协议
- D03：协调器、占用、失效、失联与复核
- D04：团队共享工程、页面与状态
- D05：服务端握手、权限、协议与审计
- D06：服务端仓储、机器、流体与多方块只读
- D07：服务端 AE2 代工与团队协调

2.0 是纯客户端模组：可在普通服务器以原版能力使用，各客户端独立任务/预留，不跨客户端锁物、不设服务端模块/网络通道/权限/数据。此段仅作延期排除声明，不产生任何实现或验收要求。

## 真实缺口与后续动作（本包不修；P147 时点记录 + 2026-12-28 状态更新）

1. **前置合入/落盘状态已更新（P147 时点为：P144 未合/P146 未创建/P148–P151 未完成；该旧状态已过时）**：P144 `5a0ad19d`、P146 `468df34e`、P148 `48feb6d1`、P149 `27564388`、P150 `d5f8cfd3`、P151 `253e4d8f` 均已合入 `rewrite-v2`，有效工程包 **144/144**；P148/P149 已落盘但**未真实发布/打包/安装/回退**，`VERSION=0.1.15.1`、未发布/未打 `v0.2.0.0` tag，当前仍无 `0.2.0.0` 发布候选/真实场景证据（`NOT_RUN`/NO-GO 保持）。
2. P073/P074/P075/P103/P111/P112/P116 等已合入切片的真实宿主、P066–P078 装配、P009/C02 true binding、P108/P113/P104/P015 handler、NEI/IME/真实 Tannery 等未接；各包交接的 `NEED_SHARED_CHANGE` 未清 → 没有可执行的端到端真实场景。
3. 因此当前支持矩阵所有实机组合为“未验证”；P147 不伪造 PASS_R/截图/日志。P146 已合入；待真实宿主具备后，再按本手册逐场景采集；失败或阻塞记 FAIL/BLOCKED + issue，修复后只重跑受影响场景及全量无头并写候选版本，不复用旧证据。
4. P147 不修改实现/测试来掩盖失败，不改 07 标准，不删除失败记录，不把无头结果写成实机。
