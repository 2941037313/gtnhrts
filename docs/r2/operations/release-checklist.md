# R2 发布打包检查单（P149）

## P149 交接状态

- 结论：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS（未执行真实打包/安装/日常演练）· 已合入本地 rewrite-v2 @27564388（第143包）**。最终clean候选 `pkg/P149-packaging @7980dbaa`（基9233b597/代码468df34e，P146已合）；提交7af3da35 feat/4349336f test/7980dbaa docs。总控2026-12-28 fresh镜像 `r2Check --offline --no-daemon` BUILD SUCCESSFUL1m45s：**2951 PASSED/0 FAILED=纯1419+r2Test1532**（334纯/327 r2套件bad0；PackagingContractTest6全绿；P016/语言/源规则全绿）；8路径=`package.ps1`改+`scripts/package-r2.ps1`+`scripts/install-r2.ps1`+`scripts/verify-jar.ps1`+`docs/r2/operations/{install-uninstall-rollback,backup-and-restore,release-checklist}.md`+`src/test/java/com/gtnhrts/rts/packaging/PackagingContractTest.java`；无release.yml/build.gradle/VERSION/modid/他包改动。**硬口径未执行**：未运行package.ps1正式路径/package-r2正式构建/install-r2/reobfJar/版本递增/真实打包安装卸载回退/游戏启动；VERSION保持0.1.15.1；仅PowerShell AST/参数解析/-DryRun mock/静态契约测试自测；真实受控打包/安装/回退与P147 S18留受控发布/用户明确要求，当前NOT_RUN/BLOCKED；P146已独立复核合入（旧路径清理/保留GtnhRtsMod+forge+rts），但实际JAR打包/清单MixinConfigs门禁仍待受控发布；未实机/未打包/无独立reviewer仅总控复核。
- 写集实现：`package.ps1`（重写：移除硬编码 series；读取 VERSION/参数化 `-Series`/`-RtsPackageVersion`/`-ReleaseTag`/`-NoVersionBump`/`-DryRun`；校验四段版本、notes、tag；调用 `reobfJar`；`verify-jar.ps1` 校验；唯一 JAR/SHA；成功后第四段递增原子写回 VERSION）；`scripts/package-r2.ps1`（显式 `-Version` 受控入口，校验 VERSION/notes/tag，调用可选 `jar`/`reobfJar`，校验并写 `.sha256`，不改 VERSION）；`scripts/install-r2.ps1`（仅显式调用，dry-run/真实安装分道，实例/进程/多 JAR/备份/SHA/回滚，不杀进程）；`scripts/verify-jar.ps1`（JAR 内容/manifest/mcmod/SHA 校验）；三份 operations 文档。
- **未执行**：按用户硬口径，本包**未运行** `package.ps1` 正式路径、`scripts/package-r2.ps1` 正式构建、`install-r2.ps1`、`reobfJar`、`package.ps1` 版本递增、任何真实打包/安装/卸载/回退/游戏启动；**未写 VERSION、未写玩家 mods/存档/配置/密钥**。真实受控打包/安装/回退演练在 P146 合入/发布授权与 P147 S18 下另行记录，当前实机/演练项为 **NOT_RUN/BLOCKED**。
- 自测（实际读数）：4 个脚本通过 PowerShell AST 语法解析；`package.ps1 -Series 0.2.0.0 -DryRun` 只打印目标版本 `0.2.0.0` 与计划 Gradle 命令（未执行 Gradle、无文件写入）；`package.ps1 -RtsPackageVersion 0.2.0.0` 未带 `-NoVersionBump` 被拒；`package-r2.ps1 -Version 0.2.0.0 -DryRun` 按预期因 `VERSION 0.1.15.1` 不一致而拒绝。`verify-jar.ps1` 用临时合成 mock JAR（非真实构建、非玩家目录）正向通过，并正确拒绝 SHA-256 不符与旧 `com/gtnhrts/production/*` 类。静态契约 `PackagingContractTest` 6 测：定向 `r2Test --tests "com.gtnhrts.rts.packaging.*"` **BUILD SUCCESSFUL 54s，6/6 PASSED**；整树强制 fresh `r2Check --rerun-tasks --offline --no-daemon --console=plain --no-watch-fs`（基 `c0428d06` + 本包）**BUILD SUCCESSFUL 4m41s，25 tasks all executed**；`rtsPureTest` **334 XML / 1419 tests / 0 / 0 / 0** + `r2Test` **327 XML / 1528 tests / 0 / 0 / 0** = **2947 PASSED / 0 FAILED**；P016 ArchUnit/语言/源规则全绿。未把 mock 结果写成发布证据。
- P146 尚未合入时：`verify-jar.ps1` 已按 **新标准**检查（无旧 `rtsbuilding`/旧类/旧 Mixin），因此对未清理旧 JAR 会拒绝——这是预期门禁，不伪造通过。

## 1. 发布前门禁（与 07 §6 / P148 / P147 / P150 对齐）

