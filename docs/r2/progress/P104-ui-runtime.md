# P104 · UI 运行时 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `0c351ff`**（最终 clean 分支 `pkg/P104-ui-runtime @ c509f8a`，基于最新 `a05a761`；2026-12-25 09:34 总控复核合入；独立 ASCII 镜像实际运行 `compileRtsUiCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 1m8s，**577 PASSED / 0 FAILED** = 纯测试531（主线518 + P104 13：CommandResult2/ImeComposition2/InputRouting3/NavigationFocus2/OverlayStack1/StatePersistence3；129套件bad0，含 **UiBoundaryArchTest 3/3绿**、Language/Arch门禁全绿）+ r2Test46（含P13017）；与杏仁复验531+46一致无回归。**首两版被拒教训**：原2ea01a5直接依赖core.store导致UI1 violated8次，之后510c9c8用Object/反射绕过UI1被总控明确拒绝；最终c509f8a真正改UI自有版本化端口，UI源/字节码零core.store/反射引用，复查通过。下方caveat保留，非阻断）
- 分支/worktree：`pkg/P104-ui-runtime` @ `.agents/worktrees/P104-ui-runtime`，基于最新主线 `a05a761`（含 P017–P024/P030/P130 等，且含 P130 语言命名空间修复 `1df7ca6`）；最终代码/测试/lang/交接见本分支单一最终提交。
- 执行者：杏仁（dsh-l2nba）；最后更新：2026-12-25 09:36
- 写集：23 个 `src/rtsUiCore/.../ui/core/runtime/*.java` + 6 个 `src/rtsPureTest/.../ui/core/runtime/*.java` + `rtslang/{en_US,zh_CN}/ui.runtime.lang`（各4键）＝31 新文件；另加本交接/README。未改 API/P007/P009/P015/P016/构建/旧 UI/其它语言。
- 整改历史：原 `2ea01a5`/rebase `510c9c8` 因 `UiBoundaryArchTest.ui1NeverDependsOnBusinessCoreImplementationOrLegacyPackages` 8 处违规未合入（`UiStateRepository` 直接引用 `core.store.DataStore/StoreHandle`；反射临时方案 `088b586` 已废弃）。最终单提交 `c509f8a`（整改临时哈希未保留）改为 **UI 自有 SliceStore/SliceHandle 端口 + 不透明 versionToken**，UI 源与字节码彻底零 `core.store.*`。P016 的 UI1 守卫通过。

## 已完成

