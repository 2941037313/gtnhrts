package com.rtsforeman.legacy;

import net.minecraftforge.common.config.ConfigCategory;
import net.minecraftforge.common.config.Configuration;

import java.io.File;
import java.util.ArrayList;

public final class RtsConfig {
    public static int stationScanRadius = 96;
    public static int storageScanRadius = 96;
    public static int storageScanVerticalRadius = 0; // 0 = 使用球形半径 storageScanRadius
    public static boolean useLpRequestTable = false;
    public static String defaultStorageFilterMode = "BLACKLIST";
    public static int clickCooldownTicks = 1;
    public static int machineWaitTimeoutTicks = 2400; // 120 秒
    public static int machineStallTimeoutTicks = 400; // 20 秒内产物无变化
    public static int pathPrimaryTimeoutMs = 1500;
    public static int pathFailureTimeoutMs = 4000;
    public static boolean autoTakeoff = false;
    /** 允许自动化任务转动玩家镜头。关闭时仍可按目标方向行走和交互。 */
    public static boolean automationCamera = false;
    public static boolean showAccessOverlay = true;
    public static boolean avoidBusyMachines = true;
    public static boolean recycleFluidCells = true;
    public static boolean preferFluidRemainders = true;
    public static boolean refillPartialCells = true;
    public static boolean returnFluidToTanks = true;
    public static boolean recoverStoredCells = true;
    public static boolean returnFluidAfterOrder = true;
    public static boolean useEmptyFluidTanks = false;
    public static boolean disposeFluidByproducts = false;
    public static boolean craftFluidCells = true;
    public static boolean useBulkFluidCarriers = true;
    public static int fluidCellReserve = 16;
    public static String[] disposableFluidNames = new String[0];

    public static boolean canVoidByproduct(String name) {
        if (!recycleFluidCells || !disposeFluidByproducts || name == null) return false;
        for (String allowed : disposableFluidNames) {
            if (name.equalsIgnoreCase(allowed.trim())) return true;
        }
        return false;
    }
    public static boolean allowPathBreakBlocks = false;
    public static boolean allowPathPlaceBlocks = false;
    public static boolean allowSprint = true;
    public static boolean continueMiningWhenFull = false;
    public static boolean freeLook = false;
    public static boolean showHud = true;
    public static boolean puzzleHints = true;
    public static boolean renderPath = true;
    public static int toolMinDurability = 5;
    public static boolean autoSaveManualTreePatternOnStart = false;
    public static boolean useAe2DirectPickBlock = true;
    public static boolean useStructureLibAutoBuild = true;
    /** S6：创造模式免材料建造（只在玩家确实是创造模式时生效；默认开启，仅创造内有效）。 */
    public static boolean creativeFreeBuild = true;
    public static boolean avoidAoEToolsForDemolition = true;
    public static int demolitionPostBreakCooldownTicks = 2;
    // 自动合成 · 仿真求解（主动按钮触发；不影响普通规划/历史路线）
    /** 仿真最高电压等级：-1 = 自动（按当前已绑定站点推断）；0=ULV/蒸汽, 1=LV, 2=MV, ..., 8=UV, 9=UHV。 */
    public static int simulationMaxVoltageTier = -1;
    /** 仿真可访问维度（勾选=该维度自然资源可获取；空数组=一个都不勾；默认只主世界）。 */
    public static String[] simulationDimensions = new String[] { "Overworld" };

    // AI API 配置（兼容 OpenAI 的大模型客户端 + 本地 localhost HTTP/JSON 工具服务）
    public static boolean aiApiEnabled = true;
    public static String aiApiBaseUrl = "https://api.openai.com/v1";
    public static String aiApiKey = "";
    public static String aiModel = "gpt-4o-mini";
    public static int aiMaxToolRounds = 6;
    public static String aiSystemPromptExtra = "";
    public static boolean aiLocalServerEnabled = true;
    public static int aiLocalServerPort = 25575;
    public static String aiLocalServerToken = "";

