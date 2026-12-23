# P148 · 版本、更新清单、发布与回滚流水线

| 字段 | 值 |
|---|---|
| 包 ID | P148 |
| 名称 | 版本、更新清单、发布与回滚流水线 |
| 模块 | 发布/质量 |
| 重要度 | P1 |
| 波次 / 并行组 | W7 / W7-C |
| 顺序 | 见 `03` |
| 前置包 | P001、P016、P146（R2 验收 P147 通过） |
| 后继影响 | P149、P151 |
| 写集 | `VERSION`；`.github/workflows/release.yml`；`scripts/release/**`；`src/rtsCore/java/com/gtnhrts/rts/core/update/**`；`src/main/java/com/gtnhrts/forge/update/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/core/update/**`；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.update.lang`；`docs/releases/v0.2.0.0.md` |
| 完成后仓库状态 | 首个 R2 版本 `0.2.0.0` 可由标签统一分配；发布产物/说明/SHA256/更新清单同源；更新提示默认不自动下载；可回滚上一版；`package.ps1` 由 P149 统一入口 |

## 1. 目的与四层边界

**做什么**：把版本号从“开发者各改各的”收敛为发布流程统一分配；建立 `0.2.0.0` 首版发布；生成/校验更新清单（版本、MC/GTNH 范围、下载 URL、SHA256、说明、核心 API 兼容）；实现手动/每日/忽略的更新检查（默认不自动下载）；提供失败回滚/重试规则；发布说明与 `VERSION`/标签一致。

**不做什么**：不自动下载/替换 JAR/改启动器目录；不做增量更新器；不修改玩家旧数据（导入由 P143–P145）；不发布未通过 P147/CI 的构建；不改 modid；不引入服务端/团队；不让普通 PR 改 `VERSION`；不把密钥/服务器地址写清单。

**以什么形式**：`core.update` 纯模型/状态机 + HTTP（JDK `HttpClient`）；`main/forge/update` 读取启动器/游戏版本并触发检查；`release.yml` 在 tag 上校验/构建/上传/SHA256/清单；`scripts/release/` 版本计算与校验脚本；`VERSION` 与 `docs/releases/v0.2.0.0.md` 同步；更新检查默认手动/关闭自动下载。

**做到什么程度**：版本四段比较与分配正确；标签/说明/JAR/清单/SHA 一致；不兼容/格式过新/无匹配版本不提示下载；网络失败不影响游戏；更新提示可忽略版本；回滚演练通过；测试覆盖版本比较/清单校验/签名/缺字段/网络失败/不自动下载。

## 2. 上下文包

- `07` §5–§7（发布、0.2.0.0、门禁、回退）；`06`（数据回退）；`09` ADR-05/17/18；`04` §5（Git/PR/CI）；`C10`（版本只由发布写）；`08` 旧发布现状（package.ps1 硬编码 series、release.yml、tags 缺失）。
- 现有 `.github/workflows/release.yml`、`package.ps1`、`VERSION`、`docs/releases/v0.1.15.md`；P001/P016 的构建/检查；P149 的打包/安装/回退。
- 更新检查 UI：P115 设置页；主菜单入口由 P107/UI 提供。

## 3. 精确写集

```text
VERSION  （首个 R2 正式版 0.2.0.0；仅发布时由 P148 改）
.github/workflows/release.yml（标签触发；强制说明；CI 门禁；构建/测试/校验；SHA256/清单/发布）
scripts/release/{resolve-version.ps1,verify-release.ps1,write-update-manifest.ps1}
src/rtsCore/java/com/gtnhrts/rts/core/update/{Version,VersionRange,UpdateManifest,UpdateCheckResult,UpdateService,UpdatePolicy,UpdateState}.java
src/main/java/com/gtnhrts/forge/update/{ForgeUpdateEnvironment,UpdateCheckTrigger}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/update/{VersionTest,UpdateManifestTest,UpdateServiceTest}.java
src/main/resources/assets/gtnhrts/rtslang/en_US/core.update.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/core.update.lang
docs/releases/v0.2.0.0.md
```

**禁止**：不改 `package.ps1`（P149 拥有）；不改 `build.gradle.kts`（P001/P016/P149）；不改 `mcmod.info` 的 modid/条目（P146 已清）；不写服务端/团队/密钥；不自动下载/执行 JAR；不新增运行期第三方库；不在未过 P147 的情况下改 `VERSION`。

## 4. 版本与发布规则（写死）

- **版本**：四段整数 `A.B.C.D`；比较按整数逐段（`0.1.15.9 < 0.1.15.10 < 0.2.0.0`）；`v0.1.15` 视为 `0.1.15.0`；R2 首个正式版本 `0.2.0.0`；之后发布 tag 由发布流程分配；本地正式打包成功后由 P149 按 AGENTS 递增第四段（失败/未确认不写）；普通 PR 不改 `VERSION`。
- **唯一发布者**：仅 `release.yml`（或受控发布脚本）可分配/写入版本；同一时间只处理一个发布；建标签前检查号码未占用；构建失败不写回候选号；标签成功但上传失败，同一 commit 沿用已认领号码重试，禁止把标签挪给其它代码。
- **同源**：标签 `v<version>`、`VERSION`、`docs/releases/v<version>.md`、JAR 内 `mcmod.info`、`SHA256SUMS.txt`、`update.json` 的 version/sha256/url 来自同一 commit；任何不一致阻断发布。
- **发布门禁**：`rtsPureTest`、`r2Test`、`build`（含 `reobfJar`）、静态检查、JAR 内容/manifest、P147 验收证据、P150 安全审计结论、P149 打包/安装/回退演练；缺一项不发布。
- **标签/说明**：tag 必须匹配 `v0.2.0.0`；`docs/releases/v0.2.0.0.md` 必须存在且非空；说明含新增/修复/已知限制/未实机项/数据升级/回退。
- **更新清单**：`update.json` 至少含 `version`、`mcVersion`、`gtnhRange`、`url`（HTTPS）、`sha256`、`notesUrl`、`publishedAt`、`minCoreApi`；不含服务器地址/玩家数据/密钥；清单可签名（若实现签名，验签失败不提示）。
- **检查策略**：默认 `manual`（玩家在设置/主菜单点击检查）；可选 `daily`（每次启动最多一次，联网失败静默/仅诊断）；`ignoreVersion` 只忽略指定版本；默认**不自动下载/替换**；运行中的工程不被弹窗打断；显示“改了什么/修了哪些问题/是否需要迁移”；只提示匹配当前 MC/GTNH 范围的版本。
- **失败/回滚**：网络失败/清单损坏/版本过新/无匹配 → 不提示下载，仅诊断；更新失败不自动覆盖；回滚=恢复上一版 JAR + 数据备份（P149）；不使用旧数据格式自动降级（导入器只读旧源）。
- **安全**：只 HTTPS；校验 SHA256；拒绝 HTTP/无效 URL/超大说明；不把清单内容当命令；不在日志打印完整 URL query/密钥；更新检查不发送玩家标识/存档信息（可发送版本/整合包版本，若发送需最小化并说明）。

## 5. 类型与状态

```java
public record Version(int a, int b, int c, int d) implements Comparable<Version> { static Version parse(String); String canonical(); }
public record VersionRange(Version minInclusive, Version maxExclusive) { boolean contains(Version v); }
public record UpdateManifest(Version version, String mcVersion, VersionRange gtnhRange, String url, String sha256, String notesUrl, long publishedAt, int minCoreApi) {}
public record UpdatePolicy(boolean enabled, CheckMode mode /*MANUAL, DAILY*/, Set<Version> ignored, boolean autoDownload /*恒 false*/) {}
public enum UpdateState { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, IGNORED, FAILED, UNSUPPORTED }
public record UpdateCheckResult(UpdateState state, UpdateManifest manifest, String reasonCode, String messageKey, long checkedAt) {}
```
- `UpdateService.check(policy, environment)` 只读；不下载；返回 `UpdateCheckResult`。`UpdateService.ignore(version)` 只改偏好。
- 不实现自动下载；若未来加入，必须新 ADR/包，不在本包。
- 状态机与失败码按 `RTS-UPD-*`；`UpdateService` 不依赖 Forge；环境接口由 main 提供。

## 6. 边界表

| # | 情况 | 期望 | 测试 |
|---:|---|---|---|
| 1 | `0.1.15.9 < 0.1.15.10` | 整数比较；不是字符串 | `VersionTest` |
| 2 | `v0.1.15` | 解析为 `0.1.15.0` | `VersionTest` |
| 3 | R2 首版 | `0.2.0.0`；旧 `v0.1` 标签保留 | 发布校验 |
| 4 | PR 改 `VERSION` | CI 拒绝；仅 P148/P149 可改 | 静态检查 |
| 5 | 标签/说明/VERSION 不一致 | 发布中止；不生成清单 | `verify-release.ps1` |
| 6 | 清单缺 sha/url/版本 | 校验失败；不提示 | `UpdateManifestTest` |
| 7 | 清单 HTTP/无效 URL | 拒绝；不访问/不下载 | `UpdateServiceTest` |
| 8 | 清单 SHA 不匹配 | 拒绝下载（即使未来人工下载）；提示失败 | `UpdateServiceTest` |
| 9 | 网络超时/失败 | 不打断游戏；状态 FAILED；不重复弹窗 | `UpdateServiceTest` |
| 10 | 忽略版本 | 不再提示该版本；其它显示 | `UpdateServiceTest` |
| 11 | 不匹配 MC/GTNH | 不提示；诊断原因 | `UpdateServiceTest` |
| 12 | 版本过新 | 不提示降级；提示“需新版 R2” | `UpdateServiceTest` |
| 13 | 自动下载开关 | 无此功能；`autoDownload` 恒 false | 代码/测试 |
| 14 | 运行中工程 | 不弹窗抢焦点；不打断 | 实机 |
| 15 | 标签成功/上传失败 | 同 commit 沿用号码重试；不挪标签 | 流程演练 |
| 16 | 回滚 | 上一版 JAR + 旧数据可用 | P149/P147 |
| 17 | 更新检查隐私 | 不发送玩家标识/存档；不记录完整 URL/密钥 | `UpdateServiceTest`/审计 |
| 18 | 说明缺失/空 | 发布阻断 | `verify-release.ps1` |

## 7. 施工步骤与验证

1. 实现 `Version`/`VersionRange`/`UpdateManifest`/`UpdateService`（纯）；HTTP 用 JDK `HttpClient`，环境接口注入；默认 `enabled=false`/`manual`；`autoDownload=false`。
2. 实现 main 环境读取（MC/GTNH 版本、当前 R2 版本）与启动/手动触发；不自动下载。
3. 更新 `release.yml`：标签校验、说明、CI 门禁、构建、SHA256、清单、上传；`scripts/release` 脚本只在发布任务使用。
4. 写测试：版本/清单/状态机/网络失败/忽略/不自动下载。
5. 发布演练（在本地/受控环境）：`0.2.0.0` 标签→构建→产物校验→清单→回滚上一版；不安装到玩家主实例。
6. 命令：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.update.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.update.*" --console=plain
.\scripts\release\verify-release.ps1 -Version 0.2.0.0
```
7. 与 P149/P147/P150 联合门禁。

## 8. GitHub / 红线

- 分支 `pkg/P148-release-version`；PR `[P148] 版本、更新清单与发布流水线`；标签 `r2` `wave-7` `priority-p1` `module-quality`；里程碑 `R2 W7`。
- 不自动下载/替换 JAR；不改玩家启动器；不得绕过 P147/CI 发布；不把标签挪给其它 commit；不发布未校验的清单；不发送隐私；不写团队/服务端；不改 `package.ps1`。回执：版本/标签/产物/清单一致证据、门禁结果、更新检查默认策略、回退演练、未实机项。
