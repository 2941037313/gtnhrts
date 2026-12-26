# GTNH-RTS 纯客户端 UI 接口文档（UI API Reference）

> **包路径**：`com.gtnhrts.api.ui`  
> **总入口**：`RtsUiApi`  
> **架构特性**：100% 纯客户端实现，**无任何聊天指令绑定**（已移除 `/ai` 指令），已生效的配置保存到 `config/gtnhrts.cfg` 或当前存档配置目录。生产期间处于待生效状态的修改保留在当前世界会话。

---

## 一、总入口与全局状态：`RtsUiApi`

```java
import com.gtnhrts.api.ui.*;
```

| 子系统入口方法 | 返回类 | 负责能力 |
|---|---|---|
| `RtsUiApi.ai()` | `AiUiApi` | AI 对话、事件监听、厂商预设、API 参数、连接测试、本地 HTTP 服务、30 项工具直调 |
| `RtsUiApi.crafting()` | `CraftingUiApi` | 物品模糊搜索、库存查询、多阶段合成规划/启动、队列、NEI 配方钉选、站点、清机、存取料 |
| `RtsUiApi.storage()` | `StorageUiApi` | 工作区范围和历史权限的兼容接口 |
| `RtsUiApi.projection()` | `ProjectionUiApi` | RTS 幽灵投影、AE2 零 GUI 直拉开关、StructureLib 全息多方块自动建造 |
| `RtsUiApi.demolition()` | `DemolitionUiApi` | GTNH 安全 1x1 拆除队列、防 3x3 误拆、破后冷却、单格/区域/连锁拆除 |
| `RtsUiApi.crops()` | `CropsUiApi` | CropsNH 目标育种、排田与种植条件预览、提属性（Gr/Ga/Re）、农田区管理 |
| `RtsUiApi.bees()` | `BeesUiApi` | 林业 / Gendustry 自动育种、附近蜂箱扫描、突变表查询 |
| `RtsUiApi.tc4()` | `Tc4UiApi` | 神秘时代研究台、要素用料、坩埚与注魔 |
| `RtsUiApi.botania()` | `BotaniaUiApi` | 植物魔法五类设备的独立任务 |
| `RtsUiApi.oresim()` | `OreSimUiApi` | 存档种子管理、GTNH 矿脉/地下油田预测、ESP 渲染配置、种子引导自动挖矿 |
| `RtsUiApi.lines()` | `ProductionLineUiApi` | 统一编辑机器、进出料、批次配方、持续供货与保护区域 |
| `RtsUiApi.tinkers()` | `TinkersUiApi` | 匠魂（Tinkers' Construct）多部件定制工具与冶炼炉队列/合成 |
| `RtsUiApi.world()` | `WorldNavUiApi` | 玩家坐标、准星方块坐标、自动寻路、扳手连接、物品右键交互、RTS 俯视视角开关 |
| `RtsUiApi.config()` | `ConfigUiApi` | 运行时通用模组参数读写（自动保存） |

### 全局操作与总览快照（`RtsUiApi.get()`）

- `RtsUiApi.GlobalStatusSnapshot getGlobalStatus()`：单次读取全部模块实时总览状态（世界状态、玩家坐标、维度、活跃合成任务、AE2 无线终端、站点/可读箱子数、待建投影/待拆队列、可恢复中断任务、农田/养蜂/TC4/挖矿/产线/AI 忙碌与本地 HTTP 状态）。
- `UiActionResult stopAll()` / `stopAll(boolean notifyChat)`：一键停止所有自动化任务。
- `boolean hasRecoverableJob()` / `String getRecoverySummary()` / `UiActionResult resumeInterruptedJob()`：断点续做检查与一键恢复。
- `String getLastNotice()` / `String getModVersion()`

所有写操作统一返回 **`UiActionResult`**：
```java
public final class UiActionResult {
    public final boolean ok;       // 是否成功
    public final String code;      // "OK", "NOT_IN_WORLD", "BUSY", "INVALID_ARG", "NOT_FOUND" 等
    public final String message;   // 可直接用于 Toast / 状态条提示的中文说明
}
```

---

## 二、AI 助手 UI 接口：`RtsUiApi.ai()` (`AiUiApi`)

### 1. 对话发送、历史记录与取消

