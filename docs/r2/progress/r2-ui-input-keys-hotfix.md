# r2-ui-input-keys-hotfix · UI 输入键码统一为 LWJGL（跨包 hotfix）

- 状态：**DONE_WITH_CAVEAT（只修审计#1键码；未实机）· 已合入本地 rewrite-v2 @ ca03cc0a（非编号hotfix）**；最终clean `pkg/r2-ui-input-keys-hotfix @ 4d7691e7`（基61720d10；83e5a24c fix/198d251d test/4d7691e7 docs）；总控2026-12-28 fresh镜像 `compileRtsUiJava r2Check --offline --no-daemon` BUILD SUCCESSFUL1m19s：**2936 PASSED/0 FAILED=纯1419+r2Test1517**（334纯/325 r2套件bad0；P110/P111/P112/P109定向测试与真实键码回归全绿；P016全绿）；11路径=5生产（RecipeInputConsumer/RecipeTreeView/StorageInputConsumer/BuildInputConsumer/TasksInputConsumer）+5既有测试更新增真实LWJGL键回归+hotfix报告；无API/全局键位契约/P116/P075/P144/P148改。**修复**：输入消费统一org.lwjgl.input.Keyboard常量；P110搜索KEY_DOWN可打印ch/text插入并4tick去抖；P111聚焦字段按text/ch插入、Ctrl/Alt/Meta不插入、Backspace/Delete/Left/Right/Home/End/Page/导航；P112/P109 Page/Arrows/Return/Esc/Space与新键一致；旧AWT测试输入改真实LWJGL并加5真实键回归。**caveat**：未启动MC未实机；未改P107/P108（McUiScreen.keyTyped仍空/宿主只发DOWN由消费侧处理）；审计#2由hotfix1ff6abf7另已合；P113 OverlayInputConsumer:57仍用keyCode256判Esc（未在授权范围，另派最小修）；P110无Backspace/Delete/左右光标编辑分支；无独立reviewer。
- 背景（只读跨包审计 #1）：P107 真实宿主 `McUiScreen` 传 `Keyboard.getEventKey()` 的 LWJGL 键码（Esc=1/Return=28/Space=57/Back=14/Delete=211/Left=203/Right=205/Up=200/Down=208/PgUp=201/PgDn=209/Home=199/End=207），P108 `CommandBar`/`ImeHostBridge`/`ImeState`/P112 Esc/Enter 已按此；但 P110/P111 使用 AWT 键码（27/10/32/38-40 等），P112/P109 的上下/翻页仍用 AWT 33/34/38/40，导致真实客户端键盘/输入失效。同时真实宿主只发 `KEY_DOWN`（含 ch/text），P110 只在 CHAR/TEXT 插入文本，搜索框无法键入。

## 写集（5 生产 + 5 既有测试 + 本交接）

- P110 生产：`src/rtsUi/java/com/gtnhrts/rts/ui/page/recipe/RecipeInputConsumer.java`、`RecipeTreeView.java`。
- P111 生产：`src/rtsUi/java/com/gtnhrts/rts/ui/page/storage/StorageInputConsumer.java`。
- P112 生产：`src/rtsUi/java/com/gtnhrts/rts/ui/page/build/BuildInputConsumer.java`。
- P109 生产：`src/rtsUi/java/com/gtnhrts/rts/ui/page/tasks/TasksInputConsumer.java`。
- 既有测试更新/补测：`src/test/java/com/gtnhrts/rts/ui/page/recipe/{RecipeSearchTest,RecipeTreeTest}.java`、`.../page/storage/StoragePageTest.java`、`.../page/build/BlueprintLibraryTest.java`、`.../page/tasks/TasksPageTest.java`。
- 本交接 `docs/r2/progress/r2-ui-input-keys-hotfix.md`。无其它文件/包；无 P107/P108 API/CommanderPage/全局键位契约改动；未新增依赖（`org.lwjgl.input.Keyboard` 随 rtsUi/MC classpath 已有）。

## 实现

