package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.BeesUiApi;
import com.gtnhrts.api.ui.BloodMagicUiApi;
import com.gtnhrts.api.ui.CropsUiApi;
import com.gtnhrts.api.ui.DemolitionUiApi;
import com.gtnhrts.api.ui.MagicTaskTarget;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.Tc4UiApi;
import com.gtnhrts.api.ui.TinkersUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.WorldNavUiApi;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.compat.bloodmagic.BloodMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.features.bloodmagic.BloodMagicAutoController;
import com.gtnhrts.features.crops.CropBreeding;
import com.gtnhrts.features.crops.CropPageState;
import com.gtnhrts.features.crops.CropSeedBank;
import com.gtnhrts.features.crops.CropsFarmZone;
import com.gtnhrts.features.crops.CropsFarmZoneStore;
import com.gtnhrts.features.crops.CropsNhAutoController;
import com.gtnhrts.features.crops.CropsNhPlanner;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.MiningConfig;
import com.gtnhrts.features.mining.ExplorationPreferences;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PlacementRule;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCracker;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath;
import com.gtnhrts.features.mining.seedcracker.SeedObservations;
import com.gtnhrts.features.mining.seedcracker.TerrainProfile;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/**
 * {@link LiquidCommanderScreen} 路由 6-10 的高 DPI CSS 像素 TRM-UI 页面渲染器：
 * <ul>
 *   <li>路由 6：自动化产线管理</li>
 *   <li>路由 7：专项自动化（可扩展全图鉴 CropsNH 作物 / 林业+GTNH 养蜂 / 神秘时代 TC4）</li>
 *   <li>路由 8：矿脉模拟 OreSim、油田勘探与完整种子反推器 SeedCracker（1.7.10 结构 + GTNH 矿脉 + GenLayer 64 位升维）</li>
 *   <li>路由 9：匠魂工坊（可扩展全工具图鉴 + 兼容 IguanaTweaks 部件过滤的材质选择）</li>
 *   <li>路由 10：世界寻路导航、全息投影与安全 1x1 拆除</li>
 * </ul>
 */
final class LiquidCommanderPages {
    private final Runnable backToTools;

    LiquidCommanderPages(Runnable backToTools) { this.backToTools = backToTools; }


    String activeGlobalFilter = "";

    // 路由 7：专项自动化（CropsNH 作物 + 养蜂 + 神秘时代 TC4）
    String specialTab = "crops";
    private CropPageState cropSelection;
    private boolean revealCrop;
    private boolean revealZone;
    private boolean changedStats;
    String selectedCropDisplay = "";
    String cropCategoryFilter = "ALL";
    String cropTierFilter = "ALL"; // ALL | 1-4 | 5-8 | 9-13
    private int cropPanel;
    private List<String> seedRows = Collections.emptyList();
    private long lastBankMs;
    private String fieldWorld = "";

    int beeRadius = 32;
    String beeModFilter = "ALL";
    String selectedBeeCanonical = "";
    String selectedBeeDisplay = "";
    String selectedBeeParents = "";
    String selectedBeeMod = "";

    // 节流刷新的实时图鉴与过滤缓存（消除每帧反射、全表扫描与重复排序开销！）
    private long lastCropsCacheMs = 0L;
    private long lastCropsCatalogMs = 0L;
    private CropsUiApi.CropsStatusSnapshot cachedCropStatus;
    private List<CropsFarmZone> cachedCropZones = Collections.emptyList();
    private List<CropsUiApi.CropCatalogEntry> cachedAllCrops = Collections.emptyList();
    private List<CropsUiApi.CropCatalogEntry> cachedCropCatSrc;
    private final Map<String, String> cropNames = new HashMap<>();
    private String cachedCropCatLang = "";
    private List<String> cachedCropCatKeys = Collections.singletonList("ALL");
    private String[] cachedCropCatLabels = new String[] { RtsI18n.zhEn("全部分类 (0)", "All Categories (0)") };
    private int cachedCropMaxTier = 13;
    private List<CropsUiApi.CropCatalogEntry> cachedCropFilterSrc;
    private String cachedCropFilterKey = "";
    private List<CropsUiApi.CropCatalogEntry> cachedFilteredCrops = Collections.emptyList();
    private String cachedPreviewKey = "";
    private long lastPreviewPollMs = 0L;
    private CropsNhAutoController.MutationPlanSummary cachedPreviewPlan;

    private long lastBeesCacheMs = 0L;
    private long lastBeesCatalogMs = 0L;
    private long lastApiaryScanMs = 0L;
    private BeesUiApi.BeesStatusSnapshot cachedBeeStatus;
    private List<BeesUiApi.BeeSpeciesEntry> cachedAllBees = Collections.emptyList();
    private List<BeesUiApi.BeeSpeciesEntry> cachedBeeModSrc;
    private String cachedBeeModLang = "";
    private List<String> cachedBeeModKeys = Collections.singletonList("ALL");
    private String[] cachedBeeModLabels = new String[] { RtsI18n.zhEn("全部来源 (0)", "All Mods (0)") };
    private List<BeesUiApi.BeeSpeciesEntry> cachedBeeFilterSrc;
    private String cachedBeeFilterKey = "";
    private List<BeesUiApi.BeeSpeciesEntry> cachedFilteredBees = Collections.emptyList();
    private int cachedNearbyApiaries = 0;
    private int cachedApiaryRadius = -1;
    private long lastTc4CacheMs = 0L;
    private Tc4UiApi.Tc4StatusSnapshot cachedTc4Status;
    String tc4SubTab = "crucible";
    private final AspectMaterialsPage aspectPage = new AspectMaterialsPage();
    private final BotaniaPage botaniaPage = new BotaniaPage();
    boolean tc4CrucibleDupOnly = true;
    String tc4SelectedCrucibleId = "";
    int tc4CrucibleCount = 16;
    BlockPos3 tc4SelectedCruciblePos;
    private long lastTc4CrucibleCatalogMs = 0L;
    private List<ThaumcraftMagicBridge.CrucibleRecipeInfo> cachedCrucibleRecipes = Collections.emptyList();
    private List<ThaumcraftMagicBridge.CrucibleSnapshot> cachedCrucibles = Collections.emptyList();
    private String cachedCrucibleFeedKey = "";
    private long lastCrucibleFeedPreviewMs = 0L;
    private String cachedCrucibleFeedText = "";

    String tc4SelectedInfusionId = "";
    int tc4InfusionCount = 1;
    BlockPos3 tc4SelectedMatrixPos;
    private long lastTc4InfusionCatalogMs = 0L;
    private List<ThaumcraftMagicBridge.InfusionRecipeInfo> cachedInfusionRecipes = Collections.emptyList();
    private List<ThaumcraftMagicBridge.MatrixSnapshot> cachedMatrices = Collections.emptyList();
    private String cachedInfusionFeedKey = "";
    private long lastInfusionFeedPreviewMs = 0L;
    private String cachedInfusionFeedText = "";

    private long lastBmCacheMs = 0L;
    private long lastBmCatalogMs = 0L;
    private BloodMagicUiApi.StatusSnapshot cachedBmStatus;
    private List<BloodMagicBridge.AltarRecipeInfo> cachedBmRecipes = Collections.emptyList();
    private List<BloodMagicBridge.AltarSnapshot> cachedBmAltars = Collections.emptyList();
    String bmSelectedRecipeId = "";
    int bmTargetCount = 1;
    BlockPos3 bmSelectedAltarPos;
    boolean bmAllowSelfSacrifice = false; // 必须由玩家显式开启，默认关闭！
    float bmMinSafeHealth = BloodMagicAutoController.DEFAULT_SAFE_HEALTH_FLOOR;
    boolean bmWaitForFullHealth = true;

    // 路由 8：世界探索
    private ExplorationPreferences savedSearch = MiningConfig.exploration();
    String oreTab = savedSearch.tab();
    private final ExplorationPage exploration = new ExplorationPage();
    int oreRadiusChunks = savedSearch.chunks();
    // 默认选中 GTNH 2.9.0 地表最易遇到的原生村庄结构（替代被 RWWG/模组接管的原版沙漠神殿）
    SeedObservations.StructureType crackerStructType = SeedObservations.StructureType.GTNH_VILLAGE;
    String crackerObsTab = "structures"; // 观测记录子页签：structures | veins | biomes | springs
    private long lastOreStatusMs = 0L;
    private long oreSeedRevision = -1;
    private GtnhSeedCracker oreScope;
    private OreSimUiApi.OreSimStatusSnapshot cachedOreSimStatus;
    private long lastSeedCrackerMs = 0L;
    private OreSimUiApi.SeedCrackerSnapshot cachedSeedCrackerSnap;
    private String cachedVeinsKey = "";
    private long lastVeinsQueryMs = 0L;
    private List<GtnhOreSimulator.VeinSearchResult> cachedOreVeins = Collections.emptyList();
    private String cachedOilsKey = "";
    private long lastOilsQueryMs = 0L;
    private List<GtnhOreSimulator.PredictedOilField> cachedOreOils = Collections.emptyList();

    // 路由 9：匠魂工坊（可扩展全工具图鉴与按部件槽位兼容过滤的材质列表）
    String ticToolCategory = "ALL";
    String ticSelectedToolId = "";
    int ticActiveSlot = 0;
    String ticMatSort = "recommended"; // 材质排序模式：recommended | harvest | durability | speed | attack | handle
    final Map<String, int[]> ticMatsByTool = new HashMap<>();
    int ticCount = 1;
    private final TinkersWorkshopOrder ticOrder = new TinkersWorkshopOrder();
    private long lastTicCatalogMs = 0L;
    private List<TinkersRecipeBridge.ToolSpec> cachedTicTools = Collections.emptyList();
    private List<TinkersRecipeBridge.MaterialSpec> cachedTicMats = Collections.emptyList();
    private String cachedTicValidatedToolKey = "";
    private String cachedTicToolsFilterKey = "";
    private List<TinkersRecipeBridge.ToolSpec> cachedTicFilteredTools = Collections.emptyList();
    private String cachedTicCompatKey = "";
    private List<TinkersRecipeBridge.MaterialSpec> cachedTicCompatMats = Collections.emptyList();
    private String cachedTicMatFilterKey = "";
    private List<TinkersRecipeBridge.MaterialSpec> cachedTicFilteredMats = Collections.emptyList();
    private String cachedTicPreviewKey = "";
    private long lastTicSlotResolveMs = 0L;
    private ItemStack cachedTicPreviewStack;
    private final TinkersRecipeBridge.MaterialSpec[] cachedTicSlotChosenMats = new TinkersRecipeBridge.MaterialSpec[4];
    private final String[] cachedTicSlotLabels = new String[] { "", "", "", "" };
    private final String[] cachedTicSlotPartKeys = new String[] { "", "", "", "" };
    private TinkersRecipeBridge.MaterialSpec cachedTicHeadMat;
    private TinkersRecipeBridge.MaterialSpec cachedTicHandleMat;

    // 路由 10：投影建造、拆除与扳手连接
    String worldSubTab = "proj";
    ForgeDirection wrenchSide = ForgeDirection.NORTH;
    private long lastWorldSnapMs = 0L;
    private ProjectionUiApi.ProjectionStatusSnapshot cachedWorldProjStatus;
    private DemolitionUiApi.DemolitionStatusSnapshot cachedWorldDemoStatus;
    private List<DemolitionUiApi.DemolitionEntrySnapshot> cachedTargets = List.of();
    private List<ProjectionUiApi.ProjectionEntrySnapshot> cachedWorldProjList = Collections.emptyList();

    // 已注册的文本输入框实例
    LiquidWidgets.TextInput inCropTarget;
    LiquidWidgets.TextInput inZoneName;
    LiquidWidgets.TextInput inBeeSearch;
    LiquidWidgets.TextInput inBeeCustom;
    LiquidWidgets.TextInput inOreSeed;
    LiquidWidgets.TextInput inOreQuery, inOilQuery, inWalkCoords;
    private final SurfaceOilPage surfaceOilPage = new SurfaceOilPage();

    void saveExploration() {
        if (inOreQuery != null && inOilQuery != null) {
            var current = exploration.snapshot(oreTab, inOreQuery.value, inOilQuery.value, oreRadiusChunks);
            if (!current.equals(savedSearch)) {
                MiningConfig.saveExploration(current);
                savedSearch = current;
            }
        }
    }
    LiquidWidgets.TextInput inStructCx;
    LiquidWidgets.TextInput inStructCz;
    LiquidWidgets.TextInput inTicToolSearch;
    LiquidWidgets.TextInput inTicMatSearch;
    LiquidWidgets.TextInput inDemoA;
    LiquidWidgets.TextInput inDemoB;
    LiquidWidgets.TextInput inTc4CrucibleSearch;
    LiquidWidgets.TextInput inTc4InfusionSearch;
    LiquidWidgets.TextInput inBmSearch;
    private String lastLangCode = "";

    void registerInputs(LiquidWidgets ui) {
        inCropTarget = ui.registerInput("crop_target", "", "", 48);
        inZoneName = ui.registerInput("zone_name", "", "", 32);
        inBeeSearch = ui.registerInput("bee_search", "", "", 48);
        inBeeCustom = ui.registerInput("bee_custom", "", "", 48);
        inTc4CrucibleSearch = ui.registerInput("tc4_crucible_search", "", "", 48);
        inTc4InfusionSearch = ui.registerInput("tc4_infusion_search", "", "", 48);
        inBmSearch = ui.registerInput("bm_recipe_search", "", "", 48);
        aspectPage.register(ui);
        botaniaPage.register(ui);
        inOreSeed = ui.registerInput("ore_seed", "", "", 40);
        inOreSeed.imeEnabled = false;
        exploration.register(ui, savedSearch);
        inOreQuery = ui.registerInput("ore_query", savedSearch.veins(), "", 32);
        inOilQuery = ui.registerInput("oil_query", savedSearch.oil(), "", 32);
        inWalkCoords = ui.registerInput("walk_pos", "", "", 32);
        inWalkCoords.imeEnabled = false;
        inStructCx = ui.registerInput("struct_cx", "", "cX", 12);
        inStructCx.imeEnabled = false;
        inStructCz = ui.registerInput("struct_cz", "", "cZ", 12);
        inStructCz.imeEnabled = false;
        inTicToolSearch = ui.registerInput("tic_tool_search", "", "", 32);
        inTicMatSearch = ui.registerInput("tic_mat_search", "", "", 32);
        inDemoA = ui.registerInput("demo_a", "", "", 24);
        inDemoA.imeEnabled = false;
        inDemoB = ui.registerInput("demo_b", "", "", 24);
        inDemoB.imeEnabled = false;
        lastLangCode = "";
        syncLanguageState();
    }

    private void syncLanguageState() {
        String lang = RtsI18n.activeLanguageCode();
        if (lang.equals(lastLangCode)) return;
        lastLangCode = lang;
        if (inCropTarget != null) inCropTarget.placeholder = RtsI18n.zhEn("搜索作物或亲本", "Search crops or parents");
        if (inZoneName != null) inZoneName.placeholder = RtsI18n.zhEn("农田名称（可选）", "Farm name (optional)");
        if (inBeeSearch != null) inBeeSearch.placeholder = RtsI18n.zhEn("搜索蜂种或亲本", "Search bees or parents");
        if (inBeeCustom != null) inBeeCustom.placeholder = RtsI18n.zhEn("蜂种名称或 ID", "Species or ID");
        if (inTc4CrucibleSearch != null) inTc4CrucibleSearch.placeholder = RtsI18n.zhEn("搜索坩埚炼金/倍矿配方", "Search crucible / ore dup");
        if (inTc4InfusionSearch != null) inTc4InfusionSearch.placeholder = RtsI18n.zhEn("搜索注魔配方", "Search infusion recipes");
        if (inBmSearch != null) inBmSearch.placeholder = RtsI18n.zhEn("搜索血祭坛配方", "Search blood altar recipes");
        if (inOreSeed != null) inOreSeed.placeholder = RtsI18n.zhEn("完整种子或 S48=数值…", "World seed or S48=value…");
        if (inOreQuery != null) inOreQuery.placeholder = RtsI18n.zhEn("搜索矿脉", "Search veins");
        if (inOilQuery != null) inOilQuery.placeholder = RtsI18n.zhEn("搜索油田", "Search oilfields");
        if (inWalkCoords != null) inWalkCoords.placeholder = RtsI18n.zhEn("目标坐标 x, y, z", "Destination x, y, z");
        if (inTicToolSearch != null) inTicToolSearch.placeholder = RtsI18n.zhEn("搜索工具", "Search tools");
        if (inTicMatSearch != null) inTicMatSearch.placeholder = RtsI18n.zhEn("搜索材质或特性", "Material or trait");
        if (inDemoA != null) inDemoA.placeholder = RtsI18n.zhEn("角点 A x,y,z (空=脚下)", "Corner A x,y,z (empty=feet)");
        if (inDemoB != null) inDemoB.placeholder = RtsI18n.zhEn("角点 B x,y,z（默认 A + 3,2,3）", "Corner B x,y,z (default A + 3,2,3)");

        // 立即使所有依赖当前语言环境的图鉴标签与过滤缓存键失效
        cachedCropCatSrc = null;
        cachedCropCatLang = "";
        cachedBeeModSrc = null;
        cachedBeeModLang = "";
        cachedCropFilterKey = "";
        cachedPreviewKey = "";
        cachedBeeFilterKey = "";
        cachedVeinsKey = "";
        cachedOilsKey = "";
        cachedTicValidatedToolKey = "";
        cachedTicToolsFilterKey = "";
        cachedTicCompatKey = "";
        cachedTicMatFilterKey = "";
        cachedTicPreviewKey = "";
        lastCropsCatalogMs = 0L;
        lastBeesCatalogMs = 0L;
        lastTicCatalogMs = 0L;
        cachedTicTools = Collections.emptyList();
    }

    void drawHeading(LiquidWidgets ui, String title, int x, int y, int width, int mx, int my) {
        int back = width >= 162 ? 76 : 28;
        ui.drawIconTextButton(x,y,back,28,RtsIcons.Icon.CHEVRON_LEFT,
                back > 28 ? RtsI18n.zhEn("工具","Tools") : "", "text",mx,my,backToTools,null);
        if (width < 82) return;
        RtsTrueTypeFont font = RtsTrueTypeFont.bold(15f);
        font.draw(font.trim("/  " + title, width - back - 4), x + back + 4, y + 14 - font.height() / 2, CommanderSkin.palette().ink);
        if (mx >= x && mx < x + width && my >= y && my < y + 28 && width < 230)
            ui.deferTooltip(RtsI18n.zhEn("工具 / ", "Tools / ") + title, mx, my);
    }

    // =========================================================================
    //  路由 7：专项自动化（可扩展全图鉴 CropsNH / 养蜂 / TC4）
    // =========================================================================

    CropPageState cropSelection() {
        CropsFarmZoneStore store = CropsFarmZoneStore.get();
        String world = store.worldId();
        if (cropSelection == null || !world.equals(fieldWorld)) {
            fieldWorld = world;
            cropSelection = CropPageState.load(store);
            selectedCropDisplay = "";
            revealCrop = revealZone = true;
            changedStats = false;
            lastCropsCacheMs = lastBankMs = 0;
            cachedPreviewKey = "";
            cachedPreviewPlan = null;
            if (inCropTarget != null) inCropTarget.value = "";
            if (inZoneName != null) inZoneName.value = "";
        }
        return cropSelection;
    }

    void flushCropStats() {
        if (changedStats) saveCropSelection();
    }

    private void saveCropSelection() {
        CropsFarmZoneStore store = CropsFarmZoneStore.get();
        if (cropSelection == null || fieldWorld.isEmpty() || !fieldWorld.equals(store.worldId())) return;
        cropSelection.save(store);
        changedStats = false;
    }

    private void selectCrop(String query, Consumer<String> toast) {
        String value = query.trim();
        if (value.isEmpty()) { toast.accept(RtsI18n.zhEn("请先点选作物或输入名称", "Select a crop or enter its name")); return; }
        if (cachedAllCrops.isEmpty()) { toast.accept(RtsI18n.zhEn("作物列表尚未加载", "Crops are still loading")); return; }
        for (CropsUiApi.CropCatalogEntry e : cachedAllCrops) {
            if (value.equalsIgnoreCase(e.displayName) || value.equalsIgnoreCase(e.id)
                    || value.equalsIgnoreCase(e.id.substring(e.id.lastIndexOf(':') + 1))) {
                cropSelection.target = e.id;
                selectedCropDisplay = e.displayName;
                saveCropSelection();
                toast.accept(RtsI18n.zhEn("已选定作物 ", "Selected ") + e.displayName);
                return;
            }
        }
        toast.accept(RtsI18n.zhEn("没有匹配的完整名称，请直接点击搜索结果", "No exact match. Select a crop from the list."));
    }

    void startSelectedFarm(Consumer<String> toast) {
        CropPageState selected = cropSelection();
        CropsNhAutoController breeder = CropsNhAutoController.get();
        if (breeder.isActive()) { toast.accept(RtsI18n.zhEn("请先停止当前育种任务", "Stop the current breeding task first")); return; }
        if (selected.target.isEmpty()) { toast.accept(RtsI18n.zhEn("请先点选目标作物", "Select a target crop first")); return; }
        List<CropsFarmZone> fields = selected.fields(CropsFarmZoneStore.get());
        if (fields.isEmpty()) {
            cropPanel = 0;
            toast.accept(RtsI18n.zhEn("请先框选或勾选可用农田", "Draw or select a farm first"));
            return;
        }
        saveCropSelection();
        boolean ok = breeder.startOrder(fields,selected);
        if (ok) cropPanel = 1;
        if (ok) MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已开始杂交", "Breeding started"), selected.target, "ok");
        lastCropsCacheMs = 0L;
        toast.accept(breeder.getStatusText());
    }

    void renderSpecial(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                       int scroll, final Consumer<String> toast, Runnable openFarmDraft, Runnable startBinding) {
        syncLanguageState();
        boolean compact = h < 414;
        if (!compact) drawHeading(ui, RtsI18n.zhEn("农业与魔法", "Farming & Magic"), x, y, w, mx, my);
        int ty = compact ? y : y + 36;
        final String[] spKeys = { "crops", "bees", "tc4", "blood", "botania" };
        String[] spLabels = {
                RtsI18n.zhEn("作物杂交", "Crops"),
                RtsI18n.zhEn("养蜂", "Bees"),
                RtsI18n.zhEn("神秘时代", "Thaumcraft 4"),
                RtsI18n.zhEn("血魔法", "Blood Magic"),
                RtsI18n.zhEn("植物魔法", "Botania")
        };
        int spIdx = Math.max(0, java.util.Arrays.asList(spKeys).indexOf(specialTab));
        if (compact) drawHeading(ui, "", x, ty, 28, mx, my);
        int inset = compact ? 32 : 0;
        ui.drawTabs("special_tabs", x + inset, ty, w - inset, 32, spLabels, spIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { specialTab = spKeys[idx]; }
        });