```java
AiUiApi ai = RtsUiApi.ai();

// 发送自然语言指令（异步执行，自动将 USER / TOOL_CALL / ASSISTANT / ERROR 写入 UI 消息日志）
UiActionResult r = ai.sendMessage("帮我合成一个砖高炉");

// 或带单次完成回调（保证在 Minecraft 客户端主线程回调！）
ai.sendMessage("帮我合成一个砖高炉", outcome -> {
    // outcome.success, outcome.reply, outcome.error, outcome.executedTools
});

// 状态查询 & 取消
boolean busy = ai.isBusy();
String phase = ai.getActivePhase();         // 例如 "思考中..." / "调用工具: start_craft" / "整理最终回复..."
UiActionResult cancelRes = ai.cancelCurrentRequest();

// 获取持久化内存对话气泡（开关 GUI 不丢失；每条消息含单调递增 id，方便 UI 增量刷新/滚动）
List<AiChatLog.Message> msgs = ai.getMessages();
// Role 枚举: USER, ASSISTANT, TOOL_CALL, SYSTEM, ERROR
// TOOL_CALL 气泡自带 toolName / toolArgsJson / toolResultJson，UI 可做折叠详情卡片

// 清空对话历史（同时清空 LLM 上下文和 UI 气泡日志）
ai.clearConversation();

// 手动插入本地系统提示气泡 & 获取快捷提示词芯片列表
ai.appendSystemNotice("已切换至 DeepSeek 模型");
List<String> quickPrompts = ai.getQuickPromptSuggestions();

// 轻量状态快照（供标题栏/角标渲染）
AiUiApi.AiStateSnapshot state = ai.getState();
```

### 2. 响应式 UI 事件监听（所有回调保证在 MC 客户端主线程触发）

```java
AiUiApi.AiUiListener listener = new AiUiApi.AiUiListener() {
    @Override
    public void onMessageAdded(AiChatLog.Message message) {
        // 新气泡到达（USER / TOOL_CALL / ASSISTANT / ERROR / SYSTEM），刷新滚动条到底部
    }

    @Override
    public void onBusyStateChanged(boolean busy, String activePhase) {
        // 切换 [发送]/[取消] 按钮及顶部状态栏文字（如 "调用工具: search_items"）
    }

    @Override
    public void onToolCalled(String toolName, String argsJson, String resultJson) {
        // 实时工具调用通知（多轮 Function Calling 过程中每调用一个模组工具立即回调！）
    }

    @Override
    public void onTurnFinished(OpenAiCompatClient.ChatOutcome outcome) {
        // 整轮对话完成
    }

    @Override
    public void onHistoryCleared() {
        // 清空列表
    }

    @Override
    public void onConfigChanged(AiUiApi.AiConfigSnapshot config) {
        // 配置/预设/本地服务器状态变更时同步刷新设置表单
    }
};

// 在你的 GuiScreen.initGui() 注册，在 GuiScreen.onGuiClosed() 注销：
RtsUiApi.ai().addListener(listener);
RtsUiApi.ai().removeListener(listener);
```

### 3. 模型配置、一键厂商预设与连接测试

```java
AiUiApi ai = RtsUiApi.ai();

// 读取当前配置快照（绑定 UI 表单）
AiUiApi.AiConfigSnapshot cfg = ai.getConfig();
// 字段：apiEnabled, baseUrl, apiKey, maskedApiKey, hasEffectiveApiKey,
//      model, maxToolRounds, systemPromptExtra,
//      localServerEnabled, localServerPort, localServerToken,
//      localServerRunning, localServerBoundPort, localServerBaseUrl

// 获取内置 7 个厂商预设（OPENAI / DEEPSEEK / SILICONFLOW / QWEN_DASHSCOPE / GEMINI_OPENAI / OLLAMA_LOCAL / LM_STUDIO_LOCAL）
List<AiProviderPreset> presets = ai.getProviderPresets();
ai.applyProviderPreset(AiProviderPreset.DEEPSEEK); // 一键填入 URL + 推荐模型并保存（保留原有 Key）

// 单项修改（均自动持久化到 config/gtnhrts.cfg）
ai.setApiEnabled(true);
ai.setBaseUrl("https://api.deepseek.com/v1");
ai.setApiKey("sk-xxxx");
ai.setModel("deepseek-chat");
ai.setMaxToolRounds(6);
ai.setSystemPromptExtra("优先使用 AE2 无线终端");

// 设置表单一键批量保存
UiActionResult saved = ai.updateLlmConfig(
    true, baseUrl, apiKey, model, maxToolRounds, extraPrompt
);

// 异步测试连接（[测试连接] 按钮，客户端主线程回调延迟 ms 与成功/报错原因）
ai.testConnectionAsync(result -> {
    // result.ok, result.message 例如 "连接成功 (312ms): OK"
});
```

