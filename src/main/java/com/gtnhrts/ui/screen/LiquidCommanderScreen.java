package com.gtnhrts.ui.screen;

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
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.crops.CropsFarmZone;
import com.gtnhrts.gui.RtsDummyContainer;
import com.gtnhrts.gui.UnifiedCommandDock;
import com.gtnhrts.lines.ProductionLine;
import com.gtnhrts.muonium.core.screens.ncm.PlayerIslandMotion;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.projection.RtsPlannerLinePanel;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.BlueprintPanel;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import net.minecraft.block.Block;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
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

/**
 * GTNH-RTS Commander — High-DPI MuoniumPlayer v2.7.1-gtnh.3 Unified Liquid Glass Console.
 *
 * <p>Operates in 1:1 CSS virtual pixels ({@link UiScaleFrame} ~1280x720) with smooth anti-aliased
 * TrueType typography ({@link RtsTrueTypeFont}), crisp vector icons ({@link RtsIcons}), multi-pass
 * FBO Gaussian blur + Bloom + Snell refraction ({@link LiquidGlassRenderer}), and native GTNH 2.9.0
 * NEI side-by-side docking via {@link GuiContainer}.</p>
 */
public final class LiquidCommanderScreen extends GuiContainer {

    public enum Route {
        HOME(RtsIcons.Icon.HOME, "基地总览与工作流", false),
        AI(RtsIcons.Icon.AI_SPARK, "AI 指挥官", false),
        CRAFTING(RtsIcons.Icon.CRAFTING, "合成、库存与队列", false),
        BLUEPRINTS(RtsIcons.Icon.BLUEPRINTS, "蓝图库与 Planner", false),
        STORAGE(RtsIcons.Icon.STORAGE, "站点与箱子名单", false),
        LINES(RtsIcons.Icon.LINES, "产线管理", false),
        SPECIAL(RtsIcons.Icon.SPECIAL_LEAF, "农业 · 养蜂 · TC4", true),
        ORESIM(RtsIcons.Icon.ORESIM, "矿脉与油田雷达", true),
        TINKERS(RtsIcons.Icon.TINKERS, "匠魂定制工坊", true),
        WORLD(RtsIcons.Icon.WORLD, "世界导航与交互", true);

        public final RtsIcons.Icon icon;
        public final String label;
        public final boolean specialGroup;

        Route(RtsIcons.Icon icon, String label, boolean specialGroup) {
            this.icon = icon;
            this.label = label;
            this.specialGroup = specialGroup;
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

    // Virtual CSS-pixel shell bounds (~1280x720 design frame) + smooth NEI sidebar toggle animation
    private int shellX, shellY, shellW, shellH;
    private double neiLayoutBlend = -1.0; // 1.0 = NEI docks visible, 0.0 = NEI docks hidden
    private int lastNeiLayoutHash = 0;

    // Verbatim MuoniumPlayer island-to-window morph lifecycle
    private boolean transitionOpened = false;
    private boolean closing = false;

    // 10Hz throttled snapshot cache (zero per-frame API/list garbage!)
    public static volatile long lastDrawNs = 0L;
    private long lastInitNanos = 0L;
    private boolean interiorRenderedThisFrame = false;
    private boolean slowRefreshSeeded = false;
    private int slowRefreshStep = 0;
    private long lastSnapshotMs = 0L;
    private long lastSlowSnapshotMs = 0L;

    // Cross-reopen static slow-catalog snapshots so re-opening the console hits warm data on frame 0
    private static List<CraftingUiApi.StationSnapshot> sCachedStationsSorted = Collections.emptyList();
    private static int sCachedStationsVersion = 0;
    private static int sCachedGtSingleCount = 0;
    private static int sCachedGtMultiCount = 0;
    private static int sCachedEnabledLineCount = 0;
    private static List<BlueprintPanel.BlueprintSummary> sCachedBlueprints = Collections.emptyList();
    private static List<String> sCachedPlannerNames = Collections.emptyList();
    private static GtnhPlannerCompat.PlannerLineSnapshot sCachedPlannerSnap;
    private static int sCachedVeinCount = 0;

    private static final String SIDEBAR_VERSION_BADGE = "v" + RtsUiApi.get().getModVersion() + " · 纯客户端";

    private RtsUiApi.GlobalStatusSnapshot cachedGlobalStatus;
    private List<CraftingUiApi.QueueEntrySnapshot> cachedQueueEntries = Collections.emptyList();
    private CraftingUiApi.ActiveJobSnapshot cachedActiveJob;
    private boolean cachedAutoBuild;
    private StorageUiApi.StorageConfigSnapshot cachedStorageCfg;
    private List<PassiveBlacklistStore.Region> cachedPassiveRegions = Collections.emptyList();
    private int cachedPassiveBlockCount = 0;
    private OreSimUiApi.OreSimStatusSnapshot cachedOreStatus;
    private CropsUiApi.CropsStatusSnapshot cachedCropsStatus;
    private List<CropsFarmZone> cachedCropsZones = Collections.emptyList();
    private List<Map.Entry<String, String>> cachedPinnedList = Collections.emptyList();
    private int cachedPinnedCount = 0;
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
    private String cachedLookedBlockName = "无";
    private List<CraftingUiApi.StationSnapshot> cachedStationsSorted = sCachedStationsSorted;
    private int cachedStationsVersion = sCachedStationsVersion;
    private List<BlueprintPanel.BlueprintSummary> cachedBlueprints = sCachedBlueprints;
    private List<String> cachedPlannerNames = sCachedPlannerNames;
    private GtnhPlannerCompat.PlannerLineSnapshot cachedPlannerSnap = sCachedPlannerSnap;

    // Route-local render caches (eliminate 60 FPS repeated search / filtering / text wrapping)
    private String lastCraftSearchQuery = "\u0000";
    private long lastCraftSearchMs = 0L;
    private List<CraftingUiApi.ItemSearchResult> cachedCraftSearchHits = Collections.emptyList();

    private int cachedStationFilterVersion = -1;
    private String cachedStationFilterKey = "";
    private List<CraftingUiApi.StationSnapshot> cachedFilteredStations = Collections.emptyList();

    private List<BlueprintPanel.BlueprintSummary> cachedBpFilterSrc;
    private String cachedBpFilterQuery = "\u0000";
    private List<BlueprintPanel.BlueprintSummary> cachedFilteredBlueprints = Collections.emptyList();
    private BlueprintPanel.BlueprintSummary cachedBpMatsSrc;
    private List<Map.Entry<ResourceLocation, Integer>> cachedSelectedBpMats = Collections.emptyList();

    private int cachedAiMsgCount = -1;
    private int cachedAiLastHash = 0;
    private int cachedAiWrapW = -1;
    private List<List<String>> cachedAiWrappedMsgs = Collections.emptyList();
    private List<Integer> cachedAiBubbleHeights = Collections.emptyList();
    private int cachedAiTotalChatPx = 0;

    // Recipe Tree interactive collapse + missing-only filter + cached ItemStack icons
    private boolean treeMissingOnly = false;
    private final java.util.Set<String> collapsedTreePaths = new java.util.HashSet<>();
    private final java.util.Map<ItemKey, ItemStack> treeIconCache = new java.util.HashMap<>();
    private RecipeTreeNode cachedFlatTreeRoot;
    private String cachedFlatTreeFilterSig = "";
    private List<TreeFilterPolicy.FlatNode> cachedFlatTree = Collections.emptyList();

    // Live cross-console Global Search (routes + stations + veins + recipes)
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
            this.craftSubTab = subTab;
            this.stageScroll = 0;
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

    private void refreshSnapshotsIfNeeded(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && cachedGlobalStatus != null && (now - lastSnapshotMs) < 120L) {
            return;
        }
        lastSnapshotMs = now;
        cachedGlobalStatus = RtsUiApi.get().getGlobalStatus();
        cachedQueueEntries = RtsUiApi.crafting().getQueueEntries();
        cachedActiveJob = RtsUiApi.crafting().getActiveJob();
        cachedAutoBuild = RtsUiApi.projection().getStatus().autoBuildEnabled;

        // 120ms route-shared UI snapshots (eliminates per-frame getConfig/getStatus/getPinnedRecipes/AI clones!)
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
            cachedCropsZones = RtsUiApi.crops().getAllZones();
        }
        if (force || cachedPinnedList.isEmpty() || route == Route.CRAFTING) {
            Map<String, String> pinnedMap = RtsUiApi.crafting().getPinnedRecipes();
            cachedPinnedCount = pinnedMap.size();
            cachedPinnedList = pinnedMap.isEmpty()
                    ? Collections.<Map.Entry<String, String>>emptyList()
                    : new ArrayList<>(pinnedMap.entrySet());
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

        // Crosshair target display name (cheap single-block lookup)
        String looked = "无";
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

        // Frame 0 reads already-warmed non-blocking snapshots (<0.3ms total) so HOME never flashes 0 counts;
        // subsequent updates stagger 1 subsystem every 220ms.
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

        inGlobalSearch = ui.registerInput("global_search", "", "模糊搜索 GTNH 页面、物品、站点或矿脉...", 48);
        inCraftSearch = ui.registerInput("craft_search", "", "模糊搜索可合成物品或已索引仓储库存...", 48);
        inAiPrompt = ui.registerInput("ai_prompt", "", "输入自然语言指令 (Enter 发送)...", 160);
        AiUiApi.AiConfigSnapshot ac = RtsUiApi.ai().getConfig();
        inAiBaseUrl = ui.registerInput("ai_url", ac.baseUrl, "OpenAI 兼容 Base URL", 120);
        inAiKey = ui.registerInput("ai_key", "", ac.hasEffectiveApiKey ? ("已配置 " + ac.maskedApiKey + " (输入覆盖)") : "输入 API Key", 120);
        inAiKey.password = true;
        inAiModel = ui.registerInput("ai_model", ac.model, "模型名 (如 deepseek-chat / gpt-4o-mini)", 64);
        inAiToolArgs = ui.registerInput("ai_targs", "{}", "工具 JSON 参数", 160);
        inHttpPort = ui.registerInput("http_port", String.valueOf(ac.localServerPort), "端口 (默认 25575)", 8);
        inHttpToken = ui.registerInput("http_token", ac.localServerToken, "Bearer Token (空=免认证)", 64);
        inHttpToken.password = true;
        inBpSearch = ui.registerInput("bp_search", "", "按名称或格式过滤蓝图...", 40);
        inRegLabel = ui.registerInput("reg_label", "", "3D 区域备注名 (如 主仓储区 / 乙烯产线)", 32);
        inRegC1 = ui.registerInput("reg_c1", "", "可选手填角点 A x,y,z (留空请点 3D 划定)", 24);
        inRegC2 = ui.registerInput("reg_c2", "", "可选手填角点 B x,y,z (留空请点 3D 划定)", 24);
        extraPages.registerInputs(ui);
        lastInitNanos = System.nanoTime() - initT0;
    }

    @Override
    public void onGuiClosed() {
        super.onGuiClosed();
        ui.releaseImeFocus();
        Keyboard.enableRepeatEvents(false);
        transitionOpened = false;
        closing = false;
        CommanderIslandTransition.abort();
    }

    /** Begins MuoniumPlayer-style animated collapse back into the top-center Dynamic Island capsule. */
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