        int by = ty + 42;
        int bh = Math.max(200, h - (by - y));
        if ("crops".equals(specialTab)) {
            renderCropsTab(fr, ui, x, by, w, bh, mx, my, toast, openFarmDraft, startBinding);
        } else if ("bees".equals(specialTab)) {
            renderBeesTab(fr, ui, x, by, w, bh, mx, my, toast);
        } else if ("blood".equals(specialTab)) {
            renderBloodMagicTab(fr, ui, x, by, w, bh, mx, my, toast);
        } else if ("botania".equals(specialTab)) {
            botaniaPage.render(fr, ui, x, by, w, bh, mx, my, toast);
        } else {
            renderTc4Tab(fr, ui, x, by, w, bh, mx, my, toast);
        }
    }

    private void renderCropsTab(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                                final Consumer<String> toast, Runnable openFarmDraft, Runnable startBinding) {
        final CropsUiApi crops = RtsUiApi.crops();
        final CropsNhAutoController breeder = CropsNhAutoController.get();
        cropSelection();
        if (changedStats && !org.lwjgl.input.Mouse.isButtonDown(0)) saveCropSelection();
        long now = System.currentTimeMillis();
        if (cachedCropStatus == null || (now - lastCropsCacheMs) >= 400L) {
            lastCropsCacheMs = now;
            cachedCropStatus = crops.getStatus();
            cachedCropZones = crops.getAllZones();
        }
        long cropsCatalogTtl = cachedAllCrops.isEmpty() ? 300L : 10_000L;
        if (lastCropsCatalogMs == 0L || (now - lastCropsCatalogMs) >= cropsCatalogTtl) {
            lastCropsCatalogMs = now;
            List<CropsUiApi.CropCatalogEntry> fetched = crops.getAllRegisteredCrops();
            if (fetched != null) {
                cachedAllCrops = fetched;
            }
        }
        final CropsUiApi.CropsStatusSnapshot cs = cachedCropStatus;
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        List<CropsFarmZone> zones = cachedCropZones;
        if (cachedCropCatSrc != cachedAllCrops || revealCrop) {
            for (CropsUiApi.CropCatalogEntry entry : cachedAllCrops) {
                if (entry.id.equalsIgnoreCase(cropSelection.target)) {
                    selectedCropDisplay = entry.displayName;
                    break;
                }
            }
        }

        int leftW = (int) (w * 0.54);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // ---- 左侧卡片：可扩展全图鉴作物选择器 + 预览 + 三维属性滑块 + 操作按钮 ----
        ui.drawCard(x, y, leftW, h, false);
        if (cs.active || !cs.available) {
            String state = cs.active ? RtsI18n.zhEn("杂交中", "Breeding") : RtsI18n.zhEn("未安装 CropsNH", "CropsNH missing");
            int stateW = (int) Math.ceil(RtsTrueTypeFont.bold(11f).width(state)) + 16;
            ui.drawChip(fr, x + leftW - 14 - stateW, y + 9, state, cs.active ? "accent" : "warn");
        }

        // 输入文字只过滤列表，点击条目或按回车才更换目标。
        inCropTarget.onEnter = () -> selectCrop(inCropTarget.value, toast);
        inCropTarget.onChange = () -> ui.setScrollOffset("crops_catalog", 0);
        ui.drawTextInputWithIcon(inCropTarget, x + 14, y + 38, leftW - 66, 30, RtsIcons.Icon.SEARCH);
        ui.icon(x + leftW - 44, y + 38, 30, RtsIcons.Icon.CHECK, "ghost",
                RtsI18n.zhEn("设为目标 (Enter)", "Set target (Enter)"), mx, my, inCropTarget.onEnter);

        // 第 2 行：分类下拉框 + 阶级区间下拉框（当图鉴更新或界面语言切换时自动失效重建！）
        String activeLang = RtsI18n.activeLanguageCode();
        if (cachedCropCatSrc != cachedAllCrops || !activeLang.equals(cachedCropCatLang)) {
            cachedCropCatSrc = cachedAllCrops;
            cachedCropCatLang = activeLang;
            Set<String> catSet = new LinkedHashSet<>();
            int maxT = 13;
            cropNames.clear();
            for (CropsUiApi.CropCatalogEntry e : cachedAllCrops) {
                cropNames.put(CropsNhPlanner.normalizeId(e.id), e.displayName);
                if (e.category != null && !e.category.isEmpty()) catSet.add(e.category);
                if (e.tier > maxT) maxT = e.tier;
            }
            List<String> keys = new ArrayList<>(catSet.size() + 1);
            keys.add("ALL");
            keys.addAll(catSet);
            String[] lbls = new String[keys.size()];
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                lbls[i] = "ALL".equals(k)
                        ? RtsI18n.zhEn("全部分类", "All categories")
                        : k;
            }
            cachedCropCatKeys = keys;
            cachedCropCatLabels = lbls;
            cachedCropMaxTier = maxT;
        }
        final List<String> catKeys = cachedCropCatKeys;
        String[] catLabels = cachedCropCatLabels;
        int catIdx = 0;
        for (int i = 0; i < catKeys.size(); i++) {
            if (catKeys.get(i).equals(cropCategoryFilter)) {
                catIdx = i;
                break;
            }
        }
        if (catIdx == 0 && !"ALL".equals(cropCategoryFilter)) {
            cropCategoryFilter = "ALL";
        }
        int dropW = (leftW - 36) / 2;
        ui.drawDropdown("crops_cat_drop", x + 14, y + 74, dropW, 28, catLabels[catIdx], catLabels, catIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { cropCategoryFilter = catKeys.get(idx); ui.setScrollOffset("crops_catalog", 0); }
        });

        int maxTier = cachedCropMaxTier;
        final String[] tierKeys = { "ALL", "1-4", "5-8", "9+" };
        String[] tierLabels = {
                RtsI18n.zhEn("全部等级", "All tiers"),
                RtsI18n.zhEn("基础 (T1–T4)", "Basic (T1–T4)"),
                RtsI18n.zhEn("进阶 (T5–T8)", "Mid (T5–T8)"),
                RtsI18n.zhEn("高阶/矿产 (T9–T" + maxTier + ")", "High / Ore (T9–T" + maxTier + ")")
        };
        int tierIdx = "1-4".equals(cropTierFilter) ? 1 : ("5-8".equals(cropTierFilter) ? 2 : (("9+".equals(cropTierFilter) || "9-13".equals(cropTierFilter)) ? 3 : 0));
        ui.drawDropdown("crops_tier_drop", x + 22 + dropW, y + 74, leftW - 36 - dropW, 28, tierLabels[tierIdx], tierLabels, tierIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { cropTierFilter = tierKeys[idx]; ui.setScrollOffset("crops_catalog", 0); }
        });

        // 基于全部已注册作物的缓存过滤结果
        String query = inCropTarget.value.trim().toLowerCase(Locale.ROOT);
        String filterKey = activeLang + "|" + cropCategoryFilter + "|" + cropTierFilter + "|" + query;
        if (cachedCropFilterSrc != cachedAllCrops || !filterKey.equals(cachedCropFilterKey)) {
            cachedCropFilterSrc = cachedAllCrops;
            cachedCropFilterKey = filterKey;
            List<CropsUiApi.CropCatalogEntry> built = new ArrayList<>();
            for (CropsUiApi.CropCatalogEntry c : cachedAllCrops) {
                if (!"ALL".equals(cropCategoryFilter) && !cropCategoryFilter.equals(c.category)) continue;
                if ("1-4".equals(cropTierFilter) && c.tier > 4) continue;
                if ("5-8".equals(cropTierFilter) && (c.tier < 5 || c.tier > 8)) continue;
                if (("9+".equals(cropTierFilter) || "9-13".equals(cropTierFilter)) && c.tier < 9) continue;
                if (!query.isEmpty()) {
                    boolean hit = c.displayName.toLowerCase(Locale.ROOT).contains(query)
                            || c.id.toLowerCase(Locale.ROOT).contains(query)
                            || c.parentsSummary.toLowerCase(Locale.ROOT).contains(query)
                            || c.subSoilHint.toLowerCase(Locale.ROOT).contains(query);
                    if (!hit) continue;
                }
                built.add(c);
            }
            cachedFilteredCrops = built;
        }
        List<CropsUiApi.CropCatalogEntry> filtered = cachedFilteredCrops;
        fBold.draw(RtsI18n.zhEn("作物", "Crops") + " (" + filtered.size() + ")", x + 14, y + 12, pal.ink);

        // 固定高度且支持局部滚轮的作物图鉴滚动列表
        CropPageState.Mode mode = cropSelection.selectedMode();
        boolean stats = mode == CropPageState.Mode.IMPROVE || mode == CropPageState.Mode.LEVEL;
        int footerReserve = mode == CropPageState.Mode.SEED ? 134 : 174;
        int listY = y + 108;
        int listH = Math.max(36, h - (listY - y) - footerReserve);
        int visibleRows = Math.max(1, listH / 36);
        int rowStep = Math.min(44, listH / visibleRows);
        if (revealCrop && !filtered.isEmpty()) {
            for (int i = 0; i < filtered.size(); i++) {
                if (filtered.get(i).id.equalsIgnoreCase(cropSelection.target)) {
                    ui.setScrollOffset("crops_catalog", i - visibleRows / 2);
                    break;
                }
            }
            revealCrop = false;
        }
        int cScroll = ui.registerScrollRegion("crops_catalog", x + 12, listY, leftW - 24, listH, filtered.size(), visibleRows);
        int rowW = filtered.size() > visibleRows ? (leftW - 36) : (leftW - 28);

        int drawY = listY;
        for (int i = cScroll; i < Math.min(filtered.size(), cScroll + visibleRows); i++) {
            final CropsUiApi.CropCatalogEntry c = filtered.get(i);
            boolean sel = c.id.equalsIgnoreCase(cropSelection.target) || c.displayName.equalsIgnoreCase(cropSelection.target);
            boolean hov = mx >= x + 14 && mx < x + 14 + rowW && my >= drawY && my < drawY + rowStep - 3;
            ui.drawRow(x + 14, drawY, rowW, rowStep - 3, sel, hov);
            int tx = x + 54;
            int maxTw = Math.max(40, x + 14 + rowW - tx - 8);
            fSub.draw("T" + c.tier, x + 22, drawY + 10, c.tier >= 9 ? pal.trmAccentText() : pal.muted);
            fReg.draw(fReg.trim(c.displayName, maxTw), tx, drawY + 3, sel ? pal.trmAccentText() : pal.ink);
            String sub = !c.parentsSummary.isEmpty() ? c.parentsSummary.replace("cropsnh:", "")
                    : c.subSoilHint.isEmpty() ? c.category : RtsI18n.zhEn("下层土壤 ", "Subsoil ") + c.subSoilHint;
            fSub.draw(fSub.trim(sub, maxTw), tx, drawY + 18, pal.muted);
            if (hov) ui.deferTooltip(c.displayName + " · " + c.category, c.id + " · " + sub, mx, my);
            ui.addHit(x + 14, drawY, rowW, rowStep - 3, new Runnable() {
                @Override
                public void run() {
                    selectCrop(c.id, toast);
                }
            });
            drawY += rowStep;
        }
        ui.drawThinScrollBar(x + leftW - 14, listY + 2, listH - 4, cScroll, visibleRows, filtered.size());
        if (filtered.isEmpty()) {
            ui.drawRow(x + 14, listY, leftW - 28, 34, false, false);
            String emptyCropMsg = cachedAllCrops.isEmpty()
                    ? (cs.available
                            ? RtsI18n.zhEn("正在读取作物…", "Loading crops…")
                            : RtsI18n.zhEn("找不到 CropsNH 作物", "CropsNH crops unavailable"))
                    : RtsI18n.zhEn("没有符合条件的作物", "No matching crops");
            fSub.draw(fSub.trim(emptyCropMsg, leftW - 44), x + 22, listY + 10, pal.muted);
        }

        // 底部固定选中目标预览 + 生长/产量/抗性（Gr/Ga/Re）滑块 + 自动提纯开关 + 操作按钮
        int prevY = listY + listH + 6;
        String activeTarget = cropSelection.target;
        String activeLabel = !selectedCropDisplay.isEmpty() ? selectedCropDisplay : activeTarget;
        String pKey = fieldWorld + "|" + activeLang + "|" + activeTarget + "|" + cropSelection.main
                + "|" + cropSelection.parallel + "|" + mode + "|" + cropSelection.amount
                + "|" + cropSelection.growth + "/" + cropSelection.gain + "/" + cropSelection.resistance;
        if (!pKey.equals(cachedPreviewKey)) {
            cachedPreviewKey = pKey;
            cachedPreviewPlan = null;
            lastPreviewPollMs = 0L;
        }
        boolean previewPending = !activeTarget.isEmpty()
                && (cachedPreviewPlan == null
                || (cachedPreviewPlan.summaryText != null
                && (cachedPreviewPlan.summaryText.startsWith("正在计算")
                || cachedPreviewPlan.summaryText.startsWith("Calculating"))));
        if (!activeTarget.isEmpty() && (lastPreviewPollMs == 0L || now - lastPreviewPollMs >= (previewPending ? 250L : 3000L))) {
            lastPreviewPollMs = now;
            cachedPreviewPlan = crops.previewOrder(cropSelection);
        }
        CropsNhAutoController.MutationPlanSummary plan = cachedPreviewPlan;
        ui.drawRow(x + 14, prevY, leftW - 28, 42, !activeTarget.isEmpty(), false);
        fBold.draw(fBold.trim(RtsI18n.zhEn("当前目标：", "Target: ")
                + (activeLabel.isEmpty() ? RtsI18n.zhEn("（未指定）", "(None)") : activeLabel)
                + (activeTarget.isEmpty() ? "" : RtsI18n.zhEn("  ·  查看农田安排 ›", "  ·  View route ›")), leftW - 50), x + 22, prevY + 5, pal.trmAccentText());
        String planDesc = plan != null && plan.summaryText != null && !plan.summaryText.isEmpty()
                ? plan.summaryText
                : RtsI18n.zhEn("正在计算亲本和农田安排…", "Planning parents and fields…");
        if (activeTarget.isEmpty()) planDesc = RtsI18n.zhEn("点击上方作物选择目标", "Pick a target crop above");
        else ui.addHit(x + 14, prevY, leftW - 28, 42, () -> cropPanel = 1);
        fSub.draw(fSub.trim(cs.active ? cs.statusText : planDesc, leftW - 50), x + 22, prevY + 23, pal.muted);

        CropPageState.Mode[] modes = CropPageState.Mode.values();
        String[] labels = new String[modes.length];
        for (int i=0; i<modes.length; i++) labels[i] = RtsI18n.zhEn(modes[i].label, switch (modes[i]) {
            case SEED -> "New variety";
            case IMPROVE -> "Breed and improve";
            case BULK -> "Bulk breeding";
            case LEVEL -> "Improve stats";
        });
        int modeW = Math.min(180, (leftW - 36) * 3 / 5);
        ui.drawDropdown("crop_mode",x+14,prevY+48,modeW,28,labels[mode.ordinal()],labels,mode.ordinal(),mx,my,
                i -> { cropSelection.selectMode(modes[i]); saveCropSelection(); });
        int selectedCount = (cropSelection.main.isEmpty() ? 0 : 1) + cropSelection.parallel.size();
        String chooseFields = selectedCount > 0 ? RtsI18n.zhEn("已选 " + selectedCount + " 块田", selectedCount + " selected") : RtsI18n.zhEn("选择农田", "Pick farms");
        ui.drawIconTextButton(x+22+modeW,prevY+48,leftW-36-modeW,28,null,chooseFields,"ghost",mx,my,
                () -> cropPanel = 0,null);
        int slY = prevY + 84;
        if (stats) {
            int slGap = 12;
            int slW = Math.max(60, (leftW - 28 - slGap * 2) / 3);
            fSub.draw("Gr ≥ " + cropSelection.growth, x + 14, slY, pal.ink);
            if (mx >= x + 14 && mx < x + 14 + slW && my >= slY && my < slY + 34) {
                ui.deferTooltip(RtsI18n.zhEn("最低生长值", "Minimum growth"),
                        RtsI18n.zhEn("生长值过高可能传播杂草", "High growth may spread weeds."), mx, my);
            }
            ui.drawSlider("c_gr", x + 14, slY + 16, slW, 1, CropBreeding.MAX_GROWTH, cropSelection.growth, new DoubleConsumer() {
                @Override public void accept(double v) { cropSelection.growth = (int) Math.round(v); changedStats = true; }
            });
            fSub.draw("Ga ≥ " + cropSelection.gain, x + 14 + slW + slGap, slY, pal.ink);
            ui.drawSlider("c_ga", x + 14 + slW + slGap, slY + 16, slW, 1, 31, cropSelection.gain, new DoubleConsumer() {
                @Override public void accept(double v) { cropSelection.gain = (int) Math.round(v); changedStats = true; }
            });
            fSub.draw("Re ≥ " + cropSelection.resistance, x + 14 + (slW + slGap) * 2, slY, pal.ink);
            ui.drawSlider("c_re", x + 14 + (slW + slGap) * 2, slY + 16, slW, 1, 31, cropSelection.resistance, new DoubleConsumer() {
                @Override public void accept(double v) { cropSelection.resistance = (int) Math.round(v); changedStats = true; }
            });
        } else if (mode == CropPageState.Mode.BULK) {
            fSub.draw(RtsI18n.zhEn("背包里要留的种子数  ×", "Seeds to keep  ×") + cropSelection.amount,x+14,slY,pal.ink);
            ui.drawSlider("c_amount",x+14,slY+16,leftW-28,1,64,cropSelection.amount,v -> {
                cropSelection.amount = (int)Math.round(v);
                changedStats = true;
            });
        }
        int btnY = y + h - 42;
        int b1w = (leftW - 36) * 2 / 3;
        boolean running = cs.active;
        ui.drawIconTextButton(x+14,btnY,b1w,32,running ? null : RtsIcons.Icon.PLAY,
                running ? RtsI18n.zhEn("暂停并保存", "Pause and save") : RtsI18n.zhEn("开始育种", "Start breeding"), "primary", mx,my, () -> {
            if (breeder.isActive()) {
                breeder.pauseBreeding();
                lastCropsCacheMs = 0;
                toast.accept(breeder.getStatusText());
            } else startSelectedFarm(toast);
        },null);
        ui.drawIconTextButton(x+22+b1w,btnY,leftW-36-b1w,32,RtsIcons.Icon.STOP,RtsI18n.zhEn("停止", "Stop"),"danger",mx,my, () -> {
            crops.stop();
            lastCropsCacheMs = 0;
            toast.accept(RtsI18n.zhEn("已停止育种", "Breeding stopped"));
        },null);

        // ---- 右侧卡片：农田区域管理（支持滚动） ----
        ui.drawCard(rightX, y, rightW, h, false);
        int tabWidth = (rightW - 24) / 3;
        String[] tabs = {RtsI18n.zhEn("农田 ", "Farms ") + selectedCount, RtsI18n.zhEn("农田安排", "Plan"), RtsI18n.zhEn("种子库", "Seeds")};
        for (int tab = 0; tab < tabs.length; tab++) {
            final int choice = tab;
            int tx = rightX + 12 + tab * tabWidth;
            ui.drawRow(tx, y+8, tabWidth-3, 26, tab == cropPanel, false);
            fBold.draw(tabs[tab], tx+6, y+13, tab == cropPanel ? pal.trmAccentText() : pal.ink);
            ui.addHit(tx,y+8,tabWidth-3,26, () -> { cropPanel = choice; lastBankMs = 0; });
        }
        if (!cs.active && breeder.hasCheckpoint()) {
            ui.drawIconTextButton(rightX+12,y+40,rightW-24,26,RtsIcons.Icon.PLAY,
                    RtsI18n.zhEn("恢复上次育种", "Resume breeding"), "ghost", mx,my, () -> {
                breeder.resumeBreeding();
                toast.accept(breeder.getStatusText());
                lastCropsCacheMs = 0;
            },null);
        } else {
            String hint = cropPanel == 0 ? RtsI18n.zhEn("勾选要用的农田，点击名称设为优先", "Select farms. Click a name to give it priority.")
                    : cropPanel == 1 ? (cs.active ? RtsI18n.zhEn("本轮进度 · 成熟后收种并补种", "Current cycle · Collect and replant on maturity") : RtsI18n.zhEn("预计安排 · 根据收到的种子调整", "Plan adjusts as seeds arrive"))
                    : RtsI18n.zhEn("历史属性不计入可用库存", "Past stats are excluded from stock");
            fSub.draw(fSub.trim(hint,rightW-30),rightX+14,y+46,pal.muted);
        }
        int zListY = y + 74;
        if (cropPanel != 0) {
            List<String> lines = new ArrayList<>();
            int warn = 0;
            if (cropPanel == 2) {
                if (now - lastBankMs > 3000L) {
                    lastBankMs = now;
                    seedRows = CropSeedBank.list(net.minecraft.client.Minecraft.getMinecraft());
                }
                for (String row : seedRows) wrapCropLine(lines,row,fSub,rightW-45);
                if (lines.isEmpty()) lines.add(RtsI18n.zhEn("尚未发现种子", "No seeds found"));
                else wrapCropLine(lines, RtsI18n.zhEn("历史记录不计入库存", "Past records are excluded from stock"), fSub, rightW - 45);
            } else if (cs.active) {
                wrapCropLine(lines,cs.statusText,fSub,rightW-45);
                for (String row : breeder.fieldProgress()) wrapCropLine(lines,row,fSub,rightW-45);
            } else if (plan != null) {
                for (String warning : plan.warnings) wrapCropLine(lines,warning,fSub,rightW-45);
                if (!plan.warnings.isEmpty()) warn = lines.size();
                for (String row : plan.details) wrapCropLine(lines,row,fSub,rightW-45);
                if (lines.isEmpty()) wrapCropLine(lines,planDesc,fSub,rightW-45);
            } else lines.add(RtsI18n.zhEn("请先在左侧选择目标作物", "Select a target crop on the left"));
            int visible = Math.max(1,(h-86)/19);
            int offset = ui.registerScrollRegion("crop_info_" + cropPanel + activeTarget,rightX+10,zListY,rightW-20,h-86,lines.size(),visible);
            for (int i = offset; i < Math.min(lines.size(),offset+visible); i++)
                fSub.draw(lines.get(i),rightX+15,zListY+(i-offset)*19,i<warn ? pal.trmDanger() : pal.ink);
            ui.drawThinScrollBar(rightX+rightW-12,zListY,h-86,offset,visible,lines.size());
            return;
        }
        int zListH = Math.max(44, h - 165);
        int zStep = 48;
        int zVis = Math.max(1, zListH / zStep);
        if (revealZone && !zones.isEmpty()) {
            for (int i = 0; i < zones.size(); i++)
                if (zones.get(i).id.equals(cropSelection.main)) ui.setScrollOffset("crops_zones", i - zVis / 2);
            revealZone = false;
        }
        int zScroll = ui.registerScrollRegion("crops_zones", rightX + 10, zListY, rightW - 20, zListH, zones.size(), zVis);
        int zRowW = zones.size() > zVis ? (rightW - 34) : (rightW - 26);

        int zy = zListY;
        for (int i = zScroll; i < zones.size() && zy + zStep - 4 <= zListY + zListH; i++) {
            final CropsFarmZone z = zones.get(i);
            boolean sel = z.id.equals(cropSelection.main);
            boolean hov = mx >= rightX + 12 && mx < rightX + 12 + zRowW && my >= zy && my < zy + 42;
            ui.drawRow(rightX + 12, zy, zRowW, 42, cropSelection.uses(z.id), hov);
            fBold.draw(fBold.trim(z.name + " (" + z.widthX() + "×" + z.lengthZ() + ")", zRowW - 96), rightX + 20, zy + 5, pal.ink);
            fSub.draw(fSub.trim((sel ? RtsI18n.zhEn("优先 ", "Primary ") : "") + "Y=" + z.y + " · (" + z.minX + "," + z.minZ + ")", zRowW - 94), rightX + 20, zy + 22, pal.muted);
            ui.drawSwitch("crop_extra_"+z.id, rightX + zRowW - 68, zy + 10, cropSelection.uses(z.id), () -> {
                if (breeder.isActive()) { toast.accept(RtsI18n.zhEn("请先暂停育种", "Pause breeding first")); return; }
                cropSelection.toggle(z.id);
                saveCropSelection();
            });
            ui.addHit(rightX + 12, zy, zRowW - 84, 42, () -> {
                if (breeder.isActive()) { toast.accept(RtsI18n.zhEn("请先暂停育种", "Pause breeding first")); return; }
                if (!sel && !cropSelection.main.isEmpty()) cropSelection.parallel.add(cropSelection.main);
                cropSelection.parallel.remove(z.id);
                cropSelection.main = z.id;
                saveCropSelection();
            });
            ui.icon(rightX + 12 + zRowW - 34, zy + 7, 28, RtsIcons.Icon.TRASH, "text",
                    RtsI18n.zhEn("移除农田", "Remove farm"), mx, my, new Runnable() {
                @Override
                public void run() {
                    if (breeder.isActive()) { toast.accept(RtsI18n.zhEn("请先暂停育种", "Pause breeding first")); return; }
                    if (cropSelection.uses(z.id)) cropSelection.toggle(z.id);
                    crops.removeZone(z.id);
                    saveCropSelection();
                    lastCropsCacheMs = 0L;
                    toast.accept(RtsI18n.zhEn("已移除农田区：", "Removed farm zone: ") + z.name);
                }
            });
            zy += zStep;
        }
        ui.drawThinScrollBar(rightX + rightW - 12, zListY + 2, zListH - 4, zScroll, zVis, zones.size());
        if (zones.isEmpty()) {
            String hint = RtsI18n.zhEn("框选农田，或在脚下新建 7×7 农田。", "Draw a farm or create a 7×7 plot here.");
            int hintY = zListY + 10;
            for (String line : fSub.wrap(hint, rightW - 32, 3)) {
                fSub.draw(line, rightX + 16, hintY, pal.muted);
                hintY += 16;
            }
        }

        CropsFarmZone main = crops.getZone(cropSelection.main);
        ui.drawTextInputWithIcon(inZoneName, rightX + 12, y + h - 82, rightW - 24, 30, RtsIcons.Icon.SPECIAL_LEAF);
        int button = Math.min(32, main == null ? (rightW - 32) / 3 : (rightW - 40) / 5);
        int step = button + 4;
        int buttonsY = y + h - 42 + (32 - button) / 2;
        if (main != null) {
            Consumer<Runnable> redraw = open -> {
                if (breeder.isActive()) {
                    toast.accept(RtsI18n.zhEn("请先停止育种再重划", "Stop breeding before redrawing"));
                    return;
                }
                saveCropSelection();
                RegionDrawDraft.beginFarm(main.name, main.id);
                open.run();
            };
            int lastX = rightX + rightW - 12 - button;
            ui.icon(lastX - step, buttonsY, button, RtsIcons.Icon.TARGET, "text",
                    RtsI18n.zhEn("重新选择主田", "Pick new main farm corners"), mx, my, () -> redraw.accept(startBinding));
            ui.icon(lastX, buttonsY, button, RtsIcons.Icon.CUBE_3D, "text",
                    RtsI18n.zhEn("在 3D 中重划主田", "Redraw main farm in 3D"), mx, my, () -> redraw.accept(openFarmDraft));
        }
        String name = inZoneName.value.trim().isEmpty() ? RtsI18n.zhEn("杂交农田 #", "Farm #") + (zones.size() + 1) : inZoneName.value.trim();
        Runnable prepareFarm = () -> {
            saveCropSelection();
            RegionDrawDraft.beginFarm(name, null);
        };
        ui.icon(rightX + 12, buttonsY, button, RtsIcons.Icon.TARGET, "ghost",
                RtsI18n.zhEn("选择农田地面的两个对角", "Pick opposite ground corners for a farm"),
                mx, my, () -> { prepareFarm.run(); startBinding.run(); });
        ui.icon(rightX + 12 + step, buttonsY, button, RtsIcons.Icon.CUBE_3D, "primary",
                RtsI18n.zhEn("在 3D 中框选农田", "Draw a farm in 3D"),
                mx, my, () -> { prepareFarm.run(); openFarmDraft.run(); });
        ui.icon(rightX + 12 + 2 * step, buttonsY, button, RtsIcons.Icon.PLUS, "ghost",
                RtsI18n.zhEn("在脚下新建 7×7 农田", "Create a 7×7 farm here"), mx, my, () -> {
                    BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
                    if (feet == null) { toast.accept(RtsI18n.zhEn("需先进入世界", "Enter a world first")); return; }
                    saveCropSelection();
                    UiActionResult result = crops.createAndSaveZone(null,name,feet.x-3,feet.z-3,feet.x+3,feet.z+3,feet.y,null);
                    if (result.ok) farmSaved();
                    toast.accept(result.message);
                });
    }

    void farmSaved() {
        cropSelection = CropPageState.load(CropsFarmZoneStore.get());
        inZoneName.value = "";
        lastCropsCacheMs = 0L;
        revealZone = true;
    }

    private String cropName(String id) {
        return cropNames.getOrDefault(CropsNhPlanner.normalizeId(id), id);
    }

    private static void wrapCropLine(List<String> rows, String value, RtsTrueTypeFont font, int width) {
        if (value == null) return;
        int start = 0;
        while (start < value.length()) {
            int end = start + 1;
            while (end < value.length() && font.width(value.substring(start,end+1)) <= width) end++;
            rows.add(value.substring(start,end));
            start = end;
        }
    }

    private void renderBeesTab(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                               final Consumer<String> toast) {
        final BeesUiApi bees = RtsUiApi.bees();
        long now = System.currentTimeMillis();
        if (cachedBeeStatus == null || (now - lastBeesCacheMs) >= 400L) {
            lastBeesCacheMs = now;
            cachedBeeStatus = bees.getStatus();
        }
        long beesCatalogTtl = cachedAllBees.isEmpty() ? 300L : 10_000L;
        if (lastBeesCatalogMs == 0L || (now - lastBeesCatalogMs) >= beesCatalogTtl) {
            lastBeesCatalogMs = now;
            List<BeesUiApi.BeeSpeciesEntry> fetched = bees.getAllRegisteredSpecies();
            if (fetched != null) {
                cachedAllBees = fetched;
            }
        }
        if (cachedApiaryRadius != beeRadius || lastApiaryScanMs == 0L || (now - lastApiaryScanMs) >= 1500L) {
            cachedApiaryRadius = beeRadius;
            lastApiaryScanMs = now;
            cachedNearbyApiaries = bees.findNearbyApiaries(beeRadius).size();
        }
        BeesUiApi.BeesStatusSnapshot bs = cachedBeeStatus;
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        if (selectedBeeCanonical.isEmpty() && !cachedAllBees.isEmpty()) {
            BeesUiApi.BeeSpeciesEntry first = cachedAllBees.get(0);
            selectedBeeCanonical = first.canonicalName;
            selectedBeeDisplay = first.displayName;
            selectedBeeParents = first.parentsSummary;
            selectedBeeMod = first.modName;
        }

        int leftW = (int) (w * 0.42);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // ---- 左侧卡片：附近蜂箱概况 + 固定目标蜂种控制 + 自定义手动兜底输入 ----
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw(RtsI18n.zhEn("蜂箱", "Apiaries"), x + 14, y + 12, pal.ink);
        String beeStateTxt = bs.active
                ? RtsI18n.zhEn("第 " + bs.generationsCompleted + " 代", "Gen " + bs.generationsCompleted)
                : RtsI18n.zhEn("待机", "Idle");
        int bsW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(beeStateTxt)) + 16;
        ui.drawChip(fr, x + leftW - 14 - bsW, y + 10, beeStateTxt, bs.active ? "accent" : "ok");

        fSub.draw(fSub.trim(RtsI18n.zhEn(beeRadius + " 格内有 " + cachedNearbyApiaries + " 个蜂箱",
                cachedNearbyApiaries + " within " + beeRadius + " blocks"), leftW - 28), x + 14, y + 40, pal.muted);
        ui.drawSlider("bee_rad", x + 14, y + 58, leftW - 28, 8, 64, beeRadius, new DoubleConsumer() {
            @Override public void accept(double v) { beeRadius = (int) Math.round(v); }
        });

        // 固定的当前选中目标蜂种卡片
        int selY = y + 88;
        String selTitle = selectedBeeDisplay.isEmpty()
                ? RtsI18n.zhEn("请选择蜂种", "Select a bee") : selectedBeeDisplay;
        fBold.draw(fBold.trim(selTitle, leftW - 28), x + 14, selY, pal.ink);
        String parents = selectedBeeParents.isEmpty() ? RtsI18n.zhEn("自动选择亲本", "Auto-select parents") : selectedBeeParents;
        fSub.draw(fSub.trim(parents, leftW - 28), x + 14, selY + 20, pal.muted);
        fSub.draw(fSub.trim(bs.statusText, leftW - 28), x + 14, selY + 39, pal.muted);
        if (mx >= x + 14 && mx < x + leftW - 14 && my >= selY && my < selY + 56)
            ui.deferTooltip(selTitle + " · " + selectedBeeMod, bs.statusText.isEmpty() ? parents : bs.statusText, mx, my);
        ui.icon(x + 14, selY + 62, 32, RtsIcons.Icon.PLAY, "primary",
                RtsI18n.zhEn("开始育种", "Start breeding"), mx, my, new Runnable() {
            @Override
            public void run() {
                String t = !selectedBeeCanonical.isEmpty() ? selectedBeeCanonical : inBeeCustom.value.trim();
                UiActionResult r = bees.startBreeding(t);
                if (r.ok) MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已开始育种", "Bee Breeding Started"), t, "ok");
                lastBeesCacheMs = 0L;
                toast.accept(r.message);
            }
        });
        ui.icon(x + 54, selY + 62, 32, RtsIcons.Icon.STOP, "danger",
                RtsI18n.zhEn("停止育种", "Stop breeding"), mx, my, new Runnable() {
            @Override
            public void run() {
                bees.stop();
                lastBeesCacheMs = 0L;
                toast.accept(RtsI18n.zhEn("已停止养蜂", "Stopped bee breeding automation"));
            }
        });

        int customY = Math.min(selY + 128, y + h - 46);
        ui.drawTextInputWithIcon(inBeeCustom, x + 14, customY, leftW - 66, 30, RtsIcons.Icon.SEARCH);
        ui.icon(x + leftW - 44, customY, 30, RtsIcons.Icon.PLAY, "ghost",
                RtsI18n.zhEn("按输入的蜂种育种", "Breed the entered species"), mx, my, new Runnable() {
            @Override
            public void run() {
                String q = inBeeCustom.value.trim();
                if (q.isEmpty()) return;
                selectedBeeCanonical = q;
                selectedBeeDisplay = q;
                selectedBeeMod = RtsI18n.zhEn("自定义", "Custom");
                selectedBeeParents = RtsI18n.zhEn("自动选择亲本", "Auto-select parents");
                UiActionResult r = bees.startBreeding(q);
                toast.accept(r.message);
            }
        });

        // ---- 右侧卡片：可扩展全图鉴蜂种选择器（覆盖 Forestry/ExtraBees/MagicBees/GTNH 全部蜂种！） ----
        ui.drawCard(rightX, y, rightW, h, false);

        // 第 1 行：来源模组下拉框 + 实时搜索框（当图鉴更新或界面语言切换时自动失效重建！）
        String beeLang = RtsI18n.activeLanguageCode();
        if (cachedBeeModSrc != cachedAllBees || !beeLang.equals(cachedBeeModLang)) {
            cachedBeeModSrc = cachedAllBees;
            cachedBeeModLang = beeLang;
            Set<String> mods = new LinkedHashSet<>();
            for (BeesUiApi.BeeSpeciesEntry b : cachedAllBees) {
                if (b.modName != null && !b.modName.isEmpty()) mods.add(b.modName);
            }
            List<String> keys = new ArrayList<>(mods.size() + 1);
            keys.add("ALL");
            keys.addAll(mods);
            String[] lbls = new String[keys.size()];
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                lbls[i] = "ALL".equals(k)
                        ? RtsI18n.zhEn("全部来源", "All mods")
                        : k;
            }
            cachedBeeModKeys = keys;
            cachedBeeModLabels = lbls;
        }
        final List<String> modKeys = cachedBeeModKeys;
        String[] modLabels = cachedBeeModLabels;
        int modIdx = 0;
        for (int i = 0; i < modKeys.size(); i++) {
            if (modKeys.get(i).equals(beeModFilter)) {
                modIdx = i;
                break;
            }
        }
        if (modIdx == 0 && !"ALL".equals(beeModFilter)) {
            beeModFilter = "ALL";
        }
        int modDropW = Math.min(156, rightW / 3);
        ui.drawDropdown("bees_mod_drop", rightX + 14, y + 38, modDropW, 30, modLabels[modIdx], modLabels, modIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { beeModFilter = modKeys.get(idx); ui.setScrollOffset("bees_catalog", 0); }
        });
        ui.drawTextInputWithIcon(inBeeSearch, rightX + 22 + modDropW, y + 38, rightW - 36 - modDropW, 30, RtsIcons.Icon.SEARCH);

        String bq = inBeeSearch.value.trim().toLowerCase(Locale.ROOT);
        String beeFilterKey = beeLang + "|" + beeModFilter + "|" + bq;
        if (cachedBeeFilterSrc != cachedAllBees || !beeFilterKey.equals(cachedBeeFilterKey)) {
            cachedBeeFilterSrc = cachedAllBees;
            cachedBeeFilterKey = beeFilterKey;
            List<BeesUiApi.BeeSpeciesEntry> built = new ArrayList<>();
            for (BeesUiApi.BeeSpeciesEntry b : cachedAllBees) {
                if (!"ALL".equals(beeModFilter) && !beeModFilter.equals(b.modName)) continue;
                if (!bq.isEmpty()) {
                    boolean hit = b.displayName.toLowerCase(Locale.ROOT).contains(bq)
                            || b.canonicalName.toLowerCase(Locale.ROOT).contains(bq)
                            || b.uid.toLowerCase(Locale.ROOT).contains(bq)
                            || b.parentsSummary.toLowerCase(Locale.ROOT).contains(bq);
                    if (!hit) continue;
                }
                built.add(b);
            }
            cachedFilteredBees = built;
        }
        List<BeesUiApi.BeeSpeciesEntry> filtered = cachedFilteredBees;

        fBold.draw(RtsI18n.zhEn("蜂种", "Species") + " (" + filtered.size() + ")", rightX + 14, y + 12, pal.ink);
        int listY = y + 76;
        int listH = Math.max(80, h - 88);
        int rowStep = 36;
        int vis = Math.max(1, listH / rowStep);
        int bScroll = ui.registerScrollRegion("bees_catalog", rightX + 10, listY, rightW - 20, listH, filtered.size(), vis);
        int rowW = filtered.size() > vis ? (rightW - 34) : (rightW - 26);

        int byPos = listY;
        for (int i = bScroll; i < filtered.size() && byPos + rowStep - 3 <= listY + listH; i++) {
            final BeesUiApi.BeeSpeciesEntry b = filtered.get(i);
            boolean sel = b.canonicalName.equalsIgnoreCase(selectedBeeCanonical);
            boolean hov = mx >= rightX + 12 && mx < rightX + 12 + rowW && my >= byPos && my < byPos + rowStep - 3;
            ui.drawRow(rightX + 12, byPos, rowW, rowStep - 3, sel, hov);

            int txtMax = Math.max(40, rowW - 52);
            fReg.draw(fReg.trim(b.displayName, txtMax), rightX + 20, byPos + 3, sel ? pal.trmAccentText() : pal.ink);
            fSub.draw(fSub.trim(b.parentsSummary + "  " + b.chancePercent + "%", txtMax), rightX + 20, byPos + 18, pal.muted);
            if (hov && mx < rightX + 12 + rowW - 40)
                ui.deferTooltip(b.displayName + " · " + b.modName, b.canonicalName, mx, my);

            ui.addHit(rightX + 12, byPos, rowW - 40, rowStep - 3, new Runnable() {
                @Override
                public void run() {
                    selectedBeeCanonical = b.canonicalName;
                    selectedBeeDisplay = b.displayName;
                    selectedBeeParents = b.parentsSummary;
                    selectedBeeMod = b.modName;
                }
            });
            ui.icon(rightX + 12 + rowW - 34, byPos + 2, 28, RtsIcons.Icon.PLAY, "text",
                    RtsI18n.zhEn("开始育种 ", "Breed ") + b.displayName, mx, my, new Runnable() {
                @Override
                public void run() {
                    selectedBeeCanonical = b.canonicalName;
                    selectedBeeDisplay = b.displayName;
                    selectedBeeParents = b.parentsSummary;
                    selectedBeeMod = b.modName;
                    UiActionResult r = bees.startBreeding(b.canonicalName);
                    if (r.ok) MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已开始育种", "Bee Breeding Started"), b.displayName, "ok");
                    toast.accept(r.message);
                }
            });
            byPos += rowStep;
        }
        ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, bScroll, vis, filtered.size());
        if (filtered.isEmpty()) {
            ui.drawRow(rightX + 12, listY, rightW - 24, 38, false, false);
            String emptyBeeMsg = cachedAllBees.isEmpty()
                    ? (bs.available
                            ? RtsI18n.zhEn("正在读取蜂种…", "Loading bees…")
                            : RtsI18n.zhEn("找不到蜂种，可直接输入 ID", "No species found. Enter an ID."))
                    : RtsI18n.zhEn("没有符合条件的蜂种", "No matching species");
            fSub.draw(fSub.trim(emptyBeeMsg, rightW - 44), rightX + 20, listY + 11, pal.muted);
        }
    }

    private void renderTc4Tab(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                              final Consumer<String> toast) {
        final Tc4UiApi tc4 = RtsUiApi.tc4();
        long now = System.currentTimeMillis();
        if (cachedTc4Status == null || (now - lastTc4CacheMs) >= 200L) {
            lastTc4CacheMs = now;
            cachedTc4Status = tc4.getStatus();
        }
        Tc4UiApi.Tc4StatusSnapshot ts = cachedTc4Status;
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        final String[] subKeys = { "crucible", "infusion", "research", "materials" };
        String[] subLabels = {
                RtsI18n.zhEn("坩埚炼金 / 倍矿", "Crucible / Dup"),
                RtsI18n.zhEn("奥术注魔", "Infusion"),
                RtsI18n.zhEn("研究台解谜", "Research"),
                RtsI18n.zhEn("要素用料", "Aspect Sources")
        };
        int subIdx = Math.max(0, java.util.Arrays.asList(subKeys).indexOf(tc4SubTab));
        ui.drawTabs("tc4_sub_tabs", x, y, w, 28, subLabels, subIdx, mx, my, idx -> {
            tc4SubTab = subKeys[idx];
            lastCrucibleFeedPreviewMs = lastInfusionFeedPreviewMs = 0L;
        });

        int cy = y + 36;
        int ch = Math.max(160, h - 36);
        if ("materials".equals(tc4SubTab)) {
            aspectPage.render(fr, ui, x, cy, w, ch, mx, my, toast, ts.available);
            return;
        }
        if ("research".equals(tc4SubTab)) {
            ui.drawCard(x, cy, w, ch, false);
            int middle = cy + ch / 2;
            if (ch >= 200) RtsIcons.draw(RtsIcons.Icon.TREE, x + w / 2d, middle - 62, 44, pal.accent);
            fBold.drawCentered(RtsI18n.zhEn("研究笔记自动连线", "Research Table Solver"), x + w / 2d, middle - 28, pal.ink);
            String state = !ts.available ? RtsI18n.zhEn("未安装神秘时代 4", "Thaumcraft 4 is missing")
                    : ts.busy ? RtsI18n.zhEn("正在连线…", "Connecting aspects…")
                    : ts.lastStatus.isEmpty() ? RtsI18n.zhEn("打开研究台，放入笔墨与笔记，点击上方「RTS · 自动解题」。", "Insert ink and notes at the table, then click RTS · Auto Solve.")
                    : ts.lastStatus;
            int lineY = middle - 4;
            for (String ln : fReg.wrap(state, w - 32, 2)) {
                fReg.drawCentered(ln, x + w / 2d, lineY, ts.available ? pal.muted : pal.trmWarn());
                lineY += 18;
            }
            if (ts.available && !ts.busy) {
                int button = Math.min(w - 24, 186);
                String key = net.minecraft.client.settings.GameSettings.getKeyDisplayString(
                        com.gtnhrts.client.RtsKeyHandler.getOpenRtsKeyCode());
                ui.drawIconTextButton(x + (w - button) / 2, lineY + 9, button, 32, RtsIcons.Icon.PLAY,
                        RtsI18n.zhEn("返回游戏", "Back to game"), "primary", mx, my, () -> {
                            com.gtnhrts.production.execution.TaskManager.sendChat(RtsI18n.zhEn("在研究台查看解题提示，按 ", "Research table hints — press ") + key);
                            Minecraft.getMinecraft().displayGuiScreen(null);
                        }, null);
            }
            return;
        }
        if ("infusion".equals(tc4SubTab)) {
            renderTc4InfusionSubTab(fr, ui, tc4, ts, x, cy, w, ch, mx, my, now, toast);
        } else {
            renderTc4CrucibleSubTab(fr, ui, tc4, ts, x, cy, w, ch, mx, my, now, toast);
        }
    }

    private static String selectMagicRecipe(LiquidWidgets ui, String list, List<String> ids, String previous,
                                            MagicTaskTarget order) {
        String selected = com.gtnhrts.features.MagicTaskGuards.selectFilteredId(
                previous, ids, order == null ? null : order.recipeId());
        if (order != null && !selected.isEmpty() && !selected.equals(previous))
            ui.setScrollOffset(list, ids.indexOf(selected));
        return selected;
    }

    private record MagicProgress(MagicTaskTarget order, String status, int done, int total, boolean paused,
                                 Runnable togglePause, Runnable stop) {}

    /** Show what is actually running, independent of the recipe list filter and of screen lifetime. */
    private void renderMagicProgress(LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                                     MagicProgress task, BloodMagicUiApi.StatusSnapshot blood,
                                     Consumer<String> toast) {
        var pal = CommanderSkin.palette();
        var title = RtsTrueTypeFont.bold(13f);
        var text = RtsTrueTypeFont.regular(12f);
        int left = x + 14, width = w - 28;
        String product = task.order.product() + "  ·  " + task.order.station();
        String name = title.trim(product, width);
        title.draw(name, left, y + 42, pal.trmAccentText());
        if (!name.equals(product) && mx >= left && mx < left + width && my >= y + 38 && my < y + 62)
            ui.deferTooltip(product, mx, my);
        text.draw(RtsI18n.zhEn("已完成 ", "Completed ") + task.done + " / " + task.total,
                left, y + 68, pal.ink);
        ui.drawProgressBar(left, y + 88, width, 6, task.done / (double) Math.max(1, task.total), pal.accent);
        int lineY = y + 112;
        if (blood != null) {
            if (blood.allowSelfSacrifice) {
                text.draw(text.trim(RtsI18n.zhEn("自动献血已开启", "Auto self-sacrifice on"), width - 50),
                        left, lineY + 2, pal.trmWarn());
                ui.drawSwitch("bm_live_sac", left + width - 38, lineY, true, () -> {
                    if (RtsUiApi.bloodMagic().disableSelfSacrifice()) {
                        bmAllowSelfSacrifice = false;
                        lastBmCacheMs = 0L;
                        toast.accept(RtsI18n.zhEn("本单已关闭自动献血，后续使用祭坛供血",
                                "Self-sacrifice disabled for this order. The altar can receive LP externally."));
                    }
                });
                lineY += 26;
                String floor = RtsI18n.zhEn("最低血量 ", "HP floor ") + Math.round(blood.minSafeHealth)
                        + (blood.waitForFullHealth ? RtsI18n.zhEn(" · 等待回满", " · Wait for full HP") : "");
                text.draw(text.trim(floor, width), left, lineY, pal.muted);
            } else {
                text.draw(text.trim(RtsI18n.zhEn("自动献血已关闭", "Auto self-sacrifice off"), width), left, lineY, pal.muted);
            }
            lineY += 28;
        }
        int buttonY = y + h - 42;
        int lines = Math.max(1, (buttonY - lineY - 6) / 17);
        for (String line : text.wrap(task.status, width, lines)) {
            text.draw(line, left, lineY, pal.ink);
            lineY += 17;
        }
        int bw = (width - 8) / 2;
        ui.drawIconTextButton(left, buttonY, bw, 30, task.paused ? RtsIcons.Icon.PLAY : RtsIcons.Icon.PAUSE,
                task.paused ? RtsI18n.zhEn("继续", "Resume") : RtsI18n.zhEn("暂停", "Pause"),
                task.paused ? "primary" : "ghost", mx, my, task.togglePause, null);
        ui.drawIconTextButton(left + bw + 8, buttonY, width - bw - 8, 30, RtsIcons.Icon.STOP,
                RtsI18n.zhEn("停止", "Stop"), "danger", mx, my, task.stop, null);
    }

    private void renderTc4CrucibleSubTab(FontRenderer fr, LiquidWidgets ui, Tc4UiApi tc4, Tc4UiApi.Tc4StatusSnapshot ts,
                                         int x, int y, int w, int h, int mx, int my, long now,
                                         final Consumer<String> toast) {
        if (lastTc4CrucibleCatalogMs == 0L || (now - lastTc4CrucibleCatalogMs) >= 1500L) {
            lastTc4CrucibleCatalogMs = now;
            cachedCrucibleRecipes = tc4.getCrucibleRecipes(false);
            cachedCrucibles = tc4.scanNearbyCrucibles();
        }
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        int leftW = (int) (w * 0.54);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // 左侧：已解锁坩埚配方搜索列表
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw(RtsI18n.zhEn("已解锁坩埚配方", "Unlocked Crucible Recipes"), x + 14, y + 12, pal.ink);
        String dupLabel = tc4CrucibleDupOnly ? RtsI18n.zhEn("仅倍矿/嬗变", "Dup Only") : RtsI18n.zhEn("全部炼金", "All");
        String filterHint = tc4CrucibleDupOnly
                ? RtsI18n.zhEn("点击「仅倍矿/嬗变」查看全部炼金配方", "Click Dup Only to show all recipes")
                : RtsI18n.zhEn("点击「全部炼金」只看倍矿和嬗变", "Click All to show only duplication and transmutation");
        ui.drawIconTextButton(x + leftW - 108, y + 8, 96, 24, null, dupLabel,
                tc4CrucibleDupOnly ? "primary" : "ghost", mx, my, () -> {
                    tc4CrucibleDupOnly = !tc4CrucibleDupOnly;
                    ui.setScrollOffset("tc4_crucible_list", 0);
                }, null);

        if (mx >= x + leftW - 108 && mx < x + leftW - 12 && my >= y + 8 && my < y + 32) {
            ui.deferTooltip(dupLabel, filterHint, mx, my);
        }
        inTc4CrucibleSearch.onChange = () -> ui.setScrollOffset("tc4_crucible_list", 0);
        ui.drawTextInputWithIcon(inTc4CrucibleSearch, x + 14, y + 38, leftW - 28, 28, RtsIcons.Icon.SEARCH);

        String q = inTc4CrucibleSearch.value.trim().toLowerCase(Locale.ROOT);
        List<ThaumcraftMagicBridge.CrucibleRecipeInfo> filtered = new ArrayList<>();
        boolean hiddenByFilter = false;
        for (ThaumcraftMagicBridge.CrucibleRecipeInfo r : cachedCrucibleRecipes) {
            if (!q.isEmpty()) {
                boolean hit = r.output.displayName.toLowerCase(Locale.ROOT).contains(q)
                        || r.output.registryId.toLowerCase(Locale.ROOT).contains(q)
                        || r.researchKey.toLowerCase(Locale.ROOT).contains(q)
                        || r.aspectsSummary().toLowerCase(Locale.ROOT).contains(q);
                if (!hit) continue;
            }
            if (tc4CrucibleDupOnly && !r.duplicationLike) {
                hiddenByFilter = true;
                continue;
            }
            filtered.add(r);
        }
        List<String> filteredIds = new ArrayList<>(filtered.size());
        for (ThaumcraftMagicBridge.CrucibleRecipeInfo r : filtered) filteredIds.add(r.id);
        var order = tc4.activeCrucibleOrder();
        tc4SelectedCrucibleId = selectMagicRecipe(ui, "tc4_crucible_list",
                filteredIds, tc4SelectedCrucibleId, order);
        ThaumcraftMagicBridge.CrucibleRecipeInfo selected = null;
        for (ThaumcraftMagicBridge.CrucibleRecipeInfo r : filtered) {
            if (r.id.equals(tc4SelectedCrucibleId)) {
                selected = r;
                break;
            }
        }

        int listY = y + 72;
        int listH = Math.max(60, h - 84);
        int rowStep = 36;
        int vis = Math.max(1, listH / rowStep);
        int scrollOff = ui.registerScrollRegion("tc4_crucible_list", x + 12, listY, leftW - 24, listH, filtered.size(), vis);
        int rowW = filtered.size() > vis ? (leftW - 36) : (leftW - 28);
        int drawY = listY;
        for (int i = scrollOff; i < Math.min(filtered.size(), scrollOff + vis); i++) {
            final ThaumcraftMagicBridge.CrucibleRecipeInfo r = filtered.get(i);
            boolean sel = r.id.equals(tc4SelectedCrucibleId);
            boolean hov = mx >= x + 14 && mx < x + 14 + rowW && my >= drawY && my < drawY + rowStep - 3;
            ui.drawRow(x + 14, drawY, rowW, rowStep - 3, sel, hov);
            fReg.draw(fReg.trim(r.output.displayName + " ×" + r.outputCount, rowW - 18),
                    x + 22, drawY + 3, sel ? pal.trmAccentText() : pal.ink);
            String catName = r.catalysts.isEmpty() ? "?" : r.catalysts.get(0).displayName;
            fSub.draw(fSub.trim(catName + " · " + r.aspectsSummary(), rowW - 18), x + 22, drawY + 18, pal.muted);
            if (order == null) ui.addHit(x + 14, drawY, rowW, rowStep - 3, () -> tc4SelectedCrucibleId = r.id);
            drawY += rowStep;
        }
        ui.drawThinScrollBar(x + leftW - 14, listY + 2, listH - 4, scrollOff, vis, filtered.size());
        if (filtered.isEmpty()) {
            fSub.draw(fSub.trim(!ts.available
                    ? RtsI18n.zhEn("未安装神秘时代 4", "Thaumcraft 4 missing")
                    : hiddenByFilter ? filterHint
                    : RtsI18n.zhEn("未找到符合条件的已解锁坩埚配方", "No unlocked crucible recipes found"), leftW - 32),
                    x + 18, listY + 8, pal.muted);
        }

        // 右侧：坩埚设备选择、数量控制与启停面板
        ui.drawCard(rightX, y, rightW, h, false);
        fBold.draw(RtsI18n.zhEn("坩埚炼金控制", "Crucible Controls"), rightX + 14, y + 12, pal.ink);
        String chipText = ts.crucibleActive ? RtsI18n.zhEn("运行中", "Running")
                : ts.cruciblePaused ? RtsI18n.zhEn("已暂停", "Paused")
                : RtsI18n.zhEn("空闲", "Idle");
        int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11f).width(chipText)) + 16;
        ui.drawChip(fr, rightX + rightW - 14 - chipW, y + 9, chipText,
                ts.crucibleActive ? "accent" : (ts.cruciblePaused ? "warn" : "muted"));
        if (order != null) {
            var task = new MagicProgress(order,
                    ts.crucibleStatus, ts.crucibleProduced, ts.crucibleTarget, ts.cruciblePaused, () -> {
                toast.accept((ts.cruciblePaused ? tc4.resumeCrucible() : tc4.pauseCrucible()).message);
                lastTc4CacheMs = 0L;
            }, () -> {
                toast.accept(tc4.stopCrucible().message);
                lastTc4CacheMs = 0L;
            });
            renderMagicProgress(ui, rightX, y, rightW, h, mx, my, task, null, toast);
            return;
        }

        int infoY = y + 40;
        if (selected != null) {
            String previewKey = selected.id + "/" + tc4CrucibleCount + "/" + tc4SelectedCruciblePos;
            if (!previewKey.equals(cachedCrucibleFeedKey) || (now - lastCrucibleFeedPreviewMs) >= 1500L) {
                cachedCrucibleFeedKey = previewKey;
                lastCrucibleFeedPreviewMs = now;
                var pot = cachedCrucibles.stream()
                        .filter(c -> tc4SelectedCruciblePos == null || c.pos.equals(tc4SelectedCruciblePos))
                        .findFirst().orElse(null);
                cachedCrucibleFeedText = tc4.previewCrucibleFeed(selected, tc4CrucibleCount, pot);
            }
            fReg.draw(fReg.trim(RtsI18n.zhEn("目标：", "Target: ") + selected.output.displayName + " ×" + selected.outputCount, rightW - 28),
                    rightX + 14, infoY, pal.trmAccentText());
            String catName = selected.catalysts.isEmpty() ? "?" : selected.catalysts.get(0).displayName;
            fSub.draw(fSub.trim(RtsI18n.zhEn("催化剂：", "Catalyst: ") + catName, rightW - 28), rightX + 14, infoY + 18, pal.muted);
            fSub.draw(fSub.trim(RtsI18n.zhEn("源质：", "Aspects: ") + selected.aspectsSummary(), rightW - 28), rightX + 14, infoY + 34, pal.muted);
            if (!cachedCrucibleFeedText.isEmpty()) {
                fSub.draw(fSub.trim(cachedCrucibleFeedText, rightW - 28), rightX + 14, infoY + 50, pal.trmWarn());
            }
        } else {
            cachedCrucibleFeedText = "";
            fSub.draw(RtsI18n.zhEn("当前无匹配的坩埚配方", "No matching crucible recipe"), rightX + 14, infoY, pal.muted);
        }

        // 坩埚下拉选择（若已选目标失效或被禁，显式标出警告，绝不默默切到另一台设备）
        int dropY = infoY + 70;
        if (tc4SelectedCruciblePos == null && !cachedCrucibles.isEmpty()) {
            tc4SelectedCruciblePos = cachedCrucibles.get(0).pos;
        }
        int foundCrucibleIdx = -1;
        for (int i = 0; i < cachedCrucibles.size(); i++) {
            if (cachedCrucibles.get(i).pos.equals(tc4SelectedCruciblePos)) {
                foundCrucibleIdx = i;
                break;
            }
        }
        boolean crucibleSelectionInvalid = tc4SelectedCruciblePos != null && foundCrucibleIdx < 0;
        String[] crucibleLabels;
        int cIdx;
        if (crucibleSelectionInvalid) {
            crucibleLabels = new String[1 + cachedCrucibles.size()];
            crucibleLabels[0] = RtsI18n.zhEn("⚠ 已失效/禁用: ", "⚠ Unavailable: ") + tc4SelectedCruciblePos;
            for (int i = 0; i < cachedCrucibles.size(); i++) {
                ThaumcraftMagicBridge.CrucibleSnapshot c = cachedCrucibles.get(i);
                crucibleLabels[1 + i] = c.pos + " (" + c.waterMb + "mB, " + (c.isBoiling() ? RtsI18n.zhEn("沸腾", "boiling") : "H=" + c.heat) + ")";
            }
            cIdx = 0;
        } else if (cachedCrucibles.isEmpty()) {
            crucibleLabels = new String[]{ RtsI18n.zhEn("未扫描到可用坩埚", "No permitted crucible found") };
            cIdx = 0;
        } else {
            crucibleLabels = new String[cachedCrucibles.size()];
            for (int i = 0; i < cachedCrucibles.size(); i++) {
                ThaumcraftMagicBridge.CrucibleSnapshot c = cachedCrucibles.get(i);
                crucibleLabels[i] = c.pos + " (" + c.waterMb + "mB, " + (c.isBoiling() ? RtsI18n.zhEn("沸腾", "boiling") : "H=" + c.heat) + ")";
            }
            cIdx = Math.max(0, foundCrucibleIdx);
        }
        final boolean crucibleHasStaleHeader = crucibleSelectionInvalid;
        ui.drawDropdown("tc4_crucible_drop", rightX + 14, dropY, rightW - 28, 28,
                crucibleLabels[cIdx], crucibleLabels, cIdx, mx, my, idx -> {
                    int actual = crucibleHasStaleHeader ? (idx - 1) : idx;
                    if (actual >= 0 && actual < cachedCrucibles.size()) {
                        tc4SelectedCruciblePos = cachedCrucibles.get(actual).pos;
                    }
                });

        // 目标净增数量
        int cntY = dropY + 38;
        String gain = RtsI18n.zhEn("目标净增数量：", "Net target ") + tc4CrucibleCount
                + RtsI18n.zhEn(" · 余量够整份时加做", " · Use spare aspects");
        fSub.draw(fSub.trim(gain, rightW - 28), rightX + 14, cntY, pal.ink);
        ui.drawSlider("tc4_crucible_cnt", rightX + 14, cntY + 16, rightW - 28, 1, 256, tc4CrucibleCount,
                v -> tc4CrucibleCount = Math.max(1, (int) Math.round(v)));

        // 状态说明
        int stY = cntY + 46;
        String stText = crucibleSelectionInvalid
                ? RtsI18n.zhEn("已选坩埚已失效或无权限，请在下拉框显式重选可用坩埚（不会自动切换）。",
                        "Selected crucible is unavailable or denied; pick another explicitly.")
                : (ts.crucibleStatus.isEmpty()
                        ? RtsI18n.zhEn("先用剩余要素加做，收货后清空坩埚，等水加满再继续。",
                                "Use spare aspects for extra crafts, collect, empty the crucible and wait for water.")
                        : ts.crucibleStatus);
        int stColor = crucibleSelectionInvalid ? pal.trmDanger() : pal.muted;
        for (String ln : fSub.wrap(stText, rightW - 28, 3)) {
            fSub.draw(ln, rightX + 14, stY, stColor);
            stY += 15;
        }

        var chosenRec = selected;
        boolean canStart = chosenRec != null && tc4SelectedCruciblePos != null && !crucibleSelectionInvalid;
        ui.drawIconTextButton(rightX + 14, y + h - 42, rightW - 28, 30, RtsIcons.Icon.PLAY,
                RtsI18n.zhEn("开始炼金", "Start"), canStart ? "primary" : "ghost", mx, my, () -> {
            if (!canStart) {
                toast.accept(chosenRec == null ? RtsI18n.zhEn("请选择可用配方", "Choose an available recipe")
                        : RtsI18n.zhEn("请先选择工作范围内的可用设备", "Select an available station in the work area"));
                return;
            }
            UiActionResult result = tc4.startCrucible(chosenRec, tc4CrucibleCount, tc4SelectedCruciblePos);
            if (result.ok) {
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已开始坩埚炼金", "Crucible Started"),
                        chosenRec.output.displayName, "ok");
            }
            toast.accept(result.message);
            lastTc4CacheMs = 0L;
        }, null);
    }

    private void renderTc4InfusionSubTab(FontRenderer fr, LiquidWidgets ui, Tc4UiApi tc4, Tc4UiApi.Tc4StatusSnapshot ts,
                                         int x, int y, int w, int h, int mx, int my, long now,
                                         final Consumer<String> toast) {
        if (lastTc4InfusionCatalogMs == 0L || (now - lastTc4InfusionCatalogMs) >= 1500L) {
            lastTc4InfusionCatalogMs = now;
            cachedInfusionRecipes = tc4.getInfusionRecipes(false);
            cachedMatrices = tc4.scanNearbyMatrices();
        }
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        int leftW = (int) (w * 0.54);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // 左侧：已解锁注魔配方列表
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw(RtsI18n.zhEn("已解锁注魔配方", "Unlocked Infusion Recipes"), x + 14, y + 12, pal.ink);
        inTc4InfusionSearch.onChange = () -> ui.setScrollOffset("tc4_infusion_list", 0);
        ui.drawTextInputWithIcon(inTc4InfusionSearch, x + 14, y + 38, leftW - 28, 28, RtsIcons.Icon.SEARCH);

        String q = inTc4InfusionSearch.value.trim().toLowerCase(Locale.ROOT);
        List<ThaumcraftMagicBridge.InfusionRecipeInfo> filtered = new ArrayList<>();
        for (ThaumcraftMagicBridge.InfusionRecipeInfo r : cachedInfusionRecipes) {
            if (!q.isEmpty()) {
                boolean hit = r.output.displayName.toLowerCase(Locale.ROOT).contains(q)
                        || r.centralInput.displayName.toLowerCase(Locale.ROOT).contains(q)
                        || r.researchKey.toLowerCase(Locale.ROOT).contains(q)
                        || r.aspectsSummary().toLowerCase(Locale.ROOT).contains(q);
                if (!hit) continue;
            }
            filtered.add(r);
        }
        List<String> filteredInfIds = new ArrayList<>(filtered.size());
        for (ThaumcraftMagicBridge.InfusionRecipeInfo r : filtered) filteredInfIds.add(r.id);
        var order = tc4.activeInfusionOrder();
        tc4SelectedInfusionId = selectMagicRecipe(ui, "tc4_infusion_list",
                filteredInfIds, tc4SelectedInfusionId, order);
        ThaumcraftMagicBridge.InfusionRecipeInfo selected = null;
        for (ThaumcraftMagicBridge.InfusionRecipeInfo r : filtered) {
            if (r.id.equals(tc4SelectedInfusionId)) {
                selected = r;
                break;
            }
        }

        int listY = y + 72;
        int listH = Math.max(60, h - 84);
        int rowStep = 36;
        int vis = Math.max(1, listH / rowStep);
        int scrollOff = ui.registerScrollRegion("tc4_infusion_list", x + 12, listY, leftW - 24, listH, filtered.size(), vis);
        int rowW = filtered.size() > vis ? (leftW - 36) : (leftW - 28);
        int drawY = listY;
        for (int i = scrollOff; i < Math.min(filtered.size(), scrollOff + vis); i++) {
            final ThaumcraftMagicBridge.InfusionRecipeInfo r = filtered.get(i);
            boolean sel = r.id.equals(tc4SelectedInfusionId);
            boolean hov = mx >= x + 14 && mx < x + 14 + rowW && my >= drawY && my < drawY + rowStep - 3;
            ui.drawRow(x + 14, drawY, rowW, rowStep - 3, sel, hov);
            fReg.draw(fReg.trim(r.output.displayName, rowW - 18), x + 22, drawY + 3, sel ? pal.trmAccentText() : pal.ink);
            fSub.draw(fSub.trim(r.centralInput.displayName + " +" + r.components.size() + " · " + r.aspectsSummary(), rowW - 18),
                    x + 22, drawY + 18, pal.muted);
            if (order == null) ui.addHit(x + 14, drawY, rowW, rowStep - 3, () -> tc4SelectedInfusionId = r.id);
            drawY += rowStep;
        }
        ui.drawThinScrollBar(x + leftW - 14, listY + 2, listH - 4, scrollOff, vis, filtered.size());
        if (filtered.isEmpty()) {
            fSub.draw(fSub.trim(!ts.available
                    ? RtsI18n.zhEn("未安装神秘时代 4", "Thaumcraft 4 missing")
                    : RtsI18n.zhEn("未找到符合条件的已解锁注魔配方", "No unlocked infusion recipes found"), leftW - 32),
                    x + 18, listY + 8, pal.muted);
        }

        // 右侧：矩阵选择、数量与状态控制
        ui.drawCard(rightX, y, rightW, h, false);
        fBold.draw(RtsI18n.zhEn("注魔控制", "Infusion Controls"), rightX + 14, y + 12, pal.ink);
        String chipText = ts.infusionActive ? RtsI18n.zhEn("运行中", "Running")
                : ts.infusionPaused ? RtsI18n.zhEn("已暂停", "Paused")
                : RtsI18n.zhEn("空闲", "Idle");
        int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11f).width(chipText)) + 16;
        ui.drawChip(fr, rightX + rightW - 14 - chipW, y + 9, chipText,
                ts.infusionActive ? "accent" : (ts.infusionPaused ? "warn" : "muted"));
        if (order != null) {
            var task = new MagicProgress(order,
                    ts.infusionStatus, ts.infusionCompleted, ts.infusionTarget, ts.infusionPaused, () -> {
                toast.accept((ts.infusionPaused ? tc4.resumeInfusion() : tc4.pauseInfusion()).message);
                lastTc4CacheMs = 0L;
            }, () -> {
                toast.accept(tc4.stopInfusion().message);
                lastTc4CacheMs = 0L;
            });
            renderMagicProgress(ui, rightX, y, rightW, h, mx, my, task, null, toast);
            return;
        }

        int infoY = y + 40;
        if (selected != null) {
            String infFeedKey = selected.id + "@" + tc4SelectedMatrixPos;
            if (!infFeedKey.equals(cachedInfusionFeedKey) || (now - lastInfusionFeedPreviewMs) >= 1500L) {
                cachedInfusionFeedKey = infFeedKey;
                lastInfusionFeedPreviewMs = now;
                cachedInfusionFeedText = tc4.previewInfusionFeed(selected, tc4SelectedMatrixPos);
            }
            fReg.draw(fReg.trim(RtsI18n.zhEn("成品：", "Output: ") + selected.output.displayName, rightW - 28),
                    rightX + 14, infoY, pal.trmAccentText());
            fSub.draw(fSub.trim(RtsI18n.zhEn("中心：", "Center: ") + selected.centralInput.displayName
                    + RtsI18n.zhEn(" · 外围 ", " · Outer ") + selected.components.size()
                    + RtsI18n.zhEn(" 件 · 不稳 ", " · Instab ") + selected.instability, rightW - 28),
                    rightX + 14, infoY + 18, pal.muted);
            fSub.draw(fSub.trim(RtsI18n.zhEn("源质：", "Essentia: ") + selected.aspectsSummary(), rightW - 28),
                    rightX + 14, infoY + 34, pal.muted);
            if (!cachedInfusionFeedText.isEmpty()) {
                fSub.draw(fSub.trim(cachedInfusionFeedText, rightW - 28), rightX + 14, infoY + 50, pal.trmWarn());
            }
        } else {
            cachedInfusionFeedText = "";
            fSub.draw(RtsI18n.zhEn("当前无匹配的注魔配方", "No matching infusion recipe"), rightX + 14, infoY, pal.muted);
        }

        int dropY = infoY + 70;
        if (tc4SelectedMatrixPos == null && !cachedMatrices.isEmpty()) {
            tc4SelectedMatrixPos = cachedMatrices.get(0).pos;
        }
        int foundMatrixIdx = -1;
        for (int i = 0; i < cachedMatrices.size(); i++) {
            if (cachedMatrices.get(i).pos.equals(tc4SelectedMatrixPos)) {
                foundMatrixIdx = i;
                break;
            }
        }
        boolean matrixSelectionInvalid = tc4SelectedMatrixPos != null && foundMatrixIdx < 0;
        String[] matrixLabels;
        int mIdx;
        if (matrixSelectionInvalid) {
            matrixLabels = new String[1 + cachedMatrices.size()];
            matrixLabels[0] = RtsI18n.zhEn("⚠ 已失效/禁用: ", "⚠ Unavailable: ") + tc4SelectedMatrixPos;
            for (int i = 0; i < cachedMatrices.size(); i++) {
                ThaumcraftMagicBridge.MatrixSnapshot m = cachedMatrices.get(i);
                matrixLabels[1 + i] = m.pos + (m.crafting ? " [注魔中]" : (m.active ? " [就绪]" : " [未激活]"));
            }
            mIdx = 0;
        } else if (cachedMatrices.isEmpty()) {
            matrixLabels = new String[]{ RtsI18n.zhEn("未扫描到可用注魔矩阵", "No permitted matrix found") };
            mIdx = 0;
        } else {
            matrixLabels = new String[cachedMatrices.size()];
            for (int i = 0; i < cachedMatrices.size(); i++) {
                ThaumcraftMagicBridge.MatrixSnapshot m = cachedMatrices.get(i);
                matrixLabels[i] = m.pos + (m.crafting ? " [注魔中]" : (m.active ? " [就绪]" : " [未激活]"));
            }
            mIdx = Math.max(0, foundMatrixIdx);
        }
        final boolean matrixHasStaleHeader = matrixSelectionInvalid;
        ui.drawDropdown("tc4_matrix_drop", rightX + 14, dropY, rightW - 28, 28,
                matrixLabels[mIdx], matrixLabels, mIdx, mx, my, idx -> {
                    int actual = matrixHasStaleHeader ? (idx - 1) : idx;
                    if (actual >= 0 && actual < cachedMatrices.size()) {
                        tc4SelectedMatrixPos = cachedMatrices.get(actual).pos;
                    }
                });

        int cntY = dropY + 38;
        fSub.draw(RtsI18n.zhEn("注魔次数：", "Infusion count: ") + tc4InfusionCount, rightX + 14, cntY, pal.ink);
        ui.drawSlider("tc4_infusion_cnt", rightX + 14, cntY + 16, rightW - 28, 1, 32, tc4InfusionCount,
                v -> tc4InfusionCount = Math.max(1, (int) Math.round(v)));

        int stY = cntY + 46;
        String stText = matrixSelectionInvalid
                ? RtsI18n.zhEn("已选注魔矩阵已失效或无权限，请在下拉框显式重选可用矩阵（不会自动切换）。",
                        "Selected infusion matrix is unavailable or denied; pick another explicitly.")
                : (ts.infusionStatus.isEmpty()
                        ? RtsI18n.zhEn("按用料设置蒸馏并搬运源质罐，摆放材料，启动注魔后收货。",
                                "Distill selected materials, move jars, fill pedestals, start infusion and collect.")
                        : ts.infusionStatus);
        int stColor = matrixSelectionInvalid ? pal.trmDanger() : pal.muted;
        for (String ln : fSub.wrap(stText, rightW - 28, 3)) {
            fSub.draw(ln, rightX + 14, stY, stColor);
            stY += 15;
        }

        var chosenRec = selected;
        boolean canStart = chosenRec != null && tc4SelectedMatrixPos != null && !matrixSelectionInvalid;
        ui.drawIconTextButton(rightX + 14, y + h - 42, rightW - 28, 30, RtsIcons.Icon.PLAY,
                RtsI18n.zhEn("开始注魔", "Start"), canStart ? "primary" : "ghost", mx, my, () -> {
            if (!canStart) {
                toast.accept(chosenRec == null ? RtsI18n.zhEn("请选择可用配方", "Choose an available recipe")
                        : RtsI18n.zhEn("请先选择工作范围内的可用设备", "Select an available station in the work area"));
                return;
            }
            UiActionResult result = tc4.startInfusion(chosenRec, tc4InfusionCount, tc4SelectedMatrixPos);
            if (result.ok) {
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已开始自动注魔", "Infusion Started"),
                        chosenRec.output.displayName, "ok");
            }
            toast.accept(result.message);
            lastTc4CacheMs = 0L;
        }, null);
    }

    private void renderBloodMagicTab(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                                     final Consumer<String> toast) {
        final BloodMagicUiApi bm = RtsUiApi.bloodMagic();
        long now = System.currentTimeMillis();
        if (cachedBmStatus == null || (now - lastBmCacheMs) >= 200L) {
            lastBmCacheMs = now;
            cachedBmStatus = bm.getStatus();
        }
        if (lastBmCatalogMs == 0L || (now - lastBmCatalogMs) >= 1500L) {
            lastBmCatalogMs = now;
            cachedBmRecipes = bm.getRecipes();
            cachedBmAltars = bm.scanNearbyAltars();
        }
        BloodMagicUiApi.StatusSnapshot bs = cachedBmStatus;
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        int leftW = (int) (w * 0.52);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // 左侧：血祭坛公开配方列表
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw(RtsI18n.zhEn("血祭坛配方", "Blood Altar Recipes"), x + 14, y + 12, pal.ink);
        inBmSearch.onChange = () -> ui.setScrollOffset("bm_recipe_list", 0);
        ui.drawTextInputWithIcon(inBmSearch, x + 14, y + 38, leftW - 28, 28, RtsIcons.Icon.SEARCH);

        String q = inBmSearch.value.trim().toLowerCase(Locale.ROOT);
        List<BloodMagicBridge.AltarRecipeInfo> filtered = new ArrayList<>();
        for (BloodMagicBridge.AltarRecipeInfo r : cachedBmRecipes) {
            if (!q.isEmpty()) {
                boolean hit = r.output.displayName.toLowerCase(Locale.ROOT).contains(q)
                        || r.input.displayName.toLowerCase(Locale.ROOT).contains(q)
                        || r.output.registryId.toLowerCase(Locale.ROOT).contains(q);
                if (!hit) continue;
            }
            filtered.add(r);
        }
        List<String> filteredBmIds = new ArrayList<>(filtered.size());
        for (BloodMagicBridge.AltarRecipeInfo r : filtered) filteredBmIds.add(r.id);
        var order = bm.activeOrder();
        bmSelectedRecipeId = selectMagicRecipe(ui, "bm_recipe_list",
                filteredBmIds, bmSelectedRecipeId, order);
        BloodMagicBridge.AltarRecipeInfo selected = null;
        for (BloodMagicBridge.AltarRecipeInfo r : filtered) {
            if (r.id.equals(bmSelectedRecipeId)) {
                selected = r;
                break;
            }
        }

        int listY = y + 72;
        int listH = Math.max(60, h - 84);
        int rowStep = 36;
        int vis = Math.max(1, listH / rowStep);
        int scrollOff = ui.registerScrollRegion("bm_recipe_list", x + 12, listY, leftW - 24, listH, filtered.size(), vis);
        int rowW = filtered.size() > vis ? (leftW - 36) : (leftW - 28);
        int drawY = listY;
        for (int i = scrollOff; i < Math.min(filtered.size(), scrollOff + vis); i++) {
            final BloodMagicBridge.AltarRecipeInfo r = filtered.get(i);
            boolean sel = r.id.equals(bmSelectedRecipeId);
            boolean hov = mx >= x + 14 && mx < x + 14 + rowW && my >= drawY && my < drawY + rowStep - 3;
            ui.drawRow(x + 14, drawY, rowW, rowStep - 3, sel, hov);
            fReg.draw(fReg.trim(r.output.displayName, rowW - 18), x + 22, drawY + 3, sel ? pal.trmAccentText() : pal.ink);
            fSub.draw(fSub.trim(r.input.displayName + " · T" + r.minTier + " · " + r.liquidRequired + " LP", rowW - 18),
                    x + 22, drawY + 18, pal.muted);
            if (order == null) ui.addHit(x + 14, drawY, rowW, rowStep - 3, () -> bmSelectedRecipeId = r.id);
            drawY += rowStep;
        }
        ui.drawThinScrollBar(x + leftW - 14, listY + 2, listH - 4, scrollOff, vis, filtered.size());
        if (filtered.isEmpty()) {
            fSub.draw(fSub.trim(!bs.available
                    ? RtsI18n.zhEn("未安装血魔法（Blood Magic）", "Blood Magic mod is missing")
                    : RtsI18n.zhEn("未找到符合条件的血祭坛配方", "No matching Blood Altar recipes"), leftW - 32),
                    x + 18, listY + 8, pal.muted);
        }

        // 右侧：祭坛选择、数量、显式献血安全选项与启停
        ui.drawCard(rightX, y, rightW, h, false);
        fBold.draw(RtsI18n.zhEn("血祭坛控制", "Blood Altar Controls"), rightX + 14, y + 12, pal.ink);
        String chipText = bs.active ? RtsI18n.zhEn("运行中", "Running")
                : bs.paused ? RtsI18n.zhEn("已暂停", "Paused")
                : RtsI18n.zhEn("空闲", "Idle");
        int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11f).width(chipText)) + 16;
        ui.drawChip(fr, rightX + rightW - 14 - chipW, y + 9, chipText,
                bs.active ? "accent" : (bs.paused ? "warn" : "muted"));
        if (order != null) {
            var task = new MagicProgress(order,
                    bs.statusText, bs.completedCount, bs.targetCount, bs.paused, () -> {
                toast.accept((bs.paused ? bm.resume() : bm.pause()).message);
                lastBmCacheMs = 0L;
            }, () -> {
                toast.accept(bm.stop().message);
                lastBmCacheMs = 0L;
            });
            renderMagicProgress(ui, rightX, y, rightW, h, mx, my, task, bs, toast);
            return;
        }

        int infoY = y + 38;
        if (selected != null) {
            fReg.draw(fReg.trim(selected.input.displayName + " -> " + selected.output.displayName, rightW - 28),
                    rightX + 14, infoY, pal.trmAccentText());
            fSub.draw(fSub.trim("T" + selected.minTier + " · " + selected.liquidRequired + " LP", rightW - 28),
                    rightX + 14, infoY + 17, pal.muted);
        } else {
            fSub.draw(RtsI18n.zhEn("当前无匹配的血祭坛配方", "No matching Blood Altar recipe"), rightX + 14, infoY, pal.muted);
        }

        int dropY = infoY + 38;
        if (bmSelectedAltarPos == null && !cachedBmAltars.isEmpty()) {
            bmSelectedAltarPos = cachedBmAltars.get(0).pos;
        }
        int foundAltarIdx = -1;
        for (int i = 0; i < cachedBmAltars.size(); i++) {
            if (cachedBmAltars.get(i).pos.equals(bmSelectedAltarPos)) {
                foundAltarIdx = i;
                break;
            }
        }
        boolean altarSelectionInvalid = bmSelectedAltarPos != null && foundAltarIdx < 0;
        String[] altarLabels;
        int aIdx;
        if (altarSelectionInvalid) {
            altarLabels = new String[1 + cachedBmAltars.size()];
            altarLabels[0] = RtsI18n.zhEn("⚠ 已失效/禁用: ", "⚠ Unavailable: ") + bmSelectedAltarPos;
            for (int i = 0; i < cachedBmAltars.size(); i++) {
                BloodMagicBridge.AltarSnapshot a = cachedBmAltars.get(i);
                altarLabels[1 + i] = a.pos + " (T" + a.displayTier() + " · " + a.currentBlood + "/" + a.capacity + " LP)";
            }
            aIdx = 0;
        } else if (cachedBmAltars.isEmpty()) {
            altarLabels = new String[]{ RtsI18n.zhEn("未扫描到可用血祭坛", "No permitted Blood Altar found") };
            aIdx = 0;
        } else {
            altarLabels = new String[cachedBmAltars.size()];
            for (int i = 0; i < cachedBmAltars.size(); i++) {
                BloodMagicBridge.AltarSnapshot a = cachedBmAltars.get(i);
                altarLabels[i] = a.pos + " (T" + a.displayTier() + " · " + a.currentBlood + "/" + a.capacity + " LP)";
            }
            aIdx = Math.max(0, foundAltarIdx);
        }
        final boolean altarHasStaleHeader = altarSelectionInvalid;
        ui.drawDropdown("bm_altar_drop", rightX + 14, dropY, rightW - 28, 28,
                altarLabels[aIdx], altarLabels, aIdx, mx, my, idx -> {
                    int actual = altarHasStaleHeader ? (idx - 1) : idx;
                    if (actual >= 0 && actual < cachedBmAltars.size()) {
                        bmSelectedAltarPos = cachedBmAltars.get(actual).pos;
                    }
                });

        int cntY = dropY + 34;
        fSub.draw(RtsI18n.zhEn("合成数量：", "Craft count: ") + bmTargetCount, rightX + 14, cntY, pal.ink);
        ui.drawSlider("bm_count_slider", rightX + 14, cntY + 15, rightW - 28, 1, 64, bmTargetCount,
                v -> bmTargetCount = Math.max(1, (int) Math.round(v)));

        // 显式自动献血开关 + 回满等待 + 安全血量底线
        int optY = cntY + 42;
        fReg.draw(RtsI18n.zhEn("允许自动献血（显式开启）", "Enable Auto Self-Sacrifice"), rightX + 14, optY + 2,
                bmAllowSelfSacrifice ? pal.trmWarn() : pal.ink);
        ui.drawSwitch("bm_self_sac", rightX + rightW - 52, optY, bmAllowSelfSacrifice,
                () -> bmAllowSelfSacrifice = !bmAllowSelfSacrifice);

        int fullY = optY + 26;
        fSub.draw(RtsI18n.zhEn("血量触底后等待回满再献血", "Wait for full HP before next cut"), rightX + 14, fullY + 3, pal.muted);
        ui.drawSwitch("bm_wait_full", rightX + rightW - 52, fullY, bmWaitForFullHealth,
                () -> bmWaitForFullHealth = !bmWaitForFullHealth);

        int hpY = fullY + 26;
        fSub.draw(RtsI18n.zhEn("最低安全血量：", "Safe HP floor: ") + String.format("%.0f HP (%.1f ❤)", bmMinSafeHealth, bmMinSafeHealth / 2f),
                rightX + 14, hpY, pal.ink);
        ui.drawSlider("bm_safe_hp", rightX + 14, hpY + 15, rightW - 28, 4, 18, bmMinSafeHealth,
                v -> bmMinSafeHealth = (float) Math.max(4.0, Math.round(v)));

        int stY = hpY + 40;
        String stText = altarSelectionInvalid
                ? RtsI18n.zhEn("已选血祭坛已失效或无权限，请在下拉框显式重选可用祭坛（不会自动切换）。",
                        "Selected Blood Altar is unavailable or denied; pick another explicitly.")
                : (bs.statusText.isEmpty()
                        ? RtsI18n.zhEn("检测到敌对怪、意外掉血或饥饿不足时将立即安全中止。",
                                "Aborts on hostiles, unexpected damage, or low food.")
                        : bs.statusText);
        int stColor = altarSelectionInvalid ? pal.trmDanger() : pal.muted;
        for (String ln : fSub.wrap(stText, rightW - 28, 2)) {
            fSub.draw(ln, rightX + 14, stY, stColor);
            stY += 14;
        }

        var chosenRec = selected;
        boolean canStart = chosenRec != null && bmSelectedAltarPos != null && !altarSelectionInvalid;
        ui.drawIconTextButton(rightX + 14, y + h - 42, rightW - 28, 30, RtsIcons.Icon.PLAY,
                RtsI18n.zhEn("开始", "Start"), canStart ? "primary" : "ghost", mx, my, () -> {
            if (!canStart) {
                toast.accept(chosenRec == null ? RtsI18n.zhEn("请选择可用配方", "Choose an available recipe")
                        : RtsI18n.zhEn("请先选择工作范围内的可用设备", "Select an available station in the work area"));
                return;
            }
            UiActionResult result = bm.start(chosenRec, bmTargetCount, bmSelectedAltarPos,
                    bmAllowSelfSacrifice, bmMinSafeHealth, bmWaitForFullHealth);
            if (result.ok) {
                bmAllowSelfSacrifice = false;
                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("已开始血祭坛合成", "Blood Altar Started"),
                        chosenRec.output.displayName, "ok");
            }
            toast.accept(result.message);
            lastBmCacheMs = 0L;
        }, null);
    }

    // =========================================================================
    //  路由 8：世界探索
    // =========================================================================

    private void drawExplorationTabs(LiquidWidgets ui, int x, int y, int w, int mx, int my) {
        String[] labels = {
                RtsI18n.zhEn("矿脉", "Veins"), RtsI18n.zhEn("油田", "Oil"),
                RtsI18n.zhEn("坐标寻路", "Coordinates"), RtsI18n.zhEn("地表石油", "Oil pools"),
                RtsI18n.zhEn("结构", "Structures"),
                RtsI18n.zhEn("群系", "Biomes"), RtsI18n.zhEn("种子反推", "Seed"),
                RtsI18n.zhEn("透视设置", "Highlights")
        };
        var keys = ExplorationPreferences.TABS;
        int selected = Math.max(0, keys.indexOf(oreTab));
        IntConsumer select = i -> {
            oreTab = keys.get(i);
            if (ExplorationPreferences.COORDINATES.equals(oreTab)) ui.setFocusedInputId(inWalkCoords.id);
        };
        ui.drawTabs("oresim_main_tabs", x, y, w, 32, labels, selected, mx, my, select, true);
    }

    private void drawCoordinateNavigation(LiquidWidgets ui, int x, int y, int w, int mx, int my, Consumer<String> toast) {
        var nav = RtsUiApi.world();
        var feet = nav.getPlayerFeet();
        var destination = parsePos(inWalkCoords.value, null);
        var looked = nav.getLookedBlockPos();
        var pal = CommanderSkin.palette();
        var title = RtsTrueTypeFont.bold(13.5f);
        var small = RtsTrueTypeFont.regular(12);
        ui.drawCard(x, y, w, 112, false);
        String position = feet == null ? RtsI18n.zhEn("未进入世界", "Not in world")
                : RtsI18n.zhEn("玩家坐标 ", "Position ") + feet + RtsI18n.zhEn(" · 维度 ", " · Dimension ") + nav.getCurrentDimensionId();
        title.draw(title.trim(position, w - 32), x + 16, y + 13, pal.ink);
        inWalkCoords.onEnter = () -> {
            BlockPos3 target = parsePos(inWalkCoords.value, null);
            if (target == null) {
                toast.accept(RtsI18n.zhEn("请输入坐标 x, y, z", "Enter coordinates as x, y, z"));
                ui.setFocusedInputId(inWalkCoords.id);
                return;
            }
            ui.setFocusedInputId(null);
            toast.accept(nav.walkTo(target, 1).message);
        };
        int button = w >= 340 ? 86 : 32;
        ui.drawTextInputWithIcon(inWalkCoords, x + 16, y + 40, w - 40 - button, 32, RtsIcons.Icon.WORLD);
        if (ui.drawIconTextButton(x + w - 16 - button, y + 40, button, 32, RtsIcons.Icon.NAVIGATE,
                button > 32 ? RtsI18n.zhEn("前往", "Go") : "", "primary", mx, my, inWalkCoords.onEnter, null)) {
            ui.deferTooltip(RtsI18n.zhEn("前往坐标 [Enter]", "Navigate [Enter]"), mx, my);
        }
        String distance = destination != null && feet != null
                ? RtsI18n.zhEn("直线距离 ", "Distance ") + Math.round(destination.dist(feet)) + " m" : "";
        String hint = looked != null ? RtsI18n.zhEn("准星所指 ", "Looking at ") + looked
                : RtsI18n.zhEn("输入坐标后按回车前往", "Press Enter to navigate");
        float width = small.width(distance);
        small.draw(small.trim(hint, Math.max(0, w - 44 - width)), x + 16, y + 83, pal.muted);
        if (!distance.isEmpty()) small.draw(distance, x + w - 16 - width, y + 83, pal.accent);
    }

    void renderOreSim(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                      int scroll, final Consumer<String> toast) {
        syncLanguageState();
        int ty = y + 36;
        int by = ty + 42;
        drawExplorationTabs(ui, x, ty, w, mx, my);
        if (ExplorationPreferences.SURFACE_OIL.equals(oreTab)) {
            drawHeading(ui, RtsI18n.zhEn("世界探索", "Exploration"), x, y, w, mx, my);
            surfaceOilPage.draw(ui, MiningManager.get().surfaceOil(), x, by, w, y + h - by, mx, my, toast);
            return;
        }
        if (ExplorationPreferences.COORDINATES.equals(oreTab)) {
            drawHeading(ui, RtsI18n.zhEn("世界探索", "Exploration"), x, y, w, mx, my);
            drawCoordinateNavigation(ui, x, by, w, mx, my, toast);
            return;
        }
        final OreSimUiApi ore = RtsUiApi.oresim();
        long now = System.currentTimeMillis();
        MiningManager manager = MiningManager.get();
        if (oreSeedRevision != manager.getSeedRevision()) {
            oreSeedRevision = manager.getSeedRevision();
            cachedOreSimStatus = null;
            cachedSeedCrackerSnap = null;
            cachedVeinsKey = cachedOilsKey = "";
            if (oreScope != manager.getSeedCracker()) {
                oreScope = manager.getSeedCracker();
                crackerObsTab = "structures";
                inOreSeed.value = inStructCx.value = inStructCz.value = "";
                ui.setScrollOffset("cracker_obs", 0);
            }
        }
        if (cachedOreSimStatus == null || (now - lastOreStatusMs) >= 150L) {
            lastOreStatusMs = now;
            cachedOreSimStatus = ore.getStatus();
        }
        // 仅在切换到 "cracker" 子标签页时才轮询开销较大的 SeedCracker 观测与核验快照。
        if ("cracker".equals(oreTab) && (cachedSeedCrackerSnap == null || (now - lastSeedCrackerMs) >= 150L)) {
            lastSeedCrackerMs = now;
            cachedSeedCrackerSnap = ore.getSeedCrackerStatus();
        }
        final OreSimUiApi.OreSimStatusSnapshot st = cachedOreSimStatus;
        final OreSimUiApi.SeedCrackerSnapshot sc = cachedSeedCrackerSnap;
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        String state = st.predictionBlocked ? RtsI18n.zhEn("核对失败，预测已暂停", "Check failed. Prediction paused")
                : !st.hasSeed ? RtsI18n.zhEn("未设置种子", "No seed")
                : st.seedSource == MiningManager.SeedSource.OVERWORLD_ORES
                ? (st.evidence.supportsSeed() ? RtsI18n.zhEn("主世界 S48 · 已核对", "Overworld S48 · Checked")
                : RtsI18n.zhEn("主世界 S48 · 待核对", "Overworld S48 · Unverified"))
                : st.seedSource.oreOnly() ? RtsI18n.zhEn("S48 · 矿脉预测", "S48 · Ores")
                : RtsI18n.zhEn("种子已设置", "Seed set");
        String badgeTone = !st.hasSeed || st.predictionBlocked || st.seedSource.oreOnly() ? "warn" : "ok";
        int badgeW = (int) Math.ceil(RtsTrueTypeFont.bold(11f).width(state)) + 16;
        int badgeX = x + w - badgeW;
        drawHeading(ui, RtsI18n.zhEn("世界探索", "Exploration"), x, y, w - badgeW - 12, mx, my);
        ui.drawChip(fr, badgeX, y + 2, state, badgeTone);
        if (mx >= badgeX && mx < x + w && my >= y && my < y + 26) {
            String source = formatSeedSourceLabel(st.seedSource) + (st.hasSeed ? " " + st.activeSeed : "");
            ui.deferTooltip(source, terrainLabel(st), mx, my);
        }

        int bh = Math.max(160, (y + h) - by);
        String effOreQuery = ("oil".equals(oreTab) ? inOilQuery : inOreQuery).value.trim();
        if (effOreQuery.isEmpty() && activeGlobalFilter != null && !activeGlobalFilter.trim().isEmpty()) {
            effOreQuery = activeGlobalFilter.trim();
        }
        final String queryFinal = effOreQuery;
        String activeLang = RtsI18n.activeLanguageCode();

        if ("veins".equals(oreTab)) {
            ui.drawTextInputWithIcon(inOreQuery, x, by, w - 120, 32, RtsIcons.Icon.SEARCH);
            ui.icon(x + w - 112, by, 32, RtsIcons.Icon.FOLDER, "ghost",
                    RtsI18n.zhEn("读取单人存档种子", "Read singleplayer seed"), mx, my, new Runnable() {
                @Override
                public void run() {
                    boolean ok = ore.tryAutoDetectSingleplayerSeed();
                    lastOreStatusMs = 0L;
                    lastVeinsQueryMs = 0L;
                    lastOilsQueryMs = 0L;
                    toast.accept(ok
                            ? RtsI18n.zhEn("已自动读取单人存档 64 位种子", "Loaded 64-bit world seed from singleplayer save")
                            : RtsI18n.zhEn("未找到本维度的本地种子，请前往「种子反推」", "No local seed for this dimension · Open Seed Recovery"));
                }
            });
            ui.icon(x + w - 72, by, 32, RtsIcons.Icon.ORESIM, "ghost",
                    RtsI18n.zhEn("种子反推", "Recover seed"), mx, my, () -> oreTab = "cracker");
            ui.icon(x + w - 32, by, 32, RtsIcons.Icon.STOP, "danger",
                    RtsI18n.zhEn("停止采矿", "Stop mining"), mx, my, new Runnable() {
                @Override public void run() {
                    ore.stopMiner();
                    lastOreStatusMs = 0L;
                    toast.accept(RtsI18n.zhEn("已停止采矿", "Mining stopped"));
                }
            });

            BlockPos3 oreFeet = RtsUiApi.world().getPlayerFeet();
            int pcx = oreFeet != null ? (oreFeet.x >> 4) : 0;
            int pcz = oreFeet != null ? (oreFeet.z >> 4) : 0;
            String vKey = activeLang + "|" + st.dimensionId + "|" + st.hasSeed + "|" + st.activeSeed + "|" + oreRadiusChunks + "|" + pcx + "," + pcz + "|" + queryFinal;
            long oreNow = System.currentTimeMillis();
            long vTtl = cachedOreVeins.isEmpty() ? 300L : 1500L;
            if (!vKey.equals(cachedVeinsKey) || (oreNow - lastVeinsQueryMs) >= vTtl) {
                cachedVeinsKey = vKey;
                lastVeinsQueryMs = oreNow;
                cachedOreVeins = st.hasSeed ? ore.findNearestVeins(queryFinal, oreRadiusChunks, 48)
                        : Collections.<GtnhOreSimulator.VeinSearchResult>emptyList();
            }
            List<GtnhOreSimulator.VeinSearchResult> veins = cachedOreVeins;
            int switchY = by + 40;
            String fullLabel = RtsI18n.zhEn("背包满了也继续采矿", "Keep mining when full");
            fReg.draw(fullLabel, x + 8, switchY + 2, pal.ink);
            int switchX = x + (int) Math.ceil(fReg.width(fullLabel)) + 20;
            int statusW = w - (switchX - x) - 56;
            if (statusW > 36 && !st.minerStatus.isEmpty()) {
                fSub.draw(fSub.trim(st.minerStatus, statusW), switchX + 48, switchY + 3, pal.muted);
                if (mx >= switchX + 48 && mx < x + w && my >= switchY && my < switchY + 22)
                    ui.deferTooltip(st.minerStatus, mx, my);
            }
            ui.drawSwitch("miner_continue_when_full", switchX, switchY, RtsConfig.continueMiningWhenFull, () -> {
                RtsConfig.continueMiningWhenFull = !RtsConfig.continueMiningWhenFull;
                RtsConfig.save();
            });
            int listY = switchY + 30;
            int listH = Math.max(42, bh - 72);
            int rowStep = 42;
            int vis = Math.max(1, listH / rowStep);
            int vScroll = ui.registerScrollRegion("oresim_veins", x, listY, w, listH, veins.size(), vis);
            int rowW = veins.size() > vis ? (w - 8) : w;
            int ly = listY;
            for (int i = vScroll; i < veins.size() && ly + rowStep - 4 <= listY + listH; i++) {
                final GtnhOreSimulator.VeinSearchResult vp = veins.get(i);
                final int cx = vp.roll.oreseedX * 16 + 8;
                final int cz = vp.roll.oreseedZ * 16 + 8;
                final int cy = vp.roll.veinMinY + 3;
                ui.drawRow(x, ly, rowW, 38, false, false);
                fBold.draw(fBold.trim(vp.roll.vein.displayName + "  (" + Math.round(vp.distanceBlocks) + "m)", Math.max(60, rowW - 90)), x + 14, ly + 5, pal.ink);
                fSub.draw(fSub.trim(RtsI18n.zhEn("预计位置 (", "Estimate (") + cx + ", Y=" + cy + ", " + cz + ") · " + vp.roll.vein.summaryOres(), Math.max(60, rowW - 90)), x + 14, ly + 21, pal.muted);
                ui.icon(x + rowW - 68, ly + 5, 28, RtsIcons.Icon.WORLD, "text",
                        RtsI18n.zhEn("前往此处", "Navigate"), mx, my, new Runnable() {
                    @Override public void run() { toast.accept(RtsUiApi.world().walkTo(new BlockPos3(cx, cy, cz), 2).message); }
                });
                ui.icon(x + rowW - 34, ly + 5, 28, RtsIcons.Icon.PLAY, "text",
                        RtsI18n.zhEn("自动采矿", "Mine vein"), mx, my, new Runnable() {
                    @Override public void run() { lastOreStatusMs = 0L; toast.accept(ore.startMineVein(vp.roll, queryFinal).message); }
                });
                ly += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listY + 2, listH - 4, vScroll, vis, veins.size());
            if (veins.isEmpty()) {
                String message = st.predictionBlocked
                        ? RtsI18n.zhEn("地形或矿脉核对未通过，请在「种子反推」检查样本并重新扫描。",
                                "Terrain or veins disagree. Check the samples and rescan in Seed Recovery.")
                        : RtsI18n.zhEn("暂无匹配矿脉。请检查筛选条件或在「种子反推」中核对种子。",
                                "No matching veins. Check the filter or verify the seed in Seed Recovery.");
                List<String> eLines = fReg.wrap(message, Math.max(120, w - 32), 3);
                ui.drawCard(x, listY, w, Math.max(64, 22 + eLines.size() * 18), false);
                int ey = listY + 14;
                for (String ln : eLines) { fReg.draw(ln, x + 16, ey, pal.muted); ey += 18; }
            }
        } else if ("oil".equals(oreTab)) {
            int poolButton = w >= 300 ? 102 : 32;
            ui.drawTextInputWithIcon(inOilQuery, x, by, w - 46 - poolButton, 32, RtsIcons.Icon.SEARCH);
            if (ui.drawIconTextButton(x + w - 38 - poolButton, by, poolButton, 32, RtsIcons.Icon.FLUID,
                    poolButton > 32 ? RtsI18n.zhEn("地表石油", "Oil pools") : "", "outline", mx, my,
                    () -> oreTab = ExplorationPreferences.SURFACE_OIL, null))
                ui.deferTooltip(RtsI18n.zhEn("直接寻找地表油池，无需种子", "Find surface oil without a seed"), mx, my);
            ui.icon(x + w - 32, by, 32, RtsIcons.Icon.ORESIM, "ghost",
                    RtsI18n.zhEn("种子反推", "Recover seed"), mx, my, () -> oreTab = "cracker");

            BlockPos3 oilFeet = RtsUiApi.world().getPlayerFeet();
            int ocx = oilFeet != null ? (oilFeet.x >> 4) : 0;
            int ocz = oilFeet != null ? (oilFeet.z >> 4) : 0;
            String oKey = activeLang + "|" + st.dimensionId + "|" + st.hasSeed + "|" + st.seedSource + "|" + st.activeSeed + "|" + ocx + "," + ocz + "|" + queryFinal;
            long oilNow = System.currentTimeMillis();
            long oTtl = cachedOreOils.isEmpty() ? 300L : 1500L;
            if (!oKey.equals(cachedOilsKey) || (oilNow - lastOilsQueryMs) >= oTtl) {
                cachedOilsKey = oKey;
                lastOilsQueryMs = oilNow;
                cachedOreOils = st.hasSeed ? ore.findNearestOilFields(queryFinal, 4, 48)
                        : Collections.<GtnhOreSimulator.PredictedOilField>emptyList();
            }
            List<GtnhOreSimulator.PredictedOilField> oils = cachedOreOils;
            int listY = by + 40;
            int listH = Math.max(60, bh - 42);
            int rowStep = 42;
            int vis = Math.max(1, listH / rowStep);
            int oScroll = ui.registerScrollRegion("oresim_oils", x, listY, w, listH, oils.size(), vis);
            int rowW = oils.size() > vis ? (w - 8) : w;
            int ly = listY;
            for (int i = oScroll; i < oils.size() && ly + rowStep - 4 <= listY + listH; i++) {
                final GtnhOreSimulator.PredictedOilField oil = oils.get(i);
                final int ox = oil.chunkX * 16 + 8;
                final int oz = oil.chunkZ * 16 + 8;
                ui.drawRow(x, ly, rowW, 38, false, false);
                int oilTxtMax = Math.max(60, rowW - 56);
                fBold.draw(fBold.trim(oil.fluidDisplayName + " · " + oil.litersPerCycle + RtsI18n.zhEn(" L/次", " L/cycle"), oilTxtMax), x + 14, ly + 5, pal.ink);
                fSub.draw(fSub.trim(RtsI18n.zhEn(
                        "区块 (" + oil.chunkX + ", " + oil.chunkZ + ") · 坐标 (" + ox + ", " + oz + ")",
                        "Chunk (" + oil.chunkX + ", " + oil.chunkZ + ") · Pos (" + ox + ", " + oz + ")"), oilTxtMax), x + 14, ly + 21, pal.muted);
                ui.icon(x + rowW - 34, ly + 5, 28, RtsIcons.Icon.WORLD, "text",
                        RtsI18n.zhEn("前往油田附近的安全地面", "Navigate to safe ground near the oilfield"), mx, my, new Runnable() {
                    @Override public void run() { toast.accept(RtsUiApi.world().walkToGround(ox, oz, 2).message); }
                });
                ly += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listY + 2, listH - 4, oScroll, vis, oils.size());
            if (oils.isEmpty()) {
                String emptyOilMessage = st.predictionBlocked
                        ? RtsI18n.zhEn("种子核对未通过，油田预测已暂停。", "Seed check failed. Oil predictions paused.")
                        : st.seedSource.oreOnly()
                        ? RtsI18n.zhEn("油田预测需要完整种子。请在「种子反推」里应用完整种子。若旧记录就是完整种子，重新应用一次即可。",
                                "Oil needs a full seed. Apply the full seed in Seed Recovery. If the old value is complete, reapply it once.")
                        : RtsI18n.zhEn("暂无匹配油田。请检查搜索条件及世界种子。",
                                "No matching oilfields. Check the filter and the world seed.");
                List<String> eLines = fReg.wrap(emptyOilMessage,
                        Math.max(120, w - 32), 2);
                ui.drawCard(x, listY, w, Math.max(60, 22 + eLines.size() * 18), false);
                int ey = listY + 16;
                for (String ln : eLines) { fReg.draw(ln, x + 16, ey, pal.muted); ey += 18; }
            }
        } else if ("structures".equals(oreTab) || "biomes".equals(oreTab)) {
            exploration.draw(ui, "biomes".equals(oreTab), x, by, w, bh, mx, my, toast);
        } else if ("cracker".equals(oreTab)) {
            OreSimUiApi.SeedCrackerSnapshot liveSc = sc != null ? sc : ore.getSeedCrackerStatus();
            renderSeedCrackerTab(fr, ui, ore, st, liveSc, x, by, w, bh, mx, my, toast);
        } else {
            renderOreEspTab(fr, ui, ore, st, x, by, w, bh, mx, my, toast);
        }
    }

    private static String terrainLabel(OreSimUiApi.OreSimStatusSnapshot st) {
        if (st.dimensionId != 0) return st.dimensionName + " (DIM " + st.dimensionId + ")"
                + RtsI18n.zhEn(" · 独立种子", " · Independent seed");
        TerrainProfile t = st.terrain;
        String type = switch (t.declared()) {
            case VANILLA -> RtsI18n.zhEn("原版", "Vanilla");
            case UNKNOWN -> RtsI18n.zhEn("主世界待识别", "Overworld unknown");
            case OTHER -> RtsI18n.zhEn("自定义地形", "Custom terrain");
            default -> t.declared().name();
        };
        if (t.conflict()) return type + RtsI18n.zhEn(" · 地形冲突", " · Terrain mismatch");
        if (t.confirmedRwgFamily()) return type + RtsI18n.zhEn(" · 群系吻合 ", " · Matching chunks ")
                + (t.rwgChunks() + t.rwg2Chunks());
        if (t.allowsVanillaCheck()) return type;
        return type + RtsI18n.zhEn(" · 待核对", " · Pending");
    }

    private void renderSeedCrackerTab(FontRenderer fr, LiquidWidgets ui, final OreSimUiApi ore,
                                      OreSimUiApi.OreSimStatusSnapshot st, OreSimUiApi.SeedCrackerSnapshot sc,
                                      int x, int y, int w, int h, int mx, int my, final Consumer<String> toast) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        RtsTrueTypeFont fMono = RtsTrueTypeFont.mono(11.5f, true);

        // 顶部通栏世界种子管理卡片（64 位完整种子 / 48 位底层状态 S48）
        int topH = 66;
        ui.drawCard(x, y, w, topH, false);
        String info = st.hasSeed ? formatSeedSourceLabel(st.seedSource) + " · " + terrainLabel(st) : terrainLabel(st);
        if (st.evidence.checked() > 0) {
            info += RtsI18n.zhEn(" · 矿脉吻合 ", " · Vein matches ") + st.evidence.matched() + "/" + st.evidence.checked();
            if (st.evidence.predictionRule() == PlacementRule.GT_284) {
                info += RtsI18n.zhEn(" · 2.8.4 全局矿池", " · 2.8.4 global pool");
            } else if (st.evidence.predictionRule() == PlacementRule.LEGACY_XOR) {
                info += RtsI18n.zhEn(" · 过渡版放矿", " · Transitional placement");
            }
        }
        info += st.predictionBlocked ? RtsI18n.zhEn(" · 请核对种子并重扫", " · Verify seed and rescan")
                : st.seedSource.oreOnly()
                ? RtsI18n.zhEn(" · S48 矿脉预测", " · S48 for ores") : "";
        fBold.draw(fBold.trim(info, w - 28), x + 14, y + 8, st.predictionBlocked ? pal.trmWarn() : pal.ink);
        int inputW = w - 28 - 3 * 34;
        inOreSeed.placeholder = !st.hasSeed ? RtsI18n.zhEn("完整种子或 S48=数值…", "World seed or S48=value…")
                : st.savedSeed ? RtsI18n.zhEn("已载入保存的种子，输入可更换…", "Saved seed loaded. Enter another to replace it…")
                : RtsI18n.zhEn("种子已载入，输入可更换…", "Seed loaded. Enter another to replace it…");
        ui.drawTextInputWithIcon(inOreSeed, x + 14, y + 29, inputW, 28, RtsIcons.Icon.ORESIM);
        int bx = x + 20 + inputW;
        ui.icon(bx, y + 29, 28, RtsIcons.Icon.CHECK, "primary", RtsI18n.zhEn("应用种子", "Apply seed"), mx, my, new Runnable() {
            @Override public void run() { lastOreStatusMs = 0L; lastVeinsQueryMs = 0L; lastOilsQueryMs = 0L; toast.accept(ore.parseAndApplySeed(inOreSeed.value, true).message); }
        });
        ui.icon(bx + 34, y + 29, 28, RtsIcons.Icon.FOLDER, "ghost",
                RtsI18n.zhEn("读取单人存档种子", "Read singleplayer seed"), mx, my, new Runnable() {
            @Override
            public void run() {
                boolean ok = ore.tryAutoDetectSingleplayerSeed();
                lastOreStatusMs = 0L;
                lastVeinsQueryMs = 0L;
                lastOilsQueryMs = 0L;
                toast.accept(ok
                        ? RtsI18n.zhEn("已自动读取单人存档种子", "Loaded world seed from singleplayer save")
                        : RtsI18n.zhEn("未找到本维度的本地种子，可手填或反推", "No local seed for this dimension. Enter one or use Seed Recovery."));
            }
        });
        ui.icon(bx + 68, y + 29, 28, RtsIcons.Icon.TRASH, "text",
                RtsI18n.zhEn("删除本维度保存的种子", "Forget this dimension’s seed"), mx, my, new Runnable() {
            @Override public void run() {
                ore.clearSeed();
                inOreSeed.value = "";
                lastOreStatusMs = 0L;
                lastVeinsQueryMs = 0L;
                lastOilsQueryMs = 0L;
                toast.accept(RtsI18n.zhEn("已清除本维度种子", "Cleared this dimension’s seed"));
            }
        });

        // 下方双栏 SeedCracker 工作区
        int bodyY = y + topH + 10;
        int bodyH = Math.max(180, h - topH - 10);
        int leftW = (int) (w * 0.52);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // 左侧区分启动条件、核验样本和正在执行的任务。
        ui.drawCard(x, bodyY, leftW, bodyH, false);
        boolean restored = st.savedSeed && st.hasSeed && !st.predictionBlocked && sc.status == GtnhSeedCracker.Status.IDLE;
        String stLabel = restored ? RtsI18n.zhEn("已保存", "Saved")
                : sc.pendingOreSeed != null ? RtsI18n.zhEn("待确认", "Review")
                : sc.status == GtnhSeedCracker.Status.IDLE
                ? (sc.canStartCrack ? RtsI18n.zhEn("可启动", "Ready") : RtsI18n.zhEn("暂不可用", "Not ready"))
                : formatCrackerStatusLabel(sc.status);
        String stTone = switch (sc.status) {
            case CRACKED -> "ok";
            case CRACKING_48, LIFTING_64, ORE_ONLY -> "accent";
            case IDLE -> restored || sc.canStartCrack ? "ok" : "warn";
            default -> "warn";
        };
        int stW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(stLabel)) + 16;
        fBold.draw(fBold.trim(RtsI18n.zhEn("种子反推", "Seed recovery"), Math.max(80, leftW - 36 - stW)), x + 14, bodyY + 10, pal.ink);
        ui.drawChip(fr, x + leftW - 14 - stW, bodyY + 8, stLabel, stTone);

        // 自动扫描开关行
        boolean compact = bodyH < 264;
        int asY = bodyY + 34;
        ui.drawRow(x + 14, asY, leftW - 28, 30, false, false);
        fReg.draw(fReg.trim(RtsI18n.zhEn("自动扫描附近区块", "Scan nearby chunks automatically"), leftW - 84), x + 22, asY + 7, pal.ink);
        ui.drawSwitch("seed_autoscan", x + leftW - 58, asY + 5, sc.autoScan, new Runnable() {
            @Override public void run() { ore.setAutoScanSeedFeatures(!sc.autoScan); }
        });

        int statY = asY + (compact ? 30 : 36);
        boolean geology = sc.originOres >= 0;
        String[][] stats = geology ? new String[][] {
                { RtsI18n.zhEn(leftW >= 270 ? "原点小矿" : "小矿", "Ores"), String.valueOf(sc.originOres) },
                { RtsI18n.zhEn("岩石", "Rocks"), String.valueOf(sc.rockSamples) },
                { RtsI18n.zhEn("油池", "Oil"), String.valueOf(sc.oilSprings.size()) },
                { RtsI18n.zhEn("结构", "Sites"), String.valueOf(sc.structures.size()) },
                { RtsI18n.zhEn("矿脉", "Veins"), String.valueOf(sc.usableVeins) }
        } : new String[][] {
                { RtsI18n.zhEn("有效结构", "Structures"), String.valueOf(sc.structures.size()) },
                { RtsI18n.zhEn("核验矿点", "Vein checks"), String.valueOf(sc.usableVeins) },
                { RtsI18n.zhEn("群系样本", "Biomes"), String.valueOf(sc.biomes.size()) }
        };
        int statW = (leftW - 28) / stats.length;
        for (int i = 0; i < stats.length; i++) {
            int sx = x + 14 + i * statW;
            fSub.drawCentered(fSub.trim(stats[i][0], statW - 4), sx + statW * 0.5, statY + 4, pal.muted);
            int color = !geology && i == 0 ? (sc.canStartCrack ? pal.trmOk() : pal.trmWarn()) : pal.ink;
            fMono.drawCentered(stats[i][1], sx + statW * 0.5, statY + 19, color);
        }
        int hintY = statY + (compact ? 38 : 44);
        int hintH = compact ? 23 : 34;
        if (!compact) ui.drawRow(x + 14, hintY, leftW - 28, hintH, false, false);
        boolean failed = sc.status == GtnhSeedCracker.Status.FAILED;
        String recoveryHint = restored
                ? (st.seedSource.oreOnly() ? RtsI18n.zhEn("已载入矿脉种子 S48=", "Loaded ore seed S48=")
                        : RtsI18n.zhEn("已载入世界种子 ", "Loaded world seed ")) + st.activeSeed
                : sc.status == GtnhSeedCracker.Status.IDLE ? sc.guidance : sc.statusDetail;
        fReg.draw(fReg.trim(recoveryHint, leftW - 44), x + 22, hintY + (compact ? 3 : 9),
                !failed && (restored || sc.canStartCrack || sc.running || sc.status == GtnhSeedCracker.Status.CRACKED)
                        ? pal.ink : pal.trmWarn());
        if (mx >= x + 14 && mx < x + leftW - 14 && my >= statY && my < hintY + hintH) {
            ui.deferTooltip(recoveryHint, geology ? RtsI18n.zhEnf(
                    "在 X=16、Z=16 附近采集原点小矿，也可扫描村庄或神殿。\n路过天然石油喷口时可补充样本，无需钻探地下油田。\n已记录 %d 个区块、%d 个群系样本。",
                    "Scan ores at X=16, Z=16 or survey villages and temples.\nSurface oil springs help check candidates. No drilling needed.\nRecorded %d chunks and %d biomes.",
                    sc.scannedChunks, sc.biomes.size()) : RtsI18n.zhEnf("已扫 %d 个区块。矿点只作核验，刷怪笼地牢不算有效结构。",
                    "Scanned %d chunks. Veins verify candidates. Spawner dungeons do not count.", sc.scannedChunks), mx, my);
        }

        int actY = hintY + hintH + (compact ? 2 : 8);
        ui.icon(x + 14, actY, 30, RtsIcons.Icon.SEARCH, "ghost", RtsI18n.zhEn("扫描 11×11 区块", "Scan 11×11 chunks"),
                mx, my, () -> toast.accept(ore.scanLoadedChunksNow(5).message));
        if (sc.running) {
            ui.icon(x + 50, actY, 30, RtsIcons.Icon.STOP, "danger", RtsI18n.zhEn("取消反推", "Cancel recovery"), mx, my, new Runnable() {
                @Override public void run() {
                    ore.cancelSeedCracker();
                    toast.accept(RtsI18n.zhEn("已取消种子反推", "Cancelled background seed cracking"));
                }
            });
        } else if (sc.canStartCrack) {
            ui.icon(x + 50, actY, 30, RtsIcons.Icon.PLAY, "primary", RtsI18n.zhEn("开始反推", "Recover seed"),
                    mx, my, () -> toast.accept(ore.startSeedCracker().message));
        } else {
            RtsIcons.draw(RtsIcons.Icon.PLAY, x + 65, actY + 15, 17, RtsTheme.withAlpha(pal.muted, 0.45f));
            if (mx >= x + 50 && mx < x + 80 && my >= actY && my < actY + 30) ui.deferTooltip(sc.guidance, mx, my);
        }
        if (sc.pendingOreSeed != null) {
            ui.drawIconTextButton(x + 86, actY, Math.max(24, Math.min(128, leftW - 136)), 30, null,
                    RtsI18n.zhEn("填入候选", "Use candidate"), "ghost", mx, my, () -> {
                        if (oreScope == MiningManager.get().getSeedCracker() && sc.pendingOreSeed.equals(oreScope.pendingOreSeed())) {
                            inOreSeed.value = "S48=" + sc.pendingOreSeed;
                            toast.accept(RtsI18n.zhEn("点上方的对勾检查并保存", "Click the checkmark to verify and save"));
                        }
                    }, null);
        }
        ui.icon(x + leftW - 44, actY, 30, RtsIcons.Icon.TRASH, "text",
                RtsI18n.zhEn("清除本维度样本", "Clear this dimension’s observations"), mx, my, new Runnable() {
            @Override public void run() {
                ore.resetSeedCracker();
                toast.accept(RtsI18n.zhEn("已清空本维度样本", "Reset this dimension’s observations"));
            }
        });

        // 求解进度与反推还原出的种子输出框
        int progY = actY + (compact ? 32 : 36);
        int progH = bodyY + bodyH - progY - 6;
        if (sc.running) {
            String progress = stLabel + "  " + Math.round(sc.progressFraction * 100.0) + "%";
            fReg.draw(fReg.trim(progress, leftW - 44), x + 22, progY + 3, pal.ink);
            ui.drawProgressBar(x + 22, progY + 20, leftW - 44, 6, sc.progressFraction, pal.accent);
        } else if (progH >= 16) {
            boolean idle = sc.status == GtnhSeedCracker.Status.IDLE;
            String detail = idle || sc.status == GtnhSeedCracker.Status.CRACKED || sc.status == GtnhSeedCracker.Status.ORE_ONLY
                    ? RtsI18n.zhEn("已扫区块 ", "Chunks ") + sc.scannedChunks + RtsI18n.zhEn(" · 刷怪笼地牢 ", " · Spawners ") + sc.dungeonCount
                    : failed ? RtsI18n.zhEn("样本已保留，可核对后重新反推。", "Samples kept. Check them and retry.") : sc.guidance;
            if (!sc.oilResult.isEmpty()) detail = sc.oilResult + " · " + detail;
            fSub.draw(fSub.trim(detail, leftW - 44), x + 22, progY + 3, idle ? pal.muted : pal.ink);
            if (sc.pendingOreSeed != null && progH >= 36)
                fMono.draw(fMono.trim("S48=" + sc.pendingOreSeed, leftW - 44), x + 22, progY + 20, pal.trmAccentText());
            if (mx >= x + 14 && mx < x + leftW - 14 && my >= progY && my < bodyY + bodyH) {
                ui.deferTooltip(stLabel, detail, mx, my);
            }
        }

        // ---- 右侧卡片：GTNH 结构区块手动录入 + 可滚动观测记录列表 ----
        ui.drawCard(rightX, bodyY, rightW, bodyH, false);
        fBold.draw(fBold.trim(RtsI18n.zhEn("结构所在区块", "Structure location"), rightW - 28), rightX + 14, bodyY + 10, pal.ink);

        final SeedObservations.StructureType[] sTypes = SeedObservations.StructureType.values();
        String[] sLabels = new String[sTypes.length];
        int sTypeIdx = 0;
        for (int i = 0; i < sTypes.length; i++) {
            sLabels[i] = sTypes[i].displayLabel();
            if (sTypes[i] == crackerStructType) sTypeIdx = i;
        }
        int r1Y = bodyY + 34;
        int remW = rightW - 28 - 28 - 15;
        int typeW = Math.max(48, Math.min(116, (int) (remW * 0.46)));
        int coordW = Math.max(26, (remW - typeW) / 2);
        ui.drawDropdown("cracker_struct_type", rightX + 14, r1Y, typeW, 28, sLabels[sTypeIdx], sLabels, sTypeIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { crackerStructType = sTypes[idx]; }
        });
        int cxX = rightX + 19 + typeW;
        ui.drawTextInput(fr, inStructCx, cxX, r1Y, coordW, 28);
        ui.drawTextInput(fr, inStructCz, cxX + coordW + 5, r1Y, coordW, 28);
        int addX = cxX + coordW * 2 + 10;
        ui.icon(addX, r1Y, 28, RtsIcons.Icon.PLUS, "primary", RtsI18n.zhEn("添加结构", "Add structure"), mx, my, new Runnable() {
            @Override
            public void run() {
                try {
                    int cxVal = Integer.parseInt(inStructCx.value.trim());
                    int czVal = Integer.parseInt(inStructCz.value.trim());
                    toast.accept(ore.addStructureObservation(crackerStructType, cxVal, czVal).message);
                } catch (NumberFormatException ex) {
                    toast.accept(RtsI18n.zhEn(
                            "请输入区块坐标 X 和 Z，方块坐标除以 16 后向下取整",
                            "Enter integer chunk coordinates cX and cZ (floor(block / 16))"));
                }
            }
        });

        // GTNH 区域网格偏移量实时校验提示（按所选结构类型的实际配置步长与 offsetRange 动态计算上限 maxOff）
        int valY = r1Y + 33;
        String valMsg;
        int valCol;
        SeedObservations.StructureObs cfgSample = MiningManager.get().getSeedCracker().getScanner().configuredStructure(crackerStructType, 0, 0);
        int maxOff = Math.max(0, cfgSample.offsetRange - 1);
        try {
            int cxVal = Integer.parseInt(inStructCx.value.trim());
            int czVal = Integer.parseInt(inStructCz.value.trim());
            SeedObservations.StructureObs probe = MiningManager.get().getSeedCracker().getScanner().configuredStructure(crackerStructType, cxVal, czVal);
            boolean ok = probe.isValidRegionOffset();
            valMsg = ok ? RtsI18n.zhEn("坐标有效", "Valid coordinates")
                    : RtsI18n.zhEn("偏移超出范围 0–" + maxOff, "Offset out of range 0–" + maxOff);
            valCol = ok ? pal.trmOk() : pal.trmDanger();
        } catch (Throwable ignored) {
            valMsg = RtsI18n.zhEn("输入区块坐标 X 和 Z", "Enter chunk coordinates cX and cZ");
            valCol = pal.muted;
        }
        fSub.draw(fSub.trim(valMsg, rightW - 28), rightX + 14, valY, valCol);

        // 地表油池只参与主世界反推。油田页仍使用完整种子预测地下资源。
        int segY = valY + 18;
        final String[] obsKeys = st.dimensionId == 0 ? new String[]{"structures", "veins", "biomes", "springs"}
                : new String[]{"structures", "veins", "biomes"};
        String[] obsLabels = new String[obsKeys.length];
        int[] counts = {sc.structures.size(), sc.gtnhVeins.size(), sc.biomes.size(), sc.oilSprings.size()};
        int room = (rightW - 32) / obsKeys.length - 12;
        int obsIdx = 0;
        for (int i = 0; i < obsKeys.length; i++) {
            if (obsKeys[i].equals(crackerObsTab)) obsIdx = i;
            String label = switch (obsKeys[i]) {
                case "veins" -> room >= 80 ? RtsI18n.zhEn("已扫矿点", "Veins") : RtsI18n.zhEn("矿点", "Veins");
                case "biomes" -> RtsI18n.zhEn("群系", "Biomes");
                case "springs" -> RtsI18n.zhEn("油池", "Oil");
                default -> RtsI18n.zhEn("结构", "Sites");
            };
            String counted = label + " " + counts[i];
            obsLabels[i] = fBold.width(counted) <= room ? counted : label;
        }
        crackerObsTab = obsKeys[obsIdx];
        ui.drawSegmentControl("cracker_obs_seg", rightX + 14, segY, rightW - 28, 28, obsLabels, null, obsIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { crackerObsTab = obsKeys[idx]; ui.setScrollOffset("cracker_obs", 0); }
        });

        int listY = segY + 34;
        int listH = Math.max(60, (bodyY + bodyH - 10) - listY);
        int rowStep = 34;
        int vis = Math.max(1, listH / rowStep);

        if ("structures".equals(crackerObsTab)) {
            int total = sc.structures.size();
            int oScroll = ui.registerScrollRegion("cracker_obs", rightX + 10, listY, rightW - 20, listH, total, vis);
            int rowW = total > vis ? (rightW - 34) : (rightW - 28);
            int oy = listY;
            for (int i = oScroll; i < total && oy + rowStep - 3 <= listY + listH; i++) {
                final SeedObservations.StructureObs s = sc.structures.get(i);
                ui.drawRow(rightX + 14, oy, rowW, rowStep - 3, false, false);
                // 若自动扫描捕获了精确方块锚点（如 AE2 陨石核心 / LootGames 中心 / 村庄水井），同时展示精确方块坐标与区块坐标
                String posInfo = RtsI18n.zhEn("区块 ", "Chunk ") + s.chunkX + ", " + s.chunkZ;
                if (s.hasExactBlockPos) posInfo += RtsI18n.zhEn(" · 方块 ", " · Block ") + s.blockX + ", " + s.blockZ;
                fReg.draw(fReg.trim(s.type.displayLabel(), rowW - 44), rightX + 22, oy + 3, pal.ink);
                fSub.draw(fSub.trim(posInfo, rowW - 44), rightX + 22, oy + 17, pal.muted);
                if (mx >= rightX + 14 && mx < rightX + rowW - 14 && my >= oy && my < oy + rowStep - 3)
                    ui.deferTooltip(posInfo, RtsI18n.zhEn("区域 ", "Region ") + s.regionX + ", " + s.regionZ
                            + RtsI18n.zhEn(" · 偏移 ", " · Offset ") + s.offsetX + ", " + s.offsetZ
                            + (s.isLowBitAnchor() ? RtsI18n.zhEn(" · 可定位", " · Anchor") : RtsI18n.zhEn(" · 辅助结构", " · Supporting structure")), mx, my);
                ui.icon(rightX + 14 + rowW - 28, oy + 3, 24, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("移除样本", "Remove sample"), mx, my, new Runnable() {
                    @Override public void run() { ore.removeStructureObservation(s); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) {
                String hint = geology ? RtsI18n.zhEn("结构可选，也能用小矿反推。", "Structures are optional. Small ores also work.")
                        : st.dimensionId == 0 || "Overworld".equalsIgnoreCase(st.dimensionName)
                        ? RtsI18n.zhEn("请靠近村庄水井或村牌，点放大镜重扫。", "Rescan near the village well or town sign.")
                        : RtsI18n.zhEn("尚未识别结构，可手动添加起始区块。", "No structures yet. Add a start chunk manually.");
                fSub.draw(fSub.trim(hint, Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
            }
        } else if ("veins".equals(crackerObsTab)) {
            int total = sc.gtnhVeins.size();
            int oScroll = ui.registerScrollRegion("cracker_obs", rightX + 10, listY, rightW - 20, listH, total, vis);
            int rowW = total > vis ? (rightW - 34) : (rightW - 28);
            int oy = listY;
            for (int i = oScroll; i < total && oy + rowStep - 3 <= listY + listH; i++) {
                final SeedObservations.GtnhVeinObs v = sc.gtnhVeins.get(i);
                ui.drawRow(rightX + 14, oy, rowW, rowStep - 3, false, false);
                var check = oreScope == null ? null : oreScope.lastVeinCheck(v);
                String reason = check == null ? "" : switch (check) {
                    case MATCH -> RtsI18n.zhEn("吻合", "Match");
                    case NO_VEIN -> RtsI18n.zhEn("预测无矿", "Empty");
                    case WRONG_ORE -> RtsI18n.zhEn("矿种不符", "Type mismatch");
                    case WRONG_HEIGHT -> RtsI18n.zhEn("高度不符", "Height mismatch");
                };
                String oreInfo = v.veinInternalName + RtsI18n.zhEn(" (" + v.matchedOreBlocks + "块)", " (" + v.matchedOreBlocks + " ores)");
                int shade = check == null ? pal.ink : check == GtnhSeedCrackerMath.VeinCheck.MATCH ? pal.trmOk() : pal.trmWarn();
                fReg.draw(fReg.trim(reason.isEmpty() ? oreInfo : reason + " · " + oreInfo, Math.max(40, rowW - 44)), rightX + 22, oy + 3, shade);
                if (check != null && mx >= rightX + 14 && mx < rightX + rowW - 14 && my >= oy && my < oy + rowStep - 3) {
                    ui.deferTooltip(oreInfo, RtsI18n.zhEn("仅与一个未通过的候选对比，不能据此认定样本有误。",
                            "Compared with one rejected candidate. A mismatch does not prove a bad sample."), mx, my);
                }
                fSub.draw(fSub.trim(RtsI18n.zhEn("区块 (", "Chunk (") + v.oreseedX + "," + v.oreseedZ + ") · Y:" + v.observedMinY + ".." + v.observedMaxY, Math.max(40, rowW - 44)), rightX + 22, oy + 17, pal.muted);
                ui.icon(rightX + 14 + rowW - 28, oy + 3, 24, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("移除样本", "Remove sample"), mx, my, new Runnable() {
                    @Override public void run() { ore.removeVeinObservation(v); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) {
                fSub.draw(fSub.trim(RtsI18n.zhEn("还没发现矿脉，请开启自动扫描或点“扫描 11×11 区块”", "No GTNH vein observations · Enable auto-scan or click Scan 11×11"), Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
            }
        } else if ("springs".equals(crackerObsTab)) {
            int total = sc.oilSprings.size();
            int oScroll = ui.registerScrollRegion("cracker_obs", rightX + 10, listY, rightW - 20, listH, total, vis);
            int rowW = total > vis ? rightW - 34 : rightW - 28;
            int oy = listY;
            for (int i = oScroll; i < total && oy + rowStep - 3 <= listY + listH; i++) {
                var spring = sc.oilSprings.get(i);
                String size = spring.large() ? RtsI18n.zhEn("大型天然油池", "Large oil spring")
                        : RtsI18n.zhEn("中型天然油池", "Medium oil spring");
                String pos = "X " + spring.x() + "   Y " + spring.y() + "   Z " + spring.z();
                ui.drawRow(rightX + 14, oy, rowW, rowStep - 3, false, false);
                fReg.draw(fReg.trim(size, rowW - 70), rightX + 22, oy + 3, pal.ink);
                fSub.draw(fSub.trim(pos, rowW - 70), rightX + 22, oy + 17, pal.muted);
                ui.icon(rightX + 14 + rowW - 54, oy + 3, 24, RtsIcons.Icon.NAVIGATE, "text",
                        RtsI18n.zhEn("前往油池岸边", "Go to shore"), mx, my, () ->
                                toast.accept(MiningManager.get().surfaceOil().visit(new BlockPos3(spring.x(), spring.y(), spring.z()))));
                if (mx >= rightX + 14 && mx < rightX + rowW - 40 && my >= oy && my < oy + rowStep - 3)
                    ui.deferTooltip(size + " · " + pos, RtsI18n.zhEn("喷口位置可核验小矿或结构候选。完整种子还要核对岩石或群系。",
                            "Oil checks ore or structure candidates. Rocks or biomes verify the full seed."), mx, my);
                if (!sc.running) ui.icon(rightX + 14 + rowW - 28, oy + 3, 24, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("移除样本", "Remove sample"), mx, my, () -> {
                            if (ore.removeOilSpring(spring)) cachedSeedCrackerSnap = null;
                        });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) {
                fSub.draw(fSub.trim(RtsI18n.zhEn("靠近天然石油喷口，开启自动扫描或点放大镜。", "Scan near a surface oil spring."),
                        rightW - 32), rightX + 16, listY + 12, pal.muted);
                fSub.draw(fSub.trim(RtsI18n.zhEn("无需开采或钻探地下油田。", "No extraction or drilling needed."),
                        rightW - 32), rightX + 16, listY + 29, pal.muted);
            }
        } else {
            int total = sc.biomes.size();
            int oScroll = ui.registerScrollRegion("cracker_obs", rightX + 10, listY, rightW - 20, listH, total, vis);
            int rowW = total > vis ? (rightW - 34) : (rightW - 28);
            int oy = listY;
            for (int i = oScroll; i < total && oy + rowStep - 3 <= listY + listH; i++) {
                final SeedObservations.BiomeObs b = sc.biomes.get(i);
                ui.drawRow(rightX + 14, oy, rowW, rowStep - 3, false, false);
                fReg.draw(fReg.trim(RtsI18n.zhEn("群系 #", "Biome #") + b.biomeId + " @ (" + b.blockX + ", " + b.blockZ + ")", Math.max(40, rowW - 44)), rightX + 22, oy + 8, pal.ink);
                ui.icon(rightX + 14 + rowW - 28, oy + 3, 24, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("移除样本", "Remove sample"), mx, my, new Runnable() {
                    @Override public void run() { ore.removeBiomeObservation(b); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) {
                fSub.draw(fSub.trim(RtsI18n.zhEn("还没有生物群系样本，暂时无法推算完整种子", "No biome samples yet (used for S48 → 64-bit upper-16 lift)"), Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
            }
        }
    }

    private static String formatSeedSourceLabel(MiningManager.SeedSource src) {
        if (src == null) return RtsI18n.zhEn("未配置", "None");
        switch (src) {
            case NONE: return RtsI18n.zhEn("未配置", "None");
            case SINGLEPLAYER: return RtsI18n.zhEn("单人存档", "Singleplayer");
            case SAVED: return RtsI18n.zhEn("已存配置", "Saved");
            case MANUAL: return RtsI18n.zhEn("手动指定", "Manual");
            case CRACKED: return RtsI18n.zhEn("种子反推", "Cracked");
            case ORE_ONLY: return RtsI18n.zhEn("低 48 位", "Low 48 bits");
            case OVERWORLD_ORES: return src.displayLabel();
            default: return src.name();
        }
    }

    private static String formatCrackerStatusLabel(GtnhSeedCracker.Status st) {
        if (st == null) return RtsI18n.zhEn("待机", "Idle");
        switch (st) {
            case IDLE: return RtsI18n.zhEn("待机", "Idle");
            case CRACKING_48: return RtsI18n.zhEn("推算种子的低 48 位", "Solving S48");
            case LIFTING_64: return RtsI18n.zhEn("推算完整种子", "Lifting 64-bit");
            case CRACKED: return RtsI18n.zhEn("完整种子已核验", "World seed verified");
            case ORE_ONLY: return RtsI18n.zhEn("低 48 位", "Low 48 bits");
            case AMBIGUOUS: return RtsI18n.zhEn("还需要更多样本", "More samples needed");
            case FAILED: return RtsI18n.zhEn("求解失败", "Failed");
            default: return st.name();
        }
    }

    private void renderOreEspTab(FontRenderer fr, LiquidWidgets ui, final OreSimUiApi ore,
                                 final OreSimUiApi.OreSimStatusSnapshot st, int x, int y, int w, int h,
                                 int mx, int my, final Consumer<String> toast) {
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        int leftW = (w - 14) / 2;
        int rightX = x + leftW + 14;
        int rightW = w - leftW - 14;

        // 左侧卡片：ESP 线框样式分段控制器 + 矿脉批量开关按钮
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw(RtsI18n.zhEn("透视样式", "Highlight style"), x + 16, y + 14, pal.ink);
        final MiningConfig.EspStyle[] espStyles = MiningConfig.EspStyle.values();
        String[] espLabels = new String[espStyles.length];
        int espIdx = 0;
        for (int i = 0; i < espStyles.length; i++) {
            espLabels[i] = espStyles[i].displayLabel();
            if (st.espStyle == espStyles[i]) espIdx = i;
        }
        ui.drawSegmentControl("oresim_esp_seg", x + 16, y + 42, leftW - 32, 34, espLabels, null, espIdx, mx, my, new IntConsumer() {
            @Override
            public void accept(int idx) {
                ore.setEspStyle(espStyles[idx]);
                toast.accept(RtsI18n.zhEn("高亮样式", "ESP style: ") + espStyles[idx].displayLabel());
            }
        });

        int bw = (leftW - 40) / 2;
        ui.drawIconTextButton(x + 16, y + 90, bw, 32, RtsIcons.Icon.CHECK, RtsI18n.zhEn("全选矿脉", "Select all"), "ghost", mx, my, new Runnable() {
            @Override public void run() {
                ore.enableAllVeins();
                toast.accept(RtsI18n.zhEn("已高亮全部矿脉", "Enabled ESP highlight for all veins"));
            }
        }, null);
        ui.drawIconTextButton(x + 24 + bw, y + 90, bw, 32, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消全选", "Deselect all"), "ghost", mx, my, new Runnable() {
            @Override public void run() {
                ore.disableAllVeins();
                toast.accept(RtsI18n.zhEn("已取消矿脉高亮", "Disabled per-vein ESP highlights"));
            }
        }, null);

        fSub.draw(RtsI18n.zhEn("搜索半径 " + oreRadiusChunks + " 区块", "Search radius " + oreRadiusChunks + " chunks"), x + 16, y + 140, pal.ink);
        ui.drawSlider("ore_rad_ch", x + 16, y + 158, leftW - 32, 8, 64, oreRadiusChunks, new DoubleConsumer() {
            @Override public void accept(double v) { oreRadiusChunks = (int) Math.round(v); }
        });

        ui.icon(x + 16, y + h - 44, 30, RtsIcons.Icon.ORESIM, "ghost",
                RtsI18n.zhEn("种子反推", "Recover seed"), mx, my, () -> oreTab = "cracker");
        if (h >= 320) {
            toolSummary(x, y + 188, leftW, h - 238, RtsIcons.Icon.CHUNK_VIEW, st.dimensionName,
                    RtsI18n.zhEn("搜索半径约 " + oreRadiusChunks * 16 + " 格", "Search radius ~" + oreRadiusChunks * 16 + " blocks"));
        }

        // 右侧卡片：ESP 透视开关项 + 渲染距离滑块
        ui.drawCard(rightX, y, rightW, h, false);
        if (h >= 320) {
            toolSummary(rightX, y + 222, rightW, h - 238, RtsIcons.Icon.EYE,
                    st.espEnabled ? espLabels[espIdx] : RtsI18n.zhEn("透视已关闭", "Highlights off"),
                    RtsI18n.zhEn("可见距离 " + st.espRangeBlocks + " 格", "Visible up to " + st.espRangeBlocks + " blocks"));
        }
        fBold.draw(RtsI18n.zhEn("显示范围", "Visibility"), rightX + 16, y + 14, pal.ink);
        int espLblMax = Math.max(60, rightW - 76);
        int sy = y + 46;
        fReg.draw(fReg.trim(RtsI18n.zhEn("开启透视", "Enable highlights"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_en", rightX + rightW - 52, sy, st.espEnabled, new Runnable() {
            @Override public void run() { ore.setEspEnabled(!st.espEnabled); }
        });
        sy += 34;
        fReg.draw(fReg.trim(RtsI18n.zhEn("显示所有矿脉", "Show all veins"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_all", rightX + rightW - 52, sy, st.showAllVeinsInEsp, new Runnable() {
            @Override public void run() { ore.setShowAllVeinsInEsp(!st.showAllVeinsInEsp); }
        });
        sy += 34;
        fReg.draw(fReg.trim(RtsI18n.zhEn("显示矿脉中心光柱", "Show vein center beacons"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_cen", rightX + rightW - 52, sy, st.showVeinCenters, new Runnable() {
            @Override public void run() { ore.setShowVeinCenters(!st.showVeinCenters); }
        });
        sy += 34;
        fReg.draw(fReg.trim(RtsI18n.zhEn("显示油田边界", "Oilfield boundaries"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_oil", rightX + rightW - 52, sy, st.showFluidFields, new Runnable() {
            @Override public void run() { ore.setShowFluidFields(!st.showFluidFields); }
        });
        sy += 38;
        fSub.draw(RtsI18n.zhEn("可见距离 " + st.espRangeBlocks + " 格", "ESP Range: " + st.espRangeBlocks + " blocks"), rightX + 16, sy, pal.ink);
        ui.drawSlider("esp_rng", rightX + 16, sy + 18, rightW - 32, 32, 256, st.espRangeBlocks, new DoubleConsumer() {
            @Override public void accept(double v) { ore.setEspRangeBlocks((int) Math.round(v)); }
        });
    }

    // =========================================================================
    //  路由 9：匠魂工坊（全工具图鉴 + 兼容 IguanaTweaks 部件过滤的材质选择！）
    // =========================================================================

    private static String normalizeTicCategoryKey(String raw) {
        if (raw == null || raw.isEmpty() || "ALL".equalsIgnoreCase(raw)
                || raw.contains("全部") || raw.toLowerCase(Locale.ROOT).contains("all")) {
            return "ALL";
        }
        String lo = raw.toLowerCase(Locale.ROOT);
        if ("mining".equals(lo) || raw.contains("挖掘") || lo.contains("mining") || lo.contains("harvest")) {
            return "MINING";
        }
        if ("melee".equals(lo) || raw.contains("近战") || lo.contains("melee")) {
            return "MELEE";
        }
        if ("ranged".equals(lo) || raw.contains("远程") || raw.contains("弹药") || lo.contains("ranged") || lo.contains("ammo")) {
            return "RANGED";
        }
        if ("misc".equals(lo) || raw.contains("部件") || raw.contains("通用") || raw.contains("盾")
                || lo.contains("parts") || lo.contains("misc") || lo.contains("shield") || lo.contains("armor")) {
            return "MISC";
        }
        return raw;
    }

    void renderTinkers(Minecraft mc, FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                       int scroll, final Consumer<String> toast) {
        syncLanguageState();
        final TinkersUiApi tic = RtsUiApi.tinkers();
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);

        long ticNow = System.currentTimeMillis();
        if (cachedTicTools.isEmpty() && (lastTicCatalogMs == 0L || (ticNow - lastTicCatalogMs) >= 300L)) {
            lastTicCatalogMs = ticNow;
            List<TinkersRecipeBridge.ToolSpec> t = tic.getAvailableTools();
            List<TinkersRecipeBridge.MaterialSpec> m = tic.getAvailableMaterials();
            if (t != null) cachedTicTools = t;
            if (m != null) cachedTicMats = m;
        }
        List<TinkersRecipeBridge.ToolSpec> allTools = cachedTicTools;
        List<TinkersRecipeBridge.MaterialSpec> allMats = cachedTicMats;
        drawHeading(ui, RtsI18n.zhEn("匠魂工坊", "Tinkers' Workshop"), x, y, allTools.isEmpty() ? w : w - 194, mx, my);

        if (allTools.isEmpty()) {
            ui.drawCard(x, y + 52, w, h - 52, false);
            int middle = y + (h + 52) / 2;
            RtsIcons.draw(RtsIcons.Icon.TINKERS, x + w / 2d, middle - 25, 34, pal.accent);
            fReg.drawCentered(tic.isAvailable()
                    ? RtsI18n.zhEn("正在读取工具和材质…", "Loading tools and materials…")
                    : RtsI18n.zhEn("未检测到 Tinkers' Construct 模组。", "Tinkers' Construct mod not detected."), x + w / 2d, middle + 12, pal.muted);
            return;
        }

        // 解析当前选中的工具类型及各部件槽位保证兼容的材质集合
        TinkersRecipeBridge.ToolSpec pickedTool = null;
        for (TinkersRecipeBridge.ToolSpec t : allTools) {
            if (t.registryId.equals(ticSelectedToolId)) { pickedTool = t; break; }
        }
        if (pickedTool == null) {
            pickedTool = allTools.get(0);
            ItemStack held = mc.thePlayer == null ? null : mc.thePlayer.getHeldItem();
            for (TinkersRecipeBridge.ToolSpec candidate : allTools) {
                if (held != null && held.getItem() == candidate.toolItem) {
                    pickedTool = candidate;
                    break;
                }
            }
            ticSelectedToolId = pickedTool.registryId;
        }
        final TinkersRecipeBridge.ToolSpec tool = pickedTool;
        int partCount = tool.partCount();
        if (ticActiveSlot >= partCount) ticActiveSlot = 0;

        int[] slotMats = ticMatsByTool.get(tool.registryId);
        boolean newlyCreatedSlots = false;
        if (slotMats == null) {
            slotMats = new int[4];
            for (int s = 0; s < 4; s++) {
                slotMats[s] = s < partCount ? tic.getDefaultMaterialIdForSlot(tool, s) : 0;
            }
            ticMatsByTool.put(tool.registryId, slotMats);
            newlyCreatedSlots = true;
        }
        String activeLang = RtsI18n.activeLanguageCode();
        // 仅在切换工具或图鉴重载时校验部件材质兼容性（绝不每秒重复执行 60 次！）
        String valKey = activeLang + "|" + tool.registryId + "|" + allMats.size();
        if (newlyCreatedSlots || !valKey.equals(cachedTicValidatedToolKey)) {
            cachedTicValidatedToolKey = valKey;
            for (int s = 0; s < partCount; s++) {
                List<TinkersRecipeBridge.MaterialSpec> sc = tic.getCompatibleMaterialsForSlot(tool, s);
                if (!sc.isEmpty() && findMatById(sc, slotMats[s]) == null) {
                    int defId = tic.getDefaultMaterialIdForSlot(tool, s);
                    slotMats[s] = findMatById(sc, defId) != null ? defId : sc.get(0).id;
                }
            }
        }
        ticOrder.refresh(tic, tool, ticNow);
        final int[] defaults = slotMats;
        final int[] activeMats = ticOrder.materials(defaults);
        final boolean upgrading = ticOrder.upgrading();
        final int quantity = upgrading ? 1 : ticCount;
        ui.drawIconTextButton(x, y + 36, 110, 32, null, ticOrder.label(), upgrading ? "primary" : "ghost",
                mx, my, ticOrder::cycle, null);
        ui.drawIconTextButton(x + 116, y + 36, 64, 32, null, RtsI18n.zhEn("新造", "New"),
                upgrading || ticOrder.choosing() ? "ghost" : "primary", mx, my, () -> ticOrder.createNew(defaults), null);
        if (mc.thePlayer != null) {
            String hint = ticOrder.hint(mc.thePlayer.inventory, activeMats);
            if (upgrading || ticOrder.choosing()) fSub.draw(fSub.trim(hint, w - 194), x + 190, y + 45, pal.muted);
            if (mx >= x && mx < x + w && my >= y + 36 && my < y + 68) ui.deferTooltip(hint, mx, my);
        }

        // 顶部操作栏：数量增减与加入队列 / 立即制作
        ui.icon(x + w - 32, y, 32, RtsIcons.Icon.PLAY, "primary",
                upgrading ? RtsI18n.zhEn("立即升级", "Upgrade") : RtsI18n.zhEn("立即合成", "Craft now"),
                mx, my, () -> toast.accept(ticOrder.submit(tic, activeMats, quantity, true)));
        ui.icon(x + w - 72, y, 32, RtsIcons.Icon.LIST, "ghost", RtsI18n.zhEn("加入队列", "Add to queue"),
                mx, my, () -> toast.accept(ticOrder.submit(tic, activeMats, quantity, false)));
        if (!upgrading && !ticOrder.choosing()) {
            int ax = x + w - 178;
            ui.icon(ax, y + 2, 28, RtsIcons.Icon.MINUS, "text", RtsI18n.zhEn("减少数量", "Decrease quantity"), mx, my,
                    () -> ticCount = Math.max(1, ticCount - 1));
            RtsTrueTypeFont.mono(12.0f, true).drawCentered("×" + quantity, ax + 46, y + 9, pal.ink);
            ui.icon(ax + 64, y + 2, 28, RtsIcons.Icon.PLUS, "text", RtsI18n.zhEn("增加数量", "Increase quantity"), mx, my,
                    () -> ticCount = Math.min(16, ticCount + 1));
        }

        // ---- 顶部卡片：可扩展全工具分类筛选 + 搜索框 + 多列可滚动工具网格 ----
        int topY = y + 78;
        int topH = h < 428 ? 84 : 114;
        ui.drawCard(x, topY, w, topH, false);

        final String[] catKeys = { "ALL", "MINING", "MELEE", "RANGED", "MISC" };
        String[] catLabels = {
                RtsI18n.zhEn("全部", "All"),
                RtsI18n.zhEn("采集", "Mining"),
                RtsI18n.zhEn("近战", "Melee"),
                RtsI18n.zhEn("远程", "Ranged"),
                RtsI18n.zhEn("其他", "Other")
        };
        String normSelectedCat = normalizeTicCategoryKey(ticToolCategory);
        int catIdx = 0;
        for (int i = 0; i < catKeys.length; i++) {
            if (catKeys[i].equals(normSelectedCat)) {
                catIdx = i;
                break;
            }
        }
        int segW = Math.min(380, w - 154);
        ui.drawSegmentControl("tic_tool_cat", x + 12, topY + 10, segW, 28, catLabels, null, catIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { ticToolCategory = catKeys[idx]; ui.setScrollOffset("tic_tools", 0); }
        });
        int tsX = x + 20 + segW;
        ui.drawTextInputWithIcon(inTicToolSearch, tsX, topY + 10, Math.max(110, (x + w - 12) - tsX), 28, RtsIcons.Icon.SEARCH);

        String tq = inTicToolSearch.value.trim().toLowerCase(Locale.ROOT);
        String toolsFKey = activeLang + "|" + allTools.size() + "|" + normSelectedCat + "|" + tq;
        if (!toolsFKey.equals(cachedTicToolsFilterKey)) {
            cachedTicToolsFilterKey = toolsFKey;
            List<TinkersRecipeBridge.ToolSpec> built = new ArrayList<>();
            for (TinkersRecipeBridge.ToolSpec ts : allTools) {
                if (!"ALL".equals(normSelectedCat)
                        && !normSelectedCat.equals(normalizeTicCategoryKey(tic.getToolCategory(ts)))) {
                    continue;
                }
                if (!tq.isEmpty() && !ts.displayName.toLowerCase(Locale.ROOT).contains(tq) && !ts.registryId.toLowerCase(Locale.ROOT).contains(tq)) continue;
                built.add(ts);
            }
            cachedTicFilteredTools = built;
        }
        List<TinkersRecipeBridge.ToolSpec> filteredTools = cachedTicFilteredTools;

        int cols = w >= 720 ? 4 : 3;
        int gridY = topY + 44;
        int gridH = topH - 52;
        int cellH = 30;
        int totalRows = (filteredTools.size() + cols - 1) / cols;
        int visRows = Math.max(1, gridH / cellH);
        int tScroll = ui.registerScrollRegion("tic_tools", x + 10, gridY, w - 20, gridH, totalRows, visRows);
        int gridW = totalRows > visRows ? (w - 32) : (w - 24);
        int colGap = 6;
        int cellW = (gridW - colGap * (cols - 1)) / cols;

        for (int row = tScroll; row < totalRows && (row - tScroll) * cellH + cellH - 2 <= gridH; row++) {
            int ry = gridY + (row - tScroll) * cellH;
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                if (idx >= filteredTools.size()) break;
                final TinkersRecipeBridge.ToolSpec ts = filteredTools.get(idx);
                int cx = x + 12 + col * (cellW + colGap);
                boolean active = ts.registryId.equals(tool.registryId);
                boolean hov = mx >= cx && mx < cx + cellW && my >= ry && my < ry + cellH - 3;
                CommanderWidgets.tileBackground(pal, cx, ry, cellW, cellH - 3, hov, active);
                String lbl = ts.displayName + (ts.requiresToolForge() ? RtsI18n.zhEn(" [锻]", " [Forge]") : "");
                fReg.draw(fReg.trim(lbl, cellW - 14), cx + 8, ry + 6, active ? pal.trmAccentText() : pal.ink);
                ui.addHit(cx, ry, cellW, cellH - 3, new Runnable() {
                    @Override
                    public void run() {
                        ticSelectedToolId = ts.registryId;
                        ticActiveSlot = 0;
                        ui.setScrollOffset("tic_mats", 0);
                    }
                });
            }
        }
        ui.drawThinScrollBar(x + w - 12, gridY + 2, gridH - 4, tScroll, visRows, totalRows);

        // ---- 下方双栏区域：左侧 = 槽位兼容材质选择器，右侧 = 动态工具部件槽位与属性面板 ----
        int bodyY = topY + topH + 10;
        int bodyH = Math.max(180, (y + h) - bodyY);
        int leftW = (int) (w * 0.56);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // 按 (语言, 工具, 槽位) 缓存的严格槽位兼容材质列表
        String activeSlotLabel = tic.getSlotLabel(tool, ticActiveSlot);
        String compatKey = activeLang + "|" + tool.registryId + "|" + ticActiveSlot + "|" + allMats.size();
        if (!compatKey.equals(cachedTicCompatKey)) {
            cachedTicCompatKey = compatKey;
            cachedTicCompatMats = tic.getCompatibleMaterialsForSlot(tool, ticActiveSlot);
        }
        List<TinkersRecipeBridge.MaterialSpec> compatMats = cachedTicCompatMats;
        ui.drawCard(x, bodyY, leftW, bodyH, false);
        String materialHeading = RtsI18n.zhEn(activeSlotLabel + "材质", "Materials for " + activeSlotLabel);
        fBold.draw(fBold.trim(materialHeading + " (" + compatMats.size() + ")", leftW - 28),
                x + 14, bodyY + 10, pal.ink);

        // 材质搜索框 + 排序方式下拉菜单
        final String[] sortKeys = { "recommended", "harvest", "durability", "speed", "attack", "handle" };
        String[] sortLabels = {
                RtsI18n.zhEn("默认排序", "Recommended"),
                RtsI18n.zhEn("挖掘等级 ↓", "Harvest Lv ↓"),
                RtsI18n.zhEn("基础耐久 ↓", "Durability ↓"),
                RtsI18n.zhEn("挖掘速度 ↓", "Mining Speed ↓"),
                RtsI18n.zhEn("攻击力 ↓", "Attack ↓"),
                RtsI18n.zhEn("柄倍率 ↓", "Handle Mod ↓")
        };
        int sortIdx = 0;
        for (int i = 0; i < sortKeys.length; i++) {
            if (sortKeys[i].equals(ticMatSort)) sortIdx = i;
        }
        int sortW = Math.min(122, leftW / 2 - 18);
        ui.drawTextInputWithIcon(inTicMatSearch, x + 14, bodyY + 36, leftW - 36 - sortW, 28, RtsIcons.Icon.SEARCH);
        ui.drawDropdown("tic_mat_sort", x + leftW - 14 - sortW, bodyY + 36, sortW, 28, sortLabels[sortIdx], sortLabels, sortIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { ticMatSort = sortKeys[idx]; ui.setScrollOffset("tic_mats", 0); }
        });

        String mq = inTicMatSearch.value.trim().toLowerCase(Locale.ROOT);
        String matFilterKey = compatKey + "|" + mq + "|" + ticMatSort;
        if (!matFilterKey.equals(cachedTicMatFilterKey)) {
            cachedTicMatFilterKey = matFilterKey;
            List<TinkersRecipeBridge.MaterialSpec> built = new ArrayList<>();
            for (TinkersRecipeBridge.MaterialSpec m : compatMats) {
                if (!mq.isEmpty() && !m.displayName.toLowerCase(Locale.ROOT).contains(mq)
                        && !m.name.toLowerCase(Locale.ROOT).contains(mq)) continue;
                built.add(m);
            }
            if ("harvest".equals(ticMatSort)) {
                built.sort(Comparator.comparingInt((TinkersRecipeBridge.MaterialSpec m) -> -m.harvestLevel).thenComparingInt(m -> -m.durability));
            } else if ("durability".equals(ticMatSort)) {
                built.sort(Comparator.comparingInt((TinkersRecipeBridge.MaterialSpec m) -> -m.durability));
            } else if ("speed".equals(ticMatSort)) {
                built.sort(Comparator.comparingInt((TinkersRecipeBridge.MaterialSpec m) -> -m.miningSpeed));
            } else if ("attack".equals(ticMatSort)) {
                built.sort(Comparator.comparingInt((TinkersRecipeBridge.MaterialSpec m) -> -m.attack));
            } else if ("handle".equals(ticMatSort)) {
                built.sort(Comparator.comparingDouble((TinkersRecipeBridge.MaterialSpec m) -> -m.handleModifier));
            }
            cachedTicFilteredMats = built;
        }
        List<TinkersRecipeBridge.MaterialSpec> filteredMats = cachedTicFilteredMats;

        int mListY = bodyY + 72;
        int mListH = Math.max(70, bodyH - 82);
        int mStep = 36;
        int mVis = Math.max(1, mListH / mStep);
        int mScroll = ui.registerScrollRegion("tic_mats", x + 10, mListY, leftW - 20, mListH, filteredMats.size(), mVis);
        int mRowW = filteredMats.size() > mVis ? (leftW - 34) : (leftW - 28);

        int myPos = mListY;
        for (int i = mScroll; i < filteredMats.size() && myPos + mStep - 3 <= mListY + mListH; i++) {
            final TinkersRecipeBridge.MaterialSpec ms = filteredMats.get(i);
            boolean sel = activeMats[ticActiveSlot] == ms.id;
            boolean hov = mx >= x + 14 && mx < x + 14 + mRowW && my >= myPos && my < myPos + mStep - 3;
            ui.drawRow(x + 14, myPos, mRowW, mStep - 3, sel, hov);

            int swCol = 0xFF000000 | (ms.primaryColor & 0xFFFFFF);
            LiquidGlassRenderer.drawRoundedRect(x + 21, myPos + 7, 18, 18, 5.0, swCol);
            fReg.draw(fReg.trim(ms.displayName, mRowW - 56), x + 46, myPos + 3, sel ? pal.trmAccentText() : pal.ink);
            String statsLine = RtsI18n.zhEnf(
                    "挖掘Lv%d · 耐久%d · 速%.1f · 柄×%.2f · 攻%d",
                    "Lv%d · Dur %d · Spd %.1f · Hdl ×%.2f · Atk %d",
                    ms.harvestLevel, ms.durability, ms.miningSpeed / 100.0, ms.handleModifier, ms.attack);
            fSub.draw(fSub.trim(statsLine, mRowW - 56), x + 46, myPos + 18, pal.muted);
            if (hov) ui.deferTooltip(ms.displayName, statsLine, mx, my);
            ui.addHit(x + 14, myPos, mRowW, mStep - 3, new Runnable() {
                @Override public void run() { activeMats[ticActiveSlot] = ms.id; }
            });
            myPos += mStep;
        }
        ui.drawThinScrollBar(x + leftW - 12, mListY + 2, mListH - 4, mScroll, mVis, filteredMats.size());
        if (filteredMats.isEmpty()) {
            fSub.draw(fSub.trim(RtsI18n.zhEn("没有符合条件的材质", "No matching materials"), leftW - 36), x + 18, mListY + 12, pal.muted);
        }

        // ---- 右侧卡片：实时组装成品工具预览（按材质组合缓存！）+ 动态 2/3/4 部件槽卡片 + 实时属性块 ----
        ui.drawCard(rightX, bodyY, rightW, bodyH, true);
        String prevKey = activeLang + "|" + tool.registryId + "|" + ticOrder.revision() + "|" + activeMats[0] + "," + activeMats[1] + "," + activeMats[2] + "," + activeMats[3];
        if (!prevKey.equals(cachedTicPreviewKey) || (ticNow - lastTicSlotResolveMs) >= 200L) {
            boolean keyChanged = !prevKey.equals(cachedTicPreviewKey);
            cachedTicPreviewKey = prevKey;
            lastTicSlotResolveMs = ticNow;
            if (keyChanged) {
                ItemStack built = upgrading ? ticOrder.preview(activeMats) : tic.buildCustomToolStack(tool, activeMats[0], activeMats[1], activeMats[2], activeMats[3]);
                if (built == null && tool.toolItem != null) {
                    built = new ItemStack(tool.toolItem);
                }
                cachedTicPreviewStack = built;
            }
            for (int s = 0; s < partCount && s < 4; s++) {
                cachedTicSlotLabels[s] = tic.getSlotLabel(tool, s);
                cachedTicSlotPartKeys[s] = tic.getSlotPartKey(tool, s);
                List<TinkersRecipeBridge.MaterialSpec> slotCompat = tic.getCompatibleMaterialsForSlot(tool, s);
                TinkersRecipeBridge.MaterialSpec chosen = findMatById(slotCompat, activeMats[s]);
                if (chosen == null) chosen = tic.getMaterialSpec(activeMats[s]);
                cachedTicSlotChosenMats[s] = chosen;
            }
            cachedTicHeadMat = tic.getMaterialSpec(activeMats[0]);
            cachedTicHandleMat = tic.getMaterialSpec(activeMats[1]);
        }
        ItemStack preview = cachedTicPreviewStack;
        if (mx >= rightX + 12 && mx < rightX + 44 && my >= bodyY + 10 && my < bodyY + 42)
            ui.hoverItem(null, preview);
        if (preview != null) LiquidWidgets.drawItemStack(mc, fr, preview, rightX + 14, bodyY + 12);
        int ticHeadMax = Math.max(60, rightW - 92);
        fBold.draw(fBold.trim(tool.displayName, ticHeadMax), rightX + 46, bodyY + 12, pal.ink);
        fSub.draw(fSub.trim(upgrading ? RtsI18n.zhEn("更换工具部件", "Station upgrade") : tool.requiresToolForge()
                ? RtsI18n.zhEn("工具锻造台", "Tool Forge")
                : RtsI18n.zhEn("工具装配台", "Tool Station"), ticHeadMax), rightX + 46, bodyY + 29, pal.muted);
        ui.icon(rightX + rightW - 40, bodyY + 12, 28, RtsIcons.Icon.REFRESH, "text",
                RtsI18n.zhEn("重置材质", "Reset materials"), mx, my, new Runnable() {
            @Override
            public void run() {
                if (upgrading) {
                    ticOrder.reset();
                    toast.accept(RtsI18n.zhEn("已恢复原工具材质。", "Restored original materials."));
                    return;
                }
                for (int s = 0; s < 4; s++) {
                    activeMats[s] = s < partCount ? tic.getDefaultMaterialIdForSlot(tool, s) : 0;
                }
                cachedTicPreviewKey = "";
                toast.accept(RtsI18n.zhEn("已重置 " + tool.displayName + " 为推荐适用材质", "Reset " + tool.displayName + " to default materials"));
            }
        });

        // 动态部件槽卡片（使用缓存槽位材质严格渲染实际的 2 / 3 / 4 个工具部件！）
        int sy = bodyY + 52;
        boolean compactSlots = bodyH < 60 + partCount * 41;
        int slotH = compactSlots ? 26 : 36;
        for (int s = 0; s < partCount && s < 4; s++) {
            final int si = s;
            boolean active = s == ticActiveSlot;
            boolean hov = mx >= rightX + 12 && mx < rightX + rightW - 12 && my >= sy && my < sy + slotH;
            ui.drawRow(rightX + 12, sy, rightW - 24, slotH, active, hov);
            String slotLbl = cachedTicSlotLabels[s];
            String pKey = cachedTicSlotPartKeys[s];
            TinkersRecipeBridge.MaterialSpec chosen = cachedTicSlotChosenMats[s];
            String mName = chosen != null ? chosen.displayName : ("#" + activeMats[s]);
            int dotCol = chosen != null ? (0xFF000000 | (chosen.primaryColor & 0xFFFFFF)) : pal.muted;

            if (compactSlots) {
                LiquidGlassRenderer.drawRoundedRect(rightX + 20, sy + 8, 10, 10, 3.0, dotCol);
                fReg.draw(fReg.trim(slotLbl + " · " + mName, rightW - 56), rightX + 35, sy + 5,
                        active ? pal.trmAccentText() : pal.ink);
            } else {
                fSub.draw(fSub.trim(slotLbl, rightW - 44), rightX + 20, sy + 4, active ? pal.trmAccentText() : pal.muted);
                LiquidGlassRenderer.drawRoundedRect(rightX + 20, sy + 19, 10, 10, 3.0, dotCol);
                fBold.draw(fBold.trim(mName, rightW - 56), rightX + 35, sy + 17, pal.ink);
            }
            if (hov) ui.deferTooltip(slotLbl + " · " + mName, pKey, mx, my);
            ui.addHit(rightX + 12, sy, rightW - 24, slotH, new Runnable() {
                @Override
                public void run() {
                    ticActiveSlot = si;
                    ui.setScrollOffset("tic_mats", 0);
                }
            });
            sy += slotH + 5;
        }

        // 部件槽下方的实时工具属性磁贴（读取自缓存的顶端/手柄 MaterialSpec）
        TinkersRecipeBridge.MaterialSpec headMat = cachedTicHeadMat;
        TinkersRecipeBridge.MaterialSpec handleMat = cachedTicHandleMat;
        int headLv = headMat != null ? headMat.harvestLevel : 0;
        float hMod = handleMat != null ? Math.max(0.3f, handleMat.handleModifier) : 1.0f;
        int estDur = headMat != null ? Math.round(headMat.durability * hMod * (tool.requiresToolForge() ? 1.5f : 1.0f)) : 0;
        double estSpd = headMat != null ? (headMat.miningSpeed / 100.0) : 0.0;
        int estAtk = (headMat != null ? headMat.attack : 1) + (tool.requiresToolForge() ? 3 : 1);

        if (upgrading && preview != null && preview.hasTagCompound()) {
            var stats = preview.getTagCompound().getCompoundTag("InfiTool");
            headLv = stats.getInteger("HarvestLevel");
            estDur = stats.getInteger("TotalDurability");
            estSpd = stats.getInteger("MiningSpeed") / 100.0;
            estAtk = stats.getInteger("Attack");
        }
        int stY = Math.max(sy + 4, bodyY + bodyH - 52);
        if (stY + 42 <= bodyY + bodyH) {
            int tileGap = 6;
            int tileW = (rightW - 24 - tileGap * 3) / 4;
            String[][] tiles = {
                    { RtsI18n.zhEn("挖掘Lv", "Harvest"), String.valueOf(headLv) },
                    { upgrading ? RtsI18n.zhEn("耐久", "Durability") : RtsI18n.zhEn("估算耐久", "Est. Dur"), String.valueOf(estDur) },
                    { RtsI18n.zhEn("挖掘速度", "Speed"), String.format(Locale.ROOT, "%.1f", estSpd) },
                    { RtsI18n.zhEn("基础攻击", "Attack"), String.valueOf(estAtk) }
            };
            for (int i = 0; i < 4; i++) {
                int tx = rightX + 12 + i * (tileW + tileGap);
                fSub.drawCentered(fSub.trim(tiles[i][0], tileW - 4), tx + tileW * 0.5, stY + 5, pal.muted);
                RtsTrueTypeFont.mono(12.0f, true).drawCentered(tiles[i][1], tx + tileW * 0.5, stY + 20, pal.ink);
            }
        }
    }

    private static TinkersRecipeBridge.MaterialSpec findMatById(List<TinkersRecipeBridge.MaterialSpec> list, int id) {
        if (list == null) return null;
        for (TinkersRecipeBridge.MaterialSpec m : list) {
            if (m.id == id) return m;
        }
        return null;
    }

    // =========================================================================
    //  路由 10：全息投影、逐格拆除与扳手连接
    // =========================================================================

    void renderWorld(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                     int scroll, final Consumer<String> toast) {
        syncLanguageState();
        final ProjectionUiApi proj = RtsUiApi.projection();
        final DemolitionUiApi demo = RtsUiApi.demolition();
        final WorldNavUiApi nav = RtsUiApi.world();
        long now = System.currentTimeMillis();
        if (cachedWorldProjStatus == null || cachedWorldDemoStatus == null || (now - lastWorldSnapMs) >= 150L) {
            lastWorldSnapMs = now;
            cachedWorldProjStatus = proj.getStatus();
            cachedWorldDemoStatus = demo.getStatus();
            if ("proj".equals(worldSubTab)) {
                cachedWorldProjList = proj.getAllProjections();
            }
            cachedTargets = "demo".equals(worldSubTab) && cachedWorldDemoStatus.queueSize > 0
                    ? demo.getAllTargets() : List.of();
        }
        RtsTheme.Palette pal = CommanderSkin.palette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        drawHeading(ui, RtsI18n.zhEn("建造与拆除", "Build & Demolish"), x, y, w - 36, mx, my);
        ui.icon(x + w - 32, y, 30, RtsIcons.Icon.SETTINGS, "text",
                RtsI18n.zhEn("建造与寻路权限", "Building and navigation permissions"), mx, my, () -> {
            var settings = RtsUiApi.config();
            var current = settings.getSnapshot();
            ui.openContextMenu("world_permissions", mx, my, RtsI18n.zhEn("建造与寻路", "Building and navigation"), List.of(
                    LiquidWidgets.MenuOption.item(RtsI18n.zhEn("寻路时允许垫方块", "Place blocks on path"),
                            current.allowPathPlaceBlocks, () -> settings.setAllowPathPlaceBlocks(!current.allowPathPlaceBlocks)),
                    LiquidWidgets.MenuOption.item(RtsI18n.zhEn("寻路时允许破坏方块", "Break blocks on path"),
                            current.allowPathBreakBlocks, () -> settings.setAllowPathBreakBlocks(!current.allowPathBreakBlocks)),
                    LiquidWidgets.MenuOption.item(RtsI18n.zhEn("按 StructureLib 投影建造", "Build StructureLib projections"),
                            current.useStructureLibAutoBuild, () -> proj.setUseStructureLibAutoBuild(!current.useStructureLibAutoBuild))));
        });
        int ty = y + 36;
        final String[] wKeys = { "proj", "demo", "wrench" };
        String[] wLabels = {
                RtsI18n.zhEn("投影建造", "Projections") + (cachedWorldProjStatus.totalCount > 0 ? " (" + cachedWorldProjStatus.totalCount + ")" : ""),
                RtsI18n.zhEn("逐格拆除", "Demolition") + (cachedWorldDemoStatus.queueSize > 0 ? " (" + cachedWorldDemoStatus.queueSize + ")" : ""),
                RtsI18n.zhEn("扳手连接", "Wrench")
        };
        int wIdx = "demo".equals(worldSubTab) ? 1 : ("wrench".equals(worldSubTab) ? 2 : 0);
        ui.drawTabs("world_tabs", x, ty, w, 32, wLabels, wIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { worldSubTab = wKeys[idx]; lastWorldSnapMs = 0L; }
        });

        int by = ty + 42;
        int bh = Math.max(180, h - (by - y));

        if ("proj".equals(worldSubTab)) {
            ProjectionUiApi.ProjectionStatusSnapshot ps = cachedWorldProjStatus;
            ui.drawCard(x, by, w, bh, false);
            int ax = x + 16;
            int ay = by + 16;
            ui.icon(ax, ay, 32, ps.autoBuildEnabled ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY,
                    ps.autoBuildEnabled ? "on" : "primary",
                    ps.autoBuildEnabled ? RtsI18n.zhEn("暂停自动建造", "Pause building") : RtsI18n.zhEn("开始自动建造", "Start building"),
                    mx, my, new Runnable() {
                @Override public void run() {
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("自动建造：", "Auto-Build: ")
                            + (proj.toggleAutoBuild() ? RtsI18n.zhEn("已开启", "ON") : RtsI18n.zhEn("已暂停", "Paused")));
                }
            });
            ui.icon(ax + 40, ay, 32, RtsIcons.Icon.STORAGE, ps.useAe2DirectPickBlock ? "on" : "ghost",
                    ps.useAe2DirectPickBlock ? RtsI18n.zhEn("关闭 AE2 直接取料", "Disable direct AE2 access")
                            : RtsI18n.zhEn("开启 AE2 直接取料", "Enable direct AE2 access"), mx, my, new Runnable() {
                @Override public void run() { proj.setUseAe2DirectPickBlock(!ps.useAe2DirectPickBlock); lastWorldSnapMs = 0L; }
            });
            ui.icon(ax + 80, ay, 32, RtsIcons.Icon.CUBE_3D, "ghost",
                    RtsI18n.zhEn("建造准星指向的多方块", "Build targeted multiblock"), mx, my, new Runnable() {
                @Override public void run() { lastWorldSnapMs = 0L; toast.accept(proj.startStructureLibAutoBuildLookedBlock(64).message); }
            });
            ui.icon(ax + 120, ay, 32, RtsIcons.Icon.ROTATE, "ghost",
                    RtsI18n.zhEn("旋转放置方向", "Rotate placement"), mx, my, new Runnable() {
                @Override public void run() {
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("朝向：", "Facing: ") + proj.rotatePlacementFacing(1));
                }
            });
            ui.icon(x + w - 48, ay, 32, RtsIcons.Icon.TRASH, "text",
                    RtsI18n.zhEn("清空投影队列", "Clear projections"), mx, my, new Runnable() {
                @Override public void run() {
                    proj.clearAll();
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("已清空投影队列", "Cleared ghost projection queue"));
                }
            });

            List<ProjectionUiApi.ProjectionEntrySnapshot> list = cachedWorldProjList;
            int listY = by + 62;
            int listH = Math.max(60, bh - 74);
            int rowStep = 36;
            int vis = Math.max(1, listH / rowStep);
            int pScroll = ui.registerScrollRegion("world_proj", x + 12, listY, w - 24, listH, list.size(), vis);
            int rowW = list.size() > vis ? (w - 38) : (w - 32);
            int ry = listY;
            for (int i = pScroll; i < list.size() && ry + 34 <= by + bh - 10; i++) {
                final ProjectionUiApi.ProjectionEntrySnapshot e = list.get(i);
                String statusName = e.status != null ? e.status.name() : "PENDING";
                boolean isFailed = "FAILED".equals(statusName);
                ui.drawRow(x + 16, ry, rowW, 32, e.active || isFailed, false);
                String statusSummary = Builder3DHud.HudLogic.formatProjectionStatusLine(
                        String.valueOf(e.pos),
                        ProjectionManager.facingLabel(e.desiredFacing),
                        statusName,
                        e.statusDetail);
                fReg.draw(fReg.trim(e.displayName + " · " + statusSummary, Math.max(60, rowW - 56)),
                        x + 26, ry + 8, isFailed ? pal.trmDanger() : pal.ink);
                if (mx >= x + 16 && mx < x + rowW - 18 && my >= ry && my < ry + 32)
                    ui.deferTooltip(e.displayName, statusSummary, mx, my);
                ui.icon(x + 16 + rowW - 34, ry + 4, 24, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("移除投影", "Remove projection"), mx, my, new Runnable() {
                    @Override public void run() { proj.removeProjection(e.pos); lastWorldSnapMs = 0L; }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 14, listY + 2, listH - 4, pScroll, vis, list.size());
            if (list.isEmpty()) {
                String bKey = RtsKeyHandler.builderKeyLabel();
                List<String> eLines = fSub.wrap(RtsI18n.zhEn(
                        "暂无投影。按 [" + bKey + "] 进入俯视建造，或对准多方块控制器后点击方块图标。",
                        "No projections. Press [" + bKey + "] for overhead building or aim at a controller and click the cube."),
                        Math.max(120, w - 36), 3);
                int ey = listY + 10;
                for (String ln : eLines) { fSub.draw(ln, x + 16, ey, pal.muted); ey += 16; }
            }
        } else if ("demo".equals(worldSubTab)) {
            DemolitionUiApi.DemolitionStatusSnapshot ds = cachedWorldDemoStatus;
            ui.drawCard(x, by, w, bh, false);
            ui.icon(x + 16, by + 16, 32, ds.autoDemolishEnabled ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY,
                    ds.autoDemolishEnabled ? "on" : "primary",
                    ds.autoDemolishEnabled ? RtsI18n.zhEn("暂停拆除", "Pause demolition") : RtsI18n.zhEn("开始逐格拆除", "Start demolition"),
                    mx, my, new Runnable() {
                @Override public void run() {
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("自动拆除：", "Auto-Demolish: ")
                            + (demo.toggleAutoDemolish() ? RtsI18n.zhEn("已开启", "ON") : RtsI18n.zhEn("已暂停", "Paused")));
                }
            });
            ui.icon(x + 56, by + 16, 32, RtsIcons.Icon.TARGET, "ghost",
                    RtsI18n.zhEn("将准星指向的方块加入队列", "Queue targeted block"), mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    lastWorldSnapMs = 0L;
                    toast.accept(looked != null ? demo.addBlock(looked).message : RtsI18n.zhEn("准星未指向方块", "Crosshair is not pointing at a block"));
                }
            });
            ui.drawIconTextButton(x + 96, by + 16, 138, 32, RtsIcons.Icon.BOLT,
                    RtsI18n.zhEn("立即拆除一格", "Break one now"), "danger", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    lastWorldSnapMs = 0L;
                    toast.accept(looked != null ? demo.mineSingleBlockNow(looked).message : RtsI18n.zhEn("准星未指向方块", "Crosshair is not pointing at a block"));
                }
            }, null);
            ui.icon(x + w - 48, by + 16, 32, RtsIcons.Icon.TRASH, "text",
                    RtsI18n.zhEn("清空拆除队列", "Clear demolition queue"), mx, my, new Runnable() {
                @Override public void run() {
                    demo.clearAll();
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("已清空拆除队列", "Cleared demolish queue"));
                }
            });

            int coordW = (w - 80) / 2;
            ui.drawTextInputWithIcon(inDemoA, x + 16, by + 62, coordW, 32, null);
            ui.drawTextInputWithIcon(inDemoB, x + 24 + coordW, by + 62, coordW, 32, null);
            ui.icon(x + w - 48, by + 62, 32, RtsIcons.Icon.CUBE_3D, "ghost",
                    RtsI18n.zhEn("将两个角点之间的方块加入拆除队列", "Queue all blocks between the two corners"),
                    mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 feet = nav.getPlayerFeet();
                    if (feet == null) { toast.accept(RtsI18n.zhEn("需先进入世界", "Must enter a world first")); return; }
                    BlockPos3 a = parsePos(inDemoA.value, feet);
                    BlockPos3 b = parsePos(inDemoB.value, new BlockPos3(a.x + 3, a.y + 2, a.z + 3));
                    lastWorldSnapMs = 0L;
                    toast.accept(demo.addBox(a, b).message);
                }
            });

            String target = ds.activeTargetPos == null ? "" : RtsI18n.zhEn(" · 当前 ", " · Target ") + ds.activeTargetPos;
            fSub.draw(fSub.trim(RtsI18n.zhEn("待拆 " + ds.queueSize + " 格", "Queued blocks " + ds.queueSize) + target,
                    w - 32), x + 16, by + 104, pal.ink);
            fSub.draw(fSub.trim(RtsI18n.zhEn("逐格拆除。坐标留空时，默认从脚下起选 4×3×4 的区域。",
                    "Breaks one block at a time. Blank coordinates select 4×3×4 from your feet."), w - 32), x + 16, by + 124, pal.muted);
            if (cachedTargets.isEmpty() && bh >= 240) {
                toolSummary(x, by + 148, w, bh - 160, RtsIcons.Icon.DEMOLISH,
                        RtsI18n.zhEn("暂无待拆方块", "No blocks queued"),
                        RtsI18n.zhEn("指定两个角点或添加准星指向的方块", "Set two corners or add the targeted block"));
            } else if (!cachedTargets.isEmpty() && bh >= 186) {
                int step = UiDensity.current().line;
                int rows = Math.max(1, (bh - 154) / step);
                int start = ui.registerScrollRegion("world_demo", x + 12, by + 146, w - 24, bh - 154, cachedTargets.size(), rows);
                for (int i = start; i < Math.min(cachedTargets.size(), start + rows); i++) {
                    var block = cachedTargets.get(i);
                    int top = by + 146 + (i - start) * step;
                    boolean over = mx >= x + 12 && mx < x + w - 22 && my >= top && my < top + step;
                    ui.drawRow(x + 12, top, w - 34, step - 2, block.active, over);
                    String label = (block.active ? RtsI18n.zhEn("拆除中 · ", "Breaking · ") : "")
                            + block.label + "   " + block.pos;
                    fReg.draw(fReg.trim(label, w - 54), x + 22, top + (step - fReg.height()) / 2, pal.ink);
                    if (over) ui.deferTooltip(label, block.statusDetail, mx, my);
                }
            }
        } else {
            ui.drawCard(x, by, w, 100, false);
            var target = nav.getLookedBlockPos();
            String hint = target == null ? RtsI18n.zhEn("请对准线缆或管道", "Aim at a cable or pipe")
                    : RtsI18n.zhEn("准星所指 ", "Looking at ") + target;
            fBold.draw(fBold.trim(RtsI18n.zhEn("连接方向", "Connection side") + " · " + hint, w - 32),
                    x + 16, by + 16, pal.ink);
            int wy = by + 48;
            final ForgeDirection[] dirs = { ForgeDirection.NORTH, ForgeDirection.SOUTH, ForgeDirection.EAST, ForgeDirection.WEST, ForgeDirection.UP, ForgeDirection.DOWN };
            String[] dirLabels = {
                    RtsI18n.zhEn("北", "North"), RtsI18n.zhEn("南", "South"),
                    RtsI18n.zhEn("东", "East"), RtsI18n.zhEn("西", "West"),
                    RtsI18n.zhEn("上", "Up"), RtsI18n.zhEn("下", "Down")
            };
            int dirIdx = 0;
            for (int i = 0; i < dirs.length; i++) {
                if (wrenchSide == dirs[i]) dirIdx = i;
            }
            ui.drawSegmentControl("world_wrench_dir", x + 16, wy, w - 74, 34, dirLabels, null, dirIdx, mx, my, new IntConsumer() {
                @Override public void accept(int idx) { wrenchSide = dirs[idx]; }
            });
            ui.icon(x + w - 50, wy, 34, RtsIcons.Icon.WRENCH, "ghost",
                    RtsI18n.zhEn("连接准星指向的线缆或管道", "Connect targeted cable or pipe"), mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    if (looked == null) { toast.accept(RtsI18n.zhEn("准星未指向方块", "Crosshair is not pointing at a block")); return; }
                    toast.accept(nav.wrenchConnect(looked, Collections.singletonList(wrenchSide)).message);
                }
            });
        }
    }

    private static void toolSummary(int x, int y, int w, int h, RtsIcons.Icon icon, String title, String detail) {
        var p = CommanderSkin.palette();
        int center = x + w / 2;
        int top = y + (h - 40) / 2;
        if (h >= 104) {
            top += 24;
            RtsIcons.draw(icon, center, top - 30, 38, p.accent);
        }
        CommanderWidgets.center(title, x + 12, top, w - 24, 21, 14, p.ink);
        CommanderWidgets.label(detail, x + 12, top + 22, w - 24, 18, 12, p.muted, false, 0);
    }

    static BlockPos3 parsePos(String raw, BlockPos3 fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String[] parts = raw.trim().replace('\uFF0C', ',').split("[,\\s]+");
        if (parts.length < 3) return fallback;
        try {
            return new BlockPos3(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
