# P115 · 设置、模块管理、配置与导出

| 字段 | 值 |
|---|---|
| 包 ID | P115 |
| 名称 | 设置、模块管理、配置与导出 |
| 模块 | UI / 默认 `ui` |
| 重要度 | P1 |
| 波次 / 并行组 | W5 / W5-F |
| 顺序 | 见 `03` |
| 前置包 | P008、P010、P028、P108 |
| 后继影响 | P147（S10/S15）、P148 |
| 写集 | `src/rtsUi/java/com/gtnhrts/rts/ui/page/settings/**`；`src/test/java/com/gtnhrts/rts/ui/page/settings/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/ui/page/settings/**`；lang `ui.settings.lang` |
| 完成后仓库状态 | 设置页可查看/修改非密钥配置；模块管理显示状态/启停/原因/数据保留提示；导出脱敏诊断；不直接写配置/数据文件 |

## 1. 目的与四层边界

**做什么**：提供设置页与模块管理：UI 主题/缩放/键位/动画偏好、功能模块启停（标准 + 可选）、模块状态/缺模组原因、重启提示、配置 schema 校验错误、诊断/脱敏导出、日志/数据目录入口、已知限制链接；只读 `ConfigService`/`ModuleRegistry`/诊断，发 `UiCommand`。

**不做什么**：不直接编辑 `config/gtnhrts-r2.cfg`/数据文件；不写密钥/显示密钥值；不实现模块注册/热切换（P008/P028）；不导出未脱敏数据；不自动重启/重载；不改业务模块；不显示团队/服务端为可用；不绕 Settings 之外写配置。

**以什么形式**：`SettingsPage` 视图模型 + 渲染（P106/P107）；`ModuleListView`、`ModuleDetailView`、`ConfigEditorModel`（校验/重启提示）、`DiagnosticsExportView`（脱敏预览/大小/确认）；命令：`rts.settings.set`、`rts.module.enable/disable`、`rts.diag.export`（由 P008/P028/P010 注册）；`UiResult.ok` 只受理。

**做到什么程度**：配置键按 P008 schema 分组/类型/范围/重启；未知/非法值拒绝并可读；密钥只显示“已配置/未配置”；模块启停需确认（有在途任务/未确认操作时提示先处理）；禁用后数据保留；缺模组 UNAVAILABLE 原因；导出脱敏预览/不含地址/token/种子/聊天/精确坐标；无 UI/设置不可用时核心仍正常。

## 2. 上下文与接口

- `C07`（Config/Module/Diagnostic/UI）、`C09`（数据/密钥/导出）、`C08`（AI 设置默认关/token/审批）、`09` ADR-11/12/15/16；`P008` 模块/配置、`P028` 健康/禁用、`P010` 诊断导出、`P108` 外壳、`P104/P106` UI。
- 视图：`SettingsPageState(tabs, sections, dirty, errors, restartRequired, exportPreview)`；`ConfigRow(key,label,type,value,secretConfigured,min,max,restartRequired,error)`；`ModuleRow(id,name,version,state,defaultEnabled,enabled,reason,hasInFlight,requires,optionalMods)`；`ExportRow(kind,selected,size,redactedFields)`。
- 命令：`settings.set`（key/value）、`module.enable/disable`（需确认/在途提示）、`diag.export`（mode/sections/preview/confirm）；由对应服务实现；UI 不直接写。
- 密钥：仅 `***`/“已配置”；设置页可“更换/清除”但需新值走 `SecretStore`，不回显旧值；token/API key 永不进日志/快照/导出。
- 模块：标准模块不可禁用（core/automation/architect/ui 中 required）；可选模块默认关；禁用时若有在途任务/未确认操作 → 提示先暂停/核对或拒绝；数据保留；重新启用后恢复核对。
- 导出：预览脱敏字段；大小上限；确认后写 `exports/`（脱敏）；失败保留原因；不自动上传；导出不含密钥/服务器地址/聊天/种子/精确坐标。
- 配置：schema 驱动；不硬编码键；修改后 `restartRequired` 标记；校验失败显示字段错误；不写文件；密钥字段仅 secret 输入。
- 模块状态：`ENABLED/DISABLED/UNAVAILABLE/FAILED`；原因/缺模组/版本；不可用时不可强行启用；核心状态仍显示。
- 已知限制/链接：指向 `docs/r2/known-limits.md`/支持矩阵（文档链接只展示，不联网）。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 配置非法/越界 | 字段错误；不提交；旧值保留 |
| 2 | 改密钥 | 只写 SecretStore；不回显旧值；日志/导出无 |
| 3 | 需要重启 | 显示提示；不自动重启/热切 |
| 4 | 可选项缺模组 | UNAVAILABLE + 原因；不可强行启用；核心正常 |
| 5 | 禁用在途模块 | 提示先暂停/核对/拒绝；不静默丢任务 |
| 6 | 标准模块尝试禁用 | 拒绝/不显示开关；核心不坏 |
| 7 | 导出未确认/过大 | 不导出/预览；大小上限；不自动上传 |
| 8 | 导出内容 | 无 token/key/地址/种子/聊天/精确坐标 |
| 9 | 模块禁用后 | 数据保留；重启用提示恢复核对 |
| 10 | 无 UI/设置页不可用 | 核心/命令仍可；不崩溃 |
| 11 | 团队/服务端项 | 不显示为可用；列延期/无 |
| 12 | 配置/模块命令失败 | 显示 code/messageKey；不伪报成功；不重试绕过 |

## 4. 验证与交付

- 纯测试：配置校验/密钥遮罩/模块启停提示/导出脱敏预览；用 fake Config/Module/Diag 服务，不依赖 MC。
- 实机（UI）：设置页切换/重启提示/模块启停/缺模组/导出；记录未实机项。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.page.settings.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.settings.*" --console=plain
```
- GitHub 交付：分支 `pkg/P115-ui-settings`；PR `[P115] 设置/模块管理/导出`；标签 `r2` `wave-5` `priority-p1` `module-ui`；不改 API/build/CI/旧 UI；不直接写配置/数据；不显示密钥；缺 API 写 BLOCKED。回执：命令/视图、脱敏证据、模块启停/重启、未实机项。