    /** True during the compact capsule portion of open/close morph so NEI 3D stacks don't float detached. */
    public boolean shouldHideNeiForTransition() {
        return closing || (CommanderIslandTransition.isRunning()
                && CommanderIslandTransition.currentSample().contentAlpha < 0.78);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    /** Used by {@link com.gtnhrts.nei.RtsNeiGuiHandler} in Minecraft GUI coordinates. */
    public boolean isPointInRtsPanel(int mcMouseX, int mcMouseY) {
        return mcMouseX >= this.guiLeft && mcMouseX < this.guiLeft + this.xSize
                && mcMouseY >= this.guiTop && mcMouseY < this.guiTop + this.ySize;
    }

    public void onQueueMutatedFromNei() {
        lastSnapshotMs = 0L;
        showToast("已从 NEI 添加物品至生产队列");
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack) {
        openQuantityPicker(key, stack, null);
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack, String pinnedMachineId) {
        overlays.openQuantityPicker(ui, key, stack, pinnedMachineId, new Runnable() {
            @Override
            public void run() {
                lastSnapshotMs = 0L;
                refreshSnapshotsIfNeeded(true);
            }
        });
    }

    public boolean isModalOpen() {
        return overlays.isOpen();
    }

    /** Direct modal key routing invoked by {@link NeiBridge} before NEI's LayoutManager can steal R/U/A/O/Backspace. */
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

    /** Direct modal click routing invoked by {@link NeiBridge} (never calls {@code super.mouseClicked}, zero recursion). */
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

        // Compute NEI-docked geometry (blend=1) & centered studio geometry (blend=0), then interpolate smoothly!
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

        // Sync target bounds back to GuiContainer (in MC GUI units) so NEI docks cleanly with ZERO overlap!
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

    /** Delegates GTNH 2.9.0 NEI TRM-UI skin rendering to shared {@link TrNeiSkinRenderer}. */
    private void renderNeiGlassBackdropsAndWidgets(RtsTheme.Palette pal, RtsTheme.ThemeDef theme,
                                                   NeiBridge.NeiCommanderOverlayData neiOverlay) {
        TrNeiSkinRenderer.render(this, shellX, shellX + shellW, pal, theme, neiOverlay);
    }

    @Override
    public void drawDefaultBackground() {
        // Keep the live 3D Minecraft world bright behind our optical Liquid Glass shell!
    }

    @Override
    protected void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        computeShellBounds();

        // Sync live NEI layout, hide bottom-left stone buttons, and strip skinned NEI controls from vanilla draw pass
        NeiBridge.NeiCommanderOverlayData neiOverlay = NeiBridge.prepareCommanderRender(this, mouseX, mouseY);

        // Capture live 3D world BEFORE drawing our Liquid Glass shell and NEI glass docks
        LiquidGlassRenderer.captureBackdropIfNeeded(this.mc, false);

        int vmx = UiScaleFrame.fromMcGuiX(mouseX, this.width);
        int vmy = UiScaleFrame.fromMcGuiY(mouseY, this.height);

        UiScaleFrame.begin(this.mc);
        try {
            RtsTheme.ThemeDef theme = RtsTheme.active();
            RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
            boolean animating = CommanderIslandTransition.isRunning();
            PlayerIslandMotion.Sample motion = CommanderIslandTransition.currentSample();

            // 0. Theme-matched TRM-UI docks & skins for NEI search & controls
            //    During island open/close morph, fade side docks cleanly with the morphing surface.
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

            // 1. Outer Unified TRM-UI Shell Window (.page-shell, morphs cleanly from/to Dynamic Island)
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
                // Surface is visible from frame 0 while unfolding from or collapsing back into the Dynamic Island
                LiquidGlassRenderer.drawGlassSurface(sx, sy, sw, sh, sr, outerBg, rootAlpha, true, false);

                // Verbatim PlayerIslandTransition unfolding top-edge highlight
                if (CommanderIslandTransition.isOpening()) {
                    double reveal = Math.sin(Math.PI * Math.max(0.0, Math.min(1.0, motion.contentAlpha)));
                    double inset = sr + 2.0;
                    double span = Math.max(0.0, sw - inset * 2.0);
                    if (span > 1.0 && reveal > 0.01) {
                        int hiAlpha = Math.max(0, Math.min(255, (int) Math.round(reveal * 42.0)));
                        LiquidGlassRenderer.drawRoundedRect(sx + inset, sy + 0.8, span, 0.8, 0.4, (hiAlpha << 24) | 0xFFFFFF);
                    }
                }

                // Skip interior below 7.5% alpha, clip to morphing surface, scale+fade inside!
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

        // 2. Left Sidebar directly on outer TRM-UI .page-shell (separated cleanly by tonal inset workspace)
        if (theme.trueGlass) {
            float navAlpha = Math.min(0.45f, RtsTheme.mpInteriorFactor(RtsConfig.uiGlassTintStrength) + 0.03f);
            LiquidGlassRenderer.drawSdfPanel(shellX + 1, shellY + 1, sideW, upperH - 1, 16.0,
                    RtsTheme.withAlpha(pal.nav, navAlpha), RtsTheme.withAlpha(pal.nav, navAlpha),
                    0, 0f, 0f, 0f, 0f, 0.0f, -1f);
        }
        renderSidebar(shellX + 1, shellY + 1, sideW, upperH - 1, vmx, vmy, pal, theme);

        // 3. Top Header Bar (52px, sits on .page-shell)
        int mainX = shellX + sideW;
        int mainW = shellW - sideW;
        renderHeader(mainX, shellY + 1, mainW, headH, vmx, vmy, pal, theme);

        // 4. TRM-UI Inset Rounded Workspace (.page-workspace: r=14px, 8px right/bottom shell gap, --workspace-bg)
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

        // Advance smooth route stage reveal animation (0 -> 1 in ~210ms)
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

        // 5. Bottom Transport ControlsBar (62px, clean flat TRM-UI footer with 1px hairline top separator)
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

        // Advance verbatim MuoniumPlayer island-to-window morph clock once per frame before rendering
        CommanderIslandTransition.tick(UiScaleFrame.width(), shellX, shellY, shellW, shellH, 20.0);
        if (closing && CommanderIslandTransition.isFinished()) {
            this.mc.displayGuiScreen(null);
            lastDrawNs = System.nanoTime() - t0;
            return;
        }

        refreshSnapshotsIfNeeded(false);
        String globalToast = Builder3DHud.pollGlobalToast();
        if (globalToast != null) {
            showToast(globalToast);
        }
        ui.beginFrame();
        ui.setPopupHorizontalBounds(shellX + 8, shellX + shellW - 8);

        // Let GuiContainer + GTNH 2.9.0 NEI draw our shell (in background layer) + NEI item panel + tooltips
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

            // Modal Sheets (Settings) first (registers modal boundary!)
            overlays.render(this.fontRendererObj, ui, vw, vh, vmx, vmy, new Consumer<String>() {
                @Override public void accept(String s) { showToast(s); }
            });

            // Smooth TRM-UI Notice Toast rendered AFTER Settings modal (so modal feedback stays visible)
            // and BEFORE top-layer Dropdowns/Popovers (auto-hides whenever any dropdown/popover is open!)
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

            // Live Global Search Omni-Jump Popover (routes / stations / veins / recipes)
            renderGlobalSearchOverlay(vw, vh, vmx, vmy, pal);

            // Top-layer TRM-UI animated Dropdowns & Popovers (Queue Popover, Selects — clamped inside center shell!)
            ui.renderPopups(vw, vh, vmx, vmy);

            // Deferred icon-button hover tooltips (never clipped under panels or sidebars)
            ui.renderDeferredTooltip(vw, vh);

            // 3-Ring Theme Wave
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
            fSub.drawCentered("无匹配页面/站点/矿脉/配方（按 Enter 搜索全量物品）", px + popW * 0.5, py + 14, pal.muted);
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

        // 1. Matching Routes
        Route[] routes = Route.values();
        for (int i = 0; i < routes.length && out.size() < 2; i++) {
            final Route r = routes[i];
            if (GlobalSearchPolicy.matchesRoute(r.name(), r.label, ql)) {
                out.add(new OmniHit("页面", "accent", r.label, "点击直接跳转至该控制台页面", new Runnable() {
                    @Override public void run() { navigate(r); }
                }));
            }
        }

        // 2. Matching Discovered Stations
        for (int i = 0; i < cachedStationsSorted.size() && out.size() < 4; i++) {
            final CraftingUiApi.StationSnapshot s = cachedStationsSorted.get(i);
            String stType = formatStationType(s.type);
            if (s.displayName.toLowerCase(Locale.ROOT).contains(ql) || stType.toLowerCase(Locale.ROOT).contains(ql)) {
                out.add(new OmniHit("站点", "ok", s.displayName + " (" + Math.round(s.distanceBlocks) + "m)",
                        stType + " · " + s.pos + " · 点击跳转站点列表", new Runnable() {
                            @Override
                            public void run() {
                                stationTypeFilter = "ALL";
                                storageSubTab = "stations";
                                navigate(Route.STORAGE);
                            }
                        }));
            }
        }

        // 3. Matching Predicted Ore Veins (when seed is known)
        if (cachedOreStatus != null && cachedOreStatus.hasSeed && out.size() < 6) {
            List<com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult> veins =
                    RtsUiApi.oresim().findNearestVeins(rawQuery, 16, 2);
            for (int i = 0; i < veins.size() && out.size() < 6; i++) {
                final com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult vp = veins.get(i);
                out.add(new OmniHit("矿脉", "warn", vp.roll.vein.displayName + " (" + Math.round(vp.distanceBlocks) + "m)",
                        vp.roll.vein.summaryOres() + " · 点击打开矿脉雷达", new Runnable() {
                            @Override
                            public void run() {
                                if (extraPages.inOreQuery != null) extraPages.inOreQuery.value = rawQuery;
                                extraPages.oreTab = "veins";
                                navigate(Route.ORESIM);
                            }
                        }));
            }
        }

        // 4. Matching Craftable Recipes / Stock Items
        if (out.size() < 8) {
            List<CraftingUiApi.ItemSearchResult> items = RtsUiApi.crafting().searchItems(rawQuery, 8 - out.size());
            for (int i = 0; i < items.size() && out.size() < 8; i++) {
                final CraftingUiApi.ItemSearchResult it = items.get(i);
                out.add(new OmniHit(it.craftable ? "配方" : "库存", it.craftable ? "accent" : "muted",
                        it.displayName,
                        "库存 " + it.stock + " · " + (it.craftable ? "点击选数入队自动合成" : "点击前往库存检索"),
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

    // ======================== Left Navigation Sidebar (TRM-UI Gliding Active Pill) ========================

    private void renderSidebar(int x, int y, int w, int h, int mx, int my, RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        // Brand Header (52px)
        LiquidGlassRenderer.drawRoundedRect(x + 14, y + 12, 30, 30, 8.0, pal.accent);
        RtsTrueTypeFont fBadge = RtsTrueTypeFont.bold(13f);
        fBadge.drawCentered("GT", x + 29, y + 27 - fBadge.height() * 0.5, pal.onAccent());
        float labelAlpha = Math.max(0.0f, Math.min(1.0f, (float) ((w - 86.0) / 64.0)));
        if (labelAlpha > 0.05f) {
            int inkCol = RtsTheme.withAlpha(pal.ink, labelAlpha);
            int subCol = RtsTheme.withAlpha(pal.muted, labelAlpha);
            RtsTrueTypeFont.bold(14.5f).draw("GTNH-RTS", x + 52, y + 11, inkCol);
            RtsTrueTypeFont.mono(10.0f, false).draw(SIDEBAR_VERSION_BADGE, x + 52, y + 29, subCol);
        }

        RtsTrueTypeFont fSec = RtsTrueTypeFont.bold(10.5f);
        RtsTrueTypeFont fNav = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fNavActive = RtsTrueTypeFont.bold(12.5f);
        RtsTrueTypeFont fCnt = RtsTrueTypeFont.mono(10.5f, true);

        // Split sidebar cleanly into:
        //   1) Upper Navigation (core + special routes, never squished)
        //   2) Independent Scrollable Task List (shows ALL queued tasks, wheel-scrollable!)
        //   3) Bottom HTTP Status Indicator pinned to foot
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

        // Pre-compute route Y coordinates inside upper nav scroll viewport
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

        // Clip upper navigation cleanly so it never collides with the bottom task list
        LiquidGlassRenderer.pushClip(this.mc, x, navTopY, w, navAreaH);
        try {
            if (labelAlpha > 0.05f) {
                if (coreHeaderY >= navTopY - 14 && coreHeaderY <= navBottomLimit) {
                    fSec.draw("核心指挥", x + 16, coreHeaderY, RtsTheme.withAlpha(pal.muted, labelAlpha));
                }
                if (specialHeaderY >= navTopY - 14 && specialHeaderY <= navBottomLimit) {
                    fSec.draw("特色自动化", x + 16, specialHeaderY, RtsTheme.withAlpha(pal.muted, labelAlpha));
                }
            }

            // Gliding vertical TRM-UI active highlight pill + crisp 3px accent indicator bar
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
                    ui.deferTooltip(r.label, mx, my);
                }

                int icoCol = active ? pal.trmAccentText() : (hov ? pal.ink : pal.muted);
                double iconCx = w < 80 ? (x + w * 0.5) : (x + 25.0);
                RtsIcons.draw(r.icon, iconCx, itemY + (rowH - 3) * 0.5, 13.5, icoCol);

                if (labelAlpha > 0.05f) {
                    RtsTrueTypeFont nf = active ? fNavActive : fNav;
                    int lblCol = RtsTheme.withAlpha(active ? pal.trmAccentText() : pal.ink,
                            active ? labelAlpha : labelAlpha * (hov ? 1.0f : 0.86f));
                    String lbl = nf.trim(r.label, Math.max(20, w - 66));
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

        // ---- Independent Scrollable Sidebar Task List (matches approved web preview!) ----
        int taskTopY = navBottomLimit + 4;
        LiquidGlassRenderer.drawRoundedRect(x + 12, taskTopY, w - 24, 1.0, 0.5, pal.trmHairline());
        int taskListTop = taskTopY + 6;
        if (labelAlpha > 0.05f) {
            fSec.draw("任务列表 (" + cachedQueueEntries.size() + ")", x + 14, taskTopY + 7, RtsTheme.withAlpha(pal.muted, labelAlpha));
            if (!cachedQueueEntries.isEmpty()) {
                RtsTrueTypeFont fLink = RtsTrueTypeFont.regular(10.5f);
                String link = "管理 ›";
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
                    RtsTrueTypeFont.regular(11.0f).draw("暂无待产任务", x + 14, taskListTop + 8, RtsTheme.withAlpha(pal.muted, labelAlpha));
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

                    boolean ready = qe.lastPlan != null && qe.lastPlan.success;
                    int stages = qe.lastPlan != null ? qe.lastPlan.stages.size() : 0;
                    boolean activeJobMatch = cachedActiveJob != null && cachedActiveJob.active
                            && qe.displayName.equals(cachedActiveJob.targetName);
                    int dotCol = activeJobMatch ? pal.accent : (ready ? pal.trmOk() : pal.trmWarn());
                    double dotCx = w < 80 ? (x + w * 0.5) : (x + 21.0);
                    LiquidGlassRenderer.drawRoundedRect(dotCx - 4.0, ty + 13.0, 8.0, 8.0, 4.0, dotCol);

                    if (labelAlpha > 0.05f) {
                        String statTxt = activeJobMatch && cachedActiveJob.totalStages > 0
                                ? (Math.round(100.0 * cachedActiveJob.completedStages / cachedActiveJob.totalStages) + "%")
                                : (ready ? "就绪" : "待规划");
                        int statW = (int) Math.ceil(fCnt.width(statTxt)) + 4;
                        int nameMaxW = Math.max(24, rowW - 32 - statW);
                        fTaskName.draw(fTaskName.trim(qe.displayName + " ×" + qe.count, nameMaxW),
                                x + 31, ty + 4, RtsTheme.withAlpha(isSel ? pal.trmAccentText() : pal.ink, labelAlpha));
                        fTaskSub.draw(fTaskSub.trim(stages > 0 ? ("阶段 " + stages) : "点击查看队列", nameMaxW),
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

        // ---- Bottom Foot Status Row (HTTP API Online/Offline) ----
        LiquidGlassRenderer.drawRoundedRect(x + 12, footStatusY - 2, w - 24, 1.0, 0.5, pal.trmHairline());
        boolean httpOn = cachedGlobalStatus != null && cachedGlobalStatus.aiLocalServerRunning;
        int httpPort = cachedGlobalStatus != null ? cachedGlobalStatus.aiLocalServerPort : 25575;
        String stLbl = httpOn ? ("HTTP :" + httpPort + " 在线") : "HTTP 接口离线";
        boolean httpHov = mx >= x + 9 && mx < x + w - 9 && my >= footStatusY && my < footStatusY + footStatusH;
        if (httpHov) {
            LiquidGlassRenderer.drawRoundedRect(x + 9, footStatusY, w - 18, footStatusH, 7.0, pal.trmInkHover());
            if (labelAlpha <= 0.35f) {
                ui.deferTooltip(stLbl, "点击配置本地 HTTP 自动化接口", mx, my);
            }
        }
        double stDotCx = w < 80 ? (x + w * 0.5) : (x + 21.0);
        LiquidGlassRenderer.drawRoundedRect(stDotCx - 3.5, footStatusY + footStatusH * 0.5 - 3.5, 7.0, 7.0, 3.5,
                httpOn ? pal.trmOk() : pal.muted);
        if (labelAlpha > 0.05f) {
            RtsTrueTypeFont.regular(11.5f).draw(stLbl, x + 31, footStatusY + (footStatusH - 13) * 0.5,
                    RtsTheme.withAlpha(httpOn ? pal.ink : pal.muted, labelAlpha));
        }
        ui.addHit(x + 9, footStatusY, w - 18, footStatusH, new Runnable() {
            @Override public void run() { navigate(Route.AI); aiSubTab = "http"; }
        });
    }

    // ======================== Top Header Bar (52px, TRM-UI Controls & Theme Dropdown) ========================

    private void renderHeader(int x, int y, int w, int h, int mx, int my, RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        int cy = y + 10;
        boolean compact = w < 740;
        if (ui.drawIconButton(x + 8, cy, 30, 32, RtsIcons.Icon.MENU, "text", mx, my, new Runnable() {
            @Override public void run() { sidebarCollapsed = !sidebarCollapsed; }
        })) {
            ui.deferTooltip(sidebarCollapsed ? "展开左侧导航栏" : "收起左侧导航栏", mx, my);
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
            ui.deferTooltip("后退上一页面", mx, my);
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
            ui.deferTooltip("前进下一页面", mx, my);
        }

        // Right-aligned TRM-UI action buttons & animated Theme Dropdown
        int rx = x + w - 10;
        rx -= 30;
        if (ui.drawIconButton(rx, cy, 30, 32, RtsIcons.Icon.SETTINGS, "text", mx, my, new Runnable() {
            @Override public void run() { overlays.open(LiquidOverlays.Sheet.SETTINGS); }
        })) {
            ui.deferTooltip("打开外观与运行设置", mx, my);
        }

        // Single-click TRM Light / Dark toggle button (only TRM 浅色 & TRM 深色!)
        final boolean isDark = theme.base.dark;
        String themeLbl = compact ? (isDark ? "深色" : "浅色") : (isDark ? "TRM 深色" : "TRM 浅色");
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
                        MuoniumIslandBridge.publishNotice("当前主题", td.shortName, "info");
                        showToast("已切换主题：" + td.shortName);
                    }
                }, null);

        String b3dLbl = compact ? "3D" : "3D 建造";
        int b3dW = compact ? 58 : 88;
        rx -= (b3dW + 6);
        ui.drawIconTextButton(rx, cy, b3dW, 32, RtsIcons.Icon.CUBE_3D, b3dLbl, "ghost", mx, my, new Runnable() {
            @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
        }, null);

        boolean neiOn = NeiBridge.isCommanderNeiActive();
        String neiLbl = compact ? "NEI" : "NEI 侧栏";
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
                        ? "已开启 GTNH 2.9.0 NEI 两侧书签/物品栏与底部搜索保护区"
                        : "已隐藏 NEI 侧栏（控制台居中展开）");
            }
        }, null);

        boolean mu = MuoniumIslandBridge.isMuoniumLoaded();
        String muLbl = compact ? "灵动岛" : (mu ? "Muonium 灵动岛" : "灵动岛");
        int muW = compact ? 80 : (mu ? 116 : 86);
        rx -= (muW + 6);
        ui.drawIconTextButton(rx, cy, muW, 32, mu ? RtsIcons.Icon.MUSIC : RtsIcons.Icon.ISLAND_DOT,
                muLbl, mu ? "on" : "ghost", mx, my, new Runnable() {
                    @Override public void run() { requestAnimatedClose(); }
                }, null);

        // Global search input fills remaining center width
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
                            if (GlobalSearchPolicy.matchesRoute(r.name(), r.label, gq.toLowerCase(Locale.ROOT))) {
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

    // ======================== Bottom Transport ControlsBar (62px, with Upward Queue Popover) ========================

    private void renderControlsBar(int x, int y, int w, int h, int mx, int my, RtsTheme.Palette pal) {
        CraftingUiApi.ActiveJobSnapshot job = cachedActiveJob;
        boolean hasJob = job != null && job.active;
        boolean jobPaused = hasJob && job.isPausedOrSuspended();
        boolean activelyRunning = (hasJob && !jobPaused)
                || (!hasJob && com.gtnhrts.execution.TaskManager.get().isAutoControlActive());
        boolean autoBuild = cachedAutoBuild;

        // Top 2px TRM-UI progress bar
        double prog = (hasJob && job.totalStages > 0) ? Math.min(1.0, (double) job.completedStages / job.totalStages) : 0.0;
        if (prog > 0.005) {
            LiquidGlassRenderer.drawRoundedRect(x + 10, y, (w - 20) * prog, 2.0, 1.0,
                    jobPaused ? pal.trmWarn() : pal.accent);
        }

        // Left active job badge (36x36 r=9)
        int badgeBg = activelyRunning ? pal.accent : (jobPaused ? pal.trmWarn() : pal.trmChipNeutralBg());
        String badgeGlyph = activelyRunning ? "产" : (jobPaused ? "暂" : "闲");
        LiquidGlassRenderer.drawRoundedRect(x + 14, y + 13, 36, 36, 9.0, badgeBg);
        RtsTrueTypeFont fTag = RtsTrueTypeFont.bold(14.0f);
        fTag.drawCentered(badgeGlyph, x + 32, y + 31 - fTag.height() * 0.5,
                (activelyRunning || jobPaused) ? pal.onAccent() : pal.muted);

        RtsTrueTypeFont fT1 = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fT2 = RtsTrueTypeFont.regular(11.0f);
        String stopKey = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
        String t1 = hasJob ? (job.targetName + " ×" + job.targetCount) : "生产队列空闲";
        String t2;
        if (hasJob) {
            if (job.furnaceReadyForResume) {
                t2 = "烧制已完成 · 点击 ▶ 或按 [" + stopKey + "] 继续收集";
            } else if (job.furnaceSuspended) {
                t2 = "等待熔炉烧制中 · 点击 ▶ 或按 [" + stopKey + "] 继续";
            } else if (job.userPaused) {
                t2 = "任务已暂停 · 点击 ▶ 或按 [" + stopKey + "] 继续（Shift+" + stopKey + " 彻底停止）";
            } else {
                t2 = job.currentStepText;
            }
        } else {
            t2 = "左键点击或拖入两侧 NEI 物品即可加入生产队列";
        }
        int maxTxtW = Math.max(100, w / 2 - 196);
        fT1.draw(fT1.trim(t1, maxTxtW), x + 60, y + 13, pal.ink);
        fT2.draw(fT2.trim(t2, maxTxtW), x + 60, y + 33, jobPaused ? pal.trmWarn() : pal.muted);

        // Center 5 transport controls — verbatim Web Preview order: ↺ | ▶/⏸ | ■ | ⚡ | ✦
        int cx = x + w / 2;
        int cy = y + 13;
        if (ui.drawIconButton(cx - 102, cy + 2, 34, 34, RtsIcons.Icon.RESUME, "text", mx, my, new Runnable() {
            @Override public void run() { showToast(RtsUiApi.get().resumeInterruptedJob().message); lastSnapshotMs = 0L; }
        })) {
            ui.deferTooltip("断点续做上次中断任务", mx, my);
        }
        if (ui.drawIconButton(cx - 60, cy, 38, 38, activelyRunning ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY, "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                String msg = com.gtnhrts.execution.TaskManager.get().togglePauseOrStopFromHotkey();
                if (msg != null && !msg.isEmpty()) {
                    showToast(msg);
                } else {
                    UiActionResult r = RtsUiApi.crafting().startQueueAll();
                    MuoniumIslandBridge.publishNotice("队列启动", r.message, r.ok ? "ok" : "warn");
                    showToast(r.message);
                }
                lastSnapshotMs = 0L;
            }
        })) {
            ui.deferTooltip(activelyRunning ? ("暂停当前任务 [" + stopKey + "]")
                    : (jobPaused ? ("继续已暂停任务 [" + stopKey + "]") : "启动生产队列"), mx, my);
        }
        if (ui.drawIconButton(cx - 14, cy + 2, 34, 34, RtsIcons.Icon.STOP, "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                RtsUiApi.get().stopAll(true);
                MuoniumIslandBridge.publishNotice("一键急停", "全部自动化与建造已停止", "err");
                showToast("已触发一键急停 [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]");
                lastSnapshotMs = 0L;
            }
        })) {
            ui.deferTooltip("一键急停全部任务 [Shift+" + stopKey + "]", mx, my);
        }
        if (ui.drawIconButton(cx + 27, cy + 2, 34, 34, RtsIcons.Icon.BOLT, autoBuild ? "on" : "text", mx, my, new Runnable() {
            @Override
            public void run() {
                boolean on = RtsUiApi.projection().toggleAutoBuild();
                showToast("自动建造：" + (on ? "已开启" : "已暂停"));
                lastSnapshotMs = 0L;
            }
        })) {
            ui.deferTooltip("切换幽灵投影自动建造 (" + (autoBuild ? "当前：开" : "当前：关") + ")", mx, my);
        }
        if (ui.drawIconButton(cx + 69, cy + 2, 34, 34, RtsIcons.Icon.AI_SPARK, "text", mx, my, new Runnable() {
            @Override public void run() { navigate(Route.AI); }
        })) {
            ui.deferTooltip("打开 AI 指挥官", mx, my);
        }

        // Right: AE2 status chip + Upward Animated Queue Popover + 3D jump
        int rightCursor = x + w - 12;
        rightCursor -= 64;
        ui.drawIconTextButton(rightCursor, y + 15, 64, 32, RtsIcons.Icon.CUBE_3D, "3D", "ghost", mx, my, new Runnable() {
            @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
        }, null);

        // Animated Upward Queue Popover Trigger (☰ N ▴)
        List<LiquidWidgets.MenuOption> queueOpts = new ArrayList<>();
        final CraftingUiApi cr = RtsUiApi.crafting();
        for (final CraftingUiApi.QueueEntrySnapshot qe : cachedQueueEntries) {
            boolean ready = qe.lastPlan != null && qe.lastPlan.success;
            int stages = qe.lastPlan != null ? qe.lastPlan.stages.size() : 0;
            String sub = "×" + qe.count + " · " + (ready ? ("就绪 " + stages + " 阶段") : "待规划");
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
                "待产队列 (" + cachedQueueEntries.size() + ")", "完整管理 →",
                new Runnable() {
                    @Override public void run() { navigate(Route.CRAFTING); craftSubTab = "queue"; }
                },
                queueOpts, mx, my, null);

        boolean ae2 = cachedGlobalStatus != null && cachedGlobalStatus.hasAe2WirelessTerminal;
        String ae2Txt = ae2 ? "AE2 直连" : "本地仓储";
        int ae2W = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(ae2Txt)) + 16;
        rightCursor -= (ae2W + 8);
        if (rightCursor > cx + 108) {
            ui.drawChip(this.fontRendererObj, rightCursor, y + 20, ae2Txt, ae2 ? "ok" : "warn");
        }
    }

    // ======================== Stage Router ========================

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
            case SPECIAL:    extraPages.renderSpecial(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
            case ORESIM:     extraPages.renderOreSim(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
            case TINKERS:    extraPages.renderTinkers(this.mc, this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
            case WORLD:      extraPages.renderWorld(this.fontRendererObj, ui, x, y, w, h, mx, my, stageScroll, toast); break;
        }
        if (trackRoute) {
            UiPerfTracker.recordFirstOpen(routePerfKey, 0L, System.nanoTime() - rt0);
        }
    }

    // ======================== Route 1: HOME (1:1 Approved TRM-UI Web Preview Layout) ========================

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

        // Compute total vertical content height & smooth wheel scrolling when viewport is compact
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

            // ---- Band 1: Header (Title + Live Coords/Dim + 4 Right Action Buttons) ----
            boolean narrowHdr = cwArea < 760;
            String hdrTitle = (narrowHdr && gs.hasRecoverableJob) ? "基地总览 · RtsUiApi" : "基地总览与工作流 · RtsUiApi";

            String posTxt = gs.playerPos != null
                    ? ("坐标 (" + gs.playerPos.x + ", " + gs.playerPos.y + ", " + gs.playerPos.z + ")")
                    : "未进入世界";
            String dimTxt = gs.dimensionId == 0 ? "主世界"
                    : (gs.dimensionId == -1 ? "下界"
                    : (gs.dimensionId == 1 ? "末地" : ("DIM " + gs.dimensionId)));
            String subLine = "纯客户端 GTNH-RTS v" + RtsUiApi.get().getModVersion() + " · " + posTxt + " · " + dimTxt;

            int btnStopW = narrowHdr ? 92 : 94;
            int btn3dW = narrowHdr ? 100 : 126;
            int btnScanW = narrowHdr ? 92 : 94;
            int btnResW = gs.hasRecoverableJob ? (narrowHdr ? 92 : 118) : 0;
            int rx = x + cwArea;
            int hBtnY = curY + 4;

            rx -= btnStopW;
            ui.drawIconTextButton(rx, hBtnY, btnStopW, 30, RtsIcons.Icon.STOP, "一键全停", "danger", mx, my, new Runnable() {
                @Override
                public void run() {
                    RtsUiApi.get().stopAll(true);
                    MuoniumIslandBridge.publishNotice("一键急停", "全部自动化与 3D 建造已停止", "err");
                    showToast("已触发一键全停 [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]");
                    refreshSnapshotsIfNeeded(true);
                }
            }, null);

            rx -= (btn3dW + 6);
            ui.drawIconTextButton(rx, hBtnY, btn3dW, 30, RtsIcons.Icon.CUBE_3D,
                    narrowHdr ? "3D 建造台" : "3D 建造工作台",
                    gs.hasRecoverableJob ? "ghost" : "primary", mx, my, new Runnable() {
                        @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
                    }, null);

            rx -= (btnScanW + 6);
            ui.drawIconTextButton(rx, hBtnY, btnScanW, 30, RtsIcons.Icon.RESUME, "扫描站点", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    int n = RtsUiApi.crafting().scanStationsAroundPlayer();
                    showToast("已扫描周边站点：发现 " + n + " 个");
                    refreshSnapshotsIfNeeded(true);
                }
            }, null);

