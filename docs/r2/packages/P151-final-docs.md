# P151 · 文档、支持清单、迁移说明与最终清理

| 字段 | 值 |
|---|---|
| 包 ID | P151 |
| 名称 | 文档、支持清单、迁移说明与最终清理 |
| 模块 | 文档/质量 |
| 重要度 | P1 |
| 波次 / 并行组 | W7 / W7-E |
| 顺序 | 见 `03` |
| 前置包 | P146、P147、P149、P150 |
| 后继影响 | 发布/交付 |
| 写集 | `README.md`（更新 R2 安装/入口/已知限制）；`DEVELOPMENT.md`（R2 构建/测试/模块/数据/排障）；`docs/r2/acceptance/support-matrix.md`（或 P147 产出后引用）；`docs/r2/operations/`（补安装/迁移/回退/更新）；`docs/r2/known-limits.md`；不改实现/测试/发布脚本 |
| 完成后仓库状态 | 玩家与维护者文档一致；支持矩阵区分逻辑/实机/未验证；迁移/回退/禁用模块/数据路径/已知限制可查；旧计划/旧文档不误导；最终可交付 |

## 1. 目的与四层边界

**做什么**：把 R2 的安装、入口、模块、数据、迁移、回退、更新、已知限制、支持矩阵写清楚；清理/标注旧 README/DEVELOPMENT 中已失效的旧入口/旧类/旧配置说明；确保玩家不被“文档承诺但未验证”误导；对照 07/08/09 最终核对。

**不做什么**：不改实现/测试/发布脚本；不删历史文档/许可/致谢；不把未实机能力写成支持；不写团队/服务端作为 2.0 能力（只列延期 D01–D07）；不新增承诺；不改 `docs/releases/v0.2.0.0.md`（P148）；不替 P147 编造证据。

**以什么形式**：更新 `README.md`、`DEVELOPMENT.md`；新增 `docs/r2/known-limits.md`、`docs/r2/operations/player-guide.md`/`migration-guide.md`（或复用 P147/P149 文档并链接）；`support-matrix.md` 由 P147 证据生成/核对；`docs/r2/README.md` 索引更新；去掉旧入口/旧截图/旧命令的当前时态表述（保留历史章节并标注旧版）。

**做到什么程度**：新玩家按 README 能安装、启动、用 B/G/P、导入旧数据、启用模块、卸载/回退；开发者按 DEVELOPMENT 能构建/测试/加模块/排障；支持矩阵与 07/08 一致；已知限制完整；文档链接有效；旧 `README` 中“纯客户端/旧版本/旧入口”表述已更新或标注；无“未实机已支持”的虚假声明。

## 2. 上下文包

- `07`（验收/发布/支持矩阵）、`06`（数据/迁移/回退）、`08`（现状/缺口/未验证）、`09`（ADR）、`04`（构建/测试/协作）、`05`/`contracts`（契约/模块）、`P147` 验收证据、`P148`/`P149` 发布/安装文档、`P150` 安全结论。
- 现有 `README.md`、`DEVELOPMENT.md`、`UI_API_REFERENCE.md`（AI HTTP 接口，需更新为新端口/鉴权/审批）、`docs/releases/*`（历史保留）、`docs/r2/` 全部。
- 不读旧代码；以 02/09/08 为准。

## 3. 精确写集

```text
README.md（更新：R2 状态、安装/入口/模块/数据/迁移/回退/已知限制；历史版本说明保留）
DEVELOPMENT.md（更新：source set/构建/测试/模块开发/数据/缓存/诊断/排障/PR 流程；旧入口说明删除或标历史）
UI_API_REFERENCE.md（更新：AI HTTP 默认关/loopback/token/审批/取消/工具映射；或改为指向 C08）
docs/r2/known-limits.md
docs/r2/operations/player-guide.md
docs/r2/operations/migration-guide.md
docs/r2/acceptance/support-matrix.md（与 P147 对齐/引用）
docs/r2/README.md（索引/状态/计数/指向 acceptance/security）
```

**禁止**：不改实现/测试/脚本/CI；不删 `LICENSE`/致谢/历史 release notes；不把团队/服务端写进 2.0 能力；不删 `docs/r2/contracts`/`packages`/`index`；不宣称实机通过（引 P147 证据）；不写“绝对安全”；不隐藏已知限制。

## 4. 文档必须覆盖

### 玩家向
- 安装/卸载/回退：单 JAR、旧版移除、数据目录、备份、导入旧数据（命令/首次提示）、不自动下载/不自动更新。
- 入口：B 指挥台、G 俯视、P 暂停、Shift+P 急停、/rts2 status/stop；无 UI 时兜底；文本输入/IME 不误触。
- 功能/模块：标准 automation/architect/ui；可选 exploration/seed/crops/bees/research/quest/ai/devtools 默认关、如何启用/禁用/数据保留/缺模组 `UNAVAILABLE`；团队/服务端延期。
- AI：默认关、仅本机、token、审批/取消、30 旧工具兼容、外部 relay 已删除；密钥/日志隐私。
- 数据：新根 `config/gtnhrts/r2/`、旧源只读、导入报告/回退、作用域、不知道/损坏不覆盖。
- 已知限制（按支持矩阵）：未实机/未支持能力、MM 只读引导、概率/随机、LP 不撤单、AE2 空网络/权限、蓝图四读两写、结构限制、共享端口/共舱、性能目标、99 槽/大基地等。