### 4. 本地 HTTP+JSON 服务控制（供外部 Agent / MCP / 外部 WebUI 接入）

```java
UiActionResult srvRes = ai.setLocalServerConfig(true, 25575, ""); // 仅绑定 127.0.0.1，支持可选 Bearer Token
ai.startLocalServer();
ai.stopLocalServer();
boolean running = ai.isLocalServerRunning();
int boundPort = ai.getLocalServerPort();
String url = ai.getLocalServerBaseUrl(); // "http://127.0.0.1:25575/api/v1"
```

外部 HTTP 端点一览（`127.0.0.1:<port>`）：
- `GET /api/v1/health` — 健康检查与版本
- `GET /api/v1/tools` — 获取全部 30 项 OpenAI Function Calling 工具定义
- `GET /api/v1/status` — 获取实时游戏状态 JSON
- `POST /api/v1/tools/call` — Body `{"name":"start_craft","arguments":{"query":"砖高炉","count":1}}`
- `POST /api/v1/tool/<toolName>` — 快捷路径直调指定工具
- `POST /api/v1/chat` — Body `{"message":"帮我合成砖高炉"}`（触发内置 LLM 多轮思考与调用）

#### BetterQuesting 任务书

通过 `POST /api/v1/tool/<工具名>` 传入 JSON。所有操作针对当前玩家与当前世界。

| 工具 | 参数 | 用途 |
|---|---|---|
| `quest_status` | `{}`、`{"chapterId":"章节 UUID"}` 或 `{"questId":"任务 UUID"}` | 依次查询章节、任务列表、子任务进度与物品需求 |
| `quest_detect` | `{"questId":"任务 UUID"}` | 请求原生任务检测。有未完成的标准消耗项时提示使用提交接口 |
| `quest_submit` | `{"questId":"任务 UUID"}` | 对整个任务执行任务书的手动检测与提交，服务端按规则扣除对应材料 |
| `quest_checkbox` | `{"questId":"任务 UUID","taskId":0}` | 勾选指定复选框，编号取自任务详情 |

操作返回 `sent: true` 后，等服务器同步，再用 `quest_status` 查看 `complete` 和物品进度。只读查询不会触发提交。

### 5. 全部 30 项模组工具发现与直调（可供 UI 工具面板/调试器/快捷宏使用）

```java
List<AiUiApi.ToolDescriptor> tools = ai.getAvailableTools(); // 30 项：name, description, parametersSchemaJson
String rawOpenAiSchema = ai.getOpenAiToolsJsonString();
String jsonResult = ai.executeToolSync("get_status", new JsonObject());
ai.executeToolAsync("start_craft", argsJson, resJson -> { /* client thread */ });
```

---

## 三、合成、搜索、库存、队列与站点：`RtsUiApi.crafting()` (`CraftingUiApi`)

