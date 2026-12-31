package com.gtnhrts.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.building.topdown.util.RtsPinyinSearch;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.features.crops.CropBreeding;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java（零 Minecraft 运行时依赖）的 OpenAI Function Calling 工具 Schema 定义、
 * 对话请求体构建器、响应解析器以及中英文 GTNH 物品模糊搜索评分器。
 */
public final class AiToolSchema {

    private static final Pattern FALLBACK_JSON_BLOCK =
            Pattern.compile("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```", Pattern.CASE_INSENSITIVE);
    private static volatile int cachedToolCount = -1;

    private AiToolSchema() {}

    /** 已暴露 OpenAI 工具数量的快速缓存（避免每帧 HUD 重建 26 棵 Gson 树）。 */
    public static int getExposedToolCount() {
        int c = cachedToolCount;
        if (c >= 0) return c;
        c = buildOpenAiToolsJson().size();
        cachedToolCount = c;
        return c;
    }

    /** 解析后的单次大模型工具调用。 */
    public static final class ParsedToolCall {
        public final String id;
        public final String name;
        public final JsonObject arguments;
        public final String rawArguments;

        public ParsedToolCall(String id, String name, JsonObject arguments, String rawArguments) {
            this.id = id != null ? id : "call_0";
            this.name = name != null ? name : "";
            this.arguments = arguments != null ? arguments : new JsonObject();
            this.rawArguments = rawArguments != null ? rawArguments : "{}";
        }
    }

    /** 从兼容 OpenAI 的 {@code /chat/completions} 响应中解析出的助手回复轮次。 */
    public static final class ParsedAssistantMessage {
        public final String content;
        public final List<ParsedToolCall> toolCalls;
        public final JsonObject rawAssistantMessage;

        public ParsedAssistantMessage(String content, List<ParsedToolCall> toolCalls, JsonObject rawAssistantMessage) {
            this.content = content != null ? content : "";
            this.toolCalls = toolCalls != null ? toolCalls : Collections.emptyList();
            this.rawAssistantMessage = rawAssistantMessage;
        }

        public boolean hasToolCalls() {
            return !toolCalls.isEmpty();
        }
    }

    public static String buildDefaultSystemPrompt(String liveContextSummary, String extraPrompt) {
        StringBuilder sb = new StringBuilder();
        if (RtsI18n.isChinese()) {
            sb.append("你是 GTNH-RTS（格雷科技：新视野 2.9.0 纯客户端自动化模组）的内置 AI 指挥官助手。\n");
            sb.append("你可以通过调用工具（function calling）合法控制游戏内的纯客户端自动化功能：搜索物品、查库存、规划合成、启动多阶段自动合成、断点续做、清理机器残留、取料、存仓、放置 RTS 投影、调用 StructureLib+AE2 自动建造多方块、安全拆除方块、查询仓储使用范围、管理被动产线保护区、CropsNH 自动杂交突变与提属性、林业养蜂自动育种、神秘时代4研究台自动解题、OreSim 矿脉/油田预测与自动挖矿、查看产线列表、自动寻路等。\n");
            sb.append("玩家在工作区拉黑机器或仓储，在黑名单中解除拉黑。产线可暂停、恢复或删除，删除后可以从「已删除」还原。按 onlyListedStorage 判断“只用指定仓储”是否开启。旧版 mode 不代表当前开关，不要用它代替此开关。\n核心工作规则：\n");
            sb.append("1. 当用户说“合成/做/造 X”（例如“合成一个砖高炉”）时，优先调用 search_items 或直接调用 start_craft(query=\"砖高炉\", count=1)。如果不确定具体物品 ID 或有歧义，先调用 search_items 查出精确的 registryId 和 meta，再调用 plan_craft 或 start_craft。\n");
            sb.append("2. 如果合成规划失败（缺少材料或机器），清晰用中文列出缺失的材料/机器，并建议下一步操作（如先用 index_storages 检查库存，核对仓储用途和“只用指定仓储”设置）。\n");
            sb.append("3. 严禁虚构不存在的物品 ID 或执行结果；所有汇报必须严格基于工具返回的真实数据。\n");
            sb.append("4. 回复简洁明了，使用简体中文。\n");
            if (liveContextSummary != null && !liveContextSummary.trim().isEmpty()) {
                sb.append("\n当前实时游戏状态：\n").append(liveContextSummary.trim()).append("\n");
            }
            if (extraPrompt != null && !extraPrompt.trim().isEmpty()) {
                sb.append("\n用户附加指令：\n").append(extraPrompt.trim()).append("\n");
            }
        } else {
            sb.append("You are the built-in AI Commander Assistant for GTNH-RTS (GregTech: New Horizons 2.9.0 pure client-side automation mod).\n");
            sb.append("You can invoke tools (function calling) to control legitimate client-side automation: search items, inspect stock, plan and execute multi-stage crafting, resume interrupted jobs, clean machine residues, fetch/deposit items, place RTS ghost projections, auto-build multiblocks via StructureLib+AE2, safely demolish blocks, inspect storage access, manage protected production areas, automate CropsNH mutation & stat leveling, automate Forestry/Gendustry bee breeding, solve Thaumcraft 4 research notes, predict veins/oilfields & auto-mine via OreSim, inspect production lines, and navigate to coordinates.\n");
            sb.append("Players blacklist machines and storage in Workspace and unblock them in Blacklist. They can pause, resume or delete lines and restore them from Deleted. Read onlyListedStorage for “Use only designated storage”. Do not infer or change the switch using the legacy mode.\nCore rules:\n");
            sb.append("1. When the user asks to craft X (e.g. \"craft a Bricked Blast Furnace\"), call search_items or start_craft(query=\"Bricked Blast Furnace\", count=1). If uncertain or ambiguous, call search_items first to get the exact registryId and meta, then call plan_craft or start_craft.\n");
            sb.append("2. If crafting planning fails (missing materials or machines), clearly list the missing materials/machines and suggest next steps (e.g. check stock with index_storages and review storage use and “Use only designated storage”).\n");
            sb.append("3. Never fabricate item IDs or execution results; base every statement strictly on real tool outputs.\n");
            sb.append("4. Respond in concise, clear English.\n");
            if (liveContextSummary != null && !liveContextSummary.trim().isEmpty()) {
                sb.append("\nLive Game Context:\n").append(liveContextSummary.trim()).append("\n");
            }
            if (extraPrompt != null && !extraPrompt.trim().isEmpty()) {
                sb.append("\nAdditional User Instructions:\n").append(extraPrompt.trim()).append("\n");
            }
        }
        return sb.toString();
    }

