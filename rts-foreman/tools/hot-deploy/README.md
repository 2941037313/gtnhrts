# RTS Foreman 热部署开发工具（JBR 25 + HotSwapAgent 2.0.3 + UniMixins）

目标：在**隔离的 dev 实例**里改 Java 代码后不重启游戏完成类热替换。**正式 Prism 根、正式实例、正式存档不会被子系统写入**；账号文件不读、不复制（除非显式 `-ShareAccounts`，见 §8）。

> **更新（2026-12-22 晚）：正式实例已手动切换到热部署启动。** 用户要求直接在正常游玩的实例里热替换，因此
> `game/PrismLauncher/instances/GT_New_Horizons_2.9.3_Java_17-26/instance.cfg` 的 `JavaPath` 已改为 JBR 25，
> 并写入 `JvmArgs`（`-XX:+AllowEnhancedClassRedefinition`、HotSwapAgent 2.0.3、UniMixins `-javaagent` 和所需
> `--add-opens/--add-exports`）；原配置备份在工作区 `.work/backup/instance.cfg.before-hot-deploy.*.bak`。
> `setup-dev-instance.ps1` 本身仍然只写 dev 副本，下面的隔离说明其余部分仍适用。正式实例现在和 dev 共用
> `.work/hot-deploy/hot/classes` 与 `logs/hotswap-agent.log`；日常热更只需
> `sync-hot-classes.ps1`（默认读取 `build/libs/rtsforeman-0.0.3.jar`）。**真实 Forge 内热替换的成功与否仍以
> 游戏启动后 `hotswap-agent.log` 为准。**

> **验证状态（先看这里）**
> - 已实测：脚本语法/参数/dry-run、隔离 dev copy 生成、reobf jar → `hot/classes` 解包、`javap` 确认 SRG 名（`field_71441_e` / `func_71410_x`）、二次同步幂等、JBR 25 + HSA 2.0.3 + UniMixins 的**真实启动参数链**（`java -version`）、以及一个 **URLClassLoader 合成探针**（改类体 + 新增方法后自动热替换 `PASS`）。
> - **未验证**：真实 GTNH/Forge 游戏内热替换（任务要求不启动游戏、不重启 Prism，本机正式游戏当时仍在运行）；Prism `-d <dev root> --launch` 也未真正执行（只做了 dry-run）。详见 §10，首次游戏内验证请按 §6/§7 做。
> - 证据与原始输出：`C:\Users\10067\Documents\gtnhrts\.work\hot-deploy\verification.txt`。

---

## 1. 原理与流程（TL;DR）

正式实例加载的是 **SRG 重命名后的 `build/libs/rtsforeman-0.0.3.jar`**，**不是** `build/classes/java/main`（那里是 MCP 名，生产实例用不了）。所以：

```
改代码
  → .\gradlew.bat build        （生成 reobf 的 build/libs/rtsforeman-0.0.3.jar）
  → tools\hot-deploy\sync-hot-classes.ps1
       把 jar 里的 .class 解到 .work\hot-deploy\hot\.staging\classes
       校验 SRG 标记 → 只把新增/变化的 .class 挪进 hot\classes（同卷 rename，HSA 不会读到半个类）
  → 运行中的 dev 实例：HotSwapAgent autoHotswap 监听 hot\classes → Instrumentation.redefineClasses
```

- dev 实例的 Prism 数据根：`.work/hot-deploy/prism-dev`，实例名 `RTS-Foreman-HotDev`。
- JVM：`.work/hot-deploy/jbr-25.0.4.1/...`；`-XX:+AllowEnhancedClassRedefinition` 提供 DCEVM 结构重定义能力。
- HSA 配置：`.work/hot-deploy/conf/hotswap-agent.properties`（`extraClasspath` 指向 `hot/classes`、`autoHotswap=true`）。
- 类首次加载前就在 `hot/classes` → 由 `extraClasspath` 优先提供；已加载的类 → 文件变化触发 HSA 自动 redefine。
- **不可靠热替换的改动（资源、Mixin 配置/新类、启动期注册等）→ 重启 dev 实例**；正式实例全程不受影响。清单见 §7。

## 2. 交付文件

| 文件 | 作用 |
| --- | --- |
| `tools/hot-deploy/README.md` | 本文档 |
| `tools/hot-deploy/setup-dev-instance.ps1` | 一次性/幂等准备：校验 JBR/HSA、解压 JBR、安装 HSA、生成 agent 配置、创建隔离 Prism dev root 与 dev 实例。**从不启动游戏/Prism** |
| `tools/hot-deploy/sync-hot-classes.ps1` | 构建后同步：解 reobf jar → 校验 SRG → 增量写 `hot/classes`，写 `hot/sync-manifest.json` |
| `tools/hot-deploy/launch-dev-instance.ps1` | 用正式 `prismlauncher.exe` + `-d <dev root>` 打开/启动 dev 实例；带只读进程检查与 `-DryRun` |
| `tools/hot-deploy/hot-deploy-common.ps1` | 公共函数（路径推导、哈希、junction 安全操作、进程检测） |
| `tools/hot-deploy/selftest/` | 合成热替换探针源码（V1/V2 类 + URLClassLoader probe，不依赖游戏） |

