package com.gtnhrts;

import com.gtnhrts.navigation.FlightSafety;
import com.gtnhrts.navigation.MovementStrategy;
import net.minecraftforge.common.config.ConfigCategory;
import net.minecraftforge.common.config.Configuration;

import java.io.File;
import java.util.ArrayList;

public final class RtsConfig {
    public static final int DEFAULT_SCAN_RADIUS = 96;
    public static int stationScanRadius = DEFAULT_SCAN_RADIUS;
    public static int storageScanRadius = DEFAULT_SCAN_RADIUS;
    public static int storageScanVerticalRadius = 0; // 0 = 使用球形半径 storageScanRadius
    public static boolean useLpRequestTable = false;
    public static String defaultStorageFilterMode = "BLACKLIST";
    public static int clickCooldownTicks = 1;
    public static int storageOpenTimeoutTicks = 40;
    public static int storageOpenRetries = 3;
    public static boolean returnBorrowedTools = true;
    public static String toolReturnList = "tools";
    public static boolean storeByproducts = true;
    public static int machineWaitTimeoutTicks = 2400; // 120 秒
    public static int machineStallTimeoutTicks = 400; // 20 秒内产物无变化
    public static int pathPrimaryTimeoutMs = 1500;
    public static int pathFailureTimeoutMs = 4000;
    public static MovementStrategy movementStrategy = MovementStrategy.SMART;
    public static FlightSafety flightSafety = FlightSafety.SAFE;
    public static boolean autoSleepAtNight = false;
    /** 允许自动化任务转动玩家镜头。关闭时仍可按目标方向行走和交互。 */
    public static boolean automationCamera = false;
    public static boolean showAccessOverlay = true;
    public static final boolean avoidBusyMachines = true;
    // 旧配置只用于收紧权限。没有显式授权时，既不占用空罐，也不销毁物资。
    public static boolean recoverStoredCells = true;
    public static boolean useEmptyFluidTanks;
    public static boolean allowPathBreakBlocks = false;
    public static boolean allowPathPlaceBlocks = false;
    public static boolean allowSprint = true;
    public static boolean continueMiningWhenFull = false;
    public static boolean freeLook = false;
    public static boolean showHud = true;
    public static boolean puzzleHints = true;
    public static boolean renderPath = true;
    public static int toolMinDurability = 5;
    public static boolean requirePatterns = true;
    public static boolean deleteStockOnlyPatterns = false;
    /** 传统启发式规则调度器标识（默认）。 */
    public static final String SCHEDULER_HEURISTIC = "HEURISTIC";
    /** 纯 Java 统一约束状态空间规划器标识。 */
    public static final String SCHEDULER_CONSTRAINT = "CONSTRAINT";
    /** 本地 OR-Tools CP-SAT 桥接调度器标识。 */
    public static final String SCHEDULER_ORTOOLS = "ORTOOLS";
    /** 默认本机 OR-Tools 求解服务地址（仅限 127.0.0.1）。 */
    public static final String DEFAULT_ORTOOLS_SERVER_URL = "http://127.0.0.1:25576/solve";
    /** 当前启用的生产调度策略（HEURISTIC / CONSTRAINT / ORTOOLS，默认保持原版启发式）。 */
    public static volatile String preferredFluidContainer = "AUTO";

    public static String normalizeFluidContainer(String value) {
        if (value == null) return "AUTO";
        String id = value.trim();
        return switch (id.toUpperCase(java.util.Locale.ROOT)) {
            case "UFC", "METAL", "TANK" -> id.toUpperCase(java.util.Locale.ROOT);
            default -> id.matches("[a-zA-Z0-9_.-]+:[a-zA-Z0-9_./-]+@[0-9]{1,5}")
                    && Integer.parseInt(id.substring(id.lastIndexOf('@') + 1)) <= 32767 ? id : "AUTO";
        };
    }

