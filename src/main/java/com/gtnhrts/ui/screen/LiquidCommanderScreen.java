package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.client.UnattendedMouse;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.features.mining.ExplorationPreferences;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ItemKeyAdapter;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.FailureLog;
import com.gtnhrts.LogFolder;
import com.gtnhrts.api.ui.AiChatLog;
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
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.recipe.DisabledRecipes;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.recipe.MissingMachineCraft;
import com.gtnhrts.api.ui.TreeReturnStack;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.screen.CommanderBars.Tone;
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
        INVENTORY(RtsIcons.Icon.STORAGE, "库存", "Inventory", false),
        AI(RtsIcons.Icon.AI_SPARK, "AI 助手", "AI Assistant", false),
        CRAFTING(RtsIcons.Icon.PATTERN, "样板", "Patterns", false),
        TASKS(RtsIcons.Icon.LIST, "任务列表", "Tasks", false),
        QUEUE(RtsIcons.Icon.TREE, "合成树", "Craft tree", false),
        BLUEPRINTS(RtsIcons.Icon.BLUEPRINTS, "蓝图库", "Blueprints", false),
        STORAGE(RtsIcons.Icon.WORKAREA, "工作区", "Workspace", false),
        LINES(RtsIcons.Icon.LINES, "产线管理", "Production Lines", false),
        SPECIAL(RtsIcons.Icon.SPECIAL_LEAF, "农业与魔法", "Farming & Magic", true),
        ORESIM(RtsIcons.Icon.ORESIM, "世界探索", "Exploration", true),
        TINKERS(RtsIcons.Icon.TINKERS, "匠魂工坊", "Tinkers' Workshop", true),
        WORLD(RtsIcons.Icon.WORLD, "建造与拆除", "Build & Demolish", true),
        TOOLS(RtsIcons.Icon.TOOLBOX, "工具", "Tools", false);

        static final List<Route> PRIMARY = List.of(HOME, INVENTORY, CRAFTING, TASKS, QUEUE, STORAGE, TOOLS);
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
    private final LiquidCommanderPages extraPages = new LiquidCommanderPages(() -> navigate(Route.TOOLS));

    private Route route = Route.HOME;
    private final List<Route> history = new ArrayList<>();
    private int histIdx = 0;
    private static String lastLight = RtsConfig.DEFAULT_UI_THEME_ID;
    private static String lastDark = "classic-dark";
    private int stageScroll = 0;

    private String aiSubTab = "chat";
    private int aiSelectedToolIdx = 0;
    private String aiToolResult = "";
    private int lastAiMsgCount = 0;
    private String craftSubTab = "patterns";
    private final CraftTerminal terminal = new CraftTerminal(this, ui, this::showToast);
    private final MachineStatusPage dashboard = new MachineStatusPage(ui, this, this::showToast);
    private String bpSubTab = "library";
    private String bpSelectedFile = "";
    private int selectedPlannerIdx = 0;
    private final WorkAreaPage workAreaPage = new WorkAreaPage(ui, this::showToast, this::startUnifiedBinding);

    private final PanelNotices notices = new PanelNotices();

    private LiquidWidgets.TextInput inGlobalSearch;
    private LiquidWidgets.TextInput inCraftSearch;
    private LiquidWidgets.TextInput inAiPrompt;
    private final ChatComposer composer = new ChatComposer();
    private LiquidWidgets.TextInput inAiToolArgs;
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
    private boolean visitingNei;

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
        return td.shortName();
    }

    private static String formatThemeFull(RtsTheme.ThemeDef td) {
        if (td == null) return "";
        return td.name();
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

    // 合成树交互式分支折叠 + 仅看缺料筛选 + 缓存的 ItemStack 图标
    private final RecipeTreeCanvas recipeCanvas = new RecipeTreeCanvas(ui, this::resolveTreeIcon);
    private enum RecipeSaveMode { ORDER_ONLY, PATTERN }
    private RecipeSaveMode recipeSaveMode = RecipeSaveMode.ORDER_ONLY;
    final PatternTreeDraft patternTree = new PatternTreeDraft();
    boolean returnToHistory;
    private boolean treeMissingOnly = false;
    private final java.util.Set<String> collapsedTreePaths = new java.util.HashSet<>();
    private final java.util.Map<ItemKey, ItemStack> treeIconCache = new java.util.HashMap<>();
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
    private record Location(Route route, String ai, String craft, String blueprints,
                            WorkAreaPage.Tab workArea, String special, String ore, String observations, String world) {}
    private static Location lastLocation;

    /** 普通打开操作返回上次的页面。指定 Route 的定向入口仍使用各自的默认标签。 */
    public LiquidCommanderScreen() {
        this(lastLocation == null ? Route.HOME : lastLocation.route());
        Location saved = lastLocation;
        if (saved == null) return;
        aiSubTab = "tools".equals(saved.ai()) ? "tools" : "chat";
        craftSubTab = saved.craft();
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
        if (route == Route.QUEUE) craftSubTab = "tree";
        this.history.add(this.route);
    }

    private boolean closeAfterToolChoice;

    public static boolean chooseToolMaterial(net.minecraft.client.Minecraft mc, GtCraftTools.Role role,
                                             java.util.function.Predicate<String> choose) {
        boolean opened = mc.currentScreen == null;
        if (!opened && !(mc.currentScreen instanceof LiquidCommanderScreen)) return false;
        var screen = opened ? new LiquidCommanderScreen(Route.CRAFTING) : (LiquidCommanderScreen) mc.currentScreen;
        if (screen.closing || screen.isModalOpen() || screen.ui.isPopupOpen()) return false;
        if (opened) mc.displayGuiScreen(screen);
        if (mc.currentScreen != screen) return false;
        screen.ui.setFocusedInputId(null);
        screen.overlays.openToolPicker(new ToolMaterialPicker(role, true, choose));
        screen.closeAfterToolChoice = opened;
        return true;
    }

    void openStorageSettings() {
        ui.setFocusedInputId(null);
        ui.closePopup();
        overlays.openSettings(com.gtnhrts.ui.core.settings.SettingsSectionId.HELPERS);
    }

    public void openSettingsModal() {
        ui.setFocusedInputId(null);
        ui.closePopup();
        overlays.open(LiquidOverlays.Sheet.SETTINGS);
    }

    void openFaults() {
        navigate(Route.STORAGE);
        workAreaPage.open("faults");
        commander.invalidate();
    }

    void checkStock() {
        if (!holdingTerminalStack()) workAreaPage.checkStock(pointerX, pointerY);
    }

    public void openCraftingSubTab(String subTab) {
        if (subTab != null && !subTab.isEmpty()) {
            if ("search".equals(subTab)) {
                navigate(Route.INVENTORY);
                return;
            }
            if ("queue".equals(subTab)) {
                focusQueue();
                return;
            }
            boolean wasTree = inTree();
            Route next = "tree".equals(subTab) ? Route.QUEUE : Route.CRAFTING;
            returnToHistory = false;
            if (next != route) navigate(next);
            else if (wasTree) recipes.commit();
            board.back();
            this.craftSubTab = subTab;
            this.stageScroll = 0;
            if ("tree".equals(subTab)) {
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

    private void refreshSnapshotsIfNeeded(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && cachedGlobalStatus != null && (now - lastSnapshotMs) < 120L) {
            return;
        }
        lastSnapshotMs = now;
        cachedGlobalStatus = RtsUiApi.get().getGlobalStatus();
        cachedQueueEntries = RtsUiApi.crafting().getQueueEntries();
        if (inTree() || onBoard() && !cachedQueueEntries.isEmpty()) {
            RtsUiApi.crafting().observeQueuePreview();
        }
        cachedActiveJob = RtsUiApi.crafting().getActiveJob();
        cachedTaskReport = TaskManager.get().taskReport();
        if (!holdingTerminalStack()) board.update(cachedQueueEntries, cachedActiveJob, cachedTaskReport);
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
            return;
        }
        if ((now - lastSlowSnapshotMs) >= 220L) {
            lastSlowSnapshotMs = now;
            switch (slowRefreshStep++ % 4) {
                case 0 -> { refreshStationsSnapshot(); return; }
                case 1 -> refreshBlueprintsSnapshot();
                case 2 -> refreshPlannerSnapshot(true);
                default -> refreshOreVeinCountSnapshot();
            }
        }
        if (route == Route.STORAGE && workAreaPage.showingStatus()) {
            if (dashboard.stale(mc)) refreshStationsSnapshot();
            else dashboard.refreshOrders(mc, cachedGlobalStatus.playerPos);
        }
    }

    private void refreshStationsSnapshot() {
        var stations = RtsUiApi.crafting().getStationsSortedByDistance();
        cachedStationsSorted = stations;
        if (route == Route.STORAGE && workAreaPage.showingStatus() && cachedGlobalStatus != null)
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

        registerOrRefreshInputs();
        lastInitNanos = System.nanoTime() - initT0;
    }

    private void registerOrRefreshInputs() {
        inGlobalSearch = ui.registerInput("global_search", "",
                RtsI18n.zhEn("搜索页面、设备、物品、矿脉", "Search pages, devices, items and veins"), 48);
        inGlobalSearch.onEscape = this::clearGlobalSearch;
        inCraftSearch = ui.registerInput("craft_search", "",
                RtsI18n.zhEn("搜库存 / @模组", "Search inventory / @mod"), 48);
        inAiPrompt = ui.registerInput("ai_prompt", "",
                RtsI18n.zhEn("输入指令…", "Enter a command…"), 160);
        inAiToolArgs = ui.registerInput("ai_targs", "{}",
                RtsI18n.zhEn("工具 JSON 参数", "Tool JSON arguments"), 160);
        inBpSearch = ui.registerInput("bp_search", "",
                RtsI18n.zhEn("搜索蓝图…", "Search blueprints…"), 40);
        workAreaPage.registerInputs();
        extraPages.registerInputs(ui);
        lastSyncedLangCode = RtsI18n.activeLanguageCode();
    }

    /** 菜单绑定打开时看到的树。库存刷新可以替换树，但不能把旧菜单的操作套到新订单上。 */
    private final class RecipeChoiceContext {
        final ProductionQueue.QueueEntry entry;
        final ProductionPlan displayed;
        final RecipeTreeNode node;
        final ItemKey item;
        final int orderCount;
        final int generation = ClientWarmupManager.currentSessionGeneration();
        final long revision = ProductionQueue.get().manualPinsRevision();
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
                    && revision == queue.manualPinsRevision()
                    && (queue.getEntries().contains(entry) || queue.getLastDiagnosticEntry() == entry
                        || patternTree.acceptsChoice(entry, displayed, item))
                    && (entry.target.equals(displayed.target) || entry.displayTarget().equals(displayed.target))
                    && entry.getCount() == orderCount
                    && disabled == queue.disabledRecipes() && pins.equals(queue.getEffectivePinnedRecipes(entry));
        }
    }

    private boolean checkRecipeChoice(RecipeChoiceContext choice) {
        boolean current = choice != null && choice.current();
        if (current && canEditRoute(choice.entry)) return true;
        ui.closePopup();
        if (!current) {
            refreshView();
            showToast(zhEn("订单或用料已更改，请在当前树上重新选择", "Order or inputs changed. Select the item again."));
        }
        return false;
    }

    private boolean canEditRoute(ProductionQueue.QueueEntry entry) {
        if (!TaskManager.get().isExecutingEntry(entry)) return true;
        showToast(RtsI18n.zhEn("已经开始合成，暂时不能换做法", "This order is already running"));
        return false;
    }

    private void openRecipeChoices(ProductionQueue.QueueEntry entry, ProductionPlan displayed, RecipeTreeNode node,
                                   int x, int y) {
        if (entry == null || displayed == null || node == null || node.item == null) return;
        var choice = new RecipeChoiceContext(entry, displayed, node);
        if (!choice.current()) {
            checkRecipeChoice(choice);
            return;
        }
        boolean locked = TaskManager.get().isExecutingEntry(entry);
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            showToast(zhEn("正在读取做法，请稍后再试", "Recipe index is loading. Try again shortly."));
            return;
        }
        var item = choice.item;
        boolean paused = node != displayed.rootTree && ProductionQueue.get().isPatternPaused(item);
        locked |= paused;
        var actions = new ArrayList<LiquidWidgets.MenuOption>();
        String pinned = ProductionQueue.lookupPinnedValue(choice.pins, item);
        String currentPin = pinned;
        if ((currentPin == null || currentPin.isEmpty()) && node.recipe != null) {
            currentPin = PinnedRecipeSpec.encodeIndexedChoice(node.recipe.physical());
        }
        final String editPin = currentPin;
        var indexed = CraftingUiApi.get().treeRecipeChoices(item);
        var selected = indexed.selected(node.recipe == null ? null : node.recipe.physical(), pinned);
        if (!locked && editPin != null && !editPin.isBlank() && indexed.recipes().stream()
                .filter(step -> PinnedRecipeSpec.matchesExactRecipe(step, editPin)).findFirst()
                .map(step -> PatternEditor.hasEditableInput(new PatternInputs(step, indexed.recipes(), editPin),
                        displayed.initialStockSnapshot)).orElse(false)) {
            actions.add(LiquidWidgets.MenuOption.editInputs(item, () -> {
                if (!checkRecipeChoice(choice)) return;
                ui.closePopup();
                terminal.patterns().openForTreeNode(item, editPin, newPin -> applyDiagnosticChoice(choice, newPin));
            }));
        }
        if (!locked && node != displayed.rootTree && !item.equals(entry.target)
                && !entry.kitTargets().containsKey(item)) {
            boolean useStock = ProductionQueue.useStock(choice.pins, item);
            actions.add(LiquidWidgets.MenuOption.stock(useStock, ProductionQueue.stockOnly(choice.pins, item), () -> {
                if (!checkRecipeChoice(choice)) return;
                ui.closePopup();
                choice.entry.setUseStock(item, !useStock);
                refreshRoute(choice.entry, false);
            }));
        }

        var queue = ProductionQueue.get();
        int count = ProductionQueue.childDemand(displayed.rootTree, item);
        if (count > 0 && !item.equals(entry.target)) {
            actions.add(LiquidWidgets.MenuOption.separateOrder(item, count, () -> {
                if (!choice.current()) { checkRecipeChoice(choice); return; }
                ui.closePopup();
                OrderShortcuts.makeFirst(queue, entry, displayed.rootTree, item, node,
                        this::showChildOrder, CraftingUiApi.get()::requestQueuePreview);
            }));
        }
        var shortcut = OrderShortcuts.pattern(queue, item, node, pinned, pinned);
        if (shortcut.pin() != null) {
            actions.add(LiquidWidgets.MenuOption.savePattern(shortcut.saved(), () -> {
                if (!choice.current()) { checkRecipeChoice(choice); return; }
                if (!shortcut.save(queue, () -> {
                    if (entry == patternTree.entry()) patternTree.refresh(displayed);
                    CraftingUiApi.get().requestQueuePreview();
                    refreshView();
                    openRecipeChoices(entry, displayed, node, x, y);
                })) showToast(zhEn("无法保存样板，请检查做法", "Could not save pattern"));
            }));
        }
        if (locked) {
            var reason = paused ? zhEn("样板已暂停，可在样板页右键恢复", "Pattern paused. Resume it in Patterns.")
                    : zhEn("此订单正在执行，暂时不能换做法", "This order is running. Its method is locked.");
            ui.openRecipeMenu("craft_diagnostic_choices", x, y,
                    zhEn("选择生产方式 · ", "Choose method · ") + RecipeLabels.name(item), actions,
                    List.of(LiquidWidgets.MenuOption.item(reason, false, null)));
            return;
        }

        // 只比较本层还要做的数量。库存来源与当前的树完全一致。
        var stock = new RecipeStock(displayed.initialStockSnapshot);
        int demand = RecipeStock.demand(node, node == displayed.rootTree);
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        for (int i = 0; i < indexed.recipes().size(); i++) {
            RecipeStep step = indexed.recipes().get(i);
            boolean match = i < indexed.matchingCount();
            var equipment = match ? RecipeMenuRow.Equipment.MATCHED : RecipeMenuRow.Equipment.MISSING;
            boolean keepSelection = pinned != null && step == selected;
            String pin = keepSelection ? pinned : PinnedRecipeSpec.encodeMenuChoice(step, null,
                    displayed.initialStockSnapshot);
            var shown = keepSelection ? PinnedRecipeSpec.narrowStepToPinnedInputs(step, pin) : step;
            var row = RecipeMenuRow.compare(shown, equipment, indexed.station(step), stock, demand);
            options.add(LiquidWidgets.MenuOption.recipe(row, step == selected,
                    i > 0 && i == indexed.matchingCount(), () -> applyDiagnosticChoice(choice, pin)));
        }
        if (options.isEmpty()) options.add(LiquidWidgets.MenuOption.item(
                zhEn("没有可用的做法", "No enabled recipes for this item"), false, null));
        ui.openRecipeMenu("craft_diagnostic_choices", x, y,
                zhEn("选择生产方式 · ", "Choose method · ") + RecipeLabels.name(node.item), actions, options);
        var parent = RecipeAlternatives.parent(displayed.rootTree, node);
        if (parent == null || parent.recipe == null || parent.item == null || queue.isPatternPaused(parent.item)) return;
        var parentChoice = new RecipeChoiceContext(entry, displayed, parent);
        String parentPin = ProductionQueue.lookupPinnedValue(choice.pins, parentChoice.item);
        var physical = parent.recipe.physical();
        var original = CraftingUiApi.get().treeRecipeChoices(parentChoice.item).recipes().stream()
                .filter(step -> step.sameIndexedRecipe(physical))
                .findFirst().orElse(physical);
        var candidates = RecipeAlternatives.collect(parent, node, original, parentPin, displayed.initialStockSnapshot,
                () -> PatternEditor.knownVariants(original));
        var materials = candidates == null ? null : candidates.visible(key ->
                com.gtnhrts.compat.nei.NeiBridge.hiddenIngredient(key)
                        && CraftingUiApi.get().treeRecipeChoices(key).recipes().isEmpty());
        if (materials != null) ui.alternatives(materials, option -> {
            if (!checkRecipeChoice(parentChoice)) return;
            String next = materials.pin(option);
            if (next == null) {
                showToast(zhEn("无法确认原料槽，请重新选择做法", "Cannot verify the input slot. Choose the recipe again."));
                return;
            }
            ui.closePopup();
            boolean saved = selectTreeRecipe(entry, parentChoice.item, next);
            if (!ProductionQueue.useStock(parentChoice.pins, parentChoice.item))
                entry.setUseStock(parentChoice.item, false);
            refreshRoute(entry, saved);
        });
    }

    private void openInNei(ProductionQueue.QueueEntry order, ItemKey item, ItemStack icon, boolean usage, ItemKey parent) {
        var queue = ProductionQueue.get();
        queue.clearPendingResolution();
        if (order != null && !TaskManager.get().isExecutingEntry(order)) {
            queue.beginTreeResolution(order, item, icon, usage ? parent : null, patternTree.entry() == order);
        }
        visitingNei = true;
        try {
            if (usage) NeiBridge.openUsagesFor(item, icon);
            else NeiBridge.openRecipesFor(item, icon);
        } finally {
            visitingNei = false;
            if (mc.currentScreen == this) {
                queue.clearPendingResolution();
                showToast(usage ? zhEn("NEI 中没有可用的用途", "No NEI usages found")
                        : zhEn("NEI 中没有可用的配方", "No NEI recipes found"));
            }
        }
    }

    /** NEI holds the original screen. Reuse its draft, viewport, selection and return location. */
    public void resumeRecipeChoice(ProductionQueue.QueueEntry order, ItemKey key) {
        if (order != null && order == patternTree.entry()) patternTree.refresh();
        else CraftingUiApi.get().requestQueuePreview();
        if (inTree()) recipes.focus(key);
        refreshView();
    }

    private void savePattern(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        ui.closePopup();
        if (pin == null && choice.node.recipe == null) {
            showToast(zhEn("请先选择当前做法", "Choose a recipe first"));
            return;
        }
        var candidates = ProductionQueue.get().stockOnlyDeletions(choice.entry, choice.node);
        if (candidates.isEmpty()) {
            commitPatterns(choice, pin, Map.of());
        } else {
            ui.setScrollOffset("stock_only_review", 0);
            overlays.confirm(ui, new PatternSaveConfirmation(choice.item, candidates,
                    delete -> commitPatterns(choice, pin, delete ? candidates : Map.of())));
        }
    }

    private boolean commitPatterns(RecipeChoiceContext choice, String pin, Map<ItemKey, String> deletes) {
        if (!checkRecipeChoice(choice)) return false;
        int count = ProductionQueue.get().saveTreePatterns(choice.entry, choice.node, choice.item, pin, deletes);
        if (count == 0) {
            showToast(zhEn("未能保存样板，请检查做法和存档", "Could not save pattern. Check the method and world storage."));
            return false;
        }
        refreshRoute(choice.entry, true);
        if (!deletes.isEmpty()) showToast(zhEn("已保存 " + count + " 张样板，删除 " + deletes.size() + " 张",
                "Saved " + count + " patterns, deleted " + deletes.size()));
        else showToast(count == 1 ? zhEn("已保存样板 · ", "Pattern saved · ") + RecipeLabels.name(choice.item)
                : zhEn("已保存 " + count + " 张样板", "Saved " + count + " patterns"));
        return true;
    }

    private void openDisabledRecipes(ProductionQueue.QueueEntry entry, int x, int y) {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        ProductionQueue.get().disabledRecipes().entries().forEach((signature, saved) ->
                options.add(new LiquidWidgets.MenuOption(
                        RtsI18n.zhEn("恢复 · ", "Restore · ") + saved.name + " · " + RtsI18n.machineName(saved.machine),
                        saved.ingredients, null, false, false, false, () -> {
                            ProductionQueue.get().restoreRecipe(signature);
                            refreshDisabledRecipes(entry);
                            showToast(RtsI18n.zhEn("已恢复做法 · ", "Restored · ") + saved.name);
                        })));
        ui.openContextMenu("craft_disabled", x, y, RtsI18n.zhEn("已停用的做法 · 点击恢复",
                "Disabled in this world · Click to restore"), options);
    }

    private void refreshDisabledRecipes(ProductionQueue.QueueEntry entry) {
        recipes.cancelSearch();
        ui.closePopup();
        collapsedTreePaths.clear();
        lastSnapshotMs = 0L;
        if (entry == patternTree.entry()) patternTree.refresh();
        CraftingUiApi.get().requestQueuePreview();
    }


    private void applyDiagnosticChoice(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        ui.closePopup();
        refreshRoute(choice.entry, selectTreeRecipe(choice.entry, choice.item, pin));
    }

    boolean selectTreeRecipe(ProductionQueue.QueueEntry entry, ItemKey item, String pin) {
        var result = ProductionQueue.get().selectTreeRecipe(entry, item, pin);
        if (result == ProductionQueue.TreeSelection.SAVE_FAILED)
            showToast(zhEn("已换做法，样板保存失败", "Method changed, but the pattern could not be saved"));
        return result == ProductionQueue.TreeSelection.SAVED;
    }

    void refreshRoute(ProductionQueue.QueueEntry row, boolean saved) {
        recipes.cancelSearch();
        boolean draft = row == patternTree.entry();
        if (draft) patternTree.refresh();
        else ProductionQueue.get().invalidateAfter(row);
        if (!draft || saved) CraftingUiApi.get().requestQueuePreview();
        collapsedTreePaths.clear();
        ui.setScrollOffset("craft_tree_nodes", 0);
        lastSnapshotMs = 0L;
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        commander.tick();
        overlays.tick();
        terminal.patterns().tickModal();
        if (closeAfterToolChoice && !overlays.isOpen()) {
            closeAfterToolChoice = false;
            requestAnimatedClose();
        }
        recipes.tick();
        if (inTree()) patternTree.tick();
    }

    @Override
    public void onGuiClosed() {
        lastLocation = new Location(route, aiSubTab, craftSubTab, bpSubTab,
                workAreaPage.selectedTab(), extraPages.specialTab, extraPages.oreTab,
                extraPages.crackerObsTab, extraPages.worldSubTab);
        recipes.cancelSearch();
        if (!visitingNei) { recipes.close(); clearParents(); }
        dividers.finish();
        commander.release();
        if (visitingNei) {
            overlays.suspendModal();
            terminal.patterns().suspendModal();
        } else {
            overlays.dispose();
            terminal.patterns().disposeModal();
        }
        terminal.leave();
        terminal.returnHeld();
        extraPages.flushCropStats();
        extraPages.saveExploration();
        recipeCanvas.release();
        ui.closePopup();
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
        if (!overlays.isOpen() && workAreaPage.confirmDiscard(this::requestAnimatedClose)) return;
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

    public boolean closingCommander() {
        return closing;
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
        int[] rect = overlays.avoidRect(this);
        if (rect != null) return rect;
        int[] patternCss = terminal.patterns().modalBoundsCss();
        return patternCss == null ? null
                : new CommanderBounds(patternCss[0], patternCss[1], patternCss[2], patternCss[3]).toMcGui(width, height);
    }

    public void onQueueMutatedFromNei() {
        onQueueMutatedFromNei(zhEn("已加入任务列表", "Added to tasks"));
    }

    public void onQueueMutatedFromNei(String message) {
        lastSnapshotMs = 0L;
        showToast(message);
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack) {
        openQuantityPicker(key, stack, null);
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack, String pinnedMachineId) {
        overlays.openQuantityPicker(ui, key, stack, pinnedMachineId, () -> lastSnapshotMs = 0L);
    }

    public void editQueueEntryQuantity(CraftingUiApi.QueueEntrySnapshot item) {
        if (item == null) return;
        ProductionQueue.QueueEntry entry = ProductionQueue.get().findByEntryId(item.entryId);
        if (entry == null || entry.isToolUpgrade()) {
            showToast(zhEn("任务已移除或正在为指定工具换件", "Order removed or bound to a specific tool"));
            return;
        }
        overlays.openQueueQuantityEditor(ui, entry, () -> {
            lastSnapshotMs = 0L;
            refreshView();
        });
    }

    public boolean holdingTerminalStack() {
        return terminal.carrying();
    }

    public boolean isModalOpen() {
        return overlays.isOpen() || terminal.patterns().hasModal() || holdingTerminalStack();
    }

    /** 由 {@link NeiBridge} 在 NEI LayoutManager 抢占 R/U/A/O/Backspace 之前直接分发的模态窗按键路由。 */
    public boolean handleModalKeyTyped(char typedChar, int keyCode) {
        if (holdingTerminalStack()) {
            if (keyCode == Keyboard.KEY_ESCAPE || keyCode == mc.gameSettings.keyBindInventory.getKeyCode())
                terminal.returnHeld();
            return true;
        }
        if (isModalOpen() && terminalKey(keyCode)) return true;
        // 与鼠标和绘制次序一致。样板编辑器上方的确认框必须先收到 Esc。
        if (!overlays.isOpen()) return terminal.patterns().modalKey(typedChar, keyCode);
        if (!overlays.handleKeyTyped(ui, typedChar, keyCode, this::showToast) && keyCode == Keyboard.KEY_ESCAPE) {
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
        pointerX = vmx;
        pointerY = vmy;
        if (holdingTerminalStack()) terminal.placeHeld(vmx, vmy, button);
        else if (overlays.isOpen()) overlays.click(ui, vmx, vmy, button);
        else terminal.patterns().modalClick(vmx, vmy, button);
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
        if (inTree()) { recipes.leave(); clearParents(); returnToHistory = false; }
        if (target == Route.QUEUE) craftSubTab = "tree";
        else if (target == Route.INVENTORY || target == Route.CRAFTING) craftSubTab = "patterns";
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
        notices.add(msg, false, System.currentTimeMillis());
    }

    void showResult(UiActionResult result) {
        if (result != null) notices.add(result.message, !result.ok, System.currentTimeMillis());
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
        if (dividers.dragging() && (!Mouse.isButtonDown(0) || !craftingDesk() || isModalOpen())) dividers.finish();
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
    private record TaskBar(boolean running, boolean paused, boolean automation, boolean recovery, boolean reporting, long reportId,
                           int queue, int issues, String target, int done, int total) {}

    private TaskBar taskBar() {
        var job = cachedActiveJob;
        boolean running = job != null && job.active;
        return new TaskBar(running, running && job.isPausedOrSuspended(), TaskManager.get().isAutoControlActive(),
                cachedGlobalStatus.hasRecoverableJob, RtsConfig.autoReportFailures, FailureLog.lastReport(),
                cachedQueueEntries.size(), board.faultCount(),
                running ? job.targetName : "", running ? job.completedStages : 0, running ? job.totalStages : 0);
    }

    private record ViewKey(Route route, String tab, String lang, CommanderFrame frame, TaskBar task, boolean combined,
                           UiDensity density, Object content, CommanderBounds dock) {}

    private Object craftingSide;
    private boolean inventoryVisible, recipesVisible;
    private final TerminalDividers dividers = new TerminalDividers();
    private CraftingLayout desk;

    int slotPitch() { return InventoryLayout.slotPitch(UiScaleFrame.widthInt(), width); }

    private boolean inTree() { return route == Route.QUEUE; }
    private boolean onBoard() { return route == Route.HOME || route == Route.TASKS; }

    private boolean craftingDesk() {
        return route == Route.INVENTORY || route == Route.CRAFTING;
    }

    void showChildOrder(String tab) {
        board.revealSelectedOrder();
        openCraftingSubTab(tab);
    }

    void focusQueue() {
        openBoard(Route.TASKS);
    }

    private void openBoard(Route destination) {
        board.clearIssueFilter();
        navigate(destination);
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

    void orderPattern(SavedPattern saved) {
        terminal.patterns().openSaved(saved, false);
    }

    private Object prepareCrafting(CraftingLayout layout) {
        // The inventory is a real container. Hold the other column still during a pick/place sequence.
        if (recipesVisible && (craftingSide == null || !holdingTerminalStack()))
            craftingSide = terminal.patterns().prepare();
        Object left = inventoryVisible ? terminal.prepare(inCraftSearch, isModalOpen(), layout.inventory()) : false;
        Object right = recipesVisible ? craftingSide : false;
        return List.of(layout, left, right);
    }

    private void buildCrafting(CommanderWidgets k, CraftingLayout layout) {
        if (inventoryVisible) terminal.build(k, inCraftSearch, dividers);
        if (layout.divider() != null) dividers.columns(k, layout);
        if (recipesVisible) terminal.patterns().build(k, layout.recipes());
    }

    private void renderCommander(int mx, int my, float partial) {
        interiorRenderedThisFrame = true;
        pointerX = mx;
        pointerY = my;
        var bounds = new CommanderBounds(shellX, shellY, shellW, shellH);
        var frame = CommanderFrame.fit(bounds, RtsConfig.uiExpandedRail);
        var body = frame.body();
        boolean combined = RtsConfig.uiCombinedTerminal && !(route == Route.CRAFTING && terminal.patterns().inline());
        var layout = craftingDesk() ? CraftingLayout.page(body, combined,
                RtsConfig.uiTerminalSplit, route == Route.INVENTORY) : null;
        desk = layout;
        CommanderBounds dock = layout != null && overlays.isQuantityPickerOpen() ? layout.orderPanel() : null;
        inventoryVisible = layout != null && layout.inventory() != null;
        recipesVisible = layout != null && layout.recipes() != null && dock == null;
        overlays.dock(dock == null ? null : dock.move(shellX, shellY));
        if (!inventoryVisible) terminal.leave();
        Object page = switch (route) {
            case INVENTORY, CRAFTING -> prepareCrafting(layout);
            case QUEUE -> recipes.page(treeMissingOnly, collapsedTreePaths);
            case STORAGE, LINES -> workAreaPage.prepare(mx, my, body.w(), dashboard);
            case HOME, TASKS -> List.of(board.layoutKey(), cachedGlobalStatus.hasRecoverableJob,
                    java.util.Objects.toString(cachedGlobalStatus.recoverableSummary, ""));
            default -> null;
        };
        var view = new ViewKey(route, craftSubTab, RtsI18n.activeLanguageCode(), frame, taskBar(), combined, UiDensity.current(), page, dock);
        commander.render(this, ui, bounds, view, mx, my, partial, root -> {
            var k = root.inFrame(frame);
            dividers.begin();
            buildNavigation(k, frame, view.task());
            if (onBoard()) board.overview(k, route == Route.TASKS, cachedGlobalStatus.hasRecoverableJob,
                    cachedGlobalStatus.recoverableSummary, () -> homeQuickControls(pointerX, pointerY, true));
            else if (layout != null) buildCrafting(k, layout);
            else if (route == Route.STORAGE || route == Route.LINES)
                workAreaPage.build(k, dashboard, () -> homeQuickControls(pointerX, pointerY, true));
            else if (page instanceof RecipeWorkspace.View tree) buildRecipeWorkspace(k, tree);
            else if (page instanceof com.gtnhrts.production.recipe.ProductionHistory.Row done) recipes.completed(k, done);
            else if (route == Route.TOOLS) tools.build(k, this::navigate, commander::invalidate);
            else k.content(k.body, this::renderStage);
        });
    }

    private record TreePage(Object context, PreviewReturn preview) {}
    private final TreeReturnStack<TreePage> parents = new TreeReturnStack<>();
    private Object treeContext;
    private Route treeOrigin;
    private PreviewReturn previewReturn;
    private boolean originHistory;

    record PreviewReturn(ItemKey target, String pin, int amount, String orderId) {}

    void clearParents() {
        parents.clear();
        treeContext = null;
        treeOrigin = null;
        originHistory = false;
        previewReturn = null;
        recipeCanvas.restore(null);
    }

    Object treeContext() { return treeContext; }
    void treeContext(Object context) { treeContext = context; }

    void openMachine(ItemKey machine) { openMachine(machine, null); }

    void openMachine(ItemKey machine, PreviewReturn preview) {
        if (machine == null) return;
        if (!inTree() || recipes.order() == null) {
            clearParents();
            treeOrigin = inTree() ? Route.HOME : route;
            previewReturn = preview;
        }
        openChild(MissingMachineCraft.draft(machine), preview);
    }

    void openChild(ProductionQueue.QueueEntry draft) { openChild(draft, null); }

    private void openChild(ProductionQueue.QueueEntry draft, PreviewReturn preview) {
        if (draft == null) return;
        var parent = recipes.order();
        if (inTree() && parent != null) {
            recipes.commit();
            boolean queued = ProductionQueue.get().findByEntryId(parent.entryId) == parent;
            if (treeOrigin == null) {
                treeOrigin = queued ? Route.HOME : Route.CRAFTING;
                originHistory = returnToHistory;
            }
            parents.push(parent, queued, returnToHistory, treeMissingOnly, collapsedTreePaths,
                    recipeCanvas.viewport(), new TreePage(treeContext, preview));
        } else if (treeOrigin == null) treeOrigin = route;
        treeContext = null;
        showDraft(draft);
    }

    public void openPatternTree(ProductionQueue.QueueEntry draft) {
        clearParents();
        showDraft(draft);
    }

    private void showDraft(ProductionQueue.QueueEntry draft) {
        if (draft == null || draft.target == null || ProductionQueue.get().findByEntryId(draft.entryId) != null) return;
        openCraftingSubTab("tree");
        CraftingUiApi.get().refreshChoiceStations();
        recipes.openDraft(draft);
        recipeCanvas.fit();
        refreshView();
    }

    String backHint() {
        var queue = ProductionQueue.get();
        var frame = parents.peek(queue);
        if (frame != null) return zhEn("返回上一层 · ", "Back one level · ")
                + RecipeLabels.name(frame.resolve(queue).displayTarget());
        if (previewReturn != null) return zhEn("返回合成预览", "Back to preview");
        if (returnToHistory || originHistory) return zhEn("返回合成记录", "Back to history");
        if (recipes.taskPage() || treeOrigin == Route.TASKS) return zhEn("返回合成任务列表", "Back to crafting tasks");
        if (treeOrigin == Route.INVENTORY) return zhEn("返回库存", "Back to inventory");
        return treeOrigin == Route.CRAFTING || treeOrigin == null && patternTree.entry() != null
                ? zhEn("返回样板", "Back to patterns") : zhEn("返回总览", "Back to overview");
    }

    void leaveTree() {
        var queue = ProductionQueue.get();
        var frame = parents.pop(queue);
        if (frame != null) {
            var row = frame.resolve(queue);
            if (frame.context().context() instanceof MultiblockKitSidebar kit && kit.returnFrom(row, recipes.order())) {
                if (frame.orderId() != null) {
                    queue.invalidateAfter(row);
                    CraftingUiApi.get().requestQueuePreview();
                }
            }
            if (frame.orderId() == null) recipes.openDraft(row);
            else recipes.selectOrder(row);
            returnToHistory = frame.history();
            treeMissingOnly = frame.missingOnly();
            collapsedTreePaths.clear();
            collapsedTreePaths.addAll(frame.folded());
            treeContext = frame.context().context();
            recipeCanvas.restore(frame.viewport());
            restorePreview(frame.context().preview());
            refreshView();
        } else if (returnToHistory || originHistory) {
            openBoard(Route.HOME);
            board.openHistory();
        } else if (recipes.taskPage()) {
            board.revealSelectedOrder();
            focusQueue();
        } else if (treeOrigin != null && treeOrigin != Route.QUEUE) {
            var preview = previewReturn;
            navigate(treeOrigin);
            restorePreview(preview);
        } else openCraftingSubTab(patternTree.entry() == null ? "queue" : "patterns");
    }

    private void restorePreview(PreviewReturn preview) {
        if (preview == null) return;
        if (preview.orderId == null) openQuantityPicker(preview.target, null, preview.pin);
        else {
            var row = ProductionQueue.get().findByEntryId(preview.orderId);
            if (row == null) return;
            overlays.openQueueQuantityEditor(ui, row, this::refreshView);
        }
        overlays.prefillQuantity(preview.amount);
    }

    private boolean hasParent() {
        return inTree() && (parents.peek(ProductionQueue.get()) != null || previewReturn != null);
    }

    /** 部分开工只提交已核实的数量。草稿不产生尾单，已有队列项也绝不重复插入。 */
    void submitSmallerOrder(RecipeWorkspace.View view) {
        if (!inTree() || view.pending() || view.stalePlan() || view.locked() || view.plan().success) return;
        int amount = view.smaller();
        var row = view.order();
        if (amount <= 0 || amount >= row.getCount() || row.getCount() != view.count()) return;
        var queue = ProductionQueue.get();
        if (view.draft()) {
            if (patternTree.entry() != row || patternTree.plan() != view.plan()) return;
            // 走正常下单入口，调度器根据此刻的库存、工作范围和机器重新核实。
            dispatchDraft(row.previewWithCount(amount));
        } else {
            if (row.getLastPlan() != view.plan() || TaskManager.get().isQuantityLocked(row)) return;
            int index = view.diagnostic() ? queue.restoreDiagnosticEntry(row) : queue.getEntries().indexOf(row);
            if (index < 0) return;
            row.setCount(amount);
            if (row.getCount() != amount) return;
            queue.invalidateAfter(row);
            queue.flushQueue();
            var result = RtsUiApi.crafting().startQueueEntry(index);
            finishTreeStart(result);
            if (!result.ok) replanQueue();
            refreshView();
        }
    }

    void submitPatternTree() {
        if (!inTree() || patternTree.entry() == null) return;
        recipes.commit();
        var plan = patternTree.plan();
        if (plan == null || !plan.success) {
            showToast(zhEn("请等材料和设备核对完成后再开始合成", "Finish checking materials and machines before starting"));
            return;
        }
        dispatchDraft(patternTree.entry());
    }

    private void dispatchDraft(ProductionQueue.QueueEntry draft) {
        ProductionQueue.get().clearLastDiagnosticPlan();
        var result = RtsUiApi.crafting().enqueueDraftOrStart(draft);
        // Dispatch can fail after insertion. Never leave an inserted row editable as a detached draft.
        if (ProductionQueue.get().findByEntryId(draft.entryId) == draft) recipes.selectOrder(draft);
        finishTreeStart(result);
        if (!result.ok) replanQueue();
    }

    void finishTreeStart(UiActionResult result) {
        showResult(result);
        // 走控制台原有的关闭流程，保留光标归还和容器交接保护。
        if (result.ok) requestAnimatedClose();
    }

    private void buildRecipeWorkspace(CommanderWidgets k, RecipeWorkspace.View view) {
        var row = view.order();
        var plan = view.plan();
        if (row == null || plan == null || plan.rootTree == null) {
            recipes.empty(k, view);
            return;
        }
        Runnable start = null;
        if (row != patternTree.entry()
                && (!TaskManager.get().isExecutingEntry(row) || TaskManager.get().userPaused(row.entryId))) {
            if (view.diagnostic()) start = () -> {
                if (ProductionQueue.get().getLastDiagnosticEntry() != row) return;
                int index = ProductionQueue.get().restoreDiagnosticEntry(row);
                if (index >= 0) finishTreeStart(RtsUiApi.crafting().startQueueEntry(index));
                refreshView();
            };
            else if (plan.success || view.locked()) start = () -> {
                recipes.commit();
                for (var item : RtsUiApi.crafting().getQueueEntries()) {
                    if (row.entryId.equals(item.entryId)) { startEntry(item); return; }
                }
            };
        }
        Runnable savePatternAction = null;
        if (!TaskManager.get().isExecutingEntry(row) && !row.isToolUpgrade() && !row.isKit()) {
            var rootChoice = new RecipeChoiceContext(row, plan, plan.rootTree);
            savePatternAction = () -> savePattern(rootChoice, null);
        }
        recipes.build(k, recipeCanvas, collapsedTreePaths, (x, y, width, height, mx, my) -> {
            boolean waiting = view.stalePlan() && (!view.draft() || view.count() != plan.targetCount);
            recipeCanvas.options(view.showSteps(), view.locked() || view.pending() || waiting ? null
                    : node -> cycleRecipe(new RecipeChoiceContext(row, plan, node)));
            Consumer<RecipeTreeNode> pick = waiting
                    ? node -> showToast(zhEn("正在更新合成树，请稍候", "Updating recipe tree…"))
                    : node -> openRecipeChoices(row, plan, node, mx, my);
            recipeCanvas.onMachine(waiting ? null : this::openMachine);
            recipeCanvas.onSubtree(waiting ? pick : node -> openChild(
                    ProductionQueue.childDraft(row, plan.rootTree, node)));
            recipeCanvas.draw(mc, row, plan, collapsedTreePaths, treeMissingOnly, x, y, width, height, mx, my,
                    false, pick, pick);
        }, this::leaveTree, () -> recipeActions(view), start, savePatternAction);
    }

    private void cycleRecipe(RecipeChoiceContext choice) {
        if (!checkRecipeChoice(choice)) return;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            showToast(zhEn("正在读取做法，请稍后再试", "Recipes are loading"));
            return;
        }
        var available = CraftingUiApi.get().treeRecipeChoices(choice.item).recipes();
        if (available.isEmpty()) {
            showToast(zhEn("没有其他做法", "No other recipes"));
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
            showToast(zhEn("只有这一种做法", "Only one recipe"));
            return;
        }
        var next = available.get((selected + 1) % available.size());
        applyDiagnosticChoice(choice, PinnedRecipeSpec.encodeMenuChoice(next, null, choice.displayed.initialStockSnapshot));
        showToast(zhEn("这次用 ", "Using for this order · ") + RtsI18n.machineName(next.machineId));
    }

    private void recipeActions(RecipeWorkspace.View view) {
        var row = view.order();
        List<LiquidWidgets.MenuOption> actions = new ArrayList<>();
        recipes.displayActions(ui, view, actions);
        actions.add(LiquidWidgets.MenuOption.item(zhEn("只看缺料", "Missing only"), treeMissingOnly,
                () -> { treeMissingOnly = !treeMissingOnly; ui.setScrollOffset("craft_tree_nodes", 0); refreshView(); }));
        actions.add(LiquidWidgets.MenuOption.item(zhEn("刷新设备并重新计算", "Refresh devices and replan"), false,
                row == patternTree.entry() ? () -> {
                    ClientWarmupManager.get().requestStationScan(mc);
                    patternTree.refresh();
                } : this::replanQueue));
        if (!ProductionQueue.get().disabledRecipes().entries().isEmpty())
            actions.add(LiquidWidgets.MenuOption.item(zhEn("已停用的做法", "Disabled recipes"), false,
                    () -> openDisabledRecipes(row, pointerX, pointerY)));
        if (view.diagnostic()) actions.add(LiquidWidgets.MenuOption.item(zhEn("关闭检查结果", "Dismiss diagnosis"), false,
                () -> { ProductionQueue.get().clearLastDiagnosticPlan(); refreshView(); }));
        ui.openContextMenu("tree_options", pointerX, pointerY, zhEn("合成树", "Recipe tree"), actions);
    }

    private void buildNavigation(CommanderWidgets k, CommanderFrame frame, TaskBar task) {
        tools.navigation(k, frame, route, this::openPage, commander::invalidate);
        int pitch = frame.pitch();
        var left = frame.header().inset(k.pad, (frame.header().h() - pitch) / 2).top(pitch).left(pitch);
        boolean canExpand = frame.header().w() >= 540;
        String hint = !canExpand ? zhEn("导航菜单", "Navigation") : frame.expanded()
                ? zhEn("收起分类", "Collapse sidebar") : zhEn("展开分类", "Expand sidebar");
        CommanderBars.control(k, left, Icon.MENU, hint + zhEn(" · 右键布局选项", " · Right-click for layout"),
                frame.expanded() ? Tone.SELECTED : Tone.PLAIN, mouse -> {
                    if (mouse == 0 && canExpand) {
                        RtsConfig.uiExpandedRail = !RtsConfig.uiExpandedRail;
                        RtsConfig.save();
                        refreshView();
                    } else if (mouse == 1 || mouse == 0) navigationOptions();
                });
        boolean nested = hasParent();
        CommanderBars.button(k, left.move(pitch, 0), Icon.CHEVRON_LEFT,
                nested ? backHint() : zhEn("后退", "Back"), Tone.PLAIN,
                nested ? this::leaveTree : histIdx > 0 ? () -> travel(-1) : null);
        CommanderBars.button(k, left.move(pitch * 2, 0), Icon.CHEVRON_RIGHT, zhEn("前进", "Forward"), Tone.PLAIN,
                histIdx + 1 < history.size() ? () -> travel(1) : null);
        k.content(frame.search(), (x, y, w, height, mx, my) -> drawGlobalSearchBox(x, y, w, height));
        var right = frame.header().right(pitch + k.pad).left(pitch).top(pitch).move(0, left.y());
        CommanderBars.button(k, right, Icon.SETTINGS, zhEn("设置", "Settings") + " · " + RtsUiApi.get().getModVersion(),
                Tone.PLAIN, this::openSettingsModal);
        boolean dark = k.colors.dark;
        CommanderBars.button(k, right.move(-pitch, 0), dark ? Icon.SUN : Icon.MOON,
                dark ? zhEn("切换浅色主题", "Light theme") : zhEn("切换深色主题", "Dark theme"), Tone.PLAIN, this::switchLight);
        CommanderBars.button(k, right.move(-2 * pitch, 0), Icon.ISLAND_DOT, zhEn("收起到灵动岛", "Minimize to island"),
                Tone.PLAIN, () -> {
                    if (!RtsConfig.showHud) RtsUiApi.config().setShowHud(true);
                    requestAnimatedClose();
                });
        CommanderBars.divider(k, right.move(-2 * pitch - k.pad, 0).left(k.pad));
        CommanderBars.button(k, right.move(-3 * pitch - k.pad, 0), Icon.CUBE_3D,
                zhEn("3D 俯视建造", "3D builder"), Tone.PLAIN, () -> openBuilderScreen(UnifiedCommandDock.DockTab.WORLD));
        CommanderBars.button(k, right.move(-4 * pitch - k.pad, 0), Icon.DOCK,
                RtsConfig.uiShowNeiSidebars ? zhEn("隐藏 NEI 侧栏", "Hide NEI sidebars") : zhEn("显示 NEI 侧栏", "Show NEI sidebars"),
                RtsConfig.uiShowNeiSidebars ? Tone.SELECTED : Tone.PLAIN, () -> {
                    RtsConfig.uiShowNeiSidebars = !RtsConfig.uiShowNeiSidebars;
                    RtsConfig.save();
                    computeShellBounds();
                    NeiBridge.refreshLayout(this);
                    refreshView();
                });
        buildTaskBar(k, frame, task);
    }

    private void navigationOptions() {
        var menu = new ArrayList<LiquidWidgets.MenuOption>();
        for (Route page : Route.PRIMARY)
            menu.add(LiquidWidgets.MenuOption.action(page.label(), page.icon, false, () -> openPage(page)));
        menu.add(LiquidWidgets.MenuOption.action(RtsConfig.uiLayoutLocked ? zhEn("解锁布局", "Unlock layout")
                : zhEn("锁定布局", "Lock layout"), RtsConfig.uiLayoutLocked ? Icon.UNLOCK : Icon.LOCK, false, () -> {
            RtsConfig.uiLayoutLocked = !RtsConfig.uiLayoutLocked;
            RtsConfig.save();
            refreshView();
        }));
        menu.add(LiquidWidgets.MenuOption.action(zhEn("关闭指挥台", "Close commander"), Icon.CLOSE, false, this::requestAnimatedClose));
        ui.openPointerMenu("rail_menu", zhEn("导航与布局", "Navigation and layout"), menu);
    }

    private void travel(int delta) {
        int next = histIdx + delta;
        if (next < 0 || next >= history.size() || overlays.isOpen()) return;
        navigate(history.get(next), false);
        histIdx = next;
        refreshView();
    }

    private void switchLight() {
        var current = RtsTheme.active();
        if (current.base.dark) lastDark = current.id;
        else lastLight = current.id;
        RtsTheme.select(current.base.dark ? lastLight : lastDark);
        LiquidGlassRenderer.triggerThemeWave(pointerX, pointerY, RtsTheme.active().base.accent);
        showToast(formatThemeFull(RtsTheme.active()));
        refreshView();
    }

    private void buildTaskBar(CommanderWidgets k, CommanderFrame frame, TaskBar t) {
        var p = k.colors;
        k.paint(frame.footer().top(1).inset(k.pad, 0), (w,h,over) ->
                CommanderWidgets.rect(0, 0, w, h, 0, p.trmHairline()));
        int pitch = frame.pitch();
        var bar = frame.footer().inset(k.pad, (frame.footer().h() - pitch) / 2).top(pitch);
        int gap = k.pad;
        var count = frame.queueButton();
        k.hit(count, (w,h,over) -> {
            if (over) CommanderWidgets.rect(0, 1, w, h - 2, 7, p.hover);
            RtsIcons.draw(Icon.LIST, 13, h / 2d, 17, p.muted);
            CommanderWidgets.center(Integer.toString(t.queue), 23, 0, w - 25, h, 12, p.ink);
            if (over) k.tooltip(zhEn("左键预览任务 · 右键打开任务列表", "Click to preview tasks · Right-click for the task list"));
        }, mouse -> {
            if (mouse == 0) {
                ui.setFocusedInputId(null);
                ui.setScrollOffset(QueuePanel.SCROLL, 0);
                overlays.open(LiquidOverlays.Sheet.QUEUE);
            } else if (mouse == 1) focusQueue();
        });
        var report = bar.before(count.w() + 3).right(pitch);
        boolean connected = FailureLog.available();
        String hint = !connected ? zhEn("未配置报错接收地址 · 仅记录到本地", "No report endpoint · Local logs only")
                : t.reporting ? zhEn("自动报错已开启", "Automatic reports on")
                : zhEn("自动报错已关闭", "Automatic reports off");
        if (connected) hint += zhEn("\n故障时向维护者发送本单操作、游戏坐标、背包和机器槽位\n生产故障还会附上脱敏后的本次生产计划与调度记录",
                "\nFailures send actions, game coordinates, inventory and machine slots to the maintainer\nProduction failures may include the redacted plan and scheduling history");
        if (t.reportId > 0) hint += zhEn("\n最近报告 #", "\nLast report #") + t.reportId;
        if (t.reportId < 0) hint += zhEn("\n上次未送达 · 已保留本地日志", "\nLast report failed · Local log retained");
        hint += zhEn("\n左键开关自动报错 · 右键打开日志文件夹",
                "\nLeft-click to toggle automatic reports · Right-click to open the log folder");
        CommanderBars.control(k, report, Icon.SEND, hint, connected && t.reporting ? Tone.SELECTED : Tone.PLAIN,
                LogFolder.clicks(connected ? () -> {
                    FailureLog.setReporting(!t.reporting);
                    showToast(t.reporting ? zhEn("已关闭自动报错，仅保留本地日志", "Automatic reports off · Local logs only")
                            : zhEn("已开启自动报错", "Automatic reports enabled"));
                    refreshView();
                } : null, () -> LogFolder.open(mc.mcDataDir.toPath()).whenComplete((folder, error) ->
                        mc.func_152344_a((Runnable) () -> showToast(error == null
                                ? zhEn("已打开日志目录：logs/gtnhrts", "Opened log folder · logs/gtnhrts")
                                : zhEn("无法打开日志目录，请手动打开 ", "Could not open log folder. Open manually at ")
                                        + new java.io.File(mc.mcDataDir, "logs/gtnhrts").getAbsolutePath())))));
        CommanderBars.divider(k, report.move(-gap, 0).left(gap));
        var stop = report.move(-pitch - gap, 0);
        CommanderBars.button(k, stop, Icon.STOP, zhEn("停止所有任务", "Stop all tasks") + "  Shift+" + RtsKeyHandler.stopAllKeyLabel(),
                Tone.STOP, () -> { showResult(RtsUiApi.get().stopAll(true)); refreshView(); });
        boolean pause = t.running && !t.paused;
        boolean busy = t.running || t.automation;
        String action = pause ? zhEn("暂停合成", "Pause order") : t.paused ? zhEn("继续合成", "Resume order")
                : t.automation ? zhEn("停止自动化", "Stop automation") : t.queue == 0 ? zhEn("选择样板", "Choose pattern")
                : zhEn("全部开始", "Start all");
        CommanderBars.button(k, stop.move(-pitch, 0), pause || t.automation && !t.running ? Icon.PAUSE : Icon.PLAY,
                action, Tone.START, () -> {
                    if (busy) { showToast(TaskManager.get().togglePauseOrStopFromHotkey()); refreshView(); }
                    else if (t.queue == 0) findPattern();
                    else startAllOrders();
                });
        var resume = stop.move(-2 * pitch, 0);
        CommanderBars.button(k, resume, Icon.RESUME, t.recovery ? zhEn("恢复中断任务", "Resume interrupted order")
                : zhEn("没有中断任务", "No interrupted order"), Tone.PLAIN, t.recovery && !busy ? this::resumeJob : null);
        String state = t.paused ? zhEn("已暂停", "Paused") : t.running ? zhEn("合成中", "Crafting")
                : t.automation ? zhEn("运行中", "Running") : t.recovery ? zhEn("待恢复", "Interrupted")
                : t.issues > 0 ? zhEn("任务异常", "Issues") : t.queue > 0 ? zhEn("待启动", "Queued") : zhEn("空闲", "Idle");
        String detail = t.running ? java.util.Objects.toString(t.target, "") + (t.total > 0 ? "   " + t.done + " / " + t.total : "")
                : t.issues > 0 ? t.issues + zhEn(" 项需要处理", " need attention") : "";
        int color = t.paused || !busy && t.recovery ? p.trmWarn() : busy ? p.trmOk() : t.issues > 0 ? p.trmDanger() : p.muted;
        var status = bar.left(resume.x() - bar.x() - gap);
        CommanderBars.status(k, status, state, detail, color, state + "  " + detail
                + zhEn(" · 查看任务", " · View tasks"), mouse -> {
            if (mouse == 0 && !busy && t.issues > 0) board.openIssues();
            else if (mouse == 0) focusQueue();
            else if (mouse == 1 && busy) taskControls(pointerX, pointerY);
            else if (mouse == 1) homeQuickControls(pointerX, pointerY, true);
        });
    }

    CommanderBounds queueAnchor() {
        return CommanderFrame.fit(new CommanderBounds(shellX, shellY, shellW, shellH), RtsConfig.uiExpandedRail)
                .queueButton().move(shellX, shellY);
    }

    OrderBoard queueBoard() { return board; }

    private void taskControls(int x, int y) {
        var entries = new ArrayList<LiquidWidgets.MenuOption>();
        var task = TaskManager.get();
        var job = cachedActiveJob;
        if (onBoard() && board.faultCount() > 0) entries.add(LiquidWidgets.MenuOption.action(
                zhEn("查看异常任务", "Review issues"), RtsIcons.Icon.WARNING, false, board::openIssues));
        if (job != null && job.active) {
            if (route != Route.TASKS) entries.add(LiquidWidgets.MenuOption.action(
                    zhEn("查看任务", "View orders"), RtsIcons.Icon.LIST, false, this::focusQueue));
            boolean pause = !job.isPausedOrSuspended();
            entries.add(LiquidWidgets.MenuOption.action(pause ? zhEn("暂停合成", "Pause") : zhEn("继续合成", "Resume"),
                    pause ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY, false,
                    () -> showToast(task.togglePauseOrStopFromHotkey())));
        }
        var delivery = task.pendingDelivery(null);
        if (delivery != null) entries.add(LiquidWidgets.MenuOption.action(zhEn("已手动收货，按当前库存继续",
                "Collected manually, resume from stock"), Icon.CHECK, false, () -> confirmDelivery(delivery)));
        if (task.isAutoControlActive() || job != null && job.active)
            entries.add(LiquidWidgets.MenuOption.action(zhEn("停止所有任务", "Stop all tasks"), RtsIcons.Icon.STOP,
                    true, () -> showResult(RtsUiApi.get().stopAll(true))));
        ui.openContextMenu("task_controls", x, y, zhEn("当前任务", "Current task"), entries);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        // Keep screenshots independent of the real pointer. Test clicks carry their own coordinates.
        if (UnattendedMouse.active(mc)) mouseX = mouseY = -1;
        long t0 = System.nanoTime();
        interiorRenderedThisFrame = false;
        computeShellBounds();

        // 每帧渲染前推进一次复刻版 MuoniumPlayer 灵动岛至窗口形态过渡时钟
        CommanderIslandTransition.tick(UiScaleFrame.width(), shellX, shellY, shellW, shellH, 20.0);
        if (closing && CommanderIslandTransition.isFinished()) {
            if (!HeadlessContainerHelper.transferringOnClose(this.mc)) this.mc.displayGuiScreen(null);
            lastDrawNs = System.nanoTime() - t0;
            return;
        }

        String curLang = RtsI18n.activeLanguageCode();
        if (!curLang.equals(lastSyncedLangCode)) {
            patternTree.refresh();
            lastOmniQuery = "\u0000";
            terminal.invalidate();
            cachedAiMsgCount = -1;
            refreshSnapshotsIfNeeded(true);
            registerOrRefreshInputs();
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

            // 优先渲染模态面板（如设置窗、合成预览、居中编辑样板弹窗）
            overlays.render(this.fontRendererObj, ui, vw, vh, vmx, vmy, new Consumer<String>() {
                @Override public void accept(String s) { showToast(s); }
            });
            if (!overlays.isOpen()) {
                terminal.patterns().renderModal(vw, vh, vmx, vmy);
            }

            notices.draw(ui, new CommanderBounds(shellX, shellY, shellW, shellH),
                    inventoryVisible ? terminal.noticeArea() : null, vmx, vmy, pal,
                    isModalOpen() || ui.isPopupOpen() || holdingTerminalStack()
                            || inGlobalSearch.id.equals(ui.getFocusedInputId()));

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
        int rowH = Math.max(34, UiDensity.current().line);
        int count = Math.min(8, hits.size());
        int popH = count == 0 ? 42 : (10 + count * rowH);
        if (py + popH > vh - 12) {
            popH = Math.max(42, vh - 12 - py);
            count = Math.max(0, (popH - 10) / rowH);
        }

        ui.beginSearchOverlay(px, py, popW, popH, mx, my);
        CommanderSkin.dropdownBox(pal, px, py, popW, popH, 0);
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
        String ql = rawQuery.trim().toLowerCase(Locale.ROOT);

        // 1. 匹配功能路由
        for (Route r : NAVIGATION) {
            if (out.size() >= 2) break;
            if (GlobalSearchPolicy.matchesRoute(r.name(), r.label + " " + r.labelEn, ql)) {
                String detail = r == Route.ORESIM && GlobalSearchPolicy.coordinates(ql)
                        ? zhEn("坐标寻路", "Navigate to coordinates") : r == Route.ORESIM && GlobalSearchPolicy.surfaceOil(ql)
                        ? zhEn("地表石油", "Surface oil") : zhEn("打开页面", "Open page");
                out.add(new OmniHit(zhEn("页面", "Page"), "accent", r.label(), detail, () -> openSearchPage(r, ql)));
            }
        }

        // 2. 匹配已发现的基地工作站
        for (int i = 0; i < cachedStationsSorted.size() && out.size() < 4; i++) {
            final CraftingUiApi.StationSnapshot s = cachedStationsSorted.get(i);
            String stType = formatStationType(s.type);
            if (s.displayName.toLowerCase(Locale.ROOT).contains(ql) || stType.toLowerCase(Locale.ROOT).contains(ql)
                    || RtsPinyinSearch.matchesPinyin(s.displayName, ql) || RtsPinyinSearch.matchesPinyin(stType, ql)) {
                out.add(new OmniHit(RtsI18n.zhEn("设备", "Station"), "ok", s.displayName + " (" + Math.round(s.distanceBlocks) + "m)",
                        stType, new Runnable() {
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
                out.add(new OmniHit(it.craftable ? RtsI18n.zhEn("可合成", "Craftable") : RtsI18n.zhEn("库存", "Stock"),
                        it.craftable ? "accent" : "muted",
                        it.displayName,
                        RtsI18n.zhEn(
                                "库存 " + it.stock + " · " + (it.craftable ? "合成预览" : "查看库存"),
                                "Stock " + it.stock + " · " + (it.craftable ? "Preview craft" : "View stock")),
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
        if (page == Route.HOME || page == Route.TASKS) openBoard(page);
        else if (page == Route.QUEUE && inTree()) return;
        else if (page == Route.CRAFTING) openCraftingSubTab("patterns");
        else if (page == Route.QUEUE) openCraftingSubTab("tree");
        else navigate(page);
    }

    private void openSearchPage(Route page, String query) {
        openPage(page);
        if (page == Route.ORESIM && GlobalSearchPolicy.surfaceOil(query)) {
            openOreSimSubTab(ExplorationPreferences.SURFACE_OIL);
        } else if (page == Route.ORESIM && GlobalSearchPolicy.coordinates(query)) {
            openOreSimSubTab(ExplorationPreferences.COORDINATES);
            ui.setFocusedInputId(extraPages.inWalkCoords.id);
        } else if (page == Route.WORLD && (query.contains("扳手") || query.contains("wrench"))) {
            extraPages.worldSubTab = "wrench";
        }
    }

    private static final Route[] NAVIGATION = {
            Route.HOME, Route.INVENTORY, Route.CRAFTING, Route.TASKS, Route.QUEUE, Route.STORAGE, Route.TOOLS, Route.BLUEPRINTS,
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
            String ql = query.toLowerCase(Locale.ROOT);
            for (Route page : NAVIGATION) {
                if (GlobalSearchPolicy.matchesRoute(page.name(), page.label + " " + page.labelEn, ql)) {
                    openSearchPage(page, ql);
                    return;
                }
            }
            inCraftSearch.value = query;
            inCraftSearch.syncCaret();
            openCraftingSubTab("search");
            ui.setFocusedInputId(inCraftSearch.id);
        };
        ui.drawTextInputWithIcon(inGlobalSearch, searchX, cy, searchW, h, Icon.SEARCH);
    }

    void discardRecovery() {
        var recovery = com.gtnhrts.production.execution.JobRecoveryManager.get();
        var saved = recovery.load(mc);
        if (saved == null) { refreshView(); return; }
        confirm(new ActionConfirmation(zhEn("放弃上次合成的进度？", "Discard interrupted progress?"),
                inputWarning(), zhEn("放弃进度", "Discard progress"), true, () -> {
            // Check the exact checkpoint as another plan for the same item might already exist.
            if (saved != recovery.load(mc) || !TaskManager.get().hasRecoverableJob() || TaskManager.get().terminalBusy()) {
                showToast(zhEn("合成状态已变，请重新确认", "Order changed. Review it again."));
            } else if (recovery.clearIfTargetMatches(mc, saved.target)) {
                showToast(zhEn("已放弃进度，任务列表保持不变", "Progress discarded. Task list unchanged."));
            }
            refreshView();
        }));
    }

    void confirmDelivery(com.gtnhrts.production.execution.JobRecoveryManager.RecoverySnapshot saved) {
        ui.closePopup();
        confirm(new ActionConfirmation(zhEn("确认已手动收完产线产物？", "Confirm all line outputs collected?"),
                saved.deliverySummary() + zhEn("。仅在全部收完且机器已停时确认。将按当前库存补缺，漏收可能重复投料。",
                        ". Confirm only after collection and shutdown. Missing inputs may be produced again."),
                zhEn("已收完，按当前库存继续", "Collected, resume from stock"), true, () -> {
            if (!TaskManager.get().confirmManualDelivery(saved))
                showToast(zhEn("状态已变或有操作待核对，请稍后重试", "Order changed or transfer pending. Check and retry."));
            refreshView();
        }));
    }

    void resumeJob() {
        showResult(RtsUiApi.get().resumeInterruptedJob());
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
        if (index < 0) showToast(RtsI18n.zhEn("此任务已移出列表", "Task no longer listed"));
        return index;
    }

    void refreshView() {
        lastSnapshotMs = 0;
        commander.invalidate();
    }

    void startAllOrders() {
        showResult(RtsUiApi.crafting().startQueueAll());
        refreshView();
    }

    void confirm(ActionConfirmation decision) {
        overlays.confirm(ui, decision);
    }

    void clearOrders() {
        ui.closePopup();
        RtsUiApi.crafting().clearQueue();
        refreshView();
    }

    void cancelOrder(CraftingUiApi.QueueEntrySnapshot item) {
        if (indexOfEntry(item) < 0) return;
        RtsUiApi.crafting().removeQueueEntry(item.entryId);
        refreshView();
    }

    void startEntry(CraftingUiApi.QueueEntrySnapshot item) {
        int index = indexOfEntry(item);
        if (index >= 0) {
            var row = ProductionQueue.get().getEntries().get(index);
            var result = RtsUiApi.crafting().startQueueEntry(index);
            if (result.ok && !inTree()) {
                com.gtnhrts.api.ui.RecipeTreeSelection.current().remember(row, true);
                ProductionQueue.get().setSelectedIndex(index);
            }
            if (inTree()) finishTreeStart(result);
            else showResult(result);
        }
        lastSnapshotMs = 0;
    }

    void showEntry(CraftingUiApi.QueueEntrySnapshot item) {
        int index = indexOfEntry(item);
        if (index < 0) return;
        recipes.commit();
        ProductionQueue.get().clearLastDiagnosticPlan();
        RtsUiApi.crafting().setSelectedQueueIndex(index);
        openSelectedOrderTree();
    }

    void openCompletedOrder(com.gtnhrts.production.recipe.ProductionHistory.Row row) {
        clearParents();
        openCraftingSubTab("tree");
        recipes.selectCompleted(row);
        returnToHistory = true;
        refreshView();
    }

    public void openSelectedOrderTree() {
        clearParents();
        openCraftingSubTab("tree");
        var order = ProductionQueue.get().getSelectedEntry();
        if (order != null) recipes.selectOrder(order);
        recipeCanvas.fit();
        refreshView();
    }

    public void showTreeDiagnosis() {
        clearParents();
        recipes.diagnose();
        recipeCanvas.fit();
        refreshView();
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

    void depositFromHome(int x, int y) {
        ui.runStandalone(x, y, zhEn("存入仓库", "Deposit"), () -> {
            showResult(RtsUiApi.crafting().depositSurplusToChest(6));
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
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        var config = cachedAiConfig != null ? cachedAiConfig : ai.getConfig();
        boolean ready = config.apiEnabled && config.hasEffectiveApiKey && !config.baseUrl.isBlank() && !config.model.isBlank();
        boolean toolPage = "tools".equals(aiSubTab);
        int heading = w > 530 ? 222 : Math.min(210, w - 94);
        extraPages.drawHeading(ui, Route.AI.label(), x, y, heading, mx, my);
        String model = config.model.isBlank() ? zhEn("选择模型", "Select a model") : config.model;
        String api = st.localServerRunning ? zhEn("本地接口开启", "Local API on") : zhEn("本地接口关闭", "Local API off");
        String phase = st.busy ? zhEn("执行中", "Working") : !config.apiEnabled ? zhEn("已关闭", "Disabled") : model;
        String badge = phase + " · " + api;
        int controls = toolPage ? 36 : 72;
        int badgeLeft = x + heading + 6;
        int badgeWidth = w - controls - heading - 10;
        String status = badgeWidth > RtsTrueTypeFont.regular(13).width(badge) + 50 ? badge : badgeWidth > 92 ? phase : "";
        ui.drawIconTextButton(badgeLeft,y,badgeWidth,28,RtsIcons.Icon.SETTINGS,status,"text",mx,my,this::aiSettings,null);
        if (mx >= badgeLeft && mx < badgeLeft + badgeWidth && my >= y && my < y + 28)
            ui.deferTooltip(zhEn("AI 设置", "AI settings") + " · " + badge,mx,my);
        ui.icon(x + w - controls, y,30, toolPage ? RtsIcons.Icon.CHEVRON_LEFT : RtsIcons.Icon.FOLDER,"text",
                toolPage ? zhEn("返回对话","Back to chat") : zhEn("手动运行工具","Run a tool"),mx,my,() -> {
                    ui.setFocusedInputId(null);
                    aiSubTab = toolPage ? "chat" : "tools";
                });
        int by = y + 34, bh = h - 34;
        if (toolPage) {
            int formW = Math.min(w,760);
            renderAiTools(x + (w - formW) / 2, by, formW, bh, mx, my);
            return;
        }
        ui.icon(x + w - 30, y, 30, RtsIcons.Icon.TRASH, "text", RtsI18n.zhEn("清空对话", "Clear chat"), mx, my,
                () -> confirm(new ActionConfirmation(zhEn("清空对话记录？", "Clear chat history?"),
                        zhEn("删除本次对话的所有消息", "Remove all messages from this conversation"),
                        zhEn("清空对话", "Clear chat"), true, () -> {
                    ai.clearConversation();
                    lastAiMsgCount = 0;
                    lastSnapshotMs = 0;
                })));
        int leftW = w;
        ui.drawCard(x, by, leftW, bh, false);
        List<AiChatLog.Message> msgs = cachedAiMsgs;
        int fieldW = w - 71;
        int fieldH = composer.height(inAiPrompt,fieldW);
        int fieldY = by + bh - fieldH - 10;
        int chatTop = by + 10;
        boolean shortcuts = ready && fieldY - chatTop >= 132;
        int quickY = fieldY - (shortcuts ? 36 : 0);
        int chatH = Math.max(24, quickY - chatTop - 6);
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
                int cy = chatTop + chatH / 2;
                int textY = cy + (ready ? 10 : -15);
                if (chatH > 110) RtsIcons.draw(RtsIcons.Icon.AI_SPARK, x + w / 2, textY - 24, 32, pal.trmAccentText());
                String empty = !config.apiEnabled ? zhEn("先在设置里开启 AI 助手", "Enable the AI assistant in Settings")
                        : !config.hasEffectiveApiKey || config.baseUrl.isBlank()
                        ? zhEn("先填写 API 地址和密钥", "Set your API URL and key")
                        : config.model.isBlank() ? zhEn("先选择模型", "Choose a model first")
                        : zhEn("输入指令，或选择下方的快捷操作", "Enter a command or choose a shortcut");
                if (chatH >= 60 || ready) fReg.drawCentered(fReg.trim(empty,w - 32),x + w / 2,textY,pal.ink);
                if (!ready && chatH >= 30) {
                    int buttonY = chatH >= 60 ? cy + 6 : cy - 15;
                    ui.drawIconTextButton(x + w / 2 - 62,buttonY,124,28,RtsIcons.Icon.SETTINGS,
                            zhEn("去设置", "Open settings"),"primary",mx,my,this::aiSettings,null);
                }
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
                RtsI18n.zhEn("查看任务列表里缺什么材料", "Check tasks for missing materials"),
                RtsI18n.zhEn("查询附近 GTNH 矿脉", "Find nearby GTNH ore veins")
        };
        RtsIcons.Icon[] shortcutIcons = { RtsIcons.Icon.TARGET, RtsIcons.Icon.LIST, RtsIcons.Icon.ORESIM };
        if (shortcuts && !st.busy) {
            int shortcutW = Math.min(155,(w - 28) / 3);
            for (int i = 0; i < quickPrompts.length; i++) {
                String prompt = quickPrompts[i];
                int left = x + 14 + i * shortcutW;
                ui.drawIconTextButton(left,quickY,shortcutW - 4,30,shortcutIcons[i],
                        shortcutW > 113 ? quickLabels[i] : "", "text",mx,my,() -> {
                            lastSnapshotMs = 0;
                            showResult(ai.sendMessage(prompt));
                        },null);
                if (mx >= left && mx < left + shortcutW && my >= quickY && my < quickY + 30)
                    ui.deferTooltip(prompt,mx,my);
            }
        }
        inAiPrompt.onEnter = () -> {
            if (!ready) { aiSettings(); return; }
            String prompt = inAiPrompt.value.trim();
            if (prompt.isEmpty()) return;
            var sent = ai.sendMessage(prompt);
            if (sent.ok) inAiPrompt.commitEdit(LiquidWidgets.TextEditPolicy.clear());
            lastSnapshotMs = 0;
            showResult(sent);
        };
        composer.draw(ui,inAiPrompt,x + 12,fieldY,fieldW,mx,my);
        ui.icon(x + leftW - 48, fieldY + fieldH - 36, 36, st.busy ? RtsIcons.Icon.STOP
                        : ready ? RtsIcons.Icon.SEND : RtsIcons.Icon.SETTINGS,
                st.busy ? "danger" : "primary", st.busy ? zhEn("取消请求", "Cancel")
                        : ready ? zhEn("发送", "Send") + "  Enter" : zhEn("去设置", "Open settings"),
                mx, my, () -> {
                    if (ai.getState().busy) {
                        ai.cancelCurrentRequest();
                        lastSnapshotMs = 0;
                        showToast(RtsI18n.zhEn("已取消请求", "Request cancelled"));
                    } else inAiPrompt.onEnter.run();
                });
    }

    private void aiSettings() {
        ui.setFocusedInputId(null);
        ui.closePopup();
        overlays.openSettings(com.gtnhrts.ui.core.settings.SettingsSectionId.AI);
    }

    private void renderAiTools(int rightX, int by, int rightW, int bh, int mx, int my) {
        var pal = CommanderSkin.palette();
        var fSub = RtsTrueTypeFont.regular(11.5f);
        var fReg = RtsTrueTypeFont.regular(12.5f);
        var ai = RtsUiApi.ai();
        ui.drawCard(rightX,by,rightW,bh,false);
        final List<AiUiApi.ToolDescriptor> tools = !cachedAiTools.isEmpty() ? cachedAiTools : ai.getAvailableTools();
        if (aiSelectedToolIdx >= tools.size()) aiSelectedToolIdx = 0;
        int listTop = by + 12;
        int listH = Math.max(30, (by + bh - 132) - listTop);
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
            if (mx >= rightX + 12 && mx < rightX + 12 + rowW && my >= tyRow && my < tyRow + 26)
                ui.deferTooltip(t.name, t.description, mx, my);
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
                JsonObject args;
                try { args = new JsonParser().parse(inAiToolArgs.value).getAsJsonObject(); }
                catch (RuntimeException invalid) {
                    showResult(UiActionResult.fail(zhEn("工具参数需要 JSON 对象", "Enter a JSON object as tool arguments")));
                    return;
                }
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
        showToast(RtsI18n.zhEn("正在原地查找设备，用已有库存记录重算任务", "Finding devices and replanning with recorded stock"));
    }

    private static String inputWarning() {
        return zhEn("已投入机器的材料不会自动退回", "Machine inputs will not be returned automatically");
    }

    void focusMaterial(ItemKey key) {
        treeMissingOnly = false;
        collapsedTreePaths.clear();
        recipes.focus(key);
    }

    void fitQueueTree() { recipeCanvas.fit(); }

    void drawQueueTree(ProductionQueue.QueueEntry row, ProductionPlan plan, java.util.Set<String> folded,
                       boolean checking, int x, int y, int w, int h, int mx, int my) {
        boolean stale = checking && row.getLastPlan() == null && CraftingUiApi.get().previewTree(row) == null;
        Consumer<RecipeTreeNode> pick = stale
                ? node -> showToast(zhEn("正在更新合成树，请稍候", "Updating recipe tree…"))
                : node -> openRecipeChoices(row, plan, node, mx, my);
        recipeCanvas.onMachine(stale ? null : this::openMachine);
        recipeCanvas.onSubtree(stale ? pick : node -> openChild(
                ProductionQueue.childDraft(row, plan.rootTree, node)));
        recipeCanvas.preview(mc, row, plan, folded, checking, x, y, w, h, mx, my, pick, pick);
    }

    void clearTerminalSearch() {
        inCraftSearch.commitEdit(LiquidWidgets.TextEditPolicy.clear());
    }

    public boolean isPatternEditor() {
        return craftingDesk() && terminal.patterns().choosingTarget() && !overlays.isOpen()
                && (route == Route.CRAFTING || recipesVisible);
    }

    public void editPattern(ItemKey key, String pin) {
        focusRecipe();
        terminal.importPattern(key, pin);
    }

    void editTreePattern(RecipeWorkspace.View view) {
        var order = view.order();
        var root = view.plan().rootTree;
        if (order == null || root == null || TaskManager.get().isExecutingEntry(order)) return;
        String pin = ProductionQueue.lookupPinnedValue(ProductionQueue.get().getEffectivePinnedRecipes(order), order.target);
        if (root.recipe != null) {
            if (pin == null || pin.isBlank()) pin = PinnedRecipeSpec.encodeIndexedChoice(root.recipe.physical());
            String chosen = PinnedRecipeSpec.patternFromTree(root, pin);
            if (chosen != null) pin = chosen;
        }
        focusRecipe();
        terminal.patterns().editTree(order, pin);
        refreshView();
    }

    public boolean terminalKey(int code) {
        if (code != Keyboard.KEY_R && code != Keyboard.KEY_U) return false;
        if (closing || visitingNei || ui.isPopupOpen() || ui.hasFocusedInput() || NeiBridge.isAnyTextFieldFocused()
                || holdingTerminalStack() || terminal.patterns().draggingItem() || isCtrlKeyDown()
                || Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU)) return false;
        var hovered = ui.hoveredItem();
        if (hovered == null) return false;
        var key = hovered.key();
        var stack = hovered.stack() != null ? hovered.stack() : resolveTreeIcon(key);
        var order = isModalOpen() ? null : recipeCanvas.orderFor(key);
        openInNei(order, key, stack, code == Keyboard.KEY_U, hovered.parent());
        return true;
    }

    // ======================== 路由 4：蓝图库与 GTNH Planner ========================

    private void askDeleteBlueprint(BlueprintPanel.BlueprintSummary bp, int x, int y) {
        Runnable confirm = BlueprintPanel.prepareDeleteForConsole(bp.fileName);
        if (confirm == null) {
            showToast(BlueprintPanel.lastStatusMessage());
            refreshBlueprintsSnapshot();
            return;
        }
        confirm(new ActionConfirmation(zhEn("删除蓝图？", "Delete blueprint?"), bp.fileName,
                zhEn("永久删除蓝图", "Delete permanently"), true, () -> {
                    confirm.run();
                    showToast(BlueprintPanel.lastStatusMessage());
                    refreshBlueprintsSnapshot();
                }));
    }

    private void renderBlueprints(int x, int y, int w, int h, int mx, int my) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        extraPages.drawHeading(ui, Route.BLUEPRINTS.label(), x, y, w - 92, mx, my);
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
                        RtsI18n.zhEn("全部加入列表", "Queue Machines"), "ghost", mx, my, new Runnable() {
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
                        showToast(RtsI18n.zhEn("已将 Planner 产线中的 " + added + " 种机器加入任务列表",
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
                    if (hov) ui.hoverItem(null, pm.machineStack);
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
                            RtsI18n.zhEn("加入列表", "Add to list"), "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (pm.itemKey != null) {
                                RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount);
                                lastSnapshotMs = 0L;
                                showToast(RtsI18n.zhEn("已加入任务列表 · " + pm.displayName + " ×" + pm.requiredCount,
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

    /** 纯 Java 无头安全的合成树扁平化展开、分支折叠与仅看缺料子树过滤工具。 */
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

        static boolean surfaceOil(String q) {
            return switch (q) {
                case "地表石油", "地表油池", "石油", "石油流体", "石油流體", "油池", "天然油池", "向外找油", "找油",
                        "surface oil", "oil pool", "oil pools", "find oil" -> true;
                default -> false;
            };
        }

        static boolean coordinates(String q) {
            return switch (q) {
                case "坐标", "座标", "座標", "坐標", "目标坐标", "前往坐标", "坐标寻路", "坐标导航", "寻路", "导航",
                        "坐標尋路", "座標尋路", "尋路", "導航",
                        "coordinate", "coordinates", "coords", "navigation", "navigate", "pathing", "pathfinding" -> true;
                default -> false;
            };
        }

        public static boolean matchesRoute(String routeName, String routeLabel, String queryLower) {
            if (queryLower == null) return false;
            String q = queryLower.trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) return false;
            // QUEUE is the historical enum name of the tree. Old queue searches open the task list.
            if ("合成".equals(q)) return "CRAFTING".equals(routeName);
            if (coordinates(q) || surfaceOil(q)) return "ORESIM".equals(routeName);
            if ("crafting queue".equals(q) || "crafting tasks".equals(q)) return "TASKS".equals(routeName);
            if (routeName != null && !"QUEUE".equals(routeName) && routeName.toLowerCase(Locale.ROOT).contains(q)) return true;
            if (routeLabel != null && (routeLabel.toLowerCase(Locale.ROOT).contains(q)
                    || RtsPinyinSearch.matchesPinyin(routeLabel, q))) return true;
            if (routeName == null) return false;
            switch (routeName) {
                case "HOME":
                    return "首页 主页 总览 仪表盘 dashboard overview base workflow".contains(q);
                case "TASKS":
                    return "合成任务列表 合成队列 队列 queue orders tasks".contains(q);
                case "INVENTORY":
                    return INVENTORY_ALIASES.contains(q);
                case "CRAFTING":
                    return "样板 配方 我的样板 我的配方 已存配方 patterns craft crafting recipes pinned".contains(q);
                case "QUEUE":
                    return "合成树 树 tree craft tree".contains(q);
                case "TOOLS":
                    return "工具 常用工具 快捷 tools favorites".contains(q);
                case "AI":
                    return "llm http agent 工具 模型 对话 commander chat tools model".contains(q);
                case "BLUEPRINTS":
                    return "蓝图 流程图 planner blueprint blueprints schematic".contains(q);
                case "STORAGE":
                    return "工作区域 机器 权限 仓储 设备 箱子 基地 范围 拉黑 黑名单 解除拉黑 移除 恢复 产线 被动保护 黑箱 外置 io ae2 storage station stations chest blacklist unblock remove restore area machine line lines passive".contains(q);
                case "LINES":
                    return "产线 编辑产线 暂停产线 恢复产线 删除产线 已删除 还原产线 批量删除 批量还原 黑箱 被动 单机代理 外置 io 输入箱 输出箱 管道 漏斗 line lines production pause resume delete deleted restore".contains(q);
                case "SPECIAL":
                    return ("农业 作物 农田 养蜂 蜜蜂 神秘时代 研究 坩埚 炼金 注魔 蒸馏 倍矿 要素用料 血魔法 血祭坛 "
                            + "植物魔法 花药台 魔力池注魔 符文祭坛 泰拉凝聚板 白雏菊净化 tc4 crops crop bee bees thaum "
                            + "thaumcraft research crucible infusion aspects blood magic altar botania apothecary mana runic "
                            + "terra plate pure daisy").contains(q);
                case "ORESIM":
                    return "矿脉 挖矿 油田 种子 反推 透视 esp ore ores vein veins oil radar seed".contains(q);
                case "TINKERS":
                    return "匠魂 工具 冶炼 部件 tic tinker tinkers smeltery workshop".contains(q);
                case "WORLD":
                    return "投影 投影建造 逐格拆除 扳手连接 projection demolition demolish wrench".contains(q);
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

    void returnToFlightZones(String message) {
        overlays.returnToFlightZones(message);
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
        pointerX = vmx;
        pointerY = vmy;

        if (dividers.dragging()) return;
        if (!ui.isPopupOpen() && !holdingTerminalStack() && notices.click(vmx, vmy, button)) return;
        if (button == 0 && craftingDesk() && !ui.isPopupOpen() && !ui.isOverSearchOverlay(vmx, vmy)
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

        if (inventoryVisible && button == 0 && !ui.isPopupOpen() && !ui.isOverSearchOverlay(vmx, vmy)
                && inCraftSearch.contains(vmx, vmy) && !inCraftSearch.containsClearButton(vmx, vmy)) terminal.clickSearch();
        if (button == 3 || button == 4) {
            travel(button == 3 ? -1 : 1);
            return;
        }
        if (inTree() && recipes.invalidAmountClick(vmx, vmy)) return;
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
        if (clickedMouseButton == 0 && !isModalOpen() && !ui.isPopupOpen() && !ui.isOverSearchOverlay(mx, my) && recipeCanvas.drag(mx, my)) return;
        if (overlays.drag(mx, my, clickedMouseButton, timeSinceLastClick)) return;
        if (terminal.patterns().modalDrag(mx, my, clickedMouseButton, timeSinceLastClick)) return;
        if (!isModalOpen() && commander.drag(mx, my, clickedMouseButton, timeSinceLastClick)) return;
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
        if (overlays.release(x, y, state) || terminal.patterns().release(commander, x, y, state) || commander.up(x, y, state)) return;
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
            UiScaleFrame.update(this.mc);
            int vmx = UiScaleFrame.fromMcGuiX(mcMx, this.width);
            int vmy = UiScaleFrame.fromMcGuiY(mcMy, this.height);
            if (overlays.isOpen()) {
                if (!ui.handleMouseWheel(vmx, vmy, wheel)) overlays.scrollAt(vmx, vmy, wheel);
            } else if (terminal.patterns().hasModal()) {
                if (!ui.handleMouseWheel(vmx, vmy, wheel)) terminal.patterns().modalScroll(vmx, vmy, wheel);
            } else {
                if (!ui.isPopupOpen() && !ui.isOverSearchOverlay(vmx, vmy)
                        && (inTree() && recipes.scrollAmount(vmx, vmy, wheel) || recipeCanvas.wheel(vmx, vmy, wheel))) return;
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
        if (handleModalKeyTyped(typedChar, keyCode)) return;
        if (ui.handleKeyTyped(typedChar, keyCode)) return;
        if (!NeiBridge.isAnyTextFieldFocused() && !ui.isPopupOpen()) {
            if (inTree() && !ui.hasFocusedInput() && !isModalOpen()
                    && (keyCode == Keyboard.KEY_UP || keyCode == Keyboard.KEY_DOWN)
                    && recipes.switchOrder(keyCode == Keyboard.KEY_UP ? -1 : 1)) return;
            if (keyCode == Keyboard.KEY_ESCAPE && ToolShelf.TOOLS.contains(route)) { navigate(Route.TOOLS); return; }
            if (isCtrlKeyDown() && keyCode == Keyboard.KEY_F) {
                if (inventoryVisible && (!recipesVisible || desk.inventory().contains(pointerX - shellX, pointerY - shellY)
                        || route == Route.INVENTORY && !desk.recipes().contains(pointerX - shellX, pointerY - shellY)))
                    ui.setFocusedInputId(inCraftSearch.id);
                else if (recipesVisible) terminal.patterns().focusSearch();
                else ui.setFocusedInputId(inGlobalSearch.id);
                return;
            }
            if (route == Route.STORAGE && (keyCode == Keyboard.KEY_LEFT || keyCode == Keyboard.KEY_RIGHT)
                    && workAreaPage.stepSelection(keyCode == Keyboard.KEY_LEFT ? -1 : 1)) return;
            if (keyCode == Keyboard.KEY_ESCAPE && route == Route.STORAGE && workAreaPage.back()) return;
            if (keyCode == Keyboard.KEY_ESCAPE && onBoard() && board.back()) return;
            if (keyCode == Keyboard.KEY_ESCAPE && !ui.hasFocusedInput() && (hasParent() || inTree() && recipes.taskPage())) {
                leaveTree();
                return;
            }
            if (keyCode == Keyboard.KEY_ESCAPE && craftingDesk()) {
                if (recipesVisible && terminal.patterns().back()) return;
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
                && (HeadlessContainerHelper.hasActiveHeadlessContainer()
                        || com.gtnhrts.interaction.click.ClickReceipts.live().unsettled())) {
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