    // TRM-UI / 液态玻璃 UI 与无缝灵动岛配置
    public static String uiThemeId = "trm-dark";
    public static String terminalFilter = "ALL";
    public static String terminalSort = "COUNT";
    public static float uiGlassBlurSigma = 0.75f;
    public static float uiGlassTintStrength = 0.12f;
    public static float uiGlassEdgeGlow = 0.90f;
    public static float uiGlassBloomStrength = 0.0f;
    public static int uiIosBlurLevel = 4;
    public static int uiIosTransparency = 76;
    public static boolean uiIosFrostOnly = false;
    public static int uiIslandStyle = 6; // 样式：0=PILL（胶囊）, 2=COMPACT（紧凑）, 6=LIQUID_GLASS（液态玻璃）, 7=BOUNCE（弹动）, 8=MUSIC_CAPSULE（音乐胶囊）
    public static boolean uiIslandRotate = true;
    public static boolean uiIslandShowFps = true;
    public static boolean uiIslandShowPing = true;
    public static boolean uiIslandShowClock = true;
    public static boolean uiShowNeiSidebars = true;
    public static boolean uiShowBuilderNeiSidebars = false;
    public static int uiCommanderWidthPercent = 66;
    public static String uiCustomPaletteJson = "";

    private static File configFile;

    private static final String NAVIGATION = "navigation";

    private RtsConfig() {}

    /** 先迁移再读取默认值。新旧配置同时存在时，以玩家已经修改过的新配置为准。 */
    static void migrateNavigation(Configuration cfg) {
        String legacy = "baritone";
        if (!cfg.hasCategory(legacy)) return;
        ConfigCategory previous = cfg.getCategory(legacy);
        for (String key : new ArrayList<>(previous.keySet())) {
            if (cfg.hasKey(NAVIGATION, key)) {
                previous.remove(key);
            } else {
                cfg.moveProperty(legacy, key, NAVIGATION);
            }
        }
        if (previous.isEmpty() && previous.getChildren().isEmpty()) cfg.removeCategory(previous);
    }