- [ ] P146 清理已完成并复核：旧运行路径/旧类/旧 Mixin 配置/旧 `rtsbuilding` mod 条目移除；JAR 只含 `com/gtnhrts/rts/**`、`com/gtnhrts/forge/**` 及必要入口 `com/gtnhrts/GtnhRtsMod.class`；`mcmod.info` 仅 `gtnhrts`。
- [ ] P147 验收：S01–S18 真实证据与门禁按 README 全部通过；P147 当前 R 未做不得发布；`docs/r2/acceptance/` 支持矩阵无未验证冒充。
- [ ] P150 安全审计关闭；P016 ArchUnit/语言/源规则全绿；无令牌/隐私/密钥泄露。
- [ ] P148 发布版本与 `VERSION` 一致；`docs/releases/v<version>.md` 存在且包含 新增/修复/已知限制/未实机/数据升级/回滚；tag 为 `v<version>` 且指向同一提交；发布 tag 构建用 `-NoVersionBump/-RtsPackageVersion`（不改 tag 版本）。
- [ ] 干净工作树/候选提交 SHA 已记录；候选 JAR 名、SHA-256、`latest.json`/`SHA256SUMS.txt` 与 JAR 同源（P148 workflow）。
- [ ] 构建门禁：`rtsPureTest`、`r2Test`、`test build`、`r2Bench` 按 07 §6 执行并保留原始计数；不得手写通过数。

## 2. 本地正式打包（仅在用户明确要求发包时）

1. 阅读 `AGENTS.md`/07 §5–§6；确认 `VERSION` 为四段、发布说明存在、tag/notes/VERSION 一致。
2. 在干净工作树运行：

   ```powershell
   pwsh -NoProfile -File .\package.ps1
   # 或显式系列起点（不硬编码旧 0.1.8）：
   pwsh -NoProfile -File .\package.ps1 -Series 0.2.0.0
   # 发布/tag 构建（不动标签版本/不递增 VERSION）：
   pwsh -NoProfile -File .\package.ps1 -RtsPackageVersion 0.2.0.0 -ReleaseTag v0.2.0.0 -NoVersionBump
   ```

   `-DryRun` 只校验并显示将执行的版本/命令/路径，不构建不写文件；`-AllowDirty` 仅限本地非发布，正式发布不允许脏树。
3. `package.ps1` 调用 `reobfJar`；输出唯一 `build/libs/gtnhrts-<version>.jar` 与其 `.sha256`。成功后（非 `-NoVersionBump`）把 VERSION 第四段 +1 原子写回；失败/中断/校验不通过时不递增、不留半成品。
4. 受控/可审计的复现打包入口：`pwsh -NoProfile -File .\scripts\package-r2.ps1 -Version <version> [-Task jar|reobfJar] [-DryRun]`；不修改 VERSION/不安装。
5. 独立校验：`pwsh -NoProfile -File .\scripts\verify-jar.ps1 -Jar build\libs\gtnhrts-<version>.jar -Version <version> -Sha256 <hash>`；检查 mcmod.info modid/version、rts/forge 类、无旧类/mixin、SHA。任何失败→不发布，不进入安装。
6. 本包执行者不打包/不安装；本 checklist 只给步骤，真实命令执行与输出由授权发布人按 P148/P147 记录。

## 3. 安装/升级/卸载/回退演练（仅在用户明确要求时；见 install-uninstall-rollback.md）

- [ ] 按 AGENTS 确认实际目标实例（优先用户指定；否则结合启动器选中实例/最近日志/已装模组），不写死固定路径，不改其他实例/其他模组。
- [ ] 停止游戏并等待目标实例 Java 自然退出；不杀进程。
- [ ] 备份旧 JAR/旧数据/新数据目录与 manifest（见 backup-and-restore.md）；密钥不进公共包。
- [ ] `install-r2.ps1` 显式执行，SHA 校验一致，`mods` 只留一个启用的 `gtnhrts`，旧 JAR 已移到 mods 外备份；失败能恢复旧 JAR、无半安装。
- [ ] 首启不改存档/不自动导入/不自动更新；记录 `/rts2 status`/版本/模块；P147 S18 的 R+M 证据（操作者/复核者、脱敏日志/截图、版本表、日期）。
- [ ] 卸载只移除本模组 JAR，保留 `config/gtnhrts/**`/R2 数据/存档/蓝图；回退旧 JAR+对应旧数据，新 R2 数据保留/移走不覆盖。
- [ ] 失败/坏清单/坏数据：保留现场与日志、不改旧数据，按 07/回退通例处理；所有实机证据不得写“预计/应该”。

## 4. 当前未做 / 已知限制（必须随交接保留）

- 本包没有运行任何真实构建/打包/安装/回退，没有产生真实 JAR/SHA 或任何通过结论；`VERSION` 未改，未触碰玩家实例/存档。
- P146 未合前旧 JAR 可能不满足新静态标准；`verify-jar.ps1` 会拒绝而非放过，待 P146 合入并由发布授权人重验。
- `install-r2.ps1` 只覆盖本机 Windows/PowerShell 的显式安装；不做下载/签名/回滚世界变化/数据导入；Java 进程检测依赖 `Get-CimInstance Win32_Process` 可读取命令行，读取失败 fail-closed。
- 真实客户端、启动器、Gradle 构建环境与 Java 进程/NTFS 权限/文件锁行为未在本包演练；实机操作由授权人在受控环境执行并填 P147 证据。
- 改动不涉及 `.github/workflows/release.yml`、P148、modid/版本系列、旧数据/服务端/团队；无独立评审。
