# P149 · 打包、安装、卸载、备份与回退

| 字段 | 值 |
|---|---|
| 包 ID | P149 |
| 名称 | 打包、安装、卸载、备份与回退 |
| 模块 | 发布/质量 |
| 重要度 | P1 |
| 波次 / 并行组 | W7 / W7-D |
| 顺序 | 见 `03` |
| 前置包 | P146、P148 |
| 后继影响 | P151 |
| 写集 | `package.ps1`；`scripts/package-r2.ps1`；`scripts/install-r2.ps1`（可选，需显式许可才运行）；`docs/r2/operations/**`；`src/test`/脚本自测（不启动游戏） |
| 完成后仓库状态 | 版本系列可参数化；标准 JAR 可复现构建/校验；安装/卸载/备份/回退步骤可执行；旧版本与旧数据有安全回退路径；不在 CI 中安装/改启动器 |

## 1. 目的与四层边界

**做什么**：统一本地打包入口；修复 `package.ps1` 硬编码 `series=0.1.8`；读取 `VERSION`（或发布流程分配的版本）；调用 `reobfJar` 产出正式 JAR 并校验 `mcmod.info`/SHA-256；给出标准安装/卸载/备份/回退/旧版移除步骤；支持在用户明确要求时安装到 GTNH 实例并核对单一版本。

**不做什么**：不自动下载/更新/替换；不在 CI 改玩家目录；不自动删除旧存档/旧数据；不跳过版本规则（见 §4/AGENTS）；不做签名分发（不在 2.0 范围）；不打包旧/已删类；不给未通过 P147/CI 的构建打包；不碰服务端/团队。

**以什么形式**：`package.ps1`（保留倾向但不写死系列；参数 `-Series`/`-RtsPackageVersion` 由发布或本地覆盖；原子化构建/校验）；`scripts/package-r2.ps1` 可复制入口；`docs/r2/operations/install-uninstall-rollback.md`（步骤/命令/校验/回退）；安装脚本只做“用户明确调用”的复制/备份/哈希核对，不做静默行为。

**做到什么程度**：从干净工作树运行 `package.ps1` 产物路径唯一、版本正确、SHA 与校验一致；安装后实例中只有一个启用的 gtnhrts（旧 JAR 移出 mods 备份）；卸载只移除本插件 JAR，保留数据；回退恢复旧 JAR + 数据备份；旧版 `rtsbuilding`（旧 JAR 内）不再存在；`0.2.0.0` 首版可安装/卸载/回退演练（P147 S18）。

## 2. 上下文包

- `07` §5/§6/§7（发布/安装/回退）；`06`（数据备份）；`09` ADR-05/18；`AGENTS.md`（本机实例/打包/唯一版本/Java 进程等待/哈希核对）；`04` §5（Git/CI/不自行安装）。
- 现有 `package.ps1`、`VERSION`、`build\libs`、`docs/releases/v0.2.0.0.md`；P148 的发布/更新清单；P146 的清理后 JAR 内容。
- 安装目标（仅用户明确要求时）：客户端实例的 mods 目录（按启动器实际路径）（按 AGENTS.md 确认当前实例）；不得操作其它实例/启动器目录。

## 3. 精确写集

```text
package.ps1（修改：移除硬编码 0.1.8；参数化 series；校验 VERSION/tag/notes；只跑必要构建；输出唯一 JAR/SHA；不自动安装）
scripts/package-r2.ps1（新增：受控打包入口，调用 Gradle jar，校验 JAR 内容/manifest/mcmod.info/SHA）
scripts/install-r2.ps1（新增：显式调用；检查实例/Java 进程；备份旧 JAR；复制新 JAR；核对 SHA；不自动启用/不改存档）
scripts/verify-jar.ps1（新增：检查 JAR 内容无旧包/旧 mod 条目；版本匹配；SHA）
docs/r2/operations/install-uninstall-rollback.md
docs/r2/operations/backup-and-restore.md
docs/r2/operations/release-checklist.md
```

**禁止**：不改 `.github/workflows/release.yml`（P148）；不跳过 AGENTS 的版本递增规则（失败/未确认不递增；发布 tag 不写回）；不删除/修改玩家旧数据；不自动安装/下载；不改 modid/版本系列；不打包未清理旧类的 JAR；不碰服务端/团队；不向玩家主实例写入未确认文件。

## 4. 打包规格

- 版本来源：`VERSION`（四段）；发布时由 P148 固定为 `0.2.0.0` 并打 tag；**本地正式打包遵循 AGENTS.md**：`package.ps1` 用当前 `VERSION` 构建，成功后把第四段 +1 原子写回；发布/tag 构建用显式 `-NoVersionBump`/`-RtsPackageVersion`，不改标签版本；测试构建用 `git describe`/commit 标识，不写回 `VERSION`。`package.ps1` 必须读取当前 `VERSION` 并校验 `docs/releases/v<version>.md` 存在（正式打包）。
- `package.ps1` 调用 Gradle `reobfJar`（必要时 `clean` 视用户要求；不默认 clean 以避免无关耗时）；不运行测试（CI/P148 已跑）；构建后：
  1. 找唯一 `build/libs/gtnhrts-<version>.jar`；不得有多个候选；
  2. 校验 JAR 内 `mcmod.info` 的 modid/版本；无 `rtsbuilding` 条目（W7 后）；
  3. 校验 `com/gtnhrts/rts/**`、`com/gtnhrts/forge/**` 存在；无旧 `production/building/navigation/ui.screen/...`（P146 完成后）；
  4. 校验 manifest `MixinConfigs` 只列现有 `mixins.gtnhrts.rts.*.json`（旧配置已删）；
  5. 计算 SHA-256 并输出 `<jar>.sha256`；输出路径唯一。