| 方法 | 说明 |
|---|---|
| `searchItems(String query, int limit)` | 中英文/注册 ID 模糊搜索 GTNH 全部可合成物品 + 库存物品，返回 `List<ItemSearchResult>`（含 `ItemKey`, `craftable`, `stock`, `iconStack`） |
| `resolveExactItem(String registryId, int meta)` | 精确解析 `registryId@meta`（支持 `fluid:`）为 `ItemKey` |
| `queryStock(String filterQuery, int limit)` | 查询玩家背包 + AE2 + 合法可读箱子合并库存，返回 `List<StockEntry>` |
| `getAvailableStockMap()` | 返回完整 `Map<ItemKey, Integer>` 库存快照 |
| `planCraft(ItemKey target, int count)` | 预览多阶段合成树 `ProductionPlan`（不启动执行，含 `stages` 与 `missing` 缺料明细） |
| `startCraft(ItemKey target, int count)` / `startCraftByQuery(query, count)` / `startCraftByRegistryId(id, meta, count)` | 启动多阶段自动合成 |
| `getActiveJob()` / `setPauseNewDispatches(boolean)` / `isRunningQueue()` | 当前执行中的合成任务详情快照 & 暂停派发新机器开关 |
| `getQueueEntries()` / `getSelectedQueueIndex()` / `setSelectedQueueIndex(idx)` | 生产队列条目与选中项 |
| `addToQueue(key, delta)` / `setOrAddQueueEntry(key, count)` / `adjustQueueCount(idx, delta)` / `removeQueueEntry(idx)` / `clearQueue()` | 队列增删改 |
| `scanAndReplanQueue()` / `startQueueAll()` / `startQueueEntry(idx)` | 重扫基地并重规划队列 / 启动队列执行 |
| `pinRecipe(item, machineOrRecipeId)` / `clearPinnedRecipes()` / `getPinnedRecipes()` | 钉选/清空特定物品的指定配方或机器 |
| `scanStationsAroundPlayer()` / `getStationsSortedByDistance()` / `getStationsByType(StationType)` | 扫描与获取基地站点（每条 `StationSnapshot` 含距离、黑/白名单状态、缓存状态） |
| `walkToStation(pos)` / `cleanupMachine(pos)` | 寻路前往站点 / 清理机器残留物品与流体（保留编程电路） |
| `fetchFromStorage(key, count)` / `putItemIntoContainer(pos, key, count)` / `depositSurplusToChest(freeSlots)` | 取料 / 放料 / 自动整理背包存仓 |
| `startStorageIndex(forceRefreshWireless)` / `clearStorageCache(deleteDiskFile)` / `getCachedStorageCount()` / `hasLinkedAe2WirelessTerminal()` | 存储箱子索引、缓存管理与 AE2 无线终端状态 |

---

## 四、仓储读取范围与存档兼容接口

`RtsUiApi.storage()` 提供 `StorageUiApi`。下表中的旧过滤接口供已有存档和调用方使用。工作区只提供移除、恢复和限定基地范围。不要用存档字段生成点选菜单。

| 方法 | 说明 |
|---|---|
| `getConfig()` | 获取 `StorageConfigSnapshot`（当前模式、水平半径、垂直限高、全部开关、白/黑名单方块与区域列表、当前可读箱子数） |
| `setFilterMode(StorageFilterMode)` / `cycleFilterMode()` | 切换 `BLACKLIST` / `WHITELIST` / `HYBRID`（立即生效并持久化） |
| `setHorizontalRadius(int)` / `adjustHorizontalRadius(int delta)` | 调整水平/球形半径（`4..256`） |
| `setVerticalRadius(int)` / `adjustVerticalRadius(int delta)` | 调整垂直高度限制（`0`=球形，`1..128`=圆柱限高） |
| `setWhitelistRespectsRange(boolean)` | 白名单模式是否受范围限制 |
| `setHybridIncludeInRange(boolean)` | 混合模式策略：`false`=白名单大区+黑名单抠洞，`true`=范围内非黑名单+范围外白名单 |
| `setAllowAe2InWhitelistMode(boolean)` | 白名单模式下是否允许读取 AE2 无线终端 |
| `toggleWhitelistBlock(pos)` / `addWhitelistBlock(pos)` / `removeWhitelistBlock(pos)` | 切换、添加或移除一格白名单，框内也只改这一格 |
| `toggleBlacklistBlock(pos)` / `addBlacklistBlock(pos)` / `removeBlacklistBlock(pos)` | 切换、添加或移除一格仓储黑名单，框内也只改这一格 |
| `clearStorageBlock(pos)` / `clearLookedBlockLists()` | 清除指定坐标或准星所指一格的仓储标记。保留存取方向、被动保护与产线设置 |
| `addWhitelistRegion(label, c1, c2)` / `addBlacklistRegion(label, c1, c2)` | 单格和框选均以后一次标记为准。两种名单相交时，仅替换交集，剩余部分按原名保存为子框 |
| `removeWhitelistRegion(index)` / `removeBlacklistRegion(index)` | 删除列表中指定的一个区域 |
| `removeWhitelistRegionAt(pos)` / `removeBlacklistRegionAt(pos)` | 整体删除包含该坐标的所有同色区域。单格清除请使用 `clearStorageBlock` |
| `clearWhitelist()` / `clearBlacklist()` | 清空对应名单中的单格与区域 |
| `isWhitelistCovered()` | 旧名单重叠时保留黑名单。黑名单覆盖最后一格白名单后，默认混合模式仍限制范围扫描，直到重新标白或主动清空白名单 |
| `isStorageReadable(pos)` / `isInWhitelist(pos)` / `isInBlacklist(pos)` | 查询单个坐标当前读写权限 |
| `toggleLookedBlockWhitelist()` / `toggleLookedBlockBlacklist()` | 准星指向箱子一键加入/移出白名单或黑名单 |
| `getPassiveBlockedBlocks()` / `getPassiveBlockedRegions()` / `togglePassiveBlock(pos)` / `addPassiveBlock(pos)` / `removePassiveBlock(pos)` / `addPassiveRegion(label, c1, c2)` / `removePassiveRegionAt(pos)` / `clearPassiveRegions()` | 被动产线保护黑名单管理 |

