# P033 · 窗口会话协议 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_MERGE**（纯状态机实现/13边界纯测/整树门禁通过；未实机）
- 分支/worktree：`pkg/P033-window-protocol` @ `.agents/worktrees/P033-window-protocol`；基线 `rewrite-v2@366645e`（含 P003/P029/P030/P016/P104 等既有主线）
- 执行者：杏仁（dsh-l2nba）；最后更新：2026-12-25 09:55
- 提交：`d749da2 feat(r2-window): add pure window session protocol`（12生产+2语言=14文件）+ `af9633d test(r2-window): cover identity, sync, cursor and close boundaries`（1测试类322行）+ 本交接 docs 提交。
- 写集：新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/window/{WindowPhase,WindowProtocolConfig,OpenAttempt,WindowOpenDecision,WindowReadDecision,ClickDecision,ClickLedgerEntry,CursorRestoreStep,WindowCloseDecision,WindowYieldDecision,WindowTickDecision,WindowProtocol}.java` 12生产；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/window/WindowSessionProtocolTest.java`；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.windowproto.lang`（各9键）；只加本交接。未改 API/构建/CI/VERSION/旧源/其它语言/他人worktree（**未碰 P031**，已回桃酥 a9）。

## 实现（FQCN `com.gtnhrts.rts.autocore.window`）

- 值类型严格按包 §4：`WindowProtocolConfig(maxTrackedOps,maxCursorSteps)` 默认256/8 均>0；`OpenAttempt` openSeq>0/attemptNumber>=1/digest非空/startedAt>=0；各 decision/ledger/cursor record 均不可变、集合 `List.copyOf`；`WindowProtocol` 无静态可变/时钟/随机/IO/线程/MC；所有方法只消费 C03 `api.interact.*` 与 `api.world.Observation/Confidence`。
- 公开入口：`WindowProtocol(long initialOpenSeq, WindowProtocolConfig)`；`beginOpen(target,policy,expectedLayoutDigest,tick)`、`tick`、`onSnapshot`、`onWindowLost`、`authorizeClick`、`markSent`、`recordResult`、`yieldToPlayer`、`close`、`onClosed`；只读 `phase/openSeq/identity/policy/attempt/latestSnapshot/ledger`（另加 openedAtTick/failureCode/yieldTrigger 只读诊断加速器）。`ledger()` 返回插入序副本；`WindowProtocol` 主线程单会话非线程安全。
- **open/phase**：初态 `IDLE` + seed；`beginOpen` 校验后 seed+1、attemptNumber=1、`OPENING`；空 expectedType/expectedLayoutDigest→`FAILED/RTS-INT-016`（不构造不合法 OpenAttempt）；非 IDLE 重复 begin 抛 `IllegalStateException`；空参数/负 tick 抛 IAE。`tick` 仅 `OPENING`：首次合法服务端窗未同步记 openedAtTick；`tick-openedAtTick>syncTimeoutTicks` 或未有窗时 `tick-startedAtTick>openTimeoutTicks` → attempt<max 时新 openSeq/新 startedAtTick/attemptNumber+1/`retryOpen=true` 新开，用尽→`FAILED/RTS-INT-004`。预测窗 `windowId==0` 永不确认、不写 openedAtTick、返回 phase仍OPENING + `RTS-INT-004`。
- **身份/同步**：OPENING 先排 windowId0→004；`identity.openSeq>当前` 直接 `FAILED005`（即使旧读数）；不新鲜（observedAt<startedAt 或 >传入tick）→007忽略；`openSeq<当前` 且新鲜→旧窗残留007忽略；同 seq 时六字段 `target.pos/containerType/windowId>0/openSeq/slotCount==slots.size()>0/layoutDigest` 任一不符→`FAILED005`；身份对但 `fullySynced==false` 或 confidence 非 CONFIRMED/OBSERVED→007不确认。合法且新鲜全等+同步→`CONFIRMED/clickable=true`，保存 confirmedIdentity/latestSnapshot/openedAtTick。CONFIRMED 下 `windowId==0`→`FAILED006`；其它 identity 任一不符（含旧 openSeq、窗口ID变化）→`FAILED005`；清 awaitingRead；新鲜匹配则更新 latestSnapshot（未同步→007、clickable=false；同步→clickable=true），并在 observedAt>=lastSentTick 时清读后屏障；过期同身份读数→007保持 CONFIRMED/不可点。`onWindowLost` 对 OPENING/CONFIRMED/CLOSING→`FAILED/RTS-INT-006`，不改已发账本（仍 UNKNOWN），后续点击006、close NOT_OWNED。
- **点击账本**：`authorizeClick` 先按 opId 判重（已有→`denied,replay=true,018`）；ledger 满 `maxTrackedOps` 新 opId→`denied,replay=false,018`，不挤旧账/不登记；否则先登记 `NOT_SENT` 再按固定顺序：phase非CONFIRMED→（YIELDED 011 / FAILED 保留失败码 / 其它 OPENING·IDLE 004 / CLOSING·CLOSED 006）；awaitingRead→007(readRequired)；expectedWindow!=confirmed 或 latest identity!=confirmed→005；槽按 `WindowSlot.index` 查找缺失→005；期望 token(空归空串)/count 不符→007(slotChanged)；未同步/过期→007；kind/button 不支持、PICKUP/QUICK_MOVE/DROP/PICKUP_ALL 空槽、PLACE 光标空/角色非 PLAYER·HOTBAR·NORMAL·CRAFT_IN/容量满/不同token→008。全部通过只加入 authorizedUnsent 并 allowed=true（仍 NOT_SENT）。任何被拒 opId 留 `NOT_SENT` 永不可再授权/发送（重复=018）。`markSent` 仅 CONFIRMED + authorizedUnsent + ledger未发：置 sent=true/status=UNKNOWN/count=0/atTick=tick、移出授权未发集、lastSentTick=tick、awaitingRead=true。`recordResult` 仅 sent=true 且未 settle（内部集合；entry.status 初始UNKNOWN）首个结果生效：任何非空且非 NOT_SENT status 均封存；ACCEPTED/PARTIAL记传入acceptedCount，REJECTED/TIMEOUT/UNKNOWN 的 acceptedCount 归一为0（不记成功）；重复/未知/未发返回false且不改账本；结果本身不清 awaitingRead（只有后续新鲜 onSnapshot 能清）。
- **游标归还**：`CursorView.count==0` 才可关；有物时纯规划：候选 role PLAYER/HOTBAR/NORMAL，排除 RESULT/CRAFT_OUT/CRAFT_IN/OUTPUT/ARMOR/FLUID/UNKNOWN；只产生 PLACE 步 `CursorRestoreStep(index,role,min(remaining,maxStack-count),maxStack)`：顺序 **PLAYER/HOTBAR 同key有余量 → PLAYER/HOTBAR 空槽 → NORMAL 同key有余量 → NORMAL 空槽**，每组 windowSlot 升序；同key要求 count>0/token同/count<maxStack；空槽要求 count=0/token空/maxStack>0；容量不足或需步数>maxCursorSteps→`null`→`CURSOR_PENDING+010`、空restorePlan、不关窗；可归还在步数内→`CURSOR_PENDING`、无码、closeAllowed=false、state留CONFIRMED+完整plan。让出不点击，只按同一规划能力给 cursorPending/cursorBlocked（blocked→010），不视作已存。
- **close/onClosed**：`close` 仅 CONFIRMED 且有最新读数：null→CURSOR_PENDING007；windowId0→FAILED006+WRONG_WINDOW006；identity!=confirmed→FAILED005+WRONG_WINDOW005；过期/未同步/awaitingRead未清/obs<lastSentTick→`CURSOR_PENDING+007`不关窗；fresh+synced+identity且 cursor有物→按上节plan/010；cursor空→阶段CLOSING、closeAllowed=true、status `CLOSED`（C03无CLOSING的CloseStatus值；P041必须看closeAllowed+phase，不得把初始允许当成已收到服务端关闭确认）、restorePlan空。CLOSING/CLOSED重复 close→ALREADY_CLOSED/closeAllowedfalse；对 IDLE/OPENING/YIELDED/FAILED→NOT_OWNED 绝不关玩家窗。`onClosed` 仅CLOSING生效→phase CLOSED；cursor.count>0→status CLOSED+cursorPending=true+RTS-INT-010+closeAllowed=false（不记成功/已存）；空→CLOSED无码。
- **yield**：trigger 仅 `player_takeover/esc/ui_open/pause/emergency`（其他IAE）；对 OPENING/CONFIRMED/CLOSING 立即 `YIELDED`，yieldTrigger保存，awaitingRead=false、authorizedUnsent清空（未发丢弃不可 markSent，ledger仍NOT_SENT）；已经 markSent的 ledger保持 UNKNOWN/TIMEOUT不改（已发保持未知）；abortedPending=存在未发授权或已发未 settle op；cursorPending=latest.cursor.count>0；cursorBlocked按归还规划；blocked→code `RTS-INT-010`，否则无码。之后 authorize→`RTS-INT-011` 并留 NOT_SENT；close→NOT_OWNED。恢复必须 P041 新 `WindowProtocol`（新 seed >旧值）+新 beginOpen/openSeq+重读。
- 语言：`automation.windowproto.lang` en/zh 各9键 `rts.automation.windowproto.code.<004/005/006/007/008/010/011/016/018>` 同键 UTF-8无BOM，值英文/中文含义完整；通过 P016 LanguageFragmentTest。

## 验证证据

> 离线完整 `GRADLE_USER_HOME` + TEMP ASCII镜像 `p033-build-ascii`；JDK25 daemon/JDK17 工具链。**未实机/未打包/未联网/未改版本**。

| 验证 | 命令 | 结果 |
|---|---|---|
| 定向纯测（最终代码，含身份顺序修正后重跑） | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.window.WindowSessionProtocolTest" --console=plain`（另最终整树内亦跑） | `BUILD SUCCESSFUL`；JUnit XML `WindowSessionProtocolTest` **13 tests /0 failures/0 errors/0 skipped**（13个@Test逐条覆盖 §7 11边界：陈旧/未同步/确认；预测窗+开窗超时3尝试；同步超时重试耗尽；身份各字段/旧openSeq/确认后窗口ID变；丢失/预测后006+已发UNKNOWN；点击固定顺序/已烧毁/018 replay；首结果/读后屏障/PARTIAL/TIMEOUT·UNKNOWN；重复/未知/未发结果/账本满；游标归还+回读后CLOSING+CLOSED；禁用角色/步数上限/规划顺序；让出未发已发+游标blocked、读数过期close、onClosed有物、非法参数/016）。 |
| 全树门禁（最终提交树） | `gradlew.bat compileRtsAutoCoreJava r2Check --console=plain` | **BUILD SUCCESSFUL in 45s**；`rtsPureTest` **130 classes /544 tests /0 failures/0 errors/0 skipped**（主线531 + P033 13，含 P016 ArchUnit/语言/边界守卫全绿），`r2Test` **16 classes /46 tests /0 failures/0 errors/0 skipped**；合计 **590 PASSED /0 FAILED**。 |
| 静态/越界 | `git diff --cached --check`、import/文件清单 | 12生产全部在 `autocore.window`，纯 Java/`api.interact`/`api.world`；零 MC/Forge/Gson/LWJGL/`automation.*`/旧 `com.gtnhrts.*`；无静态可变；测试仅1类；语言2文件各9键无BOM；只加本交接，无构建/API/CI/旧文件修改。 |
| 实机 | — | **未实机**（纯状态机，无 opening/click/close 发包；真实窗口/点击/游标/关闭由 P041 按04 K10验证）。 |