    public static void load(File configDir) {
        configFile = new File(configDir, "gtnhrts.cfg");
        Configuration cfg = new Configuration(configFile);
        try {
            cfg.load();
            migrateNavigation(cfg);
            stationScanRadius = cfg.getInt("stationScanRadius", "scanner", 96, 8, 256,
                    "Block radius around the player to scan for machines and crafting stations.");
            storageScanRadius = cfg.getInt("storageScanRadius", "scanner", 96, 4, 256,
                    "Block radius around the player to read storage chests/containers.");
            storageScanVerticalRadius = cfg.getInt("storageScanVerticalRadius", "scanner", 0, 0, 128,
                    "Optional vertical Y radius for storage scanning (0 = spherical using storageScanRadius).");
            useLpRequestTable = cfg.getBoolean("useLpRequestTable", "scanner", false,
                    "Use a reachable LogisticsPipes request table on a fully loaded, trusted drawer network. "
                    + "Unsupported connections fall back to normal fetch. LP chooses the supplier.");
            defaultStorageFilterMode = cfg.getString("defaultStorageFilterMode", "scanner", "BLACKLIST",
                    "Default storage filter mode: BLACKLIST, WHITELIST, or HYBRID.");
            clickCooldownTicks = cfg.getInt("clickCooldownTicks", "execution", 1, 0, 10,
                    "Minimum ticks between GUI windowClick packets (1 = fast, 1 click/tick).");
            machineWaitTimeoutTicks = cfg.getInt("machineWaitTimeoutTicks", "execution", 2400, 200, 24000,
                    "Maximum ticks to wait for a single machine processing batch.");
            machineStallTimeoutTicks = cfg.getInt("machineStallTimeoutTicks", "execution", 400, 60, 6000,
                    "Ticks without progress/output before declaring a machine stalled.");
            useAe2DirectPickBlock = cfg.getBoolean("useAe2DirectPickBlock", "execution", true,
                    "Use AE2 official PacketPickBlock with a linked Wireless Terminal to pull RTS projection blocks directly without opening terminal GUIs.");
            useStructureLibAutoBuild = cfg.getBoolean("useStructureLibAutoBuild", "execution", true,
                    "After placing a GT multiblock controller via RTS projection, automatically Shift+Right-Click with StructureLib Hologram Projector + AE2 Wireless Terminal.");
            creativeFreeBuild = cfg.getBoolean("creativeFreeBuild", "execution", true,
                    "Creative-only free build: when the local player is in creative mode, RTS projection placement and flatten/roof orders skip fetching/crafting/tool requirements and place blocks without consuming items (temporary prototype in the selected hotbar slot, restored immediately; creative slot sync packet). Never active outside creative mode.");
            avoidAoEToolsForDemolition = cfg.getBoolean("avoidAoEToolsForDemolition", "execution", true,
                    "Reject 3x3/AoE mining tools (Hammer, Excavator, 3x3 Drill, etc.) during surgical RTS block demolition.");
            demolitionPostBreakCooldownTicks = cfg.getInt("demolitionPostBreakCooldownTicks", "execution", 2, 0, 10,
                    "Safety cooldown ticks after breaking a block so ultra-fast tools never break through into adjacent blocks.");
            pathPrimaryTimeoutMs = cfg.getInt("pathPrimaryTimeoutMs", NAVIGATION, 1500, 200, 10000,
                    "Primary A* search timeout in milliseconds.");
            pathFailureTimeoutMs = cfg.getInt("pathFailureTimeoutMs", NAVIGATION, 4000, 500, 20000,
                    "Failure A* search timeout in milliseconds.");
            showAccessOverlay = cfg.getBoolean("showAccessOverlay", "ui", true, "Show saved access and protection outlines.");
            avoidBusyMachines = cfg.getBoolean("avoidBusyMachines", "automation", true, "Leave occupied machines alone.");
            recycleFluidCells = cfg.getBoolean("recycleFluidCells", "fluids", true, "Recycle universal cells.");
            preferFluidRemainders = cfg.getBoolean("preferFluidRemainders", "fluids", true, "Use partial cells first.");
            refillPartialCells = cfg.getBoolean("refillPartialCells", "fluids", true, "Top up matching containers.");
            returnFluidToTanks = cfg.getBoolean("returnFluidToTanks", "fluids", true, "Return fluids to matching tanks.");
            recoverStoredCells = cfg.getBoolean("recoverStoredCells", "fluids", true, "Reclaim stored cells without loss.");
            returnFluidAfterOrder = cfg.getBoolean("returnFluidAfterOrder", "fluids", true, "Return leftover fluids after orders.");
            useEmptyFluidTanks = cfg.getBoolean("useEmptyFluidTanks", "fluids", false, "Allow unassigned empty tanks.");
            disposeFluidByproducts = cfg.getBoolean("disposeFluidByproducts", "fluids", false, "Void listed byproducts only.");
            craftFluidCells = cfg.getBoolean("craftFluidCells", "fluids", true, "Craft missing cells.");
            useBulkFluidCarriers = cfg.getBoolean("useBulkFluidCarriers", "fluids", true, "Use portable tanks and large cells.");
            fluidCellReserve = cfg.getInt("fluidCellReserve", "fluids", 16, 1, 64, "Target empty cell reserve.");
            disposableFluidNames = cfg.getStringList("disposableFluidNames", "fluids", new String[0],
                    "Exact fluid registry names allowed in the trash. Empty disables disposal. Never applies to storage.");
            automationCamera = cfg.getBoolean("automationCamera", "ui", false,
                    "Allow automation to turn the player camera. Disabled keeps manual mouse look.");
            autoTakeoff = cfg.getBoolean("autoTakeoff", NAVIGATION, false, "Take off automatically when navigating with usable flight equipment or flight permission.");
            allowPathBreakBlocks = cfg.getBoolean("allowPathBreakBlocks", NAVIGATION, false,
                    "Whether base-navigation pathing may break blocks (disabled by default to protect base builds).");
            allowPathPlaceBlocks = cfg.getBoolean("allowPathPlaceBlocks", NAVIGATION, false,
                    "Whether base-navigation pathing may place scaffold blocks.");
            continueMiningWhenFull = cfg.getBoolean("continueMiningWhenFull", "mining", false,
                    "Keep mining when the inventory is full and leave items without space on the ground.");
            allowSprint = cfg.getBoolean("allowSprint", NAVIGATION, true,
                    "Whether navigation may sprint while walking between stations.");
            freeLook = cfg.getBoolean("freeLook", NAVIGATION, false,
                    "Whether navigation rotates silently (server-side) while walking.");
            puzzleHints = cfg.getBoolean("puzzleHints", "ui", true, "Show LootGames board hints.");
            showHud = cfg.getBoolean("showHud", "ui", true,
                    "Show the live production & task HUD overlay.");
            renderPath = cfg.getBoolean("renderPath", "ui", true,
                    "Render the active navigation path and target station outline in world.");
            toolMinDurability = cfg.getInt("toolMinDurability", "crafting", 5, 0, 100,
                    "Minimum remaining durability required for GT crafting tools.");
            autoSaveManualTreePatternOnStart = cfg.getBoolean("autoSaveManualTreePatternOnStart", "crafting", false,
                    "Automatically save the root product as a pattern when starting a manually configured recipe tree.");
            loadSimulationSettings(cfg);
            aiApiEnabled = cfg.getBoolean("aiApiEnabled", "ai", true,
                    "Enable the built-in OpenAI-compatible AI agent client (driven via UI API / local HTTP API).");
            aiApiBaseUrl = cfg.getString("aiApiBaseUrl", "ai", "https://api.openai.com/v1",
                    "OpenAI-compatible API base URL (e.g. https://api.openai.com/v1, https://api.deepseek.com/v1, http://127.0.0.1:11434/v1).");
            aiApiKey = cfg.getString("aiApiKey", "ai", "",
                    "API key for the OpenAI-compatible LLM endpoint (falls back to GTNHRTS_AI_API_KEY / OPENAI_API_KEY env vars if blank).");
            aiModel = cfg.getString("aiModel", "ai", "gpt-4o-mini",
                    "Model name sent to /chat/completions (e.g. gpt-4o-mini, deepseek-chat, qwen-plus, gemini-2.5-flash).");
            aiMaxToolRounds = cfg.getInt("aiMaxToolRounds", "ai", 6, 1, 16,
                    "Maximum consecutive tool-calling rounds per AI prompt.");
            aiSystemPromptExtra = cfg.getString("aiSystemPromptExtra", "ai", "",
                    "Optional extra instructions appended to the AI assistant's system prompt.");
            aiLocalServerEnabled = cfg.getBoolean("aiLocalServerEnabled", "ai", true,
                    "Expose a localhost-only (127.0.0.1) HTTP+JSON AI tool server so external AI agents/MCP bridges can control GTNH-RTS.");
            aiLocalServerPort = cfg.getInt("aiLocalServerPort", "ai", 25575, 1024, 65535,
                    "Localhost TCP port for the GTNH-RTS AI HTTP+JSON API server (127.0.0.1 only).");
            aiLocalServerToken = cfg.getString("aiLocalServerToken", "ai", "",
                    "Optional Bearer token for the localhost AI HTTP API server (blank = no auth required on localhost).");

            terminalFilter = cfg.getString("terminalFilter", "ui", "ALL", "Last terminal filter");
            terminalSort = cfg.getString("terminalSort", "ui", "COUNT", "Last terminal sort order");
            uiThemeId = cfg.getString("uiThemeId", "ui", "trm-dark",
                    "Active TRM-UI / MuoniumPlayer theme ID.");
            uiGlassBlurSigma = cfg.getFloat("uiGlassBlurSigma", "ui", 0.75f, 0.0f, 12.0f,
                    "MuoniumPlayer GlassLiquidSurface blur sigma.");
            uiGlassTintStrength = cfg.getFloat("uiGlassTintStrength", "ui", 0.12f, 0.0f, 1.0f,
                    "MuoniumPlayer GlassLook two-tier wash tint strength.");
            uiGlassEdgeGlow = cfg.getFloat("uiGlassEdgeGlow", "ui", 0.90f, 0.0f, 1.5f,
                    "MuoniumPlayer GlassRefraction edge glow strength.");
            uiGlassBloomStrength = cfg.getFloat("uiGlassBloomStrength", "ui", 0.36f, 0.0f, 1.0f,
                    "MuoniumPlayer BLOOM_SKSL highlight bloom strength.");
            uiIosBlurLevel = cfg.getInt("uiIosBlurLevel", "ui", 4, 0, 10,
                    "iOSMusic glass.fsh blur level (0..10).");
            uiIosTransparency = cfg.getInt("uiIosTransparency", "ui", 76, 15, 94,
                    "iOSMusic glass transparency percentage (15..94).");
            uiIosFrostOnly = cfg.getBoolean("uiIosFrostOnly", "ui", false,
                    "iOSMusic frost-only mode (disables 14px RGB dispersion rim).");
            uiIslandStyle = cfg.getInt("uiIslandStyle", "ui", 6, 0, 8,
                    "Dynamic Island style ID (0=PILL, 2=COMPACT, 6=LIQUID_GLASS, 7=BOUNCE, 8=MUSIC_CAPSULE).");
            uiIslandRotate = cfg.getBoolean("uiIslandRotate", "ui", true,
                    "Auto-rotate Dynamic Island pages (FPS/Ping/Clock <-> Now Playing <-> GTNH-RTS Queue).");
            uiIslandShowFps = cfg.getBoolean("uiIslandShowFps", "ui", true,
                    "Show FPS chip on Dynamic Island status page.");
            uiIslandShowPing = cfg.getBoolean("uiIslandShowPing", "ui", true,
                    "Show Ping chip on Dynamic Island status page.");
            uiIslandShowClock = cfg.getBoolean("uiIslandShowClock", "ui", true,
                    "Show real-time clock chip on Dynamic Island status page.");
            uiShowNeiSidebars = cfg.getBoolean("uiShowNeiSidebars", "ui", true,
                    "Show GTNH 2.9.0 NEI left bookmarks, right item grid, and bottom search bar alongside LiquidCommanderScreen.");
            uiShowBuilderNeiSidebars = cfg.getBoolean("uiShowBuilderNeiSidebars", "ui", false,
                    "Show GTNH 2.9.0 NEI sidebars in 3D top-down BuilderScreen (default off; toggleable via the NEI button).");
            uiCommanderWidthPercent = cfg.getInt("uiCommanderWidthPercent", "ui", 66, 44, 86,
                    "Preferred width percentage (44..86) of LiquidCommanderScreen when docked between native NEI sidebars.");
            uiCustomPaletteJson = cfg.getString("uiCustomPaletteJson", "ui", "",
                    "Serialized per-theme 10-slot HSB custom palette overrides.");
        } finally {
            if (cfg.hasChanged()) {
                cfg.save();
            }
        }
    }