---

## 五、RTS 投影、AE2 直拉与全息多方块：`RtsUiApi.projection()` (`ProjectionUiApi`)

| 方法 | 说明 |
|---|---|
| `getStatus()` / `getAllProjections()` | 获取投影全局开关/统计快照与全部幽灵投影条目列表 |
| `setProjectionModeEnabled(bool)` / `toggleProjectionMode()` | 投影模式开关 |
| `setAutoBuildEnabled(bool)` / `toggleAutoBuild()` | 自动建造开关 |
| `setUseAe2DirectPickBlock(bool)` | AE2 无线终端零 GUI 直拉方块开关（持久化） |
| `setUseStructureLibAutoBuild(bool)` | GT 多方块控制器放置后自动触发全息投影仪 + AE2 建造开关（持久化） |
| `setPlacementFacing(ForgeDirection)` / `rotatePlacementFacing(quarterTurns)` | 默认放置朝向控制 |
| `addProjection(pos, keyOrStack, facing, groupLabel)` / `rotateProjection(pos, turns)` / `removeProjection(pos)` / `removeProjectionsIn(positions)` | 添加、旋转、删除幽灵投影 |
| `clearAll()` / `clearFailed()` / `retryFailed()` / `undoLastAction()` | 清空、清理失败项、重试失败项、撤销操作 |
| `startStructureLibAutoBuild(controllerPos, maxClicks)` / `startStructureLibAutoBuildLookedBlock(maxClicks)` | 手动对指定坐标或准星指向的 GT 多方块控制器一键触发全息自动建造 |

---

## 六、安全拆除队列：`RtsUiApi.demolition()` (`DemolitionUiApi`)

| 方法 | 说明 |
|---|---|
| `getStatus()` / `getAllTargets()` | 获取拆除状态快照（开关、防 3x3、破后冷却 tick、队列长度）与全部待拆目标 |
| `setAutoDemolishEnabled(bool)` / `toggleAutoDemolish()` | 自动拆除队列执行开关 |
| `setAvoidAoETools(bool)` / `setPostBreakCooldownTicks(int 0..10)` | 禁用 3x3/AoE 工具与破后安全停顿 tick（持久化） |
| `addBlock(pos)` / `addBox(c1, c2)` / `addConnectedSameBlock(seed, maxBlocks)` | 添加单格 / 3D 区域 / 同类连锁方块到安全拆除队列 |
| `removeTarget(pos)` / `clearAll()` / `retryFailed()` / `undoLastAdd()` | 移除 / 清空 / 重试 / 撤销 |
| `mineSingleBlockNow(pos)` | 立即按 GTNH 工具匹配精确拆除单个方块 |

---

## 七、特色自动化子系统接口

### 1. CropsNH 农业杂交与提属性：`RtsUiApi.crops()` (`CropsUiApi`)
- `isAvailable()` / `getStatus()` -> `CropsStatusSnapshot`
- `previewOrder(CropPageState selection)` 返回多田预览。第一次可能正在计算，随后读取缓存。用 `details` 显示步骤和本轮用料，用 `warnings` 显示缺口。`reachable` 只表示能推导出品种路线，开工还要核对具体位置、材料和光照。
- `previewMutation(String targetCrop, String optionalZoneId)` 保留单田预览入口。
- `CropPageState.fields(store)` 返回勾选的农田，按优先田排在前面。`selectedMode()` 可为 `SEED`、`IMPROVE`、`BULK` 或 `LEVEL`。
- `CropsNhAutoController.get().startOrder(fields, selection)` 按选定模式启动。`pauseBreeding()` 保留进度，`resumeBreeding()` 按当前田况恢复，`stop()` 取消任务并清除断点。
- `startAutoMutation(targetCrop)` / `startStatLeveling(cropId, maxGr, maxGa, maxRe)`
- `startAutoMutationInZone(zone, targetCrop, alsoStatLevelAfter, maxGr, maxGa, maxRe)` / `startAutoStatLevelInZone(...)` / `startAutoFarmInZoneId(...)`
- `stop()`
- 农田区管理：`getAllZones()` / `getZone(id)` / `findZoneContaining(pos)` / `createAndSaveZone(id, name, x1, z1, x2, z2, cropY, underSoil)` / `removeZone(id)` / `getAllLiveMutations()`

