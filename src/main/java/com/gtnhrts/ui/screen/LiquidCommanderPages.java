package com.gtnhrts.ui.screen;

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
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.crops.CropsFarmZone;
import com.gtnhrts.crops.CropsNhAutoController;
import com.gtnhrts.lines.ProductionLine;
import com.gtnhrts.oresim.GtnhOreSimulator;
import com.gtnhrts.oresim.OreSimConfig;
import com.gtnhrts.oresim.OreSimManager;
import com.gtnhrts.oresim.seedcracker.GtnhSeedCracker;
import com.gtnhrts.oresim.seedcracker.SeedObservations;
import com.gtnhrts.tinkers.TinkersRecipeBridge;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.theme.RtsTheme;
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
 * High-DPI CSS-pixel TRM-UI page renderers for routes 6-10 of {@link LiquidCommanderScreen}:
 * <ul>
 *   <li>Route 6: Production Lines</li>
 *   <li>Route 7: Special Automation (Scalable Full-Catalog CropsNH / Forestry+GTNH Bees / TC4)</li>
 *   <li>Route 8: OreSim &amp; Oilfields &amp; Complete SeedCracker (1.7.10 Structures + GTNH Veins + GenLayer 64-bit Lift)</li>
 *   <li>Route 9: Tinkers' Construct Workshop (Scalable All-Tools + IguanaTweaks Part-Filtered Materials)</li>
 *   <li>Route 10: World Navigation, Ghost Projections &amp; Safe 1x1 Demolition</li>
 * </ul>
 */
final class LiquidCommanderPages {

    // Route 6: Lines
    String lineFilter = "ALL";
    String newLineMode = "PASSIVE";
    String activeGlobalFilter = "";
    private long lastLinesCacheMs = 0L;
    private List<ProductionLine> cachedAllLines = Collections.emptyList();
    private List<ProductionLine> cachedLinesFilterSrc;
    private String cachedLinesFilterKey = "";
    private List<ProductionLine> cachedFilteredLines = Collections.emptyList();

    // Route 7: Special (CropsNH + Bees + TC4)
    String specialTab = "crops";
    String selectedCropTarget = "";
    String selectedCropDisplay = "";
    String selectedCropZoneId = "";
    String cropCategoryFilter = "ALL";
    String cropTierFilter = "ALL"; // ALL | 1-4 | 5-8 | 9-13
    boolean cropAutoStat = true;
    int cropMaxGr = 21;
    int cropMaxGa = 31;
    int cropMaxRe = 0;

    int beeRadius = 32;
    String beeModFilter = "ALL";
    String selectedBeeCanonical = "";
    String selectedBeeDisplay = "";
    String selectedBeeParents = "";
    String selectedBeeMod = "";

    // Throttled live catalog & filter caches (zero per-frame reflection, scanning, or sorting!)
    private long lastCropsCacheMs = 0L;
    private long lastCropsCatalogMs = 0L;
    private CropsUiApi.CropsStatusSnapshot cachedCropStatus;
    private List<CropsFarmZone> cachedCropZones = Collections.emptyList();
    private List<CropsUiApi.CropCatalogEntry> cachedAllCrops = Collections.emptyList();
    private List<CropsUiApi.CropCatalogEntry> cachedCropCatSrc;
    private List<String> cachedCropCatKeys = Collections.singletonList("ALL");
    private String[] cachedCropCatLabels = new String[] { "全部分类 (0)" };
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
    private List<String> cachedBeeModKeys = Collections.singletonList("ALL");
    private String[] cachedBeeModLabels = new String[] { "全部来源 (0)" };
    private List<BeesUiApi.BeeSpeciesEntry> cachedBeeFilterSrc;
    private String cachedBeeFilterKey = "";
    private List<BeesUiApi.BeeSpeciesEntry> cachedFilteredBees = Collections.emptyList();
    private int cachedNearbyApiaries = 0;
    private int cachedApiaryRadius = -1;
    private long lastTc4CacheMs = 0L;
    private Tc4UiApi.Tc4StatusSnapshot cachedTc4Status;

    // Route 8: OreSim + SeedCracker
    String oreTab = "veins"; // veins | oil | cracker | esp
    int oreRadiusChunks = 24;
    SeedObservations.StructureType crackerStructType = SeedObservations.StructureType.DESERT_PYRAMID;
    String crackerObsTab = "structures"; // structures | veins | biomes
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

    // Route 9: Tinkers' Construct (Scalable All-Tools & Slot-Compatible Materials)
    String ticToolCategory = "ALL";
    String ticSelectedToolId = "";
    int ticActiveSlot = 0;
    String ticMatSort = "recommended"; // recommended | harvest | durability | speed | attack | handle
    final Map<String, int[]> ticMatsByTool = new HashMap<>();
    int ticCount = 1;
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

    // Route 10: World
    String worldSubTab = "proj";
    ForgeDirection wrenchSide = ForgeDirection.NORTH;
    private long lastWorldSnapMs = 0L;
    private ProjectionUiApi.ProjectionStatusSnapshot cachedWorldProjStatus;
    private DemolitionUiApi.DemolitionStatusSnapshot cachedWorldDemoStatus;
    private List<ProjectionUiApi.ProjectionEntrySnapshot> cachedWorldProjList = Collections.emptyList();

    // Registered inputs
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

    void registerInputs(LiquidWidgets ui) {
        inLineName = ui.registerInput("line_name", "", "产线名称 (如 聚乙烯产线)", 40);
        inCropTarget = ui.registerInput("crop_target", "", "搜索全部作物（中文 / 英文 / cropsnh:ID）…", 48);
        inZoneName = ui.registerInput("zone_name", "", "新农田区名称 (默认脚下 7×7)", 32);
        inBeeSearch = ui.registerInput("bee_search", "", "检索全部蜂种（中文 / 英文 / 亲本）…", 48);
        inBeeCustom = ui.registerInput("bee_custom", "", "或直接输入任意蜂种名/UID…", 48);
        inOreSeed = ui.registerInput("ore_seed", "", "输入 64 位整数 / 48 位 S48 / 字符串种子…", 40);
        inOreQuery = ui.registerInput("ore_query", "", "过滤矿脉/油田名称 (如 铝土 / 铁 / 重质原油)…", 32);
        inStructCx = ui.registerInput("struct_cx", "", "cX", 12);
        inStructCz = ui.registerInput("struct_cz", "", "cZ", 12);
        inTicToolSearch = ui.registerInput("tic_tool_search", "", "搜索全部匠魂工具…", 32);
        inTicMatSearch = ui.registerInput("tic_mat_search", "", "搜索适用材质名/特性…", 32);
        inWalkCoords = ui.registerInput("walk_pos", "", "目标坐标 x,y,z (如 120,64,-80)", 32);
        inDemoA = ui.registerInput("demo_a", "", "角点 A x,y,z (空=脚下)", 24);
        inDemoB = ui.registerInput("demo_b", "", "角点 B x,y,z (空=脚下+4)", 24);
    }

    // =========================================================================
    //  Route 6: Production Lines
    // =========================================================================

    void renderLines(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                     int scroll, final Consumer<String> toast, final Runnable onOpen3DRegionDraft) {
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

        fTitle.draw(fTitle.trim("产线管理与 3D 区域联动", Math.max(120, w)), x, y, pal.ink);
        fSub.draw(fSub.trim("ProductionLineUiApi · 2D 列表与 3D 建造空间双向实时同步 · 所有产线区域均在 3D 中精准划定", Math.max(120, w)), x, y + 25, pal.muted);

        int fy = y + 48;
        final String[] filters = { "ALL", "PASSIVE", "BLACK_BOX", "SINGLE_MACHINE_PROXY" };
        String[] labels = { "全部产线", "被动保护", "黑箱外包", "单机代理" };
        int activeFilterIdx = 0;
        for (int i = 0; i < filters.length; i++) {
            if (filters[i].equals(lineFilter)) activeFilterIdx = i;
        }
        ui.drawTabs("lines_filter", x, fy, w, 32, labels, activeFilterIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { lineFilter = filters[idx]; }
        });