## 偏离 / 接缝 / caveat（供总控复核）

1. **C03 WindowIdentity 无 face 字段**：包 §6 把 `target` 写为“维度+坐标+面”，但冻结的 `api.interact.WindowIdentity.target` 仅 `WorldPos(dimension,BlockPos)`，无 BlockFace。本实现比较 `identity.target` 与 `attempt.target.pos` 的维度+坐标全等，**无法从 WindowIdentity 读回/比较面**；未改 API/未猜。P041 必须在开窗时把 `InteractionTarget.face` 绑定到此次 attempt，并且只有该请求对应的服务端观察才喂入本协议；如果 P041 无法证明面一致，应按缺口停报 `BLOCKED`/`NEED_SHARED_CHANGE`，不得把“位置对”当“面已验证”。这是冻结契约缺口，不阻塞本纯状态机其余行为。
2. `WindowReadDecision`/`ClickDecision` 记录没有 detail 字段（严格照 §4）；P041 按当前调用上下文/账本/阶段生成诊断 detail：predicted（OPENING+004+windowId0）、readRequired（CONFIRMED+007+awaitingRead）、slotChanged（CONFIRMED+007+槽token/count不符）、unsynced（007+非synced）、ledgerFull（018+replayed=false且ledger满对应新opId）；openTimeout/syncTimeout由`tick`后attempt是否变更与 openedAtTick判定。Code是完整 `RTS-INT-<NNN>`，messageKey=`rts.automation.windowproto.code.<NNN>`。
3. `CloseStatus.CLOSED` 用作“close allowed”的 decision status（enum无CLOSING值），**仅当 `closeAllowed=true` 且phase转CLOSING**；服务端真正关闭确认仅由P041关包回执或本协议`onClosed`后的phase CLOSED表达。P041不得只凭status CLOSED就认为远端已关。
4. `authorizeClick` 的 windowId 校验：OPENING 只要 `windowId>0` 是合法服务端分配；CONFIRMED 后要求保持confirmedIdentity.windowId一致，变化→005。六字段中 face 缺口见1。
5. 被拒 opId 在 ledger 中状态均 `NOT_SENT/sent=false/acceptedCount=0`，但内部 `authorizedUnsentOps` 只含通过全部预检者，故 `markSent` 对预检被拒者返回false；P041不应尝试。ledger满的“新opId”无法登记（不挤旧账），后续同 id 仍按未登记新尝试处理直到有空间；这是“有界+不挤旧账”的口径，请 P041 在账本满时停会话而非依赖该未登记 id 的封存。
6. `recordResult` 在状态 `UNKNOWN` 的首个结果即使值为 `UNKNOWN`/`TIMEOUT` 也封存（内部settled集），后续结果不能覆盖；acceptedCount 对 ACCEPTED/PARTIAL 原值保留（不校验<=expected），对 REJECTED/TIMEOUT/UNKNOWN 归一0。`awaitingRead` 仅新鲜同身份 onSnapshot 且 observedAt>=lastSentTick 清；recordResult不清。
7. `onWindowLost` 在 OPENING/CONFIRMED/CLOSING→FAILED006；其它已终态不改phase但仍返回code006 decision（P041在终态忽略即可）。
8. 没有任何实机或发包验证；P034/P035尚未提供的 `containerType/expectedLayoutDigest/WindowSnapshot` 由 P041/适配层供应；P048只读决策码/账本证据；P049恢复须新协议实例。`expectedLayoutDigest`/expectedType空→本协议016，但 adapter 报不支持由 P041 映射，本协议不猜。

