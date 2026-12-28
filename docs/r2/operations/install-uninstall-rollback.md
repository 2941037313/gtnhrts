# R2 安装、卸载与回退操作手册（P149）

> 本文件是操作手册，不是已执行记录。**本包未在任何真实实例执行安装/卸载/回退或启动游戏**；所有实机/受控演练状态仍为未执行，必须按 P147 验收 S18 另行记录证据。脚本只在用户**明确要求安装**时手动运行，绝不自动执行、绝不改启动器、绝不杀 Java 进程、绝不碰服务端/团队。

## 1. 适用范围与前置

- 对象：受支持的 GTNH 2.9.x 客户端实例（MC 1.7.10 / Forge），只替换本模组 `gtnhrts` 的 JAR。2.0 是纯客户端模组，不需要安装任何服务端组件。
- **确认目标实例**：优先使用用户指定的游戏实例；未指定时，结合启动器当前选中的实例、最近的游戏日志与已安装模组确认实际使用的 GTNH 实例。不要沿用文档或脚本里写死的旧路径，不修改其他实例或其他模组。
- 准备**候选**：只使用 P148 发布流程与 `package.ps1`/`scripts/package-r2.ps1` 已经校验通过并有 SHA-256 的正式 JAR（例如 `gtnhrts-0.2.0.0.jar`，实际以 `VERSION`/发布说明为准）。本包不执行打包，不修改 `VERSION`/标签。
- 阅读 `docs/releases/v<version>.md` 的新增/修复/已知限制/未实机/数据升级/回退；未通过 P147 验收门禁的构建不得按正式版安装。
- 新 JAR 必须通过 `scripts/verify-jar.ps1`（唯一 `gtnhrts` modid、四段版本、`rts/**` 与 `forge/**` 存在、无旧 `rtsbuilding`/旧类/旧 `mixins.gtnhrts*.json`、MixinConfigs 只列现有 `mixins.gtnhrts.rts.*.json`、SHA-256 一致）。

## 2. 安装（仅在用户明确要求时手动执行）

1. 停止目标实例游戏，确认该实例的 `java.exe`/`javaw.exe` 已自然退出；脚本会检查命令行中包含本实例路径的 Java 进程并拒绝/按 `-WaitForExitSeconds` 等待自然退出（默认 0 立即报错），**不杀进程**。`-WaitForExitSeconds` 不是强制结束。
2. 先备份：把 `mods` 里的旧 `gtnhrts*.jar`/`rtsbuilding*.jar`（按脚本扫描 `mcmod.info` 也会识别改名后的旧模组 JAR）移到 `mods` 目录外的带时间戳备份目录；记录旧文件名/SHA-256。数据目录备份按 `backup-and-restore.md` 另行做，本脚本不改存档/数据。
3. 显式调用安装脚本（`-Instance`/`-Jar` 都是必填，路径用实际确认的实例）：

   ```powershell
   pwsh -NoProfile -File .\scripts\install-r2.ps1 `
     -Instance "<GTNH-客户端实例目录>" `
     -Jar .\build\libs\gtnhrts-0.2.0.0.jar `
     -ExpectedSha256 "<打包报告中的64位sha256>" `
     -BackupRoot "<实例外或实例内的非mods备份目录>"
   ```

   可先加 `-DryRun` 查看将移动/安装哪些文件（不写任何文件）；默认 `WaitForExitSeconds=0`，需要给玩家退出时间时可显式加 `-WaitForExitSeconds 300`。脚本**不会**自动运行 `package.ps1` 或安装，只执行本次明确调用。
4. 脚本步骤（失败时尽量回滚已移动旧 JAR，不留下半安装）：校验候选 JAR 与期望 SHA-256 → 等待目标实例退出 → 备份并移出所有本模组/旧 rtsbuilding JAR → 在 `mods` 内写临时文件 → 校验临时文件 SHA → 原子移动到 `mods\<原文件名>` → 再核对最终 SHA 与 `mods` 中只剩一个启用的 gtnhrts JAR。备份目录写 `backup-manifest.txt`（原名|旧SHA-256|备份路径）。
5. 安装成功输出 `installed`、`sha256`、`version`、`backup`。若失败，按脚本错误处理，核对旧 JAR 已恢复；可再运行 `scripts/verify-jar.ps1 -Jar <mods下已装JAR>` 复核。
6. 首次启动：保持旧数据目录原样；R2 不自动导入旧数据、不自动开新任务、不自动下载/替换 JAR。旧数据导入由玩家在游戏内显式发起（P143–P145/P147 S11）。
7. 若同一 `mods` 目录仍有第二个 `gtnhrts`/`rtsbuilding` 版本，或 SHA 不符，**停止并拒绝安装/启动**；先手动确认并备份多出的 JAR，不要删除数据。

## 3. 卸载（只移除本模组 JAR，保留数据）

1. 停止目标实例游戏，确认无本实例 Java 进程。
2. 将 `mods` 下的 `gtnhrts-*.jar` 移到 `mods` 外备份目录（保留可回退副本与 SHA）。不要删除其他模组 JAR。
3. **保留** `config/gtnhrts/**`（含 `config/gtnhrts/r2/**` 的 R2 数据）、`config/gtnhrts-r2.cfg`（若存在）、`rtsbuilding-blueprints/**` 与存档；不要自动清理旧数据、旧目录、密钥或世界。
4. 启动游戏确认 R2 页面/命令不再加载、其他模组正常；如要彻底删除 R2 数据必须由用户明确指定并从备份先确认，不在卸载脚本默认行为内（P149 不提供自动清数据）。
5. 旧版回退：把上一版 JAR 复制回 `mods`（只保留一个启用）；旧版按旧版逻辑读取旧目录；若旧版遇到 R2 新格式，必须保留新数据只读/拒绝写入，不得覆盖。

## 4. 回退（旧 JAR + 对应数据备份）

1. 停游戏，确认 Java 进程已退出；记录当前 `mods` 中 gtnhrts JAR 与 R2 数据目录的哈希/清单。
2. 将新 JAR 移到 `mods` 外备份；将回退目标旧 JAR 放回 `mods`，核对旧 JAR SHA-256；确保 `mods` 中只有一个启用版本。
3. 如需恢复旧数据，按 `backup-and-restore.md` 从备份恢复**旧数据目录**；R2 新数据（`config/gtnhrts/r2/**`）保留/改名移走作为备份，不覆盖旧目录、不删除新数据。不要把新数据强行丢给旧版读取/写入。
4. 启动旧版确认可读取旧数据；再启动新版时，旧目录只读不动，新数据仍保留。回退不是撤销已发生的世界变化；游戏内已执行动作只能按修复/差异单处理。
5. 记录回退前后版本、JAR SHA、数据备份路径、启动结果与证据；按 P147 S18 由人工复核（M）与真实演练（R）签字，未做的项写 NOT_RUN，不得写通过。

## 5. 失败与边界

- 实例正在运行：等它自然退出或用 `-WaitForExitSeconds` 等；超时报错退出，**不杀进程**。
- SHA 不符/候选无效：安装前拒绝，不移动旧 JAR。
- 多 JAR 候选：先备份/移出旧版；脚本若在移动后发现仍有多个本模组 JAR 会报错并回滚本次安装。
- 安装/卸载/回退只由脚本与人工手册执行；CI/普通 PR 不运行 `install-r2.ps1`，也不修改玩家目录。
- 数据备份可能含密钥/隐私：按 `backup-and-restore.md` 处理，不提交到公共目录/日志。