    public static String schedulingStrategy = SCHEDULER_HEURISTIC;
    /** 是否记录生产计划和执行过程，默认开启。 */
    public static boolean productionRecorderEnabled = true;
    /** 本地 OR-Tools HTTP 求解服务地址。 */
    public static String orToolsServerUrl = DEFAULT_ORTOOLS_SERVER_URL;
    public static boolean useAe2DirectPickBlock = true;
    public static boolean useStructureLibAutoBuild = true;
    public static boolean avoidAoEToolsForDemolition = true;
    public static int demolitionPostBreakCooldownTicks = 2;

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
    public static final String DEFAULT_UI_THEME_ID = "trm-clear";
    public static String uiThemeId = DEFAULT_UI_THEME_ID;
    public static String terminalFilter = "ALL";
    public static String terminalSort = "COUNT";
    public static boolean terminalStockOnly;
    public static boolean terminalReverseSort;
    public static String inventorySearchMode = "NORMAL";
    public static String inventoryLastQuery = "";
    public static String pinnedTools = "WORLD,BLUEPRINTS,ORESIM";
    public static float uiGlassBlurSigma = 0.75f;
    public static float uiGlassTintStrength = 0.12f;
    public static float uiGlassEdgeGlow = 0.90f;
    public static float uiGlassBloomStrength = 0.0f;
    public static int uiIosBlurLevel = 4;
    public static int uiIosTransparency = 76;
    public static boolean uiIosFrostOnly = false;
    public static final int ISLAND_STANDARD = 6, ISLAND_COMPACT = 2;
    public static int uiIslandStyle = ISLAND_STANDARD;
    public static int taskPanelX = -1, taskPanelY = -1;
    public static boolean uiIslandRotate = true;
    public static boolean uiIslandShowFps = true;
    public static boolean uiIslandShowPing = true;
    public static boolean uiIslandShowClock = true;
    public static boolean uiExpandedRail;
    public static volatile boolean autoReportFailures = true;
    public static boolean uiShowNeiSidebars = true;
    public static boolean uiShowBuilderNeiSidebars = false;
    public static int uiCommanderWidthPercent = 66;
    public static boolean uiLayoutLocked = false;
    public static final int DEFAULT_UI_DENSITY = 0; // Roomy
    public static int uiDensity = DEFAULT_UI_DENSITY;
    public static boolean uiUsePaletteOverrides = true;
    public static boolean uiCombinedTerminal = false;
    public static int uiTerminalSplit = 500;
    public static int uiBackpackPitch = 0;
    public static int uiQueueRows = 0;
    public static String uiCustomPaletteJson = "";

    private static File configFile;

    private static final String NAVIGATION = "navigation";
    private static final String THEME_VERSION = "uiThemeVersion";

    private RtsConfig() {}

    // The old default was written as an explicit false by Forge, even for untouched configurations.
    static boolean readPatternPolicy(Configuration cfg) {
        boolean migrated = cfg.hasKey("crafting", "patternPolicyVersion");
        boolean required = cfg.getBoolean("requirePatterns", "crafting", true,
                "Only use saved patterns or recipes explicitly selected for this order. Stock is still usable.");
        if (!migrated) writePatternPolicy(cfg, true);
        return !migrated || required;
    }

    static void writePatternPolicy(Configuration cfg, boolean required) {
        cfg.get("crafting", "requirePatterns", true).set(required);
        cfg.get("crafting", "patternPolicyVersion", 1, "Saved pattern policy format.");
    }

    static void readLegacyFluidPermissions(Configuration cfg) {
        boolean recycle = !cfg.hasKey("fluids", "recycleFluidCells")
                || cfg.get("fluids", "recycleFluidCells", true).getBoolean();
        recoverStoredCells = recycle && (!cfg.hasKey("fluids", "recoverStoredCells")
                || cfg.get("fluids", "recoverStoredCells", true).getBoolean())
                && (!cfg.hasKey("fluids", "returnFluidToTanks") || cfg.get("fluids", "returnFluidToTanks", true).getBoolean());
        useEmptyFluidTanks = recoverStoredCells && cfg.hasKey("fluids", "useEmptyFluidTanks")
                && cfg.get("fluids", "useEmptyFluidTanks", false).getBoolean();
        // 全局垃圾桶及流体名列表无法说明哪台机器允许销毁。仅保留文件内容，执行改为逐设备授权。
    }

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