生成物全部在 `.work/hot-deploy/`（不进 git）：

| 路径 | 内容 |
| --- | --- |
| `downloads/jbr-25.0.4.1-windows-x64-b635.79.zip`、`downloads/hotswap-agent-2.0.3.jar` | 已下载的原始包（见 §3 哈希） |
| `jbr-25.0.4.1/jbr-25.0.4.1-windows-x64-b635.79/` | 解压的 JBR；`lib/hotswap/hotswap-agent.jar` 已安装 |
| `conf/hotswap-agent.properties`、`conf/dev-layout.json` | 生成的 agent 配置与路径清单 |
| `hot/classes/`、`hot/sync-manifest.json` | 热替换类目录与最近一次同步清单（`hot/.staging` 仅同步期间存在） |
| `logs/hotswap-agent.log` | HSA 运行日志（`LOGGER=info`，追加写） |
| `prism-dev/` | 隔离的 Prism 数据根（`libraries`/`assets` 为 junction；见 §8） |
| `prism-dev/instances/RTS-Foreman-HotDev/` | dev 实例（自己的 `instance.cfg`、UUID、saves/config 副本；`mods` junction 到正式 mods） |
| `_selftest/`、`_tools/`、`verification.txt` | 探针工作区、下载/检查日志、验证记录 |

## 3. 版本、下载与哈希

已下载并校验（位于 `.work/hot-deploy/downloads/`；脚本**不会自动联网下载**，缺失时会报错并打印下面的 URL/哈希）：

| 组件 | 版本/文件 | 大小 | SHA256 | 来源 URL |
| --- | --- | --- | --- | --- |
| JetBrains Runtime | JBR **25.0.4.1** + build 635.79，`jbr-25.0.4.1-windows-x64-b635.79.zip` | 100,826,831 B | `01C74E5F1B7AF1F69650F703DDD28E48009CDA5B1BA41E09E43011CE520A98C4` | `https://cache-redirector.jetbrains.com/intellij-jbr/jbr-25.0.4.1-windows-x64-b635.79.zip` |
| HotSwapAgent | RELEASE-2.0.3，`hotswap-agent-2.0.3.jar` | 1,990,984 B | `4EF49724B7D8523536D2E2A7310F827F4DB9F4FED3489224E05D7BF87F0594F9` | `https://github.com/HotswapProjects/HotswapAgent/releases/download/RELEASE-2.0.3/hotswap-agent-2.0.3.jar` |

- JBR zip SHA512（与 JetBrains 发布的 `.checksum` 一致）：`170B8FF48B7855CCAAAA2E87CBE832BBA1DF0F1875B46496A74E09777D1969A90B62A01E2B3406DFB9C8470739E126722907187C28A1472FF1D6A395A5607D58`。
- JBR 解压后 `release`：`JAVA_VERSION="25.0.4.1"`、`IMPLEMENTOR="JetBrains s.r.o."`、`IMPLEMENTOR_VERSION="JBR-25.0.4.1+1-635.79-nomod"`。**vanilla JBR 没有 `javap`**，验证 SRG 名请用任意 JDK 17/21 的 `javap`（本机 `C:\Users\10067\.jdks\openjdk-21.0.2\bin\javap.exe`）。
- **注意**：该 release jar 的 `META-INF/MANIFEST.MF` 里 `Implementation-Version` 写的是 `2.0.4-SNAPSHOT`（release tag 仍是 `RELEASE-2.0.3`，哈希与 GitHub asset digest 一致，启动日志也显示 `2.0.4-SNAPSHOT`）。不是下错文件。
- 实例自带的 UniMixins：`+unimixins-all-1.7.10-0.3.1.jar`，SHA256 `AD0EA4F92DAF7BF7EC5C10E16258425E47929126954AEA5D80DF69CE26CD7318`（Manifest：`Premain-Class: org.spongepowered.tools.agent.MixinAgent`、`Implementation-Version: 0.15.6+mixin.0.8.7`）。
- 本机 `curl.exe` / `Invoke-WebRequest` 走代理时 TLS 报 `SEC_E_NO_CREDENTIALS`，所以下载是用 `.work/hot-deploy/_tools/Download.java`（JDK `HttpClient` + 代理 `127.0.0.1:7897`）完成的。换机器时任何能用的下载器均可；把文件放到上表路径并核对哈希即可。
- 参考官方：GTNHGradle 2.0.33 的 `ModernJavaModule.HOTSWAP_JVM_ARGS` 为 `-XX:+AllowEnhancedClassRedefinition` + `-XX:HotswapAgent=fatjar`；`RunHotswappableMinecraftTask` 会加 `-javaagent:<unimixins jar>`。本工具在其基础上显式传 HSA 参数（原因见 §4）。

