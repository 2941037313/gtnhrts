package com.gtnhrts.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java (zero Minecraft runtime dependency) OpenAI Function Calling tool schemas,
 * chat payload builders, response parsers, and fuzzy Chinese/English GTNH item search scoring.
 */
public final class AiToolSchema {

    private static final Pattern FALLBACK_JSON_BLOCK =
            Pattern.compile("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```", Pattern.CASE_INSENSITIVE);
    private static volatile int cachedToolCount = -1;

    private AiToolSchema() {}

    /** Fast cached count of exposed OpenAI tools (eliminates rebuilding 26 Gson trees per HUD frame). */
    public static int getExposedToolCount() {
        int c = cachedToolCount;
        if (c >= 0) return c;
        c = buildOpenAiToolsJson().size();
        cachedToolCount = c;
        return c;
    }

    /** Parsed single tool call emitted by an LLM. */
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

    /** Parsed assistant turn from an OpenAI-compatible {@code /chat/completions} response. */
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
        return sb.toString();
    }

    /** Builds the full OpenAI-compatible {@code tools} JSON array exposing all 15 GTNH-RTS tools. */
    public static JsonArray buildOpenAiToolsJson() {
        JsonArray tools = new JsonArray();

        tools.add(fnTool("get_status",
                "获取当前玩家坐标、维度、正在执行的自动任务（合成/投影/拆除/农田/养蜂）、AE2无线终端状态、箱子读取范围与过滤模式。",
                paramsObj()));

        tools.add(fnTool("search_items",
                "按中文名、英文名或注册ID模糊搜索 GTNH 可合成物品与库存物品（如“砖高炉”“耐火砖块”“铁板”），返回精确的 registryId、meta、库存数量和是否可合成。",
                paramsObj(
                        prop("query", "string", "物品名称或关键词，如 '砖高炉'、'铁板'、'gt.blockmachines'"),
                        prop("limit", "integer", "最多返回条数，默认 12，最大 30")
                ), "query"));

        tools.add(fnTool("get_stock",
                "查询当前玩家背包、AE2无线终端及可读箱子中的物品库存（自动遵守箱子读取半径与黑/白/混合名单配置）。",
                paramsObj(
                        prop("query", "string", "可选筛选关键词，留空返回库存最多的前 N 项"),
                        prop("limit", "integer", "最多返回条数，默认 20")
                )));

        tools.add(fnTool("scan_stations",
                "扫描玩家周围已加载区块内的机器、工作台、箱子、抽屉与 AE2 终端，刷新站点列表。",
                paramsObj()));

        tools.add(fnTool("index_storages",
                "让玩家自动走过去索引尚未缓存的附近箱子，并可选刷新 AE2 无线终端缓存。",
                paramsObj(
                        prop("refreshWireless", "boolean", "是否同时刷新 AE2 无线终端库存缓存，默认 true")
                )));

        tools.add(fnTool("plan_craft",
                "预览多阶段自动合成规划（不实际启动执行），检查是否材料/机器充足，以及会用到哪些步骤或缺少什么原料。",
                paramsObj(
                        prop("query", "string", "物品中文名或关键词（如 '砖高炉'），与 registryId 二选一"),
                        prop("registryId", "string", "精确注册ID，如 'gregtech:gt.blockmachines'"),
                        prop("meta", "integer", "物品 metadata/损伤值，默认 0"),
                        prop("count", "integer", "目标合成数量，默认 1")
                )));

        tools.add(fnTool("start_craft",
                "启动合法的 GTNH-RTS 多阶段自动合成任务！可直接传 query（如 '砖高炉'）或精确 registryId+meta，模组将自动寻路取料、操作工作台/GT机器完成合成。",
                paramsObj(
                        prop("query", "string", "物品中文名或关键词（如 '砖高炉'），与 registryId 二选一"),
                        prop("registryId", "string", "精确注册ID，如 'gregtech:gt.blockmachines'"),
                        prop("meta", "integer", "物品 metadata/损伤值，默认 0"),
                        prop("count", "integer", "目标合成数量，默认 1")
                )));

        tools.add(fnTool("fetch_item",
                "从附近可读箱子/抽屉或 AE2 无线终端中取出指定数量的物品到玩家背包。",
                paramsObj(
                        prop("query", "string", "物品中文名或关键词，与 registryId 二选一"),
                        prop("registryId", "string", "精确注册ID"),
                        prop("meta", "integer", "物品 meta，默认 0"),
                        prop("count", "integer", "取出数量，默认 1")
                )));

        tools.add(fnTool("deposit_surplus",
                "将背包中多余物品整理存入有空位的普通箱子或 AE2 无线终端，保留核心工具与终端。",
                paramsObj(
                        prop("targetFreeSlots", "integer", "希望腾出的背包空位数（4..34），默认 16")
                )));

        tools.add(fnTool("place_projection",
                "在指定世界坐标放置一个客户端 RTS 幽灵投影方块并自动建造（有 AE2 无线终端时自动零 GUI 直拉放置；若为 GT 多方块控制器还可自动调用全息投影仪从 AE2 建完整个多方块）。",
                paramsObj(
                        prop("x", "integer", "目标 X 坐标"),
                        prop("y", "integer", "目标 Y 坐标"),
                        prop("z", "integer", "目标 Z 坐标"),
                        prop("query", "string", "方块名称（如 '砖高炉'、'铁块'），与 registryId 二选一"),
                        prop("registryId", "string", "精确注册ID"),
                        prop("meta", "integer", "方块 meta，默认 0"),
                        prop("facing", "string", "机器朝向：NORTH / SOUTH / EAST / WEST，默认 NORTH")
                ), "x", "y", "z"));

        tools.add(fnTool("structurelib_autobuild",
                "对已放置在世界中的 GT 多方块控制器自动调用 GTNH 全息投影仪 + AE2 无线终端完成整个多方块自动建造。",
                paramsObj(
                        prop("x", "integer", "控制器 X 坐标"),
                        prop("y", "integer", "控制器 Y 坐标"),
                        prop("z", "integer", "控制器 Z 坐标"),
                        prop("maxClicks", "integer", "最多自动 Shift+右键轮数，默认 40")
                ), "x", "y", "z"));

        tools.add(fnTool("demolish_blocks",
                "将单个方块或 3D 区域加入安全拆除队列（自动用 GTNH WailaHarvestability 匹配 1x1 正确工具和等级、防超高速工具误拆周围方块、自上而下拆除）。",
                paramsObj(
                        prop("x1", "integer", "起点 X"),
                        prop("y1", "integer", "起点 Y"),
                        prop("z1", "integer", "起点 Z"),
                        prop("x2", "integer", "可选终点 X（省略则只拆单个方块）"),
                        prop("y2", "integer", "可选终点 Y"),
                        prop("z2", "integer", "可选终点 Z")
                ), "x1", "y1", "z1"));

        tools.add(fnTool("configure_storage",
                "动态调整可读箱子范围与过滤模式（BLACKLIST 黑名单 / WHITELIST 白名单 / HYBRID 混合模式），支持增删单个箱子坐标或3D区域，立即生效并持久化。",
                paramsObj(
                        prop("mode", "string", "可选模式：BLACKLIST / WHITELIST / HYBRID"),
                        prop("radius", "integer", "可选水平/球形读取半径（4..256）"),
                        prop("verticalRadius", "integer", "可选垂直高度半径（0=球形，4..128=圆柱限高）"),
                        prop("whitelistRespectsRange", "boolean", "可选：白名单是否受范围限制"),
                        prop("hybridIncludeInRange", "boolean", "可选：混合模式策略（false=白名单大区+黑名单抠洞，true=范围内非黑名单+范围外白名单）"),
                        prop("allowAe2InWhitelist", "boolean", "可选：白名单模式下是否允许 AE2 无线终端"),
                        prop("addWhitelistPos", "string", "可选：加入白名单的单个箱子坐标 'x,y,z'"),
                        prop("addBlacklistPos", "string", "可选：加入黑名单的单个箱子坐标 'x,y,z'"),
                        prop("addWhitelistRegion", "string", "可选：加入白名单的3D区域 'x1,y1,z1,x2,y2,z2'"),
                        prop("addBlacklistRegion", "string", "可选：加入黑名单的3D区域 'x1,y1,z1,x2,y2,z2'"),
                        prop("clearWhitelist", "boolean", "可选：是否清空白名单"),
                        prop("clearBlacklist", "boolean", "可选：是否清空存储黑名单")
                )));

        tools.add(fnTool("manage_passive_blacklist",
                "管理被动产线保护黑名单（防止自动化误碰专用产线机器/仓室/箱子）。",
                paramsObj(
                        prop("action", "string", "操作：list / add_block / remove_block / add_region / clear_regions"),
                        prop("x", "integer", "单格坐标 X（或区域起点 X1）"),
                        prop("y", "integer", "单格坐标 Y（或区域起点 Y1）"),
                        prop("z", "integer", "单格坐标 Z（或区域起点 Z1）"),
                        prop("x2", "integer", "区域终点 X2（仅 add_region）"),
                        prop("y2", "integer", "区域终点 Y2（仅 add_region）"),
                        prop("z2", "integer", "区域终点 Z2（仅 add_region）"),
                        prop("label", "string", "可选区域名称")
                ), "action"));

        tools.add(fnTool("resume_interrupted_job",
                "恢复上次中断的自动合成任务（自动先收割运行中机器的产物，重新盘点库存并续作剩余缺口）。",
                paramsObj()));

        tools.add(fnTool("cleanup_machine",
                "清理指定坐标机器内的残留物品与流体（保留编程电路）。",
                paramsObj(
                        prop("x", "integer", "机器 X 坐标"),
                        prop("y", "integer", "机器 Y 坐标"),
                        prop("z", "integer", "机器 Z 坐标")
                ), "x", "y", "z"));

        tools.add(fnTool("crops_preview_mutation",
                "预览 CropsNH 作物多步杂交/突变培育路径、所需亲本、双层土壤/下方方块(y-1/y-2)定向狙击方案。",
                paramsObj(
                        prop("targetCrop", "string", "目标作物 ID 或名称，如 'ferrofern'、'malaxia'、'stickreed'、'ferru'"),
                        prop("zoneId", "string", "可选已保存农田区 ID")
                ), "targetCrop"));

        tools.add(fnTool("crops_control",
                "控制 CropsNH 自动农田建设、确定杂交、杂交池双层定向突变培育与自动提属性（Gr/Ga/Re）。",
                paramsObj(
                        prop("action", "string", "操作：status / stop / list_zones / start_mutate / start_stat / start_zone_mutate / start_zone_stat"),
                        prop("targetCrop", "string", "目标作物 ID 或名称（如 'ferrofern'、'malaxia'）"),
                        prop("zoneId", "string", "农田区 ID（用于 start_zone_mutate / start_zone_stat，留空自动生成）"),
                        prop("x1", "integer", "划定农田区起点 X1（>=3x3）"),
                        prop("z1", "integer", "划定农田区起点 Z1"),
                        prop("x2", "integer", "划定农田区终点 X2"),
                        prop("z2", "integer", "划定农田区终点 Z2"),
                        prop("y", "integer", "作物架所在高度 Y（耕地与水在 y-1，环境块在 y-2）"),
                        prop("alsoStatLevelAfter", "boolean", "突变出目标作物后是否自动继续提属性，默认 false"),
                        prop("maxGr", "integer", "提属性目标 Growth 上限（1..23），默认 21"),
                        prop("maxGa", "integer", "提属性目标 Gain 上限（1..31），默认 31"),
                        prop("maxRe", "integer", "提属性目标 Resistance 上限（0..31），默认 0")
                ), "action"));

        tools.add(fnTool("bees_control",
                "控制林业/基因工程（Forestry/Gendustry）自动养蜂育种（自动遍历蜂箱、配对公主蜂与雄蜂并推进多代突变）。",
                paramsObj(
                        prop("action", "string", "操作：start / status / stop"),
                        prop("targetSpecies", "string", "目标蜂种名称（仅 start 时必填，如 'Imperial'、'Industrious'）")
                ), "action"));

        tools.add(fnTool("tc4_solve_research",
                "自动求解当前已打开的神秘时代4（Thaumcraft 4）研究台笔记并按安全节拍自动合成与摆放要素。",
                paramsObj()));

        tools.add(fnTool("oresim_find_veins",
                "使用当前存档种子预测附近最近的 GTNH 矿脉（支持按矿脉名/矿物名中英文筛选）。",
                paramsObj(
                        prop("query", "string", "矿脉或矿物关键词（如 'iron'、'cassiterite'、'tetrahedrite'、'铁'，留空列出最近矿脉）"),
                        prop("radiusChunks", "integer", "搜索区块半径（4..64），默认 24"),
                        prop("maxResults", "integer", "最多返回条数（1..20），默认 10")
                )));

        tools.add(fnTool("oresim_find_oil",
                "使用当前存档种子预测附近最近的 GTNH 地下原油/天然气田。",
                paramsObj(
                        prop("query", "string", "可选流体关键词（如 'oil'、'gas'），留空列出全部附近油田"),
                        prop("radiusRegions", "integer", "搜索区域半径（1..8），默认 3"),
                        prop("maxResults", "integer", "最多返回条数（1..16），默认 8")
                )));

        tools.add(fnTool("oresim_mine_vein",
                "启动或停止基于种子引导的 Baritone 自动挖矿（自动定位最近匹配矿脉并挖掘回收集矿）。",
                paramsObj(
                        prop("action", "string", "操作：start / status / stop"),
                        prop("query", "string", "要挖掘的矿脉/矿物关键词（start 时必填）"),
                        prop("radiusChunks", "integer", "搜索区块半径（4..64），默认 24")
                ), "action"));

        tools.add(fnTool("list_production_lines",
                "列出已配置的黑盒产线、被动产线与单机显式 I/O 代理产线及其启用状态。",
                paramsObj()));

        tools.add(fnTool("walk_to",
                "使用 Baritone 自动寻路安全走到指定坐标附近。",
                paramsObj(
                        prop("x", "integer", "目标 X"),
                        prop("y", "integer", "目标 Y"),
                        prop("z", "integer", "目标 Z"),
                        prop("range", "integer", "到达容差格数（0..4），默认 1")
                ), "x", "y", "z"));

        tools.add(fnTool("stop_all",
                "立即停止当前所有自动合成、投影建造、拆除、农田与寻路任务。",
                paramsObj()));

        return tools;
    }

    /** Builds an OpenAI-compatible {@code /chat/completions} request body JSON object. */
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

    /** Parses an OpenAI-compatible {@code /chat/completions} JSON response (with fallback fenced-JSON tool support). */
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

        // Fallback for small local models that emit ```json {"tool":"start_craft","arguments":{...}} ``` in content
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
     * Pure-Java fuzzy search relevance scorer supporting Chinese &amp; English display names and registry IDs.
     * Returns {@code <= 0} if the item does not match {@code query}.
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
     * Allocation-free scorer for pre-normalized catalog entries (used by {@code CraftingUiApi.searchItems}
     * to scan 50,000+ GTNH craftable outputs in ~2ms without per-entry {@code StringBuilder} GC).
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
        } else if (reg.contains(q) || regMeta.contains(q)) {
            score = 2200;
        } else if (tokens != null && tokens.length > 1) {
            boolean allMatch = true;
            for (String tok : tokens) {
                if (tok == null || tok.isEmpty()) continue;
                if (!disp.contains(tok) && !reg.contains(tok)) {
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
        // Strip Minecraft §x formatting color codes before matching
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