### 2. 林业养蜂：`RtsUiApi.bees()` (`BeesUiApi`)
- `isAvailable()` / `getStatus()` -> `BeesStatusSnapshot`
- `startBreeding(String targetSpecies)` / `stop()`
- `findNearbyApiaries(int radius)` / `getAllLiveMutations()`

### 3. 农业与魔法中的附加功能

#### 神秘时代 `RtsUiApi.tc4()`

- `getAspectMaterials()` 读取当前玩家的要素注册表和可用库存。用 `snapshot.rows(tag)` 取得按单件含量降序排列的材料，`loading()` 表示还在分帧读取。没有库存的已选材料仍可取消。
- `setAspectMaterial(tag, key, selected)` 只改变当前要素的勾选。坩埚和蒸馏共用选择，默认不授权。投料必须对应仍有缺口且已获准的要素，同件物品的其他产出一并抵扣。自动选料优先减少消耗件数，件数相同再比较剩余要素。
- `getCrucibleRecipes(includeLocked)`、`scanNearbyCrucibles()`、`previewCrucibleFeed(recipe, count, pot)`、`startCrucible(recipe, count, pos)` 支持普通炼金和倍矿。达标后只用锅内现成的要素、水和背包或可用仓库中的催化剂加做整份，成品数可能大于目标。
- `getInfusionRecipes(includeLocked)`、`scanNearbyMatrices()`、`previewInfusionFeed(recipe, pos)`、`startInfusion(recipe, count, pos)` 用于注魔。优先利用可用源质。蒸馏副产物可装进普通罐或每支 8 点的安瓿。补罐会检查实际配方、研究、工作台和法杖，临时补料期间 `getStatus().infusionActive` 保持为真。
- `solveOpenResearchTable()` 处理已打开的研究台。坩埚与注魔分别支持暂停、继续和停止。

#### 植物魔法 `RtsUiApi.botania()`

入口为工具 → 农业与魔法 → 植物魔法。使用独立控制器，配方不写入终端或样板。

- `isAvailable()`、`getRecipes(kind)` 和 `scanNearby(kind)` 查询当前模组和许可设备。支持花药台、魔力池注魔、符文祭坛、泰拉凝聚板、白雏菊净化。
- `start(recipe, count, preferred)` 按目标成品数执行，传入 `null` 可自动选择设备。若指定了具体设备，设备失效时不会自动换台。
- `getStatus()`、`pause()`、`resume()` 和 `stop()` 用于查询和控制任务。玩家需提前建好结构并为耗魔设备提供魔力。白雏菊仅采集本轮放置的材料转化出的方块，放水需要封闭空位，完整采集雪块或冰需要单格精准采集工具。

### 4. OreSim 矿脉/油田预测与自动挖矿：`RtsUiApi.oresim()` (`OreSimUiApi`)
- `getStatus()` -> `OreSimStatusSnapshot`
- `parseAndApplySeed(raw, persist)` 返回输入和核验结果。普通整数按完整世界种子处理，`S48=值` 仅供本次矿脉预测使用。输入与地形或已探明矿脉冲突时保留原值。
- `setWorldSeed(long seed, boolean persist)` 设置完整种子。`clearSeed()` 清除当前值，`tryAutoDetectSingleplayerSeed()` 尝试读取单人存档种子。
- 预测：`findNearestVeins(query, radiusChunks, maxResults)` / `findNearestOilFields(query, radiusRegions, maxResults)`
- 自动挖矿：`startMineNearestVein(query, radiusChunks)` / `startMineVein(VeinRoll, fallbackQuery)` / `stopMiner()`
- ESP 配置：`setEspEnabled` / `setEspStyle` / `setEspRangeBlocks` / `setShowVeinCenters` / `setShowFluidFields` / `setShowAllVeinsInEsp` / `toggleVeinEsp` / `setVeinEspEnabled` / `getEnabledVeins` / `enableAllVeins` / `disableAllVeins`

