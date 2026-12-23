# P129 · 任务书检测、提交、复选框与任务

| 字段 | 值 |
|---|---|
| 包 ID | P129 |
| 名称 | 任务书检测、提交、复选框与任务 |
| 模块 | 可选 `quest` |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-E |
| 顺序 | 见 `03` |
| 前置包 | P004、P029、P043、P046 |
| 后继影响 | P133（UI/AI 可选）、P147 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/quest/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/quest/**`；`src/test/java/com/gtnhrts/rts/addons/quest/**`；lang `quest.lang` |
| 完成后仓库状态 | `quest` 默认关；BetterQuesting 可选；可查询章节/任务、检测状态、材料提交（先预览消耗）、复选框；检测/提交分离；不自动领取未确认奖励；缺模组 UNAVAILABLE |

## 1. 目的与四层边界

**做什么**：读取 BetterQuesting 的章节/任务/检测状态/需求/奖励/复选框；给 AI/UI 提供状态查询；玩家明确要求提交材料时先显示将消耗什么、从哪取、剩余多少，确认后通过统一任务/仓储/交互提交；提交后读回任务状态/复选框；把检测与提交分开，避免“查询即扣料”。

**不做什么**：不自动提交/领取奖励；不绕过 BetterQuesting 规则直接写进度；不改任务书数据文件；不把检测成功当提交成功；不自动选择奖励（需玩家确认）；不测团队/服务端；不读服务器私有数据；不依赖 AI 才能用。

**以什么形式**：`QuestModel/QuestTask/QuestCheck/QuestRequirement/QuestReward/QuestSubmission`；`QuestService`（查询/检测/提交计划/执行）通过 `StorageService`/`InteractionPort`/`TaskService`；MC 适配反射/compileOnly BQ；`QuestUi`（P114 贡献页）；`QuestCommands`。提交走 `TaskDriver` 或明确命令；不直接调 BQ 内部写接口（仅当公开 API 可验证/回读；否则界面操作+回读）。

**做到什么程度**：查询/检测只读；提交前预览（物品/数量/来源/消耗/剩余/不可逆提示）；确认后执行；每步回执/读回任务状态；部分提交/失败/取消不重放；复选框读取/切换按 BQ 规则；缺 BQ 模块 UNAVAILABLE；数据保留；检测与提交的差异有测试。

## 2. 上下文与接口

- `02` §11、`C01`（任务/指令）、`C02`（资源/预留）、`C03`（交互）、`C07`（UI/诊断）、`C09`（数据）；`P043` 取料/存仓、`P046` 交互、`P029` 快照、`P010` 诊断、`P114` 页面。
- 类型（`api.quest` 或本包）：`QuestBookView(chapters, tasks)`、`QuestTaskView(id, title, state, checks, requirements, rewards, checkbox)`、`QuestCheckView(type, done, detail)`、`QuestRequirement(item/fluid, count)`、`QuestReward`、`QuestSubmissionPlan(items, sources, remaining, irreversible)`、`QuestSubmissionReceipt`。
- 读取：BQ 公开 API/界面只读；反射失败/版本不符 → `UNSUPPORTED/UNAVAILABLE`；不读未同步数据；不猜任务进度。
- 提交：优先 BQ 公开 API/正常界面；若只能界面，走 `InteractionPort`；不直接写 `QuestDatabase`/NBT。先 `planSubmission`（只读）→ 玩家确认 → 执行；每步收据；读回任务/复选框。
- 奖励：列出；不自动选择/领取；领取需玩家明确命令并确认；不把奖励计入库存直到实际到账。
- 复选框：读状态/按规则切换/读回；批量切换需确认；不把点击当成功。
- 检测：`detect` 只读，区分“需要提交/已满足/不可检测”；不消耗材料；检测失败不当作完成。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 查询/检测 | 只读；不扣料；状态与界面一致 |
| 2 | 提交未确认 | 不执行；显示将消耗/来源/剩余 |
| 3 | 材料不足 | 报缺；不部分提交后无法回退（先计划） |
| 4 | 部分提交/界面拒绝 | 收据部分/失败；读回；不重放；剩余处理 |
| 5 | 任务完成但奖励未领 | 不自动领；提示；库存不加 |
| 6 | 奖励领取失败 | 不记成功；报告；不重试盲目 |
| 7 | 复选框点击未变 | 不当作成功；读回/诊断 |
| 8 | 缺 BetterQuesting/版本不符 | UNAVAILABLE/UNSUPPORTED；核心正常；数据保留 |
| 9 | 提交中途关闭 UI/玩家接管 | 停；保留收据；不抢 |
| 10 | 重登/崩溃 | 不重放提交；先读任务状态/背包；未确认不记成功 |
| 11 | 同名/多任务依赖 | 按任务 ID 唯一；不按标题猜 |
| 12 | 自动/AI 调用 | 只能经审批/`QuestService`；检测只读；提交需确认；AI 不绕过 |

## 4. 验证与交付

- 纯测试：查询/检测/提交计划/消耗预览/缺料/部分/复选框/奖励不自动；不依赖 MC。
- MC 测试：BQ 反射/界面适配（有 BQ 时；缺则 UNAVAILABLE）；fake 任务/仓储；实机：查询/检测/提交/复选框/奖励；记录 BQ 版本；未实机不宣称。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.quest.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.quest.*" --console=plain
```
- GitHub 交付：分支 `pkg/P129-quest`；PR `[P129] 任务书检测/提交/复选框`；标签 `r2` `wave-6` `priority-p2` `module-addons`；不改 API/build/CI/旧代码；不写团队/服务端；不自动提交/领奖；缺 API 写 BLOCKED。回执：检测/提交分离证据、预览消耗、测试、未实机项、BQ 版本。
