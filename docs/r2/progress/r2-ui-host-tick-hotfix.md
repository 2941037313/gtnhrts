# r2-ui-host-tick-hotfix · P107/P108 UI tick 环修复

- 状态：**DONE_WITH_CAVEAT（host tick 三缺陷已修并回归；未实机）· 已合入本地 rewrite-v2 @a6e20e6e（非编号hotfix）**；最终clean `pkg/r2-ui-host-tick-hotfix @1ab7a063`（基50973b39/代码27564388；e7eebcc4 fix/62219cf1 test/1ab7a063 docs）；总控2026-12-28 fresh `compileRtsUiJava r2Check --offline --no-daemon` BUILD SUCCESSFUL1m17s：**2956 PASSED/0 FAILED=纯1419+r2Test1537**（334纯/329 r2套件bad0；HostTickHotfixTest3+RecipeHostTickIntegrationTest1等新回归全绿；P016全绿）；14路径=8生产（HostSceneBuilder/McUiBackend/McUiHost/CommanderShell/RecipePage/StoragePage/BuildActions/BuildPage）+5测试+hotfix报告；未改P113/P151文档/P071–073/build/VERSION/release.yml/rtsApi冻结签名。**修复**：McUiBackend.tick改调HostCommandBridge.tick(内部runtime.tick)一次→currentTick/incoming/acceptResult/timeout恢复；page.tick changed→HostSceneBuilder/CommanderShell boolean→McUiHost.onTick changed/revision requestRender（真实key→4tick去抖search结果dirty/build）；McUiHost.onTick仅screenOpen page.tick、onScreenClosed重置tick/revision，关屏零tick/重开草稿恢复。**caveat**：未实机/未启动MC/GL/Font/pointer/Forge；P110 host集成驱动走真实HostInputBridge→UiRuntime.onInput(PAGE)，未走McUiHost.applyReply pointer；真实P014/R2Boot装配仍既有caveat；关屏保留页面/draft/navigation，已排定P110 debounce不取消，重开下一次宿主tick若dueTick已过按注入tick语义发pending查询；审计#4 OverlayHost NONE/#5旧文档未改；未打包/未安装/无独立reviewer仅总控复核。已写入总览。
- 背景（第二轮只读审计 Top 发现）：① `HostCommandBridge.tick` 无生产调用，`currentTick` 恒 0、`acceptResult` 入队永不应用、超时从 0 tick 算；② `page.tick` 的本地状态变化（P110 去抖结果、P112 refresh 等）不 bump runtime revision，`McUiHost.onTick` 不请求重绘；③ `UiScreenHooks.onClientTick` 每 tick 调 `McUiBackend.tick`，关屏/禁用后 page.tick 仍运行。

## 写集（8 生产 + 5 测试 + 本交接）

- P107 host：`src/rtsUi/java/com/gtnhrts/rts/ui/host/{HostSceneBuilder,McUiBackend,McUiHost}.java`。
- P108：`src/rtsUi/java/com/gtnhrts/rts/ui/commander/CommanderShell.java`。
- 最小 tick changed 对接（仅返回值/变化检测，不改业务语义、命令/确认/搜索规则）：`src/rtsUi/java/com/gtnhrts/rts/ui/page/recipe/RecipePage.java`、`.../page/storage/StoragePage.java`、`.../page/build/{BuildActions,BuildPage}.java`。
- 测试：新增 `src/test/java/com/gtnhrts/rts/ui/HostTickHotfixTest.java`（3）、`src/test/java/com/gtnhrts/rts/ui/page/recipe/RecipeHostTickIntegrationTest.java`（1）；加强既有 `RecipeConfirmationTickTest`、`StorageConfirmationTickTest`、`BuildConfirmationTickTest`（+1 新测）。
- 本交接 `docs/r2/progress/r2-ui-host-tick-hotfix.md`。未改 P113 OverlayHost/P113/P108 历史报告、P071/P072/P073、build/VERSION/release.yml、README/DEVELOPMENT/UI_API_REFERENCE/known-limits/acceptance 等 P151 文档、rtsApi 冻结 API、语言/诊断码/依赖；未打包/未安装。