### 5. 产线管理：`RtsUiApi.lines()` (`ProductionLineUiApi`)
- `getAllLines()` / `getLinesByMode(Mode)` / `getLine(id)` / `nextUniqueId(prefix)`
- `putLine(ProductionLine)` / `setLineEnabled(id, enabled)` / `toggleLineEnabled(id)` / `removeLine(id)`
- 工作区使用 `StorageAccessConfig.setRemoved(positions, storage, removed)` 和 `setRemovedArea(region, storage, removed)` 管理移除与恢复。`storage=true` 指仓储。`setWorkRadius(radius)` 同时调整机器和仓储范围。保留旧名单接口兼容历史配置。
- `UnifiedBindDraft.select(context, mode, label, callback)` 一次只执行页面指定的动作。普通视角和俯视共用草稿。`Tab` 切换视角，`Enter` 确认并提交坐标，`Esc` 取消。只有多方块修正与独立外置 IO 需要在两个步骤之间切换。
- `RegionAction` 统一工作区和俯视工具里的移除、恢复操作。`RegionDrawDraft` 处理基地范围、产线和农田。选区不会切换到其他用途。
- 产线编辑器收到坐标后更新 `FacilityDraft`。`draft.validate(...)` 检查设备、同组控制器、端口、大箱另一半、范围冲突以及每批投入和产出。`draft.build()` 根据设备和实际物料生成 `ProductionLine`。
- `ProductionLine.Setup` 保存管道供液、常驻工具、限定产物、编程电路、废液处理和同组控制器。`PortBinding.tank` 指实体储罐，`itemsOnly` 指只传物品。机器未指定的通道可以直接操作。`MultiblockBinding.overrides()` 表示手动修正的仓室类别。
- `putLine(line, draft.corrections)` 同时提交产线和仓室更改。只修正仓室时可以保留普通机器身份。运行时通过 `ProductionLineStore.forEditing()` 展示待生效的修改，实际派工仍读取当前已生效定义。`pending(id)` 表示等待应用。暂停保留占用，删除释放占用。
- 旧三点接口 `RegionDrawDraft.beginProductionLine`、`pickMachineIo`、`commitActive` 和区域重划仍可使用。新交互见[工作区与产线](docs/workspace.md)。

### 6. 匠魂工具：`RtsUiApi.tinkers()` (`TinkersUiApi`)
- `isAvailable()` / `isSmelteryAvailable()`
- `getAvailableTools()` / `getAvailableMaterials()` / `getMaterialSpec(id)`
- `buildCustomToolKey(...)` / `buildCustomToolStack(...)`
- `queueCustomTool(..., count)` 和 `craftCustomToolNow(..., count)` 默认优先换件，每单升级一把。没有同类工具时按数量新造。
- `candidates(tool)` 获取背包中的同类工具快照，`preferred(choices)` 优先选手持或唯一一把。有多把且没有手持时由玩家选定。
- `submit(tool, materials, count, original, createNew, now)` 传入四个槽位的材质 ID 和选定的原工具快照。`createNew=true` 明确新造，`now=true` 立即启动。旧工具失效时换件请求会失败。

### 7. 世界导航与交互：`RtsUiApi.world()` (`WorldNavUiApi`)
- `isInWorld()` / `getPlayerFeet()` / `getLookedBlockPos()` / `getCurrentDimensionId()`
- `walkTo(pos, range)` / `wrenchConnect(pos, sides)` / `useItemOnBlock(pos, itemKey, times, side)`
- `isRtsCameraEnabled()` / `toggleRtsCamera()`

### 8. 运行时模组设置：`RtsUiApi.config()` (`ConfigUiApi`)
- `getSnapshot()` -> `RuntimeConfigSnapshot`
- 全部 Setter 自动调用 `RtsConfig.save()`：`setStationScanRadius` / `setClickCooldownTicks` / `setMachineWaitTimeoutTicks` / `setMachineStallTimeoutTicks` / `setUseAe2DirectPickBlock` / `setUseStructureLibAutoBuild` / `setAvoidAoEToolsForDemolition` / `setDemolitionPostBreakCooldownTicks` / `setAllowPathBreakBlocks` / `setAllowPathPlaceBlocks` / `setAllowSprint` / `setFreeLook` / `setShowHud` / `setRenderPath` / `setToolMinDurability`