- 5 个输入消费/视图统一以 `org.lwjgl.input.Keyboard` 常量为唯一键码真源（与 P107/P108 一致）：
  - P110 `RecipeInputConsumer`：composing Enter/Esc、normal Esc、搜索 Enter、Tab/Up/Down 导航、树 Enter/Space 全部改 KEY_RETURN/KEY_ESCAPE/KEY_TAB/KEY_UP/KEY_DOWN/KEY_SPACE；搜索焦点下 KEY_DOWN 按 `CommandBar.handleEvent` 同款：无 Ctrl/Alt/Meta 修饰且 `text()/ch()` 有可打印字符时调用既有 `search.onTextInput(...)` 插入并正常进入 4 tick 去抖，不再用 `key >= 32`/CHAR-only 的幻觉；CHAR/TEXT 通道仍保留兼容。
  - P110 `RecipeTreeView.handleKey`：Up/Down/PgUp/PgDn/Home/End/Left/Right 全部换 `Keyboard.KEY_*`（原 AWT 33/34/35/36/37/38/39/40）。
  - P111 `StorageInputConsumer`：composing Enter/Esc、聚焦字段的 Esc/Return/Tab/Backspace/Delete/Left/Right 与非聚焦 Esc/Tab/Up/Down/PgUp/PgDn/Home/End/Return/Space 全换 LWJGL 常量；聚焦字段可打印键改为按 `event.text()/event.ch()` 插入（旧 `key >= 32` 在 LWJGL 下会把 A=30 等漏掉），修饰键 Ctrl/Alt/Meta 不插入；`eventText` CHAR/TEXT 分支保留。
  - P112 `BuildInputConsumer`、P109 `TasksInputConsumer`：Esc/PgUp/PgDn/Up/Down/Return/Space 全换 LWJGL 常量（原 Esc/Return/Space 数值巧合正确保留语义，仅 Arrows/Pg 修正）。
- 未改 `McUiScreen`/`HostInputBridge`/`CommandBar`/`CommanderShell`/任何公开方法签名/命令 DTO/全局键；未触碰审计 #2（页面确认/tick）或 #3（P073/P071）等其它项。

## 测试与验证（全真实运行）

- 环境：含非 ASCII 路径按 C10 用 `%TEMP%\rts-hotfix-input-ascii` 纯 ASCII 源码镜像 + `%TEMP%\gradle-home-p116` Gradle 用户目录（由既有 ASCII cache 拷贝）；JDK25 daemon、JDK17 toolchain，`--offline --no-daemon --no-watch-fs`。真实 worktree 由 git 提交。
- 定向（P110/P111/P112/P109 四包）：`gradlew r2Test --tests "com.gtnhrts.rts.ui.page.recipe.*" --tests "com.gtnhrts.rts.ui.page.storage.*" --tests "com.gtnhrts.rts.ui.page.build.*" --tests "com.gtnhrts.rts.ui.page.tasks.*" --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**；16 个套件 **69 tests / 0 failures / 0 errors / 0 skipped**（基线 64 + 新 5）。
- 新增/修正的回归（均已 PASSED）：
  - `RecipeSearchTest.realLwjglKeyDownTextInsertsIntoFocusedSearchAndSchedulesDebounce`：真实 `KEY_DOWN`（KEY_B/KEY_D ch/text）+ Ctrl 不插入；键入 "bd" 后 4 tick 去抖发出一次查询，READY 结果 `bd-hit` 渲染到 search items；并验证 LWJGL KEY_D=32 不再被当作 AWT Space/tree 选择。
  - `RecipeTreeTest.realLwjglHomeEndPageAndSpaceCodesDriveTreeWithoutLetterDShortcut`：KEY_END/HOME/NEXT/PRIOR/SPACE 真实码导航与选择；KEY_D 字母不触发选择。
  - `StoragePageTest.realLwjglKeyCodesDriveFocusedTypingEditingAndUnfocusedNavigation`：KEY_H/E/L/L/O KEY_DOWN 键入 "hello"；KEY_BACK→"hell"、KEY_LEFT+KEY_DELETE→"hel"、KEY_SPACE 输入空格、KEY_ESCAPE 失焦；失焦 KEY_DOWN/UP/NEXT/PRIOR/END/HOME 移动选择；KEY_RETURN 开页内详情；KEY_ESCAPE 退出页层；零命令。
  - `BlueprintLibraryTest.realLwjglNavigationPageAndEnterKeysDriveLocalSelectionAndDetail`：KEY_DOWN/UP 选蓝图、KEY_NEXT/PRIOR 翻页滚动、KEY_RETURN/SPACE 开窄屏详情、KEY_ESCAPE 关详情、零命令。
  - `TasksPageTest.realLwjglNavigationPageAndEnterKeysDriveTasksPageLocally`：KEY_NEXT/PRIOR 滚动 ±5、KEY_DOWN/UP 选择任务、KEY_RETURN 开详情、KEY_ESCAPE 关详情；零命令。
  - 既有测试中所有旧 AWT 输入改真实 LWJGL 码：`RecipeSearchTest` Enter=KEY_RETURN/Esc=KEY_ESCAPE；`RecipeTreeTest` Down/Up/Left/Right/Return；`StoragePageTest` B/P/K=KEY_B/P/K、Enter/Return、Esc、Tab、其余同新测试；`TasksPageTest` Space/Return/Esc 改 `Keyboard.KEY_*`；`BlueprintLibraryTest` Esc 改 `Keyboard.KEY_ESCAPE`（语义等价）。`MmGuideTest` 原 Esc key=1 本就正确未改。
- 整树 fresh 强制（全部任务重跑）：`gradlew r2Check --rerun-tasks --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 7m 48s**；25 actionable tasks: **25 executed**（`compileRtsUiJava`/`compileJava`/`compileTestJava`/`compileRtsPureTestJava`/`rtsPureTest`/`r2Test` 实际执行，无 UP-TO-DATE）。`rtsPureTest` **331 suites / 1407 tests / 0 fail / 0 err / 0 skip**；`r2Test` **309 suites / 1477 tests / 0 fail / 0 err / 0 skip**；合计 **2884 PASSED / 0 FAILED**。相对基线 2879（纯1407 + r2Test1472）新增 5 个用例全部在 r2Test。P016 ArchUnit/语言/源规则在 rtsPureTest 全绿（0 failures）。
- **实机：未做**（未启动 MC/未运行真实客户端键盘/IME；无截图/日志；不宣称实机通过）。

