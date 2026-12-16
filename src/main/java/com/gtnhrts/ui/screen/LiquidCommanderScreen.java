package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.QuestRecipeHints;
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
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.building.projection.RtsPlannerLinePanel;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.features.crops.CropsFarmZone;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.island.motion.PlayerIslandMotion;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import com.gtnhrts.ui.planner.UnifiedCommandDock;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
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

import com.gtnhrts.compat.nei.NeiFavoriteRecipes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * GTNH-RTS 指挥台 —— 高 DPI MuoniumPlayer v2.7.1-gtnh.3 统一液态玻璃主控制台。
 *
 * <p>运行在 1:1 CSS 虚拟像素坐标系（{@link UiScaleFrame} 约 1280x720）下，提供平滑抗锯齿
 * TrueType 字体排版（{@link RtsTrueTypeFont}）、清晰矢量图标（{@link RtsIcons}）、分层光学玻璃表面渲染
 * （{@link LiquidGlassRenderer}），并通过 {@link GuiContainer} 实现与 GTNH 2.9.0 NEI 的原生并排停靠。</p>
 */
public final class LiquidCommanderScreen extends GuiContainer {

    public enum Route {
        HOME(RtsIcons.Icon.HOME, "基地总览与工作流", "Base Overview", false),
        AI(RtsIcons.Icon.AI_SPARK, "AI 指挥官", "AI Commander", false),
        CRAFTING(RtsIcons.Icon.CRAFTING, "合成、库存与队列", "Crafting & Queue", false),
        BLUEPRINTS(RtsIcons.Icon.BLUEPRINTS, "蓝图库与 Planner", "Blueprints & Planner", false),
        STORAGE(RtsIcons.Icon.STORAGE, "站点与箱子名单", "Stations & Storage", false),
        LINES(RtsIcons.Icon.LINES, "产线管理", "Production Lines", false),
        SPECIAL(RtsIcons.Icon.SPECIAL_LEAF, "农业 · 养蜂 · TC4", "Crops · Bees · TC4", true),
        ORESIM(RtsIcons.Icon.ORESIM, "矿脉与油田雷达", "Ore & Oil Radar", true),
        TINKERS(RtsIcons.Icon.TINKERS, "匠魂定制工坊", "Tinkers' Workshop", true),
        WORLD(RtsIcons.Icon.WORLD, "世界导航与交互", "World & Navigation", true);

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
    private boolean sidebarCollapsed = false;
    private double sidebarWidthAnim = -1.0;
    private double sidebarPillYAnim = -1.0;
    private float stageRevealAnim = 1.0f;
    private int stageRevealDir = 1;
    private int stageScroll = 0;

    private String aiSubTab = "config";
    private int aiSelectedToolIdx = 0;
    private String aiToolResult = "";
    private int lastAiMsgCount = 0;
    private String craftSubTab = "queue";
    private String bpSubTab = "library";
    private String bpSelectedFile = "";
    private int selectedPlannerIdx = 0;
    private String storageSubTab = "filter";
    private String stationTypeFilter = "ALL";
    private String regKind = "whitelist";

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
    private LiquidWidgets.TextInput inRegLabel;
    private LiquidWidgets.TextInput inRegC1;
    private LiquidWidgets.TextInput inRegC2;

    // 虚拟 CSS 像素外壳边界（约 1280x720 设计视口）+ 平滑 NEI 侧栏显隐过渡动画
    private int shellX, shellY, shellW, shellH;
    private double neiLayoutBlend = -1.0; // 1.0 表示 NEI 侧边坞栏可见，0.0 表示 NEI 侧边坞栏隐藏
    private int lastNeiLayoutHash = 0;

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
    private static int sCachedStationsVersion = 0;
    private static int sCachedGtSingleCount = 0;
    private static int sCachedGtMultiCount = 0;
    private static int sCachedEnabledLineCount = 0;
    private static List<BlueprintPanel.BlueprintSummary> sCachedBlueprints = Collections.emptyList();
    private static List<String> sCachedPlannerNames = Collections.emptyList();
    private static GtnhPlannerCompat.PlannerLineSnapshot sCachedPlannerSnap;
    private static int sCachedVeinCount = 0;

    private static String sidebarVersionBadge() {
        return RtsI18n.zhEn("GTNH-RTS " + RtsUiApi.get().getModVersion() + " · 纯客户端",
                "GTNH-RTS " + RtsUiApi.get().getModVersion() + " · Pure Client");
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
    private boolean cachedAutoBuild;
    private StorageUiApi.StorageConfigSnapshot cachedStorageCfg;
    private List<PassiveBlacklistStore.Region> cachedPassiveRegions = Collections.emptyList();
    private int cachedPassiveBlockCount = 0;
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
    private int cachedStationsVersion = sCachedStationsVersion;
    private List<BlueprintPanel.BlueprintSummary> cachedBlueprints = sCachedBlueprints;
    private List<String> cachedPlannerNames = sCachedPlannerNames;
    private GtnhPlannerCompat.PlannerLineSnapshot cachedPlannerSnap = sCachedPlannerSnap;

    // 路由级局部渲染缓存（消除 60 FPS 下重复的搜索、过滤与文本折行计算）
    private String lastCraftSearchQuery = "\u0000";
    private long lastCraftSearchMs = 0L;
    private List<CraftingUiApi.ItemSearchResult> cachedCraftSearchHits = Collections.emptyList();

    private int cachedStationFilterVersion = -1;
    private String cachedStationFilterKey = "";
    private List<CraftingUiApi.StationSnapshot> cachedFilteredStations = Collections.emptyList();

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
    private boolean treeMissingOnly = false;
    private ProductionQueue.QueueEntry inspectedFailedEntry;
    private final java.util.Set<String> collapsedTreePaths = new java.util.HashSet<>();
    private final java.util.Map<ItemKey, ItemStack> treeIconCache = new java.util.HashMap<>();
    private RecipeTreeNode cachedFlatTreeRoot;
    private static final String RECIPE_CHOICE_MENU = "craft_tree_choices";
    private CraftingUiApi.RecipeChoices recipeChoices;
    private boolean waitingForChoiceScan;
    private int displayedChoices;
    private int choiceMenuHeaderCount;
    private List<LiquidWidgets.MenuOption> recipeChoiceOptions;
    private ProductionQueue.QueueEntry recipeChoiceEntry;
    private RecipeTreeNode recipeChoiceNode;
    private ItemKey recipeChoiceItem;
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

    public LiquidCommanderScreen() {
        this(Route.HOME);
    }

    public LiquidCommanderScreen(Route initialRoute) {
        super(new RtsDummyContainer());
        this.route = initialRoute != null ? initialRoute : Route.HOME;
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
            this.craftSubTab = subTab;
            this.stageScroll = 0;
            if ("tree".equals(subTab)) {
                this.collapsedTreePaths.clear();
                this.cachedFlatTreeRoot = null;
                this.ui.setScrollOffset("craft_tree_nodes", 0);
            }
            this.lastSnapshotMs = 0L;
        }
    }

    public void openStorageSubTab(String subTab) {
        if (subTab != null && !subTab.isEmpty()) {
            this.storageSubTab = subTab;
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
        RtsUiApi.crafting().observeQueuePreview();
        cachedQueueEntries = RtsUiApi.crafting().getQueueEntries();
        cachedActiveJob = RtsUiApi.crafting().getActiveJob();
        cachedAutoBuild = RtsUiApi.projection().getStatus().autoBuildEnabled;

        // 120ms 路由共享 UI 快照（消除每帧重复调用 getConfig/getStatus/getPinnedRecipes/AI 克隆！）
        if (force || cachedStorageCfg == null || route == Route.HOME || route == Route.STORAGE) {
            cachedStorageCfg = RtsUiApi.storage().getConfig();
            if (route == Route.STORAGE) {
                cachedPassiveRegions = RtsUiApi.storage().getPassiveBlockedRegions();
                cachedPassiveBlockCount = RtsUiApi.storage().getPassiveBlockedBlocks().size();
            }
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
        cachedStationsVersion = ++sCachedStationsVersion;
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
                RtsI18n.zhEn("模糊搜索 GTNH 页面、物品、站点或矿脉...", "Search GTNH pages, items, stations, or veins..."), 48);
        inCraftSearch = ui.registerInput("craft_search", "",
                RtsI18n.zhEn("模糊搜索可合成物品或已索引仓储库存...", "Search craftable items or indexed storage stock..."), 48);
        inAiPrompt = ui.registerInput("ai_prompt", "",
                RtsI18n.zhEn("输入自然语言指令 (Enter 发送)...", "Type a command in natural language (Enter to send)..."), 160);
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
                RtsI18n.zhEn("按名称或格式过滤蓝图...", "Filter blueprints by name or format..."), 40);
        inRegLabel = ui.registerInput("reg_label", "",
                RtsI18n.zhEn("3D 区域备注名 (如 主仓储区 / 乙烯产线)", "3D region label (e.g. Main Storage / Ethylene Line)"), 32);
        inRegC1 = ui.registerInput("reg_c1", "",
                RtsI18n.zhEn("可选手填角点 A x,y,z (留空请点 3D 划定)", "Optional Corner A x,y,z (or draw in 3D)"), 24);
        inRegC1.imeEnabled = false;
        inRegC2 = ui.registerInput("reg_c2", "",
                RtsI18n.zhEn("可选手填角点 B x,y,z (留空请点 3D 划定)", "Optional Corner B x,y,z (or draw in 3D)"), 24);
        inRegC2.imeEnabled = false;
        extraPages.registerInputs(ui);
        lastSyncedLangCode = RtsI18n.activeLanguageCode();
    }

    private void cancelRecipeChoices() {
        waitingForChoiceScan = false;
        displayedChoices = 0;
        recipeChoices = null;
    }

    private void openRecipeChoices(ProductionQueue.QueueEntry entry, RecipeTreeNode node, int x, int y) {
        if (entry == null || entry.getLastPlan() == null || node.item == null) return;
        cancelRecipeChoices();
        ItemKey item = entry.getLastPlan().rootTree == node ? entry.target : node.item;
        // 缺乙烯或化反时，整单可执行性筛选会隐藏全部聚合路线。先展示可按本单选用的实际配方。
        if (ProductionPlanner.isMoltenPolyethylene(item)) {
            openDiagnosticChoices(entry, node, x, y);
            return;
        }
        openFeasibleChoices(entry, node, item, x, y);
    }

    private void openFeasibleChoices(ProductionQueue.QueueEntry entry, RecipeTreeNode node, ItemKey item, int x, int y) {
        recipeChoiceEntry = entry;
        recipeChoiceNode = node;
        recipeChoiceItem = item;
        recipeChoiceOptions = new ArrayList<>();
        addDisableAction(recipeChoiceOptions, entry, node);
        if (!entry.getLastPlan().success || entry.hasRoutePin(recipeChoiceItem)
                || ProductionPlanner.isMoltenPolyethylene(item)) {
            recipeChoiceOptions.add(LiquidWidgets.MenuOption.item(
                    RtsI18n.zhEn("按指定配方查缺料…", "Inspect a specific recipe…"), false,
                    () -> openDiagnosticChoices(entry, node, x, y)));
        }
        choiceMenuHeaderCount = recipeChoiceOptions.size();
        recipeChoiceOptions.add(LiquidWidgets.MenuOption.item(RtsI18n.zhEn("正在核对库存和工作站…", "Checking stock and stations…"), false, null));
        ui.openContextMenu(RECIPE_CHOICE_MENU, x, y, RtsI18n.zhEn("可制作配方 · ", "Available recipes · ")
                + node.item.displayName, recipeChoiceOptions);
        CraftingUiApi.get().refreshChoiceStations();
        if (ClientWarmupManager.get().isStationScanPending()) {
            recipeChoices = CraftingUiApi.get().previewRecipeChoices(entry, node, true);
        }
        waitingForChoiceScan = true;
        updateRecipeChoices();
    }

    private static String questMaterialLabel(RecipeStep step) {
        return QuestRecipeHints.current().score(step) > 0
                ? RtsI18n.zhEn("任务材料吻合 · ", "Quest materials match · ") : "";
    }

    private void openDiagnosticChoices(ProductionQueue.QueueEntry entry, RecipeTreeNode node, int x, int y) {
        if (entry == null || entry.getLastPlan() == null || node == null) return;
        cancelRecipeChoices();
        ItemKey item = entry.getLastPlan().rootTree == node ? entry.target : node.item;
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        addDisableAction(options, entry, node);
        if (entry.hasRoutePin(item)) {
            options.add(LiquidWidgets.MenuOption.item(RtsI18n.zhEn("恢复默认选择", "Restore default"), false,
                    () -> applyDiagnosticChoice(entry, item, null)));
        }
        boolean pe = ProductionPlanner.isMoltenPolyethylene(item);
        if (pe) {
            options.add(LiquidWidgets.MenuOption.item(RtsI18n.zhEn("只看当前可制作的配方…", "Show feasible recipes…"),
                    false, () -> openFeasibleChoices(entry, node, item, x, y)));
        }
        String selected = ProductionQueue.lookupPinnedValue(ProductionQueue.get().getEffectivePinnedRecipes(entry), item);
        List<RecipeStep> indexed = ProductionPlanner.diagnosticRecipeChoices(item, InGameRecipeSource.get());
        for (RecipeStep step : indexed) {
            String pin = PinnedRecipeSpec.encodeIndexedChoice(step);
            String station = RtsI18n.machineName(step.machineId);
            options.add(new LiquidWidgets.MenuOption(PinnedRecipeSpec.buildSummaryHint(step),
                    questMaterialLabel(step) + station + (step.minTier > 0 ? " (T" + step.minTier + ")" : "")
                            + " · " + (pe ? step.primaryOutputCount + " mB" : step.primaryOutput.displayName + " ×" + step.primaryOutputCount),
                    null, PinnedRecipeSpec.matchesExactRecipe(step, selected), false, false,
                    () -> applyDiagnosticChoice(entry, item, pin)));
        }
        if (indexed.isEmpty()) options.add(LiquidWidgets.MenuOption.item(
                RtsI18n.zhEn("没有已启用的配方", "No enabled recipes for this item"), false, null));
        ui.openContextMenu("craft_diagnostic_choices", x, y,
                (pe ? RtsI18n.zhEn("本单选用 · ", "Use for this order · ")
                        : RtsI18n.zhEn("本单诊断配方 · ", "Recipe for this order · ")) + item.displayName, options);
    }

