package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ItemKeyAdapter;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.AiChatLog;
import com.gtnhrts.api.ui.AiProviderPreset;
import com.gtnhrts.api.ui.AiUiApi;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.CropsUiApi;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.building.projection.RtsPlannerLinePanel;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.util.RtsPinyinSearch;
import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.ui.planner.TreeProcess;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.recipe.DisabledRecipes;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.motion.PlayerIslandMotion;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import com.gtnhrts.ui.planner.UnifiedCommandDock;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.StationType;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;
import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintMaterial;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static com.gtnhrts.client.RtsI18n.zhEn;

/**
 * GTNH-RTS 指挥台 —— 高 DPI MuoniumPlayer v2.7.1-gtnh.3 统一液态玻璃主控制台。
 *
 * <p>运行在 1:1 CSS 虚拟像素坐标系（{@link UiScaleFrame} 约 1280x720）下，提供平滑抗锯齿
 * TrueType 字体排版（{@link RtsTrueTypeFont}）、清晰矢量图标（{@link RtsIcons}）、分层光学玻璃表面渲染
 * （{@link LiquidGlassRenderer}），并通过 {@link GuiContainer} 实现与 GTNH 2.9.0 NEI 的原生并排停靠。</p>
 */
public final class LiquidCommanderScreen extends GuiContainer {

    public enum Route {
        HOME(RtsIcons.Icon.HOME, "总览", "Overview", false),
        INVENTORY(RtsIcons.Icon.STORAGE, "终端", "Terminal", false),
        AI(RtsIcons.Icon.AI_SPARK, "AI 助手", "AI Assistant", false),
        CRAFTING(RtsIcons.Icon.CRAFTING, "样板", "Patterns", false),
        QUEUE(RtsIcons.Icon.LIST, "队列", "Queue", false),
        BLUEPRINTS(RtsIcons.Icon.BLUEPRINTS, "蓝图库", "Blueprints", false),
        STORAGE(RtsIcons.Icon.LINES, "工作区", "Work areas", false),
        LINES(RtsIcons.Icon.LINES, "产线管理", "Production Lines", false),
        SPECIAL(RtsIcons.Icon.SPECIAL_LEAF, "农业与魔法", "Farming & Magic", true),
        ORESIM(RtsIcons.Icon.ORESIM, "世界探索", "Exploration", true),
        TINKERS(RtsIcons.Icon.TINKERS, "匠魂工坊", "Tinkers' Workshop", true),
        WORLD(RtsIcons.Icon.WORLD, "建造与导航", "Build & Navigate", true),
        TOOLS(RtsIcons.Icon.FOLDER, "工具", "Tools", false);

        static final List<Route> PRIMARY = List.of(HOME, INVENTORY, CRAFTING, STORAGE, TOOLS);
        static final List<Route> COMBINED = List.of(HOME, INVENTORY, QUEUE, STORAGE, TOOLS);

        // 保留导航意图，设置改变时队列和样板跟随各自的新位置。
        Route tab(boolean combined) {
            if (combined && this == CRAFTING) return INVENTORY;
            if (!combined && this == QUEUE) return CRAFTING;
            return this;
        }

        public final RtsIcons.Icon icon;
        public final String label;
        public final String labelEn;
        public final boolean specialGroup;

        Route(RtsIcons.Icon icon, String label, String labelEn, boolean specialGroup) {
            this.icon = icon;
            this.label = label;
            this.labelEn = labelEn;
            this.specialGroup = specialGroup;
        }

        public String label() {
            return RtsI18n.zhEn(label, labelEn);
        }
    }

    private final LiquidWidgets ui = new LiquidWidgets();
    private final CommanderWindow commander = new CommanderWindow();
    private final ToolShelf tools = new ToolShelf();
    private final OrderBoard board = new OrderBoard(this);
    private final RecipeWorkspace recipes = new RecipeWorkspace(this);
    private final LiquidOverlays overlays = new LiquidOverlays();
    private final LiquidCommanderPages extraPages = new LiquidCommanderPages();

    private Route route = Route.HOME;
    private final List<Route> history = new ArrayList<>();
    private int histIdx = 0;
    private int stageScroll = 0;

    private String aiSubTab = "chat";
    private int aiSelectedToolIdx = 0;
    private String aiToolResult = "";
    private int lastAiMsgCount = 0;
    private String craftSubTab = "queue";
    private final CraftTerminal terminal = new CraftTerminal(this, ui, this::showToast);
    private final HomeDashboard dashboard = new HomeDashboard(ui, this, this::showToast);
    private String bpSubTab = "library";
    private String bpSelectedFile = "";
    private int selectedPlannerIdx = 0;
    private final WorkAreaPage workAreaPage = new WorkAreaPage(ui, this::showToast,
            this::openBuilderScreenForRegionDraft, this::startUnifiedBinding);

    private String toastText = "";
    private long toastUntilMs = 0L;
    private float toastAnim = 0.0f;

    private LiquidWidgets.TextInput inGlobalSearch;
    private LiquidWidgets.TextInput inCraftSearch;
    private LiquidWidgets.TextInput inAiPrompt;
    private LiquidWidgets.TextInput inAiBaseUrl;
    private LiquidWidgets.TextInput inAiKey;
    private LiquidWidgets.TextInput inAiModel;
    private LiquidWidgets.TextInput inAiToolArgs;
    private LiquidWidgets.TextInput inHttpPort;
    private LiquidWidgets.TextInput inHttpToken;
    private LiquidWidgets.TextInput inBpSearch;

    // 虚拟 CSS 像素外壳边界（约 1280x720 设计视口）+ 平滑 NEI 侧栏显隐过渡动画 + 左右边缘拖拽调宽
    private int shellX, shellY, shellW, shellH;
    private double neiLayoutBlend = -1.0; // 1.0 表示 NEI 侧边坞栏可见，0.0 表示 NEI 侧边坞栏隐藏
    private int lastNeiLayoutHash = 0;
    private boolean resizingShellWidth = false;
    private long lastEdgeClickMs = 0L;
    private static final int SHELL_EDGE_GRIP_PX = 10;

    // 完整复刻自 MuoniumPlayer 的灵动岛至主窗口形态过渡生命周期状态
    private boolean transitionOpened = false;
    private boolean closing = false;

    // 10Hz 节流状态快照缓存（消除每帧调用 API 与创建临时列表产生的 GC 垃圾！）
    public static volatile long lastDrawNs = 0L;
    private long lastInitNanos = 0L;
    private boolean interiorRenderedThisFrame = false;
    private boolean slowRefreshSeeded = false;
    private int slowRefreshStep = 0;
    private long lastSnapshotMs = 0L;
    private long lastSlowSnapshotMs = 0L;

    // 跨界面重开保留的静态慢速目录快照，使重新打开控制台时第 0 帧即命中热数据
    private static List<CraftingUiApi.StationSnapshot> sCachedStationsSorted = Collections.emptyList();
    private static List<BlueprintPanel.BlueprintSummary> sCachedBlueprints = Collections.emptyList();
    private static List<String> sCachedPlannerNames = Collections.emptyList();
    private static GtnhPlannerCompat.PlannerLineSnapshot sCachedPlannerSnap;
    private static int sCachedVeinCount = 0;

    private static String formatThemeShort(RtsTheme.ThemeDef td) {
        if (td == null) return "";
        return td.base.dark ? zhEn("深色", "Dark") : zhEn("浅色", "Light");
    }

    private static String formatThemeFull(RtsTheme.ThemeDef td) {
        if (td == null) return "";
        return td.base.dark ? zhEn("深色主题", "Dark theme") : zhEn("浅色主题", "Light theme");
    }

    private RtsUiApi.GlobalStatusSnapshot cachedGlobalStatus;
    private List<CraftingUiApi.QueueEntrySnapshot> cachedQueueEntries = Collections.emptyList();
    private CraftingUiApi.ActiveJobSnapshot cachedActiveJob;
    private TaskReport cachedTaskReport;
    private boolean cachedAutoBuild;
    private OreSimUiApi.OreSimStatusSnapshot cachedOreStatus;
    private CropsUiApi.CropsStatusSnapshot cachedCropsStatus;
    private AiUiApi.AiStateSnapshot cachedAiState;
    private AiUiApi.AiConfigSnapshot cachedAiConfig;
    private List<AiChatLog.Message> cachedAiMsgs = Collections.emptyList();
    private List<AiProviderPreset> cachedAiPresets = Collections.emptyList();
    private List<AiUiApi.ToolDescriptor> cachedAiTools = Collections.emptyList();

    private int cachedBpCount = sCachedBlueprints.size();
    private int cachedPlannerCount = sCachedPlannerNames.size();
    private int cachedVeinCount = sCachedVeinCount;
    private String lastSyncedLangCode = "";
    private List<CraftingUiApi.StationSnapshot> cachedStationsSorted = sCachedStationsSorted;
    private List<BlueprintPanel.BlueprintSummary> cachedBlueprints = sCachedBlueprints;
    private List<String> cachedPlannerNames = sCachedPlannerNames;
    private GtnhPlannerCompat.PlannerLineSnapshot cachedPlannerSnap = sCachedPlannerSnap;

    // 路由级局部渲染缓存（消除 60 FPS 下重复的搜索、过滤与文本折行计算）


    private List<BlueprintPanel.BlueprintSummary> cachedBpFilterSrc;
    private String cachedBpFilterQuery = "\u0000";
    private List<BlueprintPanel.BlueprintSummary> cachedFilteredBlueprints = Collections.emptyList();

    private int cachedAiMsgCount = -1;
    private int cachedAiLastHash = 0;
    private int cachedAiWrapW = -1;
    private List<List<String>> cachedAiWrappedMsgs = Collections.emptyList();
    private List<Integer> cachedAiBubbleHeights = Collections.emptyList();
    private int cachedAiTotalChatPx = 0;

    // 配方树交互式分支折叠 + 仅看缺料筛选 + 缓存的 ItemStack 图标
    private final RecipeTreeCanvas recipeCanvas = new RecipeTreeCanvas(ui, this::resolveTreeIcon);
    private enum RecipeSaveMode { ORDER_ONLY, PATTERN }
    private RecipeSaveMode recipeSaveMode = RecipeSaveMode.ORDER_ONLY;
    private boolean showTreeGraph = true;
    private boolean treeMissingOnly = false;
    private final java.util.Set<String> collapsedTreePaths = new java.util.HashSet<>();
    private final java.util.Map<ItemKey, ItemStack> treeIconCache = new java.util.HashMap<>();
    private static final String RECIPE_CHOICE_MENU = "craft_tree_choices";
    private CraftingUiApi.RecipeChoices recipeChoices;
    private boolean waitingForChoiceScan;
    private int displayedChoices;
    private List<LiquidWidgets.MenuOption> recipeChoiceOptions;
    private RecipeChoiceContext recipeChoice;
    private TreeProcess recipeChoiceProcess;

    // 跨控制台实时全局搜索状态（覆盖路由页面 + 站点 + 矿脉 + 可合成配方）
    private int globalSearchBoxX, globalSearchBoxY, globalSearchBoxW, globalSearchBoxH;
    private String lastOmniQuery = "\u0000";
    private long lastOmniQueryMs = 0L;
    private List<OmniHit> cachedOmniHits = Collections.emptyList();

    private static final class OmniHit {
        final String categoryBadge;
        final String badgeTone;
        final String title;
        final String sub;
        final Runnable onSelect;

        OmniHit(String categoryBadge, String badgeTone, String title, String sub, Runnable onSelect) {
            this.categoryBadge = categoryBadge;
            this.badgeTone = badgeTone;
            this.title = title;
            this.sub = sub;
            this.onSelect = onSelect;
        }
    }

    // 只记本次客户端会话中的导航位置，不保留屏幕、容器、输入焦点或未确认的操作。
    private record Location(Route route, String ai, String craft, boolean graph, String blueprints,
                            WorkAreaPage.Tab workArea, String special, String ore, String observations, String world) {}
    private static Location lastLocation;

    /** 普通打开操作返回上次的页面。指定 Route 的定向入口仍使用各自的默认标签。 */
    public LiquidCommanderScreen() {
        this(lastLocation == null ? Route.HOME : lastLocation.route());
        Location saved = lastLocation;
        if (saved == null) return;
        aiSubTab = saved.ai();
        craftSubTab = saved.craft();
        showTreeGraph = saved.graph();
        bpSubTab = saved.blueprints();
        workAreaPage.switchTo(saved.workArea());
        extraPages.specialTab = saved.special();
        extraPages.oreTab = saved.ore();
        extraPages.crackerObsTab = saved.observations();
        extraPages.worldSubTab = saved.world();
    }

    public LiquidCommanderScreen(Route initialRoute) {
        super(new RtsDummyContainer());
        this.route = initialRoute == Route.LINES ? Route.STORAGE : initialRoute != null ? initialRoute : Route.HOME;
        if (initialRoute == Route.LINES) workAreaPage.open("lines");
        this.history.add(this.route);
    }

    private boolean closeAfterToolChoice;

    public static boolean chooseToolMaterial(net.minecraft.client.Minecraft mc, GtCraftTools.Role role,
                                             java.util.function.Predicate<String> choose) {
        boolean opened = mc.currentScreen == null;
        if (!opened && !(mc.currentScreen instanceof LiquidCommanderScreen)) return false;
        var screen = opened ? new LiquidCommanderScreen(Route.CRAFTING) : (LiquidCommanderScreen) mc.currentScreen;
        if (screen.closing || screen.overlays.isOpen()
                || screen.holdingTerminalStack() || screen.ui.isPopupOpen()) return false;
        if (opened) mc.displayGuiScreen(screen);
        if (mc.currentScreen != screen) return false;
        screen.ui.setFocusedInputId(null);
        screen.overlays.openToolPicker(new ToolMaterialPicker(role, true, choose));
        screen.closeAfterToolChoice = opened;
        return true;
    }

    public void openSettingsModal() {
        ui.setFocusedInputId(null);
        ui.closePopup();
        overlays.open(LiquidOverlays.Sheet.SETTINGS);
    }

    void openRangeSettings() {
        navigate(Route.STORAGE);
        workAreaPage.openRangeSettings();
        commander.invalidate();
    }

    public void openCraftingSubTab(String subTab) {
        if (subTab != null && !subTab.isEmpty()) {
            if ("search".equals(subTab)) {
                navigate(Route.INVENTORY);
                return;
            }
            boolean wasTree = inTree();
            Route next = "tree".equals(subTab) || "queue".equals(subTab) ? Route.QUEUE : Route.CRAFTING;
            if (next != route) navigate(next);
            else if (wasTree && !"tree".equals(subTab)) recipes.commit();
            terminal.cancelReview();
            if (!wasTree && "queue".equals(subTab) && RtsConfig.uiCombinedTerminal) board.showQueueDetails();
            else if (next == Route.CRAFTING || !wasTree && "queue".equals(subTab)) board.back();
            this.craftSubTab = subTab;
            this.stageScroll = 0;
            if ("tree".equals(subTab)) {
                this.showTreeGraph = true;
                this.treeMissingOnly = false;
                this.collapsedTreePaths.clear();
                this.ui.setScrollOffset("craft_tree_nodes", 0);
            }
            this.lastSnapshotMs = 0L;
        }
    }

    public void openStorageSubTab(String subTab) {
        if (subTab != null && !subTab.isEmpty()) {
            workAreaPage.open(subTab);
            this.stageScroll = 0;
        }
    }

    public void openOreSimSubTab(String subTab) {
        if (subTab != null && !subTab.isEmpty()) {
            extraPages.oreTab = subTab;
            this.stageScroll = 0;
        }
    }

    private static String queueStatus(ProductionPlan plan) {
        if (RtsUiApi.crafting().showingPreviousSnapshot()) return RtsI18n.zhEn("需要确认", "Recheck");
        if (RtsUiApi.crafting().showPreviewLoading(plan)) return RtsI18n.zhEn("更新中", "Updating");
        if (plan == null) return RtsI18n.zhEn("等待规划", "Pending");
        return plan.success ? RtsI18n.zhEn("就绪", "Ready") : RtsI18n.zhEn("缺少材料或设备", "Blocked");
    }

    private void refreshSnapshotsIfNeeded(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && cachedGlobalStatus != null && (now - lastSnapshotMs) < 120L) {
            return;
        }
        lastSnapshotMs = now;
        cachedGlobalStatus = RtsUiApi.get().getGlobalStatus();
        cachedQueueEntries = RtsUiApi.crafting().getQueueEntries();
        if (route == Route.QUEUE || route == Route.CRAFTING && !RtsConfig.uiCombinedTerminal
                || (route == Route.HOME && !cachedQueueEntries.isEmpty())) {
            RtsUiApi.crafting().observeQueuePreview();
        }
        cachedActiveJob = RtsUiApi.crafting().getActiveJob();
        cachedTaskReport = TaskManager.get().taskReport();
        if (!holdingTerminalStack()) board.update(cachedQueueEntries, cachedActiveJob, cachedTaskReport);
        if (!force && slowRefreshSeeded && route == Route.HOME && dashboard.stale(mc)) refreshStationsSnapshot();
        cachedAutoBuild = RtsUiApi.projection().getStatus().autoBuildEnabled;

        if (force || cachedOreStatus == null || route == Route.HOME || route == Route.ORESIM) {
            cachedOreStatus = RtsUiApi.oresim().getStatus();
        }
        if (force || cachedCropsStatus == null || route == Route.HOME || route == Route.SPECIAL) {
            cachedCropsStatus = RtsUiApi.crops().getStatus();
        }
        if (force || cachedAiState == null || route == Route.AI) {
            AiUiApi ai = RtsUiApi.ai();
            cachedAiState = ai.getState();
            cachedAiConfig = ai.getConfig();
            if (route == Route.AI) {
                cachedAiMsgs = ai.getMessages();
                if (cachedAiPresets.isEmpty() || force) cachedAiPresets = ai.getProviderPresets();
                if (cachedAiTools.isEmpty() || force) cachedAiTools = ai.getAvailableTools();
            }
        }

