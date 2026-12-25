# P150 独立复审 · P143 security-fix（F-150-02 / F-150-09）与 disposition 汇总

- 复审者：面包（dsh-4rxv8，P150 审计 owner；未参与 P143 修复）；日期：2026-12-25 晚班
- 分支/worktree：`pkg/P150-security-reaudit` @ `.agents/worktrees/P150-security-reaudit`
- 最终基线：**`rewrite-v2@2f6750bb`**（本地/远端同 tip；代码含 P143 修复 `6944db7e`/合入 `759eb663`、P132 加固 `fdf87268`、P010 加固 `2f97a082`、P130 token-alias hotfix `59e2e3b1`；共 90 包）。相对基线的本任务只改 `docs/r2/security/**`，不改实现/测试/共享API/build/他包，不新增包数。
- 复审范围：独立复审 **P143 P1 的 F-150-02 / F-150-09 候选修复**；汇总 P132/P010 独立复审（`re-audit-p132-p010.md`，杏仁）与 P130 token-alias hotfix 的 disposition。**不重做/不替代** P132 的基础渗透或实机验收；原始 P150 报告的基线 `b0aee6ab` 快照与 NO-GO/非安全认证事实保持，不因本复审改写。

## 1. 复审方法、独立证据与计数

1. 对照原始 `findings.md` 的 F-150-02/F-150-09 原始复现、P143 交接补记、修复 diff `6944db7e` 与当前实际源码；不只看交接/测试名。
2. 全新 ASCII 镜像 `%TEMP%\r2-p150-reaudit`（从 `2f6750bb` 完整 `src` 复制，离线共享 Gradle cache）独立运行：

| 验证 | 实际结果 |
|---|---|
| `rtsPureTest --offline --tests "com.gtnhrts.rts.test.core.migrate.*"` | **BUILD SUCCESSFUL in 1m22s**；9 个迁移相关类 **21/21 PASSED**（`ImportSecurityTest` **7/7**；`ImportApply/Conflict/DryRun/Rollback` 各2；`LegacyConfigApply/DryRun` 各2；`LegacySecretImport/LegacyUnknownKey` 各1）；0 fail/err/skip |
| `r2Test --offline --tests "com.gtnhrts.rts.security.ImportPathSecurityTest" --tests "com.gtnhrts.rts.security.LogRedactionTest"` | **BUILD SUCCESSFUL in 4m37s**（该轮首编译）；`ImportPathSecurityTest` **5/5**、`LogRedactionTest` **4/4**，全部 0 fail/err/skip |
| 最终整树 `r2Check --offline --no-daemon --console=plain`（基线2f6750bb完整源） | **BUILD SUCCESSFUL in 2m19s**，exit0；`rtsPureTest` **248 类/1068 tests/0 fail/0 err/0 skip**；`r2Test` **165 类/716 tests/0 fail/0 err/0 skip**；合计 **1784 PASSED / 0 FAILED**；P016 ArchUnit/语言/源规则全绿 |
| 独立 NIO 合成探针（仅镜像临时 `AuditP143ReauditProbeTest`，未提交/不计入套件；跑后未写入 working tree） | 见 §2/§3 的实际输出；全部使用 `@TempDir` 与合成字符串（`OUTSIDE_SECRET_150` 为合成哨兵），无真实密钥/玩家数据/外部路径 |

> 复审的“CLOSED”只针对原始确认向量；下面明确的残余风险仍存在。测试全绿=回归通过，不等于安全认证。

## 2. F-150-02 · BackupStore 路径越界（原 Medium confirmed evidence）

### 2.1 原确认向量：独立源码检查与探针实测已修复

当前源码 `src/rtsCore/java/com/gtnhrts/rts/core/migrate/BackupStore.java`：

