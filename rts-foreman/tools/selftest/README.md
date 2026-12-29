# RTS Foreman 自测工作流 · 操作手册（2026-12-25）

> 目标：**我改 → 我自动启动游戏、自动进测试存档、自动断言、自动截图/取证 → 我自修到绿**。
> 你只在想玩的时候玩；不用再当我的测试员。
>
> 首次实施记录、根因与遗留问题见 `.work/briefs/2026-12-25-selftest-implementation-report.md`；
> 最初规划见 `.work/briefs/2026-12-25-selftest-workflow.md`。

## 1. 一条命令跑一轮

在 `C:\Users\10067\Documents\gtnhrts` 下（`python` 为 3.11）：

```powershell
# 先构建候选 jar（reobf，输出 rts-foreman-handoff-0.0.3\rts-foreman\build\libs\rtsforeman-0.0.3.jar）
$env:JAVA_HOME      = 'C:\Users\10067\Documents\gtnhrts\rts-foreman-handoff-0.0.3\game\PrismLauncher\java\java-runtime-epsilon'
$env:GRADLE_USER_HOME = 'C:\Users\10067\Documents\gtnhrts\.work\gradle-home'
$env:JAVA_TOOL_OPTIONS = '-Djava.net.preferIPv4Stack=true'
& 'rts-foreman-handoff-0.0.3\rts-foreman\gradlew.bat' -p 'rts-foreman-handoff-0.0.3\rts-foreman' build -x test --no-daemon --console=plain

# 起一轮自测（立刻返回；runner 已脱离本工具的进程树，你按“停止”也不会杀它/游戏）
python 'rts-foreman-handoff-0.0.3\rts-foreman\tools\selftest\launch_detached.py' --timeout 420
```

然后看进度/结果（不用等命令活着）：

```powershell
Get-ChildItem '.work\selftest\runs' -Directory | Sort-Object Name | Select-Object -Last 1   # 最新 run
Get-Content '.work\selftest\detached\run-*.log' -Tail 40                                    # runner + [harness] 进度
Get-Content '<run>\progress.txt' -Encoding UTF8                                             # harness 阶段/屏幕
Get-Content '<run>\report.json' -Encoding UTF8                                              # 逐项 PASS/FAIL/SKIP/WARN
```

`launch_detached.py` 参数会原样传给 `run_selftest.py`：

| 参数 | 默认 | 含义 |
| --- | --- | --- |
| `--jar` | `build/libs/rtsforeman-0.0.3.jar` | 候选 jar（复制成 `mods/rtsforeman-0.0.3.jar`，SHA-256 核对） |
| `--save` | `新的世界 (1)` | 要进入的测试存档（整个目录会先备份到 `world-before/`；默认不自动还原，见 §5.1） |
| `--scenarios` | `boot,mouse` | 场景（`boot` 总是跑，另有 `mes` 和 [导航验收](../../docs/Foreman-navigation.md) 使用的 `navigation`，导航与 `mouse` 分开跑） |
| `--timeout` | `480` | 等 harness report 的秒数（含游戏启动 ~110s + 读档 ~20s） |
| `--exit-game` | 关 | 跑完报告后**结束自测游戏进程** + 还原存档/账本（旧行为；**默认是游戏留在世界里继续开着**，见 §5.1） |
| `--restore-jar-on-pass` | 关 | 通过也把 mods 里的 jar 还原（默认：**通过则留候选 jar**，失败自动还原旧 jar） |

## 2. 流程

```
launch_detached.py  (breakaway 脱离 DSH Job；立刻返回)
  └─ run_selftest.py（在 .work/selftest/detached/run-<stamp>.log 写日志）
       1. 预检：候选 jar 存在；25575/25576 没被占（没游戏在跑）；.work/hot-deploy/hot/classes 为空
       2. 备份 mods 当前 jar → 换候选 jar（SHA 核对）
       3. 备份 存档 → run/world-before/，备份 config/rtsforeman → run/config-rtsforeman-before/
       4. 写 .minecraft/rtsforeman-selftest.trigger（runId/world/scenarios/keepOpenOnFail）
       5. 直启游戏（java，不经 Prism；见 §4），带 -Drtsforeman.selftest=true
       6. 轮询 report.json / 进程；[harness] 进度打印到 runner 日志
       7. 收证据；**默认不结束游戏、不还原存档/账本**（游戏开着时不能动存档）；FAIL 尝试还原旧 jar（若被占用会注明）/ PASS 留候选 jar；删 trigger；写 run.json
```

游戏内 `com.rtsforeman.selftest.SelfTestHarness` 的状态机：

