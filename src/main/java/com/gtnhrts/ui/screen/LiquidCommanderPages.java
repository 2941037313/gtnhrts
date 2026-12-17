package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.BeesUiApi;
import com.gtnhrts.api.ui.CropsUiApi;
import com.gtnhrts.api.ui.DemolitionUiApi;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.api.ui.ProductionLineUiApi;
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
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.features.crops.CropPageState;
import com.gtnhrts.features.crops.CropSeedBank;
import com.gtnhrts.features.crops.CropsFarmZone;
import com.gtnhrts.features.crops.CropsFarmZoneStore;
import com.gtnhrts.features.crops.CropsNhAutoController;
import com.gtnhrts.features.crops.CropsNhPlanner;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.MiningConfig;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCracker;
import com.gtnhrts.features.mining.seedcracker.SeedObservations;
import com.gtnhrts.features.mining.seedcracker.TerrainProfile;
import com.gtnhrts.features.mining.seedcracker.WorldFeatureScanner;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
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

    // 路由 6：自动化产线
    String lineFilter = "ALL";
    String newLineMode = "PASSIVE";
    String activeGlobalFilter = "";
    private long lastLinesCacheMs = 0L;
    private List<ProductionLine> cachedAllLines = Collections.emptyList();
    private List<ProductionLine> cachedLinesFilterSrc;
    private String cachedLinesFilterKey = "";
    private List<ProductionLine> cachedFilteredLines = Collections.emptyList();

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

    // 路由 8：OreSim 矿脉模拟 + SeedCracker 种子反推
    String oreTab = "veins"; // 勘探子页签：veins | oil | cracker | esp
    int oreRadiusChunks = 24;
    // 默认选中 GTNH 2.9.0 地表最易遇到的原生村庄结构（替代被 RWWG/模组接管的原版沙漠神殿）
    SeedObservations.StructureType crackerStructType = SeedObservations.StructureType.GTNH_VILLAGE;
    String crackerObsTab = "structures"; // 观测记录子页签：structures | veins | biomes
    private long lastOreStatusMs = 0L;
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

    // 路由 10：世界导航与投影拆除
    String worldSubTab = "proj";
    ForgeDirection wrenchSide = ForgeDirection.NORTH;
    private long lastWorldSnapMs = 0L;
    private ProjectionUiApi.ProjectionStatusSnapshot cachedWorldProjStatus;
    private DemolitionUiApi.DemolitionStatusSnapshot cachedWorldDemoStatus;
    private List<ProjectionUiApi.ProjectionEntrySnapshot> cachedWorldProjList = Collections.emptyList();

    // 已注册的文本输入框实例
    LiquidWidgets.TextInput inLineName;
    LiquidWidgets.TextInput inCropTarget;
    LiquidWidgets.TextInput inZoneName;
    LiquidWidgets.TextInput inBeeSearch;
    LiquidWidgets.TextInput inBeeCustom;
    LiquidWidgets.TextInput inOreSeed;
    LiquidWidgets.TextInput inOreQuery;
    LiquidWidgets.TextInput inStructCx;
    LiquidWidgets.TextInput inStructCz;
    LiquidWidgets.TextInput inTicToolSearch;
    LiquidWidgets.TextInput inTicMatSearch;
    LiquidWidgets.TextInput inWalkCoords;
    LiquidWidgets.TextInput inDemoA;
    LiquidWidgets.TextInput inDemoB;
    private String lastLangCode = "";

    void registerInputs(LiquidWidgets ui) {
        inLineName = ui.registerInput("line_name", "", "", 40);
        inCropTarget = ui.registerInput("crop_target", "", "", 48);
        inZoneName = ui.registerInput("zone_name", "", "", 32);
        inBeeSearch = ui.registerInput("bee_search", "", "", 48);
        inBeeCustom = ui.registerInput("bee_custom", "", "", 48);
        inOreSeed = ui.registerInput("ore_seed", "", "", 40);
        inOreSeed.imeEnabled = false;
        inOreQuery = ui.registerInput("ore_query", "", "", 32);
        inStructCx = ui.registerInput("struct_cx", "", "cX", 12);
        inStructCx.imeEnabled = false;
        inStructCz = ui.registerInput("struct_cz", "", "cZ", 12);
        inStructCz.imeEnabled = false;
        inTicToolSearch = ui.registerInput("tic_tool_search", "", "", 32);
        inTicMatSearch = ui.registerInput("tic_mat_search", "", "", 32);
        inWalkCoords = ui.registerInput("walk_pos", "", "", 32);
        inWalkCoords.imeEnabled = false;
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
        if (inLineName != null) inLineName.placeholder = RtsI18n.zhEn("产线名称 (如 聚乙烯产线)", "Line name (e.g. Polyethylene Line)");
        if (inCropTarget != null) inCropTarget.placeholder = RtsI18n.zhEn("搜索全部作物（中文 / 英文 / cropsnh:ID）…", "Search all crops (name / cropsnh:ID)…");
        if (inZoneName != null) inZoneName.placeholder = RtsI18n.zhEn("农田名称（可选）", "Farm name (optional)");
        if (inBeeSearch != null) inBeeSearch.placeholder = RtsI18n.zhEn("检索全部蜂种（中文 / 英文 / 亲本）…", "Search all bee species (name / parents)…");
        if (inBeeCustom != null) inBeeCustom.placeholder = RtsI18n.zhEn("或直接输入任意蜂种名/UID…", "Or enter any bee species name/UID…");
        if (inOreSeed != null) inOreSeed.placeholder = RtsI18n.zhEn("完整种子或 S48=数值…", "World seed or S48=value…");
        if (inOreQuery != null) inOreQuery.placeholder = RtsI18n.zhEn("过滤矿脉/油田名称 (如 铝土 / 铁 / 重质原油)…", "Filter vein/oilfield name (e.g. Bauxite / Iron / Heavy Oil)…");
        if (inTicToolSearch != null) inTicToolSearch.placeholder = RtsI18n.zhEn("搜索全部匠魂工具…", "Search Tinkers' tools…");
        if (inTicMatSearch != null) inTicMatSearch.placeholder = RtsI18n.zhEn("搜索适用材质名/特性…", "Search compatible materials…");
        if (inWalkCoords != null) inWalkCoords.placeholder = RtsI18n.zhEn("目标坐标 x,y,z (如 120,64,-80)", "Target coords x,y,z (e.g. 120,64,-80)");
        if (inDemoA != null) inDemoA.placeholder = RtsI18n.zhEn("角点 A x,y,z (空=脚下)", "Corner A x,y,z (empty=feet)");
        if (inDemoB != null) inDemoB.placeholder = RtsI18n.zhEn("角点 B x,y,z (空=脚下+4)", "Corner B x,y,z (empty=feet+4)");

        // 立即使所有依赖当前语言环境的图鉴标签与过滤缓存键失效
        cachedCropCatSrc = null;
        cachedCropCatLang = "";
        cachedBeeModSrc = null;
        cachedBeeModLang = "";
        cachedLinesFilterKey = "";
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

    // =========================================================================
    //  路由 6：自动化产线
    // =========================================================================

    void renderLines(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                     int scroll, final Consumer<String> toast, final Runnable onOpen3DRegionDraft) {
        syncLanguageState();
        final ProductionLineUiApi api = RtsUiApi.lines();
        long now = System.currentTimeMillis();
        if (lastLinesCacheMs == 0L || (now - lastLinesCacheMs) >= 150L) {
            lastLinesCacheMs = now;
            cachedAllLines = api.getAllLines();
        }
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(fTitle.trim(RtsI18n.zhEn("产线管理与 3D 区域联动", "Production Lines & 3D Region Sync"), Math.max(120, w)), x, y, pal.ink);
        fSub.draw(fSub.trim(RtsI18n.zhEn(
                "外置 IO · 依次点选机器、输入箱和输出箱，管道或漏斗由你连接",
                "External IO · Pick a machine, input chest and output chest. Connect them with pipes or hoppers."), Math.max(120, w)), x, y + 25, pal.muted);

        int fy = y + 48;
        final String[] filters = { "ALL", "PASSIVE", "BLACK_BOX", "SINGLE_MACHINE_PROXY" };
        String[] labels = {
                RtsI18n.zhEn("全部产线", "All Lines"),
                RtsI18n.zhEn("被动保护", "Passive Protection"),
                RtsI18n.zhEn("黑箱外包", "Black-Box"),
                RtsI18n.zhEn("外置 IO", "External IO")
        };
        int activeFilterIdx = 0;
        for (int i = 0; i < filters.length; i++) {
            if (filters[i].equals(lineFilter)) activeFilterIdx = i;
        }
        ui.drawTabs("lines_filter", x, fy, w, 32, labels, activeFilterIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { lineFilter = filters[idx]; }
        });

        int cy = fy + 42;
        ui.drawCard(x, cy, w, 54, true);
        int createBtnW = w < 580 ? 156 : 196;
        int modeDropW = Math.min(150, Math.max(108, (w - createBtnW - 44) / 3));
        int nameInputW = Math.max(96, w - 28 - modeDropW - 8 - createBtnW - 8);
        int modeDropX = x + 14 + nameInputW + 8;
        int createBtnX = modeDropX + modeDropW + 8;
        ui.drawTextInputWithIcon(inLineName, x + 14, cy + 11, nameInputW, 32, RtsIcons.Icon.LINES);
        final String[] modeKeys = { "PASSIVE", "BLACK_BOX", "SINGLE_MACHINE_PROXY" };
        String[] modeLabels = {
                RtsI18n.zhEn("被动保护区", "Passive Zone"),
                RtsI18n.zhEn("黑箱外包产线", "Black-Box Line"),
                RtsI18n.zhEn("外置 IO", "External IO")
        };
        int modeIdx = "BLACK_BOX".equals(newLineMode) ? 1 : ("SINGLE_MACHINE_PROXY".equals(newLineMode) ? 2 : 0);
        ui.drawDropdown("lines_new_mode", modeDropX, cy + 11, modeDropW, 32, modeLabels[modeIdx], modeLabels, modeIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { newLineMode = modeKeys[idx]; }
        });
        ui.drawIconTextButton(createBtnX, cy + 11, Math.max(120, (x + w - 14) - createBtnX), 32,
                RtsIcons.Icon.CUBE_3D,
                modeIdx == 2 ? RtsI18n.zhEn("3D 绑定外置 IO", "Bind IO in 3D") : w < 580
                        ? RtsI18n.zhEn("3D 划定产线区域", "Draw in 3D")
                        : RtsI18n.zhEn("+ 在 3D 中划定产线区域", "+ Draw Line Region in 3D"),
                "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                String nm = inLineName.value.trim();
                if (nm.isEmpty()) nm = RtsI18n.zhEn("新建产线 #", "New Line #") + (cachedAllLines.size() + 1);
                ProductionLine.Mode mode = "BLACK_BOX".equals(newLineMode)
                        ? ProductionLine.Mode.BLACK_BOX
                        : ("SINGLE_MACHINE_PROXY".equals(newLineMode)
                        ? ProductionLine.Mode.SINGLE_MACHINE_PROXY
                        : ProductionLine.Mode.PASSIVE);
                RegionDrawDraft.beginProductionLine(nm, mode);
                inLineName.value = "";
                lastLinesCacheMs = 0L;
                if (onOpen3DRegionDraft != null) {
                    onOpen3DRegionDraft.run();
                } else {
                    toast.accept(RtsI18n.zhEn("已准备好 3D 产线划区草稿：", "Prepared 3D line draft: ") + nm);
                }
            }
        }, null);

        String gq = activeGlobalFilter != null ? activeGlobalFilter.trim().toLowerCase(Locale.ROOT) : "";
        String fKey = RtsI18n.activeLanguageCode() + "|" + lineFilter + "|" + gq;
        if (cachedLinesFilterSrc != cachedAllLines || !fKey.equals(cachedLinesFilterKey)) {
            cachedLinesFilterSrc = cachedAllLines;
            cachedLinesFilterKey = fKey;
            List<ProductionLine> built = new ArrayList<>();
            for (ProductionLine pl : cachedAllLines) {
                if (!"ALL".equals(lineFilter) && !pl.mode.name().equals(lineFilter)) continue;
                if (!gq.isEmpty() && !pl.name.toLowerCase(Locale.ROOT).contains(gq)
                        && !formatLineModeLabel(pl.mode).toLowerCase(Locale.ROOT).contains(gq)) {
                    continue;
                }
                built.add(pl);
            }
            cachedFilteredLines = built;
        }
        List<ProductionLine> filtered = cachedFilteredLines;

        int listTop = cy + 66;
        int listH = Math.max(80, (y + h) - listTop);
        int rowH = 56;
        int vis = Math.max(1, listH / rowH);
        int lScroll = ui.registerScrollRegion("lines_list", x, listTop, w, listH, filtered.size(), vis);
        int rowW = filtered.size() > vis ? (w - 8) : w;
        int ly = listTop;
        for (int i = lScroll; i < filtered.size() && ly + rowH - 6 <= y + h; i++) {
            final ProductionLine pl = filtered.get(i);
            boolean hov = mx >= x && mx < x + rowW && my >= ly && my < ly + rowH - 6;
            ui.drawRow(x, ly, rowW, rowH - 6, false, hov);

            int delW = 36;
            int togW = 60;
            int redrawW = 98;
            int delX = x + rowW - delW - 10;
            int togX = delX - 6 - togW;
            int redrawX = togX - 6 - redrawW;
            String modeBadge = formatLineModeLabel(pl.mode);
            int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(modeBadge)) + 16;
            int chipX = redrawX - 8 - chipW;
            int textMaxW = Math.max(60, chipX - (x + 16) - 10);

            fBold.draw(fBold.trim(pl.name, textMaxW), x + 16, ly + 8, pal.ink);
            ui.drawChip(fr, chipX, ly + 14, modeBadge, pl.enabled ? "ok" : "warn");
            String regSummary;
            boolean machineIo = pl.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY;
            if (machineIo) {
                regSummary = pl.inputPorts.isEmpty() || pl.outputPorts.isEmpty()
                        ? RtsI18n.zhEn("待绑定输入箱和输出箱", "Bind both chests")
                        : pl.inputPorts.get(0).pos + " → " + pl.machinePos + " → " + pl.outputPorts.get(0).pos;
            } else if (pl.region != null) {
                int rw = pl.region.maxX - pl.region.minX + 1;
                int rh = pl.region.maxY - pl.region.minY + 1;
                int rd = pl.region.maxZ - pl.region.minZ + 1;
                regSummary = "[" + pl.region.minX + "," + pl.region.minY + "," + pl.region.minZ
                        + " → " + pl.region.maxX + "," + pl.region.maxY + "," + pl.region.maxZ
                        + "] (" + rw + "×" + rh + "×" + rd + ")";
            } else {
                regSummary = RtsI18n.zhEn("未划定 3D 区域", "No 3D region set");
            }
            String subTxt = (pl.enabled ? RtsI18n.zhEn("已启用", "Enabled") : RtsI18n.zhEn("已暂停", "Paused")) + " · " + regSummary;
            fSub.draw(fSub.trim(subTxt, textMaxW), x + 16, ly + 29, pal.muted);

            ui.drawIconTextButton(redrawX, ly + 11, redrawW, 28, RtsIcons.Icon.CUBE_3D,
                    machineIo ? RtsI18n.zhEn("绑定 IO", "Bind IO") : RtsI18n.zhEn("3D 重划", "3D Redraw"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    RegionDrawDraft.beginProductionLine(pl.id, pl.name, pl.mode);
                    lastLinesCacheMs = 0L;
                    if (onOpen3DRegionDraft != null) {
                        onOpen3DRegionDraft.run();
                    }
                }
            }, null);
            ui.drawIconTextButton(togX, ly + 11, togW, 28, null,
                    pl.enabled ? RtsI18n.zhEn("暂停", "Pause") : RtsI18n.zhEn("启用", "Enable"), "ghost", mx, my, new Runnable() {
                @Override public void run() { lastLinesCacheMs = 0L; toast.accept(api.setLineEnabled(pl.id, !pl.enabled).message); }
            }, null);
            ui.drawIconButton(delX, ly + 11, delW, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                @Override public void run() {
                    api.removeLine(pl.id);
                    lastLinesCacheMs = 0L;
                    toast.accept(RtsI18n.zhEn("已删除产线：", "Deleted line: ") + pl.name);
                }
            });
            ly += rowH;
        }
        ui.drawThinScrollBar(x + w - 5, listTop, listH, lScroll, vis, filtered.size());
        if (filtered.isEmpty()) {
            List<String> emptyLines = fReg.wrap(RtsI18n.zhEn(
                    "选择「外置 IO」给机器绑定两个独立箱子。单方块点机器，多方块点控制器。其他产线用两个角点划区。",
                    "Select External IO to bind two separate chests to a machine or multiblock controller. Use two corners for other line modes."),
                    Math.max(120, w - 36), 3);
            int emptyH = Math.max(68, 24 + emptyLines.size() * 18);
            ui.drawCard(x, ly, w, emptyH, false);
            int ey = ly + 18;
            for (String ln : emptyLines) {
                fReg.draw(ln, x + 18, ey, pal.muted);
                ey += 18;
            }
        }
    }

    static String formatLineModeLabel(ProductionLine.Mode mode) {
        if (mode == null) return RtsI18n.zhEn("未知", "Unknown");
        switch (mode) {
            case PASSIVE: return RtsI18n.zhEn("被动保护", "Passive");
            case BLACK_BOX: return RtsI18n.zhEn("黑箱外包", "Black-Box");
            case SINGLE_MACHINE_PROXY: return RtsI18n.zhEn("外置 IO", "External IO");
            default: return mode.name();
        }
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
        if (value.isEmpty()) { toast.accept("请先点选作物或输入名称"); return; }
        if (cachedAllCrops.isEmpty()) { toast.accept("作物列表尚未加载"); return; }
        for (CropsUiApi.CropCatalogEntry e : cachedAllCrops) {
            if (value.equalsIgnoreCase(e.displayName) || value.equalsIgnoreCase(e.id)
                    || value.equalsIgnoreCase(e.id.substring(e.id.lastIndexOf(':') + 1))) {
                cropSelection.target = e.id;
                selectedCropDisplay = e.displayName;
                saveCropSelection();
                toast.accept("已选定作物 " + e.displayName);
                return;
            }
        }
        toast.accept("没有匹配的完整名称，请直接点击搜索结果");
    }

    void startSelectedFarm(Consumer<String> toast) {
        CropPageState selected = cropSelection();
        CropsNhAutoController breeder = CropsNhAutoController.get();
        if (breeder.isActive()) { toast.accept("请先停止当前育种任务"); return; }
        if (selected.target.isEmpty()) { toast.accept("请先点选目标作物"); return; }
        CropsFarmZone main = RtsUiApi.crops().getZone(selected.main);
        if (main == null) { toast.accept("请先选择主田"); return; }
        List<CropsFarmZone> fields = new ArrayList<>();
        fields.add(main);
        for (String id : selected.parallel) {
            CropsFarmZone other = RtsUiApi.crops().getZone(id);
            if (other == null) { toast.accept("并行农田已删除，请重新选择"); return; }
            if (!id.equals(main.id)) fields.add(other);
        }
        saveCropSelection();
        boolean ok = breeder.startParallel(fields,selected.target,selected.improve,selected.growth,selected.gain,selected.resistance);
        if (ok) MuoniumIslandBridge.publishNotice("CropsNH 杂交启动", selected.target, "ok");
        lastCropsCacheMs = 0L;
        toast.accept(breeder.getStatusText());
    }

    void renderSpecial(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                       int scroll, final Consumer<String> toast, final Runnable openFarmDraft) {
        syncLanguageState();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        boolean compact = "crops".equals(specialTab) && h < 446;
        if (!compact) {
            fTitle.draw(fTitle.trim(RtsI18n.zhEn(
                    "特色自动化 · CropsNH 杂交 / 林业养蜂 / 神秘时代 4",
                    "Special Automation · CropsNH / Forestry Bees / Thaumcraft 4"), Math.max(120, w)), x, y, pal.ink);
            fSub.draw(fSub.trim(RtsI18n.zhEn(
                    "支持检索并选择全部已注册 CropsNH 作物与 Forestry/ExtraBees/MagicBees/GTNH 全部蜂种 · 防杂草 Gr≤23",
                    "Full registered CropsNH & Forestry/ExtraBees/MagicBees/GTNH bee catalogs · Weed-safe Gr≤23"), Math.max(120, w)),
                    x, y + 25, pal.muted);
        }
        int ty = compact ? y : y + 48;
        final String[] spKeys = { "crops", "bees", "tc4" };
        String[] spLabels = {
                RtsI18n.zhEn("CropsNH 全量杂交", "CropsNH Crossbreeding"),
                RtsI18n.zhEn("林业 / GTNH 养蜂", "Forestry / GTNH Bees"),
                RtsI18n.zhEn("神秘时代 4 研究", "Thaumcraft 4 Research")
        };
        RtsIcons.Icon[] spIcons = { RtsIcons.Icon.SPECIAL_LEAF, RtsIcons.Icon.AI_SPARK, RtsIcons.Icon.ORESIM };
        int spIdx = "bees".equals(specialTab) ? 1 : ("tc4".equals(specialTab) ? 2 : 0);
        ui.drawSegmentControl("special_tabs", x, ty, w, 36, spLabels, spIcons, spIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { specialTab = spKeys[idx]; }
        });

        int by = ty + 46;
        int bh = Math.max(200, h - (by - y));
        if ("crops".equals(specialTab)) {
            renderCropsTab(fr, ui, x, by, w, bh, mx, my, toast, openFarmDraft);
        } else if ("bees".equals(specialTab)) {
            renderBeesTab(fr, ui, x, by, w, bh, mx, my, toast);
        } else {
            renderTc4Tab(fr, ui, x, by, w, bh, mx, my, toast);
        }
    }

    private void renderCropsTab(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                                final Consumer<String> toast, final Runnable openFarmDraft) {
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
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        List<CropsFarmZone> zones = cachedCropZones;
        if (cropSelection.main.isEmpty() && zones.size() == 1) {
            cropSelection.main = zones.get(0).id;
            cropSelection.parallel.remove(cropSelection.main);
            saveCropSelection();
        }
        if (cachedCropCatSrc != cachedAllCrops || revealCrop) {
            for (CropsUiApi.CropCatalogEntry entry : cachedAllCrops) {
                if (entry.id.equalsIgnoreCase(cropSelection.target)) {
                    selectedCropDisplay = entry.displayName;
                    break;
                }
            }
        }

        int leftW = (int) (w * 0.60);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // ---- 左侧卡片：可扩展全图鉴作物选择器 + 预览 + 三维属性滑块 + 操作按钮 ----
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw(RtsI18n.zhEn(
                "全量 CropsNH 作物选择器 (" + cachedAllCrops.size() + " 种)",
                "CropsNH Crop Catalog (" + cachedAllCrops.size() + " species)"), x + 14, y + 12, pal.ink);
        String cropBadge = cs.active
                ? RtsI18n.zhEn("运行中", "Running")
                : (cs.available ? RtsI18n.zhEn("就绪", "Ready") : RtsI18n.zhEn("待安装", "Missing"));
        int cbW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(cropBadge)) + 16;
        ui.drawChip(fr, x + leftW - 14 - cbW, y + 10, cropBadge, cs.active ? "accent" : (cs.available ? "ok" : "warn"));

        // 输入文字只过滤列表，点击条目或按回车才更换目标。
        inCropTarget.onEnter = () -> selectCrop(inCropTarget.value, toast);
        inCropTarget.onChange = () -> ui.setScrollOffset("crops_catalog", 0);
        ui.drawTextInputWithIcon(inCropTarget, x + 14, y + 38, leftW - 104, 30, RtsIcons.Icon.SEARCH);
        ui.drawIconTextButton(x + leftW - 82, y + 38, 68, 30, RtsIcons.Icon.CHECK, RtsI18n.zhEn("指定", "Set"),
                "primary", mx, my, inCropTarget.onEnter, null);

        // 第 2 行：分类下拉框 + 阶级区间下拉框（当图鉴更新或界面语言切换时自动失效重建！）
        String activeLang = RtsI18n.activeLanguageCode();
        if (cachedCropCatSrc != cachedAllCrops || !activeLang.equals(cachedCropCatLang)) {
            cachedCropCatSrc = cachedAllCrops;
            cachedCropCatLang = activeLang;
            Set<String> catSet = new LinkedHashSet<>();
            int maxT = 13;
            for (CropsUiApi.CropCatalogEntry e : cachedAllCrops) {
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
                        ? RtsI18n.zhEn("全部分类 (" + cachedAllCrops.size() + ")", "All Categories (" + cachedAllCrops.size() + ")")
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
                RtsI18n.zhEn("全部等级 (T1–T" + maxTier + ")", "All Tiers (T1–T" + maxTier + ")"),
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

        // 固定高度且支持局部滚轮的作物图鉴滚动列表
        int footerReserve = 178;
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
            int chipW = ui.drawChip(fr, x + 20, drawY + 4, "T" + c.tier, c.tier >= 9 ? "accent" : "muted");
            int tx = x + 26 + chipW;
            int maxTw = Math.max(40, (x + 14 + rowW) - tx - 8);
            fReg.draw(fReg.trim(c.displayName + " (" + c.id + ")", maxTw), tx, drawY + 3, sel ? pal.trmAccentText() : pal.ink);
            String sub = c.category + (c.parentsSummary.isEmpty() ? (" · y-2: " + c.subSoilHint) : (" · " + c.parentsSummary));
            fSub.draw(fSub.trim(sub, maxTw), tx, drawY + 18, pal.muted);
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
                            ? RtsI18n.zhEn("正在后台加载 CropsNH 作物注册表，请稍候…", "Loading CropsNH crop registry in background…")
                            : RtsI18n.zhEn("未检测到 CropsNH 作物注册表。", "CropsNH runtime registry not found."))
                    : RtsI18n.zhEn("无匹配作物（共 " + cachedAllCrops.size() + " 种），请清空筛选或修改搜索。",
                            "No matching crops (out of " + cachedAllCrops.size() + "). Clear filters or change your search.");
            fSub.draw(fSub.trim(emptyCropMsg, leftW - 44), x + 22, listY + 10, pal.muted);
        }

        // 底部固定选中目标预览 + 生长/产量/抗性（Gr/Ga/Re）滑块 + 自动提纯开关 + 操作按钮
        int prevY = listY + listH + 6;
        String activeTarget = cropSelection.target;
        String activeLabel = !selectedCropDisplay.isEmpty() ? selectedCropDisplay : activeTarget;
        String pKey = activeLang + "|" + activeTarget + "|" + cropSelection.main;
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
            cachedPreviewPlan = crops.previewMutation(activeTarget, cropSelection.main);
        }
        CropsNhAutoController.MutationPlanSummary plan = cachedPreviewPlan;
        ui.drawRow(x + 14, prevY, leftW - 28, 42, !activeTarget.isEmpty(), false);
        fBold.draw(fBold.trim(RtsI18n.zhEn("当前目标：", "Target: ")
                + (activeLabel.isEmpty() ? RtsI18n.zhEn("（未指定）", "(None)") : activeLabel)
                + (activeTarget.isEmpty() ? "" : RtsI18n.zhEn("  ·  查看路线 ›", "  ·  View route ›")), leftW - 50), x + 22, prevY + 5, pal.trmAccentText());
        String planDesc = plan != null && plan.summaryText != null && !plan.summaryText.isEmpty()
                ? plan.summaryText
                : (!activeTarget.isEmpty()
                ? RtsI18n.zhEn("正在后台计算突变路径与双层土壤狙击槽…", "Calculating mutation path and dual-layer soil slots…")
                : (cs.statusText.isEmpty()
                        ? RtsI18n.zhEn("支持所有注册作物 · 自动计算双亲本与双层土壤狙击槽", "Supports all registered crops · Auto-plans parent pairs & soil blocks")
                        : cs.statusText));
        if (activeTarget.isEmpty()) planDesc = "点击上方作物选择目标";
        else ui.addHit(x + 14, prevY, leftW - 28, 42, () -> cropPanel = 1);
        fSub.draw(fSub.trim(cs.active ? cs.statusText : planDesc, leftW - 50), x + 22, prevY + 23, pal.muted);

        int slY = prevY + 48;
        int slGap = 12;
        int slW = Math.max(60, (leftW - 28 - slGap * 2) / 3);
        fSub.draw("Gr = " + cropSelection.growth + RtsI18n.zhEn(" (防草23)", " (Weed≤23)"), x + 14, slY, pal.ink);
        ui.drawSlider("c_gr", x + 14, slY + 16, slW, 1, 23, cropSelection.growth, new DoubleConsumer() {
            @Override public void accept(double v) { cropSelection.growth = (int) Math.round(v); changedStats = true; }
        });
        fSub.draw("Ga ≥ " + cropSelection.gain, x + 14 + slW + slGap, slY, pal.ink);
        ui.drawSlider("c_ga", x + 14 + slW + slGap, slY + 16, slW, 1, 31, cropSelection.gain, new DoubleConsumer() {
            @Override public void accept(double v) { cropSelection.gain = (int) Math.round(v); changedStats = true; }
        });
        fSub.draw("Re ≤ " + cropSelection.resistance, x + 14 + (slW + slGap) * 2, slY, pal.ink);
        ui.drawSlider("c_re", x + 14 + (slW + slGap) * 2, slY + 16, slW, 1, 31, cropSelection.resistance, new DoubleConsumer() {
            @Override public void accept(double v) { cropSelection.resistance = (int) Math.round(v); changedStats = true; }
        });

        int swY = slY + 38;
        fReg.draw(RtsI18n.zhEn("杂交出目标品种后自动提属性", "Auto-level Gr/Ga/Re after breeding target"), x + 14, swY + 2, pal.ink);
        ui.drawSwitch("crop_autostat", x + leftW - 52, swY, cropSelection.improve, new Runnable() {
            @Override public void run() { cropSelection.improve = !cropSelection.improve; saveCropSelection(); }
        });

        int btnY = y + h - 42;
        int gap = 8;
        int b1w = (int) ((leftW - 28 - gap * 2) * 0.44);
        int b2w = (int) ((leftW - 28 - gap * 2) * 0.32);
        int b3w = (leftW - 28 - gap * 2) - b1w - b2w;
        final String targetFinal = activeTarget;
        ui.drawIconTextButton(x + 14, btnY, b1w, 32, RtsIcons.Icon.PLAY, RtsI18n.zhEn("开始自动杂交", "Start Crossbreeding"), "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                startSelectedFarm(toast);
            }
        }, null);
        ui.drawIconTextButton(x + 14 + b1w + gap, btnY, b2w, 32, RtsIcons.Icon.BOLT, RtsI18n.zhEn("单步提属性", "Stat Level"), "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                CropsFarmZone z = crops.getZone(cropSelection.main);
                if (targetFinal.isEmpty() || z == null) { toast.accept("请先选择目标作物和主田"); return; }
                if (breeder.isActive()) { toast.accept("请先停止当前育种任务"); return; }
                saveCropSelection();
                UiActionResult r = crops.startAutoStatLevelInZone(z, targetFinal, cropSelection.growth, cropSelection.gain, cropSelection.resistance);
                lastCropsCacheMs = 0L;
                toast.accept(r.message);
            }
        }, null);
        ui.drawIconTextButton(x + 14 + b1w + b2w + gap * 2, btnY, b3w, 32, RtsIcons.Icon.STOP, RtsI18n.zhEn("停止", "Stop"), "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                crops.stop();
                lastCropsCacheMs = 0L;
                toast.accept(RtsI18n.zhEn("已停止 CropsNH 农业自动化", "Stopped CropsNH automation"));
            }
        }, null);

        // ---- 右侧卡片：农田区域管理（支持滚动） ----
        ui.drawCard(rightX, y, rightW, h, false);
        int tabWidth = (rightW - 24) / 3;
        String[] tabs = {"农田 " + zones.size(), "路线", "种子库"};
        for (int tab = 0; tab < tabs.length; tab++) {
            final int choice = tab;
            int tx = rightX + 12 + tab * tabWidth;
            ui.drawRow(tx, y+8, tabWidth-3, 26, tab == cropPanel, false);
            fBold.draw(tabs[tab], tx+6, y+13, tab == cropPanel ? pal.trmAccentText() : pal.ink);
            ui.addHit(tx,y+8,tabWidth-3,26, () -> { cropPanel = choice; lastBankMs = 0; });
        }
        if (cs.active || breeder.hasCheckpoint()) {
            ui.drawIconTextButton(rightX+12,y+40,rightW-24,26,RtsIcons.Icon.PLAY,
                    cs.active ? "暂停并保存进度" : "恢复上次育种", "ghost", mx,my, () -> {
                        if (breeder.isActive()) breeder.pauseBreeding();
                        else breeder.resumeBreeding();
                        toast.accept(breeder.getStatusText());
                        lastCropsCacheMs = 0;
                    },null);
        } else {
            fSub.draw(fSub.trim(cropPanel == 0 ? "点名称选主田，打开其他田的开关并行培育"
                    : cropPanel == 1 ? "按亲本依赖顺序显示，红色为缺口" : "历史属性不计入可用库存", rightW-30),
                    rightX+14,y+46,pal.muted);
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
                if (lines.isEmpty()) lines.add("尚未发现种子");
            } else if (plan != null) {
                if (!plan.reachable || plan.alreadyOwned) {
                    wrapCropLine(lines,planDesc,fSub,rightW-45);
                    if (!plan.reachable) warn = lines.size();
                }
                int n = 0;
                Map<String,Integer> steps = new HashMap<>();
                for (CropsNhPlanner.CropMutationEdge e : plan.chain) {
                    String key = CropsNhPlanner.normalizeId(e.outputCrop);
                    steps.put(key,++n);
                    wrapCropLine(lines,"#" + n + " " + e.outputCrop + (e.poolMutation ? " · 概率" : ""),fSub,rightW-45);
                    if (e.poolMutation && e.parents.size() == 2 && e.parents.get(0).equals(e.parents.get(1))) {
                        wrapCropLine(lines,"  同种亲本 × 2 株 · " + e.parents.get(0) + "（不保证一次成功）",fSub,rightW-45);
                        continue;
                    }
                    for (String parent : e.parents) {
                        Integer source = steps.get(CropsNhPlanner.normalizeId(parent));
                        wrapCropLine(lines,"  └ " + parent + (source == null ? " · 现有" : " ← #" + source),fSub,rightW-45);
                    }
                }
                if (plan.reachable && !plan.chain.isEmpty()) wrapCropLine(lines,plan.step0SnipePlan == null ? "" : plan.step0SnipePlan.summary,fSub,rightW-45);
            }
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
            ui.drawRow(rightX + 12, zy, zRowW, 42, sel, hov);
            fBold.draw(fBold.trim(z.name + " (" + z.widthX() + "×" + z.lengthZ() + ")", zRowW - 96), rightX + 20, zy + 5, pal.ink);
            fSub.draw(fSub.trim((sel ? "主田 " : "") + "Y=" + z.y + " · (" + z.minX + "," + z.minZ + ")", zRowW - 94), rightX + 20, zy + 22, pal.muted);
            if (!sel) ui.drawSwitch("crop_extra_"+z.id, rightX + zRowW - 68, zy + 10, cropSelection.parallel.contains(z.id),
                    () -> { if (!cropSelection.parallel.add(z.id)) cropSelection.parallel.remove(z.id); saveCropSelection(); });
            ui.addHit(rightX + 12, zy, zRowW - 84, 42, new Runnable() {
                @Override public void run() { cropSelection.main = z.id; cropSelection.parallel.remove(z.id); saveCropSelection(); }
            });
            ui.drawIconButton(rightX + 12 + zRowW - 34, zy + 7, 28, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                @Override
                public void run() {
                    if (breeder.isActive()) { toast.accept("请先暂停育种"); return; }
                    cropSelection.parallel.remove(z.id);
                    crops.removeZone(z.id);
                    if (z.id.equals(cropSelection.main)) cropSelection.main = "";
                    saveCropSelection();
                    lastCropsCacheMs = 0L;
                    toast.accept(RtsI18n.zhEn("已移除农田区：", "Removed farm zone: ") + z.name);
                }
            });
            zy += zStep;
        }
        ui.drawThinScrollBar(rightX + rightW - 12, zListY + 2, zListH - 4, zScroll, zVis, zones.size());
        if (zones.isEmpty()) {
            ui.drawRow(rightX + 12, zListY, rightW - 24, 52, false, false);
            fSub.draw(RtsI18n.zhEn("暂无已登记农田区。", "No registered farm zones yet."), rightX + 20, zListY + 9, pal.ink);
            fSub.draw(fSub.trim(RtsI18n.zhEn("点下方「3D 框选」划定农田。", "Draw a farm below in 3D."), rightW - 40), rightX + 20, zListY + 28, pal.muted);
        }

        CropsFarmZone main = crops.getZone(cropSelection.main);
        int redrawW = main == null ? 0 : 78;
        ui.drawTextInputWithIcon(inZoneName, rightX + 12, y + h - 82, rightW - 24 - redrawW, 30, RtsIcons.Icon.SPECIAL_LEAF);
        if (main != null) {
            ui.drawIconTextButton(rightX + rightW - 84, y + h - 82, 72, 30, null, "重划主田", "ghost", mx, my, () -> {
                if (breeder.isActive()) { toast.accept("请先停止育种再重划"); return; }
                saveCropSelection();
                RegionDrawDraft.beginFarm(main.name,main.id);
                openFarmDraft.run();
            },null);
        }
        String name = inZoneName.value.trim().isEmpty() ? "杂交农田 #" + (zones.size() + 1) : inZoneName.value.trim();
        int half = (rightW - 30) / 2;
        ui.drawIconTextButton(rightX + 12, y + h - 42, half, 32, half >= 105 ? RtsIcons.Icon.CUBE_3D : null,
                "3D 框选", "primary", mx, my, () -> {
                    saveCropSelection();
                    RegionDrawDraft.beginFarm(name,null);
                    openFarmDraft.run();
                },null);
        ui.drawIconTextButton(rightX + 18 + half, y + h - 42, half, 32, half >= 112 ? RtsIcons.Icon.PLUS : null,
                "脚下 7×7", "ghost", mx, my, () -> {
                    BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
                    if (feet == null) { toast.accept("需先进入世界"); return; }
                    saveCropSelection();
                    UiActionResult result = crops.createAndSaveZone(null,name,feet.x-3,feet.z-3,feet.x+3,feet.z+3,feet.y,null);
                    if (result.ok) {
                        cropSelection = CropPageState.load(CropsFarmZoneStore.get());
                        inZoneName.value = "";
                        lastCropsCacheMs = 0L;
                        revealZone = true;
                    }
                    toast.accept(result.message);
                }, null);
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
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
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
        fBold.draw(RtsI18n.zhEn("附近蜂箱与育种控制", "Nearby Apiaries & Breeding Control"), x + 14, y + 12, pal.ink);
        String beeStateTxt = bs.active
                ? RtsI18n.zhEn("第 " + bs.generationsCompleted + " 代", "Gen " + bs.generationsCompleted)
                : RtsI18n.zhEn("待机", "Idle");
        int bsW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(beeStateTxt)) + 16;
        ui.drawChip(fr, x + leftW - 14 - bsW, y + 10, beeStateTxt, bs.active ? "accent" : "ok");

        fSub.draw(RtsI18n.zhEn(
                "蜂箱扫描半径：" + beeRadius + " 格  ·  已发现蜂箱：" + cachedNearbyApiaries + " 个",
                "Scan Radius: " + beeRadius + "m  ·  Found Apiaries: " + cachedNearbyApiaries), x + 14, y + 40, pal.muted);
        ui.drawSlider("bee_rad", x + 14, y + 58, leftW - 28, 8, 64, beeRadius, new DoubleConsumer() {
            @Override public void accept(double v) { beeRadius = (int) Math.round(v); }
        });

        // 固定的当前选中目标蜂种卡片
        int selY = y + 88;
        int selH = 128;
        ui.drawRow(x + 14, selY, leftW - 28, selH, !selectedBeeCanonical.isEmpty(), false);
        String modTag = selectedBeeMod.isEmpty() ? "Forestry" : selectedBeeMod;
        ui.drawChip(fr, x + 22, selY + 8, modTag, "accent");
        String selTitle = selectedBeeDisplay.isEmpty()
                ? RtsI18n.zhEn("（请从右侧选择蜂种）", "(Select a bee species on the right)")
                : (selectedBeeDisplay + " (" + selectedBeeCanonical + ")");
        fBold.draw(fBold.trim(selTitle, leftW - 44), x + 22, selY + 36, pal.ink);
        fSub.draw(fSub.trim(RtsI18n.zhEn("亲本链：", "Parents: ")
                + (selectedBeeParents.isEmpty() ? RtsI18n.zhEn("自动检索最短育种链", "Auto shortest breeding chain") : selectedBeeParents), leftW - 44), x + 22, selY + 56, pal.muted);
        fSub.draw(fSub.trim(RtsI18n.zhEn("状态：", "Status: ")
                + (bs.statusText.isEmpty() ? RtsI18n.zhEn("准备就绪", "Ready") : bs.statusText), leftW - 44), x + 22, selY + 74, pal.muted);

        int bGap = 8;
        int bwStart = (leftW - 44 - bGap) * 2 / 3;
        int bwStop = (leftW - 44 - bGap) - bwStart;
        ui.drawIconTextButton(x + 22, selY + selH - 36, bwStart, 28, RtsIcons.Icon.PLAY, RtsI18n.zhEn("启动自动育种", "Start Breeding"), "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                String t = !selectedBeeCanonical.isEmpty() ? selectedBeeCanonical : inBeeCustom.value.trim();
                UiActionResult r = bees.startBreeding(t);
                if (r.ok) MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("养蜂育种启动", "Bee Breeding Started"), t, "ok");
                lastBeesCacheMs = 0L;
                toast.accept(r.message);
            }
        }, null);
        ui.drawIconTextButton(x + 22 + bwStart + bGap, selY + selH - 36, bwStop, 28, RtsIcons.Icon.STOP, RtsI18n.zhEn("停止", "Stop"), "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                bees.stop();
                lastBeesCacheMs = 0L;
                toast.accept(RtsI18n.zhEn("已停止养蜂自动化", "Stopped bee breeding automation"));
            }
        }, null);

        // 左侧卡片底部的自定义运行时蜂种手动输入框
        fSub.draw(RtsI18n.zhEn("自定义指定任意蜂种 ID / 名称：", "Custom bee species ID / name:"), x + 14, y + h - 78, pal.muted);
        ui.drawTextInputWithIcon(inBeeCustom, x + 14, y + h - 60, leftW - 96, 30, RtsIcons.Icon.AI_SPARK);
        ui.drawIconTextButton(x + leftW - 74, y + h - 60, 60, 30, RtsIcons.Icon.PLAY, RtsI18n.zhEn("育种", "Breed"), "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                String q = inBeeCustom.value.trim();
                if (q.isEmpty()) return;
                selectedBeeCanonical = q;
                selectedBeeDisplay = q;
                selectedBeeMod = RtsI18n.zhEn("自定义", "Custom");
                selectedBeeParents = RtsI18n.zhEn("运行时自动检索", "Auto runtime lookup");
                UiActionResult r = bees.startBreeding(q);
                toast.accept(r.message);
            }
        }, null);

        // ---- 右侧卡片：可扩展全图鉴蜂种选择器（覆盖 Forestry/ExtraBees/MagicBees/GTNH 全部蜂种！） ----
        ui.drawCard(rightX, y, rightW, h, false);
        fBold.draw(RtsI18n.zhEn(
                "全量蜂种选择器 (" + cachedAllBees.size() + " 种已注册蜂种)",
                "Bee Species Catalog (" + cachedAllBees.size() + " registered)"), rightX + 14, y + 12, pal.ink);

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
                        ? RtsI18n.zhEn("全部来源 (" + cachedAllBees.size() + ")", "All Mods (" + cachedAllBees.size() + ")")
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

        fSub.draw(fSub.trim(RtsI18n.zhEn(
                "匹配 " + filtered.size() + " / " + cachedAllBees.size() + " 蜂种 · 滚轮浏览或直接搜索，点击选定/启动育种",
                "Matched " + filtered.size() + " / " + cachedAllBees.size() + " species · Scroll or search, click to select/breed"),
                rightW - 28), rightX + 14, y + 74, pal.muted);

        int listY = y + 92;
        int listH = Math.max(80, h - 104);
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

            int txtMax = Math.max(60, rowW - 82);
            fReg.draw(fReg.trim(b.displayName + " (" + b.canonicalName + ")", txtMax), rightX + 20, byPos + 3, sel ? pal.trmAccentText() : pal.ink);
            fSub.draw(fSub.trim(b.modName + " · " + b.parentsSummary + " (" + b.chancePercent + "%)", txtMax), rightX + 20, byPos + 18, pal.muted);

            ui.addHit(rightX + 12, byPos, Math.max(40, rowW - 66), rowStep - 3, new Runnable() {
                @Override
                public void run() {
                    selectedBeeCanonical = b.canonicalName;
                    selectedBeeDisplay = b.displayName;
                    selectedBeeParents = b.parentsSummary;
                    selectedBeeMod = b.modName;
                }
            });
            ui.drawIconTextButton(rightX + 12 + rowW - 58, byPos + 4, 52, 25, null, RtsI18n.zhEn("育种", "Breed"), sel ? "primary" : "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    selectedBeeCanonical = b.canonicalName;
                    selectedBeeDisplay = b.displayName;
                    selectedBeeParents = b.parentsSummary;
                    selectedBeeMod = b.modName;
                    UiActionResult r = bees.startBreeding(b.canonicalName);
                    if (r.ok) MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("养蜂育种启动", "Bee Breeding Started"), b.displayName, "ok");
                    toast.accept(r.message);
                }
            }, null);
            byPos += rowStep;
        }
        ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, bScroll, vis, filtered.size());
        if (filtered.isEmpty()) {
            ui.drawRow(rightX + 12, listY, rightW - 24, 38, false, false);
            String emptyBeeMsg = cachedAllBees.isEmpty()
                    ? (bs.available
                            ? RtsI18n.zhEn("正在后台加载 Forestry / GTNH 蜂种目录，请稍候…", "Loading Forestry / GTNH bee species catalog…")
                            : RtsI18n.zhEn("未检测到 Forestry 蜂种注册表，可在左侧直接输入目标蜂种 ID。", "Forestry species registry not found; enter species ID on the left."))
                    : RtsI18n.zhEn("无匹配蜂种，请调整来源筛选或关键词。", "No matching bee species. Adjust mod filter or search query.");
            fSub.draw(fSub.trim(emptyBeeMsg, rightW - 44), rightX + 20, listY + 11, pal.muted);
        }
    }

    private void renderTc4Tab(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                              final Consumer<String> toast) {
        final Tc4UiApi tc4 = RtsUiApi.tc4();
        long now = System.currentTimeMillis();
        if (cachedTc4Status == null || (now - lastTc4CacheMs) >= 150L) {
            lastTc4CacheMs = now;
            cachedTc4Status = tc4.getStatus();
        }
        Tc4UiApi.Tc4StatusSnapshot ts = cachedTc4Status;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(15f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);

        ui.drawCard(x, y, w, 172, true);
        fBold.draw(fBold.trim(RtsI18n.zhEn(
                "神秘时代 4 (Thaumcraft 4) 研究台全自动连线求解",
                "Thaumcraft 4 Research Table Auto-Solver"), w - 124), x + 18, y + 18, pal.ink);
        String tcChip = ts.busy
                ? RtsI18n.zhEn("求解中", "Solving")
                : (ts.available ? RtsI18n.zhEn("已就绪", "Ready") : RtsI18n.zhEn("未安装", "Missing"));
        int tcChipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(tcChip)) + 16;
        ui.drawChip(fr, x + w - 18 - tcChipW, y + 15, tcChip, ts.busy ? "accent" : "ok");
        fReg.draw(fReg.trim(RtsI18n.zhEn(
                "打开 TC4 研究台并放入研究笔记后，点击下方按钮自动计算最短六边形要素链路并执行连线。",
                "Open a TC4 Research Table with a Research Note inside, then click below to auto-solve the hex aspect chain."), w - 36), x + 18, y + 46, pal.muted);
        fReg.draw(fReg.trim(RtsI18n.zhEn("当前状态：", "Status: ")
                + (ts.lastStatus.isEmpty() ? RtsI18n.zhEn("等待研究台界面打开", "Waiting for Research Table GUI") : ts.lastStatus), w - 36), x + 18, y + 72, pal.ink);

        ui.drawIconTextButton(x + 18, y + 112, 184, 36, RtsIcons.Icon.AI_SPARK,
                RtsI18n.zhEn("立即求解当前笔记", "Solve Current Note"), "primary", mx, my, new Runnable() {
            @Override public void run() { lastTc4CacheMs = 0L; toast.accept(tc4.solveOpenResearchTable().message); }
        }, null);
    }

    // =========================================================================
    //  路由 8：OreSim 矿脉 + 油田勘探 + 完整 SeedCracker 种子反推 + ESP 透视配置
    // =========================================================================

    void renderOreSim(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                      int scroll, final Consumer<String> toast) {
        syncLanguageState();
        final OreSimUiApi ore = RtsUiApi.oresim();
        long now = System.currentTimeMillis();
        if (cachedOreSimStatus == null || (now - lastOreStatusMs) >= 150L) {
            lastOreStatusMs = now;
            cachedOreSimStatus = ore.getStatus();
        }
        // 仅在切换到 "cracker" 子标签页时才轮询开销较大的 SeedCracker 观测与信息熵快照！
        if ("cracker".equals(oreTab) && (cachedSeedCrackerSnap == null || (now - lastSeedCrackerMs) >= 150L)) {
            lastSeedCrackerMs = now;
            cachedSeedCrackerSnap = ore.getSeedCrackerStatus();
        }
        final OreSimUiApi.OreSimStatusSnapshot st = cachedOreSimStatus;
        final OreSimUiApi.SeedCrackerSnapshot sc = cachedSeedCrackerSnap;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        String srcName = formatSeedSourceLabel(st.seedSource);
        String seedBadge = st.predictionBlocked ? RtsI18n.zhEn("核对未通过，预测暂停", "Check failed · paused") : st.hasSeed
                ? (srcName + ": " + st.activeSeed)
                : RtsI18n.zhEn("未配置种子 (可反推)", "No Seed (Recovery Available)");
        String badgeTone = !st.hasSeed || st.seedSource == MiningManager.SeedSource.ORE_ONLY
                ? "warn" : st.seedSource == MiningManager.SeedSource.CRACKED ? "accent" : "ok";
        int sbW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(seedBadge)) + 16;
        fTitle.draw(fTitle.trim(RtsI18n.zhEn(
                "矿脉与油田雷达 · 种子反推",
                "Ore and Oil Radar · Seed Recovery"), Math.max(120, w - sbW - 14)), x, y, pal.ink);
        ui.drawChip(fr, x + w - sbW, y + 2, seedBadge, badgeTone);
        String espSummary = st.espEnabled
                ? (st.espStyle.displayLabel() + RtsI18n.zhEn(" (" + st.espRangeBlocks + "格)", " (" + st.espRangeBlocks + "m)"))
                : RtsI18n.zhEn("关闭", "OFF");
        String minerSummary = st.minerStatus.isEmpty() ? RtsI18n.zhEn("待机", "Idle") : st.minerStatus;
        fSub.draw(fSub.trim(RtsI18n.zhEn(
                terrainLabel(st) + " · 半径 " + oreRadiusChunks + "ch · ESP " + espSummary + " · " + minerSummary,
                terrainLabel(st) + " · Radius " + oreRadiusChunks + "ch · ESP " + espSummary + " · " + minerSummary), Math.max(120, w)), x, y + 25, pal.muted);

        // 4 个带滑动指示的 TRM-UI 标签页（与定稿 Web 预览版 1:1 对齐！）
        int ty = y + 46;
        final String[] oreKeys = { "veins", "oil", "cracker", "esp" };
        String crackerTabLabel = sc != null
                ? (RtsI18n.zhEn("✦ 种子反推", "✦ Seed Recovery") + " (" + (sc.structures.size() + sc.gtnhVeins.size()) + ")")
                : RtsI18n.zhEn("✦ 种子反推", "✦ Seed Recovery");
        String[] oreLabels = {
                RtsI18n.zhEn("GTNH 矿脉预测", "GTNH Ore Veins"),
                RtsI18n.zhEn("地下流体油田", "Underground Oil"),
                crackerTabLabel,
                RtsI18n.zhEn("ESP 透视配置", "ESP Settings")
        };
        int activeTabIdx = "oil".equals(oreTab) ? 1 : ("cracker".equals(oreTab) ? 2 : ("esp".equals(oreTab) ? 3 : 0));
        ui.drawTabs("oresim_main_tabs", x, ty, w, 34, oreLabels, activeTabIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { oreTab = oreKeys[idx]; }
        });

        int by = ty + 42;
        int bh = Math.max(160, (y + h) - by);
        String effOreQuery = inOreQuery.value.trim();
        if (effOreQuery.isEmpty() && activeGlobalFilter != null && !activeGlobalFilter.trim().isEmpty()) {
            effOreQuery = activeGlobalFilter.trim();
        }
        final String queryFinal = effOreQuery;
        String activeLang = RtsI18n.activeLanguageCode();

        if ("veins".equals(oreTab)) {
            ui.drawTextInputWithIcon(inOreQuery, x, by, Math.max(140, w - 340), 32, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + w - 332, by, 102, 32, RtsIcons.Icon.AI_SPARK, RtsI18n.zhEn("读取单人", "SP Seed"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    boolean ok = ore.tryAutoDetectSingleplayerSeed();
                    lastOreStatusMs = 0L;
                    lastVeinsQueryMs = 0L;
                    lastOilsQueryMs = 0L;
                    toast.accept(ok
                            ? RtsI18n.zhEn("已自动读取单人存档 64 位种子", "Loaded 64-bit world seed from singleplayer save")
                            : RtsI18n.zhEn("联机服无本地单人存档，请前往「种子反推」", "Multiplayer server has no local save · Open Seed Recovery"));
                }
            }, null);
            ui.drawIconTextButton(x + w - 222, by, 106, 32, RtsIcons.Icon.ORESIM, RtsI18n.zhEn("✦ 种子反推", "✦ Seed Recovery"), "primary", mx, my, new Runnable() {
                @Override public void run() { oreTab = "cracker"; }
            }, null);
            ui.drawIconTextButton(x + w - 108, by, 108, 32, RtsIcons.Icon.STOP, RtsI18n.zhEn("停止采矿", "Stop Miner"), "danger", mx, my, new Runnable() {
                @Override public void run() {
                    ore.stopMiner();
                    lastOreStatusMs = 0L;
                    toast.accept(RtsI18n.zhEn("已停止 OreSim 自动采矿", "Stopped OreSim auto-miner"));
                }
            }, null);

            BlockPos3 oreFeet = RtsUiApi.world().getPlayerFeet();
            int pcx = oreFeet != null ? (oreFeet.x >> 4) : 0;
            int pcz = oreFeet != null ? (oreFeet.z >> 4) : 0;
            String vKey = activeLang + "|" + st.hasSeed + "|" + st.activeSeed + "|" + oreRadiusChunks + "|" + pcx + "," + pcz + "|" + queryFinal;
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
            fReg.draw(RtsI18n.zhEn("背包满时继续采矿", "Keep mining when inventory is full"), x + 8, switchY + 2, pal.ink);
            ui.drawSwitch("miner_continue_when_full", x + w - 52, switchY, RtsConfig.continueMiningWhenFull, () -> {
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
                fBold.draw(fBold.trim(vp.roll.vein.displayName + "  (" + Math.round(vp.distanceBlocks) + "m)", Math.max(60, rowW - 204)), x + 14, ly + 5, pal.ink);
                fSub.draw(fSub.trim(RtsI18n.zhEn("预计位置 (", "Estimate (") + cx + ", Y=" + cy + ", " + cz + ") · " + vp.roll.vein.summaryOres(), Math.max(60, rowW - 204)), x + 14, ly + 21, pal.muted);
                ui.drawIconTextButton(x + rowW - 182, ly + 5, 84, 28, RtsIcons.Icon.WORLD, RtsI18n.zhEn("导航前往", "Walk To"), "ghost", mx, my, new Runnable() {
                    @Override public void run() { toast.accept(RtsUiApi.world().walkTo(new BlockPos3(cx, cy, cz), 2).message); }
                }, null);
                ui.drawIconTextButton(x + rowW - 90, ly + 5, 84, 28, RtsIcons.Icon.PLAY, RtsI18n.zhEn("自动挖矿", "Mine Vein"), "primary", mx, my, new Runnable() {
                    @Override public void run() { lastOreStatusMs = 0L; toast.accept(ore.startMineVein(vp.roll, queryFinal).message); }
                }, null);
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
            ui.drawTextInputWithIcon(inOreQuery, x, by, Math.max(160, w - 122), 32, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + w - 114, by, 114, 32, RtsIcons.Icon.ORESIM, RtsI18n.zhEn("✦ 种子反推", "✦ Seed Recovery"), "primary", mx, my, new Runnable() {
                @Override public void run() { oreTab = "cracker"; }
            }, null);

            BlockPos3 oilFeet = RtsUiApi.world().getPlayerFeet();
            int ocx = oilFeet != null ? (oilFeet.x >> 4) : 0;
            int ocz = oilFeet != null ? (oilFeet.z >> 4) : 0;
            String oKey = activeLang + "|" + st.hasSeed + "|" + st.seedSource + "|" + st.activeSeed + "|" + ocx + "," + ocz + "|" + queryFinal;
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
                int oilTxtMax = Math.max(60, rowW - 124);
                fBold.draw(fBold.trim(oil.fluidDisplayName + " · " + oil.litersPerCycle + " L/cycle", oilTxtMax), x + 14, ly + 5, pal.ink);
                fSub.draw(fSub.trim(RtsI18n.zhEn(
                        "区块 (" + oil.chunkX + ", " + oil.chunkZ + ") · 坐标 (" + ox + ", " + oz + ")",
                        "Chunk (" + oil.chunkX + ", " + oil.chunkZ + ") · Pos (" + ox + ", " + oz + ")"), oilTxtMax), x + 14, ly + 21, pal.muted);
                ui.drawIconTextButton(x + rowW - 102, ly + 5, 94, 28, RtsIcons.Icon.WORLD, RtsI18n.zhEn("导航前往", "Walk To"), "ghost", mx, my, new Runnable() {
                    @Override public void run() { toast.accept(RtsUiApi.world().walkTo(new BlockPos3(ox, 65, oz), 2).message); }
                }, null);
                ly += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listY + 2, listH - 4, oScroll, vis, oils.size());
            if (oils.isEmpty()) {
                String emptyOilMessage = st.predictionBlocked
                        ? RtsI18n.zhEn("种子核对未通过，油田预测已暂停。", "Seed check failed. Oil predictions paused.")
                        : st.seedSource == MiningManager.SeedSource.ORE_ONLY
                        ? RtsI18n.zhEn("当前仅启用矿脉预测。请在「种子反推」里应用完整种子。若旧记录就是完整种子，重新应用一次即可。",
                                "Ores only. Apply the full seed in Seed Recovery. If the old value is complete, reapply it once.")
                        : RtsI18n.zhEn("暂无匹配油田。请检查搜索条件及世界种子。",
                                "No matching oilfields. Check the filter and the world seed.");
                List<String> eLines = fReg.wrap(emptyOilMessage,
                        Math.max(120, w - 32), 2);
                ui.drawCard(x, listY, w, Math.max(60, 22 + eLines.size() * 18), false);
                int ey = listY + 16;
                for (String ln : eLines) { fReg.draw(ln, x + 16, ey, pal.muted); ey += 18; }
            }
        } else if ("cracker".equals(oreTab)) {
            OreSimUiApi.SeedCrackerSnapshot liveSc = sc != null ? sc : ore.getSeedCrackerStatus();
            renderSeedCrackerTab(fr, ui, ore, st, liveSc, x, by, w, bh, mx, my, toast);
        } else {
            renderOreEspTab(fr, ui, ore, st, x, by, w, bh, mx, my, toast);
        }
    }

    private static String terrainLabel(OreSimUiApi.OreSimStatusSnapshot st) {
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
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        RtsTrueTypeFont fMono = RtsTrueTypeFont.mono(11.5f, true);

        // 顶部通栏世界种子管理卡片（64 位完整种子 / 48 位底层状态 S48）
        int topH = 66;
        ui.drawCard(x, y, w, topH, false);
        String info = terrainLabel(st);
        if (st.evidence.checked() > 0) {
            info += RtsI18n.zhEn(" · 矿脉吻合 ", " · Vein matches ") + st.evidence.matched() + "/" + st.evidence.checked();
        }
        info += st.predictionBlocked ? RtsI18n.zhEn(" · 请核对种子并重扫", " · Verify seed and rescan")
                : RtsI18n.zhEn(" · S48 仅预测矿脉", " · S48 for ores only");
        fBold.draw(fBold.trim(info, w - 28), x + 14, y + 8, st.predictionBlocked ? pal.trmWarn() : pal.ink);
        int btnApplyW = 102;
        int btnSpW = 116;
        int btnClearW = 68;
        int inputW = Math.max(110, w - 28 - btnApplyW - btnSpW - btnClearW - 18);
        ui.drawTextInputWithIcon(inOreSeed, x + 14, y + 29, inputW, 28, RtsIcons.Icon.ORESIM);
        int bx = x + 20 + inputW;
        ui.drawIconTextButton(bx, y + 29, btnApplyW, 28, RtsIcons.Icon.CHECK, RtsI18n.zhEn("应用种子", "Apply Seed"), "primary", mx, my, new Runnable() {
            @Override public void run() { lastOreStatusMs = 0L; lastVeinsQueryMs = 0L; lastOilsQueryMs = 0L; toast.accept(ore.parseAndApplySeed(inOreSeed.value, true).message); }
        }, null);
        bx += btnApplyW + 6;
        ui.drawIconTextButton(bx, y + 29, btnSpW, 28, RtsIcons.Icon.AI_SPARK, RtsI18n.zhEn("读取单人存档", "Read SP Save"), "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                boolean ok = ore.tryAutoDetectSingleplayerSeed();
                lastOreStatusMs = 0L;
                lastVeinsQueryMs = 0L;
                lastOilsQueryMs = 0L;
                toast.accept(ok
                        ? RtsI18n.zhEn("已自动读取单人存档种子", "Loaded world seed from singleplayer save")
                        : RtsI18n.zhEn("非单人存档，请使用下方种子反推", "Not a singleplayer world · Use Seed Recovery below"));
            }
        }, null);
        bx += btnSpW + 6;
        ui.drawIconTextButton(bx, y + 29, Math.max(btnClearW, (x + w - 14) - bx), 28, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("清空", "Clear"), "danger", mx, my, new Runnable() {
            @Override public void run() {
                ore.clearSeed();
                inOreSeed.value = "";
                lastOreStatusMs = 0L;
                lastVeinsQueryMs = 0L;
                lastOilsQueryMs = 0L;
                toast.accept(RtsI18n.zhEn("已清空世界种子", "Cleared world seed"));
            }
        }, null);

        // 下方双栏 SeedCracker 工作区
        int bodyY = y + topH + 10;
        int bodyH = Math.max(180, h - topH - 10);
        int leftW = (int) (w * 0.52);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // ---- 左侧卡片：WorldFeatureScanner 特征扫描 + 信息熵进度 + 两阶段多线程求解器 ----
        ui.drawCard(x, bodyY, leftW, bodyH, false);
        String stLabel = sc.status == GtnhSeedCracker.Status.IDLE
                ? (sc.canStartCrack ? RtsI18n.zhEn("可启动", "Ready") : RtsI18n.zhEn("观测不足", "Need Obs"))
                : formatCrackerStatusLabel(sc.status);
        String stTone = switch (sc.status) {
            case CRACKED -> "ok";
            case CRACKING_48, LIFTING_64, ORE_ONLY -> "accent";
            case IDLE -> sc.canStartCrack ? "ok" : "warn";
            default -> "warn";
        };
        int stW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(stLabel)) + 16;
        fBold.draw(fBold.trim(RtsI18n.zhEn("被动特征扫描与种子反推", "Feature Scanner · Seed Recovery"), Math.max(80, leftW - 36 - stW)), x + 14, bodyY + 10, pal.ink);
        ui.drawChip(fr, x + leftW - 14 - stW, bodyY + 8, stLabel, stTone);

        // 自动扫描开关行
        int asY = bodyY + 34;
        ui.drawRow(x + 14, asY, leftW - 28, 30, false, false);
        fReg.draw(fReg.trim(RtsI18n.zhEn("自动后台扫描周围区块 (≤2ch/tick 零卡顿)", "Auto-scan nearby chunks (≤2ch/tick lag-free)"), leftW - 84), x + 22, asY + 7, pal.ink);
        ui.drawSwitch("seed_autoscan", x + leftW - 58, asY + 5, sc.autoScan, new Runnable() {
            @Override public void run() { ore.setAutoScanSeedFeatures(!sc.autoScan); }
        });

        // 5 项实时特征观测计数器
        int statY = asY + 36;
        int statGap = 6;
        int statW = (leftW - 28 - statGap * 4) / 5;
        String[][] stats = {
                { RtsI18n.zhEn("已扫区块", "Chunks"), String.valueOf(sc.scannedChunks) },
                // GTNH 原生结构反推器最低仅需 1 处低位锚点结构即可结合周边矿脉启动求解
                { RtsI18n.zhEn("GTNH结构", "GTNH Structs"), sc.structures.size() + "/1+" },
                { RtsI18n.zhEn("GTNH矿脉", "Veins"), String.valueOf(sc.gtnhVeins.size()) },
                { RtsI18n.zhEn("刷怪地牢", "Dungeons"), String.valueOf(sc.dungeonCount) },
                { RtsI18n.zhEn("生物群系", "Biomes"), sc.biomes.size() + "/32" }
        };
        for (int i = 0; i < 5; i++) {
            int sx = x + 14 + i * (statW + statGap);
            ui.drawRow(sx, statY, statW, 38, false, false);
            fSub.drawCentered(fSub.trim(stats[i][0], statW - 4), sx + statW * 0.5, statY + 4, pal.muted);
            // GTNH 三大原生结构反推器只需 >=1 处有效结构观测即可点亮结构计数绿灯
            int valCol = (i == 1) ? (!sc.structures.isEmpty() ? pal.trmOk() : pal.trmWarn())
                    : (i == 2 ? pal.trmAccentText() : pal.ink);
            fMono.drawCentered(stats[i][1], sx + statW * 0.5, statY + 19, valCol);
        }

        // 约束信息熵进度条（满分 48.0 bits；就绪态颜色与 GtnhSeedCrackerMath.isReadyToCrack 严格同步）
        int entY = statY + 44;
        ui.drawRow(x + 14, entY, leftW - 28, 42, false, false);
        String bitsTxt = String.format(Locale.ROOT, "%.1f / 48.0 bits", sc.entropyBits);
        int bitsW = (int) Math.ceil(fMono.width(bitsTxt));
        int bitsCol = sc.canStartCrack ? pal.trmOk() : (sc.entropyBits >= 24.0 ? pal.trmAccentText() : pal.trmWarn());
        fReg.draw(fReg.trim(RtsI18n.zhEn("约束信息熵 (GTNH结构 + 矿脉)", "Constraint Entropy (GTNH Structs + Veins)"), Math.max(72, leftW - 54 - bitsW)), x + 22, entY + 5, pal.ink);
        fMono.draw(bitsTxt, x + leftW - 22 - bitsW, entY + 5, bitsCol);
        ui.drawProgressBar(x + 22, entY + 26, leftW - 44, 7, sc.entropyBits / 48.0, bitsCol);

        // 3 个求解器控制按钮
        int actY = entY + 48;
        int aGap = 6;
        int ab1 = (leftW - 28 - aGap * 2) * 36 / 100;
        int ab2 = (leftW - 28 - aGap * 2) * 42 / 100;
        int ab3 = (leftW - 28 - aGap * 2) - ab1 - ab2;
        ui.drawIconTextButton(x + 14, actY, ab1, 30, RtsIcons.Icon.SEARCH, RtsI18n.zhEn("扫 11×11", "Scan 11×11"), "ghost", mx, my, new Runnable() {
            @Override public void run() { toast.accept(ore.scanLoadedChunksNow(5).message); }
        }, null);
        if (sc.running) {
            ui.drawIconTextButton(x + 14 + ab1 + aGap, actY, ab2, 30, RtsIcons.Icon.STOP, RtsI18n.zhEn("取消反推", "Cancel Crack"), "danger", mx, my, new Runnable() {
                @Override public void run() {
                    ore.cancelSeedCracker();
                    toast.accept(RtsI18n.zhEn("已取消后台种子反推", "Cancelled background seed cracking"));
                }
            }, null);
        } else {
            ui.drawIconTextButton(x + 14 + ab1 + aGap, actY, ab2, 30, RtsIcons.Icon.PLAY, RtsI18n.zhEn("开始反推种子", "Start Cracking"), "primary", mx, my, new Runnable() {
                @Override public void run() { toast.accept(ore.startSeedCracker().message); }
            }, null);
        }
        ui.drawIconTextButton(x + 14 + ab1 + ab2 + aGap * 2, actY, ab3, 30, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("重置", "Reset"), "danger", mx, my, new Runnable() {
            @Override public void run() {
                ore.resetSeedCracker();
                toast.accept(RtsI18n.zhEn("已清空所有反推观测数据", "Reset all seed observations"));
            }
        }, null);

        // 求解进度与反推还原出的种子输出框
        int progY = actY + 36;
        int progH = Math.max(54, (bodyY + bodyH - 12) - progY);
        ui.drawRow(x + 14, progY, leftW - 28, progH, sc.status == GtnhSeedCracker.Status.CRACKED, false);
        fReg.draw(RtsI18n.zhEn("求解状态：", "Solver: ") + formatCrackerStatusLabel(sc.status) + " (" + Math.round(sc.progressFraction * 100.0) + "%)", x + 22, progY + 6, pal.ink);
        ui.drawProgressBar(x + 22, progY + 24, leftW - 44, 6, sc.progressFraction,
                sc.status == GtnhSeedCracker.Status.CRACKED ? pal.trmOk() : pal.accent);
        fSub.draw(fSub.trim(sc.statusDetail, leftW - 44), x + 22, progY + 35, pal.muted);
        if (sc.crackedSeed64 != null && progH >= 66) {
            String s48Str = String.format(Locale.ROOT, "S48=0x%012X", sc.crackedSeed64 & 0xFFFFFFFFFFFFL);
            fMono.draw(fMono.trim("64-bit=" + sc.crackedSeed64 + (s48Str.isEmpty() ? "" : ("  ·  " + s48Str)), leftW - 44),
                    x + 22, progY + 50, pal.trmAccentText());
        }

        // ---- 右侧卡片：GTNH 结构区块手动录入 + 可滚动观测记录列表 ----
        ui.drawCard(rightX, bodyY, rightW, bodyH, false);
        fBold.draw(fBold.trim(RtsI18n.zhEn("GTNH 结构观测 & 手动录入 (村庄/地牢/陨石/雪屋)", "GTNH Structures & Manual Entry (Village/Dungeon/Meteorite)"), rightW - 28), rightX + 14, bodyY + 10, pal.ink);

        final SeedObservations.StructureType[] sTypes = SeedObservations.StructureType.values();
        String[] sLabels = new String[sTypes.length];
        int sTypeIdx = 0;
        for (int i = 0; i < sTypes.length; i++) {
            sLabels[i] = sTypes[i].displayLabel();
            if (sTypes[i] == crackerStructType) sTypeIdx = i;
        }
        int r1Y = bodyY + 34;
        int addW = 70;
        int remW = Math.max(160, rightW - 28 - addW - 15);
        int typeW = Math.max(84, Math.min(116, (int) (remW * 0.46)));
        int coordW = Math.max(36, (remW - typeW) / 2);
        ui.drawDropdown("cracker_struct_type", rightX + 14, r1Y, typeW, 28, sLabels[sTypeIdx], sLabels, sTypeIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { crackerStructType = sTypes[idx]; }
        });
        int cxX = rightX + 19 + typeW;
        ui.drawTextInput(fr, inStructCx, cxX, r1Y, coordW, 28);
        ui.drawTextInput(fr, inStructCz, cxX + coordW + 5, r1Y, coordW, 28);
        int addX = cxX + coordW * 2 + 10;
        ui.drawIconTextButton(addX, r1Y, Math.max(addW, (rightX + rightW - 14) - addX), 28, RtsIcons.Icon.PLUS, RtsI18n.zhEn("添加", "Add"), "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                try {
                    int cxVal = Integer.parseInt(inStructCx.value.trim());
                    int czVal = Integer.parseInt(inStructCz.value.trim());
                    toast.accept(ore.addStructureObservation(crackerStructType, cxVal, czVal).message);
                } catch (NumberFormatException ex) {
                    toast.accept(RtsI18n.zhEn(
                            "请输入整数区块坐标 cX 与 cZ（方块坐标 ÷ 16 向下取整）",
                            "Enter integer chunk coordinates cX and cZ (floor(block / 16))"));
                }
            }
        }, null);

        // GTNH 区域网格偏移量实时校验提示（按所选结构类型的实际配置步长与 offsetRange 动态计算上限 maxOff）
        int valY = r1Y + 33;
        String valMsg;
        int valCol;
        SeedObservations.StructureObs cfgSample = WorldFeatureScanner.createConfiguredStructureObs(crackerStructType, 0, 0);
        int maxOff = Math.max(0, cfgSample.offsetRange - 1);
        try {
            int cxVal = Integer.parseInt(inStructCx.value.trim());
            int czVal = Integer.parseInt(inStructCz.value.trim());
            SeedObservations.StructureObs probe = WorldFeatureScanner.createConfiguredStructureObs(crackerStructType, cxVal, czVal);
            boolean ok = probe.isValidRegionOffset();
            valMsg = "reg(" + probe.regionX + "," + probe.regionZ + ") off(" + probe.offsetX + "," + probe.offsetZ + ") · "
                    + (ok ? RtsI18n.zhEn("✓ 有效 (0.." + maxOff + ")", "✓ Valid (0.." + maxOff + ")")
                          : RtsI18n.zhEn("✕ 越界 (须 0.." + maxOff + ")", "✕ Out of range (0.." + maxOff + ")"));
            valCol = ok ? pal.trmOk() : pal.trmDanger();
        } catch (Throwable ignored) {
            valMsg = RtsI18n.zhEn("提示：GTNH 村庄/LootGames 地牢/AE2 陨石自动识别，也可手动输入区块 cX/cZ (0.." + maxOff + ")",
                    "Tip: GTNH Villages/LootGames/AE2 Meteorites auto-detect, or enter cX/cZ (0.." + maxOff + ")");
            valCol = pal.muted;
        }
        fSub.draw(fSub.trim(valMsg, rightW - 28), rightX + 14, valY, valCol);

        // 分段控制器（SegmentControl）：结构 | GTNH 矿脉 | 生物群系
        int segY = valY + 18;
        final String[] obsKeys = { "structures", "veins", "biomes" };
        String[] obsLabels = {
                RtsI18n.zhEn("结构", "Structs") + " (" + sc.structures.size() + ")",
                RtsI18n.zhEn("矿脉", "Veins") + " (" + sc.gtnhVeins.size() + ")",
                RtsI18n.zhEn("群系", "Biomes") + " (" + sc.biomes.size() + ")"
        };
        int obsIdx = "veins".equals(crackerObsTab) ? 1 : ("biomes".equals(crackerObsTab) ? 2 : 0);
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
                String posInfo = s.hasExactBlockPos
                        ? ("Block(" + s.blockX + "," + s.blockZ + ") · Chunk(" + s.chunkX + "," + s.chunkZ + ")")
                        : ("Chunk(" + s.chunkX + "," + s.chunkZ + ")");
                fReg.draw(fReg.trim(s.type.displayLabel() + " @ " + posInfo, Math.max(40, rowW - 44)), rightX + 22, oy + 3, pal.ink);
                // 副标题展示该结构所属区域网格坐标、区域内偏移量及单条观测贡献的信息熵比特数
                fSub.draw(fSub.trim("reg(" + s.regionX + "," + s.regionZ + ") off(" + s.offsetX + "," + s.offsetZ + ") · "
                        + String.format(Locale.ROOT, "%.1fb", s.entropyBits()), Math.max(40, rowW - 44)), rightX + 22, oy + 17, pal.muted);
                ui.drawIconButton(rightX + 14 + rowW - 28, oy + 3, 24, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { ore.removeStructureObservation(s); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) {
                // 空列表引导文案：提示玩家靠近 GTNH 原生高频地表/地下结构即可自动无感采集
                fSub.draw(fSub.trim(RtsI18n.zhEn("暂无结构 · 靠近任意 GTNH 村庄/雪屋/柳条人/LootGames/陨石自动采集",
                        "No structures yet · Walk near any GTNH Village/Igloo/WickerMan/LootGames/Meteorite"), Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
            }
        } else if ("veins".equals(crackerObsTab)) {
            int total = sc.gtnhVeins.size();
            int oScroll = ui.registerScrollRegion("cracker_obs", rightX + 10, listY, rightW - 20, listH, total, vis);
            int rowW = total > vis ? (rightW - 34) : (rightW - 28);
            int oy = listY;
            for (int i = oScroll; i < total && oy + rowStep - 3 <= listY + listH; i++) {
                final SeedObservations.GtnhVeinObs v = sc.gtnhVeins.get(i);
                ui.drawRow(rightX + 14, oy, rowW, rowStep - 3, false, false);
                fReg.draw(fReg.trim(v.veinInternalName + RtsI18n.zhEn(" (" + v.matchedOreBlocks + "块)", " (" + v.matchedOreBlocks + " ores)"), Math.max(40, rowW - 44)), rightX + 22, oy + 3, pal.ink);
                fSub.draw(fSub.trim("oreChunk(" + v.oreseedX + "," + v.oreseedZ + ") · Y:" + v.observedMinY + ".." + v.observedMaxY, Math.max(40, rowW - 44)), rightX + 22, oy + 17, pal.muted);
                ui.drawIconButton(rightX + 14 + rowW - 28, oy + 3, 24, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { ore.removeVeinObservation(v); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) {
                fSub.draw(fSub.trim(RtsI18n.zhEn("暂无 GTNH 矿脉观测 · 开启自动扫描或点「扫 11×11」", "No GTNH vein observations · Enable auto-scan or click Scan 11×11"), Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
            }
        } else {
            int total = sc.biomes.size();
            int oScroll = ui.registerScrollRegion("cracker_obs", rightX + 10, listY, rightW - 20, listH, total, vis);
            int rowW = total > vis ? (rightW - 34) : (rightW - 28);
            int oy = listY;
            for (int i = oScroll; i < total && oy + rowStep - 3 <= listY + listH; i++) {
                final SeedObservations.BiomeObs b = sc.biomes.get(i);
                ui.drawRow(rightX + 14, oy, rowW, rowStep - 3, false, false);
                fReg.draw(fReg.trim("Biome #" + b.biomeId + " @ (" + b.blockX + ", " + b.blockZ + ")", Math.max(40, rowW - 44)), rightX + 22, oy + 8, pal.ink);
                ui.drawIconButton(rightX + 14 + rowW - 28, oy + 3, 24, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { ore.removeBiomeObservation(b); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) {
                fSub.draw(fSub.trim(RtsI18n.zhEn("暂无生物群系采样（用于 S48 → 64-bit 高 16 位提升）", "No biome samples yet (used for S48 → 64-bit upper-16 lift)"), Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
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
            case ORE_ONLY: return RtsI18n.zhEn("仅矿脉 S48", "Ore only S48");
            default: return src.name();
        }
    }

    private static String formatCrackerStatusLabel(GtnhSeedCracker.Status st) {
        if (st == null) return RtsI18n.zhEn("待机", "Idle");
        switch (st) {
            case IDLE: return RtsI18n.zhEn("待机", "Idle");
            case CRACKING_48: return RtsI18n.zhEn("求解 S48", "Solving S48");
            case LIFTING_64: return RtsI18n.zhEn("64-bit 提升", "Lifting 64-bit");
            case CRACKED: return RtsI18n.zhEn("完整种子已核验", "World seed verified");
            case ORE_ONLY: return RtsI18n.zhEn("仅矿脉 S48", "Ore only S48");
            case AMBIGUOUS: return RtsI18n.zhEn("需要更多观测", "More samples needed");
            case FAILED: return RtsI18n.zhEn("求解失败", "Failed");
            default: return st.name();
        }
    }

    private void renderOreEspTab(FontRenderer fr, LiquidWidgets ui, final OreSimUiApi ore,
                                 final OreSimUiApi.OreSimStatusSnapshot st, int x, int y, int w, int h,
                                 int mx, int my, final Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        int leftW = (w - 14) / 2;
        int rightX = x + leftW + 14;
        int rightW = w - leftW - 14;

        // 左侧卡片：ESP 线框样式分段控制器 + 矿脉批量开关按钮
        ui.drawCard(x, y, leftW, Math.min(h, 250), false);
        fBold.draw(RtsI18n.zhEn("ESP 透视风格与批量开关", "ESP Style & Batch Toggles"), x + 16, y + 14, pal.ink);
        fSub.draw(RtsI18n.zhEn("ESP 渲染风格 (setEspStyle)：", "ESP Render Style:"), x + 16, y + 42, pal.muted);
        final MiningConfig.EspStyle[] espStyles = MiningConfig.EspStyle.values();
        String[] espLabels = new String[espStyles.length];
        int espIdx = 0;
        for (int i = 0; i < espStyles.length; i++) {
            espLabels[i] = espStyles[i].displayLabel();
            if (st.espStyle == espStyles[i]) espIdx = i;
        }
        ui.drawSegmentControl("oresim_esp_seg", x + 16, y + 60, leftW - 32, 34, espLabels, null, espIdx, mx, my, new IntConsumer() {
            @Override
            public void accept(int idx) {
                ore.setEspStyle(espStyles[idx]);
                toast.accept(RtsI18n.zhEn("ESP 透视风格：", "ESP style: ") + espStyles[idx].displayLabel());
            }
        });

        int bw = (leftW - 40) / 2;
        ui.drawIconTextButton(x + 16, y + 110, bw, 32, RtsIcons.Icon.CHECK, RtsI18n.zhEn("全部矿脉开 ESP", "Enable All Veins"), "ghost", mx, my, new Runnable() {
            @Override public void run() {
                ore.enableAllVeins();
                toast.accept(RtsI18n.zhEn("已为全部矿脉开启 ESP 高亮", "Enabled ESP highlight for all veins"));
            }
        }, null);
        ui.drawIconTextButton(x + 24 + bw, y + 110, bw, 32, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("全部关闭", "Disable All"), "ghost", mx, my, new Runnable() {
            @Override public void run() {
                ore.disableAllVeins();
                toast.accept(RtsI18n.zhEn("已关闭全部单矿脉 ESP 高亮", "Disabled per-vein ESP highlights"));
            }
        }, null);

        fSub.draw(RtsI18n.zhEn("搜索半径 (区块)：", "Search Radius (chunks): ") + oreRadiusChunks + " ch", x + 16, y + 158, pal.ink);
        ui.drawSlider("ore_rad_ch", x + 16, y + 178, leftW - 32, 8, 64, oreRadiusChunks, new DoubleConsumer() {
            @Override public void accept(double v) { oreRadiusChunks = (int) Math.round(v); }
        });

        ui.drawIconTextButton(x + 16, y + 206, leftW - 32, 30, RtsIcons.Icon.ORESIM,
                RtsI18n.zhEn("前往种子反推 ›", "Open Seed Recovery ›"), "primary", mx, my, new Runnable() {
            @Override public void run() { oreTab = "cracker"; }
        }, null);

        // 右侧卡片：ESP 透视开关项 + 渲染距离滑块
        ui.drawCard(rightX, y, rightW, Math.min(h, 250), false);
        fBold.draw(RtsI18n.zhEn("3D 透视渲染开关", "3D ESP Render Switches"), rightX + 16, y + 14, pal.ink);
        int espLblMax = Math.max(60, rightW - 76);
        int sy = y + 46;
        fReg.draw(fReg.trim(RtsI18n.zhEn("启用矿脉/油田 3D 透视 (ESP)", "Enable 3D Vein/Oilfield ESP"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_en", rightX + rightW - 52, sy, st.espEnabled, new Runnable() {
            @Override public void run() { ore.setEspEnabled(!st.espEnabled); }
        });
        sy += 34;
        fReg.draw(fReg.trim(RtsI18n.zhEn("显示所有预测矿脉 (否则仅勾选)", "Show all predicted veins (else checked only)"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_all", rightX + rightW - 52, sy, st.showAllVeinsInEsp, new Runnable() {
            @Override public void run() { ore.setShowAllVeinsInEsp(!st.showAllVeinsInEsp); }
        });
        sy += 34;
        fReg.draw(fReg.trim(RtsI18n.zhEn("显示矿脉中心光柱", "Show vein center beacons"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_cen", rightX + rightW - 52, sy, st.showVeinCenters, new Runnable() {
            @Override public void run() { ore.setShowVeinCenters(!st.showVeinCenters); }
        });
        sy += 34;
        fReg.draw(fReg.trim(RtsI18n.zhEn("显示地下流体油田框", "Show underground oilfield boxes"), espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_oil", rightX + rightW - 52, sy, st.showFluidFields, new Runnable() {
            @Override public void run() { ore.setShowFluidFields(!st.showFluidFields); }
        });
        sy += 38;
        fSub.draw(RtsI18n.zhEn("ESP 渲染范围：" + st.espRangeBlocks + " 格", "ESP Range: " + st.espRangeBlocks + " blocks"), rightX + 16, sy, pal.ink);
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
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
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
        fTitle.draw(fTitle.trim(RtsI18n.zhEn("匠魂定制工坊 · Tinkers' Construct", "Tinkers' Construct Workshop"), Math.max(120, w - 300)), x, y, pal.ink);

        if (allTools.isEmpty()) {
            ui.drawCard(x, y + 52, w, 72, false);
            fReg.draw(tic.isAvailable()
                    ? RtsI18n.zhEn("正在后台索引匠魂工具与材质目录，请稍候…", "Indexing Tinkers' Construct tools and materials…")
                    : RtsI18n.zhEn("未检测到 Tinkers' Construct 模组。", "Tinkers' Construct mod not detected."), x + 18, y + 78, pal.muted);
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
        ui.drawIconTextButton(x, y + 36, 110, 24, null, ticOrder.label(), upgrading ? "primary" : "ghost",
                mx, my, ticOrder::cycle, null);
        ui.drawIconTextButton(x + 116, y + 36, 64, 24, null, RtsI18n.zhEn("新造", "New"),
                upgrading || ticOrder.choosing() ? "ghost" : "primary", mx, my, () -> ticOrder.createNew(defaults), null);
        if (mc.thePlayer != null) {
            String hint = ticOrder.hint(mc.thePlayer.inventory, activeMats);
            fSub.draw(fSub.trim(hint, Math.max(20, w - 194)), x + 190, y + 41, pal.muted);
        }

        // 顶部操作栏：数量增减与加入队列 / 立即制作
        int ax = x + w;
        ax -= 104;
        ui.drawIconTextButton(ax, y + 2, 104, 30, RtsIcons.Icon.PLAY, upgrading
                ? RtsI18n.zhEn("立即升级", "Upgrade") : RtsI18n.zhEn("立即合成", "Craft Now"), "primary", mx, my, new Runnable() {
            @Override public void run() { toast.accept(ticOrder.submit(tic, activeMats, quantity, true)); }
        }, null);
        ax -= 96;
        ui.drawIconTextButton(ax, y + 2, 90, 30, RtsIcons.Icon.PLUS, RtsI18n.zhEn("加入队列", "Enqueue"), "ghost", mx, my, new Runnable() {
            @Override public void run() { toast.accept(ticOrder.submit(tic, activeMats, quantity, false)); }
        }, null);
        if (!upgrading && !ticOrder.choosing()) {
            ax -= 88;
            ui.drawIconButton(ax, y + 2, 26, 30, RtsIcons.Icon.MINUS, "ghost", mx, my,
                    () -> ticCount = Math.max(1, ticCount - 1));
            RtsTrueTypeFont.mono(12.0f, true).drawCentered("×" + quantity, ax + 41, y + 10, pal.ink);
            ui.drawIconButton(ax + 56, y + 2, 26, 30, RtsIcons.Icon.PLUS, "ghost", mx, my,
                    () -> ticCount = Math.min(16, ticCount + 1));
        }

        // ---- 顶部卡片：可扩展全工具分类筛选 + 搜索框 + 多列可滚动工具网格 ----
        int topY = y + 68;
        int topH = 114;
        ui.drawCard(x, topY, w, topH, false);

        final String[] catKeys = { "ALL", "MINING", "MELEE", "RANGED", "MISC" };
        String[] catNames = {
                RtsI18n.zhEn("全部工具", "All Tools"),
                RtsI18n.zhEn("挖掘采集", "Mining & Harvesting"),
                RtsI18n.zhEn("近战武器", "Melee Weapons"),
                RtsI18n.zhEn("远程弹药", "Ranged & Ammo"),
                RtsI18n.zhEn("部件与通用", "Parts & Misc")
        };
        String[] catLabels = {
                catNames[0] + " (" + allTools.size() + ")",
                catNames[1],
                catNames[2],
                catNames[3],
                catNames[4]
        };
        String normSelectedCat = normalizeTicCategoryKey(ticToolCategory);
        int catIdx = 0;
        for (int i = 0; i < catKeys.length; i++) {
            if (catKeys[i].equals(normSelectedCat)) {
                catIdx = i;
                break;
            }
        }
        int segW = Math.min(500, Math.max(240, w - 190));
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
                ui.drawRow(cx, ry, cellW, cellH - 3, active, hov);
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
        String activePartKey = tic.getSlotPartKey(tool, ticActiveSlot);
        String compatKey = activeLang + "|" + tool.registryId + "|" + ticActiveSlot + "|" + allMats.size();
        if (!compatKey.equals(cachedTicCompatKey)) {
            cachedTicCompatKey = compatKey;
            cachedTicCompatMats = tic.getCompatibleMaterialsForSlot(tool, ticActiveSlot);
        }
        List<TinkersRecipeBridge.MaterialSpec> compatMats = cachedTicCompatMats;
        int excludedCount = Math.max(0, allMats.size() - compatMats.size());

        ui.drawCard(x, bodyY, leftW, bodyH, false);
        fBold.draw(fBold.trim(RtsI18n.zhEn(
                "为【" + activeSlotLabel + " · " + activePartKey + "】选择适用材质",
                "Select Material for [" + activeSlotLabel + " · " + activePartKey + "]"), leftW - 28), x + 14, bodyY + 10, pal.ink);
        fSub.draw(fSub.trim(RtsI18n.zhEn(
                "当前槽位可用 " + compatMats.size() + " 种材质"
                        + (excludedCount > 0 ? ("（已自动屏蔽 " + excludedCount + " 种不兼容材质）") : "（专用部件材质）"),
                compatMats.size() + " compatible materials"
                        + (excludedCount > 0 ? (" (" + excludedCount + " incompatible hidden)") : " (specialized part materials)")), leftW - 28),
                x + 14, bodyY + 28, pal.trmAccentText());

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
        int sortW = 122;
        ui.drawTextInputWithIcon(inTicMatSearch, x + 14, bodyY + 46, leftW - 36 - sortW, 28, RtsIcons.Icon.SEARCH);
        ui.drawDropdown("tic_mat_sort", x + leftW - 14 - sortW, bodyY + 46, sortW, 28, sortLabels[sortIdx], sortLabels, sortIdx, mx, my, new IntConsumer() {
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

        int mListY = bodyY + 82;
        int mListH = Math.max(70, bodyH - 92);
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
            String title = ms.displayName + (ms.name.equalsIgnoreCase(ms.displayName) ? "" : (" (" + ms.name + ")"));
            fReg.draw(fReg.trim(title, mRowW - 108), x + 46, myPos + 3, sel ? pal.trmAccentText() : pal.ink);
            String statsLine = RtsI18n.zhEnf(
                    "挖掘Lv%d · 耐久%d · 速%.1f · 柄×%.2f · 攻%d",
                    "Lv%d · Dur %d · Spd %.1f · Hdl ×%.2f · Atk %d",
                    ms.harvestLevel, ms.durability, ms.miningSpeed / 100.0, ms.handleModifier, ms.attack);
            fSub.draw(fSub.trim(statsLine, mRowW - 56), x + 46, myPos + 18, pal.muted);

            ui.addHit(x + 14, myPos, mRowW, mStep - 3, new Runnable() {
                @Override public void run() { activeMats[ticActiveSlot] = ms.id; }
            });
            myPos += mStep;
        }
        ui.drawThinScrollBar(x + leftW - 12, mListY + 2, mListH - 4, mScroll, mVis, filteredMats.size());
        if (filteredMats.isEmpty()) {
            fSub.draw(RtsI18n.zhEn("无匹配的适用材质，请清空搜索词。", "No matching compatible materials. Clear search query."), x + 18, mListY + 12, pal.muted);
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
        if (preview != null) LiquidWidgets.drawItemStack(mc, fr, preview, rightX + 14, bodyY + 12);
        int ticHeadMax = Math.max(60, rightW - 128);
        fBold.draw(fBold.trim(tool.displayName, ticHeadMax), rightX + 46, bodyY + 12, pal.ink);
        fSub.draw(fSub.trim(upgrading ? RtsI18n.zhEn("工作站换件", "Station upgrade") : tool.requiresToolForge()
                ? RtsI18n.zhEn("工具锻造台 (Tool Forge)", "Tool Forge")
                : RtsI18n.zhEn("工具装配台 (Tool Station)", "Tool Station"), ticHeadMax), rightX + 46, bodyY + 29, pal.muted);
        ui.drawIconTextButton(rightX + rightW - 76, bodyY + 12, 64, 26, null, RtsI18n.zhEn("重置", "Reset"), "ghost", mx, my, new Runnable() {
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
        }, null);

        // 动态部件槽卡片（使用缓存槽位材质严格渲染实际的 2 / 3 / 4 个工具部件！）
        int sy = bodyY + 52;
        for (int s = 0; s < partCount && s < 4; s++) {
            final int si = s;
            boolean active = s == ticActiveSlot;
            boolean hov = mx >= rightX + 12 && mx < rightX + rightW - 12 && my >= sy && my < sy + 36;
            ui.drawRow(rightX + 12, sy, rightW - 24, 36, active, hov);
            String slotLbl = (active ? "▶ " : "") + cachedTicSlotLabels[s];
            String pKey = cachedTicSlotPartKeys[s];
            TinkersRecipeBridge.MaterialSpec chosen = cachedTicSlotChosenMats[s];
            String mName = chosen != null ? chosen.displayName : ("#" + activeMats[s]);
            int dotCol = chosen != null ? (0xFF000000 | (chosen.primaryColor & 0xFFFFFF)) : pal.muted;

            fSub.draw(fSub.trim(slotLbl + " (" + pKey + ")", rightW - 44), rightX + 20, sy + 4, active ? pal.trmAccentText() : pal.muted);
            LiquidGlassRenderer.drawRoundedRect(rightX + 20, sy + 19, 10, 10, 3.0, dotCol);
            fBold.draw(fBold.trim(mName, rightW - 56), rightX + 35, sy + 17, pal.ink);
            ui.addHit(rightX + 12, sy, rightW - 24, 36, new Runnable() {
                @Override
                public void run() {
                    ticActiveSlot = si;
                    ui.setScrollOffset("tic_mats", 0);
                }
            });
            sy += 41;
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
                ui.drawRow(tx, stY, tileW, 40, false, false);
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
    //  路由 10：世界寻路、全息投影与安全 1x1 拆除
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
        }
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(fTitle.trim(RtsI18n.zhEn("世界导航、投影建造与安全 1×1 拆除", "World Navigation, Ghost Build & Safe 1×1 Demolish"), Math.max(120, w)), x, y, pal.ink);
        fSub.draw(fSub.trim(RtsI18n.zhEn(
                "ProjectionUiApi · DemolitionUiApi (绝不连坐拆除周边管线) · WorldNavUiApi",
                "ProjectionUiApi · DemolitionUiApi (never breaks adjacent GT pipes/machines) · WorldNavUiApi"), Math.max(120, w)), x, y + 25, pal.muted);

        int ty = y + 48;
        final String[] wKeys = { "proj", "demo", "nav" };
        String[] wLabels = {
                RtsI18n.zhEn("幽灵投影队列", "Ghost Projections") + " (" + cachedWorldProjStatus.totalCount + ")",
                RtsI18n.zhEn("安全 1×1 拆除", "Safe 1×1 Demolish") + " (" + cachedWorldDemoStatus.queueSize + ")",
                RtsI18n.zhEn("寻路与扳手连接", "Pathing & Wrench")
        };
        RtsIcons.Icon[] wIcons = { RtsIcons.Icon.CUBE_3D, RtsIcons.Icon.STOP, RtsIcons.Icon.WORLD };
        int wIdx = "demo".equals(worldSubTab) ? 1 : ("nav".equals(worldSubTab) ? 2 : 0);
        ui.drawSegmentControl("world_tabs", x, ty, w, 36, wLabels, wIcons, wIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { worldSubTab = wKeys[idx]; lastWorldSnapMs = 0L; }
        });

        int by = ty + 46;
        int bh = Math.max(180, h - (by - y));

        if ("proj".equals(worldSubTab)) {
            ProjectionUiApi.ProjectionStatusSnapshot ps = cachedWorldProjStatus;
            ui.drawCard(x, by, w, bh, false);
            int ax = x + 16;
            int ay = by + 16;
            int tbAvail = Math.max(240, w - 32);
            int bGap = 6;
            int clrW = Math.min(82, Math.max(62, tbAvail * 13 / 100));
            int rotW = Math.min(80, Math.max(62, tbAvail * 13 / 100));
            int remTb = tbAvail - clrW - rotW - bGap * 4;
            int bAutoW = remTb * 30 / 100;
            int bAe2W = remTb * 35 / 100;
            int bHoloW = remTb - bAutoW - bAe2W;
            int cxBtn = ax;
            ui.drawIconTextButton(cxBtn, ay, bAutoW, 32, RtsIcons.Icon.BOLT,
                    ps.autoBuildEnabled ? RtsI18n.zhEn("自建：开", "Auto: ON") : RtsI18n.zhEn("自建：关", "Auto: OFF"),
                    ps.autoBuildEnabled ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("自动建造：", "Auto-Build: ")
                            + (proj.toggleAutoBuild() ? RtsI18n.zhEn("已开启", "ON") : RtsI18n.zhEn("已暂停", "Paused")));
                }
            }, null);
            cxBtn += bAutoW + bGap;
            ui.drawIconTextButton(cxBtn, ay, bAe2W, 32, null,
                    ps.useAe2DirectPickBlock ? RtsI18n.zhEn("AE2直拉：开", "AE2 Pull: ON") : RtsI18n.zhEn("AE2直拉：关", "AE2 Pull: OFF"),
                    ps.useAe2DirectPickBlock ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() { proj.setUseAe2DirectPickBlock(!ps.useAe2DirectPickBlock); lastWorldSnapMs = 0L; }
            }, null);
            cxBtn += bAe2W + bGap;
            ui.drawIconTextButton(cxBtn, ay, bHoloW, 32, RtsIcons.Icon.CUBE_3D, RtsI18n.zhEn("准星全息自建", "Hologram Build"), "ghost", mx, my, new Runnable() {
                @Override public void run() { lastWorldSnapMs = 0L; toast.accept(proj.startStructureLibAutoBuildLookedBlock(64).message); }
            }, null);
            cxBtn += bHoloW + bGap;
            ui.drawIconTextButton(cxBtn, ay, rotW, 32, RtsIcons.Icon.RESUME, RtsI18n.zhEn("旋转", "Rotate"), "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("朝向：", "Facing: ") + proj.rotatePlacementFacing(1));
                }
            }, null);
            cxBtn += rotW + bGap;
            ui.drawIconTextButton(cxBtn, ay, clrW, 32, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("清空", "Clear"), "danger", mx, my, new Runnable() {
                @Override public void run() {
                    proj.clearAll();
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("已清空投影队列", "Cleared ghost projection queue"));
                }
            }, null);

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
                ui.drawIconButton(x + 16 + rowW - 34, ry + 4, 28, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { proj.removeProjection(e.pos); lastWorldSnapMs = 0L; }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 14, listY + 2, listH - 4, pScroll, vis, list.size());
            if (list.isEmpty()) {
                String bKey = RtsKeyHandler.builderKeyLabel();
                List<String> eLines = fSub.wrap(RtsI18n.zhEn(
                        "投影队列为空。按 [" + bKey + "] 进入 3D 建造视图或点击上方「准星全息自建」开始布置多方块/单方块投影。",
                        "Projection queue is empty. Press [" + bKey + "] to enter 3D Builder or click 'Hologram Build' above."),
                        Math.max(120, w - 36), 3);
                int ey = listY + 10;
                for (String ln : eLines) { fSub.draw(ln, x + 16, ey, pal.muted); ey += 16; }
            }
        } else if ("demo".equals(worldSubTab)) {
            DemolitionUiApi.DemolitionStatusSnapshot ds = cachedWorldDemoStatus;
            ui.drawCard(x, by, w, bh, false);
            int dAvail = Math.max(240, w - 32);
            int dGap = 6;
            int dClrW = Math.min(82, Math.max(64, dAvail * 15 / 100));
            int dRem = dAvail - dClrW - dGap * 3;
            int d1W = dRem * 36 / 100;
            int d2W = dRem * 32 / 100;
            int d3W = dRem - d1W - d2W;
            int dxBtn = x + 16;
            ui.drawIconTextButton(dxBtn, by + 16, d1W, 32, RtsIcons.Icon.PLAY,
                    ds.autoDemolishEnabled ? RtsI18n.zhEn("自动拆除：开", "Auto-Demolish: ON") : RtsI18n.zhEn("启动自动拆除", "Start Demolish"),
                    "primary", mx, my, new Runnable() {
                @Override public void run() {
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("自动拆除：", "Auto-Demolish: ")
                            + (demo.toggleAutoDemolish() ? RtsI18n.zhEn("已开启", "ON") : RtsI18n.zhEn("已暂停", "Paused")));
                }
            }, null);
            dxBtn += d1W + dGap;
            ui.drawIconTextButton(dxBtn, by + 16, d2W, 32, null, RtsI18n.zhEn("标记准星方块", "Mark Look Block"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    lastWorldSnapMs = 0L;
                    toast.accept(looked != null ? demo.addBlock(looked).message : RtsI18n.zhEn("准星未指向方块", "Crosshair is not pointing at a block"));
                }
            }, null);
            dxBtn += d2W + dGap;
            ui.drawIconTextButton(dxBtn, by + 16, d3W, 32, RtsIcons.Icon.BOLT, RtsI18n.zhEn("立即安全单拆", "Mine 1×1 Now"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    lastWorldSnapMs = 0L;
                    toast.accept(looked != null ? demo.mineSingleBlockNow(looked).message : RtsI18n.zhEn("准星未指向方块", "Crosshair is not pointing at a block"));
                }
            }, null);
            dxBtn += d3W + dGap;
            ui.drawIconTextButton(dxBtn, by + 16, dClrW, 32, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("清空", "Clear"), "danger", mx, my, new Runnable() {
                @Override public void run() {
                    demo.clearAll();
                    lastWorldSnapMs = 0L;
                    toast.accept(RtsI18n.zhEn("已清空拆除队列", "Cleared demolish queue"));
                }
            }, null);

            ui.drawTextInputWithIcon(inDemoA, x + 16, by + 62, (w - 172) / 2, 32, null);
            ui.drawTextInputWithIcon(inDemoB, x + 26 + (w - 172) / 2, by + 62, (w - 172) / 2, 32, null);
            ui.drawIconTextButton(x + w - 134, by + 62, 118, 32, RtsIcons.Icon.PLUS, RtsI18n.zhEn("长方体入队", "Queue Box"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 feet = nav.getPlayerFeet();
                    if (feet == null) { toast.accept(RtsI18n.zhEn("需先进入世界", "Must enter a world first")); return; }
                    BlockPos3 a = parsePos(inDemoA.value, feet);
                    BlockPos3 b = parsePos(inDemoB.value, new BlockPos3(a.x + 3, a.y + 2, a.z + 3));
                    lastWorldSnapMs = 0L;
                    toast.accept(demo.addBox(a, b).message);
                }
            }, null);

            fSub.draw(fSub.trim(RtsI18n.zhEn(
                    "待拆方块总数：" + ds.queueSize + " · 当前目标：" + (ds.activeTargetPos != null ? ds.activeTargetPos : "无") + " · 安全逐格拆除（绝不误伤邻格 GT 机器）",
                    "Queued blocks: " + ds.queueSize + " · Active target: " + (ds.activeTargetPos != null ? ds.activeTargetPos : "None") + " · Surgical 1×1 break (protects adjacent GT machines)"),
                    Math.max(120, w - 32)), x + 16, by + 112, pal.muted);
        } else {
            ui.drawCard(x, by, w, bh, false);
            BlockPos3 feet = nav.getPlayerFeet();
            fBold.draw(RtsI18n.zhEn("玩家坐标：", "Player Pos: ")
                    + (feet != null ? feet : RtsI18n.zhEn("未进入世界", "Not in world"))
                    + RtsI18n.zhEn("  ·  维度 DIM ", "  ·  DIM ") + nav.getCurrentDimensionId(), x + 16, by + 16, pal.ink);
            ui.drawTextInputWithIcon(inWalkCoords, x + 16, by + 48, w - 170, 32, RtsIcons.Icon.WORLD);
            ui.drawIconTextButton(x + w - 144, by + 48, 128, 32, RtsIcons.Icon.PLAY, RtsI18n.zhEn("自动寻路", "Navigate"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 p = parsePos(inWalkCoords.value, null);
                    if (p == null) { toast.accept(RtsI18n.zhEn("请输入坐标格式 x,y,z", "Enter coordinates as x,y,z")); return; }
                    toast.accept(nav.walkTo(p, 1).message);
                }
            }, null);

            int wy = by + 98;
            fReg.draw(RtsI18n.zhEn("格雷扳手连接朝向（对准目标线缆/管道方块生效）：", "GregTech Wrench Side (aim at target cable/pipe block):"), x + 16, wy, pal.muted);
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
            ui.drawSegmentControl("world_wrench_dir", x + 16, wy + 24, Math.min(480, w - 32), 34, dirLabels, null, dirIdx, mx, my, new IntConsumer() {
                @Override public void accept(int idx) { wrenchSide = dirs[idx]; }
            });
            ui.drawIconTextButton(x + 16, wy + 68, 224, 34, RtsIcons.Icon.TINKERS, RtsI18n.zhEn("对准星方块执行扳手连接", "Wrench Connect Look Block"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    if (looked == null) { toast.accept(RtsI18n.zhEn("准星未指向方块", "Crosshair is not pointing at a block")); return; }
                    toast.accept(nav.wrenchConnect(looked, Collections.singletonList(wrenchSide)).message);
                }
            }, null);
        }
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