- 导航/页面：`PageRegistry/PageDescriptor` 固定 home/tasks/recipe/storage/build/settings 与 `rts.<module>.<page>` 校验；`NavigationController/NavigationState` 压栈（每次有效前进压旧页，含重访）、去重同当前、容量丢最旧、back 根页 false；非法/未注册 open 发 `RTS-UI-002` 回退 home/空；`restore(NavigationState)` 供持久化。`UiRuntime.openPage/back` 在变化时清旧 owner 覆盖层、保存/恢复焦点并 bump revision；被拒不 bump。
- 层/焦点/输入：`LayerStack` zOrder 降序 id 升序，同 id 异 owner/kind 拒绝且不变，`SCREEN_MODAL→MODAL/POPUP→POPUP/其它非passThrough→OVERLAY`，passThrough HUD 不占输入，`clearOwner`。`FocusManager/FocusTarget` 每层目标、跳过不可聚焦、Tab 循环、压层聚焦新层/弹层恢复旧焦点、文本焦点判定。`InputRouter` 严格 `IME_COMPOSING>TEXT_FIELD>MODAL>POPUP>OVERLAY>NEI>PAGE>WORLD`，AUTOMATION_GUARD 不注册；仅调用解析 owner consumer；无 consumer 非 WORLD 返回 handled=false/blockWorld=true/stop=true 并发 `RTS-UI-003`，WORLD 透传；捕获/按下/拖拽/悬停状态，`FOCUS_LOST/onPageChanged/onScreenClosed/onModalOpened/onEmergencyStop` 清状态并置/回传 releasePointer。`ImeState`: composing=true 或 TEXT 进入组合，Enter/Esc 首命中 IME 并结束组合，下一次 Enter 到 TEXT_FIELD/PAGE；FOCUS_LOST 清组合。
- 滚动/草稿：`ScrollStore/ScrollState` `(page,regionId)` offset/maxOffset/viewport/content，滚动/测量/缩小重钳 `[0,max(0,content-viewport)]`。`DraftStore/DraftState` CLEAN/DIRTY/SUBMITTING/SAVED/FAILED，edit→DIRTY（提交中不被覆盖），beginSubmit 拒绝重复/已有请求，markSaved 清内容，markFailed 保留文本与原因，不自动重试，关页不清。
- 命令：`CommandTracker/PendingCommand` begin 以 requestId 去重，重复 pending 返回 `RTS-UI-003`/`rts.ui.runtime.requestPending`；onResult 校验请求、expectedRevision/currentRevision/result.nextRevision，旧/错/重复结果丢弃并记 `RTS-UI-008`；ok=true+pending=true 仍 pending；仅 pending=false 完成；tick>=deadline(默认200) 结算 `ok=false,code=RTS-UI-008,messageKey=rts.ui.runtime.outcomeUnknown`，绝不成功/不自动重发。
- 运行时：`UiRuntime implements UiState`，`registerPage/registerInputConsumer/unregisterInputConsumer/onInput/updateSession/tick/flush/state/snapshot` + `openPage/back/publishOverlay/removeOverlay/clearOverlays/measure/scrollBy/scrollTo/editDraft/beginDraftSubmit`；子状态 `navigation()/layers()/focus()/scroll()/pageState()/drafts()/commands()/ime()`。`UiSnapshot` revision 为单调 long 字符串，sections 固定 `route/layers/focus/scroll/pageState/drafts/commands/pages` 全不可变。**仅包装方法自动 bump**；直接经子对象变更不自动 bump，后继应使用包装或补提交点。
- 持久化（最终整改）：`UiStateSnapshot` 为切片（name=`navigation` 保留仅路由；页面名切片含该页 `PageState/ScrollState/DraftRecord`）；`UiStateCodec` dataVersion=1 严格字段白名单，未知/缺字段/非法类型值均 `DataCodecException`，不写草稿正文到诊断。
  - **UI 自有持久化端口（嵌套于 UiStateRepository）**：`SliceStore { SliceHandle handle(String name); }`；`SliceHandle { Optional<Versioned> load(); String save(UiStateSnapshot value, String expectedVersion); void close(); }`；`Versioned(snapshot, versionToken)`；`StoreFailure(code[,cause])` 为 adapter 映射底层稳定码的异常。**load 返回 versionToken，save 必须带该 expected token 做 CAS**；重开新 UiStateRepository 先 load 后 save 使用返回 token，fake 测试证明可写（解决旧 caveat①）。真实 P009 adapter 留在 **P014/P115/main**：用 P009 `DataStore.handle(DataKey(scope,NO_DIMENSION,"ui-state",name), new UiStateCodec())` 实现 SliceStore/SliceHandle，并把 DataStoreException.code 映射为 StoreFailure；UI 源/字节码零 `core.store.*` import/type/调用，UI1 绿。
  - `UiStateRepository(SliceStore, ScopeId, DiagnosticSink)`：每 name 一个 handle；非法 name→readOnly 返回 null snapshot+UI-004；load 缺省 present=false 可写默认；损坏/异常→该 name 只读、返回 codec default（navigation 空路由/页面默认页态）、记 RTS-UI-004 + 底层 RTS-DATA-*；save 失败保留旧值/内存态可重试；失败后非破坏语义。ScopeId 仅保存供 adapter；P009 Kinds 实际仅 GLOBAL，真实装配建议 ScopeId.global()，世界页态 scope 待 P009/C09 裁决（本包可注入任意 ScopeId）。
  - `UiRuntime.registerPage` 载入已存页面切片（pageState/scrolls/drafts），`flush` 保存 navigation+所有已注册页切片。P009 StoreHandle.load 不暴露 checksum 的缺口由本端口 versionToken 抽象承接：真实 adapter 必须提供等价版本令牌（可从 canonical envelope 派生或 P009 后续提供 loadWithChecksum），本包不直接调用 DataStore。
- 语言：`ui.runtime.lang` en/zh 各4键 pageNotFound/stateUnreadable/outcomeUnknown/requestPending，无 BOM 同键，通过 P016 LanguageFragmentTest（主线先前 P130 ai.core.lang 守卫问题已由总控 `1df7ca6` 修复后整树全绿）。

## 验证证据

> TEMP 纯 ASCII 镜像 `p104-final-ascii` + 当前会话离线完整 `GRADLE_USER_HOME`；JDK25 daemon/JDK17 工具链；未实机、未打包、未改版本。

