package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.DemolitionUiApi;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.WorldNavUiApi;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.lines.ProductionLine;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.projection.AreaBoxSelection;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.projection.RtsPlannerLinePanel;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.theme.RtsTheme;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.BlueprintPanel;
import com.rtsbuilding.rtsbuilding.client.screen.quickbuild.BuildShape;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import com.rtsbuilding.rtsbuilding.common.shape.model.ShapeFillMode;
import com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult;
import com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBed;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemDoor;
import net.minecraft.item.ItemReed;
import net.minecraft.item.ItemSign;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.util.ForgeDirection;
import org.lwjgl.input.Keyboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 1:1 Hi-DPI TRM-UI 3D Spatial Builder HUD replacing legacy pixelated TopBar / BottomDock inside {@link BuilderScreen}.
 *
 * <p>Implements the complete approved {@code Builder3DWorkspace} chrome in pure OpenGL / Angelica Vulkan
 * Hi-DPI CSS pixels ({@link UiScaleFrame}):
 * <ul>
 *   <li>Top-Center Return &amp; Mode Capsule ({@code ← 返回控制台 | 3D 建造空间 | Chip | NEI | ☾/☀})</li>
 *   <li>Left 48px Floating 8-Tool Vertical Rail + Undo &amp; Settings</li>
 *   <li>Top-Right Collapsible Trigger Pills + Animated Slide-Out Drawer (Browse / Planner / Projections / Demolition / Blueprints)</li>
 *   <li>Bottom-Center Contextual Parameter Capsule adapting to each of the 8 tools</li>
 *   <li>Bottom-Center 6-Slot Real ItemStack Hotbar + Facing / Projection / Auto-Build / AE2 / Camera / Emergency Stop</li>
 *   <li>Clean Keybind Whisper Line strictly above NEI's bottom search bar</li>
 * </ul></p>
 */
public final class Builder3DHud {

    public enum Tool {
        SINGLE(RtsIcons.Icon.CUBE_3D, "智能投影建造", "单方块虚影 / 多方块 StructureLib 全息"),
        BOX(RtsIcons.Icon.BLUEPRINTS, "框选区域铺设", "方块 / 直线 / 墙面 / 平面 / 圆柱"),
        BLUEPRINT(RtsIcons.Icon.LINES, "蓝图摆放与收集", "切换蓝图虚影或 3D 框选+滚轮调高收集蓝图"),
        CULLING(RtsIcons.Icon.ORESIM, "隐藏遮蔽 / 裁剪", "3D 框选+滚轮调高隐藏区域方块"),
        DEMOLISH(RtsIcons.Icon.STOP, "安全 1×1 / 框选拆除", "逐格精准拆除或 3D 框选批量拆除"),
        WRENCH(RtsIcons.Icon.TINKERS, "格雷扳手连接", "面向指定方块执行六向管道/线缆连接"),
        REGION(RtsIcons.Icon.STORAGE, "3D 区域与产线划区", "白名单 / 黑名单 / 被动保护 / 产线区域双向联动"),
        NAV(RtsIcons.Icon.WORLD, "寻路与右键交互", "Baritone 寻路至准星或交互方块");

        public final RtsIcons.Icon icon;
        public final String title;
        public final String desc;

        Tool(RtsIcons.Icon icon, String title, String desc) {
            this.icon = icon;
            this.title = title;
            this.desc = desc;
        }
    }

    /** Thread-safe pure-Java HUD toast mailbox (zero {@code net.minecraft.*} / LWJGL refs for headless tests). */
    public static final class GlobalToastBus {
        public static final class ToastEntry {
            public final String message;
            public final String tone;
            public final boolean alreadyOnIsland;

            public ToastEntry(String message, String tone, boolean alreadyOnIsland) {
                this.message = message != null ? message : "";
                this.tone = (tone != null && !tone.isEmpty()) ? tone : "info";
                this.alreadyOnIsland = alreadyOnIsland;
            }
        }

        private static final AtomicReference<ToastEntry> PENDING = new AtomicReference<>();

        private GlobalToastBus() {}

        public static void post(String msg) {
            postWithMeta(msg, "info", false);
        }

        public static void postWithMeta(String msg, String tone, boolean alreadyOnIsland) {
            if (msg == null) return;
            String trimmed = msg.trim();
            if (!trimmed.isEmpty()) {
                PENDING.set(new ToastEntry(trimmed, tone, alreadyOnIsland));
            }
        }

        public static ToastEntry pollEntry() {
            return PENDING.getAndSet(null);
        }

        public static String poll() {
            ToastEntry entry = pollEntry();
            return entry != null ? entry.message : null;
        }

        public static void clearForTest() {
            PENDING.set(null);
        }
    }

    /** Pure-Java headless-safe state predicates for 3D HUD hotbar, tools, and region color routing. */
    public static final class HudLogic {
        private HudLogic() {}

        public static boolean shouldClearControllerOnHotbarSlot(boolean slotHasStack) {
            return !slotHasStack;
        }

        public static boolean isPlacementPreviewAllowed(boolean isPlaceTool,
                                                        boolean hasHotbarStack,
                                                        boolean isBlueprintCapture,
                                                        boolean hasSelectedBlueprint,
                                                        boolean hasActiveRegionDraft) {
            return isPlaceTool && hasHotbarStack && !isBlueprintCapture && !hasSelectedBlueprint && !hasActiveRegionDraft;
        }

        public static String regionColorKindForDraft(String draftKindName, String fallbackRegionKind) {
            if (draftKindName != null) {
                switch (draftKindName) {
                    case "STORAGE_WHITELIST": return "whitelist";
                    case "STORAGE_BLACKLIST": return "blacklist";
                    case "PASSIVE_PROTECTION": return "passive";
                    case "PRODUCTION_LINE": return "line";
                    default: break;
                }
            }
            return normalizeRegionColorKind(fallbackRegionKind);
        }

        public static String normalizeRegionColorKind(String raw) {
            if ("blacklist".equals(raw) || "passive".equals(raw) || "line".equals(raw)) {
                return raw;
            }
            return "whitelist";
        }

        public static boolean isAreaBoxMode(String toolName,
                                            String demoMode,
                                            boolean bpCaptureBoxMode,
                                            String regionMode,
                                            String regionKind,
                                            boolean hasActiveRegionDraft) {
            if ("DEMOLISH".equals(toolName)) {
                return "BOX".equals(demoMode);
            }
            if ("BLUEPRINT".equals(toolName)) {
                return bpCaptureBoxMode;
            }
            if ("CULLING".equals(toolName)) {
                return true;
            }
            if ("REGION".equals(toolName)) {
                return hasActiveRegionDraft || "line".equals(regionKind) || "BOX".equals(regionMode);
            }
            return false;
        }

        public static boolean shouldDeselectBlueprintOnClick(String clickedFileName, String currentSelectedFileName) {
            return clickedFileName != null && !clickedFileName.isEmpty()
                    && clickedFileName.equals(currentSelectedFileName);
        }

        /** Requires Ctrl modifier for '[' / ']' theme cycling so plain '[' / ']' never hijacks BuilderScreen camera speed. */
        public static boolean shouldCycleThemeOnBracketKey(char typedChar, int keyCode, boolean ctrlDown) {
            if (!ctrlDown) return false;
            // LWJGL KEY_LBRACKET = 26, KEY_RBRACKET = 27
            return typedChar == '[' || typedChar == ']' || keyCode == 26 || keyCode == 27;
        }

        public static int themeCycleDirection(char typedChar, int keyCode) {
            return (typedChar == '[' || keyCode == 26) ? -1 : 1;
        }

        /** Formats concise status + failure reason for the 3D Builder projection queue drawer. */
        public static String formatProjectionStatusLine(String posText,
                                                        String facingLabel,
                                                        String statusName,
                                                        String statusDetail) {
            String safePos = posText != null ? posText : "";
            String safeFacing = (facingLabel != null && !facingLabel.isEmpty()) ? facingLabel : "自动";
            String detail = statusDetail != null ? statusDetail.trim() : "";
            String st = statusName != null ? statusName : "PENDING";
            if ("FAILED".equals(st)) {
                String reason = detail.isEmpty() ? "缺少支撑或原料" : detail;
                return "失败: " + reason + (safePos.isEmpty() ? "" : (" · " + safePos));
            }
            String badge;
            switch (st) {
                case "CRAFTING": badge = detail.isEmpty() ? "合成中" : ("合成: " + detail); break;
                case "FETCHING": badge = detail.isEmpty() ? "取料中" : ("取料: " + detail); break;
                case "PLACING":  badge = detail.isEmpty() ? "放置中" : ("放置: " + detail); break;
                case "DONE":     badge = "已完成"; break;
                default:         badge = detail.isEmpty() ? "待建" : detail; break;
            }
            return badge + " · " + safePos + " · " + safeFacing;
        }

        public static boolean shouldClearHotbarSlotOnRightClick(int button, boolean cursorHasHeldItem) {
            return button == 1 && !cursorHasHeldItem;
        }

        public static boolean shouldUnmarkDemolishOnRightClick(int button, String activeToolName, boolean areaBoxMode) {
            return button == 1 && "DEMOLISH".equals(activeToolName) && !areaBoxMode;
        }

        /** Pure-Java scroll-wheel guard verifying areaBox never steals wheel over modals, popovers/drawers, HUD chrome, or NEI. */
        public static boolean shouldAdjustAreaBoxWheel(boolean overlaysOpen,
                                                       boolean uiConsumedWheel,
                                                       boolean insideHudPanel,
                                                       boolean insideWorldArea,
                                                       boolean areaBoxModeActive,
                                                       boolean areaBoxReady) {
            return !overlaysOpen
                    && !uiConsumedWheel
                    && !insideHudPanel
                    && insideWorldArea
                    && areaBoxModeActive
                    && areaBoxReady;
        }
    }

    /** Pure-Java headless-testable Ctrl+Z routing policy across ProjectionManager and DemolitionManager. */
    public static final class UndoRoutingPolicy {
        public enum UndoDomain {
            NONE,
            PROJECTION,
            DEMOLITION
        }

        private UndoRoutingPolicy() {}

        public static boolean preferDemolitionFirst(String activeToolName,
                                                    String activeDrawerKey,
                                                    long projLastSeq,
                                                    long demoLastSeq) {
            if ("DEMOLISH".equals(activeToolName)) {
                return true;
            }
            if ("demo".equalsIgnoreCase(activeDrawerKey) || "DEMOLITION".equalsIgnoreCase(activeDrawerKey)) {
                return true;
            }
            return demoLastSeq > projLastSeq;
        }

        public static UndoDomain selectTarget(String activeToolName,
                                              String activeDrawerKey,
                                              int projUndoCount,
                                              long projLastSeq,
                                              int demoUndoCount,
                                              long demoLastSeq) {
            boolean hasProj = projUndoCount > 0;
            boolean hasDemo = demoUndoCount > 0;
            if (!hasProj && !hasDemo) {
                return UndoDomain.NONE;
            }
            if (preferDemolitionFirst(activeToolName, activeDrawerKey, projLastSeq, demoLastSeq)) {
                return hasDemo ? UndoDomain.DEMOLITION : UndoDomain.PROJECTION;
            }
            return hasProj ? UndoDomain.PROJECTION : UndoDomain.DEMOLITION;
        }

        public static UndoDomain executeWithFallback(boolean preferDemolitionFirst,
                                                     java.util.function.BooleanSupplier undoProjection,
                                                     java.util.function.BooleanSupplier undoDemolition) {
            if (preferDemolitionFirst) {
                if (undoDemolition != null && undoDemolition.getAsBoolean()) {
                    return UndoDomain.DEMOLITION;
                }
                if (undoProjection != null && undoProjection.getAsBoolean()) {
                    return UndoDomain.PROJECTION;
                }
                return UndoDomain.NONE;
            }
            if (undoProjection != null && undoProjection.getAsBoolean()) {
                return UndoDomain.PROJECTION;
            }
            if (undoDemolition != null && undoDemolition.getAsBoolean()) {
                return UndoDomain.DEMOLITION;
            }
            return UndoDomain.NONE;
        }
    }

    /** Pure-Java headless-testable 2-click armed confirmation policy for Clear-All when queue > 10 without Shift. */
    public static final class ClearAllConfirmPolicy {
        public static final int GUARD_THRESHOLD = 10;
        public static final long CONFIRM_WINDOW_MS = 3000L;
        public static final String CONFIRM_PROMPT = "再点一次确认清空 (或按住Shift点击)";

        private long armedUntilMs = 0L;

        public boolean onClick(int queueCount, boolean shiftKeyDown, long nowMs) {
            if (queueCount <= 0) {
                armedUntilMs = 0L;
                return true;
            }
            if (shiftKeyDown || queueCount <= GUARD_THRESHOLD) {
                armedUntilMs = 0L;
                return true;
            }
            if (isArmed(nowMs)) {
                armedUntilMs = 0L;
                return true;
            }
            armedUntilMs = nowMs + CONFIRM_WINDOW_MS;
            return false;
        }

        public boolean isArmed(long nowMs) {
            return armedUntilMs > 0L && nowMs <= armedUntilMs;
        }

        public void disarm() {
            armedUntilMs = 0L;
        }
    }

    private static volatile boolean pendingBlueprintCapture = false;

    /** Thread-safe global toast bridge so 3D Builder / Projection / Demolition / NEI never spam vanilla chat! */
    public static void postGlobalToast(String msg) {
        GlobalToastBus.post(msg);
    }

    /** Consumes the latest pending global HUD toast, or returns {@code null} if none is queued. */
    public static String pollGlobalToast() {
        return GlobalToastBus.poll();
    }

    public static void setPendingBlueprintCapture(boolean pending) {
        pendingBlueprintCapture = pending;
    }

    private static boolean consumePendingBlueprintCapture() {
        boolean v = pendingBlueprintCapture;
        pendingBlueprintCapture = false;
        return v;
    }

    private static final class HotbarSlot {
        String itemId = "";
        String displayName = "";
        ItemStack stack;
        boolean multiblock;
        com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint cachedMbBp;
        boolean mbExtracted;
        int mbExtractedWorldId;
    }

    private static final long STATUS_SNAPSHOT_TTL_MS = 150L;
    private static final long DRAWER_LIST_TTL_MS = 200L;

    private final LiquidWidgets ui = new LiquidWidgets();
    private final LiquidOverlays overlays = new LiquidOverlays();
    private final AreaBoxSelection areaBox = new AreaBoxSelection();
    private final List<int[]> panelBounds = new ArrayList<>(12);
    private final HotbarSlot[] hotbar = new HotbarSlot[6];
    private final ClearAllConfirmPolicy projClearGuard = new ClearAllConfirmPolicy();
    private final ClearAllConfirmPolicy demoClearGuard = new ClearAllConfirmPolicy();

    private BuilderScreen screen;
    private ClientRtsController controller;
    private boolean initialized = false;

    private Tool activeTool = Tool.SINGLE;
    private String activeDrawer = null; // null | browse | planner | proj | demo | blueprint
    private String renderedDrawer = null;
    private float drawerAnim = 0.0f;

    private int hotbarIdx = 0;
    private String lastSyncedSelectionId = "";
    private String demoMode = "SINGLE"; // SINGLE | BOX | CONNECTED | INSTANT
    private boolean bpCaptureBoxMode = false;
    private boolean cullSingleRevealMode = false;
    private boolean cullListOpen = false;
    private ForgeDirection wrenchSide = ForgeDirection.NORTH;
    private String regionMode = "BOX"; // BOX | SINGLE
    private String regionKind = "whitelist"; // whitelist | blacklist | passive | line
    private ProductionLine.Mode regionLineMode = ProductionLine.Mode.PASSIVE;
    private String navAction = "walk"; // walk | use
    private int selectedPlannerIdx = 0;
    private String selectedBpFile = "";
    private boolean multiblockExpandEnabled = true;
    private BlockPos3 pinnedMultiblockAnchor;
    private com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint pinnedMultiblockBp;
    private int multiblockRotSteps = 0;

    private LiquidWidgets.TextInput inBrowseSearch;
    private LiquidWidgets.TextInput inBpSearch;

    private String toastText = "";
    private long toastUntilMs = 0L;
    private float toastAnim = 0.0f;

    // Cross-reopen static catalogs + lazy throttled live catalogs (zero frame-0 sync disk/reflection stalls!)
    private static List<BlueprintPanel.BlueprintSummary> sCachedBlueprints = Collections.emptyList();
    private static List<String> sCachedPlannerNames = Collections.emptyList();
    private static GtnhPlannerCompat.PlannerLineSnapshot sCachedPlannerSnap;

    private long lastInitNanos = 0L;
    private long lastCatalogMs = 0L;
    private long lastPlannerCatalogMs = 0L;
    private List<BlueprintPanel.BlueprintSummary> cachedBlueprints = sCachedBlueprints;
    private List<BlueprintPanel.BlueprintSummary> cachedBpFilterSrc;
    private String cachedBpFilterQuery = "";
    private List<BlueprintPanel.BlueprintSummary> cachedFilteredBlueprints = Collections.emptyList();
    private List<String> cachedPlannerNames = sCachedPlannerNames;
    private GtnhPlannerCompat.PlannerLineSnapshot cachedPlannerSnap = sCachedPlannerSnap;
    private List<CraftingUiApi.ItemSearchResult> cachedBrowseItems = Collections.emptyList();
    private String lastBrowseQuery = "\u0000";
    private long lastBrowseMs = 0L;

    // 60fps throttled status & drawer snapshots + cached multiblock & facing menu options
    private ProjectionUiApi.ProjectionStatusSnapshot cachedProjStatus;
    private DemolitionUiApi.DemolitionStatusSnapshot cachedDemoStatus;
    private long lastStatusSnapshotMs = 0L;
    private List<ProjectionUiApi.ProjectionEntrySnapshot> cachedProjEntries = Collections.emptyList();
    private long lastProjEntriesMs = 0L;
    private List<DemolitionUiApi.DemolitionEntrySnapshot> cachedDemoEntries = Collections.emptyList();
    private long lastDemoEntriesMs = 0L;
    private ForgeDirection cachedFacingMenuDir;
    private List<LiquidWidgets.MenuOption> cachedFacingMenuOpts;
    private ItemStack cachedExtProto;
    private int cachedExtWorldId;
    private com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint cachedExtMbBp;
    private boolean cachedExtExtracted;

    public Builder3DHud() {
        for (int i = 0; i < hotbar.length; i++) {
            hotbar[i] = new HotbarSlot();
        }
    }