            if (gs.hasRecoverableJob) {
                rx -= (btnResW + 6);
                ui.drawIconTextButton(rx, hBtnY, btnResW, 30, RtsIcons.Icon.RESUME,
                        narrowHdr ? "恢复任务" : "恢复中断任务", "primary", mx, my, new Runnable() {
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

            // ---- Band 2: Recoverable Job Banner (RtsWorkflowResume) ----
            if (gs.hasRecoverableJob) {
                LiquidGlassRenderer.drawSdfPanel(x, curY, cwArea, resumeH, 12.0,
                        pal.trmAccentSoft(), pal.trmAccentSoft(), RtsTheme.withAlpha(pal.accent, 0.45f), 1.0f,
                        0f, 0f, 0f, 0f, -1f);
                ui.drawChip(this.fontRendererObj, x + 14, curY + 7, "断点续做可用 · RtsWorkflowResume", "accent");
                String recText = "上次中断任务：" + (gs.recoverableSummary.isEmpty() ? "未完成生产流程" : gs.recoverableSummary);
                fReg.draw(fReg.trim(recText, cwArea - 134), x + 14, curY + 31, pal.ink);
                ui.drawIconTextButton(x + cwArea - 104, curY + 12, 90, 30, RtsIcons.Icon.PLAY, "立即续做", "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        showToast(RtsUiApi.get().resumeInterruptedJob().message);
                        refreshSnapshotsIfNeeded(true);
                    }
                }, null);
                curY += resumeH + resumeGap;
            }

            // ---- Band 3: 2-Column Hero Row (Production Card + 4-Channel Live Workflow Card) ----
            int colGap = 12;
            int leftW = (cwArea - colGap) / 2;
            int rightX = x + leftW + colGap;
            int rightW = cwArea - leftW - colGap;

            // Left Hero Card: Current Production Status & Quick Jumps
            ui.drawCard(x, curY, leftW, heroH, false);
            final boolean jobPaused = job.active && job.isPausedOrSuspended();
            final boolean isRunning = (job.active && !jobPaused) || (!job.active && RtsUiApi.crafting().isRunningQueue());
            CraftingUiApi.QueueEntrySnapshot topQueue = !cachedQueueEntries.isEmpty() ? cachedQueueEntries.get(0) : null;
            String prodChip = jobPaused
                    ? (job.furnaceReadyForResume ? "烧制完成 · 待继续" : "任务已暂停 / 挂起")
                    : (isRunning
                            ? ("并行生产中 · " + Math.max(1, job.runningMachineCount) + " 台运行")
                            : (topQueue != null ? ("待产就绪 · " + cachedQueueEntries.size() + " 项排队") : "生产队列空闲"));
            ui.drawChip(this.fontRendererObj, x + 14, curY + 12, prodChip,
                    jobPaused ? "warn" : (isRunning ? "accent" : "muted"));

            String heroTitle = job.active
                    ? (job.targetName + " ×" + job.targetCount)
                    : (topQueue != null ? (topQueue.displayName + " ×" + topQueue.count) : "当前无活跃任务");
            String heroSub;
            double heroProg = 0.0;
            if (job.active) {
                heroProg = job.totalStages > 0 ? Math.min(1.0, (double) job.completedStages / job.totalStages) : 0.15;
                String stepDesc = jobPaused
                        ? (job.furnaceReadyForResume ? "烧制已完成，点击继续收集" : "已暂停（保留进度与运行中熔炉）")
                        : (job.currentStepText.isEmpty() ? "自动分配工位中" : job.currentStepText);
                heroSub = stepDesc + " · 阶段 " + job.completedStages + "/" + job.totalStages;
            } else if (topQueue != null) {
                int stg = topQueue.lastPlan != null ? topQueue.lastPlan.stages.size() : 0;
                heroSub = (topQueue.lastPlan != null && topQueue.lastPlan.success ? "原料规划就绪" : "待扫描或补料")
                        + " · 阶段 0/" + stg + " · 点击启动全部";
            } else {
                heroSub = "点击两侧 NEI 物品，或前往队列与蓝图库下单";
            }

            int badgeX = x + leftW - 56;
            int badgeY = curY + 14;
            LiquidGlassRenderer.drawRoundedRect(badgeX, badgeY, 42, 42, 10.0,
                    isRunning ? pal.accent : ((jobPaused || topQueue != null) ? pal.trmWarn() : pal.trmChipNeutralBg()));
            if (topQueue != null && topQueue.iconStack != null) {
                LiquidWidgets.drawItemStack(this.mc, this.fontRendererObj, topQueue.iconStack, badgeX + 9, badgeY + 9);
            } else {
                RtsTrueTypeFont fBg = RtsTrueTypeFont.bold(15.0f);
                fBg.drawCentered(isRunning ? "产" : (jobPaused ? "暂" : "GT"), badgeX + 21, badgeY + 21 - fBg.height() * 0.5,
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
                runLbl = jobPaused ? "继续" : (isRunning ? "暂停" : "执行队列");
                treeLbl = "配方树";
                bpLbl = "蓝图库";
            } else {
                lb1 = Math.min(112, lbAvail * 30 / 100);
                lb2 = Math.min(92, lbAvail * 24 / 100);
                lb3 = Math.min(104, lbAvail * 26 / 100);
                lb4 = Math.max(66, lbAvail - lb1 - lb2 - lb3);
                runLbl = jobPaused ? "继续任务" : (isRunning ? "暂停任务" : "执行队列");
                treeLbl = "合成配方树";
                bpLbl = "蓝图与Planner";
            }
            ui.drawIconTextButton(x + 14, lbY, lb1, 30, isRunning ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY,
                    runLbl, "primary", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (job.active || com.gtnhrts.execution.TaskManager.get().isAutoControlActive()) {
                                String msg = com.gtnhrts.execution.TaskManager.get().togglePauseOrStopFromHotkey();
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

            // Right Hero Card: 4-Channel Real-Time Workflow
            ui.drawCard(rightX, curY, rightW, heroH, false);
            ui.drawChip(this.fontRendererObj, rightX + 14, curY + 12, "四通道实时工作流 · Workflow", "ok");
            String lookStr = "准星：" + cachedLookedBlockName;
            int lookMaxW = Math.max(60, rightW - 210);
            String lookTrim = fSub.trim(lookStr, lookMaxW);
            fSub.draw(lookTrim, rightX + rightW - 14 - fSub.width(lookTrim), curY + 15, pal.muted);

            int tileGap = 8;
            int tileW = (rightW - 28 - tileGap) / 2;
            int tileH = 26;
            int tRow1Y = curY + 40;
            int tRow2Y = curY + 70;
            String specState = gs.cropsActive ? "农田运行" : (gs.beesActive ? "养蜂中" : (gs.tc4Busy ? "TC4求解" : "就绪"));
            String minerVal = gs.oreMinerActive ? (oreSt.minerStatus.isEmpty() ? "挖矿中" : oreSt.minerStatus) : "待机";
            drawWorkflowTile(rightX + 14, tRow1Y, tileW, tileH, "幽灵投影",
                    gs.queuedProjections + " (" + (cachedAutoBuild ? "自建开" : "停") + ")", pal, fSub, fMono);
            drawWorkflowTile(rightX + 14 + tileW + tileGap, tRow1Y, tileW, tileH, "安全拆除",
                    gs.queuedDemolitions + " (防3x3)", pal, fSub, fMono);
            drawWorkflowTile(rightX + 14, tRow2Y, tileW, tileH, "种子挖矿", minerVal, pal, fSub, fMono);
            drawWorkflowTile(rightX + 14 + tileW + tileGap, tRow2Y, tileW, tileH, "农/蜂/TC4", specState, pal, fSub, fMono);

            int rbY = curY + 98;
            ui.drawIconTextButton(rightX + 14, rbY, 114, 30, RtsIcons.Icon.CUBE_3D, "进入 3D 建造", "primary", mx, my, new Runnable() {
                @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.WORLD); }
            }, null);
            ui.drawIconTextButton(rightX + 136, rbY, 96, 30, RtsIcons.Icon.WORLD, "世界导航", "ghost", mx, my, new Runnable() {
                @Override public void run() { navigate(Route.WORLD); }
            }, null);
            curY += heroH + 8;

            // ---- Band 4: 4 Clickable Stat Cards (1:1 Web Preview) ----
            int sGap = 10;
            int sW = (cwArea - sGap * 3) / 4;
            drawWebStatCard(x, curY, sW, statH,
                    "AI 指挥官 & HTTP",
                    gs.aiLocalServerRunning ? (":" + gs.aiLocalServerPort) : "已停",
                    "26 项工具 · " + (gs.aiBusy ? "执行中" : "就绪"),
                    Route.AI, pal, mx, my);
            drawWebStatCard(x + (sW + sGap), curY, sW, statH,
                    "蓝图库 & Planner",
                    cachedBpCount + " 蓝图 / " + cachedPlannerCount + " 链",
                    "采集 · 清点缺料 · 一键投射",
                    Route.BLUEPRINTS, pal, mx, my);
            drawWebStatCard(x + (sW + sGap) * 2, curY, sW, statH,
                    "站点 & 箱子名单",
                    gs.stationCount + " 站 / " + gs.readableStorageCount + " 箱",
                    "模式: " + formatStorageFilterMode(storageCfg.mode) + " · " + (gs.hasAe2WirelessTerminal ? "AE2直连" : "本地"),
                    Route.STORAGE, pal, mx, my);
            drawWebStatCard(x + (sW + sGap) * 3, curY, sW, statH,
                    "特色与产线",
                    cachedEnabledLineCount + " 产线 · " + cachedVeinCount + " 矿脉",
                    "ESP:" + (oreSt.espEnabled ? oreSt.espStyle.displayLabel() : "关") + " · 匠魂就绪",
                    Route.SPECIAL, pal, mx, my);
            curY += statH + 10;

            // ---- Band 5: Facility Distribution Donut Chart + 3 Live Subsystem Quick Toggles ----
            fSecTitle.draw("基地设施分布与子系统快捷控制", x, curY, pal.ink);
            String goLink = "进入站点与产线 →";
            int goW = (int) Math.ceil(fSub.width(goLink)) + 8;
            fSub.draw(goLink, x + cwArea - goW, curY + 2, pal.trmAccentText());
            ui.addHit(x + cwArea - goW - 4, curY - 2, goW + 8, 22, new Runnable() {
                @Override public void run() { navigate(Route.STORAGE); }
            });
            curY += bottomTitleH + 4;

            // Left Card: Real 2x Hi-DPI Anti-Aliased Donut Ring + 4-Row Legend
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
            fRingNum.drawCentered(totalFac + " 设施", ringX + ringSz * 0.5, ringY + ringSz * 0.5 - 12, pal.ink);
            fRingSub.drawCentered("可读仓储 " + storageCnt, ringX + ringSz * 0.5, ringY + ringSz * 0.5 + 4, pal.muted);

            int legX = ringX + ringSz + 20;
            int legW = Math.max(80, (x + leftW - 16) - legX);
            String[][] legend = {
                    { "可读仓储 / AE2", storageCnt + " 容器" },
                    { "格雷单机工作站", gtSingle + " 台" },
                    { "多方块控制器", gtMulti + " 座" },
                    { "已启用自定义产线", lineCnt + " 条" }
            };
            int legStartY = curY + (bottomCardsH - 4 * 28) / 2;
            for (int i = 0; i < 4; i++) {
                int ly = legStartY + i * 28;
                LiquidGlassRenderer.drawRoundedRect(legX, ly + 8, 8, 8, 4.0, segCols[i]);
                int cntW = (int) Math.ceil(fMono.width(legend[i][1])) + 6;
                fReg.draw(fReg.trim(legend[i][0], Math.max(40, legW - cntW - 14)), legX + 14, ly + 4, pal.ink);
                fMono.draw(legend[i][1], legX + legW - cntW + 4, ly + 5, pal.muted);
            }

            // Right Card: 3 Real Interactive Subsystem Toggle Rows
            ui.drawCard(rightX, curY, rightW, bottomCardsH, false);
            int rowH = bottomCardsH / 3;
            int txtMax = Math.max(80, rightW - 78);

            // Toggle 1: OreSim 3D Radar ESP
            int r0Y = curY;
            fBold.draw(fBold.trim("矿脉 / 油田 3D 雷达透视", txtMax), rightX + 16, r0Y + 9, pal.ink);
            String espSub = oreSt.espRangeBlocks + " 格内已锁定 " + cachedVeinCount + " 处矿脉 · "
                    + (oreSt.espEnabled ? oreSt.espStyle.displayLabel() : "已关闭");
            fSub.draw(fSub.trim(espSub, txtMax), rightX + 16, r0Y + 26, pal.muted);
            ui.drawSwitch("home_sw_esp", rightX + rightW - 56, r0Y + (rowH - 20) / 2, oreSt.espEnabled, new Runnable() {
                @Override
                public void run() {
                    boolean next = !RtsUiApi.oresim().getStatus().espEnabled;
                    RtsUiApi.oresim().setEspEnabled(next);
                    lastSnapshotMs = 0L;
                    showToast(next ? ("已开启矿脉 3D 雷达透视 (" + RtsUiApi.oresim().getStatus().espStyle.displayLabel() + ")") : "已关闭矿脉 3D 雷达透视");
                }
            });
            LiquidGlassRenderer.drawRoundedRect(rightX + 14, r0Y + rowH, rightW - 28, 1.0, 0.5, pal.trmHairline());

            // Toggle 2: CropsNH Auto-Breeding
            int r1Y = curY + rowH;
            fBold.draw(fBold.trim("CropsNH 农田自动杂交托管", txtMax), rightX + 16, r1Y + 9, pal.ink);
            List<CropsFarmZone> zones = cachedCropsZones;
            CropsFarmZone firstZone = !zones.isEmpty() ? zones.get(0) : null;
            String zLabel = firstZone != null
                    ? ((firstZone.name != null && !firstZone.name.trim().isEmpty()) ? firstZone.name.trim() : firstZone.id)
                    : "未划区";
            String cropSub = "区域 [" + zLabel + "] · " + (cropSt.active ? ("运行中 · " + cropSt.statusText) : "待机（点开关启动）");
            fSub.draw(fSub.trim(cropSub, txtMax), rightX + 16, r1Y + 26, pal.muted);
            ui.drawSwitch("home_sw_crops", rightX + rightW - 56, r1Y + (rowH - 20) / 2, cropSt.active, new Runnable() {
                @Override
                public void run() {
                    CropsUiApi crApi = RtsUiApi.crops();
                    if (crApi.getStatus().active) {
                        crApi.stop();
                        showToast("已停止 CropsNH 农田自动杂交");
                    } else {
                        String tgt = extraPages.selectedCropTarget;
                        if (tgt == null || tgt.isEmpty()) {
                            List<CropsUiApi.CropCatalogEntry> allC = crApi.getAllRegisteredCrops();
                            if (!allC.isEmpty()) tgt = allC.get(0).id;
                        }
                        if (tgt == null || tgt.isEmpty()) {
                            navigate(Route.SPECIAL);
                            showToast("请先在「农业 · 养蜂 · TC4」选择目标作物与农田区");
                        } else {
                            showToast(crApi.startAutoMutation(tgt).message);
                        }
                    }
                    refreshSnapshotsIfNeeded(true);
                }
            });
            LiquidGlassRenderer.drawRoundedRect(rightX + 14, r1Y + rowH, rightW - 28, 1.0, 0.5, pal.trmHairline());

            // Toggle 3: Ghost Projection Auto-Build + AE2 Direct Pull
            int r2Y = curY + rowH * 2;
            fBold.draw(fBold.trim("幽灵投影自动建造与 AE2 直拉", txtMax), rightX + 16, r2Y + 9, pal.ink);
            fSub.draw(fSub.trim("幽灵投影就绪时自动补齐单/多方块", txtMax), rightX + 16, r2Y + 26, pal.muted);
            ui.drawSwitch("home_sw_autobuild", rightX + rightW - 56, r2Y + (rowH - 20) / 2, cachedAutoBuild, new Runnable() {
                @Override
                public void run() {
                    boolean next = RtsUiApi.projection().toggleAutoBuild();
                    showToast(next ? "已开启幽灵投影自动建造" : "已暂停幽灵投影自动建造");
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

    // ======================== Route 2: AI Commander ========================

    private void renderAi(int x, int y, int w, int h, int mx, int my) {
        final AiUiApi ai = RtsUiApi.ai();
        AiUiApi.AiStateSnapshot st = cachedAiState != null ? cachedAiState : ai.getState();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(fTitle.trim("AI 指挥官 · AiUiApi", Math.max(120, w - 198)), x, y, pal.ink);
        AiUiApi.AiConfigSnapshot aiCfg = cachedAiConfig != null ? cachedAiConfig : ai.getConfig();
        String aiSub = "状态：" + (st.busy ? "执行中" : "就绪")
                + " · 模型：" + (aiCfg.model.isEmpty() ? "未配置" : aiCfg.model)
                + " · 本地 HTTP：" + (st.localServerRunning ? ("127.0.0.1:" + st.localServerPort) : "已停止");
        ui.drawIconTextButton(x + w - 186, y + 2, 92, 28, RtsIcons.Icon.BOLT, "测试连接", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                ai.testConnectionAsync(new Consumer<UiActionResult>() {
                    @Override public void accept(UiActionResult res) { showToast(res.message); }
                });
                showToast("正在测试 API 连通性...");
            }
        }, null);
        ui.drawIconTextButton(x + w - 88, y + 2, 88, 28, RtsIcons.Icon.CLOSE, "清空对话", "danger", mx, my, new Runnable() {
            @Override public void run() { ai.clearConversation(); lastAiMsgCount = 0; lastSnapshotMs = 0L; showToast("已清空 AI 对话记录"); }
        }, null);
        fSub.draw(fSub.trim(aiSub, Math.max(120, w - 198)), x, y + 25, pal.muted);

        int by = y + 48;
        int bh = h - 48;
        int leftW = (int) (w * 0.55);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // Left: Multi-Line Wrapped & Auto-Scrolling Chat Log + Quick Prompts + Prompt Input Box
        ui.drawCard(x, by, leftW, bh, false);
        fBold.draw("自然语言指挥对话", x + 16, by + 12, pal.ink);
        ui.drawChip(this.fontRendererObj, x + leftW - 84, by + 10, st.busy ? "执行中" : "26 工具", st.busy ? "accent" : "ok");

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
                List<String> lines = fReg.wrap(body.isEmpty() ? "(空消息)" : body, wrapMaxW, 8);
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
                List<String> emptyLines = fSub.wrap("点击下方快捷指令或直接输入自然语言，支持多轮 Function Calling 自动调用 26 项纯客户端工具。", leftW - 36, 3);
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

        // Quick Prompt Pills (concise labels so 1280x720+NEI never truncates with '...')
        final String[] quickLabels = { "扫描站点", "清点缺料", "查附近矿脉" };
        final String[] quickPrompts = { "扫描基地站点与箱子", "清点队列缺料", "查询附近 GTNH 矿脉" };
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
                st.busy ? "取消" : "发送", st.busy ? "danger" : "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (ai.getState().busy) { ai.cancelCurrentRequest(); lastSnapshotMs = 0L; showToast("已取消 AI 任务"); }
                        else { inAiPrompt.onEnter.run(); }
                    }
                }, null);

        // Right: Config / 26 Tools / Local HTTP TRM-UI Horizontal Sliding SegmentControl
        ui.drawCard(rightX, by, rightW, bh, false);
        final String[] aiTabs = { "config", "tools", "http" };
        String[] aiTabLabels = { "模型配置", "26 工具", "HTTP 接口" };
        int aiTabIdx = "tools".equals(aiSubTab) ? 1 : ("http".equals(aiSubTab) ? 2 : 0);
        ui.drawSegmentControl("ai_subtab", rightX + 12, by + 12, rightW - 24, 32, aiTabLabels, null, aiTabIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { aiSubTab = aiTabs[idx]; }
        });