- 版本递增：本地正式打包成功后按 AGENTS 递增第四段（0.2.0.0 → 0.2.0.1）；失败/中断/未通过校验不递增；发布 tag 使用显式版本并加 `-NoVersionBump`；增量写回原子化并保留旧值；不得越过发布流水线给 tag 改号。
- 说明：旧 `package.ps1` 硬编码 `series=0.1.8` 与 `VERSION` 不一致，必须修正；脚本失败不留下“部分成功”状态（临时目录/原子复制）。

## 5. 安装/卸载/回退规格

**前置核对**（用户明确要求安装时）：
1. 确认目标实例路径；检查运行中的 Java 进程（仅该实例，不杀进程；等待自然退出）；检查 `mods` 中 gtnhrts 旧 JAR（只允许一个启用版本）。
2. 备份：旧 JAR 移到 mods 目录外（带时间戳）；数据目录 `config/gtnhrts/**` 用户显式备份副本；记录旧版本/SHA。
3. 复制新 JAR 到 `mods`；核对目标文件 SHA-256 与打包报告一致；确认没有旧 `gtnhrts`/`rtsbuilding` 的另一个 JAR（旧 JAR 内含 rtsbuilding；P146 后新 JAR 不再有）。
4. 首次启动：不自动导入（导入由玩家命令/引导触发）；旧数据保留；更新提示不自动下载。

**卸载**：只移除新 JAR；保留 `config/gtnhrts/**`（含 R2 数据）与备份；如需彻底清数据由用户显式删除/移走目录；不删世界存档。

**回退**：移除新 JAR → 恢复上一版 JAR → 恢复对应数据备份（若 R2 写过新目录，保留为备份/移走，不覆盖旧目录）；核对 SHA；启动确认旧/新版本可用。回退不保证新格式被旧版读取（旧版只读旧目录）；R2 数据保留供再次升级。

**数据备份**：`config/gtnhrts/**` 与 `config/gtnhrts-r2.cfg`（如存在）；`rtsbuilding-blueprints`（旧数据）；不备份整个 `.minecraft`；不备份密钥到公共目录（SecretStore 单独说明/加密/权限）。

## 6. 验证

```powershell
# 受控构建/校验（不安装）
.\scripts\package-r2.ps1 -Version 0.2.0.0
.\scripts\verify-jar.ps1 -Jar build\libs\gtnhrts-0.2.0.0.jar
# 仅用户明确要求时：
.\scripts\install-r2.ps1 -Instance "目标 GTNH 客户端实例" -Jar build\libs\gtnhrts-0.2.0.0.jar
```
- 演练：在测试实例上安装→启动→`/rts2 status`→卸载→恢复旧 JAR→启动；记录 SHA/版本/文件清单。
- 不在 CI/普通 PR 中安装；不把测试实例路径写死到脚本默认值（必须参数/确认）。
- `package.ps1` 自测：版本不匹配/缺 notes/多候选 JAR/旧类残留 → 非零退出且不改目标。

## 7. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | `VERSION` 与 tag/notes 不一致 | 打包拒绝；不生成可发布产物 |
| 2 | 硬编码 series 残留 | 删除；从 `VERSION`/参数读取 |
| 3 | 多个 JAR 候选 | 拒绝；不猜 |
| 4 | JAR 含旧类/旧 `rtsbuilding` | 拒绝发布；P146 未完成 |
| 5 | SHA 不一致 | 安装拒绝；不覆盖旧 JAR |
| 6 | 实例正在运行 | 等待/提示；不杀进程；退出后再装 |
| 7 | mods 有多个 gtnhrts 版本 | 先备份/移出旧版；只留一个启用 |
| 8 | 安装失败 | 恢复旧 JAR/备份；不留下半安装 |
| 9 | 卸载 | 只删新 JAR；数据保留 |
| 10 | 回退 | 旧 JAR+旧数据可启动；R2 数据不覆盖 |
| 11 | 未明确要求安装 | 脚本不自动运行；不写玩家目录 |
| 12 | 数据备份含密钥 | 按 SecretStore 规则（权限 600/不进公共包） |
| 13 | 发布未过测试/验收 | 拒绝打包为正式版 |
| 14 | 旧数据文件 | 只读；不因安装/卸载删除 |

## 8. GitHub / 红线

- 分支 `pkg/P149-packaging`；PR `[P149] 打包、安装、卸载与回退`；标签 `r2` `wave-7` `priority-p1` `module-quality`；里程碑 `R2 W7`。
- 不自动安装/下载/更新；不杀进程；不碰其它实例；不删旧数据/存档；不跳过版本递增规则（失败不写）；不改发布 workflow（P148）；不打包未清理/未验收 JAR；不把密钥放公共备份。回执：脚本命令/输出、SHA、安装/卸载/回退演练记录、JAR 内容清单、版本递增记录、未做项。