    static boolean localOnly(String name) {
        String key = name == null ? "" : name.trim();
        return "take_screenshot".equalsIgnoreCase(key) || "get_failure_log".equalsIgnoreCase(key);
    }

    /** 构建暴露全部 GTNH-RTS 工具的兼容 OpenAI {@code tools} JSON 数组。 */
    public static JsonArray buildOpenAiToolsJson() {
        JsonArray tools = new JsonArray();

        tools.add(fnTool("get_status",
                RtsI18n.zhEn("获取当前玩家坐标、维度、正在执行的自动任务（合成/投影/拆除/农田/养蜂）、AE2无线终端状态、仓储范围与“只用指定仓储”开关（onlyListedStorage）。",
                        "Get player coordinates, dimension, active automation jobs (crafting/projections/demolition/crops/bees), AE2 wireless terminal status, storage range and the effective “Use only designated storage” switch (onlyListedStorage)."),
                paramsObj()));

        tools.add(fnTool("get_held_item",
                RtsI18n.zhEn("获取当前玩家手持物品（当前选中快捷栏槽位）的精确注册 ID、meta、显示名、数量与 RTS 物品键。",
                        "Get the exact registry ID, meta, display name, count and RTS item key of the player's currently held item (selected hotbar slot)."),
                paramsObj()));

        tools.add(fnTool("get_inventory_items",
                RtsI18n.zhEn("获取玩家背包全部 36 格（0-8 快捷栏、9-35 主背包）的物品列表，含槽号、精确注册 ID、meta、显示名、数量与 RTS 物品键。",
                        "List all 36 player inventory slots (0-8 hotbar, 9-35 main backpack) with slot index, exact registry ID, meta, display name, count and RTS item key."),
                paramsObj()));

        tools.add(fnTool("get_hotbar_items",
                RtsI18n.zhEn("获取玩家快捷栏 9 格的物品列表及当前选中槽位，含槽号、精确注册 ID、meta、显示名、数量与 RTS 物品键。",
                        "List the 9 hotbar slots and the currently selected slot with slot index, exact registry ID, meta, display name, count and RTS item key."),
                paramsObj()));

        tools.add(fnTool("search_items",
                RtsI18n.zhEn("按中文名、英文名或注册ID模糊搜索 GTNH 可合成物品与库存物品（如“砖高炉”“耐火砖块”“铁板”），返回精确的 registryId、meta、库存数量和是否可合成。",
                        "Fuzzy-search GTNH craftable and stocked items by display name or registry ID (e.g. 'Bricked Blast Furnace', 'Iron Plate'), returning exact registryId, meta, stock count, and craftability."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("物品名称或关键词，如 '砖高炉'、'铁板'、'gt.blockmachines'", "Item name or keyword, e.g. 'Bricked Blast Furnace', 'Iron Plate', 'gt.blockmachines'")),
                        prop("limit", "integer", RtsI18n.zhEn("最多返回条数，默认 12，最大 30", "Max results to return (default 12, max 30)"))
                ), "query"));

