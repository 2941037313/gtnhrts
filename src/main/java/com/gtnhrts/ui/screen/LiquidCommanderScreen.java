package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.WorldStation;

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
import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.building.projection.RtsPlannerLinePanel;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.util.RtsPinyinSearch;
import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.ui.planner.TreeProcess;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.DisabledRecipes;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsPixelIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.motion.PlayerIslandMotion;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import com.gtnhrts.ui.planner.UnifiedCommandDock;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.block.Block;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.Item;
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
        HOME(RtsIcons.Icon.HOME, "基地总览", "Base Overview", false),
        AI(RtsIcons.Icon.AI_SPARK, "AI 指挥官", "AI Commander", false),
        CRAFTING(RtsIcons.Icon.CRAFTING, "自动合成", "Crafting", false),
        BLUEPRINTS(RtsIcons.Icon.BLUEPRINTS, "蓝图库", "Blueprints", false),
        STORAGE(RtsIcons.Icon.STORAGE, "工作区", "Work areas", false),
        LINES(RtsIcons.Icon.LINES, "产线管理", "Production Lines", false),
        SPECIAL(RtsIcons.Icon.SPECIAL_LEAF, "农业与研究", "Farms & Research", true),
        ORESIM(RtsIcons.Icon.ORESIM, "世界探索", "Exploration", true),
        TINKERS(RtsIcons.Icon.TINKERS, "匠魂工坊", "Tinkers' Workshop", true),
        WORLD(RtsIcons.Icon.WORLD, "建造与导航", "Build & Navigate", true);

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
    private final LiquidOverlays overlays = new LiquidOverlays();
    private final LiquidCommanderPages extraPages = new LiquidCommanderPages();

    private Route route = Route.HOME;
    private final List<Route> history = new ArrayList<>();
    private int histIdx = 0;
    private float stageRevealAnim = 1.0f;
    private int stageRevealDir = 1;
    private int stageScroll = 0;

    private String aiSubTab = "chat";
    private int aiSelectedToolIdx = 0;
    private String aiToolResult = "";
    private int lastAiMsgCount = 0;
    private String craftSubTab = "search";
    private final CraftTerminal terminal = new CraftTerminal(this, ui, this::showToast);
    private final HomeDashboard dashboard = new HomeDashboard(ui, this, this::showToast);
    private int homeTab;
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
    private static final int LEFT_DOCK_W = 46;
    private static final int LEFT_DOCK_GAP = 6;
    private static final int TOP_TABS_H = 38;
    private static final int BOTTOM_DOCK_H = 48;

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
    private static int sCachedGtSingleCount = 0;
    private static int sCachedGtMultiCount = 0;
    private static int sCachedEnabledLineCount = 0;
    private static List<BlueprintPanel.BlueprintSummary> sCachedBlueprints = Collections.emptyList();
    private static List<String> sCachedPlannerNames = Collections.emptyList();
    private static GtnhPlannerCompat.PlannerLineSnapshot sCachedPlannerSnap;
    private static int sCachedVeinCount = 0;

    private static String sidebarVersionBadge() {
        return "GTNH-RTS  " + RtsUiApi.get().getModVersion();
    }

    private static String formatThemeShort(RtsTheme.ThemeDef td) {
        if (td == null) return "";
        return RtsI18n.zhEn(td.shortName, td.base.dark ? "TRM Dark" : "TRM Light");
    }

    private static String formatThemeFull(RtsTheme.ThemeDef td) {
        if (td == null) return "";
        return RtsI18n.zhEn(td.name, td.base.dark ? "TRM UI · Dark" : "TRM UI · Light");
    }

    private RtsUiApi.GlobalStatusSnapshot cachedGlobalStatus;
    private List<CraftingUiApi.QueueEntrySnapshot> cachedQueueEntries = Collections.emptyList();
    private CraftingUiApi.ActiveJobSnapshot cachedActiveJob;
    private TaskReport cachedTaskReport;
    private boolean cachedAutoBuild;
    private StorageUiApi.StorageConfigSnapshot cachedStorageCfg;
    private OreSimUiApi.OreSimStatusSnapshot cachedOreStatus;
    private CropsUiApi.CropsStatusSnapshot cachedCropsStatus;
    private AiUiApi.AiStateSnapshot cachedAiState;
    private AiUiApi.AiConfigSnapshot cachedAiConfig;
    private List<AiChatLog.Message> cachedAiMsgs = Collections.emptyList();
    private List<AiProviderPreset> cachedAiPresets = Collections.emptyList();
    private List<AiUiApi.ToolDescriptor> cachedAiTools = Collections.emptyList();

    private int cachedGtSingleCount = sCachedGtSingleCount;
    private int cachedGtMultiCount = sCachedGtMultiCount;
    private int cachedEnabledLineCount = sCachedEnabledLineCount;
    private int cachedBpCount = sCachedBlueprints.size();
    private int cachedPlannerCount = sCachedPlannerNames.size();
    private int cachedVeinCount = sCachedVeinCount;
    private String cachedLookedBlockName = "";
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
    private final TreePatternDialog treePatternDialog = new TreePatternDialog(ui, this::showToast, this::resolveTreeIcon);
    private enum RecipeSaveMode { ORDER_ONLY, FAVORITE }
    private RecipeSaveMode recipeSaveMode = RecipeSaveMode.ORDER_ONLY;
    private boolean showTreeGraph = true;
    private boolean treeMissingOnly = false;
    private ProductionQueue.QueueEntry inspectedFailedEntry;
    private final java.util.Set<String> collapsedTreePaths = new java.util.HashSet<>();
    private final java.util.Map<ItemKey, ItemStack> treeIconCache = new java.util.HashMap<>();
    private RecipeTreeNode cachedFlatTreeRoot;
    private static final String RECIPE_CHOICE_MENU = "craft_tree_choices";
    private CraftingUiApi.RecipeChoices recipeChoices;
    private boolean waitingForChoiceScan;
    private int displayedChoices;
    private List<LiquidWidgets.MenuOption> recipeChoiceOptions;
    private RecipeChoiceContext recipeChoice;
    private String cachedFlatTreeFilterSig = "";
    private List<TreeFilterPolicy.FlatNode> cachedFlatTree = Collections.emptyList();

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

    public void openSettingsModal() {
        overlays.open(LiquidOverlays.Sheet.SETTINGS);
    }

    public void openCraftingSubTab(String subTab) {
        if (subTab != null && !subTab.isEmpty()) {
            if (this.route != Route.CRAFTING) {
                navigate(Route.CRAFTING);
            }
            if (!"search".equals(subTab)) terminal.cancelReview();
            this.craftSubTab = subTab;
            this.stageScroll = 0;
            if ("tree".equals(subTab)) {
                this.showTreeGraph = true;
                this.treeMissingOnly = false;
                this.collapsedTreePaths.clear();
                this.cachedFlatTreeRoot = null;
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
        if (RtsUiApi.crafting().showingPreviousSnapshot()) return RtsI18n.zhEn("待复核", "Recheck");
        if (RtsUiApi.crafting().showPreviewLoading(plan)) return RtsI18n.zhEn("更新中", "Updating");
        if (plan == null) return RtsI18n.zhEn("待规划", "Pending");
        return plan.success ? RtsI18n.zhEn("就绪", "Ready") : RtsI18n.zhEn("缺前置", "Blocked");
    }

    private void refreshSnapshotsIfNeeded(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && cachedGlobalStatus != null && (now - lastSnapshotMs) < 120L) {
            return;
        }
        lastSnapshotMs = now;
        cachedGlobalStatus = RtsUiApi.get().getGlobalStatus();
        cachedQueueEntries = RtsUiApi.crafting().getQueueEntries();
        if ((route == Route.CRAFTING && ("queue".equals(craftSubTab) || "tree".equals(craftSubTab) || "search".equals(craftSubTab)))
                || (route == Route.HOME && !cachedQueueEntries.isEmpty()) || ui.isPopupOpen("bar_queue")) {
            RtsUiApi.crafting().observeQueuePreview();
        }
        cachedActiveJob = RtsUiApi.crafting().getActiveJob();
        cachedTaskReport = TaskManager.get().taskReport();
        if (!force && slowRefreshSeeded && route == Route.HOME && dashboard.stale(mc)) refreshStationsSnapshot();
        cachedAutoBuild = RtsUiApi.projection().getStatus().autoBuildEnabled;

        // 120ms 路由共享 UI 快照（消除每帧重复调用 getConfig/getStatus/getPinnedRecipes/AI 克隆！）
        if (force || cachedStorageCfg == null || route == Route.HOME) {
            cachedStorageCfg = RtsUiApi.storage().getConfig();
        }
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

        // 准星指向方块的显示名称（轻量级单方块查询）
        String looked = RtsI18n.zhEn("无", "None");
        try {
            BlockPos3 lp = RtsUiApi.world().getLookedBlockPos();
            if (lp != null && this.mc != null && this.mc.theWorld != null) {
                Block blk = this.mc.theWorld.getBlock(lp.x, lp.y, lp.z);
                if (blk != null && !blk.isAir(this.mc.theWorld, lp.x, lp.y, lp.z)) {
                    int meta = this.mc.theWorld.getBlockMetadata(lp.x, lp.y, lp.z);
                    Item it = Item.getItemFromBlock(blk);
                    if (it != null) {
                        looked = new ItemStack(it, 1, meta).getDisplayName();
                    } else {
                        looked = blk.getLocalizedName();
                    }
                }
            }
        } catch (Throwable ignored) {}
        cachedLookedBlockName = looked;

        // 第 0 帧直接读取已预热的非阻塞快照（总耗时 <0.3ms），确保总览首页绝不闪烁显示 0；
        // 后续轮询按每 220ms 错峰刷新 1 个子系统。
        if (force) {
            slowRefreshSeeded = true;
            lastSlowSnapshotMs = now;
            refreshStationsSnapshot();
            refreshLinesSnapshot();
            refreshBlueprintsSnapshot();
            refreshPlannerSnapshot(true);
            refreshOreVeinCountSnapshot();
        } else if (!slowRefreshSeeded) {
            slowRefreshSeeded = true;
            lastSlowSnapshotMs = now;
            refreshStationsSnapshot();
            refreshLinesSnapshot();
            refreshBlueprintsSnapshot();
            refreshPlannerSnapshot(route == Route.BLUEPRINTS);
            refreshOreVeinCountSnapshot();
        } else if ((now - lastSlowSnapshotMs) >= 220L) {
            lastSlowSnapshotMs = now;
            int step = slowRefreshStep % 5;
            slowRefreshStep++;
            switch (step) {
                case 0: refreshStationsSnapshot(); break;
                case 1: refreshLinesSnapshot(); break;
                case 2: refreshBlueprintsSnapshot(); break;
                case 3: refreshPlannerSnapshot(true); break;
                default: refreshOreVeinCountSnapshot(); break;
            }
        }
    }

    private void refreshStationsSnapshot() {
        List<CraftingUiApi.StationSnapshot> stations = RtsUiApi.crafting().getStationsSortedByDistance();
        int gtSingle = 0;
        int gtMulti = 0;
        for (CraftingUiApi.StationSnapshot s : stations) {
            if (s.type == StationType.GT_SINGLEBLOCK) gtSingle++;
            else if (s.type == StationType.GT_MULTIBLOCK) gtMulti++;
        }
        cachedStationsSorted = stations;
        if (route == Route.HOME && cachedGlobalStatus != null)
            dashboard.refresh(mc, stations, cachedGlobalStatus.playerPos);
        cachedGtSingleCount = gtSingle;
        cachedGtMultiCount = gtMulti;
        sCachedStationsSorted = stations;
        sCachedGtSingleCount = gtSingle;
        sCachedGtMultiCount = gtMulti;
    }

    private void refreshLinesSnapshot() {
        int enabledLines = 0;
        for (ProductionLine pl : RtsUiApi.lines().getAllLines()) {
            if (pl.enabled) enabledLines++;
        }
        cachedEnabledLineCount = enabledLines;
        sCachedEnabledLineCount = enabledLines;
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
        super.initGui();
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
                RtsI18n.zhEn("搜索页面、物品、站点…", "Search pages, items, stations…"), 48);
        inCraftSearch = ui.registerInput("craft_search", "",
                RtsI18n.zhEn("搜索物品或库存，支持全拼、首字母…", "Find items or stock…"), 48);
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
            showToast(RtsI18n.zhEn("订单已变化，请重新打开配方树", "Order changed; reopen the recipe tree"));
        }
        return false;
    }

    private boolean canEditRoute(ProductionQueue.QueueEntry entry) {
        if (!TaskManager.get().isExecutingEntry(entry)) return true;
        showToast(RtsI18n.zhEn("此订单已开始执行，不能更改配方", "This order is already running"));
        return false;
    }

    private void cancelRecipeChoices() {
        waitingForChoiceScan = false;
        displayedChoices = 0;
        recipeChoices = null;
        recipeChoice = null;
        recipeChoiceOptions = null;
    }

    private void openRecipeChoices(ProductionQueue.QueueEntry entry, ProductionPlan displayed, RecipeTreeNode node,
                                   int x, int y, boolean diagnostic) {
        if (entry == null || displayed == null || node == null || node.item == null) return;
        RecipeChoiceContext choice = new RecipeChoiceContext(entry, displayed, node);
        // 缺乙烯或化反时，整单可执行性筛选会隐藏全部聚合路线。先展示可按本单选用的实际配方。
        if (diagnostic || entry.isManualTree() || ProductionPlanner.isMoltenPolyethylene(choice.item)) {
            openDiagnosticChoices(choice, x, y);
            return;
        }
        openFeasibleChoices(choice, x, y);
    }

    private void attachRecipeModeBar(RecipeChoiceContext choice) {
        recipeSaveMode = RecipeSaveMode.ORDER_ONLY;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        String[] labels = { RtsI18n.zhEn("这次使用", "This order"), RtsI18n.zhEn("以后优先", "Remember") };
        RtsIcons.Icon[] icons = { RtsIcons.Icon.PIN, RtsIcons.Icon.HEART };
        int[] colors = { pal.accent, RecipeTreeCanvas.favoriteTint(pal) };
        String hint = RtsI18n.zhEn("未选的分支自动补全 · Shift+左键仅本次", "Other branches stay automatic · Shift-click for this order");
        ui.setRecipeMenuModeBar(labels, icons, colors, recipeSaveMode.ordinal(),
                idx -> recipeSaveMode = RecipeSaveMode.values()[idx], hint);
    }

    private void pickRecipeChoice(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        RecipeSaveMode mode = net.minecraft.client.gui.GuiScreen.isShiftKeyDown() ? RecipeSaveMode.ORDER_ONLY : recipeSaveMode;
        if (mode == RecipeSaveMode.FAVORITE && ProductionQueue.get().patternFor(choice.item) != null) {
            savePattern(choice, pin);
            return;
        }
        if (mode == RecipeSaveMode.FAVORITE) {
            ProductionQueue queue = ProductionQueue.get();
            queue.favoriteForOrder(choice.entry, choice.item, pin);
            com.gtnhrts.compat.nei.NeiFavoriteRecipes.syncFavoriteToNei(choice.item, pin);
            ui.closePopup();
            cancelRecipeChoices();
            refreshRoute(choice.entry);
            showToast(RtsI18n.zhEn("以后优先使用 · ", "Favorited recipe · ") + choice.item.displayName);
            return;
        }
        applyDiagnosticChoice(choice, pin);
    }

    private void openFeasibleChoices(RecipeChoiceContext choice, int x, int y) {
        if (!checkRecipeChoice(choice)) return;
        cancelRecipeChoices();
        recipeChoice = choice;
        recipeChoiceOptions = new ArrayList<>();
        List<LiquidWidgets.MenuOption> actions = new ArrayList<>();
        addPatternActions(actions, choice, x, y);
        actions.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("全部配方", "All recipes"),
                RtsIcons.Icon.LIST, false, () -> openDiagnosticChoices(choice, x, y)));
        addDisableAction(actions, choice);
        recipeChoiceOptions.add(LiquidWidgets.MenuOption.item(RtsI18n.zhEn("正在核对库存和工作站…", "Checking stock and stations…"), false, null));
        ui.openRecipeMenu(RECIPE_CHOICE_MENU, x, y, RtsI18n.zhEn("可制作 · ", "Available · ")
                + choice.item.displayName, actions, recipeChoiceOptions);
        attachRecipeModeBar(choice);
        CraftingUiApi.get().refreshChoiceStations();
        if (ClientWarmupManager.get().isStationScanPending()) {
            recipeChoices = CraftingUiApi.get().previewRecipeChoices(choice.entry, choice.displayed, choice.node, true);
        }
        waitingForChoiceScan = true;
        updateRecipeChoices();
    }

    private void openProcessChoices(RecipeChoiceContext choice, int x, int y) {
        if (!checkRecipeChoice(choice)) return;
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
            actions.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("撤销本单选择", "Clear this choice"),
                    RtsIcons.Icon.ROTATE, false, () -> applyDiagnosticChoice(choice, null)));
        }
        if (!choice.entry.isManualTree()) {
            actions.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("只看可制作配方", "Show feasible recipes"),
                    RtsIcons.Icon.FILTER, false, () -> openFeasibleChoices(choice, x, y)));
        }
        if (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) {
            actions.add(LiquidWidgets.MenuOption.action(
                    RtsI18n.zhEn("在 NEI 看完整用料，用 S 选回本单", "See inputs in NEI and select with S"),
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
            showToast(RtsI18n.zhEn("配方索引准备中，请稍后再点", "Recipe index is loading, please try again shortly"));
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
                RtsI18n.zhEn("没有已启用的配方", "No enabled recipes for this item"), false, null));
        addDisableAction(actions, choice);
        ui.openRecipeMenu("craft_diagnostic_choices", x, y,
                (process == null ? zhEn("选择配方", "Recipe") : process.name()) + " · " + item.displayName, actions, options);
        attachRecipeModeBar(choice);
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
        String savedFavorite = queue.favoriteFor(choice.item);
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
        } else if (savedFavorite != null) {
            options.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("取消收藏", "Remove favorite"),
                    RtsIcons.Icon.TRASH, false, () -> {
                        if (!checkRecipeChoice(choice)) return;
                        queue.unpinRecipe(choice.item.canonicalKey());
                        com.gtnhrts.compat.nei.NeiFavoriteRecipes.removeFavoriteFromNei(choice.item);
                        ui.closePopup();
                        cancelRecipeChoices();
                        refreshRoute(choice.entry);
                        showToast(RtsI18n.zhEn("已取消收藏 · ", "Favorite removed · ") + choice.item.displayName);
                    }));
        }
    }

    private void openPatternChoices(RecipeChoiceContext choice, int x, int y) {
        if (!checkRecipeChoice(choice)) return;
        cancelRecipeChoices();
        InGameRecipeSource source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            showToast(RtsI18n.zhEn("正在读取配方，稍后再试", "Recipes are loading. Try again shortly."));
            return;
        }
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        String saved = ProductionQueue.get().patternFor(choice.item);
        for (RecipeStep step : ProductionPlanner.diagnosticRecipeChoices(choice.item, source)) {
            String pin = PinnedRecipeSpec.encodeMenuChoice(step, null);
            options.add(LiquidWidgets.MenuOption.recipe(RecipeMenuRow.of(step, null),
                    PinnedRecipeSpec.matchesExactRecipe(step, saved), () -> savePattern(choice, pin)));
        }
        if (options.isEmpty()) options.add(LiquidWidgets.MenuOption.item(
                RtsI18n.zhEn("没有已启用的配方", "No enabled recipes"), false, null));
        ui.openRecipeMenu("craft_pattern_choice", x, y,
                RtsI18n.zhEn("保存样板 · ", "Save pattern · ") + choice.item.displayName, List.of(), options);
    }

    private void savePattern(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        if (!ProductionQueue.get().savePattern(choice.item, pin)) {
            showToast(RtsI18n.zhEn("样板未保存，请检查配方和世界存储", "Pattern not saved. Check recipe and world storage."));
            return;
        }
        // 让本单也使用样板。清掉此节点的临时覆盖，否则以后删改样板时这单仍会走旧路线。
        choice.entry.setRoutePin(choice.item, null);
        if (choice.item.equals(choice.entry.target)) choice.entry.setPinnedRecipeOverride(null);
        ui.closePopup();
        cancelRecipeChoices();
        refreshRoute(choice.entry);
        showToast(RtsI18n.zhEn("已保存样板 · ", "Pattern saved · ") + choice.item.displayName);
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
                    showToast(RtsI18n.zhEn("已在当前世界禁用此配方，可在「已禁用」中恢复",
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
        ui.openContextMenu("craft_disabled", x, y, RtsI18n.zhEn("当前世界已禁用 · 点击恢复",
                "Disabled in this world · Click to restore"), options);
    }

    private void refreshDisabledRecipes(ProductionQueue.QueueEntry entry) {
        ui.closePopup();
        cancelRecipeChoices();
        pendingDiagnosticPreview = entry;
        collapsedTreePaths.clear();
        cachedFlatTreeRoot = null;
        lastSnapshotMs = 0L;
        CraftingUiApi.get().requestQueuePreview();
    }

    private ProductionQueue.QueueEntry pendingDiagnosticPreview;

    private void applyDiagnosticChoice(RecipeChoiceContext choice, String pin) {
        if (!checkRecipeChoice(choice)) return;
        ui.closePopup();
        cancelRecipeChoices();
        choice.entry.setRoutePin(choice.item, pin);
        refreshRoute(choice.entry);
    }

    private void toggleManualTree(ProductionQueue.QueueEntry row) {
        if (!canEditRoute(row)) return;
        row.setManualTree(!row.isManualTree());
        refreshRoute(row);
        showToast(row.isManualTree()
                ? RtsI18n.zhEn("逐层手选 · 未选的材料先用库存", "Manual tree · Use stock for unselected inputs")
                : RtsI18n.zhEn("正在补全未选分支，保留本单手选配方", "Filling in unselected branches, keeping your choices"));
    }

    private void refreshRoute(ProductionQueue.QueueEntry row) {
        ProductionQueue.get().invalidateAfter(row);
        CraftingUiApi.get().requestQueuePreview();
        pendingDiagnosticPreview = row;
        collapsedTreePaths.clear();
        cachedFlatTreeRoot = null;
        ui.setScrollOffset("craft_tree_nodes", 0);
        lastSnapshotMs = 0L;
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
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
            final String pin = PinnedRecipeSpec.encodeMenuChoice(stage.recipe, stage);
            boolean current = choice.node.recipe != null && PinnedRecipeSpec.matchesExactRecipe(choice.node.recipe, pin);
            recipeChoiceOptions.add(recipeChoiceOptions.size() - 1, LiquidWidgets.MenuOption.recipe(
                    RecipeMenuRow.of(stage.recipe, stage), current, () -> pickRecipeChoice(choice, pin)));
        }
        if (finished) {
            recipeChoiceOptions.remove(recipeChoiceOptions.size() - 1);
            if (recipeChoices.failed || displayedChoices == 0) {
                String message = recipeChoices.failed ? RtsI18n.zhEn("查询中断，请重新右键", "Search interrupted; reopen to retry")
                        : RtsI18n.zhEn("当前库存和工作站下没有可制作的配方", "No feasible recipes with current stock and stations");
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
        terminal.returnHeld();
        extraPages.flushCropStats();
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
        int[] css = overlays.getActiveSheetBoundsCss();
        if (css == null || this.width <= 0 || this.height <= 0) return null;
        int x1 = UiScaleFrame.toMcGuiX(css[0], this.width);
        int y1 = UiScaleFrame.toMcGuiY(css[1], this.height);
        int x2 = UiScaleFrame.toMcGuiX(css[0] + css[2], this.width);
        int y2 = UiScaleFrame.toMcGuiY(css[1] + css[3], this.height);
        return new int[] { x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1) };
    }

    public void onQueueMutatedFromNei() {
        lastSnapshotMs = 0L;
        showToast(RtsI18n.zhEn("已从 NEI 添加物品至生产队列", "Added item from NEI to production queue"));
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
        if (route == Route.CRAFTING && "search".equals(craftSubTab) && key != null && pinnedMachineId == null) {
            overlays.setQuantityReview(qty -> terminal.review(key, qty));
        }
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
        if (treePatternDialog.handleKeyTyped(keyCode)) return true;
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
        else ui.handleMouseClicked(vmx, vmy, button);
        NeiBridge.clearNeiTextFocus();
        lastSnapshotMs = 0L;
        return true;
    }

    public boolean hasFocusedInput() {
        return ui.getFocusedInputId() != null || overlays.isOpen();
    }

    /**
     * 当鼠标悬停在右侧 NEI 物品面板上但控制台输入框处于聚焦状态时，由 {@link NeiBridge}
     * 在 NEI LayoutManager / FindIt 抢占 R/U/A/T/O/Backspace 之前直接分发的聚焦按键路由。
     */
    public boolean handleFocusedInputKeyTyped(char typedChar, int keyCode) {
        if (overlays.isOpen()) {
            return handleModalKeyTyped(typedChar, keyCode);
        }
        if (ui.hasFocusedInput() && ui.handleKeyTyped(typedChar, keyCode)) {
            lastSnapshotMs = 0L;
            return true;
        }
        return false;
    }

    public void navigate(Route target) {
        if (target == null) return;
        if (target == Route.LINES) {
            workAreaPage.open("areas");
            target = Route.STORAGE;
        }
        if (target == this.route) return;
        this.stageRevealDir = target.ordinal() >= this.route.ordinal() ? 1 : -1;
        this.stageRevealAnim = 0.0f;
        this.route = target;
        this.lastSnapshotMs = 0;
        this.stageScroll = 0;
        if (target == Route.STORAGE) this.slowRefreshStep = 0;
        else if (target == Route.LINES) this.slowRefreshStep = 1;
        else if (target == Route.BLUEPRINTS) this.slowRefreshStep = 2;
        else if (target == Route.ORESIM) this.slowRefreshStep = 4;
        ui.closePopup();
        while (history.size() > histIdx + 1) history.remove(history.size() - 1);
        history.add(target);
        histIdx = history.size() - 1;
    }

    private void showToast(String msg) {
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

    private int hitShellResizeEdge(int vmx, int vmy) {
        if (!NeiBridge.isCommanderNeiActive() || overlays.isOpen() || ui.isPopupOpen() || holdingTerminalStack()) {
            return 0;
        }
        if (vmy < shellY + TOP_TABS_H + 12 || vmy > shellY + shellH - 20) {
            return 0;
        }
        if (Math.abs(vmx - shellX) <= SHELL_EDGE_GRIP_PX) return -1;
        if (Math.abs(vmx - (shellX + shellW)) <= SHELL_EDGE_GRIP_PX) return 1;
        return 0;
    }

    private void renderEdgeResizeGrips(int vmx, int vmy, RtsTheme.Palette pal) {
        if (!NeiBridge.isCommanderNeiActive() || overlays.isOpen() || ui.isPopupOpen() || holdingTerminalStack()) {
            return;
        }
        int hoverEdge = hitShellResizeEdge(vmx, vmy);
        int bodyTop = shellY + TOP_TABS_H;
        int bodyH = Math.max(80, shellH - TOP_TABS_H);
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
            RtsTheme.ThemeDef theme = RtsTheme.active();
            RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
            boolean animating = CommanderIslandTransition.isRunning();
            PlayerIslandMotion.Sample motion = CommanderIslandTransition.currentSample();

            // 1. 玩家窗口式液态玻璃主外壳（附着顶部页签 + 左侧分离像素耳栏 + 底部执行坞栏）
            float rootAlpha = theme.trueGlass ? RtsTheme.mpRootFactor(RtsConfig.uiGlassTintStrength)
                    : (pal.dark ? 0.90f : 0.93f);
            int outerBg = theme.trueGlass ? pal.bg : pal.trmShellBg();
            if (!animating) {
                renderShellChromeAndInterior(vmx, vmy, pal, theme, outerBg, rootAlpha);
                renderEdgeResizeGrips(vmx, vmy, pal);
            } else {
                double sx = motion.x;
                double sy = motion.y;
                double sw = motion.width;
                double sh = motion.height;
                double sr = motion.radius;
                // 从灵动岛展开或收回灵动岛的全程中，从第 0 帧起保持主表面可见
                LiquidGlassRenderer.drawGlassSurface(sx, sy, sw, sh, sr, outerBg, rootAlpha, true, false);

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
                        renderShellChromeAndInterior(vmx, vmy, pal, theme, outerBg, rootAlpha);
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

    private void renderShellChromeAndInterior(int vmx, int vmy, RtsTheme.Palette pal, RtsTheme.ThemeDef theme,
                                              int outerBg, float rootAlpha) {
        interiorRenderedThisFrame = true;
        int dockX = shellX;
        int mainX = shellX + LEFT_DOCK_W + LEFT_DOCK_GAP;
        int mainW = Math.max(260, shellW - LEFT_DOCK_W - LEFT_DOCK_GAP);
        int bodyY = shellY + TOP_TABS_H;
        int bodyH = Math.max(180, shellH - TOP_TABS_H);
        int footerY = shellY + shellH - BOTTOM_DOCK_H;
        int stageBoxH = Math.max(120, footerY - bodyY - 8);
        double shellRad = theme.trueGlass ? 16.0 : 14.0;

        // 1. 先绘制顶部未选中的文件夹标签页（轻微沉入主窗顶边之后，营造真实 Minecraft 书签页签层次）
        renderTopFolderTabs(mainX, shellY, mainW, TOP_TABS_H, vmx, vmy, pal, theme, outerBg, rootAlpha, false);

        // 2. 主液态玻璃容器外壳（居中主体，不再被内部左侧栏挤占空间）
        LiquidGlassRenderer.drawGlassSurface(mainX, bodyY, mainW, bodyH, shellRad, outerBg, rootAlpha, true, false);

        // 3. 将当前激活的顶部文件夹页签覆盖绘制在主窗顶缝上，实现无缝融合的液态玻璃页签
        int[] activeTabRect = renderTopFolderTabs(mainX, shellY, mainW, TOP_TABS_H, vmx, vmy, pal, theme, outerBg, rootAlpha, true);
        if (activeTabRect != null) {
            // 抹平激活标签页与主玻璃体接缝处的边框线
            int seamCol = theme.trueGlass ? RtsTheme.withAlpha(pal.bg, Math.min(0.95f, rootAlpha + 0.14f)) : pal.trmShellBg();
            LiquidGlassRenderer.drawRoundedRect(activeTabRect[0] + 2, bodyY - 2, activeTabRect[2] - 4, 5, 0, seamCol);
        }

        // 4. 顶部右侧：后退/前进像素按钮 + 全局搜索玻璃胶囊（与顶部文件夹页签同行对齐）
        renderTopCrownSearch(mainX, shellY, mainW, TOP_TABS_H, vmx, vmy, pal, theme, outerBg, rootAlpha);

        // 5. 左侧分离式液态玻璃像素耳栏（上舱：5 项专项工具；下舱：5 项窗口快捷控制，仿玩家窗口与 AE2 侧耳）
        renderLeftPixelEarDock(dockX, bodyY, LEFT_DOCK_W, bodyH, vmx, vmy, pal, theme, outerBg, rootAlpha);

        // 6. 主工作区玻璃内凹槽 + 当前功能页面
        int wellX = mainX + 10;
        int wellY = bodyY + 8;
        int wellW = mainW - 20;
        int wellH = stageBoxH - 6;
        int wellBg = RtsTheme.withAlpha(pal.trmWorkspaceBg(), theme.trueGlass
                ? RtsTheme.mpInteriorFactor(RtsConfig.uiGlassTintStrength) : 0.66f);
        LiquidGlassRenderer.drawSdfPanel(wellX, wellY, wellW, wellH, 12.0,
                wellBg, wellBg, pal.trmHairline(), 0.9f, 0f, 0f, 0f, 0f, -1f);

        int inset = wellW < 640 ? 10 : 14;
        int pageX = wellX + inset;
        int pageY = wellY + 10;
        int pageW = Math.max(220, wellW - inset * 2);
        int pageH = Math.max(120, wellH - 18);

        stageRevealAnim = Math.min(1f, stageRevealAnim + ui.dt() / 0.15f);
        float ease = LiquidWidgets.easeOutCubic(stageRevealAnim);
        int dy = Math.round((1 - ease) * 6 * stageRevealDir);
        LiquidGlassRenderer.pushClip(this.mc, wellX, wellY, wellW, wellH);
        LiquidGlassRenderer.pushAlpha(Math.max(0.05f, ease));
        try {
            renderStage(pageX, pageY + dy, pageW, pageH, vmx, vmy);
        } finally {
            LiquidGlassRenderer.popAlpha();
            LiquidGlassRenderer.popClip();
        }

        // 7. 底部机器状态与像素执行坞栏
        renderControlsBar(mainX + 10, footerY, mainW - 20, BOTTOM_DOCK_H, vmx, vmy, pal);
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
            RtsTheme.Palette pal = RtsTheme.resolvedPalette();
            int vw = UiScaleFrame.widthInt();
            int vh = UiScaleFrame.heightInt();

            // 优先渲染模态面板（如设置窗，用于注册模态层级遮挡边界！）
            overlays.render(this.fontRendererObj, ui, vw, vh, vmx, vmy, new Consumer<String>() {
                @Override public void accept(String s) { showToast(s); }
            });
            treePatternDialog.render(this.mc, vw, vh, vmx, vmy);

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
        int surf = pal.trmSurface();
        LiquidGlassRenderer.drawSdfPanel(tx, ty, tw, 34, 10.0, surf, surf, pal.trmHairline(), 1.0f,
                pal.dark ? 0.50f : 0.20f, 18.0f, 6.0f, 0f, -1f);
        LiquidGlassRenderer.drawRoundedRect(tx + 8, ty + 9, 3.0, 16.0, 1.5, pal.accent);
        fToast.draw(text, tx + 19, ty + (34 - fToast.height()) * 0.5, pal.ink);
    }

    private void renderGlobalSearchOverlay(int vw, int vh, int mx, int my, RtsTheme.Palette pal) {
        if (inGlobalSearch == null || overlays.isOpen() || ui.isPopupOpen()) return;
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
        int popW = Math.max(280, Math.min(440, globalSearchBoxW + 80));
        int minSearchX = shellX + LEFT_DOCK_W + LEFT_DOCK_GAP + 10;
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
        int surf = pal.trmSurface();
        LiquidGlassRenderer.drawSdfPanel(px, py, popW, popH, 12.0, surf, surf, pal.trmFocusLine(), 1.0f,
                pal.dark ? 0.60f : 0.24f, 24.0f, 8.0f, 0f, -1f);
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
        Route[] routes = Route.values();
        for (int i = 0; i < routes.length && out.size() < 2; i++) {
            final Route r = routes[i];
            if (r == Route.LINES) continue;
            if (GlobalSearchPolicy.matchesRoute(r.name(), r.label + " " + r.labelEn, ql)) {
                out.add(new OmniHit(RtsI18n.zhEn("页面", "Page"), "accent", r.label(),
                        RtsI18n.zhEn("打开页面", "Click to open this console page"), new Runnable() {
                    @Override public void run() { navigate(r); }
                }));
            }
        }

        // 2. 匹配已发现的基地工作站
        for (int i = 0; i < cachedStationsSorted.size() && out.size() < 4; i++) {
            final CraftingUiApi.StationSnapshot s = cachedStationsSorted.get(i);
            String stType = formatStationType(s.type);
            if (s.displayName.toLowerCase(Locale.ROOT).contains(ql) || stType.toLowerCase(Locale.ROOT).contains(ql)
                    || RtsPinyinSearch.matchesPinyin(s.displayName, ql) || RtsPinyinSearch.matchesPinyin(stType, ql)) {
                out.add(new OmniHit(RtsI18n.zhEn("站点", "Station"), "ok", s.displayName + " (" + Math.round(s.distanceBlocks) + "m)",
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
                                "库存 " + it.stock + " · " + (it.craftable ? "点击选数入队自动合成" : "点击前往库存检索"),
                                "Stock " + it.stock + " · " + (it.craftable ? "Click to queue auto-craft" : "Click to search stock")),
                        new Runnable() {
                            @Override
                            public void run() {
                                if (it.craftable) {
                                    openQuantityPicker(it.key, it.iconStack, null);
                                } else {
                                    inCraftSearch.value = rawQuery;
                                    inCraftSearch.syncCaret();
                                    craftSubTab = "search";
                                    navigate(Route.CRAFTING);
                                }
                            }
                        }));
            }
        }
        return out;
    }

    private static final Route[] CORE_TOP_TABS = {
            Route.HOME, Route.CRAFTING, Route.STORAGE, Route.BLUEPRINTS
    };
    private static final Route[] SPECIAL_LEFT_TABS = {
            Route.SPECIAL, Route.ORESIM, Route.TINKERS, Route.WORLD, Route.AI
    };
    private static final Route[] NAVIGATION = {
            Route.HOME, Route.CRAFTING, Route.STORAGE, Route.BLUEPRINTS,
            Route.SPECIAL, Route.ORESIM, Route.TINKERS, Route.WORLD, Route.AI
    };

    private static RtsPixelIcons.PixelIcon routePixelIcon(Route r) {
        if (r == null) return RtsPixelIcons.PixelIcon.NAV_HOME;
        switch (r) {
            case HOME: return RtsPixelIcons.PixelIcon.NAV_HOME;
            case CRAFTING: return RtsPixelIcons.PixelIcon.NAV_CRAFTING;
            case STORAGE: return RtsPixelIcons.PixelIcon.NAV_STORAGE;
            case LINES: return RtsPixelIcons.PixelIcon.NAV_LINES;
            case BLUEPRINTS: return RtsPixelIcons.PixelIcon.NAV_BLUEPRINTS;
            case SPECIAL: return RtsPixelIcons.PixelIcon.NAV_SPECIAL;
            case ORESIM: return RtsPixelIcons.PixelIcon.NAV_ORESIM;
            case TINKERS: return RtsPixelIcons.PixelIcon.NAV_TINKERS;
            case WORLD: return RtsPixelIcons.PixelIcon.NAV_WORLD;
            case AI: return RtsPixelIcons.PixelIcon.NAV_AI;
            default: return RtsPixelIcons.PixelIcon.NAV_HOME;
        }
    }

    private static String shortTabLabel(Route r) {
        switch (r) {
            case HOME: return RtsI18n.zhEn("总览", "Home");
            case CRAFTING: return RtsI18n.zhEn("合成", "Craft");
            case STORAGE: return RtsI18n.zhEn("工作区", "Area");
            case LINES: return RtsI18n.zhEn("产线", "Lines");
            case BLUEPRINTS: return RtsI18n.zhEn("蓝图", "Plan");
            default: return r.label();
        }
    }

    /** 绘制带玻璃凹槽与锐利像素图标的统一玩家容器风格槽位按钮。 */
    private boolean drawPixelSlotButton(int x, int y, int size, RtsPixelIcons.PixelIcon icon,
                                        String tone, boolean active, boolean disabled,
                                        String tooltip, String subTooltip, int mx, int my,
                                        RtsTheme.Palette pal, Runnable onClick) {
        boolean hover = !disabled && mx >= x && mx < x + size && my >= y && my < y + size;
        int bg;
        int border;
        float bw = 1.0f;
        if (disabled) {
            bg = RtsTheme.withAlpha(pal.trmWorkspaceBg(), 0.35f);
            border = pal.trmHairline();
        } else if ("danger".equals(tone)) {
            bg = hover ? RtsTheme.withAlpha(pal.trmDanger(), 0.34f) : RtsTheme.withAlpha(pal.trmDanger(), 0.20f);
            border = hover ? pal.trmDanger() : RtsTheme.withAlpha(pal.trmDanger(), 0.65f);
            bw = hover ? 1.3f : 1.0f;
        } else if ("primary".equals(tone)) {
            bg = hover ? RtsTheme.withAlpha(pal.accent, 0.36f) : RtsTheme.withAlpha(pal.accent, 0.24f);
            border = hover ? pal.accentHover : pal.accent;
            bw = 1.3f;
        } else if (active) {
            bg = pal.trmAccentSoft();
            border = pal.accent;
            bw = 1.35f;
        } else if (hover) {
            bg = pal.trmInkHover();
            border = pal.trmFocusLine();
            bw = 1.15f;
        } else {
            bg = RtsTheme.withAlpha(pal.trmWorkspaceBg(), 0.56f);
            border = pal.trmHairline();
        }

        LiquidGlassRenderer.drawSdfPanel(x, y, size, size, 8.0, bg, bg, border, bw, 0f, 0f, 0f, 0f, -1f);
        if (!disabled && (active || "primary".equals(tone))) {
            // 顶部微光边线，保留液态玻璃的光学质感
            LiquidGlassRenderer.drawRoundedRect(x + 6, y + 1.2, size - 12, 1.2, 0.6,
                    RtsTheme.withAlpha(0xFFFFFFFF, 0.35f));
        }

        double iconSize = size >= 34 ? 20.0 : 16.0;
        int tint = disabled ? 0x60A0B0C4 : (active || hover || "primary".equals(tone) || "danger".equals(tone)) ? 0xFFFFFFFF : 0xE2E8F0FA;
        RtsPixelIcons.draw(icon, x + size * 0.5, y + size * 0.5, iconSize, tint);

        if (hover && tooltip != null && !tooltip.isEmpty()) {
            if (subTooltip != null && !subTooltip.isEmpty()) ui.deferTooltip(tooltip, subTooltip, mx, my);
            else ui.deferTooltip(tooltip, mx, my);
        }
        if (!disabled && onClick != null) {
            ui.addHit(x, y, size, size, onClick);
        }
        return hover;
    }

    /** 绘制附着在液态玻璃主窗口顶边的 5 个核心文件夹书签页签（仿玩家背包顶页签）。 */
    private int[] renderTopFolderTabs(int mainX, int topY, int mainW, int crownH, int mx, int my,
                                      RtsTheme.Palette pal, RtsTheme.ThemeDef theme,
                                      int outerBg, float rootAlpha, boolean activePass) {
        boolean showText = mainW >= 610;
        int tabGap = 4;
        int tabW = showText ? Math.min(82, Math.max(66, (mainW - 290) / CORE_TOP_TABS.length)) : 40;
        int x = mainX + 10;
        int[] activeRect = null;
        RtsTrueTypeFont font = RtsTrueTypeFont.bold(11.5f);

        for (int i = 0; i < CORE_TOP_TABS.length; i++) {
            Route page = CORE_TOP_TABS[i];
            boolean active = page == route;
            int tx = x + i * (tabW + tabGap);
            int ty = active ? topY + 1 : topY + 5;
            int th = active ? crownH + 4 : crownH - 3;
            boolean hover = mx >= tx && mx < tx + tabW && my >= ty && my < topY + crownH;

            if (active == activePass) {
                if (active) {
                    LiquidGlassRenderer.drawGlassSurface(tx, ty, tabW, th, 10.0, outerBg,
                            Math.min(0.96f, rootAlpha + 0.04f), true, false);
                    // 顶部发光强调条，区分当前激活页签
                    LiquidGlassRenderer.drawRoundedRect(tx + 10, ty + 1.5, tabW - 20, 2.2, 1.1, pal.accent);
                    activeRect = new int[] { tx, ty, tabW, th };
                } else {
                    int tabBg = hover ? pal.trmInkHover() : RtsTheme.withAlpha(outerBg, Math.max(0.58f, rootAlpha - 0.16f));
                    int tabBorder = hover ? pal.trmFocusLine() : pal.trmHairline();
                    LiquidGlassRenderer.drawSdfPanel(tx, ty, tabW, th, 9.0, tabBg, tabBg, tabBorder, 0.95f,
                            0f, 0f, 0f, 0f, -1f);
                }

                double iconY = ty + (crownH - (active ? 2 : 5)) * 0.5;
                int tint = active || hover ? 0xFFFFFFFF : 0xD8E2ECF8;
                if (showText) {
                    String lbl = shortTabLabel(page);
                    double iconX = tx + 16.0;
                    RtsPixelIcons.draw(routePixelIcon(page), iconX, iconY, 16.0, tint);
                    int textCol = active ? pal.ink : (hover ? pal.ink : pal.muted);
                    font.draw(font.trim(lbl, tabW - 30), tx + 29, iconY - font.height() * 0.5, textCol);
                } else {
                    RtsPixelIcons.draw(routePixelIcon(page), tx + tabW * 0.5, iconY, 18.0, tint);
                }
                if (hover) {
                    ui.deferTooltip(page.label(), mx, my);
                }
                ui.addHit(tx, ty, tabW, crownH - (active ? 1 : 5), () -> navigate(page));
            }
        }
        return activeRect;
    }

    /** 绘制顶栏右侧的导航箭头（后退/前进）与全局搜索胶囊，与顶部文件夹页签齐平。 */
    private void renderTopCrownSearch(int mainX, int topY, int mainW, int crownH, int mx, int my,
                                      RtsTheme.Palette pal, RtsTheme.ThemeDef theme, int outerBg, float rootAlpha) {
        boolean showText = mainW >= 610;
        int tabW = showText ? Math.min(82, Math.max(66, (mainW - 290) / CORE_TOP_TABS.length)) : 40;
        int tabsRight = mainX + 10 + CORE_TOP_TABS.length * (tabW + 4) + 6;
        int rightEdge = mainX + mainW - 2;
        int availW = rightEdge - tabsRight;
        if (availW < 96) return;

        int cy = topY + 3;
        int btnSize = 30;
        boolean showNavArrows = availW >= 204;
        int searchX = tabsRight;
        if (showNavArrows) {
            int capW = Math.min(availW, 336);
            int capX = rightEdge - capW;
            // 轻量玻璃托条包裹导航与搜索，呼应顶部页签高度
            int stripBg = RtsTheme.withAlpha(outerBg, Math.max(0.62f, rootAlpha - 0.12f));
            LiquidGlassRenderer.drawSdfPanel(capX, cy - 1, capW, btnSize + 2, 10.0,
                    stripBg, stripBg, pal.trmHairline(), 0.9f, 0f, 0f, 0f, 0f, -1f);

            for (int i = 0; i < 2; i++) {
                int delta = i == 0 ? -1 : 1;
                RtsPixelIcons.PixelIcon pIcon = i == 0 ? RtsPixelIcons.PixelIcon.HDR_BACK : RtsPixelIcons.PixelIcon.HDR_FORWARD;
                boolean enabled = histIdx + delta >= 0 && histIdx + delta < history.size();
                String tip = enabled ? history.get(histIdx + delta).label() : null;
                drawPixelSlotButton(capX + 3 + i * 31, cy, btnSize, pIcon, "text", false, !enabled,
                        tip, null, mx, my, pal, enabled ? () -> moveHistory(delta) : null);
            }
            searchX = capX + 68;
            int searchW = Math.max(80, capX + capW - searchX - 3);
            drawGlobalSearchBox(searchX, cy, searchW, btnSize);
        } else {
            drawGlobalSearchBox(searchX, cy, availW, btnSize);
        }
    }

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
                    navigate(page);
                    ui.setFocusedInputId(null);
                    return;
                }
            }
            inCraftSearch.value = query;
            inCraftSearch.syncCaret();
            openCraftingSubTab("search");
            ui.setFocusedInputId(inCraftSearch.id);
        };
        ui.drawTextInputWithPixelIcon(inGlobalSearch, searchX, cy, searchW, h, RtsPixelIcons.PixelIcon.HDR_SEARCH);
    }

    /**
     * 绘制分离附着在主窗左侧外部的两段式液态玻璃像素耳栏（仿玩家背包左列与 AE2 终端侧边按钮列）：
     * 上舱放置 5 个专项玩法入口，下舱放置 5 个窗口控制快捷按钮。
     */
    private void renderLeftPixelEarDock(int x, int bodyY, int w, int bodyH, int mx, int my,
                                        RtsTheme.Palette pal, RtsTheme.ThemeDef theme, int outerBg, float rootAlpha) {
        int upperCount = SPECIAL_LEFT_TABS.length;
        int lowerCount = 5;
        int gap = bodyH >= 440 ? 4 : (bodyH >= 340 ? 3 : 2);
        int pad = bodyH >= 340 ? 6 : 4;
        int podGap = bodyH >= 360 ? 8 : 4;
        int maxSlot = Math.max(18, (bodyH - 8 - podGap - pad * 4 - (upperCount + lowerCount - 2) * gap) / (upperCount + lowerCount));
        int slotSize = Math.min(34, maxSlot);
        int podW = w;
        int upperH = pad * 2 + upperCount * slotSize + (upperCount - 1) * gap;
        int lowerH = pad * 2 + lowerCount * slotSize + (lowerCount - 1) * gap;

        int upperY = bodyY + 4;
        int lowerY = Math.max(upperY + upperH + podGap, bodyY + bodyH - lowerH - 4);
        int slotX = x + (podW - slotSize) / 2;

        // 上舱：5 个专项玩法像素槽位（农业·养蜂·TC4 / 矿脉雷达 / 匠魂 / 建造导航 / AI）
        LiquidGlassRenderer.drawGlassSurface(x, upperY, podW, upperH, 12.0, outerBg, rootAlpha, true, false);
        for (int i = 0; i < upperCount; i++) {
            Route page = SPECIAL_LEFT_TABS[i];
            int sy = upperY + pad + i * (slotSize + gap);
            boolean active = page == route;
            drawPixelSlotButton(slotX, sy, slotSize, routePixelIcon(page), "text", active, false,
                    page.label(), null, mx, my, pal, () -> navigate(page));
            if (active) {
                // 激活态右侧发光连接桥，指向主窗口工作区
                LiquidGlassRenderer.drawRoundedRect(x + podW - 1, sy + (slotSize - 14) * 0.5,
                        LEFT_DOCK_GAP + 2, 14, 2.0, pal.accent);
            }
        }

        // 下舱：5 个窗口与环境控制像素槽位（NEI 侧栏 / 3D 建造 / 灵动岛 / 深浅主题 / 设置）
        LiquidGlassRenderer.drawGlassSurface(x, lowerY, podW, lowerH, 12.0, outerBg, rootAlpha, true, false);
        boolean nei = NeiBridge.isCommanderNeiActive();
        boolean dark = theme.base.dark;

        int y0 = lowerY + pad;
        drawPixelSlotButton(slotX, y0, slotSize, RtsPixelIcons.PixelIcon.CTRL_NEI_DOCK, "text", nei, false,
                nei ? RtsI18n.zhEn("隐藏 NEI 侧栏", "Hide NEI sidebars")
                        : RtsI18n.zhEn("显示 NEI 侧栏", "Show NEI sidebars"),
                RtsI18n.zhEn("左右 NEI 按窗口宽度自动缩放", "Native left/right NEI auto-scales"),
                mx, my, pal, () -> {
                    RtsConfig.uiShowNeiSidebars = !RtsConfig.uiShowNeiSidebars;
                    RtsConfig.save();
                    computeShellBounds();
                    NeiBridge.refreshLayout(this);
                });

        int y1 = y0 + slotSize + gap;
        drawPixelSlotButton(slotX, y1, slotSize, RtsPixelIcons.PixelIcon.CTRL_BUILDER_3D, "text", false, false,
                RtsI18n.zhEn("3D 俯视建造", "3D Builder"),
                RtsI18n.zhEn("快捷键 [" + RtsKeyHandler.builderKeyLabel() + "]", "Hotkey [" + RtsKeyHandler.builderKeyLabel() + "]"),
                mx, my, pal, () -> openBuilderScreen(UnifiedCommandDock.DockTab.WORLD));

        int y2 = y1 + slotSize + gap;
        drawPixelSlotButton(slotX, y2, slotSize, RtsPixelIcons.PixelIcon.CTRL_ISLAND, "text", false, false,
                RtsI18n.zhEn("收起到灵动岛", "Minimize to Island"),
                sidebarVersionBadge(), mx, my, pal, () -> {
                    if (!RtsConfig.showHud) RtsUiApi.config().setShowHud(true);
                    requestAnimatedClose();
                });

        int y3 = y2 + slotSize + gap;
        drawPixelSlotButton(slotX, y3, slotSize,
                dark ? RtsPixelIcons.PixelIcon.CTRL_THEME_LIGHT : RtsPixelIcons.PixelIcon.CTRL_THEME_DARK,
                "text", false, false,
                dark ? RtsI18n.zhEn("切换浅色主题", "Switch to Light") : RtsI18n.zhEn("切换深色主题", "Switch to Dark"),
                null, mx, my, pal, () -> {
                    RtsTheme.select(dark ? "trm-light" : "trm-dark");
                    LiquidGlassRenderer.triggerThemeWave(slotX + slotSize * 0.5f, y3 + slotSize * 0.5f,
                            RtsTheme.active().base.accent);
                });

        int y4 = y3 + slotSize + gap;
        drawPixelSlotButton(slotX, y4, slotSize, RtsPixelIcons.PixelIcon.CTRL_SETTINGS, "text", false, false,
                RtsI18n.zhEn("模组设置", "Settings"),
                sidebarVersionBadge(), mx, my, pal, this::openSettingsModal);
    }

    private void moveHistory(int delta) {
        int next = histIdx + delta;
        if (next < 0 || next >= history.size()) return;
        route = history.get(next);
        histIdx = next;
        stageRevealDir = delta;
        stageRevealAnim = 0;
        stageScroll = 0;
        lastSnapshotMs = 0;
        ui.closePopup();
    }

    private void renderControlsBar(int x, int y, int w, int h, int mx, int my, RtsTheme.Palette pal) {
        var job = cachedActiveJob;
        var gs = cachedGlobalStatus;
        boolean hasJob = job != null && job.active;
        boolean paused = hasJob && job.isPausedOrSuspended();
        boolean running = hasJob ? !paused : TaskManager.get().isAutoControlActive();
        int barY = y + 4;
        int barH = h - 10;
        int cy = barY + (barH - 32) / 2;
        String key = RtsKeyHandler.stopAllKeyLabel();

        // 底部容器式机械状态槽底板
        int dockBg = RtsTheme.withAlpha(pal.trmWorkspaceBg(), 0.72f);
        LiquidGlassRenderer.drawSdfPanel(x, barY, w, barH, 10.0, dockBg, dockBg, pal.trmHairline(), 0.9f,
                0f, 0f, 0f, 0f, -1f);

        int statusCol = paused ? pal.trmWarn() : running ? pal.trmOk() : pal.muted;
        String state = running ? RtsI18n.zhEn("运行中", "Running") : RtsI18n.zhEn("空闲", "Idle");
        if (paused) state = RtsI18n.zhEn("已暂停", "Paused");
        if (hasJob && job.furnaceSuspended) {
            state = RtsI18n.zhEn("烧制中", "Smelting");
            statusCol = 0xFFFF9A3D;
        }
        if (hasJob && job.furnaceReadyForResume) {
            state = RtsI18n.zhEn("等待收料", "Ready to collect");
            statusCol = pal.trmOk();
        }
        if (!running && !paused && !cachedQueueEntries.isEmpty()) {
            state = RtsI18n.zhEn("待启动", "Queued");
            statusCol = pal.accent;
        }
        String title = hasJob ? job.targetName + " " + HomeStatus.count(job.plan == null ? null : job.plan.target, job.targetCount) : state;
        String detail = hasJob ? (paused ? state : job.currentStepText) : "";
        if (!hasJob && running && gs != null) detail = gs.activeJobSummary;
        if (!hasJob && !running && gs != null && gs.hasRecoverableJob) detail = gs.recoverableSummary;
        TaskReport problem = cachedTaskReport != null && cachedTaskReport.alert() ? cachedTaskReport : null;
        if (problem != null) {
            statusCol = problem.stopped() ? pal.trmDanger() : pal.trmWarn();
            title = problem.heading();
            detail = problem.subtitle();
        }

        int actionsW = 228;
        int actionsX = x + w - actionsW - 6;

        // 左侧状态晶体槽位（使用 status_core 像素图标 + 动态状态光环）
        int coreX = x + 6;
        int coreY = barY + (barH - 28) / 2;
        int coreBg = RtsTheme.withAlpha(statusCol, running || paused ? 0.22f : 0.12f);
        LiquidGlassRenderer.drawSdfPanel(coreX, coreY, 28, 28, 7.0, coreBg, coreBg,
                RtsTheme.withAlpha(statusCol, running || paused ? 0.78f : 0.35f), 1.0f, 0f, 0f, 0f, 0f, -1f);
        ItemStack target = hasJob && job.plan != null ? resolveTreeIcon(job.plan.target) : null;
        if (target != null) LiquidWidgets.drawItemStack(mc, fontRendererObj, target, coreX + 2, coreY + 2);
        else RtsPixelIcons.draw(RtsPixelIcons.PixelIcon.STATUS_CORE, coreX + 14.0, coreY + 14.0, 16.0,
                (0xFF << 24) | (statusCol & 0x00FFFFFF));

        int textX = coreX + 36;
        int textW = Math.max(60, actionsX - textX - 10);
        if (hasJob && job.totalStages > 0) {
            String count = job.completedStages + " / " + job.totalStages;
            var numbers = RtsTrueTypeFont.mono(11, true);
            int countW = (int) Math.ceil(numbers.width(count)) + 12;
            textW = Math.max(48, textW - countW);
            numbers.draw(count, actionsX - countW + 2, cy + 9, pal.muted);
            double ratio = Math.max(0, Math.min(1, (double) job.completedStages / job.totalStages));
            // 能量管样式进度条（嵌入状态槽底部）
            LiquidGlassRenderer.drawRoundedRect(textX, barY + barH - 4.5, Math.max(24, actionsX - textX - 10), 2.5, 1.2,
                    RtsTheme.withAlpha(pal.muted, 0.22f));
            if (ratio > 0) {
                LiquidGlassRenderer.drawRoundedRect(textX, barY + barH - 4.5,
                        Math.max(4, (actionsX - textX - 10) * ratio), 2.5, 1.2, statusCol);
            }
        }
        var font = RtsTrueTypeFont.bold(12.5f);
        var small = RtsTrueTypeFont.regular(10.5f);
        boolean twoLines = detail != null && !detail.isBlank();
        font.draw(font.trim(title, textW), textX, twoLines ? cy + 1 : cy + 8, pal.ink);
        if (twoLines) small.draw(small.trim(detail, textW), textX, cy + 16, problem != null ? statusCol : paused ? pal.trmWarn() : pal.muted);
        if (mx >= x + 4 && mx < actionsX && my >= barY && my < barY + barH) {
            if (problem != null) {
                List<String> lines = new ArrayList<>();
                for (String part : List.of(problem.step(), problem.reason(), problem.advice(), problem.detail()))
                    if (!part.isBlank()) lines.addAll(small.wrap(part, 270, 2));
                detail = String.join("\n", lines);
            }
            ui.deferTooltip(title, detail, mx, my);
        }
        var runningJob = TaskManager.get().getActiveJob();
        var blocked = problem == null || runningJob == null ? null : runningJob.getHighlightedTarget();
        if (blocked != null && !WorldStation.isZeroWalkVirtualStorage(blocked)) {
            ui.addHit(x + 4, barY, actionsX - x - 4, barH, () -> {
                String message = problem.reason();
                var options = new ArrayList<LiquidWidgets.MenuOption>();
                options.add(LiquidWidgets.MenuOption.action(zhEn("定位并高亮 ", "Locate ") + blocked,
                        RtsIcons.Icon.TARGET, false, () -> {
                    com.gtnhrts.building.projection.ProjectionRenderer.locate(mc, "issue" + blocked,
                            new com.gtnhrts.world.PassiveBlacklistStore.Region(message, blocked.x, blocked.y, blocked.z,
                                    blocked.x, blocked.y, blocked.z), false);
                    requestAnimatedClose();
                }));
                WorldStation station = com.gtnhrts.world.StationRegistry.get().discoveredAt(blocked);
                if (station != null) options.add(LiquidWidgets.MenuOption.action(zhEn("查看设备", "View device"),
                        RtsIcons.Icon.SETTINGS, false, () -> {
                    navigate(Route.STORAGE);
                    workAreaPage.locate(station);
                }));
                options.add(LiquidWidgets.MenuOption.action(zhEn("查看队列", "Queue"), RtsIcons.Icon.LIST, false,
                        () -> openCraftingSubTab("queue")));
                ui.openContextMenu("task_actions",mx,my,message,options);
            });
        } else ui.addHit(x + 4, barY, actionsX - x - 4, barH, () -> openCraftingSubTab("queue"));

        // 右侧像素指令槽位群（恢复 / 启停 / 急停 | 自动建造 / 生产队列）
        drawPixelSlotButton(actionsX, cy, 32, RtsPixelIcons.PixelIcon.ACT_RESUME, "text", false, false,
                RtsI18n.zhEn("恢复上次中断的任务", "Resume interrupted job"), null, mx, my, pal, this::resumeJob);

        drawPixelSlotButton(actionsX + 36, cy, 32,
                running ? RtsPixelIcons.PixelIcon.ACT_PAUSE : RtsPixelIcons.PixelIcon.ACT_PLAY,
                "primary", running, false,
                running && !hasJob ? RtsI18n.zhEn("停止自动化", "Stop automation") :
                        running ? RtsI18n.zhEn("暂停任务", "Pause") + " [" + key + "]" :
                        paused ? RtsI18n.zhEn("继续任务", "Resume") + " [" + key + "]" : RtsI18n.zhEn("启动队列", "Start queue"),
                null, mx, my, pal, () -> {
                    String msg = hasJob || running ? TaskManager.get().togglePauseOrStopFromHotkey() : null;
                    if (msg == null || msg.isEmpty()) {
                        UiActionResult result = RtsUiApi.crafting().startQueueAll();
                        msg = result.message;
                        MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("生产队列", "Queue"), msg, result.ok ? "ok" : "warn");
                    }
                    showToast(msg);
                    lastSnapshotMs = 0L;
                });

        drawPixelSlotButton(actionsX + 72, cy, 32, RtsPixelIcons.PixelIcon.ACT_STOP, "danger", false, false,
                RtsI18n.zhEn("停止所有任务", "Stop all tasks") + " [Shift+" + key + "]", null, mx, my, pal, () -> {
                    RtsUiApi.get().stopAll(true);
                    String msg = RtsI18n.zhEn("已停止所有任务", "All tasks stopped");
                    MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("急停", "Stop"), msg, "err");
                    showToast(msg);
                    lastSnapshotMs = 0L;
                });

        LiquidGlassRenderer.drawRoundedRect(actionsX + 111, cy + 7, 1, 18, 0, pal.trmHairline());

        drawPixelSlotButton(actionsX + 119, cy, 32, RtsPixelIcons.PixelIcon.ACT_AUTOBUILD, "text", cachedAutoBuild, false,
                cachedAutoBuild ? RtsI18n.zhEn("暂停自动建造", "Pause auto-build") : RtsI18n.zhEn("开启自动建造", "Enable auto-build"),
                null, mx, my, pal, this::toggleBuilding);

        // 队列像素按钮 + 数量角标
        int qx = actionsX + 155;
        int qw = 70;
        boolean qHover = mx >= qx && mx < qx + qw && my >= cy && my < cy + 32;
        int qBg = qHover ? pal.trmInkHover() : RtsTheme.withAlpha(pal.trmWorkspaceBg(), 0.56f);
        int qBorder = !cachedQueueEntries.isEmpty() ? RtsTheme.withAlpha(pal.accent, 0.72f)
                : (qHover ? pal.trmFocusLine() : pal.trmHairline());
        LiquidGlassRenderer.drawSdfPanel(qx, cy, qw, 32, 8.0, qBg, qBg, qBorder, 1.0f, 0f, 0f, 0f, 0f, -1f);
        RtsPixelIcons.draw(RtsPixelIcons.PixelIcon.ACT_QUEUE, qx + 17.0, cy + 16.0, 16.0,
                qHover || !cachedQueueEntries.isEmpty() ? 0xFFFFFFFF : 0xDCE4ECF6);
        var qNum = RtsTrueTypeFont.mono(12.0f, true);
        String qCount = String.valueOf(cachedQueueEntries.size());
        qNum.drawCentered(qCount, qx + 48.0, cy + (32 - qNum.height()) * 0.5,
                !cachedQueueEntries.isEmpty() ? pal.trmAccentText() : pal.ink);
        if (qHover) ui.deferTooltip(RtsI18n.zhEn("生产队列", "Production queue"), mx, my);
        ui.addHit(qx, cy, qw, 32, () -> openQueueMenu(actionsX, cy));
    }

    private void resumeJob() {
        showToast(RtsUiApi.get().resumeInterruptedJob().message);
        lastSnapshotMs = 0;
    }

    private void toggleBuilding() {
        cachedAutoBuild = RtsUiApi.projection().toggleAutoBuild();
        showToast(cachedAutoBuild ? RtsI18n.zhEn("已开启自动建造", "Auto-build on") : RtsI18n.zhEn("已暂停自动建造", "Auto-build paused"));
        lastSnapshotMs = 0;
    }

    private void openQueueMenu(int x, int y) {
        if (cachedQueueEntries.isEmpty()) {
            openCraftingSubTab("queue");
            return;
        }
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        options.add(LiquidWidgets.MenuOption.action(RtsI18n.zhEn("管理队列", "Manage queue"), RtsIcons.Icon.LIST,
                false, () -> openCraftingSubTab("queue")));
        for (var item : cachedQueueEntries) {
            options.add(new LiquidWidgets.MenuOption(item.displayName + " ×" + item.count,
                    queueStatus(item.lastPlan), RtsIcons.Icon.PLAY, item.selected, false, false, () -> startEntry(item)));
        }
        ui.openContextMenu("bar_queue", x, y, RtsI18n.zhEn("选择要启动的任务", "Start a job"), options);
    }

    // 队列在菜单打开期间也会变化，操作前按任务 ID 重新定位。
    private int indexOfEntry(CraftingUiApi.QueueEntrySnapshot item) {
        var queue = ProductionQueue.get();
        var row = queue.findByEntryId(item.entryId);
        int index = row == null ? -1 : queue.getEntries().indexOf(row);
        if (index < 0) showToast(RtsI18n.zhEn("此任务已移出队列", "Job no longer queued"));
        return index;
    }

    private void maybeAutoSaveManualTreeRootPattern(ProductionQueue.QueueEntry entry) {
        if (!RtsConfig.autoSaveManualTreePatternOnStart || entry == null || !entry.isManualTree()) return;
        ProductionPlan plan = entry.getLastPlan();
        if (plan == null || !plan.success || plan.rootTree == null || plan.rootTree.recipe == null || entry.target == null) return;
        ProductionQueue queue = ProductionQueue.get();
        Map<String, String> pins = queue.getEffectivePinnedRecipes(entry);
        String selected = ProductionQueue.lookupPinnedValue(pins, entry.target);
        String pin = PinnedRecipeSpec.matchesExactRecipe(plan.rootTree.recipe, selected)
                ? selected : PinnedRecipeSpec.encodeIndexedChoice(plan.rootTree.recipe);
        if (queue.savePattern(entry.target, pin)) {
            entry.setRoutePin(entry.target, null);
            entry.setPinnedRecipeOverride(null);
        }
    }

    private void startEntry(CraftingUiApi.QueueEntrySnapshot item) {
        int index = indexOfEntry(item);
        if (index >= 0) {
            ProductionQueue.QueueEntry entry = ProductionQueue.get().findByEntryId(item.entryId);
            UiActionResult res = RtsUiApi.crafting().startQueueEntry(index);
            if (res != null && res.ok) maybeAutoSaveManualTreeRootPattern(entry);
            showToast(res != null ? res.message : "");
        }
        lastSnapshotMs = 0;
    }

    private void showEntry(CraftingUiApi.QueueEntrySnapshot item) {
        int index = indexOfEntry(item);
        if (index < 0) return;
        ProductionQueue.get().clearLastDiagnosticPlan();
        RtsUiApi.crafting().setSelectedQueueIndex(index);
        navigate(Route.CRAFTING);
        craftSubTab = "tree";
        collapsedTreePaths.clear();
        cachedFlatTreeRoot = null;
        ui.setScrollOffset("craft_tree_nodes", 0);
        lastSnapshotMs = 0;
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
            case HOME:       renderHome(x, y, w, h, mx, my); break;
            case AI:         renderAi(x, y, w, h, mx, my); break;
            case CRAFTING:   renderCrafting(x, y, w, h, mx, my); break;
            case BLUEPRINTS: renderBlueprints(x, y, w, h, mx, my); break;
            case STORAGE:
            case LINES:      workAreaPage.render(x, y, w, h, mx, my); break;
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

    private void renderHome(int x, int y, int w, int h, int mx, int my) {
        var pal = RtsTheme.resolvedPalette();
        var gs = cachedGlobalStatus;
        if (gs == null) return;
        var layout = HomeLayout.of(w, h);
        Runnable machines = () -> { openStorageSubTab("machines"); navigate(Route.STORAGE); };
        int actions = x + w - 132;
        if (!layout.inlineHeader()) {
            var title = RtsTrueTypeFont.bold(w < 560 ? 15 : 17);
            var sub = RtsTrueTypeFont.regular(11);
            String heading = Route.HOME.label();
            title.draw(title.trim(heading, Math.max(26, actions - x - 5)), x, y + 4, pal.ink);
            int cursor = x + (int) title.width(heading) + 14;
            Runnable storage = () -> { openStorageSubTab("storage"); navigate(Route.STORAGE); };
            String source = gs.hasAe2WirelessTerminal ? zhEn("AE2 直连", "AE2 linked") : zhEn("本地仓储", "Local storage");
            String policy = cachedStorageCfg == null ? "" : cachedStorageCfg.horizontalRadius + zhEn(" 格", " blocks");
            cursor = homeBadge(cursor, y, actions, mx, my, zhEn("仓储 ", "Stores ") + gs.readableStorageCount,
                    source + " · " + policy, storage);
            cursor = homeBadge(cursor, y, actions, mx, my, zhEn("机器 ", "Machines ") + dashboard.size(),
                    zhEn("GT 单方块 ", "GT single ") + cachedGtSingleCount + zhEn(" · 多方块 ", " · Multi ") + cachedGtMultiCount, machines);
            cursor = homeBadge(cursor, y, actions, mx, my, zhEn("产线 ", "Lines ") + cachedEnabledLineCount,
                    zhEn("已启用 ", "Enabled ") + cachedEnabledLineCount + " / " + gs.productionLineCount, () -> navigate(Route.LINES));
            if (gs.playerPos != null) {
                var pos = gs.playerPos;
                String loc = "DIM " + gs.dimensionId + " · " + pos.x + ", " + pos.y + ", " + pos.z;
                if (actions - cursor > sub.width(loc) + 8) {
                    sub.draw(loc, actions - sub.width(loc) - 8, y + 8, pal.muted);
                    if (mx >= cursor && mx < actions && my >= y && my < y + 28)
                        ui.deferTooltip(loc, zhEn("准星指向 ", "Looking at ") + cachedLookedBlockName, mx, my);
                }
            }
        }
        boolean compactActions = layout.inlineHeader() && w < 420;
        if (!compactActions) {
            if (ui.drawIconTextButton(actions, y, 68, 28, RtsIcons.Icon.DOWNLOAD, zhEn("存仓", "Store"), "ghost",
                    mx, my, () -> depositFromHome(mx, my), null))
                ui.deferTooltip(zhEn("将多余物品存入仓储", "Deposit surplus items"), mx, my);
            ui.icon(actions + 72, y, 28, RtsIcons.Icon.REFRESH, "text", zhEn("重扫附近站点", "Scan nearby stations"),
                    mx, my, this::rescanHome);
        }
        ui.icon(actions + 104, y, 28, RtsIcons.Icon.MORE, "text", zhEn("快捷开关", "Quick controls"),
                mx, my, () -> homeQuickControls(actions, y + 30, compactActions));

        int by = y + h - layout.bodyHeight();
        if (layout.tabbed()) {
            int tabWidth = layout.inlineHeader() ? w - (compactActions ? 32 : 140) : w;
            ui.drawSegmentControl("home_cards", x, layout.inlineHeader() ? y : y + 33, tabWidth, 27,
                    new String[]{zhEn("队列 ", "Jobs ") + cachedQueueEntries.size(), zhEn("常用合成", "Common recipes"),
                            zhEn("机器 ", "Machines ") + dashboard.size()}, null, homeTab, mx, my, index -> homeTab = index);
        }
        if (!layout.tabbed() || homeTab == 0) renderHomeQueue(layout, x, by, mx, my);
        int rx = x + w - layout.sideWidth();
        if (!layout.tabbed() || homeTab == 1) dashboard.patterns(layout, rx, by, mx, my, this::enqueuePattern);
        if (!layout.tabbed() || homeTab == 2) dashboard.machines(layout, rx, y + h - layout.machineHeight(), mx, my,
                machines, station -> {
                    workAreaPage.locate(station.station);
                    navigate(Route.STORAGE);
                });
    }

    private int homeBadge(int x, int y, int end, int mx, int my, String text, String tip, Runnable action) {
        var pal = RtsTheme.resolvedPalette();
        var font = RtsTrueTypeFont.bold(10.5f);
        int w = (int) Math.ceil(font.width(text)) + 16;
        if (x + w + 6 > end) return end;
        boolean hover = mx >= x && mx < x + w && my >= y + 3 && my < y + 26;
        LiquidGlassRenderer.drawRoundedRect(x, y + 3, w, 22, 6, RtsTheme.withAlpha(pal.accent, hover ? .24f : .12f));
        font.drawCentered(text, x + w / 2, y + 14 - font.height() / 2, pal.trmAccentText());
        if (hover) ui.deferTooltip(text, tip, mx, my);
        ui.addHit(x, y + 3, w, 22, action);
        return x + w + 6;
    }

    private void enqueuePattern(HomeDashboard.Pattern item) {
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
        homeTab = 0;
        lastSnapshotMs = 0;
        showToast(zhEn("已入队 ", "Queued ") + item.key().displayName + " " + HomeStatus.count(item.key(), amount));
    }

    private void depositFromHome(int x, int y) {
        dashboard.runStandalone(x, y, zhEn("存仓", "Deposit"), () -> {
            showToast(RtsUiApi.crafting().depositSurplusToChest(6).message);
            lastSnapshotMs = 0;
        });
    }

    private void rescanHome() {
        int count = RtsUiApi.crafting().scanStationsAroundPlayer();
        refreshStationsSnapshot();
        lastSnapshotMs = 0;
        showToast(zhEn("发现 " + count + " 个站点", "Found " + count + " stations"));
    }

    private void homeQuickControls(int x, int y, boolean compact) {
        var gs = cachedGlobalStatus;
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        if (compact) {
            options.add(LiquidWidgets.MenuOption.item(zhEn("存仓", "Deposit"), false, () -> depositFromHome(x, y)));
            options.add(LiquidWidgets.MenuOption.item(zhEn("重扫附近站点", "Rescan stations"), false, this::rescanHome));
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

    private void renderHomeQueue(HomeLayout layout, int x, int y, int mx, int my) {
        var pal = RtsTheme.resolvedPalette();
        var gs = cachedGlobalStatus;
        var font = RtsTrueTypeFont.bold(12.5f);
        var sub = RtsTrueTypeFont.regular(10.5f);
        int width = layout.queueWidth(), h = layout.bodyHeight(), total = cachedQueueEntries.size();
        HomeDashboard.panel(ui, x, y, width, h, false);
        boolean compact = width < 308;
        int button = compact ? 28 : 68;
        int buttons = x + width - button * 2 - 14;
        font.draw(font.trim(zhEn("生产队列 ", "Queue ") + total, buttons - x - 16), x + 12, y + 11, pal.ink);
        if (compact) {
            ui.icon(buttons, y + 5, 28, RtsIcons.Icon.PLUS, "text", zhEn("添加物品", "Add item"), mx, my, this::searchForItem);
            ui.icon(buttons + 32, y + 5, 28, RtsIcons.Icon.CHEVRON_RIGHT, "text",
                    zhEn("管理队列", "Manage queue"), mx, my, () -> openCraftingSubTab("queue"));
        } else {
            ui.drawIconTextButton(buttons, y + 6, button, 25, RtsIcons.Icon.PLUS, zhEn("添加", "Add"), "ghost",
                    mx, my, this::searchForItem, null);
            ui.drawButton(null, buttons + button + 4, y + 6, button, 25, zhEn("管理 ›", "Manage ›"), "ghost",
                    mx, my, () -> openCraftingSubTab("queue"));
        }
        int start = y + (h < 128 ? 36 : 39);
        if (gs.hasRecoverableJob && h >= 128) {
            String msg = gs.recoverableSummary.isEmpty() ? zhEn("有未完成的任务", "Interrupted job") : gs.recoverableSummary;
            sub.draw(sub.trim(msg, width - 112), x + 14, start + 7, pal.trmWarn());
            ui.drawIconTextButton(x + width - 92, start, 82, 28, RtsIcons.Icon.RESUME,
                    zhEn("恢复", "Resume"), "on", mx, my, this::resumeJob, null);
            start += 34;
        }
        int area = y + h - start - 6;
        if (total == 0) {
            if (area >= 115) renderQueueRows(x + 10, start, width - 20, area, mx, my, true);
            else if (area >= 18) sub.drawCentered(zhEn("还没有生产任务", "No jobs queued"), x + width / 2, start, pal.muted);
            return;
        }
        if (area < 44) return;
        int step = Math.min(area, layout.queueStep()), visible = Math.max(1, area / step);
        int scroll = ui.registerScrollRegion("home_queue", x, start, width, area, total, visible);
        for (int i = 0; i < visible && scroll + i < total; i++) {
            homeOrder(cachedQueueEntries.get(scroll + i), x + 10, start + i * step,
                    width - (visible < total ? 26 : 20), step - 6, mx, my);
        }
        ui.drawThinScrollBar(x + width - 6, start, area, scroll, visible, total);
    }

    private void homeOrder(CraftingUiApi.QueueEntrySnapshot item, int x, int y, int w, int h, int mx, int my) {
        var pal = RtsTheme.resolvedPalette();
        var name = RtsTrueTypeFont.bold(12);
        var sub = RtsTrueTypeFont.regular(10.5f);
        var cr = RtsUiApi.crafting();
        var job = cachedActiveJob;
        var row = ProductionQueue.get().findByEntryId(item.entryId);
        var plan = item.lastPlan;
        boolean active = job != null && job.active && TaskManager.get().isExecutingEntry(row);
        boolean known = plan != null && !cr.showingPreviousSnapshot() && !cr.showPreviewLoading(plan);
        String state = queueStatus(plan);
        String detail = known ? HomeStatus.detail(plan) : zhEn("等待核对材料和机器", "Checking inputs and machines");
        int color = known ? plan.success ? pal.trmAccentText() : pal.trmWarn() : pal.muted;
        if (active) {
            boolean paused = job.isPausedOrSuspended();
            state = job.furnaceReadyForResume ? zhEn("待收料", "Collect") : job.furnaceSuspended ? zhEn("烧制中", "Smelting")
                    : paused ? zhEn("已暂停", "Paused") : zhEn("执行中", "Running");
            detail = job.failureReason != null && !job.failureReason.isEmpty() ? job.failureReason : job.currentStepText;
            color = paused ? pal.trmWarn() : pal.trmOk();
        } else if (TaskManager.get().isExecutingEntry(row)) {
            state = zhEn("准备中", "Starting");
            color = pal.trmAccentText();
        } else if (TaskManager.get().isQuantityLocked(row)) {
            state = zhEn("待恢复", "Suspended");
            color = pal.trmWarn();
        }
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;
        HomeDashboard.tile(x, y, w, h, hover, active ? RtsTheme.withAlpha(color, .68f) : pal.trmHairline());
        int tag = (int) Math.ceil(sub.width(state)) + 16;
        int top = y + (h >= 60 ? 10 : 4);
        LiquidGlassRenderer.drawRoundedRect(x + w - tag - 10, top, tag, 21, 5, RtsTheme.withAlpha(color, .14f));
        sub.drawCentered(state, x + w - tag / 2 - 10, top + 10 - sub.height() / 2, color);
        if (item.iconStack != null) LiquidWidgets.drawItemStack(mc, fontRendererObj, item.iconStack, x + 10, top);
        String count = " " + HomeStatus.count(item.target, item.count);
        float room = w - tag - 60;
        String title = name.trim(item.displayName, Math.max(1, room - name.width(count))) + count;
        name.draw(name.trim(title, Math.max(1, room)), x + 42, top + 4, pal.ink);
        int bottom = y + h - (h >= 60 ? 19 : 15);
        if (active && job.totalStages > 0 && h >= 44) {
            String steps = job.completedStages + "/" + job.totalStages + zhEn(" 工序", " steps");
            float bar = w - sub.width(steps) - 36;
            double progress = Math.max(0, Math.min(1, (double) job.completedStages / job.totalStages));
            LiquidGlassRenderer.drawRoundedRect(x + 12, bottom - 2, bar, 5, 2.5, RtsTheme.withAlpha(pal.muted, .2f));
            LiquidGlassRenderer.drawRoundedRect(x + 12, bottom - 2, bar * progress, 5, 2.5, color);
            sub.draw(steps, x + w - sub.width(steps) - 12, bottom - sub.height() / 2, pal.muted);
        } else if (h >= 44) {
            sub.draw(sub.trim(detail, w - 54), x + 42, bottom - sub.height() / 2, color);
        }
        if (hover) ui.deferTooltip(item.displayName + count + " · " + state,
                detail + "\n" + zhEn("点击查看配方树", "Click to view recipe tree"), mx, my);
        ui.addHit(x, y, w, h, () -> showEntry(item));
    }

    // ======================== 路由 2：AI 指挥官 ========================

    private void renderAi(int x, int y, int w, int h, int mx, int my) {
        final AiUiApi ai = RtsUiApi.ai();
        AiUiApi.AiStateSnapshot st = cachedAiState != null ? cachedAiState : ai.getState();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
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
                RtsI18n.zhEn("扫描站点", "Scan Base"),
                RtsI18n.zhEn("清点缺料", "Check Missing"),
                RtsI18n.zhEn("查附近矿脉", "Nearby Veins")
        };
        final String[] quickPrompts = {
                RtsI18n.zhEn("扫描基地站点与箱子", "Scan nearby base stations and storage chests"),
                RtsI18n.zhEn("清点队列缺料", "Check missing materials in the production queue"),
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
        var pal = RtsTheme.resolvedPalette();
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
                    RtsI18n.zhEn("测试连通性", "Test API"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    ai.testConnectionAsync(new Consumer<UiActionResult>() {
                        @Override public void accept(UiActionResult res) { showToast(res.message); }
                    });
                    showToast(RtsI18n.zhEn("正在测试 API 连通性...", "Testing API connection..."));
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
                        showToast(RtsI18n.zhEn("已复制工具返回 JSON 到剪贴板", "Copied tool JSON result to clipboard"));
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

    private void searchForItem() {
        openCraftingSubTab("search");
        ui.setFocusedInputId(inCraftSearch.id);
    }

    private void replanQueue() {
        RtsUiApi.crafting().requestQueuePreview(true);
        cachedFlatTreeRoot = null;
        lastSnapshotMs = 0L;
        showToast(RtsI18n.zhEn("正在重扫站点并更新队列", "Scanning stations and updating queue"));
    }

    private void confirmClear(String id, String title, int x, int y, Runnable clear) {
        ui.openContextMenu(id, x, y, title, List.of(
                LiquidWidgets.MenuOption.item(RtsI18n.zhEn("取消", "Cancel"), false, ui::closePopup),
                new LiquidWidgets.MenuOption(RtsI18n.zhEn("确认清空", "Clear all"), "", RtsIcons.Icon.TRASH,
                        false, false, true, clear)));
    }

    private void renderQueueRows(int x, int y, int w, int h, int mx, int my, boolean compact) {
        var pal = RtsTheme.resolvedPalette();
        var cr = RtsUiApi.crafting();
        var name = RtsTrueTypeFont.bold(13);
        var sub = RtsTrueTypeFont.regular(11.5f);
        if (cachedQueueEntries.isEmpty()) {
            int center = y + h / 2;
            RtsIcons.draw(RtsIcons.Icon.CRAFTING, x + w / 2, center - 44, 30, pal.muted);
            name.drawCentered(RtsI18n.zhEn("还没有生产任务", "No jobs queued"), x + w / 2, center - 16, pal.ink);
            ui.drawIconTextButton(x + w / 2 - 62, center + 12, 124, 32, RtsIcons.Icon.PLUS,
                    RtsI18n.zhEn("添加物品", "Add item"), "primary", mx, my, this::searchForItem, null);
            if (NeiBridge.isCommanderNeiActive() && h >= 164) {
                sub.drawCentered(RtsI18n.zhEn("也可以直接点击 NEI 中的物品", "Or click an item in NEI"),
                        x + w / 2, center + 56, pal.muted);
            }
            return;
        }
        int step = 50;
        int visible = Math.max(1, h / step);
        int total = cachedQueueEntries.size();
        int scroll = ui.registerScrollRegion(compact ? "home_queue" : "craft_queue_list", x, y, w, h, total, visible);
        int rowW = total > visible ? w - 10 : w;
        for (int i = scroll; i < Math.min(scroll + visible, total); i++) {
            var item = cachedQueueEntries.get(i);
            int ry = y + (i - scroll) * step;
            int controls = compact ? 40 : 146;
            int available = rowW - controls - 52;
            boolean hover = mx >= x && mx < x + rowW - controls && my >= ry && my < ry + 46;
            ui.drawRow(x, ry, rowW, 46, !compact && item.selected, hover);
            if (item.iconStack != null) LiquidWidgets.drawItemStack(mc, fontRendererObj, item.iconStack, x + 12, ry + 15);
            var plan = item.lastPlan;
            boolean known = plan != null && !cr.showingPreviousSnapshot() && !cr.showPreviewLoading(plan);
            String count = " ×" + item.count;
            name.draw(name.trim(item.displayName, Math.max(20, available - name.width(count))) + count, x + 40, ry + 5, pal.ink);
            String detail = queueStatus(plan);
            var row = ProductionQueue.get().findByEntryId(item.entryId);
            boolean locked = TaskManager.get().isQuantityLocked(row);
            int color = pal.muted;
            if (known) {
                int stages = plan.stages.size();
                detail = plan.success ? RtsI18n.zhEn("就绪 · " + stages + " 步", "Ready · " + stages + " steps")
                        : plan.availabilitySummary();
                color = plan.success ? pal.trmOk() : pal.trmWarn();
            }
            if (TaskManager.get().isExecutingEntry(row)) {
                detail = RtsI18n.zhEn("当前订单 · 数量已锁定", "Current order · quantity locked");
            } else if (locked && (!known || plan.success)) {
                detail = RtsI18n.zhEn("待恢复 · 数量已锁定", "Suspended · quantity locked");
            } else if ((!known || plan.success)
                    && (TaskManager.get().isProductionControlActive() || TaskManager.get().hasPausedOrSuspendedJob())) {
                detail = RtsI18n.zhEn("排队中 · 开工前复核材料", "Queued · materials checked before start");
                color = pal.muted;
            }
            sub.draw(sub.trim(detail, available), x + 40, ry + 24, color);
            if (hover) ui.deferTooltip(RtsI18n.zhEn("查看配方树", "View recipe tree"), detail, mx, my);
            ui.addHit(x, ry, rowW - controls, 46, () -> showEntry(item));
            if (compact) {
                ui.icon(x + rowW - 36, ry + 8, 30, RtsIcons.Icon.TREE, "text", RtsI18n.zhEn("查看配方树", "View recipe tree"),
                        mx, my, () -> showEntry(item));
                continue;
            }
            int amount = item.target != null && (item.target.isFluid() || item.target.isSmelteryFluid()) ? 1000 : 1;
            int cx = x + rowW - controls;
            if (!locked) ui.icon(cx, ry + 8, 30, RtsIcons.Icon.MINUS, "text", RtsI18n.zhEn("减少 ", "Reduce by ") + amount, mx, my,
                    () -> changeCount(item, -amount));
            ui.icon(cx + 34, ry + 8, 30, RtsIcons.Icon.PLUS, "text", locked ? RtsI18n.zhEn("另开订单", "New order")
                    : RtsI18n.zhEn("增加 " + amount + " · Shift 点击另开订单",
                    "Add " + amount + " · Shift-click for new job"), mx, my, () -> {
                        if (locked || isShiftKeyDown()) openQuantityPicker(item.target, item.iconStack, null);
                        else changeCount(item, amount);
                    });
            ui.icon(cx + 74, ry + 8, 30, RtsIcons.Icon.PLAY, "on", RtsI18n.zhEn("启动此项", "Start job"),
                    mx, my, () -> startEntry(item));
            ui.icon(cx + 110, ry + 8, 30, RtsIcons.Icon.TRASH, "text", RtsI18n.zhEn("移出队列", "Remove job"),
                    mx, my, () -> { cr.removeQueueEntry(item.entryId); lastSnapshotMs = 0; });
        }
        ui.drawThinScrollBar(x + w - 5, y, h, scroll, visible, total);
    }

    private void changeCount(CraftingUiApi.QueueEntrySnapshot item, int amount) {
        int index = indexOfEntry(item);
        if (index >= 0) RtsUiApi.crafting().adjustQueueCount(index, amount);
        lastSnapshotMs = 0;
    }

    private void renderCrafting(int x, int y, int w, int h, int mx, int my) {
        final CraftingUiApi cr = RtsUiApi.crafting();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);
        if ("tree".equals(craftSubTab)) {
            ui.icon(x, y, 30, RtsIcons.Icon.CHEVRON_LEFT, "text", zhEn("返回队列", "Back to queue"), mx, my,
                    () -> openCraftingSubTab("queue"));
            RtsTrueTypeFont.bold(18).draw(zhEn("订单详情", "Order details"), x + 36, y, pal.ink);
        } else RtsTrueTypeFont.bold(18).draw(Route.CRAFTING.label(), x, y, pal.ink);
        boolean locked = AutoInputGuard.watchLocked;
        if (ui.drawIconButton(x + w - 30, y, 30, 30, locked ? RtsIcons.Icon.LOCK : RtsIcons.Icon.UNLOCK,
                locked ? "on" : "text", mx, my, () -> AutoInputGuard.setWatchLocked(!AutoInputGuard.watchLocked))) {
            ui.deferTooltip(locked ? RtsI18n.zhEn("解除挂机锁定", "Unlock controls") : RtsI18n.zhEn("挂机锁定", "Lock controls"),
                    RtsI18n.zhEn("锁定角色操作 · Ctrl+Shift+U 解锁", "Unlock with Ctrl+Shift+U"), mx, my);
        }
        if (!"search".equals(craftSubTab)) {
            ui.icon(x + w - 66, y, 30, RtsIcons.Icon.PLUS, "text", RtsI18n.zhEn("添加物品", "Add item"),
                    mx, my, this::searchForItem);
        }
        int ty = y + 36;
        final String[] craftTabs = { "search", "pinned", "queue" };
        String[] craftLabels = {
                RtsI18n.zhEn("终端", "Terminal"),
                RtsI18n.zhEn("我的配方", "My recipes"),
                RtsI18n.zhEn("队列", "Queue") + " " + cachedQueueEntries.size()
        };
        int craftIdx = "tree".equals(craftSubTab) ? 2 : Math.max(0, java.util.Arrays.asList(craftTabs).indexOf(craftSubTab));
        ui.drawTabs("craft_tabs", x, ty, w, 32, craftLabels, craftIdx, mx, my,
                idx -> openCraftingSubTab(craftTabs[idx]));

        int by = ty + 42;
        if ("queue".equals(craftSubTab)) {
            if (cachedQueueEntries.isEmpty()) {
                ui.icon(x + w - 102, y, 30, RtsIcons.Icon.STORAGE, "text", RtsI18n.zhEn("整理背包并存仓", "Deposit surplus"),
                        mx, my, () -> { showToast(cr.depositSurplusToChest(6).message); lastSnapshotMs = 0; });
                renderQueueRows(x, by, w, y + h - by, mx, my, false);
                return;
            }
            ui.drawIconTextButton(x, by, 112, 30, RtsIcons.Icon.PLAY, RtsI18n.zhEn("启动全部", "Start all"), "primary",
                    mx, my, () -> {
                        List<ProductionQueue.QueueEntry> snapshot = new ArrayList<>(ProductionQueue.get().getEntries());
                        UiActionResult res = cr.startQueueAll();
                        if (res != null && res.ok) {
                            for (ProductionQueue.QueueEntry qe : snapshot) maybeAutoSaveManualTreeRootPattern(qe);
                        }
                        showToast(res != null ? res.message : "");
                        lastSnapshotMs = 0;
                    }, null);
            ui.icon(x + 120, by, 30, RtsIcons.Icon.REFRESH, "text", RtsI18n.zhEn("重扫并规划", "Scan and replan"),
                    mx, my, this::replanQueue);
            ui.icon(x + 156, by, 30, RtsIcons.Icon.STORAGE, "text", RtsI18n.zhEn("整理背包并存仓", "Deposit surplus"),
                    mx, my, () -> { showToast(cr.depositSurplusToChest(6).message); lastSnapshotMs = 0; });
            ui.icon(x + w - 30, by, 30, RtsIcons.Icon.TRASH, "text", RtsI18n.zhEn("清空队列", "Clear queue"),
                    mx, my, () -> confirmClear("clear_queue", RtsI18n.zhEn("清空生产队列？", "Clear the queue?"), mx, my,
                            () -> { cr.clearQueue(); lastSnapshotMs = 0; }));
            renderQueueRows(x, by + 40, w, y + h - by - 40, mx, my, false);
        } else if ("tree".equals(craftSubTab)) {
            CraftingUiApi.QueueEntrySnapshot sel = null;
            for (CraftingUiApi.QueueEntrySnapshot qe : cachedQueueEntries) {
                if (qe.selected) { sel = qe; break; }
            }
            if (sel == null && !cachedQueueEntries.isEmpty()) sel = cachedQueueEntries.get(0);
            final ProductionQueue.QueueEntry diagEntry =
                    ProductionQueue.get().getLastDiagnosticEntry();
            boolean useDiagnostic = (diagEntry != null && diagEntry.getLastPlan() != null
                    && diagEntry.getLastPlan().rootTree != null)
                    && (sel == null || sel.entryId.equals(diagEntry.entryId))
                    && !diagEntry.isManualTree();
            final ProductionQueue.QueueEntry effEntryObj = useDiagnostic ? diagEntry
                    : (sel == null ? null : ProductionQueue.get().findByEntryId(sel.entryId));
            ProductionPlan preview = cr.previewTree(effEntryObj);
            final boolean previewOnly = preview != null && preview.rootTree != null;
            final ProductionPlan activeTreePlan = previewOnly ? preview
                    : (effEntryObj == null ? null : effEntryObj.getLastPlan());
            final String activeTreeName = useDiagnostic
                    ? (diagEntry.target != null ? diagEntry.target.displayName : "?")
                    : (sel != null ? sel.displayName : "");
            final int activeTreeCount = useDiagnostic
                    ? diagEntry.getCount()
                    : (sel != null ? sel.count : 0);
            if (pendingDiagnosticPreview != null && !cr.isPreviewPending()
                    && effEntryObj == pendingDiagnosticPreview && activeTreePlan == effEntryObj.getLastPlan()) {
                inspectedFailedEntry = activeTreePlan == null ? null : effEntryObj;
                pendingDiagnosticPreview = null;
            }
            boolean failedRoute = activeTreePlan != null && activeTreePlan.hasFailedRoute();
            boolean unverified = failedRoute && activeTreePlan.rootTree.hasUnverifiedBranch;
            // 自动复算会生成新的树节点。只在换单或缺料已解决时退出已展开的诊断。
            if (previewOnly) inspectedFailedEntry = effEntryObj;
            else if (!failedRoute || inspectedFailedEntry != effEntryObj) inspectedFailedEntry = null;
            boolean manual = effEntryObj != null && effEntryObj.isManualTree();
            boolean showTreeControls = showTreeGraph || manual || !failedRoute || inspectedFailedEntry != null;

            final CraftingUiApi.QueueEntrySnapshot targetEntry = sel;
            if (effEntryObj == null && cachedQueueEntries.isEmpty()) {
                renderQueueRows(x, by, w, y + h - by, mx, my, false);
                return;
            }
            int right = x + w;
            if (useDiagnostic) {
                right -= 92;
                ui.drawIconTextButton(right, by, 92, 30, RtsIcons.Icon.PLAY, RtsI18n.zhEn("重试", "Retry"),
                        "primary", mx, my, () -> {
                            int idx = ProductionQueue.get().restoreDiagnosticEntry(diagEntry);
                            if (idx < 0) return;
                            UiActionResult result = cr.startQueueEntry(idx);
                            if (result != null) showToast(result.message);
                            cachedFlatTreeRoot = null;
                            lastSnapshotMs = 0;
                        }, null);
                right -= 36;
                ui.icon(right, by, 30, RtsIcons.Icon.CLOSE, "text", RtsI18n.zhEn("关闭诊断", "Dismiss diagnosis"),
                        mx, my, () -> {
                            ProductionQueue.get().clearLastDiagnosticPlan();
                            cachedFlatTreeRoot = null;
                            lastSnapshotMs = 0;
                        });
            } else if (targetEntry != null && (manual ? activeTreePlan != null && activeTreePlan.success
                    : previewOnly || activeTreePlan == null || activeTreePlan.success)) {
                right -= 92;
                ui.drawIconTextButton(right, by, 92, 30, RtsIcons.Icon.PLAY, RtsI18n.zhEn("生产", "Start"),
                        "primary", mx, my, () -> startEntry(targetEntry), null);
            }
            if (effEntryObj != null && !effEntryObj.isToolUpgrade()) {
                if (activeTreePlan != null && activeTreePlan.rootTree != null) {
                    right -= 34;
                    ui.icon(right, by, 30, RtsIcons.Icon.SAVE, "ghost",
                            RtsI18n.zhEn("将当前路线保存到我的配方", "Save this route to My recipes"),
                            mx, my, () -> treePatternDialog.open(effEntryObj, activeTreePlan, () -> refreshRoute(effEntryObj)));
                }
                right -= 38;
                if (ui.drawIconButton(right, by, 30, 30, manual ? RtsIcons.Icon.AI_SPARK : RtsIcons.Icon.EDIT,
                        manual ? "on" : "text", mx, my, () -> toggleManualTree(effEntryObj))) {
                    ui.deferTooltip(manual ? RtsI18n.zhEn("自动补全", "Auto-fill") : RtsI18n.zhEn("逐层手选", "Choose manually"),
                            manual ? RtsI18n.zhEn("保留已选配方，补全其余分支", "Keep chosen recipes and fill the rest")
                                    : RtsI18n.zhEn("优先用库存，库存不足时点 ＋ 选配方", "Use stock first, then choose recipes at +"), mx, my);
                }
            }
            int disabledCount = ProductionQueue.get().disabledRecipes().entries().size();
            if (disabledCount > 0) {
                right -= 34;
                ui.icon(right, by, 30, RtsIcons.Icon.BAN, "text", RtsI18n.zhEn("禁用的配方", "Disabled recipes") + "  " + disabledCount,
                        mx, my, () -> openDisabledRecipes(effEntryObj, mx, my));
            }
            if (showTreeControls) {
                right -= 34;
                boolean collapse = collapsedTreePaths.isEmpty();
                ui.icon(right, by, 30, collapse ? RtsIcons.Icon.COLLAPSE : RtsIcons.Icon.EXPAND, "text",
                        collapse ? RtsI18n.zhEn("收起次级", "Collapse branches") : RtsI18n.zhEn("全部展开", "Expand all"),
                        mx, my, () -> {
                            if (collapse && activeTreePlan != null && activeTreePlan.rootTree != null) {
                                var children = activeTreePlan.rootTree.children;
                                for (int i = 0; i < children.size(); i++) {
                                    var child = children.get(i);
                                    if (child != null && !child.children.isEmpty()) collapsedTreePaths.add("0/" + i);
                                }
                            } else collapsedTreePaths.clear();
                            cachedFlatTreeRoot = null;
                        });
                right -= 34;
                ui.icon(right, by, 30, RtsIcons.Icon.FILTER, treeMissingOnly ? "on" : "text",
                        treeMissingOnly ? RtsI18n.zhEn("显示全部分支", "Show all") : RtsI18n.zhEn("只看缺料", "Missing only"),
                        mx, my, () -> {
                            treeMissingOnly = !treeMissingOnly;
                            cachedFlatTreeRoot = null;
                            ui.setScrollOffset("craft_tree_nodes", 0);
                        });
            }
            right -= 34;
            ui.icon(right, by, 30, showTreeGraph ? RtsIcons.Icon.LIST : RtsIcons.Icon.TREE, "text",
                    showTreeGraph ? RtsI18n.zhEn("切到列表", "List view") : RtsI18n.zhEn("切到图形树", "Graph view"),
                    mx, my, () -> {
                        showTreeGraph = !showTreeGraph;
                        cachedFlatTreeRoot = null;
                        recipeCanvas.release();
                    });
            right -= 34;
            ui.icon(right, by, 30, RtsIcons.Icon.REFRESH, "text", RtsI18n.zhEn("重扫并规划", "Scan and replan"),
                    mx, my, this::replanQueue);

            String selectedName = activeTreeName + " ×" + activeTreeCount;
            int selectW = Math.min(256, right - x - 8);
            if (cachedQueueEntries.size() > 1 || (useDiagnostic && !cachedQueueEntries.isEmpty())) {
                if (ui.drawIconTextButton(x, by, selectW, 30, RtsIcons.Icon.CHEVRON_DOWN, selectedName,
                        "ghost", mx, my, () -> {
                            List<LiquidWidgets.MenuOption> orders = new ArrayList<>();
                            for (var item : cachedQueueEntries) {
                                orders.add(new LiquidWidgets.MenuOption(item.displayName + " ×" + item.count,
                                        queueStatus(item.lastPlan), RtsIcons.Icon.TREE, item.selected, false, false,
                                        () -> showEntry(item)));
                            }
                            ui.openContextMenu("tree_target", x, by + 30, RtsI18n.zhEn("切换任务", "Select job"), orders);
                        }, null)) ui.deferTooltip(selectedName, mx, my);
            } else {
                fBold.draw(fBold.trim(selectedName, selectW), x + 2, by + 6, pal.ink);
                if (mx >= x && mx < x + selectW && my >= by && my < by + 30) ui.deferTooltip(selectedName, mx, my);
            }
            int treeY = by + 38;
            int treeH = Math.max(110, (y + h) - treeY);
            ui.drawCard(x, treeY, w, treeH, false);
            if (showTreeGraph && effEntryObj != null && activeTreePlan != null && activeTreePlan.rootTree != null) {
                recipeCanvas.draw(mc, effEntryObj, activeTreePlan, collapsedTreePaths, treeMissingOnly,
                        x, treeY, w, treeH, mx, my, previewOnly || cr.isPreviewPending(),
                        node -> openRecipeChoices(effEntryObj, activeTreePlan, node, mx, my, true),
                        node -> openProcessChoices(new RecipeChoiceContext(effEntryObj, activeTreePlan, node), mx, my));
            } else if (!previewOnly && cr.showPreviewLoading(activeTreePlan)) {
                fBold.draw(RtsI18n.zhEn("正在核对库存、工作站和配方…", "Checking inventory, stations and recipes..."),
                        x + 18, treeY + 18, pal.ink);
            } else if (activeTreePlan == null || activeTreePlan.rootTree == null) {
                fBold.draw(RtsI18n.zhEn("暂无配方树", "No recipe tree yet"), x + 18, treeY + 18, pal.ink);
                ui.drawIconTextButton(x + 18, treeY + 46, 122, 30, RtsIcons.Icon.REFRESH,
                        RtsI18n.zhEn("重新规划", "Replan"), "on", mx, my, this::replanQueue, null);
            } else if (!manual && failedRoute && inspectedFailedEntry == null) {
                fBold.draw(fBold.trim(activeTreePlan.availabilitySummary(), w - 36), x + 18, treeY + 14, pal.trmDanger());
                int detailY = treeY + 34;
                String[] details = {
                        unverified ? RtsI18n.zhEn("部分分支尚未核实，请先展开查看工序。", "Inspect the unverified steps first.") : "",
                        unverified || activeTreePlan.routeMaterialShortfalls.isEmpty() ? "" : RtsI18n.zhEn("缺少材料：", "Missing items: ")
                                + activeTreePlan.routeMaterialShortfalls,
                        activeTreePlan.routeStationShortfalls,
                        activeTreePlan.routeDiagnosticNote
                };
                for (String detail : details) {
                    int availableLines = (treeY + treeH - detailY - 37) / 16;
                    if (detail.isEmpty() || availableLines <= 0) continue;
                    for (String line : fSub.wrap(detail, w - 36, availableLines)) {
                        fSub.draw(line, x + 18, detailY, pal.ink);
                        detailY += 16;
                    }
                }
                ui.drawIconTextButton(x + 18, detailY + 4, 130, 28, null,
                        RtsI18n.zhEn("查看缺料诊断", "Inspect shortage"), "ghost", mx, my,
                        () -> inspectedFailedEntry = effEntryObj, null);
                ui.drawIconTextButton(x + 154, detailY + 4, 140, 28, null,
                        RtsI18n.zhEn("指定配方查缺料", "Choose diagnostic recipe"), "ghost", mx, my,
                        () -> openRecipeChoices(effEntryObj, activeTreePlan, activeTreePlan.rootTree, mx, my, true), null);
            } else {
                String filterSig = treeMissingOnly + "|" + collapsedTreePaths.hashCode() + "|" + collapsedTreePaths.size();
                if (cachedFlatTreeRoot != activeTreePlan.rootTree || !filterSig.equals(cachedFlatTreeFilterSig)) {
                    cachedFlatTreeRoot = activeTreePlan.rootTree;
                    cachedFlatTreeFilterSig = filterSig;
                    cachedFlatTree = TreeFilterPolicy.flattenTree(activeTreePlan.rootTree, collapsedTreePaths, treeMissingOnly);
                }
                List<TreeFilterPolicy.FlatNode> flat = cachedFlatTree;
                String routeStatus = unverified
                        ? RtsI18n.zhEn("部分分支待核实，可右键指定配方", "Unverified branches. Right-click to choose a recipe.")
                        : activeTreePlan.summary;
                if (previewOnly) {
                    routeStatus = cr.showingPreviousSnapshot()
                            ? RtsI18n.zhEn("库存或工作站有变化，显示上次扫描结果，开工前会重新核实",
                                    "Stock or stations changed. Showing the last scan. Rechecked before starting.")
                            : RtsI18n.zhEn("配方预览，正在核实完整路线", "Preview while checking the full route");
                }
                fBold.draw(fBold.trim(routeStatus, w - 36),
                        x + 16, treeY + 10, (previewOnly || unverified) ? pal.trmWarn() : activeTreePlan.success ? pal.trmOk() : pal.trmDanger());
                int listTop = treeY + 34;
                // 部分展开时的分支估算不能当作整单补料清单。各节点仍能单独查看。
                if (!previewOnly && !unverified && !activeTreePlan.success && !activeTreePlan.missing.isEmpty() && treeH >= 150) {
                    int barY = treeY + 30;
                    ui.drawRow(x + 12, barY, w - 24, 28, true, false);
                    RtsTrueTypeFont fTag = RtsTrueTypeFont.bold(11.0f);
                    String hdr = RtsI18n.zhEn("此路线的缺口：", "Missing for this route:");
                    fTag.draw(hdr, x + 20, barY + 7, pal.trmDanger());
                    int px = x + 22 + (int) Math.ceil(fTag.width(hdr));
                    for (int mi = 0; mi < activeTreePlan.missing.size(); mi++) {
                        final ProductionPlan.MissingRequirement mr = activeTreePlan.missing.get(mi);
                        if (mr == null || mr.item == null) continue;
                        String mReason = mr.reason != null ? mr.reason : "";
                        boolean missStation = mr.stationMissing;
                        String pillLbl = missStation
                                ? (mr.item.displayName + " (" + mReason + ")")
                                : (mr.item.displayName + " ×" + Math.max(1, mr.missingCount));
                        ItemStack mIcon = resolveTreeIcon(mr.item);
                        int iconPad = mIcon != null ? 20 : 0;
                        int pillW = iconPad + (int) Math.ceil(fTag.width(pillLbl)) + 16;
                        if (px + pillW > x + w - 18) {
                            if (mi < activeTreePlan.missing.size()) {
                                fSub.draw("+" + (activeTreePlan.missing.size() - mi), px + 2, barY + 7, pal.trmDanger());
                            }
                            break;
                        }
                        boolean pHov = mx >= px && mx < px + pillW && my >= barY + 2 && my < barY + 26;
                        LiquidGlassRenderer.drawRoundedRect(px, barY + 2, pillW, 24, 6.0,
                                pHov ? RtsTheme.withAlpha(pal.trmDanger(), 0.28f) : RtsTheme.withAlpha(pal.trmDanger(), 0.16f));
                        if (mIcon != null) {
                            LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, mIcon, px + 4, barY + 4);
                        }
                        fTag.draw(pillLbl, px + 8 + iconPad, barY + 6, pal.trmDanger());
                        ui.addHit(px, barY + 2, pillW, 24, new Runnable() {
                            @Override
                            public void run() {
                                ItemStack st = resolveTreeIcon(mr.item);
                                NeiBridge.openRecipesFor(mr.item, st);
                            }
                        });
                        px += pillW + 6;
                    }
                    listTop = barY + 34;
                }
                int listH = Math.max(60, (treeY + treeH - 8) - listTop);
                int rowH = 44;
                int cardH = 40;
                int vis = Math.max(1, listH / rowH);
                int tScroll = ui.registerScrollRegion("craft_tree_nodes", x + 10, listTop, w - 20, listH, flat.size(), vis);
                int rowW = flat.size() > vis ? (w - 34) : (w - 24);
                final Map<String, String> activePinsMap = ProductionQueue.get().getEffectivePinnedRecipes(effEntryObj);
                int ny = listTop;
                for (int i = tScroll; i < flat.size() && ny + cardH <= treeY + treeH - 6; i++) {
                    final TreeFilterPolicy.FlatNode fn = flat.get(i);
                    final RecipeTreeNode node = fn.node;
                    int depth = fn.depth;
                    int indent = Math.min(132, depth * 16);
                    int rxRow = x + 12 + indent;
                    int rwRow = Math.max(120, rowW - indent);
                    boolean hov = mx >= rxRow && mx < rxRow + rwRow && my >= ny && my < ny + cardH;

                    boolean anyChildMissing = false;
                    for (int ci = 0; ci < node.children.size(); ci++) {
                        RecipeTreeNode ch = node.children.get(ci);
                        if (ch != null && ch.missing) {
                            anyChildMissing = true;
                            break;
                        }
                    }
                    boolean stationMiss = node.isStationMissing();
                    boolean isLeafBottleneck = node.missing && (!anyChildMissing || stationMiss);
                    boolean isPendingUpstream = node.missing && !isLeafBottleneck;

                    ui.drawRow(rxRow, ny, rwRow, cardH, isLeafBottleneck, hov);

                    boolean missingRecipe = node == activeTreePlan.rootTree && activeTreePlan.hasUnavailableOutputRecipe();
                    String status = missingRecipe ? node.statusNote : isLeafBottleneck
                            ? (RtsI18n.zhEn("缺料 · ", "Missing · ") + node.statusNote)
                            : (isPendingUpstream
                                    ? (RtsI18n.zhEn("待合成 (缺底层原料) · ", "Blocked by upstream · ") + node.statusNote)
                                    : (node.station != null ? node.station.displayName
                                            : (node.statusNote.isEmpty() ? RtsI18n.zhEn("已有库存", "In stock") : node.statusNote)));
                    String tone = isLeafBottleneck ? "err" : (isPendingUpstream ? "warn" : (node.craftedCount > 0 ? "accent" : "ok"));
                    String chipTxt = missingRecipe ? RtsI18n.zhEn("无匹配配方", "No matching recipe") : isLeafBottleneck
                            ? (stationMiss ? RtsI18n.zhEn("缺机器", "No Machine") : RtsI18n.zhEn("缺原料", "Missing"))
                            : (isPendingUpstream ? RtsI18n.zhEn("缺前置", "Upstream")
                            : (fn.collapsed ? RtsI18n.zhEn("已折叠 (" + node.children.size() + ")", "Folded (" + node.children.size() + ")")
                            : (node.craftedCount > 0 ? RtsI18n.zhEn("合成 ×" + node.craftedCount, "Craft ×" + node.craftedCount)
                                    : RtsI18n.zhEn("库存 ×" + node.fromStockCount, "Stock ×" + node.fromStockCount))));
                    if (node.hasUnverifiedBranch && !stationMiss && !node.isLeaf()) {
                        status = RtsI18n.zhEn("整条路线尚未核实", "Route not fully verified");
                        chipTxt = RtsI18n.zhEn("待核实", "Unverified");
                        tone = "warn";
                    } else if (node.isLeaf() && node.hasUnverifiedBranch) {
                        status = node.statusNote;
                        chipTxt = RtsI18n.zhEn("待核实", "Unverified");
                        tone = "warn";
                    } else if (!missingRecipe && node.isGatherableShortage()) {
                        int amount = Math.max(1, node.requiredCount - node.fromStockCount - node.fromEarlierStages);
                        chipTxt = RtsI18n.zhEn("待采集 ", "Gather ") + amount + (node.item.isFluid() ? " mB" : "");
                    } else if (!missingRecipe && node.isUntracedShortage()) {
                        chipTxt = RtsI18n.zhEn("缺中间件", "Intermediate");
                        status = RtsI18n.zhEn("未找到上游配方 · ", "No upstream recipe · ") + node.statusNote;
                    } else if (!node.missing && node.fromEarlierStages > 0 && node.recipe == null) {
                        chipTxt = node.catalyst ? RtsI18n.zhEn("复用", "Reuse")
                                : RtsI18n.zhEn("余料 ×", "Surplus ×") + node.fromEarlierStages;
                        if (node.fromStockCount > 0) {
                            chipTxt = RtsI18n.zhEn("库存 ", "Stock ") + node.fromStockCount + " + " + chipTxt;
                        }
                        tone = "accent";
                    }
                    int estChipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(chipTxt)) + 16;
                    int chipX = x + 12 + rowW - 8 - estChipW;
                    int chipW = ui.drawChip(this.fontRendererObj, chipX, ny + 9, chipTxt, tone);

                    Runnable pickRecipe = () -> openRecipeChoices(effEntryObj, activeTreePlan, node, mx, my, false);
                    if (hov) ui.deferTooltip(node.recipe == null
                            ? RtsI18n.zhEn("右键选择配方", "Right-click to choose a recipe")
                            : RtsI18n.zhEn("右键选择或禁用当前配方", "Right-click to choose or disable this recipe"), mx, my);
                    // 分支折叠/展开切换箭头 [▾] / [▸] + ItemStack 物品图标
                    int curX = rxRow + 8;
                    if (fn.expandable) {
                        String arrowGlyph = fn.collapsed ? "[▸]" : "[▾]";
                        boolean arrowHov = mx >= rxRow && mx < rxRow + 30 && my >= ny && my < ny + cardH;
                        fBold.draw(arrowGlyph, curX, ny + 12, arrowHov ? pal.accent : pal.trmAccentText());
                        ui.addHit(rxRow, ny, 30, cardH, new Runnable() {
                            @Override
                            public void run() {
                                if (collapsedTreePaths.contains(fn.path)) collapsedTreePaths.remove(fn.path);
                                else collapsedTreePaths.add(fn.path);
                                cachedFlatTreeRoot = null;
                            }
                        }, pickRecipe);
                        curX += 24;
                    } else {
                        fSub.draw(depth > 0 ? "└" : "◆", curX + 4, ny + 12, pal.muted);
                        curX += 18;
                    }

                    ItemStack nodeIcon = resolveTreeIcon(node.item);
                    if (nodeIcon != null) {
                        LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, nodeIcon, curX, ny + 8);
                        curX += 28;
                    }

                    String nodePinSpec = ProductionQueue.lookupPinnedValue(activePinsMap, node.item);
                    boolean nodeIsPinned = nodePinSpec != null && !nodePinSpec.isEmpty();
                    String pinHint = nodeIsPinned ? com.gtnhrts.production.recipe.PinnedRecipeSpec.summaryHintOf(nodePinSpec) : "";
                    if (nodeIsPinned && !pinHint.isEmpty() && !status.contains(pinHint)) {
                        status = status + " · " + pinHint;
                    }
                    int availTxt = Math.max(52, (chipX - 8) - curX);
                    String pinBadge = nodeIsPinned ? RtsI18n.zhEn(" [已钉选]", " [Pinned]") : "";
                    String label = (node.item != null ? node.item.displayName : "?") + " ×" + node.requiredCount + pinBadge;
                    fBold.draw(fBold.trim(label, availTxt), curX, ny + 5,
                            isLeafBottleneck ? pal.trmDanger() : (nodeIsPinned ? pal.trmAccentText() : pal.ink));
                    fSub.draw(fSub.trim(status, availTxt), curX, ny + 22, pal.muted);

                    int bodyHitX = fn.expandable ? (rxRow + 30) : rxRow;
                    int bodyHitW = Math.max(60, rwRow - (bodyHitX - rxRow));
                    ui.addHit(bodyHitX, ny, bodyHitW, cardH, new Runnable() {
                        @Override
                        public void run() {
                            openOrderInNei(effEntryObj, node.item);
                        }
                    }, pickRecipe);
                    ny += rowH;
                }
                if (treeMissingOnly && flat.size() == 1 && !activeTreePlan.rootTree.missing && ny + 28 <= treeY + treeH - 6) {
                    fSub.draw(fSub.trim(RtsI18n.zhEn("当前没有缺料",
                            "No missing materials"), w - 36),
                            x + 18, ny + 6, pal.trmOk());
                }
                ui.drawThinScrollBar(x + w - 12, listTop, listH, tScroll, vis, flat.size());
            }
        } else if ("search".equals(craftSubTab)) {
            terminal.draw(inCraftSearch, x, by, w, h + y - by, mx, my);
        } else {
            terminal.renderPatterns(x, by, w, h + y - by, mx, my);
        }
    }

    void drawReviewTree(ProductionQueue.QueueEntry draft, ProductionPlan plan, java.util.Set<String> folded,
                        int x, int y, int w, int h, int mx, int my) {
        recipeCanvas.draw(mc, draft, plan, folded, false, x, y, w, h, mx, my, false,
                node -> showToast(RtsI18n.zhEn("点右上角铅笔，新建手选订单", "Use the pencil to create a manual order")), null);
    }

    void renderTerminalQueue(int x, int y, int w, int h, int mx, int my) {
        if (cachedActiveJob != null && cachedActiveJob.active && h > 112) {
            var pal = RtsTheme.resolvedPalette();
            var font = RtsTrueTypeFont.bold(11);
            font.draw(font.trim(cachedActiveJob.targetName + " · " + cachedActiveJob.completedStages
                    + "/" + cachedActiveJob.totalStages, w - 12), x + 6, y + 3, pal.ink);
            LiquidGlassRenderer.drawRoundedRect(x + 6, y + 24, w - 12, 4, 2, pal.trmHairline());
            if (cachedActiveJob.completedStages > 0 && cachedActiveJob.totalStages > 0) {
                LiquidGlassRenderer.drawRoundedRect(x + 6, y + 24, (w - 12.0) * cachedActiveJob.completedStages
                        / cachedActiveJob.totalStages, 4, 2, pal.accent);
            }
            y += 38;
            h -= 38;
        }
        if (!cachedQueueEntries.isEmpty()) renderQueueRows(x, y, w, h, mx, my, true);
        else RtsTrueTypeFont.regular(11).drawCentered(RtsI18n.zhEn("暂无排队任务", "Queue empty"),
                x + w / 2, y + 18, RtsTheme.resolvedPalette().muted);
    }

    void clearTerminalSearch() {
        inCraftSearch.value = "";
        inCraftSearch.syncCaret();
        terminal.invalidate();
    }

    public boolean isPatternEditor() {
        return route == Route.CRAFTING && "pinned".equals(craftSubTab) && !overlays.isOpen();
    }

    public void editPattern(ItemKey key, String pin) {
        terminal.importPattern(key, pin);
    }

    public boolean terminalKey(int code) {
        return route == Route.CRAFTING && "search".equals(craftSubTab)
                && !overlays.isOpen() && terminal.key(code);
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
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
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
                        RtsI18n.zhEn("安装 gtnhplanner (0.2.0+) 后可在此自动读取已规划产线链，并一键将缺机加入生产队列或投射到 3D 空间。",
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
                        RtsI18n.zhEn("全部入队", "Queue Machines"), "ghost", mx, my, new Runnable() {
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
                        showToast(RtsI18n.zhEn("已将 Planner 产线中的 " + added + " 种机器加入生产队列",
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
                            RtsI18n.zhEn("入队", "Queue"), "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (pm.itemKey != null) {
                                RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount);
                                lastSnapshotMs = 0L;
                                showToast(RtsI18n.zhEn("已入队：" + pm.displayName + " ×" + pm.requiredCount,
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

        public static String formatStorageFilterMode(StorageAccessConfig.StorageFilterMode mode) {
            if (mode == null) return RtsI18n.zhEn("黑名单", "Blacklist");
            switch (mode) {
                case BLACKLIST: return RtsI18n.zhEn("黑名单", "Blacklist");
                case WHITELIST: return RtsI18n.zhEn("白名单", "Whitelist");
                case HYBRID: return RtsI18n.zhEn("混合模式", "Hybrid");
                default: return mode.name();
            }
        }

        public static String formatStationType(StationType type) {
            if (type == null) return RtsI18n.zhEn("未知站点", "Unknown Station");
            switch (type) {
                case CRAFTING_STATION: return RtsI18n.zhEn("工作台", "Crafting Table");
                case VANILLA_FURNACE: return RtsI18n.zhEn("熔炉", "Furnace");
                case GT_SINGLEBLOCK: return RtsI18n.zhEn("格雷单机", "GT Singleblock");
                case GT_MULTIBLOCK: return RtsI18n.zhEn("格雷多方块", "GT Multiblock");
                case TIC_STENCIL_TABLE: return RtsI18n.zhEn("匠魂模板台", "Stencil Table");
                case TIC_PART_BUILDER: return RtsI18n.zhEn("匠魂部件台", "Part Builder");
                case TIC_TOOL_STATION: return RtsI18n.zhEn("工具装配台", "Tool Station");
                case TIC_TOOL_FORGE: return RtsI18n.zhEn("工具锻造台", "Tool Forge");
                case TIC_SMELTERY: return RtsI18n.zhEn("匠魂冶炼炉", "TiC Smeltery");
                case TIC_CASTING_TABLE: return RtsI18n.zhEn("铸造台", "Casting Table");
                case TIC_CASTING_BASIN: return RtsI18n.zhEn("铸造盆", "Casting Basin");
                case CAULDRON: return RtsI18n.zhEn("炼药锅", "Cauldron");
                case WATER_SOURCE: return RtsI18n.zhEn("无限水源", "Water Source");
                case RAILCRAFT_COKE_OVEN: return RtsI18n.zhEn("铁路焦炉", "Coke Oven");
                case STORAGE: return RtsI18n.zhEn("存储容器", "Storage");
                case FLUID_TRASH: return RtsI18n.zhEn("流体垃圾桶", "Fluid Void");
                case PRODUCTION_LINE: return RtsI18n.zhEn("虚拟产线", "Production Line");
                default: return type.name();
            }
        }

        public static String formatAiRoleLabel(AiChatLog.Role role) {
            if (role == null) return RtsI18n.zhEn("AI 指挥官", "AI Commander");
            switch (role) {
                case USER: return RtsI18n.zhEn("玩家指令", "Player");
                case ASSISTANT: return RtsI18n.zhEn("AI 指挥官", "AI Commander");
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
                case "AI":
                    return "llm http agent 工具 模型 对话 commander chat tools model".contains(q);
                case "CRAFTING":
                    return "合成 队列 配方 配方树 库存 钉选 craft crafting queue tree stock pinned".contains(q);
                case "BLUEPRINTS":
                    return "蓝图 流程图 planner blueprint blueprints schematic".contains(q);
                case "STORAGE":
                    return "工作区域 机器 权限 仓储 站点 箱子 白名单 黑名单 产线 被动保护 黑箱 外置 io ae2 storage station stations chest whitelist blacklist area machine line lines passive".contains(q);
                case "LINES":
                    return "产线 黑箱 被动 单机代理 外置 io 输入箱 输出箱 管道 漏斗 line lines production".contains(q);
                case "SPECIAL":
                    return "农业 作物 农田 养蜂 蜜蜂 神秘 tc4 crops crop bee bees thaum thaumcraft".contains(q);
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

    public static String formatStorageFilterMode(StorageAccessConfig.StorageFilterMode mode) {
        return Labels.formatStorageFilterMode(mode);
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
        if (holdingTerminalStack()) {
            handleModalMouseClicked(mouseX, mouseY, button);
            return;
        }
        if (closing || CommanderIslandTransition.isRunning()) {
            return;
        }
        UiScaleFrame.update(this.mc);
        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);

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

        if (route == Route.CRAFTING && "search".equals(craftSubTab) && button == 0
                && !overlays.isOpen() && !ui.isPopupOpen() && inCraftSearch.contains(vmx, vmy)) terminal.clickSearch();
        if (ui.handleMouseClicked(vmx, vmy, button)) {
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
        if (resizingShellWidth && clickedMouseButton == 0) {
            int nextPct = CommanderLayout.widthPercentFromEdgeDrag(UiScaleFrame.widthInt(), mx);
            if (nextPct != RtsConfig.uiCommanderWidthPercent) {
                RtsConfig.uiCommanderWidthPercent = nextPct;
                computeShellBounds();
            }
            return;
        }
        if (clickedMouseButton == 0 && !overlays.isOpen() && !ui.isPopupOpen() && !ui.isOverSearchOverlay(mx, my) && recipeCanvas.drag(mx, my)) return;
        ui.handleMouseDragged(mx, my);
        super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
    }

    @Override
    protected void mouseMovedOrUp(int mouseX, int mouseY, int state) {
        if (state == 0 && resizingShellWidth) {
            resizingShellWidth = false;
            RtsConfig.save();
        }
        if (state == 0) recipeCanvas.release();
        if (state >= 0) ui.handleMouseReleased();
        // 终端按下时已完成点击，松开到窗口外不能再让 GuiContainer 处理丢弃。
        if (holdingTerminalStack()) return;
        super.mouseMovedOrUp(mouseX, mouseY, state);
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            int mcMx = Mouse.getEventX() * this.width / Math.max(1, this.mc.displayWidth);
            int mcMy = this.height - Mouse.getEventY() * this.height / Math.max(1, this.mc.displayHeight) - 1;
            if (overlays.isOpen()) {
                overlays.scroll(wheel);
            } else {
                UiScaleFrame.update(this.mc);
                int vmx = UiScaleFrame.fromMcGuiX(mcMx, this.width);
                int vmy = UiScaleFrame.fromMcGuiY(mcMy, this.height);
                if (!ui.isPopupOpen() && !ui.isOverSearchOverlay(vmx, vmy) && recipeCanvas.wheel(vmx, vmy, wheel)) return;
                if (!ui.handleMouseWheel(vmx, vmy, wheel) && isPointInRtsPanel(mcMx, mcMy)) {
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
        if (treePatternDialog.handleKeyTyped(keyCode)) return;
        if (overlays.handleKeyTyped(ui, typedChar, keyCode, new Consumer<String>() {
            @Override public void accept(String s) { showToast(s); }
        })) {
            return;
        }
        if (ui.handleKeyTyped(typedChar, keyCode)) return;
        if (!NeiBridge.isAnyTextFieldFocused() && !ui.isPopupOpen()) {
            if (keyCode == Keyboard.KEY_ESCAPE && route == Route.STORAGE && workAreaPage.back()) return;
            if (keyCode == Keyboard.KEY_ESCAPE && route == Route.CRAFTING && "tree".equals(craftSubTab)) {
                openCraftingSubTab("queue");
                return;
            }
            if (terminalKey(keyCode)) return;
            if (keyCode == Keyboard.KEY_ESCAPE && route == Route.CRAFTING && "search".equals(craftSubTab)
                    && terminal.cancelReview()) return;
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