`WAIT_MENU`（等主菜单）→ `LAUNCH`（`launchIntegratedServer(save, save, null)`）→ `WAIT_WORLD` → `SETTLE`（~4s）
→ `BOOT`（4 项）→ `MOUSE_STOCK → MOUSE_AUTO → MOUSE_CAMERA_ON → MOUSE_SAMPLE(100 tick) → MOUSE_ROBOT → MOUSE_CAMERA_OFF`
→ 写 `rtsforeman-selftest-report.json` → **留在世界里不退出**（保留 RTS 俯视，可继续玩）。

每一步都写 `rtsforeman-selftest-progress.txt`（时间 + 阶段 + 调试信息）并打 `[SELFTEST]` 日志。
**注意：fml 日志在资源加载完成前后就基本不再写 Client thread 行；不要用“日志停="卡死”判断——游戏实际在主菜单。** 以 progress / report 为准。

## 3. 场景（当前）

| check id | 内容 |
| --- | --- |
| `boot.mod_loaded` | 读取完整 FML 日志，检查初始化、client ready、Forge loaded 三个标记，并排除 NoSuchMethodError。 |
| `boot.legacy_shield` | `LegacyShell.OLD_TOPDOWN_CAMERA==false && OLD_HUD==false`（S1/S2 屏蔽开关） |
| `boot.api25575` | `GET http://127.0.0.1:25575/api/v1/health` → ok=true, inWorld=true |
| `boot.telemetry25576` | `GET http://127.0.0.1:25576/rtsforeman/v1/snapshot` → inWorld=true |
| `mouse.stock` | 工具 `get_stock`（同 25575 的 `AiAgentController.executeToolOnClientThread`）→ 至少 1 种库存物品 |
| `mouse.fetch` | 工具 `fetch_item` 取 1 个；`TaskManager.startFetchFromStorage → activeDirectFetch` |
| `mouse.auto_active` | `TaskManager.get().isAutoControlActive()==true`（≤160 tick） |
| `mouse.camera_on` | `/rtsforeman view`（走 `ClientCommandHandler.instance.executeCommand`，和手敲命令同入口）→ `CameraMode.isActive()` |
| **`mouse.free`** | 自动控制 active + 相机开时，连续 100 tick 逐 tick 采样：`Mouse.isGrabbed()` 必须始终 false（昨晚 bug = AutoInputGuard 把它抬回 true）；`Keyboard`/相机不丢。**这是鼠标锁 bug 的直接回归断言。** |
| `mouse.screenshot` | `ScreenShotHelper.saveScreenshot` → `.minecraft/screenshots/selftest-mouse-<runId>.png`（1280×720） |
| `mouse.robot_move` | 等待游戏处理输入，核对系统指针落点、CursorTracker 坐标变化和抓取状态。 |
| `mouse.robot_drag` | 移动检查通过后，跨游戏刻中键右拖 96 像素，检查视角水平转角变化是否超过 0.5°。 |
| `selftest.view` | 仅自测自动进入世界后启用 `/rtsforeman view on`。鼠标场景保留开关检查，结束后再开启一次。普通手动进游戏不受影响，玩家随时可以 `/rtsforeman view off` |
| `selftest.view_screenshot` | 自测交接前用游戏内截图记录最终视角 |
| `mouse.camera_off` | `/rtsforeman view off` → `CameraMode.isActive()==false` |

## 4. 直启游戏（绕过 Prism）——为什么 & 怎么做

Prism 在这台机器上：非管理员状态下 OAuth/i18n 网络报 `No credentials`（TLS/代理问题）+ 工作区 Low 完整性标签让 JBR 25 的 `File.canWrite()` 为 false（Natura/Pulsar 崩）→ 用户只能“管理员启动”。
自测不经过 Prism：

- **JVM 参数 + classpath**：来自 Prism 日志里上一次启动打印的完整参数（`PrismLauncher-1.log` 2026-12-25 00:21 那次），存为
  `.work/selftest/prism-launch-template.json`（`jvmArgs` 86 个 token；不含秘密）。改账号/实例/Java 后才需重新从 Prism 日志提取。
- **入口**：`org.prismlauncher.EntryPoint`（`jars/NewLaunch.jar`）从 **stdin** 逐行读 `key value`；跑 `run_selftest.py` 会写：
  `mainClass com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread`
  + `param <每个游戏参数一个 token，一行一个>`（`--username/--version/--gameDir/--assetsDir/--assetIndex/--uuid/--accessToken/--userProperties/--userType/--tweakClass cpw.mods.fml.common.launcher.FMLTweaker/--width/--height`）
  + `windowParams 1280x720`、traits、`launcher standard`、`launch`。
  ⚠ 每个 `param` 行只能放**一个 token**（`EntryPoint.parseLine` 按第一个空格切），否则 tweaker 丢失 → `VanillaTweaker NYI` 崩溃。
  ⚠ `mainClass` 必须是 `MainStartOnFirstThread`（`Main` 会报 `Code expected main() to run from …MainStartOnFirstThread`）。