    static FlightSafety readFlightSafety(Configuration cfg) {
        String saved = cfg.getString("flightSafety", NAVIGATION, FlightSafety.SAFE.name(),
                "SAFE keeps extra clearance around GT conduits. AGGRESSIVE allows narrow gaps and risks damage under lag.");
        FlightSafety mode = FlightSafety.parse(saved);
        cfg.get(NAVIGATION, "flightSafety", FlightSafety.SAFE.name()).set(mode.name());
        return mode;
    }

    static MovementStrategy readMovementStrategy(Configuration cfg) {
        MovementStrategy initial = cfg.hasKey(NAVIGATION, "autoTakeoff")
                && !cfg.get(NAVIGATION, "autoTakeoff", true).getBoolean() ? MovementStrategy.WALK : MovementStrategy.SMART;
        String saved = cfg.getString("movementStrategy", NAVIGATION, initial.name(),
                "Automatic movement: WALK, SMART or FLIGHT. No-fly zones apply to both flight modes.");
        MovementStrategy mode = MovementStrategy.parse(saved);
        cfg.get(NAVIGATION, "movementStrategy", initial.name()).set(mode.name());
        if (cfg.hasKey(NAVIGATION, "autoTakeoff")) cfg.getCategory(NAVIGATION).remove("autoTakeoff");
        return mode;
    }

    public static int normalizeIslandStyle(int style) {
        return style == ISLAND_COMPACT ? ISLAND_COMPACT : ISLAND_STANDARD;
    }

    static void readTaskPosition(Configuration cfg) {
        taskPanelX = cfg.getInt("taskPanelX", "ui", -1, -1, 10000, "Horizontal position (0-10000), -1 for automatic docking.");
        taskPanelY = cfg.getInt("taskPanelY", "ui", -1, -1, 10000, "Vertical position (0-10000), -1 for automatic docking.");
    }

    static void writeTaskPosition(Configuration cfg) {
        cfg.get("ui", "taskPanelX", -1).set(taskPanelX);
        cfg.get("ui", "taskPanelY", -1).set(taskPanelY);
    }

    static int readIslandStyle(Configuration cfg) {
        int style = normalizeIslandStyle(cfg.getInt("uiIslandStyle", "ui", ISLAND_STANDARD, 0, 8,
                "Task HUD style (6=Standard, 2=Compact)."));
        cfg.get("ui", "uiIslandStyle", ISLAND_STANDARD).set(style);
        return style;
    }

    static String readUiTheme(Configuration cfg) {
        String saved = cfg.getString("uiThemeId", "ui", DEFAULT_UI_THEME_ID,
                "Active interface style. trm-clear = Light, classic-dark = Dark, trm-dark = Dark Iron, trm-light = Pixel.");
        String id = knownTheme(saved);
        boolean firstLoad = !cfg.hasKey("ui", THEME_VERSION);
        if (firstLoad || !id.equals(saved)) writeUiTheme(cfg, id);
        return id;
    }

    static void writeUiTheme(Configuration cfg, String id) {
        cfg.get("ui", "uiThemeId", DEFAULT_UI_THEME_ID).set(knownTheme(id));
        cfg.get("ui", THEME_VERSION, 1, "Saved theme selection format.");
    }

    public static String normalizeSchedulingStrategy(String raw) {
        if (SCHEDULER_CONSTRAINT.equalsIgnoreCase(raw)) return SCHEDULER_CONSTRAINT;
        if (SCHEDULER_ORTOOLS.equalsIgnoreCase(raw)) return SCHEDULER_ORTOOLS;
        return SCHEDULER_HEURISTIC;
    }

    public static void readSchedulingAndRecorderConfig(Configuration cfg) {
        preferredFluidContainer = normalizeFluidContainer(cfg.getString("preferredFluidContainer", "execution",
                "AUTO", "AUTO, UFC, METAL, TANK or mod:item@meta. Falls back to a compatible container."));
        schedulingStrategy = normalizeSchedulingStrategy(cfg.getString("schedulingStrategy", "execution",
                SCHEDULER_HEURISTIC,
                "Active production scheduling strategy: HEURISTIC (default), CONSTRAINT (pure-Java planner), or ORTOOLS (local solver)."));
        productionRecorderEnabled = cfg.getBoolean("productionRecorderEnabled", "execution", true,
                "Record per-order production plans, decisions, machines and item transfers under logs/gtnhrts/production/. Keeps the last 20 runs. Default true.");
        String url = cfg.getString("orToolsServerUrl", "execution", DEFAULT_ORTOOLS_SERVER_URL,
                "Localhost HTTP endpoint for the optional OR-Tools CP-SAT scheduling server.");
        orToolsServerUrl = (url == null || url.trim().isEmpty()) ? DEFAULT_ORTOOLS_SERVER_URL : url.trim();
    }