## 4. 一次性准备

在仓库根目录执行（`C:\Users\10067\Documents\gtnhrts\rts-foreman-handoff-0.0.3\rts-foreman`）。脚本未签名，若执行策略是 Restricted，用 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File ...` 运行（下文示例已带）。

### 4.1 先构建出 reobf jar（已有 `build/libs/rtsforeman-0.0.3.jar` 可跳过）

```powershell
$env:JAVA_HOME = 'C:\Users\10067\Documents\gtnhrts\rts-foreman-handoff-0.0.3\game\PrismLauncher\java\java-runtime-epsilon'
$env:GRADLE_USER_HOME = 'C:\Users\10067\Documents\gtnhrts\.work\gradle-home'
$env:JAVA_TOOL_OPTIONS = '-Djava.net.preferIPv4Stack=true'
.\gradlew.bat build --no-daemon -Porg.gradle.java.installations.paths=C:/Users/10067/Documents/gtnhrts/rts-foreman-handoff-0.0.3/game/PrismLauncher/java/java-runtime-epsilon,C:/Users/10067/.jdks/corretto-17.0.11
```

首次约 6 分钟，增量约 40 秒。`build/libs/rtsforeman-0.0.3.jar` 是 reobf 产物；**不要**拿 `-dev.jar` 或 `build/classes` 做热部署。不要在别人正在跑 Gradle 写构建时并发执行。

### 4.2 生成隔离 dev 环境

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\hot-deploy\setup-dev-instance.ps1
```

脚本会：校验 HSA/JBR 哈希 → 解压 JBR（已存在则跳过）→ 把 HSA 复制到 JBR `lib/hotswap/hotswap-agent.jar` → 写 `conf/hotswap-agent.properties` 和 `conf/dev-layout.json` → 建 `prism-dev/`（junction `libraries`/`assets`、复制小配置/meta/icons）→ 复制实例（独立 UUID、`.minecraft` 除 `mods`/`logs` 外的真实副本；`mods` 用 junction；`saves` 是真实副本）→ 写 dev `instance.cfg` → 自动执行首次 `sync-hot-classes.ps1`。

常用参数：

| 参数 | 含义 |
| --- | --- |
| `-DryRun` | 只打印计划，不写文件（已验证） |
| `-Force` | 删除并重建 dev 实例（先把 junction 安全解除；不跟随、不删除正式目录）。dev 实例在跑时拒绝 |
| `-SkipDevInstance` | 只准备 JBR/HSA/conf/hot，不复制实例 |
| `-NoSaves` | 不复制 `saves/`（dev 从空存档开始） |
| `-CopyMods` | copy `mods/`（多占约 555 MB）而不是 junction |
| `-ShareAccounts` | 把 dev `accounts.json` 硬链接到正式 `accounts.json`（不读取内容；见 §8 风险）。默认关 |
| `-NoInitialSync` | 不自动跑首次同步 |
| `-WorkRoot` / `-PrismRoot` / `-SourceInstance` / `-DevInstance` / `-UniMixinsJar` | 覆盖默认路径/名称 |

**幂等**：再次运行不会重抄存档、不会重建实例；只刷新 JBR/HSA 校验、`hotswap-agent.properties`、layout。要重新取得正式存档快照用 `-Force`（会丢 dev 存档改动）。

**存档快照注意**：若执行时正式游戏还在运行（本次就是：正式 saves 文件在复制期间仍有写入），复制到的是读取时刻的近似快照，可能有个别文件不同步；脚本不会写正式存档。想要干净基线，等正式游戏完全退出后重跑 `-Force`。

### 4.3 首次登录并启动 dev 实例

默认**不复制账号**（`accounts.json` 的内容不被读取）。首次：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\hot-deploy\launch-dev-instance.ps1 -OpenLauncher
```

会在**独立数据根** `prism-dev` 上打开 Prism（不是正在玩的那个窗口的数据）：在 dev Prism 里登录账号，然后在实例列表点 **RTS Foreman HotDev** 启动。

之后可直接用 CLI 启动（Prism `-d <dev root> --launch RTS-Foreman-HotDev`）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\hot-deploy\launch-dev-instance.ps1
```