| 验证 | 命令 | 结果 |
|---|---|---|
| P104 定向 + UI 边界 ArchUnit（最终端口） | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.core.runtime.*" --tests "com.gtnhrts.rts.test.arch.UiBoundaryArchTest"`（在 e300eb3 编译镜像，端口源码相同） | **16 PASSED / 0 FAILED**：P104 六测试类 13（CommandResult2/ImeComposition2/InputRouting3/NavigationFocus2/OverlayStack1/StatePersistence3）+ UiBoundaryArchTest 3/3；UI1 不再违规；StatePersistence 新增“重开 load→以 versionToken CAS save→再 load 得 new snapshot”。 |
| 最新基线整树门禁（最终） | `gradlew.bat compileRtsUiCoreJava r2Check --console=plain`（基于 `a05a761`，含 P130 语言修复） | `BUILD SUCCESSFUL in 3m 27s`；JUnit XML：`rtsPureTest` **129 classes / 531 tests / 0 failures / 0 errors / 0 skipped**（P104 六类13/13、UiBoundaryArchTest3/3、P016 ArchUnit/语言守卫全绿），`r2Test` **16 classes / 46 tests / 0 failures / 0 errors / 0 skipped**；合计 **577 PASSED / 0 FAILED**。此前在 `37a0695` 上唯一失败为外部 P130 `ai.core.lang`，已由主线 `1df7ca6` 修复，不属于 P104。 |
| UI1 整改对比 | 首轮 rebase 后 r2Check | `UiBoundaryArchTest.ui1NeverDependsOnBusinessCoreImplementationOrLegacyPackages` 8 次违规（DataStore/StoreHandle 参数/字段/泛型/调用）；最终端口版该测试3/3绿。 |
| 静态 | 文件/import/编码/搜索 | 31新增文件严格写集；`rg core.store` 在 P104 生产/测试源码 0 命中；rtsUiCore 仅 JDK + api P007/api.data/api.nav/api.ui/api.diag，零 MC/Forge/LWJGL/Gson/旧 com.gtnhrts；无静态可变/单例/ThreadLocal/线程/文件IO；资源 en/zh 各4键无 BOM。 |
| 实机 | — | **未实机**（纯状态层，无屏/渲染/输入法/NEI；由 P107/P147 验证）。 |

## 偏离 / 缺口 / 回执

```text
P104 整改回执
- 结论：DONE_WITH_CAVEAT（整改完成；P104 全部自验/UI1绿，基于最新a05a761整树全绿）
- 写集：23生产+6测试+2lang=31新增文件+交接/README；无越界
- 测试：定向 P104 13/13 + UiBoundaryArchTest 3/3；最新a05a761整树 BUILD SUCCESSFUL 3m27s，rtsPureTest 531/0（129类）、r2Test 46/0（16类），合计577/0
- 实机：未做（纯状态层）
- 整改落地：彻底移除 UiStateRepository 对 core.store.* 的 import/type/反射/调用；新增UI自有 SliceStore/SliceHandle/Versioned/StoreFailure端口与versionToken CAS；fake证明跨重开加载后可回写(旧caveat①解决于UI层)；真实P009 adapter留P014/P115/main补，需把底层失败码映射StoreFailure。旧反思方案088b586已废弃并由最终代码取代。
- 主要偏离/待办：
  1) 【已由主线解决】先前37a0695的 P130 ai.core.lang 语言拥有范围守卫失败已由总控 `1df7ca6`（namespace under rts.ai.core）修复；P104最终基于a05a761整树全绿，无需总控为P104处理该外部问题。
  2) 【C09 scope】P009 Kinds仅将ui-state注册GLOBAL；C09§2却写world+dim/PLAYER偏好。UiStateRepository可注入任意ScopeId并原样存着供adapter，但真实DataStore当前仅ScopeId.global()可写；世界页态待P009/C09裁决。
  3) 【P009版本令牌】真实P014/P115 adapter需为每次加载生成稳定versionToken并在save做CAS；P009 StoreHandle.load()目前不返回checksum，adapter可用canonical envelope重算或等P009 loadWithChecksum；UI端口契约已不依赖P009内部。
  4) CommandTracker onResult要求currentRevision==expected且result.nextRevision非空时等于expected，否则丢弃RTS-UI-008；pending=true不结算；超时ok=false/RTS-UI-008/outcomeUnknown不重试。
  5) UiRuntime仅包装方法自动bump revision；直接改子对象不自动bump，后继用包装或提交点补。持久化切片内部设计/嵌套record/诊断moduleId="ui.runtime",seq/atMs=0均保留。
- 给后继：P106 ScrollStore/PageState/Rect；P107 InputRouter/InputConsumer/LayerStack/FocusManager/ImeState；P108/P109 NavigationController/PageStateStore/DraftStore/CommandTracker；P014/P115 UiRuntime + UiStateRepository(实现 SliceStore 的 DataStore adapter, ScopeId.global(), DiagnosticSink)；真实 adapter 不入纯 UI 模块，避免 UI1。
```

## 下一步

- 待总控复核 P104 最终分支并处理外部 P130 ai.core.lang 守卫失败（非 P104 文件）后合入；实机/IME/NEI 归 P107/P116/P147。当前不自行合并/推送。
