# R2 施工进度总览

> 更新：2026-12-24（Asia/Hong_Kong）。本目录是施工期进度记录，不属于规划交付物；每个已开工工程包对应一份 `Pxxx-<slug>.md` 交接文件。

## 当前状态

- 集成分支：`rewrite-v2`（不合并 `main`）。
- 已完成并合入：**P001**（构建与源集骨架；包提交 `0ba18f0`/`e506352`，合入提交 `7cb04f0`）、**P002**（API 核心；包提交 `98bceaf`/`d5b5b98`，合入提交 `e74fd6a`）、**P003**（API 世界、交互与寻路；执行者桃酥，包提交 `dbc1bc6`/`1e61785`，合入提交 `bf16505`）、**P012**（时钟、执行器、预算与取消；执行者山楂，包提交 `7516f79`/`0e190fa`/`72474b8`，合入提交 `59697d2`）。
- 进行中：队友已从最新 `rewrite-v2`（`bf16505`）认领 **P004**（API 资源、仓储与预留）与 **P019**（玩家控制），各自在独立分支/worktree 施工，进度以各自交接文件为准。
- 剩余有效包：140（144 − 已合入 4）；延期候选 7（`index/deferred.csv`，未获明确许可不做）。
- 远端：**已推送** `rewrite-v2` 到 `origin`（2026-12-24 16:28，非 force 快进；首次成功推送 `8a99c0e..b7305a8`，含 P001/P002/P003/P012 及进度文档；之后仅追加进度文档提交）。`main` 未触碰（不合并主链）。环境备注：`gh` 未登录、HTTPS 的 schannel 无凭据；Git 推送通过 `GIT_SSH=C:\Windows\System32\OpenSSH\ssh.exe` 使用本机 SSH key 可用（Windows OpenSSH 不自带 `sh`，勿设置成 Git 自带 sh 路径）。

## 工程包交接索引

| 包 | 标题 | 状态 | 分支/合并 | 交接文件 |
|---|---|---|---|---|
| P001 | 构建与源集骨架 | DONE · 已合入 rewrite-v2 @ `7cb04f0` | `pkg/P001-build-scaffold` | [P001-build-scaffold.md](P001-build-scaffold.md) |
| P002 | API 核心：任务、指令、控制与命令 | DONE · 已合入 rewrite-v2 @ `e74fd6a` | `pkg/P002-api-core` | [P002-api-core.md](P002-api-core.md) |
| P003 | API 世界、交互与寻路 | DONE · 已合入 rewrite-v2 @ `bf16505`（桃酥） | `pkg/P003-api-world-interaction` | [P003-api-world-interaction.md](P003-api-world-interaction.md) |
| P012 | 时钟、执行器、预算与取消 | DONE · 已合入 rewrite-v2 @ `59697d2` | `pkg/P012-runtime-clock` | [P012-runtime-clock.md](P012-runtime-clock.md) |

> 其余包尚未开工，不预填进度；开工时先建本包交接文件，随后在每次有意义的状态变化（开始、测试、阻塞、提交、合入）时更新。

## 每包交接文件模板

```markdown
# Pxxx · 标题 — 交接

- 状态：IN_PROGRESS / BLOCKED / DONE_PENDING_MERGE / MERGED
- 分支 / worktree：
- 最后更新：
- 前置与当前依赖是否已合入：

## 已完成
## 验证证据（命令 + 结果）
## 偏离与回执
## 未完成 / 下一步
```

## 环境要点（后续包直接复用）

- 源码、提交只在 `F:\ai项目\deepseekharness\gtnhrts工程\.agents\worktrees\rewrite-v2`；主工作区与 `main` 不动。
- Gradle 工具链：daemon JDK 25；编译/测试工具链 JDK 17。GTNHGradle 2.0.26 的 JavaCompile 任务要求 Azul Zulu 17，已由 Gradle 缓存到 `.gradle-user-home/jdks`（17.0.21.1）。
- Windows 中文路径问题：在纯 ASCII 构建镜像（TEMP 下）运行 Gradle；只同步 `src/`、`build.gradle.kts` 等源文件，提交仍回到 worktree。不要用带 `build` 目录名的 robocopy `/XD`，会误排 `com/gtnhrts/building/topdown/common/build` 源码包。
- Git 远端不可达原因与绕行见 P001 交接；不要因此改远端配置或推主链。