    private void addDisableAction(List<LiquidWidgets.MenuOption> options, ProductionQueue.QueueEntry entry,
                                  RecipeTreeNode node) {
        RecipeStep step = node.recipe;
        if (step == null || ProductionQueue.get().disabledRecipes().contains(step)) return;
        options.add(new LiquidWidgets.MenuOption(
                RtsI18n.zhEn("禁用当前配方 · ", "Disable recipe · ") + RtsI18n.machineName(step.machineId),
                PinnedRecipeSpec.buildSummaryHint(step), RtsIcons.Icon.CLOSE, false, false, true, () -> {
                    ProductionQueue.get().disableRecipe(step);
                    refreshDisabledRecipes(entry);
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

    private void applyDiagnosticChoice(ProductionQueue.QueueEntry entry, ItemKey item, String pin) {
        ui.closePopup();
        ProductionQueue queue = ProductionQueue.get();
        if (!queue.getEntries().contains(entry) && queue.getLastDiagnosticEntry() != entry) {
            showToast(RtsI18n.zhEn("订单已变化，请重新打开配方树", "Order changed; reopen the recipe tree"));
            return;
        }
        entry.setRoutePin(item, pin);
        CraftingUiApi.get().requestQueuePreview();
        pendingDiagnosticPreview = entry;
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
        if (waitingForChoiceScan && !ClientWarmupManager.get().isStationScanPending()) {
            waitingForChoiceScan = false;
            CraftingUiApi.RecipeChoices checked = CraftingUiApi.get().previewRecipeChoices(recipeChoiceEntry, recipeChoiceNode, false);
            if (checked != recipeChoices) {
                recipeChoiceOptions.subList(choiceMenuHeaderCount, recipeChoiceOptions.size() - 1).clear();
                displayedChoices = 0;
                recipeChoices = checked;
            }
        }
        if (recipeChoices == null) return;
        // 先读完成标志再取结果，避免漏掉后台刚发布的最后一条。
        boolean finished = recipeChoices.finished && !waitingForChoiceScan;
        while (displayedChoices < recipeChoices.ready.size()) {
            ProductionPlan.PlannedStage stage = recipeChoices.ready.get(displayedChoices++);
            final String pin = PinnedRecipeSpec.encodeIndexedChoice(stage.recipe);
            StringBuilder materials = new StringBuilder();
            for (Map.Entry<ItemKey, Integer> input : stage.consumedInputs.entrySet()) {
                if (materials.length() > 0) materials.append(" + ");
                materials.append(input.getKey().displayName).append(" ×").append(input.getValue());
            }
            String station = stage.station == null ? RtsI18n.machineName(stage.recipe.machineId) : stage.station.displayName;
            boolean current = recipeChoiceNode.recipe != null && PinnedRecipeSpec.matchesExactRecipe(recipeChoiceNode.recipe, pin);
            recipeChoiceOptions.add(recipeChoiceOptions.size() - 1, new LiquidWidgets.MenuOption(
                    materials.length() > 0 ? materials.toString() : PinnedRecipeSpec.buildSummaryHint(stage.recipe),
                    questMaterialLabel(stage.recipe) + station + " · " + stage.recipe.primaryOutput.displayName + " ×" + stage.expectedOutputCount,
                    null, current, false, false, () -> applyRecipeChoice(pin)));
        }
        if (finished) {
            recipeChoiceOptions.remove(recipeChoiceOptions.size() - 1);
            if (recipeChoices.failed || displayedChoices == 0) {
                String message = recipeChoices.failed ? RtsI18n.zhEn("查询中断，请重新右键", "Search interrupted; reopen to retry")
                        : RtsI18n.zhEn("当前库存和工作站下没有可制作的配方", "No feasible recipes with current stock and stations");
                recipeChoiceOptions.add(LiquidWidgets.MenuOption.item(message, false, null));
                if (!recipeChoices.failed && recipeChoiceNode != null) {
                    ProductionPlan current = recipeChoiceEntry.getLastPlan();
                    List<ProductionPlan.MissingRequirement> gaps = current != null && recipeChoiceNode == current.rootTree
                            ? current.missing : ProductionPlanner.collectLeafMissingRequirements(recipeChoiceNode);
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

    private void applyRecipeChoice(String pin) {
        ui.closePopup();
        cancelRecipeChoices();
        ProductionQueue queue = ProductionQueue.get();
        if (!queue.getEntries().contains(recipeChoiceEntry) && queue.getLastDiagnosticEntry() != recipeChoiceEntry) {
            showToast(RtsI18n.zhEn("订单已变化，请重新打开配方树", "Order changed; reopen the recipe tree"));
            return;
        }
        CraftingUiApi crafting = CraftingUiApi.get();
        if (recipeChoiceEntry.hasRoutePin(recipeChoiceItem)) {
            applyDiagnosticChoice(recipeChoiceEntry, recipeChoiceItem, pin);
            return;
        }
        crafting.pinRecipe(recipeChoiceItem, pin);
        crafting.requestQueuePreview();
        cachedFlatTreeRoot = null;
        lastSnapshotMs = 0L;
    }

    @Override
    public void onGuiClosed() {
        extraPages.flushCropStats();
        ui.closePopup();
        cancelRecipeChoices();
        super.onGuiClosed();
        // 关闭 RTS 指挥台界面时，若当前 openContainer 仍为虚拟 RtsDummyContainer，则安全恢复为原版 inventoryContainer，防止槽位错位
        HeadlessContainerHelper.restorePlayerContainerOnRtsScreenClosed(this.mc, this.inventorySlots);
        ui.releaseImeFocus();
        Keyboard.enableRepeatEvents(false);
        transitionOpened = false;
        closing = false;
        CommanderIslandTransition.abort();
    }

    /** 启动 MuoniumPlayer 风格的折叠动画，将窗口平滑收回至顶部居中的灵动岛胶囊。 */
    public void requestAnimatedClose() {
        if (closing) return;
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

    /** 供 {@link com.gtnhrts.compat.nei.RtsNeiGuiHandler} 在 Minecraft GUI 缩放坐标系下调用的遮挡判定。 */
    public boolean isPointInRtsPanel(int mcMouseX, int mcMouseY) {
        return mcMouseX >= this.guiLeft && mcMouseX < this.guiLeft + this.xSize
                && mcMouseY >= this.guiTop && mcMouseY < this.guiTop + this.ySize;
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
    }

    public boolean isModalOpen() {
        return overlays.isOpen();
    }

    /** 由 {@link NeiBridge} 在 NEI LayoutManager 抢占 R/U/A/O/Backspace 之前直接分发的模态窗按键路由。 */
    public boolean handleModalKeyTyped(char typedChar, int keyCode) {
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
        if (!overlays.isOpen()) return false;
        if (closing || CommanderIslandTransition.isRunning()) return true;
        UiScaleFrame.update(this.mc);
        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);
        ui.handleMouseClicked(vmx, vmy, button);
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
        if (target == null || target == this.route) return;
        this.stageRevealDir = target.ordinal() >= this.route.ordinal() ? 1 : -1;
        this.stageRevealAnim = 0.0f;
        this.route = target;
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

        // 同时计算 NEI 停靠几何布局（blend=1）与居中工作室几何布局（blend=0），并在二者间平滑插值！
        int marginLeft = Math.max(182, Math.min(230, (int) Math.round(vw * 0.154)));
        int marginRight = Math.max(198, Math.min(252, (int) Math.round(vw * 0.168)));
        int availW = Math.max(640, vw - marginLeft - marginRight);
        int dockedW = Math.min(1140, availW);
        int dockedH = Math.max(480, vh - 10 - 56);
        int dockedX = marginLeft + Math.max(0, (availW - dockedW) / 2);
        int dockedY = 10;

        int spacing = 16;
        int fullW = Math.min(1180, Math.max(680, vw - spacing * 2));
        int fullH = Math.max(480, vh - spacing * 2);
        int fullX = Math.max(spacing, (vw - fullW) / 2);
        int fullY = Math.max(spacing, (vh - fullH) / 2);

        double b = Math.max(0.0, Math.min(1.0, neiLayoutBlend));
        this.shellX = (int) Math.round(fullX + (dockedX - fullX) * b);
        this.shellY = (int) Math.round(fullY + (dockedY - fullY) * b);
        this.shellW = (int) Math.round(fullW + (dockedW - fullW) * b);
        this.shellH = (int) Math.round(fullH + (dockedH - fullH) * b);

        // 将目标窗口边界（换算为 MC GUI 单位）同步回写至 GuiContainer，使 NEI 无重叠精准贴靠！
        int targetX = neiActive ? dockedX : fullX;
        int targetY = neiActive ? dockedY : fullY;
        int targetW = neiActive ? dockedW : fullW;
        int targetH = neiActive ? dockedH : fullH;
        this.guiLeft = UiScaleFrame.toMcGuiX(targetX, this.width);
        this.guiTop = UiScaleFrame.toMcGuiY(targetY, this.height);
        this.xSize = Math.max(120, UiScaleFrame.toMcGuiX(targetW, this.width));
        this.ySize = Math.max(120, UiScaleFrame.toMcGuiY(targetH, this.height));

        int layoutHash = ((this.guiLeft * 31 + this.guiTop) * 31 + this.xSize) * 31 + this.ySize * 7 + (neiActive ? 1 : 0);
        if (layoutHash != lastNeiLayoutHash) {
            lastNeiLayoutHash = layoutHash;
            NeiBridge.refreshLayout(this);
        }
    }

    /** 将 GTNH 2.9.0 NEI 的 TRM-UI 皮肤绘制委托给共享的 {@link TrNeiSkinRenderer}。 */
    private void renderNeiGlassBackdropsAndWidgets(RtsTheme.Palette pal, RtsTheme.ThemeDef theme,
                                                   NeiBridge.NeiCommanderOverlayData neiOverlay) {
        TrNeiSkinRenderer.render(this, shellX, shellX + shellW, pal, theme, neiOverlay);
    }

    @Override
    public void drawDefaultBackground() {
        // 保持光学液态玻璃外壳背后的实时 3D Minecraft 世界画面明亮通透！
    }

    @Override
    protected void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        computeShellBounds();

        // 同步实时 NEI 布局，隐藏左下角原版石头按钮，并从原版绘制通道中剥离已换肤的 NEI 控件
        NeiBridge.NeiCommanderOverlayData neiOverlay = NeiBridge.prepareCommanderRender(this, mouseX, mouseY);

        // 在绘制液态玻璃主外壳与 NEI 玻璃侧栏之前，先行捕获纯净的实时 3D 世界背景
        LiquidGlassRenderer.captureBackdropIfNeeded(this.mc, false);

        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);

        UiScaleFrame.begin(this.mc);
        try {
            RtsTheme.ThemeDef theme = RtsTheme.active();
            RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
            boolean animating = CommanderIslandTransition.isRunning();
            PlayerIslandMotion.Sample motion = CommanderIslandTransition.currentSample();

            // 0. 与当前主题匹配的 NEI 搜索栏及顶部控件 TRM-UI 皮肤坞栏
            //    在灵动岛展开/收起过渡期间，让两侧 NEI 坞栏随主窗口形态同步平滑淡入淡出。
            if (!animating) {
                renderNeiGlassBackdropsAndWidgets(pal, theme, neiOverlay);
            } else {
                float neiAlpha = (float) Math.max(0.0, Math.min(1.0, (motion.contentAlpha - 0.25) / 0.75));
                if (neiAlpha > 0.01f) {
                    LiquidGlassRenderer.pushAlpha(neiAlpha);
                    try {
                        renderNeiGlassBackdropsAndWidgets(pal, theme, neiOverlay);
                    } finally {
                        LiquidGlassRenderer.popAlpha();
                    }
                }
            }

            // 1. 外层统一 TRM-UI 主窗口外壳（.page-shell，平滑自灵动岛展开或折回灵动岛）
            float rootAlpha = theme.trueGlass ? RtsTheme.mpRootFactor(RtsConfig.uiGlassTintStrength) : 1.0f;
            int outerBg = theme.trueGlass ? pal.bg : pal.trmShellBg();
            double shellRad = theme.trueGlass ? 20.0 : 16.0;
            if (!animating) {
                LiquidGlassRenderer.drawGlassSurface(shellX, shellY, shellW, shellH, shellRad, outerBg, rootAlpha, true, false);
                renderShellInterior(vmx, vmy, pal, theme);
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
                        renderShellInterior(vmx, vmy, pal, theme);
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

    private void renderShellInterior(int vmx, int vmy, RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        interiorRenderedThisFrame = true;
        double targetSideW = sidebarCollapsed ? 58.0 : (shellW < 930 ? 178.0 : 208.0);
        if (sidebarWidthAnim < 0.0) {
            sidebarWidthAnim = targetSideW;
        } else {
            sidebarWidthAnim = ui.approach(sidebarWidthAnim, targetSideW, 16.0);
        }
        int sideW = (int) Math.round(sidebarWidthAnim);
        int barH = 62;
        int upperH = shellH - barH;
        int headH = 52;

        // 2. 直接承载于外层 TRM-UI .page-shell 上的左侧导航栏（通过内嵌工作区的色调层次自然分隔）
        if (theme.trueGlass) {
            float navAlpha = Math.min(0.45f, RtsTheme.mpInteriorFactor(RtsConfig.uiGlassTintStrength) + 0.03f);
            LiquidGlassRenderer.drawSdfPanel(shellX + 1, shellY + 1, sideW, upperH - 1, 16.0,
                    RtsTheme.withAlpha(pal.nav, navAlpha), RtsTheme.withAlpha(pal.nav, navAlpha),
                    0, 0f, 0f, 0f, 0f, 0.0f, -1f);
        }
        renderSidebar(shellX + 1, shellY + 1, sideW, upperH - 1, vmx, vmy, pal, theme);

        // 3. 顶部标题栏（52px 高，承载于 .page-shell 上）
        int mainX = shellX + sideW;
        int mainW = shellW - sideW;
        renderHeader(mainX, shellY + 1, mainW, headH, vmx, vmy, pal, theme);

        // 4. TRM-UI 内嵌圆角工作区（.page-workspace：圆角 r=14px，右侧与底部留出 8px 外壳边距，采用 --workspace-bg）
        int wsX = mainX;
        int wsY = shellY + headH;
        int wsW = Math.max(120, mainW - 8);
        int wsH = Math.max(120, upperH - headH - 8);
        if (!theme.trueGlass) {
            LiquidGlassRenderer.drawSdfPanel(wsX, wsY, wsW, wsH, 14.0,
                    pal.trmWorkspaceBg(), pal.trmWorkspaceBg(), pal.trmHairline(), 0.8f, 0f, 0f, 0f, 0f, -1f);
        } else {
            LiquidGlassRenderer.drawRoundedRect(mainX + 12, shellY + headH, mainW - 24, 1.0, 0.5, pal.trmHairline());
        }

        // 推进路由切换时的舞台内容平滑显现动画（约 210ms 内从 0 过渡至 1）
        if (stageRevealAnim < 1.0f) {
            stageRevealAnim = Math.min(1.0f, stageRevealAnim + ui.dt() / 0.21f);
        }
        float stageEase = LiquidWidgets.easeOutCubic(stageRevealAnim);
        float stageDy = (1.0f - stageEase) * 9.0f * stageRevealDir;

        int padX = shellW < 930 ? 16 : 20;
        int stageX = wsX + padX;
        int stageY = wsY + 14;
        int stageW = wsW - padX * 2;
        int stageH = wsH - 22;

        if (stageRevealAnim < 0.995f) {
            LiquidGlassRenderer.pushClip(this.mc, wsX, wsY, wsW, wsH);
            LiquidGlassRenderer.pushAlpha(Math.max(0.05f, stageEase));
            GL11.glPushMatrix();
            try {
                GL11.glTranslatef(0.0f, stageDy, 0.0f);
                renderStage(stageX, stageY, stageW, stageH, vmx, vmy);
            } finally {
                GL11.glPopMatrix();
                LiquidGlassRenderer.popAlpha();
                LiquidGlassRenderer.popClip();
            }
        } else {
            renderStage(stageX, stageY, stageW, stageH, vmx, vmy);
        }

        // 5. 底部运行控制栏 ControlsBar（62px 高，带 1px 顶部细分隔线的清爽扁平 TRM-UI 底栏）
        if (theme.trueGlass) {
            float barAlpha = Math.min(0.50f, RtsTheme.mpInteriorFactor(RtsConfig.uiGlassTintStrength) + 0.045f);
            LiquidGlassRenderer.drawSdfPanel(shellX + 1, shellY + upperH, shellW - 2, barH - 1, 16.0,
                    RtsTheme.withAlpha(pal.nav, barAlpha), RtsTheme.withAlpha(pal.bg, barAlpha),
                    0, 0f, 0f, 0f, 0f, 0.0f, -1f);
        } else {
            LiquidGlassRenderer.drawRoundedRect(shellX + 10, shellY + upperH, shellW - 20, 1.0, 0.5, pal.trmHairline());
        }
        renderControlsBar(shellX + 1, shellY + upperH, shellW - 2, barH - 1, vmx, vmy, pal);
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
            lastCraftSearchQuery = "\u0000";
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
                int toastBaseY = shellY + shellH - 62 - 42;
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
            ui.renderDeferredTooltip(vw, vh);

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
        int px = Math.max(shellX + 12, Math.min(shellX + shellW - popW - 12, globalSearchBoxX));
        int py = globalSearchBoxY + globalSearchBoxH + 6;
        int rowH = 34;
        int count = Math.min(8, hits.size());
        int popH = count == 0 ? 42 : (10 + count * rowH);
        if (py + popH > vh - 12) {
            popH = Math.max(42, vh - 12 - py);
            count = Math.max(0, (popH - 10) / rowH);
        }

        int surf = pal.trmSurface();
        LiquidGlassRenderer.drawSdfPanel(px, py, popW, popH, 12.0, surf, surf, pal.trmFocusLine(), 1.0f,
                pal.dark ? 0.60f : 0.24f, 24.0f, 8.0f, 0f, -1f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        if (hits.isEmpty() || count == 0) {
            String noHitMsg = RtsI18n.zhEn("无匹配页面/站点/矿脉/配方（按 Enter 搜索全量物品）",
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
                    ui.setFocusedInputId(null);
                    if (h.onSelect != null) h.onSelect.run();
                }
            });
            ry += rowH;
        }
    }

    private List<OmniHit> buildOmniSearchHits(final String rawQuery) {
        List<OmniHit> out = new ArrayList<>(8);
        String ql = rawQuery.toLowerCase(Locale.ROOT);

        // 1. 匹配功能路由
        Route[] routes = Route.values();
        for (int i = 0; i < routes.length && out.size() < 2; i++) {
            final Route r = routes[i];
            if (GlobalSearchPolicy.matchesRoute(r.name(), r.label + " " + r.labelEn, ql)) {
                out.add(new OmniHit(RtsI18n.zhEn("页面", "Page"), "accent", r.label(),
                        RtsI18n.zhEn("点击直接跳转至该控制台页面", "Click to open this console page"), new Runnable() {
                    @Override public void run() { navigate(r); }
                }));
            }
        }

        // 2. 匹配已发现的基地工作站
        for (int i = 0; i < cachedStationsSorted.size() && out.size() < 4; i++) {
            final CraftingUiApi.StationSnapshot s = cachedStationsSorted.get(i);
            String stType = formatStationType(s.type);
            if (s.displayName.toLowerCase(Locale.ROOT).contains(ql) || stType.toLowerCase(Locale.ROOT).contains(ql)) {
                out.add(new OmniHit(RtsI18n.zhEn("站点", "Station"), "ok", s.displayName + " (" + Math.round(s.distanceBlocks) + "m)",
                        stType + " · " + s.pos + RtsI18n.zhEn(" · 点击跳转站点列表", " · Click to view stations"), new Runnable() {
                            @Override
                            public void run() {
                                stationTypeFilter = "ALL";
                                storageSubTab = "stations";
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
                        vp.roll.vein.summaryOres() + RtsI18n.zhEn(" · 点击打开矿脉雷达", " · Click to open Ore Radar"), new Runnable() {
                            @Override
                            public void run() {
                                if (extraPages.inOreQuery != null) extraPages.inOreQuery.value = rawQuery;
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
                                    if (inCraftSearch != null) inCraftSearch.value = rawQuery;
                                    craftSubTab = "search";
                                    navigate(Route.CRAFTING);
                                }
                            }
                        }));
            }
        }
        return out;
    }

    // ======================== 左侧导航侧边栏（TRM-UI 滑动激活胶囊） ========================

    private void renderSidebar(int x, int y, int w, int h, int mx, int my, RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        // 品牌标识头部（52px 高）
        LiquidGlassRenderer.drawRoundedRect(x + 14, y + 12, 30, 30, 8.0, pal.accent);
        RtsTrueTypeFont fBadge = RtsTrueTypeFont.bold(13f);
        fBadge.drawCentered("GT", x + 29, y + 27 - fBadge.height() * 0.5, pal.onAccent());
        float labelAlpha = Math.max(0.0f, Math.min(1.0f, (float) ((w - 86.0) / 64.0)));
        if (labelAlpha > 0.05f) {
            int inkCol = RtsTheme.withAlpha(pal.ink, labelAlpha);
            int subCol = RtsTheme.withAlpha(pal.muted, labelAlpha);
            RtsTrueTypeFont.bold(14.5f).draw("GTNH-RTS", x + 52, y + 11, inkCol);
            RtsTrueTypeFont fVer = RtsTrueTypeFont.mono(10.0f, false);
            fVer.draw(fVer.trim(sidebarVersionBadge(), Math.max(24, w - 60)), x + 52, y + 29, subCol);
        }

        RtsTrueTypeFont fSec = RtsTrueTypeFont.bold(10.5f);
        RtsTrueTypeFont fNav = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fNavActive = RtsTrueTypeFont.bold(12.5f);
        RtsTrueTypeFont fCnt = RtsTrueTypeFont.mono(10.5f, true);

        // 将侧边栏清晰划分为三个区域：
        //   1) 上半部功能路由导航（核心路由 + 专项路由，绝不挤压变形）
        //   2) 独立可滚轮滚动的任务列表（完整展示全部排队任务！）
        //   3) 固定在最底部的 HTTP 服务状态指示栏
        int footStatusH = 30;
        int footStatusY = y + h - footStatusH - 4;
        int navTopY = y + 54;
        int rowH = 27;
        int totalNavContentH = 4 + (labelAlpha > 0.05f ? 18 : 0) + 6 * rowH + 6 + (labelAlpha > 0.05f ? 18 : 0) + 4 * rowH;
        int availTotalH = Math.max(180, footStatusY - navTopY - 8);
        int taskSectionH;
        if (labelAlpha > 0.05f) {
            int desiredTaskH = cachedQueueEntries.isEmpty() ? 76 : Math.min(220, 34 + cachedQueueEntries.size() * 38);
            int maxTaskWithoutClippingNav = Math.max(92, availTotalH - totalNavContentH - 4);
            taskSectionH = Math.max(76, Math.min(desiredTaskH, Math.min(220, maxTaskWithoutClippingNav)));
        } else {
            taskSectionH = Math.min(120, Math.max(64, availTotalH - totalNavContentH - 4));
        }
        int navBottomLimit = footStatusY - taskSectionH - 8;
        int navAreaH = Math.max(96, navBottomLimit - navTopY);

        // 在上半部导航滚动视口内预计算各路由项的 Y 坐标
        Route[] routes = Route.values();
        int navVisibleRows = Math.max(1, navAreaH / rowH);
        int navTotalPseudoRows = totalNavContentH <= navAreaH ? navVisibleRows : ((totalNavContentH + rowH - 1) / rowH);
        int navScroll = ui.registerScrollRegion("sidebar_nav", x, navTopY, w, navAreaH, navTotalPseudoRows, navVisibleRows);

        int[] rowYs = new int[routes.length];
        int ry = navTopY + 4 - navScroll * rowH;
        int coreHeaderY = ry;
        if (labelAlpha > 0.05f) {
            ry += 18;
        }
        int specialHeaderY = -1;
        boolean drewSpecialHeader = false;
        int activeTargetY = -1;
        for (int i = 0; i < routes.length; i++) {
            Route r = routes[i];
            if (r.specialGroup && !drewSpecialHeader) {
                drewSpecialHeader = true;
                ry += 6;
                specialHeaderY = ry;
                if (labelAlpha > 0.05f) {
                    ry += 18;
                }
            }
            rowYs[i] = ry;
            if (r == this.route) activeTargetY = ry;
            ry += rowH;
        }

        // 对上半部导航区启用裁剪，确保其绝不与下方任务列表重叠碰撞
        LiquidGlassRenderer.pushClip(this.mc, x, navTopY, w, navAreaH);
        try {
            if (labelAlpha > 0.05f) {
                if (coreHeaderY >= navTopY - 14 && coreHeaderY <= navBottomLimit) {
                    fSec.draw(RtsI18n.zhEn("核心指挥", "Core Command"), x + 16, coreHeaderY, RtsTheme.withAlpha(pal.muted, labelAlpha));
                }
                if (specialHeaderY >= navTopY - 14 && specialHeaderY <= navBottomLimit) {
                    fSec.draw(RtsI18n.zhEn("特色自动化", "Special Automation"), x + 16, specialHeaderY, RtsTheme.withAlpha(pal.muted, labelAlpha));
                }
            }

            // 垂直平滑滑动的 TRM-UI 选中高亮胶囊 + 清晰的 3px 强调色竖条指示器
            if (activeTargetY >= navTopY - rowH && activeTargetY <= navBottomLimit) {
                if (sidebarPillYAnim < 0.0) sidebarPillYAnim = activeTargetY;
                else sidebarPillYAnim = ui.approach(sidebarPillYAnim, activeTargetY, 18.0);
                LiquidGlassRenderer.drawRoundedRect(x + 9, sidebarPillYAnim, w - 18, rowH - 3, 8.0, pal.trmAccentSoft());
                LiquidGlassRenderer.drawRoundedRect(x + 9, sidebarPillYAnim + 5, 3.0, rowH - 13, 1.5, pal.accent);
            }

            for (int i = 0; i < routes.length; i++) {
                final Route r = routes[i];
                int itemY = rowYs[i];
                if (itemY + rowH < navTopY || itemY > navBottomLimit) continue;

                boolean active = r == this.route;
                boolean hov = mx >= x + 9 && mx < x + w - 9 && my >= Math.max(navTopY, itemY) && my < Math.min(navBottomLimit, itemY + rowH - 2);
                if (!active && hov) {
                    LiquidGlassRenderer.drawRoundedRect(x + 9, itemY, w - 18, rowH - 3, 8.0, pal.trmInkHover());
                }
                if (hov && labelAlpha <= 0.35f) {
                    ui.deferTooltip(r.label(), mx, my);
                }

                int icoCol = active ? pal.trmAccentText() : (hov ? pal.ink : pal.muted);
                double iconCx = w < 80 ? (x + w * 0.5) : (x + 25.0);
                RtsIcons.draw(r.icon, iconCx, itemY + (rowH - 3) * 0.5, 13.5, icoCol);

                if (labelAlpha > 0.05f) {
                    RtsTrueTypeFont nf = active ? fNavActive : fNav;
                    int lblCol = RtsTheme.withAlpha(active ? pal.trmAccentText() : pal.ink,
                            active ? labelAlpha : labelAlpha * (hov ? 1.0f : 0.86f));
                    String lbl = nf.trim(r.label(), Math.max(20, w - 66));
                    if (theme.trueGlass) {
                        nf.drawShadow(lbl, x + 40, itemY + (rowH - 3 - nf.height()) * 0.5, lblCol);
                    } else {
                        nf.draw(lbl, x + 40, itemY + (rowH - 3 - nf.height()) * 0.5, lblCol);
                    }

                    String cnt = null;
                    if (r == Route.AI) cnt = "26";
                    else if (r == Route.CRAFTING && !cachedQueueEntries.isEmpty()) cnt = String.valueOf(cachedQueueEntries.size());
                    else if (r == Route.BLUEPRINTS && cachedBpCount > 0) cnt = String.valueOf(cachedBpCount);
                    else if (r == Route.STORAGE && cachedGlobalStatus != null && cachedGlobalStatus.stationCount > 0) cnt = String.valueOf(cachedGlobalStatus.stationCount);
                    else if (r == Route.STORAGE && cachedGlobalStatus != null && cachedGlobalStatus.readableStorageCount > 0) cnt = String.valueOf(cachedGlobalStatus.readableStorageCount);
                    if (cnt != null) {
                        int cw = (int) Math.ceil(fCnt.width(cnt)) + 10;
                        int cx = x + w - 13 - cw;
                        fCnt.drawCentered(cnt, cx + cw * 0.5, itemY + (rowH - 3 - fCnt.height()) * 0.5,
                                RtsTheme.withAlpha(active ? pal.trmAccentText() : pal.muted, labelAlpha));
                    }
                }

                if (itemY >= navTopY - 2 && itemY + rowH - 3 <= navBottomLimit + 2) {
                    ui.addHit(x + 9, itemY, w - 18, rowH - 3, new Runnable() {
                        @Override public void run() { navigate(r); }
                    });
                }
            }
            ui.drawThinScrollBar(x + w - 5, navTopY + 2, navAreaH - 4, navScroll, navVisibleRows, navTotalPseudoRows);
        } finally {
            LiquidGlassRenderer.popClip();
        }

        // ---- 独立可滚动的侧边栏任务列表（对齐定稿 Web 预览设计！） ----
        int taskTopY = navBottomLimit + 4;
        LiquidGlassRenderer.drawRoundedRect(x + 12, taskTopY, w - 24, 1.0, 0.5, pal.trmHairline());
        int taskListTop = taskTopY + 6;
        if (labelAlpha > 0.05f) {
            fSec.draw(RtsI18n.zhEn("任务列表 (" + cachedQueueEntries.size() + ")", "Tasks (" + cachedQueueEntries.size() + ")"),
                    x + 14, taskTopY + 7, RtsTheme.withAlpha(pal.muted, labelAlpha));
            if (!cachedQueueEntries.isEmpty()) {
                RtsTrueTypeFont fLink = RtsTrueTypeFont.regular(10.5f);
                String link = RtsI18n.zhEn("管理 ›", "Manage ›");
                int lw = (int) Math.ceil(fLink.width(link)) + 6;
                fLink.draw(link, x + w - 12 - lw, taskTopY + 7, RtsTheme.withAlpha(pal.trmAccentText(), labelAlpha));
                ui.addHit(x + w - 14 - lw, taskTopY + 4, lw + 4, 18, new Runnable() {
                    @Override public void run() { navigate(Route.CRAFTING); craftSubTab = "queue"; }
                });
            }
            taskListTop = taskTopY + 24;
        }

        int taskListH = Math.max(40, footStatusY - taskListTop - 4);
        int taskRowH = 38;
        int visibleTasks = Math.max(1, taskListH / taskRowH);
        int totalTasks = cachedQueueEntries.size();
        int taskScroll = ui.registerScrollRegion("sidebar_tasks", x, taskListTop, w, taskListH, totalTasks, visibleTasks);

        LiquidGlassRenderer.pushClip(this.mc, x, taskListTop, w, taskListH);
        try {
            if (totalTasks == 0) {
                if (labelAlpha > 0.05f) {
                    RtsTrueTypeFont.regular(11.0f).draw(RtsI18n.zhEn("暂无待产任务", "No queued tasks"),
                            x + 14, taskListTop + 8, RtsTheme.withAlpha(pal.muted, labelAlpha));
                }
            } else {
                RtsTrueTypeFont fTaskName = RtsTrueTypeFont.regular(11.5f);
                RtsTrueTypeFont fTaskSub = RtsTrueTypeFont.regular(10.0f);
                boolean hasBar = totalTasks > visibleTasks;
                int rowW = w - (hasBar ? 22 : 18);
                int ty = taskListTop;
                for (int i = taskScroll; i < totalTasks && ty < taskListTop + taskListH; i++) {
                    final CraftingUiApi.QueueEntrySnapshot qe = cachedQueueEntries.get(i);
                    boolean isSel = (this.route == Route.CRAFTING && qe.selected);
                    boolean hov = mx >= x + 9 && mx < x + 9 + rowW && my >= ty && my < Math.min(taskListTop + taskListH, ty + taskRowH - 3);
                    if (isSel) {
                        LiquidGlassRenderer.drawRoundedRect(x + 9, ty, rowW, taskRowH - 3, 7.0, pal.trmAccentSoft());
                    } else if (hov) {
                        LiquidGlassRenderer.drawRoundedRect(x + 9, ty, rowW, taskRowH - 3, 7.0, pal.trmInkHover());
                    }
                    if (hov && labelAlpha <= 0.35f) {
                        ui.deferTooltip(qe.displayName + " ×" + qe.count, mx, my);
                    }

                    boolean ready = qe.lastPlan != null && qe.lastPlan.success && !RtsUiApi.crafting().showingPreviousSnapshot();
                    int stages = qe.lastPlan != null ? qe.lastPlan.stages.size() : 0;
                    boolean activeJobMatch = cachedActiveJob != null && cachedActiveJob.active
                            && qe.displayName.equals(cachedActiveJob.targetName);
                    int dotCol = activeJobMatch ? pal.accent : (ready ? pal.trmOk() : pal.trmWarn());
                    double dotCx = w < 80 ? (x + w * 0.5) : (x + 21.0);
                    LiquidGlassRenderer.drawRoundedRect(dotCx - 4.0, ty + 13.0, 8.0, 8.0, 4.0, dotCol);

                    if (labelAlpha > 0.05f) {
                        String statTxt = activeJobMatch && cachedActiveJob.totalStages > 0
                                ? (Math.round(100.0 * cachedActiveJob.completedStages / cachedActiveJob.totalStages) + "%")
                                : queueStatus(qe.lastPlan);
                        int statW = (int) Math.ceil(fCnt.width(statTxt)) + 4;
                        int nameMaxW = Math.max(24, rowW - 32 - statW);
                        fTaskName.draw(fTaskName.trim(qe.displayName + " ×" + qe.count, nameMaxW),
                                x + 31, ty + 4, RtsTheme.withAlpha(isSel ? pal.trmAccentText() : pal.ink, labelAlpha));
                        fTaskSub.draw(fTaskSub.trim(stages > 0
                                ? RtsI18n.zhEn("阶段 " + stages, stages + (stages == 1 ? " stage" : " stages"))
                                : RtsI18n.zhEn("点击查看队列", "Click to view queue"), nameMaxW),
                                x + 31, ty + 19, RtsTheme.withAlpha(pal.muted, labelAlpha));
                        fCnt.draw(statTxt, x + 9 + rowW - statW - 4, ty + 10,
                                RtsTheme.withAlpha(activeJobMatch ? pal.trmAccentText() : pal.muted, labelAlpha));
                        if (activeJobMatch && cachedActiveJob.totalStages > 0) {
                            double frac = Math.min(1.0, (double) cachedActiveJob.completedStages / cachedActiveJob.totalStages);
                            LiquidGlassRenderer.drawRoundedRect(x + 14, ty + taskRowH - 6, (rowW - 10) * frac, 2.0, 1.0, pal.accent);
                        }
                    }

                    if (ty + taskRowH - 3 <= taskListTop + taskListH + 4) {
                        ui.addHit(x + 9, ty, rowW, Math.min(taskRowH - 3, taskListTop + taskListH - ty), new Runnable() {
                            @Override
                            public void run() {
                                RtsUiApi.crafting().setSelectedQueueIndex(qe.index);
                                navigate(Route.CRAFTING);
                                craftSubTab = "queue";
                                lastSnapshotMs = 0L;
                            }
                        });
                    }
                    ty += taskRowH;
                }
                ui.drawThinScrollBar(x + w - 5, taskListTop + 2, taskListH - 4, taskScroll, visibleTasks, totalTasks);
            }
        } finally {
            LiquidGlassRenderer.popClip();
        }

        // ---- 底部状态行（HTTP API 在线/离线指示） ----
        LiquidGlassRenderer.drawRoundedRect(x + 12, footStatusY - 2, w - 24, 1.0, 0.5, pal.trmHairline());
        boolean httpOn = cachedGlobalStatus != null && cachedGlobalStatus.aiLocalServerRunning;
        int httpPort = cachedGlobalStatus != null ? cachedGlobalStatus.aiLocalServerPort : 25575;
        String stLbl = httpOn
                ? RtsI18n.zhEn("HTTP :" + httpPort + " 在线", "HTTP :" + httpPort + " Online")
                : RtsI18n.zhEn("HTTP 接口离线", "HTTP API Offline");
        boolean httpHov = mx >= x + 9 && mx < x + w - 9 && my >= footStatusY && my < footStatusY + footStatusH;
        if (httpHov) {
            LiquidGlassRenderer.drawRoundedRect(x + 9, footStatusY, w - 18, footStatusH, 7.0, pal.trmInkHover());
            if (labelAlpha <= 0.35f) {
                ui.deferTooltip(stLbl, RtsI18n.zhEn("点击配置本地 HTTP 自动化接口", "Click to configure local HTTP automation API"), mx, my);
            }
        }
        double stDotCx = w < 80 ? (x + w * 0.5) : (x + 21.0);
        LiquidGlassRenderer.drawRoundedRect(stDotCx - 3.5, footStatusY + footStatusH * 0.5 - 3.5, 7.0, 7.0, 3.5,
                httpOn ? pal.trmOk() : pal.muted);
        if (labelAlpha > 0.05f) {
            RtsTrueTypeFont fHttp = RtsTrueTypeFont.regular(11.5f);
            fHttp.draw(fHttp.trim(stLbl, Math.max(24, w - 42)), x + 31, footStatusY + (footStatusH - 13) * 0.5,
                    RtsTheme.withAlpha(httpOn ? pal.ink : pal.muted, labelAlpha));
        }
        ui.addHit(x + 9, footStatusY, w - 18, footStatusH, new Runnable() {
            @Override public void run() { navigate(Route.AI); aiSubTab = "http"; }
        });
    }

    // ======================== 顶部标题栏（52px，TRM-UI 快捷操作与主题切换） ========================

    private void renderHeader(int x, int y, int w, int h, int mx, int my, RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        int cy = y + 10;
        boolean compact = w < 740;
        if (ui.drawIconButton(x + 8, cy, 30, 32, RtsIcons.Icon.MENU, "text", mx, my, new Runnable() {
            @Override public void run() { sidebarCollapsed = !sidebarCollapsed; }
        })) {
            ui.deferTooltip(sidebarCollapsed
                    ? RtsI18n.zhEn("展开左侧导航栏", "Expand sidebar")
                    : RtsI18n.zhEn("收起左侧导航栏", "Collapse sidebar"), mx, my);
        }
        if (ui.drawIconButton(x + 42, cy, 28, 32, RtsIcons.Icon.CHEVRON_LEFT, "text", mx, my, new Runnable() {
            @Override
            public void run() {
                if (histIdx > 0) {
                    histIdx--;
                    stageRevealDir = -1;
                    stageRevealAnim = 0.0f;
                    route = history.get(histIdx);
                    stageScroll = 0;
                }
            }
        })) {
            ui.deferTooltip(RtsI18n.zhEn("后退上一页面", "Back"), mx, my);
        }
        if (ui.drawIconButton(x + 72, cy, 28, 32, RtsIcons.Icon.CHEVRON_RIGHT, "text", mx, my, new Runnable() {
            @Override
            public void run() {
                if (histIdx < history.size() - 1) {
                    histIdx++;
                    stageRevealDir = 1;
                    stageRevealAnim = 0.0f;
                    route = history.get(histIdx);
                    stageScroll = 0;
                }
            }
        })) {
            ui.deferTooltip(RtsI18n.zhEn("前进下一页面", "Forward"), mx, my);
        }

        // 右对齐的 TRM-UI 操作按钮组与动画主题下拉菜单
        int rx = x + w - 10;
        rx -= 30;
        if (ui.drawIconButton(rx, cy, 30, 32, RtsIcons.Icon.SETTINGS, "text", mx, my, new Runnable() {
            @Override public void run() { overlays.open(LiquidOverlays.Sheet.SETTINGS); }
        })) {
            ui.deferTooltip(RtsI18n.zhEn("打开外观与运行设置", "Appearance & runtime settings"), mx, my);
        }

        // 单击一键切换 TRM 浅色 / 深色主题按钮（TRM Light 与 TRM Dark）
        final boolean isDark = theme.base.dark;
        String themeLbl = compact
                ? (isDark ? RtsI18n.zhEn("深色", "Dark") : RtsI18n.zhEn("浅色", "Light"))
                : (isDark ? RtsI18n.zhEn("TRM 深色", "TRM Dark") : RtsI18n.zhEn("TRM 浅色", "TRM Light"));
        int themeW = compact ? 68 : 96;
        rx -= (themeW + 6);
        final int waveX = rx + themeW / 2;
        final int waveY = cy + 16;
        ui.drawIconTextButton(rx, cy, themeW, 32, isDark ? RtsIcons.Icon.MOON : RtsIcons.Icon.SUN,
                themeLbl, "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        String nextId = isDark ? "trm-light" : "trm-dark";
                        RtsTheme.select(nextId);
                        RtsTheme.ThemeDef td = RtsTheme.active();
                        LiquidGlassRenderer.triggerThemeWave(waveX, waveY, td.base.accent);
                        String tShort = formatThemeShort(td);
                        MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("当前主题", "Theme"), tShort, "info");
                        showToast(RtsI18n.zhEn("已切换主题：" + tShort, "Theme switched: " + tShort));
                    }
                }, null);

        String b3dLbl = compact ? "3D" : RtsI18n.zhEn("3D 建造", "3D Build");
        int b3dW = compact ? 58 : 88;
        rx -= (b3dW + 6);
        ui.drawIconTextButton(rx, cy, b3dW, 32, RtsIcons.Icon.CUBE_3D, b3dLbl, "ghost", mx, my, new Runnable() {
            @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
        }, null);

        boolean neiOn = NeiBridge.isCommanderNeiActive();
        String neiLbl = compact ? "NEI" : RtsI18n.zhEn("NEI 侧栏", "NEI Dock");
        int neiW = compact ? 62 : 94;
        rx -= (neiW + 6);
        ui.drawIconTextButton(rx, cy, neiW, 32, RtsIcons.Icon.BLUEPRINTS, neiLbl, neiOn ? "on" : "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                RtsConfig.uiShowNeiSidebars = !RtsConfig.uiShowNeiSidebars;
                RtsConfig.save();
                computeShellBounds();
                NeiBridge.refreshLayout(LiquidCommanderScreen.this);
                showToast(RtsConfig.uiShowNeiSidebars
                        ? RtsI18n.zhEn("已开启 GTNH 2.9.0 NEI 两侧书签/物品栏与底部搜索保护区", "Enabled GTNH NEI sidebars & search bar dock")
                        : RtsI18n.zhEn("已隐藏 NEI 侧栏（控制台居中展开）", "Hidden NEI sidebars (Console centered)"));
            }
        }, null);

        boolean mu = MuoniumIslandBridge.isMuoniumLoaded();
        String muLbl = compact
                ? RtsI18n.zhEn("灵动岛", "Island")
                : (mu ? RtsI18n.zhEn("Muonium 灵动岛", "Muonium Island") : RtsI18n.zhEn("灵动岛", "Island"));
        if (!RtsConfig.showHud) muLbl = RtsI18n.zhEn("显示灵动岛", "Show island");
        int muW = compact ? 80 : (mu ? 124 : 86);
        rx -= (muW + 6);
        ui.drawIconTextButton(rx, cy, muW, 32, mu ? RtsIcons.Icon.MUSIC : RtsIcons.Icon.ISLAND_DOT,
                muLbl, RtsConfig.showHud ? "on" : "ghost", mx, my, new Runnable() {
                    @Override public void run() {
                        if (!RtsConfig.showHud) RtsUiApi.config().setShowHud(true);
                        requestAnimatedClose();
                    }
                }, null);

        // 全局搜索输入框填满中央剩余水平空间
        int searchX = x + 106;
        int searchW = rx - searchX - 8;
        if (searchW >= 88) {
            globalSearchBoxX = searchX;
            globalSearchBoxY = cy;
            globalSearchBoxW = searchW;
            globalSearchBoxH = 32;
            inGlobalSearch.onEnter = new Runnable() {
                @Override
                public void run() {
                    String gq = inGlobalSearch.value != null ? inGlobalSearch.value.trim() : "";
                    if (!gq.isEmpty()) {
                        for (Route r : Route.values()) {
                            if (GlobalSearchPolicy.matchesRoute(r.name(), r.label + " " + r.labelEn, gq.toLowerCase(Locale.ROOT))) {
                                navigate(r);
                                ui.setFocusedInputId(null);
                                return;
                            }
                        }
                    }
                    if (inCraftSearch != null) {
                        inCraftSearch.value = gq;
                    }
                    navigate(Route.CRAFTING);
                    craftSubTab = "search";
                    ui.setFocusedInputId(inCraftSearch != null ? inCraftSearch.id : null);
                }
            };
            ui.drawTextInputWithIcon(inGlobalSearch, searchX, cy, searchW, 32, RtsIcons.Icon.SEARCH);
        } else {
            globalSearchBoxW = 0;
        }
    }

    // ======================== 底部运行控制栏（62px，含向上弹出的任务队列气泡窗） ========================

    private void renderControlsBar(int x, int y, int w, int h, int mx, int my, RtsTheme.Palette pal) {
        CraftingUiApi.ActiveJobSnapshot job = cachedActiveJob;
        boolean hasJob = job != null && job.active;
        boolean jobPaused = hasJob && job.isPausedOrSuspended();
        boolean activelyRunning = (hasJob && !jobPaused)
                || (!hasJob && TaskManager.get().isAutoControlActive());
        boolean autoBuild = cachedAutoBuild;

        // 顶部 2px TRM-UI 总进度条
        double prog = (hasJob && job.totalStages > 0) ? Math.min(1.0, (double) job.completedStages / job.totalStages) : 0.0;
        if (prog > 0.005) {
            LiquidGlassRenderer.drawRoundedRect(x + 10, y, (w - 20) * prog, 2.0, 1.0,
                    jobPaused ? pal.trmWarn() : pal.accent);
        }

        // 左侧当前作业状态徽章（36x36，圆角 r=9）
        int badgeBg = activelyRunning ? pal.accent : (jobPaused ? pal.trmWarn() : pal.trmChipNeutralBg());
        String badgeGlyph = activelyRunning
                ? RtsI18n.zhEn("产", "GO")
                : (jobPaused ? RtsI18n.zhEn("暂", "II") : RtsI18n.zhEn("闲", "GT"));
        LiquidGlassRenderer.drawRoundedRect(x + 14, y + 13, 36, 36, 9.0, badgeBg);
        RtsTrueTypeFont fTag = RtsTrueTypeFont.bold(14.0f);
        fTag.drawCentered(badgeGlyph, x + 32, y + 31 - fTag.height() * 0.5,
                (activelyRunning || jobPaused) ? pal.onAccent() : pal.muted);

        RtsTrueTypeFont fT1 = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fT2 = RtsTrueTypeFont.regular(11.0f);
        String stopKey = RtsKeyHandler.stopAllKeyLabel();
        String t1 = hasJob ? (job.targetName + " ×" + job.targetCount) : RtsI18n.zhEn("生产队列空闲", "Production Queue Idle");
        String t2;
        if (hasJob) {
            if (job.furnaceReadyForResume) {
                t2 = RtsI18n.zhEn("烧制已完成 · 点击 ▶ 或按 [" + stopKey + "] 继续收集",
                        "Smelting done · Click ▶ or press [" + stopKey + "] to collect");
            } else if (job.furnaceSuspended) {
                t2 = RtsI18n.zhEn("等待熔炉烧制中 · 点击 ▶ 或按 [" + stopKey + "] 继续",
                        "Waiting on furnace · Click ▶ or press [" + stopKey + "] to resume");
            } else if (job.userPaused) {
                t2 = RtsI18n.zhEn("任务已暂停 · 点击 ▶ 或按 [" + stopKey + "] 继续（Shift+" + stopKey + " 彻底停止）",
                        "Paused · Click ▶ or [" + stopKey + "] to resume (Shift+" + stopKey + " to stop)");
            } else {
                t2 = job.currentStepText;
            }
        } else {
            t2 = RtsI18n.zhEn("左键点击或拖入两侧 NEI 物品即可加入生产队列",
                    "Left-click or drag NEI items to add to production queue");
        }
        int maxTxtW = Math.max(100, w / 2 - 196);
        fT1.draw(fT1.trim(t1, maxTxtW), x + 60, y + 13, pal.ink);
        fT2.draw(fT2.trim(t2, maxTxtW), x + 60, y + 33, jobPaused ? pal.trmWarn() : pal.muted);

        // 中央 5 个播控式运行按钮 —— 严格对齐 Web 预览版顺序：↺ | ▶/⏸ | ■ | ⚡ | ✦
        int cx = x + w / 2;
        int cy = y + 13;
        if (ui.drawIconButton(cx - 102, cy + 2, 34, 34, RtsIcons.Icon.RESUME, "text", mx, my, new Runnable() {
            @Override public void run() { showToast(RtsUiApi.get().resumeInterruptedJob().message); lastSnapshotMs = 0L; }
        })) {
            ui.deferTooltip(RtsI18n.zhEn("断点续做上次中断任务", "Resume last interrupted job"), mx, my);
        }
        if (ui.drawIconButton(cx - 60, cy, 38, 38, activelyRunning ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY, "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                String msg = TaskManager.get().togglePauseOrStopFromHotkey();
                if (msg != null && !msg.isEmpty()) {
                    showToast(msg);
                } else {
                    UiActionResult r = RtsUiApi.crafting().startQueueAll();
                    MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("队列启动", "Queue Started"), r.message, r.ok ? "ok" : "warn");
                    showToast(r.message);
                }
                lastSnapshotMs = 0L;
            }
        })) {
            ui.deferTooltip(activelyRunning
                    ? RtsI18n.zhEn("暂停当前任务 [" + stopKey + "]", "Pause active job [" + stopKey + "]")
                    : (jobPaused
                            ? RtsI18n.zhEn("继续已暂停任务 [" + stopKey + "]", "Resume paused job [" + stopKey + "]")
                            : RtsI18n.zhEn("启动生产队列", "Start production queue")), mx, my);
        }
        if (ui.drawIconButton(cx - 14, cy + 2, 34, 34, RtsIcons.Icon.STOP, "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                RtsUiApi.get().stopAll(true);
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("一键急停", "Emergency Stop"),
                        RtsI18n.zhEn("全部自动化与建造已停止", "All automation & auto-build stopped"), "err");
                showToast(RtsI18n.zhEn("已触发一键急停 [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]",
                        "Emergency stop triggered [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]"));
                lastSnapshotMs = 0L;
            }
        })) {
            ui.deferTooltip(RtsI18n.zhEn("一键急停全部任务 [Shift+" + stopKey + "]",
                    "Emergency stop all tasks [Shift+" + stopKey + "]"), mx, my);
        }
        if (ui.drawIconButton(cx + 27, cy + 2, 34, 34, RtsIcons.Icon.BOLT, autoBuild ? "on" : "text", mx, my, new Runnable() {
            @Override
            public void run() {
                boolean on = RtsUiApi.projection().toggleAutoBuild();
                showToast(RtsI18n.zhEn("自动建造：" + (on ? "已开启" : "已暂停"), "Auto-Build: " + (on ? "Enabled" : "Paused")));
                lastSnapshotMs = 0L;
            }
        })) {
            ui.deferTooltip(RtsI18n.zhEn("切换幽灵投影自动建造 (" + (autoBuild ? "当前：开" : "当前：关") + ")",
                    "Toggle Ghost Auto-Build (" + (autoBuild ? "ON" : "OFF") + ")"), mx, my);
        }
        if (ui.drawIconButton(cx + 69, cy + 2, 34, 34, RtsIcons.Icon.AI_SPARK, "text", mx, my, new Runnable() {
            @Override public void run() { navigate(Route.AI); }
        })) {
            ui.deferTooltip(RtsI18n.zhEn("打开 AI 指挥官", "Open AI Commander"), mx, my);
        }