    public static void writeSchedulingAndRecorderConfig(Configuration cfg) {
        cfg.get("execution", "preferredFluidContainer", "AUTO").set(normalizeFluidContainer(preferredFluidContainer));
        cfg.get("execution", "schedulingStrategy", SCHEDULER_HEURISTIC)
                .set(normalizeSchedulingStrategy(schedulingStrategy));
        cfg.get("execution", "productionRecorderEnabled", true).set(productionRecorderEnabled);
        cfg.get("execution", "orToolsServerUrl", DEFAULT_ORTOOLS_SERVER_URL)
                .set(orToolsServerUrl != null && !orToolsServerUrl.trim().isEmpty()
                        ? orToolsServerUrl.trim() : DEFAULT_ORTOOLS_SERVER_URL);
    }

    private static String knownTheme(String id) {
        return "trm-dark".equals(id) || "trm-light".equals(id) || "classic-dark".equals(id) ? id : DEFAULT_UI_THEME_ID;
    }

    public static void load(File configDir) {
        configFile = new File(configDir, "gtnhrts.cfg");
        Configuration cfg = new Configuration(configFile);
        try {
            cfg.load();
            migrateNavigation(cfg);
            stationScanRadius = cfg.getInt("stationScanRadius", "scanner", DEFAULT_SCAN_RADIUS, 8, 256,
                    "Legacy machine radius limit until a chunk range is selected in the workspace.");
            storageScanRadius = cfg.getInt("storageScanRadius", "scanner", DEFAULT_SCAN_RADIUS, 4, 256,
                    "Legacy storage radius limit until a chunk range is selected in the workspace.");
            storageScanVerticalRadius = cfg.getInt("storageScanVerticalRadius", "scanner", 0, 0, 128,
                    "Optional vertical limit for storage scanning, in blocks (0 = no extra vertical limit).");
            useLpRequestTable = cfg.getBoolean("useLpRequestTable", "scanner", false,
                    "Use a reachable LogisticsPipes request table on a fully loaded, trusted drawer network. "
                    + "Unsupported connections fall back to normal fetch. LP chooses the supplier.");
            defaultStorageFilterMode = cfg.getString("defaultStorageFilterMode", "scanner", "BLACKLIST",
                    "Default storage filter mode: BLACKLIST, WHITELIST, or HYBRID.");
            clickCooldownTicks = cfg.getInt("clickCooldownTicks", "execution", 1, 0, 10,
                    "Minimum ticks between GUI windowClick packets (1 = fast, 1 click/tick).");
            storageOpenTimeoutTicks = cfg.getInt("storageOpenTimeoutTicks", "execution", 40, 10, 200,
                    "First storage GUI wait. Each retry adds the same wait, capped at 200 ticks.");
            storageOpenRetries = cfg.getInt("storageOpenRetries", "execution", 3, 0, 5,
                    "Additional attempts for an unopened storage GUI. Does not repeat transfers.");
            returnBorrowedTools = cfg.getBoolean("returnBorrowedTools", "execution", true,
                    "Return tools actually fetched for an order to the same container on completion.");
            toolReturnList = cfg.getString("toolReturnList", "execution", "tools",
                    "Comma-separated return list: tools = reusable inputs, mod:item, mod:item@meta or ore:tag.");
            storeByproducts = cfg.getBoolean("storeByproducts", "execution", true,
                    "Store confirmed solid machine byproducts after crafting, using deposit priorities.");
            machineWaitTimeoutTicks = cfg.getInt("machineWaitTimeoutTicks", "execution", 2400, 200, 24000,
                    "Maximum ticks to wait for a single machine processing batch.");
            machineStallTimeoutTicks = cfg.getInt("machineStallTimeoutTicks", "execution", 400, 60, 6000,
                    "Ticks without progress/output before declaring a machine stalled.");
            useAe2DirectPickBlock = cfg.getBoolean("useAe2DirectPickBlock", "execution", true,
                    "Use AE2 official PacketPickBlock with a linked Wireless Terminal to pull RTS projection blocks directly without opening terminal GUIs.");
            useStructureLibAutoBuild = cfg.getBoolean("useStructureLibAutoBuild", "execution", true,
                    "After placing a GT multiblock controller via RTS projection, automatically Shift+Right-Click with StructureLib Hologram Projector + AE2 Wireless Terminal.");
            avoidAoEToolsForDemolition = cfg.getBoolean("avoidAoEToolsForDemolition", "execution", true,
                    "Reject 3x3/AoE mining tools (Hammer, Excavator, 3x3 Drill, etc.) during surgical RTS block demolition.");
            demolitionPostBreakCooldownTicks = cfg.getInt("demolitionPostBreakCooldownTicks", "execution", 2, 0, 10,
                    "Safety cooldown ticks after breaking a block so ultra-fast tools never break through into adjacent blocks.");
            pathPrimaryTimeoutMs = cfg.getInt("pathPrimaryTimeoutMs", NAVIGATION, 1500, 200, 10000,
                    "Primary A* search timeout in milliseconds.");
            pathFailureTimeoutMs = cfg.getInt("pathFailureTimeoutMs", NAVIGATION, 4000, 500, 20000,
                    "Failure A* search timeout in milliseconds.");
            showAccessOverlay = cfg.getBoolean("showAccessOverlay", "ui", true, "Show saved access and protection outlines.");
            readLegacyFluidPermissions(cfg);
            automationCamera = cfg.getBoolean("automationCamera", "ui", false,
                    "Allow automation to turn the player camera. Disabled keeps manual mouse look.");
            movementStrategy = readMovementStrategy(cfg);
            flightSafety = readFlightSafety(cfg);
            autoSleepAtNight = cfg.getBoolean("autoSleepAtNight", NAVIGATION, false, "Automatically find a nearby bed and sleep at night or during thunderstorms.");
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
            deleteStockOnlyPatterns = cfg.getBoolean("deleteStockOnlyPatterns", "crafting", false,
                    "Remember the last checkbox choice when reviewing patterns switched to stock only. Always show the list before deleting.");
            requirePatterns = readPatternPolicy(cfg);
            readSchedulingAndRecorderConfig(cfg);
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
            terminalStockOnly = cfg.getBoolean("terminalStockOnly", "ui", false, "Show stored items only");
            if ("STOCK".equalsIgnoreCase(terminalFilter)) {
                terminalFilter = "ALL";
                terminalStockOnly = true;
            }
            terminalReverseSort = cfg.getBoolean("terminalReverseSort", "ui", false, "Reverse inventory sorting");
            inventorySearchMode = cfg.getString("inventorySearchMode", "ui", "NORMAL", "Inventory search preset");
            inventoryLastQuery = cfg.getString("inventoryLastQuery", "ui", "", "Remembered search text");
            pinnedTools = cfg.getString("pinnedTools", "ui", "WORLD,BLUEPRINTS,ORESIM", "Pinned tools in display order");
            uiThemeId = readUiTheme(cfg);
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
            uiIslandStyle = readIslandStyle(cfg);
            readTaskPosition(cfg);
            uiIslandRotate = cfg.getBoolean("uiIslandRotate", "ui", true,
                    "Rotate status and queue while the task HUD is idle.");
            uiIslandShowFps = cfg.getBoolean("uiIslandShowFps", "ui", true,
                    "Show FPS chip on Dynamic Island status page.");
            uiIslandShowPing = cfg.getBoolean("uiIslandShowPing", "ui", true,
                    "Show Ping chip on Dynamic Island status page.");
            uiIslandShowClock = cfg.getBoolean("uiIslandShowClock", "ui", true,
                    "Show real-time clock chip on Dynamic Island status page.");
            uiExpandedRail = cfg.getBoolean("uiExpandedRail", "ui", false, "Show page names in the navigation sidebar.");
            autoReportFailures = cfg.getBoolean("autoReportFailures", "diagnostics", true,
                    "On automation failure, send task actions, in-game coordinates, inventory and machine slots to the mod maintainer. Production failures may include the redacted plan and scheduling history. Toggle with the footer paper plane.");
            uiShowNeiSidebars = cfg.getBoolean("uiShowNeiSidebars", "ui", true,
                    "Show GTNH 2.9.0 NEI left bookmarks, right item grid, and bottom search bar alongside LiquidCommanderScreen.");
            uiShowBuilderNeiSidebars = cfg.getBoolean("uiShowBuilderNeiSidebars", "ui", false,
                    "Show GTNH 2.9.0 NEI sidebars in 3D top-down BuilderScreen (default off; toggleable via the NEI button).");
            uiCommanderWidthPercent = cfg.getInt("uiCommanderWidthPercent", "ui", 66, 44, 86,
                    "Preferred width percentage (44..86) of LiquidCommanderScreen when docked between native NEI sidebars.");
            uiDensity = cfg.getInt("uiDensity", "ui", DEFAULT_UI_DENSITY, 0, 2,
                    "Spacing: 0 roomy, 1 standard, 2 compact.");
            uiUsePaletteOverrides = cfg.getBoolean("uiUsePaletteOverrides", "ui", true, "Use saved custom theme colors.");
            uiLayoutLocked = cfg.getBoolean("uiLayoutLocked", "ui", false, "Lock the window and terminal dividers.");
            uiCombinedTerminal = cfg.getBoolean("uiCombinedTerminal", "ui", false, "Show inventory and patterns side by side.");
            uiTerminalSplit = cfg.getInt("uiTerminalSplit", "ui", 500, 0, 1000, "Inventory share of terminal width, in thousandths.");
            uiBackpackPitch = cfg.getInt("uiBackpackPitch", "ui", 0, 0, 64, "Backpack row height. Zero fits the column.");
            uiQueueRows = cfg.getInt("uiQueueRows", "ui", 0, 0, 100, "Maximum visible order rows. Zero fits the page.");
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
            cfg.get("execution", "storageOpenTimeoutTicks", 40).set(Math.max(10, Math.min(200, storageOpenTimeoutTicks)));
            cfg.get("execution", "storageOpenRetries", 3).set(Math.max(0, Math.min(5, storageOpenRetries)));
            cfg.get("execution", "returnBorrowedTools", true).set(returnBorrowedTools);
            cfg.get("execution", "toolReturnList", "tools").set(toolReturnList);
            cfg.get("execution", "storeByproducts", true).set(storeByproducts);
            cfg.get("execution", "machineWaitTimeoutTicks", 2400).set(Math.max(200, Math.min(24000, machineWaitTimeoutTicks)));
            cfg.get("execution", "machineStallTimeoutTicks", 400).set(Math.max(60, Math.min(6000, machineStallTimeoutTicks)));
            cfg.get("execution", "useAe2DirectPickBlock", true).set(useAe2DirectPickBlock);
            cfg.get("execution", "useStructureLibAutoBuild", true).set(useStructureLibAutoBuild);
            cfg.get("execution", "avoidAoEToolsForDemolition", true).set(avoidAoEToolsForDemolition);
            cfg.get("execution", "demolitionPostBreakCooldownTicks", 2).set(
                    Math.max(0, Math.min(10, demolitionPostBreakCooldownTicks)));
            cfg.get("ui", "showAccessOverlay", true).set(showAccessOverlay);
            cfg.get("ui", "automationCamera", false).set(automationCamera);
            cfg.get(NAVIGATION, "movementStrategy", MovementStrategy.SMART.name()).set(movementStrategy.name());
            cfg.get(NAVIGATION, "flightSafety", FlightSafety.SAFE.name()).set(flightSafety.name());
            cfg.get(NAVIGATION, "autoSleepAtNight", false).set(autoSleepAtNight);
            cfg.get(NAVIGATION, "allowPathBreakBlocks", false).set(allowPathBreakBlocks);
            cfg.get(NAVIGATION, "allowPathPlaceBlocks", false).set(allowPathPlaceBlocks);
            cfg.get(NAVIGATION, "allowSprint", true).set(allowSprint);
            cfg.get("mining", "continueMiningWhenFull", false).set(continueMiningWhenFull);
            cfg.get(NAVIGATION, "freeLook", false).set(freeLook);
            cfg.get("ui", "showHud", true).set(showHud);
            cfg.get("ui", "puzzleHints", true).set(puzzleHints);
            cfg.get("ui", "renderPath", true).set(renderPath);
            cfg.get("crafting", "toolMinDurability", 5).set(Math.max(0, Math.min(100, toolMinDurability)));
            writePatternPolicy(cfg, requirePatterns);
            cfg.get("crafting", "deleteStockOnlyPatterns", false).set(deleteStockOnlyPatterns);
            writeSchedulingAndRecorderConfig(cfg);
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
            writeUiTheme(cfg, uiThemeId);
            cfg.get("ui", "terminalFilter", "ALL").set(terminalFilter);
            cfg.get("ui", "terminalSort", "COUNT").set(terminalSort);
            cfg.get("ui", "terminalStockOnly", false).set(terminalStockOnly);
            cfg.get("ui", "terminalReverseSort", false).set(terminalReverseSort);
            cfg.get("ui", "inventorySearchMode", "NORMAL").set(inventorySearchMode);
            cfg.get("ui", "inventoryLastQuery", "").set(inventoryLastQuery);
            cfg.get("ui", "pinnedTools", "WORLD,BLUEPRINTS,ORESIM").set(pinnedTools);
            cfg.get("ui", "uiGlassBlurSigma", 0.75f).set(Math.max(0.0f, Math.min(12.0f, uiGlassBlurSigma)));
            cfg.get("ui", "uiGlassTintStrength", 0.12f).set(Math.max(0.0f, Math.min(1.0f, uiGlassTintStrength)));
            cfg.get("ui", "uiGlassEdgeGlow", 0.90f).set(Math.max(0.0f, Math.min(1.5f, uiGlassEdgeGlow)));
            cfg.get("ui", "uiGlassBloomStrength", 0.36f).set(Math.max(0.0f, Math.min(1.0f, uiGlassBloomStrength)));
            cfg.get("ui", "uiIosBlurLevel", 4).set(Math.max(0, Math.min(10, uiIosBlurLevel)));
            cfg.get("ui", "uiIosTransparency", 76).set(Math.max(15, Math.min(94, uiIosTransparency)));
            cfg.get("ui", "uiIosFrostOnly", false).set(uiIosFrostOnly);
            cfg.get("ui", "uiIslandStyle", ISLAND_STANDARD).set(normalizeIslandStyle(uiIslandStyle));
            writeTaskPosition(cfg);
            cfg.get("ui", "uiIslandRotate", true).set(uiIslandRotate);
            cfg.get("ui", "uiIslandShowFps", true).set(uiIslandShowFps);
            cfg.get("ui", "uiIslandShowPing", true).set(uiIslandShowPing);
            cfg.get("ui", "uiIslandShowClock", true).set(uiIslandShowClock);
            cfg.get("ui", "uiExpandedRail", false).set(uiExpandedRail);
            cfg.get("diagnostics", "autoReportFailures", true).set(autoReportFailures);
            cfg.get("ui", "uiShowNeiSidebars", true).set(uiShowNeiSidebars);
            cfg.get("ui", "uiShowBuilderNeiSidebars", false).set(uiShowBuilderNeiSidebars);
            cfg.get("ui", "uiCommanderWidthPercent", 66).set(Math.max(44, Math.min(86, uiCommanderWidthPercent)));
            cfg.get("ui", "uiLayoutLocked", false).set(uiLayoutLocked);
            cfg.get("ui", "uiDensity", DEFAULT_UI_DENSITY).set(Math.max(0, Math.min(2, uiDensity)));
            cfg.get("ui", "uiUsePaletteOverrides", true).set(uiUsePaletteOverrides);
            cfg.get("ui", "uiCombinedTerminal", false).set(uiCombinedTerminal);
            cfg.get("ui", "uiTerminalSplit", 500).set(uiTerminalSplit);
            cfg.get("ui", "uiBackpackPitch", 0).set(uiBackpackPitch);
            cfg.get("ui", "uiQueueRows", 0).set(uiQueueRows);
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
}