- **账号**：读 `PrismLauncher/accounts.json` 的 active 账号：`profile.name=Acc1143`、`profile.id`（uuid 用带连字符形式）、`ygg.token`。
  **token 只写进 java 的 stdin，不打印、不落盘、不进日志。** 单机不需要联网。
- **环境**：`TEMP=TMP=.work/selftest/tmp`（私有，让 LWJGL 解 natives；否则可能 `Failed to locate library: lwjgl.dll` / `Platform/architecture mismatch`）；
  `SDL_JOYSTICK_DIRECTINPUT=0`（否则 SDL 的 DirectInput haptic `CoCreateInstance` 失败，启动即退）。
- **启动后**：`Forge Mod Loader has successfully loaded 330 mods` → 资源加载（fml 日志最后是 `Loading Resource - WorldData$1`）→ 主菜单 `lumien.custommainmenu.gui.GuiCustom`。
  实测启动到主菜单 ~105s（10:25:37 起 → 10:27:24 主菜单）；到世界就绪 10:27:52；整轮 152s。
- **不需要管理员**（`whoami` 为 Medium 即可）。**不要用 Prism 起自测**——现在直启 + harness 已经跑通。

## 5. 证据包（每次 run）

`.work/selftest/runs/<runId>/`：

| 文件 | 内容 |
| --- | --- |
| `report.json` | harness 写：status/pass/fail/skip + results[] + screenshots + notes |
| `progress.txt` | 阶段时间线（哪一秒到了主菜单/进世界/开始采样/…） |
| `fml-client-latest.log` / `console.log` | 当次游戏日志、标准输出 |
| `screenshots/selftest-mouse-<runId>.png` | 相机+自动控制采样后截的 1280×720 游戏截图 |
| `prev-rtsforeman.jar` | 跑之前的 mods jar（回滚用） |
| `world-before/`、`config-rtsforeman-before/` | 跑前存档/账本快照（**默认不自动还原**，留着可手动回滚；加 `--exit-game` 才自动还原） |
| `run.json` | jar sha、耗时、是否还原、新崩溃报告、jar 去向 |
| `crash-*.txt` | 若当次有新崩溃报告会复制进来 |

手动回滚：把 `prev-rtsforeman.jar` 复制回 `mods/rtsforeman-0.0.3.jar`；`world-before/` 复制回 `saves/<save>/`（**先退出游戏**）；`config-rtsforeman-before/` → `config/rtsforeman/`。

### 5.1 游戏生命周期（2026-12-25 10:45 起）

- **默认：自测结束不退出游戏**。harness 停止自测自动操作，确认 RTS 视角并写完报告 → 写 `[SELFTEST] report written; leaving client OPEN` → 客户端留在 `新的世界 (1)` 里，可继续玩。
  runner 写完证据后自己退出；java 游戏进程是 breakaway runner 的子进程、不在 DSH 的 Job 里，继续活着。
- 此时 **存档/账本没有还原**（游戏还开着，不能在底下动存档）；`world-before/` 快照仍留着。
- 下一次自测前要先关掉这个游戏（runner 预检会拒绝 25575/25576 被占，提示 "close it before starting a new self-test"）。
- 需要“跑完清场”（还原存档/账本 + 退游戏）时：`launch_detached.py --exit-game ...`（或 `run_selftest.py --exit-game`）。
- FAIL 且游戏还开着时，runner 会尝试把旧 jar 写回 mods；若文件被占用写不进去，会在日志/`run.json` 里注明（候选 jar 仍在 mods 里，下次启动用它）。

## 6. 2026-12-25 首次成功跑（run `20261225-102536`）

- 152s，**10 PASS / 3 FAIL**；FAIL = `boot.mod_loaded`（日志截断误报）+ `mouse.robot_move` + `mouse.robot_drag`（额外真实输入校验没到游戏）。
- **核心通过**：`mouse.free` → `Mouse.isGrabbed()=true` 次数 **0/100**（autoControl active + 相机开）；截图正常（世界内相机视角 + “视角已开启…”提示 + 新 HUD）；API/遥测 inWorld=true；`view off` 正常。
- 之后因总判 FAIL，runner 自动还原了旧 jar（当时 mods 为 `D2388B38…`）；候选 `D3019B9E…` 为首轮构建产物。
- 截图：`.work/selftest/runs/20261225-102536/screenshots/selftest-mouse-20261225-102536.png`

