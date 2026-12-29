package com.rtsforeman.legacy.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rtsforeman.legacy.building.topdown.util.RtsPinyinSearch;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.features.crops.CropBreeding;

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
            sb.append("你可以通过调用工具（function calling）合法控制游戏内的纯客户端自动化功能：搜索物品、查库存、规划合成、启动多阶段自动合成、断点续做、清理机器残留、取料、存仓、放置 RTS 投影、调用 StructureLib+AE2 自动建造多方块、安全拆除方块、调整箱子读取范围与黑白/混合模式、管理被动产线黑名单、CropsNH 自动杂交突变与提属性、林业养蜂自动育种、神秘时代4研究台自动解题、OreSim 矿脉/油田预测与自动挖矿、查看产线列表、自动寻路等。\n");
            sb.append("核心工作规则：\n");
            sb.append("1. 当用户说“合成/做/造 X”（例如“合成一个砖高炉”）时，优先调用 search_items 或直接调用 start_craft(query=\"砖高炉\", count=1)。如果不确定具体物品 ID 或有歧义，先调用 search_items 查出精确的 registryId 和 meta，再调用 plan_craft 或 start_craft。\n");
            sb.append("2. 如果合成规划失败（缺少材料或机器），清晰用中文列出缺失的材料/机器，并建议下一步操作（如先扫描箱子 index_storages 或调整箱子读取范围）。\n");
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
            sb.append("You can invoke tools (function calling) to control legitimate client-side automation: search items, inspect stock, plan and execute multi-stage crafting, resume interrupted jobs, clean machine residues, fetch/deposit items, place RTS ghost projections, auto-build multiblocks via StructureLib+AE2, safely demolish blocks, configure storage range & whitelist/blacklist/hybrid modes, manage passive line blacklists, automate CropsNH mutation & stat leveling, automate Forestry/Gendustry bee breeding, solve Thaumcraft 4 research notes, predict veins/oilfields & auto-mine via OreSim, inspect production lines, and navigate to coordinates.\n");
            sb.append("Core rules:\n");
            sb.append("1. When the user asks to craft X (e.g. \"craft a Bricked Blast Furnace\"), call search_items or start_craft(query=\"Bricked Blast Furnace\", count=1). If uncertain or ambiguous, call search_items first to get the exact registryId and meta, then call plan_craft or start_craft.\n");
            sb.append("2. If crafting planning fails (missing materials or machines), clearly list the missing materials/machines and suggest next steps (e.g. index_storages or adjusting storage scan radius).\n");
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

    /** 构建暴露全部 26 个 GTNH-RTS 工具的兼容 OpenAI {@code tools} JSON 数组。 */
    public static JsonArray buildOpenAiToolsJson() {
        JsonArray tools = new JsonArray();

        tools.add(fnTool("get_status",
                RtsI18n.zhEn("获取当前玩家坐标、维度、正在执行的自动任务（合成/投影/拆除/农田/养蜂）、AE2无线终端状态、箱子读取范围与过滤模式。",
                        "Get player coordinates, dimension, active automation jobs (crafting/projections/demolition/crops/bees), AE2 wireless terminal status, and storage scan range/filter mode."),
                paramsObj()));

        tools.add(fnTool("search_items",
                RtsI18n.zhEn("按中文名、英文名或注册ID模糊搜索 GTNH 可合成物品与库存物品（如“砖高炉”“耐火砖块”“铁板”），返回精确的 registryId、meta、库存数量和是否可合成。",
                        "Fuzzy-search GTNH craftable and stocked items by display name or registry ID (e.g. 'Bricked Blast Furnace', 'Iron Plate'), returning exact registryId, meta, stock count, and craftability."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("物品名称或关键词，如 '砖高炉'、'铁板'、'gt.blockmachines'", "Item name or keyword, e.g. 'Bricked Blast Furnace', 'Iron Plate', 'gt.blockmachines'")),
                        prop("limit", "integer", RtsI18n.zhEn("最多返回条数，默认 12，最大 30", "Max results to return (default 12, max 30)"))
                ), "query"));

        tools.add(fnTool("get_stock",
                RtsI18n.zhEn("查询当前玩家背包、AE2无线终端及可读箱子中的物品库存（自动遵守箱子读取半径与黑/白/混合名单配置）。",
                        "Query item stock across player inventory, AE2 wireless terminal, and readable chests (respecting storage radius and blacklist/whitelist/hybrid rules)."),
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
                RtsI18n.zhEn("动态调整可读箱子范围与过滤模式（BLACKLIST 黑名单 / WHITELIST 白名单 / HYBRID 混合模式），支持增删单个箱子坐标或3D区域，立即生效并持久化。",
                        "Configure readable storage scan range and filter mode (BLACKLIST / WHITELIST / HYBRID), adding/clearing positions or 3D regions."),
                paramsObj(
                        prop("mode", "string", RtsI18n.zhEn("可选模式：BLACKLIST / WHITELIST / HYBRID", "Optional mode: BLACKLIST / WHITELIST / HYBRID")),
                        prop("radius", "integer", RtsI18n.zhEn("可选水平/球形读取半径（4..256）", "Optional horizontal/spherical scan radius (4..256)")),
                        prop("verticalRadius", "integer", RtsI18n.zhEn("可选垂直高度半径（0=球形，4..128=圆柱限高）", "Optional vertical radius (0=sphere, 4..128=cylinder)")),
                        prop("whitelistRespectsRange", "boolean", RtsI18n.zhEn("可选：白名单是否受范围限制", "Optional: whether whitelist respects range")),
                        prop("hybridIncludeInRange", "boolean", RtsI18n.zhEn("可选：混合模式策略（false=白名单大区+黑名单抠洞，true=范围内非黑名单+范围外白名单）", "Optional: hybrid mode policy (false=whitelist minus blacklist, true=in-range non-blacklist plus out-of-range whitelist)")),
                        prop("allowAe2InWhitelist", "boolean", RtsI18n.zhEn("可选：白名单模式下是否允许 AE2 无线终端", "Optional: allow AE2 wireless terminal in whitelist mode")),
                        prop("addWhitelistPos", "string", RtsI18n.zhEn("可选：加入白名单的单个箱子坐标 'x,y,z'", "Optional: single chest position 'x,y,z' to whitelist")),
                        prop("addBlacklistPos", "string", RtsI18n.zhEn("可选：加入黑名单的单个箱子坐标 'x,y,z'", "Optional: single chest position 'x,y,z' to blacklist")),
                        prop("addWhitelistRegion", "string", RtsI18n.zhEn("可选：加入白名单的3D区域 'x1,y1,z1,x2,y2,z2'", "Optional: 3D region 'x1,y1,z1,x2,y2,z2' to whitelist")),
                        prop("addBlacklistRegion", "string", RtsI18n.zhEn("可选：加入黑名单的3D区域 'x1,y1,z1,x2,y2,z2'", "Optional: 3D region 'x1,y1,z1,x2,y2,z2' to blacklist")),
                        prop("clearWhitelist", "boolean", RtsI18n.zhEn("可选：是否清空白名单", "Optional: clear storage whitelist")),
                        prop("clearBlacklist", "boolean", RtsI18n.zhEn("可选：是否清空存储黑名单", "Optional: clear storage blacklist"))
                )));

        tools.add(fnTool("manage_passive_blacklist",
                RtsI18n.zhEn("管理被动产线保护黑名单（防止自动化误碰专用产线机器/仓室/箱子）。",
                        "Manage passive production-line protection blacklist (prevents automation from touching dedicated line machines/hatches/chests)."),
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

        // ---- 自动建造：外部页面（autobuild-web）通过本地 HTTP API 操作；游戏内只保留遥测/操作桥 ----
        tools.add(fnTool("autobuild_status",
                RtsI18n.zhEn("自动建造遥测：玩家/维度、自动建造开关、工作区列表（含 index）、建设订单（状态/阶段/进度/已建台数/错误；S4 P3 还含 builtSites、powerTicketId/powerTicketState/powerBlocked/powerWarning 等供电字段）、设备数与维护监视计数（watchCount / watchesByState），以及 powerTickets 供电工单汇总。",
                        "Auto-build telemetry: player/dim, auto-build switches, work areas (with index), build orders (state/stage/progress/error; S4 P3 also builtSites, powerTicketId/powerTicketState/powerBlocked/powerWarning), device count, maintenance watch counts (watchCount / watchesByState), and a powerTickets summary."),
                paramsObj()));
        tools.add(fnTool("autobuild_devices",
                RtsI18n.zhEn("自动建造设备目录（运行期从 GT 元机器注册表动态读出；可按名称/machineId/物品搜索）。",
                        "Auto-build device catalog (discovered at runtime from GT meta-tile registry; searchable)."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("搜索词：名称 / id / machineId / 物品注册名，可空", "Search: name / id / machineId / item registry, optional")),
                        prop("limit", "integer", RtsI18n.zhEn("最多返回条数（1..300，默认 80）", "Max rows (1..300, default 80)")),
                        prop("offset", "integer", RtsI18n.zhEn("偏移，默认 0", "Offset, default 0")))));
        tools.add(fnTool("autobuild_jobs_status",
                RtsI18n.zhEn("工单 / 任务中心（第一阶段只读聚合）：把 RTS 现有的建设订单（含供电阶段）、独立供电工单、维护监视、合成队列，统一快照成 WorkOrder / Task 视图（state / phase / progress / blockedReason）。另有 runtime 运行遥测：TaskReport、当前合成 job 的步骤/阶段/在跑机器数/失败原因，以及当前放置投影、拆除目标、维护动作。只读，不执行任何动作，不代表我们已经有自己的工单存储。",
"Work-order / task centre (phase 1 read-only aggregate): snapshots existing RTS build orders (incl. power stage), standalone power tickets, maintenance watches and the production queue into unified WorkOrder / Task views (state / phase / progress / blockedReason). Also includes a runtime block: TaskReport, active production job step / stage progress / running machine count / failure reason, plus the current projection, demolition target and maintenance action. Read-only; changes nothing."),
                paramsObj()));
        tools.add(fnTool("autobuild_map_data",
                RtsI18n.zhEn("区域规划器俯视地图数据（只读）：工作区矩形（label/scope/enabled/xyz 范围）、站点/机器位置（type/name/tier）、仓储位置、建设订单矩形、当前放置投影、玩家坐标。供外部页面「地图」tab 用。",
                        "Area-planner top-down map data (read-only): work-area rectangles, station/machine positions, storage positions, build-order rectangles, the current projection and the player position."),
                paramsObj()));
        tools.add(fnTool("autobuild_area_add",
                RtsI18n.zhEn("在页面上划区：用两个角坐标（含 Y 范围）新建一个 StorageAccessConfig 工作区（和游戏内原区域配置同一份数据）。scope：MACHINES / STORAGE / BOTH；重复或无效会返回 ok=false。",
                        "Create a StorageAccessConfig work area from two corner coordinates (with a Y range), as drawn on the page map. scope: MACHINES / STORAGE / BOTH; duplicates or invalid input return ok=false."),
                paramsObj(
                        prop("name", "string", RtsI18n.zhEn("区域名（可空）", "Area label (optional)")),
                        prop("scope", "string", RtsI18n.zhEn("用途：MACHINES / STORAGE / BOTH，默认 BOTH", "Scope: MACHINES / STORAGE / BOTH (default BOTH)")),
                        prop("x1", "integer", RtsI18n.zhEn("角 1 X", "Corner 1 X")),
                        prop("y1", "integer", RtsI18n.zhEn("角 1 Y", "Corner 1 Y")),
                        prop("z1", "integer", RtsI18n.zhEn("角 1 Z", "Corner 1 Z")),
                        prop("facing", "string", RtsI18n.zhEn("可选：工作区的机器朝向 NORTH / SOUTH / EAST / WEST（默认 SOUTH）", "Optional area machine facing NORTH / SOUTH / EAST / WEST (default SOUTH)")),
                        prop("x2", "integer", RtsI18n.zhEn("角 2 X", "Corner 2 X")),
                        prop("y2", "integer", RtsI18n.zhEn("角 2 Y", "Corner 2 Y")),
                        prop("z2", "integer", RtsI18n.zhEn("角 2 Z", "Corner 2 Z"))),
                "x1", "y1", "z1", "x2", "y2", "z2"));
        tools.add(fnTool("autobuild_map_slice",
                RtsI18n.zhEn("基准面切片（只读）：在 Y 这一层扫一个 X/Z 窗口，返回每行一个字符串：'.' 空气 '#' 固体 '~' 液体 '?' 未加载。窗口最大 128×128。供页面地图的基准面底图用。",
                        "Datum-plane slice (read-only): scan one Y level over an X/Z window; rows of chars '.' air '#' solid '~' liquid '?' unloaded. Max 128x128."),
                paramsObj(
                        prop("y", "integer", RtsI18n.zhEn("基准面 Y（0..255）", "Datum Y (0..255)")),
                        prop("x0", "integer", RtsI18n.zhEn("窗口 x0", "Window x0")),
                        prop("z0", "integer", RtsI18n.zhEn("窗口 z0", "Window z0")),
                        prop("x1", "integer", RtsI18n.zhEn("窗口 x1", "Window x1")),
                        prop("z1", "integer", RtsI18n.zhEn("窗口 z1", "Window z1"))),
                "y", "x0", "z0", "x1", "z1"));
        tools.add(fnTool("autobuild_map_topdown",
                RtsI18n.zhEn("俯拍图（只读）：每个 X/Z 列取最高方块，返回 cells + details（details 带命中高度 y）。窗口最大 128×128。供页面地图当俯拍底图。",
                        "Top-down view (read-only): per X/Z column the highest non-air block; cells + details with hit y. Max 128x128."),
                paramsObj(
                        prop("x0", "integer", RtsI18n.zhEn("窗口 x0", "Window x0")),
                        prop("z0", "integer", RtsI18n.zhEn("窗口 z0", "Window z0")),
                        prop("x1", "integer", RtsI18n.zhEn("窗口 x1", "Window x1")),
                        prop("z1", "integer", RtsI18n.zhEn("窗口 z1", "Window z1")),
                        prop("y0", "integer", RtsI18n.zhEn("扫描下限 Y（默认 0）", "Scan low Y (default 0)")),
                        prop("y1", "integer", RtsI18n.zhEn("扫描上限 Y（默认 255）", "Scan high Y (default 255)"))),
                "x0", "z0", "x1", "z1"));
        tools.add(fnTool("autobuild_area_remove",
                RtsI18n.zhEn("删除一个工作区（按 autobuild_map_data.areas[].index）。",
                        "Remove a work area by autobuild_map_data.areas[].index."),
                paramsObj(prop("index", "integer", RtsI18n.zhEn("区域 index（map_data.areas[].index）", "Area index from map_data.areas[].index"))),
                "index"));
        tools.add(fnTool("autobuild_map_trail_clear",
                RtsI18n.zhEn("清空地图的「历史足迹」（只清页面地图的轨迹记录，不动任何游戏状态）。",
                        "Clear the map's history trail (view-only record; no game state changes)."),
                paramsObj()));
        tools.add(fnTool("autobuild_items",
                RtsI18n.zhEn("NEI 物品列表（分页 + 关键词）：数据来自 NEI 的 ItemList（所有物品）。返回 { total, matched, offset, limit, items:[{key, registryId, meta, name}] }。",
                        "NEI item list (paged + keyword): built from NEI's ItemList (all items). Returns { total, matched, offset, limit, items:[{key, registryId, meta, name}] }."),
                paramsObj(
                        prop("query", "string", RtsI18n.zhEn("关键词（名称 / 注册名，可空 = 全部）", "Keyword (name / registry id, empty = all)")),
                        prop("offset", "integer", RtsI18n.zhEn("偏移，默认 0", "Offset, default 0")),
                        prop("limit", "integer", RtsI18n.zhEn("每页条数（1..300，默认 60）", "Page size (1..300, default 60)")))));
        tools.add(fnTool("autobuild_item_icon",
                RtsI18n.zhEn("物品图标：把物品渲染成 32×32 PNG（data URL，带缓存）。参数 itemKey 或 registryId+meta。",
                        "Item icon: renders the item into a 32x32 PNG data URL (cached). Pass itemKey or registryId+meta."),
                paramsObj(
                        prop("itemKey", "string", RtsI18n.zhEn("物品 canonical key（如 minecraft:stick@0）", "Item canonical key (e.g. minecraft:stick@0)")),
                        prop("registryId", "string", RtsI18n.zhEn("或注册名", "Or registry id")),
                        prop("meta", "integer", RtsI18n.zhEn("meta（默认 0）", "meta (default 0)")))));
        tools.add(fnTool("autobuild_row_plan",
                RtsI18n.zhEn("排式布局预览（只读，不下单）：单方块机器按新规则排——每排 1 台供能设备（最左）+ 每台机器背面 1 格线（管线排），机器排从第 2 格起相邻无间隔、每排最多 8 台、机器抬到第二格（下面留空）、排间距 5（含 3 格空）、所有机器朝向同一 facing。返回 rows[{index,supply,machines[],lines[]}]、failureReason。",
                        "Row-layout preview (read-only): single-block machines per new rules — one supply device at the left of each row's utility line, one line cell behind each machine, machines adjacent (no gap) from column 2, max 8 per row, machines raised one block (space below), row pitch 5 (3 empty), all same facing. Returns rows[{index,supply,machines[],lines[]}] and failureReason."),
                paramsObj(
                        prop("areaIndex", "integer", RtsI18n.zhEn("工作区 index", "Work area index")),
                        prop("area", "string", RtsI18n.zhEn("或按标签名", "Or area label")),
                        prop("deviceId", "string", RtsI18n.zhEn("设备 id（单方块）", "Device id (single block)")),
                        prop("count", "integer", RtsI18n.zhEn("数量（1..64）", "Count (1..64)")),
                        prop("facing", "string", RtsI18n.zhEn("机器朝向 NORTH/SOUTH/EAST/WEST（默认 SOUTH）", "Facing NORTH/SOUTH/EAST/WEST (default SOUTH)")),
                        prop("targetY", "integer", RtsI18n.zhEn("可选整平 y0", "Optional flatten y0")),
                        prop("fillItem", "string", RtsI18n.zhEn("可选填材", "Optional fill item")),
                        prop("register", "boolean", RtsI18n.zhEn("true = 把这份排布登记进 SQLite 工作排注册表（默认 false，仅预览）", "true = register this plan into the SQLite row registry (default false, preview only)"))),
                "deviceId"));
        tools.add(fnTool("autobuild_area_facing",
                RtsI18n.zhEn("改工作区的机器朝向（工作区属性，默认 SOUTH）。facing: NORTH / SOUTH / EAST / WEST。所有机器统一朝这个方向，管线排在背面。",
                        "Set the work area's machine facing (area property, default SOUTH): NORTH / SOUTH / EAST / WEST. All machines face it; the utility line row is behind."),
                paramsObj(
                        prop("index", "integer", RtsI18n.zhEn("工作区 index", "Work area index")),
                        prop("facing", "string", RtsI18n.zhEn("朝向 NORTH / SOUTH / EAST / WEST", "Facing NORTH / SOUTH / EAST / WEST"))),
                "index", "facing"));
        tools.add(fnTool("autobuild_rows_list",
                RtsI18n.zhEn("已登记的工作排（SQLite）：按当前世界/维度列出 work_rows + work_row_cells（含状态/朝向/档位/供能位/机器格/线格）。只读。",
                        "Registered work rows (SQLite): list work_rows + cells for the current world/dim. Read-only."),
                paramsObj(prop("limit", "integer", RtsI18n.zhEn("最多几条（默认 100）", "Max rows (default 100)")))));
        tools.add(fnTool("autobuild_placement_settings",
                RtsI18n.zhEn("建设选点/站位是否用「可达最近」的路径规划（读/改，立即持久化）。reachPlacement=false = 旧的欧氏距离 + 规划顺序行为；true = 真实步行代价的最近可达（默认）。用来切换两种放置顺序做对比，不用热加载。",
                        "Whether build site / standing-spot choice uses the reachable-nearest path planning (read/change, persisted). reachPlacement=false = old Euclidean + plan-order behaviour; true = nearest by real walking cost (default). Lets you compare the two orders without hot-reload."),
                paramsObj(prop("reachPlacement", "boolean",
                        RtsI18n.zhEn("true = 可达最近（按真实步行代价）；false = 旧的欧氏/规划顺序", "true = reachable nearest by walking cost; false = old Euclidean / plan order")))));
        tools.add(fnTool("autobuild_workflow_settings",
                RtsI18n.zhEn("补水工单执行开关（自动建造页的三段开关；读/改，立即持久化到当前世界/维度）。mode=auto（默认）：用户连续空闲 5 秒后才执行工单，执行中按 WASD/空格 会打断并把下次空闲门槛升到 15 秒、再打断升到 1 分钟（转动视角不算操作，不打断）；mode=on：工单优先，立即执行并抢占其它自动化；mode=off：永不执行工单。不带 mode = 只读当前档位与门控状态。",
                        "Refuel work-order execution gate (the Auto-Build page's three-way switch; read/change, persisted per world/dim). mode=auto (default): only run after 5s without user input; WASD/Space during a run interrupts it and raises the next idle threshold to 15s, then 60s (camera rotation neither counts as input nor interrupts); mode=on: work orders take priority and preempt other automation immediately; mode=off: never run work orders. Omit mode to read the current mode and gate state."),
                paramsObj(prop("mode", "string",
                        RtsI18n.zhEn("auto / on / off（自动 / 开 / 关）；不带 = 只读", "auto / on / off; omit to read")))));
        tools.add(fnTool("autobuild_rows_cables",
                RtsI18n.zhEn("线缆连接诊断 / 重算：列出每排线格的 tile entity 与 mConnections。fix=true 时在服务端世界对每个线缆的 MetaPipeEntity 调 checkConnections()（按相邻方块重新决定连接）并刷回客户端。",
                        "Cable-link diagnostics / recheck: lists each line cell's tile entity and mConnections. fix=true calls checkConnections() on the server-side MetaPipeEntity of every cable (re-decides connections from neighbours) and syncs the block to clients."),
                paramsObj(prop("fix", "boolean", RtsI18n.zhEn("true = 重算连接（默认 false，只读）", "true = recheck connections (default false, read-only)")))));
        tools.add(fnTool("autobuild_rows_clear",
                RtsI18n.zhEn("清掉当前世界/维度的旧工作排记录（work_rows 全部标 CANCELLED，之后 autobuild_row_build 的「找空排」就不再被它们挡住）。只动登记表，不碰世界里的方块——旧机器请用 demolish_blocks 拆。",
                        "Clear old work-row records for the current world/dim (all work_rows marked CANCELLED so autobuild_row_build's free-row search ignores them). Only the registry; use demolish_blocks to remove old machines."),
                paramsObj()));
        tools.add(fnTool("autobuild_row_build",
                RtsI18n.zhEn("建设工单流程：找（或 areaIndex 指定）工作区 → 按设备族策略算排 → 提交建设订单（pendingSites=排好的机器位，抬到第二格）→ 登记工作排。朝向取工作区 facing。",
                        "Build flow: find (or given) work area -> plan rows by the device family's policy -> submit a build order with those machine sites (raised one block) -> register rows. Facing comes from the work area."),
                paramsObj(
                        prop("areaIndex", "integer", RtsI18n.zhEn("可选：工作区 index（省略 = 第一个可用的机器区）", "Optional work area index (omit = first usable machine area)")),
                        prop("deviceId", "string", RtsI18n.zhEn("设备 id", "Device id")),
                        prop("count", "integer", RtsI18n.zhEn("数量", "Count")),
                        prop("targetY", "integer", RtsI18n.zhEn("可选整平 y0", "Optional flatten y0")),
                        prop("fillItem", "string", RtsI18n.zhEn("可选填材", "Optional fill item"))),
                "deviceId"));
        tools.add(fnTool("autobuild_row_settings",
                RtsI18n.zhEn("排式布局的设备型号设置（读/改，立即持久化到 SQLite storage_kv）：supplyItem 供能设备（每排最左一台）、cableItem 线缆（每台机器背面一格）、steamPipeItem 蒸汽管、steamVentItem 蒸汽管排气孔、supportItem 临时支撑块（放机器时垫在下面，放好就撤，默认 minecraft:cobblestone）。物品用 canonical key（registryId@meta）。不带字段 = 只读；任一字段 = 改那几项后返回全部。空串 = 清掉（不自动放）。",
                        "Row-layout device-model settings (read/change, persisted to SQLite storage_kv): supplyItem (one supply unit at the left of each row), cableItem (the line cell behind each machine), steamPipeItem, steamVentItem, supportItem (temporary scaffold under a raised machine, removed after it is placed; default minecraft:cobblestone). Items use canonical keys (registryId@meta). Omit all fields to read; give any field to change it and get all values back. Empty string clears a value."),
                paramsObj(
                        prop("supplyItem", "string", RtsI18n.zhEn("供能设备物品（电池箱/发电机/燃煤锅炉…）", "Supply device item (battery buffer / generator / boiler ...)")),
                        prop("cableItem", "string", RtsI18n.zhEn("线缆物品", "Cable item")),
                        prop("steamPipeItem", "string", RtsI18n.zhEn("蒸汽管物品", "Steam pipe item")),
                        prop("steamVentItem", "string", RtsI18n.zhEn("蒸汽管排气孔/出口物品", "Steam pipe vent item")),
                        prop("supportItem", "string", RtsI18n.zhEn("临时支撑块物品（默认 minecraft:cobblestone）", "Temporary scaffold item (default minecraft:cobblestone)")))));
        tools.add(fnTool("autobuild_preview_flatten",
                RtsI18n.zhEn("预览场地整平：y0、预计挖/填/跳过、填材是否足够、警告。不创建订单。",
                        "Preview site flattening: y0, cut/fill/skip, fill sufficiency, warnings. Creates no order."),
                paramsObj(
                        prop("areaIndex", "integer", RtsI18n.zhEn("工作区 index（autobuild_status.areas[].index）", "Work area index from autobuild_status")),
                        prop("area", "string", RtsI18n.zhEn("或按标签名匹配工作区", "Or match work area by label")),
                        prop("targetY", "integer", RtsI18n.zhEn("可选 y0（省略=自动众数）", "Optional y0 (omit = auto mode)")),
                        prop("fillItem", "string", RtsI18n.zhEn("可选填材注册ID（minecraft:cobblestone / minecraft:dirt / minecraft:stone；空=自动）", "Optional fill item registry id (empty = auto)")))));
        tools.add(fnTool("autobuild_preview_roof",
                RtsI18n.zhEn("预览顶棚：roofY 高度上还差多少方块、材料够不够、警告。不创建订单。",
                        "Preview a roof: blocks needed at roofY, material sufficiency, warnings. Creates no order."),
                paramsObj(
                        prop("areaIndex", "integer", RtsI18n.zhEn("工作区 index", "Work area index")),
                        prop("area", "string", RtsI18n.zhEn("或按标签名匹配工作区", "Or match work area by label")),
                        prop("roofY", "integer", RtsI18n.zhEn("顶棚高度（在选区 Y 范围内）", "Roof height (inside area Y range)")),
                        prop("roofItem", "string", RtsI18n.zhEn("可选顶棚材料注册ID；空=自动", "Optional roof material registry id; empty = auto"))), "roofY"));
        tools.add(fnTool("autobuild_submit",
                RtsI18n.zhEn("按工作区下建设订单：设备 ×count（1..64），排列 AUTO/ROW/GRID；先整平（按需）再成排/方阵放置并登记站点。多方块设备（autobuild_devices 里 multiblock=true）count 强制 1，用 facing 指定控制器正面朝向（不传=正面朝玩家；指定后不会偷偷换）。S4 P3：设备全部建成后，电力设备自动进入供电阶段（Stage.POWER）并用供电工单接线，订单状态随工单变为 POWER_PLANNING/POWER_WIRING/VERIFYING/POWER_BLOCKED/DONE；蒸汽机/原版炉等无 EU 需求的设备直接 DONE；skipPower=true 则建成后跳过自动供电直接 DONE（带警告）。返回订单 JSON。",
                        "Queue a construction order for a work area: device ×count (1..64), layout AUTO/ROW/GRID; flattens if needed then places in row/grid and verifies stations. Multiblock devices (multiblock=true in autobuild_devices) force count=1; pass facing for the controller front (omitted = front faces the player; a given facing is never silently changed). S4 P3: after all devices are built, electric devices automatically enter the power stage (Stage.POWER) with a power ticket (order states POWER_PLANNING/POWER_WIRING/VERIFYING/POWER_BLOCKED/DONE mirror the ticket); steam/vanilla devices with no EU demand finish DONE directly; skipPower=true finishes DONE without automatic power (with a warning). Returns the order JSON."),
                paramsObj(
                        prop("areaIndex", "integer", RtsI18n.zhEn("工作区 index", "Work area index")),
                        prop("area", "string", RtsI18n.zhEn("或按标签名匹配工作区", "Or match work area by label")),
                        prop("deviceId", "string", RtsI18n.zhEn("设备 id（autobuild_devices 返回的 id）", "Device id from autobuild_devices")),
                        prop("count", "integer", RtsI18n.zhEn("数量（1..64，默认 1）", "Count (1..64, default 1)")),
                        prop("layout", "string", RtsI18n.zhEn("排列：AUTO / ROW / GRID，默认 AUTO", "Layout: AUTO / ROW / GRID (default AUTO)")),
                        prop("targetY", "integer", RtsI18n.zhEn("可选整平 y0（省略=自动众数）", "Optional flatten y0 (omit = mode)")),
                        prop("fillItem", "string", RtsI18n.zhEn("可选填材注册ID；空=自动", "Optional fill item registry id; empty = auto")),
                        prop("facing", "string", RtsI18n.zhEn("多方块控制器正面朝向：NORTH / EAST / SOUTH / WEST；不传=正面朝玩家；指定后放不下就直接失败不换朝向", "Multiblock controller front facing: NORTH/EAST/SOUTH/WEST; omitted = faces the player; an explicit facing that doesn't fit fails without trying another rotation")),
                        prop("structureMode", "string", RtsI18n.zhEn("多方块搭建方式：AUTO（默认）/ NATIVE（StructureLib 原生）/ GHOST", "Multiblock build mode: AUTO (default) / NATIVE (StructureLib) / GHOST")),
                        prop("requiredTier", "integer", RtsI18n.zhEn("可选：要求站点最低 tier（缺机器的 minTier）；站点 tier 不足会失败", "Optional required station tier (e.g. missing-machine minTier); verification fails if the station tier is lower")),
                        prop("skipPower", "boolean", RtsI18n.zhEn("可选：true = 设备建成后不自动供电，直接 DONE 并写警告；默认 false = 电力设备建成后自动进入供电阶段", "Optional: true = skip automatic power after the devices are built and finish DONE with a warning; default false = electric devices enter the power stage automatically"))), "deviceId"));
        tools.add(fnTool("autobuild_submit_flatten",
                RtsI18n.zhEn("只下场地整平订单（不建设备）。返回订单 JSON。",
                        "Queue a flatten-only order for a work area. Returns the order JSON."),
                paramsObj(
                        prop("areaIndex", "integer", RtsI18n.zhEn("工作区 index", "Work area index")),
                        prop("area", "string", RtsI18n.zhEn("或按标签名匹配工作区", "Or match work area by label")),
                        prop("targetY", "integer", RtsI18n.zhEn("可选 y0（省略=自动众数）", "Optional y0 (omit = mode)")),
                        prop("fillItem", "string", RtsI18n.zhEn("可选填材注册ID；空=自动", "Optional fill item registry id; empty = auto")))));
        tools.add(fnTool("autobuild_submit_roof",
                RtsI18n.zhEn("下顶棚订单：在选区的 XZ 范围、roofY 高度铺一层方块（已有方块跳过）。返回订单 JSON。",
                        "Queue a roof order: one block layer over the area XZ at roofY (existing blocks skipped). Returns the order JSON."),
                paramsObj(
                        prop("areaIndex", "integer", RtsI18n.zhEn("工作区 index", "Work area index")),
                        prop("area", "string", RtsI18n.zhEn("或按标签名匹配工作区", "Or match work area by label")),
                        prop("roofY", "integer", RtsI18n.zhEn("顶棚高度（在选区 Y 范围内）", "Roof height (inside area Y range)")),
                        prop("roofItem", "string", RtsI18n.zhEn("可选顶棚材料注册ID；空=自动", "Optional roof material registry id; empty = auto"))), "roofY"));
        tools.add(fnTool("autobuild_cancel",
                RtsI18n.zhEn("取消一条未终态的建设订单（撤回未完成投影/拆除目标，已放方块保留；S4 P3：同时取消其未完成的供电工单，已落地线缆保留）。",
                        "Cancel a non-terminal build order (pending projections/targets removed; placed blocks kept; S4 P3: also cancels its unfinished power ticket, placed cables are kept)."),
                paramsObj(prop("orderId", "string", RtsI18n.zhEn("订单 id（autobuild_status.orders[].id）", "Order id from autobuild_status"))), "orderId"));
        tools.add(fnTool("autobuild_retry",
                RtsI18n.zhEn("重试一条失败/取消的建设订单（建设阶段累计重试上限 5 次）。S4 P3：供电阶段（Stage.POWER）的订单重试只重试关联的供电工单（POWER_BLOCKED 也可重试），不重建已建成设备。",
                        "Retry a failed/cancelled build order (up to 5 build attempts). S4 P3: for orders in the power stage (Stage.POWER) this retries the linked power ticket only (POWER_BLOCKED also retryable) without rebuilding devices."),
                paramsObj(prop("orderId", "string", RtsI18n.zhEn("订单 id", "Order id"))), "orderId"));
        tools.add(fnTool("autobuild_skip_power",
                RtsI18n.zhEn("S4 P3：用户显式「跳过供电并完成」——只对处于供电阶段（Stage.POWER，未 DONE/CANCELLED）的建设订单有效：取消其未完成供电工单（已落地线缆保留），订单记「未供电（原因）」→ DONE 并写 powerWarning。",
                        "S4 P3: explicit user choice 'skip power and finish' — only for build orders in the power stage (Stage.POWER, not DONE/CANCELLED): cancels the unfinished power ticket (placed cables are kept), marks the order DONE with 'not powered (reason)' and sets powerWarning."),
                paramsObj(prop("orderId", "string", RtsI18n.zhEn("订单 id（autobuild_status.orders[].id）", "Order id from autobuild_status.orders[].id"))), "orderId"));
        tools.add(fnTool("autobuild_watch_status",
                RtsI18n.zhEn("S5 维护监视遥测（只读）：按状态计数 + 目标列表（坐标/身份/状态/最近问题码/详情/巡检时间/下次时间）。仅有浅层读数与被动控制器同步；未同步的多方块保持 UNKNOWN，不会算健康。",
                        "S5 maintenance watch telemetry (read-only): counts by state + watch list (position/identity/state/last issue/detail/check times). Shallow readings plus passive controller sync only; unsynced multiblocks stay UNKNOWN, never healthy."),
                paramsObj(
                        prop("state", "string", RtsI18n.zhEn("可选按状态过滤：HEALTHY / NEED_MAINTENANCE / UNKNOWN / MISSING / PAUSED ...", "Optional state filter: HEALTHY / NEED_MAINTENANCE / UNKNOWN / MISSING / PAUSED ...")),
                        prop("id", "string", RtsI18n.zhEn("可选只看某个目标 id", "Optional watch id")),
                        prop("limit", "integer", RtsI18n.zhEn("最多返回条数（1..200，默认 100）", "Max rows (1..200, default 100)")),
                        prop("offset", "integer", RtsI18n.zhEn("偏移，默认 0", "Offset, default 0")))));
        tools.add(fnTool("autobuild_watch_add",
                RtsI18n.zhEn("把一个已加载的机器坐标纳入维护监视（实时读该坐标身份；仅 GT 单方块/多方块与原版熔炉）。同坐标同身份幂等；同坐标不同身份报 CONFLICT。source 可选 MANUAL（默认）/ BUILT_BY_ORDER / POWER_TICKET。",
                        "Add a loaded machine position to maintenance watches (live identity read; GT single/multiblock or vanilla furnace only). Same position+identity is idempotent; a different identity reports CONFLICT. Optional source: MANUAL (default) / BUILT_BY_ORDER / POWER_TICKET."),
                paramsObj(
                        prop("x", "integer", RtsI18n.zhEn("控制器/机器 x", "Machine x")),
                        prop("y", "integer", RtsI18n.zhEn("控制器/机器 y", "Machine y")),
                        prop("z", "integer", RtsI18n.zhEn("控制器/机器 z", "Machine z")),
                        prop("source", "string", RtsI18n.zhEn("来源：MANUAL / BUILT_BY_ORDER / POWER_TICKET", "Source: MANUAL / BUILT_BY_ORDER / POWER_TICKET")),
                        prop("displayName", "string", RtsI18n.zhEn("可选显示名（默认取实时站点名）", "Optional display name (default: live station name)")),
                        prop("sourceRef", "string", RtsI18n.zhEn("可选来源引用（订单 id / 供电工单 id）", "Optional source reference (order id / power ticket id)"))),
                "x", "y", "z"));
        tools.add(fnTool("autobuild_watch_remove",
                RtsI18n.zhEn("从维护监视移除一个目标（按 id，或按 x/y/z）。只删监视清单条目，不动世界里的机器。",
                        "Remove a watch by id or by x/y/z. Only the watch entry is removed; the machine in the world is untouched."),
                paramsObj(
                        prop("id", "string", RtsI18n.zhEn("目标 id（autobuild_watch_status.watches[].id）", "Watch id from autobuild_watch_status.watches[].id")),
                        prop("x", "integer", RtsI18n.zhEn("或按坐标 x", "Or position x")),
                        prop("y", "integer", RtsI18n.zhEn("或按坐标 y", "Or position y")),
                        prop("z", "integer", RtsI18n.zhEn("或按坐标 z", "Or position z")))));
        tools.add(fnTool("autobuild_watch_pause",
                RtsI18n.zhEn("暂停一个维护目标的自动巡检（状态变 PAUSED，不再到期；路径与 id 同 remove）。",
                        "Pause a maintenance watch (state PAUSED, no longer checked; same addressing as remove)."),
                paramsObj(
                        prop("id", "string", RtsI18n.zhEn("目标 id", "Watch id")),
                        prop("x", "integer", RtsI18n.zhEn("或坐标 x", "Or position x")),
                        prop("y", "integer", RtsI18n.zhEn("或坐标 y", "Or position y")),
                        prop("z", "integer", RtsI18n.zhEn("或坐标 z", "Or position z")))));
        tools.add(fnTool("autobuild_watch_resume",
                RtsI18n.zhEn("恢复一个已暂停的维护目标（状态回 UNKNOWN，下一次巡检再判定，不直接恢复 HEALTHY）。",
                        "Resume a paused maintenance watch (state returns to UNKNOWN; the next check decides, never directly HEALTHY)."),
                paramsObj(
                        prop("id", "string", RtsI18n.zhEn("目标 id", "Watch id")),
                        prop("x", "integer", RtsI18n.zhEn("或坐标 x", "Or position x")),
                        prop("y", "integer", RtsI18n.zhEn("或坐标 y", "Or position y")),
                        prop("z", "integer", RtsI18n.zhEn("或坐标 z", "Or position z")))));

        // ---- S4 P2 供电工单（外部 API；执行由 PowerTicketManager 的客户端 tick 推进）----
        tools.add(fnTool("autobuild_power_status",
                RtsI18n.zhEn("S4 供电工单遥测（只读）：按状态/工单 id/坐标筛选；返回每张工单的 sinks、计划（线路/线缆/源/短缺）、已落地进度、验证结论（verdict）与电源安培预占。状态：PLANNING/PLACING/CONNECTING/VERIFYING/DONE/BLOCKED/FAILED/CANCELLED。",
                        "S4 power ticket telemetry (read-only): filter by state / ticket id / position; returns sinks, plan (routes/cables/sources/shortages), placement progress, verification verdict and source amp reservations. States: PLANNING/PLACING/CONNECTING/VERIFYING/DONE/BLOCKED/FAILED/CANCELLED."),
                paramsObj(
                        prop("ticketId", "string", RtsI18n.zhEn("可选：只看某张工单 id", "Optional: only this ticket id")),
                        prop("state", "string", RtsI18n.zhEn("可选：按状态过滤（如 BLOCKED / DONE）", "Optional state filter (e.g. BLOCKED / DONE)")),
                        prop("x", "integer", RtsI18n.zhEn("可选：只看触及该坐标的工单（控制器或 sink）", "Optional: tickets touching this position (controller or sink)")),
                        prop("y", "integer", RtsI18n.zhEn("可选：坐标 y", "Optional position y")),
                        prop("z", "integer", RtsI18n.zhEn("可选：坐标 z", "Optional position z")),
                        prop("limit", "integer", RtsI18n.zhEn("最多返回条数（1..200，默认 40）", "Max rows (1..200, default 40)")),
                        prop("offset", "integer", RtsI18n.zhEn("偏移，默认 0", "Offset, default 0")))));
        tools.add(fnTool("autobuild_power_submit",
                RtsI18n.zhEn("提交一张 S4 供电工单：给 x/y/z 处已登记的电力站点（控制器或能源输入仓），或按建设订单 orderId 的已登记站点（S4 P3：汇总订单全部 builtSites 的电力需求为一张共享工单，并关联回订单 powerTicketId）。需求由 PowerDemandEstimator 估算（单方块默认 tier×1A 上限；多方块按能源仓）；可选 recipeHint + minTier + recipeEut 显式给出单方块配方 EU/t（recipeEut>0 时生效，按机器档位超频）；recipeHint/minTier 单独给出时不编造需求。立刻返回工单（PLANNING）；之后由客户端 tick 规划/投影/验证，结果用 autobuild_power_status 查询（DONE 才是结构验证通过）。",
                        "Submit an S4 power ticket for the registered electric station (controller or energy input hatch) at x/y/z, or for a build orderId (S4 P3: one shared ticket covering all builtSites, linked back to the order's powerTicketId). Demand is estimated by PowerDemandEstimator (singleblock default tier×1A cap; multiblock via energy hatches); optional recipeHint + minTier + recipeEut explicitly provide a singleblock recipe EU/t (only when recipeEut>0, overclocked by machine tier); hints alone never fabricate demand. Returns the ticket immediately (PLANNING); the client tick plans/projects/verifies, poll autobuild_power_status (only DONE means structural verification passed)."),
                paramsObj(
                        prop("x", "integer", RtsI18n.zhEn("站点控制器或能源输入仓 x（与 y/z 一起）", "Station controller or energy input hatch x (with y/z)")),
                        prop("y", "integer", RtsI18n.zhEn("坐标 y", "Position y")),
                        prop("z", "integer", RtsI18n.zhEn("坐标 z", "Position z")),
                        prop("orderId", "string", RtsI18n.zhEn("可选：建设订单 id（使用订单已登记的 stationPos；未建成会报错）", "Optional build order id (uses the order's registered stationPos; errors if not built)")),
                        prop("recipeHint", "string", RtsI18n.zhEn("可选：配方 id 提示（仅记录/用于 demandSource；不会凭空估算）", "Optional recipe id hint (recorded / used as demandSource; never fabricates demand)")),
                        prop("minTier", "integer", RtsI18n.zhEn("可选：配方最低档位（配合 recipeEut>0 算超频；单独给出不改变保守需求）", "Optional recipe minimum tier (overclock with recipeEut>0; alone it does not change the conservative demand)")),
                        prop("recipeEut", "integer", RtsI18n.zhEn("可选：单方块配方原始 EU/t（>0 才生效）", "Optional singleblock raw recipe EU/t (only used when >0)")),
                        prop("label", "string", RtsI18n.zhEn("可选：sink 显示名", "Optional sink display label")))));
        tools.add(fnTool("autobuild_power_cancel",
                RtsI18n.zhEn("取消一张非终态供电工单：移除本工单尚未完成的线缆投影、释放电源安培预占、已落地线缆保留；状态 CANCELLED，可 retry。按 ticketId/id，或 x/y/z（取该处最近工单）。",
                        "Cancel a non-terminal power ticket: removes this ticket's unfinished cable projections, releases source amp reservations, keeps placed cables; state CANCELLED, retryable. Address by ticketId/id or x/y/z (latest ticket there)."),
                paramsObj(
                        prop("ticketId", "string", RtsI18n.zhEn("工单 id（autobuild_power_status.tickets[].id）", "Ticket id from autobuild_power_status.tickets[].id")),
                        prop("id", "string", RtsI18n.zhEn("同 ticketId 的别名", "Alias of ticketId")),
                        prop("x", "integer", RtsI18n.zhEn("或按坐标 x（控制器或 sink）", "Or controller/sink position x")),
                        prop("y", "integer", RtsI18n.zhEn("或坐标 y", "Or position y")),
                        prop("z", "integer", RtsI18n.zhEn("或坐标 z", "Or position z")))));
        tools.add(fnTool("autobuild_power_retry",
                RtsI18n.zhEn("重试一张 BLOCKED/FAILED/CANCELLED 供电工单：重置尝试次数并回到 PLANNING（DONE 不可重试）。按 ticketId/id 或 x/y/z。",
                        "Retry a BLOCKED/FAILED/CANCELLED power ticket: resets attempts and returns to PLANNING (DONE is not retryable). Address by ticketId/id or x/y/z."),
                paramsObj(
                        prop("ticketId", "string", RtsI18n.zhEn("工单 id", "Ticket id")),
                        prop("id", "string", RtsI18n.zhEn("同 ticketId 的别名", "Alias of ticketId")),
                        prop("x", "integer", RtsI18n.zhEn("或按坐标 x（控制器或 sink）", "Or controller/sink position x")),
                        prop("y", "integer", RtsI18n.zhEn("或坐标 y", "Or position y")),
                        prop("z", "integer", RtsI18n.zhEn("或坐标 z", "Or position z")))));

        // ---- S7：页面可配置的创造免材料开关 ----
        tools.add(fnTool("autobuild_creative_get",
                RtsI18n.zhEn("读取创造模式免材料建造开关：creativeFreeBuild=配置值，creativeBuildActive=此刻是否真正生效（仅创造模式），playerCreative=本地玩家是否创造模式。",
                        "Read the creative free-build switch: creativeFreeBuild = configured value, creativeBuildActive = whether it is actually effective right now (creative only), playerCreative = whether the local player is in creative mode."),
                paramsObj()));
        tools.add(fnTool("autobuild_creative_set",
                RtsI18n.zhEn("设置创造模式免材料建造开关（持久化到 RtsConfig.creativeFreeBuild）；只在创造模式真正生效，非创造模式下即使开启也不生效（返回 creativeBuildActive=false）。",
                        "Set the creative free-build switch (persisted in RtsConfig.creativeFreeBuild); only effective in creative mode - enabling it outside creative does not take effect (returns creativeBuildActive=false)."),
                paramsObj(
                        prop("enabled", "boolean", RtsI18n.zhEn("true=开启，false=关闭", "true to enable, false to disable"))),
                "enabled"));

        // ---- S7：外部合成树（端口/适配器）----
        tools.add(fnTool("autobuild_tree_status",
                RtsI18n.zhEn("外部合成树主查询：队列条目列表 + 选中/指定条目的配方树（节点 required/stock/earlier/crafted/batches/missing/station/recipe.pin/children）+ 计划摘要/缺料 + 预览是否 pending/fresh。可带 request/rescan 触发重算；knownRevision 与上次相同只回 unchanged。",
                        "External craft-tree status: queue entries + the plan tree for the selected/requested entry (node required/stock/earlier/crafted/batches/missing/station/recipe.pin/children) + plan summary/missing + preview pending/fresh flags. Pass request/rescan to trigger a preview; knownRevision equal to the last revision returns unchanged only."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("可选：指定队列条目（缺省=当前选中）", "Optional queue entry (default: selected)")),
                        prop("request", "boolean", RtsI18n.zhEn("true=请求重算预览", "true = request a preview")),
                        prop("rescan", "boolean", RtsI18n.zhEn("true=重扫站点并重算预览（隐含 request）", "true = rescan stations and request a preview (implies request)")),
                        prop("maxNodes", "integer", RtsI18n.zhEn("节点上限 50..4000（默认 600），超出截断并标 truncated", "Max tree nodes 50..4000 (default 600); truncation is flagged")),
                        prop("knownRevision", "string", RtsI18n.zhEn("上次返回的 revision；相同则只回 unchanged", "Last revision; equal returns unchanged only")))));
        tools.add(fnTool("autobuild_tree_select",
                RtsI18n.zhEn("切换当前选中的生产队列条目（entryId 或 index），并请求重扫预览。",
                        "Select a production queue entry (entryId or index) and request a fresh preview."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("队列条目 id", "Queue entry id")),
                        prop("index", "integer", RtsI18n.zhEn("或队列下标 0..N-1", "Or queue index 0..N-1")))));
        tools.add(fnTool("autobuild_tree_replan",
                RtsI18n.zhEn("按当前库存/站点重新规划队列并刷新树（默认 rescan=true=重扫站点）。",
                        "Replan the queue from current stock/stations and refresh the tree (default rescan=true)."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("可选：同时选中该条目", "Optional: also select this entry")),
                        prop("rescan", "boolean", RtsI18n.zhEn("默认 true=重扫站点", "Default true = rescan stations")))));
        tools.add(fnTool("autobuild_tree_recipe_choices",
                RtsI18n.zhEn("列出某节点的替换配方：mode=all 全部配方（可由 processKind/processMap 按工序过滤，返回 processes 分组）或 mode=feasible 按当前库存/站点可制作的配方（异步，需轮询 finished）。每项含 pin（选用时传给 autobuild_tree_pick_recipe）、机器/工序、时长、输入/输出、是否当前 pin。",
                        "List alternative recipes for a tree node: mode=all (full diagnostic list, optional processKind/processMap filter with process groups) or mode=feasible (producible with current stock/stations; async, poll until finished). Each choice carries pin (pass to autobuild_tree_pick_recipe), machine/process, duration, inputs/output, matched flag."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("队列条目 id（缺省=当前选中）", "Queue entry id (default: selected)")),
                        prop("path", "string", RtsI18n.zhEn("节点路径（树里的 path，如 0/2/1）", "Node path from the tree (e.g. 0/2/1)")),
                        prop("item", "string", RtsI18n.zhEn("或节点物品 canonical key（ItemRef.key）", "Or node item canonical key (ItemRef.key)")),
                        prop("mode", "string", RtsI18n.zhEn("all | feasible（默认 feasible）", "all | feasible (default feasible)")),
                        prop("processKind", "string", RtsI18n.zhEn("all 模式可选：RecipeStep.Kind 名", "all mode optional: RecipeStep.Kind name")),
                        prop("processMap", "string", RtsI18n.zhEn("all 模式可选：工序 machineId", "all mode optional: machineId")))));
        tools.add(fnTool("autobuild_tree_pick_recipe",
                RtsI18n.zhEn("为节点选用一条配方：save=order 仅本单（pin=null 撤销本单选择）、favorite 存收藏（联动 NEI）、pattern 存样板（全局持久，进终端下单列表）。会清掉该节点的本单临时 pin（样板/收藏模式），并触发重算。订单执行中拒绝。",
                        "Pick a recipe for a node: save=order (pin=null clears the order-level choice), favorite (persisted, synced to NEI), pattern (persisted global pattern). Pattern/favorite clears the order-level pin for that item and triggers a replan. Rejected while the order is executing."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("队列条目 id", "Queue entry id")),
                        prop("item", "string", RtsI18n.zhEn("节点物品 canonical key（ItemRef.key）", "Node item canonical key (ItemRef.key)")),
                        prop("pin", "string", RtsI18n.zhEn("配方 pin（来自 recipe_choices；order 模式下 null=撤销本单选择）", "Recipe pin from recipe_choices; null in order mode clears the order choice")),
                        prop("save", "string", RtsI18n.zhEn("order | favorite | pattern（默认 order）", "order | favorite | pattern (default order)")),
                        prop("contextToken", "string", RtsI18n.zhEn("可选：来自 recipe_choices 的 contextToken，过期则 STALE", "Optional contextToken from recipe_choices; stale -> STALE"))),
                "entryId", "item"));
        tools.add(fnTool("autobuild_tree_manual",
                RtsI18n.zhEn("切换逐层手选（manual tree）：开启后未选的材料先用库存、需要手动点选配方；关闭则自动补全未选分支（保留本单手选）。",
                        "Toggle manual tree mode: when on, unselected inputs use stock and you choose recipes manually; when off, unselected branches are auto-filled while keeping the order's choices."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("队列条目 id", "Queue entry id")),
                        prop("manual", "boolean", RtsI18n.zhEn("目标值；缺省=切换", "Target value; omitted = toggle")),
                        prop("contextToken", "string", RtsI18n.zhEn("可选上下文令牌", "Optional context token"))),
                "entryId"));
        tools.add(fnTool("autobuild_tree_start",
                RtsI18n.zhEn("开始生产选中的队列条目（等同游戏内配方树的「生产」按钮）。",
                        "Start production for the selected queue entry (same as the in-game tree Start button)."),
                paramsObj(prop("entryId", "string", RtsI18n.zhEn("队列条目 id（缺省=当前选中）", "Queue entry id (default: selected)")))));
        tools.add(fnTool("autobuild_tree_simulate",
                RtsI18n.zhEn("按条目和数量模式仿真，使用 autobuild_tree_sim_status 轮询。",
                        "Simulate the selected quantity mode and poll autobuild_tree_sim_status."),
                paramsObj(prop("entryId", "string", "合成树条目 ID"),
                        prop("mode", "string", "PRODUCE / TOP_UP"))));
        tools.add(fnTool("autobuild_tree_sim_status",
                RtsI18n.zhEn("读取仿真求解当前状态（IDLE/RUNNING/READY/CANCELLED/ERROR）、结果摘要、是否回填了配方树（adoption）。",
                        "Read the current feasibility simulation state (IDLE/RUNNING/READY/CANCELLED/ERROR), result summary and recipe-tree adoption status."),
                paramsObj()));
        tools.add(fnTool("autobuild_station_info",
                RtsI18n.zhEn("合成树节点机器图标弹窗用：给一个坐标，返回承担该工序的机器当前状态（是否已加载/已登记/是否运行）、名称/类型/tier、位置、所属工作区（index/label/scope/enabled）以及维护监视状态（若已纳入）。",
                        "For the crafting-tree machine-icon popup: given a block position, return the machine's current state (loaded/registered/active), name/type/tier, position, containing work area (index/label/scope/enabled) and maintenance watch state if watched."),
                paramsObj(
                        prop("x", "integer", RtsI18n.zhEn("机器坐标 x", "Machine x")),
                        prop("y", "integer", RtsI18n.zhEn("机器坐标 y", "Machine y")),
                        prop("z", "integer", RtsI18n.zhEn("机器坐标 z", "Machine z"))),
                "x", "y", "z"));
        tools.add(fnTool("autobuild_mes_order", "联合仿真或下单，先 preview，确认时携带 submissionId",
                paramsObj(prop("source","string","CRAFT / BUILD"),prop("entryId","string","合成树条目"),
                        prop("areaIndex","integer","工作区"),prop("deviceId","string","设备"),
                        prop("count","integer","建设数量"),prop("mode","string","PRODUCE / TOP_UP"),
                        prop("allowMachines","boolean","允许补机器"),prop("preview","boolean","只预览"),
                        prop("submissionId","string","预览编号")), "source"));
        tools.add(fnTool("autobuild_mes_workflow", "工作流工单控制",
                paramsObj(prop("runId","string","工单编号"),prop("action","string","pause/resume/retry/cancel/delete")),
                "runId","action"));
        tools.add(fnTool("autobuild_craftorder_create",
                RtsI18n.zhEn("合成树工单「下单」：用当前仿真结果（SimulationUiApi 快照的 witness，可为含待建机器的 ghost 树）把目标展开成缓存的编号任务列表并建单（ACTIVE），S3 运行时会按单任务预检逐个执行。entryId 省略=当前选中条目；需先对该条目做过 autobuild_tree_simulate。",
                        "Create a craft-tree work order from the current simulation snapshot's witness (may include to-be-built ghost machines): flatten into a cached numbered task list and persist it as ACTIVE. The runtime then pre-flights and executes one task at a time. Omit entryId for the selected entry; run autobuild_tree_simulate first."),
                paramsObj(prop("entryId", "string", RtsI18n.zhEn("队列条目 id（缺省=当前选中）", "Queue entry id (default: selected)")))));
        tools.add(fnTool("autobuild_craftorder_status",
                RtsI18n.zhEn("列出当前工单，或用 id 和 seq 读取指定单步方案。",
                        "List orders or retrieve the cached plan for a step by id and seq."),
                paramsObj(prop("mes","boolean","附带工作流工单"),prop("id","string","普通工单 ID"),
                        prop("seq","integer","从 1 开始的步骤编号"))));
        tools.add(fnTool("autobuild_craftorder_cancel",
                RtsI18n.zhEn("取消一条合成树工单：停掉当前队列条目 / 建设订单，当前任务 SKIPPED，工单 CANCELLED。",
                        "Cancel a craft-tree work order: stops the current queue entry / build order, marks the current task SKIPPED and the order CANCELLED."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("合成树工单 id", "Craft order id"))), "id"));
        tools.add(fnTool("autobuild_craftorder_retry",
                RtsI18n.zhEn("重试一条合成树工单：把当前（BLOCKED/FAILED）任务重置为 PENDING、工单回 ACTIVE，指针指回该 seq（不清 history）。",
                        "Retry a craft-tree work order: reset the current BLOCKED/FAILED task to PENDING, order back to ACTIVE, pointer to that seq (history kept)."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("合成树工单 id", "Craft order id"))), "id"));
        tools.add(fnTool("autobuild_sim_voltage",
                RtsI18n.zhEn("读取/设置仿真最高电压等级（同游戏内设置，持久化）：-1=自动（按已绑定站点推断），0=ULV/蒸汽…9=UHV。不带 tier=只读。调高后仿真可对更高电压的配方给出「待建机器」ghost。",
                        "Read/set the simulation max voltage tier (same as in-game setting, persisted): -1=auto, 0=ULV/steam … 9=UHV. Omit tier to read. Raising it lets the simulation show to-be-built ghost machines for higher-tier recipes."),
                paramsObj(prop("tier", "integer", RtsI18n.zhEn("最高电压等级 -1..9（省略=只读）", "Max voltage tier -1..9 (omit = read only)")))));
        tools.add(fnTool("autobuild_craftorder_pause",
                RtsI18n.zhEn("暂停合成树工单：ACTIVE → PAUSED，运行时不再推进（不会再开始新任务）；点 resume 继续。",
                        "Pause a craft-tree work order: ACTIVE → PAUSED; the runtime stops advancing it (no new task starts). Resume to continue."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("合成树工单 id", "Craft order id"))), "id"));
        tools.add(fnTool("autobuild_craftorder_resume",
                RtsI18n.zhEn("继续已暂停的合成树工单：PAUSED → ACTIVE（RUNNING 任务重置超时计时）。",
                        "Resume a paused craft-tree work order: PAUSED → ACTIVE (running task timeout timer resets)."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("合成树工单 id", "Craft order id"))), "id"));
        tools.add(fnTool("autobuild_craftorder_delete",
                RtsI18n.zhEn("删除合成树工单记录（ACTIVE 的需先暂停/取消；PAUSED 且任务在跑会顺手停掉底层队列条目/建设订单）。",
                        "Delete a craft-tree work order record (pause/cancel first if ACTIVE; a running task is stopped)."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("合成树工单 id", "Craft order id"))), "id"));
        tools.add(fnTool("autobuild_workflow_list",
                RtsI18n.zhEn("工作流 v2：列出所有工作流定义（表格页用）。返回 id/name/enabled/入参摘要/条件数/任务数/监控机器数/运行中工单数/最近错误。",
                        "Workflow v2: list all workflow definitions (table rows)."),
                paramsObj()));
        tools.add(fnTool("autobuild_workflow_get",
                RtsI18n.zhEn("工作流 v2：取一条工作流定义的图 JSON（id,name,enabled,intervalTicks,input,nodes,edges,order），图编辑器用。",
                        "Workflow v2: get one workflow definition graph JSON."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("工作流 id", "Workflow id"))), "id"));
        tools.add(fnTool("autobuild_workflow_validate",
                RtsI18n.zhEn("工作流 v2：校验图 JSON（不保存）。返回 {ok:true,valid,errors:[{path,message}]}。",
                        "Workflow v2: validate a workflow graph JSON without saving."),
                paramsObj(prop("spec", "object", RtsI18n.zhEn("工作流图 JSON", "Workflow graph JSON"))), "spec"));
        tools.add(fnTool("autobuild_workflow_save",
                RtsI18n.zhEn("工作流 v2：保存图 JSON（解析校验通过才写库、重载 watcher）。校验失败返回 {ok:true,valid:false,errors}。",
                        "Workflow v2: save a workflow graph JSON (parsed/validated then reloaded)."),
                paramsObj(prop("spec", "object", RtsI18n.zhEn("工作流图 JSON", "Workflow graph JSON"))), "spec"));
        tools.add(fnTool("autobuild_workflow_enable",
                RtsI18n.zhEn("工作流 v2：启用/停用一条工作流。", "Workflow v2: enable/disable a workflow."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("工作流 id", "Workflow id")),
                        prop("enabled", "boolean", RtsI18n.zhEn("true=启用 false=停用", "true=enable false=disable"))), "id"));
        tools.add(fnTool("autobuild_workflow_delete",
                RtsI18n.zhEn("工作流 v2：删除工作流定义（在制工单取消，watcher 移除）。", "Workflow v2: delete a workflow definition."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("工作流 id", "Workflow id"))), "id"));
        tools.add(fnTool("autobuild_workflow_meta",
                RtsI18n.zhEn("工作流 v2：图编辑器元数据：可读字段、运算符、任务 kind 及参数 schema（fields/ops/tasks）。",
                        "Workflow v2: editor metadata — fields, operators, task kinds and param schemas."),
                paramsObj()));
        tools.add(fnTool("autobuild_workflow_instances",
                RtsI18n.zhEn("工作流 v2：某条（或全部）工作流的 watcher 与最近生成的工单（runs）。",
                        "Workflow v2: watchers and recent generated work orders for one/all workflows."),
                paramsObj(prop("id", "string", RtsI18n.zhEn("工作流 id（省略=全部）", "Workflow id (omit=all)")))));
        tools.add(fnTool("autobuild_workflow_cancel",
                RtsI18n.zhEn("工作流 v2：取消一张工单（runId）。工单与未完成任务 → CANCELLED，停掉它正在执行的直接动作；"
                                + "该 watcher 挂起，等水位/煤/灰条件恢复后再自动开单。",
                        "Workflow v2: cancel one work order (runId). Run/tasks -> CANCELLED, its direct action stopped; "
                                + "the watcher is suspended until the condition clears."),
                paramsObj(prop("runId", "string", RtsI18n.zhEn("工单 id（wfrun:…）", "Run id (wfrun:...)"))), "runId"));
        tools.add(fnTool("autobuild_tree_recipe_disable",
                RtsI18n.zhEn("在当前世界禁用某条配方（防止规划再用）；按 entryId+path/item 的当前节点配方，或 item+pin。样板在用的配方不可禁用。",
                        "Disable a recipe in this world (planner will skip it): by entryId+path/item current node recipe, or item+pin. Recipes used by a pattern cannot be disabled."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("队列条目 id", "Queue entry id")),
                        prop("path", "string", RtsI18n.zhEn("节点路径", "Node path")),
                        prop("item", "string", RtsI18n.zhEn("节点物品 canonical key", "Node item canonical key")),
                        prop("pin", "string", RtsI18n.zhEn("可选：要禁用的配方 pin", "Optional recipe pin to disable")))));
        tools.add(fnTool("autobuild_tree_recipe_restore",
                RtsI18n.zhEn("恢复被禁用的配方（signature 来自 tree_recipe_disable 或 autobuild_patterns_list.disabled）。",
                        "Restore a disabled recipe (signature from tree_recipe_disable or autobuild_patterns_list.disabled)."),
                paramsObj(prop("signature", "string", RtsI18n.zhEn("已禁用配方的 signature", "Disabled recipe signature"))),
                "signature"));
        tools.add(fnTool("autobuild_tree_pattern_draft",
                RtsI18n.zhEn("「生成样板」弹窗的草稿：按配方树列出可保存工序（根/本单手选/已有收藏或样板进主列表，纯自动规划进 autoRows）。每行含 pin、originBadge、initialTarget(pattern|favorite|skip)。",
                        "Draft rows for the Save-as-pattern dialog: craftable steps in the tree (root / order-chosen / saved favorite or pattern are primary; pure auto-planned go to autoPlanned rows). Each row has pin, originBadge, initialTarget."),
                paramsObj(prop("entryId", "string", RtsI18n.zhEn("队列条目 id（缺省=当前选中）", "Queue entry id (default: selected)")))));
        tools.add(fnTool("autobuild_tree_pattern_save",
                RtsI18n.zhEn("按弹窗勾选批量保存样板/收藏：rows=[{itemKey,pin,target:pattern|favorite|skip}]。保存后清掉这些物品的本单临时 pin，并重算。",
                        "Batch-save patterns/favorites from the dialog selection: rows=[{itemKey,pin,target:pattern|favorite|skip}]. Clears the order-level pins for saved items and replans."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("队列条目 id", "Queue entry id")),
                        prop("rows", "string", RtsI18n.zhEn("行数组（JSON 数组或 JSON 字符串）", "Rows (JSON array or JSON string)")),
                        prop("contextToken", "string", RtsI18n.zhEn("可选上下文令牌", "Optional context token"))),
                "entryId", "rows"));
        tools.add(fnTool("autobuild_patterns_list",
                RtsI18n.zhEn("列出已保存样板（patterns）、收藏（favorites）与当前世界已禁用配方（disabled）。",
                        "List saved patterns, favorites and disabled recipes of this world."),
                paramsObj()));
        tools.add(fnTool("autobuild_pattern_delete",
                RtsI18n.zhEn("删除某物品的样板（kind=pattern）或取消收藏（kind=favorite）。",
                        "Delete an item's pattern (kind=pattern) or remove its favorite (kind=favorite)."),
                paramsObj(
                        prop("itemKey", "string", RtsI18n.zhEn("物品 canonical key", "Item canonical key")),
                        prop("kind", "string", RtsI18n.zhEn("pattern（默认）| favorite", "pattern (default) | favorite"))),
                "itemKey"));
        tools.add(fnTool("autobuild_tree_queue_add",
                RtsI18n.zhEn("新建/累加生产队列条目：itemKey 或 registryId+meta 或 query；count；manual=true 建手动树订单；pin 指定根配方。",
                        "Create/increment a production queue entry: itemKey or registryId+meta or query; count; manual=true for a manual-tree entry; pin pins the root recipe."),
                paramsObj(
                        prop("itemKey", "string", RtsI18n.zhEn("物品 canonical key", "Item canonical key")),
                        prop("registryId", "string", RtsI18n.zhEn("或注册名（配 meta）", "Or registry id (with meta)")),
                        prop("meta", "integer", RtsI18n.zhEn("meta（默认 0）", "Meta (default 0)")),
                        prop("query", "string", RtsI18n.zhEn("或物品名搜索（取最匹配）", "Or item name search (best match)")),
                        prop("count", "integer", RtsI18n.zhEn("数量（默认 1）", "Count (default 1)")),
                        prop("manual", "boolean", RtsI18n.zhEn("true=手动树订单", "true = manual-tree entry")),
                        prop("pin", "string", RtsI18n.zhEn("可选：根配方 pin", "Optional root recipe pin")))));
        tools.add(fnTool("autobuild_tree_queue_remove",
                RtsI18n.zhEn("从生产队列删除一个条目（正在执行的条目会拒绝）。",
                        "Remove a queue entry (rejected while it is executing)."),
                paramsObj(prop("entryId", "string", RtsI18n.zhEn("队列条目 id", "Queue entry id"))), "entryId"));
        tools.add(fnTool("autobuild_tree_queue_count",
                RtsI18n.zhEn("设置队列条目数量（1..该物品上限；正在执行的条目拒绝）。",
                        "Set a queue entry count (1..item limit; rejected while executing)."),
                paramsObj(
                        prop("entryId", "string", RtsI18n.zhEn("队列条目 id", "Queue entry id")),
                        prop("count", "integer", RtsI18n.zhEn("新数量", "New count"))),
                "entryId", "count"));
        tools.add(fnTool("autobuild_tree_queue_clear",
                RtsI18n.zhEn("清空生产队列。", "Clear the production queue."),
                paramsObj()));

        tools.add(fnTool("stop_all",
                RtsI18n.zhEn("立即停止当前所有自动合成、投影建造、拆除、农田与寻路任务。",
                        "Immediately stop all active crafting, projection building, demolition, farm, and pathfinding tasks."),
                paramsObj()));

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
            req.add("tools", buildOpenAiToolsJson());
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
