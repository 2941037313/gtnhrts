# P076 · 物品/流体/配方/机器搜索与拼音索引 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `8367c85`**（最终clean分支 `pkg/P076-search-index @ d0f8bf4`，基82974cc，提交 `1ea06ba` feat / `41baa8b` test / `d0f8bf4` docs；2026-12-25 12:57 总控复核合入；最新含P080/P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 2m50s，**1225 PASSED/0 FAILED** = 纯测试803（既有797+P0766：SearchIndexTest6；189纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test422（既有417+P0765：SearchIndexRuntimeTest5；全部bad0）；与糖包旧基线757+384+11=1152一致无回归。diff18路径=autocore.search10生产+automation.search3生产+en/zh search语言各7键+纯测1+r2Test1+交接，仅本包无API/build/旧源，纯/runtime测试分别正常进rtsPureTest/r2Test无需OptionB。实现：SearchRecord/Query/Tokenizer/Index/Builder/Diagnostic+可选PinyinInitialProvider；runtime非阻塞Executor、旧revision不覆盖、FAILED不假空且lastGood保留、incremental按kind重采、单源异常跳过诊断。Caveats接受并披露：默认无内置拼音表（EMPTY，不伪造，需注入许可provider）；真实MC注册表适配仅反射best-effort物品/流体（无Bootstrap返空，未实机），recipes/machines/pages/blueprints仅注入列表；真实P050/P054/P079/UI/AI接线未做；未压测p95、未打包、未实机、无独立reviewer仅总控复核)
- 分支/worktree：`pkg/P076-search-index` @ `.agents/worktrees/P076-search-index`
- 执行者：糖包（dsh-z122b）；总控正式派工 P076（豆沙同步）；开工 2026-12-25 12:30:13 +08:00
- 基线：`rewrite-v2@82974cc73645cd55524bcdcf19c1d21cc4dce670`（代码同 a662bda，57 包 1141/0）
- 提交：`1ea06ba feat(r2-search): add bounded bilingual search index and non-blocking runtime`（10 纯 +3 automation +2 lang=15 文件）；`41baa8b test(r2-search): cover scoring, incremental updates and runtime failure handling`（2 测试文件）；本交接 docs 提交
- 写集：`src/rtsAutoCore/java/com/gtnhrts/rts/autocore/search/**` **10**；`src/rtsAutomation/java/com/gtnhrts/rts/automation/search/**` **3**；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/search/**` **1**；`src/test/java/com/gtnhrts/rts/automation/search/**` **1**；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.search.lang` **2**；本交接。无 API/build/CI/旧代码/其它包改动；纯核心正常进 rtsPureTest、runtime 正常进 r2Test，**无需 Option B / 无 NEED_SHARED_CHANGE**。
- 最后更新：2026-12-25 12:52（Asia/Hong_Kong）

## 纯核心（`com.gtnhrts.rts.autocore.search`，10 文件，仅 JDK + `api.ui.SearchItem`）

- `SearchRecord(kind,key,names,modId,iconKey,badgeKey)`：公共/模组公开可检索记录，kind 仅 `item|fluid|machine|recipe|page|blueprint`；key trim 非空≤512、稳定身份不按显示名；names 非空、去重、折叠空白、每项≤256/最多64；modId lower≤64；icon/badge 可空字符串。**不接收**库存/历史/坐标/玩家备注/地址/密钥；`SearchIndexSource` 六默认空方法（items/fluids/machines/recipes/pages/blueprints）+ `empty()`，缺来源返回空列表。
- `SearchQuery(text,kinds,limit,exactKey,modFilter)`：文本 display 后≤128；kinds 空=全、非空仅 SearchRecord 已知 kind；limit 1..200、`DEFAULT_LIMIT=50`；exactKey 可空≤512（空白归空）；modFilter lower≤64；`of(text)`/`exact(key)`/`limited(n)`。超长/非法 kind/limit 拒绝（IAE）；不保存库存/历史偏好。
- `SearchTokenizer`：`display` 去首尾/折叠 ASCII 空白（保留大小写）；`normalize` lower；`tokens` 按 letter/digit 连续段小写分词（`:` `_` `-` `.` 与空白等分隔；中文连续段一个词）；`forms` = normalized + 去分隔 compact + tokens，LinkedHashSet 有序去重。中英/注册名/带分隔注册名均可匹配；查询 token 上限由文本128保证。
- `PinyinInitialProvider`：可选可信数据接口 `initials(text)`；`EMPTY` 默认恒空（**发行不带未经许可/未验证的拼音表，不伪造拼音**）；`of(Map<Character,Character>)` 供装配注入已核许可字符→首字母表（未映射字跳过；结果只小写字母数字）。初始化失败 runtime/builder 捕获为诊断而非崩溃。
- `SearchIndex` 不可变快照：`revision,status,entries,diagnostics`；`search(String/Query)->List<SearchItem>` 只读无锁；非 READY 返回空且状态/诊断可区分（`BUILDING` 空不是“无对象”）。`building(rev)` 带 `RTS-SEARCH-001`/`rts.automation.search.diag.building`；`failed(rev,diagnostics)` 空项+`RTS-SEARCH-002`；`ready` 仅 builder 包内构造。`size`=唯一对象数，`diagnostics()` 不可变。搜索：
  - exactKey 命中 key 精确，分1000并只返回它（仍受 kinds/modFilter）；
  - 否则按下述分数降序→key升序→kind升序稳定排序，限 `limit`；相同 kind+key 只有一条（跨 kind 同 key 可各一条）；
  - 每个查询 token 必须匹配某条 forms：完整 form=120、前缀=90、子串=60、**仅 token 长度≥5 的 subsequence 模糊=25**；所有 token 得分求和，整句 normalized 命中 form +80 或前缀 +30；token 无匹配即不入选；无结果返回空列表；不向上/向下伪造、不 stock-adjusted。
  - `SearchItem` 直接用现有 C07 API：key/kind/names/modId/iconKey/badgeKey/score；names 含原始中英名集合 + 可选拼音首字母串 + key + modId；score 为内部正分 double。
- `SearchDiagnostic(code,messageKey,detail)`：稳定 `RTS-SEARCH-001..004`（building/buildFailed/sourceSkipped/pinyinUnavailable）+ 对应 `rts.automation.search.diag.*`；detail 稳定 token≤128，无库存/历史/玩家名/异常文本。
- `SearchIndexBuilder` 纯静态 deterministic：`build(rev,source[,pinyin])` 遍历六种 kind（固定顺序 item,fluid,machine,recipe,page,blueprint）；同一 kind+key 的记录合并 names/补齐空 icon/badge，重复 key 别名只一条；按 kind/key 排序；上限 `MAX_ENTRIES=100000`。某 kind 取源抛异常/null → 跳该来源 + `RTS-SEARCH-003` `source:<kind>`，其余来源仍 READY；单个 null/错 kind 记录跳过并记 `record:<kind>`；诊断最多64去重；拼音 provider 抛异常 → 空拼音 + `RTS-SEARCH-004`；整源构建错误向上抛由 runtime 处理。`incremental(previous,rev,source,changedKinds,pinyin)`：revision 必须更大且 changedKinds 为非空合法子集；只从来源重采 changedKinds，未变 kind 的既有 Entry 原样保留（仍用新 pinyin 重建匹配 forms）；previous 非 READY则退化为全量；不改 previous 快照；changedKinds 非法/revision不变抛 IAE。这是按来源种类增量，不做单条 diff。

## 宿主 runtime / 可选注册表适配（`com.gtnhrts.rts.automation.search`，3 文件）

- `SearchIndexRuntime implements AutoCloseable`：注入 `Executor` + `Supplier<SearchIndexSource>` + 可选 `PinyinInitialProvider` + 可选 `Consumer<SearchDiagnostic>`；初始 `SearchIndex.building(0)`（无假空）。`requestRebuild(rev)`/`requestIncremental(rev,Set<String>)` 仅校验 revision>latestRequested 后置 visible=BUILDING(rev) 并 `executor.execute`（非阻塞）；同/旧 revision 返回 false。任务完成时仅当 revision==latestRequested 且未关闭才发布；旧任务晚到丢弃不覆盖新索引。`incremental` 用发布时 lastGood 作 base（未变 kind复用；source/异常同样处理）。`snapshot()` 返回当前不可变快照；`search(query)` 当前非 READY 返回空（调用方读 status/diagnostics）；`lastGood()` 保留上一次 READY；`isBuilding()`。构建/supplier 异常 → visible=`FAILED`(rev,[buildFailed]) + 诊断，不修改 lastGood；executor 拒绝任务同样显式 FAILED（detail executor-rejected）并返回 false。关闭后请求返回 false/在途完成不发布；无静态可变、自身不创建线程/不读世界、不写日志/文件/网络。
- `MinecraftRegistrySearchSource implements SearchIndexSource`：只读可选适配；构造 `()` 或 `(recipes,machines,pages,blueprints)` 注入 P050/P054/页面/蓝图所有者提供的公开 `SearchRecord` 列表；items()/fluids() 仅用反射探测 `net.minecraft.item.Item` itemRegistry / `net.minecraftforge.fluids.FluidRegistry` 已注册表并尝试 `StatCollector.translateToLocal` 取本地化名；任何类/字段/方法缺失、无 Bootstrap 或反射异常都返回空列表（不崩溃、不伪造）；reflect 探测到条目生成 key/kind/modId/names 公共记录，不读玩家/库存。recipes/machines/pages/blueprints 本文件不直接接 P050/P054/P079/页面真实注册表，只消费注入列表（失配/未接则空）。注释与实际行为一致：非实机验证适配器。

## 语言（2 文件，7 键同键、UTF-8 无 BOM）

`automation.search.lang` en_US/zh_CN 各 7 键，全部 `rts.automation.search.*`：4 个诊断 message key 与 `SearchDiagnostic.KEY_*` 一致（building/buildFailed/sourceSkipped/pinyinUnavailable）＋status.unavailable/status.noMatch/limit.applied 3 条 UI 提示（BUILDING/空结果区分/截断提示文案）。不含库存/历史/玩家/地址/密钥；无旧语言/总表改动。全语言片段架构守卫在整树全绿。

## 验证证据

- 定向纯：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.search.*" --console=plain` → **BUILD SUCCESSFUL**；`SearchIndexTest` **6/6**（tokenizer 中英/注册名/分隔/forms/Query bounds/记录校验；别名合并去重、稳定排序、中英/注册/分数/limit/kinds/mod exact；building/FAILED 语义；可选拼音 provider 注入命中首字母+EMPTY 不伪造+provider失败诊断仍可英文检索；源失败跳 fluid+incremental 仅重采 item 保留 machine/旧快照 immutable/非法 revision-kind 拒绝；fuzzy 仅在≥5 token 子序列命中不误伤短词；确定性 tie key 升序）。
- 定向 R2：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.search.*" --console=plain` → **BUILD SUCCESSFUL**；`SearchIndexRuntimeTest` **5/5**（初始 BUILDING 不误报空、request 排队未执行仍 BUILDING、执行后 READY；异步队列旧 revision1 晚到不能覆盖新 revision2、未就绪查询空、新索引生效；supplier null 失败显式 FAILED+诊断+保留并查询 lastGood+后续 rev3 恢复；Direct executor full+incremental 仅换 item 保留 machine/旧快照不变、executor 拒绝显式失败、关闭后请求拒绝；MinecraftRegistrySearchSource 无 bootstrap 返回非 null 空/无异常 smoke）。
- **整树门禁**：ASCII mirror `C:\Users\jiran\AppData\Local\Temp\dsh-JYshmm\r2-p076` + `.\gradlew.bat r2Check --console=plain` → **BUILD SUCCESSFUL in 2m 26s**；JUnit XML：`rtsPureTest` **180 suites / 763 tests / 0 failures / 0 errors / 0 skipped**（既有757+P0766），`r2Test` **86 suites / 389 tests / 0 failures / 0 errors / 0 skipped**（既有384+P0765）；合计 **1152 PASSED / 0 FAILED**（基线82974cc 1141，净增11，无回归；P016 ArchUnit/语言/源规则/全既有套件绿）。
- 静态：纯核心10文件无 MC/Forge/Gson/第三方 pinyin 库/IO/网络/旧 com.gtnhrts；automation反射字符串位于 runtime适配，无 compile MC import；无新依赖/构建/版本/旧代码。无实机/未打包。
- **未实机**：未启动 GTNH 客户端/服务器；未接真实 Minecraft Item/Fluid 注册表条目/翻译（bootstrap不可用返回空）、未读真实 P050 配方/P054 机器/P079 蓝图/页面注册表、未做 NEI/P110/P116/P132 接缝、未做大库存 p95<50ms 实测。性能实测/真实注册表排行/翻译来源待 P110/P142 实机验证；本包只提供确定性纯评分/运行时框架，不声称真实注册表已接/已压测。

## 偏离 / caveat / 限制（非阻断，交摘要）

1. **拼音默认不伪造**：包说明允许“无可靠数据只支持中英/注册名并标限制”。本包无内置拼音表，`PinyinInitialProvider.EMPTY` 为默认，因此默认索引支持中、英、注册名、注册名分词/compact、机器/配方名、modFilter 等；拼音/首字母需装配注入有许可且验证过的 `PinyinInitialProvider`（`of(Map<Character,Character>)` 或实现），缺失不声称支持。测试用 fake 字符映射验证功能；没有第三方依赖/未经许可数据。
2. **真实 Minecraft/模组数据面未全面接入**：`MinecraftRegistrySearchSource` 仅反射 best-effort 物品/流体注册表，无 Bootstrap/类缺失返回空且不抛；无法确认本地混淆/反混淆字段方法名实机必命中（未实机）。recipes/machines/pages/blueprints 需由所有者在装配时注入公开 `SearchRecord`；P050/P054/P079/页面真实适配、配方修订监听、语言重载重索引等未集成；`SearchIndexRuntime` 也只是执行器/源注入的通用运行时（未注册模块/ServiceRegistry/线程池配置）。后继 UI P110/P116/AI P132 需自行接线。
3. **失败时旧索引位置**：`FAILED` 后当前 `snapshot/search` 为空且 status=FAILED，不把失败当无结果；上一个 READY 保留在 `lastGood()` 供调用方显式回退/诊断，不自动以旧索引伪装成当前索引；新 revision 成功后覆盖 lastGood。这是本包运行时口径。
4. **评分口径**：精确 key 固定1000；普通 token 命中分值 120/90/60/25（subsequence 仅 token≥5）、整句 exact +80/prefix +30，总分求和；稳定次序 score desc→key asc→kind asc；不按库存/历史/UI 偏好改变。Query 文本去空白后 casing 仅归一化匹配，不写回显示名；SearchItem.names 含 key/modId/可选 initials，UI 可按需隐藏。超长文本/限制非法在 SearchQuery 构造抛 IAE（调用方应先校验用户输入）；`SearchIndex.search(null)`/空文本返回空，不抛。
5. **别名合并**：同 kind+key 的多条记录合并 names、保留首条 modId、icon/badge 首个非空；若源在同一 key 下改变 modId/icon 不会逐项替换（下一次重建按源首条），这是有意一致；跨 kind 同 key 不合并（C07 kind 分层）。incremental 按 kind 全量重采，changedKinds必须准确由所有者告知（P050/P054等修订信号未接）。
6. **边界**：未写团队/服务端/网络/日志/文件；不接收玩家私有备注、库存、历史、坐标、地址、密钥；所有源数据仅公开游戏/模组/本地页面蓝图名。未引入第三方库/新依赖/未动 build/API/版本/旧码；无 Option B（常规纯测+r2Test）；未实机/未打包/无独立 reviewer，仅待山楂终审。

## 给后继 / 回执

```text
P076 search-index 完成回执（糖包 dsh-z122b）
- 结论：DONE_WITH_CAVEAT · 待豆沙预复核→山楂终审
- 分支/worktree：pkg/P076-search-index @ .agents/worktrees/P076-search-index；基线 rewrite-v2@82974cc（代码a662bda）
- 开工：2026-12-25 12:30:13 +08:00；提交：1ea06ba feat（纯10+automation3+lang2=15）、41baa8b test（2文件：SearchIndexTest6 + SearchIndexRuntimeTest5）、本docs交接；clean、未push/未自合
- 写集：rtsAutoCore/.../autocore/search 10 + rtsAutomation/.../automation/search 3 + rtsPureTest/.../autocore/search 1 + src/test/.../automation/search 1 + automation.search.lang en/zh 2 + docs 1；无 API/build/旧码/别包
- 测试：定向纯6/6，定向r2Test5/5；整树 ASCII r2Check BUILD SUCCESSFUL 2m26s → rtsPureTest 180套件/763 tests/0fail，r2Test 86套件/389 tests/0fail，合计1152/0（基线1141，增11无回归）；无实机/无真实注册表/未压测
- 给P110/P116/P132：SearchQuery/SearchIndex.search 返回 C07 SearchItem；SearchIndexRuntime非阻塞/旧rev不覆盖/FAILED不假空/lastGood保留；真实数据需所有者提供 SearchIndexSource（items/fluids/machines/recipes/pages/blueprints SearchRecord）并在装配注入许可PinyinInitialProvider/真实缓存刷新revision
- 关键限制：默认无拼音表（EMPTY）不伪造；MinecraftRegistrySearchSource仅反射item/fluid尽力且无Bootstrap返空；recipes/machines/pages/blueprints只消费注入公开列表，真实P050/P054/P079/翻译/自动更新/AI接缝未接；无实机/未打包
```

## 下一步

- 等待豆沙副队长预复核与山楂总控终审；如需补真实适配/API 口径/文案，只在 P076 写集内新增修正提交并同步，保持 clean、不自行 push/merge。