    /** 持久化通过 UI API 动态修改的运行时配置。 */
    public static void save() {
        if (configFile == null) return;
        try {
            Configuration cfg = new Configuration(configFile);
            cfg.load();
            migrateNavigation(cfg);
            cfg.get("scanner", "stationScanRadius", 96).set(Math.max(8, Math.min(256, stationScanRadius)));
            cfg.get("scanner", "storageScanRadius", 96).set(Math.max(4, Math.min(256, storageScanRadius)));
            cfg.get("scanner", "storageScanVerticalRadius", 0).set(Math.max(0, Math.min(128, storageScanVerticalRadius)));
            cfg.get("scanner", "useLpRequestTable", false).set(useLpRequestTable);
            cfg.get("scanner", "defaultStorageFilterMode", "BLACKLIST").set(
                    defaultStorageFilterMode != null ? defaultStorageFilterMode : "BLACKLIST");
            cfg.get("execution", "clickCooldownTicks", 1).set(Math.max(0, Math.min(10, clickCooldownTicks)));
            cfg.get("execution", "machineWaitTimeoutTicks", 2400).set(Math.max(200, Math.min(24000, machineWaitTimeoutTicks)));
            cfg.get("execution", "machineStallTimeoutTicks", 400).set(Math.max(60, Math.min(6000, machineStallTimeoutTicks)));
            cfg.get("execution", "useAe2DirectPickBlock", true).set(useAe2DirectPickBlock);
            cfg.get("execution", "useStructureLibAutoBuild", true).set(useStructureLibAutoBuild);
            cfg.get("execution", "creativeFreeBuild", true).set(creativeFreeBuild);
            cfg.get("execution", "avoidAoEToolsForDemolition", true).set(avoidAoEToolsForDemolition);
            cfg.get("execution", "demolitionPostBreakCooldownTicks", 2).set(
                    Math.max(0, Math.min(10, demolitionPostBreakCooldownTicks)));
            cfg.get("ui", "showAccessOverlay", true).set(showAccessOverlay);
            cfg.get("automation", "avoidBusyMachines", true).set(avoidBusyMachines);
            cfg.get("fluids", "recycleFluidCells", true).set(recycleFluidCells);
            cfg.get("fluids", "preferFluidRemainders", true).set(preferFluidRemainders);
            cfg.get("fluids", "refillPartialCells", true).set(refillPartialCells);
            cfg.get("fluids", "returnFluidToTanks", true).set(returnFluidToTanks);
            cfg.get("fluids", "recoverStoredCells", true).set(recoverStoredCells);
            cfg.get("fluids", "returnFluidAfterOrder", true).set(returnFluidAfterOrder);
            cfg.get("fluids", "useEmptyFluidTanks", false).set(useEmptyFluidTanks);
            cfg.get("fluids", "disposeFluidByproducts", false).set(disposeFluidByproducts);
            cfg.get("fluids", "craftFluidCells", true).set(craftFluidCells);
            cfg.get("fluids", "useBulkFluidCarriers", true).set(useBulkFluidCarriers);
            cfg.get("fluids", "fluidCellReserve", 16).set(fluidCellReserve);
            cfg.get("ui", "automationCamera", false).set(automationCamera);
            cfg.get(NAVIGATION, "autoTakeoff", false).set(autoTakeoff);
            cfg.get(NAVIGATION, "allowPathBreakBlocks", false).set(allowPathBreakBlocks);
            cfg.get(NAVIGATION, "allowPathPlaceBlocks", false).set(allowPathPlaceBlocks);
            cfg.get(NAVIGATION, "allowSprint", true).set(allowSprint);
            cfg.get("mining", "continueMiningWhenFull", false).set(continueMiningWhenFull);
            cfg.get(NAVIGATION, "freeLook", false).set(freeLook);
            cfg.get("ui", "showHud", true).set(showHud);
            cfg.get("ui", "puzzleHints", true).set(puzzleHints);
            cfg.get("ui", "renderPath", true).set(renderPath);
            cfg.get("crafting", "toolMinDurability", 5).set(Math.max(0, Math.min(100, toolMinDurability)));
            cfg.get("crafting", "autoSaveManualTreePatternOnStart", false).set(autoSaveManualTreePatternOnStart);
            saveSimulationSettings(cfg);
            cfg.get("ai", "aiApiEnabled", true).set(aiApiEnabled);
            cfg.get("ai", "aiApiBaseUrl", "https://api.openai.com/v1").set(
                    aiApiBaseUrl != null ? aiApiBaseUrl : "https://api.openai.com/v1");
            cfg.get("ai", "aiApiKey", "").set(aiApiKey != null ? aiApiKey : "");
            cfg.get("ai", "aiModel", "gpt-4o-mini").set(aiModel != null ? aiModel : "gpt-4o-mini");
            cfg.get("ai", "aiMaxToolRounds", 6).set(Math.max(1, Math.min(16, aiMaxToolRounds)));
            cfg.get("ai", "aiSystemPromptExtra", "").set(aiSystemPromptExtra != null ? aiSystemPromptExtra : "");
            cfg.get("ai", "aiLocalServerEnabled", true).set(aiLocalServerEnabled);
            cfg.get("ai", "aiLocalServerPort", 25575).set(Math.max(1024, Math.min(65535, aiLocalServerPort)));
            cfg.get("ai", "aiLocalServerToken", "").set(aiLocalServerToken != null ? aiLocalServerToken : "");
            cfg.get("ui", "uiThemeId", "trm-dark").set(uiThemeId != null ? uiThemeId : "trm-dark");
            cfg.get("ui", "terminalFilter", "ALL").set(terminalFilter);
            cfg.get("ui", "terminalSort", "COUNT").set(terminalSort);
            cfg.get("ui", "uiGlassBlurSigma", 0.75f).set(Math.max(0.0f, Math.min(12.0f, uiGlassBlurSigma)));
            cfg.get("ui", "uiGlassTintStrength", 0.12f).set(Math.max(0.0f, Math.min(1.0f, uiGlassTintStrength)));
            cfg.get("ui", "uiGlassEdgeGlow", 0.90f).set(Math.max(0.0f, Math.min(1.5f, uiGlassEdgeGlow)));
            cfg.get("ui", "uiGlassBloomStrength", 0.36f).set(Math.max(0.0f, Math.min(1.0f, uiGlassBloomStrength)));
            cfg.get("ui", "uiIosBlurLevel", 4).set(Math.max(0, Math.min(10, uiIosBlurLevel)));
            cfg.get("ui", "uiIosTransparency", 76).set(Math.max(15, Math.min(94, uiIosTransparency)));
            cfg.get("ui", "uiIosFrostOnly", false).set(uiIosFrostOnly);
            cfg.get("ui", "uiIslandStyle", 6).set(uiIslandStyle);
            cfg.get("ui", "uiIslandRotate", true).set(uiIslandRotate);
            cfg.get("ui", "uiIslandShowFps", true).set(uiIslandShowFps);
            cfg.get("ui", "uiIslandShowPing", true).set(uiIslandShowPing);
            cfg.get("ui", "uiIslandShowClock", true).set(uiIslandShowClock);
            cfg.get("ui", "uiShowNeiSidebars", true).set(uiShowNeiSidebars);
            cfg.get("ui", "uiShowBuilderNeiSidebars", false).set(uiShowBuilderNeiSidebars);
            cfg.get("ui", "uiCommanderWidthPercent", 66).set(Math.max(44, Math.min(86, uiCommanderWidthPercent)));
            cfg.get("ui", "uiCustomPaletteJson", "").set(uiCustomPaletteJson != null ? uiCustomPaletteJson : "");
            cfg.save();
        } catch (Throwable ignored) {}
    }

