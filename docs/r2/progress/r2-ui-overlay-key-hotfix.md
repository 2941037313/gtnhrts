# r2-ui-overlay-key-hotfix · Overlay Esc 与 Commander 入口键码修正

- 状态：**DONE_WITH_CAVEAT（只修残余键码，未实机）· 已合入本地 rewrite-v2 @3a5467e6（非编号hotfix）**；最终clean `pkg/r2-ui-overlay-key-hotfix @ 1cf6ec45`（基e414911c/代码ca03cc0a；d9c9ffe0 fix/8b882768 test/1cf6ec45 docs）；总控2026-12-28 fresh `compileRtsUiJava r2Check --offline --no-daemon` BUILD SUCCESSFUL1m30s：**2945 PASSED/0 FAILED=纯1419+r2Test1526**（334纯/326 r2套件bad0；OverlayInputTest5+CommanderEntryTest等全绿；P016全绿）；5路径=2生产（OverlayInputConsumer Esc256→Keyboard.KEY_ESCAPE；CommanderEntry ENTRY_KEY66→48 Keyboard.KEY_B）+2既有tests更新/增真实键回归+hotfix报告；未改P107/P108/P110–112/P109/API/build/VERSION。**修复/验证**：overlay Esc逐层关闭真实KEY_ESCAPE、旧256 inert；CommanderEntry B入口真实LWJGL48而非AWT66/F8，保留所有门禁；全局扫描rtsUi无其它残余数值键码错误；未实机/未打包/无独立reviewer仅总控复核。
- 背景：前序审计及 hotfix #1 后的全局扫描，发现 rtsUi 消费侧仍有两处与真实宿主 LWJGL 键码不一致：
  1. `src/rtsUi/java/com/gtnhrts/rts/ui/overlay/OverlayInputConsumer.java` 用 `event.keyCode() == 256` 判 Esc（256 不是 LWJGL 键码；真实 `Keyboard.KEY_ESCAPE = 1`），overlay 的 Esc 逐层关闭失效；
  2. `src/rtsUi/java/com/gtnhrts/rts/ui/commander/CommanderEntry.java` 注释称“LWJGL B”却把 `ENTRY_KEY` 设为 `66`（AWT VK_B；真实 LWJGL `Keyboard.KEY_B = 48`，66 是 F8），真实客户端按 B 无法从世界进入 commander，而 F8 会误触发；与 `src/main/java/com/gtnhrts/forge/ui/UiKeyBindings.java` 的 `ENTRY_KEY = Keyboard.KEY_B` 也矛盾。

## 写集（2 生产 + 2 既有测试 + 本交接）

- 生产：`src/rtsUi/java/com/gtnhrts/rts/ui/overlay/OverlayInputConsumer.java`、`src/rtsUi/java/com/gtnhrts/rts/ui/commander/CommanderEntry.java`。
- 测试：`src/test/java/com/gtnhrts/rts/ui/overlay/OverlayInputTest.java`、`src/test/java/com/gtnhrts/rts/ui/commander/CommanderEntryTest.java`。
- 本交接 `docs/r2/progress/r2-ui-overlay-key-hotfix.md`。无其它 API/build/依赖/VERSION/其他包改动；不改已修的 P110/P111/P112/P109 消费代码（合并后的主线中它们已是正确处理）。

## 实现

- `OverlayInputConsumer`：引入 `org.lwjgl.input.Keyboard`，`KEY_DOWN` 的 Esc 判定由 `== 256` 改为 `== Keyboard.KEY_ESCAPE`（1）；其余逐层逻辑保持：只取 `runtime.layers().topInteractive()`，POPUP/SCREEN_MODAL 不归本消费者，关闭后 `state.selectMarker("")`/`actions.handle("overlay.escape", closed.id())`/`invalidate.run()`，返回 `handled(capture=false, release=true)`。
- `CommanderEntry`：`ENTRY_KEY` 由 66 改为 **48**（LWJGL `Keyboard.KEY_B`），保持 plain int（commander 无 MC/LWJGL import）；门禁（screenOpen/textFocused/composing/modalOpen/emergencyStop/更高 owner/修饰键）不变。
- 全局扫描 rtsUi 生产源码全部 `keyCode()/key ==/KEY_DOWN` 判断：
  - `CommandBar` 的 1/28/14/211/203/205、`CommanderShell` 的 1/28 均与 LWJGL `KEY_ESCAPE/RETURN/BACK/DELETE/LEFT/RIGHT` 一致（既有正确字面量，未改）；
  - P110/P111/P112/P109 已由上一 hotfix 改为 `Keyboard.KEY_*`，主线上无残余错误，未改；
  - P116 NEI 生产类不读取数值 keyCode（仅按 owner/事件种类/焦点策略），无键码错误；
  - 未发现其余 rtsUi 消费/overlay/NEI/commander 的数值键码错误；`HostInputBridge` 中非键码数值为事件字段，不涉及。