## 实现

### 1) 真实命令桥 tick

- `McUiBackend.tick(long)` 由 `runtime.tick(tick); ownHost.onTick(tick)` 改为 **`services.commands().tick(tick); if (ownHost != null) ownHost.onTick(tick)`**。`HostCommandBridge.tick` 内部第 80 行已调用 `runtime.tick(tick)`，并更新 `currentTick`、drain `incoming`（`onResult`），所以 **runtime.tick 每 tick 仍恰好一次，无 double tick**。
- 效果：`submit` 用当前 client tick 作为 `submittedAtTick`，deadline=submittedAtTick+200；接受的异步 `UiResult` 在下一次宿主 tick 的 `acceptResult` 入队后同一 tick drain；到 200 tick 才 timeout；关闭屏幕/后端不可用仍推进 runtime/命令 tracker/超时。

### 2) tick changed → 重绘

- `HostSceneBuilder.tick(long)` 默认返回 `boolean false`；`CommanderShell.tick(long)` 改为 `boolean`，只返回当前页 `CommanderPage.tick(now)` 的 boolean（未 attach/disposed/无 page/异常→false）。旧调用方忽略返回值源码兼容。
- `McUiHost.onTick`：仅 `screenOpen` 时执行 `scene.tick(tick)`；`pageChanged || revision != lastRevision` → 更新 `lastRevision` 并 `throttle.requestRender()`；保留原有 runtime revision dirty 与 `RenderThrottle` 每帧最多一次 build。
- 页面最小对接：
  - P110 `RecipePage.tick`：保留 `search issued` / `order submitted` → true；取消确认清掉 pendingOrder 也返回 true（使清理可见）。
  - P111 `StoragePage.tick`：确认提交 true；取消清 pendingConfirm true；否则比较 poll outcome 与上一次 `lastOutcome`，变化即 true（等待中反复同 outcome 返回 false，不刷屏）。
  - P112 `BuildActions.refresh()` 返回 boolean：比较 refresh 前后 `pendingByKey.size()`/`failureCode`/`failureMessageKey`/`lastAcceptedRequestId`/`lastResult` 引用；`BuildPage.tick` 将 refresh changed 向上传播，并在处理 confirmed/cancelled dialog 时返回 true（即使 confirm 失败也返回 true，以便显示 failure）。

### 3) 关屏/禁用门与状态重置

- `McUiHost.onTick` 在 `!screenOpen` 时直接返回（不更新内部 tick、不 page/scene tick）；`runtime/commands` 仍由 `McUiBackend.tick` 先行推进。
- `McUiHost.onScreenClosed` 在既有清理（textFocus/pointer/ime/throttle.invalidate/flush）之外**重置 `tick=0`、`lastRevision=-1`**；`onScreenOpened` 既有 `lastRevision=-1 + requestRender` 保留。`CommanderShell.tick` 本身无屏态字段，屏门由拥有 screenOpen 的 P107 host 负责（满足“CommanderShell.tick 或 host 屏门”）。
- 关屏保留 P104 page state/draft/navigation current；重开恢复草稿/选择。`McUiHost.onScreenClosed` 中释放真实鼠标的既有 `Minecraft` 调用 catch 扩为 `RuntimeException | LinkageError`（headless r2Test 无 LWJGL 类时仍能完成清理，真机行为不变）。

## 测试