## Caveats / 未做

1. 只做审计 #1 键码与配套测试；审计 #2（P108 页面 dialog 无解、page.tick/轮询未接）、#3（P073/P071 AE2 状态机）、#4（P103 copyIndex=0）、#5/#6 等未触碰，不在本 hotfix。
2. 未改 P107/P108；`McUiScreen.keyTyped` 仍空、宿主仍只发 KEY_DOWN，本 hotfix 通过消费侧处理 KEY_DOWN ch/text 覆盖（P110/P111）；如未来宿主开始同时发 CHAR/TEXT，需由 P107/P108 统一去重（当前经代码核对不存在双发）。
3. 顺带发现但**不在授权范围未改**：`src/rtsUi/java/com/gtnhrts/rts/ui/overlay/OverlayInputConsumer.java:57` 以 `event.keyCode() == 256` 判 Esc，与真实 LWJGL KEY_ESCAPE=1 不符（P113 overlay 的 Esc 关闭可能失效）；建议另派 P113 owner 最小修为 KEY_ESCAPE（或统一常量）并补回归。
4. P110 搜索框原本没有 Backspace/Delete/左右光标编辑分支（只有插入/组合/Enter），本次未新增公共 API（按要求不改 P110 API）；后续若需完整编辑体验另派 UX 包。P111 的 Backspace/Delete/Left/Right 已按 LWJGL 修好并回归。
5. 无独立 reviewer；仅自验 + 待总控复核；未打包/未安装/未递增 VERSION。

## 回执

```text
r2-ui-input-keys-hotfix 回执
- 结论：DONE_WITH_CAVEAT（#1 键码修复完成；未实机；#2/#3/#4 等未触碰）
- 分支/基线：pkg/r2-ui-input-keys-hotfix @ .agents/worktrees/r2-ui-input-keys-hotfix；基 rewrite-v2@61720d10（代码e5635a03）
- 改动：5 生产 + 5 既有测试 + 本交接（11 文件）；无 API/构建/依赖/其它包改动
- 定向：r2Test ui.page.{recipe,storage,build,tasks}.* 16套件 69/69 PASSED
- 整树：r2Check --rerun-tasks BUILD SUCCESSFUL 7m48s（25/25 executed）；纯1407/0 + r2Test1477/0 = 2884/0（基线2879+5新回归）；P016全绿
- 实机：未做（未启动客户端）
- 余缺：#2确认弹窗、#3P073、#4P103等未动；OverlayInputConsumer:57 keyCode 256 观察到但越界未改；P110无退格编辑为既有缺口；待总控复核
```