        // 右侧：AE2 状态胶囊 + 向上展开的动画队列气泡窗 + 3D 空间跳转按钮
        int rightCursor = x + w - 12;
        rightCursor -= 64;
        ui.drawIconTextButton(rightCursor, y + 15, 64, 32, RtsIcons.Icon.CUBE_3D, "3D", "ghost", mx, my, new Runnable() {
            @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
        }, null);

        // 向上展开的动画队列气泡窗触发按钮（☰ N ▴）
        List<LiquidWidgets.MenuOption> queueOpts = new ArrayList<>();
        final CraftingUiApi cr = RtsUiApi.crafting();
        for (final CraftingUiApi.QueueEntrySnapshot qe : cachedQueueEntries) {
            boolean ready = qe.lastPlan != null && qe.lastPlan.success && !RtsUiApi.crafting().showingPreviousSnapshot();
            int stages = qe.lastPlan != null ? qe.lastPlan.stages.size() : 0;
            String sub = "×" + qe.count + " · " + (ready && !cr.showPreviewLoading(qe.lastPlan)
                    ? RtsI18n.zhEn("就绪 " + stages + " 阶段", "Ready · " + stages + (stages == 1 ? " stage" : " stages"))
                    : queueStatus(qe.lastPlan));
            queueOpts.add(new LiquidWidgets.MenuOption(
                    qe.displayName, sub, RtsIcons.Icon.CRAFTING, qe.selected, false, false,
                    new Runnable() {
                        @Override
                        public void run() {
                            ui.closePopup();
                            showToast(cr.startQueueEntry(qe.index).message);
                            lastSnapshotMs = 0L;
                        }
                    }));
        }
        int qBtnW = 68;
        rightCursor -= (qBtnW + 6);
        ui.drawMenuTrigger("bar_queue", rightCursor, y + 15, qBtnW, 32, RtsIcons.Icon.MENU,
                String.valueOf(cachedQueueEntries.size()), false, true, false,
                RtsI18n.zhEn("待产队列 (" + cachedQueueEntries.size() + ")", "Queue (" + cachedQueueEntries.size() + ")"),
                RtsI18n.zhEn("完整管理 →", "Manage →"),
                new Runnable() {
                    @Override public void run() { navigate(Route.CRAFTING); craftSubTab = "queue"; }
                },
                queueOpts, mx, my, null);