- 新增 `HostTickHotfixTest` 3：
  1. `backendTickDrivesRealCommandBridgeIncomingAcceptanceAndClientTickTimeout`：真实 `McUiBackend` + 真实 `UiRuntime` + 真实 `HostCommandBridge`（fake 仅 CommandBus）；`backend.tick(500)` 后 currentTick=500，submit 的 `submittedAtTick=500/deadline=700`，`tick(501)` 仍 pending；`acceptResult` 入队后 `tick(502)` 出队完成；第二单 `tick(701)` pending、`tick(702)` 超时 `RTS-UI-008` 且只一次（证明不是 tick0 即超时）。 
  2. `sceneTickNeedsOpenScreenAndTickChangedRequestsRenderWithoutRevisionBump`：屏幕未开/关屏后 `scene.tick` 不增长但 bridge currentTick 仍推进；开屏后 `scene.tick` 运行；runtime revision 不变时 `scene.tick` changed=true 会 `throttle.dirty()==true`，consumer `beginFrame` 能 build，随后不变 tick 不 dirty。
  3. `closingScreenStopsCurrentPageTickAndReopeningRestoresStateWithoutBackgroundTicks`：真实 `CommanderShell` + `CountingPage`（3 个类内真实接口实现，非页面 mock）经 `McUiBackend` → 关屏不 tick、开屏 tick(10) 一次、关屏再 tick(11/12) 不增长且 bridge 到 12、重开 tick(20) 恢复 page state=42。
- 新增 `RecipeHostTickIntegrationTest.realKeyDownTypingDebouncesSearchResultIntoHostTickDirtyBuild`：真实 `McUiBackend` + `McUiHost` + `CommanderShell` + 真实 `RecipePage` + `HostCommandBridge` + `HostInputBridge`。`HostInputBridge.keyDown(KEY_B/'b'/text "b")`、`KEY_D` 经真实 `UiRuntime.onInput` 到 PAGE/RecipeInputConsumer，得到 draft "bd"；tick11 后消费 draft revision，tick12/13 无 dirty 无查询；tick14 唯一查询 `bd#1@rev1`、READY items=[`bd-hit`]、runtime revision 不变、`throttle.dirty()==true`、`beginFrame` build 成功计数 +1；tick15 不重复查询不重复 dirty；再键入 'x' 后关屏，tick16/17/18/19/100 均零查询且 draft "bdx" 保留；`onScreenOpened` 后 draft "bdx" 恢复，重开本身零查询。
  - 说明：headless r2Test classpath 无 `org.lwjgl.LWJGLException`，直接调用 `McUiHost.routeInput` 会因其真实 pointer capture replay 触到 MC/LWJGL 失败；因此该测由真实 `HostInputBridge` 产出事件并走真实 `UiRuntime.onInput`（同 P104 路由/PAGE consumer 链），仅绕开 host 的 GL pointer applyReply。真实 host `routeInput` 的鼠标指针部分仍在既有 P147/实机范围。
- 加强既有：
  - `RecipeConfirmationTickTest`：确认/取消/搜索 tick 断言 changed（31 true / 32 false / 41 true / 42 false / 3 false / 4 true / 5 false）。
  - `StorageConfirmationTickTest`：确认提交 tick51 true、重复 tick52 false；取消清等待 tick61 true、tick62 false。
  - `BuildConfirmationTickTest`：确认 tick11 true、重复 tick12 false；取消 tick21 true、tick22 false；新增 `completedBuildCommandRefreshedByTickReportsChangedAndFailure`：真实 BuildPage/Shell/HostCommandBridge，`acceptResult` 失败结果经 bridge.tick→shell.tick，refresh 返回 changed、failureCode/Message 可见、pendingCount 0，再 tick 不重复 changed。
- 既有真实 Shell/CommanderConfirmationTick/搜索去抖/单次 takeConfirmed/NEI/IME 测试未改语义且全绿。

## 验证读数（实际运行）