## 测试（真实运行）

- `OverlayInputTest`：既有 `key(256)` 改 `key(Keyboard.KEY_ESCAPE)`；新增 `realLwjglEscClosesInteractiveOverlaysOneLayerAtATimeAndLegacy256IsInert`：同时发布 marker/island/notification（层序 note→island→marker），先直接向 OVERLAY 消费器发旧 `key(256)` 断言不处理且 3 层仍在；随后 `runtime.onInput(Keyboard.KEY_ESCAPE)` 依次只关 note、island、marker，每次 handled/owner=OVERLAY/releasePointer=true；三层清空后再按 Esc → 未处理、owner=WORLD。验证“Esc 逐层关闭”且旧 256 不再冒充 Esc。
- `CommanderEntryTest`：原本使用 AWT 66/80 的输入全部改 `Keyboard.KEY_B`（48）/`Keyboard.KEY_P`（25）；断言 `CommanderEntry.ENTRY_KEY == Keyboard.KEY_B`；新增 `key(66)` 被拒绝（AWT VK_B/LWJGL F8 不得打开 commander）；保留原有各 owner/修饰键 gate 与 Shift+B 断言。
- 定向：`gradlew r2Test --tests "com.gtnhrts.rts.ui.overlay.*" --tests "com.gtnhrts.rts.ui.commander.*" --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**（`rts-overlay-key-ascii` 新镜像首轮全量编译，耗时 10m20s）；9 套件 **34 tests / 0 fail / 0 errors / 0 skipped**（CommanderConfirmationTickTest4、CommanderEntryTest1、CommanderLayoutTest2、CommanderShellTest5、CommandInputTest4、OverlayHostTest5、OverlayInputTest5、OverlayMapProjectionTest4、OverlayNotificationTest4；其中 OverlayInputTest 由 4→5，CommanderEntryTest 同方法加强）。
- 整树 fresh 强制：`gradlew r2Check --rerun-tasks --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 6m18s**；25 actionable tasks **25 executed**（compileRtsUiJava/compileJava/compileTestJava/rtsPureTestClasses/rtsPureTest/r2Test/r2Check 等均实际执行）。`rtsPureTest` **334 suites / 1419 tests / 0 fail / 0 err / 0 skip**；`r2Test` **325 suites / 1518 tests / 0 fail / 0 err / 0 skip**；合计 **2937 PASSED / 0 FAILED**（基线 2936 = 纯1419 + r2Test1517；新增 1 个 OverlayInputTest 用例）。P016 ArchUnit/语言/源规则在 rtsPureTest 全绿。
- 环境：含非 ASCII 路径按 C10 用 `%TEMP%\rts-overlay-key-ascii` ASCII 源码镜像 + `%TEMP%\gradle-home-p116`；JDK25 daemon/JDK17 toolchain；`--offline --no-daemon --no-watch-fs`。
- **实机：未做**（未启动 MC/未真实按键；无截图/日志；不宣称实机通过）。

## Caveats / 余缺

1. 只修上述两处残余键码（overlay Esc、commander B 入口）并更新既有测试；不改 P107/P108/P110-P112/P109、不改 CommandBar/CommanderShell 里已正确的字面量。
2. 未实机验证真实 MC 键盘事件（真实 LWJGL 运行由 P107 宿主在 r2Test 无头测试之外承担；本 hotfix 只确保消费侧键码与 LWJGL 常量一致）。当前主线仍有其他历史 caveat（P113 真实宿主/overlay 装配、实机 18 场景等）不在本 hotfix 范围。
3. 未新增独立测试类/未新增 API/命令/语言/诊断码；未打包/安装/递增 VERSION。无独立 reviewer，待总控复核；未 merge/push。

## 回执

```text
r2-ui-overlay-key-hotfix 回执
- 结论：DONE_WITH_CAVEAT（overlay Esc 256→KEY_ESCAPE；CommanderEntry 66→KEY_B=48；未实机）
- 分支/基线：pkg/r2-ui-overlay-key-hotfix @ .agents/worktrees/r2-ui-overlay-key-hotfix；基 rewrite-v2@e414911c
- 改动：2 生产 + 2 既有测试 + 本交接（5 文件）；无 API/build/deps/VERSION/其他包
- 定向：r2Test ui.overlay.* + ui.commander.* 9 套件 34/34 PASSED（OverlayInputTest 5、CommanderEntryTest 1）
- 整树：r2Check --rerun-tasks BUILD SUCCESSFUL 6m18s（25/25 executed）；纯 1419/0 + r2Test 1518/0 = 2937/0（基线2936+1）
- 实机：未做（未启动客户端）
- 余缺：真实 MC 键盘/overlay 实机未验；其余历史 caveat 不在范围；待总控复核
```