        int cy = fy + 42;
        ui.drawCard(x, cy, w, 54, true);
        int createBtnW = w < 580 ? 156 : 186;
        int modeDropW = Math.min(144, Math.max(108, (w - createBtnW - 44) / 3));
        int nameInputW = Math.max(96, w - 28 - modeDropW - 8 - createBtnW - 8);
        int modeDropX = x + 14 + nameInputW + 8;
        int createBtnX = modeDropX + modeDropW + 8;
        ui.drawTextInputWithIcon(inLineName, x + 14, cy + 11, nameInputW, 32, RtsIcons.Icon.LINES);
        final String[] modeKeys = { "PASSIVE", "BLACK_BOX", "SINGLE_MACHINE_PROXY" };
        String[] modeLabels = { "被动保护区", "黑箱外包产线", "单机代理" };
        int modeIdx = "BLACK_BOX".equals(newLineMode) ? 1 : ("SINGLE_MACHINE_PROXY".equals(newLineMode) ? 2 : 0);
        ui.drawDropdown("lines_new_mode", modeDropX, cy + 11, modeDropW, 32, modeLabels[modeIdx], modeLabels, modeIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { newLineMode = modeKeys[idx]; }
        });
        ui.drawIconTextButton(createBtnX, cy + 11, Math.max(120, (x + w - 14) - createBtnX), 32,
                RtsIcons.Icon.CUBE_3D, w < 580 ? "3D 划定产线区域" : "+ 在 3D 中划定产线区域", "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                String nm = inLineName.value.trim();
                if (nm.isEmpty()) nm = "新建产线 #" + (cachedAllLines.size() + 1);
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
                    toast.accept("已准备好 3D 产线划区草稿：" + nm);
                }
            }
        }, null);

        String gq = activeGlobalFilter != null ? activeGlobalFilter.trim().toLowerCase(Locale.ROOT) : "";
        String fKey = lineFilter + "|" + gq;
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
            int togW = 54;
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
            if (pl.region != null) {
                int rw = pl.region.maxX - pl.region.minX + 1;
                int rh = pl.region.maxY - pl.region.minY + 1;
                int rd = pl.region.maxZ - pl.region.minZ + 1;
                regSummary = "[" + pl.region.minX + "," + pl.region.minY + "," + pl.region.minZ
                        + " → " + pl.region.maxX + "," + pl.region.maxY + "," + pl.region.maxZ
                        + "] (" + rw + "×" + rh + "×" + rd + ")";
            } else {
                regSummary = "未划定 3D 区域";
            }
            String subTxt = (pl.enabled ? "已启用" : "已暂停") + " · " + regSummary;
            fSub.draw(fSub.trim(subTxt, textMaxW), x + 16, ly + 29, pal.muted);

            ui.drawIconTextButton(redrawX, ly + 11, redrawW, 28, RtsIcons.Icon.CUBE_3D, "3D 重划", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    RegionDrawDraft.beginProductionLine(pl.id, pl.name, pl.mode);
                    lastLinesCacheMs = 0L;
                    if (onOpen3DRegionDraft != null) {
                        onOpen3DRegionDraft.run();
                    }
                }
            }, null);
            ui.drawIconTextButton(togX, ly + 11, togW, 28, null, pl.enabled ? "暂停" : "启用", "ghost", mx, my, new Runnable() {
                @Override public void run() { lastLinesCacheMs = 0L; toast.accept(api.setLineEnabled(pl.id, !pl.enabled).message); }
            }, null);
            ui.drawIconButton(delX, ly + 11, delW, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                @Override public void run() { api.removeLine(pl.id); lastLinesCacheMs = 0L; toast.accept("已删除产线：" + pl.name); }
            });
            ly += rowH;
        }
        ui.drawThinScrollBar(x + w - 5, listTop, listH, lScroll, vis, filtered.size());
        if (filtered.isEmpty()) {
            List<String> emptyLines = fReg.wrap("暂无符合条件的产线记录。请在上方输入产线名称、选择模式并点击「+ 在 3D 中划定产线区域」，进入 3D 建造空间点选角点 1/2 并滚轮调高度完成精准划区。",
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
        if (mode == null) return "未知";
        switch (mode) {
            case PASSIVE: return "被动保护";
            case BLACK_BOX: return "黑箱外包";
            case SINGLE_MACHINE_PROXY: return "单机代理";
            default: return mode.name();
        }
    }

    // =========================================================================
    //  Route 7: Special Automation (Scalable Full-Catalog CropsNH / Bees / TC4)
    // =========================================================================

    void renderSpecial(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                       int scroll, final Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(19f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        fTitle.draw(fTitle.trim("特色自动化 · CropsNH 杂交 / 林业养蜂 / 神秘时代 4", Math.max(120, w)), x, y, pal.ink);
        fSub.draw(fSub.trim("支持检索并选择全部已注册 CropsNH 作物与 Forestry/ExtraBees/MagicBees/GTNH 全部蜂种 · 防杂草 Gr≤23", Math.max(120, w)),
                x, y + 25, pal.muted);

        int ty = y + 48;
        final String[] spKeys = { "crops", "bees", "tc4" };
        String[] spLabels = { "CropsNH 全量杂交", "林业 / GTNH 养蜂", "神秘时代 4 研究" };
        RtsIcons.Icon[] spIcons = { RtsIcons.Icon.SPECIAL_LEAF, RtsIcons.Icon.AI_SPARK, RtsIcons.Icon.ORESIM };
        int spIdx = "bees".equals(specialTab) ? 1 : ("tc4".equals(specialTab) ? 2 : 0);
        ui.drawSegmentControl("special_tabs", x, ty, w, 36, spLabels, spIcons, spIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { specialTab = spKeys[idx]; }
        });

        int by = ty + 46;
        int bh = Math.max(200, h - (by - y));
        if ("crops".equals(specialTab)) {
            renderCropsTab(fr, ui, x, by, w, bh, mx, my, toast);
        } else if ("bees".equals(specialTab)) {
            renderBeesTab(fr, ui, x, by, w, bh, mx, my, toast);
        } else {
            renderTc4Tab(fr, ui, x, by, w, bh, mx, my, toast);
        }
    }

    private void renderCropsTab(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                                final Consumer<String> toast) {
        final CropsUiApi crops = RtsUiApi.crops();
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
        if (selectedCropZoneId.isEmpty() && !zones.isEmpty()) {
            selectedCropZoneId = zones.get(0).id;
        }
        if (selectedCropTarget.isEmpty() && !cachedAllCrops.isEmpty()) {
            CropsUiApi.CropCatalogEntry first = cachedAllCrops.get(0);
            selectedCropTarget = first.id;
            selectedCropDisplay = first.displayName;
        }

        int leftW = (int) (w * 0.60);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // ---- Left Card: Scalable Full-Catalog Crop Picker + Preview + Sliders + Actions ----
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw("全量 CropsNH 作物选择器 (" + cachedAllCrops.size() + " 种)", x + 14, y + 12, pal.ink);
        String cropBadge = cs.active ? "运行中" : (cs.available ? "就绪" : "待安装");
        int cbW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(cropBadge)) + 16;
        ui.drawChip(fr, x + leftW - 14 - cbW, y + 10, cropBadge, cs.active ? "accent" : (cs.available ? "ok" : "warn"));

        // Row 1: Search + Direct custom species override
        inCropTarget.onEnter = new Runnable() {
            @Override
            public void run() {
                String q = inCropTarget.value.trim();
                if (!q.isEmpty()) {
                    selectedCropTarget = q;
                    selectedCropDisplay = q;
                    toast.accept("已指定目标品种：" + q);
                }
            }
        };
        ui.drawTextInputWithIcon(inCropTarget, x + 14, y + 38, leftW - 104, 30, RtsIcons.Icon.SEARCH);
        ui.drawIconTextButton(x + leftW - 82, y + 38, 68, 30, RtsIcons.Icon.CHECK, "指定", "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                String q = inCropTarget.value.trim();
                if (q.isEmpty()) {
                    toast.accept("请输入作物名/ID 或点击下方列表选择");
                    return;
                }
                selectedCropTarget = q;
                selectedCropDisplay = q;
                toast.accept("已指定杂交品种：" + q);
            }
        }, null);

        // Row 2: Category Dropdown + Tier Band Dropdown (cached per catalog snapshot!)
        if (cachedCropCatSrc != cachedAllCrops) {
            cachedCropCatSrc = cachedAllCrops;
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
                lbls[i] = "ALL".equals(k) ? ("全部分类 (" + cachedAllCrops.size() + ")") : k;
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
        int dropW = (leftW - 36) / 2;
        ui.drawDropdown("crops_cat_drop", x + 14, y + 74, dropW, 28, catLabels[catIdx], catLabels, catIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { cropCategoryFilter = catKeys.get(idx); ui.setScrollOffset("crops_catalog", 0); }
        });

        int maxTier = cachedCropMaxTier;
        final String[] tierKeys = { "ALL", "1-4", "5-8", "9+" };
        String[] tierLabels = { "全部等级 (T1–T" + maxTier + ")", "基础 (T1–T4)", "进阶 (T5–T8)", "高阶/矿产 (T9–T" + maxTier + ")" };
        int tierIdx = "1-4".equals(cropTierFilter) ? 1 : ("5-8".equals(cropTierFilter) ? 2 : (("9+".equals(cropTierFilter) || "9-13".equals(cropTierFilter)) ? 3 : 0));
        ui.drawDropdown("crops_tier_drop", x + 22 + dropW, y + 74, leftW - 36 - dropW, 28, tierLabels[tierIdx], tierLabels, tierIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { cropTierFilter = tierKeys[idx]; ui.setScrollOffset("crops_catalog", 0); }
        });

        // Cached filter over all registered crops
        String query = inCropTarget.value.trim().toLowerCase(Locale.ROOT);
        String filterKey = cropCategoryFilter + "|" + cropTierFilter + "|" + query;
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

        // Fixed-height Region-Aware Scrollable Crop Catalog List
        int footerReserve = 178;
        int listY = y + 108;
        int listH = Math.max(66, h - (listY - y) - footerReserve);
        int rowStep = 34;
        int visibleRows = Math.max(1, listH / rowStep);
        int cScroll = ui.registerScrollRegion("crops_catalog", x + 12, listY, leftW - 24, listH, filtered.size(), visibleRows);
        int rowW = filtered.size() > visibleRows ? (leftW - 36) : (leftW - 28);

        int drawY = listY;
        for (int i = cScroll; i < filtered.size() && drawY + rowStep - 2 <= listY + listH; i++) {
            final CropsUiApi.CropCatalogEntry c = filtered.get(i);
            boolean sel = c.id.equalsIgnoreCase(selectedCropTarget) || c.displayName.equalsIgnoreCase(selectedCropTarget);
            boolean hov = mx >= x + 14 && mx < x + 14 + rowW && my >= drawY && my < drawY + rowStep - 3;
            ui.drawRow(x + 14, drawY, rowW, rowStep - 3, sel, hov);
            int chipW = ui.drawChip(fr, x + 20, drawY + 4, "T" + c.tier, c.tier >= 9 ? "accent" : "muted");
            int tx = x + 26 + chipW;
            int maxTw = Math.max(40, (x + 14 + rowW) - tx - 8);
            fReg.draw(fReg.trim(c.displayName + " (" + c.id + ")", maxTw), tx, drawY + 2, sel ? pal.trmAccentText() : pal.ink);
            String sub = c.category + (c.parentsSummary.isEmpty() ? (" · y-2: " + c.subSoilHint) : (" · " + c.parentsSummary));
            fSub.draw(fSub.trim(sub, maxTw), tx, drawY + 16, pal.muted);
            ui.addHit(x + 14, drawY, rowW, rowStep - 3, new Runnable() {
                @Override
                public void run() {
                    selectedCropTarget = c.id;
                    selectedCropDisplay = c.displayName;
                    toast.accept("已选定作物：" + c.displayName);
                }
            });
            drawY += rowStep;
        }
        ui.drawThinScrollBar(x + leftW - 14, listY + 2, listH - 4, cScroll, visibleRows, filtered.size());
        if (filtered.isEmpty()) {
            ui.drawRow(x + 14, listY, leftW - 28, 34, false, false);
            String emptyCropMsg = cachedAllCrops.isEmpty()
                    ? (cs.available ? "正在后台加载 CropsNH 作物注册表，请稍候…" : "未检测到 CropsNH 运行时注册表，仍可在上方直接输入品种 ID。")
                    : ("无匹配作物（共 " + cachedAllCrops.size() + " 种），请清空筛选或直接点「指定」。");
            fSub.draw(fSub.trim(emptyCropMsg, leftW - 44), x + 22, listY + 10, pal.muted);
        }

        // Pinned Selected Target Preview + Gr/Ga/Re Sliders + Auto-Stat + Action Buttons
        int prevY = listY + listH + 6;
        String activeTarget = !selectedCropTarget.isEmpty() ? selectedCropTarget : inCropTarget.value.trim();
        String activeLabel = !selectedCropDisplay.isEmpty() ? selectedCropDisplay : activeTarget;
        String pKey = activeTarget + "|" + selectedCropZoneId;
        if (!pKey.equals(cachedPreviewKey)) {
            cachedPreviewKey = pKey;
            cachedPreviewPlan = null;
            lastPreviewPollMs = 0L;
        }
        boolean previewPending = !activeTarget.isEmpty()
                && (cachedPreviewPlan == null
                || (cachedPreviewPlan.summaryText != null && cachedPreviewPlan.summaryText.startsWith("正在计算")));
        if (previewPending && (lastPreviewPollMs == 0L || (now - lastPreviewPollMs) >= 250L)) {
            lastPreviewPollMs = now;
            cachedPreviewPlan = crops.previewMutation(activeTarget, selectedCropZoneId);
        }
        CropsNhAutoController.MutationPlanSummary plan = cachedPreviewPlan;
        ui.drawRow(x + 14, prevY, leftW - 28, 42, !activeTarget.isEmpty(), false);
        fBold.draw(fBold.trim("当前目标：" + (activeLabel.isEmpty() ? "（未指定）" : activeLabel)
                + "  (" + filtered.size() + "/" + cachedAllCrops.size() + ")", leftW - 50), x + 22, prevY + 5, pal.trmAccentText());
        String planDesc = plan != null && plan.summaryText != null && !plan.summaryText.isEmpty()
                ? plan.summaryText
                : (!activeTarget.isEmpty()
                ? "正在后台计算突变路径与双层土壤狙击槽…"
                : (cs.statusText.isEmpty() ? "支持所有注册作物 · 自动计算双亲本与双层土壤狙击槽" : cs.statusText));
        fSub.draw(fSub.trim(planDesc, leftW - 50), x + 22, prevY + 23, pal.muted);

        int slY = prevY + 48;
        int slGap = 12;
        int slW = Math.max(60, (leftW - 28 - slGap * 2) / 3);
        fSub.draw("Gr ≤ " + cropMaxGr + " (防草23)", x + 14, slY, pal.ink);
        ui.drawSlider("c_gr", x + 14, slY + 16, slW, 1, 23, cropMaxGr, new DoubleConsumer() {
            @Override public void accept(double v) { cropMaxGr = (int) Math.round(v); }
        });
        fSub.draw("Ga ≤ " + cropMaxGa, x + 14 + slW + slGap, slY, pal.ink);
        ui.drawSlider("c_ga", x + 14 + slW + slGap, slY + 16, slW, 1, 31, cropMaxGa, new DoubleConsumer() {
            @Override public void accept(double v) { cropMaxGa = (int) Math.round(v); }
        });
        fSub.draw("Re ≤ " + cropMaxRe, x + 14 + (slW + slGap) * 2, slY, pal.ink);
        ui.drawSlider("c_re", x + 14 + (slW + slGap) * 2, slY + 16, slW, 0, 31, cropMaxRe, new DoubleConsumer() {
            @Override public void accept(double v) { cropMaxRe = (int) Math.round(v); }
        });

        int swY = slY + 38;
        fReg.draw("杂交出目标品种后自动提属性", x + 14, swY + 2, pal.ink);
        ui.drawSwitch("crop_autostat", x + leftW - 52, swY, cropAutoStat, new Runnable() {
            @Override public void run() { cropAutoStat = !cropAutoStat; }
        });

        int btnY = y + h - 42;
        int gap = 8;
        int b1w = (int) ((leftW - 28 - gap * 2) * 0.44);
        int b2w = (int) ((leftW - 28 - gap * 2) * 0.32);
        int b3w = (leftW - 28 - gap * 2) - b1w - b2w;
        final String targetFinal = activeTarget;
        ui.drawIconTextButton(x + 14, btnY, b1w, 32, RtsIcons.Icon.PLAY, "开始自动杂交", "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                UiActionResult r = !selectedCropZoneId.isEmpty()
                        ? crops.startAutoFarmInZoneId(selectedCropZoneId, targetFinal, cropAutoStat, cropMaxGr, cropMaxGa, cropMaxRe)
                        : crops.startAutoMutation(targetFinal);
                if (r.ok) MuoniumIslandBridge.publishNotice("CropsNH 杂交启动", targetFinal, "ok");
                lastCropsCacheMs = 0L;
                toast.accept(r.message);
            }
        }, null);
        ui.drawIconTextButton(x + 14 + b1w + gap, btnY, b2w, 32, RtsIcons.Icon.BOLT, "单步提属性", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                CropsFarmZone z = crops.getZone(selectedCropZoneId);
                UiActionResult r = z != null
                        ? crops.startAutoStatLevelInZone(z, targetFinal, cropMaxGr, cropMaxGa, cropMaxRe)
                        : crops.startStatLeveling(targetFinal, cropMaxGr, cropMaxGa, cropMaxRe);
                lastCropsCacheMs = 0L;
                toast.accept(r.message);
            }
        }, null);
        ui.drawIconTextButton(x + 14 + b1w + b2w + gap * 2, btnY, b3w, 32, RtsIcons.Icon.STOP, "停止", "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                crops.stop();
                lastCropsCacheMs = 0L;
                toast.accept("已停止 CropsNH 农业自动化");
            }
        }, null);

        // ---- Right Card: Farm Zones Management (Scrollable) ----
        ui.drawCard(rightX, y, rightW, h, false);
        fBold.draw("农田区管理 (" + zones.size() + ")", rightX + 14, y + 12, pal.ink);
        int zListY = y + 40;
        int zListH = Math.max(60, h - 134);
        int zStep = 48;
        int zVis = Math.max(1, zListH / zStep);
        int zScroll = ui.registerScrollRegion("crops_zones", rightX + 10, zListY, rightW - 20, zListH, zones.size(), zVis);
        int zRowW = zones.size() > zVis ? (rightW - 34) : (rightW - 26);

        int zy = zListY;
        for (int i = zScroll; i < zones.size() && zy + zStep - 4 <= zListY + zListH; i++) {
            final CropsFarmZone z = zones.get(i);
            boolean sel = z.id.equals(selectedCropZoneId);
            boolean hov = mx >= rightX + 12 && mx < rightX + 12 + zRowW && my >= zy && my < zy + 42;
            ui.drawRow(rightX + 12, zy, zRowW, 42, sel, hov);
            fBold.draw(fBold.trim(z.name + " (" + z.widthX() + "×" + z.lengthZ() + ")", zRowW - 50), rightX + 20, zy + 5, pal.ink);
            fSub.draw("Y=" + z.y + " · (" + z.minX + "," + z.minZ + ")", rightX + 20, zy + 22, pal.muted);
            ui.addHit(rightX + 12, zy, zRowW - 38, 42, new Runnable() {
                @Override public void run() { selectedCropZoneId = z.id; }
            });
            ui.drawIconButton(rightX + 12 + zRowW - 34, zy + 7, 28, 28, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                @Override
                public void run() {
                    crops.removeZone(z.id);
                    if (z.id.equals(selectedCropZoneId)) selectedCropZoneId = "";
                    lastCropsCacheMs = 0L;
                    toast.accept("已移除农田区：" + z.name);
                }
            });
            zy += zStep;
        }
        ui.drawThinScrollBar(rightX + rightW - 12, zListY + 2, zListH - 4, zScroll, zVis, zones.size());
        if (zones.isEmpty()) {
            ui.drawRow(rightX + 12, zListY, rightW - 24, 52, false, false);
            fSub.draw("暂无已登记农田区。", rightX + 20, zListY + 9, pal.ink);
            fSub.draw(fSub.trim("下方输入名称可按脚下建 7×7 农田。", rightW - 40), rightX + 20, zListY + 28, pal.muted);
        }

        ui.drawTextInputWithIcon(inZoneName, rightX + 12, y + h - 82, rightW - 24, 30, RtsIcons.Icon.SPECIAL_LEAF);
        ui.drawIconTextButton(rightX + 12, y + h - 42, rightW - 24, 32, RtsIcons.Icon.PLUS, "按脚下坐标建 7×7 农田", "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
                if (feet == null) { toast.accept("需先进入世界"); return; }
                String nm = inZoneName.value.trim().isEmpty() ? ("杂交农田 #" + (zones.size() + 1)) : inZoneName.value.trim();
                UiActionResult r = crops.createAndSaveZone(null, nm, feet.x - 3, feet.z - 3, feet.x + 3, feet.z + 3, feet.y, null);
                inZoneName.value = "";
                lastCropsCacheMs = 0L;
                toast.accept(r.message);
            }
        }, null);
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

        // ---- Left Card: Nearby Apiaries + Pinned Target Bee Control + Custom Fallback ----
        ui.drawCard(x, y, leftW, h, false);
        fBold.draw("附近蜂箱与育种控制", x + 14, y + 12, pal.ink);
        String beeStateTxt = bs.active ? ("第 " + bs.generationsCompleted + " 代") : "待机";
        int bsW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(beeStateTxt)) + 16;
        ui.drawChip(fr, x + leftW - 14 - bsW, y + 10, beeStateTxt, bs.active ? "accent" : "ok");

        fSub.draw("蜂箱扫描半径：" + beeRadius + " 格  ·  已发现蜂箱：" + cachedNearbyApiaries + " 个", x + 14, y + 40, pal.muted);
        ui.drawSlider("bee_rad", x + 14, y + 58, leftW - 28, 8, 64, beeRadius, new DoubleConsumer() {
            @Override public void accept(double v) { beeRadius = (int) Math.round(v); }
        });

        // Pinned Selected Target Species Card
        int selY = y + 88;
        int selH = 128;
        ui.drawRow(x + 14, selY, leftW - 28, selH, !selectedBeeCanonical.isEmpty(), false);
        String modTag = selectedBeeMod.isEmpty() ? "Forestry" : selectedBeeMod;
        ui.drawChip(fr, x + 22, selY + 8, modTag, "accent");
        String selTitle = selectedBeeDisplay.isEmpty() ? "（请从右侧选择蜂种）" : (selectedBeeDisplay + " (" + selectedBeeCanonical + ")");
        fBold.draw(fBold.trim(selTitle, leftW - 44), x + 22, selY + 36, pal.ink);
        fSub.draw(fSub.trim("亲本链：" + (selectedBeeParents.isEmpty() ? "自动检索最短育种链" : selectedBeeParents), leftW - 44), x + 22, selY + 56, pal.muted);
        fSub.draw(fSub.trim("状态：" + (bs.statusText.isEmpty() ? "准备就绪" : bs.statusText), leftW - 44), x + 22, selY + 74, pal.muted);

        int bGap = 8;
        int bwStart = (leftW - 44 - bGap) * 2 / 3;
        int bwStop = (leftW - 44 - bGap) - bwStart;
        ui.drawIconTextButton(x + 22, selY + selH - 36, bwStart, 28, RtsIcons.Icon.PLAY, "启动自动育种", "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                String t = !selectedBeeCanonical.isEmpty() ? selectedBeeCanonical : inBeeCustom.value.trim();
                UiActionResult r = bees.startBreeding(t);
                if (r.ok) MuoniumIslandBridge.publishNotice("养蜂育种启动", t, "ok");
                lastBeesCacheMs = 0L;
                toast.accept(r.message);
            }
        }, null);
        ui.drawIconTextButton(x + 22 + bwStart + bGap, selY + selH - 36, bwStop, 28, RtsIcons.Icon.STOP, "停止", "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                bees.stop();
                lastBeesCacheMs = 0L;
                toast.accept("已停止养蜂自动化");
            }
        }, null);

        // Custom runtime species manual input at bottom of Left Card
        fSub.draw("自定义指定任意蜂种 ID / 名称：", x + 14, y + h - 78, pal.muted);
        ui.drawTextInputWithIcon(inBeeCustom, x + 14, y + h - 60, leftW - 96, 30, RtsIcons.Icon.AI_SPARK);
        ui.drawIconTextButton(x + leftW - 74, y + h - 60, 60, 30, RtsIcons.Icon.PLAY, "育种", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                String q = inBeeCustom.value.trim();
                if (q.isEmpty()) return;
                selectedBeeCanonical = q;
                selectedBeeDisplay = q;
                selectedBeeMod = "自定义";
                selectedBeeParents = "运行时自动检索";
                UiActionResult r = bees.startBreeding(q);
                toast.accept(r.message);
            }
        }, null);

        // ---- Right Card: Scalable Full-Catalog Bee Species Picker (ALL Forestry/ExtraBees/MagicBees/GTNH!) ----
        ui.drawCard(rightX, y, rightW, h, false);
        fBold.draw("全量蜂种选择器 (" + cachedAllBees.size() + " 种已注册蜂种)", rightX + 14, y + 12, pal.ink);

        // Row 1: Source Mod Dropdown + Live Search (cached per catalog snapshot!)
        if (cachedBeeModSrc != cachedAllBees) {
            cachedBeeModSrc = cachedAllBees;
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
                lbls[i] = "ALL".equals(k) ? ("全部来源 (" + cachedAllBees.size() + ")") : k;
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
        int modDropW = Math.min(156, rightW / 3);
        ui.drawDropdown("bees_mod_drop", rightX + 14, y + 38, modDropW, 30, modLabels[modIdx], modLabels, modIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { beeModFilter = modKeys.get(idx); ui.setScrollOffset("bees_catalog", 0); }
        });
        ui.drawTextInputWithIcon(inBeeSearch, rightX + 22 + modDropW, y + 38, rightW - 36 - modDropW, 30, RtsIcons.Icon.SEARCH);

        String bq = inBeeSearch.value.trim().toLowerCase(Locale.ROOT);
        String beeFilterKey = beeModFilter + "|" + bq;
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

        fSub.draw("匹配 " + filtered.size() + " / " + cachedAllBees.size() + " 蜂种 · 滚轮浏览或直接搜索，点击选定/启动育种", rightX + 14, y + 74, pal.muted);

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
            ui.drawIconTextButton(rightX + 12 + rowW - 58, byPos + 4, 52, 25, null, "育种", sel ? "primary" : "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    selectedBeeCanonical = b.canonicalName;
                    selectedBeeDisplay = b.displayName;
                    selectedBeeParents = b.parentsSummary;
                    selectedBeeMod = b.modName;
                    UiActionResult r = bees.startBreeding(b.canonicalName);
                    if (r.ok) MuoniumIslandBridge.publishNotice("养蜂育种启动", b.displayName, "ok");
                    toast.accept(r.message);
                }
            }, null);
            byPos += rowStep;
        }
        ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, bScroll, vis, filtered.size());
        if (filtered.isEmpty()) {
            ui.drawRow(rightX + 12, listY, rightW - 24, 38, false, false);
            String emptyBeeMsg = cachedAllBees.isEmpty()
                    ? (bs.available ? "正在后台加载 Forestry / GTNH 蜂种目录，请稍候…" : "未检测到 Forestry 蜂种注册表，可在左侧直接输入目标蜂种 ID。")
                    : "无匹配蜂种，请调整来源筛选或关键词。";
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
        fBold.draw("神秘时代 4 (Thaumcraft 4) 研究台全自动连线求解", x + 18, y + 18, pal.ink);
        ui.drawChip(fr, x + w - 96, y + 15, ts.busy ? "求解中" : (ts.available ? "已就绪" : "未安装"), ts.busy ? "accent" : "ok");
        fReg.draw("打开 TC4 研究台并放入研究笔记后，点击下方按钮自动计算最短六边形要素链路并执行连线。", x + 18, y + 46, pal.muted);
        fReg.draw("当前状态：" + (ts.lastStatus.isEmpty() ? "等待研究台界面打开" : ts.lastStatus), x + 18, y + 72, pal.ink);

        ui.drawIconTextButton(x + 18, y + 112, 168, 36, RtsIcons.Icon.AI_SPARK, "立即求解当前笔记", "primary", mx, my, new Runnable() {
            @Override public void run() { lastTc4CacheMs = 0L; toast.accept(tc4.solveOpenResearchTable().message); }
        }, null);
    }

    // =========================================================================
    //  Route 8: OreSim + Oilfields + Complete SeedCracker + ESP Config
    // =========================================================================

    void renderOreSim(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                      int scroll, final Consumer<String> toast) {
        final OreSimUiApi ore = RtsUiApi.oresim();
        long now = System.currentTimeMillis();
        if (cachedOreSimStatus == null || (now - lastOreStatusMs) >= 150L) {
            lastOreStatusMs = now;
            cachedOreSimStatus = ore.getStatus();
        }
        // Only poll heavy SeedCracker observation/entropy snapshot on the "cracker" sub-tab!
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
        String seedBadge = st.hasSeed ? (srcName + ": " + st.activeSeed) : "未配置种子 (可反推)";
        String badgeTone = st.seedSource == OreSimManager.SeedSource.CRACKED ? "accent" : (st.hasSeed ? "ok" : "warn");
        int sbW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(seedBadge)) + 16;
        fTitle.draw(fTitle.trim("矿脉与油田雷达 · OreSim & 种子反推", Math.max(120, w - sbW - 14)), x, y, pal.ink);
        ui.drawChip(fr, x + w - sbW, y + 2, seedBadge, badgeTone);
        fSub.draw(fSub.trim("搜索半径 " + oreRadiusChunks + "ch · ESP：" + (st.espEnabled ? (st.espStyle.displayLabel() + " (" + st.espRangeBlocks + "格)") : "关闭")
                + " · 采矿状态：" + (st.minerStatus.isEmpty() ? "待机" : st.minerStatus), Math.max(120, w)), x, y + 25, pal.muted);

        // 4 Sliding TRM-UI Tabs (matches approved web preview 1:1!)
        int ty = y + 46;
        final String[] oreKeys = { "veins", "oil", "cracker", "esp" };
        String crackerTabLabel = sc != null
                ? ("✦ 种子反推 (" + (sc.structures.size() + sc.gtnhVeins.size()) + ")")
                : "✦ 种子反推";
        String[] oreLabels = {
                "GTNH 矿脉预测",
                "地下流体油田",
                crackerTabLabel,
                "ESP 透视配置"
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

        if ("veins".equals(oreTab)) {
            ui.drawTextInputWithIcon(inOreQuery, x, by, Math.max(140, w - 340), 32, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + w - 332, by, 102, 32, RtsIcons.Icon.AI_SPARK, "读取单人", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    boolean ok = ore.tryAutoDetectSingleplayerSeed();
                    lastOreStatusMs = 0L;
                    lastVeinsQueryMs = 0L;
                    lastOilsQueryMs = 0L;
                    toast.accept(ok ? "已自动读取单人存档 64 位种子" : "联机服无本地单人存档，请前往「种子反推」");
                }
            }, null);
            ui.drawIconTextButton(x + w - 222, by, 106, 32, RtsIcons.Icon.ORESIM, "✦ 种子反推", "primary", mx, my, new Runnable() {
                @Override public void run() { oreTab = "cracker"; }
            }, null);
            ui.drawIconTextButton(x + w - 108, by, 108, 32, RtsIcons.Icon.STOP, "停止采矿", "danger", mx, my, new Runnable() {
                @Override public void run() { ore.stopMiner(); lastOreStatusMs = 0L; toast.accept("已停止 OreSim 自动采矿"); }
            }, null);

            BlockPos3 oreFeet = RtsUiApi.world().getPlayerFeet();
            int pcx = oreFeet != null ? (oreFeet.x >> 4) : 0;
            int pcz = oreFeet != null ? (oreFeet.z >> 4) : 0;
            String vKey = st.hasSeed + "|" + st.activeSeed + "|" + oreRadiusChunks + "|" + pcx + "," + pcz + "|" + queryFinal;
            long oreNow = System.currentTimeMillis();
            long vTtl = cachedOreVeins.isEmpty() ? 300L : 1500L;
            if (!vKey.equals(cachedVeinsKey) || (oreNow - lastVeinsQueryMs) >= vTtl) {
                cachedVeinsKey = vKey;
                lastVeinsQueryMs = oreNow;
                cachedOreVeins = st.hasSeed ? ore.findNearestVeins(queryFinal, oreRadiusChunks, 48)
                        : Collections.<GtnhOreSimulator.VeinSearchResult>emptyList();
            }
            List<GtnhOreSimulator.VeinSearchResult> veins = cachedOreVeins;
            int listY = by + 40;
            int listH = Math.max(60, bh - 42);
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
                fSub.draw(fSub.trim("坐标 (" + cx + ", Y=" + cy + ", " + cz + ") · " + vp.roll.vein.summaryOres(), Math.max(60, rowW - 204)), x + 14, ly + 21, pal.muted);
                ui.drawIconTextButton(x + rowW - 182, ly + 5, 84, 28, RtsIcons.Icon.WORLD, "导航前往", "ghost", mx, my, new Runnable() {
                    @Override public void run() { toast.accept(RtsUiApi.world().walkTo(new BlockPos3(cx, cy, cz), 2).message); }
                }, null);
                ui.drawIconTextButton(x + rowW - 90, ly + 5, 84, 28, RtsIcons.Icon.PLAY, "自动挖矿", "primary", mx, my, new Runnable() {
                    @Override public void run() { lastOreStatusMs = 0L; toast.accept(ore.startMineVein(vp.roll, queryFinal).message); }
                }, null);
                ly += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listY + 2, listH - 4, vScroll, vis, veins.size());
            if (veins.isEmpty()) {
                List<String> eLines = fReg.wrap("暂无预测矿脉。单人请点「读取单人」，多人服请点「✦ 种子反推」纯客户端反推 48-bit S48 种子。", Math.max(120, w - 32), 3);
                ui.drawCard(x, listY, w, Math.max(64, 22 + eLines.size() * 18), false);
                int ey = listY + 14;
                for (String ln : eLines) { fReg.draw(ln, x + 16, ey, pal.muted); ey += 18; }
            }
        } else if ("oil".equals(oreTab)) {
            ui.drawTextInputWithIcon(inOreQuery, x, by, Math.max(160, w - 122), 32, RtsIcons.Icon.SEARCH);
            ui.drawIconTextButton(x + w - 114, by, 114, 32, RtsIcons.Icon.ORESIM, "✦ 种子反推", "primary", mx, my, new Runnable() {
                @Override public void run() { oreTab = "cracker"; }
            }, null);

            BlockPos3 oilFeet = RtsUiApi.world().getPlayerFeet();
            int ocx = oilFeet != null ? (oilFeet.x >> 4) : 0;
            int ocz = oilFeet != null ? (oilFeet.z >> 4) : 0;
            String oKey = st.hasSeed + "|" + st.activeSeed + "|" + ocx + "," + ocz + "|" + queryFinal;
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
                fSub.draw(fSub.trim("区块 (" + oil.chunkX + ", " + oil.chunkZ + ") · 坐标 (" + ox + ", " + oz + ")", oilTxtMax), x + 14, ly + 21, pal.muted);
                ui.drawIconTextButton(x + rowW - 102, ly + 5, 94, 28, RtsIcons.Icon.WORLD, "导航前往", "ghost", mx, my, new Runnable() {
                    @Override public void run() { toast.accept(RtsUiApi.world().walkTo(new BlockPos3(ox, 65, oz), 2).message); }
                }, null);
                ly += rowStep;
            }
            ui.drawThinScrollBar(x + w - 5, listY + 2, listH - 4, oScroll, vis, oils.size());
            if (oils.isEmpty()) {
                List<String> eLines = fReg.wrap("暂无匹配油田预测结果（请先配置世界种子或完成 S48 种子反推）。", Math.max(120, w - 32), 2);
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

    private void renderSeedCrackerTab(FontRenderer fr, LiquidWidgets ui, final OreSimUiApi ore,
                                      OreSimUiApi.OreSimStatusSnapshot st, OreSimUiApi.SeedCrackerSnapshot sc,
                                      int x, int y, int w, int h, int mx, int my, final Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        RtsTrueTypeFont fMono = RtsTrueTypeFont.mono(11.5f, true);

        // Top Full-Width Seed Management Card (64-bit / 48-bit S48)
        int topH = 66;
        ui.drawCard(x, y, w, topH, false);
        fBold.draw("世界种子管理（支持 64-bit / 48-bit S48 · 多人服无需 OP）", x + 14, y + 8, pal.ink);
        int btnApplyW = 96;
        int btnSpW = 116;
        int btnClearW = 68;
        int inputW = Math.max(110, w - 28 - btnApplyW - btnSpW - btnClearW - 18);
        ui.drawTextInputWithIcon(inOreSeed, x + 14, y + 29, inputW, 28, RtsIcons.Icon.ORESIM);
        int bx = x + 20 + inputW;
        ui.drawIconTextButton(bx, y + 29, btnApplyW, 28, RtsIcons.Icon.CHECK, "应用种子", "primary", mx, my, new Runnable() {
            @Override public void run() { lastVeinsQueryMs = 0L; lastOilsQueryMs = 0L; toast.accept(ore.parseAndApplySeed(inOreSeed.value, true).message); }
        }, null);
        bx += btnApplyW + 6;
        ui.drawIconTextButton(bx, y + 29, btnSpW, 28, RtsIcons.Icon.AI_SPARK, "读取单人存档", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                boolean ok = ore.tryAutoDetectSingleplayerSeed();
                lastVeinsQueryMs = 0L;
                lastOilsQueryMs = 0L;
                toast.accept(ok ? "已自动读取单人存档种子" : "非单人存档，请使用下方种子反推");
            }
        }, null);
        bx += btnSpW + 6;
        ui.drawIconTextButton(bx, y + 29, Math.max(btnClearW, (x + w - 14) - bx), 28, RtsIcons.Icon.CLOSE, "清空", "danger", mx, my, new Runnable() {
            @Override public void run() { ore.clearSeed(); inOreSeed.value = ""; lastVeinsQueryMs = 0L; lastOilsQueryMs = 0L; toast.accept("已清空世界种子"); }
        }, null);

        // Lower 2-Column SeedCracker Workspace
        int bodyY = y + topH + 10;
        int bodyH = Math.max(180, h - topH - 10);
        int leftW = (int) (w * 0.52);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // ---- Left Card: WorldFeatureScanner + Entropy + 2-Stage Multi-Threaded Solver ----
        ui.drawCard(x, bodyY, leftW, bodyH, false);
        String stLabel = sc.status == GtnhSeedCracker.Status.CRACKED ? "反推成功"
                : (sc.status == GtnhSeedCracker.Status.CRACKING_48 ? "求解 S48"
                : (sc.status == GtnhSeedCracker.Status.LIFTING_64 ? "64-bit 提升"
                : (sc.canStartCrack ? "可启动" : "观测不足")));
        String stTone = sc.status == GtnhSeedCracker.Status.CRACKED ? "ok" : (sc.running ? "accent" : (sc.canStartCrack ? "ok" : "warn"));
        int stW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(stLabel)) + 16;
        fBold.draw(fBold.trim("被动特征扫描与求解 · SeedCracker", Math.max(80, leftW - 36 - stW)), x + 14, bodyY + 10, pal.ink);
        ui.drawChip(fr, x + leftW - 14 - stW, bodyY + 8, stLabel, stTone);

        // Auto-scan toggle row
        int asY = bodyY + 34;
        ui.drawRow(x + 14, asY, leftW - 28, 30, false, false);
        fReg.draw(fReg.trim("自动后台扫描周围区块 (≤2ch/tick 零卡顿)", leftW - 84), x + 22, asY + 7, pal.ink);
        ui.drawSwitch("seed_autoscan", x + leftW - 58, asY + 5, sc.autoScan, new Runnable() {
            @Override public void run() { ore.setAutoScanSeedFeatures(!sc.autoScan); }
        });

        // 5 Live Observation Counters
        int statY = asY + 36;
        int statGap = 6;
        int statW = (leftW - 28 - statGap * 4) / 5;
        String[][] stats = {
                { "已扫区块", String.valueOf(sc.scannedChunks) },
                { "1.7结构", sc.structures.size() + "/2+" },
                { "GTNH矿脉", String.valueOf(sc.gtnhVeins.size()) },
                { "刷怪地牢", String.valueOf(sc.dungeonCount) },
                { "生物群系", sc.biomes.size() + "/32" }
        };
        for (int i = 0; i < 5; i++) {
            int sx = x + 14 + i * (statW + statGap);
            ui.drawRow(sx, statY, statW, 38, false, false);
            fSub.drawCentered(stats[i][0], sx + statW * 0.5, statY + 4, pal.muted);
            int valCol = (i == 1) ? (sc.structures.size() >= 2 ? pal.trmOk() : pal.trmWarn())
                    : (i == 2 ? pal.trmAccentText() : pal.ink);
            fMono.drawCentered(stats[i][1], sx + statW * 0.5, statY + 19, valCol);
        }

        // Constraint Entropy Bar (out of 48.0 bits)
        int entY = statY + 44;
        ui.drawRow(x + 14, entY, leftW - 28, 42, false, false);
        String bitsTxt = String.format(Locale.ROOT, "%.1f / 48.0 bits", sc.entropyBits);
        int bitsW = (int) Math.ceil(fMono.width(bitsTxt));
        int bitsCol = sc.entropyBits >= 32.0 ? pal.trmOk() : (sc.entropyBits >= 24.0 ? pal.trmAccentText() : pal.trmWarn());
        fReg.draw(fReg.trim("约束信息熵 (≥2结构 · ≥24b)", Math.max(72, leftW - 54 - bitsW)), x + 22, entY + 5, pal.ink);
        fMono.draw(bitsTxt, x + leftW - 22 - bitsW, entY + 5, bitsCol);
        ui.drawProgressBar(x + 22, entY + 26, leftW - 44, 7, sc.entropyBits / 48.0, bitsCol);

        // 3 Solver Action Buttons
        int actY = entY + 48;
        int aGap = 6;
        int ab1 = (leftW - 28 - aGap * 2) * 36 / 100;
        int ab2 = (leftW - 28 - aGap * 2) * 42 / 100;
        int ab3 = (leftW - 28 - aGap * 2) - ab1 - ab2;
        ui.drawIconTextButton(x + 14, actY, ab1, 30, RtsIcons.Icon.SEARCH, "扫 11×11", "ghost", mx, my, new Runnable() {
            @Override public void run() { toast.accept(ore.scanLoadedChunksNow(5).message); }
        }, null);
        if (sc.running) {
            ui.drawIconTextButton(x + 14 + ab1 + aGap, actY, ab2, 30, RtsIcons.Icon.STOP, "取消反推", "danger", mx, my, new Runnable() {
                @Override public void run() { ore.cancelSeedCracker(); toast.accept("已取消后台种子反推"); }
            }, null);
        } else {
            ui.drawIconTextButton(x + 14 + ab1 + aGap, actY, ab2, 30, RtsIcons.Icon.PLAY, "开始反推种子", "primary", mx, my, new Runnable() {
                @Override public void run() { toast.accept(ore.startSeedCracker().message); }
            }, null);
        }
        ui.drawIconTextButton(x + 14 + ab1 + ab2 + aGap * 2, actY, ab3, 30, RtsIcons.Icon.CLOSE, "重置", "danger", mx, my, new Runnable() {
            @Override public void run() { ore.resetSeedCracker(); toast.accept("已清空所有反推观测数据"); }
        }, null);

        // Solver Progress & Recovered Seed Output Box
        int progY = actY + 36;
        int progH = Math.max(54, (bodyY + bodyH - 12) - progY);
        ui.drawRow(x + 14, progY, leftW - 28, progH, sc.status == GtnhSeedCracker.Status.CRACKED, false);
        fReg.draw("求解状态：" + formatCrackerStatusLabel(sc.status) + " (" + Math.round(sc.progressFraction * 100.0) + "%)", x + 22, progY + 6, pal.ink);
        ui.drawProgressBar(x + 22, progY + 24, leftW - 44, 6, sc.progressFraction,
                sc.status == GtnhSeedCracker.Status.CRACKED ? pal.trmOk() : pal.accent);
        fSub.draw(fSub.trim(sc.statusDetail, leftW - 44), x + 22, progY + 35, pal.muted);
        if (sc.crackedSeed64 != null && progH >= 66) {
            String s48Str = !sc.crackedStructureSeeds.isEmpty()
                    ? String.format(Locale.ROOT, "S48=0x%012X", sc.crackedStructureSeeds.get(0) & 0xFFFFFFFFFFFFL)
                    : "";
            fMono.draw(fMono.trim("64-bit=" + sc.crackedSeed64 + (s48Str.isEmpty() ? "" : ("  ·  " + s48Str)), leftW - 44),
                    x + 22, progY + 50, pal.trmAccentText());
        }

        // ---- Right Card: Manual 1.7.10 Structure Chunk Entry + Scrollable Observations ----
        ui.drawCard(rightX, bodyY, rightW, bodyH, false);
        fBold.draw("手动录入 1.7.10 结构区块 & 观测明细", rightX + 14, bodyY + 10, pal.ink);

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
        ui.drawIconTextButton(addX, r1Y, Math.max(addW, (rightX + rightW - 14) - addX), 28, RtsIcons.Icon.PLUS, "添加", "primary", mx, my, new Runnable() {
            @Override
            public void run() {
                try {
                    int cxVal = Integer.parseInt(inStructCx.value.trim());
                    int czVal = Integer.parseInt(inStructCz.value.trim());
                    toast.accept(ore.addStructureObservation(crackerStructType, cxVal, czVal).message);
                } catch (NumberFormatException ex) {
                    toast.accept("请输入整数区块坐标 cX 与 cZ（方块坐标 ÷ 16 向下取整）");
                }
            }
        }, null);

        // Live 1.7.10 32x32 Region Offset Validator
        int valY = r1Y + 33;
        String valMsg;
        int valCol;
        try {
            int cxVal = Integer.parseInt(inStructCx.value.trim());
            int czVal = Integer.parseInt(inStructCz.value.trim());
            SeedObservations.StructureObs probe = new SeedObservations.StructureObs(crackerStructType, cxVal, czVal);
            boolean ok = probe.isValidRegionOffset();
            valMsg = "reg(" + probe.regionX + "," + probe.regionZ + ") off(" + probe.offsetX + "," + probe.offsetZ + ") · "
                    + (ok ? "✓ 有效 (0..23)" : "✕ 越界 (须 0..23)");
            valCol = ok ? pal.trmOk() : pal.trmDanger();
        } catch (Throwable ignored) {
            valMsg = "提示：输入区块坐标 cX/cZ，实时校验 1.7.10 偏移 0..23";
            valCol = pal.muted;
        }
        fSub.draw(fSub.trim(valMsg, rightW - 28), rightX + 14, valY, valCol);

        // SegmentControl: Structures | GTNH Veins | Biomes
        int segY = valY + 18;
        final String[] obsKeys = { "structures", "veins", "biomes" };
        String[] obsLabels = {
                "结构 (" + sc.structures.size() + ")",
                "矿脉 (" + sc.gtnhVeins.size() + ")",
                "群系 (" + sc.biomes.size() + ")"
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
                fReg.draw(fReg.trim(s.type.displayLabel() + " @ Chunk(" + s.chunkX + "," + s.chunkZ + ")", Math.max(40, rowW - 44)), rightX + 22, oy + 3, pal.ink);
                fSub.draw(fSub.trim("reg(" + s.regionX + "," + s.regionZ + ") off(" + s.offsetX + "," + s.offsetZ + ") · salt " + s.type.salt, Math.max(40, rowW - 44)), rightX + 22, oy + 17, pal.muted);
                ui.drawIconButton(rightX + 14 + rowW - 28, oy + 3, 24, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { ore.removeStructureObservation(s); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) fSub.draw(fSub.trim("暂无结构观测 · 探索或手动录入 ≥2 处 1.7.10 结构", Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
        } else if ("veins".equals(crackerObsTab)) {
            int total = sc.gtnhVeins.size();
            int oScroll = ui.registerScrollRegion("cracker_obs", rightX + 10, listY, rightW - 20, listH, total, vis);
            int rowW = total > vis ? (rightW - 34) : (rightW - 28);
            int oy = listY;
            for (int i = oScroll; i < total && oy + rowStep - 3 <= listY + listH; i++) {
                final SeedObservations.GtnhVeinObs v = sc.gtnhVeins.get(i);
                ui.drawRow(rightX + 14, oy, rowW, rowStep - 3, false, false);
                fReg.draw(fReg.trim(v.veinInternalName + " (" + v.matchedOreBlocks + "块)", Math.max(40, rowW - 44)), rightX + 22, oy + 3, pal.ink);
                fSub.draw(fSub.trim("oreChunk(" + v.oreseedX + "," + v.oreseedZ + ") · Y:" + v.observedMinY + ".." + v.observedMaxY, Math.max(40, rowW - 44)), rightX + 22, oy + 17, pal.muted);
                ui.drawIconButton(rightX + 14 + rowW - 28, oy + 3, 24, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() { ore.removeVeinObservation(v); }
                });
                oy += rowStep;
            }
            ui.drawThinScrollBar(rightX + rightW - 12, listY + 2, listH - 4, oScroll, vis, total);
            if (total == 0) fSub.draw(fSub.trim("暂无 GTNH 矿脉观测 · 开启自动扫描或点「扫 11×11」", Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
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
            if (total == 0) fSub.draw(fSub.trim("暂无生物群系采样（用于 S48 → 64-bit 高 16 位提升）", Math.max(80, rightW - 32)), rightX + 16, listY + 12, pal.muted);
        }
    }

    private static String formatSeedSourceLabel(OreSimManager.SeedSource src) {
        if (src == null) return "未配置";
        switch (src) {
            case NONE: return "未配置";
            case SINGLEPLAYER: return "单人存档";
            case SAVED: return "已存配置";
            case MANUAL: return "手动指定";
            case CRACKED: return "种子反推";
            default: return src.name();
        }
    }

    private static String formatCrackerStatusLabel(GtnhSeedCracker.Status st) {
        if (st == null) return "待机";
        switch (st) {
            case IDLE: return "待机";
            case CRACKING_48: return "求解 S48";
            case LIFTING_64: return "64-bit 提升";
            case CRACKED: return "反推成功";
            case FAILED: return "求解失败";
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

        // Left Card: ESP Style SegmentControl + Batch Vein Toggles
        ui.drawCard(x, y, leftW, Math.min(h, 250), false);
        fBold.draw("ESP 透视风格与批量开关", x + 16, y + 14, pal.ink);
        fSub.draw("ESP 渲染风格 (setEspStyle)：", x + 16, y + 42, pal.muted);
        final OreSimConfig.EspStyle[] espStyles = OreSimConfig.EspStyle.values();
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
                toast.accept("ESP 透视风格：" + espStyles[idx].displayLabel());
            }
        });

        int bw = (leftW - 40) / 2;
        ui.drawIconTextButton(x + 16, y + 110, bw, 32, RtsIcons.Icon.CHECK, "全部矿脉开 ESP", "ghost", mx, my, new Runnable() {
            @Override public void run() { ore.enableAllVeins(); toast.accept("已为全部矿脉开启 ESP 高亮"); }
        }, null);
        ui.drawIconTextButton(x + 24 + bw, y + 110, bw, 32, RtsIcons.Icon.CLOSE, "全部关闭", "ghost", mx, my, new Runnable() {
            @Override public void run() { ore.disableAllVeins(); toast.accept("已关闭全部单矿脉 ESP 高亮"); }
        }, null);

        fSub.draw("搜索半径 (区块)：" + oreRadiusChunks + " ch", x + 16, y + 158, pal.ink);
        ui.drawSlider("ore_rad_ch", x + 16, y + 178, leftW - 32, 8, 64, oreRadiusChunks, new DoubleConsumer() {
            @Override public void accept(double v) { oreRadiusChunks = (int) Math.round(v); }
        });

        ui.drawIconTextButton(x + 16, y + 206, leftW - 32, 30, RtsIcons.Icon.ORESIM, "前往种子反推 (SeedCracker) ›", "primary", mx, my, new Runnable() {
            @Override public void run() { oreTab = "cracker"; }
        }, null);

        // Right Card: ESP Switches + Range
        ui.drawCard(rightX, y, rightW, Math.min(h, 250), false);
        fBold.draw("3D 透视渲染开关", rightX + 16, y + 14, pal.ink);
        int espLblMax = Math.max(60, rightW - 76);
        int sy = y + 46;
        fReg.draw(fReg.trim("启用矿脉/油田 3D 透视 (ESP)", espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_en", rightX + rightW - 52, sy, st.espEnabled, new Runnable() {
            @Override public void run() { ore.setEspEnabled(!st.espEnabled); }
        });
        sy += 34;
        fReg.draw(fReg.trim("显示所有预测矿脉 (否则仅勾选)", espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_all", rightX + rightW - 52, sy, st.showAllVeinsInEsp, new Runnable() {
            @Override public void run() { ore.setShowAllVeinsInEsp(!st.showAllVeinsInEsp); }
        });
        sy += 34;
        fReg.draw(fReg.trim("显示矿脉中心光柱", espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_cen", rightX + rightW - 52, sy, st.showVeinCenters, new Runnable() {
            @Override public void run() { ore.setShowVeinCenters(!st.showVeinCenters); }
        });
        sy += 34;
        fReg.draw(fReg.trim("显示地下流体油田框", espLblMax), rightX + 16, sy + 2, pal.ink);
        ui.drawSwitch("esp_oil", rightX + rightW - 52, sy, st.showFluidFields, new Runnable() {
            @Override public void run() { ore.setShowFluidFields(!st.showFluidFields); }
        });
        sy += 38;
        fSub.draw("ESP 渲染范围：" + st.espRangeBlocks + " 格", rightX + 16, sy, pal.ink);
        ui.drawSlider("esp_rng", rightX + 16, sy + 18, rightW - 32, 32, 256, st.espRangeBlocks, new DoubleConsumer() {
            @Override public void accept(double v) { ore.setEspRangeBlocks((int) Math.round(v)); }
        });
    }

    // =========================================================================
    //  Route 9: Tinkers' Construct Workshop (All Tools + IguanaTweaks Part-Filtered Materials!)
    // =========================================================================

    void renderTinkers(Minecraft mc, FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                       int scroll, final Consumer<String> toast) {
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
        fTitle.draw(fTitle.trim("匠魂定制工坊 · Tinkers' Construct", Math.max(120, w - 300)), x, y, pal.ink);
        fSub.draw(fSub.trim("全部 " + allTools.size() + " 种已注册工具 · 按部件槽位自动过滤 IguanaTweaks 适用材质（含弓弦/箭羽专用材质）", Math.max(120, w - 12)), x, y + 25, pal.muted);

        if (allTools.isEmpty()) {
            ui.drawCard(x, y + 52, w, 72, false);
            fReg.draw(tic.isAvailable()
                    ? "正在后台索引匠魂工具与材质目录，请稍候…"
                    : "未检测到 Tinkers' Construct 模组。", x + 18, y + 78, pal.muted);
            return;
        }

        // Resolve active tool + per-tool guaranteed-compatible slot materials
        TinkersRecipeBridge.ToolSpec pickedTool = null;
        for (TinkersRecipeBridge.ToolSpec t : allTools) {
            if (t.registryId.equals(ticSelectedToolId)) { pickedTool = t; break; }
        }
        if (pickedTool == null) {
            pickedTool = allTools.get(0);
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
        // Validate slot compatibility ONLY when tool changes or catalog reloads (not 60 times/sec!)
        String valKey = tool.registryId + "|" + allMats.size();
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
        final int[] activeMats = slotMats;

        // Top Actions: Quantity +/- & Queue / Craft Now
        int ax = x + w;
        ax -= 104;
        ui.drawIconTextButton(ax, y + 2, 104, 30, RtsIcons.Icon.PLAY, "立即合成", "primary", mx, my, new Runnable() {
            @Override public void run() { toast.accept(tic.craftCustomToolNow(tool, activeMats[0], activeMats[1], activeMats[2], activeMats[3], ticCount).message); }
        }, null);
        ax -= 96;
        ui.drawIconTextButton(ax, y + 2, 90, 30, RtsIcons.Icon.PLUS, "加入队列", "ghost", mx, my, new Runnable() {
            @Override public void run() { toast.accept(tic.queueCustomTool(tool, activeMats[0], activeMats[1], activeMats[2], activeMats[3], ticCount).message); }
        }, null);
        ax -= 88;
        ui.drawIconButton(ax, y + 2, 26, 30, RtsIcons.Icon.MINUS, "ghost", mx, my, new Runnable() {
            @Override public void run() { ticCount = Math.max(1, ticCount - 1); }
        });
        RtsTrueTypeFont.mono(12.0f, true).drawCentered("×" + ticCount, ax + 41, y + 10, pal.ink);
        ui.drawIconButton(ax + 56, y + 2, 26, 30, RtsIcons.Icon.PLUS, "ghost", mx, my, new Runnable() {
            @Override public void run() { ticCount = Math.min(16, ticCount + 1); }
        });

        // ---- Top Card: Scalable All-Tools Category Filter + Search + Scrollable Multi-Column Grid ----
        int topY = y + 44;
        int topH = 114;
        ui.drawCard(x, topY, w, topH, false);

        final String[] catKeys = { "ALL", "挖掘工具", "近战武器", "远程与弹药", "盾牌护具" };
        String[] catLabels = { "全部 (" + allTools.size() + ")", "挖掘", "近战", "远程弹药", "盾牌" };
        int catIdx = 0;
        for (int i = 0; i < catKeys.length; i++) {
            if (catKeys[i].equals(ticToolCategory)) catIdx = i;
        }
        int segW = Math.min(410, Math.max(240, w - 210));
        ui.drawSegmentControl("tic_tool_cat", x + 12, topY + 10, segW, 28, catLabels, null, catIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { ticToolCategory = catKeys[idx]; ui.setScrollOffset("tic_tools", 0); }
        });
        int tsX = x + 20 + segW;
        ui.drawTextInputWithIcon(inTicToolSearch, tsX, topY + 10, Math.max(110, (x + w - 12) - tsX), 28, RtsIcons.Icon.SEARCH);

        String tq = inTicToolSearch.value.trim().toLowerCase(Locale.ROOT);
        String toolsFKey = allTools.size() + "|" + ticToolCategory + "|" + tq;
        if (!toolsFKey.equals(cachedTicToolsFilterKey)) {
            cachedTicToolsFilterKey = toolsFKey;
            List<TinkersRecipeBridge.ToolSpec> built = new ArrayList<>();
            for (TinkersRecipeBridge.ToolSpec ts : allTools) {
                if (!"ALL".equals(ticToolCategory) && !ticToolCategory.equals(tic.getToolCategory(ts))) continue;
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
                String lbl = ts.displayName + (ts.requiresToolForge() ? " [锻]" : "");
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

        // ---- Lower 2-Column Area: Left = Slot-Compatible Material Picker, Right = Dynamic Tool Slots & Stats ----
        int bodyY = topY + topH + 10;
        int bodyH = Math.max(180, (y + h) - bodyY);
        int leftW = (int) (w * 0.56);
        int rightX = x + leftW + 12;
        int rightW = w - leftW - 12;

        // Strict per-slot compatible materials cached per (tool, slot)
        String activeSlotLabel = tic.getSlotLabel(tool, ticActiveSlot);
        String activePartKey = tic.getSlotPartKey(tool, ticActiveSlot);
        String compatKey = tool.registryId + "|" + ticActiveSlot + "|" + allMats.size();
        if (!compatKey.equals(cachedTicCompatKey)) {
            cachedTicCompatKey = compatKey;
            cachedTicCompatMats = tic.getCompatibleMaterialsForSlot(tool, ticActiveSlot);
        }
        List<TinkersRecipeBridge.MaterialSpec> compatMats = cachedTicCompatMats;
        int excludedCount = Math.max(0, allMats.size() - compatMats.size());

        ui.drawCard(x, bodyY, leftW, bodyH, false);
        fBold.draw(fBold.trim("为【" + activeSlotLabel + " · " + activePartKey + "】选择适用材质", leftW - 28), x + 14, bodyY + 10, pal.ink);
        fSub.draw(fSub.trim("当前槽位可用 " + compatMats.size() + " 种材质" + (excludedCount > 0 ? ("（已自动屏蔽 " + excludedCount + " 种不兼容材质）") : "（专用部件材质）"), leftW - 28),
                x + 14, bodyY + 28, pal.trmAccentText());

        // Search + Sort Dropdown
        final String[] sortKeys = { "recommended", "harvest", "durability", "speed", "attack", "handle" };
        String[] sortLabels = { "默认排序", "挖掘等级 ↓", "基础耐久 ↓", "挖掘速度 ↓", "攻击力 ↓", "柄倍率 ↓" };
        int sortIdx = 0;
        for (int i = 0; i < sortKeys.length; i++) {
            if (sortKeys[i].equals(ticMatSort)) sortIdx = i;
        }
        int sortW = 112;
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
            String statsLine = String.format(Locale.ROOT, "挖掘Lv%d · 耐久%d · 速%.1f · 柄×%.2f · 攻%d",
                    ms.harvestLevel, ms.durability, ms.miningSpeed / 100.0, ms.handleModifier, ms.attack);
            fSub.draw(fSub.trim(statsLine, mRowW - 56), x + 46, myPos + 18, pal.muted);

            ui.addHit(x + 14, myPos, mRowW, mStep - 3, new Runnable() {
                @Override public void run() { activeMats[ticActiveSlot] = ms.id; }
            });
            myPos += mStep;
        }
        ui.drawThinScrollBar(x + leftW - 12, mListY + 2, mListH - 4, mScroll, mVis, filteredMats.size());
        if (filteredMats.isEmpty()) {
            fSub.draw("无匹配的适用材质，请清空搜索词。", x + 18, mListY + 12, pal.muted);
        }

        // ---- Right Card: Live Assembled Tool Preview (cached per material combo!) + Dynamic 2/3/4 Slots + Live Stats ----
        ui.drawCard(rightX, bodyY, rightW, bodyH, true);
        String prevKey = tool.registryId + "|" + activeMats[0] + "," + activeMats[1] + "," + activeMats[2] + "," + activeMats[3];
        if (!prevKey.equals(cachedTicPreviewKey) || (ticNow - lastTicSlotResolveMs) >= 200L) {
            boolean keyChanged = !prevKey.equals(cachedTicPreviewKey);
            cachedTicPreviewKey = prevKey;
            lastTicSlotResolveMs = ticNow;
            if (keyChanged) {
                ItemStack built = tic.buildCustomToolStack(tool, activeMats[0], activeMats[1], activeMats[2], activeMats[3]);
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
        fSub.draw(fSub.trim(tool.requiresToolForge() ? "工具锻造台 (Tool Forge)" : "工具装配台 (Tool Station)", ticHeadMax), rightX + 46, bodyY + 29, pal.muted);
        ui.drawIconTextButton(rightX + rightW - 76, bodyY + 12, 64, 26, null, "重置", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                for (int s = 0; s < 4; s++) {
                    activeMats[s] = s < partCount ? tic.getDefaultMaterialIdForSlot(tool, s) : 0;
                }
                cachedTicPreviewKey = "";
                toast.accept("已重置 " + tool.displayName + " 为推荐适用材质");
            }
        }, null);

        // Dynamic Slot Cards (strictly renders actual 2 / 3 / 4 parts using cached slot materials!)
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

        // Live Stats Tiles below slots (from cached head/handle MaterialSpecs)
        TinkersRecipeBridge.MaterialSpec headMat = cachedTicHeadMat;
        TinkersRecipeBridge.MaterialSpec handleMat = cachedTicHandleMat;
        int headLv = headMat != null ? headMat.harvestLevel : 0;
        float hMod = handleMat != null ? Math.max(0.3f, handleMat.handleModifier) : 1.0f;
        int estDur = headMat != null ? Math.round(headMat.durability * hMod * (tool.requiresToolForge() ? 1.5f : 1.0f)) : 0;
        double estSpd = headMat != null ? (headMat.miningSpeed / 100.0) : 0.0;
        int estAtk = (headMat != null ? headMat.attack : 1) + (tool.requiresToolForge() ? 3 : 1);

        int stY = Math.max(sy + 4, bodyY + bodyH - 52);
        if (stY + 42 <= bodyY + bodyH) {
            int tileGap = 6;
            int tileW = (rightW - 24 - tileGap * 3) / 4;
            String[][] tiles = {
                    { "挖掘Lv", String.valueOf(headLv) },
                    { "估算耐久", String.valueOf(estDur) },
                    { "挖掘速度", String.format(Locale.ROOT, "%.1f", estSpd) },
                    { "基础攻击", String.valueOf(estAtk) }
            };
            for (int i = 0; i < 4; i++) {
                int tx = rightX + 12 + i * (tileW + tileGap);
                ui.drawRow(tx, stY, tileW, 40, false, false);
                fSub.drawCentered(tiles[i][0], tx + tileW * 0.5, stY + 5, pal.muted);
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
    //  Route 10: World, Projections & Safe 1x1 Demolition
    // =========================================================================

    void renderWorld(FontRenderer fr, LiquidWidgets ui, int x, int y, int w, int h, int mx, int my,
                     int scroll, final Consumer<String> toast) {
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

        fTitle.draw(fTitle.trim("世界导航、投影建造与安全 1×1 拆除", Math.max(120, w)), x, y, pal.ink);
        fSub.draw(fSub.trim("ProjectionUiApi · DemolitionUiApi (绝不连坐拆除周边管线) · WorldNavUiApi", Math.max(120, w)), x, y + 25, pal.muted);

        int ty = y + 48;
        final String[] wKeys = { "proj", "demo", "nav" };
        String[] wLabels = {
                "幽灵投影队列 (" + cachedWorldProjStatus.totalCount + ")",
                "安全 1×1 拆除 (" + cachedWorldDemoStatus.queueSize + ")",
                "寻路与扳手连接"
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
            ui.drawIconTextButton(cxBtn, ay, bAutoW, 32, RtsIcons.Icon.BOLT, ps.autoBuildEnabled ? "自建：开" : "自建：关", ps.autoBuildEnabled ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() { lastWorldSnapMs = 0L; toast.accept("自动建造：" + (proj.toggleAutoBuild() ? "已开启" : "已暂停")); }
            }, null);
            cxBtn += bAutoW + bGap;
            ui.drawIconTextButton(cxBtn, ay, bAe2W, 32, null, ps.useAe2DirectPickBlock ? "AE2直拉：开" : "AE2直拉：关", ps.useAe2DirectPickBlock ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() { proj.setUseAe2DirectPickBlock(!ps.useAe2DirectPickBlock); lastWorldSnapMs = 0L; }
            }, null);
            cxBtn += bAe2W + bGap;
            ui.drawIconTextButton(cxBtn, ay, bHoloW, 32, RtsIcons.Icon.CUBE_3D, "准星全息自建", "ghost", mx, my, new Runnable() {
                @Override public void run() { lastWorldSnapMs = 0L; toast.accept(proj.startStructureLibAutoBuildLookedBlock(64).message); }
            }, null);
            cxBtn += bHoloW + bGap;
            ui.drawIconTextButton(cxBtn, ay, rotW, 32, RtsIcons.Icon.RESUME, "旋转", "ghost", mx, my, new Runnable() {
                @Override public void run() { lastWorldSnapMs = 0L; toast.accept("朝向：" + proj.rotatePlacementFacing(1)); }
            }, null);
            cxBtn += rotW + bGap;
            ui.drawIconTextButton(cxBtn, ay, clrW, 32, RtsIcons.Icon.CLOSE, "清空", "danger", mx, my, new Runnable() {
                @Override public void run() { proj.clearAll(); lastWorldSnapMs = 0L; toast.accept("已清空投影队列"); }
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
                        com.gtnhrts.projection.ProjectionManager.facingLabel(e.desiredFacing),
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
                List<String> eLines = fSub.wrap("投影队列为空。按 [" + com.gtnhrts.client.RtsKeyHandler.builderKeyLabel()
                        + "] 进入 3D 建造视图或点击上方「准星全息自建」开始布置多方块/单方块投影。", Math.max(120, w - 36), 3);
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
            ui.drawIconTextButton(dxBtn, by + 16, d1W, 32, RtsIcons.Icon.PLAY, ds.autoDemolishEnabled ? "自动拆除：开" : "启动自动拆除", "primary", mx, my, new Runnable() {
                @Override public void run() { lastWorldSnapMs = 0L; toast.accept("自动拆除：" + (demo.toggleAutoDemolish() ? "已开启" : "已暂停")); }
            }, null);
            dxBtn += d1W + dGap;
            ui.drawIconTextButton(dxBtn, by + 16, d2W, 32, null, "标记准星方块", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    lastWorldSnapMs = 0L;
                    toast.accept(looked != null ? demo.addBlock(looked).message : "准星未指向方块");
                }
            }, null);
            dxBtn += d2W + dGap;
            ui.drawIconTextButton(dxBtn, by + 16, d3W, 32, RtsIcons.Icon.BOLT, "立即安全单拆", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    lastWorldSnapMs = 0L;
                    toast.accept(looked != null ? demo.mineSingleBlockNow(looked).message : "准星未指向方块");
                }
            }, null);
            dxBtn += d3W + dGap;
            ui.drawIconTextButton(dxBtn, by + 16, dClrW, 32, RtsIcons.Icon.CLOSE, "清空", "danger", mx, my, new Runnable() {
                @Override public void run() { demo.clearAll(); lastWorldSnapMs = 0L; toast.accept("已清空拆除队列"); }
            }, null);

            ui.drawTextInputWithIcon(inDemoA, x + 16, by + 62, (w - 172) / 2, 32, null);
            ui.drawTextInputWithIcon(inDemoB, x + 26 + (w - 172) / 2, by + 62, (w - 172) / 2, 32, null);
            ui.drawIconTextButton(x + w - 134, by + 62, 118, 32, RtsIcons.Icon.PLUS, "长方体入队", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 feet = nav.getPlayerFeet();
                    if (feet == null) { toast.accept("需先进入世界"); return; }
                    BlockPos3 a = parsePos(inDemoA.value, feet);
                    BlockPos3 b = parsePos(inDemoB.value, new BlockPos3(a.x + 3, a.y + 2, a.z + 3));
                    lastWorldSnapMs = 0L;
                    toast.accept(demo.addBox(a, b).message);
                }
            }, null);

            fSub.draw(fSub.trim("待拆方块总数：" + ds.queueSize + " · 当前目标：" + (ds.activeTargetPos != null ? ds.activeTargetPos : "无") + " · 安全逐格拆除（绝不误伤邻格 GT 机器）",
                    Math.max(120, w - 32)), x + 16, by + 112, pal.muted);
        } else {
            ui.drawCard(x, by, w, bh, false);
            BlockPos3 feet = nav.getPlayerFeet();
            fBold.draw("玩家坐标：" + (feet != null ? feet : "未进入世界") + "  ·  维度 DIM " + nav.getCurrentDimensionId(), x + 16, by + 16, pal.ink);
            ui.drawTextInputWithIcon(inWalkCoords, x + 16, by + 48, w - 170, 32, RtsIcons.Icon.WORLD);
            ui.drawIconTextButton(x + w - 144, by + 48, 128, 32, RtsIcons.Icon.PLAY, "Baritone 寻路", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 p = parsePos(inWalkCoords.value, null);
                    if (p == null) { toast.accept("请输入坐标格式 x,y,z"); return; }
                    toast.accept(nav.walkTo(p, 1).message);
                }
            }, null);

            int wy = by + 98;
            fReg.draw("格雷扳手连接朝向（对准目标线缆/管道方块生效）：", x + 16, wy, pal.muted);
            final ForgeDirection[] dirs = { ForgeDirection.NORTH, ForgeDirection.SOUTH, ForgeDirection.EAST, ForgeDirection.WEST, ForgeDirection.UP, ForgeDirection.DOWN };
            String[] dirLabels = { "北", "南", "东", "西", "上", "下" };
            int dirIdx = 0;
            for (int i = 0; i < dirs.length; i++) {
                if (wrenchSide == dirs[i]) dirIdx = i;
            }
            ui.drawSegmentControl("world_wrench_dir", x + 16, wy + 24, Math.min(480, w - 32), 34, dirLabels, null, dirIdx, mx, my, new IntConsumer() {
                @Override public void accept(int idx) { wrenchSide = dirs[idx]; }
            });
            ui.drawIconTextButton(x + 16, wy + 68, 194, 34, RtsIcons.Icon.TINKERS, "对准星方块执行扳手连接", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 looked = nav.getLookedBlockPos();
                    if (looked == null) { toast.accept("准星未指向方块"); return; }
                    toast.accept(nav.wrenchConnect(looked, Collections.singletonList(wrenchSide)).message);
                }
            }, null);
        }
    }

    static BlockPos3 parsePos(String raw, BlockPos3 fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String[] parts = raw.trim().replace('，', ',').split("[,\\s]+");
        if (parts.length < 3) return fallback;
        try {
            return new BlockPos3(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