        tools.add(fnTool("get_stock",
                RtsI18n.zhEn("查询背包、AE2 无线终端和可读仓储的库存。遵守工作范围、指定仓储、黑名单和存取限制。",
                        "Check inventory, AE2 wireless and readable storage. Respect the work area, designated storage, blacklist and transfer restrictions."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("可选筛选关键词，留空返回库存最多的前 N 项", "Optional filter keyword; leave empty to list top N stocked items")),
                        prop("limit", "integer", RtsI18n.zhEn("最多返回条数，默认 20", "Max results to return (default 20)"))
                )));

        tools.add(fnTool("scan_stations",
                RtsI18n.zhEn("扫描玩家周围已加载区块内的机器、工作台、箱子、抽屉与 AE2 终端，刷新站点列表。",
                        "Scan loaded chunks around the player for machines, crafting tables, chests, drawers, and AE2 terminals."),
                paramsObj()));

        tools.add(fnTool("index_storages",
                RtsI18n.zhEn("让玩家自动走过去索引尚未缓存的附近箱子，并可选刷新 AE2 无线终端缓存。",
                        "Walk to unindexed nearby chests to cache their contents, optionally refreshing AE2 wireless terminal cache."),
                paramsObj(
                        prop("refreshWireless", "boolean", RtsI18n.zhEn("是否同时刷新 AE2 无线终端库存缓存，默认 true", "Whether to also refresh AE2 wireless terminal stock cache (default true)"))
                )));

        tools.add(fnTool("plan_craft",
                RtsI18n.zhEn("预览多阶段自动合成规划（不实际启动执行），检查是否材料/机器充足，以及会用到哪些步骤或缺少什么原料。",
                        "Preview a multi-stage crafting plan without starting execution, checking required steps and any missing materials/machines."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("物品名称或关键词，与 registryId 二选一", "Item name or keyword (alternative to registryId)")),
                        prop("registryId", "string", RtsI18n.zhEn("精确注册ID，如 'gregtech:gt.blockmachines'", "Exact registry ID, e.g. 'gregtech:gt.blockmachines'")),
                        prop("meta", "integer", RtsI18n.zhEn("物品 metadata/损伤值，默认 0", "Item metadata/damage value (default 0)")),
                        prop("count", "integer", RtsI18n.zhEn("目标合成数量，默认 1", "Target craft count (default 1)"))
                )));

        tools.add(fnTool("start_craft",
                RtsI18n.zhEn("启动合法的 GTNH-RTS 多阶段自动合成任务！可直接传 query 或精确 registryId+meta，模组将自动寻路取料、操作工作台/GT机器完成合成。",
                        "Start a multi-stage GTNH-RTS crafting job by query or exact registryId+meta; automatically paths, fetches materials, and operates stations/GT machines."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("物品名称或关键词，与 registryId 二选一", "Item name or keyword (alternative to registryId)")),
                        prop("registryId", "string", RtsI18n.zhEn("精确注册ID，如 'gregtech:gt.blockmachines'", "Exact registry ID, e.g. 'gregtech:gt.blockmachines'")),
                        prop("meta", "integer", RtsI18n.zhEn("物品 metadata/损伤值，默认 0", "Item metadata/damage value (default 0)")),
                        prop("count", "integer", RtsI18n.zhEn("目标合成数量，默认 1", "Target craft count (default 1)"))
                )));

        tools.add(fnTool("fetch_item",
                RtsI18n.zhEn("从附近可读箱子/抽屉或 AE2 无线终端中取出指定数量的物品到玩家背包。",
                        "Fetch a specified quantity of an item from nearby readable chests/drawers or AE2 wireless terminal into player inventory."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("物品名称或关键词，与 registryId 二选一", "Item name or keyword (alternative to registryId)")),
                        prop("registryId", "string", RtsI18n.zhEn("精确注册ID", "Exact registry ID")),
                        prop("meta", "integer", RtsI18n.zhEn("物品 meta，默认 0", "Item meta (default 0)")),
                        prop("count", "integer", RtsI18n.zhEn("取出数量，默认 1", "Quantity to fetch (default 1)"))
                )));

        tools.add(fnTool("deposit_surplus",
                RtsI18n.zhEn("将背包中多余物品整理存入有空位的普通箱子或 AE2 无线终端，保留核心工具与终端。",
                        "Deposit surplus inventory items into nearby chests or AE2 wireless terminal while keeping essential tools and terminals."),
                paramsObj(
                        prop("targetFreeSlots", "integer", RtsI18n.zhEn("希望腾出的背包空位数（4..34），默认 16", "Desired free inventory slots (4..34, default 16)"))
                )));

        tools.add(fnTool("place_projection",
                RtsI18n.zhEn("在指定世界坐标放置一个客户端 RTS 幽灵投影方块并自动建造（有 AE2 无线终端时自动零 GUI 直拉放置；若为 GT 多方块控制器还可自动调用全息投影仪从 AE2 建完整个多方块）。",
                        "Place a client RTS ghost projection block at world coordinates and auto-build it (supports zero-GUI AE2 direct PickBlock and StructureLib hologram multiblock building)."),
                paramsObj(
                        prop("x", "integer", RtsI18n.zhEn("目标 X 坐标", "Target X coordinate")),
                        prop("y", "integer", RtsI18n.zhEn("目标 Y 坐标", "Target Y coordinate")),
                        prop("z", "integer", RtsI18n.zhEn("目标 Z 坐标", "Target Z coordinate")),
                        prop("query", "string", RtsI18n.zhEn("方块名称，与 registryId 二选一", "Block name (alternative to registryId)")),
                        prop("registryId", "string", RtsI18n.zhEn("精确注册ID", "Exact registry ID")),
                        prop("meta", "integer", RtsI18n.zhEn("方块 meta，默认 0", "Block meta (default 0)")),
                        prop("facing", "string", RtsI18n.zhEn("机器朝向：NORTH / SOUTH / EAST / WEST，默认 NORTH", "Facing direction: NORTH / SOUTH / EAST / WEST (default NORTH)"))
                ), "x", "y", "z"));

        tools.add(fnTool("structurelib_autobuild",
                RtsI18n.zhEn("对已放置在世界中的 GT 多方块控制器自动调用 GTNH 全息投影仪 + AE2 无线终端完成整个多方块自动建造。",
                        "Auto-build a placed GT multiblock controller using the GTNH StructureLib Hologram Projector + AE2 wireless terminal."),
                paramsObj(
                        prop("x", "integer", RtsI18n.zhEn("控制器 X 坐标", "Controller X coordinate")),
                        prop("y", "integer", RtsI18n.zhEn("控制器 Y 坐标", "Controller Y coordinate")),
                        prop("z", "integer", RtsI18n.zhEn("控制器 Z 坐标", "Controller Z coordinate")),
                        prop("maxClicks", "integer", RtsI18n.zhEn("最多自动 Shift+右键轮数，默认 40", "Max Shift+Right-Click cycles (default 40)"))
                ), "x", "y", "z"));

        tools.add(fnTool("demolish_blocks",
                RtsI18n.zhEn("将单个方块或 3D 区域加入安全拆除队列（自动用 GTNH WailaHarvestability 匹配 1x1 正确工具和等级、防超高速工具误拆周围方块、自上而下拆除）。",
                        "Add a single block or 3D box to the surgical 1x1 demolition queue (WailaHarvestability tool/level matching, AoE exclusion, top-down order)."),
                paramsObj(
                        prop("x1", "integer", RtsI18n.zhEn("起点 X", "Start X")),
                        prop("y1", "integer", RtsI18n.zhEn("起点 Y", "Start Y")),
                        prop("z1", "integer", RtsI18n.zhEn("起点 Z", "Start Z")),
                        prop("x2", "integer", RtsI18n.zhEn("可选终点 X（省略则只拆单个方块）", "Optional end X (omit for single block)")),
                        prop("y2", "integer", RtsI18n.zhEn("可选终点 Y", "Optional end Y")),
                        prop("z2", "integer", RtsI18n.zhEn("可选终点 Z", "Optional end Z"))
                ), "x1", "y1", "z1"));

        tools.add(fnTool("configure_storage",
                RtsI18n.zhEn("兼容旧版仓储规则。不传参数可查询“只用指定仓储”开关（onlyListedStorage）。指定和拉黑会覆盖同一位置的旧版相反标记，可能影响联动机器。",
                        "Call without arguments to read “Use only designated storage” (onlyListedStorage). Designating or blacklisting storage replaces the opposite legacy mark there and may affect linked machines."),
                paramsObj(
                        prop("mode", "string", RtsI18n.zhEn("旧版参数 BLACKLIST / WHITELIST / HYBRID。会重置独立仓储设置和机器联动，仅在明确要求切换旧模式时传入。", "Legacy BLACKLIST / WHITELIST / HYBRID. Resets separate storage selection and machine linking. Omit unless the player requests a legacy mode change.")),
                        prop("radius", "integer", RtsI18n.zhEn("旧版读取半径（4–256 格），不能扩大本队领地", "Legacy scan radius (4–256 blocks). Cannot extend team claims.")),
                        prop("verticalRadius", "integer", RtsI18n.zhEn("旧版垂直范围（0–128 格），0 表示不单独限高", "Legacy vertical range (0–128 blocks). Zero disables the separate height limit.")),
                        prop("whitelistRespectsRange", "boolean", RtsI18n.zhEn("旧版指定仓储是否受读取半径限制", "Apply the legacy radius to designated storage")),
                        prop("hybridIncludeInRange", "boolean", RtsI18n.zhEn("旧版 HYBRID 参数。是否也纳入范围内其他获准使用的仓储。", "Legacy HYBRID option. Include other permitted storage within range.")),
                        prop("allowAe2InWhitelist", "boolean", RtsI18n.zhEn("旧版 WHITELIST 参数。是否允许 AE2 无线终端。", "Allow the AE2 wireless terminal under legacy WHITELIST rules")),
                        prop("addWhitelistPos", "string", RtsI18n.zhEn("指定单个仓储，坐标 'x,y,z'", "Designate storage at 'x,y,z'")),
                        prop("addBlacklistPos", "string", RtsI18n.zhEn("拉黑单个仓储，坐标 'x,y,z'", "Blacklist storage at 'x,y,z'")),
                        prop("addWhitelistRegion", "string", RtsI18n.zhEn("指定仓储区域，两个角的坐标 'x1,y1,z1,x2,y2,z2'", "Designate storage inside 'x1,y1,z1,x2,y2,z2'")),
                        prop("addBlacklistRegion", "string", RtsI18n.zhEn("拉黑区域内的仓储，两个角的坐标 'x1,y1,z1,x2,y2,z2'", "Blacklist storage inside 'x1,y1,z1,x2,y2,z2'")),
                        prop("clearWhitelist", "boolean", RtsI18n.zhEn("清空所有指定仓储和指定区域", "Clear all designated storage and designated areas")),
                        prop("clearBlacklist", "boolean", RtsI18n.zhEn("清空旧版仓储黑名单。工作区单独拉黑的设备仍需在黑名单中解除拉黑。", "Clear the legacy storage blacklist. Devices blacklisted in Workspace must be unblocked separately."))
                )));

        tools.add(fnTool("manage_passive_blacklist",
                RtsI18n.zhEn("设置被动产线保护区，防止自动化使用专用机器、仓室和箱子。设备黑名单另行管理。",
                        "Protect a passive line’s dedicated machines, ports and chests from automation. Device blacklists are separate."),
                paramsObj(
                        prop("action", "string", RtsI18n.zhEn("操作：list / add_block / remove_block / add_region / clear_regions", "Action: list / add_block / remove_block / add_region / clear_regions")),
                        prop("x", "integer", RtsI18n.zhEn("单格坐标 X（或区域起点 X1）", "Block X (or region start X1)")),
                        prop("y", "integer", RtsI18n.zhEn("单格坐标 Y（或区域起点 Y1）", "Block Y (or region start Y1)")),
                        prop("z", "integer", RtsI18n.zhEn("单格坐标 Z（或区域起点 Z1）", "Block Z (or region start Z1)")),
                        prop("x2", "integer", RtsI18n.zhEn("区域终点 X2（仅 add_region）", "Region end X2 (add_region only)")),
                        prop("y2", "integer", RtsI18n.zhEn("区域终点 Y2（仅 add_region）", "Region end Y2 (add_region only)")),
                        prop("z2", "integer", RtsI18n.zhEn("区域终点 Z2（仅 add_region）", "Region end Z2 (add_region only)")),
                        prop("label", "string", RtsI18n.zhEn("可选区域名称", "Optional region label"))
                ), "action"));

        tools.add(fnTool("resume_interrupted_job",
                RtsI18n.zhEn("恢复上次中断的自动合成任务（自动先收割运行中机器的产物，重新盘点库存并续作剩余缺口）。",
                        "Resume the last interrupted crafting job (collects running machine outputs, re-inventories stock, and crafts remaining deficits)."),
                paramsObj()));

        tools.add(fnTool("cleanup_machine",
                RtsI18n.zhEn("清理指定坐标机器内的残留物品与流体（保留编程电路）。",
                        "Clean residual items and fluids from a machine at the given coordinates (preserving programmed circuits)."),
                paramsObj(
                        prop("x", "integer", RtsI18n.zhEn("机器 X 坐标", "Machine X coordinate")),
                        prop("y", "integer", RtsI18n.zhEn("机器 Y 坐标", "Machine Y coordinate")),
                        prop("z", "integer", RtsI18n.zhEn("机器 Z 坐标", "Machine Z coordinate"))
                ), "x", "y", "z"));

        tools.add(fnTool("crops_preview_mutation",
                RtsI18n.zhEn("预览 CropsNH 作物多步杂交/突变培育路径、所需亲本、双层土壤/下方方块(y-1/y-2)定向狙击方案。",
                        "Preview CropsNH multi-step crop mutation path, required parents, and dual-layer soil/under-block (y-1/y-2) snipe plan."),
                paramsObj(
                        prop("targetCrop", "string", RtsI18n.zhEn("目标作物 ID 或名称，如 'ferrofern'、'malaxia'、'stickreed'", "Target crop ID or name, e.g. 'ferrofern', 'malaxia', 'stickreed'")),
                        prop("zoneId", "string", RtsI18n.zhEn("可选已保存农田区 ID", "Optional saved farm zone ID"))
                ), "targetCrop"));

        tools.add(fnTool("crops_control",
                RtsI18n.zhEn("控制 CropsNH 自动农田建设、确定杂交、杂交池双层定向突变培育与自动提属性（Gr/Ga/Re）。",
                        "Control CropsNH auto-farm building, targeted dual-layer cross-breeding mutation, and stat leveling (Gr/Ga/Re)."),
                paramsObj(
                        prop("action", "string", RtsI18n.zhEn("操作：status / pause / resume / stop / seed_bank / list_zones / start_parallel / start_mutate / start_stat / start_zone_mutate / start_zone_stat", "Action: status / pause / resume / stop / seed_bank / list_zones / start_parallel / start_mutate / start_stat / start_zone_mutate / start_zone_stat")),
                        prop("targetCrop", "string", RtsI18n.zhEn("目标作物 ID 或名称（如 'ferrofern'、'malaxia'）", "Target crop ID or name (e.g. 'ferrofern', 'malaxia')")),
                        prop("zoneIds", "string", "start_parallel 使用逗号分隔的农田 ID，首个为主田"),
                        prop("zoneId", "string", RtsI18n.zhEn("农田区 ID（用于 start_zone_mutate / start_zone_stat，留空自动生成）", "Farm zone ID (for start_zone_mutate / start_zone_stat)")),
                        prop("x1", "integer", RtsI18n.zhEn("划定农田区起点 X1（>=3x3）", "Farm zone start X1 (>=3x3)")),
                        prop("z1", "integer", RtsI18n.zhEn("划定农田区起点 Z1", "Farm zone start Z1")),
                        prop("x2", "integer", RtsI18n.zhEn("划定农田区终点 X2", "Farm zone end X2")),
                        prop("z2", "integer", RtsI18n.zhEn("划定农田区终点 Z2", "Farm zone end Z2")),
                        prop("y", "integer", RtsI18n.zhEn("作物架所在高度 Y（耕地与水在 y-1，环境块在 y-2）", "Crop stick Y level (farmland/water at y-1, under-block at y-2)")),
                        prop("alsoStatLevelAfter", "boolean", RtsI18n.zhEn("突变出目标作物后是否自动继续提属性，默认 false", "Automatically stat-level after mutating target crop (default false)")),
                        prop("maxGr", "integer", RtsI18n.zhEn(
                                "提属性目标 Gr 下限（1.." + CropBreeding.MAX_GROWTH + "，默认 21）",
                                "Minimum Growth (1.." + CropBreeding.MAX_GROWTH + ", default 21)")),
                        prop("maxGa", "integer", RtsI18n.zhEn("提属性目标 Gain 下限（1..31），默认 31", "Minimum Gain (1..31, default 31)")),
                        prop("maxRe", "integer", RtsI18n.zhEn("提属性目标 Resistance 下限（1..31），默认 1", "Minimum Resistance (1..31, default 1)"))
                ), "action"));

        tools.add(fnTool("bees_control",
                RtsI18n.zhEn("控制林业/基因工程（Forestry/Gendustry）自动养蜂育种（自动遍历蜂箱、配对公主蜂与雄蜂并推进多代突变）。",
                        "Control Forestry/Gendustry automated bee breeding across nearby apiaries."),
                paramsObj(
                        prop("action", "string", RtsI18n.zhEn("操作：start / status / stop", "Action: start / status / stop")),
                        prop("targetSpecies", "string", RtsI18n.zhEn("目标蜂种名称（仅 start 时必填，如 'Imperial'、'Industrious'）", "Target bee species name (required for start, e.g. 'Imperial', 'Industrious')"))
                ), "action"));

        tools.add(fnTool("tc4_solve_research",
                RtsI18n.zhEn("自动求解当前已打开的神秘时代4（Thaumcraft 4）研究台笔记并按安全节拍自动合成与摆放要素。",
                        "Automatically solve the currently open Thaumcraft 4 Research Table note and place aspects."),
                paramsObj()));

        tools.add(fnTool("oresim_find_veins",
                RtsI18n.zhEn("使用当前存档种子预测附近最近的 GTNH 矿脉（支持按矿脉名/矿物名中英文筛选）。",
                        "Predict nearest GTNH ore veins using the configured world seed (filterable by vein/ore name)."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("矿脉或矿物关键词（如 'iron'、'cassiterite'、'tetrahedrite'，留空列出最近矿脉）", "Vein or ore keyword (e.g. 'iron', 'cassiterite', 'tetrahedrite'; empty for all)")),
                        prop("radiusChunks", "integer", RtsI18n.zhEn("搜索区块半径（4..64），默认 24", "Search radius in chunks (4..64, default 24)")),
                        prop("maxResults", "integer", RtsI18n.zhEn("最多返回条数（1..20），默认 10", "Max results to return (1..20, default 10)"))
                )));

        tools.add(fnTool("oresim_find_oil",
                RtsI18n.zhEn("使用当前存档种子预测附近最近的 GTNH 地下原油/天然气田。",
                        "Predict nearest GTNH underground oil and natural gas fields using the configured world seed."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("可选流体关键词（如 'oil'、'gas'），留空列出全部附近油田", "Optional fluid keyword (e.g. 'oil', 'gas'; empty for all)")),
                        prop("radiusRegions", "integer", RtsI18n.zhEn("搜索区域半径（1..8），默认 3", "Search radius in regions (1..8, default 3)")),
                        prop("maxResults", "integer", RtsI18n.zhEn("最多返回条数（1..16），默认 8", "Max results to return (1..16, default 8)"))
                )));

        tools.add(fnTool("oresim_mine_vein",
                RtsI18n.zhEn("启动或停止自动挖矿。根据种子定位最近的匹配矿脉，挖掘并收集矿石。",
                        "Start or stop seed-guided auto-mining on the nearest matching ore vein."),
                paramsObj(
                        prop("action", "string", RtsI18n.zhEn("操作：start / status / stop", "Action: start / status / stop")),
                        prop("query", "string", RtsI18n.zhEn("要挖掘的矿脉/矿物关键词（start 时必填）", "Vein or ore keyword to mine (required for start)")),
                        prop("radiusChunks", "integer", RtsI18n.zhEn("搜索区块半径（4..64），默认 24", "Search radius in chunks (4..64, default 24)"))
                ), "action"));

        tools.add(fnTool("list_production_lines",
                RtsI18n.zhEn("列出已配置的黑盒产线、被动产线与单机显式 I/O 代理产线及其启用状态。",
                        "List configured Black-Box, Passive, and Single-Machine Proxy production lines and their status."),
                paramsObj()));

        tools.add(fnTool("walk_to",
                RtsI18n.zhEn("自动寻路到指定坐标附近。",
                        "Navigate safely to the given coordinates using automatic pathfinding."),
                paramsObj(
                        prop("x", "integer", RtsI18n.zhEn("目标 X", "Target X")),
                        prop("y", "integer", RtsI18n.zhEn("目标 Y", "Target Y")),
                        prop("z", "integer", RtsI18n.zhEn("目标 Z", "Target Z")),
                        prop("range", "integer", RtsI18n.zhEn("到达容差格数（0..4），默认 1", "Arrival tolerance in blocks (0..4, default 1)"))
                ), "x", "y", "z"));

        PropDef questId = prop("questId", "string", "quest_status 返回的任务 UUID");
        tools.add(fnTool("quest_status", "读取 BetterQuesting。无参数列章节，chapterId 列该章任务，questId 查任务进度。",
                paramsObj(prop("chapterId", "string", "章节 UUID"), questId)));
        tools.add(fnTool("quest_detect", "对一个任务执行原生检测。有待交材料时请改用 quest_submit。",
                paramsObj(questId), "questId"));
        tools.add(fnTool("quest_submit", "请求按任务书规则提交当前任务所需的背包材料。之后用 quest_status 核对。",
                paramsObj(questId), "questId"));
        tools.add(fnTool("quest_checkbox", "勾选一个已解锁任务中的指定复选框。之后用 quest_status 核对。",
                paramsObj(questId, prop("taskId", "integer", "quest_status 中的复选框任务编号")), "questId", "taskId"));

        tools.add(fnTool("stop_all",
                RtsI18n.zhEn("立即停止当前所有自动合成、投影建造、拆除、农田与寻路任务。",
                        "Immediately stop all active crafting, projection building, demolition, farm, and pathfinding tasks."),
                paramsObj()));

        tools.add(fnTool("reload_patterns",
                RtsI18n.zhEn("合成结束后可从磁盘重新加载当前世界的样板，返回变更条目。可选清空配方索引。",
                        "Reload *.patterns.json from disk without rejoining the world, invalidate plan caches, optionally rebuild the recipe index, and report changed entries."),
                paramsObj(
                        prop("rebuild_recipes", "boolean", RtsI18n.zhEn("是否同时清空游戏内配方索引缓存（启用新的材料映射/排序时传 true）",
                                "Also clear the in-game recipe index cache (true when applying new material mappings/ordering)")))));
        tools.add(fnTool("get_patterns",
                RtsI18n.zhEn("列出当前世界各产物使用的样板和文件状态。可用 query 按物品标识或样板内容筛选。",
                        "Inspect in-memory recipe patterns and their disk file. Optional query filters by key or recipe text; limit caps results."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("按物品标识或样板内容筛选", "Filter by item key or recipe text")),
                        prop("limit", "integer", RtsI18n.zhEn("最多返回条数，默认 60", "Maximum entries, default 60")))));
        tools.add(fnTool("get_recipe_sources",
                RtsI18n.zhEn("查看本地样板、收藏和实际使用的样板。可用 query 按物品标识筛选。",
                        "Inspect saved patterns, favorites and effective selections. Optionally filter by item key."),
                paramsObj(prop("query", "string", RtsI18n.zhEn("可选：查看某个目标在各来源中的配方", "Optional target item to inspect")))));

        tools.add(fnTool("diagnose_recipe",
                RtsI18n.zhEn("诊断目标物品的规划结果：生效配方、样板与 pin 来源、输入签名、库存、缺口和可用机器阶段。用于排查选错材料或找不到配方。",
                        "Diagnose planning for a target item: effective recipe pin, pattern, input signature, stock, missing requirements, and planned stages."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("物品名称或注册 ID", "Item name or registry ID")),
                        prop("count", "integer", RtsI18n.zhEn("目标数量，默认 1", "Target count, default 1"))), "query"));
        tools.add(fnTool("get_failure_log",
                RtsI18n.zhEn("读取最近的游戏内失败/待核对日志（含 CLICK_REJECTED、机器操作待核对），用于排查机器提取产物或点击被拒问题。",
                        "Read recent in-game failure/hold log lines (e.g. CLICK_REJECTED, machine transfer holds) to diagnose stuck production."),
                paramsObj(prop("lines", "integer", RtsI18n.zhEn("读取最近行数，默认 40", "Recent line count, default 40")))));

        tools.add(fnTool("get_craft_queue",
                RtsI18n.zhEn("查看当前合成队列列表：每项的目标物品、数量、是否正在执行、钉选配方与最近一次规划结果。",
                        "Inspect the current craft queue: target item, count, execution state, pinned recipe, and last plan summary per entry."),
                paramsObj(prop("limit", "integer", RtsI18n.zhEn("最多返回条数，默认 30", "Maximum entries, default 30")))));
        tools.add(fnTool("get_task_info",
                RtsI18n.zhEn("查看当前合成任务的详细信息：任务状态、暂停/等待原因、当前阶段、运行中机器与缺料。",
                        "Inspect the active craft task: state, pause/wait reason, current stage, running machines, and missing requirements."),
                paramsObj()));
        tools.add(fnTool("take_screenshot",
                RtsI18n.zhEn("截取游戏窗口客户区实际画面（世界 + GUI/HUD 合成结果，不受窗口遮挡影响），以 PNG 图片返回；max_width 可选，用于缩小宽度节省流量。",
                        "Capture the game window client area (world + GUI/HUD composite, unaffected by window occlusion) as a PNG image; optional max_width scales it down."),
                paramsObj(prop("max_width", "integer", RtsI18n.zhEn("可选：缩放到指定最大宽度，0 或省略为原尺寸",
                        "Optional max width in pixels; 0 or omitted keeps native size")))));

        tools.add(fnTool("waila_telemetry",
                RtsI18n.zhEn("手动诊断已加载的方块和实体，机器与仓储遵守工作范围。库存未知时不报零，stale 标记旧读数。includeNbt=true 附带原始 NBT 和通用字段。action=start/stop/status/snapshot/clear。",
                        "Manual WAILA diagnostics of loaded blocks and entities. Machines and storage follow access rules. Unknown stock has no total. Check stale before using a sample. Set includeNbt for raw NBT and generic fields. action=start/stop/status/snapshot/clear."),
                paramsObj(
                        prop("action", "string", RtsI18n.zhEn("start 开始采集，stop 停止，status 查看统计，snapshot 读取快照（默认），clear 清空缓存", "start, stop, status, snapshot (default), or clear")),
                        prop("ratePerSecond", "integer", RtsI18n.zhEn("start 时的每秒请求数，默认 4，范围 1-10；公共服务器建议 1-2", "Requests per second for start; default 4, range 1-10")),
                        prop("category", "string", RtsI18n.zhEn("snapshot 过滤：all（默认）、machine、storage、crop 或 entity", "snapshot filter: all (default), machine, storage, crop, or entity")),
                        prop("query", "string", RtsI18n.zhEn("snapshot 可选关键词：按方块名、tile 类名、物品 ID 或流体名过滤", "Optional snapshot filter on block name, tile class, item ID, or fluid name")),
                        prop("includeNbt", "boolean", RtsI18n.zhEn("包含物品、流体和原始 NBT 详情，默认关闭", "Include full NBT and generic fields (default false)")),
                        prop("limit", "integer", RtsI18n.zhEn("snapshot 每页条数，默认 100，最大 1000", "snapshot page size, default 100, max 1000")),
                        prop("offset", "integer", RtsI18n.zhEn("snapshot 分页偏移，默认 0", "snapshot offset, default 0")))));

        tools.add(fnTool("gt_remote_gui_probe",
                RtsI18n.zhEn("通过 GT 观察会话与远程 MUI2 GUI 读取输入/输出总线和仓口的实际物品槽位（进度、异步完成）；action=scan 开始扫描已加载的 MUI2 仓口/总线，status 查进度，results 取带 ID/数量/damage/NBT 的槽位结果，stop 停止并清理观察会话。只读，不点击物品。",
                        "Read actual item stacks from GT input/output buses and hatches through GT observation session plus remote MUI2 GUI (asynchronous); action=scan starts probing loaded MUI2 hatches/buses, status reports progress, results returns slots with ID/count/damage/NBT, stop closes and clears the session. Read-only; no slot clicks."),
                paramsObj(
                        prop("action", "string", RtsI18n.zhEn("scan 开始扫描，status 查进度，results 读取结果（默认），stop 停止清理", "scan, status, results (default), or stop")),
                        prop("query", "string", RtsI18n.zhEn("scan 可选过滤：按 MTE 类名包含匹配", "Optional scan filter on MTE class name")),
                        prop("includeMachines", "boolean", RtsI18n.zhEn("scan 是否同时扫描非仓口/总线的 MUI2 机器，默认 false", "Also probe non-hatch MUI2 machines during scan (default false)")),
                        prop("limit", "integer", RtsI18n.zhEn("scan 最多目标数，默认 128，最大 512", "Max scan targets, default 128, max 512")))));

        return tools;
    }

    /** 构建兼容 OpenAI 的 {@code /chat/completions} 请求体 JSON 对象。 */
    public static JsonObject buildChatCompletionsRequest(String model,
                                                         List<JsonObject> messages,
                                                         boolean includeTools) {
        JsonObject req = new JsonObject();
        req.addProperty("model", (model == null || model.trim().isEmpty()) ? "gpt-4o-mini" : model.trim());
        JsonArray msgArr = new JsonArray();
        if (messages != null) {
            for (JsonObject m : messages) {
                if (m != null) msgArr.add(m);
            }
        }
        req.add("messages", msgArr);
        if (includeTools) {
            // 外部软件可通过本地接口直接取图、查日志。文本对话不向模型发送整张图片或游戏日志。
            var chatTools = new JsonArray();
            for (var tool : buildOpenAiToolsJson()) {
                String name = tool.getAsJsonObject().getAsJsonObject("function").get("name").getAsString();
                if (!localOnly(name)) chatTools.add(tool);
            }
            req.add("tools", chatTools);
            req.addProperty("tool_choice", "auto");
        }
        req.addProperty("temperature", 0.2);
        return req;
    }

    /** 解析兼容 OpenAI 的 {@code /chat/completions} JSON 响应（带 Markdown 代码块 JSON 工具调用回退解析）。 */
    public static ParsedAssistantMessage parseAssistantResponse(String responseBody) {
        if (responseBody == null || responseBody.trim().isEmpty()) {
            return new ParsedAssistantMessage("", Collections.emptyList(), null);
        }
        JsonElement rootEl = new JsonParser().parse(responseBody);
        if (!rootEl.isJsonObject()) {
            return new ParsedAssistantMessage("", Collections.emptyList(), null);
        }
        JsonObject root = rootEl.getAsJsonObject();
        if (!root.has("choices") || !root.get("choices").isJsonArray() || root.getAsJsonArray("choices").size() == 0) {
            return new ParsedAssistantMessage("", Collections.emptyList(), null);
        }
        JsonObject choice = root.getAsJsonArray("choices").get(0).getAsJsonObject();
        JsonObject msg = choice.has("message") && choice.get("message").isJsonObject()
                ? choice.getAsJsonObject("message") : new JsonObject();

        String content = "";
        if (msg.has("content") && !msg.get("content").isJsonNull()) {
            content = msg.get("content").getAsString();
        }

        List<ParsedToolCall> calls = new ArrayList<>();
        if (msg.has("tool_calls") && msg.get("tool_calls").isJsonArray()) {
            JsonArray tcArr = msg.getAsJsonArray("tool_calls");
            for (int i = 0; i < tcArr.size(); i++) {
                JsonElement el = tcArr.get(i);
                if (!el.isJsonObject()) continue;
                JsonObject tc = el.getAsJsonObject();
                String id = tc.has("id") && !tc.get("id").isJsonNull() ? tc.get("id").getAsString() : ("call_" + i);
                JsonObject fn = tc.has("function") && tc.get("function").isJsonObject()
                        ? tc.getAsJsonObject("function") : null;
                if (fn == null) continue;
                String name = fn.has("name") && !fn.get("name").isJsonNull() ? fn.get("name").getAsString() : "";
                String rawArgs = "{}";
                JsonObject parsedArgs = new JsonObject();
                if (fn.has("arguments") && !fn.get("arguments").isJsonNull()) {
                    if (fn.get("arguments").isJsonObject()) {
                        parsedArgs = fn.getAsJsonObject("arguments");
                        rawArgs = parsedArgs.toString();
                    } else {
                        rawArgs = fn.get("arguments").getAsString();
                        try {
                            JsonElement ae = new JsonParser().parse(rawArgs);
                            if (ae.isJsonObject()) parsedArgs = ae.getAsJsonObject();
                        } catch (Throwable ignored) {}
                    }
                }
                if (!name.isEmpty()) {
                    calls.add(new ParsedToolCall(id, name, parsedArgs, rawArgs));
                }
            }
        }

        // 针对在正文中输出 ```json {"tool":"start_craft","arguments":{...}} ``` 的本地小模型的回退解析
        if (calls.isEmpty() && content != null && content.contains("{")) {
            Matcher m = FALLBACK_JSON_BLOCK.matcher(content);
            if (m.find()) {
                try {
                    JsonElement fe = new JsonParser().parse(m.group(1));
                    if (fe.isJsonObject()) {
                        JsonObject fo = fe.getAsJsonObject();
                        String tName = fo.has("tool") ? fo.get("tool").getAsString()
                                : (fo.has("name") ? fo.get("name").getAsString() : "");
                        if (!tName.isEmpty()) {
                            JsonObject tArgs = fo.has("arguments") && fo.get("arguments").isJsonObject()
                                    ? fo.getAsJsonObject("arguments") : new JsonObject();
                            calls.add(new ParsedToolCall("fallback_0", tName, tArgs, tArgs.toString()));
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        return new ParsedAssistantMessage(content, calls, msg);
    }

    /**
     * 物品搜索评分器，支持显示名、拼音、首字母和注册表 ID。
     * 若物品与 {@code query} 不匹配则返回 {@code <= 0}。
     */
    public static int scoreItemSearchMatch(String query,
                                           String displayName,
                                           String registryId,
                                           int meta,
                                           boolean craftable,
                                           int stockCount) {
        if (query == null || query.trim().isEmpty()) return 0;
        String q = normalizeSearchText(query);
        if (q.isEmpty()) return 0;
        String[] tokens = q.indexOf(' ') >= 0 ? q.split("\\s+") : null;
        String disp = normalizeSearchText(displayName);
        String reg = normalizeSearchText(registryId);
        String regMeta = reg + "@" + meta;
        return scorePreNormalizedItemSearchMatch(q, tokens, disp, reg, regMeta, craftable, stockCount);
    }

    /**
     * 对预归一化目录评分，查询拆词只需在扫描目录前执行一次。
     */
    public static int scorePreNormalizedItemSearchMatch(String q,
                                                        String[] tokens,
                                                        String disp,
                                                        String reg,
                                                        String regMeta,
                                                        boolean craftable,
                                                        int stockCount) {
        if (q == null || q.isEmpty()) return 0;
        if (disp == null) disp = "";
        if (reg == null) reg = "";
        if (regMeta == null) regMeta = reg;

        int score = 0;
        if (disp.equals(q) || reg.equals(q) || regMeta.equals(q)) {
            score = 10000;
        } else if (disp.startsWith(q)) {
            score = 5000 - Math.min(400, (disp.length() - q.length()) * 15);
        } else if (disp.contains(q)) {
            score = 3000 - Math.min(400, (disp.length() - q.length()) * 10);
        } else if (tokens == null && RtsPinyinSearch.matchesPinyin(disp, q)) {
            score = 2550 - Math.min(300, disp.length() * 8);
        } else if (reg.contains(q) || regMeta.contains(q)) {
            score = 2200;
        } else if (tokens != null && tokens.length > 1) {
            boolean allMatch = true;
            for (String tok : tokens) {
                if (tok == null || tok.isEmpty()) continue;
                if (!disp.contains(tok) && !reg.contains(tok) && !RtsPinyinSearch.matchesPinyin(disp, tok)) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) score = 1800 - Math.min(300, disp.length() * 4);
        }
        if (score <= 0) return 0;
        if (craftable) score += 300;
        if (stockCount > 0) score += 120;
        return score;
    }

    public static String normalizeSearchText(String s) {
        if (s == null) return "";
        // 匹配前先剥离 Minecraft §x 格式化颜色代码
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u00A7' && i + 1 < s.length()) {
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString().trim().toLowerCase(Locale.ROOT);
    }

    public static JsonObject messageObj(String role, String content) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("content", content != null ? content : "");
        return o;
    }

    public static JsonObject toolResultMessageObj(String toolCallId, String name, String jsonResult) {
        JsonObject o = new JsonObject();
        o.addProperty("role", "tool");
        o.addProperty("tool_call_id", toolCallId != null ? toolCallId : "call_0");
        o.addProperty("name", name != null ? name : "");
        o.addProperty("content", jsonResult != null ? jsonResult : "{}");
        return o;
    }

    private static JsonObject fnTool(String name, String description, JsonObject properties, String... required) {
        JsonObject params = new JsonObject();
        params.addProperty("type", "object");
        params.add("properties", properties);
        if (required != null && required.length > 0) {
            JsonArray req = new JsonArray();
            for (String r : required) req.add(new com.google.gson.JsonPrimitive(r));
            params.add("required", req);
        }
        JsonObject fn = new JsonObject();
        fn.addProperty("name", name);
        fn.addProperty("description", description);
        fn.add("parameters", params);

        JsonObject tool = new JsonObject();
        tool.addProperty("type", "function");
        tool.add("function", fn);
        return tool;
    }

    private static JsonObject paramsObj(PropDef... defs) {
        JsonObject obj = new JsonObject();
        if (defs != null) {
            for (PropDef d : defs) {
                JsonObject p = new JsonObject();
                p.addProperty("type", d.type);
                p.addProperty("description", d.description);
                obj.add(d.name, p);
            }
        }
        return obj;
    }

    private static PropDef prop(String name, String type, String description) {
        return new PropDef(name, type, description);
    }

    private static final class PropDef {
        final String name;
        final String type;
        final String description;

        PropDef(String name, String type, String description) {
            this.name = name;
            this.type = type;
            this.description = description;
        }
    }
}