        boolean ae2 = cachedGlobalStatus != null && cachedGlobalStatus.hasAe2WirelessTerminal;
        String ae2Txt = ae2 ? RtsI18n.zhEn("AE2 直连", "AE2 Linked") : RtsI18n.zhEn("本地仓储", "Local Stock");
        int ae2W = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(ae2Txt)) + 16;
        rightCursor -= (ae2W + 8);
        if (rightCursor > cx + 108) {
            ui.drawChip(this.fontRendererObj, rightCursor, y + 20, ae2Txt, ae2 ? "ok" : "warn");
        }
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
            case STORAGE:    renderStorage(x, y, w, h, mx, my); break;
            case LINES:      extraPages.renderLines(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast, new Runnable() {
                @Override public void run() { openBuilderScreenForRegionDraft(); }
            }); break;
            case SPECIAL:    extraPages.renderSpecial(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast, this::openBuilderScreenForRegionDraft); break;
            case ORESIM:     extraPages.renderOreSim(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
            case TINKERS:    extraPages.renderTinkers(this.mc, this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
            case WORLD:      extraPages.renderWorld(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
        }
        if (trackRoute) {
            UiPerfTracker.recordFirstOpen(routePerfKey, 0L, System.nanoTime() - rt0);
        }
    }

    // ======================== 路由 1：总览首页 HOME（1:1 定稿 TRM-UI Web 预览布局） ========================

    private void renderHome(int x, int y, int w, int h, int mx, int my) {
        final RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        final RtsTheme.ThemeDef activeTheme = RtsTheme.active();
        final RtsUiApi.GlobalStatusSnapshot gs = cachedGlobalStatus != null ? cachedGlobalStatus : RtsUiApi.get().getGlobalStatus();
        final CraftingUiApi.ActiveJobSnapshot job = cachedActiveJob != null ? cachedActiveJob : CraftingUiApi.ActiveJobSnapshot.idle();
        final OreSimUiApi.OreSimStatusSnapshot oreSt = cachedOreStatus != null ? cachedOreStatus : RtsUiApi.oresim().getStatus();
        final CropsUiApi.CropsStatusSnapshot cropSt = cachedCropsStatus != null ? cachedCropsStatus : RtsUiApi.crops().getStatus();
        final StorageUiApi.StorageConfigSnapshot storageCfg = cachedStorageCfg != null ? cachedStorageCfg : RtsUiApi.storage().getConfig();

        RtsTrueTypeFont fHero = RtsTrueTypeFont.bold(19.0f);
        RtsTrueTypeFont fSecTitle = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fBig = RtsTrueTypeFont.bold(17.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);
        RtsTrueTypeFont fMono = RtsTrueTypeFont.mono(11.0f, true);

        // 计算纵向内容总高度，并在矮视口下提供平滑滚轮滚动
        int headerH = 42;
        int resumeH = gs.hasRecoverableJob ? 54 : 0;
        int resumeGap = gs.hasRecoverableJob ? 8 : 0;
        int heroH = 140;
        int statH = 68;
        int bottomTitleH = 20;
        int bottomCardsH = 156;
        int totalH = headerH + 8 + resumeH + resumeGap + heroH + 8 + statH + 10 + bottomTitleH + 4 + bottomCardsH + 4;

        int stepPx = 28;
        int visSteps = Math.max(1, h / stepPx);
        int totalSteps = totalH <= h ? visSteps : ((totalH + stepPx - 1) / stepPx);
        int scrollSteps = ui.registerScrollRegion("home_scroll", x, y, w, h, totalSteps, visSteps);
        int maxOffset = Math.max(0, totalH - h);
        int scrollOffsetPx = Math.min(maxOffset, scrollSteps * stepPx);
        int cwArea = totalH > h ? (w - 8) : w;

        LiquidGlassRenderer.pushClip(this.mc, x - 2, y - 2, w + 4, h + 4);
        try {
            int curY = y - scrollOffsetPx;

            // ---- 第 1 栏：页眉（主标题 + 实时坐标/维度 + 右侧 4 个快捷操作按钮） ----
            boolean narrowHdr = cwArea < 760;
            String hdrTitle = (narrowHdr && gs.hasRecoverableJob)
                    ? RtsI18n.zhEn("基地总览 · RtsUiApi", "Overview · RtsUiApi")
                    : RtsI18n.zhEn("基地总览与工作流 · RtsUiApi", "Base Overview & Workflow · RtsUiApi");

            String posTxt = gs.playerPos != null
                    ? RtsI18n.zhEn("坐标 (" + gs.playerPos.x + ", " + gs.playerPos.y + ", " + gs.playerPos.z + ")",
                            "Pos (" + gs.playerPos.x + ", " + gs.playerPos.y + ", " + gs.playerPos.z + ")")
                    : RtsI18n.zhEn("未进入世界", "Not in world");
            String dimTxt = gs.dimensionId == 0 ? RtsI18n.zhEn("主世界", "Overworld")
                    : (gs.dimensionId == -1 ? RtsI18n.zhEn("下界", "Nether")
                    : (gs.dimensionId == 1 ? RtsI18n.zhEn("末地", "The End") : ("DIM " + gs.dimensionId)));
            String subLine = RtsI18n.zhEn(
                    "纯客户端 GTNH-RTS v" + RtsUiApi.get().getModVersion() + " · " + posTxt + " · " + dimTxt,
                    "Pure-Client GTNH-RTS v" + RtsUiApi.get().getModVersion() + " · " + posTxt + " · " + dimTxt);

            int btnStopW = narrowHdr ? 92 : 94;
            int btn3dW = narrowHdr ? 100 : 126;
            int btnScanW = narrowHdr ? 92 : 94;
            int btnResW = gs.hasRecoverableJob ? (narrowHdr ? 92 : 118) : 0;
            int rx = x + cwArea;
            int hBtnY = curY + 4;

            rx -= btnStopW;
            ui.drawIconTextButton(rx, hBtnY, btnStopW, 30, RtsIcons.Icon.STOP,
                    RtsI18n.zhEn("一键全停", "Stop All"), "danger", mx, my, new Runnable() {
                @Override
                public void run() {
                    RtsUiApi.get().stopAll(true);
                    MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("一键急停", "Emergency Stop"),
                            RtsI18n.zhEn("全部自动化与 3D 建造已停止", "All automation & 3D building stopped"), "err");
                    showToast(RtsI18n.zhEn("已触发一键全停 [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]",
                            "Stopped all tasks [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]"));
                    refreshSnapshotsIfNeeded(true);
                }
            }, null);

            rx -= (btn3dW + 6);
            ui.drawIconTextButton(rx, hBtnY, btn3dW, 30, RtsIcons.Icon.CUBE_3D,
                    narrowHdr ? RtsI18n.zhEn("3D 建造台", "3D Build") : RtsI18n.zhEn("3D 建造工作台", "3D Builder"),
                    gs.hasRecoverableJob ? "ghost" : "primary", mx, my, new Runnable() {
                        @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
                    }, null);

            rx -= (btnScanW + 6);
            ui.drawIconTextButton(rx, hBtnY, btnScanW, 30, RtsIcons.Icon.RESUME,
                    RtsI18n.zhEn("扫描站点", "Scan Base"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    int n = RtsUiApi.crafting().scanStationsAroundPlayer();
                    showToast(RtsI18n.zhEn("已扫描周边站点：发现 " + n + " 个", "Scanned nearby stations: " + n + " found"));
                    refreshSnapshotsIfNeeded(true);
                }
            }, null);

            if (gs.hasRecoverableJob) {
                rx -= (btnResW + 6);
                ui.drawIconTextButton(rx, hBtnY, btnResW, 30, RtsIcons.Icon.RESUME,
                        narrowHdr ? RtsI18n.zhEn("恢复任务", "Resume") : RtsI18n.zhEn("恢复中断任务", "Resume Job"),
                        "primary", mx, my, new Runnable() {
                            @Override
                            public void run() {
                                showToast(RtsUiApi.get().resumeInterruptedJob().message);
                                refreshSnapshotsIfNeeded(true);
                            }
                        }, null);
            }
            String trimmedHdrTitle = fHero.trim(hdrTitle, Math.max(120, rx - x - 12));
            if (activeTheme.trueGlass) fHero.drawShadow(trimmedHdrTitle, x, curY, pal.ink);
            else fHero.draw(trimmedHdrTitle, x, curY, pal.ink);
            fSub.draw(fSub.trim(subLine, Math.max(120, rx - x - 12)), x, curY + 24, pal.muted);
            curY += headerH + 8;

            // ---- 第 2 栏：可恢复断点作业横幅（RtsWorkflowResume） ----
            if (gs.hasRecoverableJob) {
                LiquidGlassRenderer.drawSdfPanel(x, curY, cwArea, resumeH, 12.0,
                        pal.trmAccentSoft(), pal.trmAccentSoft(), RtsTheme.withAlpha(pal.accent, 0.45f), 1.0f,
                        0f, 0f, 0f, 0f, -1f);
                ui.drawChip(this.fontRendererObj, x + 14, curY + 7,
                        RtsI18n.zhEn("断点续做可用 · RtsWorkflowResume", "Resume Available · RtsWorkflowResume"), "accent");
                String recText = RtsI18n.zhEn(
                        "上次中断任务：" + (gs.recoverableSummary.isEmpty() ? "未完成生产流程" : gs.recoverableSummary),
                        "Interrupted job: " + (gs.recoverableSummary.isEmpty() ? "Unfinished crafting workflow" : gs.recoverableSummary));
                fReg.draw(fReg.trim(recText, cwArea - 134), x + 14, curY + 31, pal.ink);
                ui.drawIconTextButton(x + cwArea - 104, curY + 12, 90, 30, RtsIcons.Icon.PLAY,
                        RtsI18n.zhEn("立即续做", "Resume"), "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        showToast(RtsUiApi.get().resumeInterruptedJob().message);
                        refreshSnapshotsIfNeeded(true);
                    }
                }, null);
                curY += resumeH + resumeGap;
            }

            // ---- 第 3 栏：双列核心概览行（当前合成卡片 + 四通道实时工作流卡片） ----
            int colGap = 12;
            int leftW = (cwArea - colGap) / 2;
            int rightX = x + leftW + colGap;
            int rightW = cwArea - leftW - colGap;

            // 左侧核心卡片：当前生产状态与快捷跳转
            ui.drawCard(x, curY, leftW, heroH, false);
            final boolean jobPaused = job.active && job.isPausedOrSuspended();
            final boolean isRunning = (job.active && !jobPaused) || (!job.active && RtsUiApi.crafting().isRunningQueue());
            CraftingUiApi.QueueEntrySnapshot topQueue = !cachedQueueEntries.isEmpty() ? cachedQueueEntries.get(0) : null;
            String prodChip = jobPaused
                    ? (job.furnaceReadyForResume
                            ? RtsI18n.zhEn("烧制完成 · 待继续", "Smelting Done · Ready")
                            : RtsI18n.zhEn("任务已暂停 / 挂起", "Job Paused / Suspended"))
                    : (isRunning
                            ? RtsI18n.zhEn("并行生产中 · " + Math.max(1, job.runningMachineCount) + " 台运行",
                                    "Crafting · " + Math.max(1, job.runningMachineCount) + " Active")
                            : (topQueue != null
                                    ? RtsI18n.zhEn("待产就绪 · " + cachedQueueEntries.size() + " 项排队",
                                            "Queue Ready · " + cachedQueueEntries.size() + " Queued")
                                    : RtsI18n.zhEn("生产队列空闲", "Production Queue Idle")));
            ui.drawChip(this.fontRendererObj, x + 14, curY + 12, prodChip,
                    jobPaused ? "warn" : (isRunning ? "accent" : "muted"));

            String heroTitle = job.active
                    ? (job.targetName + " ×" + job.targetCount)
                    : (topQueue != null ? (topQueue.displayName + " ×" + topQueue.count) : RtsI18n.zhEn("当前无活跃任务", "No Active Job"));
            String heroSub;
            double heroProg = 0.0;
            if (job.active) {
                heroProg = job.totalStages > 0 ? Math.min(1.0, (double) job.completedStages / job.totalStages) : 0.15;
                String stepDesc = jobPaused
                        ? (job.furnaceReadyForResume
                                ? RtsI18n.zhEn("烧制已完成，点击继续收集", "Smelting complete, click to collect")
                                : RtsI18n.zhEn("已暂停（保留进度与运行中熔炉）", "Paused (progress & active furnaces kept)"))
                        : (job.currentStepText.isEmpty() ? RtsI18n.zhEn("自动分配工位中", "Assigning stations...") : job.currentStepText);
                heroSub = stepDesc + RtsI18n.zhEn(" · 阶段 ", " · Stage ") + job.completedStages + "/" + job.totalStages;
            } else if (topQueue != null) {
                int stg = topQueue.lastPlan != null ? topQueue.lastPlan.stages.size() : 0;
                heroSub = (topQueue.lastPlan != null && topQueue.lastPlan.success
                        ? RtsI18n.zhEn("原料规划就绪", "Plan ready")
                        : RtsI18n.zhEn("待扫描或补料", "Needs scan or inputs"))
                        + RtsI18n.zhEn(" · 阶段 0/" + stg + " · 点击启动全部", " · Stage 0/" + stg + " · Click Run Queue");
            } else {
                heroSub = RtsI18n.zhEn("点击两侧 NEI 物品，或前往队列与蓝图库下单", "Click NEI items or open Queue / Blueprints to start");
            }

            int badgeX = x + leftW - 56;
            int badgeY = curY + 14;
            LiquidGlassRenderer.drawRoundedRect(badgeX, badgeY, 42, 42, 10.0,
                    isRunning ? pal.accent : ((jobPaused || topQueue != null) ? pal.trmWarn() : pal.trmChipNeutralBg()));
            if (topQueue != null && topQueue.iconStack != null) {
                LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, topQueue.iconStack, badgeX + 9, badgeY + 9);
            } else {
                RtsTrueTypeFont fBg = RtsTrueTypeFont.bold(15.0f);
                fBg.drawCentered(isRunning ? RtsI18n.zhEn("产", "GO") : (jobPaused ? RtsI18n.zhEn("暂", "II") : "GT"),
                        badgeX + 21, badgeY + 21 - fBg.height() * 0.5,
                        (isRunning || jobPaused || topQueue != null) ? pal.onAccent() : pal.muted);
            }

            int heroTxtMax = Math.max(80, leftW - 76);
            fBig.draw(fBig.trim(heroTitle, heroTxtMax), x + 14, curY + 36, pal.ink);
            fSub.draw(fSub.trim(heroSub, heroTxtMax), x + 14, curY + 59, pal.muted);
            ui.drawProgressBar(x + 14, curY + 79, leftW - 28, 6, heroProg, jobPaused ? pal.trmWarn() : pal.accent);

            int lbY = curY + 98;
            int lbGap = 6;
            int lbAvail = leftW - 28 - lbGap * 3;
            boolean compactHeroBtns = leftW < 365;
            int lb1, lb2, lb3, lb4;
            String runLbl, treeLbl, bpLbl;
            if (compactHeroBtns) {
                lb1 = Math.max(82, lbAvail * 33 / 100);
                lb2 = Math.max(54, lbAvail * 22 / 100);
                lb3 = Math.max(54, lbAvail * 22 / 100);
                lb4 = Math.max(50, lbAvail - lb1 - lb2 - lb3);
                runLbl = jobPaused ? RtsI18n.zhEn("继续", "Resume") : (isRunning ? RtsI18n.zhEn("暂停", "Pause") : RtsI18n.zhEn("执行队列", "Run"));
                treeLbl = RtsI18n.zhEn("配方树", "Tree");
                bpLbl = RtsI18n.zhEn("蓝图库", "Plans");
            } else {
                lb1 = Math.min(112, lbAvail * 30 / 100);
                lb2 = Math.min(92, lbAvail * 24 / 100);
                lb3 = Math.min(104, lbAvail * 26 / 100);
                lb4 = Math.max(66, lbAvail - lb1 - lb2 - lb3);
                runLbl = jobPaused ? RtsI18n.zhEn("继续任务", "Resume") : (isRunning ? RtsI18n.zhEn("暂停任务", "Pause") : RtsI18n.zhEn("执行队列", "Run Queue"));
                treeLbl = RtsI18n.zhEn("合成配方树", "Recipe Tree");
                bpLbl = RtsI18n.zhEn("蓝图与Planner", "Blueprints");
            }
            ui.drawIconTextButton(x + 14, lbY, lb1, 30, isRunning ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY,
                    runLbl, "primary", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (job.active || TaskManager.get().isAutoControlActive()) {
                                String msg = TaskManager.get().togglePauseOrStopFromHotkey();
                                if (msg != null && !msg.isEmpty()) showToast(msg);
                            } else {
                                showToast(RtsUiApi.crafting().startQueueAll().message);
                            }
                            refreshSnapshotsIfNeeded(true);
                        }
                    }, null);
            ui.drawIconTextButton(x + 14 + lb1 + lbGap, lbY, lb2, 30, null, treeLbl, "ghost", mx, my, new Runnable() {
                @Override public void run() { craftSubTab = "tree"; navigate(Route.CRAFTING); }
            }, null);
            ui.drawIconTextButton(x + 14 + lb1 + lb2 + lbGap * 2, lbY, lb3, 30, null, bpLbl, "ghost", mx, my, new Runnable() {
                @Override public void run() { navigate(Route.BLUEPRINTS); }
            }, null);
            ui.drawIconTextButton(x + 14 + lb1 + lb2 + lb3 + lbGap * 3, lbY, lb4, 30, RtsIcons.Icon.AI_SPARK, "AI", "ghost", mx, my, new Runnable() {
                @Override public void run() { navigate(Route.AI); }
            }, null);

            // 右侧核心卡片：四通道实时工作流监控
            ui.drawCard(rightX, curY, rightW, heroH, false);
            ui.drawChip(this.fontRendererObj, rightX + 14, curY + 12,
                    RtsI18n.zhEn("四通道实时工作流 · Workflow", "4-Channel Live Workflow"), "ok");
            String lookedDisp = (cachedLookedBlockName == null || cachedLookedBlockName.isEmpty())
                    ? RtsI18n.zhEn("无", "None") : cachedLookedBlockName;
            String lookStr = RtsI18n.zhEn("准星：", "Target: ") + lookedDisp;
            int lookMaxW = Math.max(60, rightW - 210);
            String lookTrim = fSub.trim(lookStr, lookMaxW);
            fSub.draw(lookTrim, rightX + rightW - 14 - fSub.width(lookTrim), curY + 15, pal.muted);

            int tileGap = 8;
            int tileW = (rightW - 28 - tileGap) / 2;
            int tileH = 26;
            int tRow1Y = curY + 40;
            int tRow2Y = curY + 70;
            String specState = gs.cropsActive
                    ? RtsI18n.zhEn("农田运行", "Crops")
                    : (gs.beesActive ? RtsI18n.zhEn("养蜂中", "Bees")
                    : (gs.tc4Busy ? RtsI18n.zhEn("TC4求解", "TC4") : RtsI18n.zhEn("就绪", "Ready")));
            String minerVal = gs.oreMinerActive
                    ? (oreSt.minerStatus.isEmpty() ? RtsI18n.zhEn("挖矿中", "Mining") : oreSt.minerStatus)
                    : RtsI18n.zhEn("待机", "Idle");
            drawWorkflowTile(rightX + 14, tRow1Y, tileW, tileH, RtsI18n.zhEn("幽灵投影", "Projections"),
                    gs.queuedProjections + " (" + (cachedAutoBuild ? RtsI18n.zhEn("自建开", "Auto") : RtsI18n.zhEn("停", "Off")) + ")", pal, fSub, fMono);
            drawWorkflowTile(rightX + 14 + tileW + tileGap, tRow1Y, tileW, tileH, RtsI18n.zhEn("安全拆除", "Demolish"),
                    gs.queuedDemolitions + RtsI18n.zhEn(" (防3x3)", " (1x1 Safe)"), pal, fSub, fMono);
            drawWorkflowTile(rightX + 14, tRow2Y, tileW, tileH, RtsI18n.zhEn("种子挖矿", "Ore Miner"), minerVal, pal, fSub, fMono);
            drawWorkflowTile(rightX + 14 + tileW + tileGap, tRow2Y, tileW, tileH, RtsI18n.zhEn("农/蜂/TC4", "Crops/Bees"), specState, pal, fSub, fMono);

            int rbY = curY + 98;
            ui.drawIconTextButton(rightX + 14, rbY, 114, 30, RtsIcons.Icon.CUBE_3D,
                    RtsI18n.zhEn("进入 3D 建造", "3D Builder"), "primary", mx, my, new Runnable() {
                @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
            }, null);
            ui.drawIconTextButton(rightX + 136, rbY, 96, 30, RtsIcons.Icon.WORLD,
                    RtsI18n.zhEn("世界导航", "World Nav"), "ghost", mx, my, new Runnable() {
                @Override public void run() { navigate(Route.WORLD); }
            }, null);
            curY += heroH + 8;

            // ---- 第 4 栏：4 张可点击统计指标卡片（1:1 Web 预览版） ----
            int sGap = 10;
            int sW = (cwArea - sGap * 3) / 4;
            drawWebStatCard(x, curY, sW, statH,
                    RtsI18n.zhEn("AI 指挥官 & HTTP", "AI Commander & HTTP"),
                    gs.aiLocalServerRunning ? (":" + gs.aiLocalServerPort) : RtsI18n.zhEn("已停", "Off"),
                    RtsI18n.zhEn("26 项工具 · " + (gs.aiBusy ? "执行中" : "就绪"), "26 Tools · " + (gs.aiBusy ? "Busy" : "Ready")),
                    Route.AI, pal, mx, my);
            drawWebStatCard(x + (sW + sGap), curY, sW, statH,
                    RtsI18n.zhEn("蓝图库 & Planner", "Blueprints & Planner"),
                    RtsI18n.zhEn(cachedBpCount + " 蓝图 / " + cachedPlannerCount + " 链",
                            cachedBpCount + " BP / " + cachedPlannerCount + " Plans"),
                    RtsI18n.zhEn("采集 · 清点缺料 · 一键投射", "Capture · BOM · 3D Project"),
                    Route.BLUEPRINTS, pal, mx, my);
            drawWebStatCard(x + (sW + sGap) * 2, curY, sW, statH,
                    RtsI18n.zhEn("站点 & 箱子名单", "Stations & Storage"),
                    RtsI18n.zhEn(gs.stationCount + " 站 / " + gs.readableStorageCount + " 箱",
                            gs.stationCount + " Stn / " + gs.readableStorageCount + " Box"),
                    RtsI18n.zhEn("模式: " + formatStorageFilterMode(storageCfg.mode) + " · " + (gs.hasAe2WirelessTerminal ? "AE2直连" : "本地"),
                            "Mode: " + formatStorageFilterMode(storageCfg.mode) + " · " + (gs.hasAe2WirelessTerminal ? "AE2" : "Local")),
                    Route.STORAGE, pal, mx, my);
            drawWebStatCard(x + (sW + sGap) * 3, curY, sW, statH,
                    RtsI18n.zhEn("特色与产线", "Lines & Special"),
                    RtsI18n.zhEn(cachedEnabledLineCount + " 产线 · " + cachedVeinCount + " 矿脉",
                            cachedEnabledLineCount + " Lines · " + cachedVeinCount + " Veins"),
                    RtsI18n.zhEn("ESP:" + (oreSt.espEnabled ? oreSt.espStyle.displayLabel() : "关") + " · 匠魂就绪",
                            "ESP:" + (oreSt.espEnabled ? oreSt.espStyle.displayLabel() : "Off") + " · TiC Ready"),
                    Route.SPECIAL, pal, mx, my);
            curY += statH + 10;

            // ---- 第 5 栏：设施分布环形图 + 3 项子系统实时快捷开关 ----
            String goLink = RtsI18n.zhEn("进入站点与产线 →", "Stations & Lines →");
            int goW = (int) Math.ceil(fSub.width(goLink)) + 8;
            fSecTitle.draw(fSecTitle.trim(
                    RtsI18n.zhEn("基地设施分布与子系统快捷控制", "Base Facility Breakdown & Quick Controls"),
                    Math.max(100, cwArea - goW - 12)), x, curY, pal.ink);
            fSub.draw(goLink, x + cwArea - goW, curY + 2, pal.trmAccentText());
            ui.addHit(x + cwArea - goW - 4, curY - 2, goW + 8, 22, new Runnable() {
                @Override public void run() { navigate(Route.STORAGE); }
            });
            curY += bottomTitleH + 4;

            // 左侧卡片：2x Hi-DPI 抗锯齿多段环形图 + 4 行图例
            ui.drawCard(x, curY, leftW, bottomCardsH, false);
            int storageCnt = gs.readableStorageCount;
            int gtSingle = cachedGtSingleCount;
            int gtMulti = cachedGtMultiCount;
            int lineCnt = cachedEnabledLineCount;
            int totalFac = storageCnt + gtSingle + gtMulti + lineCnt;

            int ringSz = Math.min(118, Math.max(92, leftW / 3));
            int ringX = x + 18;
            int ringY = curY + (bottomCardsH - ringSz) / 2;
            int[] segVals = { storageCnt, gtSingle, gtMulti, lineCnt };
            int[] segCols = { pal.accent, pal.trmOk(), pal.trmWarn(), pal.trmDanger() };
            LiquidGlassRenderer.drawDonutRing(ringX, ringY, ringSz, 14.0,
                    RtsTheme.withAlpha(pal.muted, 0.22f), segVals, segCols);

            RtsTrueTypeFont fRingNum = RtsTrueTypeFont.bold(15.0f);
            RtsTrueTypeFont fRingSub = RtsTrueTypeFont.regular(10.0f);
            fRingNum.drawCentered(RtsI18n.zhEn(totalFac + " 设施", totalFac + " Total"),
                    ringX + ringSz * 0.5, ringY + ringSz * 0.5 - 12, pal.ink);
            fRingSub.drawCentered(RtsI18n.zhEn("可读仓储 " + storageCnt, "Storage " + storageCnt),
                    ringX + ringSz * 0.5, ringY + ringSz * 0.5 + 4, pal.muted);

            int legX = ringX + ringSz + 20;
            int legW = Math.max(80, (x + leftW - 16) - legX);
            String[][] legend = {
                    { RtsI18n.zhEn("可读仓储 / AE2", "Readable Storage / AE2"), RtsI18n.zhEn(storageCnt + " 容器", String.valueOf(storageCnt)) },
                    { RtsI18n.zhEn("格雷单机工作站", "GT Singleblocks"), RtsI18n.zhEn(gtSingle + " 台", String.valueOf(gtSingle)) },
                    { RtsI18n.zhEn("多方块控制器", "GT Multiblocks"), RtsI18n.zhEn(gtMulti + " 座", String.valueOf(gtMulti)) },
                    { RtsI18n.zhEn("已启用自定义产线", "Enabled Prod. Lines"), RtsI18n.zhEn(lineCnt + " 条", String.valueOf(lineCnt)) }
            };
            int legStartY = curY + (bottomCardsH - 4 * 28) / 2;
            for (int i = 0; i < 4; i++) {
                int ly = legStartY + i * 28;
                LiquidGlassRenderer.drawRoundedRect(legX, ly + 8, 8, 8, 4.0, segCols[i]);
                int cntW = (int) Math.ceil(fMono.width(legend[i][1])) + 6;
                fReg.draw(fReg.trim(legend[i][0], Math.max(40, legW - cntW - 14)), legX + 14, ly + 4, pal.ink);
                fMono.draw(legend[i][1], legX + legW - cntW + 4, ly + 5, pal.muted);
            }

            // 右侧卡片：3 行真实可交互子系统快捷开关
            ui.drawCard(rightX, curY, rightW, bottomCardsH, false);
            int rowH = bottomCardsH / 3;
            int txtMax = Math.max(80, rightW - 78);

            // 开关 1：OreSim 3D 地质雷达透视 ESP
            int r0Y = curY;
            fBold.draw(fBold.trim(RtsI18n.zhEn("矿脉 / 油田 3D 雷达透视", "Ore Vein & Oilfield 3D Radar ESP"), txtMax), rightX + 16, r0Y + 9, pal.ink);
            String espSub = RtsI18n.zhEn(
                    oreSt.espRangeBlocks + " 格内已锁定 " + cachedVeinCount + " 处矿脉 · "
                            + (oreSt.espEnabled ? oreSt.espStyle.displayLabel() : "已关闭"),
                    cachedVeinCount + " veins within " + oreSt.espRangeBlocks + "m · "
                            + (oreSt.espEnabled ? oreSt.espStyle.displayLabel() : "Disabled"));
            fSub.draw(fSub.trim(espSub, txtMax), rightX + 16, r0Y + 26, pal.muted);
            ui.drawSwitch("home_sw_esp", rightX + rightW - 56, r0Y + (rowH - 20) / 2, oreSt.espEnabled, new Runnable() {
                @Override
                public void run() {
                    boolean next = !RtsUiApi.oresim().getStatus().espEnabled;
                    RtsUiApi.oresim().setEspEnabled(next);
                    lastSnapshotMs = 0L;
                    String styleDisp = RtsUiApi.oresim().getStatus().espStyle.displayLabel();
                    showToast(next
                            ? RtsI18n.zhEn("已开启矿脉 3D 雷达透视 (" + styleDisp + ")", "Enabled Ore 3D Radar ESP (" + styleDisp + ")")
                            : RtsI18n.zhEn("已关闭矿脉 3D 雷达透视", "Disabled Ore 3D Radar ESP"));
                }
            });
            LiquidGlassRenderer.drawRoundedRect(rightX + 14, r0Y + rowH, rightW - 28, 1.0, 0.5, pal.trmHairline());

            // 开关 2：CropsNH 自动育种与杂交
            int r1Y = curY + rowH;
            fBold.draw(fBold.trim(RtsI18n.zhEn("CropsNH 农田自动杂交托管", "CropsNH Auto-Breeding & Harvest"), txtMax), rightX + 16, r1Y + 9, pal.ink);
            CropsFarmZone firstZone = cropSt.active ? cropSt.activeZone : RtsUiApi.crops().getZone(extraPages.cropSelection().main);
            String zLabel = firstZone != null
                    ? ((firstZone.name != null && !firstZone.name.trim().isEmpty()) ? firstZone.name.trim() : firstZone.id)
                    : RtsI18n.zhEn("未划区", "No Zone");
            String cropSub = RtsI18n.zhEn(
                    "区域 [" + zLabel + "] · " + (cropSt.active ? ("运行中 · " + cropSt.statusText) : "待机（点开关启动）"),
                    "Zone [" + zLabel + "] · " + (cropSt.active ? ("Running · " + cropSt.statusText) : "Idle (toggle to start)"));
            fSub.draw(fSub.trim(cropSub, txtMax), rightX + 16, r1Y + 26, pal.muted);
            ui.drawSwitch("home_sw_crops", rightX + rightW - 56, r1Y + (rowH - 20) / 2, cropSt.active, new Runnable() {
                @Override
                public void run() {
                    CropsUiApi crApi = RtsUiApi.crops();
                    if (crApi.getStatus().active) {
                        crApi.stop();
                        showToast(RtsI18n.zhEn("已停止 CropsNH 农田自动杂交", "Stopped CropsNH auto-breeding"));
                    } else {
                        if (extraPages.cropSelection().target.isEmpty() || firstZone == null) {
                            extraPages.specialTab = "crops";
                            navigate(Route.SPECIAL);
                            showToast("请先选择目标作物和主田");
                        } else {
                            extraPages.startSelectedFarm(LiquidCommanderScreen.this::showToast);
                        }
                    }
                    refreshSnapshotsIfNeeded(true);
                }
            });
            LiquidGlassRenderer.drawRoundedRect(rightX + 14, r1Y + rowH, rightW - 28, 1.0, 0.5, pal.trmHairline());

            // 开关 3：全息投影自动建造 + AE2 直连拉料
            int r2Y = curY + rowH * 2;
            fBold.draw(fBold.trim(RtsI18n.zhEn("幽灵投影自动建造与 AE2 直拉", "Ghost Projection Auto-Build & AE2 Pull"), txtMax), rightX + 16, r2Y + 9, pal.ink);
            fSub.draw(fSub.trim(RtsI18n.zhEn("幽灵投影就绪时自动补齐单/多方块", "Auto-places singleblocks & multiblocks when projected"), txtMax), rightX + 16, r2Y + 26, pal.muted);
            ui.drawSwitch("home_sw_autobuild", rightX + rightW - 56, r2Y + (rowH - 20) / 2, cachedAutoBuild, new Runnable() {
                @Override
                public void run() {
                    boolean next = RtsUiApi.projection().toggleAutoBuild();
                    showToast(next
                            ? RtsI18n.zhEn("已开启幽灵投影自动建造", "Enabled Ghost Projection Auto-Build")
                            : RtsI18n.zhEn("已暂停幽灵投影自动建造", "Paused Ghost Projection Auto-Build"));
                    refreshSnapshotsIfNeeded(true);
                }
            });

            if (totalH > h) {
                ui.drawThinScrollBar(x + w - 5, y + 2, h - 4, scrollSteps, visSteps, totalSteps);
            }
        } finally {
            LiquidGlassRenderer.popClip();
        }
    }

    private void drawWorkflowTile(int x, int y, int w, int h, String label, String val,
                                  RtsTheme.Palette pal, RtsTrueTypeFont fSub, RtsTrueTypeFont fMono) {
        ui.drawRow(x, y, w, h, false, false);
        int vw = (int) Math.ceil(fMono.width(val)) + 8;
        fSub.draw(fSub.trim(label, Math.max(36, w - vw - 14)), x + 8, y + (h - fSub.height()) * 0.5, pal.muted);
        fMono.draw(fMono.trim(val, Math.max(32, w / 2)), x + w - Math.min(vw, w / 2) - 4, y + (h - fMono.height()) * 0.5, pal.ink);
    }

    private void drawWebStatCard(int x, int y, int w, int h, String label, String val, String sub,
                                 final Route target, RtsTheme.Palette pal, int mx, int my) {
        boolean hov = mx >= x && mx < x + w && my >= y && my < y + h;
        ui.drawCard(x, y, w, h, hov);
        RtsTrueTypeFont fLbl = RtsTrueTypeFont.regular(11.0f);
        RtsTrueTypeFont fVal = RtsTrueTypeFont.bold(17.0f);
        if (fVal.width(val) > (w - 22)) {
            fVal = RtsTrueTypeFont.bold(14.5f);
        }
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        fLbl.draw(fLbl.trim(label, w - 22), x + 11, y + 9, pal.muted);
        fVal.draw(fVal.trim(val, w - 22), x + 11, y + 27, pal.ink);
        fSub.draw(fSub.trim(sub, w - 22), x + 11, y + h - 20, pal.muted);
        ui.addHit(x, y, w, h, new Runnable() {
            @Override public void run() { navigate(target); }
        });
    }

    // ======================== 路由 2：AI 指挥官 ========================

    private void renderAi(int x, int y, int w, int h, int mx, int my) {
        final AiUiApi ai = RtsUiApi.ai();
        AiUiApi.AiStateSnapshot st = cachedAiState != null ? cachedAiState : ai.getState();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(fTitle.trim(RtsI18n.zhEn("AI 指挥官 · AiUiApi", "AI Commander · AiUiApi"), Math.max(120, w - 198)), x, y, pal.ink);
        AiUiApi.AiConfigSnapshot aiCfg = cachedAiConfig != null ? cachedAiConfig : ai.getConfig();
        String aiSub = RtsI18n.zhEn(
                "状态：" + (st.busy ? "执行中" : "就绪")
                        + " · 模型：" + (aiCfg.model.isEmpty() ? "未配置" : aiCfg.model)
                        + " · 本地 HTTP：" + (st.localServerRunning ? ("127.0.0.1:" + st.localServerPort) : "已停止"),
                "Status: " + (st.busy ? "Busy" : "Ready")
                        + " · Model: " + (aiCfg.model.isEmpty() ? "Unset" : aiCfg.model)
                        + " · Local HTTP: " + (st.localServerRunning ? ("127.0.0.1:" + st.localServerPort) : "Stopped"));
        ui.drawIconTextButton(x + w - 186, y + 2, 92, 28, RtsIcons.Icon.BOLT,
                RtsI18n.zhEn("测试连接", "Test API"), "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                ai.testConnectionAsync(new Consumer<UiActionResult>() {
                    @Override public void accept(UiActionResult res) { showToast(res.message); }
                });
                showToast(RtsI18n.zhEn("正在测试 API 连通性...", "Testing API connection..."));
            }
        }, null);
        ui.drawIconTextButton(x + w - 88, y + 2, 88, 28, RtsIcons.Icon.CLOSE,
                RtsI18n.zhEn("清空对话", "Clear"), "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                ai.clearConversation();
                lastAiMsgCount = 0;
                lastSnapshotMs = 0L;
                showToast(RtsI18n.zhEn("已清空 AI 对话记录", "Cleared AI chat history"));
            }
        }, null);
        fSub.draw(fSub.trim(aiSub, Math.max(120, w - 198)), x, y + 25, pal.muted);

        int by = y + 48;
        int bh = h - 48;
        int leftW = (int) (w * 0.55);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // 左侧：多行自动折行且自动滚底的对话记录 + 快捷指令胶囊 + 提示词输入框
        ui.drawCard(x, by, leftW, bh, false);
        fBold.draw(RtsI18n.zhEn("自然语言指挥对话", "Natural Language Command Chat"), x + 16, by + 12, pal.ink);
        ui.drawChip(this.fontRendererObj, x + leftW - 84, by + 10,
                st.busy ? RtsI18n.zhEn("执行中", "Running") : RtsI18n.zhEn("26 工具", "26 Tools"),
                st.busy ? "accent" : "ok");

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
                List<String> lines = fReg.wrap(body.isEmpty() ? RtsI18n.zhEn("(空消息)", "(Empty message)") : body, wrapMaxW, 8);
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
                    int ly = myY + 20;
                    for (String ln : lines) {
                        fReg.draw(ln, x + 22, ly, pal.ink);
                        ly += lineH;
                    }
                }
                myY += bH + 6;
            }
            if (msgs.isEmpty()) {
                List<String> emptyLines = fSub.wrap(
                        RtsI18n.zhEn("点击下方快捷指令或直接输入自然语言，支持多轮 Function Calling 自动调用 26 项纯客户端工具。",
                                "Click a quick prompt below or type natural language. Supports multi-turn Function Calling across 26 pure-client tools."),
                        leftW - 36, 3);
                int ey = chatTop + 12;
                for (String ln : emptyLines) {
                    fSub.draw(ln, x + 16, ey, pal.muted);
                    ey += 16;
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
                RtsI18n.zhEn("扫描站点", "Scan Base"),
                RtsI18n.zhEn("清点缺料", "Check Missing"),
                RtsI18n.zhEn("查附近矿脉", "Nearby Veins")
        };
        final String[] quickPrompts = {
                RtsI18n.zhEn("扫描基地站点与箱子", "Scan nearby base stations and storage chests"),
                RtsI18n.zhEn("清点队列缺料", "Check missing materials in the production queue"),
                RtsI18n.zhEn("查询附近 GTNH 矿脉", "Find nearby GTNH ore veins")
        };
        int qpGap = 6;
        int qpW = (leftW - 28 - qpGap * 2) / 3;
        for (int i = 0; i < quickPrompts.length; i++) {
            final String qp = quickPrompts[i];
            ui.drawIconTextButton(x + 14 + i * (qpW + qpGap), quickY, qpW, 26, null, quickLabels[i], "ghost", mx, my, new Runnable() {
                @Override public void run() { lastSnapshotMs = 0L; showToast(ai.sendMessage(qp).message); }
            }, null);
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
        ui.drawTextInputWithIcon(inAiPrompt, x + 14, by + bh - 44, leftW - 110, 34, RtsIcons.Icon.AI_SPARK);
        ui.drawIconTextButton(x + leftW - 88, by + bh - 44, 74, 34, st.busy ? RtsIcons.Icon.STOP : RtsIcons.Icon.PLAY,
                st.busy ? RtsI18n.zhEn("取消", "Stop") : RtsI18n.zhEn("发送", "Send"),
                st.busy ? "danger" : "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (ai.getState().busy) {
                            ai.cancelCurrentRequest();
                            lastSnapshotMs = 0L;
                            showToast(RtsI18n.zhEn("已取消 AI 任务", "Cancelled AI request"));
                        } else {
                            inAiPrompt.onEnter.run();
                        }
                    }
                }, null);

        // 右侧：模型配置 / 26 项工具集 / 本地 HTTP 服务 TRM-UI 水平滑动分段控制器
        ui.drawCard(rightX, by, rightW, bh, false);
        final String[] aiTabs = { "config", "tools", "http" };
        String[] aiTabLabels = {
                RtsI18n.zhEn("模型配置", "LLM Config"),
                RtsI18n.zhEn("26 工具", "26 Tools"),
                RtsI18n.zhEn("HTTP 接口", "HTTP API")
        };
        int aiTabIdx = "tools".equals(aiSubTab) ? 1 : ("http".equals(aiSubTab) ? 2 : 0);
        ui.drawSegmentControl("ai_subtab", rightX + 12, by + 12, rightW - 24, 32, aiTabLabels, null, aiTabIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { aiSubTab = aiTabs[idx]; }
        });

        int ry = by + 54;
        if ("config".equals(aiSubTab)) {
            final List<AiProviderPreset> presets = !cachedAiPresets.isEmpty() ? cachedAiPresets : ai.getProviderPresets();
            List<LiquidWidgets.MenuOption> presetOpts = new ArrayList<>();
            String curPresetLbl = RtsI18n.zhEn("快速套用厂商预设", "Apply Provider Preset");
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
            fSub.draw(RtsI18n.zhEn("模型名称 Model", "Model Name"), rightX + 14, ry, pal.muted);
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
                    RtsI18n.zhEn("手动执行选中工具", "Run Selected Tool"), "primary", mx, my, new Runnable() {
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
            fSub.draw(RtsI18n.zhEn("本地端口（如 25575，供外部 Agent 接入）", "Local Port (e.g. 25575, for external agents)"), rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inHttpPort, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 58;
            fSub.draw(RtsI18n.zhEn("Bearer Token（留空=本地免密）", "Bearer Token (blank = no auth on localhost)"), rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inHttpToken, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 62;
            ui.drawIconTextButton(rightX + 14, ry, rightW - 28, 34, RtsIcons.Icon.BOLT,
                    st.localServerRunning
                            ? RtsI18n.zhEn("停止本地接口 (:" + st.localServerPort + ")", "Stop Local HTTP API (:" + st.localServerPort + ")")
                            : RtsI18n.zhEn("启动本地 HTTP 自动化接口", "Start Local HTTP Automation API"),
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

    private void renderCrafting(int x, int y, int w, int h, int mx, int my) {
        final CraftingUiApi cr = RtsUiApi.crafting();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        int lockWidth = 112;
        boolean locked = AutoInputGuard.watchLocked;
        String lockLabel = locked ? RtsI18n.zhEn("挂机锁定 · 开", "AFK lock · On")
                : RtsI18n.zhEn("挂机锁定 · 关", "AFK lock · Off");
        if (ui.drawIconTextButton(x + w - lockWidth, y, lockWidth, 28, null, lockLabel,
                locked ? "on" : "ghost", mx, my, () -> AutoInputGuard.setWatchLocked(!AutoInputGuard.watchLocked), null)) {
            ui.deferTooltip(RtsI18n.zhEn("锁住角色操作，切出游戏后继续生产。再次点击或按 Ctrl+Shift+U 解锁。",
                    "Lock player controls to keep crafting in the background. Click again or press Ctrl+Shift+U to unlock."), mx, my);
        }
        int headerWidth = Math.max(0, w - lockWidth - 8);
        fTitle.draw(fTitle.trim(RtsI18n.zhEn("自动合成、库存检索与生产队列", "Auto-Crafting, Stock & Production Queue"), headerWidth), x, y, pal.ink);
        fSub.draw(fSub.trim(RtsI18n.zhEn("左键点击或直接拖入右侧 GTNH 2.9.0 NEI 物品即可加入多阶段自动生产队列",
                "Left-click or drag items from GTNH NEI to enqueue multi-stage auto-crafting"), headerWidth), x, y + 25, pal.muted);

        int ty = y + 48;
        final String[] craftTabs = { "queue", "tree", "search", "pinned" };
        String[] craftLabels = {
                RtsI18n.zhEn("生产队列 (" + cachedQueueEntries.size() + ")", "Queue (" + cachedQueueEntries.size() + ")"),
                RtsI18n.zhEn("合成配方树", "Recipe Tree"),
                RtsI18n.zhEn("搜索与库存", "Search & Stock"),
                RtsI18n.zhEn("收藏与钉选 (" + NeiFavoriteRecipes.savedRecipes().size() + ")", "Favorites & Pins (" + NeiFavoriteRecipes.savedRecipes().size() + ")")
        };
        int craftIdx = "tree".equals(craftSubTab) ? 1 : ("search".equals(craftSubTab) ? 2 : ("pinned".equals(craftSubTab) ? 3 : 0));
        ui.drawTabs("craft_tabs", x, ty, w, 34, craftLabels, craftIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { craftSubTab = craftTabs[idx]; stageScroll = 0; }
        });

        int by = ty + 42;
        if ("queue".equals(craftSubTab)) {
            ui.drawIconTextButton(x, by, 114, 32, RtsIcons.Icon.PLAY,
                    RtsI18n.zhEn("启动全部", "Start All"), "primary", mx, my, new Runnable() {
                @Override public void run() { showToast(cr.startQueueAll().message); lastSnapshotMs = 0L; }
            }, null);
            ui.drawIconTextButton(x + 122, by, 114, 32, RtsIcons.Icon.RESUME,
                    RtsI18n.zhEn("重扫规划", "Replan All"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    cr.requestQueuePreview(true);
                    int qCnt = cr.getQueueEntries().size();
                    lastSnapshotMs = 0L;
                    showToast(RtsI18n.zhEn("正在扫描工作站并规划 " + qCnt + " 项队列",
                            "Scanning stations and planning " + qCnt + " queued items"));
                }
            }, null);
            ui.drawIconTextButton(x + 244, by, 114, 32, RtsIcons.Icon.STORAGE,
                    RtsI18n.zhEn("整理存仓", "Deposit All"), "ghost", mx, my, new Runnable() {
                @Override public void run() { showToast(cr.depositSurplusToChest(6).message); lastSnapshotMs = 0L; }
            }, null);
            ui.drawIconTextButton(x + w - 92, by, 92, 32, RtsIcons.Icon.CLOSE,
                    RtsI18n.zhEn("清空队列", "Clear All"), "danger", mx, my, new Runnable() {
                @Override
                public void run() {
                    cr.clearQueue();
                    lastSnapshotMs = 0L;
                    showToast(RtsI18n.zhEn("已清空生产队列", "Cleared production queue"));
                }
            }, null);

            List<CraftingUiApi.QueueEntrySnapshot> entries = cachedQueueEntries;
            int ry = by + 44;
            int listH = Math.max(60, (y + h) - ry);
            int rowStep = 50;
            int vis = Math.max(1, listH / rowStep);
            int qScroll = ui.registerScrollRegion("craft_queue_list", x, ry, w, listH, entries.size(), vis);
            int rowW = entries.size() > vis ? (w - 8) : w;
            for (int i = qScroll; i < entries.size() && ry + 46 <= y + h; i++) {
                final CraftingUiApi.QueueEntrySnapshot qe = entries.get(i);
                ui.drawRow(x, ry, rowW, 44, qe.selected, false);
                if (qe.iconStack != null) LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, qe.iconStack, x + 10, ry + 10);
                fBold.draw(fBold.trim(qe.displayName + "  ×" + qe.count, rowW - 260), x + 44, ry + 8, pal.ink);
                boolean planReady = qe.lastPlan != null && qe.lastPlan.success && !cr.showingPreviousSnapshot();
                int stageCnt = qe.lastPlan != null ? qe.lastPlan.stages.size() : 0;
                String detail = queueStatus(qe.lastPlan);
                if (!cr.showingPreviousSnapshot() && !cr.showPreviewLoading(qe.lastPlan) && qe.lastPlan != null) {
                    detail = planReady
                            ? RtsI18n.zhEn("规划就绪 · 共 " + stageCnt + " 阶段",
                                    "Plan ready · " + stageCnt + (stageCnt == 1 ? " stage" : " stages"))
                            : qe.lastPlan.availabilitySummary();
                }
                fSub.draw(fSub.trim(detail, Math.max(40, rowW - 244)), x + 44, ry + 25,
                        planReady && !cr.showPreviewLoading(qe.lastPlan) ? pal.trmOk() : pal.muted);
                ui.addHit(x, ry, Math.max(80, rowW - 196), 44, new Runnable() {
                    @Override public void run() { cr.setSelectedQueueIndex(qe.index); lastSnapshotMs = 0L; }
                });

                final boolean qeFluid = qe.target != null && (qe.target.isFluid() || qe.target.isSmelteryFluid());
                final int qeStep = qeFluid ? 1000 : 1;
                ui.drawIconButton(x + rowW - 186, ry + 8, 30, 28, RtsIcons.Icon.MINUS, "ghost", mx, my, new Runnable() {
                    @Override public void run() { cr.adjustQueueCount(qe.index, -qeStep); lastSnapshotMs = 0L; }
                });
                ui.drawIconButton(x + rowW - 150, ry + 8, 30, 28, RtsIcons.Icon.PLUS, "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (isShiftKeyDown()) {
                            openQuantityPicker(qe.target, qe.iconStack, null);
                        } else {
                            cr.adjustQueueCount(qe.index, qeStep);
                            lastSnapshotMs = 0L;
                        }
                    }
                });
                ui.drawIconTextButton(x + rowW - 114, ry + 8, 66, 28, RtsIcons.Icon.PLAY,
                        RtsI18n.zhEn("生产", "Run"), "primary", mx, my, new Runnable() {
                    @Override public void run() { showToast(cr.startQueueEntry(qe.index).message); lastSnapshotMs = 0L; }
                }, null);
                ui.drawIconButton(x + rowW - 42, ry + 8, 30, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { cr.removeQueueEntry(qe.entryId); lastSnapshotMs = 0L; }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, by + 44, listH, qScroll, vis, entries.size());
            if (entries.isEmpty()) {
                ui.drawCard(x, ry, w, 76, false);
                fReg.draw(fReg.trim(RtsI18n.zhEn("生产队列为空。左键点击右侧 NEI 物品栏，或在「搜索与库存」页搜索任意物品加入生产队列。",
                        "Production queue is empty. Left-click an item in NEI or add one from Search & Stock."), w - 36),
                        x + 18, ry + 28, pal.muted);
            }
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
                    && (!cr.showPreviewLoading(diagEntry.getLastPlan()) || sel == null || sel.entryId.equals(diagEntry.entryId))
                    && (sel == null || sel.lastPlan == null || sel.lastPlan.rootTree == null
                    || (sel.lastPlan.success && !diagEntry.getLastPlan().success));
            final ProductionQueue.QueueEntry effEntryObj = useDiagnostic ? diagEntry
                    : (sel == null ? null : ProductionQueue.get().findByEntryId(sel.entryId));
            ProductionPlan preview = cr.previewTree(effEntryObj);
            final boolean previewOnly = preview != null && preview.rootTree != null;
            final ProductionPlan activeTreePlan = previewOnly ? preview
                    : (useDiagnostic ? diagEntry.getLastPlan() : (sel == null ? null : sel.lastPlan));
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
            boolean showTreeControls = !failedRoute || inspectedFailedEntry != null;

            int btnCursor = x;
            ui.drawIconTextButton(btnCursor, by, 110, 30, RtsIcons.Icon.RESUME,
                    RtsI18n.zhEn("重扫并规划", "Replan All"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    cr.requestQueuePreview(true);
                    int qCnt = cr.getQueueEntries().size();
                    cachedFlatTreeRoot = null;
                    lastSnapshotMs = 0L;
                    showToast(RtsI18n.zhEn("正在扫描工作站并规划 " + qCnt + " 项队列",
                            "Scanning stations and planning " + qCnt + " queued items"));
                }
            }, null);
            btnCursor += 116;
            final CraftingUiApi.QueueEntrySnapshot targetEntry = sel;
            if (useDiagnostic) {
                ui.drawIconTextButton(btnCursor, by, 126, 30, RtsIcons.Icon.PLAY,
                        RtsI18n.zhEn("重试此缺料项", "Retry Missing"), "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        int index = ProductionQueue.get().restoreDiagnosticEntry(diagEntry);
                        if (index < 0) return;
                        UiActionResult r = cr.startQueueEntry(index);
                        showToast(r != null ? r.message : RtsI18n.zhEn("已重试规划", "Retried planning"));
                        cachedFlatTreeRoot = null;
                        lastSnapshotMs = 0L;
                    }
                }, null);
                btnCursor += 132;
                ui.drawIconTextButton(btnCursor, by, 88, 30, RtsIcons.Icon.CLOSE,
                        RtsI18n.zhEn("关闭诊断", "Dismiss"), "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        ProductionQueue.get().clearLastDiagnosticPlan();
                        cachedFlatTreeRoot = null;
                        lastSnapshotMs = 0L;
                    }
                }, null);
                btnCursor += 94;
            } else if (targetEntry != null && (previewOnly || activeTreePlan == null || activeTreePlan.success)) {
                ui.drawIconTextButton(btnCursor, by, 118, 30, RtsIcons.Icon.PLAY,
                        RtsI18n.zhEn("立即启动此项", "Start Item"), "primary", mx, my, new Runnable() {
                    @Override public void run() { showToast(cr.startQueueEntry(targetEntry.index).message); lastSnapshotMs = 0L; }
                }, null);
                btnCursor += 124;
            }

            int disabledCount = ProductionQueue.get().disabledRecipes().entries().size();
            if (disabledCount > 0) {
                ui.drawIconTextButton(btnCursor, by, 104, 30, null,
                        RtsI18n.zhEn("已禁用", "Disabled") + " (" + disabledCount + ")", "ghost", mx, my,
                        () -> openDisabledRecipes(effEntryObj, mx, my), null);
                btnCursor += 110;
            }
            // 右侧配方树筛选与分支折叠/展开按钮组
            int filterW = 128;
            int expandAllW = 78;
            int filterX = Math.max(btnCursor + 6, x + w - filterW - expandAllW - 6);
            if (showTreeControls && filterX + filterW <= x + w + 2) ui.drawIconTextButton(filterX, by, filterW, 30, null,
                    RtsI18n.zhEn("仅展开缺料分支", "Missing Only"),
                    treeMissingOnly ? "on" : "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            treeMissingOnly = !treeMissingOnly;
                            cachedFlatTreeRoot = null;
                            ui.setScrollOffset("craft_tree_nodes", 0);
                        }
                    }, null);
            if (showTreeControls && filterX + filterW + 6 + expandAllW <= x + w + 2) {
                ui.drawIconTextButton(filterX + filterW + 6, by, expandAllW, 30, null,
                        collapsedTreePaths.isEmpty()
                                ? RtsI18n.zhEn("收起次级", "Collapse")
                                : RtsI18n.zhEn("全部展开", "Expand All"),
                        "ghost", mx, my, new Runnable() {
                            @Override
                            public void run() {
                                if (collapsedTreePaths.isEmpty() && activeTreePlan != null && activeTreePlan.rootTree != null) {
                                    for (int ci = 0; ci < activeTreePlan.rootTree.children.size(); ci++) {
                                        RecipeTreeNode ch = activeTreePlan.rootTree.children.get(ci);
                                        if (ch != null && !ch.children.isEmpty()) {
                                            collapsedTreePaths.add("0/" + ci);
                                        }
                                    }
                                } else {
                                    collapsedTreePaths.clear();
                                }
                                cachedFlatTreeRoot = null;
                            }
                        }, null);
            }

            // 队列条目快速选择胶囊行，支持一键切换当前查看的配方树目标！
            int pillRowY = by + 36;
            int treeY = pillRowY;
            if (!cachedQueueEntries.isEmpty()) {
                int pxCursor = x;
                RtsTrueTypeFont fPill = RtsTrueTypeFont.bold(11.0f);
                for (int qi = 0; qi < cachedQueueEntries.size(); qi++) {
                    final CraftingUiApi.QueueEntrySnapshot qe = cachedQueueEntries.get(qi);
                    String pText = fPill.trim(qe.displayName + " ×" + qe.count, 136);
                    int pw = (int) Math.ceil(fPill.width(pText)) + 20;
                    if (pxCursor + pw > x + w) break;
                    boolean activePill = !useDiagnostic && sel != null && sel.index == qe.index;
                    ui.drawIconTextButton(pxCursor, pillRowY, pw, 26, null, pText,
                            activePill ? "on" : "ghost", mx, my, new Runnable() {
                                @Override
                                public void run() {
                                    ProductionQueue.get().clearLastDiagnosticPlan();
                                    cr.setSelectedQueueIndex(qe.index);
                                    collapsedTreePaths.clear();
                                    cachedFlatTreeRoot = null;
                                    ui.setScrollOffset("craft_tree_nodes", 0);
                                    lastSnapshotMs = 0L;
                                }
                            }, null);
                    pxCursor += pw + 6;
                }
                treeY = pillRowY + 32;
            } else {
                treeY = by + 38;
            }

            int treeH = Math.max(110, (y + h) - treeY);
            ui.drawCard(x, treeY, w, treeH, false);
            if (!previewOnly && cr.showPreviewLoading(activeTreePlan)) {
                fBold.draw(RtsI18n.zhEn("正在核对库存、工作站和配方…", "Checking inventory, stations and recipes..."),
                        x + 18, treeY + 18, pal.ink);
            } else if (activeTreePlan == null || activeTreePlan.rootTree == null) {
                fBold.draw(RtsI18n.zhEn("尚未选中可展开的规划配方树", "No Planned Recipe Tree Selected"), x + 18, treeY + 18, pal.ink);
                fSub.draw(fSub.trim(RtsI18n.zhEn("请先在「生产队列」或 NEI 栏添加目标物品，再点击上方「重扫并规划」展开多阶段依赖树。",
                        "Add a target item in Queue or NEI first, then click Replan All above to view its multi-stage dependency tree."),
                        w - 36), x + 18, treeY + 42, pal.muted);
            } else if (failedRoute && inspectedFailedEntry == null) {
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
                        () -> openDiagnosticChoices(effEntryObj, activeTreePlan.rootTree, mx, my), null);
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
                fBold.draw(fBold.trim(RtsI18n.zhEn("依赖树：", "Recipe Tree: ") + activeTreeName + " ×" + activeTreeCount + " · " + routeStatus, w - 36),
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

                    Runnable pickRecipe = () -> openRecipeChoices(effEntryObj, node, mx, my);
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
                            if (node.item != null) {
                                ItemStack st = resolveTreeIcon(node.item);
                                ProductionQueue.get().beginRecipeResolution(node.item, st);
                                NeiBridge.openRecipesFor(node.item, st);
                            }
                        }
                    }, pickRecipe);
                    ny += rowH;
                }
                if (treeMissingOnly && flat.size() == 1 && !activeTreePlan.rootTree.missing && ny + 28 <= treeY + treeH - 6) {
                    fSub.draw(fSub.trim(RtsI18n.zhEn("✓ 当前配方树无缺料分支（全部原料与前置工序均就绪，关闭「仅展开缺料分支」可查看完整树）",
                            "✓ No missing branches in this recipe tree (disable 'Missing Only' to view the full tree)"), w - 36),
                            x + 18, ny + 6, pal.trmOk());
                }
                ui.drawThinScrollBar(x + w - 12, listTop, listH, tScroll, vis, flat.size());
            }
        } else if ("search".equals(craftSubTab)) {
            ui.drawTextInputWithIcon(inCraftSearch, x, by, w - 156, 32, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + w - 146, by, 146, 32, RtsIcons.Icon.STORAGE,
                    RtsI18n.zhEn("自动巡箱建索引", "Index Chests"), "ghost", mx, my, new Runnable() {
                @Override public void run() { showToast(cr.startStorageIndex(true).message); }
            }, null);

            String sq = inCraftSearch.value.trim();
            if (sq.isEmpty() && inGlobalSearch != null && !inGlobalSearch.value.trim().isEmpty()) {
                sq = inGlobalSearch.value.trim();
            }
            long searchNow = System.currentTimeMillis();
            long searchTtl = cachedCraftSearchHits.isEmpty() ? 300L : 800L;
            if (!sq.equals(lastCraftSearchQuery) || (searchNow - lastCraftSearchMs) >= searchTtl) {
                lastCraftSearchQuery = sq;
                lastCraftSearchMs = searchNow;
                if (sq.isEmpty()) {
                    List<CraftingUiApi.StockEntry> stocks = cr.queryStock("", 64);
                    List<CraftingUiApi.ItemSearchResult> stockRows = new ArrayList<>(stocks.size());
                    for (CraftingUiApi.StockEntry se : stocks) {
                        stockRows.add(new CraftingUiApi.ItemSearchResult(se.key, false, se.count, se.count, se.iconStack));
                    }
                    cachedCraftSearchHits = stockRows;
                } else {
                    cachedCraftSearchHits = cr.searchItems(sq, 64);
                }
            }
            List<CraftingUiApi.ItemSearchResult> hits = cachedCraftSearchHits;
            int listTop = by + 44;
            int listH = Math.max(80, (y + h) - listTop);
            int rowStep = 46;
            int vis = Math.max(1, listH / rowStep);
            int sScroll = ui.registerScrollRegion("craft_search_list", x, listTop, w, listH, hits.size(), vis);
            int rowW = hits.size() > vis ? (w - 8) : w;
            int ry = listTop;
            for (int i = sScroll; i < hits.size() && ry + 42 <= y + h; i++) {
                final CraftingUiApi.ItemSearchResult it = hits.get(i);
                ui.drawRow(x, ry, rowW, 42, false, false);
                if (it.iconStack != null) LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, it.iconStack, x + 10, ry + 9);
                fBold.draw(fBold.trim(it.displayName, Math.max(80, rowW - 240)), x + 44, ry + 7, pal.ink);
                fSub.draw(RtsI18n.zhEn(
                        "当前库存：" + it.stock + " · " + (it.craftable ? "可自动合成" : (sq.isEmpty() ? "已索引库存" : "仅存储")),
                        "In Stock: " + it.stock + " · " + (it.craftable ? "Auto-Craftable" : (sq.isEmpty() ? "Indexed Stock" : "Stock Only"))),
                        x + 44, ry + 24, pal.muted);
                final boolean itFluid = it.key != null && (it.key.isFluid() || it.key.isSmelteryFluid());
                ui.drawIconTextButton(x + rowW - 170, ry + 7, 78, 28, RtsIcons.Icon.PLUS,
                        RtsI18n.zhEn("入队", "Queue"), "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (isShiftKeyDown()) {
                            int idx = cr.addToQueue(it.key, itFluid ? 1000 : 1);
                            lastSnapshotMs = 0L;
                            showToast(RtsI18n.zhEn("已加入队列 #" + (idx + 1) + "：" + it.displayName,
                                    "Queued #" + (idx + 1) + ": " + it.displayName));
                        } else {
                            openQuantityPicker(it.key, it.iconStack, null);
                        }
                    }
                }, null);
                ui.drawIconTextButton(x + rowW - 84, ry + 7, 74, 28, RtsIcons.Icon.STORAGE,
                        RtsI18n.zhEn("提取", "Fetch"), "ghost", mx, my, new Runnable() {
                    @Override public void run() { showToast(cr.fetchFromStorage(it.key, itFluid ? 1000 : 16).message); }
                }, null);
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, sScroll, vis, hits.size());
            if (hits.isEmpty()) {
                ui.drawCard(x, listTop, w, 68, false);
                fReg.draw(fReg.trim(sq.isEmpty()
                        ? RtsI18n.zhEn("当前无已索引仓储库存。请输入关键词搜索全量 GTNH 配方，或点击右上角「自动巡箱建索引」。",
                                "No indexed storage items yet. Type a keyword to search all GTNH recipes, or click Index Chests.")
                        : RtsI18n.zhEn("未找到匹配「" + sq + "」的物品或库存，请换个中英文关键词。",
                                "No items or stock matching '" + sq + "'. Try another keyword."), w - 36), x + 18, listTop + 24, pal.muted);
            }
        } else {
            List<NeiFavoriteRecipes.SavedRecipe> pinnedList = NeiFavoriteRecipes.savedRecipes();
            int listTop = by;
            int listH = Math.max(60, (y + h) - listTop);
            int rowStep = 46;
            int vis = Math.max(1, listH / rowStep);
            int pScroll = ui.registerScrollRegion("craft_pinned_list", x, listTop, w, listH, pinnedList.size(), vis);
            int rowW = pinnedList.size() > vis ? (w - 8) : w;
            int ry = listTop;
            for (int i = pScroll; i < pinnedList.size() && ry + 42 <= listTop + listH; i++) {
                NeiFavoriteRecipes.SavedRecipe favorite = pinnedList.get(i);
                ui.drawRow(x, ry, rowW, 42, false, false);
                LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, favorite.icon, x + 10, ry + 9);
                int maxTxtW = Math.max(80, rowW - 148);
                fBold.draw(fBold.trim(favorite.icon == null ? favorite.key : favorite.icon.getDisplayName(), maxTxtW), x + 42, ry + 6, pal.ink);
                fSub.draw(fSub.trim(favorite.description(), maxTxtW), x + 42, ry + 23, pal.trmAccentText());
                ui.drawIconTextButton(x + rowW - 78, ry + 7, 70, 28, RtsIcons.Icon.CLOSE,
                        RtsI18n.zhEn("移除", "Remove"), "danger", mx, my, () -> {
                            boolean removed = favorite.remove();
                            showToast(removed ? RtsI18n.zhEn("已移除配方", "Recipe removed")
                                    : RtsI18n.zhEn("收藏已变更，请重新选择", "Favorite changed; select again"));
                            lastSnapshotMs = 0L;
                        }, null);
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, pScroll, vis, pinnedList.size());
            if (pinnedList.isEmpty()) {
                ui.drawCard(x, listTop, w, 68, false);
                fReg.draw(fReg.trim(NeiFavoriteRecipes.unsupported()
                        ? RtsI18n.zhEn("当前 NEI 版本无法读取配方收藏。", "Recipe favorites are unavailable in this NEI version.")
                        : RtsI18n.zhEn("暂无配方。在 NEI 点爱心收藏，或在 RTS 配方树选择配方并钉选。",
                                "Favorite a recipe in NEI or pin one in the RTS recipe tree."),
                        w - 36), x + 18, listTop + 25, pal.muted);
            }
        }
    }

    // ======================== 路由 4：蓝图库与 GTNH Planner（1:1 Web 预览版） ========================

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
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        fTitle.draw(fTitle.trim(RtsI18n.zhEn("蓝图库与 GTNH Planner", "Blueprints & GTNH Planner"), Math.max(120, w - 310)), x, y, pal.ink);
        fSub.draw(fSub.trim(RtsI18n.zhEn("选区采集、材料清点、一键投射 3D 与产线导入",
                "3D region capture, BOM check, 1-click 3D projection & Planner import"), Math.max(120, w - 310)), x, y + 25, pal.muted);

        ui.drawIconTextButton(x + w - 296, y + 2, 146, 30, RtsIcons.Icon.CUBE_3D,
                RtsI18n.zhEn("在 3D 中收集蓝图", "Capture in 3D"), "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                Builder3DHud.setPendingBlueprintCapture(true);
                BuilderScreen.setPendingInitialTool(Builder3DHud.Tool.BLUEPRINT);
                openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS);
            }
        }, null);
        ui.drawIconTextButton(x + w - 144, y + 2, 144, 30, RtsIcons.Icon.RESUME,
                "library".equals(bpSubTab)
                        ? (BlueprintPanel.isLibraryLoading() ? RtsI18n.zhEn("读取中…", "Loading…") : RtsI18n.zhEn("刷新蓝图库", "Reload library"))
                        : RtsI18n.zhEn("刷新产线", "Reload lines"), "ghost", mx, my, () -> {
                    if ("library".equals(bpSubTab)) {
                        BlueprintPanel.reload(() -> {
                            refreshBlueprintsSnapshot();
                            showToast(BlueprintPanel.lastStatusMessage());
                        });
                    } else {
                        RtsPlannerLinePanel.get().refreshNow();
                        refreshPlannerSnapshot(true);
                        showToast(RtsI18n.zhEn("已刷新产线", "Planner refreshed"));
                    }
                }, null);

        int ty = y + 46;
        final String[] bpTabs = { "library", "planner" };
        String[] bpLabels = {
                RtsI18n.zhEn("蓝图库与材料清点 (" + cachedBpCount + ")", "Blueprint Library & BOM (" + cachedBpCount + ")"),
                RtsI18n.zhEn("GTNH Planner 产线链 (" + cachedPlannerCount + ")", "GTNH Planner Lines (" + cachedPlannerCount + ")")
        };
        int bpIdx = "planner".equals(bpSubTab) ? 1 : 0;
        ui.drawTabs("bp_main_tabs", x, ty, w, 34, bpLabels, bpIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { bpSubTab = bpTabs[idx]; }
        });

        int by = ty + 42;
        int bh = Math.max(160, (y + h) - by);

        if ("library".equals(bpSubTab)) {
            int gap = 12;
            int leftW = (int) (w * 0.44);
            int rightX = x + leftW + gap;
            int rightW = w - leftW - gap;

            // 左侧卡片：蓝图搜索框 + 可滚动蓝图库列表
            ui.drawCard(x, by, leftW, bh, false);
            ui.drawTextInputWithIcon(inBpSearch, x + 12, by + 12, leftW - 92, 30, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + leftW - 74, by + 12, 62, 30, null,
                    RtsI18n.zhEn("目录", "Folder"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlueprintPanel.openFolderForConsole(() -> showToast(BlueprintPanel.lastStatusMessage()));
                }
            }, null);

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
                LiquidGlassRenderer.drawRoundedRect(x + 18, ry + 7, 26, 26, 7.0, isSel ? pal.accent : pal.trmChipNeutralBg());
                RtsTrueTypeFont.bold(11.0f).drawCentered(RtsI18n.zhEn("蓝", "BP"), x + 31, ry + 14, isSel ? pal.onAccent() : pal.ink);
                int nameMax = Math.max(50, rowW - 84);
                fBold.draw(fBold.trim(bp.name, nameMax), x + 50, ry + 5, isSel ? pal.trmAccentText() : pal.ink);
                fSub.draw(fSub.trim(bp.formatLabel + " · " + bp.sizeText + " · " + bp.blockCount + RtsI18n.zhEn(" 格", " blks"), nameMax), x + 50, ry + 22, pal.muted);
                ui.addHit(x + 12, ry, Math.max(40, rowW - 34), 40, new Runnable() {
                    @Override
                    public void run() {
                        bpSelectedFile = bp.fileName;
                        ui.setScrollOffset("bp_mats_list", 0);
                    }
                });
                ui.drawIconButton(x + 12 + rowW - 30, ry + 8, 24, 24, RtsIcons.Icon.CLOSE,
                        "danger", mx, my, () -> askDeleteBlueprint(bp, mx, my));
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + leftW - 12, listY + 2, listH - 4, bScroll, vis, filtered.size());
            if (filtered.isEmpty()) {
                List<String> emptyLines = fSub.wrap(
                        BlueprintPanel.isLibraryLoading() ? RtsI18n.zhEn("正在读取蓝图…", "Loading blueprints…")
                        : !bq.isEmpty() ? RtsI18n.zhEn("没有匹配的蓝图，请换个关键词。", "No matches. Try another search.")
                        : RtsI18n.zhEn("暂无本地蓝图。点击右上角「在 3D 中收集蓝图」框选现有建筑，或放入 .nbt / .schematic 文件。",
                                "No local blueprints found. Click Capture in 3D above to copy a structure, or drop .nbt / .schematic files into the folder."),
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
                int fmtW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(selBp.formatLabel)) + 16;
                fBold.draw(fBold.trim(selBp.name, Math.max(60, rightW - 36 - fmtW)), rightX + 16, by + 12, pal.ink);
                ui.drawChip(this.fontRendererObj, rightX + rightW - 16 - fmtW, by + 10, selBp.formatLabel, "accent");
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

                int abY = by + 50;
                int btnAvail = Math.max(180, rightW - 32);
                boolean wide = btnAvail >= 344;
                int b1 = wide ? 84 : (btnAvail - 6) * 38 / 100;
                int b2 = wide ? (btnAvail - b1 - 12) * 56 / 100 : btnAvail - 6 - b1;
                int b3 = wide ? btnAvail - b1 - 12 - b2 : btnAvail;
                ui.drawIconTextButton(rightX + 16, abY, b1, 28, RtsIcons.Icon.RESUME,
                        RtsI18n.zhEn("旋转 90°", "Rot 90°"), "ghost", mx, my, () -> {
                            BlueprintPanel.rotateForConsole(selBp.fileName);
                            showToast(BlueprintPanel.lastStatusMessage());
                        }, null);
                ui.drawIconTextButton(rightX + 16 + b1 + 6, abY, b2, 28, RtsIcons.Icon.CUBE_3D,
                        RtsI18n.zhEn("进入 3D 预览", "Preview in 3D"), "primary", mx, my, () -> {
                            if (!BlueprintPanel.selectBlueprintForConsole(selBp.fileName)) {
                                showToast(BlueprintPanel.lastStatusMessage());
                                return;
                            }
                            Builder3DHud.setPendingBlueprintCapture(false);
                            openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS);
                        }, null);
                ui.drawIconTextButton(rightX + 16 + (wide ? b1 + b2 + 12 : 0), abY + (wide ? 0 : 34), b3, 28,
                        RtsIcons.Icon.AI_SPARK, RtsI18n.zhEn("建造准星结构", "Build target"), "ghost", mx, my,
                        () -> showToast(RtsUiApi.projection().startStructureLibAutoBuildLookedBlock(64).message), null);

                int matHeaderY = abY + (wide ? 36 : 70);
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
                fBold.draw(fBold.trim(RtsI18n.zhEn("3D 蓝图摆放与 StructureLib 全息多方块",
                        "3D Blueprint Placement & StructureLib Multiblocks"), rightW - 32), rightX + 16, by + 18, pal.ink);
                List<String> descLines = fSub.wrap(
                        RtsI18n.zhEn("在左侧选择蓝图查看材料清点，或直接对准任意 GT 多方块控制器启动全息自动建造。",
                                "Select a blueprint on the left to inspect its BOM, or look at any GT multiblock controller to auto-build via StructureLib."),
                        Math.max(80, rightW - 32), 3);
                int dy = by + 42;
                for (String ln : descLines) {
                    fSub.draw(ln, rightX + 16, dy, pal.muted);
                    dy += 16;
                }
                int btnTop = Math.max(by + 78, dy + 10);
                int b1w = Math.min(186, Math.max(110, (rightW - 40) / 2));
                int b2w = Math.min(154, Math.max(100, rightW - 40 - b1w));
                ui.drawIconTextButton(rightX + 16, btnTop, b1w, 32, RtsIcons.Icon.AI_SPARK,
                        RtsI18n.zhEn("对准星多方块自动建造", "Auto-Build Multiblock"), "primary", mx, my, new Runnable() {
                    @Override public void run() { showToast(RtsUiApi.projection().startStructureLibAutoBuildLookedBlock(64).message); }
                }, null);
                ui.drawIconTextButton(rightX + 24 + b1w, btnTop, b2w, 32, RtsIcons.Icon.BLUEPRINTS,
                        RtsI18n.zhEn("打开 3D 蓝图面板", "3D Blueprints"), "ghost", mx, my, new Runnable() {
                    @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS); }
                }, null);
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
                fBold.draw(fBold.trim(RtsI18n.zhEn("尚未读取到打开的 GTNH Planner 产线方案", "No GTNH Planner Production Lines Loaded"), Math.max(100, w - 36)), x + 18, by + 20, pal.ink);
                List<String> lines = fSub.wrap(
                        RtsI18n.zhEn("请先在 GTNH Planner 内打开或保存任意产线图，然后点击右上角「刷新蓝图/Planner」。",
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
                        RtsI18n.zhEn("全部机器加队列", "Queue Machines"), "ghost", mx, my, new Runnable() {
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
                        RtsI18n.zhEn("一键投射产线机器", "Project Line 3D"), "primary", mx, my, new Runnable() {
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

    private void renderStorage(int x, int y, int w, int h, int mx, int my) {
        final StorageUiApi st = RtsUiApi.storage();
        StorageUiApi.StorageConfigSnapshot cfg = cachedStorageCfg != null ? cachedStorageCfg : st.getConfig();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(fTitle.trim(RtsI18n.zhEn("站点与箱子读取名单 · StorageUiApi", "Stations & Storage Access · StorageUiApi"),
                Math.max(120, w - 332)), x, y, pal.ink);
        int readableBoxCnt = cachedGlobalStatus != null ? cachedGlobalStatus.readableStorageCount : cfg.readableStorageCount;
        String stSub = RtsI18n.zhEn(
                "模式：" + formatStorageFilterMode(cfg.mode) + " · 半径 " + cfg.horizontalRadius + "m · 可读箱子 " + readableBoxCnt + " 个",
                "Mode: " + formatStorageFilterMode(cfg.mode) + " · Radius " + cfg.horizontalRadius + "m · Readable Chests: " + readableBoxCnt);
        ui.drawIconTextButton(x + w - 318, y + 2, 106, 28, RtsIcons.Icon.PLUS,
                RtsI18n.zhEn("准星加白", "Whitelist"), "primary", mx, my, new Runnable() {
            @Override public void run() { showToast(st.toggleLookedBlockWhitelist().message); lastSnapshotMs = 0L; }
        }, null);
        ui.drawIconTextButton(x + w - 206, y + 2, 106, 28, RtsIcons.Icon.CLOSE,
                RtsI18n.zhEn("准星加黑", "Blacklist"), "danger", mx, my, new Runnable() {
            @Override public void run() { showToast(st.toggleLookedBlockBlacklist().message); lastSnapshotMs = 0L; }
        }, null);
        ui.drawIconTextButton(x + w - 94, y + 2, 94, 28, RtsIcons.Icon.RESUME,
                RtsI18n.zhEn("重扫站点", "Rescan"), "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                int n = RtsUiApi.crafting().scanStationsAroundPlayer();
                refreshStationsSnapshot();
                showToast(RtsI18n.zhEn("已扫描周边站点：发现 " + n + " 个", "Scanned nearby stations: " + n + " found"));
                lastSnapshotMs = 0L;
            }
        }, null);
        fSub.draw(fSub.trim(stSub, Math.max(100, w - 328)), x, y + 25, pal.muted);

        int ty = y + 48;
        final String[] storageTabs = { "filter", "stations", "lists", "diag" };
        int stCnt = cachedGlobalStatus != null ? cachedGlobalStatus.stationCount : 0;
        String[] storageLabels = {
                RtsI18n.zhEn("读取范围与策略", "Range & Policy"),
                RtsI18n.zhEn("基地站点 (" + stCnt + ")", "Stations (" + stCnt + ")"),
                RtsI18n.zhEn("白/黑/被动名单与 3D 区域", "Access Lists & 3D Regions"),
                RtsI18n.zhEn("权限诊断", "Diagnostics")
        };
        int stIdx = "stations".equals(storageSubTab) ? 1 : ("lists".equals(storageSubTab) ? 2 : ("diag".equals(storageSubTab) ? 3 : 0));
        ui.drawTabs("storage_tabs", x, ty, w, 34, storageLabels, stIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { storageSubTab = storageTabs[idx]; stageScroll = 0; }
        });

        int by = ty + 44;
        if ("filter".equals(storageSubTab)) {
            ui.drawCard(x, by, w, 260, false);
            fBold.draw(RtsI18n.zhEn("扫描范围模式（白名单 / 黑名单长方体保护生效）",
                    "Storage Scan Policy (Whitelist / Blacklist 3D regions active)"), x + 16, by + 16, pal.ink);
            final StorageAccessConfig.StorageFilterMode[] modes = StorageAccessConfig.StorageFilterMode.values();
            String[] modeLabels = new String[modes.length];
            int activeModeIdx = 0;
            for (int i = 0; i < modes.length; i++) {
                modeLabels[i] = formatStorageFilterMode(modes[i]);
                if (cfg.mode == modes[i]) activeModeIdx = i;
            }
            ui.drawSegmentControl("storage_mode", x + 16, by + 44, Math.min(480, w - 32), 34, modeLabels, null, activeModeIdx, mx, my, new IntConsumer() {
                @Override
                public void accept(int idx) {
                    st.setFilterMode(modes[idx]);
                    lastSnapshotMs = 0L;
                    showToast(RtsI18n.zhEn("已切换模式：" + formatStorageFilterMode(modes[idx]),
                            "Mode switched: " + formatStorageFilterMode(modes[idx])));
                }
            });
            fReg.draw(RtsI18n.zhEn("动态以玩家为中心限制读取半径：" + cfg.horizontalRadius + " 格",
                    "Player-centered horizontal storage scan radius: " + cfg.horizontalRadius + " blocks"),
                    x + 16, by + 94, pal.ink);
            ui.drawSlider("st_dist", x + 16, by + 114, 320, 4, 256, cfg.horizontalRadius, new java.util.function.DoubleConsumer() {
                @Override public void accept(double v) { st.setHorizontalRadius((int) Math.round(v)); lastSnapshotMs = 0L; }
            });
            String ae2WlText = RtsI18n.zhEn("白名单模式下仍允许 AE2 无线终端直连", "Allow AE2 Wireless in Whitelist mode");
            fReg.draw(ae2WlText, x + 16, by + 150, pal.ink);
            int swX = Math.max(x + 310, x + 28 + (int) Math.ceil(fReg.width(ae2WlText)));
            ui.drawSwitch("st_ae2_wl", swX, by + 146, cfg.allowAe2InWhitelistMode, new Runnable() {
                @Override public void run() { st.setAllowAe2InWhitelistMode(!cfg.allowAe2InWhitelistMode); lastSnapshotMs = 0L; }
            });

            ui.drawIconTextButton(x + 16, by + 196, 174, 34, RtsIcons.Icon.CHECK,
                    RtsI18n.zhEn("准星方块切换白名单", "Toggle Target Whitelist"), "primary", mx, my, new Runnable() {
                @Override public void run() { lastSnapshotMs = 0L; showToast(st.toggleLookedBlockWhitelist().message); }
            }, null);
            ui.drawIconTextButton(x + 202, by + 196, 174, 34, RtsIcons.Icon.CLOSE,
                    RtsI18n.zhEn("准星方块切换黑名单", "Toggle Target Blacklist"), "danger", mx, my, new Runnable() {
                @Override public void run() { lastSnapshotMs = 0L; showToast(st.toggleLookedBlockBlacklist().message); }
            }, null);
        } else if ("stations".equals(storageSubTab)) {
            final String[] stKeys = { "ALL", "GT_SINGLEBLOCK", "GT_MULTIBLOCK", "STORAGE" };
            String[] stLbls = {
                    RtsI18n.zhEn("全部站点", "All"),
                    RtsI18n.zhEn("格雷单机", "GT Single"),
                    RtsI18n.zhEn("多方块", "Multiblock"),
                    RtsI18n.zhEn("存储/AE2", "Storage/AE2")
            };
            int stFIdx = "GT_SINGLEBLOCK".equals(stationTypeFilter) ? 1
                    : ("GT_MULTIBLOCK".equals(stationTypeFilter) ? 2 : ("STORAGE".equals(stationTypeFilter) ? 3 : 0));
            ui.drawSegmentControl("station_type_filter", x, by, Math.min(420, w), 30, stLbls, null, stFIdx, mx, my, new IntConsumer() {
                @Override public void accept(int idx) { stationTypeFilter = stKeys[idx]; ui.setScrollOffset("storage_stations_list", 0); }
            });

            if (cachedStationsSorted.isEmpty() && cachedGlobalStatus != null && cachedGlobalStatus.stationCount > 0) {
                refreshStationsSnapshot();
            }
            if (cachedStationFilterVersion != cachedStationsVersion || !stationTypeFilter.equals(cachedStationFilterKey)) {
                cachedStationFilterVersion = cachedStationsVersion;
                cachedStationFilterKey = stationTypeFilter;
                List<CraftingUiApi.StationSnapshot> filteredSt = new ArrayList<>();
                for (CraftingUiApi.StationSnapshot s : cachedStationsSorted) {
                    if ("ALL".equals(stationTypeFilter) || s.type.name().equals(stationTypeFilter)) {
                        filteredSt.add(s);
                    }
                }
                cachedFilteredStations = filteredSt;
            }
            List<CraftingUiApi.StationSnapshot> stations = cachedFilteredStations;
            int listTop = by + 40;
            int listH = Math.max(80, (y + h) - listTop);
            int rowStep = 42;
            int vis = Math.max(1, listH / rowStep);
            int sScroll = ui.registerScrollRegion("storage_stations_list", x, listTop, w, listH, stations.size(), vis);
            int rowW = stations.size() > vis ? (w - 8) : w;
            int ry = listTop;
            String[] transferLabels = { RtsI18n.zhEn("默认存取", "Default"), RtsI18n.zhEn("只取不存", "Take only"),
                    RtsI18n.zhEn("只存不取", "Store only"), RtsI18n.zhEn("停用存取", "Disabled") };
            for (int i = sScroll; i < stations.size() && ry + 38 <= listTop + listH; i++) {
                final CraftingUiApi.StationSnapshot s = stations.get(i);
                boolean isVirtualAe2 = WorldStation.AE2_WIRELESS_POS.equals(s.pos) || s.pos.y < -500;
                boolean physicalStorage = s.type == StationType.STORAGE && !WorldStation.isZeroWalkVirtualStorage(s.pos);
                int transferWidth = physicalStorage ? 120 : 0;
                ui.drawRow(x, ry, rowW, 38, false, false);
                fBold.draw(fBold.trim(s.displayName + (isVirtualAe2 ? RtsI18n.zhEn(" (无线直连)", " (Wireless)") : (" (" + Math.round(s.distanceBlocks) + "m)")),
                        Math.max(40, rowW - 210 - transferWidth)), x + 14, ry + 5, pal.ink);
                String stTypeLbl = formatStationType(s.type);
                fSub.draw(fSub.trim((isVirtualAe2
                                ? RtsI18n.zhEn("虚拟无线网络 · 类型 ", "Virtual Wireless Network · Type: ")
                                : RtsI18n.zhEn("坐标 " + s.pos + " · 类型 ", "Pos " + s.pos + " · Type: ")) + stTypeLbl,
                        Math.max(40, rowW - 196 - transferWidth)), x + 14, ry + 21, pal.muted);
                if (physicalStorage) {
                    int selected = st.transferMode(s.pos).ordinal();
                    ui.drawDropdown("storage_transfer_" + s.pos, x + rowW - 290, ry + 5, 112, 28,
                            transferLabels[selected], transferLabels, selected, mx, my, idx -> {
                                st.setTransferMode(s.pos, StorageAccessConfig.TransferMode.values()[idx]);
                                showToast(s.displayName + " · " + transferLabels[idx]);
                            });
                }
                if (isVirtualAe2) {
                    ui.drawChip(this.fontRendererObj, x + rowW - 86, ry + 8, RtsI18n.zhEn("无线直连", "Wireless"), "ok");
                } else {
                    ui.drawIconTextButton(x + rowW - 170, ry + 5, 76, 28, RtsIcons.Icon.WORLD,
                            RtsI18n.zhEn("寻路", "Walk"), "ghost", mx, my, new Runnable() {
                        @Override public void run() { showToast(RtsUiApi.crafting().walkToStation(s.pos).message); }
                    }, null);
                    ui.drawIconTextButton(x + rowW - 86, ry + 5, 76, 28, RtsIcons.Icon.BOLT,
                            RtsI18n.zhEn("清机", "Clean"), "ghost", mx, my, new Runnable() {
                        @Override public void run() { showToast(RtsUiApi.crafting().cleanupMachine(s.pos).message); }
                    }, null);
                }
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, sScroll, vis, stations.size());
            if (stations.isEmpty()) {
                ui.drawCard(x, listTop, w, 68, false);
                fReg.draw(fReg.trim(RtsI18n.zhEn("暂无匹配站点。请点击右上角「重扫站点」扫描周边机器与箱子。",
                        "No matching stations. Click Rescan above to scan nearby machines and chests."), w - 32),
                        x + 16, listTop + 24, pal.muted);
            }
        } else if ("lists".equals(storageSubTab)) {
            ui.drawCard(x, by, w, 102, true);
            final String[] regKeys = { "whitelist", "blacklist", "passive" };
            String[] regLabels = {
                    RtsI18n.zhEn("白名单大区", "Whitelist Zone"),
                    RtsI18n.zhEn("黑名单屏蔽区", "Blacklist Zone"),
                    RtsI18n.zhEn("被动产线保护区", "Passive Line Zone")
            };
            int regIdx = "blacklist".equals(regKind) ? 1 : ("passive".equals(regKind) ? 2 : 0);
            int dropW = w < 580 ? 128 : 148;
            int draw3dW = w < 580 ? 148 : 176;
            int lblW = Math.max(96, w - 28 - dropW - 8 - draw3dW - 8);
            ui.drawDropdown("storage_reg_kind", x + 14, by + 11, dropW, 32, regLabels[regIdx], regLabels, regIdx, mx, my, new IntConsumer() {
                @Override public void accept(int idx) { regKind = regKeys[idx]; }
            });
            ui.drawTextInput(this.fontRendererObj, inRegLabel, x + 14 + dropW + 8, by + 11, lblW, 32);
            ui.drawIconTextButton(x + w - 14 - draw3dW, by + 11, draw3dW, 32, RtsIcons.Icon.CUBE_3D,
                    w < 580 ? RtsI18n.zhEn("3D 划定区域", "Draw in 3D") : RtsI18n.zhEn("+ 在 3D 中划定区域", "+ Draw Region in 3D"),
                    "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    RegionDrawDraft.TargetKind tk = "blacklist".equals(regKind)
                            ? RegionDrawDraft.TargetKind.STORAGE_BLACKLIST
                            : ("passive".equals(regKind)
                            ? RegionDrawDraft.TargetKind.PASSIVE_PROTECTION
                            : RegionDrawDraft.TargetKind.STORAGE_WHITELIST);
                    String lbl = inRegLabel.value.trim();
                    if (lbl.isEmpty()) {
                        lbl = "blacklist".equals(regKind)
                                ? RtsI18n.zhEn("黑名单屏蔽区", "Blacklist Zone")
                                : ("passive".equals(regKind)
                                        ? RtsI18n.zhEn("被动产线保护区", "Passive Line Zone")
                                        : RtsI18n.zhEn("白名单大区", "Whitelist Zone"));
                    }
                    RegionDrawDraft.beginStorageRegion(tk, lbl);
                    inRegLabel.value = "";
                    openBuilderScreenForRegionDraft();
                }
            }, null);

            int coordSaveW = 114;
            int cw = Math.max(80, (w - 28 - coordSaveW - 16) / 2);
            ui.drawTextInput(this.fontRendererObj, inRegC1, x + 14, by + 55, cw, 32);
            ui.drawTextInput(this.fontRendererObj, inRegC2, x + 22 + cw, by + 55, cw, 32);
            ui.drawIconTextButton(x + w - 14 - coordSaveW, by + 55, coordSaveW, 32, RtsIcons.Icon.CHECK,
                    RtsI18n.zhEn("按坐标保存", "Save Coords"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 c1 = LiquidCommanderPages.parsePos(inRegC1.value, null);
                    BlockPos3 c2 = LiquidCommanderPages.parsePos(inRegC2.value, null);
                    if (c1 == null || c2 == null) {
                        showToast(RtsI18n.zhEn("请填满两个合法坐标 (x,y,z)，或点击上方「+ 在 3D 中划定区域」手动框选",
                                "Enter two valid coordinates (x,y,z), or click + Draw Region in 3D above"));
                        return;
                    }
                    String lbl = inRegLabel.value.trim().isEmpty()
                            ? ("blacklist".equals(regKind)
                                    ? RtsI18n.zhEn("黑名单坐标区", "Blacklist Coords")
                                    : ("passive".equals(regKind)
                                            ? RtsI18n.zhEn("被动保护坐标区", "Passive Coords")
                                            : RtsI18n.zhEn("白名单坐标区", "Whitelist Coords")))
                            : inRegLabel.value.trim();
                    if ("whitelist".equals(regKind)) st.addWhitelistRegion(lbl, c1, c2);
                    else if ("blacklist".equals(regKind)) st.addBlacklistRegion(lbl, c1, c2);
                    else st.addPassiveRegion(lbl, c1, c2);
                    inRegLabel.value = "";
                    inRegC1.value = "";
                    inRegC2.value = "";
                    lastSnapshotMs = 0L;
                    showToast(RtsI18n.zhEn("已按指定坐标保存区域：" + lbl, "Saved region by coordinates: " + lbl));
                }
            }, null);

            // 紧凑型三列统计摘要 + 一键清空胶囊按钮（读取 120ms 缓存快照）
            List<PassiveBlacklistStore.Region> pRegs = cachedPassiveRegions;
            int sumY = by + 112;
            int sGap = 8;
            int sColW = Math.max(120, (w - sGap * 2) / 3);
            drawCompactListSummaryCard(ui, x, sumY, sColW,
                    RtsI18n.zhEn("白名单 " + cfg.whitelistBlocks.size() + "格 / " + cfg.whitelistRegions.size() + "区",
                            "Whitelist " + cfg.whitelistBlocks.size() + " blk / " + cfg.whitelistRegions.size() + " reg"),
                    pal.trmOk(), mx, my, new Runnable() {
                        @Override
                        public void run() {
                            st.clearWhitelist();
                            lastSnapshotMs = 0L;
                            showToast(RtsI18n.zhEn("已清空白名单", "Cleared whitelist"));
                        }
                    });
            drawCompactListSummaryCard(ui, x + sColW + sGap, sumY, sColW,
                    RtsI18n.zhEn("黑名单 " + cfg.blacklistBlocks.size() + "格 / " + cfg.blacklistRegions.size() + "区",
                            "Blacklist " + cfg.blacklistBlocks.size() + " blk / " + cfg.blacklistRegions.size() + " reg"),
                    pal.trmDanger(), mx, my, new Runnable() {
                        @Override
                        public void run() {
                            st.clearBlacklist();
                            lastSnapshotMs = 0L;
                            showToast(RtsI18n.zhEn("已清空黑名单", "Cleared blacklist"));
                        }
                    });
            drawCompactListSummaryCard(ui, x + (sColW + sGap) * 2, sumY, w - (sColW + sGap) * 2,
                    RtsI18n.zhEn("被动保护 " + cachedPassiveBlockCount + "格 / " + pRegs.size() + "区",
                            "Passive " + cachedPassiveBlockCount + " blk / " + pRegs.size() + " reg"),
                    pal.trmWarn(), mx, my, new Runnable() {
                        @Override
                        public void run() {
                            st.clearPassiveRegions();
                            lastSnapshotMs = 0L;
                            showToast(RtsI18n.zhEn("已清空被动保护区", "Cleared passive protection regions"));
                        }
                    });

            // 已保存 3D 立方体选区的统一滚动列表（与 3D 建造器 Tool.REGION 实时双向同步！）
            int listTop = sumY + 46;
            int listH = Math.max(80, (y + h) - listTop);
            List<Object[]> allRegions = new ArrayList<>(
                    cfg.whitelistRegions.size() + cfg.blacklistRegions.size() + pRegs.size());
            for (int i = 0; i < cfg.whitelistRegions.size(); i++) {
                allRegions.add(new Object[] { "whitelist", Integer.valueOf(i), cfg.whitelistRegions.get(i) });
            }
            for (int i = 0; i < cfg.blacklistRegions.size(); i++) {
                allRegions.add(new Object[] { "blacklist", Integer.valueOf(i), cfg.blacklistRegions.get(i) });
            }
            for (int i = 0; i < pRegs.size(); i++) {
                allRegions.add(new Object[] { "passive", Integer.valueOf(i), pRegs.get(i) });
            }

            int rowStep = 46;
            int vis = Math.max(1, listH / rowStep);
            int rScroll = ui.registerScrollRegion("storage_regions_list", x, listTop, w, listH, allRegions.size(), vis);
            int rowW = allRegions.size() > vis ? (w - 8) : w;
            int ry = listTop;
            for (int i = rScroll; i < allRegions.size() && ry + 42 <= listTop + listH; i++) {
                final String kindKey = (String) allRegions.get(i)[0];
                final int regListIdx = ((Integer) allRegions.get(i)[1]).intValue();
                final PassiveBlacklistStore.Region reg = (PassiveBlacklistStore.Region) allRegions.get(i)[2];
                boolean hov = mx >= x && mx < x + rowW && my >= ry && my < ry + 42;
                ui.drawRow(x, ry, rowW, 42, false, hov);

                String badge = "blacklist".equals(kindKey)
                        ? RtsI18n.zhEn("黑名单", "Blacklist")
                        : ("passive".equals(kindKey) ? RtsI18n.zhEn("被动保护", "Passive") : RtsI18n.zhEn("白名单", "Whitelist"));
                String tone = "blacklist".equals(kindKey) ? "err" : ("passive".equals(kindKey) ? "warn" : "ok");
                int chipW = ui.drawChip(this.fontRendererObj, x + 12, ry + 10, badge, tone);
                int tx = x + 20 + chipW;
                int delBtnX = x + rowW - 38;
                int textMaxW = Math.max(80, delBtnX - tx - 10);
                int rw = reg.maxX - reg.minX + 1;
                int rh = reg.maxY - reg.minY + 1;
                int rd = reg.maxZ - reg.minZ + 1;
                fBold.draw(fBold.trim(reg.label, textMaxW), tx, ry + 5, pal.ink);
                String coordTxt = "[" + reg.minX + "," + reg.minY + "," + reg.minZ
                        + " → " + reg.maxX + "," + reg.maxY + "," + reg.maxZ
                        + "] · " + rw + "×" + rh + "×" + rd;
                fSub.draw(fSub.trim(coordTxt, textMaxW), tx, ry + 22, pal.muted);

                ui.drawIconButton(delBtnX, ry + 7, 28, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        boolean removed;
                        if ("blacklist".equals(kindKey)) removed = st.removeBlacklistRegion(regListIdx);
                        else if ("passive".equals(kindKey)) removed = st.removePassiveRegion(regListIdx);
                        else removed = st.removeWhitelistRegion(regListIdx);
                        lastSnapshotMs = 0L;
                        showToast(removed
                                ? RtsI18n.zhEn("已删除 3D 区域：" + reg.label, "Deleted 3D region: " + reg.label)
                                : RtsI18n.zhEn("未能删除该区域", "Failed to delete region"));
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, rScroll, vis, allRegions.size());
            if (allRegions.isEmpty()) {
                List<String> eLines = fReg.wrap(
                        RtsI18n.zhEn("暂无已保存的 3D 长方体区域。点击上方「+ 在 3D 中划定区域」进入 3D 空间选点+滚轮调高划定，或在 3D 建造台「3D 区域与产线划区」直接框选。",
                                "No saved 3D cuboid regions. Click + Draw Region in 3D above to pick corners & scroll height in 3D, or use the Region tool in 3D Builder."),
                        Math.max(120, w - 36), 3);
                ui.drawCard(x, listTop, w, Math.max(66, 22 + eLines.size() * 18), false);
                int ey = listTop + 16;
                for (String ln : eLines) {
                    fReg.draw(ln, x + 18, ey, pal.muted);
                    ey += 18;
                }
            }
        } else {
            BlockPos3 target = RtsUiApi.world().getLookedBlockPos();
            if (target == null) target = RtsUiApi.world().getPlayerFeet();
            ui.drawCard(x, by, w, 130, false);
            if (target != null) {
                boolean readable = st.isStorageReadable(target);
                boolean wl = st.isInWhitelist(target);
                boolean bl = st.isInBlacklist(target);
                fBold.draw(RtsI18n.zhEn("诊断坐标：", "Target Pos: ") + target, x + 18, by + 18, pal.ink);
                RtsTrueTypeFont.bold(15f).draw(
                        readable ? RtsI18n.zhEn("✓ 允许自动化读取与提取", "✓ Automation Read & Extract Allowed")
                                : RtsI18n.zhEn("✕ 禁止自动化读取", "✕ Automation Access Blocked"),
                        x + 18, by + 48, readable ? pal.trmOk() : pal.trmDanger());
                fSub.draw(RtsI18n.zhEn(
                        "白名单命中：" + (wl ? "是" : "否") + "  ·  黑名单命中：" + (bl ? "是" : "否"),
                        "In Whitelist: " + (wl ? "Yes" : "No") + "  ·  In Blacklist: " + (bl ? "Yes" : "No")),
                        x + 18, by + 82, pal.muted);
            } else {
                fReg.draw(RtsI18n.zhEn("请进入世界后查看权限诊断。", "Enter a world to view storage access diagnostics."),
                        x + 18, by + 50, pal.muted);
            }
        }
    }

    private void drawCompactListSummaryCard(LiquidWidgets ui, int x, int y, int w, String label, int col, int mx, int my, Runnable onClear) {
        ui.drawRow(x, y, w, 36, false, false);
        RtsTrueTypeFont f = RtsTrueTypeFont.bold(11.5f);
        int btnW = 48;
        f.draw(f.trim(label, Math.max(48, w - btnW - 22)), x + 10, y + (36 - f.height()) * 0.5, col);
        ui.drawIconTextButton(x + w - btnW - 6, y + 5, btnW, 26, null, RtsI18n.zhEn("清空", "Clear"), "danger", mx, my, onClear, null);
    }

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
            if (routeLabel != null && routeLabel.toLowerCase(Locale.ROOT).contains(q)) return true;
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
                    return "仓储 站点 箱子 白名单 黑名单 ae2 storage station stations chest whitelist blacklist".contains(q);
                case "LINES":
                    return "产线 黑箱 被动 单机代理 line lines production".contains(q);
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
        if (closing || CommanderIslandTransition.isRunning()) {
            return;
        }
        UiScaleFrame.update(this.mc);
        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);

        if (ui.handleMouseClicked(vmx, vmy, button)) {
            NeiBridge.clearNeiTextFocus();
            lastSnapshotMs = 0L;
            return;
        }
        super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton, long timeSinceLastClick) {
        UiScaleFrame.update(this.mc);
        ui.handleMouseDragged(
                UiScaleFrame.fromMcGuiX(mouseX, this.width),
                UiScaleFrame.fromMcGuiY(mouseY, this.height));
        super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
    }

    @Override
    protected void mouseMovedOrUp(int mouseX, int mouseY, int state) {
        if (state >= 0) ui.handleMouseReleased();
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
        if (overlays.handleKeyTyped(ui, typedChar, keyCode, new Consumer<String>() {
            @Override public void accept(String s) { showToast(s); }
        })) {
            return;
        }
        if (ui.handleKeyTyped(typedChar, keyCode)) return;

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
