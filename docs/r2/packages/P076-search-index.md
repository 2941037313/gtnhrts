# P076 · 物品/流体/配方/机器搜索与拼音索引

| 字段 | 值 |
|---|---|
| 包 ID | P076 |
| 名称 | 物品/流体/配方/机器搜索与拼音索引 |
| 模块 | `rtsAutoCore` + `rtsAutomation` |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-K |
| 顺序 | 见 `03` |
| 前置包 | P030、P050、P054 |
| 后继影响 | P110（UI 搜索）、P116（NEI）、P132（AI 查询） |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/search/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/search/**`；纯/MC 测试；lang `automation.search.lang` |
| 完成后仓库状态 | 启动可建/增量更新索引；按中英/拼音/首字母/注册名/模组/机器/流体/配方检索；同一对象一条；稳定排序；索引失败有诊断；不阻塞主线程 |

## 1. 目的与四层边界

**做什么**：为 R2 自有搜索（无 NEI 也可用）建立索引：物品（名称/注册名/模组/流体/机器/配方/页面/蓝图）及中英/拼音/首字母；支持子串/前缀/分词/精确 key；按 `SearchItem` 稳定排序（score 后 key）；离线/启动构建与增量更新；供 UI（P110/P116）、AI 查询（P132）、配方选择（P064）使用。

**不做什么**：不改 NEI 数据；不读网络/文件外部词典；不引入 pinyin 库（可内置/预生成拼音表或使用已有本地数据；如无可靠数据只做中英/注册名，不伪造拼音）；不按显示名当身份；不把搜索结果当库存；不阻塞主线程；不写团队/服务端；不搜未加载自定义数据。

**以什么形式**：`SearchIndex`（不可变构建/增量）、`SearchQuery`、`SearchItem`（C07）、`SearchResult`、`SearchIndexSource`（物品/流体/配方/机器/页面/蓝图）；纯 `autocore.search`（索引/分词/评分/排序/拼音数据若纯）；MC `automation.search`（从游戏注册表/配方/机器/翻译读取）；索引 revision；UI 查询经 API。

**做到什么程度**：查询 95% <50ms（索引就绪/大库存，P142 基准）；中英/拼音/首字母/注册名/模组/机器/流体/配方可用；同一对象一条不重复；无结果/索引未就绪/异常有诊断，不误报没物品；索引随注册/语言/模组变化更新；不阻塞主线程；缺模组数据跳过；不引入新依赖（拼音处理方式需在包内明确，若无法可靠生成则只支持中英并记录限制）。

## 2. 上下文与接口

- `C07`（SearchItem/SearchItem.kind/key/names/score/icon/badge）、`C04`（配方）、`C02`（资源键）、`C03`；`P030` 物品键、`P050` 配方、`P054` 机器、`P110` UI、`P116` NEI、`P010` 诊断。
- 类型：`SearchIndex(revision, size, search(query) -> List<SearchItem>)`；`SearchQuery(text, kinds, limit, exactKey, modFilter)`；`SearchIndexSource.items()/fluids()/machines()/recipes()/pages()/blueprints()`；`SearchItem` C07 字段；`SearchDiagnostic`；`SearchIndexBuilder`。
- 索引内容：物品（注册名、本地化中英、模组、meta? 同注册名不同 meta 可合并/分开—由 `key` 稳定区分；以 P030 的 ItemKey 为准）；流体；机器（MachineSpec machineId/名称）；配方（RecipeId/产物/机器/来源）；页面（R2 页）；蓝图（名称/尺寸/来源）。
- 名称来源：游戏本地化/语言片段；中英双语；拼音/首字母：若项目内无可信拼音数据，写死“仅中英/注册名；拼音作为可选扩展，缺数据不伪造”，并在包内给实现方式；不能引入第三方库（除非 C10 允许；不允许）。为 2.0 目标可预置轻量拼音首字母表（内置数据文件，来自许可兼容来源；需许可记录）或明确只做中英/首字母注册名。**选择**：内置一份小型常用汉字拼音首字母映射（仅首字母，避免完整拼音库）；若无法在包内提供可靠数据，只支持中英+注册名并在回执标限制；不假装支持拼音。
- 评分：精确 key > 前缀 > 词首 > 子串 > 模糊；同分按 kind/key 稳定；限制默认 50；不重复（同 key/kind 一条）；不按库存/历史改变排序（避免隐式偏好）。
- 索引：启动后台/分帧构建；注册/语言变化/配方 revision → 重建/增量；查询只读快照；未就绪返回 `INDEX_BUILDING`（不误报空）；异常保留旧索引+诊断。
- 性能：10k 库存/配方混合查询 p95 <50ms（P142）；构建不阻塞主线程；内存有界；取消/过期不覆盖新索引。
- 隐私：索引只含游戏/模组公开数据与本地页面/蓝图名；不含玩家私有备注/坐标/地址/密钥；不写日志。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 无索引/构建中 | 状态 BUILDING；不误报无结果；UI 提示 |
| 2 | 同对象多种名称 | 合并一条；不重复；key 稳定 |
| 3 | 中英/首字母/注册名 | 命中；排序稳定 |
| 4 | 拼音无可靠数据 | 不伪造；标限制；中英/注册名可用 |
| 5 | 同分/多 kind | 稳定排序；限制 50；可查精确 key |
| 6 | 大索引/查询慢 | p95 目标/分页；不阻塞主线程；报告 |
| 7 | 注册/语言/配方变化 | revision 更新；旧结果不覆盖；重查 |
| 8 | 索引异常/构建失败 | 保留旧索引+诊断；不空当正常 |
| 9 | 未装模组/缺数据 | 跳过该来源；不崩溃；报告 |
| 10 | 私有/敏感数据 | 不入索引/日志；无地址/密钥/备注 |
| 11 | 无 NEI | 自有搜索仍工作；NEI 桥不可用不影响 |
| 12 | 查询注入/超长 | 限制/拒绝；不 OOM/不卡 |

## 4. 验证与交付

- 纯测试：分词/评分/排序/去重/限制/拼音（如支持）/构建中/异常/大索引；不依赖 MC。
- MC 测试：从注册表/配方/机器/语言片段构建；实机：中英/拼音/机器/流体/大库存/NEI 冲突；记录版本/未实机。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.search.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.search.*" --console=plain
```
- GitHub 交付：分支 `pkg/P076-search-index`；PR `[P076] 搜索索引`；标签 `r2` `wave-3` `priority-p1` `module-automation`；不改 API/build/CI/旧代码；不引入第三方库；不写团队/服务端；缺 API 写 BLOCKED。回执：索引来源/评分/拼音决策与许可、测试/性能、未实机项。