脚本默认在检测到正式或 dev 游戏 Java 进程时拒绝启动（`-Force` 可覆盖，`-DryRun` 只打印）。**本机 PowerShell 无法读进程命令行**（Win32_Process 拒绝访问），此时脚本会明确提示"无法检查，请自行确认"，不会误报为安全。启动前请确认正式游戏已完全退出（也避免两个 Minecraft 同时抢账号/CPU）。

> 如果 `--launch` CLI 在你的 Prism 版本上不工作（未实测），始终可用 `-OpenLauncher` 从 GUI 启动，效果相同。

## 5. 启动参数（已由 setup 写进 dev `instance.cfg`）

`setup-dev-instance.ps1` 生成的 `JvmArgs`（路径按本机实际生成；`$\{work}`=`C:/Users/10067/Documents/gtnhrts/.work/hot-deploy`）：

```
-XX:+AllowEnhancedClassRedefinition
-javaagent:${work}/downloads/hotswap-agent-2.0.3.jar=autoHotswap=true,propertiesFilePath=${work}/conf/hotswap-agent.properties,LOGGER=info
--add-exports=java.base/jdk.internal.loader=ALL-UNNAMED
--add-opens=java.base/jdk.internal.loader=ALL-UNNAMED
--add-opens=java.base/java.net=ALL-UNNAMED
--add-opens=java.base/java.lang=ALL-UNNAMED
-javaagent:<正式 mods>/+unimixins-all-1.7.10-0.3.1.jar
```

另外实例配置设置：`JavaPath=<JBR>/bin/javaw.exe`、`AutomaticJava=false`、`OverrideJavaLocation=true`、`OverrideJavaArgs=true`、`ShowConsole=true`；内存等沿用源实例（`MaxMemAlloc=4096` 等）。

逐项说明：

- `-XX:+AllowEnhancedClassRedefinition`：JBR 的 DCEVM 能力，允许增删方法/字段等结构重定义（不只是方法体）。
- `-javaagent:hotswap-agent-2.0.3.jar=autoHotswap=true,propertiesFilePath=...,LOGGER=info`：HSA 2.0.3 的 `autoHotswap` / 外部配置文件只能通过 **agent 参数**传入（源码 `HotswapAgent.parseArgs` 只认 `autoHotswap`、`propertiesFilePath`、`LOGGER`、`disablePlugin`）。`lib/hotswap/hotswap-agent.jar` 仍已安装，便于使用官方 `-XX:HotswapAgent=fatjar` 路径，但**不要两种方式同时用**（会加载两次 agent）。
- 4 个模块参数**必需**（已在 JBR 25.0.4.1 上复现缺少即失败）：
  - 缺 `--add-exports/--add-opens ... jdk.internal.loader`：HSA 在设置 `extraClasspath` 时加载 `URLClassPathHelper` 会抛 `IllegalAccessError: ... jdk.internal.loader.URLClassPath ... does not export`，agent 启动失败；
  - 缺 `--add-opens=java.base/java.net=ALL-UNNAMED`：HSA 给 `URLClassLoader`（Forge `LaunchClassLoader` 的父类）替换 `ucp` 时抛 `InaccessibleObjectException`，`extraClasspath` 无法前置到 mod 类加载器；
  - `--add-opens=java.base/java.lang=ALL-UNNAMED`：Javassist 代理定义所需。
- `-javaagent:<unimixins>`：UniMixins 的 `MixinAgent`（Manifest 中 `Premain-Class`）在 premain 中设置 `mixin.hotSwap=true`，用于 Mixin 热交换（未在游戏内实测，见 §10）。
- `hotswap-agent.properties`（ASCII、无 BOM、正斜杠路径）关键内容：

```
extraClasspath=C:/Users/10067/Documents/gtnhrts/.work/hot-deploy/hot/classes
autoHotswap=true
LOGGER=info
LOGFILE=C:/Users/10067/Documents/gtnhrts/.work/hot-deploy/logs/hotswap-agent.log
LOGFILE.append=true
```

- 只有 `autoHotswap` 打开还不行：HSA 通过 `extraClasspath` 的目录注册 NIO 监听；`hot/classes` 必须存在且在启动时至少已有类（所以**首次 sync 要在启动前**）。
- 这些参数只出现在 dev 副本的 `instance.cfg`；正式实例的配置/启动参数未被修改。

## 6. 日常用法与验证

### 6.1 循环

```powershell
# 1) 改 src/...（Java）
# 2) 构建（示例命令同 §4.1；已有环境变量时只需 .\gradlew.bat build --no-daemon -P...）
# 3) 同步（幂等；只改变化的类）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\hot-deploy\sync-hot-classes.ps1 -ListChanged
# 4) 看日志
Get-Content .\.work\hot-deploy\logs\hotswap-agent.log -Tail 30
```