    public static void setStorageScanRadius(int radius) {
        storageScanRadius = Math.max(4, Math.min(256, radius));
        save();
    }

    public static void setStorageScanVerticalRadius(int verticalRadius) {
        storageScanVerticalRadius = Math.max(0, Math.min(128, verticalRadius));
        save();
    }

    /** 规范化仿真维度列表：去 null/空白、按原名去重（忽略大小写与空白差异）；null 视为默认仅主世界。 */
    public static String[] normalizeSimulationDimensions(String[] dimensions) {
        if (dimensions == null) return new String[] { "Overworld" };
        ArrayList<String> out = new ArrayList<>();
        ArrayList<String> seen = new ArrayList<>();
        for (String raw : dimensions) {
            if (raw == null) continue;
            String name = raw.trim();
            if (name.isEmpty()) continue;
            String norm = name.toLowerCase(java.util.Locale.ROOT).replaceAll("[\\s_-]+", "");
            if (seen.contains(norm)) continue;
            seen.add(norm);
            out.add(name);
        }
        return out.toArray(new String[0]);
    }

    /** 从给定 Configuration 读取仿真设置（load / 无头测试共用）。 */
    static void loadSimulationSettings(Configuration cfg) {
        simulationMaxVoltageTier = cfg.getInt("simulationMaxVoltageTier", "crafting", -1, -1, 9,
                "Feasibility simulation max voltage tier (-1 = auto from bound stations; 0 = ULV/steam, 1 = LV ... 8 = UV, 9 = UHV).");
        simulationDimensions = cfg.getStringList("simulationDimensions", "crafting", new String[] { "Overworld" },
                "Dimensions whose natural resources count as gatherable during feasibility simulation (default: Overworld only).");
    }

    /** 把仿真设置写回给定 Configuration（save / 无头测试共用）。 */
    static void saveSimulationSettings(Configuration cfg) {
        cfg.get("crafting", "simulationMaxVoltageTier", -1).set(
                Math.max(-1, Math.min(9, simulationMaxVoltageTier)));
        cfg.get("crafting", "simulationDimensions", new String[] { "Overworld" })
                .set(normalizeSimulationDimensions(simulationDimensions));
    }
}
