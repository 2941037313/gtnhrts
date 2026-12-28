# GTNH RTS Commander (`gtnhrts`) — R2 工程状态与使用入口

> **先看状态**：本仓库是 GTNH 2.9.x / Minecraft 1.7.10 纯客户端模组的 **R2 工程候选**。`VERSION` 仍为 `0.1.15.1`，**`0.2.0.0` 尚未发布、未打包、未安装、未打标签**。P147 的 S01–S18 实机验收证据全部 `NOT_RUN`（0/18），发布建议仍是 **NO-GO / 未验证**；逻辑测试通过不等于实机通过。详见 [验收 README](docs/r2/acceptance/README.md)、[支持矩阵](docs/r2/acceptance/support-matrix.md)、[已知限制](docs/r2/known-limits.md) 与 [安全签核](docs/r2/security/release-signoff.md)。

## 运行环境

- GTNH 2.9.x（Minecraft 1.7.10 / Forge），纯客户端；不需要服务端组件。
- 构建/测试使用 JDK 17–26（Gradle 工具链以仓库配置为准）；运行游戏使用该实例既定 Java。
- 只有单 JAR：`gtnhrts`（`mcmod.info` 仅保留 `gtnhrts` 条目，P146 已清理旧入口/旧 rtsbuilding 条目）。旧 `0.1.x` 入口、类、配置与说明已归档，仅见 git 历史与历史发布说明；不再作为当前行为承诺。

## 安装、更新与回退（操作手册，非已演练记录）

本仓库**不会自动下载、自动更新或自动替换 JAR**，当前也**未执行真实打包/安装/回退**：

- 正式候选须先通过 P148 发布门禁与 P149 打包校验；当前 `VERSION=0.1.15.1` 不是 `0.2.0.0` 发布候选。
- 仅当用户明确要求安装时，按 [安装、卸载与回退](docs/r2/operations/install-uninstall-rollback.md) 在已确认的 GTNH 实例手动操作：停游戏、让游戏进程自然退出、备份旧 JAR、校验 SHA-256、只保留一个启用的 `gtnhrts` JAR。脚本不杀进程、不改启动器。
- 卸载只移出本模组 JAR，保留 `config/gtnhrts/**`、`config/gtnhrts/r2/**`、蓝图与存档；不得自动清理数据或密钥。
- 数据备份/恢复见 [数据备份与恢复](docs/r2/operations/backup-and-restore.md)，玩家操作见 [玩家指南](docs/r2/operations/player-guide.md)。回退使用上一版 JAR + 对应数据备份，不把新数据强行降级给旧版读写。
- 旧数据只读导入，不覆盖源文件；操作与安全边界见 [迁移指南](docs/r2/operations/migration-guide.md)。坏数据保留原件，不确定时不要覆盖或删除。

## 游戏入口与模块

- `B`：指挥台；`G`：俯视建造视图；`P`：暂停/继续；`Shift+P`：急停；`/rts2 status`、`/rts2 stop` 提供无 UI 兜底。文本输入框/IME 聚焦时按键与字符属于输入，不应触发全局快捷键（真实实机/IME 行为未验收）。
- 标准模块：automation（生产/任务/队列）、architect（蓝图/结构/投影/布线/施工）、ui（UI 运行时/页面/覆盖层）。
- 可选模块（默认关闭、缺前置模组显示 `UNAVAILABLE`、禁用不删数据）：exploration、seed、crops、bees、research、quest、ai、devtools。实际可用性以模块探测与支持矩阵为准，未实机验证。
- 团队协作/服务端增强（D01–D07）为 **EXPLICITLY DEFERRED**，不是 2.0 可选能力；不开放 P2P/服务端网络，不提供服务端安装。

## AI 与安全边界

- R2 AI 默认关闭（`enabled=false`），仅本机 loopback；启用后需要 token，工具动作走显式审批与取消；仅取消未发送动作，不重放未确认动作。
- 旧 v0.1 `RtsUiApi.ai()` / 本地 HTTP 25575 是旧接口说明，已不再作为当前 API；见 [UI API 参考（R2 重定向）](UI_API_REFERENCE.md) 与 [C08 安全契约](docs/r2/contracts/C08-AI、HTTP与扩展模块安全契约.md)、[P150 安全签核](docs/r2/security/release-signoff.md)。
- 不宣称“绝对安全”，不把未启用/未接线的 AI 组件当作已集成能力；不要提交 token/密钥/玩家数据。

## 构建与验证（只读说明）

```powershell
.\gradlew.bat rtsPureTest --console=plain
.\gradlew.bat r2Test --console=plain
.\gradlew.bat r2Check --offline --no-daemon --console=plain
```

开发者架构、source set、模块开发、测试分层、数据/诊断/排障与 PR 流程见 [DEVELOPMENT.md](DEVELOPMENT.md)。非 ASCII 路径的环境请先按 [开发指南](DEVELOPMENT.md) 使用纯 ASCII 镜像；不要将 Gradle 缓存或完整源码镜像提交到 git worktree。

## 数据、迁移与诊断

- R2 新数据根：`config/gtnhrts/r2/`；旧配置/旧数据源只读，不在导入中修改源；失败保留原件与现场。
- 新数据按 C09 DataStore 信封/校验/备份策略处理；损坏按真实 `load`/隔离语义，不把坏文件当空数据覆盖。
- 诊断/脱敏/隐私边界见 [已知限制](docs/r2/known-limits.md) 与 [C09](docs/r2/contracts/C09-数据、作用域与迁移契约.md)；不向日志输出原始 NBT、异常栈或密钥。

## 已知限制摘要

支持矩阵目前全部为“未验证”（逻辑/无头测试通过只算 L，不是 R 实机证据）。真实 MC 宿主/UI 网络/世界交互、AE2/LP、外部 IO、部分可选模组、安装/回退实机等均存在 `BLOCKED_MC_TEST_HARNESS` 或 `NEED_SHARED_CHANGE` 的包级 caveat。完整清单、证据口径与禁止过度承诺见 [docs/r2/known-limits.md](docs/r2/known-limits.md) 与 [docs/r2/acceptance/support-matrix.md](docs/r2/acceptance/support-matrix.md)。本 README 不构成发布批准。

## 仓库与文档索引

- R2 总索引：[docs/r2/README.md](docs/r2/README.md)
- 验收手册/支持矩阵：[docs/r2/acceptance/README.md](docs/r2/acceptance/README.md)、[docs/r2/acceptance/support-matrix.md](docs/r2/acceptance/support-matrix.md)
- 发布与安全：[docs/releases/v0.2.0.0.md](docs/releases/v0.2.0.0.md)（待发布）、[docs/r2/security/release-signoff.md](docs/r2/security/release-signoff.md)
- 操作手册：[docs/r2/operations/](docs/r2/operations/)
- 契约与工程包：[docs/r2/contracts/](docs/r2/contracts/)、[docs/r2/packages/](docs/r2/packages/)

## 历史版本

- v0.1.x 的公开发布说明保留在 [docs/releases/](docs/releases/)；旧 v0.1 产品特性/入口/AI API 仅作历史参考，**不是 R2 当前承诺**。R2 首个目标版本四段号为 `0.2.0.0`，但截至 P151 仍未发布。

## 许可与致谢

项目采用 **GNU Lesser General Public License v3.0 (LGPL-3.0)**，详见 [LICENSE](LICENSE)。保留 Hcrab / JerryLunar 的 RTSbuilding 设计来源致谢（LGPL-3.0）、GTNH 社区、翻译与依赖第三方许可；历史文档与致谢不删除。