### 开发者向
- 架构：单 JAR/多 source set/模块/纯模块边界；`@RtsModuleType` 发现；`RtsContext`；UI 后端；事件 sink 只 main。
- 新增模块/页面/命令/配置/语言片段/数据 codec/Mixin（仅 main）/工具适配；写集/契约/测试/PR。
- 命令：`rtsPureTest`/`r2Test`/`r2Check`/`build`/`r2Bench`/`package`；非 ASCII 路径；测试分层；实机手册。
- 数据/迁移/诊断/脱敏/性能；常见故障（任务卡住/窗口未知/缺料/模块 UNAVAILABLE/旧数据导入失败/找不到 UI）与处理。
- 支持矩阵与“逻辑/实机/未验证/不支持”的定义。
- 历史：旧版 0.1.x 已归档；旧入口/旧类/旧配置不再可用；迁移/回退说明。

### 验收/支持矩阵
- 每个领域/能力：状态（实机通过/逻辑通过/未验证/不支持/延期）、证据链接（P147）、已知限制/前置条件；不得用“基本/应该”等模糊词。
- 团队/服务端：EXPLICITLY DEFERRED（D01–D07），不写“可选安装”；写“未获明确许可不做”。

### 最终核对
- `docs/r2` 索引：所有 144 包有效链接、7 延期单列；契约/包/验收/安全链接有效。
- 旧 README 中的旧入口（F/G/P 旧冲突、旧 AI 默认开、旧功能列表）已更新或标历史；不误导新玩家。
- 许可/致谢/第三方（RTSbuilding/LGPL、GTNH、翻译）保留。
- 已知限制与 08/07/10 一致，无“文档承诺已实现”的残留。
- 发布说明 v0.2.0.0 与 README/迁移/回退一致。

## 5. 文档验收

```powershell
# 链接/文件核对（实现脚本或手工）
Get-ChildItem docs\r2\packages -Filter *.md | Measure-Object
# 确认 144 个有效包文档存在（P134-P140 不存在/在 deferred）
# grep 关键旧承诺/团队/服务端提法
Select-String -Path README.md,DEVELOPMENT.md,UI_API_REFERENCE.md -Pattern '默认开启|无审批|CORS \*|团队协作|服务端增强|rtsbuilding|BuildingModule'
# 人工检查：命中项均为历史/延期/迁移说明，不作为 2.0 能力
```
- `docs/r2/README.md` 索引链接逐项可点；延期候选只在 `index/deferred.csv`/03 §6/ADR-13/14 出现。
- 支持矩阵与 P147 证据状态一致；任何“实机通过”必须指向证据目录。
- 不运行代码/不实机；本包只文档。

## 6. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 文档仍写旧入口 B/G/P 冲突/旧 AI 默认开 | 更新；旧行为标历史 |
| 2 | 未实机能力写成支持 | 改为“未验证/待实机”；补限制 |
| 3 | 团队/服务端被写成 2.0 可选 | 改为 DEFERRED（D01–D07） |
| 4 | 旧数据导入步骤缺失 | 补 `migration-guide` + 链接 P143–P145/P147 |
| 5 | 回退步骤缺失/模糊 | 补 P149 命令/备份/恢复 |
| 6 | 支持矩阵与 P147 不一致 | 以 P147 证据为准；不抄旧声明 |
| 7 | 旧许可/致谢被删 | 恢复；历史保留 |
| 8 | 144 包索引断链 | 修链接/清单；不得删包文档 |
| 9 | AI 安全说明与 C08/P150 不一致 | 以 C08/P150 为准 |
| 10 | 安装说明要求自动改启动器 | 删除；仅显式安装/回退 |
| 11 | 文档写“绝对安全/永久兼容” | 改为范围/证据/限制 |
| 12 | 旧 `UI_API_REFERENCE` 端口/无鉴权 | 更新为新默认关/token/审批或标旧版 |

## 7. GitHub / 红线

- 分支 `pkg/P151-final-docs`；PR `[P151] 文档、支持清单与最终清理`；标签 `r2` `wave-7` `priority-p1` `module-quality`；里程碑 `R2 W7`。
- 不改实现/测试/脚本/CI；不伪造验收/实机；不删历史/许可/包文档；不把延期项写成能力；不写工期；不编造支持状态。回执：更新文档清单、链接核对、支持矩阵与 P147 对照、旧承诺残留（应为 0/仅历史）、未解决项。