    public void init(BuilderScreen screen, ClientRtsController controller) {
        long initT0 = System.nanoTime();
        this.screen = screen;
        this.controller = controller;
        UiPrewarmer.startBackgroundPrewarm();
        if (!initialized) {
            initialized = true;
            inBrowseSearch = ui.registerInput("b3d_browse", "", "搜索方块、机器、管道…", 36);
            inBpSearch = ui.registerInput("b3d_bp_search", "", "按名称过滤蓝图…", 36);
            seedHotbarFromPlayer();
        }
        // Immediately read already-warmed non-blocking blueprint & planner name caches (<0.1ms) so top-right pills never flash 0
        long now = System.currentTimeMillis();
        List<BlueprintPanel.BlueprintSummary> bps = BlueprintPanel.listBlueprintSummaries();
        if (bps != null) {
            cachedBlueprints = bps;
            sCachedBlueprints = bps;
        }
        if (GtnhPlannerCompat.isLoaded()) {
            List<String> names = GtnhPlannerCompat.listPlanNames();
            if (names != null) {
                cachedPlannerNames = names;
                sCachedPlannerNames = names;
            }
        }
        selectedBpFile = getSelectedBlueprintFileSafe();
        lastCatalogMs = now;
        lastPlannerCatalogMs = now;
        syncHotbarWithSelectedItem();
        lastInitNanos = System.nanoTime() - initT0;
    }

    /** Releases any active text input / OS IME session when {@link BuilderScreen} closes. */
    public void onClosed() {
        ui.releaseImeFocus();
    }

    public void applyInitialMode(com.gtnhrts.gui.UnifiedCommandDock.DockTab tab) {
        long now = System.currentTimeMillis();
        if (RegionDrawDraft.getActive() != null) {
            selectTool(Tool.REGION);
            return;
        }
        if (consumePendingBlueprintCapture() || BlueprintPanel.isCaptureModeActive()) {
            startBlueprintBoxCapture();
            return;
        }
        if (tab == com.gtnhrts.gui.UnifiedCommandDock.DockTab.BLUEPRINTS) {
            activeTool = Tool.BLUEPRINT;
            activeDrawer = "blueprint";
            lastCatalogMs = now - 1800L;
        } else if (tab == com.gtnhrts.gui.UnifiedCommandDock.DockTab.PLANNER) {
            activeTool = Tool.SINGLE;
            activeDrawer = "planner";
            lastPlannerCatalogMs = now - 800L;
        } else {
            activeTool = Tool.SINGLE;
            activeDrawer = null;
        }
    }

    public void openDrawer(String drawerKey) {
        this.activeDrawer = drawerKey;
        this.lastCatalogMs = 0L;
        this.lastPlannerCatalogMs = 0L;
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack) {
        openQuantityPicker(key, stack, null);
    }

    public void openQuantityPicker(ItemKey key, ItemStack stack, String pinnedMachineId) {
        overlays.openQuantityPicker(ui, key, stack, pinnedMachineId, new Runnable() {
            @Override
            public void run() {
                if (screen != null) {
                    screen.onQueueMutatedFromNei();
                }
            }
        });
    }

    /** True ONLY when active tool is SINGLE/BOX, current hotbar slot is non-empty, and no blueprint/region draft owns the preview. */
    public boolean isPlacementPreviewAllowed() {
        boolean placeTool = (activeTool == Tool.SINGLE || activeTool == Tool.BOX);
        boolean hasSlot = hotbarIdx >= 0 && hotbarIdx < hotbar.length
                && hotbar[hotbarIdx] != null && hotbar[hotbarIdx].stack != null;
        boolean bpCap = bpCaptureBoxMode || BlueprintPanel.isCaptureModeActive();
        String panelBp = getSelectedBlueprintFileSafe();
        boolean hasBp = !selectedBpFile.isEmpty() || !panelBp.isEmpty();
        boolean hasDraft = RegionDrawDraft.getActive() != null;
        return HudLogic.isPlacementPreviewAllowed(placeTool, hasSlot, bpCap, hasBp, hasDraft);
    }

    /** Returns color kind for 3D region highlight: {@code "whitelist"}, {@code "blacklist"}, {@code "passive"}, or {@code "line"}. */
    public String getRegionPreviewColorKind() {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        if (draft != null && draft.kind != null) {
            return HudLogic.regionColorKindForDraft(draft.kind.name(), regionKind);
        }
        return HudLogic.normalizeRegionColorKind(regionKind);
    }

    /** Exposes the shared 3D box selection state machine when one of the 4 area-box modes is active (or null otherwise). */
    public AreaBoxSelection getActiveAreaSelection() {
        return isAreaBoxModeActive() ? areaBox : null;
    }

    public boolean isDemolishBoxMode() {
        return activeTool == Tool.DEMOLISH && "BOX".equals(demoMode);
    }

    public boolean isBlueprintCaptureBoxMode() {
        return activeTool == Tool.BLUEPRINT && bpCaptureBoxMode;
    }

    public boolean isRegionBoxMode() {
        return activeTool == Tool.REGION
                && (RegionDrawDraft.getActive() != null || "line".equals(regionKind) || "BOX".equals(regionMode));
    }

    public boolean isAreaBoxModeActive() {
        return HudLogic.isAreaBoxMode(
                activeTool != null ? activeTool.name() : "",
                demoMode,
                bpCaptureBoxMode,
                regionMode,
                regionKind,
                RegionDrawDraft.getActive() != null);
    }