`sync-hot-classes.ps1` 参数：`-Jar <path>`（默认 `build/libs/rtsforeman-0.0.3.jar`，否则找唯一非 `-dev/-sources` jar）、`-DryRun`（解包+校验+diff，不动 `hot/classes`、安全）、`-Clean`（清空 `hot/classes` 全量重放；**仅游戏关闭时**）、`-NoSrgCheck`（不推荐）、`-Force`（绕过运行中保护，风险自负）、`-ListChanged`。

同步行为：

- 首次 / `hot/classes` 为空：把全部 `.class` 放入 `hot/classes`（本次 18 个）。
- 之后：**只 Move 新增/变化的 `.class`**（同卷 rename → HSA 不会读到半截文件）；未变化的不动 → 不产生事件、不触发无谓 redefine。
- jar 里消失的类：从 `hot/classes` 删除；JVM 里已加载的不会卸载（需重启）。
- 0 变化：明确打印 `Already in sync`，不写任何类。
- 每次写 `hot/sync-manifest.json`（jar SHA256/大小/时间、added/changed/removed/applied、SRG 计数）。
- 守卫：若读到 dev 游戏进程且是首次/`-Clean`，默认拒绝（除非 `-Force`）。

### 6.2 一次成功的自动热替换长什么样

`logs/hotswap-agent.log` 中应有（`LOGGER=info`；若没有，可把 properties 里 `LOGGER.org.hotswap.agent.plugin.hotswapper=debug` 打开后重启 dev）：

```
... INFO ... (org.hotswap.agent.HotswapAgent) - Loading Hotswap agent 2.0.4-SNAPSHOT - unlimited runtime class redefinition.
... RELOAD (org.hotswap.agent.config.PluginManager) - Reloading classes [com.rtsforeman.xxx] (autoHotswap)
... DEBUG ... - ... reloaded classes [com.rtsforeman.xxx] (autoHotswap)
```

游戏内验证建议（首次）：

1. 启动 dev 实例，等进入存档；看 `logs/hotswap-agent.log` 有 `Loading Hotswap agent`、`HotswapperPlugin initialized`，以及 `TreeWatcherNIO - Registering directory ...hot\classes`（`LOGGER=info` 时应有这些行；本次 `-version` 冒烟只有 `Discovered plugins`/`Registering directory` 在文件里，`Loading` 行出现在控制台，因为日志文件在配置后才打开——以实际文件为准）。
2. 改一个**纯方法体**（例如 `TelemetryServer` 的 health 响应文本 / `RtsForeman` 日志），`gradlew build` → `sync-hot-classes.ps1` → 在游戏里触发（如刷新 `http://127.0.0.1:25576/rtsforeman/v1/health`，或做一次放置）。
3. 日志出现 `Reloading classes [...]` 且行为变化 → 成功。可再试结构变化（加一个 private static 方法/字段）；高风险改动见 §7。

### 6.3 fallback / 失败时