- 三个入口共用 `checkedDirectory`（L23、L89–91、L95–98、L110–115）：只接受 `[A-Za-z0-9._-]{1,64}` 的安全单段，拒 `null`/空/超长/整段 `.`/`..`/尾随 `.`；`normalize` 后必须是 `backupsRoot` 的直接子目录（`startsWith(root)` 且 `getParent()==root`、不等于root）。`directory` 对非法id抛 `IllegalArgumentException("invalid importId")`；`manifest/backupSources` 抛 `IOException("invalid importId")`；无根外路径进入错误文案。
- `backupSources`（L21–87）在任何读取前：校验 root 非 symlink；用 `safeRelative`（L132–137）拒空/首 `/`/`\`/`:`/ISO控制/空段/`.`/`..`；对 `root.resolve(rel).normalize()` 与 `filesRoot.resolve(rel).normalize()` 检查根包含与不等于根；逐组件 `requireNotSymlink`（L117–120）；`requireSafeBackupTarget`（L122–130）在写入前再次复查。`Prepared`（L138）预收集后才执行 L51–70 的源读取/校验/写入；恶意 snapshot 路径在读取前 skip，兼容原“跳过坏条目、有效条目继续”的语义。
- `directory`/`manifest`/`backupSources` 检查 base/manifest symlink；`manifest` 读取失败统一 `IOException("manifest unavailable")`、源内容/大小不符/缺失/写入失败均为固定无真实路径消息（P143 `ImportSecurityTest`7覆盖）。

**独立 NIO 探针实测输出（仅合成）**：

```text
PROBE_DIR_TRAVERSAL=IllegalArgumentException:invalid importId
PROBE_MANIFEST_TRAVERSAL=IOException:invalid importId
PROBE_VALID_BACKED=valid
PROBE_MANIFEST_HAS_OUTSIDE=false
PROBE_OUTSIDE_UNCHANGED=OUTSIDE_SECRET_150
```

即：原始 `directory("../outside")`/`manifest("../outside")` 根外读不再发生；同批包含 `../outside/secret.txt` 与正斜杠 Windows drive 绝对路径的 snapshot 被跳过、没有写入备份/manifest；合法 `valid.txt` 正常备份，源根外合成文件未被修改。P150 原有 `ImportPathSecurityTest`5/5 与 P143 新 `ImportSecurityTest`7/7 均通过（后者用 `ProbeOps` 验证反向枚举、模拟 symlink、读取计数、不泄路径；不能当成真实 OS 并发攻击验证）。

### 2.2 独立确认的残余（条件风险，非原确认向量未修）

1. **TOCTOU/无 no-follow 句柄**：`StoreFileOps` 仅提供 `isSymbolicLink` + `readAllBytes`/`writeNew`，`requireNotSymlink` 是 check-then-use，不是原子 `O_NOFOLLOW`/realpath/目录句柄。校验与读取/写入之间可被同机并发替换 symlink；写入前有复查但不是原子。未做真实并发替换攻击、未证明可利用；代码层面残余成立，属端口边界。
2. **硬链接未识别**：`requireNotSymlink` 对 hardlink 返回 false。独立 NIO 探针在源根内建立到源根外合成文件的 hardlink：`PROBE_HARDLINK_IS_SYMLINK=false`，`PROBE_HARDLINK_BACKED=OUTSIDE_SECRET_150`（备份副本得到外部内容）。这需要本机已有创建硬链接的文件系统权限，不是远程/普通用户越权；不应当当作新的远程漏洞，但说明“源根内容严格只读/只读已知源”的保证不覆盖 hardlink/同 inode。
3. **Windows junction/挂载/重解析点**：未对真实 junction/挂载进行审计或测试，`Files.isSymbolicLink`/`NioStoreFileOps.isSymbolicLink` 不保证识别所有 reparse point；修复只承诺被识别为 symlink 的组件，junction/挂载跨根未验证。
4. **非全事务**：所有路径/symlink校验在读前完成；但内容阶段仍是逐文件写入，某后续文件哈希失败/写入失败时此前文件副本可能已落盘且无完成 manifest（原 P143 非事务口径，不新增安全逃逸，但不是“失败零写入”）。`FileSnapshot==null` 被静默跳过；不合法条目兼容跳过亦为既定语义。
5. **未实机/未真实环境攻击**：仅在 NIO `@TempDir` 做合成探针，未打真实用户存档、未做 Windows symlink/junction/跨挂载、并发 TOCTOU、恶意驱动/网络文件系统；原 P143 交接也明确这些未覆盖。

### 2.3 结论

**F-150-02 原始 Medium 确认向量：CLOSED / VERIFIED_FIXED**（根外 manifest 读、非法 id、drive/UNC/`..` snapshot 源根外读、校验期 symlink、错误路径泄漏均已修复并有独立源码/探针/测试证据）。**残余另记为 Low conditional（F-150-02-R：TOCTOU/hardlink/junction/非事务）未关闭**；不与原向量混为同一缺陷，不声称对任意恶意并发文件系统安全，也不作为本包新增高危。建议后续由 P143/StoreFileOps 适配 owner 在需要更强威胁模型时补 no-follow handle/realpath 或明确风险接受。

## 3. F-150-09 · SourceScanner 截断非确定（原 Low）

当前源码 `src/rtsCore/java/com/gtnhrts/rts/core/migrate/SourceScanner.java`：

- `scan` L56–87：`PriorityQueue<Pending>` 按整段 `/` 相对路径的 `Comparator.comparing(Pending::relativePath)` 全局 best-first；`enqueue`（L95–101）将每层 `ops.list` 子项以 `prefix + "/" + fileName` 入队；目录在 `readAllBytes` 抛 IOException 后 `ops.list` 非空才入队子项；文件仅按全局路径序读取，`files.size()>=maxFiles` 在即将接纳时触发既有 warning 并停止；`files.sort`（L91）保留既有输出顺序。路径拼接/排序不依赖哈希、墙钟或原始枚举顺序；`read(root,relative)` L103–115 保持根包含、symlink、大小边界。
- 反向/正序 `ProbeOps`：`ImportSecurityTest.scannerTruncationUsesCanonicalRelativePathOrderRegardlessOfListingOrder` 对 `a.txt,a/z.txt,a0.txt,b.txt`、max1..4 全部得到 canonical 前N且 files/warnings 完全一致；`scannerWarningsForSymlinksOversizedFilesAndMissingRoot...` 验证超大/符号链接跳过/缺失根/根symlink不读的确定性；本复审定向 21/21、整树 1784/0 全绿。
- 残余边界：确定性只在同一 `StoreFileOps`/同一目录快照与稳定名称下成立；并发修改目录、文件系统大小写/Unicode规范化、读取过程异常会按实际观测记录 warning/scan-failed；这是扫描一致性/可用性边界，不是路径逃逸。未尝试对易变真实存档压测；不把纯测试当作真实 OS/实机证明。

**结论：F-150-09 CLOSED / VERIFIED_FIXED（Low）**。未发现原枚举顺序依赖仍存在或修复引入新的路径边界回归；`SourceScanner.read` 原有保护保持不变（P150 `ImportPathSecurityTest`5/5绿）。

## 4. 全量 disposition 汇总（截至 2f6750bb；原始报告统计保留）

原始 P150 快照（b0aee6ab）：High 0 / Medium 5 / Low 7 / 未修12；原始 findings 文本不改写。以下为本复审/合并既有独立复审后的当前 disposition：

| Finding | 原级别/类别 | 当前 disposition | 证据/归属 |
|---|---|---|---|
| F-150-01 Redactor | Medium conditional | **原报告确认向量 VERIFIED_FIXED；残余 heuristic Low（未关闭为通用保证）** | 杏仁 `re-audit-p132-p010.md`：原复合键/主机名/泛型/编码探针已遮；复合generic `prompt_text` 等仍可能保留、未列TLD/IDN/多轮编码不保证；残余由P010 owner/接受人处理 |
| F-150-02 BackupStore | Medium confirmed | **原始向量 CLOSED / VERIFIED_FIXED；残余 Low conditional（F-150-02-R）** | 本报告 §2；TOCTOU/hardlink/junction/非事务残余未关闭，P143/StoreFileOps owner |
| F-150-03 Windows ACL/DPAPI | Medium conditional | **BLOCKED / 未关闭（原Medium条件风险保持）** | 总控 20:42 blocked assessment（release-signoff）：受限环境无法验证显式DACL/DPAPI，已止损；需真实宿主/合格owner或有权接受人，非本复审对象 |
| F-150-04 同token自批/身份/decidedBy | Medium residual hardening（非违约） | **未改/未接受；保留 residual hardening（非违约，不计已证实漏洞）** | 杏仁未复审；当前代码/合同未改；C08允许同token显式approval；需角色分离/actor绑定加固或接受 |
| F-150-05 HTTP审计 | Medium confirmed | **PARTIALLY_REMEDIATED；保留 Medium 审计残余** | 杏仁复审：真实route/tool/risk/argsHash/duration元数据已修；仍内存ring无持久/导出、`report()`不含argsHash、失败/前置拒绝未完整审计等；P132/日志导出owner |
| F-150-06 token强度/失败限流 | Low | **token强度 NOT_FIXED（Low）；失败鉴权限流 PARTIAL/FIXED缓解（单进程32/60s→429）** | 杏仁复审：Shannon估算非随机保证，原字母表反例仍被接受；限流修复实测；P132/P130 owner |
| F-150-07 Host端口 | Low | **CLOSED / VERIFIED_FIXED** | 杏仁复审：精确loopback+绑定端口校验，非法Host 403；前导零同端口别名仅表示nit，非安全阻塞 |
| F-150-08 start失败线程池 | Low | **CLOSED / VERIFIED_FIXED** | 杏仁复审：失败catch shutdownNow+onServerStopped清理，独立失败启动线程探针通过 |
| F-150-09 SourceScanner确定性 | Low | **CLOSED / VERIFIED_FIXED** | 本报告 §3；P143 owner |
| F-150-10 导出preview/delete | Low | **未修（Low，仍未接线）** | 杏仁未复审；P150 原报告保持；P010/P133 后续接线 |
| F-150-11 token别名一致性 | Low | **报告的主/legacy别名失配：VERIFIED_FIXED（当前2f6750bb）** | P132加固 fdf87268 canonical `rts.ai.token`优先/legacy回退 + P130 hotfix59e2e3b1 localTokenConfigured canonical||legacy；当前 AiCoreConfig L47–54 与总控P130验证3/3、整树1784/0；仅记非阻塞条件：ConfigService-only布尔对whitespace-only canonical可能误报存在（精确SecretStore双参路径已覆盖；服务器仍拒弱token），不是启动绕过；token强度归F-06 |
| F-150-12 旧AI残留 | Low unreachable legacy | **未验证/待P149清理核实（unreachable legacy）** | 未在本复审范围；P149/打包白名单需验证JAR不含旧 `ClientProxy/AiAgentController/AiLocalApiServer`；仍不计活跃漏洞 |
| F-150-13 CONTROL审批冲突 | INFO contract conflict | **待合同裁决；实现按C08不擅改** | P150摘要与C08§4冲突；非已证实提权；总控/契约 owner |
| F-150-14 更新/打包/集成 | INFO not verified | **未验证/不可签核** | P148/P149未在落盘基线；新AI未接R2Boot/Runtime；未实机/未打包/未真实网络 |

**当前 open/conditional 快照**（在原始快照之外另列，不追溯修改原始报告）：

- **High 0**；**Medium 3 open/residual**：F-150-03（条件风险，BLOCKED）、F-150-04（非违约 residual hardening，未接受）、F-150-05（审计残余，PARTIAL）；**Low 5 open/conditional**：F-150-01-R（heuristic）、F-150-02-R（TOCTOU/hardlink/junction等条件残余）、F-150-06（token强度；限流部分已修）、F-150-10（未修/未接线）、F-150-12（不可达遗留，待P149）；INFO 2（F-13/F-14）。已关闭/原向量修复：F-150-02原向量、F-150-07、F-150-08、F-150-09、F-150-11原失配、F-150-01原向量。此统计不把残余 Low 抹掉，也不把 F-04 非违约残余误写成已证实漏洞。
- **发布建议不变：完整2.0当前快照仍 NO-GO**（F-150-03条件未关闭、F-150-05审计留存中等残余、F-150-04未接受、F-150-06 token强度Low、F-150-10/12等，P148/P149/真实集成未验证）；仅未启用AI/导入/备份/更新/打包的纯核心范围仍只能“条件GO”且风险接受人未具名；不因 F-02/F-09 修复自动解除 NO-GO，不当作安全认证/P148/P149批准/修复验收。范围与授权同原 `release-signoff.md`。
- 本复审未改实现、未修改原 findings/原审计快照、未提交红灯、未实机/未打包/未联网渗透；仅新增本报告并追加更新 `release-signoff.md` 的 disposition 汇总。最终由豆沙预复核/山楂终审。