        int ry = by + 54;
        if ("config".equals(aiSubTab)) {
            final List<AiProviderPreset> presets = !cachedAiPresets.isEmpty() ? cachedAiPresets : ai.getProviderPresets();
            List<LiquidWidgets.MenuOption> presetOpts = new ArrayList<>();
            String curPresetLbl = "快速套用厂商预设";
            for (final AiProviderPreset preset : presets) {
                boolean matched = preset.defaultBaseUrl != null && preset.defaultBaseUrl.equalsIgnoreCase(inAiBaseUrl.value.trim());
                if (matched) curPresetLbl = "预设：" + preset.displayName;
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
                                lastSnapshotMs = 0L;
                                showToast("已套用预设：" + preset.displayName);
                            }
                        }));
            }
            ui.drawMenuTrigger("ai_presets", rightX + 14, ry, rightW - 28, 32, RtsIcons.Icon.AI_SPARK,
                    curPresetLbl, false, false, false, null, null, null, presetOpts, mx, my, null);
            ry += 42;
            fSub.draw("API Base URL", rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inAiBaseUrl, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 56;
            fSub.draw("API Key (留空保留当前密钥)", rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inAiKey, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 56;
            fSub.draw("模型名称 Model", rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inAiModel, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 62;
            ui.drawIconTextButton(rightX + 14, ry, (rightW - 38) / 2, 32, RtsIcons.Icon.CHECK, "保存配置", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    AiUiApi.AiConfigSnapshot cur = ai.getConfig();
                    String keyToSave = inAiKey.value.isEmpty() ? cur.apiKey : inAiKey.value;
                    lastSnapshotMs = 0L;
                    showToast(ai.updateLlmConfig(true, inAiBaseUrl.value, keyToSave, inAiModel.value, cur.maxToolRounds, cur.systemPromptExtra).message);
                }
            }, null);
            ui.drawIconTextButton(rightX + 24 + (rightW - 38) / 2, ry, (rightW - 38) / 2, 32, RtsIcons.Icon.BOLT, "测试连通性", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    ai.testConnectionAsync(new Consumer<UiActionResult>() {
                        @Override public void accept(UiActionResult res) { showToast(res.message); }
                    });
                    showToast("正在测试 API 连通性...");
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
            ui.drawIconTextButton(rightX + 12, by + bh - 86, rightW - 24, 32, RtsIcons.Icon.PLAY, "手动执行选中工具", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    if (tools.isEmpty()) return;
                    String tName = tools.get(aiSelectedToolIdx).name;
                    JsonObject args = new JsonObject();
                    try { args = new JsonParser().parse(inAiToolArgs.value).getAsJsonObject(); } catch (Throwable ignored) {}
                    aiToolResult = ai.executeToolSync(tName, args);
                    lastSnapshotMs = 0L;
                    showToast("已执行工具：" + tName);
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
                        showToast("已复制工具返回 JSON 到剪贴板");
                    }
                });
            }
        } else {
            fSub.draw("本地端口（如 25575，供外部 Agent 接入）", rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inHttpPort, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 58;
            fSub.draw("Bearer Token（留空=本地免密）", rightX + 14, ry, pal.muted);
            ui.drawTextInput(this.fontRendererObj, inHttpToken, rightX + 14, ry + 18, rightW - 28, 30);
            ry += 62;
            ui.drawIconTextButton(rightX + 14, ry, rightW - 28, 34, RtsIcons.Icon.BOLT,
                    st.localServerRunning ? ("停止本地接口 (:" + st.localServerPort + ")") : "启动本地 HTTP 自动化接口",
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

    // ======================== Route 3: Crafting & Queue ========================

    private ItemStack resolveTreeIcon(ItemKey key) {
        if (key == null) return null;
        if (treeIconCache.containsKey(key)) {
            return treeIconCache.get(key);
        }
        ItemStack resolved = null;
        try {
            resolved = com.gtnhrts.recipe.ItemKeyAdapter.toStack(key);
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

        fTitle.draw("自动合成、库存检索与生产队列", x, y, pal.ink);
        fSub.draw("左键点击或直接拖入右侧 GTNH 2.9.0 NEI 物品即可加入多阶段自动生产队列", x, y + 25, pal.muted);

        int ty = y + 48;
        final String[] craftTabs = { "queue", "tree", "search", "pinned" };
        String[] craftLabels = {
                "生产队列 (" + cachedQueueEntries.size() + ")",
                "合成配方树",
                "搜索与库存",
                "钉选配方 (" + cachedPinnedCount + ")"
        };
        int craftIdx = "tree".equals(craftSubTab) ? 1 : ("search".equals(craftSubTab) ? 2 : ("pinned".equals(craftSubTab) ? 3 : 0));
        ui.drawTabs("craft_tabs", x, ty, w, 34, craftLabels, craftIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { craftSubTab = craftTabs[idx]; stageScroll = 0; }
        });

        int by = ty + 42;
        if ("queue".equals(craftSubTab)) {
            ui.drawIconTextButton(x, by, 114, 32, RtsIcons.Icon.PLAY, "启动全部", "primary", mx, my, new Runnable() {
                @Override public void run() { showToast(cr.startQueueAll().message); lastSnapshotMs = 0L; }
            }, null);
            ui.drawIconTextButton(x + 122, by, 114, 32, RtsIcons.Icon.RESUME, "重扫规划", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    int n = cr.scanAndReplanQueue();
                    int qCnt = cr.getQueueEntries().size();
                    lastSnapshotMs = 0L;
                    showToast("已重扫 " + n + " 站点并规划 " + qCnt + " 项队列");
                }
            }, null);
            ui.drawIconTextButton(x + 244, by, 114, 32, RtsIcons.Icon.STORAGE, "整理存仓", "ghost", mx, my, new Runnable() {
                @Override public void run() { showToast(cr.depositSurplusToChest(6).message); lastSnapshotMs = 0L; }
            }, null);
            ui.drawIconTextButton(x + w - 92, by, 92, 32, RtsIcons.Icon.CLOSE, "清空队列", "danger", mx, my, new Runnable() {
                @Override public void run() { cr.clearQueue(); lastSnapshotMs = 0L; showToast("已清空生产队列"); }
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
                boolean planReady = qe.lastPlan != null && qe.lastPlan.success;
                int stageCnt = qe.lastPlan != null ? qe.lastPlan.stages.size() : 0;
                fSub.draw(planReady ? ("规划就绪 · 共 " + stageCnt + " 阶段") : "待扫描或缺少原料", x + 44, ry + 25, planReady ? pal.trmOk() : pal.muted);
                ui.addHit(x, ry, Math.max(80, rowW - 196), 44, new Runnable() {
                    @Override public void run() { cr.setSelectedQueueIndex(qe.index); lastSnapshotMs = 0L; }
                });

                ui.drawIconButton(x + rowW - 186, ry + 8, 30, 28, RtsIcons.Icon.MINUS, "ghost", mx, my, new Runnable() {
                    @Override public void run() { cr.adjustQueueCount(qe.index, -1); lastSnapshotMs = 0L; }
                });
                ui.drawIconButton(x + rowW - 150, ry + 8, 30, 28, RtsIcons.Icon.PLUS, "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (isShiftKeyDown()) {
                            openQuantityPicker(qe.target, qe.iconStack, null);
                        } else {
                            cr.adjustQueueCount(qe.index, 1);
                            lastSnapshotMs = 0L;
                        }
                    }
                });
                ui.drawIconTextButton(x + rowW - 114, ry + 8, 66, 28, RtsIcons.Icon.PLAY, "生产", "primary", mx, my, new Runnable() {
                    @Override public void run() { showToast(cr.startQueueEntry(qe.index).message); lastSnapshotMs = 0L; }
                }, null);
                ui.drawIconButton(x + rowW - 42, ry + 8, 30, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { cr.removeQueueEntry(qe.index); lastSnapshotMs = 0L; }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, by + 44, listH, qScroll, vis, entries.size());
            if (entries.isEmpty()) {
                ui.drawCard(x, ry, w, 76, false);
                fReg.draw("生产队列为空。左键点击右侧 NEI 物品栏，或在「搜索与库存」页搜索任意物品加入生产队列。", x + 18, ry + 28, pal.muted);
            }
        } else if ("tree".equals(craftSubTab)) {
            CraftingUiApi.QueueEntrySnapshot sel = null;
            for (CraftingUiApi.QueueEntrySnapshot qe : cachedQueueEntries) {
                if (qe.selected) { sel = qe; break; }
            }
            if (sel == null && !cachedQueueEntries.isEmpty()) sel = cachedQueueEntries.get(0);
            final com.gtnhrts.recipe.ProductionQueue.QueueEntry diagEntry =
                    com.gtnhrts.recipe.ProductionQueue.get().getLastDiagnosticEntry();
            boolean useDiagnostic = (diagEntry != null && diagEntry.getLastPlan() != null
                    && diagEntry.getLastPlan().rootTree != null)
                    && (sel == null || sel.lastPlan == null || sel.lastPlan.rootTree == null
                    || (sel.lastPlan.success && !diagEntry.getLastPlan().success));
            final com.gtnhrts.recipe.ProductionPlan activeTreePlan = useDiagnostic
                    ? diagEntry.getLastPlan()
                    : (sel != null ? sel.lastPlan : null);
            final String activeTreeName = useDiagnostic
                    ? (diagEntry.target != null ? diagEntry.target.displayName : "?")
                    : (sel != null ? sel.displayName : "");
            final int activeTreeCount = useDiagnostic
                    ? diagEntry.getCount()
                    : (sel != null ? sel.count : 0);

            int btnCursor = x;
            ui.drawIconTextButton(btnCursor, by, 110, 30, RtsIcons.Icon.RESUME, "重扫并规划", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    int n = cr.scanAndReplanQueue();
                    int qCnt = cr.getQueueEntries().size();
                    cachedFlatTreeRoot = null;
                    lastSnapshotMs = 0L;
                    showToast("已重扫 " + n + " 站点并规划 " + qCnt + " 项队列");
                }
            }, null);
            btnCursor += 116;
            final CraftingUiApi.QueueEntrySnapshot targetEntry = sel;
            if (useDiagnostic) {
                ui.drawIconTextButton(btnCursor, by, 126, 30, RtsIcons.Icon.PLAY, "重试此缺料项", "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        com.gtnhrts.recipe.ProductionQueue.get().clearLastDiagnosticPlan();
                        UiActionResult r = cr.enqueueOrStart(diagEntry.target, diagEntry.getIconStack(), diagEntry.getCount(), null);
                        showToast(r != null ? r.message : "已重试规划");
                        cachedFlatTreeRoot = null;
                        lastSnapshotMs = 0L;
                    }
                }, null);
                btnCursor += 132;
                ui.drawIconTextButton(btnCursor, by, 88, 30, RtsIcons.Icon.CLOSE, "关闭诊断", "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        com.gtnhrts.recipe.ProductionQueue.get().clearLastDiagnosticPlan();
                        cachedFlatTreeRoot = null;
                        lastSnapshotMs = 0L;
                    }
                }, null);
                btnCursor += 94;
            } else if (targetEntry != null) {
                ui.drawIconTextButton(btnCursor, by, 118, 30, RtsIcons.Icon.PLAY, "立即启动此项", "primary", mx, my, new Runnable() {
                    @Override public void run() { showToast(cr.startQueueEntry(targetEntry.index).message); lastSnapshotMs = 0L; }
                }, null);
                btnCursor += 124;
            }

            // Right-side Recipe Tree Filter & Collapse Controls: [仅展开缺料分支] + [全部展开]
            int filterW = 128;
            int expandAllW = 78;
            int filterX = Math.max(btnCursor + 6, x + w - filterW - expandAllW - 6);
            ui.drawIconTextButton(filterX, by, filterW, 30, null, "仅展开缺料分支",
                    treeMissingOnly ? "on" : "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            treeMissingOnly = !treeMissingOnly;
                            cachedFlatTreeRoot = null;
                            ui.setScrollOffset("craft_tree_nodes", 0);
                        }
                    }, null);
            if (filterX + filterW + 6 + expandAllW <= x + w + 2) {
                ui.drawIconTextButton(filterX + filterW + 6, by, expandAllW, 30, null,
                        collapsedTreePaths.isEmpty() ? "收起次级" : "全部展开", "ghost", mx, my, new Runnable() {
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

            // Queue-entry selector pills row so player can switch active Recipe Tree target in 1 click!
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
                                    com.gtnhrts.recipe.ProductionQueue.get().clearLastDiagnosticPlan();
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
            if (activeTreePlan == null || activeTreePlan.rootTree == null) {
                fBold.draw("尚未选中可展开的规划配方树", x + 18, treeY + 18, pal.ink);
                fSub.draw("请先在「生产队列」或 NEI 栏添加目标物品，再点击上方「重扫并规划」展开多阶段依赖树。", x + 18, treeY + 42, pal.muted);
            } else {
                String filterSig = treeMissingOnly + "|" + collapsedTreePaths.hashCode() + "|" + collapsedTreePaths.size();
                if (cachedFlatTreeRoot != activeTreePlan.rootTree || !filterSig.equals(cachedFlatTreeFilterSig)) {
                    cachedFlatTreeRoot = activeTreePlan.rootTree;
                    cachedFlatTreeFilterSig = filterSig;
                    cachedFlatTree = TreeFilterPolicy.flattenTree(activeTreePlan.rootTree, collapsedTreePaths, treeMissingOnly);
                }
                List<TreeFilterPolicy.FlatNode> flat = cachedFlatTree;
                fBold.draw(fBold.trim("依赖树：" + activeTreeName + " ×" + activeTreeCount + " · " + activeTreePlan.summary, w - 36),
                        x + 16, treeY + 10, activeTreePlan.success ? pal.trmOk() : pal.trmDanger());
                int listTop = treeY + 34;
                if (!activeTreePlan.success && activeTreePlan.missing != null && !activeTreePlan.missing.isEmpty() && treeH >= 150) {
                    int barY = treeY + 30;
                    ui.drawRow(x + 12, barY, w - 24, 28, true, false);
                    RtsTrueTypeFont fTag = RtsTrueTypeFont.bold(11.0f);
                    String hdr = "最终缺料汇总：";
                    fTag.draw(hdr, x + 20, barY + 7, pal.trmDanger());
                    int px = x + 22 + (int) Math.ceil(fTag.width(hdr));
                    for (int mi = 0; mi < activeTreePlan.missing.size(); mi++) {
                        final com.gtnhrts.recipe.ProductionPlan.MissingRequirement mr = activeTreePlan.missing.get(mi);
                        if (mr == null || mr.item == null) continue;
                        String mReason = mr.reason != null ? mr.reason : "";
                        boolean missStation = mReason.startsWith("Missing:") || mReason.startsWith("缺少:");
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
                                if (st != null) {
                                    NeiBridge.openRecipesFor(st);
                                }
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
                    boolean stationMiss = node.missing && (node.statusNote.startsWith("缺少:") || node.statusNote.startsWith("Missing:"));
                    boolean isLeafBottleneck = node.missing && (!anyChildMissing || stationMiss);
                    boolean isPendingUpstream = node.missing && !isLeafBottleneck;

                    ui.drawRow(rxRow, ny, rwRow, cardH, isLeafBottleneck, hov);

                    String status = isLeafBottleneck ? ("缺料 · " + node.statusNote)
                            : (isPendingUpstream ? ("待合成 (缺底层原料) · " + node.statusNote)
                            : (node.station != null ? node.station.displayName : (node.statusNote.isEmpty() ? "已有库存" : node.statusNote)));
                    String tone = isLeafBottleneck ? "err" : (isPendingUpstream ? "warn" : (node.craftedCount > 0 ? "accent" : "ok"));
                    String chipTxt = isLeafBottleneck ? (stationMiss ? "缺机器" : "缺原料")
                            : (isPendingUpstream ? "缺前置"
                            : (fn.collapsed ? ("已折叠 (" + node.children.size() + ")")
                            : (node.craftedCount > 0 ? ("合成 ×" + node.craftedCount) : ("库存 ×" + node.fromStockCount))));
                    int chipW = ui.drawChip(this.fontRendererObj, x + 12 + rowW - 92, ny + 9, chipTxt, tone);

                    // Branch collapse/expand toggle [▾] / [▸] + ItemStack icon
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
                        });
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

                    int availTxt = Math.max(52, (x + 12 + rowW - 96) - curX);
                    String label = (node.item != null ? node.item.displayName : "?") + " ×" + node.requiredCount;
                    fBold.draw(fBold.trim(label, availTxt), curX, ny + 5, isLeafBottleneck ? pal.trmDanger() : pal.ink);
                    fSub.draw(fSub.trim(status, availTxt), curX, ny + 22, pal.muted);

                    int bodyHitX = fn.expandable ? (rxRow + 30) : rxRow;
                    int bodyHitW = Math.max(60, rwRow - (bodyHitX - rxRow));
                    ui.addHit(bodyHitX, ny, bodyHitW, cardH, new Runnable() {
                        @Override
                        public void run() {
                            if (node.item != null) {
                                ItemStack st = resolveTreeIcon(node.item);
                                if (st != null) {
                                    com.gtnhrts.recipe.ProductionQueue.get().beginRecipeResolution(node.item, st);
                                    NeiBridge.openRecipesFor(st);
                                }
                            }
                        }
                    }, fn.expandable ? new Runnable() {
                        @Override
                        public void run() {
                            if (collapsedTreePaths.contains(fn.path)) collapsedTreePaths.remove(fn.path);
                            else collapsedTreePaths.add(fn.path);
                            cachedFlatTreeRoot = null;
                        }
                    } : null);
                    ny += rowH;
                }
                if (treeMissingOnly && flat.size() == 1 && !activeTreePlan.rootTree.missing && ny + 28 <= treeY + treeH - 6) {
                    fSub.draw("✓ 当前配方树无缺料分支（全部原料与前置工序均就绪，关闭「仅展开缺料分支」可查看完整树）",
                            x + 18, ny + 6, pal.trmOk());
                }
                ui.drawThinScrollBar(x + w - 12, listTop, listH, tScroll, vis, flat.size());
            }
        } else if ("search".equals(craftSubTab)) {
            ui.drawTextInputWithIcon(inCraftSearch, x, by, w - 156, 32, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + w - 146, by, 146, 32, RtsIcons.Icon.STORAGE, "自动巡箱建索引", "ghost", mx, my, new Runnable() {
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
                fSub.draw("当前库存：" + it.stock + " · " + (it.craftable ? "可自动合成" : (sq.isEmpty() ? "已索引库存" : "仅存储")), x + 44, ry + 24, pal.muted);
                ui.drawIconTextButton(x + rowW - 170, ry + 7, 78, 28, RtsIcons.Icon.PLUS, "入队", "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (isShiftKeyDown()) {
                            int idx = cr.addToQueue(it.key, 1);
                            lastSnapshotMs = 0L;
                            showToast("已加入队列 #" + (idx + 1) + "：" + it.displayName);
                        } else {
                            openQuantityPicker(it.key, it.iconStack, null);
                        }
                    }
                }, null);
                ui.drawIconTextButton(x + rowW - 84, ry + 7, 74, 28, RtsIcons.Icon.STORAGE, "提取", "ghost", mx, my, new Runnable() {
                    @Override public void run() { showToast(cr.fetchFromStorage(it.key, 16).message); }
                }, null);
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, sScroll, vis, hits.size());
            if (hits.isEmpty()) {
                ui.drawCard(x, listTop, w, 68, false);
                fReg.draw(fReg.trim(sq.isEmpty()
                        ? "当前无已索引仓储库存。请输入关键词搜索全量 GTNH 配方，或点击右上角「自动巡箱建索引」。"
                        : "未找到匹配「" + sq + "」的物品或库存，请换个中英文关键词。", w - 36), x + 18, listTop + 24, pal.muted);
            }
        } else {
            List<Map.Entry<String, String>> pinnedList = cachedPinnedList;
            ui.drawIconTextButton(x + w - 140, by, 140, 32, RtsIcons.Icon.CLOSE, "清空钉选配方", "danger", mx, my, new Runnable() {
                @Override
                public void run() {
                    cr.clearPinnedRecipes();
                    cr.scanAndReplanQueue();
                    cachedPinnedList = Collections.emptyList();
                    cachedPinnedCount = 0;
                    lastSnapshotMs = 0L;
                    showToast("已清空全部钉选配方并重规划");
                }
            }, null);
            int listTop = by + 44;
            int listH = Math.max(60, (y + h) - listTop);
            int rowStep = 40;
            int vis = Math.max(1, listH / rowStep);
            int pScroll = ui.registerScrollRegion("craft_pinned_list", x, listTop, w, listH, pinnedList.size(), vis);
            int rowW = pinnedList.size() > vis ? (w - 8) : w;
            int ry = listTop;
            for (int i = pScroll; i < pinnedList.size() && ry + 36 <= listTop + listH; i++) {
                final Map.Entry<String, String> e = pinnedList.get(i);
                ui.drawRow(x, ry, rowW, 36, false, false);
                String machineDisp = com.gtnhrts.client.RtsI18n.machineName(e.getValue());
                fReg.draw(fReg.trim(e.getKey() + "  →  " + machineDisp, Math.max(80, rowW - 56)), x + 14, ry + 10, pal.ink);
                ui.drawIconButton(x + rowW - 36, ry + 4, 28, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        cr.unpinRecipe(e.getKey());
                        lastSnapshotMs = 0L;
                        refreshSnapshotsIfNeeded(true);
                        showToast("已取消钉选并重规划：" + e.getKey());
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, pScroll, vis, pinnedList.size());
            if (pinnedList.isEmpty()) {
                ui.drawCard(x, listTop, w, 68, false);
                fReg.draw("暂无 NEI 钉选配方。在 NEI 配方页点击 [R]/[S] 按钮即可锁定指定机器与配方。", x + 18, listTop + 25, pal.muted);
            }
        }
    }

    // ======================== Route 4: Blueprints & GTNH Planner (1:1 Web Preview) ========================

    private void renderBlueprints(int x, int y, int w, int h, int mx, int my) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        fTitle.draw(fTitle.trim("蓝图库与 GTNH Planner", Math.max(120, w - 310)), x, y, pal.ink);
        fSub.draw(fSub.trim("选区采集、材料清点、一键投射 3D 与产线导入", Math.max(120, w - 310)), x, y + 25, pal.muted);

        ui.drawIconTextButton(x + w - 296, y + 2, 146, 30, RtsIcons.Icon.CUBE_3D, "在 3D 中收集蓝图", "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                Builder3DHud.setPendingBlueprintCapture(true);
                BuilderScreen.setPendingInitialTool(Builder3DHud.Tool.BLUEPRINT);
                openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS);
            }
        }, null);
        ui.drawIconTextButton(x + w - 144, y + 2, 144, 30, RtsIcons.Icon.RESUME, "刷新蓝图/Planner", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                BlueprintPanel.reload();
                RtsPlannerLinePanel.get().refreshNow();
                lastSlowSnapshotMs = 0L;
                refreshSnapshotsIfNeeded(true);
                showToast("已刷新本地蓝图库 (" + cachedBpCount + ") 与 Planner 产线 (" + cachedPlannerCount + ")");
            }
        }, null);

        int ty = y + 46;
        final String[] bpTabs = { "library", "planner" };
        String[] bpLabels = {
                "蓝图库与材料清点 (" + cachedBpCount + ")",
                "GTNH Planner 产线链 (" + cachedPlannerCount + ")"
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

            // Left Card: Blueprint Search + Scrollable Library List
            ui.drawCard(x, by, leftW, bh, false);
            ui.drawTextInputWithIcon(inBpSearch, x + 12, by + 12, leftW - 92, 30, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + leftW - 74, by + 12, 62, 30, null, "目录", "ghost", mx, my, new Runnable() {
                @Override public void run() { BlueprintPanel.openFolderForConsole(); showToast("已打开本地蓝图目录"); }
            }, null);

            String bq = inBpSearch.value.trim().toLowerCase(Locale.ROOT);
            if (cachedBpFilterSrc != cachedBlueprints || !bq.equals(cachedBpFilterQuery)) {
                cachedBpFilterSrc = cachedBlueprints;
                cachedBpFilterQuery = bq;
                List<BlueprintPanel.BlueprintSummary> built = new ArrayList<>();
                for (BlueprintPanel.BlueprintSummary b : cachedBlueprints) {
                    if (!bq.isEmpty() && !b.name.toLowerCase(Locale.ROOT).contains(bq)
                            && !b.fileName.toLowerCase(Locale.ROOT).contains(bq)
                            && !b.formatLabel.toLowerCase(Locale.ROOT).contains(bq)) {
                        continue;
                    }
                    built.add(b);
                }
                cachedFilteredBlueprints = built;
            }
            List<BlueprintPanel.BlueprintSummary> filtered = cachedFilteredBlueprints;

            BlueprintPanel.BlueprintSummary selected = null;
            for (BlueprintPanel.BlueprintSummary b : filtered) {
                if (b.fileName.equals(bpSelectedFile)) { selected = b; break; }
            }
            if (selected == null && !filtered.isEmpty()) {
                selected = filtered.get(0);
                bpSelectedFile = selected.fileName;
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
                RtsTrueTypeFont.bold(11.0f).drawCentered("蓝", x + 31, ry + 14, isSel ? pal.onAccent() : pal.ink);
                int nameMax = Math.max(50, rowW - 84);
                fBold.draw(fBold.trim(bp.name, nameMax), x + 50, ry + 5, isSel ? pal.trmAccentText() : pal.ink);
                fSub.draw(fSub.trim(bp.formatLabel + " · " + bp.sizeText + " · " + bp.blockCount + " 格", nameMax), x + 50, ry + 22, pal.muted);
                ui.addHit(x + 12, ry, Math.max(40, rowW - 34), 40, new Runnable() {
                    @Override
                    public void run() {
                        bpSelectedFile = bp.fileName;
                        BlueprintPanel.selectBlueprintForConsole(bp.fileName);
                    }
                });
                ui.drawIconButton(x + 12 + rowW - 30, ry + 8, 24, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        BlueprintPanel.deleteBlueprintForConsole(bp.fileName);
                        lastSlowSnapshotMs = 0L;
                        refreshSnapshotsIfNeeded(true);
                        showToast("已删除蓝图：" + bp.name);
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + leftW - 12, listY + 2, listH - 4, bScroll, vis, filtered.size());
            if (filtered.isEmpty()) {
                List<String> emptyLines = fSub.wrap("暂无本地蓝图。点击右上角「在 3D 中收集蓝图」框选现有建筑，或放入 .nbt / .schematic 文件。",
                        Math.max(80, leftW - 40), 3);
                int boxH = Math.max(48, 16 + emptyLines.size() * 15);
                ui.drawRow(x + 12, listY, leftW - 24, boxH, false, false);
                int ey = listY + 10;
                for (String ln : emptyLines) {
                    fSub.draw(ln, x + 20, ey, pal.muted);
                    ey += 15;
                }
            }

            // Right Card: Selected Blueprint Controls + Material Inspector (stock vs need)
            ui.drawCard(rightX, by, rightW, bh, false);
            if (selected != null) {
                final BlueprintPanel.BlueprintSummary selBp = selected;
                int fmtW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(selBp.formatLabel)) + 16;
                fBold.draw(fBold.trim(selBp.name, Math.max(60, rightW - 36 - fmtW)), rightX + 16, by + 12, pal.ink);
                ui.drawChip(this.fontRendererObj, rightX + rightW - 16 - fmtW, by + 10, selBp.formatLabel, "accent");
                fSub.draw(fSub.trim("尺寸 " + selBp.sizeText + " · 共 " + selBp.blockCount + " 方块 · 当前旋转 "
                        + (BlueprintPanel.getYRotationSteps() * 90) + "°", Math.max(80, rightW - 32)), rightX + 16, by + 31, pal.muted);

                int abY = by + 50;
                int btnAvail = Math.max(180, rightW - 32);
                int matHeaderY;
                if (btnAvail >= 344) {
                    int b1 = 84;
                    int b2 = (btnAvail - b1 - 12) * 56 / 100;
                    int b3 = btnAvail - b1 - 12 - b2;
                    ui.drawIconTextButton(rightX + 16, abY, b1, 28, RtsIcons.Icon.RESUME, "旋转 90°", "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            BlueprintPanel.selectBlueprintForConsole(selBp.fileName);
                            BlueprintPanel.rotateSelectedY90();
                            showToast("蓝图已旋转至 " + (BlueprintPanel.getYRotationSteps() * 90) + "°");
                        }
                    }, null);
                    ui.drawIconTextButton(rightX + 16 + b1 + 6, abY, b2, 28, RtsIcons.Icon.CUBE_3D, "一键投射至 3D 建造", "primary", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            BlueprintPanel.selectBlueprintForConsole(selBp.fileName);
                            openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS);
                        }
                    }, null);
                    ui.drawIconTextButton(rightX + 16 + b1 + 6 + b2 + 6, abY, b3, 28, RtsIcons.Icon.AI_SPARK, "准星多方块全息", "ghost", mx, my, new Runnable() {
                        @Override public void run() { showToast(RtsUiApi.projection().startStructureLibAutoBuildLookedBlock(64).message); }
                    }, null);
                    matHeaderY = by + 86;
                } else {
                    int b1 = (btnAvail - 6) * 38 / 100;
                    int b2 = btnAvail - 6 - b1;
                    ui.drawIconTextButton(rightX + 16, abY, b1, 28, RtsIcons.Icon.RESUME, "旋转 90°", "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            BlueprintPanel.selectBlueprintForConsole(selBp.fileName);
                            BlueprintPanel.rotateSelectedY90();
                            showToast("蓝图已旋转至 " + (BlueprintPanel.getYRotationSteps() * 90) + "°");
                        }
                    }, null);
                    ui.drawIconTextButton(rightX + 16 + b1 + 6, abY, b2, 28, RtsIcons.Icon.CUBE_3D, "投射至 3D 建造", "primary", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            BlueprintPanel.selectBlueprintForConsole(selBp.fileName);
                            openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS);
                        }
                    }, null);
                    ui.drawIconTextButton(rightX + 16, abY + 34, btnAvail, 28, RtsIcons.Icon.AI_SPARK, "准星多方块全息", "ghost", mx, my, new Runnable() {
                        @Override public void run() { showToast(RtsUiApi.projection().startStructureLibAutoBuildLookedBlock(64).message); }
                    }, null);
                    matHeaderY = by + 120;
                }

                fSub.draw(fSub.trim("材料清点清单 (BlueprintMaterialInspector · 所需方块数)：", Math.max(80, rightW - 32)), rightX + 16, matHeaderY, pal.muted);
                if (cachedBpMatsSrc != selBp) {
                    cachedBpMatsSrc = selBp;
                    cachedSelectedBpMats = new ArrayList<>(selBp.requiredItems.entrySet());
                }
                List<Map.Entry<ResourceLocation, Integer>> mats = cachedSelectedBpMats;
                int mListY = matHeaderY + 18;
                int mListH = Math.max(60, (by + bh - 12) - mListY);
                int mRowStep = 34;
                int mVis = Math.max(1, mListH / mRowStep);
                int mScroll = ui.registerScrollRegion("bp_mats_list", rightX + 10, mListY, rightW - 20, mListH, mats.size(), mVis);
                int mRowW = mats.size() > mVis ? (rightW - 34) : (rightW - 28);
                int myPos = mListY;
                for (int i = mScroll; i < mats.size() && myPos + 30 <= mListY + mListH; i++) {
                    Map.Entry<ResourceLocation, Integer> me = mats.get(i);
                    String displayMat = resolveResourceDisplayName(me.getKey());
                    int need = me.getValue() != null ? me.getValue().intValue() : 0;
                    String needTxt = "需 " + need;
                    int needW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(needTxt)) + 16;
                    ui.drawRow(rightX + 14, myPos, mRowW, 30, false, false);
                    fReg.draw(fReg.trim(displayMat, Math.max(50, mRowW - 24 - needW)), rightX + 22, myPos + 7, pal.ink);
                    ui.drawChip(this.fontRendererObj, rightX + 14 + mRowW - 8 - needW, myPos + 4, needTxt, "accent");
                    myPos += mRowStep;
                }
                ui.drawThinScrollBar(rightX + rightW - 12, mListY + 2, mListH - 4, mScroll, mVis, mats.size());
                if (mats.isEmpty()) {
                    fSub.draw(fSub.trim(selBp.error.isEmpty() ? "该蓝图无方块材料明细。" : ("解析提示：" + selBp.error), Math.max(80, rightW - 32)),
                            rightX + 16, mListY + 10, pal.muted);
                }
            } else {
                fBold.draw(fBold.trim("3D 蓝图摆放与 StructureLib 全息多方块", rightW - 32), rightX + 16, by + 18, pal.ink);
                List<String> descLines = fSub.wrap("在左侧选择蓝图查看材料清点，或直接对准任意 GT 多方块控制器启动全息自动建造。", Math.max(80, rightW - 32), 3);
                int dy = by + 42;
                for (String ln : descLines) {
                    fSub.draw(ln, rightX + 16, dy, pal.muted);
                    dy += 16;
                }
                int btnTop = Math.max(by + 78, dy + 10);
                int b1w = Math.min(186, Math.max(110, (rightW - 40) / 2));
                int b2w = Math.min(154, Math.max(100, rightW - 40 - b1w));
                ui.drawIconTextButton(rightX + 16, btnTop, b1w, 32, RtsIcons.Icon.AI_SPARK, "对准星多方块自动建造", "primary", mx, my, new Runnable() {
                    @Override public void run() { showToast(RtsUiApi.projection().startStructureLibAutoBuildLookedBlock(64).message); }
                }, null);
                ui.drawIconTextButton(rightX + 24 + b1w, btnTop, b2w, 32, RtsIcons.Icon.BLUEPRINTS, "打开 3D 蓝图面板", "ghost", mx, my, new Runnable() {
                    @Override public void run() { openBuilderScreen(UnifiedCommandDock.DockTab.BLUEPRINTS); }
                }, null);
            }
        } else {
            // GTNH Planner Production Line Tab
            if (GtnhPlannerCompat.isLoaded() && !cachedPlannerNames.isEmpty() && cachedPlannerSnap == null) {
                refreshPlannerSnapshot(true);
            }
            ui.drawCard(x, by, w, bh, false);
            if (!GtnhPlannerCompat.isLoaded()) {
                fBold.draw(fBold.trim("未检测到 GTNH Planner 模组", Math.max(100, w - 36)), x + 18, by + 20, pal.ink);
                List<String> lines = fSub.wrap("安装 gtnhplanner (0.2.0+) 后可在此自动读取已规划产线链，并一键将缺机加入生产队列或投射到 3D 空间。",
                        Math.max(120, w - 36), 3);
                int dy = by + 46;
                for (String ln : lines) {
                    fSub.draw(ln, x + 18, dy, pal.muted);
                    dy += 16;
                }
            } else if (cachedPlannerNames.isEmpty() || cachedPlannerSnap == null) {
                fBold.draw(fBold.trim("尚未读取到打开的 GTNH Planner 产线方案", Math.max(100, w - 36)), x + 18, by + 20, pal.ink);
                List<String> lines = fSub.wrap("请先在 GTNH Planner 内打开或保存任意产线图，然后点击右上角「刷新蓝图/Planner」。",
                        Math.max(120, w - 36), 3);
                int dy = by + 46;
                for (String ln : lines) {
                    fSub.draw(ln, x + 18, dy, pal.muted);
                    dy += 16;
                }
                ui.drawIconTextButton(x + 18, Math.max(by + 80, dy + 10), Math.min(186, w - 36), 32, RtsIcons.Icon.LINES, "在 3D 中打开 Planner", "primary", mx, my, new Runnable() {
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
                ui.drawIconTextButton(addBtnX, by + 14, btnAddW, 30, RtsIcons.Icon.PLUS, "全部机器加队列", "ghost", mx, my, new Runnable() {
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
                        showToast("已将 Planner 产线中的 " + added + " 种机器加入生产队列");
                    }
                }, null);
                ui.drawIconTextButton(projBtnX, by + 14, btnProjW, 30, RtsIcons.Icon.CUBE_3D, "一键投射产线机器", "primary", mx, my, new Runnable() {
                    @Override public void run() { RtsPlannerLinePanel.get().refreshNow(); openBuilderScreen(UnifiedCommandDock.DockTab.PLANNER); }
                }, null);

                List<GtnhPlannerCompat.PlannedMachine> machines = cachedPlannerSnap.aggregatedMachines;
                fSub.draw(fSub.trim("产线「" + cachedPlannerSnap.planName + "」 · 共 " + machines.size() + " 类设备 / " + cachedPlannerSnap.totalMachineCount + " 台机器",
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
                    String needTxt = "需 ×" + pm.requiredCount;
                    int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(needTxt)) + 16;
                    int chipX = btnX - 8 - chipW;
                    int textMaxW = Math.max(60, chipX - (x + 48) - 8);
                    fBold.draw(fBold.trim(pm.displayName + (pm.multiblock ? " [多方块]" : ""), textMaxW), x + 48, ry + 5, pal.ink);
                    fSub.draw(fSub.trim("等级 " + (pm.tier.isEmpty() ? "-" : pm.tier) + (pm.circuitNumber > 0 ? (" · 电路 #" + pm.circuitNumber) : ""), textMaxW), x + 48, ry + 20, pal.muted);
                    ui.drawChip(this.fontRendererObj, chipX, ry + 7, needTxt, "accent");
                    ui.drawIconTextButton(btnX, ry + 5, 74, 26, RtsIcons.Icon.PLUS, "入队", "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (pm.itemKey != null) {
                                RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount);
                                lastSnapshotMs = 0L;
                                showToast("已入队：" + pm.displayName + " ×" + pm.requiredCount);
                            }
                        }
                    }, null);
                    ry += rowStep;
                }
                ui.drawThinScrollBar(x + w - 14, mY + 2, mH - 4, pScroll, vis, machines.size());
                if (machines.isEmpty()) {
                    ui.drawRow(x + 16, mY, w - 32, 46, false, false);
                    fSub.draw(fSub.trim("当前 Planner 产线方案暂未汇总出机器清单，请在 GTNH Planner 内确认节点后刷新。", Math.max(100, w - 52)),
                            x + 26, mY + 15, pal.muted);
                }
            }
        }
    }

    // ======================== Route 5: Storage & Stations ========================

    private void renderStorage(int x, int y, int w, int h, int mx, int my) {
        final StorageUiApi st = RtsUiApi.storage();
        StorageUiApi.StorageConfigSnapshot cfg = cachedStorageCfg != null ? cachedStorageCfg : st.getConfig();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(fTitle.trim("站点与箱子读取名单 · StorageUiApi", Math.max(120, w - 332)), x, y, pal.ink);
        int readableBoxCnt = cachedGlobalStatus != null ? cachedGlobalStatus.readableStorageCount : cfg.readableStorageCount;
        String stSub = "模式：" + formatStorageFilterMode(cfg.mode) + " · 半径 " + cfg.horizontalRadius + "m · 可读箱子 " + readableBoxCnt + " 个";
        ui.drawIconTextButton(x + w - 318, y + 2, 106, 28, RtsIcons.Icon.PLUS, "准星加白", "primary", mx, my, new Runnable() {
            @Override public void run() { showToast(st.toggleLookedBlockWhitelist().message); lastSnapshotMs = 0L; }
        }, null);
        ui.drawIconTextButton(x + w - 206, y + 2, 106, 28, RtsIcons.Icon.CLOSE, "准星加黑", "danger", mx, my, new Runnable() {
            @Override public void run() { showToast(st.toggleLookedBlockBlacklist().message); lastSnapshotMs = 0L; }
        }, null);
        ui.drawIconTextButton(x + w - 94, y + 2, 94, 28, RtsIcons.Icon.RESUME, "重扫站点", "ghost", mx, my, new Runnable() {
            @Override public void run() { int n = RtsUiApi.crafting().scanStationsAroundPlayer(); refreshStationsSnapshot(); showToast("已扫描周边站点：发现 " + n + " 个"); lastSnapshotMs = 0L; }
        }, null);
        fSub.draw(fSub.trim(stSub, Math.max(100, w - 328)), x, y + 25, pal.muted);

        int ty = y + 48;
        final String[] storageTabs = { "filter", "stations", "lists", "diag" };
        int stCnt = cachedGlobalStatus != null ? cachedGlobalStatus.stationCount : 0;
        String[] storageLabels = { "读取范围与策略", "基地站点 (" + stCnt + ")", "白/黑/被动名单与 3D 区域", "权限诊断" };
        int stIdx = "stations".equals(storageSubTab) ? 1 : ("lists".equals(storageSubTab) ? 2 : ("diag".equals(storageSubTab) ? 3 : 0));
        ui.drawTabs("storage_tabs", x, ty, w, 34, storageLabels, stIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { storageSubTab = storageTabs[idx]; stageScroll = 0; }
        });

        int by = ty + 44;
        if ("filter".equals(storageSubTab)) {
            ui.drawCard(x, by, w, 260, false);
            fBold.draw("扫描范围模式（白名单 / 黑名单长方体保护生效）", x + 16, by + 16, pal.ink);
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
                    showToast("已切换模式：" + formatStorageFilterMode(modes[idx]));
                }
            });
            fReg.draw("动态以玩家为中心限制读取半径：" + cfg.horizontalRadius + " 格", x + 16, by + 94, pal.ink);
            ui.drawSlider("st_dist", x + 16, by + 114, 320, 4, 256, cfg.horizontalRadius, new java.util.function.DoubleConsumer() {
                @Override public void accept(double v) { st.setHorizontalRadius((int) Math.round(v)); lastSnapshotMs = 0L; }
            });
            fReg.draw("白名单模式下仍允许 AE2 无线终端直连", x + 16, by + 150, pal.ink);
            ui.drawSwitch("st_ae2_wl", x + 310, by + 146, cfg.allowAe2InWhitelistMode, new Runnable() {
                @Override public void run() { st.setAllowAe2InWhitelistMode(!cfg.allowAe2InWhitelistMode); lastSnapshotMs = 0L; }
            });

            ui.drawIconTextButton(x + 16, by + 196, 174, 34, RtsIcons.Icon.CHECK, "准星方块切换白名单", "primary", mx, my, new Runnable() {
                @Override public void run() { lastSnapshotMs = 0L; showToast(st.toggleLookedBlockWhitelist().message); }
            }, null);
            ui.drawIconTextButton(x + 202, by + 196, 174, 34, RtsIcons.Icon.CLOSE, "准星方块切换黑名单", "danger", mx, my, new Runnable() {
                @Override public void run() { lastSnapshotMs = 0L; showToast(st.toggleLookedBlockBlacklist().message); }
            }, null);
        } else if ("stations".equals(storageSubTab)) {
            final String[] stKeys = { "ALL", "GT_SINGLEBLOCK", "GT_MULTIBLOCK", "STORAGE" };
            String[] stLbls = { "全部站点", "格雷单机", "多方块", "存储/AE2" };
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
            for (int i = sScroll; i < stations.size() && ry + 38 <= listTop + listH; i++) {
                final CraftingUiApi.StationSnapshot s = stations.get(i);
                boolean isVirtualAe2 = com.gtnhrts.world.WorldStation.AE2_WIRELESS_POS.equals(s.pos) || s.pos.y < -500;
                ui.drawRow(x, ry, rowW, 38, false, false);
                fBold.draw(fBold.trim(s.displayName + (isVirtualAe2 ? " (无线直连)" : (" (" + Math.round(s.distanceBlocks) + "m)")), Math.max(80, rowW - 210)), x + 14, ry + 5, pal.ink);
                String stTypeLbl = formatStationType(s.type);
                fSub.draw(fSub.trim((isVirtualAe2 ? "虚拟无线网络 · 类型 " : ("坐标 " + s.pos + " · 类型 ")) + stTypeLbl, Math.max(80, rowW - 196)), x + 14, ry + 21, pal.muted);
                if (isVirtualAe2) {
                    ui.drawChip(this.fontRendererObj, x + rowW - 86, ry + 8, "无线直连", "ok");
                } else {
                    ui.drawIconTextButton(x + rowW - 170, ry + 5, 76, 28, RtsIcons.Icon.WORLD, "寻路", "ghost", mx, my, new Runnable() {
                        @Override public void run() { showToast(RtsUiApi.crafting().walkToStation(s.pos).message); }
                    }, null);
                    ui.drawIconTextButton(x + rowW - 86, ry + 5, 76, 28, RtsIcons.Icon.BOLT, "清机", "ghost", mx, my, new Runnable() {
                        @Override public void run() { showToast(RtsUiApi.crafting().cleanupMachine(s.pos).message); }
                    }, null);
                }
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, sScroll, vis, stations.size());
            if (stations.isEmpty()) {
                ui.drawCard(x, listTop, w, 68, false);
                fReg.draw("暂无匹配站点。请点击右上角「重扫站点」扫描周边机器与箱子。", x + 16, listTop + 24, pal.muted);
            }
        } else if ("lists".equals(storageSubTab)) {
            ui.drawCard(x, by, w, 102, true);
            final String[] regKeys = { "whitelist", "blacklist", "passive" };
            String[] regLabels = { "白名单大区", "黑名单屏蔽区", "被动产线保护区" };
            int regIdx = "blacklist".equals(regKind) ? 1 : ("passive".equals(regKind) ? 2 : 0);
            int dropW = w < 580 ? 128 : 148;
            int draw3dW = w < 580 ? 148 : 176;
            int lblW = Math.max(96, w - 28 - dropW - 8 - draw3dW - 8);
            ui.drawDropdown("storage_reg_kind", x + 14, by + 11, dropW, 32, regLabels[regIdx], regLabels, regIdx, mx, my, new IntConsumer() {
                @Override public void accept(int idx) { regKind = regKeys[idx]; }
            });
            ui.drawTextInput(this.fontRendererObj, inRegLabel, x + 14 + dropW + 8, by + 11, lblW, 32);
            ui.drawIconTextButton(x + w - 14 - draw3dW, by + 11, draw3dW, 32, RtsIcons.Icon.CUBE_3D,
                    w < 580 ? "3D 划定区域" : "+ 在 3D 中划定区域", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    RegionDrawDraft.TargetKind tk = "blacklist".equals(regKind)
                            ? RegionDrawDraft.TargetKind.STORAGE_BLACKLIST
                            : ("passive".equals(regKind)
                            ? RegionDrawDraft.TargetKind.PASSIVE_PROTECTION
                            : RegionDrawDraft.TargetKind.STORAGE_WHITELIST);
                    String lbl = inRegLabel.value.trim();
                    if (lbl.isEmpty()) {
                        lbl = "blacklist".equals(regKind) ? "黑名单屏蔽区"
                                : ("passive".equals(regKind) ? "被动产线保护区" : "白名单大区");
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
            ui.drawIconTextButton(x + w - 14 - coordSaveW, by + 55, coordSaveW, 32, RtsIcons.Icon.CHECK, "按坐标保存", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 c1 = LiquidCommanderPages.parsePos(inRegC1.value, null);
                    BlockPos3 c2 = LiquidCommanderPages.parsePos(inRegC2.value, null);
                    if (c1 == null || c2 == null) {
                        showToast("请填满两个合法坐标 (x,y,z)，或点击上方「+ 在 3D 中划定区域」手动框选");
                        return;
                    }
                    String lbl = inRegLabel.value.trim().isEmpty()
                            ? ("blacklist".equals(regKind) ? "黑名单坐标区" : ("passive".equals(regKind) ? "被动保护坐标区" : "白名单坐标区"))
                            : inRegLabel.value.trim();
                    if ("whitelist".equals(regKind)) st.addWhitelistRegion(lbl, c1, c2);
                    else if ("blacklist".equals(regKind)) st.addBlacklistRegion(lbl, c1, c2);
                    else st.addPassiveRegion(lbl, c1, c2);
                    inRegLabel.value = "";
                    inRegC1.value = "";
                    inRegC2.value = "";
                    lastSnapshotMs = 0L;
                    showToast("已按指定坐标保存区域：" + lbl);
                }
            }, null);

            // Compact 3-column summary + clear pills (reads 120ms cached snapshots)
            List<PassiveBlacklistStore.Region> pRegs = cachedPassiveRegions;
            int sumY = by + 112;
            int sGap = 8;
            int sColW = Math.max(120, (w - sGap * 2) / 3);
            drawCompactListSummaryCard(ui, x, sumY, sColW,
                    "白名单 " + cfg.whitelistBlocks.size() + "格 / " + cfg.whitelistRegions.size() + "区",
                    pal.trmOk(), mx, my, new Runnable() {
                        @Override public void run() { st.clearWhitelist(); lastSnapshotMs = 0L; showToast("已清空白名单"); }
                    });
            drawCompactListSummaryCard(ui, x + sColW + sGap, sumY, sColW,
                    "黑名单 " + cfg.blacklistBlocks.size() + "格 / " + cfg.blacklistRegions.size() + "区",
                    pal.trmDanger(), mx, my, new Runnable() {
                        @Override public void run() { st.clearBlacklist(); lastSnapshotMs = 0L; showToast("已清空黑名单"); }
                    });
            drawCompactListSummaryCard(ui, x + (sColW + sGap) * 2, sumY, w - (sColW + sGap) * 2,
                    "被动保护 " + cachedPassiveBlockCount + "格 / " + pRegs.size() + "区",
                    pal.trmWarn(), mx, my, new Runnable() {
                        @Override public void run() { st.clearPassiveRegions(); lastSnapshotMs = 0L; showToast("已清空被动保护区"); }
                    });

            // Unified scrollable list of all saved 3D cuboid regions (synced live with 3D Tool.REGION!)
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

                String badge = "blacklist".equals(kindKey) ? "黑名单" : ("passive".equals(kindKey) ? "被动保护" : "白名单");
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
                        showToast(removed ? ("已删除 3D 区域：" + reg.label) : "未能删除该区域");
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listTop + 2, listH - 4, rScroll, vis, allRegions.size());
            if (allRegions.isEmpty()) {
                List<String> eLines = fReg.wrap("暂无已保存的 3D 长方体区域。点击上方「+ 在 3D 中划定区域」进入 3D 空间选点+滚轮调高划定，或在 3D 建造台「3D 区域与产线划区」直接框选。",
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
                fBold.draw("诊断坐标：" + target, x + 18, by + 18, pal.ink);
                RtsTrueTypeFont.bold(15f).draw(readable ? "✓ 允许自动化读取与提取" : "✕ 禁止自动化读取", x + 18, by + 48, readable ? pal.trmOk() : pal.trmDanger());
                fSub.draw("白名单命中：" + (wl ? "是" : "否") + "  ·  黑名单命中：" + (bl ? "是" : "否"), x + 18, by + 82, pal.muted);
            } else {
                fReg.draw("请进入世界后查看权限诊断。", x + 18, by + 50, pal.muted);
            }
        }
    }

    private void drawCompactListSummaryCard(LiquidWidgets ui, int x, int y, int w, String label, int col, int mx, int my, Runnable onClear) {
        ui.drawRow(x, y, w, 36, false, false);
        RtsTrueTypeFont f = RtsTrueTypeFont.bold(11.5f);
        int btnW = 48;
        f.draw(f.trim(label, Math.max(48, w - btnW - 22)), x + 10, y + (36 - f.height()) * 0.5, col);
        ui.drawIconTextButton(x + w - btnW - 6, y + 5, btnW, 26, null, "清空", "danger", mx, my, onClear, null);
    }

    private static final java.util.Map<String, String> RESOURCE_NAME_CACHE = new java.util.HashMap<>();

    private static String resolveResourceDisplayName(ResourceLocation rl) {
        if (rl == null) return "?";
        String id = rl.toString();
        String cached = RESOURCE_NAME_CACHE.get(id);
        if (cached != null) return cached;
        String resolved = id;
        try {
            Object itemObj = Item.itemRegistry.getObject(id);
            if (itemObj instanceof Item) {
                String dn = new ItemStack((Item) itemObj, 1, 0).getDisplayName();
                if (dn != null && !dn.trim().isEmpty()) resolved = dn.trim();
            } else {
                Object blkObj = Block.blockRegistry.getObject(id);
                if (blkObj instanceof Block) {
                    Item bi = Item.getItemFromBlock((Block) blkObj);
                    String dn = bi != null ? new ItemStack(bi, 1, 0).getDisplayName() : ((Block) blkObj).getLocalizedName();
                    if (dn != null && !dn.trim().isEmpty()) resolved = dn.trim();
                }
            }
        } catch (Throwable ignored) {}
        RESOURCE_NAME_CACHE.put(id, resolved);
        return resolved;
    }

    /** Pure-Java headless-safe enum display formatters (never loads outer GuiContainer). */
    public static final class Labels {
        private Labels() {}

        public static String formatStorageFilterMode(StorageAccessConfig.StorageFilterMode mode) {
            if (mode == null) return "黑名单";
            switch (mode) {
                case BLACKLIST: return "黑名单";
                case WHITELIST: return "白名单";
                case HYBRID: return "混合模式";
                default: return mode.name();
            }
        }

        public static String formatStationType(StationType type) {
            if (type == null) return "未知站点";
            switch (type) {
                case CRAFTING_STATION: return "工作台";
                case VANILLA_FURNACE: return "熔炉";
                case GT_SINGLEBLOCK: return "格雷单机";
                case GT_MULTIBLOCK: return "格雷多方块";
                case TIC_STENCIL_TABLE: return "匠魂模板台";
                case TIC_PART_BUILDER: return "匠魂部件台";
                case TIC_TOOL_STATION: return "工具装配台";
                case TIC_TOOL_FORGE: return "工具锻造台";
                case TIC_SMELTERY: return "匠魂冶炼炉";
                case TIC_CASTING_TABLE: return "铸造台";
                case TIC_CASTING_BASIN: return "铸造盆";
                case CAULDRON: return "炼药锅";
                case WATER_SOURCE: return "无限水源";
                case RAILCRAFT_COKE_OVEN: return "铁路焦炉";
                case STORAGE: return "存储容器";
                case FLUID_TRASH: return "流体垃圾桶";
                case PRODUCTION_LINE: return "虚拟产线";
                default: return type.name();
            }
        }

        public static String formatAiRoleLabel(AiChatLog.Role role) {
            if (role == null) return "AI 指挥官";
            switch (role) {
                case USER: return "玩家指令";
                case ASSISTANT: return "AI 指挥官";
                case TOOL_CALL: return "AI · 工具调用";
                case SYSTEM: return "系统消息";
                case ERROR: return "错误提示";
                default: return role.name();
            }
        }
    }

    /** Pure-Java headless-safe Recipe Tree flattening, branch collapse, and missing-only branch filter. */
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

    /** Pure-Java headless-safe cross-console route matcher for Global Search (never loads outer GuiContainer). */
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
                    return "首页 主页 总览 仪表盘 dashboard overview".contains(q);
                case "AI":
                    return "llm http agent 工具 模型 对话".contains(q);
                case "CRAFTING":
                    return "合成 队列 配方 配方树 库存 钉选 craft queue tree stock".contains(q);
                case "BLUEPRINTS":
                    return "蓝图 流程图 planner blueprint schematic".contains(q);
                case "STORAGE":
                    return "仓储 站点 箱子 白名单 黑名单 ae2 storage station chest".contains(q);
                case "LINES":
                    return "产线 黑箱 被动 单机代理 line".contains(q);
                case "SPECIAL":
                    return "农业 作物 农田 养蜂 蜜蜂 神秘 tc4 crops bee thaum".contains(q);
                case "ORESIM":
                    return "矿脉 挖矿 油田 种子 反推 透视 esp ore vein oil seed".contains(q);
                case "TINKERS":
                    return "匠魂 工具 冶炼 部件 tic tinker".contains(q);
                case "WORLD":
                    return "世界 投影 拆除 寻路 扳手 baritone world projection demolish".contains(q);
                default:
                    return false;
            }
        }
    }

    public static String formatStorageFilterMode(StorageAccessConfig.StorageFilterMode mode) {
        return Labels.formatStorageFilterMode(mode);
    }

    public static String formatStationType(com.gtnhrts.world.StationType type) {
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

    // ======================== Input Routing (Converted cleanly to Hi-DPI CSS pixels!) ========================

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
            MuoniumIslandBridge.publishNotice("当前主题", next.shortName, "info");
            showToast("已切换主题：" + next.name);
            return;
        }
        int stopKeyCode = com.gtnhrts.client.RtsKeyHandler.KEY_STOP_ALL.getKeyCode();
        if (stopKeyCode != 0 && keyCode == stopKeyCode && !isCtrlKeyDown()) {
            if (isShiftKeyDown()) {
                RtsUiApi.get().stopAll(true);
                MuoniumIslandBridge.publishNotice("一键急停", "全部自动化与建造已强制停止", "err");
                showToast("已触发一键急停 [" + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "]");
            } else {
                String msg = com.gtnhrts.execution.TaskManager.get().togglePauseOrStopFromHotkey();
                if (msg != null && !msg.isEmpty()) showToast(msg);
            }
            lastSnapshotMs = 0L;
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }
}