| 现象 | 处理 |
| --- | --- |
| 日志无 `Reloading classes` | 先确认日志文件非空且 HSA 启动行存在；确认 `sync` 真写了类（`-ListChanged`/manifest）；确认类在改之前**已加载**（HSA 对未加载类不发 redefine，首次用到时会从 `extraClasspath` 读新类）；确认 HSA 参数在 dev `instance.cfg` 中（重跑 setup 会重写） |
| 改的是资源/新 Mixin/启动注册/新类名等 | 重启 dev 实例（见 §7） |
| 出现 `NoSuchMethodError` / `AbstractMethodError` / 诡异 `IllegalAccessError` | 旧调用点/旧类仍缓存 → 重启 dev 实例；若仍失败，核对是否改到了被 Forge AT/coremod 改写过的类 |
| 怀疑 hot 目录脏 | **关闭 dev 游戏** → `sync-hot-classes.ps1 -Clean` → 启动 dev；或直接删 `hot/classes` 后重跑同步 |
| 想完全重来 | 关闭 dev → `setup-dev-instance.ps1 -Force`（重新复制正式存档，丢弃 dev 存档改动）→ 首次登录/启动 |
| 想回到正式游玩 | 直接退出 dev，正常用原 Prism 快捷方式启动正式实例；**热部署从未改正式实例/存档/参数** |
| dev 存档想带回正式 | 手动：两边都退出后，把 `prism-dev\instances\RTS-Foreman-HotDev\.minecraft\saves\<world>` 复制到正式 `saves\`（先备份）。工具不自动做 |

## 7. 已知**不能/不可靠**热替换的改动（需要重启 dev 实例）

| 类型 | 原因 / 行为 |
| --- | --- |
| `assets/`、`mcmod.info`、`*.lang`、HTML、Mixin JSON/refmap、`pack.mcmeta` | `sync` **只同步 `.class`**，HSA 的类监听也不会重读资源；改了请重启（或另做资源方案，当前没有） |
| 新增 Mixin 类、新增/修改 `mixins.rtsforeman.json`、改注入点/`@Mixin` 注解 | Mixin 配置在启动时解析；UniMixins `MixinAgent` 只提供有限热交换，**未在游戏内验证** → 重启 |
| 修改已有 Mixin 类（`com.rtsforeman.mixin.*`）的注入逻辑 | 类文件在 hot 目录里，理论上可 redefine；但 Mixin 生成/改写过的目标类与 `MixinAgent` 重转换交互未验证 → 建议重启 |
| 新增类（首次加载前） | 理论上 `extraClasspath` 已前置到 `LaunchClassLoader`（其 `getClassBytes` 用 `findResource`），未加载的新类可以读到；但若该类名之前被 `Class.forName` 失败过（`LaunchClassLoader.negativeResourceCache`）或由其他类加载器加载 → 仍找不到，需重启 |
| 删除/重命名类、方法、字段；改公开签名 | 已加载类无法卸载；旧调用点会 `NoSuchMethodError`/`NoClassDefFoundError`；删除的类已加载实例仍在 → 重启 |
| 改 `@Mod` 元数据、mod id/version、dependencies、`@EventHandler`/`@SubscribeEvent` 注册、命令/网络通道/配置注册 | 这些在 `preInit`/`init`/`postInit` 或启动扫描时一次性注册，热替换不会重新执行启动流程 → 重启 |
| 改 `static final` 常量（编译期常量会被内联进调用方） | 调用方字节码不变则看不到新值；改调用方后可能部分生效，不可靠 → 重启验证 |
| 改枚举/record 式结构、序列化格式、类层次/接口列表、字段类型 | JBR DCEVM 对部分结构变更可 redefine，但旧实例/旧句柄/序列化兼容风险高；尤其影响 Mixin/GTNH 数据 → 重启 |
| Mixin 目标类（`net.minecraft.*`、`gtnhrts` 等外部类） | 不在 `hot/classes` 中 → 本工具不热更；改注入结果需重启 |
| 被核心模组/访问转换器（AT）改写的类、依赖 JIT 常量折叠的热点 | HSA 用 jar 原始字节 redefine，可能丢掉加载期转换；出现 `IllegalAccessError`/行为异常就重启 |
| 依赖启动时读取的配置项/语言条目/注册表 | 代码热更了但启动期数据没有重建 → 重启 |

**策略建议**：日常只热更 `com.rtsforeman.*` 的**方法体/局部逻辑**（以及谨慎的小范围结构变化）；每个功能批次完成后重启一次 dev 实例做“干净启动”验证，避免热替换状态掩盖启动期问题。

## 8. 安全隔离与回滚

### 8.1 目录与写入边界

- 脚本/生成物只写：`<repo>/tools/hot-deploy/**`（脚本/README/selftest 源码）和 `<workspace>/.work/hot-deploy/**`。
- **正式 Prism 根只读引用**：`prismlauncher.exe`（只作为程序执行）、`libraries`、`assets`、`icons`、`meta` 等只读复制/ junction 目标、正式实例 `instance.cfg`/`mmc-pack.json`（只读复制）、`.minecraft` 内容（只读复制/ junction 目标）、`+unimixins-all-1.7.10-0.3.1.jar`（只读作为 `-javaagent`）。
- 正式 `instance.cfg` 的 mtime 在本次验证时仍为 `2026-12-22T18:39:00`（早于工具运行）；正式 `mods` 最新 mtime `19:06:38`；正式 saves 在工具复制期间仍有正式游戏写入（`19:35:24`），所以**正式存档没被脚本修改**，但 dev 副本是该时刻的读快照。
- dev 副本写操作仅发生在其内部：
  - **junction（共享、勿在 dev 里增删）**：`prism-dev\libraries` → 正式 `libraries`；`prism-dev\assets` → 正式 `assets`；`RTS-Foreman-HotDev\.minecraft\mods` → 正式 `.minecraft\mods`（本次 555 MB 不重复；`-CopyMods` 可改为复制）。
  - **真实复制（dev 独立）**：实例根文件（`instance.cfg` 为生成、`mmc-pack.json`、`gtnh_icon.png` 等）、`.minecraft` 除 `mods`/`logs` 外全部内容，包括 `saves/`（3 个世界，均验证非 reparse point）、`config/`（约 326 MB）、`journeymap/`、`resourcepacks/`、`backups/` 等；`logs/` 为空新建。dev copy 共约 511 MB。
  - `conf/`、`hot/`、`logs/` 为工具自身状态。
- 账号：`accounts.json` **不读取、不复制**。`-ShareAccounts` 时仅创建 NTFS 硬链接（不读内容）。注意：硬链接意味着 dev Prism 刷新 token/改账号会原地改到正式 `accounts.json`；只建议临时使用，或干脆用 `-OpenLauncher` 重新登录。

### 8.2 清理 / 回滚

1. 关闭 dev 游戏与 dev Prism 窗口（正式游戏无需关闭）。
2. **先解除 junction**（它们指向正式数据；不要直接对 `prism-dev` 做 `Remove-Item -Recurse` / 资源管理器整目录删除，旧工具可能跟随 junction 删到正式文件）：

```powershell
$w = 'C:\Users\10067\Documents\gtnhrts\.work\hot-deploy'
# 只删链接本身；目标（正式目录）不受影响
[IO.Directory]::Delete("$w\prism-dev\libraries", $false)
[IO.Directory]::Delete("$w\prism-dev\assets", $false)
[IO.Directory]::Delete("$w\prism-dev\instances\RTS-Foreman-HotDev\.minecraft\mods", $false)
# 确认上面 3 个路径已不是目录后，再删除整个工作区（丢弃 dev 存档/热目录/下载）
Remove-Item -LiteralPath $w -Recurse -Force
```

（`setup -Force` 内部用 `Remove-HotDeployTreeSafely`：先非递归解除 reparse point，再删真实目录，不会跟随 junction。）

3. 回滚代码行为：重启 dev 实例即恢复为 `mods` 里的基础 jar 行为（或 `sync -Clean` 重置 hot 目录；关闭游戏后做）。正式实例从不参与热部署，无需回滚。
4. 回滚正式存档：不需要；脚本没有写正式存档。若曾手动把 dev 存档复制回正式，请用事先备份恢复。

### 8.3 仓库注意（未改 `.gitignore`）

本仓库 `.gitignore` 的 Windows 段忽略 `*.ps1`；需由维护者加入例外（本次未改）：

```gitignore
!tools/hot-deploy/*.ps1
```

`selftest/**/*.java` 与 `README.md` 不受影响。`.work/` 在工作区根目录（仓库外），不被提交。

## 9. 故障排查

| 现象 | 原因/处理 |
| --- | --- |
| `无法加载文件 ... 未进行数字签名` / `PSSecurityException` | 执行策略；用 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File ...` |
| setup 报 `JBR 25 is not available yet` / HSA 缺失 | 按 §3 URL 下载到 `.work/hot-deploy/downloads/`，核对 SHA256 后重跑 |
| HSA 启动即失败：`IllegalAccessError ... jdk.internal.loader.URLClassPath ... does not export` | dev `instance.cfg` 缺 `--add-exports/--add-opens java.base/jdk.internal.loader=ALL-UNNAMED`；重跑 setup 重写 cfg（本次已复现并修复） |
| `InaccessibleObjectException ... URLClassLoader.ucp ... does not "opens java.net"` | 缺 `--add-opens=java.base/java.net=ALL-UNNAMED`；见 §5 |
| `logs/hotswap-agent.log` 不存在/为空 | 确认 `conf/hotswap-agent.properties` 与 `logs/` 存在；确认启动的是 dev 实例（JBR 的 `javaw.exe`）；重跑 setup；`ShowConsole=true` 时控制台也能看到 HSA 输出 |
| 日志 `... JdkPlugin - flushBeanIntrospectorCaches() ...` / `flushObjectStreamCaches() ...` | JDK 25 下 HSA 的 JDK 插件清理缓存失败；**本次合成探针中该错误未阻止 redefine 成功**，可忽略（日志会有一条 ERROR） |
| 日志有 `Class ... not loaded yet, no need for autoHotswap` | 类还没被加载；等首次使用（会从 `extraClasspath` 取新类）或重启 |
| `sync` 报 `No SRG field_/func_ markers` | 指到了 MCP/dev jar 或构建产物不对；用 reobf 的 `build/libs/rtsforeman-0.0.3.jar` |
| `sync` 报 `Refusing ... -dev.jar/-sources.jar` | 同上 |
| `launch` 报 `No account configured in the dev Prism root` | 首跑用 `-OpenLauncher` 在 dev Prism 登录，或 setup 加 `-ShareAccounts` |
| `launch` 说进程检测不可用 | Win32_Process 权限不足（本机如此）；自行确认正式游戏已退出，再启动 |
| Prism 窗口打开但 `--launch` 不启动 dev 实例 | 用 `-OpenLauncher` 从 GUI 点 `RTS Foreman HotDev`（CLI 未实测） |
| 游戏启动崩溃/黑屏（`-XX:+AllowEnhancedClassRedefinition`、HSA 或 JBR 与 lwjgl3ify 冲突） | 未在游戏内验证；退出 dev，先只保留 `-XX:+AllowEnhancedClassRedefinition` + HSA（不传 autoHotswap/extraClasspath）确认能启动，再逐项加回；正式实例不受影响 |
| 构建失败/网络问题 | 与本工具无关：用 §4.1 环境；不要并行 Gradle；不要清 `gradle-home` 缓存 |