## 给后继（P041）

- 每会话 `new WindowProtocol(单调seed, WindowProtocolConfig.defaults())`；`beginOpen`→按 `WindowOpenDecision.retryOpen/openSeq` 用新 openSeq 重发；只把该 openSeq/实际开窗目标与 layout 的只读快照喂 `onSnapshot`；旧 seq 读数保留旧标识。
- 只在 `authorizeClick(...).allowed()` 后实际发一次包并立刻 `markSent(opId,tick)`；`allowed=false` 回 NOT_SENT收据带 decision.code；replay018返回原收据不得再发；收据以服务端/读回 `recordResult` 首结果为准，之后必须 `onSnapshot` 完整新鲜读数清屏障才可新 opId；被拒旧 opId 永不复用。
- `close`：只有 `closeAllowed=true` 才发关闭；`CURSOR_PENDING`+restorePlan 时逐步用新 opId合法 PLACE+回读，游标清后重新 close；010/007不得关；`onClosed` cursor有物必须记证据/告警不记成功；`yieldToPlayer` 立即停止自动操作，交由P041/P019/P044清理，不点击不关窗。
- P048诊断只读决定码/messageKey/ledger/状态，不另造窗口状态；P034/P035提供稳定类型/layout digest/slot role/maxStack。

## 下一步

- 请总控复核合入；如认为 C03 face缺口需补字段另案修订，不在P033擅改API。未实机待P041验收。