        // Avoid polling the planner, blueprint folder and ore list every frame.
        if (force || !slowRefreshSeeded) {
            slowRefreshSeeded = true;
            lastSlowSnapshotMs = now;
            refreshStationsSnapshot();
            refreshBlueprintsSnapshot();
            refreshPlannerSnapshot(force || route == Route.BLUEPRINTS);
            refreshOreVeinCountSnapshot();
        } else if ((now - lastSlowSnapshotMs) >= 220L) {
            lastSlowSnapshotMs = now;
            switch (slowRefreshStep++ % 4) {
                case 0 -> refreshStationsSnapshot();
                case 1 -> refreshBlueprintsSnapshot();
                case 2 -> refreshPlannerSnapshot(true);
                default -> refreshOreVeinCountSnapshot();
            }
        }
    }

    private void refreshStationsSnapshot() {
        var stations = RtsUiApi.crafting().getStationsSortedByDistance();
        cachedStationsSorted = stations;
        if (route == Route.HOME && cachedGlobalStatus != null)
            dashboard.refresh(mc, stations, cachedGlobalStatus.playerPos);
        sCachedStationsSorted = stations;
    }

    private void refreshBlueprintsSnapshot() {
        List<BlueprintPanel.BlueprintSummary> bps = BlueprintPanel.listBlueprintSummaries();
        cachedBlueprints = bps != null ? bps : Collections.<BlueprintPanel.BlueprintSummary>emptyList();
        cachedBpCount = cachedBlueprints.size();
        sCachedBlueprints = cachedBlueprints;
    }

    private void refreshPlannerSnapshot(boolean includeLineDetail) {
        if (GtnhPlannerCompat.isLoaded()) {
            List<String> names = GtnhPlannerCompat.listPlanNames();
            cachedPlannerNames = names != null ? names : Collections.<String>emptyList();
            cachedPlannerCount = cachedPlannerNames.size();
            if (cachedPlannerCount > 0) {
                if (selectedPlannerIdx < 0 || selectedPlannerIdx >= cachedPlannerCount) selectedPlannerIdx = 0;
                if (includeLineDetail) {
                    cachedPlannerSnap = GtnhPlannerCompat.readProductionLine(selectedPlannerIdx);
                }
            } else {
                cachedPlannerSnap = null;
            }
        } else {
            cachedPlannerNames = Collections.emptyList();
            cachedPlannerCount = 0;
            cachedPlannerSnap = null;
        }
        sCachedPlannerNames = cachedPlannerNames;
        sCachedPlannerSnap = cachedPlannerSnap;
    }

    private void refreshOreVeinCountSnapshot() {
        OreSimUiApi.OreSimStatusSnapshot os = RtsUiApi.oresim().getStatus();
        cachedOreStatus = os;
        if (os.hasSeed) {
            cachedVeinCount = RtsUiApi.oresim().findNearestVeins("", 12, 32).size();
        } else {
            cachedVeinCount = 0;
        }
        sCachedVeinCount = cachedVeinCount;
    }

    @Override
    public void initGui() {
        long initT0 = System.nanoTime();
        var previous = mc.thePlayer.openContainer;
        super.initGui();
        HeadlessContainerHelper.restoreAfterRtsInit(mc, previous, inventorySlots);
        UiPrewarmer.startBackgroundPrewarm();
        Keyboard.enableRepeatEvents(true);
        computeShellBounds();
        NeiBridge.refreshLayout(this);

        if (!transitionOpened) {
            transitionOpened = true;
            closing = false;
            CommanderIslandTransition.open(UiScaleFrame.width(), shellX, shellY, shellW, shellH, 20.0,
                    CommanderIslandTransition.DEFAULT_SPEED);
        }

        registerOrRefreshInputs(RtsUiApi.ai().getConfig());
        lastInitNanos = System.nanoTime() - initT0;
    }

    private void registerOrRefreshInputs(AiUiApi.AiConfigSnapshot ac) {
        if (ac == null) {
            ac = RtsUiApi.ai().getConfig();
        }
        inGlobalSearch = ui.registerInput("global_search", "",
                RtsI18n.zhEn("搜索页面、设备、矿脉或物品", "Search pages, devices, veins or items"), 48);
        inCraftSearch = ui.registerInput("craft_search", "",
                RtsI18n.zhEn("搜库存 / @模组", "Search inventory / @mod"), 48);
        inAiPrompt = ui.registerInput("ai_prompt", "",
                RtsI18n.zhEn("输入指令…", "Enter a command…"), 160);
        inAiBaseUrl = ui.registerInput("ai_url", ac.baseUrl,
                RtsI18n.zhEn("OpenAI 兼容 Base URL", "OpenAI-compatible Base URL"), 120);
        inAiBaseUrl.imeEnabled = false;
        inAiKey = ui.registerInput("ai_key", "",
                ac.hasEffectiveApiKey
                        ? RtsI18n.zhEn("已配置 " + ac.maskedApiKey + " (输入覆盖)", "Configured " + ac.maskedApiKey + " (type to override)")
                        : RtsI18n.zhEn("输入 API Key", "Enter API Key"), 120);
        inAiKey.password = true;
        inAiKey.imeEnabled = false;
        inAiModel = ui.registerInput("ai_model", ac.model,
                RtsI18n.zhEn("模型名 (如 deepseek-chat / gpt-4o-mini)", "Model name (e.g. deepseek-chat / gpt-4o-mini)"), 64);
        inAiModel.imeEnabled = false;
        inAiToolArgs = ui.registerInput("ai_targs", "{}",
                RtsI18n.zhEn("工具 JSON 参数", "Tool JSON arguments"), 160);
        inHttpPort = ui.registerInput("http_port", String.valueOf(ac.localServerPort),
                RtsI18n.zhEn("端口 (默认 25575)", "Port (default 25575)"), 8);
        inHttpPort.imeEnabled = false;
        inHttpToken = ui.registerInput("http_token", ac.localServerToken,
                RtsI18n.zhEn("Bearer Token (空=免认证)", "Bearer Token (blank = no auth)"), 64);
        inHttpToken.password = true;
        inHttpToken.imeEnabled = false;
        inBpSearch = ui.registerInput("bp_search", "",
                RtsI18n.zhEn("搜索蓝图…", "Search blueprints…"), 40);
        workAreaPage.registerInputs();
        extraPages.registerInputs(ui);
        lastSyncedLangCode = RtsI18n.activeLanguageCode();
    }

    /** 菜单绑定右键时看到的树。库存刷新可以替换树，但不能把旧菜单的操作套到新订单上。 */
    private static final class RecipeChoiceContext {
        final ProductionQueue.QueueEntry entry;
        final ProductionPlan displayed;
        final RecipeTreeNode node;
        final ItemKey item;
        final int orderCount;
        final int generation = ClientWarmupManager.currentSessionGeneration();
        final DisabledRecipes disabled = ProductionQueue.get().disabledRecipes();
        final Map<String, String> pins;

        RecipeChoiceContext(ProductionQueue.QueueEntry entry, ProductionPlan displayed, RecipeTreeNode node) {
            this.entry = entry;
            this.displayed = displayed;
            this.node = node;
            item = displayed.rootTree == node ? entry.target : node.item;
            // 断点恢复时，正式计划的目标数可能只有原订单尚未完成的部分。
            orderCount = entry.getLastPlan() == displayed ? entry.getCount() : displayed.targetCount;
            pins = new java.util.LinkedHashMap<>(ProductionQueue.get().getEffectivePinnedRecipes(entry));
        }

        boolean current() {
            ProductionQueue queue = ProductionQueue.get();
            return generation == ClientWarmupManager.currentSessionGeneration()
                    && (queue.getEntries().contains(entry) || queue.getLastDiagnosticEntry() == entry)
                    && entry.target.equals(displayed.target) && entry.getCount() == orderCount
                    && disabled == queue.disabledRecipes() && pins.equals(queue.getEffectivePinnedRecipes(entry));
        }
    }

    private boolean checkRecipeChoice(RecipeChoiceContext choice) {
        if (choice != null && choice.current() && canEditRoute(choice.entry)) return true;
        ui.closePopup();
        cancelRecipeChoices();
        if (choice == null || !choice.current()) {
            showToast(RtsI18n.zhEn("任务有变化，请重新打开合成树", "Order changed; reopen the recipe tree"));
        }
        return false;
    }

    private boolean canEditRoute(ProductionQueue.QueueEntry entry) {
        if (!TaskManager.get().isExecutingEntry(entry)) return true;
        showToast(RtsI18n.zhEn("已经开始合成，暂时不能换配方", "This order is already running"));
        return false;
    }

    private void cancelRecipeChoices() {
        waitingForChoiceScan = false;
        displayedChoices = 0;
        recipeChoices = null;
        recipeChoice = null;
        recipeChoiceProcess = null;
        recipeChoiceOptions = null;
    }

    private void openRecipeChoices(ProductionQueue.QueueEntry entry, ProductionPlan displayed, RecipeTreeNode node,
                                   int x, int y, boolean diagnostic) {
        if (entry == null || displayed == null || node == null || node.item == null) return;
        recipeSaveMode = RecipeSaveMode.ORDER_ONLY;
        RecipeChoiceContext choice = new RecipeChoiceContext(entry, displayed, node);
        // 缺乙烯或化反时，整单可执行性筛选会隐藏全部聚合路线。先展示可按本单选用的实际配方。
        if (diagnostic || ProductionQueue.get().requiresPatterns() || ProductionPlanner.isMoltenPolyethylene(choice.item)) {
            openDiagnosticChoices(choice, x, y);
            return;
        }
        openFeasibleChoices(choice, x, y);
    }

    private void attachRecipeModeBar(RecipeChoiceContext choice, int x, int y, TreeProcess process, boolean feasibleOnly) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        String[] labels = { RtsI18n.zhEn("只用这次", "This order"), RtsI18n.zhEn("存为样板", "Save pattern") };
        RtsIcons.Icon[] icons = { RtsIcons.Icon.PIN, RtsIcons.Icon.BLUEPRINTS };
        int[] colors = { pal.accent, pal.trmOk() };
        String hint = OrderMaterials.recipePolicy()
                + RtsI18n.zhEn(" · Shift 点击只用这次", " · Shift-click for this order");
        ui.setRecipeMenuModeBar(labels, icons, colors, recipeSaveMode.ordinal(),
                idx -> recipeSaveMode = RecipeSaveMode.values()[idx], hint);
        String[] filterLabels = { RtsI18n.zhEn("全部配方", "All recipes"), RtsI18n.zhEn("当前可合成", "Craftable now") };
        RtsIcons.Icon[] filterIcons = { RtsIcons.Icon.LIST, RtsIcons.Icon.FILTER };
        int[] filterColors = { pal.accent, pal.trmOk() };
        ui.setRecipeMenuFilterBar(filterLabels, filterIcons, filterColors, feasibleOnly ? 1 : 0, idx -> {
            if (idx == 0 && feasibleOnly) openDiagnosticChoices(choice, x, y, process);
            else if (idx == 1 && !feasibleOnly) openFeasibleChoices(choice, x, y, process);
        });
    }

    private void pickRecipeChoice(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        RecipeSaveMode mode = net.minecraft.client.gui.GuiScreen.isShiftKeyDown() ? RecipeSaveMode.ORDER_ONLY : recipeSaveMode;
        if (mode == RecipeSaveMode.PATTERN) {
            savePattern(choice, pin);
            return;
        }
        applyDiagnosticChoice(choice, pin);
    }

    private void openFeasibleChoices(RecipeChoiceContext choice, int x, int y) {
        openFeasibleChoices(choice, x, y, null);
    }

    private void openFeasibleChoices(RecipeChoiceContext choice, int x, int y, TreeProcess process) {
        if (!checkRecipeChoice(choice)) return;
        cancelRecipeChoices();
        recipeChoice = choice;
        recipeChoiceProcess = process;
        recipeChoiceOptions = new ArrayList<>();
        List<LiquidWidgets.MenuOption> actions = new ArrayList<>();
        addPatternActions(actions, choice, x, y);
        if (choice.entry.hasRoutePin(choice.item)) {
            actions.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("撤销本次选择", "Clear this choice"),
                    RtsIcons.Icon.ROTATE, false, () -> applyDiagnosticChoice(choice, null)));
        }
        if (process != null) {
            actions.add(0, LiquidWidgets.MenuOption.action(zhEn("更换工序", "Choose process"),
                    RtsIcons.Icon.CHEVRON_LEFT, false, () -> openProcessChoices(choice, x, y)));
        }
        actions.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("全部配方", "All recipes"),
                RtsIcons.Icon.LIST, false, () -> openDiagnosticChoices(choice, x, y, process)));
        if (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) {
            actions.add(LiquidWidgets.MenuOption.action(
                    RtsI18n.zhEn("在 NEI 查看用料，点绿勾选择配方", "Click the green check in NEI to use this recipe"),
                    RtsIcons.Icon.SEARCH, false,
                    () -> {
                        if (!checkRecipeChoice(choice)) return;
                        ui.closePopup();
                        openOrderInNei(choice.entry, choice.item);
                    }));
        }
        addDisableAction(actions, choice);
        recipeChoiceOptions.add(LiquidWidgets.MenuOption.item(RtsI18n.zhEn("正在检查库存和机器…", "Checking stock and stations…"), false, null));
        String title = (process == null ? RtsI18n.zhEn("当前可合成", "Craftable now") : process.name()) + " · " + choice.item.displayName;
        ui.openRecipeMenu(RECIPE_CHOICE_MENU, x, y, title, actions, recipeChoiceOptions);
        attachRecipeModeBar(choice, x, y, process, true);
        CraftingUiApi.get().refreshChoiceStations();
        if (ClientWarmupManager.get().isStationScanPending()) {
            recipeChoices = CraftingUiApi.get().previewRecipeChoices(choice.entry, choice.displayed, choice.node, true);
        }
        waitingForChoiceScan = true;
        updateRecipeChoices();
    }

    private void openProcessChoices(RecipeChoiceContext choice, int x, int y) {
        if (!checkRecipeChoice(choice)) return;
        recipeSaveMode = RecipeSaveMode.ORDER_ONLY;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            openDiagnosticChoices(choice, x, y);
            return;
        }
        var groups = TreeProcess.counts(ProductionPlanner.diagnosticRecipeChoices(choice.item, source));
        if (groups.size() < 2) {
            openDiagnosticChoices(choice, x, y);
            return;
        }
        cancelRecipeChoices();
        var rows = new ArrayList<LiquidWidgets.MenuOption>();
        TreeProcess current = TreeProcess.of(choice.node.recipe);
        groups.forEach((process, count) -> rows.add(new LiquidWidgets.MenuOption(process.name(),
                zhEn(count + " 条配方", count + " recipes"), RecipeTreeCanvas.processIcon(process.kind()),
                process.equals(current), false, false, () -> openDiagnosticChoices(choice, x, y, process))));
        rows.add(LiquidWidgets.MenuOption.action(zhEn("全部配方", "All recipes"), RtsIcons.Icon.LIST, false,
                () -> openDiagnosticChoices(choice, x, y)));
        ui.openContextMenu("tree_processes", x, y, zhEn("选择工序 · ", "Process · ") + choice.item.displayName, rows);
    }

    private void openDiagnosticChoices(RecipeChoiceContext choice, int x, int y) {
        openDiagnosticChoices(choice, x, y, null);
    }

    private void openDiagnosticChoices(RecipeChoiceContext choice, int x, int y, TreeProcess process) {
        if (!checkRecipeChoice(choice)) return;
        cancelRecipeChoices();
        ItemKey item = choice.item;
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        List<LiquidWidgets.MenuOption> actions = new ArrayList<>();
        addPatternActions(actions, choice, x, y);
        if (choice.entry.hasRoutePin(item)) {
            actions.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("撤销本次选择", "Clear this choice"),
                    RtsIcons.Icon.ROTATE, false, () -> applyDiagnosticChoice(choice, null)));
        }
        actions.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("只看当前可合成配方", "Show craftable recipes"),
                RtsIcons.Icon.FILTER, false, () -> openFeasibleChoices(choice, x, y, process)));
        if (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) {
            actions.add(LiquidWidgets.MenuOption.action(
                    RtsI18n.zhEn("在 NEI 查看用料，点绿勾选择配方", "Click the green check in NEI to use this recipe"),
                    RtsIcons.Icon.SEARCH, false,
                    () -> {
                        if (!checkRecipeChoice(choice)) return;
                        ui.closePopup();
                        openOrderInNei(choice.entry, item);
                    }));
        }
        String selected = ProductionQueue.lookupPinnedValue(choice.pins, item);
        InGameRecipeSource source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            showToast(RtsI18n.zhEn("正在读取配方，请稍后再试", "Recipe index is loading, please try again shortly"));
            return;
        }
        List<RecipeStep> indexed = ProductionPlanner.diagnosticRecipeChoices(item, source);
        if (process != null) actions.add(0, LiquidWidgets.MenuOption.action(zhEn("更换工序", "Choose process"),
                RtsIcons.Icon.CHEVRON_LEFT, false, () -> openProcessChoices(choice, x, y)));
        for (RecipeStep step : indexed) {
            if (process != null && !process.equals(TreeProcess.of(step))) continue;
            String pin = PinnedRecipeSpec.encodeMenuChoice(step, null);
            options.add(LiquidWidgets.MenuOption.recipe(RecipeMenuRow.of(step, null),
                    PinnedRecipeSpec.matchesExactRecipe(step, selected),
                    () -> pickRecipeChoice(choice, pin)));
        }
        if (options.isEmpty()) options.add(LiquidWidgets.MenuOption.item(
                RtsI18n.zhEn("没有可用的配方", "No enabled recipes for this item"), false, null));
        addDisableAction(actions, choice);
        ui.openRecipeMenu("craft_diagnostic_choices", x, y,
                (process == null ? zhEn("选择配方", "Recipe") : process.name()) + " · " + item.displayName, actions, options);
        attachRecipeModeBar(choice, x, y, process, false);
    }

    private void openOrderInNei(ProductionQueue.QueueEntry order, ItemKey item) {
        if (order == null || item == null || !canEditRoute(order)) return;
        ItemStack icon = resolveTreeIcon(item);
        ProductionQueue.get().beginRecipeResolution(order, item, icon);
        NeiBridge.openRecipesFor(item, icon);
    }

    private void addPatternActions(List<LiquidWidgets.MenuOption> options, RecipeChoiceContext choice, int x, int y) {
        ProductionQueue queue = ProductionQueue.get();
        String savedPattern = queue.patternFor(choice.item);
        if (savedPattern != null) {
            options.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("删除样板", "Delete pattern"),
                    RtsIcons.Icon.TRASH, false, () -> {
                        if (!checkRecipeChoice(choice)) return;
                        if (queue.removePattern(choice.item.canonicalKey(), savedPattern)) {
                            ui.closePopup();
                            cancelRecipeChoices();
                            refreshRoute(choice.entry);
                            showToast(RtsI18n.zhEn("已删除样板", "Pattern deleted"));
                        } else showToast(RtsI18n.zhEn("未能删除样板，请重新打开", "Could not delete pattern, reopen the menu"));
                    }));
        }
    }

    private void savePattern(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        ui.closePopup();
        cancelRecipeChoices();
        if (pin == null && choice.node.recipe == null) {
            showToast(zhEn("请先选择当前配方", "Choose a recipe first"));
            return;
        }
        int count = ProductionQueue.get().saveTreePatterns(choice.entry, choice.node, choice.item, pin,
                RtsConfig.saveManualSubpatterns);
        if (count == 0) {
            showToast(zhEn("没能保存样板，请检查配方和存档", "Pattern not saved. Check recipe and world storage."));
            return;
        }
        refreshRoute(choice.entry);
        showToast(count == 1 ? zhEn("已保存样板 · ", "Pattern saved · ") + choice.item.displayName
                : zhEn("已保存 " + count + " 个样板", "Saved " + count + " patterns"));
    }

    private void addDisableAction(List<LiquidWidgets.MenuOption> options, RecipeChoiceContext choice) {
        RecipeStep step = choice.node.recipe;
        if (step == null || ProductionQueue.get().disabledRecipes().contains(step) || ProductionQueue.get().usesPattern(step)) return;
        options.add(new LiquidWidgets.MenuOption(
                RtsI18n.zhEn("不再使用当前配方 · ", "Disable recipe · ") + RtsI18n.machineName(step.machineId),
                PinnedRecipeSpec.buildSummaryHint(step), RtsIcons.Icon.BAN, false, false, true, () -> {
                    if (!checkRecipeChoice(choice)) return;
                    ProductionQueue.get().disableRecipe(step);
                    refreshDisabledRecipes(choice.entry);
                    showToast(RtsI18n.zhEn("已停用，可在“已停用的配方”中恢复",
                            "Recipe disabled in this world. Restore it under Disabled."));
                }));
    }

    private void openDisabledRecipes(ProductionQueue.QueueEntry entry, int x, int y) {
        cancelRecipeChoices();
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        ProductionQueue.get().disabledRecipes().entries().forEach((signature, saved) ->
                options.add(new LiquidWidgets.MenuOption(
                        RtsI18n.zhEn("恢复 · ", "Restore · ") + saved.name + " · " + RtsI18n.machineName(saved.machine),
                        saved.ingredients, null, false, false, false, () -> {
                            ProductionQueue.get().restoreRecipe(signature);
                            refreshDisabledRecipes(entry);
                            showToast(RtsI18n.zhEn("已恢复配方 · ", "Restored · ") + saved.name);
                        })));
        ui.openContextMenu("craft_disabled", x, y, RtsI18n.zhEn("已停用的配方 · 点击恢复",
                "Disabled in this world · Click to restore"), options);
    }

    private void refreshDisabledRecipes(ProductionQueue.QueueEntry entry) {
        ui.closePopup();
        cancelRecipeChoices();
        collapsedTreePaths.clear();
        lastSnapshotMs = 0L;
        CraftingUiApi.get().requestQueuePreview();
    }


    private void applyDiagnosticChoice(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        ui.closePopup();
        cancelRecipeChoices();
        choice.entry.setRoutePin(choice.item, pin);
        refreshRoute(choice.entry);
    }

    private void refreshRoute(ProductionQueue.QueueEntry row) {
        ProductionQueue.get().invalidateAfter(row);
        CraftingUiApi.get().requestQueuePreview();
        collapsedTreePaths.clear();
        ui.setScrollOffset("craft_tree_nodes", 0);
        lastSnapshotMs = 0L;
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        commander.tick();
        overlays.tick();
        if (closeAfterToolChoice && !overlays.isOpen()) {
            closeAfterToolChoice = false;
            requestAnimatedClose();
        }
        recipes.tick();
        updateRecipeChoices();
    }

    private void updateRecipeChoices() {
        if (!waitingForChoiceScan && recipeChoices == null) return;
        if (!ui.isPopupOpen(RECIPE_CHOICE_MENU)) {
            cancelRecipeChoices();
            return;
        }
        RecipeChoiceContext choice = recipeChoice;
        if (!checkRecipeChoice(choice)) return;
        if (waitingForChoiceScan && !ClientWarmupManager.get().isStationScanPending()) {
            waitingForChoiceScan = false;
            CraftingUiApi.RecipeChoices checked = CraftingUiApi.get().previewRecipeChoices(
                    choice.entry, choice.displayed, choice.node, false);
            if (checked != recipeChoices) {
                recipeChoiceOptions.subList(0, recipeChoiceOptions.size() - 1).clear();
                displayedChoices = 0;
                recipeChoices = checked;
            }
        }
        if (recipeChoices == null) return;
        // 先读完成标志再取结果，避免漏掉后台刚发布的最后一条。
        boolean finished = recipeChoices.finished && !waitingForChoiceScan;
        while (displayedChoices < recipeChoices.ready.size()) {
            ProductionPlan.PlannedStage stage = recipeChoices.ready.get(displayedChoices++);
            if (recipeChoiceProcess != null && !recipeChoiceProcess.equals(TreeProcess.of(stage.recipe))) continue;
            final String pin = PinnedRecipeSpec.encodeMenuChoice(stage.recipe, stage);
            boolean current = choice.node.recipe != null && PinnedRecipeSpec.matchesExactRecipe(choice.node.recipe, pin);
            recipeChoiceOptions.add(recipeChoiceOptions.size() - 1, LiquidWidgets.MenuOption.recipe(
                    RecipeMenuRow.of(stage.recipe, stage), current, () -> pickRecipeChoice(choice, pin)));
        }
        if (finished) {
            recipeChoiceOptions.remove(recipeChoiceOptions.size() - 1);
            if (recipeChoices.failed || recipeChoiceOptions.isEmpty()) {
                String message = recipeChoices.failed ? RtsI18n.zhEn("查询中断，请重新右键", "Search interrupted; reopen to retry")
                        : RtsI18n.zhEn("没有能用现有材料和机器合成的配方", "No feasible recipes with current stock and stations");
                recipeChoiceOptions.add(LiquidWidgets.MenuOption.item(message, false, null));
                if (!recipeChoices.failed) {
                    List<ProductionPlan.MissingRequirement> gaps = choice.node == choice.displayed.rootTree
                            ? choice.displayed.missing : ProductionPlanner.collectLeafMissingRequirements(choice.node);
                    for (ProductionPlan.MissingRequirement gap : gaps) {
                        if (gap.item == null) continue;
                        String label = gap.stationMissing ? gap.reason : RtsI18n.zhEn("缺少 ", "Missing ")
                                + gap.item.displayName + " ×" + gap.missingCount;
                        recipeChoiceOptions.add(LiquidWidgets.MenuOption.item(label, false, null));
                    }
                }
            }
            cancelRecipeChoices();
        }
    }

    @Override
    public void onGuiClosed() {
        lastLocation = new Location(route, aiSubTab, craftSubTab, showTreeGraph, bpSubTab,
                workAreaPage.selectedTab(), extraPages.specialTab, extraPages.oreTab,
                extraPages.crackerObsTab, extraPages.worldSubTab);
        recipes.commit();
        recipes.close();
        dividers.finish();
        commander.release();
        overlays.dispose();
        terminal.leave();
        terminal.returnHeld();
        extraPages.flushCropStats();
        extraPages.saveExploration();
        terminal.cancelReview();
        recipeCanvas.release();
        ui.closePopup();
        cancelRecipeChoices();
        super.onGuiClosed();
        // 关闭 RTS 指挥台界面时，若当前 openContainer 仍为虚拟 RtsDummyContainer，则安全恢复为原版 inventoryContainer，防止槽位错位
        HeadlessContainerHelper.restorePlayerContainerOnRtsScreenClosed(this.mc, this.inventorySlots);
        ui.releaseImeFocus();
        Keyboard.enableRepeatEvents(false);
        transitionOpened = false;
        closing = false;
        resizingShellWidth = false;
        CommanderIslandTransition.abort();
    }

    /** 启动 MuoniumPlayer 风格的折叠动画，将窗口平滑收回至顶部居中的灵动岛胶囊。 */
    public void requestAnimatedClose() {
        if (closing || !terminal.returnHeld()) return;
        ui.closePopup();
        ui.releaseImeFocus();
        if (overlays.isOpen()) {
            overlays.close(ui);
        }
        closing = true;
        UiScaleFrame.update(this.mc);
        CommanderIslandTransition.close(UiScaleFrame.width());
    }

    /** 在展开/收起形态过渡处于紧凑胶囊阶段时返回 true，防止 NEI 3D 物品图标悬空脱节。 */
    public boolean shouldHideNeiForTransition() {
        return closing || (CommanderIslandTransition.isRunning()
                && CommanderIslandTransition.currentSample().contentAlpha < 0.78);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    /** 返回指挥台外壳在 MC GUI 坐标系下的边界 {@code [guiLeft, guiTop, xSize, ySize]}，供 NEI 槽位避让使用。 */
    public int[] getPanelBoundsMc() {
        return new int[] { this.guiLeft, this.guiTop, this.xSize, this.ySize };
    }

    /** 供 {@link com.gtnhrts.compat.nei.RtsNeiGuiHandler} 在 Minecraft GUI 缩放坐标系下调用的遮挡判定。 */
    public boolean isPointInRtsPanel(int mcMouseX, int mcMouseY) {
        return mcMouseX >= this.guiLeft && mcMouseX < this.guiLeft + this.xSize
                && mcMouseY >= this.guiTop && mcMouseY < this.guiTop + this.ySize;
    }

    /** 若模态窗展开，返回其在 MC GUI 坐标系下的边界 {@code [x, y, w, h]}，供 NEI {@code hideItemPanelSlot} 精确避让。 */
    public int[] getOverlayAvoidRectMc() {
        return overlays.avoidRect(this);
    }

    public void onQueueMutatedFromNei() {
        onQueueMutatedFromNei(zhEn("已加入队列", "Added to queue"));
    }

    public void onQueueMutatedFromNei(String message) {
        lastSnapshotMs = 0L;
        showToast(message);
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack) {
        openQuantityPicker(key, stack, null);
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack, String pinnedMachineId) {
        overlays.openQuantityPicker(ui, key, stack, pinnedMachineId, new Runnable() {
            @Override
            public void run() {
                lastSnapshotMs = 0L;
            }
        });
        if (craftingDesk() && key != null && pinnedMachineId == null) {
            overlays.setQuantityReview(qty -> terminal.review(key, qty));
        }
    }

    void showReview(TerminalReview review) {
        navigate(Route.INVENTORY);
        terminal.review(review);
        commander.invalidate();
    }

    public boolean holdingTerminalStack() {
        return terminal.carrying();
    }

    public boolean isModalOpen() {
        return overlays.isOpen() || holdingTerminalStack();
    }

    /** 由 {@link NeiBridge} 在 NEI LayoutManager 抢占 R/U/A/O/Backspace 之前直接分发的模态窗按键路由。 */
    public boolean handleModalKeyTyped(char typedChar, int keyCode) {
        if (holdingTerminalStack()) {
            if (keyCode == Keyboard.KEY_ESCAPE || keyCode == mc.gameSettings.keyBindInventory.getKeyCode())
                terminal.returnHeld();
            return true;
        }
        if (!overlays.isOpen()) return false;
        if (overlays.handleKeyTyped(ui, typedChar, keyCode, new Consumer<String>() {
            @Override public void accept(String s) { showToast(s); }
        })) {
            return true;
        }
        if (keyCode == Keyboard.KEY_ESCAPE) {
            overlays.close(ui);
        }
        return true;
    }

    /** 由 {@link NeiBridge} 直接分发的模态窗点击路由（绝不回调 {@code super.mouseClicked}，零递归隐患）。 */
    public boolean handleModalMouseClicked(int mouseX, int mouseY, int button) {
        if (!isModalOpen()) return false;
        if (closing || CommanderIslandTransition.isRunning()) return true;
        UiScaleFrame.update(this.mc);
        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);
        if (holdingTerminalStack()) terminal.placeHeld(vmx, vmy, button);
        else overlays.click(ui, vmx, vmy, button);
        NeiBridge.clearNeiTextFocus();
        lastSnapshotMs = 0L;
        return true;
    }

    public boolean hasFocusedInput() {
        return ui.getFocusedInputId() != null || isModalOpen();
    }

    /**
     * 当鼠标悬停在右侧 NEI 物品面板上但控制台输入框处于聚焦状态时，由 {@link NeiBridge}
     * 在 NEI LayoutManager / FindIt 抢占 R/U/A/T/O/Backspace 之前直接分发的聚焦按键路由。
     */
    public boolean handleFocusedInputKeyTyped(char typedChar, int keyCode) {
        if (isModalOpen()) {
            return handleModalKeyTyped(typedChar, keyCode);
        }
        if (ui.hasFocusedInput() && ui.handleKeyTyped(typedChar, keyCode)) {
            lastSnapshotMs = 0L;
            return true;
        }
        return false;
    }

    public void navigate(Route target) { navigate(target, true); }

    private void navigate(Route target, boolean record) {
        if (target == null) return;
        if (target == Route.LINES) {
            workAreaPage.open("areas");
            target = Route.STORAGE;
        }
        if (target == route && target != Route.INVENTORY) return;
        if (inTree()) recipes.commit();
        if (target == Route.INVENTORY || target == Route.CRAFTING || target == Route.QUEUE) craftSubTab = "queue";
        terminal.cancelReview();
        ui.setFocusedInputId(null);
        ui.closePopup();
        commander.invalidate();
        if (target == route) return;
        this.route = target;
        this.lastSnapshotMs = 0;
        this.stageScroll = 0;
        if (target == Route.STORAGE) this.slowRefreshStep = 0;
        else if (target == Route.BLUEPRINTS) this.slowRefreshStep = 1;
        else if (target == Route.ORESIM) this.slowRefreshStep = 3;
        if (!record) return;
        while (history.size() > histIdx + 1) history.remove(history.size() - 1);
        history.add(target);
        histIdx = history.size() - 1;
    }

    void showToast(String msg) {
        if (msg == null || msg.trim().isEmpty()) return;
        this.toastText = msg.trim();
        this.toastUntilMs = System.currentTimeMillis() + 3000L;
    }

    private void computeShellBounds() {
        UiScaleFrame.update(this.mc);
        int vw = UiScaleFrame.widthInt();
        int vh = UiScaleFrame.heightInt();
        boolean neiActive = NeiBridge.isCommanderNeiActive();

        double targetBlend = neiActive ? 1.0 : 0.0;
        if (neiLayoutBlend < 0.0) {
            neiLayoutBlend = targetBlend;
        } else {
            neiLayoutBlend = ui.approach(neiLayoutBlend, targetBlend, 15.0);
        }

        CommanderLayout.ShellBounds bounds = CommanderLayout.computeShellBounds(
                vw, vh, this.width, this.height, neiActive, RtsConfig.uiCommanderWidthPercent, neiLayoutBlend);
        this.shellX = bounds.shellX();
        this.shellY = bounds.shellY();
        this.shellW = bounds.shellW();
        this.shellH = bounds.shellH();
        this.guiLeft = bounds.guiLeft();
        this.guiTop = bounds.guiTop();
        this.xSize = bounds.xSize();
        this.ySize = bounds.ySize();

        int layoutHash = ((this.guiLeft * 31 + this.guiTop) * 31 + this.xSize) * 31 + this.ySize * 7 + (neiActive ? 1 : 0);
        if (layoutHash != lastNeiLayoutHash) {
            lastNeiLayoutHash = layoutHash;
            NeiBridge.refreshLayout(this);
        }
    }

    private int headerHeight() {
        return new CommanderBounds(shellX, shellY, shellW, shellH).headerHeight();
    }

    private int hitShellResizeEdge(int vmx, int vmy) {
        if (RtsConfig.uiLayoutLocked || dividers.dragging() || !NeiBridge.isCommanderNeiActive() || isModalOpen() || ui.isPopupOpen()) {
            return 0;
        }
        if (vmy < shellY + headerHeight() + 12 || vmy > shellY + shellH - 20) {
            return 0;
        }
        if (Math.abs(vmx - shellX) <= SHELL_EDGE_GRIP_PX) return -1;
        if (Math.abs(vmx - (shellX + shellW)) <= SHELL_EDGE_GRIP_PX) return 1;
        return 0;
    }

    private void renderEdgeResizeGrips(int vmx, int vmy, RtsTheme.Palette pal) {
        if (RtsConfig.uiLayoutLocked || dividers.dragging() || !NeiBridge.isCommanderNeiActive() || isModalOpen() || ui.isPopupOpen()) {
            return;
        }
        int hoverEdge = hitShellResizeEdge(vmx, vmy);
        int bodyTop = shellY + headerHeight();
        int bodyH = Math.max(80, shellH - headerHeight());
        int idleH = Math.min(44, Math.max(28, bodyH / 11));
        int activeH = Math.min(76, Math.max(44, bodyH / 6));

        boolean leftHot = resizingShellWidth || hoverEdge == -1;
        boolean rightHot = resizingShellWidth || hoverEdge == 1;

        int lh = leftHot ? activeH : idleH;
        int ly = bodyTop + (bodyH - lh) / 2;
        int lCol = resizingShellWidth ? pal.accent
                : (leftHot ? RtsTheme.withAlpha(pal.accent, 0.88f) : RtsTheme.withAlpha(pal.muted, 0.42f));
        LiquidGlassRenderer.drawRoundedRect(shellX - (leftHot ? 5.0 : 4.0), ly, leftHot ? 4.0 : 3.0, lh, 2.0, lCol);

        int rh = rightHot ? activeH : idleH;
        int ry = bodyTop + (bodyH - rh) / 2;
        int rCol = resizingShellWidth ? pal.accent
                : (rightHot ? RtsTheme.withAlpha(pal.accent, 0.88f) : RtsTheme.withAlpha(pal.muted, 0.42f));
        LiquidGlassRenderer.drawRoundedRect(shellX + shellW + 1.0, ry, rightHot ? 4.0 : 3.0, rh, 2.0, rCol);

        if (!resizingShellWidth && hoverEdge != 0) {
            ui.deferTooltip(
                    RtsI18n.zhEn("拖动调整窗口宽度 (" + RtsConfig.uiCommanderWidthPercent + "%)",
                            "Drag to resize window (" + RtsConfig.uiCommanderWidthPercent + "%)"),
                    RtsI18n.zhEn("左右原生 NEI 会自动缩放 · 双击还原默认宽度",
                            "Native left/right NEI scales automatically · Double-click to reset"),
                    vmx, vmy);
        }
    }

    @Override
    public void drawDefaultBackground() {
        // 还原原版玩家容器界面的背景暗化层，让左右原生 NEI 与液态玻璃外壳清晰醒目
        float dim = 1.0f;
        if (CommanderIslandTransition.isRunning()) {
            dim = (float) Math.max(0.0, Math.min(1.0, CommanderIslandTransition.currentSample().contentAlpha));
        }
        if (dim <= 0.01f) return;
        int topAlpha = Math.round(0xB4 * dim);
        int botAlpha = Math.round(0xCC * dim);
        this.drawGradientRect(0, 0, this.width, this.height,
                (topAlpha << 24) | 0x0C1018, (botAlpha << 24) | 0x080B12);
    }

    @Override
    protected void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        if (dividers.dragging() && (!Mouse.isButtonDown(0) || (!craftingDesk() && !queuePage()) || isModalOpen())) dividers.finish();
        if (resizingShellWidth) {
            if (Mouse.isButtonDown(0)) {
                UiScaleFrame.update(this.mc);
                int dragX = UiScaleFrame.fromMcGuiX(mouseX, this.width);
                int nextPct = CommanderLayout.widthPercentFromEdgeDrag(UiScaleFrame.widthInt(), dragX);
                if (nextPct != RtsConfig.uiCommanderWidthPercent) {
                    RtsConfig.uiCommanderWidthPercent = nextPct;
                }
            } else {
                resizingShellWidth = false;
                RtsConfig.save();
            }
        }
        computeShellBounds();

        // 确保过渡动画期间的 NEI 绘制代理就位（不再剥离或重绘任何原生 NEI 控件）
        NeiBridge.prepareCommanderRender(this, mouseX, mouseY);

        // 在绘制液态玻璃主外壳之前，先行捕获实时背景
        LiquidGlassRenderer.captureBackdropIfNeeded(this.mc, false);

        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);

        UiScaleFrame.begin(this.mc);
        try {
            RtsTheme.Palette pal = CommanderSkin.palette();
            boolean animating = CommanderIslandTransition.isRunning();
            PlayerIslandMotion.Sample motion = CommanderIslandTransition.currentSample();

            // 窗口动画只控制外壳。面板布局、命中与裁剪共用同一套坐标。
            if (!animating) {
                renderCommander(vmx, vmy, partialTicks);
                renderEdgeResizeGrips(vmx, vmy, pal);
            } else {
                double sx = motion.x;
                double sy = motion.y;
                double sw = motion.width;
                double sh = motion.height;
                double sr = motion.radius;
                // 从灵动岛展开或收回灵动岛的全程中，从第 0 帧起保持主表面可见
                CommanderSkin.window(pal, sx, sy, sw, sh, 0);

                // 复刻 PlayerIslandTransition 展开阶段的顶边高光脉冲
                if (CommanderIslandTransition.isOpening()) {
                    double reveal = Math.sin(Math.PI * Math.max(0.0, Math.min(1.0, motion.contentAlpha)));
                    double inset = sr + 2.0;
                    double span = Math.max(0.0, sw - inset * 2.0);
                    if (span > 1.0 && reveal > 0.01) {
                        int hiAlpha = Math.max(0, Math.min(255, (int) Math.round(reveal * 42.0)));
                        LiquidGlassRenderer.drawRoundedRect(sx + inset, sy + 0.8, span, 0.8, 0.4, (hiAlpha << 24) | 0xFFFFFF);
                    }
                }

                // 当内容不透明度低于 7.5% 时跳过内部绘制；否则裁剪至变形表面内并同步执行缩放与淡入淡出！
                if (motion.contentAlpha > 0.075) {
                    float cAlpha = (float) Math.max(0.0, Math.min(1.0, motion.contentAlpha));
                    LiquidGlassRenderer.pushClip(this.mc, sx, sy, sw, sh);
                    LiquidGlassRenderer.pushAlpha(cAlpha);
                    GL11.glPushMatrix();
                    try {
                        GL11.glTranslatef((float) motion.surfaceCenterX, (float) motion.surfaceCenterY, 0.0f);
                        GL11.glScalef((float) motion.contentScale, (float) motion.contentScale, 1.0f);
                        GL11.glTranslatef((float) -motion.targetCenterX, (float) -motion.targetCenterY, 0.0f);
                        renderCommander(vmx, vmy, partialTicks);
                    } finally {
                        GL11.glPopMatrix();
                        LiquidGlassRenderer.popAlpha();
                        LiquidGlassRenderer.popClip();
                    }
                }
            }
        } finally {
            UiScaleFrame.end();
        }
    }

    private int pointerX, pointerY;
    int pointerX() { return pointerX; }
    int pointerY() { return pointerY; }
    private record ViewKey(Route route, String tab, String lang, boolean search, boolean task, boolean combined,
                           Object content, CommanderBounds dock) {}

    private Object craftingSide;
    private boolean inventoryVisible, recipesVisible;
    private final TerminalDividers dividers = new TerminalDividers();
    private CraftingLayout desk;

    int slotPitch() { return InventoryLayout.slotPitch(UiScaleFrame.widthInt(), width); }

    private boolean inTree() { return route == Route.QUEUE && "tree".equals(craftSubTab); }

    private boolean queuePage() {
        return route == Route.QUEUE && RtsConfig.uiCombinedTerminal && !inTree();
    }

    private boolean craftingDesk() {
        return route == Route.INVENTORY || route == Route.CRAFTING || route == Route.QUEUE && !inTree() && !queuePage();
    }

    void focusQueue() {
        navigate(Route.QUEUE);
        craftSubTab = "queue";
        ui.setFocusedInputId(null);
        refreshView();
    }

    void focusRecipe() {
        navigate(Route.CRAFTING);
        board.back();
        ui.setFocusedInputId(null);
        refreshView();
    }

    void findPattern() {
        openCraftingSubTab("patterns");
        terminal.patterns().focusSearch();
    }

    private Object prepareCrafting(CraftingLayout layout) {
        // The inventory is a real container. Hold the other column still during a pick/place sequence.
        if (recipesVisible && (craftingSide == null || !holdingTerminalStack()))
            craftingSide = RtsConfig.uiCombinedTerminal ? terminal.patterns().prepare()
                    : List.of(board.queueLayoutKey(), terminal.patterns().prepare());
        Object left = inventoryVisible ? terminal.prepare(inCraftSearch, isModalOpen(), layout.inventory()) : false;
        Object right = terminal.reviewing() ? terminal.prepareReview() : recipesVisible ? craftingSide : false;
        return List.of(layout, left, right, RtsConfig.uiQueueRows);
    }

    private void buildCrafting(CommanderWidgets k, CraftingLayout layout) {
        if (layout.switcher() != null && !terminal.reviewing()) {
            k.tabs(layout.switcher(), new String[]{zhEn("库存", "Inventory"), zhEn("样板", "Patterns")},
                    new RtsIcons.Icon[]{RtsIcons.Icon.STORAGE, RtsIcons.Icon.CRAFTING}, route == Route.INVENTORY ? 0 : 1,
                    index -> navigate(index == 0 ? Route.INVENTORY : Route.CRAFTING));
        }
        if (inventoryVisible) terminal.build(k, inCraftSearch, dividers);
        if (layout.divider() != null) dividers.columns(k, layout);
        if (terminal.reviewing()) terminal.buildReview(k, layout.sideBySide() ? layout.recipes() : k.body);
        else if (recipesVisible && RtsConfig.uiCombinedTerminal) terminal.patterns().build(k, layout.recipes(), true);
        else if (recipesVisible) board.build(k, layout.recipes(), terminal.patterns(), dividers);
    }

    private void renderCommander(int mx, int my, float partial) {
        interiorRenderedThisFrame = true;
        boolean find = inGlobalSearch != null && inGlobalSearch.id.equals(ui.getFocusedInputId());
        boolean active = cachedActiveJob != null && cachedActiveJob.active || TaskManager.get().isAutoControlActive();
        pointerX = mx;
        pointerY = my;
        var bounds = new CommanderBounds(shellX, shellY, shellW, shellH);
        var body = bounds.body();
        var layout = craftingDesk() ? CraftingLayout.page(body, RtsConfig.uiCombinedTerminal,
                RtsConfig.uiTerminalSplit, route == Route.INVENTORY) : null;
        desk = layout;
        CommanderBounds dock = layout != null && overlays.isQuantityPickerOpen() ? layout.orderPanel() : null;
        inventoryVisible = layout != null && layout.inventory() != null && (layout.sideBySide() || !terminal.reviewing());
        recipesVisible = layout != null && layout.recipes() != null && !terminal.reviewing() && dock == null;
        overlays.dock(dock == null ? null : dock.move(shellX, shellY));
        if (!inventoryVisible) terminal.leave();
        Object page = switch (route) {
            case INVENTORY, CRAFTING -> prepareCrafting(layout);
            case QUEUE -> inTree() ? recipes.view(treeMissingOnly, showTreeGraph, collapsedTreePaths)
                    : queuePage() ? board.queueLayoutKey() : prepareCrafting(layout);
            case STORAGE, LINES -> workAreaPage.prepare(mx, my, bounds.w() - 2 * bounds.pad());
            case HOME -> List.of(board.layoutKey(), dashboard.layoutKey(cachedGlobalStatus.hasRecoverableJob,
                    cachedGlobalStatus.recoverableSummary));
            default -> null;
        };
        var view = new ViewKey(route, craftSubTab, RtsI18n.activeLanguageCode(), find, active, RtsConfig.uiCombinedTerminal, page, dock);
        commander.render(this, ui, bounds, view, mx, my, partial, k -> {
            dividers.begin();
            buildNavigation(k, find, active);
            if (route == Route.HOME) dashboard.build(k, board, station -> {
                workAreaPage.locate(station.station);
                navigate(Route.STORAGE);
            }, () -> {
                openStorageSubTab("machines");
                navigate(Route.STORAGE);
            }, () -> homeQuickControls(pointerX, pointerY, true));
            else if (queuePage()) board.build(k, k.body, null, dividers);
            else if (layout != null) buildCrafting(k, layout);
            else if (route == Route.STORAGE || route == Route.LINES) workAreaPage.build(k);
            else if (page instanceof RecipeWorkspace.View tree) buildRecipeWorkspace(k, tree);
            else if (route == Route.TOOLS) tools.build(k, this::navigate, commander::invalidate, this::showToast);
            else k.content(k.body, this::renderStage);
        });
    }

    private void buildRecipeWorkspace(CommanderWidgets k, RecipeWorkspace.View view) {
        var row = view.order();
        var plan = view.plan();
        if (row == null || plan == null || plan.rootTree == null) {
            recipes.empty(k, view);
            return;
        }
        Runnable start = null;
        if (!view.pending() && !TaskManager.get().isExecutingEntry(row)) {
            if (view.diagnostic()) start = () -> {
                if (ProductionQueue.get().getLastDiagnosticEntry() != row) return;
                int index = ProductionQueue.get().restoreDiagnosticEntry(row);
                if (index >= 0) showToast(RtsUiApi.crafting().startQueueEntry(index).message);
                refreshView();
            };
            else if (plan.success || view.locked()) start = () -> {
                recipes.commit();
                for (var item : RtsUiApi.crafting().getQueueEntries()) {
                    if (row.entryId.equals(item.entryId)) { startEntry(item); return; }
                }
            };
        }
        recipes.build(k, recipeCanvas, (x, y, width, height, mx, my) -> {
            recipeCanvas.options(width < k.body.w(), view.locked() || view.pending() ? null
                    : node -> cycleRecipe(new RecipeChoiceContext(row, plan, node)));
            Consumer<RecipeTreeNode> pick = view.stalePlan()
                    ? node -> showToast(zhEn("正在更新合成树，请稍候", "Updating recipe tree…"))
                    : node -> openRecipeChoices(row, plan, node, mx, my, true);
            Consumer<RecipeTreeNode> pickProcess = view.stalePlan()
                    ? node -> showToast(zhEn("正在更新合成树，请稍候", "Updating recipe tree…"))
                    : node -> openProcessChoices(new RecipeChoiceContext(row, plan, node), mx, my);
            recipeCanvas.draw(mc, row, plan, collapsedTreePaths, treeMissingOnly, x, y, width, height, mx, my,
                    view.pending(), pick, pickProcess);
        }, () -> openCraftingSubTab("queue"), () -> recipeActions(view), start);
    }

    private void cycleRecipe(RecipeChoiceContext choice) {
        if (!checkRecipeChoice(choice)) return;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            showToast(zhEn("正在读取配方，请稍后再试", "Recipes are loading"));
            return;
        }
        var available = ProductionPlanner.diagnosticRecipeChoices(choice.item, source);
        if (available.isEmpty()) {
            showToast(zhEn("没有其他配方", "No other recipes"));
            return;
        }
        int selected = -1;
        for (int i = 0; i < available.size(); i++) {
            if (PinnedRecipeSpec.matchesExactRecipe(choice.node.recipe.physical(), PinnedRecipeSpec.encodeMenuChoice(available.get(i), null))) {
                selected = i;
                break;
            }
        }
        if (selected == 0 && available.size() == 1) {
            showToast(zhEn("只有这一种配方", "Only one recipe"));
            return;
        }
        var next = available.get((selected + 1) % available.size());
        applyDiagnosticChoice(choice, PinnedRecipeSpec.encodeMenuChoice(next, null));
        showToast(zhEn("这次用 ", "Using for this order · ") + RtsI18n.machineName(next.machineId));
    }

    private void recipeActions(RecipeWorkspace.View view) {
        var row = view.order();
        var plan = view.plan();
        List<LiquidWidgets.MenuOption> actions = new ArrayList<>();
        actions.add(LiquidWidgets.MenuOption.item(zhEn("只看缺料", "Missing only"), treeMissingOnly,
                () -> { treeMissingOnly = !treeMissingOnly; ui.setScrollOffset("craft_tree_nodes", 0); refreshView(); }));
        actions.add(LiquidWidgets.MenuOption.item(showTreeGraph ? zhEn("列表显示", "Show list")
                : zhEn("查看合成树", "Show tree"), false, () -> { showTreeGraph = !showTreeGraph; refreshView(); }));
        if (!showTreeGraph) {
            boolean fold = collapsedTreePaths.isEmpty();
            actions.add(LiquidWidgets.MenuOption.item(fold ? zhEn("收起子分支", "Collapse branches")
                    : zhEn("全部展开", "Expand all"), false, () -> {
                if (fold) {
                    for (var node : TreeFilterPolicy.flattenTree(plan.rootTree, java.util.Set.of(), false))
                        if (node.expandable && node.depth > 0) collapsedTreePaths.add(node.path);
                } else collapsedTreePaths.clear();
                refreshView();
            }));
        }
        actions.add(LiquidWidgets.MenuOption.item(zhEn("刷新附近设备并重算队列", "Refresh devices and replan"), false, this::replanQueue));
        if (!view.pending() && !TaskManager.get().isExecutingEntry(row) && !row.isToolUpgrade()
                && plan != null && plan.rootTree != null) {
            var choice = new RecipeChoiceContext(row, plan, plan.rootTree);
            actions.add(LiquidWidgets.MenuOption.item(zhEn("保存为样板", "Save pattern"), false,
                    () -> savePattern(choice, null)));
        }
        if (!ProductionQueue.get().disabledRecipes().entries().isEmpty())
            actions.add(LiquidWidgets.MenuOption.item(zhEn("已停用的配方", "Disabled recipes"), false,
                    () -> openDisabledRecipes(row, pointerX, pointerY)));
        if (view.diagnostic()) actions.add(LiquidWidgets.MenuOption.item(zhEn("关闭检查结果", "Dismiss diagnosis"), false,
                () -> { ProductionQueue.get().clearLastDiagnosticPlan(); refreshView(); }));
        ui.openContextMenu("tree_options", pointerX, pointerY, zhEn("合成树", "Recipe tree"), actions);
    }

    private void buildNavigation(CommanderWidgets k, boolean search, boolean active) {
        var h = k.header.inset(k.pad, 0);
        int size = Math.min(34, Math.min(h.h(), Math.max(20, h.w() / 14)));
        int gap = Math.max(1, k.pad / 3);
        int control = size + gap;
        var close = h.right(size).inset(0, (h.h() - size) / 2);
        var settings = close.move(-control, 0);
        var theme = close.move(-control * 2, 0);
        boolean wide = h.w() >= 620;
        int searchWidth = wide ? 76 : size;
        var searchBtn = new CommanderBounds(theme.x() - gap - searchWidth, theme.y(), searchWidth, theme.h());
        var lock = theme.move(-control - searchWidth - gap, 0);
        var taskBtn = lock.move(-control, 0);
        boolean locked = RtsConfig.uiLayoutLocked;
        k.icon(lock, locked ? RtsIcons.Icon.LOCK : RtsIcons.Icon.UNLOCK,
                locked ? zhEn("解锁布局", "Unlock layout") : zhEn("锁定布局 · 拖动分隔线调整，双击还原",
                        "Lock layout · Drag dividers to resize, double-click to reset"), () -> {
                    RtsConfig.uiLayoutLocked = !RtsConfig.uiLayoutLocked;
                    commander.invalidate();
                    RtsConfig.save();
                });
        k.icon(close, RtsIcons.Icon.CLOSE, zhEn("关闭", "Close"), this::requestAnimatedClose);
        k.icon(settings, RtsIcons.Icon.SETTINGS, zhEn("设置", "Settings") + " · " + RtsUiApi.get().getModVersion(), this::openSettingsModal);
        k.icon(theme, k.colors.dark ? RtsIcons.Icon.SUN : RtsIcons.Icon.MOON,
                k.colors.dark ? zhEn("切换浅色", "Light mode") : zhEn("切换深色", "Dark mode"),
                () -> RtsTheme.select(k.colors.dark ? "trm-light" : "trm-dark"));
        k.button(searchBtn, wide ? zhEn("⌘ 全局", "⌘ Global") : "⌘", null, CommanderWidgets.Style.TEXT,
                zhEn("搜索页面、设备、矿脉或物品", "Search pages, devices, veins or items"),
                () -> ui.setFocusedInputId(inGlobalSearch.id));
        if (active) k.icon(taskBtn, RtsIcons.Icon.LIST, zhEn("当前任务", "Current task"),
                () -> taskControls(k.window.x() + taskBtn.x(), k.window.y() + taskBtn.bottom()));
        var left = h.left((active ? taskBtn : lock).x() - h.x() - gap);
        if (search) {
            k.content(left.inset(0, 3), (x, y, w, height, mx, my) -> drawGlobalSearchBox(x, y, w, height));
            return;
        }
        boolean combined = RtsConfig.uiCombinedTerminal;
        var pages = combined ? Route.COMBINED : Route.PRIMARY;
        int selected = pages.indexOf(route.tab(combined));
        if (selected < 0) selected = pages.indexOf(Route.TOOLS);
        var labels = pages.stream().map(Route::label).toArray(String[]::new);
        int navWidth = Math.min(left.w(), pages.size() * 108);
        var icons = pages.stream().map(r -> r.icon).toArray(RtsIcons.Icon[]::new);
        k.tabs(left.left(navWidth), labels, icons, selected, index -> {
            openPage(pages.get(index));
        });
    }

    private void taskControls(int x, int y) {
        var entries = new ArrayList<LiquidWidgets.MenuOption>();
        var task = TaskManager.get();
        var job = cachedActiveJob;
        if (job != null && job.active) {
            entries.add(LiquidWidgets.MenuOption.action(zhEn("查看任务", "View orders"), RtsIcons.Icon.LIST,
                    false, () -> openCraftingSubTab("queue")));
            boolean pause = !job.isPausedOrSuspended();
            entries.add(LiquidWidgets.MenuOption.action(pause ? zhEn("暂停合成", "Pause") : zhEn("继续合成", "Resume"),
                    pause ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY, false,
                    () -> showToast(task.togglePauseOrStopFromHotkey())));
        }
        entries.add(LiquidWidgets.MenuOption.action(zhEn("停止所有任务", "Stop all tasks"), RtsIcons.Icon.STOP,
                true, () -> showToast(RtsUiApi.get().stopAll(true).message)));
        ui.openContextMenu("task_controls", x, y, zhEn("当前任务", "Current task"), entries);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        long t0 = System.nanoTime();
        interiorRenderedThisFrame = false;
        computeShellBounds();

        // 每帧渲染前推进一次复刻版 MuoniumPlayer 灵动岛至窗口形态过渡时钟
        CommanderIslandTransition.tick(UiScaleFrame.width(), shellX, shellY, shellW, shellH, 20.0);
        if (closing && CommanderIslandTransition.isFinished()) {
            this.mc.displayGuiScreen(null);
            lastDrawNs = System.nanoTime() - t0;
            return;
        }

        String curLang = RtsI18n.activeLanguageCode();
        if (!curLang.equals(lastSyncedLangCode)) {
            lastOmniQuery = "\u0000";
            terminal.invalidate();
            cachedAiMsgCount = -1;
            refreshSnapshotsIfNeeded(true);
            registerOrRefreshInputs(cachedAiConfig);
        } else {
            refreshSnapshotsIfNeeded(false);
        }
        String globalToast = Builder3DHud.pollGlobalToast();
        if (globalToast != null) {
            showToast(globalToast);
        }
        ui.beginFrame();
        recipeCanvas.beginFrame();
        if (!inTree() || isModalOpen() || ui.isPopupOpen())
            recipes.blurBatches();
        ui.setPopupHorizontalBounds(shellX + 8, shellX + shellW - 8);

        // 交由 GuiContainer + GTNH 2.9.0 NEI 绘制主外壳（背景层）+ NEI 物品面板 + 原生悬浮提示
        super.drawScreen(mouseX, mouseY, partialTicks);

        if (CommanderIslandTransition.isRunning()) {
            long frameNs = System.nanoTime() - t0;
            lastDrawNs = frameNs;
            if (interiorRenderedThisFrame && !UiPerfTracker.hasLogged("CommanderScreen")) {
                UiPerfTracker.recordFirstOpen("CommanderScreen", lastInitNanos, frameNs);
            }
            return;
        }

        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);

        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);

        UiScaleFrame.begin(this.mc);
        try {
            RtsTheme.Palette pal = CommanderSkin.palette();
            int vw = UiScaleFrame.widthInt();
            int vh = UiScaleFrame.heightInt();

            // 优先渲染模态面板（如设置窗，用于注册模态层级遮挡边界！）
            overlays.render(this.fontRendererObj, ui, vw, vh, vmx, vmy, new Consumer<String>() {
                @Override public void accept(String s) { showToast(s); }
            });

            // 在设置模态窗之后（确保模态窗操作反馈可见）、顶层下拉框/气泡窗之前渲染平滑 TRM-UI Toast 提示
            // （当任意下拉菜单或气泡窗展开时自动退让隐藏！）
            boolean toastWanted = !toastText.isEmpty() && System.currentTimeMillis() < toastUntilMs && !ui.isPopupOpen();
            toastAnim = ui.approachF(toastAnim, toastWanted ? 1.0f : 0.0f, toastWanted ? 16.0f : 18.0f);
            if (toastAnim > 0.01f && !toastText.isEmpty() && !ui.isPopupOpen()) {
                RtsTrueTypeFont fToast = RtsTrueTypeFont.bold(12.5f);
                int maxTw = Math.max(180, shellW - 64);
                String trimmedToast = fToast.trim(toastText, maxTw - 38);
                int tw = Math.min(maxTw, (int) Math.ceil(fToast.width(trimmedToast)) + 38);
                int tx = shellX + (shellW - tw) / 2;
                int toastBaseY = shellY + shellH - CommanderLayout.FOOTER - 42;
                int ty = (int) Math.round(toastBaseY + (1.0f - toastAnim) * 10.0f);
                if (toastAnim < 0.995f) {
                    LiquidGlassRenderer.pushAlpha(toastAnim);
                    try {
                        drawToastCard(tx, ty, tw, trimmedToast, pal, fToast);
                    } finally {
                        LiquidGlassRenderer.popAlpha();
                    }
                } else {
                    drawToastCard(tx, ty, tw, trimmedToast, pal, fToast);
                }
            }

            // 实时全局搜索全能跳转气泡窗（覆盖路由 / 站点 / 矿脉 / 配方）
            renderGlobalSearchOverlay(vw, vh, vmx, vmy, pal);

            // 顶层 TRM-UI 动画下拉菜单与气泡窗（队列气泡窗、下拉选择器——严格钳制在中央主外壳内部！）
            ui.renderPopups(vw, vh, vmx, vmy);

            // 延迟绘制的图标按钮悬停提示框（绝不被面板或侧边栏裁切遮挡）
            if (!holdingTerminalStack()) ui.renderDeferredTooltip(vw, vh);

            // 三环扩散主题切换波纹
            LiquidGlassRenderer.renderThemeWave(vw, vh);
        } finally {
            UiScaleFrame.end();
            long frameNs = System.nanoTime() - t0;
            lastDrawNs = frameNs;
            if (interiorRenderedThisFrame && !UiPerfTracker.hasLogged("CommanderScreen")) {
                UiPerfTracker.recordFirstOpen("CommanderScreen", lastInitNanos, frameNs);
            }
        }
    }

    private void drawToastCard(int tx, int ty, int tw, String text, RtsTheme.Palette pal, RtsTrueTypeFont fToast) {
        CommanderSkin.panel(pal, tx, ty, tw, 34);
        LiquidGlassRenderer.drawRoundedRect(tx + 8, ty + 9, 3.0, 16.0, 1.5, pal.accent);
        fToast.draw(text, tx + 19, ty + (34 - fToast.height()) * 0.5, pal.ink);
    }

    private void renderGlobalSearchOverlay(int vw, int vh, int mx, int my, RtsTheme.Palette pal) {
        if (inGlobalSearch == null || isModalOpen() || ui.isPopupOpen()) return;
        if (!inGlobalSearch.id.equals(ui.getFocusedInputId())) return;
        final String q = inGlobalSearch.value != null ? inGlobalSearch.value.trim() : "";
        if (q.isEmpty() || globalSearchBoxW < 80) return;

        long now = System.currentTimeMillis();
        if (!q.equals(lastOmniQuery) || (now - lastOmniQueryMs) >= 180L) {
            lastOmniQuery = q;
            lastOmniQueryMs = now;
            cachedOmniHits = buildOmniSearchHits(q);
        }
        List<OmniHit> hits = cachedOmniHits;
        int popW = Math.min(shellW - 22, Math.max(280, Math.min(440, globalSearchBoxW + 80)));
        int minSearchX = shellX + 10;
        int px = Math.max(minSearchX, Math.min(shellX + shellW - popW - 12, globalSearchBoxX));
        int py = globalSearchBoxY + globalSearchBoxH + 6;
        int rowH = 34;
        int count = Math.min(8, hits.size());
        int popH = count == 0 ? 42 : (10 + count * rowH);
        if (py + popH > vh - 12) {
            popH = Math.max(42, vh - 12 - py);
            count = Math.max(0, (popH - 10) / rowH);
        }

        ui.beginSearchOverlay(px, py, popW, popH, mx, my);
        CommanderSkin.window(pal, px, py, popW, popH, 0);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        if (hits.isEmpty() || count == 0) {
            String noHitMsg = RtsI18n.zhEn("没有匹配项，按 Enter 搜索物品",
                    "No matching page/station/vein/recipe (Enter to search items)");
            fSub.drawCentered(fSub.trim(noHitMsg, Math.max(80, popW - 16)), px + popW * 0.5, py + 14, pal.muted);
            return;
        }
        int ry = py + 5;
        for (int i = 0; i < count; i++) {
            final OmniHit h = hits.get(i);
            boolean hov = mx >= px + 5 && mx < px + popW - 5 && my >= ry && my < ry + rowH - 2;
            if (hov) {
                LiquidGlassRenderer.drawRoundedRect(px + 5, ry, popW - 10, rowH - 2, 7.0, pal.trmInkHover());
            }
            int chipW = ui.drawChip(this.fontRendererObj, px + 10, ry + 5, h.categoryBadge, h.badgeTone);
            int tx = px + 16 + chipW;
            int maxW = Math.max(60, (px + popW - 12) - tx);
            fBold.draw(fBold.trim(h.title, maxW), tx, ry + 3, pal.ink);
            fSub.draw(fSub.trim(h.sub, maxW), tx, ry + 18, pal.muted);
            ui.addHit(px + 5, ry, popW - 10, rowH - 2, new Runnable() {
                @Override
                public void run() {
                    clearGlobalSearch();
                    if (h.onSelect != null) h.onSelect.run();
                }
            });
            ry += rowH;
        }
    }

    private void clearGlobalSearch() {
        inGlobalSearch.value = "";
        inGlobalSearch.syncCaret();
        ui.setFocusedInputId(null);
    }

    private List<OmniHit> buildOmniSearchHits(final String rawQuery) {
        List<OmniHit> out = new ArrayList<>(8);
        String ql = rawQuery.toLowerCase(Locale.ROOT);

        // 1. 匹配功能路由
        for (Route r : NAVIGATION) {
            if (out.size() >= 2) break;
            if (GlobalSearchPolicy.matchesRoute(r.name(), r.label + " " + r.labelEn, ql)) {
                out.add(new OmniHit(RtsI18n.zhEn("页面", "Page"), "accent", r.label(),
                        RtsI18n.zhEn("打开页面", "Open page"), new Runnable() {
                    @Override public void run() { openPage(r); }
                }));
            }
        }

        // 2. 匹配已发现的基地工作站
        for (int i = 0; i < cachedStationsSorted.size() && out.size() < 4; i++) {
            final CraftingUiApi.StationSnapshot s = cachedStationsSorted.get(i);
            String stType = formatStationType(s.type);
            if (s.displayName.toLowerCase(Locale.ROOT).contains(ql) || stType.toLowerCase(Locale.ROOT).contains(ql)
                    || RtsPinyinSearch.matchesPinyin(s.displayName, ql) || RtsPinyinSearch.matchesPinyin(stType, ql)) {
                out.add(new OmniHit(RtsI18n.zhEn("设备", "Station"), "ok", s.displayName + " (" + Math.round(s.distanceBlocks) + "m)",
                        stType + " · " + s.pos, new Runnable() {
                            @Override
                            public void run() {
                                workAreaPage.locate(s.station);
                                navigate(Route.STORAGE);
                            }
                        }));
            }
        }

        // 3. 匹配已预测矿脉（当世界种子已知时）
        if (cachedOreStatus != null && cachedOreStatus.hasSeed && out.size() < 6) {
            List<GtnhOreSimulator.VeinSearchResult> veins =
                    RtsUiApi.oresim().findNearestVeins(rawQuery, 16, 2);
            for (int i = 0; i < veins.size() && out.size() < 6; i++) {
                final GtnhOreSimulator.VeinSearchResult vp = veins.get(i);
                out.add(new OmniHit(RtsI18n.zhEn("矿脉", "Vein"), "warn", vp.roll.vein.displayName + " (" + Math.round(vp.distanceBlocks) + "m)",
                        vp.roll.vein.summaryOres(), new Runnable() {
                            @Override
                            public void run() {
                                if (extraPages.inOreQuery != null) {
                                    extraPages.inOreQuery.value = rawQuery;
                                    extraPages.inOreQuery.syncCaret();
                                }
                                extraPages.oreTab = "veins";
                                navigate(Route.ORESIM);
                            }
                        }));
            }
        }

        // 4. 匹配可合成配方与库存物品
        if (out.size() < 8) {
            List<CraftingUiApi.ItemSearchResult> items = RtsUiApi.crafting().searchItems(rawQuery, 8 - out.size());
            for (int i = 0; i < items.size() && out.size() < 8; i++) {
                final CraftingUiApi.ItemSearchResult it = items.get(i);
                out.add(new OmniHit(it.craftable ? RtsI18n.zhEn("配方", "Recipe") : RtsI18n.zhEn("库存", "Stock"),
                        it.craftable ? "accent" : "muted",
                        it.displayName,
                        RtsI18n.zhEn(
                                "库存 " + it.stock + " · " + (it.craftable ? "选择合成数量" : "查看库存"),
                                "Stock " + it.stock + " · " + (it.craftable ? "Click to queue auto-craft" : "Click to search stock")),
                        new Runnable() {
                            @Override
                            public void run() {
                                if (it.craftable) {
                                    openQuantityPicker(it.key, it.iconStack, null);
                                } else {
                                    inCraftSearch.value = rawQuery;
                                    inCraftSearch.syncCaret();
                                    openCraftingSubTab("search");
                                }
                            }
                        }));
            }
        }
        return out;
    }

    private void openPage(Route page) {
        if (page == Route.CRAFTING) openCraftingSubTab("patterns");
        else if (page == Route.QUEUE) openCraftingSubTab("queue");
        else navigate(page);
    }

    private static final Route[] NAVIGATION = {
            Route.HOME, Route.INVENTORY, Route.CRAFTING, Route.QUEUE, Route.STORAGE, Route.TOOLS, Route.BLUEPRINTS,
            Route.SPECIAL, Route.ORESIM, Route.TINKERS, Route.WORLD, Route.AI
    };

    private void drawGlobalSearchBox(int searchX, int cy, int searchW, int h) {
        globalSearchBoxX = searchX;
        globalSearchBoxY = cy;
        globalSearchBoxW = searchW;
        globalSearchBoxH = h;
        inGlobalSearch.onEnter = () -> {
            String query = inGlobalSearch.value.trim();
            if (query.isEmpty()) return;
            clearGlobalSearch();
            for (Route page : NAVIGATION) {
                if (GlobalSearchPolicy.matchesRoute(page.name(), page.label + " " + page.labelEn, query.toLowerCase(Locale.ROOT))) {
                    openPage(page);
                    ui.setFocusedInputId(null);
                    return;
                }
            }
            inCraftSearch.value = query;
            inCraftSearch.syncCaret();
            openCraftingSubTab("search");
            ui.setFocusedInputId(inCraftSearch.id);
        };
        ui.drawTextInput(null, inGlobalSearch, searchX, cy, searchW, h);
    }

    void resumeJob() {
        showToast(RtsUiApi.get().resumeInterruptedJob().message);
        lastSnapshotMs = 0;
    }

    private void toggleBuilding() {
        cachedAutoBuild = RtsUiApi.projection().toggleAutoBuild();
        showToast(cachedAutoBuild ? RtsI18n.zhEn("已开启自动建造", "Auto-build on") : RtsI18n.zhEn("已暂停自动建造", "Auto-build paused"));
        lastSnapshotMs = 0;
    }

    // 队列在菜单打开期间也会变化，操作前按任务 ID 重新定位。
    int indexOfEntry(CraftingUiApi.QueueEntrySnapshot item) {
        var queue = ProductionQueue.get();
        var row = queue.findByEntryId(item.entryId);
        int index = row == null ? -1 : queue.getEntries().indexOf(row);
        if (index < 0) showToast(RtsI18n.zhEn("此任务已移出队列", "Job no longer queued"));
        return index;
    }

    void refreshView() {
        lastSnapshotMs = 0;
        commander.invalidate();
    }

    void startAllOrders() {
        var snapshot = List.copyOf(ProductionQueue.get().getEntries());
        var result = RtsUiApi.crafting().startQueueAll();
        showToast(result.message);
        if (result.ok) saveOutputsOnStart(snapshot);
        refreshView();
    }

    void clearOrders() {
        var before = ProductionQueue.get().getEntries().stream().map(e -> e.entryId).toList();
        String text = zhEn("清空 " + before.size() + " 个任务和已保存的进度？", "Clear all " + before.size() + " orders and their recovery data?");
        confirmClear("clear_queue", text, pointerX, pointerY, () -> {
            if (ProductionQueue.get().getEntries().stream().map(e -> e.entryId).toList().equals(before))
                RtsUiApi.crafting().clearQueue();
            else showToast(zhEn("队列已变化，请重新确认", "The queue changed. Please check again."));
            refreshView();
        });
    }

    void cancelOrder(CraftingUiApi.QueueEntrySnapshot item) {
        if (indexOfEntry(item) < 0) return;
        var row = ProductionQueue.get().findByEntryId(item.entryId);
        Runnable remove = () -> {
            if (indexOfEntry(item) >= 0) RtsUiApi.crafting().removeQueueEntry(item.entryId);
            refreshView();
        };
        if (!TaskManager.get().isQuantityLocked(row)) { remove.run(); return; }
        ui.openContextMenu("cancel_order", pointerX, pointerY, zhEn("取消这项合成任务？", "Cancel this order?"), List.of(
                LiquidWidgets.MenuOption.item(zhEn("返回", "Back"), false, ui::closePopup),
                new LiquidWidgets.MenuOption(zhEn("取消任务", "Cancel order"),
                        inputWarning(), RtsIcons.Icon.STOP,
                        false, false, true, remove)));
    }

    private void saveOutputsOnStart(List<ProductionQueue.QueueEntry> entries) {
        if (RtsConfig.autoSaveManualTreePatternOnStart && !ProductionQueue.get().saveChosenOutputsOnStart(entries)) {
            showToast(zhEn("已开始合成，成品样板未保存", "Crafting started. Could not save the output pattern."));
        }
    }

    void startEntry(CraftingUiApi.QueueEntrySnapshot item) {
        int index = indexOfEntry(item);
        if (index >= 0) {
            ProductionQueue.QueueEntry entry = ProductionQueue.get().findByEntryId(item.entryId);
            UiActionResult res = RtsUiApi.crafting().startQueueEntry(index);
            showToast(res != null ? res.message : "");
            if (res != null && res.ok && entry != null) saveOutputsOnStart(List.of(entry));
        }
        lastSnapshotMs = 0;
    }

    void showEntry(CraftingUiApi.QueueEntrySnapshot item) {
        int index = indexOfEntry(item);
        if (index < 0) return;
        ProductionQueue.get().clearLastDiagnosticPlan();
        RtsUiApi.crafting().setSelectedQueueIndex(index);
        openCraftingSubTab("tree");
    }

    // ======================== 主舞台路由分发器 ========================

    private void renderStage(int x, int y, int w, int h, int mx, int my) {
        extraPages.activeGlobalFilter = inGlobalSearch != null ? inGlobalSearch.value : "";
        final Consumer<String> toast = new Consumer<String>() {
            @Override public void accept(String s) { showToast(s); }
        };
        String routePerfKey = "Route:" + route.name();
        boolean trackRoute = !UiPerfTracker.hasLogged(routePerfKey);
        long rt0 = trackRoute ? System.nanoTime() : 0L;
        switch (route) {
            case AI:         renderAi(x, y, w, h, mx, my); break;
            case BLUEPRINTS: renderBlueprints(x, y, w, h, mx, my); break;
            case SPECIAL:    extraPages.renderSpecial(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast,
                    this::openBuilderScreenForRegionDraft, this::startBinding); break;
            case ORESIM:     extraPages.renderOreSim(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
            case TINKERS:    extraPages.renderTinkers(this.mc, this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
            case WORLD:      extraPages.renderWorld(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
        }
        if (trackRoute) {
            UiPerfTracker.recordFirstOpen(routePerfKey, 0L, System.nanoTime() - rt0);
        }
    }

    void enqueuePattern(HomeDashboard.Pattern item) {
        var queue = ProductionQueue.get();
        if (!item.pin().equals(queue.patternFor(item.key()))) {
            showToast(zhEn("样板已变更，请重新选择", "Pattern changed, select it again"));
            return;
        }
        int amount = HomeStatus.orderSize(item.key());
        int index = queue.addNewEntryWithPinnedRecipe(item.key(), item.icon(), amount, item.pin());
        if (index < 0) return;
        RtsUiApi.crafting().requestQueuePreview(false);
        ui.setScrollOffset("home_queue", index);
        lastSnapshotMs = 0;
        showToast(zhEn("已加入队列 ", "Queued ") + item.key().displayName + " " + HomeStatus.count(item.key(), amount));
    }

    void depositFromHome(int x, int y) {
        ui.runStandalone(x, y, zhEn("存入仓库", "Deposit"), () -> {
            showToast(RtsUiApi.crafting().depositSurplusToChest(6).message);
            lastSnapshotMs = 0;
        });
    }

    void rescanHome() {
        int count = RtsUiApi.crafting().scanStationsAroundPlayer();
        refreshStationsSnapshot();
        lastSnapshotMs = 0;
        showToast(zhEn("发现 " + count + " 个设备", "Found " + count + " stations"));
    }

    private void homeQuickControls(int x, int y, boolean compact) {
        var gs = cachedGlobalStatus;
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        if (compact) {
            options.add(LiquidWidgets.MenuOption.item(zhEn("存入仓库", "Deposit"), false, () -> depositFromHome(x, y)));
            options.add(LiquidWidgets.MenuOption.item(zhEn("重扫附近设备", "Rescan stations"), false, this::rescanHome));
        }
        options.add(new LiquidWidgets.MenuOption(zhEn("矿脉雷达", "Ore radar"),
                zhEn("发现 " + cachedVeinCount + " 处矿脉", cachedVeinCount + " veins found"), Route.ORESIM.icon,
                cachedOreStatus != null && cachedOreStatus.espEnabled, false, false, () -> {
                    var radar = RtsUiApi.oresim();
                    radar.setEspEnabled(!radar.getStatus().espEnabled);
                    lastSnapshotMs = 0;
                }));
        options.add(new LiquidWidgets.MenuOption(zhEn("自动杂交", "Breeding"), gs.cropsStatus, Route.SPECIAL.icon,
                cachedCropsStatus != null && cachedCropsStatus.active, false, false, () -> {
                    var crops = RtsUiApi.crops();
                    if (crops.getStatus().active) crops.stop();
                    else if (extraPages.cropSelection().target.isEmpty() || crops.getZone(extraPages.cropSelection().main) == null) {
                        extraPages.specialTab = "crops";
                        navigate(Route.SPECIAL);
                        showToast(zhEn("请先选择目标作物和主田", "Choose a crop and a main field first"));
                    } else extraPages.startSelectedFarm(this::showToast);
                    lastSnapshotMs = 0;
                }));
        options.add(new LiquidWidgets.MenuOption(zhEn("自动建造", "Auto-build"),
                zhEn("待建 " + gs.queuedProjections + " · 待拆 " + gs.queuedDemolitions,
                        "Build " + gs.queuedProjections + " · Remove " + gs.queuedDemolitions),
                Route.WORLD.icon, cachedAutoBuild, false, false, this::toggleBuilding));
        options.add(new LiquidWidgets.MenuOption(Route.BLUEPRINTS.label() + "  " + cachedBpCount, "Planner  " + cachedPlannerCount,
                Route.BLUEPRINTS.icon, false, true, false, () -> navigate(Route.BLUEPRINTS)));
        ui.openContextMenu("home_quick", x, y, zhEn("快捷开关", "Quick controls"), options);
    }

    private void renderAi(int x, int y, int w, int h, int mx, int my) {
        final AiUiApi ai = RtsUiApi.ai();
        AiUiApi.AiStateSnapshot st = cachedAiState != null ? cachedAiState : ai.getState();
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(18f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(Route.AI.label(), x, y, pal.ink);
        String[] ids = { "chat", "config", "tools", "http" };
        String[] labels = {RtsI18n.zhEn("对话", "Chat"), RtsI18n.zhEn("模型", "Model"),
                RtsI18n.zhEn("工具", "Tools"), RtsI18n.zhEn("本地接口", "Local API")};
        int tab = switch (aiSubTab) { case "config" -> 1; case "tools" -> 2; case "http" -> 3; default -> 0; };
        ui.drawTabs("ai_tabs", x, y + 36, w, 32, labels, tab, mx, my, i -> aiSubTab = ids[i]);
        int by = y + 78;
        int bh = h - 78;
        if (tab != 0) {
            int formW = Math.min(w, "tools".equals(aiSubTab) ? 760 : 560);
            renderAiOptions(x + (w - formW) / 2, by, formW, bh, mx, my, st);
            return;
        }
        ui.icon(x + w - 30, y, 30, RtsIcons.Icon.TRASH, "text", RtsI18n.zhEn("清空对话", "Clear chat"), mx, my,
                () -> confirmClear("clear_chat", RtsI18n.zhEn("清空对话记录？", "Clear chat history?"), mx, my, () -> {
                    ai.clearConversation();
                    lastAiMsgCount = 0;
                    lastSnapshotMs = 0;
                }));
        int leftW = w;
        ui.drawCard(x, by, leftW, bh, false);
        String model = (cachedAiConfig != null ? cachedAiConfig : ai.getConfig()).model;
        String state = st.busy ? RtsI18n.zhEn("执行中…", "Working…") : model.isEmpty() ? RtsI18n.zhEn("选择模型", "Select model") : model;
        ui.drawIconTextButton(x + 12, by + 6, Math.min(w - 24, (int) fBold.width(state) + 46), 28,
                RtsIcons.Icon.CHEVRON_RIGHT, state, "text", mx, my, () -> aiSubTab = "config", null);

        List<AiChatLog.Message> msgs = cachedAiMsgs;
        int chatTop = by + 38;
        int quickY = by + bh - 80;
        int chatH = Math.max(60, quickY - chatTop - 6);
        int chatRowW = leftW - 34;
        int lineH = 16;
        int wrapMaxW = Math.max(80, chatRowW - 20);

        int lastHash = 0;
        if (!msgs.isEmpty()) {
            AiChatLog.Message tail = msgs.get(msgs.size() - 1);
            if (tail != null && tail.content != null) lastHash = tail.content.hashCode();
        }
        if (cachedAiMsgCount != msgs.size() || cachedAiLastHash != lastHash || cachedAiWrapW != wrapMaxW) {
            cachedAiMsgCount = msgs.size();
            cachedAiLastHash = lastHash;
            cachedAiWrapW = wrapMaxW;
            List<List<String>> newWrapped = new ArrayList<>(msgs.size());
            List<Integer> newHeights = new ArrayList<>(msgs.size());
            int totalPx = 0;
            for (int i = 0; i < msgs.size(); i++) {
                AiChatLog.Message m = msgs.get(i);
                String body = m.content != null ? m.content.trim() : "";
                List<String> lines = fReg.wrap(body.isEmpty() ? RtsI18n.zhEn("(空消息)", "(Empty message)") : body, wrapMaxW, Integer.MAX_VALUE);
                if (lines.isEmpty()) lines = Collections.singletonList("");
                newWrapped.add(lines);
                int bhItem = 22 + lines.size() * lineH + 6;
                newHeights.add(bhItem);
                totalPx += bhItem + 6;
            }
            cachedAiWrappedMsgs = newWrapped;
            cachedAiBubbleHeights = newHeights;
            cachedAiTotalChatPx = totalPx;
        }
        List<List<String>> wrappedMsgs = cachedAiWrappedMsgs;
        List<Integer> bubbleHeights = cachedAiBubbleHeights;
        int totalChatPx = cachedAiTotalChatPx;
        int stepPx = 22;
        int visSteps = Math.max(1, chatH / stepPx);
        int totalSteps = totalChatPx <= chatH ? visSteps : ((totalChatPx + stepPx - 1) / stepPx);
        if (msgs.size() > lastAiMsgCount) {
            ui.setScrollOffset("ai_chat_log", Math.max(0, totalSteps - visSteps));
        }
        lastAiMsgCount = msgs.size();
        int chatScroll = ui.registerScrollRegion("ai_chat_log", x + 10, chatTop, leftW - 20, chatH, totalSteps, visSteps);
        int scrollPx = Math.min(Math.max(0, totalChatPx - chatH), chatScroll * stepPx);
        int actualRowW = totalChatPx > chatH ? (leftW - 34) : (leftW - 28);

        LiquidGlassRenderer.pushClip(this.mc, x + 10, chatTop, leftW - 20, chatH);
        try {
            int myY = chatTop - scrollPx;
            for (int i = 0; i < msgs.size(); i++) {
                int bH = bubbleHeights.get(i);
                if (myY + bH >= chatTop && myY <= chatTop + chatH) {
                    AiChatLog.Message m = msgs.get(i);
                    boolean isUser = m.role == AiChatLog.Role.USER;
                    ui.drawRow(x + 14, myY, actualRowW, bH, isUser, false);
                    fSub.draw(formatAiRoleLabel(m.role), x + 22, myY + 4, isUser ? pal.trmAccentText() : (m.role == AiChatLog.Role.ERROR ? pal.trmDanger() : pal.muted));
                    List<String> lines = wrappedMsgs.get(i);
                    int firstLine = Math.max(0, (chatTop - myY - 20) / lineH);
                    int ly = myY + 20 + firstLine * lineH;
                    for (int line = firstLine; line < lines.size() && ly < chatTop + chatH; line++, ly += lineH) {
                        fReg.draw(lines.get(line), x + 22, ly, pal.ink);
                    }
                }
                myY += bH + 6;
            }
            if (msgs.isEmpty()) {
                RtsIcons.draw(RtsIcons.Icon.AI_SPARK, x + w / 2, chatTop + chatH / 2 - 9, 26, pal.trmAccentText());
                fSub.drawCentered(RtsI18n.zhEn("输入指令，或选择下方的快捷操作", "Enter a command or choose a shortcut"),
                        x + w / 2, chatTop + chatH / 2 + 14, pal.muted);
            }
        } finally {
            LiquidGlassRenderer.popClip();
        }
        if (totalChatPx > chatH) {
            ui.drawThinScrollBar(x + leftW - 12, chatTop + 2, chatH - 4, chatScroll, visSteps, totalSteps);
        }

        // 快捷指令胶囊行（精炼短标签，确保在 1280x720+NEI 视口下绝不出现 '...' 截断）
        final String[] quickLabels = {
                RtsI18n.zhEn("扫描设备", "Scan Base"),
                RtsI18n.zhEn("清点缺料", "Check Missing"),
                RtsI18n.zhEn("查附近矿脉", "Nearby Veins")
        };
        final String[] quickPrompts = {
                RtsI18n.zhEn("扫描基地设备与箱子", "Scan nearby base stations and storage chests"),
                RtsI18n.zhEn("查看队列里缺什么材料", "Check missing materials in the production queue"),
                RtsI18n.zhEn("查询附近 GTNH 矿脉", "Find nearby GTNH ore veins")
        };
        RtsIcons.Icon[] shortcuts = { RtsIcons.Icon.TARGET, RtsIcons.Icon.LIST, RtsIcons.Icon.ORESIM };
        for (int i = 0; i < quickPrompts.length; i++) {
            String prompt = quickPrompts[i];
            ui.icon(x + 14 + i * 36, quickY, 30, shortcuts[i], "text", quickLabels[i], mx, my, () -> {
                lastSnapshotMs = 0;
                showToast(ai.sendMessage(prompt).message);
            });
        }

        inAiPrompt.onEnter = new Runnable() {
            @Override
            public void run() {
                String p = inAiPrompt.value.trim();
                if (p.isEmpty()) return;
                inAiPrompt.value = "";
                lastSnapshotMs = 0L;
                showToast(ai.sendMessage(p).message);
            }
        };
        ui.drawTextInputWithIcon(inAiPrompt, x + 14, by + bh - 44, leftW - 70, 34, RtsIcons.Icon.AI_SPARK);
        ui.icon(x + leftW - 48, by + bh - 44, 34, st.busy ? RtsIcons.Icon.STOP : RtsIcons.Icon.SEND,
                st.busy ? "danger" : "primary", st.busy ? RtsI18n.zhEn("取消请求", "Cancel") : RtsI18n.zhEn("发送", "Send") + "  Enter",
                mx, my, () -> {
                    if (ai.getState().busy) {
                        ai.cancelCurrentRequest();
                        lastSnapshotMs = 0;
                        showToast(RtsI18n.zhEn("已取消请求", "Request cancelled"));
                    } else inAiPrompt.onEnter.run();
                });
    }

    private void renderAiOptions(int rightX, int by, int rightW, int bh, int mx, int my, AiUiApi.AiStateSnapshot st) {
        var pal = CommanderSkin.palette();
        var fSub = RtsTrueTypeFont.regular(11.5f);
        var fReg = RtsTrueTypeFont.regular(12.5f);
        var ai = RtsUiApi.ai();
        int ry = by + 14;
        int panelH = switch (aiSubTab) {
            case "config" -> 276;
            case "http" -> 186;
            default -> bh;
        };
        ui.drawCard(rightX, by, rightW, Math.min(bh, panelH), false);
        if ("config".equals(aiSubTab)) {
            final List<AiProviderPreset> presets = !cachedAiPresets.isEmpty() ? cachedAiPresets : ai.getProviderPresets();
            List<LiquidWidgets.MenuOption> presetOpts = new ArrayList<>();
            String curPresetLbl = RtsI18n.zhEn("选择服务商", "Apply Provider Preset");
            for (final AiProviderPreset preset : presets) {
                boolean matched = preset.defaultBaseUrl != null && preset.defaultBaseUrl.equalsIgnoreCase(inAiBaseUrl.value.trim());
                if (matched) curPresetLbl = RtsI18n.zhEn("预设：" + preset.displayName, "Preset: " + preset.displayName);
                presetOpts.add(new LiquidWidgets.MenuOption(
                        preset.displayName, preset.defaultModel != null ? preset.defaultModel : "",
                        RtsIcons.Icon.AI_SPARK, matched, false, false,
                        new Runnable() {
                            @Override
                            public void run() {
                                ui.closePopup();
                                ai.applyProviderPreset(preset);
                                AiUiApi.AiConfigSnapshot nc = ai.getConfig();
                                cachedAiConfig = nc;
                                inAiBaseUrl.value = nc.baseUrl;
                                inAiModel.value = nc.model;
                                registerOrRefreshInputs(nc);
                                lastSnapshotMs = 0L;
                                showToast(RtsI18n.zhEn("已套用预设：" + preset.displayName, "Applied preset: " + preset.displayName));
                            }
                        }));
            }
            ui.drawMenuTrigger("ai_presets", rightX + 14, ry, rightW - 28, 32, RtsIcons.Icon.AI_SPARK,
                    curPresetLbl, false, false, false, null, null, null, presetOpts, mx, my, null);
            ry += 42;
            fSub.draw("API Base URL", rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inAiBaseUrl, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 56;
            fSub.draw(RtsI18n.zhEn("API Key (留空保留当前密钥)", "API Key (leave blank to keep current)"), rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inAiKey, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 56;
            fSub.draw(RtsI18n.zhEn("模型名称", "Model Name"), rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inAiModel, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 62;
            ui.drawIconTextButton(rightX + 14, ry, (rightW - 38) / 2, 32, RtsIcons.Icon.CHECK,
                    RtsI18n.zhEn("保存配置", "Save Config"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    AiUiApi.AiConfigSnapshot cur = ai.getConfig();
                    String keyToSave = inAiKey.value.isEmpty() ? cur.apiKey : inAiKey.value;
                    UiActionResult res = ai.updateLlmConfig(true, inAiBaseUrl.value, keyToSave, inAiModel.value, cur.maxToolRounds, cur.systemPromptExtra);
                    inAiKey.value = "";
                    registerOrRefreshInputs(ai.getConfig());
                    lastSnapshotMs = 0L;
                    showToast(res.message);
                }
            }, null);
            ui.drawIconTextButton(rightX + 24 + (rightW - 38) / 2, ry, (rightW - 38) / 2, 32, RtsIcons.Icon.BOLT,
                    RtsI18n.zhEn("测试连接", "Test API"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    ai.testConnectionAsync(new Consumer<UiActionResult>() {
                        @Override public void accept(UiActionResult res) { showToast(res.message); }
                    });
                    showToast(RtsI18n.zhEn("正在测试连接…", "Testing API connection..."));
                }
            }, null);
        } else if ("tools".equals(aiSubTab)) {
            final List<AiUiApi.ToolDescriptor> tools = !cachedAiTools.isEmpty() ? cachedAiTools : ai.getAvailableTools();
            if (aiSelectedToolIdx >= tools.size()) aiSelectedToolIdx = 0;
            int listTop = ry;
            int listH = Math.max(60, (by + bh - 138) - listTop);
            int rowStep = 30;
            int vis = Math.max(1, listH / rowStep);
            int tScroll = ui.registerScrollRegion("ai_tools_list", rightX + 10, listTop, rightW - 20, listH, tools.size(), vis);
            int rowW = tools.size() > vis ? (rightW - 32) : (rightW - 24);
            int tyRow = listTop;
            for (int i = tScroll, drawn = 0; i < tools.size() && drawn < vis; i++, drawn++) {
                final int idx = i;
                AiUiApi.ToolDescriptor t = tools.get(i);
                ui.drawRow(rightX + 12, tyRow, rowW, 26, i == aiSelectedToolIdx, false);
                fReg.draw(fReg.trim(t.name, rowW - 16), rightX + 20, tyRow + 5, i == aiSelectedToolIdx ? pal.trmAccentText() : pal.ink);
                ui.addHit(rightX + 12, tyRow, rowW, 26, new Runnable() {
                    @Override public void run() { aiSelectedToolIdx = idx; }
                });
                tyRow += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listTop + 2, listH - 4, tScroll, vis, tools.size());
            ui.drawTextInput(this.fontRendererObj, inAiToolArgs, rightX + 12, by + bh - 124, rightW - 24, 30);
            ui.drawIconTextButton(rightX + 12, by + bh - 86, rightW - 24, 32, RtsIcons.Icon.PLAY,
                    RtsI18n.zhEn("运行工具", "Run Selected Tool"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    if (tools.isEmpty()) return;
                    String tName = tools.get(aiSelectedToolIdx).name;
                    JsonObject args = new JsonObject();
                    try { args = new JsonParser().parse(inAiToolArgs.value).getAsJsonObject(); } catch (Throwable ignored) {}
                    aiToolResult = ai.executeToolSync(tName, args);
                    lastSnapshotMs = 0L;
                    showToast(RtsI18n.zhEn("已执行工具：" + tName, "Executed tool: " + tName));
                }
            }, null);
            if (!aiToolResult.isEmpty()) {
                int resY = by + bh - 46;
                ui.drawRow(rightX + 12, resY, rightW - 24, 36, false, false);
                List<String> resLines = fSub.wrap(aiToolResult.replace('\n', ' '), Math.max(60, rightW - 38), 2);
                int ly = resY + 4;
                for (String ln : resLines) {
                    fSub.draw(ln, rightX + 18, ly, pal.muted);
                    ly += 14;
                }
                ui.addHit(rightX + 12, resY, rightW - 24, 36, new Runnable() {
                    @Override
                    public void run() {
                        try { setClipboardString(aiToolResult); } catch (Throwable ignored) {}
                        showToast(RtsI18n.zhEn("已复制结果（JSON）", "Copied tool JSON result to clipboard"));
                    }
                });
            }
        } else {
            fSub.draw(RtsI18n.zhEn("本地端口", "Local Port (e.g. 25575, for external agents)"), rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inHttpPort, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 58;
            fSub.draw(RtsI18n.zhEn("Bearer Token（留空=本地免密）", "Bearer Token (blank = no auth on localhost)"), rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inHttpToken, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 62;
            ui.drawIconTextButton(rightX + 14, ry, rightW - 28, 34, RtsIcons.Icon.BOLT,
                    st.localServerRunning
                            ? RtsI18n.zhEn("停止本地接口 (:" + st.localServerPort + ")", "Stop Local HTTP API (:" + st.localServerPort + ")")
                            : RtsI18n.zhEn("启动本地接口", "Start local API"),
                    st.localServerRunning ? "danger" : "primary", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (ai.getState().localServerRunning) {
                                showToast(ai.stopLocalServer().message);
                            } else {
                                int p = 25575;
                                try { p = Integer.parseInt(inHttpPort.value.trim()); } catch (Throwable ignored) {}
                                showToast(ai.setLocalServerConfig(true, p, inHttpToken.value.trim()).message);
                            }
                            lastSnapshotMs = 0L;
                        }
                    }, null);
        }
    }

    // ======================== 路由 3：合成与生产队列 ========================

    private ItemStack resolveTreeIcon(ItemKey key) {
        if (key == null) return null;
        if (treeIconCache.containsKey(key)) {
            return treeIconCache.get(key);
        }
        ItemStack resolved = null;
        try {
            resolved = ItemKeyAdapter.toStack(key);
        } catch (Throwable ignored) {}
        if (treeIconCache.size() > 512) treeIconCache.clear();
        treeIconCache.put(key, resolved);
        return resolved;
    }

    void searchForItem() {
        openCraftingSubTab("search");
        ui.setFocusedInputId(inCraftSearch.id);
    }

    void replanQueue() {
        RtsUiApi.crafting().requestQueuePreview(true);
        lastSnapshotMs = 0L;
        showToast(RtsI18n.zhEn("正在原地查找设备，用已有库存记录重算队列", "Finding devices and replanning with recorded stock"));
    }

    private static String inputWarning() {
        return zhEn("已投入机器的材料不会自动退回", "Machine inputs will not be returned automatically");
    }

    private void confirmClear(String id, String title, int x, int y, Runnable clear) {
        ui.openContextMenu(id, x, y, title, List.of(
                LiquidWidgets.MenuOption.item(RtsI18n.zhEn("取消", "Cancel"), false, ui::closePopup),
                new LiquidWidgets.MenuOption(RtsI18n.zhEn("确认清空", "Clear all"),
                        "clear_queue".equals(id) ? inputWarning() : "", RtsIcons.Icon.TRASH,
                        false, false, true, clear)));
    }

    void changeCount(CraftingUiApi.QueueEntrySnapshot item, int amount) {
        int index = indexOfEntry(item);
        if (index >= 0) RtsUiApi.crafting().adjustQueueCount(index, amount);
        lastSnapshotMs = 0;
    }

    void pickTreeOrder() {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        for (var item : cachedQueueEntries) {
            options.add(new LiquidWidgets.MenuOption(item.displayName + " " + HomeStatus.count(item.target, item.count),
                    queueStatus(item.lastPlan), RtsIcons.Icon.TREE, item.selected, false, false, () -> showEntry(item)));
        }
        ui.openContextMenu("tree_target", pointerX, pointerY, zhEn("切换任务", "Select task"), options);
    }

    void focusMaterial(ItemKey key) {
        showTreeGraph = true;
        treeMissingOnly = false;
        collapsedTreePaths.clear();
        recipes.focus(key);
    }

    void buildStepList(CommanderWidgets k, CommanderBounds area, RecipeWorkspace.View view) {
        var plan = view.plan();
        var steps = TreeFilterPolicy.flattenTree(plan.rootTree, view.collapsed(), view.missingOnly());
        var p = k.colors;
        var bar = area.top(32);
        k.button(bar.right(116), zhEn("查看合成树", "Show tree"), RtsIcons.Icon.TREE,
                CommanderWidgets.Style.TEXT, null, () -> { showTreeGraph = true; refreshView(); });
        String status = view.pending() ? zhEn("正在检查库存和机器…", "Checking items and machines…")
                : plan.rootTree.hasUnverifiedBranch ? zhEn("有些步骤还需要检查", "Some steps are unverified")
                : plan.success ? view.missingOnly() ? zhEn("当前没有缺料", "Nothing missing")
                : zhEn("材料齐全", "Ready") : OrderMaterials.issue(plan);
        k.paint(bar.before(120), (w,h,over) -> {
            CommanderWidgets.text(status, 4, 0, w - 8, h, 13, plan.success ? p.ink : p.trmWarn());
            if (over) k.tooltip(status);
        });
        if (view.missingOnly() && !TreeFilterPolicy.hasMissingInSubtree(plan.rootTree)) return;
        var pins = ProductionQueue.get().getEffectivePinnedRecipes(view.order());
        var list = area.below(36);
        k.list("craft_tree_nodes", list, steps.size(), index -> {
            var step = steps.get(index);
            var node = step.node;
            var key = node.item;
            int width = list.w() - 9, h = 36;
            int indent = Math.min(width / 4, step.depth * 14);
            var line = com.cleanroommc.modularui.widgets.layout.Flow.row().size(width, h);
            line.child(k.action(indent + 25, h, (w,height,over) -> {
                if (step.expandable) {
                    RtsIcons.draw(step.collapsed ? RtsIcons.Icon.CHEVRON_RIGHT : RtsIcons.Icon.CHEVRON_DOWN,
                            w - 12, height / 2d, 15, over ? p.accent : p.muted);
                    if (over) k.tooltip(step.collapsed ? zhEn("展开材料", "Expand ingredients") : zhEn("收起材料", "Collapse ingredients"));
                }
            }, !step.expandable ? null : mouse -> {
                if (!collapsedTreePaths.remove(step.path)) collapsedTreePaths.add(step.path);
                refreshView();
            }));
            String pin = ProductionQueue.lookupPinnedValue(pins, key);
            String note = stepNote(node, plan);
            if (pin != null && !pin.isBlank()) {
                String source = PinnedRecipeSpec.summaryHintOf(pin);
                if (source != null && !source.isBlank() && !note.contains(source)) note += " · " + source;
            }
            String detail = note;
            boolean alert = node.isStationMissing() || node.missing
                    && node.children.stream().noneMatch(child -> child != null && child.missing);
            String name = key == null ? zhEn("未知物品", "Unknown item") : key.displayName;
            String count = HomeStatus.count(key, node.requiredCount);
            var row = k.action(width - indent - 25, h, (w,height,over) -> {
                if (over || alert) CommanderWidgets.rect(0,1,w,height - 2,4,over ? p.hover : p.trmWarnSoft());
                int color = alert ? p.trmWarn() : pin == null ? p.ink : p.accent;
                int used = Math.min(102,w / 3);
                CommanderWidgets.strong(name, 33,0,w - 36 - used,19,12.5f,color);
                CommanderWidgets.right(count,w - used,0,used - 5,19,12,color);
                CommanderWidgets.text(detail,33,18,w - 39,17,11,p.muted);
                if (over) ui.deferTooltip(name + " " + count, detail + "\n" +
                        zhEn("左键在 NEI 中查看 · 右键选择配方", "Left-click for NEI · Right-click for recipes"),
                        pointerX,pointerY);
            }, mouse -> {
                if (key == null) return;
                if (mouse == 0) openOrderInNei(view.order(), key);
                else if (mouse == 1) {
                    if (view.stalePlan()) showToast(zhEn("正在更新合成树，请稍候", "Updating recipe tree…"));
                    else openRecipeChoices(view.order(), plan, node, pointerX, pointerY, false);
                }
            });
            if (key != null) row.child(CommanderWidgets.display(key, resolveTreeIcon(key),27).pos(1,4));
            return line.child(row);
        });
    }

    private static String stepNote(RecipeTreeNode node, ProductionPlan plan) {
        if (node == plan.rootTree && plan.hasUnavailableOutputRecipe()) return zhEn("没有匹配的配方", "No matching recipe");
        if (node.isStationMissing()) return zhEn("缺少机器", "Missing machine") + " · " + node.statusNote;
        if (node.isGatherableShortage()) {
            int n = Math.max(1, node.requiredCount - node.fromStockCount - node.fromEarlierStages);
            return zhEn("还需采集 ", "Gather ") + HomeStatus.count(node.item, n);
        }
        if (node.isUntracedShortage()) return zhEn("缺少中间产物，找不到对应的配方", "Missing intermediate without a recipe");
        if (node.hasUnverifiedBranch && node.isLeaf()) return zhEn("请检查配方", "Check recipe") + " · " + node.statusNote;
        if (node.recipe != null) return TreeProcess.of(node.recipe).name() + " · " + node.batches + zhEn(" 批", " batches");
        if (node.fromEarlierStages > 0) return node.catalyst ? zhEn("重复使用", "Reusable")
                : zhEn("取自之前的步骤 ", "From previous steps ") + HomeStatus.count(node.item, node.fromEarlierStages);
        return node.statusNote.isBlank() ? zhEn("使用库存", "From stock") : node.statusNote;
    }

    void fitQueueTree() { recipeCanvas.fit(); }

    void drawQueueTree(ProductionQueue.QueueEntry row, ProductionPlan plan, java.util.Set<String> folded,
                       boolean checking, int x, int y, int w, int h, int mx, int my) {
        boolean stale = checking && row.getLastPlan() == null && CraftingUiApi.get().previewTree(row) == null;
        Consumer<RecipeTreeNode> pick = stale
                ? node -> showToast(zhEn("正在更新合成树，请稍候", "Updating recipe tree…"))
                : node -> openRecipeChoices(row, plan, node, mx, my, true);
        Consumer<RecipeTreeNode> pickProcess = stale
                ? node -> showToast(zhEn("正在更新合成树，请稍候", "Updating recipe tree…"))
                : node -> openProcessChoices(new RecipeChoiceContext(row, plan, node), mx, my);
        recipeCanvas.preview(mc, row, plan, folded, checking, x, y, w, h, mx, my, pick, pickProcess);
    }

    void drawReviewTree(ProductionQueue.QueueEntry draft, ProductionPlan plan, java.util.Set<String> folded,
                        boolean inline, int x, int y, int w, int h, int mx, int my) {
        Consumer<RecipeTreeNode> hint = node -> showToast(zhEn("点右上角的铅笔，加入队列后选择配方",
                "Use the pencil to create a manual order"));
        if (inline) recipeCanvas.preview(mc, draft, plan, folded, x, y, w, h, mx, my, hint, null);
        else {
            recipeCanvas.options(false, null);
            recipeCanvas.draw(mc, draft, plan, folded, false, x, y, w, h, mx, my, false, hint, null);
        }
    }

    void clearTerminalSearch() {
        inCraftSearch.value = "";
        inCraftSearch.syncCaret();
        terminal.invalidate();
    }

    public boolean isPatternEditor() {
        return route == Route.CRAFTING && "pinned".equals(craftSubTab) && !overlays.isOpen()
                && !terminal.reviewing();
    }

    public void editPattern(ItemKey key, String pin) {
        terminal.importPattern(key, pin);
    }

    public boolean terminalKey(int code) {
        if (isModalOpen() || ui.isPopupOpen() || ui.hasFocusedInput()) return false;
        if (recipesVisible && terminal.patterns().key(code)) return true;
        return inventoryVisible && terminal.key(code);
    }

    // ======================== 路由 4：蓝图库与 GTNH Planner ========================

    private void askDeleteBlueprint(BlueprintPanel.BlueprintSummary bp, int x, int y) {
        Runnable confirm = BlueprintPanel.prepareDeleteForConsole(bp.fileName);
        if (confirm == null) {
            showToast(BlueprintPanel.lastStatusMessage());
            refreshBlueprintsSnapshot();
            return;
        }
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        options.add(LiquidWidgets.MenuOption.item(RtsI18n.zhEn("取消", "Cancel"), false, ui::closePopup));
        options.add(new LiquidWidgets.MenuOption(
                RtsI18n.zhEn("确认删除", "Delete permanently"), bp.fileName, RtsIcons.Icon.CLOSE,
                false, true, true, () -> {
                    ui.closePopup();
                    confirm.run();
                    showToast(BlueprintPanel.lastStatusMessage());
                    refreshBlueprintsSnapshot();
                }));
        ui.openContextMenu("bp_delete", x, y, RtsI18n.zhEn("删除蓝图？", "Delete blueprint?"), options);
    }

    private void renderBlueprints(int x, int y, int w, int h, int mx, int my) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(18f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        fTitle.draw(Route.BLUEPRINTS.label(), x, y, pal.ink);
        boolean library = "library".equals(bpSubTab);
        if (library) {
            ui.icon(x + w - 66, y, 30, RtsIcons.Icon.PLUS, "primary", RtsI18n.zhEn("在 3D 中框选新蓝图", "Capture blueprint in 3D"),
                    mx, my, () -> {
                        Builder3DHud.setPendingBlueprintCapture(true);
                        BuilderScreen.setPendingInitialTool(Builder3DHud.Tool.BLUEPRINT);
                        openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS);
                    });
        }
        boolean loading = library && BlueprintPanel.isLibraryLoading();
        ui.icon(x + w - 30, y, 30, RtsIcons.Icon.REFRESH, loading ? "on" : "text",
                loading ? RtsI18n.zhEn("正在读取蓝图", "Loading…") : library ? RtsI18n.zhEn("刷新蓝图", "Refresh blueprints")
                        : RtsI18n.zhEn("刷新产线", "Refresh lines"), mx, my, () -> {
                    if (loading) return;
                    if (library) {
                        BlueprintPanel.reload(() -> {
                            refreshBlueprintsSnapshot();
                            showToast(BlueprintPanel.lastStatusMessage());
                        });
                    } else {
                        RtsPlannerLinePanel.get().refreshNow();
                        refreshPlannerSnapshot(true);
                        showToast(RtsI18n.zhEn("已刷新产线", "Planner refreshed"));
                    }
                });

        int ty = y + 36;
        final String[] bpTabs = { "library", "planner" };
        String[] bpLabels = {
                RtsI18n.zhEn("本地蓝图", "Saved") + " " + cachedBpCount,
                "Planner " + cachedPlannerCount
        };
        int bpIdx = "planner".equals(bpSubTab) ? 1 : 0;
        ui.drawTabs("bp_main_tabs", x, ty, w, 32, bpLabels, bpIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { bpSubTab = bpTabs[idx]; }
        });

        int by = ty + 42;
        int bh = Math.max(160, (y + h) - by);

        if ("library".equals(bpSubTab)) {
            int gap = 12;
            int leftW = Math.min(338, (int) (w * 0.39));
            int rightX = x + leftW + gap;
            int rightW = w - leftW - gap;

            // 左侧卡片：蓝图搜索框 + 可滚动蓝图库列表
            ui.drawCard(x, by, leftW, bh, false);
            ui.drawTextInputWithIcon(inBpSearch, x + 12, by + 12, leftW - 60, 30, RtsIcons.Icon.SEARCH);
            ui.icon(x + leftW - 42, by + 12, 30, RtsIcons.Icon.FOLDER, "text", RtsI18n.zhEn("打开蓝图目录", "Open folder"),
                    mx, my, () -> BlueprintPanel.openFolderForConsole(() -> showToast(BlueprintPanel.lastStatusMessage())));

            String bq = inBpSearch.value.trim().toLowerCase(Locale.ROOT);
            if (cachedBpFilterSrc != cachedBlueprints || !bq.equals(cachedBpFilterQuery)) {
                if (!bq.equals(cachedBpFilterQuery)) {
                    ui.setScrollOffset("bp_lib_list", 0);
                    ui.setScrollOffset("bp_mats_list", 0);
                }
                cachedBpFilterSrc = cachedBlueprints;
                cachedBpFilterQuery = bq;
                List<BlueprintPanel.BlueprintSummary> built = new ArrayList<>();
                for (BlueprintPanel.BlueprintSummary b : cachedBlueprints) {
                    if (b.matches(bq)) built.add(b);
                }
                cachedFilteredBlueprints = built;
            }
            List<BlueprintPanel.BlueprintSummary> filtered = cachedFilteredBlueprints;

            BlueprintPanel.BlueprintSummary selected = null;
            if (bpSelectedFile.isEmpty()) bpSelectedFile = BlueprintPanel.getSelectedBlueprintFileName();
            for (BlueprintPanel.BlueprintSummary b : filtered) {
                if (b.fileName.equals(bpSelectedFile)) { selected = b; break; }
            }
            if (selected == null && !filtered.isEmpty()) {
                selected = filtered.get(0);
                if (bq.isEmpty()) bpSelectedFile = selected.fileName;
            }

            int listY = by + 50;
            int listH = Math.max(80, bh - 62);
            int rowStep = 44;
            int vis = Math.max(1, listH / rowStep);
            int bScroll = ui.registerScrollRegion("bp_lib_list", x + 10, listY, leftW - 20, listH, filtered.size(), vis);
            int rowW = filtered.size() > vis ? (leftW - 32) : (leftW - 24);
            int ry = listY;
            for (int i = bScroll; i < filtered.size() && ry + 40 <= listY + listH; i++) {
                final BlueprintPanel.BlueprintSummary bp = filtered.get(i);
                boolean isSel = selected != null && bp.fileName.equals(selected.fileName);
                boolean hov = mx >= x + 12 && mx < x + 12 + rowW && my >= ry && my < ry + 40;
                ui.drawRow(x + 12, ry, rowW, 40, isSel, hov);
                RtsIcons.draw(RtsIcons.Icon.BLUEPRINTS, x + 30, ry + 20, 18, isSel ? pal.trmAccentText() : pal.muted);
                if (hov) ui.deferTooltip(bp.name, bp.formatLabel + " · " + bp.fileName, mx, my);
                int nameMax = Math.max(50, rowW - 84);
                fBold.draw(fBold.trim(bp.name, nameMax), x + 50, ry + 5, isSel ? pal.trmAccentText() : pal.ink);
                fSub.draw(fSub.trim(bp.sizeText + " · " + bp.blockCount + RtsI18n.zhEn(" 格", " blks"), nameMax), x + 50, ry + 22, pal.muted);
                ui.addHit(x + 12, ry, Math.max(40, rowW - 34), 40, new Runnable() {
                    @Override
                    public void run() {
                        bpSelectedFile = bp.fileName;
                        ui.setScrollOffset("bp_mats_list", 0);
                    }
                });
                ui.icon(x + 12 + rowW - 32, ry + 5, 30, RtsIcons.Icon.TRASH, "text",
                        RtsI18n.zhEn("删除蓝图", "Delete blueprint"), mx, my, () -> askDeleteBlueprint(bp, mx, my));
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + leftW - 12, listY + 2, listH - 4, bScroll, vis, filtered.size());
            if (filtered.isEmpty()) {
                List<String> emptyLines = fSub.wrap(
                        BlueprintPanel.isLibraryLoading() ? RtsI18n.zhEn("正在读取蓝图…", "Loading blueprints…")
                        : !bq.isEmpty() ? RtsI18n.zhEn("没有匹配的蓝图，请换个关键词。", "No matches. Try another search.")
                        : RtsI18n.zhEn("点 ＋ 框选建筑，或将蓝图文件放进目录。",
                                "Click + to capture a structure or add files to the folder."),
                        Math.max(80, leftW - 40), 3);
                int boxH = Math.max(48, 16 + emptyLines.size() * 15);
                ui.drawRow(x + 12, listY, leftW - 24, boxH, false, false);
                int ey = listY + 10;
                for (String ln : emptyLines) {
                    fSub.draw(ln, x + 20, ey, pal.muted);
                    ey += 15;
                }
            }

            // 右侧卡片：当前选中蓝图控制面板 + 建材清点核对表（库存 vs 需求）
            ui.drawCard(rightX, by, rightW, bh, false);
            if (selected != null) {
                final BlueprintPanel.BlueprintSummary selBp = selected;
                fBold.draw(fBold.trim(selBp.name, rightW - 32), rightX + 16, by + 12, pal.ink);
                if (!selBp.error.isEmpty() || selBp.blockCount == 0) {
                    String reason = selBp.error.isEmpty() ? RtsI18n.zhEn("蓝图内没有方块。", "This blueprint is empty.")
                            : RtsI18n.zhEn("蓝图读取失败，无法投影。", "Cannot read this blueprint. ") + selBp.error;
                    int lineY = by + 40;
                    for (String line : fSub.wrap(reason, Math.max(80, rightW - 32), 5)) {
                        fSub.draw(line, rightX + 16, lineY, pal.muted);
                        lineY += 16;
                    }
                    return;
                }
                int rotDeg = BlueprintPanel.rotationForConsole(selBp.fileName) * 90;
                fSub.draw(fSub.trim(RtsI18n.zhEn(
                        "尺寸 " + selBp.sizeText + " · 共 " + selBp.blockCount + " 方块 · 当前旋转 " + rotDeg + "°",
                        "Size " + selBp.sizeText + " · " + selBp.blockCount + " blocks · Rotation " + rotDeg + "°"),
                        Math.max(80, rightW - 32)), rightX + 16, by + 31, pal.muted);

                int abY = by + 54;
                ui.drawIconTextButton(rightX + 16, abY, 124, 30, RtsIcons.Icon.CUBE_3D,
                        RtsI18n.zhEn("3D 预览", "Preview in 3D"), "primary", mx, my, () -> {
                            if (!BlueprintPanel.selectBlueprintForConsole(selBp.fileName)) {
                                showToast(BlueprintPanel.lastStatusMessage());
                                return;
                            }
                            Builder3DHud.setPendingBlueprintCapture(false);
                            openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS);
                        }, null);
                ui.icon(rightX + 148, abY, 30, RtsIcons.Icon.ROTATE, "text", RtsI18n.zhEn("旋转 90°", "Rotate 90°"),
                        mx, my, () -> {
                            BlueprintPanel.rotateForConsole(selBp.fileName);
                            showToast(BlueprintPanel.lastStatusMessage());
                        });
                ui.icon(rightX + rightW - 46, abY, 30, RtsIcons.Icon.TARGET, "text",
                        RtsI18n.zhEn("自动建造准星指向的多方块", "Build targeted multiblock"), mx, my,
                        () -> showToast(RtsUiApi.projection().startStructureLibAutoBuildLookedBlock(64).message));

                int matHeaderY = abY + 46;
                fSub.draw(fSub.trim(RtsI18n.zhEn("材料清单 · 已确认 / 需要", "Materials · Verified / Required"),
                        Math.max(80, rightW - 32)), rightX + 16, matHeaderY, pal.muted);
                List<BlueprintMaterial> mats = selBp.materials;
                int mListY = matHeaderY + 18;
                int mListH = Math.max(60, (by + bh - 12) - mListY);
                int mRowStep = 34;
                int mVis = Math.max(1, mListH / mRowStep);
                int mScroll = ui.registerScrollRegion("bp_mats_list", rightX + 10, mListY, rightW - 20, mListH, mats.size(), mVis);
                int mRowW = mats.size() > mVis ? (rightW - 34) : (rightW - 28);
                int myPos = mListY;
                for (int i = mScroll; i < mats.size() && myPos + 30 <= mListY + mListH; i++) {
                    BlueprintMaterial me = mats.get(i);
                    String displayMat = me.displayName();
                    int need = me.count();
                    int confirmed = BlueprintPanel.confirmedForConsole(me);
                    String needTxt = confirmed < 0 ? RtsI18n.zhEn("需核对 ×" + need, "Check ×" + need)
                            : confirmed + " / " + need;
                    int needW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(needTxt)) + 16;
                    ui.drawRow(rightX + 14, myPos, mRowW, 30, false, false);
                    fReg.draw(fReg.trim(displayMat, Math.max(50, mRowW - 24 - needW)), rightX + 22, myPos + 7, pal.ink);
                    ui.drawChip(this.fontRendererObj, rightX + 14 + mRowW - 8 - needW, myPos + 4, needTxt,
                            confirmed < 0 ? "danger" : confirmed < need ? "warn" : "ok");
                    if (mx >= rightX + 14 && mx < rightX + 14 + mRowW && my >= myPos && my < myPos + 30) {
                        String hint = confirmed < 0 ? RtsI18n.zhEn("无法自动识别或放置，请检查原蓝图和现场。",
                                "Cannot identify or place automatically. Check the blueprint and the site.")
                                : RtsI18n.zhEn("按背包和已同步的仓库数据核对，未同步的库存可能未计入。",
                                "Based on your inventory and synced storage. Unsynced items may be missing.");
                        ui.deferTooltip(displayMat + " ×" + need, hint, mx, my);
                    }
                    myPos += mRowStep;
                }
                ui.drawThinScrollBar(rightX + rightW - 12, mListY + 2, mListH - 4, mScroll, mVis, mats.size());
                if (mats.isEmpty()) {
                    fSub.draw(fSub.trim(RtsI18n.zhEn("该蓝图没有材料明细。", "No materials in this blueprint."),
                            Math.max(80, rightW - 32)),
                            rightX + 16, mListY + 10, pal.muted);
                }
            } else {
                int center = rightX + rightW / 2;
                int mid = by + bh / 2;
                RtsIcons.draw(RtsIcons.Icon.CUBE_3D, center, mid - 54, 28, pal.muted);
                fBold.drawCentered(RtsI18n.zhEn("选择蓝图查看材料", "Select a blueprint to see materials"), center, mid - 26, pal.ink);
                ui.drawIconTextButton(center - 92, mid + 4, 184, 32, RtsIcons.Icon.BLUEPRINTS,
                        RtsI18n.zhEn("打开 3D 蓝图库", "3D blueprints"), "on", mx, my,
                        () -> openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS), null);
                ui.drawIconTextButton(center - 92, mid + 42, 184, 32, RtsIcons.Icon.TARGET,
                        RtsI18n.zhEn("建造准星处的多方块", "Build targeted machine"), "text", mx, my,
                        () -> showToast(RtsUiApi.projection().startStructureLibAutoBuildLookedBlock(64).message), null);
            }
        } else {
            // GTNH Planner 产线导入标签页
            if (GtnhPlannerCompat.isLoaded() && !cachedPlannerNames.isEmpty() && cachedPlannerSnap == null) {
                refreshPlannerSnapshot(true);
            }
            ui.drawCard(x, by, w, bh, false);
            if (!GtnhPlannerCompat.isLoaded()) {
                fBold.draw(fBold.trim(RtsI18n.zhEn("未检测到 GTNH Planner 模组", "GTNH Planner Mod Not Detected"), Math.max(100, w - 36)), x + 18, by + 20, pal.ink);
                List<String> lines = fSub.wrap(
                        RtsI18n.zhEn("安装 GTNH Planner 0.2.0 或更高版本后，可以导入产线、合成缺少的机器或预览摆放位置。",
                                "Install gtnhplanner (0.2.0+) to import planned production lines, queue missing machines, or project them in 3D."),
                        Math.max(120, w - 36), 3);
                int dy = by + 46;
                for (String ln : lines) {
                    fSub.draw(ln, x + 18, dy, pal.muted);
                    dy += 16;
                }
            } else if (cachedPlannerNames.isEmpty() || cachedPlannerSnap == null) {
                fBold.draw(fBold.trim(RtsI18n.zhEn("暂无产线方案", "No GTNH Planner Production Lines Loaded"), Math.max(100, w - 36)), x + 18, by + 20, pal.ink);
                List<String> lines = fSub.wrap(
                        RtsI18n.zhEn("在 GTNH Planner 打开产线图后，点右上角刷新。",
                                "Open or save a production line in GTNH Planner first, then click Refresh All above."),
                        Math.max(120, w - 36), 3);
                int dy = by + 46;
                for (String ln : lines) {
                    fSub.draw(ln, x + 18, dy, pal.muted);
                    dy += 16;
                }
                ui.drawIconTextButton(x + 18, Math.max(by + 80, dy + 10), Math.min(186, w - 36), 32, RtsIcons.Icon.LINES,
                        RtsI18n.zhEn("在 3D 中打开 Planner", "Open Planner in 3D"), "primary", mx, my, new Runnable() {
                    @Override public void run() { RtsPlannerLinePanel.get().refreshNow(); openBuilderScreen(UnifiedCommandDock.DockTab.PLANNER); }
                }, null);
            } else {
                String[] pLabels = cachedPlannerNames.toArray(new String[0]);
                int pIdx = Math.max(0, Math.min(pLabels.length - 1, selectedPlannerIdx));
                int btnProjW = w < 540 ? 124 : 146;
                int btnAddW = w < 540 ? 116 : 140;
                int dropW = Math.max(100, Math.min(280, w - 32 - btnProjW - btnAddW - 16));
                int addBtnX = x + w - 16 - btnProjW - 8 - btnAddW;
                int projBtnX = x + w - 16 - btnProjW;
                ui.drawDropdown("planner_select", x + 16, by + 14, dropW, 30, pLabels[pIdx], pLabels, pIdx, mx, my, new IntConsumer() {
                    @Override
                    public void accept(int idx) {
                        selectedPlannerIdx = idx;
                        cachedPlannerSnap = GtnhPlannerCompat.readProductionLine(idx);
                    }
                });
                ui.drawIconTextButton(addBtnX, by + 14, btnAddW, 30, RtsIcons.Icon.PLUS,
                        RtsI18n.zhEn("全部加入队列", "Queue Machines"), "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        int added = 0;
                        if (cachedPlannerSnap != null) {
                            for (GtnhPlannerCompat.PlannedMachine pm : cachedPlannerSnap.aggregatedMachines) {
                                if (pm.itemKey != null) {
                                    RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount);
                                    added++;
                                }
                            }
                        }
                        lastSnapshotMs = 0L;
                        showToast(RtsI18n.zhEn("已将 Planner 产线中的 " + added + " 种机器加入队列",
                                "Queued " + added + " machine types from Planner line"));
                    }
                }, null);
                ui.drawIconTextButton(projBtnX, by + 14, btnProjW, 30, RtsIcons.Icon.CUBE_3D,
                        RtsI18n.zhEn("投影产线", "Project Line 3D"), "primary", mx, my, new Runnable() {
                    @Override public void run() { RtsPlannerLinePanel.get().refreshNow(); openBuilderScreen(UnifiedCommandDock.DockTab.PLANNER); }
                }, null);

                List<GtnhPlannerCompat.PlannedMachine> machines = cachedPlannerSnap.aggregatedMachines;
                fSub.draw(fSub.trim(RtsI18n.zhEn(
                        "产线「" + cachedPlannerSnap.planName + "」 · 共 " + machines.size() + " 类设备 / " + cachedPlannerSnap.totalMachineCount + " 台机器",
                        "Line '" + cachedPlannerSnap.planName + "' · " + machines.size() + " machine types / " + cachedPlannerSnap.totalMachineCount + " total machines"),
                        Math.max(100, w - 32)), x + 16, by + 52, pal.muted);

                int mY = by + 72;
                int mH = Math.max(80, bh - 84);
                int rowStep = 40;
                int vis = Math.max(1, mH / rowStep);
                int pScroll = ui.registerScrollRegion("bp_planner_list", x + 12, mY, w - 24, mH, machines.size(), vis);
                int rowW = machines.size() > vis ? (w - 38) : (w - 32);
                int ry = mY;
                for (int i = pScroll; i < machines.size() && ry + 36 <= mY + mH; i++) {
                    final GtnhPlannerCompat.PlannedMachine pm = machines.get(i);
                    boolean hov = mx >= x + 16 && mx < x + 16 + rowW && my >= ry && my < ry + 36;
                    ui.drawRow(x + 16, ry, rowW, 36, false, hov);
                    if (pm.machineStack != null) LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, pm.machineStack, x + 22, ry + 6);
                    int btnX = x + 16 + rowW - 82;
                    String needTxt = RtsI18n.zhEn("需 ×" + pm.requiredCount, "Need ×" + pm.requiredCount);
                    int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(needTxt)) + 16;
                    int chipX = btnX - 8 - chipW;
                    int textMaxW = Math.max(60, chipX - (x + 48) - 8);
                    fBold.draw(fBold.trim(pm.displayName + (pm.multiblock ? RtsI18n.zhEn(" [多方块]", " [Multiblock]") : ""), textMaxW), x + 48, ry + 5, pal.ink);
                    fSub.draw(fSub.trim(RtsI18n.zhEn(
                            "等级 " + (pm.tier.isEmpty() ? "-" : pm.tier) + (pm.circuitNumber > 0 ? (" · 电路 #" + pm.circuitNumber) : ""),
                            "Tier " + (pm.tier.isEmpty() ? "-" : pm.tier) + (pm.circuitNumber > 0 ? (" · Circuit #" + pm.circuitNumber) : "")),
                            textMaxW), x + 48, ry + 20, pal.muted);
                    ui.drawChip(this.fontRendererObj, chipX, ry + 7, needTxt, "accent");
                    ui.drawIconTextButton(btnX, ry + 5, 74, 26, RtsIcons.Icon.PLUS,
                            RtsI18n.zhEn("加入队列", "Queue"), "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (pm.itemKey != null) {
                                RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount);
                                lastSnapshotMs = 0L;
                                showToast(RtsI18n.zhEn("已加入队列 · " + pm.displayName + " ×" + pm.requiredCount,
                                        "Queued: " + pm.displayName + " ×" + pm.requiredCount));
                            }
                        }
                    }, null);
                    ry += rowStep;
                }
                ui.drawThinScrollBar(x + w - 14, mY + 2, mH - 4, pScroll, vis, machines.size());
                if (machines.isEmpty()) {
                    ui.drawRow(x + 16, mY, w - 32, 46, false, false);
                    fSub.draw(fSub.trim(RtsI18n.zhEn("当前 Planner 产线方案暂未汇总出机器清单，请在 GTNH Planner 内确认节点后刷新。",
                            "No machines aggregated for this Planner line yet. Confirm nodes in GTNH Planner and refresh."),
                            Math.max(100, w - 52)),
                            x + 26, mY + 15, pal.muted);
                }
            }
        }
    }

    // ======================== 路由 5：仓储网络与基地工作站 ========================

    /** 纯 Java 无头安全的枚举显示文案格式化工具（绝不触发外部 GuiContainer 类加载）。 */
    public static final class Labels {
        private Labels() {}

        public static String formatStationType(StationType type) {
            if (type == null) return RtsI18n.zhEn("未知设备", "Unknown Station");
            switch (type) {
                case CRAFTING_STATION: return RtsI18n.zhEn("工作台", "Crafting Table");
                case VANILLA_FURNACE: return RtsI18n.zhEn("熔炉", "Furnace");
                case ENDER_IO: return "Ender IO";
                case GT_SINGLEBLOCK: return RtsI18n.zhEn("格雷单方块机器", "GT Singleblock");
                case GT_MULTIBLOCK: return RtsI18n.zhEn("格雷多方块机器", "GT Multiblock");
                case TIC_STENCIL_TABLE: return RtsI18n.zhEn("匠魂模板台", "Stencil Table");
                case TIC_PART_BUILDER: return RtsI18n.zhEn("匠魂部件台", "Part Builder");
                case TIC_TOOL_STATION: return RtsI18n.zhEn("工具装配台", "Tool Station");
                case TIC_TOOL_FORGE: return RtsI18n.zhEn("工具锻造台", "Tool Forge");
                case TIC_SMELTERY: return RtsI18n.zhEn("匠魂冶炼炉", "TiC Smeltery");
                case TIC_CASTING_TABLE: return RtsI18n.zhEn("铸造台", "Casting Table");
                case TIC_CASTING_BASIN: return RtsI18n.zhEn("铸造盆", "Casting Basin");
                case CAULDRON: return RtsI18n.zhEn("炼药锅", "Cauldron");
                case WATER_SOURCE: return RtsI18n.zhEn("供水设备", "Water supply");
                case RAILCRAFT_COKE_OVEN: return RtsI18n.zhEn("铁路焦炉", "Coke Oven");
                case STORAGE: return RtsI18n.zhEn("存储容器", "Storage");
                case FLUID_TRASH: return RtsI18n.zhEn("流体垃圾桶", "Fluid Void");
                case PRODUCTION_LINE: return RtsI18n.zhEn("虚拟产线", "Production Line");
                default: return type.name();
            }
        }

        public static String formatAiRoleLabel(AiChatLog.Role role) {
            if (role == null) return RtsI18n.zhEn("AI 助手", "AI Commander");
            switch (role) {
                case USER: return RtsI18n.zhEn("玩家指令", "Player");
                case ASSISTANT: return RtsI18n.zhEn("AI 助手", "AI Commander");
                case TOOL_CALL: return RtsI18n.zhEn("AI · 工具调用", "AI · Tool Call");
                case SYSTEM: return RtsI18n.zhEn("系统消息", "System");
                case ERROR: return RtsI18n.zhEn("错误提示", "Error");
                default: return role.name();
            }
        }
    }

    /** 纯 Java 无头安全的配方树扁平化展开、分支折叠与仅看缺料子树过滤工具。 */
    public static final class TreeFilterPolicy {
        private static final int MAX_FLAT_NODES = 320;

        public static final class FlatNode {
            public final RecipeTreeNode node;
            public final int depth;
            public final String path;
            public final boolean expandable;
            public final boolean collapsed;

            public FlatNode(RecipeTreeNode node, int depth, String path, boolean expandable, boolean collapsed) {
                this.node = node;
                this.depth = depth;
                this.path = path != null ? path : "0";
                this.expandable = expandable;
                this.collapsed = collapsed;
            }
        }

        private TreeFilterPolicy() {}

        public static boolean hasMissingInSubtree(RecipeTreeNode node) {
            if (node == null) return false;
            if (node.missing) return true;
            if (node.children != null) {
                for (int i = 0, n = node.children.size(); i < n; i++) {
                    if (hasMissingInSubtree(node.children.get(i))) {
                        return true;
                    }
                }
            }
            return false;
        }

        public static List<FlatNode> flattenTree(RecipeTreeNode root,
                                                 java.util.Set<String> collapsedPaths,
                                                 boolean missingOnly) {
            if (root == null) return Collections.emptyList();
            List<FlatNode> out = new ArrayList<>();
            appendFlat(root, 0, "0", collapsedPaths, missingOnly, out);
            return out;
        }

        private static void appendFlat(RecipeTreeNode node, int depth, String path,
                                       java.util.Set<String> collapsedPaths,
                                       boolean missingOnly, List<FlatNode> out) {
            if (node == null || out.size() >= MAX_FLAT_NODES) return;
            boolean hasVisibleChildren = false;
            if (node.children != null && !node.children.isEmpty()) {
                if (!missingOnly) {
                    hasVisibleChildren = true;
                } else {
                    for (int i = 0, n = node.children.size(); i < n; i++) {
                        if (hasMissingInSubtree(node.children.get(i))) {
                            hasVisibleChildren = true;
                            break;
                        }
                    }
                }
            }
            boolean collapsed = hasVisibleChildren && collapsedPaths != null && collapsedPaths.contains(path);
            out.add(new FlatNode(node, depth, path, hasVisibleChildren, collapsed));
            if (!hasVisibleChildren || collapsed) return;

            for (int ci = 0, n = node.children.size(); ci < n && out.size() < MAX_FLAT_NODES; ci++) {
                RecipeTreeNode ch = node.children.get(ci);
                if (ch == null) continue;
                if (missingOnly && !hasMissingInSubtree(ch)) continue;
                appendFlat(ch, depth + 1, path + "/" + ci, collapsedPaths, missingOnly, out);
            }
        }
    }

    /** 面向全局搜索的纯 Java 无头安全跨控制台路由匹配器（绝不触发外部 GuiContainer 类加载）。 */
    public static final class GlobalSearchPolicy {
        private static final String INVENTORY_ALIASES = "终端 库存 物品 流体 仓库 搜索 terminal inventory stock items fluids search";

        private GlobalSearchPolicy() {}

        public static boolean matchesRoute(String routeName, String routeLabel, String queryLower) {
            if (queryLower == null) return false;
            String q = queryLower.trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) return false;
            if (routeName != null && routeName.toLowerCase(Locale.ROOT).contains(q)) return true;
            if (routeLabel != null && (routeLabel.toLowerCase(Locale.ROOT).contains(q)
                    || RtsPinyinSearch.matchesPinyin(routeLabel, q))) return true;
            if (routeName == null) return false;
            switch (routeName) {
                case "HOME":
                    return "首页 主页 总览 仪表盘 dashboard overview base workflow".contains(q);
                case "INVENTORY":
                    return INVENTORY_ALIASES.contains(q);
                case "CRAFTING":
                    return "样板 配方 我的样板 patterns craft crafting recipes pinned".contains(q);
                case "QUEUE":
                    return "合成 队列 合成树 queue tree orders".contains(q);
                case "TOOLS":
                    return "工具 常用工具 快捷 tools favorites".contains(q);
                case "AI":
                    return "llm http agent 工具 模型 对话 commander chat tools model".contains(q);
                case "BLUEPRINTS":
                    return "蓝图 流程图 planner blueprint blueprints schematic".contains(q);
                case "STORAGE":
                    return "工作区域 机器 权限 仓储 设备 箱子 基地 范围 移除 恢复 产线 被动保护 黑箱 外置 io ae2 storage station stations chest remove restore area machine line lines passive".contains(q);
                case "LINES":
                    return "产线 黑箱 被动 单机代理 外置 io 输入箱 输出箱 管道 漏斗 line lines production".contains(q);
                case "SPECIAL":
                    return ("农业 作物 农田 养蜂 蜜蜂 神秘时代 坩埚 炼金 注魔 蒸馏 倍矿 要素用料 血魔法 血祭坛 "
                            + "植物魔法 花药台 魔力池注魔 符文祭坛 泰拉凝聚板 白雏菊净化 tc4 crops crop bee bees thaum "
                            + "thaumcraft crucible infusion aspects blood magic altar botania apothecary mana runic "
                            + "terra plate pure daisy").contains(q);
                case "ORESIM":
                    return "矿脉 挖矿 油田 种子 反推 透视 esp ore ores vein veins oil radar seed".contains(q);
                case "TINKERS":
                    return "匠魂 工具 冶炼 部件 tic tinker tinkers smeltery workshop".contains(q);
                case "WORLD":
                    return "世界 投影 拆除 寻路 扳手 导航 world navigation projection demolish".contains(q);
                default:
                    return false;
            }
        }
    }

    public static String formatStationType(StationType type) {
        return Labels.formatStationType(type);
    }

    private static String formatAiRoleLabel(AiChatLog.Role role) {
        return Labels.formatAiRoleLabel(role);
    }

    public boolean acceptFacilitySample(ItemKey key) {
        return route == Route.STORAGE && !overlays.isOpen() && workAreaPage.drop(key);
    }

    private void startBinding() {
        ui.setFocusedInputId(null);
        WorldBinding.get().begin(this);
    }

    private void startUnifiedBinding(UnifiedBindDraft draft) {
        ui.setFocusedInputId(null);
        WorldBinding.get().beginUnified(this, draft);
    }

    void bindingFinished(boolean saved, String message) {
        if (saved) {
            if (route == Route.STORAGE) workAreaPage.areaSaved();
            else if (route == Route.SPECIAL) extraPages.farmSaved();
            lastSnapshotMs = lastSlowSnapshotMs = 0L;
        }
        showToast(message);
    }

    private void openBuilderScreenForRegionDraft() {
        BuilderScreen.setPendingInitialTool(Builder3DHud.Tool.REGION);
        openBuilderScreen(UnifiedCommandDock.DockTab.WORLD);
    }

    private void openBuilderScreen(UnifiedCommandDock.DockTab initialTab) {
        BuilderScreen.setPendingInitialTab(initialTab);
        ClientRtsController ctrl = ClientRtsController.get();
        if (!ctrl.isEnabled()) {
            ctrl.toggleLocalCamera(ctrl.isStartCameraAtPlayerHead());
        } else {
            this.mc.displayGuiScreen(new BuilderScreen(ctrl));
        }
    }

    // ======================== 输入事件路由（统一换算为 Hi-DPI CSS 像素坐标！） ========================

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) {
        recipes.blurBatches();
        if (isModalOpen()) {
            handleModalMouseClicked(mouseX, mouseY, button);
            return;
        }
        if (closing || CommanderIslandTransition.isRunning()) {
            return;
        }
        UiScaleFrame.update(this.mc);
        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);

        if (dividers.dragging()) return;
        if (button == 0 && (craftingDesk() || queuePage()) && !ui.isPopupOpen() && !ui.isOverSearchOverlay(vmx, vmy)
                && dividers.press(vmx, vmy, System.currentTimeMillis())) {
            NeiBridge.clearNeiTextFocus();
            return;
        }
        if (button == 0 && hitShellResizeEdge(vmx, vmy) != 0) {
            long now = System.currentTimeMillis();
            if (now - lastEdgeClickMs <= 320L) {
                lastEdgeClickMs = 0L;
                resizingShellWidth = false;
                RtsConfig.uiCommanderWidthPercent = CommanderLayout.DEFAULT_WIDTH_PERCENT;
                RtsConfig.save();
                computeShellBounds();
                showToast(RtsI18n.zhEn("已还原默认窗口宽度", "Reset window width"));
            } else {
                lastEdgeClickMs = now;
                resizingShellWidth = true;
            }
            NeiBridge.clearNeiTextFocus();
            return;
        }

        if (inventoryVisible && button == 0
                && !overlays.isOpen() && !ui.isPopupOpen() && inCraftSearch.contains(vmx, vmy)) terminal.clickSearch();
        if (button == 3 || button == 4) {
            int next = histIdx + (button == 3 ? -1 : 1);
            if (next >= 0 && next < history.size() && !overlays.isOpen()) {
                navigate(history.get(next), false);
                histIdx = next;
            }
            return;
        }
        if (ui.handleMouseClicked(vmx, vmy, button)
                || (!overlays.isOpen() && !ui.isPopupOpen() && commander.press(vmx, vmy, button))) {
            NeiBridge.clearNeiTextFocus();
            lastSnapshotMs = 0L;
            return;
        }
        super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton, long timeSinceLastClick) {
        if (holdingTerminalStack()) return;
        UiScaleFrame.update(this.mc);
        int mx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int my = UiScaleFrame.fromMcGuiY(mouseY, this.height);
        if (dividers.dragging()) {
            if (clickedMouseButton == 0 && !isModalOpen()) dividers.drag(mx, my);
            return;
        }
        if (resizingShellWidth && clickedMouseButton == 0) {
            int nextPct = CommanderLayout.widthPercentFromEdgeDrag(UiScaleFrame.widthInt(), mx);
            if (nextPct != RtsConfig.uiCommanderWidthPercent) {
                RtsConfig.uiCommanderWidthPercent = nextPct;
                computeShellBounds();
            }
            return;
        }
        if (clickedMouseButton == 0 && !overlays.isOpen() && !ui.isPopupOpen() && !ui.isOverSearchOverlay(mx, my) && recipeCanvas.drag(mx, my)) return;
        if (overlays.drag(mx, my, clickedMouseButton, timeSinceLastClick)) return;
        if (!overlays.isOpen() && commander.drag(mx, my, clickedMouseButton, timeSinceLastClick)) return;
        ui.handleMouseDragged(mx, my);
        super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
    }

    @Override
    protected void mouseMovedOrUp(int mouseX, int mouseY, int state) {
        if (state == 0 && dividers.finish()) return;
        if (state == 0 && resizingShellWidth) {
            resizingShellWidth = false;
            RtsConfig.save();
        }
        if (state == 0) recipeCanvas.release();
        if (state >= 0) ui.handleMouseReleased();
        int x = UiScaleFrame.fromMcGuiX(mouseX, width), y = UiScaleFrame.fromMcGuiY(mouseY, height);
        if (overlays.release(x, y, state) || commander.up(x, y, state)) return;
        if (isModalOpen()) return;
        // 终端按下时已完成点击，松开到窗口外不能再让 GuiContainer 处理丢弃。
        if (holdingTerminalStack()) return;
        super.mouseMovedOrUp(mouseX, mouseY, state);
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0 && !dividers.dragging()) {
            int mcMx = Mouse.getEventX() * this.width / Math.max(1, this.mc.displayWidth);
            int mcMy = this.height - Mouse.getEventY() * this.height / Math.max(1, this.mc.displayHeight) - 1;
            if (overlays.isOpen()) {
                overlays.scrollAt(UiScaleFrame.fromMcGuiX(mcMx, width), UiScaleFrame.fromMcGuiY(mcMy, height), wheel);
            } else {
                UiScaleFrame.update(this.mc);
                int vmx = UiScaleFrame.fromMcGuiX(mcMx, this.width);
                int vmy = UiScaleFrame.fromMcGuiY(mcMy, this.height);
                if (!ui.isPopupOpen() && !ui.isOverSearchOverlay(vmx, vmy) && recipeCanvas.wheel(vmx, vmy, wheel)) return;
                if (!ui.handleMouseWheel(vmx, vmy, wheel) && !ui.isPopupOpen() && !commander.wheel(vmx, vmy, wheel)
                        && isPointInRtsPanel(mcMx, mcMy)) {
                    stageScroll = Math.max(0, stageScroll + LiquidWidgets.computeWheelRowDelta(wheel, isShiftKeyDown()));
                }
            }
        }
    }

    @Override
    public void handleKeyboardInput() {
        int rawKey = Keyboard.getEventKey();
        char rawChar = Keyboard.getEventCharacter();
        if (!Keyboard.getEventKeyState()
                && !cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")
                && rawKey == Keyboard.KEY_NONE
                && Character.isDefined(rawChar)
                && rawChar != '\0') {
            this.keyTyped(rawChar, rawKey);
            return;
        }
        super.handleKeyboardInput();
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (holdingTerminalStack()) {
            handleModalKeyTyped(typedChar, keyCode);
            return;
        }
        if (overlays.handleKeyTyped(ui, typedChar, keyCode, new Consumer<String>() {
            @Override public void accept(String s) { showToast(s); }
        })) {
            return;
        }
        if (ui.handleKeyTyped(typedChar, keyCode)) return;
        if (!NeiBridge.isAnyTextFieldFocused() && !ui.isPopupOpen()) {
            if (keyCode == Keyboard.KEY_ESCAPE && ToolShelf.TOOLS.contains(route)) { navigate(Route.TOOLS); return; }
            if (isCtrlKeyDown() && keyCode == Keyboard.KEY_F) {
                if (queuePage()) findPattern();
                else if (inventoryVisible && (!recipesVisible || desk.inventory().contains(pointerX - shellX, pointerY - shellY)))
                    ui.setFocusedInputId(inCraftSearch.id);
                else if (recipesVisible) terminal.patterns().focusSearch();
                else ui.setFocusedInputId(inGlobalSearch.id);
                return;
            }
            if (keyCode == Keyboard.KEY_ESCAPE && route == Route.STORAGE && workAreaPage.back()) return;
            if (keyCode == Keyboard.KEY_ESCAPE && queuePage() && board.back()) return;
            if (keyCode == Keyboard.KEY_ESCAPE && craftingDesk()) {
                if (terminal.cancelReview()) return;
                if (recipesVisible && (!RtsConfig.uiCombinedTerminal && board.back() || terminal.patterns().back())) return;
                if (isPatternEditor()) { openCraftingSubTab("patterns"); return; }
            }
            if (keyCode == Keyboard.KEY_ESCAPE && inTree()) {
                openCraftingSubTab("queue");
                return;
            }
            if (terminalKey(keyCode)) return;
        }

        int invKeyCode = (this.mc != null && this.mc.gameSettings != null && this.mc.gameSettings.keyBindInventory != null)
                ? this.mc.gameSettings.keyBindInventory.getKeyCode() : 0;
        NeiBridge.KeyRoutingPolicy.KeyAction keyAct = NeiBridge.KeyRoutingPolicy.resolveCommanderKey(
                keyCode,
                invKeyCode,
                NeiBridge.isAnyTextFieldFocused(),
                ui.hasFocusedInput(),
                ui.isPopupOpen(),
                overlays.isOpen());
        switch (keyAct) {
            case UNFOCUS_NEI_TEXT:
                NeiBridge.clearNeiTextFocus();
                return;
            case BLOCK_CLOSE_WHILE_TYPING:
                return;
            case CLOSE_POPUP_OR_MODAL:
                if (ui.handleEscape()) return;
                if (overlays.isOpen()) { overlays.close(ui); return; }
                return;
            case ANIMATED_CLOSE:
                requestAnimatedClose();
                return;
            default:
                break;
        }
        if ((keyCode == Keyboard.KEY_ESCAPE || keyCode == invKeyCode)
                && HeadlessContainerHelper.hasActiveHeadlessContainer()) {
            requestAnimatedClose();
            return;
        }
        if (NeiBridge.isAnyTextFieldFocused()) {
            super.keyTyped(typedChar, keyCode);
            return;
        }
        if (overlays.isOpen()) return;
        if (typedChar == '[' || typedChar == ']') {
            RtsTheme.ThemeDef next = RtsTheme.cycle(typedChar == ']' ? 1 : -1);
            LiquidGlassRenderer.triggerThemeWave(shellX + shellW * 0.5f, shellY + shellH * 0.5f, next.base.accent);
            String tShort = formatThemeShort(next);
            String tFull = formatThemeFull(next);
            MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("当前主题", "Theme"), tShort, "info");
            showToast(RtsI18n.zhEn("已切换主题：" + tFull, "Theme switched: " + tFull));
            return;
        }
        int stopKeyCode = RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
        if (stopKeyCode != 0 && keyCode == stopKeyCode && !isCtrlKeyDown()) {
            if (isShiftKeyDown()) {
                RtsUiApi.get().stopAll(true);
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("一键急停", "Emergency Stop"),
                        RtsI18n.zhEn("全部自动化与建造已强制停止", "All automation & auto-build force-stopped"), "err");
                showToast(RtsI18n.zhEn("已触发一键急停 [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]",
                        "Emergency stop triggered [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]"));
            } else {
                String msg = TaskManager.get().togglePauseOrStopFromHotkey();
                if (msg != null && !msg.isEmpty()) showToast(msg);
            }
            lastSnapshotMs = 0L;
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }
}