## 10. 已做验证 vs. 仍需游戏内验证

**已执行（原始输出见 `.work/hot-deploy/verification.txt` 及 `_tools/`、`_selftest/`、`logs/`）**

- 4 个 `.ps1` 的 PowerShell AST 语法检查：0 错误；`setup -DryRun`、`sync -DryRun`、`launch -OpenLauncher -DryRun` 全部 exit 0；`launch -DryRun`（无账号）按预期提示并 exit 1。
- 实际 `setup-dev-instance.ps1`：exit 0；JBR/HSA 哈希校验通过；dev copy 511 MB、3 个 saves 为真实副本；3 个 junction 目标正确；正式 `instance.cfg` mtime 未变。
- 实际 `sync-hot-classes.ps1`：18 个 `.class` 从 reobf jar（64,063 B，SHA256 `2E3AAF...DBE2E`）写入 `hot/classes`；SRG 检查 50 个 marker / 5 个类；`javap` 显示 `Minecraft.func_71410_x`、`Minecraft.field_71441_e`。第二次同步：`0 added, 0 changed, 0 removed, 18 unchanged` → `Already in sync`（幂等）。
- **真实启动参数链**：从 dev `instance.cfg` 读取 `JvmArgs` 跑 JBR `java ... -version`：exit 0；JBR `25.0.4.1`；HSA 日志显示 `Loading Hotswap agent 2.0.4-SNAPSHOT`、`HotswapperPlugin initialized`、`TreeWatcherNIO ... Registering directory ...\hot\classes`；UniMixins javaagent 也正常加载。未启动游戏。
- **合成探针（JBR 25.0.4.1 + HSA 2.0.3 + URLClassLoader，无 Forge/Mixin）**：V1 = `v1`，把 V2 的 `ModTarget.class` 放进被监听 hot 目录后，同一 JVM 内变为 `v2:42`，且新增静态方法 `added()` 可反射调用返回 `added-in-v2` → `PROBE RESULT=PASS`。同时验证：不加 `--add-opens=java.base/java.net=ALL-UNNAMED` 时 HSA 无法给子 `URLClassLoader` 前置 `extraClasspath`（报错），加上后成功（`Added extraClassPath URLs ... to classLoader java.net.URLClassLoader`）。日志里 `JdkPlugin flush...` 报错不影响 PASS。源码在 `tools/hot-deploy/selftest/`，原始输出在 `_selftest/logs/probe-out2.txt`。
- 未启动任何 Prism/Minecraft 进程，未杀进程，未改正式实例/存档/环境变量/系统 Java；`.gitignore` 未改。