    /**
     * Legacy wheel handler kept for compatibility; preserves multi-notch and Alt (±4) step scaling.
     */
    public boolean handleMouseWheel(int wheelDelta) {
        if (wheelDelta == 0) return false;
        if (overlays.isOpen()) {
            overlays.scroll(wheelDelta);
            return true;
        }
        if (isAreaBoxModeActive() && areaBox.isReady()) {
            boolean adjustBottom = false;
            boolean altDown = false;
            try {
                adjustBottom = GuiScreen.isShiftKeyDown();
                altDown = Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
            } catch (Throwable ignored) {}
            int step = AreaBoxSelection.computeWheelStep(wheelDelta / 120.0D, altDown);
            if (step != 0) {
                areaBox.adjustHeight(step, adjustBottom);
                showToast((adjustBottom ? ("底面 Y=" + areaBox.getMinY()) : ("顶面 Y=" + areaBox.getMaxY()))
                        + " · 尺寸 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                        + " (" + areaBox.getVolume() + "格)");
            }
            return true;
        }
        return false;
    }

    public void invalidateHudDataCaches() {
        this.lastStatusSnapshotMs = 0L;
        this.lastProjEntriesMs = 0L;
        this.lastDemoEntriesMs = 0L;
    }

    private ProjectionUiApi.ProjectionStatusSnapshot getProjStatusThrottled(ProjectionUiApi projApi, long nowMs) {
        if (cachedProjStatus == null || (nowMs - lastStatusSnapshotMs) >= STATUS_SNAPSHOT_TTL_MS) {
            cachedProjStatus = projApi.getStatus();
            cachedDemoStatus = RtsUiApi.demolition().getStatus();
            lastStatusSnapshotMs = nowMs;
        }
        return cachedProjStatus;
    }

    private DemolitionUiApi.DemolitionStatusSnapshot getDemoStatusThrottled(DemolitionUiApi demoApi, long nowMs) {
        if (cachedDemoStatus == null || (nowMs - lastStatusSnapshotMs) >= STATUS_SNAPSHOT_TTL_MS) {
            cachedProjStatus = RtsUiApi.projection().getStatus();
            cachedDemoStatus = demoApi.getStatus();
            lastStatusSnapshotMs = nowMs;
        }
        return cachedDemoStatus;
    }

    private List<ProjectionUiApi.ProjectionEntrySnapshot> getProjEntriesThrottled(ProjectionUiApi projApi, long nowMs) {
        if (lastProjEntriesMs == 0L || (nowMs - lastProjEntriesMs) >= DRAWER_LIST_TTL_MS) {
            cachedProjEntries = projApi.getAllProjections();
            lastProjEntriesMs = nowMs;
        }
        return cachedProjEntries;
    }

    private List<DemolitionUiApi.DemolitionEntrySnapshot> getDemoEntriesThrottled(DemolitionUiApi demoApi, long nowMs) {
        if (lastDemoEntriesMs == 0L || (nowMs - lastDemoEntriesMs) >= DRAWER_LIST_TTL_MS) {
            cachedDemoEntries = demoApi.getAllTargets();
            lastDemoEntriesMs = nowMs;
        }
        return cachedDemoEntries;
    }

    public com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint getActiveSlotMultiblockBlueprint(
            net.minecraft.world.World world) {
        if (world == null || hotbarIdx < 0 || hotbarIdx >= hotbar.length) return null;
        HotbarSlot cur = hotbar[hotbarIdx];
        if (cur.stack == null) return null;
        int wid = System.identityHashCode(world);
        if (!cur.mbExtracted || cur.mbExtractedWorldId != wid) {
            cur.mbExtracted = true;
            cur.mbExtractedWorldId = wid;
            cur.cachedMbBp = com.gtnhrts.projection.MultiblockStructureExtractor.extract(cur.stack, world);
        }
        return cur.cachedMbBp;
    }

    /** Cached multiblock structure lookup for both HUD and ProjectionRenderer (zero per-frame extraction!). */
    public com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint getMultiblockBlueprintFor(
            ItemStack proto, net.minecraft.world.World world) {
        if (proto == null || proto.getItem() == null || world == null) return null;
        if (hotbarIdx >= 0 && hotbarIdx < hotbar.length) {
            HotbarSlot cur = hotbar[hotbarIdx];
            if (cur.stack != null && cur.stack.isItemEqual(proto)) {
                return getActiveSlotMultiblockBlueprint(world);
            }
        }
        int wid = System.identityHashCode(world);
        if (!cachedExtExtracted || cachedExtWorldId != wid
                || cachedExtProto == null || !cachedExtProto.isItemEqual(proto)) {
            cachedExtProto = proto.copy();
            cachedExtWorldId = wid;
            cachedExtExtracted = true;
            cachedExtMbBp = com.gtnhrts.projection.MultiblockStructureExtractor.extract(proto, world);
        }
        return cachedExtMbBp;
    }

    private void performUnifiedUndo() {
        final ProjectionUiApi projApi = RtsUiApi.projection();
        final DemolitionUiApi demoApi = RtsUiApi.demolition();
        String toolName = activeTool != null ? activeTool.name() : "";
        boolean demoFirst = UndoRoutingPolicy.preferDemolitionFirst(
                toolName, activeDrawer, projApi.getLastUndoableSeq(), demoApi.getLastUndoableSeq());
        UndoRoutingPolicy.UndoDomain undone = UndoRoutingPolicy.executeWithFallback(
                demoFirst,
                new java.util.function.BooleanSupplier() {
                    @Override public boolean getAsBoolean() { return projApi.undoLastAction(); }
                },
                new java.util.function.BooleanSupplier() {
                    @Override public boolean getAsBoolean() { return demoApi.undoLastAction(); }
                });
        invalidateHudDataCaches();
        projClearGuard.disarm();
        demoClearGuard.disarm();
        if (undone == UndoRoutingPolicy.UndoDomain.NONE) {
            showToast("暂无可撤销的投影或拆除记录");
        } else {
            String detailed = pollGlobalToast();
            if (detailed != null && !detailed.isEmpty()) {
                showToast(detailed);
            } else {
                showToast(undone == UndoRoutingPolicy.UndoDomain.DEMOLITION
                        ? "已撤销上一步拆除操作"
                        : "已撤销上一步幽灵投影");
            }
        }
    }

    private static String getSelectedBlueprintFileSafe() {
        try {
            String f = BlueprintPanel.getSelectedBlueprintFileName();
            return f != null ? f : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void clearBlueprintSelectionQuiet() {
        selectedBpFile = "";
        try {
            if (!getSelectedBlueprintFileSafe().isEmpty() || BlueprintPanel.hasSelectedBlueprint()) {
                BlueprintPanel.clearSelectedBlueprint();
            }
        } catch (Throwable ignored) {}
    }

    private void startBlueprintBoxCapture() {
        clearBlueprintSelectionQuiet();
        if (BlueprintPanel.isCaptureModeActive()) {
            BlueprintPanel.cancelCaptureFromClick();
        }
        if (RegionDrawDraft.getActive() != null) {
            RegionDrawDraft.clear();
        }
        activeTool = Tool.BLUEPRINT;
        bpCaptureBoxMode = true;
        activeDrawer = null;
        areaBox.reset();
        showToast("已进入蓝图框选采集：左键点世界角点 1/2 · 右键取消 · 滚轮调高 (Shift 调底) · Enter 保存");
    }

    public boolean hasFocusedInput() {
        return ui.getFocusedInputId() != null || overlays.isOpen();
    }

    public boolean isOverlayBlocking() {
        return overlays.isOpen() || ui.isPopupOpen();
    }

    public boolean isMultiblockExpandEnabled() {
        return multiblockExpandEnabled && activeTool == Tool.SINGLE;
    }

    public boolean hasPinnedMultiblock() {
        return pinnedMultiblockAnchor != null && pinnedMultiblockBp != null;
    }

    public BlockPos3 getPinnedMultiblockAnchor() {
        return pinnedMultiblockAnchor;
    }

    public com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint getPinnedMultiblockBlueprint() {
        return pinnedMultiblockBp;
    }

    public int getMultiblockRotSteps() {
        return multiblockRotSteps;
    }

    public void pinMultiblockAt(BlockPos3 anchor,
                                com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint bp) {
        if (anchor == null || bp == null) return;
        this.pinnedMultiblockAnchor = anchor;
        this.pinnedMultiblockBp = bp;
        showToast("已钉选多方块「" + bp.displayName + "」(" + bp.sizeX + "×" + bp.sizeY + "×" + bp.sizeZ
                + ", " + bp.blocks.size() + "块)：按 Enter 或再次右键确认投放 · R 旋转 · Esc 取消");
    }

    public void cancelPinnedMultiblock() {
        this.pinnedMultiblockAnchor = null;
        this.pinnedMultiblockBp = null;
    }

    public void rotateMultiblock(int step) {
        this.multiblockRotSteps = ((this.multiblockRotSteps + step) % 4 + 4) % 4;
        showToast("多方块方向已旋转至 " + (this.multiblockRotSteps * 90) + "°");
    }

    public boolean confirmPinnedMultiblock(Minecraft mc) {
        if (pinnedMultiblockAnchor == null || pinnedMultiblockBp == null || mc == null || mc.theWorld == null) {
            return false;
        }
        com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint bp = pinnedMultiblockBp;
        BlockPos3 base = pinnedMultiblockAnchor;
        int liftY = bp.recommendedLiftY();
        int rot = multiblockRotSteps;
        int facingOrd = com.gtnhrts.projection.MultiblockStructureExtractor.PureMath.rotateFacing(
                ForgeDirection.NORTH.ordinal(), rot);
        ForgeDirection ctrlFacing = (facingOrd >= 0 && facingOrd < ForgeDirection.VALID_DIRECTIONS.length)
                ? ForgeDirection.VALID_DIRECTIONS[facingOrd] : ForgeDirection.NORTH;
        String groupLabel = "多方块:" + bp.displayName + "@" + base.x + "," + (base.y + liftY) + "," + base.z;
        int dimId = ProjectionManager.dimensionOf(mc.theWorld);

        List<com.gtnhrts.projection.MultiblockStructureExtractor.BlockSpec> sorted = new ArrayList<>(bp.blocks);
        sorted.sort((a, b) -> {
            int cmp = Integer.compare(a.dy, b.dy);
            if (cmp != 0) return cmp;
            return Boolean.compare(a.isController, b.isController);
        });
        List<com.gtnhrts.projection.GhostProjection> batch = new ArrayList<>(sorted.size());
        for (com.gtnhrts.projection.MultiblockStructureExtractor.BlockSpec spec : sorted) {
            int[] off = com.gtnhrts.projection.MultiblockStructureExtractor.PureMath.rotateOffset(
                    spec.dx, spec.dy, spec.dz, rot);
            BlockPos3 wp = new BlockPos3(base.x + off[0], base.y + liftY + off[1], base.z + off[2]);
            ItemKey ik = ItemKey.of(spec.registryId, spec.meta, spec.displayName);
            ItemStack proto = com.gtnhrts.recipe.ItemKeyAdapter.toStack(ik, 1);
            if (proto == null) continue;
            ItemKey resolvedKey = com.gtnhrts.recipe.ItemKeyAdapter.fromStack(proto);
            if (resolvedKey == null) resolvedKey = ik;
            batch.add(new com.gtnhrts.projection.GhostProjection(
                    wp, resolvedKey, proto, spec.isController ? ctrlFacing : ForgeDirection.UNKNOWN, groupLabel, dimId));
        }
        int added = com.gtnhrts.projection.ProjectionManager.get()
                .addProjectionsBatch(mc.theWorld, batch, groupLabel);
        cancelPinnedMultiblock();
        invalidateHudDataCaches();
        if (added > 0) {
            showToast("已打包投放整机任务「" + bp.displayName + "」(" + added + " 个方块，自动合成+建造)");
            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice("整机建造任务",
                    bp.displayName + " (" + added + "块)", "ok");
            return true;
        }
        showToast("目标位置已与多方块结构一致，无需新增投影");
        return false;
    }

    public void showToast(String msg) {
        if (msg == null || msg.isEmpty()) return;
        this.toastText = msg;
        this.toastUntilMs = System.currentTimeMillis() + 2600L;
    }

    private void seedHotbarFromPlayer() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;
        int filled = 0;
        for (int s = 0; s < 9 && filled < hotbar.length; s++) {
            ItemStack st = mc.thePlayer.inventory.getStackInSlot(s);
            if (st != null && st.getItem() instanceof ItemBlock) {
                setSlotStack(filled, st);
                filled++;
            }
        }
        // Immediately sync slot 0 to ClientRtsController so the very first right-click in 3D places the highlighted block;
        // if hotbar[0] is empty and controller had no selection, ensure controller stays cleanly empty.
        if (controller != null) {
            if (!controller.hasSelectedItem() && hotbar[0].stack != null && !hotbar[0].itemId.isEmpty()) {
                controller.selectItemForPlacement(hotbar[0].itemId, hotbar[0].displayName, hotbar[0].stack.copy());
                lastSyncedSelectionId = hotbar[0].itemId + "@" + hotbar[0].stack.getItemDamage();
            } else if (!controller.hasSelectedItem() && hotbar[0].stack == null) {
                controller.clearSelectedItem();
                lastSyncedSelectionId = "";
            }
        }
    }

    private void setSlotStack(int idx, ItemStack stack) {
        if (idx < 0 || idx >= hotbar.length) return;
        HotbarSlot slot = hotbar[idx];
        slot.cachedMbBp = null;
        slot.mbExtracted = false;
        slot.mbExtractedWorldId = 0;
        if (stack == null || stack.getItem() == null) {
            slot.itemId = "";
            slot.displayName = "";
            slot.stack = null;
            slot.multiblock = false;
            if (idx == hotbarIdx) {
                cancelPinnedMultiblock();
                if (controller != null) {
                    controller.clearSelectedItem();
                }
                lastSyncedSelectionId = "";
            }
            return;
        }
        ResourceLocation rl = RtsRegistries.ITEMS.getKey(stack.getItem());
        String id = rl != null ? rl.toString() : "";
        ItemStack copy = stack.copy();
        copy.stackSize = 1;
        slot.itemId = id;
        slot.displayName = copy.getDisplayName();
        slot.stack = copy;
        slot.multiblock = isLikelyMultiblock(slot.displayName);
    }

    private void syncHotbarWithSelectedItem() {
        if (controller == null || !controller.hasSelectedItem()) {
            lastSyncedSelectionId = "";
            return;
        }
        ItemStack sel = controller.getSelectedItemPreview();
        if (sel == null || sel.getItem() == null) return;
        ResourceLocation rl = RtsRegistries.ITEMS.getKey(sel.getItem());
        String id = (rl != null ? rl.toString() : "") + "@" + sel.getItemDamage();
        if (id.equals(lastSyncedSelectionId)) return;
        lastSyncedSelectionId = id;
        for (int i = 0; i < hotbar.length; i++) {
            if (hotbar[i].stack != null && hotbar[i].stack.isItemEqual(sel)) {
                hotbarIdx = i;
                return;
            }
        }
        setSlotStack(hotbarIdx, sel);
    }

    private void applyHotbarSlot(int idx) {
        if (idx < 0 || idx >= hotbar.length) return;
        hotbarIdx = idx;
        HotbarSlot slot = hotbar[idx];
        if (slot.stack != null && !slot.itemId.isEmpty() && controller != null) {
            controller.selectItemForPlacement(slot.itemId, slot.displayName, slot.stack.copy());
            lastSyncedSelectionId = slot.itemId + "@" + slot.stack.getItemDamage();
            showToast("热键 [" + (idx + 1) + "] " + slot.displayName + (slot.multiblock ? " · 自动全息" : " · 幽灵投影"));
        } else {
            if (HudLogic.shouldClearControllerOnHotbarSlot(slot.stack != null) && controller != null) {
                controller.clearSelectedItem();
            }
            lastSyncedSelectionId = "";
            showToast("热键 [" + (idx + 1) + "] 为空（已清空选中方块），可点右侧 NEI 或「选材与存储」装入");
        }
    }

    private static boolean isLikelyMultiblock(String name) {
        if (name == null) return false;
        String lo = name.toLowerCase(Locale.ROOT);
        return lo.contains("高炉") || lo.contains("反应釜") || lo.contains("蒸馏塔")
                || lo.contains("冷冻机") || lo.contains("裂化") || lo.contains("超净间")
                || lo.contains("多方块") || lo.contains("控制器") || lo.contains("controller")
                || lo.contains("blast furnace") || lo.contains("distillation") || lo.contains("freezer")
                || lo.contains("ebf") || lo.contains("lcr");
    }

    private void refreshCatalogsIfNeeded(boolean force) {
        long now = System.currentTimeMillis();
        boolean needBp = force || "blueprint".equals(activeDrawer);
        long bpTtl = cachedBlueprints.isEmpty() ? 350L : 2000L;
        if (force || (needBp && (now - lastCatalogMs) >= bpTtl)) {
            lastCatalogMs = now;
            List<BlueprintPanel.BlueprintSummary> bps = BlueprintPanel.listBlueprintSummaries();
            cachedBlueprints = bps != null ? bps : Collections.<BlueprintPanel.BlueprintSummary>emptyList();
            sCachedBlueprints = cachedBlueprints;
        }
        boolean plannerDrawer = "planner".equals(activeDrawer);
        long plannerTtl = plannerDrawer ? 1000L : 3000L;
        if (force || (now - lastPlannerCatalogMs) >= plannerTtl) {
            lastPlannerCatalogMs = now;
            if (GtnhPlannerCompat.isLoaded()) {
                List<String> names = GtnhPlannerCompat.listPlanNames();
                cachedPlannerNames = names != null ? names : Collections.<String>emptyList();
                if (plannerDrawer && !cachedPlannerNames.isEmpty()) {
                    if (selectedPlannerIdx < 0 || selectedPlannerIdx >= cachedPlannerNames.size()) {
                        selectedPlannerIdx = 0;
                    }
                    cachedPlannerSnap = GtnhPlannerCompat.readProductionLine(selectedPlannerIdx);
                } else if (cachedPlannerNames.isEmpty()) {
                    cachedPlannerSnap = null;
                }
            } else {
                cachedPlannerNames = Collections.emptyList();
                cachedPlannerSnap = null;
            }
            sCachedPlannerNames = cachedPlannerNames;
            sCachedPlannerSnap = cachedPlannerSnap;
        }
        String q = inBrowseSearch != null ? inBrowseSearch.value.trim() : "";
        long browseTtl = cachedBrowseItems.isEmpty() ? 350L : 2000L;
        if ("browse".equals(activeDrawer) && (force || !q.equals(lastBrowseQuery) || (now - lastBrowseMs) >= browseTtl)) {
            lastBrowseQuery = q;
            lastBrowseMs = now;
            if (q.isEmpty()) {
                Map<ItemKey, Integer> stockMap = RtsUiApi.crafting().getAvailableStockMap();
                List<CraftingUiApi.ItemSearchResult> placeable = new ArrayList<>();
                for (Map.Entry<ItemKey, Integer> e : stockMap.entrySet()) {
                    ItemKey k = e.getKey();
                    Integer cnt = e.getValue();
                    if (k == null || cnt == null || cnt <= 0) continue;
                    if (isBlockedNonPlaceableId(k.registryId)) continue;
                    ItemStack st = ItemKeyAdapter.toStack(k, 1);
                    if (!isPlaceableBuilderItem(k, st)) continue;
                    placeable.add(new CraftingUiApi.ItemSearchResult(k, false, cnt, cnt, st));
                }
                placeable.sort((a, b) -> {
                    int cmp = Integer.compare(b.stock, a.stock);
                    if (cmp != 0) return cmp;
                    return a.displayName.compareToIgnoreCase(b.displayName);
                });
                cachedBrowseItems = placeable.size() > 64 ? new ArrayList<>(placeable.subList(0, 64)) : placeable;
            } else {
                List<CraftingUiApi.ItemSearchResult> raw = RtsUiApi.crafting().searchItems(q, 100);
                List<CraftingUiApi.ItemSearchResult> filtered = new ArrayList<>(Math.min(64, raw.size()));
                for (CraftingUiApi.ItemSearchResult it : raw) {
                    if (it == null || it.key == null) continue;
                    if (isBlockedNonPlaceableId(it.key.registryId)) continue;
                    ItemStack st = it.iconStack != null ? it.iconStack : ItemKeyAdapter.toStack(it.key, 1);
                    if (!isPlaceableBuilderItem(it.key, st)) continue;
                    filtered.add(it.iconStack != null ? it : new CraftingUiApi.ItemSearchResult(it.key, it.craftable, it.stock, it.score, st));
                    if (filtered.size() >= 64) break;
                }
                cachedBrowseItems = filtered;
            }
        }
    }

    /** Pure-Java headless-safe Tool.BOX awaiting-confirm capsule layout (zero {@code net.minecraft.*} references). */
    public static final class BoxConfirmLayout {
        private BoxConfirmLayout() {}

        /** Returns {@code [capsuleW, hollowW, confirmW, cancelW]} guaranteeing zero ellipsis truncation on confirm button. */
        public static int[] computeWidths(int maxW) {
            int w = Math.min(Math.max(320, maxW), 516);
            boolean compact = w < 460;
            int cancelW = compact ? 58 : 74;
            int confirmW = compact ? 104 : 154;
            int hollowW = compact ? 50 : 60;
            return new int[] { w, hollowW, confirmW, cancelW };
        }

        public static String confirmLabel(int capsuleW) {
            return capsuleW < 460 ? "确认放置" : "确认放置 (Enter)";
        }
    }

    /** Pure-Java headless-safe 3D material filter helpers (zero {@code net.minecraft.*} references). */
    public static final class MaterialFilter {
        private MaterialFilter() {}

        /** Fast registry-ID filter rejecting AE2FC fluid drops, fluid packets, encoded patterns, GT dusts/ingots/circuits/tools. */
        public static boolean isBlockedNonPlaceableId(String registryId) {
            if (registryId == null || registryId.isEmpty()) return true;
            String lo = registryId.toLowerCase(Locale.ROOT);
            if (lo.equals("ae2fc:fluid_drop") || lo.equals("ae2fc:fluid_packet")
                    || lo.equals("ae2fc:fluid_encoded_pattern") || lo.equals("ae2fc:fluid_part")
                    || lo.contains("fluid_drop") || lo.contains("fluid_packet")
                    || lo.contains("fluid_display") || lo.contains("fluid_cell")) {
                return true;
            }
            if (lo.equals("gregtech:gt.integrated_circuit")
                    || lo.startsWith("gregtech:gt.metaitem.")
                    || lo.startsWith("gregtech:gt.metatool.")
                    || lo.startsWith("bartworks:gt.bwmetagenerated")
                    || lo.equals("appliedenergistics2:item.itemencodedpattern")) {
                return true;
            }
            return false;
        }

        /** Headless key-only fallback predicate for known block/machine/multipart registry IDs. */
        public static boolean isPlaceableKeyOnly(ItemKey key) {
            if (key == null || isBlockedNonPlaceableId(key.registryId)) return false;
            String loId = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
            return loId.startsWith("gregtech:gt.block")
                    || loId.equals("appliedenergistics2:item.itemmultipart")
                    || loId.contains("tile.")
                    || loId.contains("drawer")
                    || loId.contains("chest")
                    || loId.contains("barrel")
                    || loId.contains("casing")
                    || loId.equals("minecraft:stone")
                    || loId.equals("minecraft:cobblestone")
                    || loId.equals("minecraft:sand")
                    || loId.equals("minecraft:glass");
        }
    }

    /** Fast registry-ID filter rejecting AE2FC fluid drops, fluid packets, encoded patterns, GT dusts/ingots/circuits/tools. */
    public static boolean isBlockedNonPlaceableId(String registryId) {
        return MaterialFilter.isBlockedNonPlaceableId(registryId);
    }

    /**
     * Returns true ONLY for real world-placeable 3D blocks, GregTech machines/multiblocks/cables/pipes/casings,
     * storage containers, and AE2 multiparts — strictly excluding AE2FC fluid drops &amp; non-block crafting materials.
     */
    public static boolean isPlaceableBuilderItem(ItemKey key, ItemStack stack) {
        if (key == null || MaterialFilter.isBlockedNonPlaceableId(key.registryId)) return false;
        String loId = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        if (stack != null && stack.getItem() != null) {
            Item item = stack.getItem();
            if (item instanceof ItemBlock) return true;
            try {
                Block blk = Block.getBlockFromItem(item);
                if (blk != null && blk != Blocks.air) return true;
            } catch (Throwable ignored) {}
            if (item instanceof ItemReed || item instanceof ItemDoor || item instanceof ItemBed || item instanceof ItemSign) {
                return true;
            }
            if (loId.equals("appliedenergistics2:item.itemmultipart")) {
                return true;
            }
            return false;
        }
        return MaterialFilter.isPlaceableKeyOnly(key);
    }

    private void recordPanel(int x, int y, int w, int h) {
        panelBounds.add(new int[] { x, y, w, h });
    }

    /** True if the Minecraft GUI coordinate falls over any active floating TRM-UI capsule/drawer/popup. */
    public boolean containsMc(double mcMouseX, double mcMouseY) {
        if (screen == null) return false;
        if (overlays.isOpen() || ui.isPopupOpen()) return true;
        Minecraft mc = screen.getMinecraft();
        if (mc == null) return false;
        UiScaleFrame.update(mc);
        int vx = UiScaleFrame.fromMcGuiX((int) Math.round(mcMouseX), screen.width);
        int vy = UiScaleFrame.fromMcGuiY((int) Math.round(mcMouseY), screen.height);
        for (int i = 0; i < panelBounds.size(); i++) {
            int[] r = panelBounds.get(i);
            if (vx >= r[0] && vx < r[0] + r[2] && vy >= r[1] && vy < r[1] + r[3]) {
                return true;
            }
        }
        return false;
    }

    // ======================== Main Render (Hi-DPI CSS Pixels) ========================

    public void render(Minecraft mc, FontRenderer fr, int mcMouseX, int mcMouseY) {
        if (screen == null || mc == null) return;
        boolean trackFirst = !UiPerfTracker.hasLogged("Builder3DHud");
        long t0 = trackFirst ? System.nanoTime() : 0L;
        String globalToast = pollGlobalToast();
        if (globalToast != null) {
            showToast(globalToast);
        }
        BlueprintPanel.tickCaptureSaveJob();
        String liveBp = getSelectedBlueprintFileSafe();
        if (liveBp.isEmpty() && !selectedBpFile.isEmpty()) {
            selectedBpFile = "";
        }
        syncHotbarWithSelectedItem();
        refreshCatalogsIfNeeded(false);

        // Sync live NEI layout, remove bottom-left stone & GTNH Planner 'P' buttons, and strip skinned NEI controls
        NeiBridge.NeiCommanderOverlayData neiOverlay = NeiBridge.prepareCommanderRender(screen, mcMouseX, mcMouseY);

        UiScaleFrame.begin(mc);
        try {
            int vw = (int) Math.round(UiScaleFrame.width());
            int vh = (int) Math.round(UiScaleFrame.height());
            int vmx = UiScaleFrame.fromMcGuiX(mcMouseX, screen.width);
            int vmy = UiScaleFrame.fromMcGuiY(mcMouseY, screen.height);

            panelBounds.clear();
            ui.beginFrame();

            int leftEdge = UiScaleFrame.fromMcGuiX(screen.centerLeftX(), screen.width);
            int rightEdge = UiScaleFrame.fromMcGuiX(screen.centerRightX(), screen.width);
            ui.setPopupHorizontalBounds(leftEdge + 8, rightEdge - 8);
            int centerW = Math.max(460, rightEdge - leftEdge);
            int centerMidX = leftEdge + centerW / 2;
            boolean neiOn = RtsConfig.uiShowNeiSidebars && NeiBridge.isNeiVisible();
            int bottomReserve = neiOn ? 52 : 24;

            final RtsTheme.ThemeDef theme = RtsTheme.active();
            final RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);

            // 0. Theme-matched TRM-UI skin for GTNH 2.9.0 NEI (left Bookmarks dock, right Item Grid, bottom Search, < > 组 - +)
            TrNeiSkinRenderer.render(screen, leftEdge, rightEdge, pal, theme, neiOverlay);

            final long now = System.currentTimeMillis();
            final ProjectionUiApi projApi = RtsUiApi.projection();
            final DemolitionUiApi demoApi = RtsUiApi.demolition();
            final ProjectionUiApi.ProjectionStatusSnapshot projSt = getProjStatusThrottled(projApi, now);
            final DemolitionUiApi.DemolitionStatusSnapshot demoSt = getDemoStatusThrottled(demoApi, now);

            // 1. Top-Center Return & Mode Capsule (+ Active RegionDrawDraft Guidance Banner)
            renderTopCapsule(fr, leftEdge, rightEdge, centerMidX, vmx, vmy, pal);
            RegionDrawDraft activeDraft = RegionDrawDraft.getActive();
            boolean draftBannerVisible = activeDraft != null && activeTool == Tool.REGION;
            if (draftBannerVisible) {
                renderRegionDraftBanner(centerMidX, centerW, activeDraft, pal);
            }

            // 2. Bottom-Center 6-Slot Hotbar + Control Dock & Dynamic Keybind Whisper Line
            int bottomDockH = 54;
            int bottomDockY = vh - bottomReserve - bottomDockH - 20;
            renderBottomDock(mc, fr, leftEdge, rightEdge, centerMidX, bottomDockY, bottomDockH, vmx, vmy, pal, projApi, projSt);

            RtsTrueTypeFont fWhisp = RtsTrueTypeFont.regular(10.5f);
            String whisp;
            if (isAreaBoxModeActive()) {
                whisp = "左键选角点 1/2 · 右键取消 · 滚轮调高 (Shift 调底 · Alt ±4) · Enter 确认 · Ctrl+移动旋转视角";
            } else if (activeTool == Tool.BLUEPRINT && !selectedBpFile.isEmpty()) {
                whisp = "左/右键世界：放置蓝图 · R：旋转 90° · 再次点击蓝图或 Esc：取消蓝图 · Ctrl+移动旋转视角";
            } else if (activeTool == Tool.DEMOLISH) {
                whisp = "左键方块：加入安全拆除 · 右键方块：取消标记 · Ctrl+Z：撤销 · Ctrl+移动旋转视角";
            } else {
                whisp = "右键世界：放置投影 · 左键虚影：移除 · Ctrl+移动：旋转视角 · WASD：移动 · 1–6：切热键 · R：旋转 · ESC：回控制台";
            }
            String whispTrim = fWhisp.trim(whisp, centerW - 24);
            int whispW = (int) Math.ceil(fWhisp.width(whispTrim)) + 18;
            int whispY = bottomDockY + bottomDockH + 4;
            LiquidGlassRenderer.drawRoundedRect(centerMidX - whispW * 0.5, whispY - 1, whispW, 17, 8.5,
                    RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.84f : 0.92f));
            fWhisp.drawCentered(whispTrim, centerMidX, whispY + 1.5, RtsTheme.withAlpha(pal.ink, 0.84f));

            // 3. Bottom-Center Contextual Parameter Capsule (adapts 1:1 to all 8 tools!)
            int ctxY = bottomDockY - 44;
            renderContextCapsule(fr, leftEdge, rightEdge, centerMidX, ctxY, vmx, vmy, pal, projApi, projSt, demoApi, demoSt);

            // 4. Left Floating 48px Vertical 8-Tool Rail (+ Undo & Settings)
            renderLeftToolRail(leftEdge, vh, bottomReserve, vmx, vmy, pal, projApi, projSt, demoSt);

            // 5. Top-Right Collapsible Trigger Pills + Animated Slide-Out Drawer
            renderRightTriggersAndDrawer(mc, fr, rightEdge, centerW, ctxY, vmx, vmy, pal, projApi, projSt, demoApi, demoSt);

            // 6. Modal Sheets (Settings / Quantity Picker) first (registers modal layer boundary), then Toast, then Dropdowns
            overlays.render(fr, ui, vw, vh, vmx, vmy, new Consumer<String>() {
                @Override public void accept(String s) { showToast(s); }
            });

            boolean toastOn = now < toastUntilMs && !toastText.isEmpty() && !ui.isPopupOpen();
            toastAnim = toastOn ? Math.min(1.0f, toastAnim + ui.dt() / 0.16f) : Math.max(0.0f, toastAnim - ui.dt() / 0.16f);
            if (toastAnim > 0.01f && !toastText.isEmpty() && !ui.isPopupOpen()) {
                float te = LiquidWidgets.easeOutCubic(toastAnim);
                RtsTrueTypeFont fT = RtsTrueTypeFont.regular(12.0f);
                int tw = Math.min(centerW - 60, (int) Math.ceil(fT.width(toastText)) + 32);
                int tx = centerMidX - tw / 2;
                int baseToastY = draftBannerVisible ? 88 : 52;
                int ty = (int) Math.round(baseToastY + (1.0f - te) * -8.0f);
                LiquidGlassRenderer.pushAlpha(te);
                try {
                    LiquidGlassRenderer.drawSdfPanel(tx, ty, tw, 30, 10.0, pal.trmSurface(), pal.trmSurface(), pal.trmHairline(), 1.0f,
                            pal.dark ? 0.48f : 0.18f, 14.0f, 5.0f, 0f, -1f);
                    LiquidGlassRenderer.drawRoundedRect(tx + 8, ty + 7, 3.0, 16.0, 1.5, pal.accent);
                    fT.draw(fT.trim(toastText, tw - 26), tx + 18, ty + (30 - fT.height()) * 0.5, pal.ink);
                } finally {
                    LiquidGlassRenderer.popAlpha();
                }
            }

            ui.renderPopups(vw, vh, vmx, vmy);
            LiquidGlassRenderer.renderThemeWave(vw, vh);
        } finally {
            UiScaleFrame.end();
            if (trackFirst) {
                UiPerfTracker.recordFirstOpen("Builder3DHud", lastInitNanos, System.nanoTime() - t0);
            }
        }
    }