- 环境：`%TEMP%\rts-host-tick-ascii` ASCII 源码镜像（含新增测试）+ `%TEMP%\gradle-home-p116`；JDK25 daemon/JDK17 toolchain；`--offline --no-daemon --no-watch-fs`。
- 定向：`gradlew r2Test --tests HostTickHotfixTest --tests UiHostInputTest --tests McUiBackendAttachTest --tests ImeHostBridgeTest --tests "com.gtnhrts.rts.ui.commander.*" --tests "com.gtnhrts.rts.ui.page.recipe.*" --tests "com.gtnhrts.rts.ui.page.storage.*" --tests "com.gtnhrts.rts.ui.page.build.*" --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**；对应套件 **25 suites / 93 tests / 0 fail / 0 err / 0 skip**（HostTickHotfixTest3、RecipeHostTickIntegrationTest1、BuildConfirmationTickTest3、RecipeConfirmationTickTest3、StorageConfirmationTickTest2、UiHostInputTest7、McUiBackendAttachTest3、ImeHostBridgeTest5 + commander/pages 其余既有）。
- 整树 fresh 强制：`gradlew r2Check --rerun-tasks --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 3m57s**；**25 actionable tasks: 25 executed**（compileRtsUiJava/compileJava/compileTestJava/rtsPureTest/r2Test/r2Check 等实际执行，无 UP-TO-DATE）。`rtsPureTest` **334 suites / 1419 tests / 0 fail / 0 err / 0 skip**；`r2Test` **329 suites / 1537 tests / 0 fail / 0 err / 0 skip**；合计 **2956 PASSED / 0 FAILED**（基线 2951 = pure1419 + r2Test1532；新增 5 = HostTickHotfixTest 3 + RecipeHostTickIntegrationTest 1 + BuildConfirmationTickTest 1）。P016 ArchUnit/语言/源规则在 rtsPureTest 全绿。
- **实机：未做**（未启动 Minecraft；真实 GL/Font/pointer/Forge EventBus/键鼠/IME 无运行验证）。

## Caveats / 余缺

1. 未实机；`McUiHost.routeInput` 的 GL pointer applyReply 及 `McUiBackend` 的真实 P014/R2Boot 装配仍为既有已披露 caveat（`ForgeUiBootstrap` 未由 R2Boot 调用、`HostServices` 生产构造未接）；本 hotfix 修的是已装配 `McUiBackend`/`HostServices` 时的 tick 环缺陷。
2. 关屏保留页面/draft/导航态；P110 已排定的去抖不会在关屏时取消：关屏期间零 tick/零查询，重开后草稿恢复，但下一次宿主 tick 若 dueTick 已过，按页面既有“injected tick”语义会以前台 tick 发出该 pending 查询。如果产品要求关屏取消 pending debounce，需要另行给 `CommanderPage` 加生命周期/取消 API（超出本 hotfix 最小对接，未擅自改 P110 语义）。
3. `HostSceneBuilder.tick`、`CommanderShell.tick` 由 void 改 boolean、`BuildActions.refresh` 由 void 改 boolean 是内部源码兼容改动（旧调用忽略返回值可编译）；未改 rtsApi 冻结签名。
4. 审计 #4（OverlayHost 固定 `OverlayActionHandler.NONE` 无注入）与 #5（P113/P108 历史交接仍写旧 Esc256/B66）**未改**，按派工仅报告留待后续 owner；未触碰 P113 源码/P113、P108 历史报告。
5. 无独立 reviewer；待总控复核。未自行 merge/push。

## 回执

```text
r2-ui-host-tick-hotfix 回执
- 结论：DONE_WITH_CAVEAT（三大 tick 缺陷已修+真实桥/页面/host 回归；未实机）
- 分支/基线：pkg/r2-ui-host-tick-hotfix @ .agents/worktrees/r2-ui-host-tick-hotfix；基 rewrite-v2@50973b39（code27564388）
- 改动：8生产（HostSceneBuilder/McUiBackend/McUiHost/CommanderShell/RecipePage/StoragePage/BuildActions/BuildPage）+5测试（2新增+3加强）+1交接；无 P113/旧报告/P151文档/build/VERSION/P071-P073/其他包
- 定向：25 suites / 93 tests / 0 failed（HostTickHotfixTest3、RecipeHostTickIntegrationTest1、BuildConfirmationTickTest+1新测）
- 整树：r2Check --rerun-tasks BUILD SUCCESSFUL 3m57s（25/25 executed）；纯1419/0 + r2Test1537/0 = 2956/0（基线2951+5）
- 实机：未做；未merge/push；待总控复核
```