**仍需你在游戏内确认（本次没有做）**

1. Forge 1.7.10 `LaunchClassLoader` 下 HSA 的 `extraClasspath` 前置、watcher 注册与 `redefineClasses` 是否按预期工作（合成探针只用了普通 `URLClassLoader`；LaunchClassLoader 的 `getClassBytes` 走 `findResource`，结构上兼容，但未实测）。
2. Prism `-d <dev root> --launch <id>` CLI 行为、dev Prism 首次账号登录、dev 实例完整启动（含 lwjgl3ify/Java 25 启动参数、JBR 25 与 GTNH 2.9.3 的兼容性）。
3. UniMixins `MixinAgent` + HSA 同时存在时 Mixin 类/目标类的热替换效果与稳定性；Mixin 注解/配置/新 Mixin 是否确实需要重启。
4. `rtsforeman` 中哪些类适合热替换、真实游戏里一次性 redefine 多类的耗时/卡顿/风险（建议一次只改 1–2 个方法体验证）。
5. 在正式游戏运行时复制的 saves 快照是否完整（建议正式游戏关闭后重新 `-Force` 取一份干净 dev 存档）。
6. HSA 2.0.3 jar（Manifest `2.0.4-SNAPSHOT`）在真实 Forge 环境是否有其他插件误触发/副作用；必要时在 properties 里加 `disabledPlugins=...` 精简（默认为空）。

**任务约束说明**：本次严格未启动/重启游戏或 Prism、未杀游戏进程、未修改正式实例。所有"已实测"均为 game-free 验证；"游戏内可用"需按 §6 首次验证。