    private void renderRegionDraftBanner(int centerMidX, int centerW, RegionDrawDraft draft, RtsTheme.Palette pal) {
        RtsTrueTypeFont fB = RtsTrueTypeFont.bold(11.5f);
        String kindLbl = formatDraftKindLabel(draft);
        String msg = "正在划定「" + draft.label + "」(" + kindLbl + ") · 左键点角1/角2 · 右键取消 · 滚轮调高度 · Enter 保存";
        int bw = Math.min(centerW - 32, (int) Math.ceil(fB.width(msg)) + 32);
        int bx = centerMidX - bw / 2;
        int by = 52;
        recordPanel(bx, by, bw, 28);
        int accentCol = regionKindColor(getRegionPreviewColorKind(), pal);
        int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.94f : 0.98f);
        LiquidGlassRenderer.drawSdfPanel(bx, by, bw, 28, 14.0, bg, bg, accentCol, 1.2f,
                pal.dark ? 0.42f : 0.16f, 14.0f, 4.0f, 0f, -1f);
        LiquidGlassRenderer.drawRoundedRect(bx + 9, by + 9, 8, 8, 4.0, accentCol);
        fB.draw(fB.trim(msg, bw - 30), bx + 22, by + (28 - fB.height()) * 0.5, pal.ink);
    }

    private static String formatDraftKindLabel(RegionDrawDraft draft) {
        if (draft == null || draft.kind == null) return "区域";
        switch (draft.kind) {
            case STORAGE_WHITELIST: return "白名单大区";
            case STORAGE_BLACKLIST: return "黑名单屏蔽区";
            case PASSIVE_PROTECTION: return "被动产线保护";
            case PRODUCTION_LINE:
                return draft.existingLineId != null && !draft.existingLineId.isEmpty()
                        ? ("重划产线 · " + LiquidCommanderPages.formatLineModeLabel(draft.lineMode))
                        : ("新建产线 · " + LiquidCommanderPages.formatLineModeLabel(draft.lineMode));
            default: return "3D 区域";
        }
    }

    private static int regionKindColor(String kind, RtsTheme.Palette pal) {
        if ("blacklist".equals(kind)) return pal.trmDanger();
        if ("passive".equals(kind)) return pal.trmWarn();
        if ("line".equals(kind)) return pal.accent;
        return pal.trmOk();
    }

    // ======================== 1. Top-Center Return & Mode Capsule ========================

    private void renderTopCapsule(FontRenderer fr, int leftEdge, int rightEdge, int centerMidX,
                                  int mx, int my, RtsTheme.Palette pal) {
        final boolean isDark = RtsTheme.active().base.dark;
        final boolean neiOn = RtsConfig.uiShowNeiSidebars;
        HotbarSlot cur = hotbar[hotbarIdx];
        String modeChip = activeTool == Tool.SINGLE
                ? (cur.stack == null ? "空槽位" : (cur.multiblock ? "多方块全息" : "单方块投影"))
                : activeTool.title;
        int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(modeChip)) + 16;
        boolean compact = (rightEdge - leftEdge) < 760;

        int backW = compact ? 84 : 102;
        int titleW = compact ? 0 : 82;
        int neiW = 54;
        int themeW = compact ? 64 : 74;
        int pad = 8;
        int totalW = pad + backW + 8 + (titleW > 0 ? titleW + 8 : 0) + chipW + 8 + neiW + 6 + themeW + pad;
        int h = 36;
        int x = centerMidX - totalW / 2;
        // Never overlap top-right trigger pills (~164px wide)
        int maxRight = rightEdge - 178;
        if (x + totalW > maxRight) x = Math.max(leftEdge + 8, maxRight - totalW);
        int y = 10;

        recordPanel(x, y, totalW, h);
        int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.95f : 0.98f);
        LiquidGlassRenderer.drawSdfPanel(x, y, totalW, h, 18.0, bg, bg, pal.trmHairline(), 1.0f,
                pal.dark ? 0.48f : 0.18f, 18.0f, 6.0f, 0f, -1f);

        int cx = x + pad;
        ui.drawIconTextButton(cx, y + 4, backW, 28, RtsIcons.Icon.CHEVRON_LEFT, compact ? "主界面" : "返回控制台", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                RegionDrawDraft d = RegionDrawDraft.getActive();
                if (d != null) {
                    String ret = d.returnRouteName;
                    RegionDrawDraft.clear();
                    returnFromRegionDraft(ret);
                } else {
                    returnToCommander(LiquidCommanderScreen.Route.HOME);
                }
            }
        }, null);
        cx += backW + 6;
        LiquidGlassRenderer.drawRoundedRect(cx, y + 9, 1.0, 18.0, 0.5, pal.trmHairline());
        cx += 7;

        if (titleW > 0) {
            RtsTrueTypeFont fTit = RtsTrueTypeFont.bold(12.0f);
            fTit.draw("3D 建造空间", cx, y + (h - fTit.height()) * 0.5, pal.ink);
            cx += titleW + 4;
        }
        ui.drawChip(fr, cx, y + 7, modeChip, activeTool == Tool.DEMOLISH ? "err" : (cur.multiblock && activeTool == Tool.SINGLE ? "warn" : "accent"));
        cx += chipW + 8;

        ui.drawIconTextButton(cx, y + 4, neiW, 28, null, "NEI", neiOn ? "on" : "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                RtsConfig.uiShowNeiSidebars = !RtsConfig.uiShowNeiSidebars;
                RtsConfig.save();
                NeiBridge.refreshLayout(screen);
                showToast(RtsConfig.uiShowNeiSidebars ? "已开启 NEI 双侧栏" : "已隐藏 NEI 侧栏（全屏 3D 视野）");
            }
        }, null);
        cx += neiW + 6;

        final int waveX = cx + themeW / 2;
        final int waveY = y + 18;
        ui.drawIconTextButton(cx, y + 4, themeW, 28, isDark ? RtsIcons.Icon.MOON : RtsIcons.Icon.SUN,
                isDark ? "深色" : "浅色", "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        RtsTheme.select(isDark ? "trm-light" : "trm-dark");
                        RtsTheme.ThemeDef td = RtsTheme.active();
                        LiquidGlassRenderer.triggerThemeWave(waveX, waveY, td.base.accent);
                        showToast("已切换主题：" + td.shortName);
                    }
                }, null);
    }

    // ======================== 2. Left 48px Floating 8-Tool Vertical Rail ========================

    private void renderLeftToolRail(int leftEdge, int vh, int bottomReserve, int mx, int my,
                                    RtsTheme.Palette pal, final ProjectionUiApi projApi,
                                    ProjectionUiApi.ProjectionStatusSnapshot projSt,
                                    DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        Tool[] tools = Tool.values();
        int btnSz = 36;
        int gap = 4;
        int railW = 48;
        int railH = 8 + tools.length * (btnSz + gap) + 10 + 2 * (btnSz + gap) + 6;
        int x = leftEdge + 12;
        int availTop = 54;
        int availBot = vh - bottomReserve - 122;
        int y = Math.max(availTop, availTop + (availBot - availTop - railH) / 2);

        recordPanel(x, y, railW, railH);
        int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.95f : 0.98f);
        LiquidGlassRenderer.drawSdfPanel(x, y, railW, railH, 12.0, bg, bg, pal.trmHairline(), 1.0f,
                pal.dark ? 0.48f : 0.18f, 18.0f, 6.0f, 0f, -1f);

        int cy = y + 6;
        Tool hoveredTool = null;
        int hoveredY = 0;
        for (int i = 0; i < tools.length; i++) {
            final Tool t = tools[i];
            boolean active = activeTool == t;
            int bx = x + 6;
            boolean hov = mx >= bx && mx < bx + btnSz && my >= cy && my < cy + btnSz;
            if (hov) {
                hoveredTool = t;
                hoveredY = cy;
            }
            ui.drawIconButton(bx, cy, btnSz, btnSz, t.icon, active ? "primary" : "text", mx, my, new Runnable() {
                @Override
                public void run() {
                    selectTool(t);
                }
            });
            if (t == Tool.CULLING && screen.getActiveCullingBoxCount() > 0) {
                LiquidGlassRenderer.drawRoundedRect(bx + btnSz - 10, cy + 2, 8, 8, 4.0, pal.trmWarn());
            }
            cy += btnSz + gap;
        }

        // Hairline divider
        LiquidGlassRenderer.drawRoundedRect(x + 11, cy + 2, railW - 22, 1.0, 0.5, pal.trmHairline());
        cy += 9;

        // Undo button with live combined undo badge (Projection + Demolition)
        int undoBx = x + 6;
        ui.drawIconButton(undoBx, cy, btnSz, btnSz, RtsIcons.Icon.RESUME, "text", mx, my, new Runnable() {
            @Override
            public void run() {
                performUnifiedUndo();
            }
        });
        int totalUndo = projSt.undoCount + demoSt.undoCount;
        if (totalUndo > 0) {
            String uTxt = String.valueOf(Math.min(99, totalUndo));
            int uw = Math.max(15, (int) Math.ceil(RtsTrueTypeFont.mono(9.0f, true).width(uTxt)) + 6);
            LiquidGlassRenderer.drawRoundedRect(undoBx + btnSz - uw + 2, cy - 1, uw, 13, 6.5, pal.accent);
            RtsTrueTypeFont.mono(9.0f, true).drawCentered(uTxt, undoBx + btnSz - uw * 0.5 + 2, cy + 1, pal.onAccent());
        }
        cy += btnSz + gap;

        // Settings button
        ui.drawIconButton(x + 6, cy, btnSz, btnSz, RtsIcons.Icon.SETTINGS, "text", mx, my, new Runnable() {
            @Override public void run() { overlays.open(LiquidOverlays.Sheet.SETTINGS); }
        });

        // Floating crisp hover tooltip right next to hovered tool
        if (hoveredTool != null && !overlays.isOpen() && !ui.isPopupOpen()) {
            RtsTrueTypeFont fB = RtsTrueTypeFont.bold(11.5f);
            RtsTrueTypeFont fS = RtsTrueTypeFont.regular(10.5f);
            int tipW = Math.max((int) Math.ceil(fB.width(hoveredTool.title)), (int) Math.ceil(fS.width(hoveredTool.desc))) + 22;
            int tipX = x + railW + 8;
            int tipY = hoveredY - 2;
            LiquidGlassRenderer.drawSdfPanel(tipX, tipY, tipW, 40, 9.0, pal.trmSurface(), pal.trmSurface(), pal.trmLine(), 1.0f,
                    pal.dark ? 0.45f : 0.16f, 14.0f, 4.0f, 0f, -1f);
            fB.draw(hoveredTool.title, tipX + 11, tipY + 6, pal.ink);
            fS.draw(hoveredTool.desc, tipX + 11, tipY + 21, pal.muted);
        }
    }

    public Tool getActiveTool() {
        return activeTool;
    }

    public void selectTool(Tool t) {
        if (t == null) return;
        activeTool = t;
        areaBox.reset();
        projClearGuard.disarm();
        demoClearGuard.disarm();
        invalidateHudDataCaches();
        if (t != Tool.BOX && screen != null && screen.hasActiveShapeSession()) {
            screen.cancelShapeBuildSession();
        }
        if (screen != null && screen.isRangeCullingManagementActive()) {
            screen.toggleRangeCullingManagement();
        }
        if (t != Tool.BLUEPRINT) {
            bpCaptureBoxMode = false;
            clearBlueprintSelectionQuiet();
            if (BlueprintPanel.isCaptureModeActive()) {
                BlueprintPanel.cancelCaptureFromClick();
            }
        }
        if (t != Tool.REGION && RegionDrawDraft.getActive() != null) {
            RegionDrawDraft.clear();
        }
        if (t != Tool.DEMOLISH && "demo".equals(activeDrawer)) {
            activeDrawer = null;
        }
        if (t == Tool.SINGLE) {
            if (controller != null) controller.setBuildShape(BuildShape.BLOCK);
        } else if (t == Tool.BOX) {
            if (controller != null && controller.getBuildShape() == BuildShape.BLOCK) {
                controller.setBuildShape(BuildShape.SQUARE);
                if (screen != null) screen.setShapeFillMode(ShapeFillMode.HOLLOW);
            }
        } else if (t == Tool.BLUEPRINT) {
            if (bpCaptureBoxMode) {
                activeDrawer = null;
                return;
            }
            if (consumePendingBlueprintCapture() || BlueprintPanel.isCaptureModeActive()) {
                startBlueprintBoxCapture();
                return;
            }
            activeDrawer = "blueprint";
        } else if (t == Tool.CULLING) {
            activeDrawer = null;
            showToast("隐藏遮蔽：左键选角点 1/2 · 右键取消 · 滚轮调高度 · Enter 隐藏遮蔽");
            return;
        } else if (t == Tool.DEMOLISH) {
            activeDrawer = "demo";
        } else if (t == Tool.REGION) {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null) {
                regionMode = "BOX";
                regionKind = getRegionPreviewColorKind();
                if (draft.lineMode != null) regionLineMode = draft.lineMode;
                activeDrawer = null;
                showToast("正在 3D 划定「" + draft.label + "」：左键选角点 1/2 · 右键取消 · 滚轮调高 · Enter 保存");
                return;
            }
            activeDrawer = null;
        }
        showToast("当前工具：" + t.title);
    }

    // ======================== 3. Top-Right Collapsible Trigger Pills + Slide-Out Drawer ========================

    private void renderRightTriggersAndDrawer(Minecraft mc, FontRenderer fr, int rightEdge, int centerW,
                                              int ctxY, int mx, int my, RtsTheme.Palette pal,
                                              final ProjectionUiApi projApi, ProjectionUiApi.ProjectionStatusSnapshot projSt,
                                              final DemolitionUiApi demoApi, DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        final String[] dKeys = { "browse", "planner", "proj", "demo" };
        String[] dLabels = {
                "选材与存储",
                "Planner 产线 (" + cachedPlannerNames.size() + ")",
                "投影队列 (" + projSt.totalCount + ")",
                "安全拆除 (" + demoSt.queueSize + ")"
        };
        RtsIcons.Icon[] dIcons = { RtsIcons.Icon.SEARCH, RtsIcons.Icon.LINES, RtsIcons.Icon.CUBE_3D, RtsIcons.Icon.STOP };

        int py = 10;
        for (int i = 0; i < dKeys.length; i++) {
            final String key = dKeys[i];
            boolean active = key.equals(activeDrawer);
            int pw = Math.max(114, (int) Math.ceil(RtsTrueTypeFont.regular(11.5f).width(dLabels[i])) + 42);
            int px = rightEdge - 12 - pw;
            recordPanel(px, py, pw, 28);
            int fill = active ? pal.accent : RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.94f : 0.98f);
            int edge = active ? pal.accent : pal.trmHairline();
            LiquidGlassRenderer.drawSdfPanel(px, py, pw, 28, 14.0, fill, fill, edge, 1.0f,
                    pal.dark ? 0.36f : 0.14f, 12.0f, 4.0f, 0f, -1f);
            int fg = active ? pal.onAccent() : pal.ink;
            RtsIcons.draw(dIcons[i], px + 16, py + 14, 12.5, fg);
            RtsTrueTypeFont fLbl = active ? RtsTrueTypeFont.bold(11.5f) : RtsTrueTypeFont.regular(11.5f);
            fLbl.draw(dLabels[i], px + 28, py + (28 - fLbl.height()) * 0.5, fg);
            ui.addHit(px, py, pw, 28, new Runnable() {
                @Override
                public void run() {
                    activeDrawer = key.equals(activeDrawer) ? null : key;
                    projClearGuard.disarm();
                    demoClearGuard.disarm();
                    invalidateHudDataCaches();
                    if ("planner".equals(activeDrawer)) {
                        RtsPlannerLinePanel.get().refreshNow();
                        refreshCatalogsIfNeeded(true);
                    } else if ("browse".equals(activeDrawer)) {
                        refreshCatalogsIfNeeded(true);
                    }
                }
            });
            py += 34;
        }

        // Advance drawer enter/exit animation
        if (activeDrawer != null) {
            renderedDrawer = activeDrawer;
            drawerAnim = Math.min(1.0f, drawerAnim + ui.dt() / 0.18f);
        } else if (drawerAnim > 0.005f) {
            drawerAnim = Math.max(0.0f, drawerAnim - ui.dt() / 0.16f);
            if (drawerAnim <= 0.005f) renderedDrawer = null;
        }
        if (renderedDrawer == null || drawerAnim <= 0.005f) return;

        float eased = LiquidWidgets.easeOutCubic(drawerAnim);
        int dw = Math.min(286, Math.max(220, centerW - 140));
        int dy = py + 4;
        int dh = Math.max(160, ctxY - dy - 10);
        int targetX = rightEdge - 12 - dw;
        int dx = (int) Math.round(targetX + (1.0f - eased) * 28.0f);

        recordPanel(dx, dy, dw, dh);
        LiquidGlassRenderer.pushAlpha(eased);
        try {
            int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.96f : 0.99f);
            LiquidGlassRenderer.drawSdfPanel(dx, dy, dw, dh, 12.0, bg, bg, pal.trmHairline(), 1.0f,
                    pal.dark ? 0.52f : 0.20f, 20.0f, 7.0f, 0f, -1f);
            renderDrawerContent(mc, fr, renderedDrawer, dx, dy, dw, dh, mx, my, pal, projApi, demoApi, demoSt);
        } finally {
            LiquidGlassRenderer.popAlpha();
        }
    }

    private void renderDrawerContent(Minecraft mc, FontRenderer fr, String kind, int x, int y, int w, int h,
                                     int mx, int my, RtsTheme.Palette pal,
                                     final ProjectionUiApi projApi, final DemolitionUiApi demoApi,
                                     final DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(12.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);
        final long nowMs = System.currentTimeMillis();

        ui.drawIconButton(x + w - 34, y + 10, 24, 24, RtsIcons.Icon.CLOSE, "text", mx, my, new Runnable() {
            @Override public void run() {
                activeDrawer = null;
                projClearGuard.disarm();
                demoClearGuard.disarm();
            }
        });

        if ("browse".equals(kind)) {
            fBold.draw("选材与关联存储", x + 14, y + 11, pal.ink);
            fSub.draw("点击装入当前热键槽 [" + (hotbarIdx + 1) + "] 并开始投影", x + 14, y + 27, pal.muted);
            ui.drawTextInputWithIcon(inBrowseSearch, x + 12, y + 44, w - 24, 28, RtsIcons.Icon.SEARCH);

            int listY = y + 80;
            int listH = Math.max(60, h - 90);
            int rowStep = 36;
            int vis = Math.max(1, listH / rowStep);
            int sc = ui.registerScrollRegion("b3d_browse_list", x + 10, listY, w - 20, listH, cachedBrowseItems.size(), vis);
            int rowW = cachedBrowseItems.size() > vis ? (w - 30) : (w - 24);
            int ry = listY;
            for (int i = sc; i < cachedBrowseItems.size() && ry + 32 <= listY + listH; i++) {
                final CraftingUiApi.ItemSearchResult it = cachedBrowseItems.get(i);
                boolean hov = mx >= x + 12 && mx < x + 12 + rowW && my >= ry && my < ry + 32;
                ui.drawRow(x + 12, ry, rowW, 32, false, hov);
                if (it.iconStack != null) LiquidWidgets.drawItemStack(mc, fr, it.iconStack, x + 16, ry + 4);
                int nameMax = Math.max(50, rowW - 88);
                fReg.draw(fReg.trim(it.displayName, nameMax), x + 44, ry + 4, pal.ink);
                fSub.draw("库存 " + it.stock, x + 44, ry + 18, pal.muted);
                ui.addHit(x + 12, ry, Math.max(40, rowW - 48), 32, new Runnable() {
                    @Override
                    public void run() {
                        ItemStack st = it.iconStack != null ? it.iconStack : ItemKeyAdapter.toStack(it.key, 1);
                        if (st != null) {
                            setSlotStack(hotbarIdx, st);
                            applyHotbarSlot(hotbarIdx);
                        } else {
                            showToast("无法解析该方块图标：" + it.displayName);
                        }
                    }
                });
                ui.drawIconTextButton(x + 12 + rowW - 44, ry + 4, 40, 24, null, "+队", "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (it.key == null) return;
                        int qIdx = RtsUiApi.crafting().addToQueue(it.key, 4);
                        showToast(qIdx >= 0 ? ("已加入合成队列：" + it.displayName + " ×4") : ("无法加入合成队列：" + it.displayName));
                    }
                }, null);
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, cachedBrowseItems.size());
            if (cachedBrowseItems.isEmpty()) {
                List<String> eLines = fSub.wrap("暂无可放置方块/机器。请先在主界面扫描仓储，或输入关键词搜索 / 点击右侧 NEI。", Math.max(80, w - 40), 3);
                ui.drawRow(x + 12, listY, w - 24, Math.max(48, 18 + eLines.size() * 15), false, false);
                int ey = listY + 10;
                for (String ln : eLines) { fSub.draw(ln, x + 20, ey, pal.muted); ey += 15; }
            }
        } else if ("planner".equals(kind)) {
            fBold.draw("Planner 产线设计投影", x + 14, y + 11, pal.ink);
            fSub.draw("点击机器装入热键槽 · 支持缺机加队列", x + 14, y + 27, pal.muted);
            if (!GtnhPlannerCompat.isLoaded() || cachedPlannerNames.isEmpty() || cachedPlannerSnap == null) {
                ui.drawRow(x + 12, y + 50, w - 24, 52, false, false);
                fSub.draw(fSub.trim(GtnhPlannerCompat.isLoaded()
                        ? "未读取到打开的 GTNH Planner 产线，请在 Planner 中打开方案。"
                        : "未安装 gtnhplanner 模组。", w - 40), x + 20, y + 66, pal.muted);
            } else {
                String[] pLbls = cachedPlannerNames.toArray(new String[0]);
                int pIdx = Math.max(0, Math.min(pLbls.length - 1, selectedPlannerIdx));
                ui.drawDropdown("b3d_planner_drop", x + 12, y + 44, w - 24, 28, pLbls[pIdx], pLbls, pIdx, mx, my, new java.util.function.IntConsumer() {
                    @Override
                    public void accept(int idx) {
                        selectedPlannerIdx = idx;
                        cachedPlannerSnap = GtnhPlannerCompat.readProductionLine(idx);
                    }
                });
                List<GtnhPlannerCompat.PlannedMachine> machines = cachedPlannerSnap.aggregatedMachines;
                int listY = y + 80;
                int listH = Math.max(60, h - 124);
                int rowStep = 36;
                int vis = Math.max(1, listH / rowStep);
                int sc = ui.registerScrollRegion("b3d_planner_list", x + 10, listY, w - 20, listH, machines.size(), vis);
                int rowW = machines.size() > vis ? (w - 30) : (w - 24);
                int ry = listY;
                for (int i = sc; i < machines.size() && ry + 32 <= listY + listH; i++) {
                    final GtnhPlannerCompat.PlannedMachine pm = machines.get(i);
                    boolean hov = mx >= x + 12 && mx < x + 12 + rowW && my >= ry && my < ry + 32;
                    ui.drawRow(x + 12, ry, rowW, 32, false, hov);
                    if (pm.machineStack != null) LiquidWidgets.drawItemStack(mc, fr, pm.machineStack, x + 16, ry + 4);
                    fReg.draw(fReg.trim(pm.displayName, Math.max(40, rowW - 76)), x + 44, ry + 4, pal.ink);
                    fSub.draw((pm.multiblock ? "多方块 · " : "") + "需 ×" + pm.requiredCount, x + 44, ry + 18, pal.muted);
                    ui.addHit(x + 12, ry, rowW, 32, new Runnable() {
                        @Override
                        public void run() {
                            if (pm.machineStack != null) {
                                setSlotStack(hotbarIdx, pm.machineStack);
                                applyHotbarSlot(hotbarIdx);
                            }
                        }
                    });
                    ry += rowStep;
                }
                ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, machines.size());
                ui.drawIconTextButton(x + 12, y + h - 38, w - 24, 28, RtsIcons.Icon.PLUS, "产线机器全部加入队列", "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        int n = 0;
                        for (GtnhPlannerCompat.PlannedMachine pm : cachedPlannerSnap.aggregatedMachines) {
                            if (pm.itemKey != null) { RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount); n++; }
                        }
                        showToast("已入队 " + n + " 类 Planner 产线机器");
                    }
                }, null);
            }
        } else if ("proj".equals(kind)) {
            final List<ProjectionUiApi.ProjectionEntrySnapshot> list = getProjEntriesThrottled(projApi, nowMs);
            fBold.draw("幽灵投影队列 (" + list.size() + ")", x + 14, y + 11, pal.ink);
            fSub.draw("支持单条旋转、删除与失败项一键重试", x + 14, y + 27, pal.muted);

            int listY = y + 46;
            int listH = Math.max(60, h - 90);
            int rowStep = 36;
            int vis = Math.max(1, listH / rowStep);
            int sc = ui.registerScrollRegion("b3d_proj_list", x + 10, listY, w - 20, listH, list.size(), vis);
            int rowW = list.size() > vis ? (w - 30) : (w - 24);
            int ry = listY;
            for (int i = sc; i < list.size() && ry + 32 <= listY + listH; i++) {
                final ProjectionUiApi.ProjectionEntrySnapshot e = list.get(i);
                String statusName = e.status != null ? e.status.name() : "PENDING";
                boolean isFailed = "FAILED".equals(statusName);
                ui.drawRow(x + 12, ry, rowW, 32, e.active || isFailed, false);
                fReg.draw(fReg.trim(e.displayName, Math.max(40, rowW - 66)), x + 18, ry + 4,
                        isFailed ? pal.trmDanger() : pal.ink);
                String subTxt = HudLogic.formatProjectionStatusLine(
                        String.valueOf(e.pos),
                        ProjectionManager.facingLabel(e.desiredFacing),
                        statusName,
                        e.statusDetail);
                int subCol = isFailed ? pal.trmDanger() : (e.active ? pal.trmAccentText() : pal.muted);
                fSub.draw(fSub.trim(subTxt, Math.max(40, rowW - 66)), x + 18, ry + 18, subCol);
                ui.drawIconButton(x + 12 + rowW - 52, ry + 4, 22, 24, RtsIcons.Icon.RESUME, "ghost", mx, my, new Runnable() {
                    @Override public void run() {
                        projApi.rotateProjection(e.pos, 1);
                        invalidateHudDataCaches();
                    }
                });
                ui.drawIconButton(x + 12 + rowW - 26, ry + 4, 22, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() {
                        projApi.removeProjection(e.pos);
                        invalidateHudDataCaches();
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, list.size());
            if (list.isEmpty()) fSub.draw("当前无幽灵投影。在 3D 世界右键即可放置。", x + 16, listY + 10, pal.muted);

            int bw = (w - 34) / 3;
            int by = y + h - 38;
            ui.drawIconTextButton(x + 12, by, bw, 28, null, "重试失败", "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    int n = projApi.retryFailed();
                    invalidateHudDataCaches();
                    showToast("已重试失败投影：" + n + " 项");
                }
            }, null);
            ui.drawIconTextButton(x + 17 + bw, by, bw, 28, null, "清失败", "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    int n = projApi.clearFailed();
                    invalidateHudDataCaches();
                    showToast("已清除失败项：" + n + " 项");
                }
            }, null);
            String projClearLbl = projClearGuard.isArmed(nowMs) ? "确认清空" : "清空";
            ui.drawIconTextButton(x + 22 + bw * 2, by, bw, 28, null, projClearLbl, "danger", mx, my, new Runnable() {
                @Override public void run() {
                    if (!projClearGuard.onClick(list.size(), GuiScreen.isShiftKeyDown(), System.currentTimeMillis())) {
                        showToast(ClearAllConfirmPolicy.CONFIRM_PROMPT);
                        return;
                    }
                    projApi.clearAll();
                    invalidateHudDataCaches();
                    showToast("已清空幽灵投影队列 (可 Ctrl+Z 恢复)");
                }
            }, null);
        } else if ("demo".equals(kind)) {
            final List<DemolitionUiApi.DemolitionEntrySnapshot> list = getDemoEntriesThrottled(demoApi, nowMs);
            fBold.draw("安全 1×1 拆除队列 (" + list.size() + ")", x + 14, y + 11, pal.trmDanger());
            fSub.draw("防 3×3: " + (demoSt.avoidAoETools ? "开" : "关") + " · 破后冷却 " + demoSt.postBreakCooldownTicks + "t", x + 14, y + 27, pal.muted);

            int listY = y + 46;
            int listH = Math.max(60, h - 90);
            int rowStep = 36;
            int vis = Math.max(1, listH / rowStep);
            int sc = ui.registerScrollRegion("b3d_demo_list", x + 10, listY, w - 20, listH, list.size(), vis);
            int rowW = list.size() > vis ? (w - 30) : (w - 24);
            int ry = listY;
            for (int i = sc; i < list.size() && ry + 32 <= listY + listH; i++) {
                final DemolitionUiApi.DemolitionEntrySnapshot d = list.get(i);
                ui.drawRow(x + 12, ry, rowW, 32, d.active, false);
                fReg.draw(fReg.trim(d.label.isEmpty() ? d.pos.toString() : d.label, Math.max(40, rowW - 38)), x + 18, ry + 4, pal.ink);
                fSub.draw(d.pos + " · " + d.status, x + 18, ry + 18, pal.muted);
                ui.drawIconButton(x + 12 + rowW - 26, ry + 4, 22, 24, RtsIcons.Icon.CLOSE, "danger", mx, my, new Runnable() {
                    @Override public void run() {
                        demoApi.removeTarget(d.pos);
                        invalidateHudDataCaches();
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, list.size());
            if (list.isEmpty()) fSub.draw("拆除队列为空。选「安全 1×1 拆除」工具后点击方块。", x + 16, listY + 10, pal.muted);

            int bw = (w - 34) / 3;
            int by = y + h - 38;
            ui.drawIconTextButton(x + 12, by, bw, 28, demoSt.autoDemolishEnabled ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY,
                    demoSt.autoDemolishEnabled ? "暂停" : "执行", "primary", mx, my, new Runnable() {
                        @Override public void run() {
                            boolean on = demoApi.toggleAutoDemolish();
                            invalidateHudDataCaches();
                            showToast("自动拆除：" + (on ? "已开启" : "已暂停"));
                        }
                    }, null);
            ui.drawIconTextButton(x + 17 + bw, by, bw, 28, null, "重试", "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    int n = demoApi.retryFailed();
                    invalidateHudDataCaches();
                    showToast("已重试失败拆除：" + n + " 项");
                }
            }, null);
            String demoClearLbl = demoClearGuard.isArmed(nowMs) ? "确认清空" : "清空";
            ui.drawIconTextButton(x + 22 + bw * 2, by, bw, 28, null, demoClearLbl, "danger", mx, my, new Runnable() {
                @Override public void run() {
                    if (!demoClearGuard.onClick(list.size(), GuiScreen.isShiftKeyDown(), System.currentTimeMillis())) {
                        showToast(ClearAllConfirmPolicy.CONFIRM_PROMPT);
                        return;
                    }
                    demoApi.clearAll();
                    invalidateHudDataCaches();
                    showToast("已清空拆除队列 (可 Ctrl+Z 恢复)");
                }
            }, null);
        } else {
            // Blueprint library drawer
            fBold.draw("蓝图库切换 (" + cachedBlueprints.size() + ")", x + 14, y + 11, pal.ink);
            fSub.draw("点击激活 3D 虚影 · 再次点击已选蓝图取消", x + 14, y + 27, pal.muted);
            ui.drawTextInputWithIcon(inBpSearch, x + 12, y + 44, w - 24, 28, RtsIcons.Icon.SEARCH);

            String bq = inBpSearch.value.trim().toLowerCase(Locale.ROOT);
            if (cachedBpFilterSrc != cachedBlueprints || !bq.equals(cachedBpFilterQuery)) {
                cachedBpFilterSrc = cachedBlueprints;
                cachedBpFilterQuery = bq;
                List<BlueprintPanel.BlueprintSummary> built = new ArrayList<>();
                for (BlueprintPanel.BlueprintSummary b : cachedBlueprints) {
                    if (bq.isEmpty() || b.name.toLowerCase(Locale.ROOT).contains(bq)) built.add(b);
                }
                cachedFilteredBlueprints = built;
            }
            List<BlueprintPanel.BlueprintSummary> filtered = cachedFilteredBlueprints;
            int listY = y + 80;
            int listH = Math.max(60, h - 124);
            int rowStep = 36;
            int vis = Math.max(1, listH / rowStep);
            int sc = ui.registerScrollRegion("b3d_bp_list", x + 10, listY, w - 20, listH, filtered.size(), vis);
            int rowW = filtered.size() > vis ? (w - 30) : (w - 24);
            int ry = listY;
            for (int i = sc; i < filtered.size() && ry + 32 <= listY + listH; i++) {
                final BlueprintPanel.BlueprintSummary bp = filtered.get(i);
                boolean sel = bp.fileName.equals(selectedBpFile);
                ui.drawRow(x + 12, ry, rowW, 32, sel, false);
                fReg.draw(fReg.trim(bp.name, Math.max(40, rowW - (sel ? 56 : 16))), x + 18, ry + 4, sel ? pal.trmAccentText() : pal.ink);
                fSub.draw((sel ? "已选中 · 再点取消 · " : "") + bp.sizeText + " · " + bp.blockCount + " 格", x + 18, ry + 18, pal.muted);
                ui.addHit(x + 12, ry, rowW, 32, new Runnable() {
                    @Override
                    public void run() {
                        if (HudLogic.shouldDeselectBlueprintOnClick(bp.fileName, selectedBpFile)) {
                            selectedBpFile = "";
                            BlueprintPanel.clearSelectedBlueprint();
                            showToast("已取消选中蓝图");
                        } else {
                            bpCaptureBoxMode = false;
                            areaBox.reset();
                            selectedBpFile = bp.fileName;
                            BlueprintPanel.selectBlueprintForConsole(bp.fileName);
                            showToast("已选中蓝图虚影：" + bp.name + "（再次点击或按 Esc 取消）");
                        }
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, filtered.size());
            if (filtered.isEmpty()) fSub.draw("暂无蓝图，点击下方「收集新蓝图」框选建筑。", x + 16, listY + 10, pal.muted);

            int halfW = (w - 30) / 2;
            int by = y + h - 38;
            ui.drawIconTextButton(x + 12, by, halfW, 28, RtsIcons.Icon.PLUS, "收集新蓝图", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    startBlueprintBoxCapture();
                }
            }, null);
            ui.drawIconTextButton(x + 18 + halfW, by, halfW, 28, RtsIcons.Icon.RESUME, "刷新库", "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlueprintPanel.reload();
                    refreshCatalogsIfNeeded(true);
                    showToast("已刷新本地蓝图库：" + cachedBlueprints.size() + " 份");
                }
            }, null);
        }
    }

    // ======================== 4. Bottom-Center Contextual Parameter Capsule ========================

    private void renderContextCapsule(FontRenderer fr, int leftEdge, int rightEdge, int centerMidX, int y,
                                      int mx, int my, RtsTheme.Palette pal,
                                      final ProjectionUiApi projApi, ProjectionUiApi.ProjectionStatusSnapshot projSt,
                                      final DemolitionUiApi demoApi, final DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        int maxW = Math.max(320, (rightEdge - leftEdge) - 140);
        int h = 36;
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(11.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);

        if (activeTool == Tool.SINGLE) {
            HotbarSlot cur = hotbar[hotbarIdx];
            boolean emptySlot = cur.stack == null;
            Minecraft mcLive = Minecraft.getMinecraft();
            com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint mbBp =
                    (!emptySlot && mcLive != null)
                            ? getActiveSlotMultiblockBlueprint(mcLive.theWorld)
                            : null;
            if (hasPinnedMultiblock()) {
                com.gtnhrts.projection.MultiblockStructureExtractor.MultiblockBlueprint pb = pinnedMultiblockBp;
                String lbl = "已钉选多方块：" + pb.displayName + " (" + pb.blocks.size() + "块 · " + (multiblockRotSteps * 90) + "°)";
                int confirmW = 94, rotW = 62, cancelW = 58;
                int btnsW = confirmW + 5 + rotW + 5 + cancelW + 14;
                int w = Math.min(maxW, Math.max(380, (int) Math.ceil(fBold.width(lbl)) + btnsW + 24));
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                fBold.draw(fBold.trim(lbl, Math.max(80, w - btnsW - 14)), x + 12, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                int bx = x + w - btnsW + 2;
                ui.drawIconTextButton(bx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, "确认投放", "primary", mx, my, new Runnable() {
                    @Override public void run() { confirmPinnedMultiblock(Minecraft.getMinecraft()); }
                }, null);
                bx += confirmW + 5;
                ui.drawIconTextButton(bx, y + 5, rotW, 26, RtsIcons.Icon.RESUME, (multiblockRotSteps * 90) + "°", "ghost", mx, my, new Runnable() {
                    @Override public void run() { rotateMultiblock(1); }
                }, null);
                bx += rotW + 5;
                ui.drawIconTextButton(bx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, "取消", "danger", mx, my, new Runnable() {
                    @Override public void run() { cancelPinnedMultiblock(); showToast("已取消多方块预览"); }
                }, null);
            } else {
                boolean hasMbPreview = mbBp != null;
                String chipTxt = emptySlot ? "当前空热键槽"
                        : (hasMbPreview ? ("整机预览：" + mbBp.blocks.size() + "块") : (cur.multiblock ? "自动匹配：多方块控制器" : "自动匹配：单方块投影"));
                int cw = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(chipTxt)) + 16;
                String info = emptySlot
                        ? "空槽位不显示放置投影 · 点击右侧 NEI 或右上「选材与存储」装入方块"
                        : (hasMbPreview
                                ? (mbBp.displayName + " (" + mbBp.sizeX + "×" + mbBp.sizeY + "×" + mbBp.sizeZ + ") · 右键钉选 · R 旋转")
                                : (cur.displayName + (cur.multiblock ? " → StructureLib 全息自建" : " → 虚拟幽灵投影")));
                int toggleW = hasMbPreview ? 96 : 0;
                int extraBtnW = (!emptySlot && cur.multiblock && !hasMbPreview) ? 112 : 0;
                int rightExtra = (toggleW > 0 ? toggleW + 8 : 0) + (extraBtnW > 0 ? extraBtnW + 8 : 0);
                int txtW = Math.min(maxW - cw - rightExtra - 38, (int) Math.ceil(fReg.width(info)) + 8);
                int w = Math.min(maxW, 12 + cw + 8 + txtW + rightExtra + 12);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                ui.drawChip(fr, x + 10, y + 7, chipTxt, emptySlot ? "muted" : ((hasMbPreview || cur.multiblock) ? "warn" : "accent"));
                fReg.draw(fReg.trim(info, txtW), x + 18 + cw, y + (h - fReg.height()) * 0.5, emptySlot ? pal.muted : pal.ink);
                if (toggleW > 0) {
                    ui.drawIconTextButton(x + w - toggleW - 8, y + 5, toggleW, 26, null,
                            multiblockExpandEnabled ? "整机展开:开" : "整机展开:关",
                            multiblockExpandEnabled ? "on" : "ghost", mx, my, new Runnable() {
                                @Override public void run() {
                                    multiblockExpandEnabled = !multiblockExpandEnabled;
                                    cancelPinnedMultiblock();
                                    showToast(multiblockExpandEnabled ? "已开启多方块整机展开预览" : "已切回单方块投影模式");
                                }
                            }, null);
                } else if (extraBtnW > 0) {
                    ui.drawIconTextButton(x + w - extraBtnW - 8, y + 5, extraBtnW, 26, RtsIcons.Icon.AI_SPARK, "准星全息自建", "primary", mx, my, new Runnable() {
                        @Override public void run() { showToast(projApi.startStructureLibAutoBuildLookedBlock(64).message); }
                    }, null);
                }
            }
        } else if (activeTool == Tool.BOX) {
            boolean awaitingConfirm = screen.isAwaitingBatchPlaceConfirm();
            boolean hasSession = screen.hasActiveShapeSession();
            final boolean isHollow = screen.getShapeFillMode() == ShapeFillMode.HOLLOW;
            if (awaitingConfirm) {
                int[] dims = BoxConfirmLayout.computeWidths(maxW);
                int w = dims[0];
                int hollowW = dims[1];
                int confirmW = dims[2];
                int cancelW = dims[3];
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int rightBlockW = hollowW + 6 + confirmW + 6 + cancelW + 8;
                int labelMax = Math.max(60, w - rightBlockW - 18);
                fBold.draw(fBold.trim("选区已就绪 · 按 Enter 确认放置", labelMax), x + 12, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                int bx = x + w - rightBlockW;
                ui.drawIconTextButton(bx, y + 5, hollowW, 26, null, isHollow ? "空心" : "实心", "on", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        ShapeFillMode next = isHollow ? ShapeFillMode.FILL : ShapeFillMode.HOLLOW;
                        screen.setShapeFillMode(next);
                        showToast("填充模式：" + (next == ShapeFillMode.HOLLOW ? "空心" : "实心"));
                    }
                }, null);
                bx += hollowW + 6;
                ui.drawIconTextButton(bx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, BoxConfirmLayout.confirmLabel(w), "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        boolean ok = screen.confirmPendingShapeBuild();
                        showToast(ok ? "已确认放置区域投影" : "请先完成区域选点");
                    }
                }, null);
                bx += confirmW + 6;
                ui.drawIconTextButton(bx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, "取消", "danger", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        screen.cancelShapeBuildSession();
                        showToast("已取消当前区域选区");
                    }
                }, null);
            } else {
                final BuildShape[] shapes = { BuildShape.SQUARE, BuildShape.WALL, BuildShape.LINE, BuildShape.CYLINDER, BuildShape.CIRCLE };
                String[] sLbls = { "平面/方块", "墙面", "直线", "圆柱", "圆环" };
                int w = Math.min(maxW, hasSession ? 520 : 476);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                fBold.draw("区域形状", x + 12, y + (h - fBold.height()) * 0.5, pal.ink);
                int hollowW = w < 430 ? 50 : 62;
                int cancelW = hasSession ? (w < 430 ? 48 : 56) : 0;
                int rightReserve = hollowW + (hasSession ? (cancelW + 6) : 0) + 16;
                int availShapes = Math.max(160, w - 70 - rightReserve);
                int gapS = 4;
                int remS = availShapes - gapS * (shapes.length - 1);
                int firstW = Math.max(44, Math.min(72, remS * 26 / 100));
                int otherW = Math.max(32, (remS - firstW) / (shapes.length - 1));
                int cx = x + 70;
                BuildShape curS = controller != null ? controller.getBuildShape() : BuildShape.SQUARE;
                for (int i = 0; i < shapes.length; i++) {
                    final BuildShape bs = shapes[i];
                    final String sLbl = sLbls[i];
                    int bw = i == 0 ? firstW : otherW;
                    ui.drawIconTextButton(cx, y + 5, bw, 26, null, sLbl, curS == bs ? "on" : "ghost", mx, my, new Runnable() {
                        @Override public void run() { if (controller != null) controller.setBuildShape(bs); showToast("区域形状：" + sLbl); }
                    }, null);
                    cx += bw + gapS;
                }
                int hollowX = x + w - 8 - cancelW - (hasSession ? 6 : 0) - hollowW;
                ui.drawIconTextButton(hollowX, y + 5, hollowW, 26, null, isHollow ? "空心" : "实心", "on", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        ShapeFillMode next = isHollow ? ShapeFillMode.FILL : ShapeFillMode.HOLLOW;
                        screen.setShapeFillMode(next);
                        showToast("填充模式：" + (next == ShapeFillMode.HOLLOW ? "空心" : "实心"));
                    }
                }, null);
                if (hasSession) {
                    ui.drawIconTextButton(x + w - 8 - cancelW, y + 5, cancelW, 26, null, "取消", "danger", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            screen.cancelShapeBuildSession();
                            showToast("已取消当前区域选区");
                        }
                    }, null);
                }
            }
        } else if (activeTool == Tool.BLUEPRINT) {
            if (bpCaptureBoxMode) {
                int w = Math.min(maxW, 520);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int cancelW = 68;
                int saveW = areaBox.isReady() ? (w < 440 ? 96 : 132) : 0;
                int rightBlock = cancelW + (saveW > 0 ? saveW + 6 : 0) + 14;
                String statusLbl;
                if (areaBox.isReady()) {
                    statusLbl = "蓝图采集 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                            + " (" + areaBox.getVolume() + "格) · 滚轮调高";
                } else if (areaBox.hasCornerA()) {
                    statusLbl = "蓝图采集：已选角点 1 · 点世界选角点 2";
                } else {
                    statusLbl = "蓝图采集：左键点世界角点 1/2 · 滚轮调高度";
                }
                fBold.draw(fBold.trim(statusLbl, Math.max(80, w - rightBlock - 14)), x + 14, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                int bx = x + w - 8 - cancelW;
                ui.drawIconTextButton(bx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, "取消", "danger", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        bpCaptureBoxMode = false;
                        areaBox.reset();
                        showToast("已退出蓝图框选采集");
                    }
                }, null);
                if (saveW > 0) {
                    ui.drawIconTextButton(bx - 6 - saveW, y + 5, saveW, 26, RtsIcons.Icon.CHECK,
                            w < 440 ? "保存蓝图" : "保存蓝图 (Enter)", "primary", mx, my, new Runnable() {
                                @Override public void run() { confirmActiveAreaBox(); }
                            }, null);
                }
            } else {
                boolean hasSelBp = !selectedBpFile.isEmpty();
                boolean pinnedBp = hasSelBp && BlueprintPanel.hasPinnedPreview();
                int w = Math.min(maxW, pinnedBp ? 616 : (hasSelBp ? 554 : 504));
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                if (hasSelBp) {
                    String bpName = resolveSelectedBlueprintDisplayName();
                    int confirmW = pinnedBp ? 96 : 0;
                    int rotW = 72;
                    int clearW = 84;
                    int libW = 70;
                    int capW = 84;
                    int btnsW = (pinnedBp ? confirmW + 5 : 0) + rotW + 5 + clearW + 5 + libW + 5 + capW + 10;
                    int lblMax = Math.max(56, w - btnsW - 18);
                    String prefix = pinnedBp ? "已钉选：" : "蓝图：";
                    fBold.draw(fBold.trim(prefix + bpName, lblMax), x + 12, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                    int cx = x + w - btnsW + 2;
                    if (pinnedBp) {
                        ui.drawIconTextButton(cx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, "确认放置", "primary", mx, my, new Runnable() {
                            @Override public void run() {
                                if (BlueprintPanel.confirmPinnedPreview()) {
                                    showToast("已将蓝图加入 3D 投影队列");
                                }
                            }
                        }, null);
                        cx += confirmW + 5;
                    }
                    ui.drawIconTextButton(cx, y + 5, rotW, 26, RtsIcons.Icon.RESUME, (BlueprintPanel.getYRotationSteps() * 90) + "°", "ghost", mx, my, new Runnable() {
                        @Override public void run() { BlueprintPanel.rotateSelectedY90(); showToast("蓝图已旋转至 " + (BlueprintPanel.getYRotationSteps() * 90) + "°"); }
                    }, null);
                    cx += rotW + 5;
                    ui.drawIconTextButton(cx, y + 5, clearW, 26, RtsIcons.Icon.CLOSE, "取消蓝图", "danger", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            selectedBpFile = "";
                            BlueprintPanel.clearSelectedBlueprint();
                            showToast("已取消选中蓝图");
                        }
                    }, null);
                    cx += clearW + 5;
                    ui.drawIconTextButton(cx, y + 5, libW, 26, RtsIcons.Icon.BLUEPRINTS, "蓝图库", "blueprint".equals(activeDrawer) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override public void run() { activeDrawer = "blueprint".equals(activeDrawer) ? null : "blueprint"; }
                    }, null);
                    cx += libW + 5;
                    ui.drawIconTextButton(cx, y + 5, Math.max(68, x + w - cx - 8), 26, RtsIcons.Icon.PLUS, "收集蓝图", pinnedBp ? "ghost" : "primary", mx, my, new Runnable() {
                        @Override public void run() { startBlueprintBoxCapture(); }
                    }, null);
                } else {
                    fBold.draw("蓝图工具", x + 12, y + (h - fBold.height()) * 0.5, pal.ink);
                    int cx = x + 70;
                    ui.drawIconTextButton(cx, y + 5, 92, 26, RtsIcons.Icon.RESUME, "旋转 " + (BlueprintPanel.getYRotationSteps() * 90) + "°", "ghost", mx, my, new Runnable() {
                        @Override public void run() { BlueprintPanel.rotateSelectedY90(); showToast("蓝图已旋转至 " + (BlueprintPanel.getYRotationSteps() * 90) + "°"); }
                    }, null);
                    cx += 98;
                    ui.drawIconTextButton(cx, y + 5, 94, 26, RtsIcons.Icon.BLUEPRINTS, "蓝图库", "blueprint".equals(activeDrawer) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override public void run() { activeDrawer = "blueprint".equals(activeDrawer) ? null : "blueprint"; }
                    }, null);
                    cx += 100;
                    ui.drawIconTextButton(cx, y + 5, 102, 26, RtsIcons.Icon.PLUS, "收集蓝图", "primary", mx, my, new Runnable() {
                        @Override public void run() { startBlueprintBoxCapture(); }
                    }, null);
                    cx += 108;
                    ui.drawIconTextButton(cx, y + 5, Math.max(76, x + w - cx - 8), 26, null, "管理全部", "ghost", mx, my, new Runnable() {
                        @Override public void run() { returnToCommander(LiquidCommanderScreen.Route.BLUEPRINTS); }
                    }, null);
                }
            }
        } else if (activeTool == Tool.CULLING) {
            java.util.List<com.rtsbuilding.rtsbuilding.client.screen.culling.RtsCullingBox> cullBoxes = screen.getCullingBoxes();
            int cullCount = cullBoxes.size();
            int w = Math.min(maxW, 650);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            String modeLbl = cullSingleRevealMode ? "单格恢复" : "框选隐藏";
            int modeW = 76;
            String listLbl = "区域(" + cullCount + ")";
            int listW = Math.max(72, (int) Math.ceil(RtsTrueTypeFont.regular(12.0f).width(listLbl)) + 18);
            String restoreLbl = "全恢复";
            int restoreW = 62;
            int cancelW = (!cullSingleRevealMode && !areaBox.isIdle()) ? 52 : 0;
            int confirmW = (!cullSingleRevealMode && areaBox.isReady()) ? 88 : 0;
            int rightBlock = modeW + listW + restoreW + 10
                    + (cancelW > 0 ? cancelW + 5 : 0) + (confirmW > 0 ? confirmW + 5 : 0) + 18;
            String info;
            if (cullSingleRevealMode) {
                info = "单格恢复：左键点已隐藏方块恢复单格可见 · Shift+右键恢复整盒";
            } else if (areaBox.isReady()) {
                info = "隐藏遮蔽 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                        + " (" + areaBox.getVolume() + "格) · 滚轮调高";
            } else if (areaBox.hasCornerA()) {
                info = "隐藏遮蔽：已选角点 1 · 点世界选角点 2";
            } else {
                info = "隐藏遮蔽：左键框选隐藏 · Shift+右键恢复单个范围";
            }
            fBold.draw(fBold.trim(info, Math.max(60, w - rightBlock - 14)), x + 12, y + (h - fBold.height()) * 0.5,
                    cullSingleRevealMode ? pal.trmOk() : (areaBox.isReady() ? pal.trmWarn() : pal.ink));

            int rx = x + w - 8 - restoreW;
            ui.drawIconTextButton(rx, y + 5, restoreW, 26, null, restoreLbl, cullCount > 0 ? "danger" : "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    int cleared = screen.clearAllCullingBoxes();
                    areaBox.reset();
                    cullListOpen = false;
                    showToast(cleared > 0 ? ("已清除 " + cleared + " 个裁剪盒并恢复全部可见") : "当前无遮蔽裁剪盒，全部方块已可见");
                }
            }, null);
            rx -= (listW + 5);
            ui.drawIconTextButton(rx, y + 5, listW, 26, null, listLbl, cullListOpen ? "on" : "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    cullListOpen = !cullListOpen;
                }
            }, null);
            rx -= (modeW + 5);
            ui.drawIconTextButton(rx, y + 5, modeW, 26, null, modeLbl, cullSingleRevealMode ? "primary" : "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    cullSingleRevealMode = !cullSingleRevealMode;
                    areaBox.reset();
                    showToast(cullSingleRevealMode ? "已切换为「单格恢复」：点击被隐藏的方块即可恢复单个可见" : "已切换为「框选隐藏」");
                }
            }, null);
            if (cancelW > 0) {
                rx -= (cancelW + 5);
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, null, "取消", "ghost", mx, my, new Runnable() {
                    @Override public void run() { areaBox.reset(); showToast("已取消当前遮蔽框选"); }
                }, null);
            }
            if (confirmW > 0) {
                rx -= (confirmW + 5);
                ui.drawIconTextButton(rx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, "确认隐藏", "primary", mx, my, new Runnable() {
                    @Override public void run() { confirmActiveAreaBox(); }
                }, null);
            }

            // Expandable per-region restore popover right above the CULLING capsule (Bug #16)
            if (cullListOpen) {
                int popW = Math.min(w, 380);
                int rowH = 30;
                int shown = Math.min(cullBoxes.size(), 6);
                int popH = Math.max(58, 34 + Math.max(1, shown) * rowH + 8);
                int popX = x + w - popW;
                int popY = Math.max(12, y - popH - 8);
                recordPanel(popX, popY, popW, popH);
                LiquidGlassRenderer.drawSheetGlassSurface(popX, popY, popW, popH, 12.0, pal.trmSurface());
                RtsTrueTypeFont fCullSub = RtsTrueTypeFont.regular(11.0f);
                fBold.draw("已隐藏范围列表（单个恢复可见）", popX + 12, popY + 9, pal.ink);
                if (cullBoxes.isEmpty()) {
                    fCullSub.draw("当前无隐藏范围。", popX + 12, popY + 34, pal.muted);
                } else {
                    int listTop = popY + 30;
                    int listH = popH - 36;
                    int vis = Math.max(1, listH / rowH);
                    int scroll = ui.registerScrollRegion("cull_box_list", popX + 6, listTop, popW - 12, listH, cullBoxes.size(), vis);
                    int ry = listTop;
                    for (int i = scroll; i < cullBoxes.size() && ry + 26 <= popY + popH - 4; i++) {
                        final com.rtsbuilding.rtsbuilding.client.screen.culling.RtsCullingBox b = cullBoxes.get(i);
                        int bw = b.max().getX() - b.min().getX() + 1;
                        int bh = b.max().getY() - b.min().getY() + 1;
                        int bd = b.max().getZ() - b.min().getZ() + 1;
                        String desc = "#" + b.id() + "  " + bw + "×" + bh + "×" + bd
                                + "  (" + b.min().getX() + "," + b.min().getY() + "," + b.min().getZ() + ")";
                        ui.drawRow(popX + 8, ry, popW - 18, 26, false, false);
                        fCullSub.draw(fCullSub.trim(desc, popW - 102), popX + 14, ry + 7, pal.ink);
                        ui.drawIconTextButton(popX + popW - 84, ry + 2, 70, 22, null, "恢复可见", "primary", mx, my, new Runnable() {
                            @Override
                            public void run() {
                                if (screen.removeCullingBox(b.id())) {
                                    showToast("已恢复隐藏范围 #" + b.id() + " 可见");
                                }
                            }
                        }, null);
                        ry += rowH;
                    }
                }
            }
        } else if (activeTool == Tool.DEMOLISH) {
            if ("BOX".equals(demoMode) && !areaBox.isIdle()) {
                int w = Math.min(maxW, 536);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int cancelW = 64;
                int confirmW = areaBox.isReady() ? (w < 450 ? 96 : 134) : 0;
                int rightBlock = cancelW + (confirmW > 0 ? confirmW + 6 : 0) + 14;
                String lbl = areaBox.isReady()
                        ? ("框选拆除 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                        + " (" + areaBox.getVolume() + "格) · 滚轮调高")
                        : "框选拆除：已选角点 1 · 点世界选角点 2";
                fBold.draw(fBold.trim(lbl, Math.max(80, w - rightBlock - 14)), x + 12, y + (h - fBold.height()) * 0.5, pal.trmDanger());
                int rx = x + w - 8 - cancelW;
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, "取消", "ghost", mx, my, new Runnable() {
                    @Override public void run() { areaBox.reset(); showToast("已清空拆除框选区域"); }
                }, null);
                if (confirmW > 0) {
                    rx -= (confirmW + 6);
                    ui.drawIconTextButton(rx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK,
                            w < 450 ? "确认拆除" : "确认拆除 (Enter)", "danger", mx, my, new Runnable() {
                                @Override public void run() { confirmActiveAreaBox(); }
                            }, null);
                }
            } else {
                int w = Math.min(maxW, 560);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                fBold.draw("安全拆除", x + 12, y + (h - fBold.height()) * 0.5, pal.trmDanger());
                int cx = x + 70;
                int availD = Math.max(220, (x + w - 8) - cx);
                int dGap = 4;
                int modeCount = 5; // SINGLE | BOX | CONNECTED | INSTANT | 防3×3
                int modeW = Math.max(48, (availD - dGap * (modeCount - 1)) / modeCount);
                String[][] dm = {
                        { "SINGLE", "单格入队" },
                        { "BOX", "框选批量" },
                        { "CONNECTED", "同类连锁" },
                        { "INSTANT", "立即单拆" }
                };
                for (final String[] m : dm) {
                    ui.drawIconTextButton(cx, y + 5, modeW, 26, null, m[1], m[0].equals(demoMode) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            demoMode = m[0];
                            areaBox.reset();
                            if ("BOX".equals(demoMode)) {
                                showToast("框选批量拆除：左键选角点 1/2 · 滚轮调高度 · Enter 确认");
                            } else {
                                showToast("拆除模式：" + m[1]);
                            }
                        }
                    }, null);
                    cx += modeW + dGap;
                }
                ui.drawIconTextButton(cx, y + 5, Math.max(52, (x + w - 8) - cx), 26, null,
                        "防3×3:" + (demoSt.avoidAoETools ? "开" : "关"), demoSt.avoidAoETools ? "on" : "ghost", mx, my, new Runnable() {
                            @Override public void run() { demoApi.setAvoidAoETools(!demoSt.avoidAoETools); }
                        }, null);
            }
        } else if (activeTool == Tool.WRENCH) {
            final ForgeDirection[] dirs = { ForgeDirection.NORTH, ForgeDirection.EAST, ForgeDirection.SOUTH, ForgeDirection.WEST, ForgeDirection.UP, ForgeDirection.DOWN };
            String[] dLbls = { "北", "东", "南", "西", "上", "下" };
            int w = Math.min(maxW, 466);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            fBold.draw("格雷扳手面", x + 12, y + (h - fBold.height()) * 0.5, pal.ink);
            int actW = Math.min(140, Math.max(108, w - 322));
            int availDirs = Math.max(150, w - 82 - actW - 14);
            int dirGap = 4;
            int dirW = Math.max(22, Math.min(34, (availDirs - dirGap * (dirs.length - 1)) / dirs.length));
            int cx = x + 82;
            for (int i = 0; i < dirs.length; i++) {
                final ForgeDirection d = dirs[i];
                ui.drawIconTextButton(cx, y + 5, dirW, 26, null, dLbls[i], wrenchSide == d ? "on" : "ghost", mx, my, new Runnable() {
                    @Override public void run() { wrenchSide = d; }
                }, null);
                cx += dirW + dirGap;
            }
            ui.drawIconTextButton(cx + 2, y + 5, Math.max(96, (x + w - 8) - (cx + 2)), 26, RtsIcons.Icon.TINKERS, "连接准星方块", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 lp = RtsUiApi.world().getLookedBlockPos();
                    if (lp == null) { showToast("准星未指向线缆/管道"); return; }
                    showToast(RtsUiApi.world().wrenchConnect(lp, Collections.singletonList(wrenchSide)).message);
                }
            }, null);
        } else if (activeTool == Tool.REGION) {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null) {
                int w = Math.min(maxW, 588);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int cancelW = 114;
                int resetW = !areaBox.isIdle() ? 52 : 0;
                int saveW = areaBox.isReady() ? (w < 480 ? 96 : 146) : 0;
                int rightBlock = cancelW + (resetW > 0 ? resetW + 5 : 0) + (saveW > 0 ? saveW + 5 : 0) + 14;
                String lbl;
                if (areaBox.isReady()) {
                    lbl = "已划定 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                            + " (" + areaBox.getVolume() + "格) · 滚轮调高";
                } else if (areaBox.hasCornerA()) {
                    lbl = "划定「" + draft.label + "」· 已选角点 1，请点角点 2";
                } else {
                    lbl = "划定「" + draft.label + "」· 左键选世界角点 1 与角点 2";
                }
                fBold.draw(fBold.trim(lbl, Math.max(70, w - rightBlock - 14)), x + 12, y + (h - fBold.height()) * 0.5,
                        regionKindColor(getRegionPreviewColorKind(), pal));
                int rx = x + w - 8 - cancelW;
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, "取消并返回", "danger", mx, my, new Runnable() {
                    @Override public void run() { cancelActiveRegionDraft(); }
                }, null);
                if (resetW > 0) {
                    rx -= (resetW + 5);
                    ui.drawIconTextButton(rx, y + 5, resetW, 26, null, "重选", "ghost", mx, my, new Runnable() {
                        @Override public void run() { areaBox.reset(); showToast("已清空选区，请重新点选角点 1/2"); }
                    }, null);
                }
                if (saveW > 0) {
                    rx -= (saveW + 5);
                    ui.drawIconTextButton(rx, y + 5, saveW, 26, RtsIcons.Icon.CHECK,
                            w < 480 ? "确认保存" : "确认保存 (Enter)", "primary", mx, my, new Runnable() {
                                @Override public void run() { confirmActiveAreaBox(); }
                            }, null);
                }
            } else if (isRegionBoxMode() && !areaBox.isIdle()) {
                int w = Math.min(maxW, 588);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int jumpW = 86;
                int cancelW = 56;
                int saveW = areaBox.isReady() ? (w < 480 ? 96 : 146) : 0;
                int rightBlock = jumpW + 5 + cancelW + (saveW > 0 ? saveW + 5 : 0) + 14;
                String kName = formatRegionKindShort(regionKind, regionLineMode);
                String lbl = areaBox.isReady()
                        ? (kName + " " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                        + " (" + areaBox.getVolume() + "格) · 滚轮调高")
                        : (kName + "：已选角点 1 · 点世界选角点 2");
                fBold.draw(fBold.trim(lbl, Math.max(70, w - rightBlock - 14)), x + 12, y + (h - fBold.height()) * 0.5,
                        regionKindColor(regionKind, pal));
                int rx = x + w - 8 - jumpW;
                final boolean isLineKind = "line".equals(regionKind);
                ui.drawIconTextButton(rx, y + 5, jumpW, 26, null, isLineKind ? "去产线页" : "去名单页", "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (isLineKind) returnToCommander(LiquidCommanderScreen.Route.LINES);
                        else returnToCommanderStorageLists();
                    }
                }, null);
                rx -= (cancelW + 5);
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, null, "取消", "danger", mx, my, new Runnable() {
                    @Override public void run() { areaBox.reset(); showToast("已清空当前区域框选"); }
                }, null);
                if (saveW > 0) {
                    rx -= (saveW + 5);
                    ui.drawIconTextButton(rx, y + 5, saveW, 26, RtsIcons.Icon.CHECK,
                            w < 480 ? "确认保存" : "确认保存 (Enter)", "primary", mx, my, new Runnable() {
                                @Override public void run() { confirmActiveAreaBox(); }
                            }, null);
                }
            } else {
                int w = Math.min(maxW, 588);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                final boolean isLineKind = "line".equals(regionKind);
                int jumpW = w < 480 ? 64 : 84;
                int modeBtnW = w < 480 ? 68 : 82;
                int rightReserve = jumpW + 4 + modeBtnW + 12;
                int rkGap = 4;
                int availRks = Math.max(180, w - 16 - rightReserve);
                int rkW = Math.max(44, (availRks - rkGap * 3) / 4);
                int cx = x + 8;
                String[][] rks = {
                        { "whitelist", "白名单" },
                        { "blacklist", "黑名单" },
                        { "passive", "被动保护" },
                        { "line", "产线区域" }
                };
                for (final String[] rk : rks) {
                    ui.drawIconTextButton(cx, y + 5, rkW, 26, null, rk[1], rk[0].equals(regionKind) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            regionKind = rk[0];
                            areaBox.reset();
                            if ("line".equals(regionKind)) {
                                regionMode = "BOX";
                                showToast("产线区域 (" + LiquidCommanderPages.formatLineModeLabel(regionLineMode) + ")：左键选角点 1/2 · 滚轮调高");
                            } else {
                                showToast("3D 区域目标：" + rk[1] + ("BOX".equals(regionMode) ? "（框选区域）" : "（单格切换）"));
                            }
                        }
                    }, null);
                    cx += rkW + rkGap;
                }
                int modeX = x + w - 8 - jumpW - 4 - modeBtnW;
                if (isLineKind) {
                    String lmLbl = regionLineMode == ProductionLine.Mode.BLACK_BOX ? "黑箱外包"
                            : (regionLineMode == ProductionLine.Mode.SINGLE_MACHINE_PROXY ? "单机代理" : "被动产线");
                    ui.drawIconTextButton(modeX, y + 5, modeBtnW, 26, null, lmLbl, "primary", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (regionLineMode == ProductionLine.Mode.PASSIVE) regionLineMode = ProductionLine.Mode.BLACK_BOX;
                            else if (regionLineMode == ProductionLine.Mode.BLACK_BOX) regionLineMode = ProductionLine.Mode.SINGLE_MACHINE_PROXY;
                            else regionLineMode = ProductionLine.Mode.PASSIVE;
                            showToast("产线模式已切换：" + LiquidCommanderPages.formatLineModeLabel(regionLineMode));
                        }
                    }, null);
                } else {
                    boolean isBox = "BOX".equals(regionMode);
                    ui.drawIconTextButton(modeX, y + 5, modeBtnW, 26, null, isBox ? "框选区域" : "单格切换", isBox ? "primary" : "on", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            regionMode = "BOX".equals(regionMode) ? "SINGLE" : "BOX";
                            areaBox.reset();
                            showToast("BOX".equals(regionMode)
                                    ? "框选区域模式：左键点世界角点 1/2 · 滚轮调高度 · Enter 保存"
                                    : "单格切换模式：点击世界方块立即切换名单");
                        }
                    }, null);
                }
                ui.drawIconTextButton(x + w - 8 - jumpW, y + 5, jumpW, 26, null, isLineKind ? "去产线页" : "去名单页", "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (isLineKind) returnToCommander(LiquidCommanderScreen.Route.LINES);
                        else returnToCommanderStorageLists();
                    }
                }, null);
            }
        } else {
            int w = Math.min(maxW, 404);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            fBold.draw("寻路与交互", x + 14, y + (h - fBold.height()) * 0.5, pal.ink);
            ui.drawIconTextButton(x + 88, y + 5, 114, 26, RtsIcons.Icon.WORLD, "Baritone 寻路", "walk".equals(navAction) ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() { navAction = "walk"; }
            }, null);
            ui.drawIconTextButton(x + 208, y + 5, 86, 26, null, "右键交互", "use".equals(navAction) ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() { navAction = "use"; }
            }, null);
            ui.drawIconTextButton(x + 300, y + 5, Math.max(76, x + w - (x + 300) - 8), 26, RtsIcons.Icon.PLAY, "执行准星", "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    WorldNavUiApi wn = RtsUiApi.world();
                    BlockPos3 lp = wn.getLookedBlockPos();
                    if (lp == null) { showToast("准星未指向方块"); return; }
                    executeNavToolAction(wn, lp);
                }
            }, null);
        }
    }

    private String resolveSelectedBlueprintDisplayName() {
        for (BlueprintPanel.BlueprintSummary bp : cachedBlueprints) {
            if (bp.fileName.equals(selectedBpFile)) {
                return bp.name;
            }
        }
        return selectedBpFile;
    }

    private static String formatRegionKindShort(String kind, ProductionLine.Mode lineMode) {
        if ("blacklist".equals(kind)) return "黑名单区";
        if ("passive".equals(kind)) return "被动保护区";
        if ("line".equals(kind)) return "产线(" + LiquidCommanderPages.formatLineModeLabel(lineMode) + ")";
        return "白名单区";
    }

    private void confirmActiveAreaBox() {
        if (!areaBox.isReady()) {
            showToast("请先在世界选定角点 1 与角点 2");
            return;
        }
        int minX = areaBox.getMinX(), minY = areaBox.getMinY(), minZ = areaBox.getMinZ();
        int maxX = areaBox.getMaxX(), maxY = areaBox.getMaxY(), maxZ = areaBox.getMaxZ();
        BlockPos3 pMin = new BlockPos3(minX, minY, minZ);
        BlockPos3 pMax = new BlockPos3(maxX, maxY, maxZ);
        String sizeDesc = areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth();

        if (activeTool == Tool.DEMOLISH && "BOX".equals(demoMode)) {
            UiActionResult res = RtsUiApi.demolition().addBox(pMin, pMax);
            areaBox.reset();
            invalidateHudDataCaches();
            showToast(res.message);
            return;
        }
        if (activeTool == Tool.BLUEPRINT && bpCaptureBoxMode) {
            boolean ok = BlueprintPanel.startSaveCapturedBox(minX, minY, minZ, maxX, maxY, maxZ);
            if (ok) {
                bpCaptureBoxMode = false;
                areaBox.reset();
                showToast("已选定蓝图区域 " + sizeDesc + "，请在弹窗输入名称保存");
            } else {
                showToast("选区内无可采集方块或正在保存其他蓝图");
            }
            return;
        }
        if (activeTool == Tool.CULLING) {
            boolean ok = screen != null && screen.addCullingBox(minX, minY, minZ, maxX, maxY, maxZ);
            areaBox.reset();
            showToast(ok ? ("已隐藏遮蔽区域 " + sizeDesc + "（共 " + screen.getActiveCullingBoxCount() + " 个裁剪盒）")
                    : "无法添加遮蔽裁剪盒");
            return;
        }
        if (activeTool == Tool.REGION) {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null) {
                String retRoute = draft.returnRouteName;
                UiActionResult res = RegionDrawDraft.commitActive(pMin, pMax);
                areaBox.reset();
                String msg = (res != null && res.message != null && !res.message.isEmpty())
                        ? res.message : ("已保存 3D 区域 (" + sizeDesc + ")");
                postGlobalToast(msg);
                returnFromRegionDraft(retRoute);
                return;
            }
            if ("line".equals(regionKind)) {
                String nm = "3D 产线 #" + (RtsUiApi.lines().getAllLines().size() + 1);
                UiActionResult res = RtsUiApi.lines().createLineInRegion(nm, regionLineMode, pMin, pMax);
                areaBox.reset();
                showToast((res != null && res.message != null && !res.message.isEmpty())
                        ? res.message : ("已创建 3D 产线区域：" + nm + " (" + sizeDesc + ")"));
            } else if ("blacklist".equals(regionKind)) {
                String nm = "3D 黑名单区 #" + (RtsUiApi.storage().getConfig().blacklistRegions.size() + 1);
                RtsUiApi.storage().addBlacklistRegion(nm, pMin, pMax);
                areaBox.reset();
                showToast("已保存黑名单区域：" + nm + " (" + sizeDesc + ")");
            } else if ("passive".equals(regionKind)) {
                String nm = "3D 被动保护区 #" + (RtsUiApi.storage().getPassiveBlockedRegions().size() + 1);
                RtsUiApi.storage().addPassiveRegion(nm, pMin, pMax);
                areaBox.reset();
                showToast("已保存被动保护区域：" + nm + " (" + sizeDesc + ")");
            } else {
                String nm = "3D 白名单区 #" + (RtsUiApi.storage().getConfig().whitelistRegions.size() + 1);
                RtsUiApi.storage().addWhitelistRegion(nm, pMin, pMax);
                areaBox.reset();
                showToast("已保存白名单区域：" + nm + " (" + sizeDesc + ")");
            }
        }
    }

    private void cancelActiveRegionDraft() {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        String ret = draft != null ? draft.returnRouteName : "STORAGE";
        areaBox.reset();
        RegionDrawDraft.clear();
        postGlobalToast("已取消 3D 区域划定");
        returnFromRegionDraft(ret);
    }

    private void returnFromRegionDraft(String returnRouteName) {
        if ("LINES".equalsIgnoreCase(returnRouteName)) {
            returnToCommander(LiquidCommanderScreen.Route.LINES);
        } else {
            returnToCommanderStorageLists();
        }
    }

    private void returnToCommanderStorageLists() {
        if (controller != null && controller.isEnabled()) {
            controller.setLocalCameraEnabled(false, false);
        }
        LiquidCommanderScreen next = new LiquidCommanderScreen(LiquidCommanderScreen.Route.STORAGE);
        next.openStorageSubTab("lists");
        Minecraft.getMinecraft().displayGuiScreen(next);
    }

    private void executeNavToolAction(WorldNavUiApi wn, BlockPos3 pos) {
        if ("use".equals(navAction)) {
            ItemStack st = hotbar[hotbarIdx].stack;
            if (st == null) {
                Minecraft mc = Minecraft.getMinecraft();
                if (mc != null && mc.thePlayer != null) st = mc.thePlayer.getHeldItem();
            }
            ItemKey key = st != null ? ItemKeyAdapter.fromStack(st) : null;
            if (key == null) {
                showToast("请先在热键槽或主手选择要交互使用的物品");
                return;
            }
            showToast(wn.useItemOnBlock(pos, key, 1, ForgeDirection.UP).message);
        } else {
            showToast(wn.walkTo(pos, 1).message);
        }
    }

    private void drawCapsuleBg(int x, int y, int w, int h, RtsTheme.Palette pal) {
        recordPanel(x, y, w, h);
        int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.94f : 0.98f);
        LiquidGlassRenderer.drawSdfPanel(x, y, w, h, 10.0, bg, bg, pal.trmHairline(), 1.0f,
                pal.dark ? 0.44f : 0.16f, 16.0f, 5.0f, 0f, -1f);
    }

    private static final ForgeDirection[] CARDINAL_FACINGS = {
            ForgeDirection.NORTH, ForgeDirection.EAST, ForgeDirection.SOUTH, ForgeDirection.WEST
    };

    private List<LiquidWidgets.MenuOption> getOrBuildFacingMenuOptions(final ProjectionUiApi projApi,
                                                                       ForgeDirection currentFacing) {
        if (cachedFacingMenuOpts != null && cachedFacingMenuDir == currentFacing) {
            return cachedFacingMenuOpts;
        }
        List<LiquidWidgets.MenuOption> built = new ArrayList<>(CARDINAL_FACINGS.length);
        for (final ForgeDirection fd : CARDINAL_FACINGS) {
            built.add(new LiquidWidgets.MenuOption(
                    ProjectionManager.facingLabel(fd), "", RtsIcons.Icon.WORLD,
                    currentFacing == fd, false, false,
                    new Runnable() {
                        @Override
                        public void run() {
                            ui.closePopup();
                            projApi.setPlacementFacing(fd);
                            invalidateHudDataCaches();
                            showToast("建筑朝向：" + ProjectionManager.facingLabel(fd));
                        }
                    }));
        }
        cachedFacingMenuDir = currentFacing;
        cachedFacingMenuOpts = built;
        return built;
    }

    // ======================== 5. Bottom-Center 6-Slot Hotbar + Control Dock ========================

    private void renderBottomDock(Minecraft mc, FontRenderer fr, int leftEdge, int rightEdge, int centerMidX,
                                  int y, int h, int mx, int my, RtsTheme.Palette pal,
                                  final ProjectionUiApi projApi, final ProjectionUiApi.ProjectionStatusSnapshot projSt) {
        int centerW = rightEdge - leftEdge;
        boolean compact = centerW < 760;
        int slotSz = compact ? 36 : 40;
        int slotGap = compact ? 4 : 5;
        int slotsW = 6 * slotSz + 5 * slotGap;

        int facW = compact ? 86 : 94;
        int projW = compact ? 64 : 68;
        int autoW = compact ? 82 : 88;
        int ae2W = compact ? 68 : 72;
        int stopW = compact ? 66 : 70;
        int ctlGap = compact ? 4 : 5;
        int divPad = compact ? 8 : 10;
        int controlsW = facW + ctlGap + projW + ctlGap + autoW + ctlGap + ae2W + ctlGap + stopW;
        int totalW = 10 + slotsW + divPad + 1 + divPad + controlsW + 10;
        int x = centerMidX - totalW / 2;
        if (x < leftEdge + 6) x = leftEdge + 6;

        recordPanel(x, y, totalW, h);
        int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.96f : 0.99f);
        LiquidGlassRenderer.drawSdfPanel(x, y, totalW, h, 12.0, bg, bg, pal.trmHairline(), 1.0f,
                pal.dark ? 0.52f : 0.20f, 20.0f, 7.0f, 0f, -1f);

        // 6 Hotbar Slots (Left-Click selects slot, Right-Click with empty cursor clears slot!)
        int sx = x + 10;
        int sy = y + (h - slotSz) / 2;
        RtsTrueTypeFont fNum = RtsTrueTypeFont.mono(9.5f, true);
        RtsTrueTypeFont fTiny = RtsTrueTypeFont.bold(8.5f);
        int itemPad = Math.max(5, (slotSz - 24) / 2);
        for (int i = 0; i < hotbar.length; i++) {
            final int idx = i;
            HotbarSlot slot = hotbar[i];
            boolean active = i == hotbarIdx;
            boolean hov = mx >= sx && mx < sx + slotSz && my >= sy && my < sy + slotSz;
            int sBg = active ? pal.trmAccentSoft() : (hov ? pal.trmInkHover() : pal.trmWorkspaceBg());
            int sEdge = active ? pal.accent : pal.trmHairline();
            LiquidGlassRenderer.drawSdfPanel(sx, sy, slotSz, slotSz, 8.0, sBg, sBg, sEdge, active ? 1.5f : 1.0f, 0f, 0f, 0f, 0f, -1f);
            fNum.draw(String.valueOf(i + 1), sx + 4, sy + 2, active ? pal.trmAccentText() : pal.muted);
            if (slot.stack != null) {
                LiquidWidgets.drawItemStack(mc, fr, slot.stack, sx + itemPad, sy + itemPad + 1);
                if (slot.multiblock) {
                    LiquidGlassRenderer.drawRoundedRect(sx + slotSz - 20, sy + 2, 18, 10, 3.0, pal.trmWarn());
                    fTiny.drawCentered("全息", sx + slotSz - 11, sy + 2, pal.dark ? 0xFF14181F : 0xFFFFFFFF);
                }
            } else {
                RtsTrueTypeFont.regular(11.0f).drawCentered("·", sx + slotSz * 0.5, sy + slotSz * 0.35, pal.muted);
            }
            ui.addHit(sx, sy, slotSz, slotSz, new Runnable() {
                @Override public void run() { applyHotbarSlot(idx); }
            }, new Runnable() {
                @Override public void run() {
                    Minecraft mcCur = Minecraft.getMinecraft();
                    boolean cursorHasHeldItem = mcCur != null && mcCur.thePlayer != null
                            && mcCur.thePlayer.inventory != null
                            && mcCur.thePlayer.inventory.getItemStack() != null;
                    if (HudLogic.shouldClearHotbarSlotOnRightClick(1, cursorHasHeldItem)) {
                        boolean hadItem = hotbar[idx].stack != null;
                        setSlotStack(idx, null);
                        showToast(hadItem ? ("已清空热键槽 [" + (idx + 1) + "]") : ("热键槽 [" + (idx + 1) + "] 已为空"));
                    }
                }
            });
            sx += slotSz + slotGap;
        }

        // Hairline divider
        int divX = x + 10 + slotsW + divPad;
        LiquidGlassRenderer.drawRoundedRect(divX, y + 12, 1.0, h - 24, 0.5, pal.trmHairline());

        // Control pills
        int cx = divX + divPad + 1;
        int by = y + (h - 32) / 2;

        // Facing Selector (opens upward TRM N/E/S/W menu; zero allocation when popup is closed!)
        String facLbl = ProjectionManager.facingLabel(projSt.placementFacing);
        List<LiquidWidgets.MenuOption> facOpts = ui.isPopupOpen("b3d_facing")
                ? getOrBuildFacingMenuOptions(projApi, projSt.placementFacing)
                : Collections.<LiquidWidgets.MenuOption>emptyList();
        ui.drawMenuTrigger("b3d_facing", cx, by, facW, 32, RtsIcons.Icon.WORLD, facLbl,
                false, true, false, "建筑朝向", "R 旋转", new Runnable() {
                    @Override public void run() {
                        projApi.rotatePlacementFacing(1);
                        invalidateHudDataCaches();
                    }
                }, facOpts, mx, my, new Runnable() {
                    @Override public void run() {
                        projApi.rotatePlacementFacing(1);
                        invalidateHudDataCaches();
                    }
                });
        cx += facW + ctlGap;

        ui.drawIconTextButton(cx, by, projW, 32, null, "投影:" + (projSt.projectionModeEnabled ? "开" : "关"),
                projSt.projectionModeEnabled ? "primary" : "ghost", mx, my, new Runnable() {
                    @Override public void run() {
                        boolean on = projApi.toggleProjectionMode();
                        invalidateHudDataCaches();
                        showToast("幽灵投影：" + (on ? "已开启" : "已隐藏"));
                    }
                }, null);
        cx += projW + ctlGap;

        ui.drawIconTextButton(cx, by, autoW, 32, RtsIcons.Icon.BOLT, "自建:" + (projSt.autoBuildEnabled ? "开" : "关"),
                projSt.autoBuildEnabled ? "primary" : "ghost", mx, my, new Runnable() {
                    @Override public void run() {
                        boolean on = projApi.toggleAutoBuild();
                        invalidateHudDataCaches();
                        showToast("自动建造：" + (on ? "已开启" : "已暂停"));
                    }
                }, null);
        cx += autoW + ctlGap;

        ui.drawIconTextButton(cx, by, ae2W, 32, null, "AE2直拉", projSt.useAe2DirectPickBlock ? "on" : "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                boolean next = !projSt.useAe2DirectPickBlock;
                projApi.setUseAe2DirectPickBlock(next);
                invalidateHudDataCaches();
                showToast("AE2 无线直拉：" + (next ? "已开启" : "已关闭"));
            }
        }, null);
        cx += ae2W + ctlGap;

        ui.drawIconTextButton(cx, by, stopW, 32, RtsIcons.Icon.STOP, "急停", "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                RtsUiApi.get().stopAll(true);
                projApi.setAutoBuildEnabled(false);
                RtsUiApi.demolition().setAutoDemolishEnabled(false);
                invalidateHudDataCaches();
                MuoniumIslandBridge.publishNotice("一键急停", "3D 自动建造与拆除已全部停止", "err");
                showToast("已紧急停止所有自动建造与拆除");
            }
        }, null);
    }

    private void returnToCommander(LiquidCommanderScreen.Route targetRoute) {
        if (controller != null && controller.isEnabled()) {
            controller.setLocalCameraEnabled(false, false);
        }
        Minecraft.getMinecraft().displayGuiScreen(new LiquidCommanderScreen(targetRoute));
    }

    // ======================== Input Routing (MC GUI -> Hi-DPI CSS) ========================

    public boolean mouseClicked(int mcMouseX, int mcMouseY, int button) {
        if (screen == null) return false;
        Minecraft mc = screen.getMinecraft();
        if (mc == null) return false;
        UiScaleFrame.update(mc);
        int vmx = UiScaleFrame.fromMcGuiX(mcMouseX, screen.width);
        int vmy = UiScaleFrame.fromMcGuiY(mcMouseY, screen.height);

        if (ui.handleMouseClicked(vmx, vmy, button)) {
            NeiBridge.clearNeiTextFocus();
            invalidateHudDataCaches();
            return true;
        }
        if (containsMc(mcMouseX, mcMouseY)) {
            return true;
        }
        if ((button == 0 || button == 1) && screen.isWorldArea(mcMouseX, mcMouseY)) {
            // Bug #16: Single-region restore (Shift+Right-Click on any culling box) & single-block reveal mode
            if (activeTool == Tool.CULLING) {
                if (button == 1 && net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) {
                    com.rtsbuilding.rtsbuilding.client.screen.culling.RtsCullingBox picked = screen.pickCullingBoxAtCursor();
                    if (picked != null && screen.removeCullingBox(picked.id())) {
                        showToast("已恢复隐藏范围 #" + picked.id() + " 可见");
                        return true;
                    }
                    showToast("准星未指向任何隐藏范围");
                    return true;
                }
                if (cullSingleRevealMode && button == 0) {
                    com.rtsbuilding.rtsbuilding.platform.math.BlockPos revealed = screen.revealCulledBlockAtCursor();
                    if (revealed != null) {
                        showToast("已恢复单格可见 (" + revealed.getX() + ", " + revealed.getY() + ", " + revealed.getZ() + ")");
                    } else {
                        showToast("准星位置未被隐藏（请指向已隐藏区域内的方块）");
                    }
                    return true;
                }
            }
            // Unified 3D Box Selection for DEMOLISH(BOX), BLUEPRINT(capture), CULLING, and REGION(BOX/draft):
            // Left-Click (button == 0) sets Corner 1 / Corner 2; Right-Click (button == 1) cancels active box!
            if (isAreaBoxModeActive()) {
                if (button == 1) {
                    if (areaBox.cancelOnRightClick(button)) {
                        showToast("已取消当前框选");
                    }
                    return true;
                }
                RayTraceResult hit = screen.pickBlockHit();
                if (hit != null && hit.getBlockPos() != null) {
                    int bx = hit.getBlockPos().getX();
                    int by = hit.getBlockPos().getY();
                    int bz = hit.getBlockPos().getZ();
                    if (areaBox.isIdle() || areaBox.isReady()) {
                        areaBox.setCornerA(bx, by, bz);
                        showToast("已选定角点 1 (" + bx + ", " + by + ", " + bz + ") · 再点世界选角点 2 · 右键取消");
                    } else {
                        areaBox.setCornerB(bx, by, bz);
                        showToast("选区就绪 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                + " (" + areaBox.getVolume() + "格) · 滚轮调高 (Shift调底 · Alt±4) · Enter确认 · 右键取消");
                    }
                } else {
                    showToast("请将准星对准实体方块再点击选定角点");
                }
                return true;
            }
            // Specialized non-placement single-block tools (DEMOLISH / WRENCH / REGION single / NAV)
            if (activeTool == Tool.DEMOLISH || activeTool == Tool.WRENCH || activeTool == Tool.REGION || activeTool == Tool.NAV) {
                RayTraceResult hit = screen.pickBlockHit();
                if (hit != null && hit.getBlockPos() != null) {
                    BlockPos3 pos = new BlockPos3(hit.getBlockPos().getX(), hit.getBlockPos().getY(), hit.getBlockPos().getZ());
                    if (activeTool == Tool.DEMOLISH) {
                        DemolitionUiApi d = RtsUiApi.demolition();
                        if (HudLogic.shouldUnmarkDemolishOnRightClick(button, activeTool.name(), false)) {
                            showToast(d.removeTarget(pos).message);
                        } else if ("CONNECTED".equals(demoMode)) {
                            showToast(d.addConnectedSameBlock(pos, 64).message);
                        } else if ("INSTANT".equals(demoMode)) {
                            showToast(d.mineSingleBlockNow(pos).message);
                        } else {
                            showToast(d.addBlock(pos).message);
                        }
                        invalidateHudDataCaches();
                    } else if (activeTool == Tool.WRENCH) {
                        showToast(RtsUiApi.world().wrenchConnect(pos, Collections.singletonList(wrenchSide)).message);
                    } else if (activeTool == Tool.REGION) {
                        StorageUiApi st = RtsUiApi.storage();
                        if ("blacklist".equals(regionKind)) {
                            boolean added = st.toggleBlacklistBlock(pos);
                            showToast((added ? "已加入存储黑名单：" : "已移出存储黑名单：") + pos);
                        } else if ("passive".equals(regionKind)) {
                            boolean added = st.togglePassiveBlock(pos);
                            showToast((added ? "已加入被动保护黑名单：" : "已移出被动保护黑名单：") + pos);
                        } else {
                            boolean added = st.toggleWhitelistBlock(pos);
                            showToast((added ? "已加入存储白名单：" : "已移出存储白名单：") + pos);
                        }
                    } else if (activeTool == Tool.NAV) {
                        executeNavToolAction(RtsUiApi.world(), pos);
                    }
                }
                return true;
            }
        }
        return false;
    }

    public boolean mouseDragged(int mcMouseX) {
        if (screen == null || screen.getMinecraft() == null) return false;
        UiScaleFrame.update(screen.getMinecraft());
        ui.handleMouseDragged(UiScaleFrame.fromMcGuiX(mcMouseX, screen.width));
        return overlays.isOpen();
    }

    public void mouseReleased() {
        ui.handleMouseReleased();
    }

    public boolean mouseScrolled(double mcMouseX, double mcMouseY, double scrollY) {
        if (screen == null || screen.getMinecraft() == null || scrollY == 0.0D) return false;
        int wheel = (int) Math.round(scrollY * 120.0D);
        if (wheel == 0) {
            wheel = scrollY > 0.0D ? 120 : -120;
        }
        if (overlays.isOpen()) {
            overlays.scroll(wheel);
            return true;
        }
        UiScaleFrame.update(screen.getMinecraft());
        int vmx = UiScaleFrame.fromMcGuiX((int) Math.round(mcMouseX), screen.width);
        int vmy = UiScaleFrame.fromMcGuiY((int) Math.round(mcMouseY), screen.height);
        if (ui.handleMouseWheel(vmx, vmy, wheel)) {
            return true;
        }
        if (containsMc(mcMouseX, mcMouseY)) {
            return true;
        }
        if (!screen.isWorldArea((int) mcMouseX, (int) mcMouseY)) {
            return false;
        }
        if (HudLogic.shouldAdjustAreaBoxWheel(
                false, false, false, true, isAreaBoxModeActive(), areaBox.isReady())) {
            boolean adjustBottom = false;
            boolean altDown = false;
            try {
                adjustBottom = GuiScreen.isShiftKeyDown();
                altDown = Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
            } catch (Throwable ignored) {}
            if (areaBox.adjustHeightFromScroll(scrollY, adjustBottom, altDown)) {
                showToast((adjustBottom ? ("底面 Y=" + areaBox.getMinY()) : ("顶面 Y=" + areaBox.getMaxY()))
                        + " · 尺寸 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                        + " (" + areaBox.getVolume() + "格)");
            }
            return true;
        }
        return false;
    }

    public boolean keyTyped(char typedChar, int keyCode) {
        if (overlays.handleKeyTyped(ui, typedChar, keyCode, new Consumer<String>() {
            @Override public void accept(String s) { showToast(s); }
        })) {
            return true;
        }
        if (ui.handleKeyTyped(typedChar, keyCode)) return true;

        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            if (hasPinnedMultiblock()) {
                confirmPinnedMultiblock(Minecraft.getMinecraft());
                return true;
            }
            if (isAreaBoxModeActive()) {
                confirmActiveAreaBox();
                return true;
            }
            if (activeTool == Tool.BLUEPRINT && BlueprintPanel.hasSelectedBlueprint() && BlueprintPanel.hasPinnedPreview()) {
                if (BlueprintPanel.confirmPinnedPreview()) {
                    invalidateHudDataCaches();
                    showToast("已将蓝图加入 3D 投影队列");
                }
                return true;
            }
        }
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (ui.handleEscape()) return true;
            if (overlays.isOpen()) { overlays.close(ui); return true; }
            if (activeDrawer != null) {
                activeDrawer = null;
                projClearGuard.disarm();
                demoClearGuard.disarm();
                return true;
            }
            if (hasPinnedMultiblock()) {
                cancelPinnedMultiblock();
                showToast("已取消多方块整机预览");
                return true;
            }
            if (isAreaBoxModeActive() && !areaBox.isIdle()) {
                areaBox.reset();
                showToast("已清空当前 3D 框选区域");
                return true;
            }
            if (bpCaptureBoxMode || BlueprintPanel.isCaptureModeActive()) {
                bpCaptureBoxMode = false;
                areaBox.reset();
                if (BlueprintPanel.isCaptureModeActive()) BlueprintPanel.cancelCaptureFromClick();
                showToast("已退出蓝图收集模式");
                return true;
            }
            if (!selectedBpFile.isEmpty() || !getSelectedBlueprintFileSafe().isEmpty()) {
                selectedBpFile = "";
                BlueprintPanel.clearSelectedBlueprint();
                showToast("已取消选中蓝图");
                return true;
            }
            if (RegionDrawDraft.getActive() != null) {
                cancelActiveRegionDraft();
                return true;
            }
            return false; // Let BuilderScreen exit cleanly
        }
        if (overlays.isOpen()) return true;

        // 1-6 hotbar quick switching (only when no text input is focused)
        if (keyCode >= Keyboard.KEY_1 && keyCode <= Keyboard.KEY_6) {
            cancelPinnedMultiblock();
            applyHotbarSlot(keyCode - Keyboard.KEY_1);
            return true;
        }
        // Ctrl+Z unified undo across Projection & Demolition
        if (keyCode == Keyboard.KEY_Z && GuiScreen.isCtrlKeyDown()) {
            performUnifiedUndo();
            return true;
        }
        // Ctrl+[ / Ctrl+] toggles TRM Dark / Light (plain [ / ] stays bound to BuilderScreen camera speed!)
        if (HudLogic.shouldCycleThemeOnBracketKey(typedChar, keyCode, GuiScreen.isCtrlKeyDown())) {
            RtsTheme.ThemeDef next = RtsTheme.cycle(HudLogic.themeCycleDirection(typedChar, keyCode));
            showToast("已切换主题：" + next.shortName);
            return true;
        }
        return false;
    }
}