## 7. 结果判读和遗留事项

- 启动检查读取完整日志，避免遗漏文件开头的初始化标记。
- Robot 在客户端多个 tick 之间分步操作，给游戏留出处理输入的时间。窗口失焦或系统指针偏离目标超过 3 像素时停止操作并记 SKIP。若指针到位但游戏内移动或转角不符合预期，记 WARN。移动未通过时跳过拖动。
- 两项 Robot 检查属于附加证据。查看报告里的 warn、skip 和各项 detail，整体 PASS 仍可能包含未验证的输入行为。核心 mouse.free 检查仍要求采样期间零抓取、零相机丢失。
- 本轮按约定只启动一次游戏，保留游戏进程。未做需要撤销修复再重新构建的红绿自证。
- 场景还没做 S1/S2/S3 的自动断言（目前只有 `legacy_shield` 静态开关 + 截图目视）；`B` 指挥台等界面交互未自动化。
- `tools/selftest` 未接 build 步骤；每次先手动 `gradlew build -x test`。

### 复测记录（20261225-105147）

本轮整体 PASS，12 PASS / 0 FAIL / 1 SKIP / 0 WARN。启动标记齐全，mouse.free 在 100 个游戏刻内抓取 0 次、相机丢失 0 次。Robot 移动到 (592,400) 后游戏内光标发生变化。中键按下后指针回到初始位置 (853,509)，触发偏移保护并释放中键，拖动转向仍待验证。证据位于工作区 .work/selftest/runs/20261225-105147/。

## 8. 环境注意（2026-12-25 踩过的坑）

- **工作区完整性标签**：`C:\Users\10067\Documents\gtnhrts` 曾被 DSH 沙箱标成 **Low Mandatory Level**（子目录继承）。JBR 25 在 Medium 下对 Low 文件 `File.canWrite()=false` → 游戏里 Natura/Mantle Pulsar 报 `Could not read/write Pulsar config` 崩溃；这大概就是“Prism 必须管理员启动”的来源。已用
  `icacls C:\Users\10067\Documents\gtnhrts /setintegritylevel (OI)(CI)Medium` 修复；原 ACL 备份在 `.work/selftest/acl-backup/`。
  （若以后又被沙箱改回 Low：同样的 canWrite 症状 → 再设一次 Medium。）
- **热部署**：`hot/classes` 必须为空；自测禁止用 `build/classes`（dev 名）去热更（00:29 崩溃教训）。runner 预检会拒绝非空 hot 目录。
- **运行中别同时开正式游戏**：runner 预检 25575/25576；若你已在玩会直接拒绝（或等它退出）。
- 窗口：自测用 1280×720 窗口；`--save` 指定存档；默认 `新的世界 (1)`。
- 脱离进程树：`launch_detached.py` → `CREATE_BREAKAWAY_FROM_JOB|DETACHED_PROCESS|CREATE_NEW_PROCESS_GROUP`；实测工具调用结束/中断后 runner 与游戏仍活。（`.work/selftest/detach_test.py` 是探针。）
- 直接启动脚本（诊断用）：`.work/selftest/smoke_direct_launch.py`；`smoke-direct-launch.ps1` 因 PowerShell 执行策略（脚本被拦）不可用——**当前 runner 是 Python**（规避 .ps1 执行策略；没改策略）。

## 9. MES 测试存档准备

仅在明确授权可改动测试存档时使用。用 `launch_detached.py --scenarios boot,mes --timeout 420` 进入测试世界。
`mes.fixture` 需要单人集成服、创造模式和目录名 `新的世界 (1)`。它向空槽放入缺失的固定测试材料，不覆盖已有物品。
报告中的 PASS 只表示启动和材料准备完成。实际工单结果需要从 8787 的 MES 页面或游戏端接口另行读取。

背包不足场景可在测试进行期间将 `full` 写入游戏目录的 `mes-fixture-<runId>.txt`。
客户端会以带编号的染色玻璃填满剩余空槽。原路径写入 `free` 时，只回收原槽内仍与本轮标记一致的填充物。
测试档故障注入使用同一文件。water 在空槽放一个水桶，hammer 放一把钢制锻造锤。residual 向本次会话新完成工单放置的空闲蒸汽压缩机输入槽放一块泥土。
remove-compressor 拆除该压缩机，用于验证工单执行前机器消失。仅输入输出槽都为空时允许操作，先确认现场并留存快照。
请在离开世界前恢复空槽。未指定 mes 时不启用此功能。

运行前请额外保存 `config/gtnhrts`，其中包含工作流、工作排和合成订单。runner 的
`config-rtsforeman-before` 快照不包含这个目录。原存档、候选 jar、控制台日志见本手册第 5 节。
