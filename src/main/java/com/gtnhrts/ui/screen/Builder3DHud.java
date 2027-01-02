package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.DemolitionUiApi;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.MachineIoDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.WorldNavUiApi;
import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.building.projection.GhostProjection;
import com.gtnhrts.building.projection.MultiblockStructureExtractor;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.projection.RtsPlannerLinePanel;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.gtnhrts.building.topdown.client.screen.quickbuild.BuildShape;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.building.topdown.common.shape.model.ShapeFillMode;
import com.gtnhrts.building.topdown.client.rendering.util.RtsCursorRay;
import com.gtnhrts.building.topdown.platform.math.EnumFacing;
import com.gtnhrts.building.topdown.platform.math.RayTraceResult;
import com.gtnhrts.building.topdown.platform.registry.RtsRegistries;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.island.IslandObstacles;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.glass.UiPrewarmer;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.planner.UnifiedCommandDock;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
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
 * 俯视建造工具。所有命中框都使用 UiScaleFrame 坐标，鼠标在面板内时不操作世界。
 */
public final class Builder3DHud {

    public enum Tool {
        SINGLE(RtsIcons.Icon.PROJECTION, "投影", "Place",
                "放置方块或预览多方块结构", "Place a block or preview a multiblock"),
        BOX(RtsIcons.Icon.SHAPE_SURFACE, "铺设", "Fill",
                "铺设平面、直线、墙面或圆柱", "Fill a plane, line, wall or cylinder"),
        BLUEPRINT(RtsIcons.Icon.BLUEPRINTS, "蓝图", "Blueprints",
                "放置蓝图或框选建筑保存", "Place a blueprint or capture a build"),
        CULLING(RtsIcons.Icon.CULL, "隐藏方块", "Visibility",
                "框选隐藏，Shift + 右键恢复整片", "Select to hide. Shift + right-click to restore"),
        DEMOLISH(RtsIcons.Icon.DEMOLISH, "拆除", "Demolish",
                "标记单个方块或框选拆除范围", "Mark blocks or select a demolition area"),
        WRENCH(RtsIcons.Icon.WRENCH, "扳手", "Wrench",
                "选择连接面，再点管道或线缆", "Select a face, then a pipe or cable"),
        REGION(RtsIcons.Icon.REGION, "划区", "Regions",
                "拉黑设备或解除拉黑，划定产线和保护区", "Blacklist or unblock devices, mark lines and protected areas"),
        NAV(RtsIcons.Icon.NAVIGATE, "导航", "Navigate",
                "前往目标位置或使用方块", "Walk to a destination or use a block");

        public final RtsIcons.Icon icon;
        public final String title;
        public final String titleEn;
        public final String desc;
        public final String descEn;

        Tool(RtsIcons.Icon icon, String title, String titleEn, String desc, String descEn) {
            this.icon = icon;
            this.title = title;
            this.titleEn = titleEn;
            this.desc = desc;
            this.descEn = descEn;
        }

        public String title() {
            return RtsI18n.zhEn(title, titleEn);
        }

        public String desc() {
            return RtsI18n.zhEn(desc, descEn);
        }
    }

    /** 线程安全的纯 Java HUD 提示信箱（零 {@code net.minecraft.*} / LWJGL 引用，便于无头测试）。 */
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

    /** 面向 3D HUD 快捷栏、工具状态与区域颜色路由的纯 Java 无头安全判定方法集。 */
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

        /** 要求按住 Ctrl 修饰键才响应 '[' / ']' 切换主题，防止裸按 '[' / ']' 劫持 BuilderScreen 相机移速调节。 */
        public static boolean shouldCycleThemeOnBracketKey(char typedChar, int keyCode, boolean ctrlDown) {
            if (!ctrlDown) return false;
            // LWJGL KEY_LBRACKET = 26, KEY_RBRACKET = 27
            return typedChar == '[' || typedChar == ']' || keyCode == 26 || keyCode == 27;
        }

        public static int themeCycleDirection(char typedChar, int keyCode) {
            return (typedChar == '[' || keyCode == 26) ? -1 : 1;
        }

        /** 为 3D 建造器投影队列抽屉格式化精炼的状态与失败原因文案。 */
        public static String formatProjectionStatusLine(String posText,
                                                        String facingLabel,
                                                        String statusName,
                                                        String statusDetail) {
            String safePos = posText != null ? posText : "";
            String safeFacing = (facingLabel != null && !facingLabel.isEmpty())
                    ? facingLabel : RtsI18n.zhEn("自动", "Auto");
            String detail = statusDetail != null ? statusDetail.trim() : "";
            String st = statusName != null ? statusName : "PENDING";
            if ("FAILED".equals(st)) {
                String reason = detail.isEmpty() ? RtsI18n.zhEn("缺少支撑或原料", "Missing support or items") : detail;
                return RtsI18n.zhEn("失败: ", "Failed: ") + reason + (safePos.isEmpty() ? "" : (" · " + safePos));
            }
            String badge;
            switch (st) {
                case "CRAFTING":
                    badge = detail.isEmpty() ? RtsI18n.zhEn("合成中", "Crafting") : (RtsI18n.zhEn("合成: ", "Craft: ") + detail);
                    break;
                case "FETCHING":
                    badge = detail.isEmpty() ? RtsI18n.zhEn("取料中", "Fetching") : (RtsI18n.zhEn("取料: ", "Fetch: ") + detail);
                    break;
                case "PLACING":
                    badge = detail.isEmpty() ? RtsI18n.zhEn("放置中", "Placing") : (RtsI18n.zhEn("放置: ", "Place: ") + detail);
                    break;
                case "DONE":
                    badge = RtsI18n.zhEn("已完成", "Done");
                    break;
                default:
                    badge = detail.isEmpty() ? RtsI18n.zhEn("待建", "Pending") : detail;
                    break;
            }
            return badge + " · " + safePos + " · " + safeFacing;
        }

        public static boolean shouldClearHotbarSlotOnRightClick(int button, boolean cursorHasHeldItem) {
            return button == 1 && !cursorHasHeldItem;
        }

        public static boolean shouldUnmarkDemolishOnRightClick(int button, String activeToolName, boolean areaBoxMode) {
            return button == 1 && "DEMOLISH".equals(activeToolName) && !areaBoxMode;
        }

        /** 纯 Java 滚轮守卫：确保当鼠标悬停在模态框、弹出菜单/抽屉、HUD 外框或 NEI 上时，areaBox 绝不抢占滚轮。 */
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

    /** 横跨 ProjectionManager 与 DemolitionManager 的纯 Java 无头可测试 Ctrl+Z 撤销路由策略。 */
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

    /** 当队列长度 > 10 且未按住 Shift 时，要求二次点击预备确认才执行全部清空的纯 Java 无头可测试策略。 */
    public static final class ClearAllConfirmPolicy {
        public static final int GUARD_THRESHOLD = 10;
        public static final long CONFIRM_WINDOW_MS = 3000L;
        public static final String CONFIRM_PROMPT = "再点一次确认清空 (或按住Shift点击)";
        public static final String CONFIRM_PROMPT_EN = "Click again to confirm clear (or Shift+Click)";

        public static String confirmPrompt() {
            return RtsI18n.zhEn(CONFIRM_PROMPT, CONFIRM_PROMPT_EN);
        }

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

    /** 线程安全的全局提示桥接器，使 3D 建造器 / 投影 / 拆除 / NEI 操作不再向原版聊天栏刷屏！ */
    public static void postGlobalToast(String msg) {
        GlobalToastBus.post(msg);
    }

    /** 消费并返回最新一条待显示的全局 HUD 提示；队列为空时返回 {@code null}。 */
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
        MultiblockStructureExtractor.MultiblockBlueprint cachedMbBp;
        boolean mbExtracted;
        int mbExtractedWorldId;
    }

    private static final long STATUS_SNAPSHOT_TTL_MS = 150L;
    private static final long DRAWER_LIST_TTL_MS = 200L;

    private final LiquidWidgets ui = new LiquidWidgets();
    private final LiquidOverlays overlays = new LiquidOverlays();
    private final AreaBoxSelection areaBox = new AreaBoxSelection();
    private final AreaBoxHandles areaHandles = new AreaBoxHandles(areaBox);
    private final List<int[]> panelBounds = new ArrayList<>(12);
    private final HotbarSlot[] hotbar = new HotbarSlot[6];
    private final ClearAllConfirmPolicy projClearGuard = new ClearAllConfirmPolicy();
    private final ClearAllConfirmPolicy demoClearGuard = new ClearAllConfirmPolicy();

    private BuilderScreen screen;
    private ClientRtsController controller;
    private boolean initialized = false;

    private Tool activeTool = Tool.SINGLE;
    private String activeDrawer = null; // 当前激活抽屉：null | browse | planner | proj | demo | blueprint
    private String renderedDrawer = null;
    private float drawerAnim = 0.0f;

    private int hotbarIdx = 0;
    private String lastSyncedSelectionId = "";
    private String demoMode = "SINGLE"; // 拆除模式：SINGLE | BOX | CONNECTED | INSTANT
    private boolean bpCaptureBoxMode = false;
    private boolean cullSingleRevealMode = false;
    private boolean cullListOpen = false;
    private ForgeDirection wrenchSide = ForgeDirection.NORTH;
    private String regionMode = "BOX"; // 区域框选模式：BOX | SINGLE
    private RegionAction regionAction = RegionAction.REMOVE_MACHINE;
    private String navAction = "walk"; // 导航动作类型：walk | use
    private int selectedPlannerIdx = 0;
    private String selectedBpFile = "";
    private boolean multiblockExpandEnabled = true;
    private BlockPos3 pinnedMultiblockAnchor;
    private MultiblockStructureExtractor.MultiblockBlueprint pinnedMultiblockBp;
    private int multiblockRotSteps = 0;

    private LiquidWidgets.TextInput inBrowseSearch;
    private LiquidWidgets.TextInput inBpSearch;
    private LiquidWidgets.TextInput boxHeight;
    private int displayedHeight = -1;
    private String lastPlaceholderLang = "";

    private String toastText = "";
    private long toastUntilMs = 0L;
    private float toastAnim = 0.0f;

    // 跨界面重开保留的静态目录缓存 + 按需节流刷新的实时目录（消除第 0 帧同步磁盘/反射卡顿！）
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

    // 60fps 节流的状态与抽屉快照 + 缓存的多方块结构及朝向菜单选项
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
    private MultiblockStructureExtractor.MultiblockBlueprint cachedExtMbBp;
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
            inBrowseSearch = ui.registerInput("b3d_browse", "",
                    RtsI18n.zhEn("搜索方块、机器、管道…", "Search blocks, machines, pipes…"), 36);
            boxHeight = ui.registerInput("b3d_height", "", "", 8);
            boxHeight.imeEnabled = false;
            boxHeight.selectAllOnFocus = true;
            boxHeight.onChange = () -> {
                var draft = WorldBinding.get().overheadDraft();
                if (draft == null) areaBox.setHeight(boxHeight.value);
                else draft.setHeight(boxHeight.value);
            };
            boxHeight.onEnter = () -> ui.setFocusedInputId(null);
            inBpSearch = ui.registerInput("b3d_bp_search", "",
                    RtsI18n.zhEn("按名称过滤蓝图…", "Filter blueprints by name…"), 36);
            lastPlaceholderLang = RtsI18n.activeLanguageCode();
            seedHotbarFromPlayer();
        } else {
            syncInputPlaceholders();
        }
        // 立即读取已预热的非阻塞蓝图与规划器名称缓存（<0.1ms），避免右上角胶囊首次渲染闪烁显示 0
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

    /** 当 {@link BuilderScreen} 关闭时释放当前激活的文本输入焦点与操作系统输入法（IME）会话。 */
    public boolean settingsOpen() { return overlays.settingsOpen(); }

    public void closeSettings() {
        if (settingsOpen()) overlays.close(ui);
    }

    public void openSettings() {
        if (overlays.isOpen()) return;
        ui.closePopup();
        ui.setFocusedInputId(null);
        overlays.openSettings(com.gtnhrts.ui.core.settings.SettingsSectionId.CONTROLS);
    }

    void returnToFlightZones(String message) {
        overlays.returnToFlightZones(message);
    }

    public void tickOverlays() { overlays.tick(); }

    public int[] getOverlayAvoidRectMc() { return overlays.avoidRect(screen); }

    public void onClosed() {
        overlays.dispose();
        cancelPinnedMultiblock();
        ui.releaseImeFocus();
    }

    public void applyInitialMode(UnifiedCommandDock.DockTab tab) {
        long now = System.currentTimeMillis();
        if (RegionDrawDraft.getActive() != null) {
            selectTool(Tool.REGION);
            return;
        }
        if (BlueprintPanel.isCaptureModeActive()) {
            consumePendingBlueprintCapture();
            activeTool = Tool.BLUEPRINT;
            activeDrawer = null;
            return;
        }
        if (consumePendingBlueprintCapture()) {
            startBlueprintBoxCapture();
            return;
        }
        if (tab == UnifiedCommandDock.DockTab.BLUEPRINTS) {
            activeTool = Tool.BLUEPRINT;
            activeDrawer = "blueprint";
            lastCatalogMs = now - 1800L;
        } else if (tab == UnifiedCommandDock.DockTab.PLANNER) {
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

    /** 仅当激活工具为 SINGLE/BOX、当前快捷栏槽位非空，且无蓝图/区域草稿占用预览时返回 true。 */
    public boolean isPlacementPreviewAllowed() {
        boolean placeTool = (activeTool == Tool.SINGLE || activeTool == Tool.BOX);
        boolean hasSlot = hotbarIdx >= 0 && hotbarIdx < hotbar.length
                && hotbar[hotbarIdx] != null && hotbar[hotbarIdx].stack != null;
        boolean bpCap = bpCaptureBoxMode || BlueprintPanel.isCaptureModeActive();
        boolean hasBp = activeTool == Tool.BLUEPRINT && BlueprintPanel.hasSelectedBlueprint();
        boolean hasDraft = RegionDrawDraft.getActive() != null;
        return HudLogic.isPlacementPreviewAllowed(placeTool, hasSlot, bpCap, hasBp, hasDraft);
    }

    public String getRegionPreviewColorKind() {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        return draft == null ? regionAction.preview : draft.previewColorKind();
    }

    public boolean isDrawingMachineRules() {
        return RegionDrawDraft.getActive() == null && activeTool == Tool.REGION && regionAction.machines();
    }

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
        if (WorldBinding.get().overheadDraft() != null) return false;
        return activeTool == Tool.REGION && RegionDrawDraft.machineIo() == null
                && (RegionDrawDraft.getActive() != null || regionAction == RegionAction.LINE || "BOX".equals(regionMode));
    }

    public boolean isAreaBoxModeActive() {
        if (WorldBinding.get().overheadDraft() != null) return false;
        if (activeTool == Tool.REGION && RegionDrawDraft.machineIo() != null) return false;
        return HudLogic.isAreaBoxMode(
                activeTool != null ? activeTool.name() : "",
                demoMode,
                bpCaptureBoxMode,
                regionMode,
                regionAction.preview,
                RegionDrawDraft.getActive() != null);
    }

    /**
     * 为兼容性保留的旧版滚轮处理方法；完整保留多刻度连滚与 Alt（±4）大步长缩放。
     */
    public boolean handleMouseWheel(int wheelDelta) {
        if (wheelDelta == 0) return false;
        if (areaHandles.activeFace() != null) return true;
        if (overlays.isOpen()) {
            overlays.scroll(wheelDelta);
            return true;
        }
        var selection = WorldBinding.get().overheadDraft();
        if (selection != null && selection.area.isReady()) {
            return selection.scrollHeight(AreaBoxSelection.normalizeWheelScrollNotches(wheelDelta),
                    GuiScreen.isShiftKeyDown(), WorldBinding.altHeld());
        }
        if (isAreaBoxModeActive() && areaBox.isReady()) {
            if (RegionDrawDraft.drawingFarm()) return true;
            boolean adjustBottom = false;
            boolean altDown = false;
            try {
                adjustBottom = GuiScreen.isShiftKeyDown();
                altDown = Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
            } catch (Throwable ignored) {}
            int step = AreaBoxSelection.computeWheelStep(wheelDelta / 120.0D, altDown);
            if (step != 0) {
                areaBox.adjustHeight(step, adjustBottom);
                showToast(RtsI18n.zhEn(
                        (adjustBottom ? ("底面 Y=" + areaBox.getMinY()) : ("顶面 Y=" + areaBox.getMaxY()))
                                + " · 尺寸 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                + " (" + areaBox.getVolume() + "格)",
                        (adjustBottom ? ("Bottom Y=" + areaBox.getMinY()) : ("Top Y=" + areaBox.getMaxY()))
                                + " · Size " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                + " (" + areaBox.getVolume() + " blocks)"));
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

    public MultiblockStructureExtractor.MultiblockBlueprint getActiveSlotMultiblockBlueprint(
            net.minecraft.world.World world) {
        if (world == null || hotbarIdx < 0 || hotbarIdx >= hotbar.length) return null;
        HotbarSlot cur = hotbar[hotbarIdx];
        if (cur.stack == null) return null;
        int wid = System.identityHashCode(world);
        if (!cur.mbExtracted || cur.mbExtractedWorldId != wid) {
            cur.mbExtracted = true;
            cur.mbExtractedWorldId = wid;
            cur.cachedMbBp = MultiblockStructureExtractor.extract(cur.stack, world);
        }
        return cur.cachedMbBp;
    }

    /** 供 HUD 与 ProjectionRenderer 共享的多方块结构缓存查询（彻底消除每帧重复解析提取！）。 */
    public MultiblockStructureExtractor.MultiblockBlueprint getMultiblockBlueprintFor(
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
            cachedExtMbBp = MultiblockStructureExtractor.extract(proto, world);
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
            showToast(RtsI18n.zhEn("暂无可撤销的投影或拆除记录", "Nothing to undo in projection or demolish history"));
        } else {
            String detailed = pollGlobalToast();
            if (detailed != null && !detailed.isEmpty()) {
                showToast(detailed);
            } else {
                showToast(undone == UndoRoutingPolicy.UndoDomain.DEMOLITION
                        ? RtsI18n.zhEn("已撤销上一步拆除操作", "Undid last demolish action")
                        : RtsI18n.zhEn("已撤销上一个投影", "Undid last ghost projection"));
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
        if (BlueprintPanel.isCaptureSaving()) {
            showToast(RtsI18n.zhEn("正在保存上一张蓝图，请稍后再框选。", "Please wait for the current save."));
            return;
        }
        clearBlueprintSelectionQuiet();
        if (BlueprintPanel.isCaptureModeActive()) {
            BlueprintPanel.cancelCaptureFromClick();
        }
        if (RegionDrawDraft.getActive() != null) {
            RegionDrawDraft.clear();
        }
        cancelPinnedMultiblock();
        activeTool = Tool.BLUEPRINT;
        bpCaptureBoxMode = true;
        activeDrawer = null;
        areaBox.reset();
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
        return isMultiblockExpandEnabled() && pinnedMultiblockAnchor != null && pinnedMultiblockBp != null
                && ProjectionManager.get().isProjectionModeEnabled();
    }

    public BlockPos3 getPinnedMultiblockAnchor() {
        return pinnedMultiblockAnchor;
    }

    public MultiblockStructureExtractor.MultiblockBlueprint getPinnedMultiblockBlueprint() {
        return pinnedMultiblockBp;
    }

    public int getMultiblockRotSteps() {
        return multiblockRotSteps;
    }

    public void pinMultiblockAt(BlockPos3 anchor,
                                MultiblockStructureExtractor.MultiblockBlueprint bp) {
        if (anchor == null || bp == null) return;
        this.pinnedMultiblockAnchor = anchor;
        this.pinnedMultiblockBp = bp;
        if (bp.blocks.stream().anyMatch(part -> part.facesUp)) {
            showToast(RtsI18n.zhEn("已钉选 · 白铜线圈、LV 消声仓，橙色为外壳占位 · R 旋转 · Enter 确认",
                    "Pinned · Cupronickel coils, LV muffler, orange casing placeholders · R rotate · Enter confirm"));
            return;
        }
        showToast(RtsI18n.zhEn(
                "已钉选多方块「" + bp.displayName + "」(" + bp.sizeX + "×" + bp.sizeY + "×" + bp.sizeZ
                        + ", " + bp.blocks.size() + "块)：按 Enter 或再次右键确认投放 · R 旋转 · Esc 取消",
                "Pinned multiblock '" + bp.displayName + "' (" + bp.sizeX + "×" + bp.sizeY + "×" + bp.sizeZ
                        + ", " + bp.blocks.size() + " blocks): Press Enter or R-Click to place · R rotate · Esc cancel"));
    }

    public void cancelPinnedMultiblock() {
        this.pinnedMultiblockAnchor = null;
        this.pinnedMultiblockBp = null;
    }

    public void rotateMultiblock(int step) {
        this.multiblockRotSteps = ((this.multiblockRotSteps + step) % 4 + 4) % 4;
        showToast(RtsI18n.zhEn(
                "多方块方向已旋转至 " + (this.multiblockRotSteps * 90) + "°",
                "Multiblock rotated to " + (this.multiblockRotSteps * 90) + "°"));
    }

    public boolean confirmPinnedMultiblock(Minecraft mc) {
        if (!hasPinnedMultiblock() || mc == null || mc.theWorld == null) {
            return false;
        }
        MultiblockStructureExtractor.MultiblockBlueprint bp = pinnedMultiblockBp;
        BlockPos3 base = pinnedMultiblockAnchor;
        int liftY = bp.recommendedLiftY();
        int rot = multiblockRotSteps;
        int facingOrd = MultiblockStructureExtractor.PureMath.rotateFacing(
                ForgeDirection.NORTH.ordinal(), rot);
        ForgeDirection ctrlFacing = (facingOrd >= 0 && facingOrd < ForgeDirection.VALID_DIRECTIONS.length)
                ? ForgeDirection.VALID_DIRECTIONS[facingOrd] : ForgeDirection.NORTH;
        String groupLabel = RtsI18n.zhEn("多方块:", "Multiblock:") + bp.displayName + "@" + base.x + "," + (base.y + liftY) + "," + base.z;
        int dimId = ProjectionManager.dimensionOf(mc.theWorld);

        List<MultiblockStructureExtractor.BlockSpec> sorted = new ArrayList<>(bp.blocks);
        sorted.sort((a, b) -> {
            int cmp = Integer.compare(a.dy, b.dy);
            if (cmp != 0) return cmp;
            return Boolean.compare(a.isController, b.isController);
        });
        List<GhostProjection> batch = new ArrayList<>(sorted.size());
        int hatchPlaceholders = 0;
        for (MultiblockStructureExtractor.BlockSpec spec : sorted) {
            if (spec.isOptionalHatch) hatchPlaceholders++;
            int[] off = MultiblockStructureExtractor.PureMath.rotateOffset(
                    spec.dx, spec.dy, spec.dz, rot);
            BlockPos3 wp = new BlockPos3(base.x + off[0], base.y + liftY + off[1], base.z + off[2]);
            ItemKey ik = ItemKey.of(spec.registryId, spec.meta, spec.displayName);
            ItemStack proto = ItemKeyAdapter.toStack(ik, 1);
            if (proto == null) {
                showToast(RtsI18n.zhEn("未加入建造队列，无法识别材料 ", "Build not queued. Unknown material ") + spec.displayName);
                return false;
            }
            ItemKey resolvedKey = ItemKeyAdapter.fromStack(proto);
            if (resolvedKey == null) resolvedKey = ik;
            batch.add(new GhostProjection(
                    wp, resolvedKey, proto, spec.isController ? ctrlFacing : spec.facesUp ? ForgeDirection.UP : ForgeDirection.UNKNOWN,
                    groupLabel, dimId));
        }
        var result = ProjectionManager.get().addStructure(mc.theWorld, batch, groupLabel);
        if (result.conflicts() > 0) {
            showToast(RtsI18n.zhEn("无法添加结构，请检查位置和材料 " + result.conflicts() + " 格，已匹配 " + result.matched() + " 格",
                    "Not queued. Blocked or unavailable " + result.conflicts() + ", matched " + result.matched()));
            return false;
        }
        int added = result.added();
        cancelPinnedMultiblock();
        invalidateHudDataCaches();
        if (added > 0) {
            String note = RtsI18n.zhEn(" · 已匹配 " + result.matched(), " · Matched " + result.matched());
            if (hatchPlaceholders > 0) note += RtsI18n.zhEn(
                    " · " + hatchPlaceholders + " 处为外壳占位，请核对仓室和线圈",
                    " · " + hatchPlaceholders + " casing placeholders. Check hatches and coils.");
            showToast(RtsI18n.zhEn("已加入结构投影「" + bp.displayName + "」" + added + " 块",
                    "Queued structure '" + bp.displayName + "' (" + added + " blocks)") + note);
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("结构投影任务", "Structure projection"),
                    bp.displayName + RtsI18n.zhEn(" (" + added + "块)", " (" + added + " blocks)") + note,
                    hatchPlaceholders > 0 ? "warn" : "ok");
            return true;
        }
        showToast(RtsI18n.zhEn(
                "目标位置已与多方块结构一致，无需新增投影",
                "Target area already matches multiblock structure"));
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
        // 立即将槽位 0 同步至 ClientRtsController，使进入 3D 视图后的首次右键即可放置当前高亮方块；
        // 若 hotbar[0] 为空且控制器原本无选中项，则确保控制器维持干净的空选中状态。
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
        slot.multiblock = MultiblockStructureExtractor.isConstructable(copy) || isLikelyMultiblock(slot.displayName);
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
            showToast("[" + (idx + 1) + "] " + slot.displayName);
        } else {
            if (HudLogic.shouldClearControllerOnHotbarSlot(slot.stack != null) && controller != null) {
                controller.clearSelectedItem();
            }
            lastSyncedSelectionId = "";
            showToast(RtsI18n.zhEn(
                    "槽位 " + (idx + 1) + " 为空，请从 NEI 或选材面板选择方块",
                    "Slot " + (idx + 1) + " empty. Choose from NEI or Materials."));
        }
    }

    private void syncInputPlaceholders() {
        String lang = RtsI18n.activeLanguageCode();
        if (lang.equals(lastPlaceholderLang)) return;
        lastPlaceholderLang = lang;
        if (inBrowseSearch != null) {
            inBrowseSearch.placeholder = RtsI18n.zhEn("搜索方块、机器、管道…", "Search blocks, machines, pipes…");
        }
        if (inBpSearch != null) {
            inBpSearch.placeholder = RtsI18n.zhEn("按名称过滤蓝图…", "Filter blueprints by name…");
        }
        cachedFacingMenuDir = null;
        cachedFacingMenuOpts = null;
    }

    private static boolean isLikelyMultiblock(String name) {
        if (name == null) return false;
        String lo = name.toLowerCase(Locale.ROOT);
        return lo.contains("高炉") || lo.contains("反应釜") || lo.contains("蒸馏塔")
                || lo.contains("冷冻机") || lo.contains("裂化") || lo.contains("超净间")
                || lo.contains("多方块") || lo.contains("控制器")
                || lo.contains("controller") || lo.contains("multiblock")
                || lo.contains("blast furnace") || lo.contains("distillation") || lo.contains("freezer")
                || lo.contains("reactor") || lo.contains("cracker") || lo.contains("cleanroom")
                || lo.contains("turbine") || lo.contains("implosion") || lo.contains("assembly line")
                || lo.contains("pyrolyse") || lo.contains("ebf") || lo.contains("lcr");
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

    /** 纯 Java 无头安全的 Tool.BOX 待确认胶囊布局计算（零 {@code net.minecraft.*} 引用）。 */
    public static final class BoxConfirmLayout {
        private BoxConfirmLayout() {}

        /** 返回 {@code [capsuleW, hollowW, confirmW, cancelW]}，确保确认按钮绝不发生省略号截断。 */
        public static int[] computeWidths(int maxW) {
            int w = Math.min(Math.max(320, maxW), 516);
            boolean compact = w < 460;
            int cancelW = compact ? 58 : 74;
            int confirmW = compact ? 104 : 154;
            int hollowW = compact ? 50 : 60;
            return new int[] { w, hollowW, confirmW, cancelW };
        }

        public static String confirmLabel(int capsuleW) {
            return capsuleW < 460
                    ? RtsI18n.zhEn("确认放置", "Confirm")
                    : RtsI18n.zhEn("确认放置 (Enter)", "Confirm (Enter)");
        }
    }

    /** 纯 Java 无头安全的 3D 建材过滤辅助类（零 {@code net.minecraft.*} 引用）。 */
    public static final class MaterialFilter {
        private MaterialFilter() {}

        /** 基于注册名 ID 的快速过滤器，剔除 AE2FC 流体滴、流体包、编码样板以及 GT 粉/锭/电路/工具。 */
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

        /** 面向已知方块/机器/多部件注册名 ID 的无头纯键值兜底判定方法。 */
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

    /** 基于注册名 ID 的快速过滤器，剔除 AE2FC 流体滴、流体包、编码样板以及 GT 粉/锭/电路/工具。 */
    public static boolean isBlockedNonPlaceableId(String registryId) {
        return MaterialFilter.isBlockedNonPlaceableId(registryId);
    }

    /**
     * 仅对真正可在世界中放置的 3D 方块、格雷科技机器/多方块主机/线缆/管道/机械方块、
     * 存储容器以及 AE2 子部件返回 true——严格排除 AE2FC 流体滴与非方块合成中间材料。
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

    /** 若给定的 Minecraft GUI 坐标落在任意活动的悬浮 TRM-UI 胶囊/抽屉/弹窗范围内则返回 true。 */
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

    // ======================== 主渲染流程（Hi-DPI CSS 像素） ========================

    public void render(Minecraft mc, FontRenderer fr, int mcMouseX, int mcMouseY) {
        if (screen == null || mc == null) return;
        syncInputPlaceholders();
        boolean trackFirst = !UiPerfTracker.hasLogged("Builder3DHud");
        long t0 = trackFirst ? System.nanoTime() : 0L;
        String globalToast = pollGlobalToast();
        if (globalToast != null) {
            showToast(globalToast);
        }
        selectedBpFile = getSelectedBlueprintFileSafe();
        syncHotbarWithSelectedItem();
        refreshCatalogsIfNeeded(false);

        // 同步实时 NEI 布局，移除左下角原版石头按钮与 GTNH Planner 的 'P' 按钮，并剥离已换肤的原生 NEI 控件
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
            boolean neiOn = RtsConfig.uiShowBuilderNeiSidebars && NeiBridge.isNeiVisible();
            int topReserve = neiOn ? Math.max(10, UiScaleFrame.fromMcGuiY(CommanderLayout.NEI_TOP_CLEARANCE_MC, screen.height) + 4) : 10;
            int bottomReserve = neiOn ? Math.max(52, UiScaleFrame.fromMcGuiY(CommanderLayout.NEI_BOTTOM_CLEARANCE_MC, screen.height) + 4) : 24;

            // The builder suppresses the vanilla hotbar but health and hunger still render in survival.
            if (mc.playerController != null && mc.playerController.shouldDrawHUD()) {
                bottomReserve = Math.max(bottomReserve, UiScaleFrame.fromMcGuiY(44, screen.height) + 4);
            }

            final RtsTheme.Palette pal = CommanderSkin.palette();

            // 完整保留玩家原生 NEI 样式与控件，不再覆盖自定义液态玻璃皮肤
            renderAreaHandles(mc, pal, vw, vh, leftEdge, rightEdge, vh - bottomReserve, vmx, vmy);

            final long now = System.currentTimeMillis();
            final ProjectionUiApi projApi = RtsUiApi.projection();
            final DemolitionUiApi demoApi = RtsUiApi.demolition();
            final ProjectionUiApi.ProjectionStatusSnapshot projSt = getProjStatusThrottled(projApi, now);
            final DemolitionUiApi.DemolitionStatusSnapshot demoSt = getDemoStatusThrottled(demoApi, now);

            var hud = BuilderHudLayout.fit(leftEdge, rightEdge, vh, topReserve, bottomReserve);
            renderTopCapsule(hud, centerMidX, vmx, vmy, pal, projSt);

            int bottomDockH = 54;
            int bottomDockY = hud.dock();
            renderBottomDock(mc, fr, hud, bottomDockH, vmx, vmy, pal, projApi, projSt);

            RtsTrueTypeFont fWhisp = RtsTrueTypeFont.regular(10.5f);
            String whisp = toolHint();
            String whispTrim = fWhisp.trim(whisp, hud.hintRight() - hud.hintLeft() - 18);
            int hintMid = hud.hintMid();
            int whispW = (int) Math.ceil(fWhisp.width(whispTrim)) + 18;
            int whispY = bottomDockY + bottomDockH + 4;
            drawCapsuleBg(hintMid - whispW / 2, whispY - 1, whispW, 17, pal);
            fWhisp.drawCentered(whispTrim, hintMid, whispY + (15 - fWhisp.height()) * .5, pal.ink);
            if (Math.abs(vmx - hintMid) < whispW / 2 && vmy >= whispY - 1 && vmy < whispY + 16) {
                ui.deferTooltip(RtsI18n.zhEn("WASD 移动 · Ctrl + 鼠标旋转视角", "WASD pan · Ctrl + mouse orbit"),
                        RtsI18n.zhEn("1–6 切换栏位 · Ctrl + Z 撤销 · Esc 返回", "1–6 slots · Ctrl + Z undo · Esc back"), vmx, vmy);
            }

            // 当前工具的操作栏
            int ctxY = hud.actions();
            renderContextCapsule(fr, leftEdge, rightEdge, centerMidX, ctxY, vmx, vmy, pal, projApi, projSt, demoApi, demoSt);
            renderHeight(fr, centerMidX, ctxY - 40, vmx, vmy, pal);

            // 左侧工具和右侧抽屉
            renderLeftToolRail(leftEdge, vh, topReserve, bottomReserve, vmx, vmy, pal, projSt, demoSt);

            var notice = IslandObstacles.vanillaNotice(mc);
            int rightTop = notice != null && notice.left() < rightEdge
                    ? Math.max(topReserve, (int) Math.ceil(notice.bottom()) + 10) : topReserve;
            renderRightTriggersAndDrawer(mc, fr, rightEdge, centerW, rightTop, hud.controlHeightLimit(), vmx, vmy, pal, projApi, projSt, demoApi, demoSt);

            // 6. 先绘制模态面板（设置 / 数量选择器，以注册模态层级遮挡边界），再绘制 Toast 提示，最后绘制下拉菜单
            overlays.render(fr, ui, vw, vh, vmx, vmy, new Consumer<String>() {
                @Override public void accept(String s) { showToast(s); }
            });

            boolean toastOn = now < toastUntilMs && !toastText.isEmpty() && !ui.isPopupOpen();
            toastAnim = toastOn ? Math.min(1.0f, toastAnim + ui.dt() / 0.16f) : Math.max(0.0f, toastAnim - ui.dt() / 0.16f);
            if (toastAnim > 0.01f && !toastText.isEmpty() && !ui.isPopupOpen()) {
                float te = LiquidWidgets.easeOutCubic(toastAnim);
                RtsTrueTypeFont fT = RtsTrueTypeFont.regular(12.0f);
                int toastRight = rightEdge - (renderedDrawer == null ? 8 : 306);
                int toastLeft = leftEdge + 70;
                int tw = Math.min(Math.max(88, toastRight - toastLeft), (int) Math.ceil(fT.width(toastText)) + 32);
                int tx = Math.max(toastLeft, Math.min(centerMidX - tw / 2, toastRight - tw));
                int ty = (int) Math.round((rightTop + 42) + (1.0f - te) * -8.0f);
                LiquidGlassRenderer.pushAlpha(te);
                try {
                    CommanderSkin.toastBox(pal, tx, ty, tw, 30, pal.accent);
                    fT.draw(fT.trim(toastText, tw - 26), tx + 18, ty + (30 - fT.height()) * 0.5, pal.ink);
                } finally {
                    LiquidGlassRenderer.popAlpha();
                }
            }

            ui.renderPopups(vw, vh, vmx, vmy);
            ui.renderDeferredTooltip(vw, vh);
            LiquidGlassRenderer.renderThemeWave(vw, vh);
        } finally {
            UiScaleFrame.end();
            if (trackFirst) {
                UiPerfTracker.recordFirstOpen("Builder3DHud", lastInitNanos, System.nanoTime() - t0);
            }
        }
    }

    private void renderAreaHandles(Minecraft mc, RtsTheme.Palette pal, int width, int height, int left, int right, int bottom,
                                   int mx, int my) {
        if (!isAreaBoxModeActive() || !areaBox.isReady() || overlays.isOpen() || ui.isPopupOpen()) {
            areaHandles.clear();
            return;
        }
        // Ctrl 旋转镜头会接管鼠标，期间松开左键可能收不到 mouseMovedOrUp。
        if (areaHandles.activeFace() != null && !org.lwjgl.input.Mouse.isButtonDown(0)) {
            areaHandles.release();
        }
        List<AreaBoxHandles.Handle> handles = areaHandles.layout(RtsCursorRay.worldProjector(mc),
                width, height, RegionDrawDraft.drawingFarm());
        AreaBoxHandles.Handle hover = areaHandles.at(mx, my);
        RtsTrueTypeFont font = RtsTrueTypeFont.bold(11);
        LiquidGlassRenderer.pushClip(mc, left, 0, right - left, bottom);
        try {
            for (AreaBoxHandles.Handle handle : handles) {
                EnumFacing face = handle.face();
                boolean highlighted = areaHandles.activeFace() == null ? handle == hover : face == areaHandles.activeFace();
                int accent = switch (face.getAxis()) {
                    case X -> pal.trmDanger();
                    case Y -> pal.trmOk();
                    case Z -> pal.accent;
                };
                String label = switch (face) {
                    case DOWN -> RtsI18n.zhEn("下", "D");
                    case UP -> RtsI18n.zhEn("上", "U");
                    case NORTH -> RtsI18n.zhEn("北", "N");
                    case SOUTH -> RtsI18n.zhEn("南", "S");
                    case WEST -> RtsI18n.zhEn("西", "W");
                    case EAST -> RtsI18n.zhEn("东", "E");
                };
                double x = handle.x(), y = handle.y();
                int radius = AreaBoxHandles.RADIUS;
                LiquidGlassRenderer.drawCircle(x - handle.dx() * 16, y - handle.dy() * 16, 2, accent);
                LiquidGlassRenderer.drawCircle(x, y, radius + 1, accent);
                if (!highlighted) LiquidGlassRenderer.drawCircle(x, y, radius, pal.trmShellBg());
                int activeInk = face.getAxis() == EnumFacing.Axis.Z ? pal.onAccent() : pal.trmShellBg();
                font.drawCentered(label, x, y - font.height() * 0.5, highlighted ? activeInk : pal.ink);
            }
        } finally {
            LiquidGlassRenderer.popClip();
        }
    }

    private String selectionSummary() {
        if (!areaBox.isReady()) {
            return areaBox.hasCornerA() ? RtsI18n.zhEn("选择第二个角", "Pick second corner")
                    : RtsI18n.zhEn("选择第一个角", "Pick first corner");
        }
        return areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                + " (" + areaBox.getVolume() + RtsI18n.zhEn(" 格)", " blocks)");
    }

    private String toolHint() {
        var binding = WorldBinding.get().overheadDraft();
        if (binding != null) {
            String view = RtsI18n.zhEn("Tab 返回普通视角", "Tab normal view");
            if (binding.flightZone()) return (binding.area.isReady()
                    ? RtsI18n.zhEn("Alt + 滚轮 每次 4 格  ·  右键撤销", "Alt + wheel ±4  ·  Right-click undo")
                    : RtsI18n.zhEn("左键拖出矩形，或依次点两个地面角", "Drag a box or click two ground corners"))
                    + "  ·  " + view;
            if (binding.area.isReady()) return heightHint();
            return BindingHud.hint(binding) + "  ·  " + view;
        }
        if (activeTool == Tool.REGION && RegionDrawDraft.machineIo() != null) {
            return RegionDrawDraft.machineIo().prompt() + RtsI18n.zhEn(" · 左键选择 · 右键退一步", " · Click to select · Right-click to undo");
        }
        if (activeTool == Tool.CULLING && cullSingleRevealMode) {
            return RtsI18n.zhEn("左键恢复一格 · Shift + 右键恢复整片", "Click to reveal a block · Shift + right-click for the area");
        }
        if (isAreaBoxModeActive()) {
            if (areaBox.isReady() && areaHandles.activeFace() != null) {
                return RtsI18n.zhEn("长 " + areaBox.getWidth() + " · 宽 " + areaBox.getDepth() + " · 高 " + areaBox.getHeight(),
                        "X " + areaBox.getWidth() + " · Z " + areaBox.getDepth() + " · Y " + areaBox.getHeight())
                        + "   Y " + areaBox.getMinY() + " – " + areaBox.getMaxY();
            }
            if (RegionDrawDraft.drawingFarm()) {
                return areaBox.isReady()
                        ? RtsI18n.zhEn("拖动四边调整农田 · 至少 3×3 · Enter 保存", "Drag sides · Minimum 3×3 · Enter to save")
                        : RtsI18n.zhEn("同一高度选两个对角，至少 3×3 · Enter 保存", "Pick level corners, at least 3×3 · Enter to save");
            }
            return areaBox.isReady()
                    ? heightHint()
                    : RtsI18n.zhEn("左键选两个对角 · 右键重选", "Click two corners · Right-click to reset");
        }
        return switch (activeTool) {
            case REGION -> singleRegionHint();
            case WRENCH -> RtsI18n.zhEn("选好方向，再点管道或线缆", "Choose a face, then click a pipe or cable");
            case NAV -> "walk".equals(navAction) ? RtsI18n.zhEn("点击目的地", "Click a destination")
                    : RtsI18n.zhEn("点击要使用的方块", "Click a block to use it");
            case BOX -> screen.isAwaitingBatchPlaceConfirm() ? RtsI18n.zhEn("Enter 确认放置", "Enter to place")
                    : RtsI18n.zhEn("选择形状和填充方式，再选取范围", "Choose a shape and fill, then select the area");
            case DEMOLISH -> "INSTANT".equals(demoMode)
                    ? RtsI18n.zhEn("左键立即拆除 · 右键取消标记", "Click to break immediately · Right-click to unmark")
                    : RtsI18n.zhEn("左键标记 · 右键取消标记 · Ctrl + Z 撤销", "Click to mark · Right-click to unmark · Ctrl + Z undo");
            case BLUEPRINT -> selectedBpFile.isEmpty()
                    ? RtsI18n.zhEn("在蓝图库中选择蓝图，或点 + 框选建筑", "Choose a blueprint or use + to capture a build")
                    : RtsI18n.zhEn("右键钉选 · R 旋转 · 右键或 Enter 确认", "Right-click to pin · R rotate · Right-click or Enter to confirm");
            default -> hasPinnedMultiblock()
                    ? RtsI18n.zhEn("Enter 确认 · R 旋转 · Esc 取消", "Enter confirm · R rotate · Esc cancel")
                    : RtsI18n.zhEn("右键放置或钉选整机 · R 旋转 · P 控制任务", "Right-click to place or pin structure · R rotate · P task control");
        };
    }

    private static String formatDraftKindLabel(RegionDrawDraft draft) {
        if (draft == null || draft.kind == null) return RtsI18n.zhEn("区域", "Region");
        switch (draft.kind) {
            case WORK_AREA: return RegionAction.baseTitle();
            case CROP_FARM: return RtsI18n.zhEn("杂交农田", "Breeding plot");
            case PRODUCTION_LINE:
                return draft.existingLineId != null && !draft.existingLineId.isEmpty()
                        ? (RtsI18n.zhEn("重划产线 · ", "Redraw Line · ") + com.gtnhrts.api.ui.ProductionLineUiApi.formatModeLabel(draft.lineMode))
                        : (RtsI18n.zhEn("新建产线 · ", "New Line · ") + com.gtnhrts.api.ui.ProductionLineUiApi.formatModeLabel(draft.lineMode));
            default: return RtsI18n.zhEn("3D 区域", "3D Region");
        }
    }

    private static int regionKindColor(String kind, RtsTheme.Palette pal) {
        if ("remove".equals(kind)) return pal.trmDanger();
        if ("passive".equals(kind)) return pal.trmWarn();
        if ("line".equals(kind) || "workArea".equals(kind)) return pal.accent;
        return pal.trmOk();
    }

    private String activeMode(ProjectionUiApi.ProjectionStatusSnapshot projection) {
        var binding = WorldBinding.get().overheadDraft();
        if (binding != null) return BindingHud.title(binding);
        return switch (activeTool) {
            case SINGLE -> hasPinnedMultiblock() ? RtsI18n.zhEn("多方块", "Multiblock")
                    : projection.autoBuildEnabled ? RtsI18n.zhEn("自动建造", "Auto-build") : RtsI18n.zhEn("手动", "Manual");
            case BOX -> screen.getShapeFillMode() == ShapeFillMode.HOLLOW
                    ? RtsI18n.zhEn("空心", "Hollow") : RtsI18n.zhEn("实心", "Solid");
            case BLUEPRINT -> bpCaptureBoxMode || BlueprintPanel.isCaptureModeActive()
                    ? RtsI18n.zhEn("框选", "Capture") : RtsI18n.zhEn("放置", "Place");
            case CULLING -> cullSingleRevealMode ? RtsI18n.zhEn("单格恢复", "Reveal") : RtsI18n.zhEn("框选", "Area");
            case DEMOLISH -> switch (demoMode) {
                case "BOX" -> RtsI18n.zhEn("框选", "Area");
                case "CONNECTED" -> RtsI18n.zhEn("连锁", "Chain");
                case "INSTANT" -> RtsI18n.zhEn("立即单拆", "Mine now");
                default -> RtsI18n.zhEn("单格", "Single");
            };
            case WRENCH -> ProjectionManager.facingLabel(wrenchSide);
            case REGION -> RegionDrawDraft.getActive() == null ? regionAction.label() : formatDraftKindLabel(RegionDrawDraft.getActive());
            case NAV -> "walk".equals(navAction) ? RtsI18n.zhEn("前往", "Walk") : RtsI18n.zhEn("使用", "Use");
        };
    }

    private void renderTopCapsule(BuilderHudLayout hud, int centerMidX, int mx, int my, RtsTheme.Palette pal,
                                  ProjectionUiApi.ProjectionStatusSnapshot projection) {
        boolean neiOn = RtsConfig.uiShowBuilderNeiSidebars;
        RtsTrueTypeFont font = RtsTrueTypeFont.bold(12);
        String tool = activeTool.title() + " · " + activeMode(projection);
        int width = hud.titleWidth(46 + (int) Math.ceil(font.width(tool)));
        int x = centerMidX - width / 2, topY = hud.top();
        recordPanel(x, topY, width, 36);
        CommanderSkin.panel(pal, x, topY, width, 36);
        int ink = activeTool == Tool.DEMOLISH ? pal.trmDanger() : pal.ink;
        RtsIcons.drawDual(activeTool.icon, x + 18, topY + 18, 18, ink, pal.accent);
        font.draw(font.trimLabel(tool, width - 40), x + 32, topY + 18 - font.height() * .5, ink);
        if (mx >= x && mx < x + width && my >= topY && my < topY + 36) ui.deferTooltip(tool, mx, my);
        int start = hud.left() + 12;
        drawCapsuleBg(start, topY, 82, 36, pal);
        ui.icon(start + 4, topY + 4, 28, RtsIcons.Icon.BACK, "text", RtsI18n.zhEn("返回", "Back"), mx, my, () -> {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null) {
                RegionDrawDraft.clear();
                returnFromRegionDraft(draft);
            } else {
                returnToCommander(LiquidCommanderScreen.Route.HOME);
            }
        });
        if (ui.drawIconTextButton(start + 36, topY + 4, 42, 28, null, "NEI", neiOn ? "on" : "text", mx, my, () -> {
            RtsConfig.uiShowBuilderNeiSidebars = !RtsConfig.uiShowBuilderNeiSidebars;
            RtsConfig.save();
            NeiBridge.refreshLayout(screen);
        }, null)) {
            ui.deferTooltip(neiOn ? RtsI18n.zhEn("隐藏 NEI 侧栏", "Hide NEI") : RtsI18n.zhEn("显示 NEI 侧栏", "Show NEI"), mx, my);
        }
    }

    private void renderLeftToolRail(int leftEdge, int vh, int topReserve, int bottomReserve, int mx, int my,
                                    RtsTheme.Palette pal, ProjectionUiApi.ProjectionStatusSnapshot projSt,
                                    DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        Tool[] tools = Tool.values();
        int count = tools.length + 2;
        int railTop = topReserve + 44;
        int available = Math.max(120, vh - bottomReserve - 122 - railTop);
        int step = Math.min(40, Math.max(18, (available - 18) / count));
        int size = step - 3;
        int height = count * step + 18;
        int x = leftEdge + 12;
        int y = railTop + Math.max(0, (available - height) / 2);
        drawCapsuleBg(x, y, size + 12, height, pal);

        int cy = y + 6;
        for (Tool tool : tools) {
            if (ui.drawIconButton(x + 6, cy, size, size, tool.icon, activeTool == tool ? "primary" : "text",
                    mx, my, () -> selectTool(tool))) {
                ui.deferTooltip(tool.title(), tool.desc(), mx, my);
            }
            if (tool == Tool.CULLING && screen.getActiveCullingBoxCount() > 0) {
                LiquidGlassRenderer.drawCircle(x + size, cy + 4, 3, pal.trmWarn());
            }
            cy += step;
        }
        LiquidGlassRenderer.drawRoundedRect(x + 9, cy + 2, size - 6, 1, 0.5, pal.trmHairline());
        cy += 9;
        int totalUndo = projSt.undoCount + demoSt.undoCount;
        String undo = RtsI18n.zhEn("撤销", "Undo") + (totalUndo > 0 ? " (" + totalUndo + ")" : "") + " · Ctrl + Z";
        ui.icon(x + 6, cy, size, RtsIcons.Icon.RESUME, "text", undo, mx, my, this::performUnifiedUndo);
        ui.icon(x + 6, cy + step, size, RtsIcons.Icon.SETTINGS, "text", RtsI18n.zhEn("设置", "Settings"),
                mx, my, this::openSettings);
    }

    public Tool getActiveTool() {
        return activeTool;
    }

    public void selectTool(Tool t) {
        if (t == null) return;
        if (WorldBinding.get().overheadDraft() != null && t != Tool.REGION) {
            showToast(RtsI18n.zhEn("请先确认或取消当前选择", "Finish the current selection first"));
            return;
        }
        if (t != activeTool) cancelPinnedMultiblock();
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
            if (BlueprintPanel.isCaptureModeActive()) {
                consumePendingBlueprintCapture();
                activeDrawer = null;
                return;
            }
            if (consumePendingBlueprintCapture()) {
                startBlueprintBoxCapture();
                return;
            }
            activeDrawer = "blueprint";
        } else if (t == Tool.CULLING) {
            activeDrawer = null;
        } else if (t == Tool.DEMOLISH) {
            activeDrawer = "demo";
        } else if (t == Tool.REGION) {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null) regionMode = "BOX";
            activeDrawer = null;
        }
    }

    // ======================== 3. 右上角可折叠触发胶囊 + 滑出抽屉 ========================

    private void renderRightTriggersAndDrawer(Minecraft mc, FontRenderer fr, int rightEdge, int centerW,
                                              int topY, int ctxY, int mx, int my, RtsTheme.Palette pal,
                                              final ProjectionUiApi projApi, ProjectionUiApi.ProjectionStatusSnapshot projSt,
                                              final DemolitionUiApi demoApi, DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        final String[] dKeys = { "browse", "planner", "proj", "demo" };
        String[] dLabels = {
                RtsI18n.zhEn("选材", "Materials"),
                RtsI18n.zhEn("Planner 产线", "Planner") + " (" + cachedPlannerNames.size() + ")",
                RtsI18n.zhEn("投影队列", "Projections") + " (" + projSt.totalCount + ")",
                RtsI18n.zhEn("拆除队列", "Demolition") + " (" + demoSt.queueSize + ")"
        };
        RtsIcons.Icon[] dIcons = { RtsIcons.Icon.SEARCH, RtsIcons.Icon.LINES, RtsIcons.Icon.CUBE_3D, RtsIcons.Icon.TRASH };

        int panelX = rightEdge - 12 - 148;
        drawCapsuleBg(panelX, topY, 148, 36, pal);
        for (int i = 0; i < dKeys.length; i++) {
            String key = dKeys[i];
            ui.icon(panelX + 6 + i * 36, topY + 4, 28, dIcons[i], key.equals(activeDrawer) ? "on" : "text",
                    dLabels[i], mx, my, () -> {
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
                    });
        }

        // 推进抽屉滑入/滑出过渡动画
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
        int dy = topY + 44;
        int dh = Math.max(160, ctxY - dy - 10);
        int targetX = rightEdge - 12 - dw;
        int dx = (int) Math.round(targetX + (1.0f - eased) * 28.0f);

        recordPanel(dx, dy, dw, dh);
        LiquidGlassRenderer.pushAlpha(eased);
        try {
            CommanderSkin.window(pal, dx, dy, dw, dh, 0);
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

        ui.icon(x + w - 34, y + 6, 24, RtsIcons.Icon.CLOSE, "text", RtsI18n.zhEn("收起", "Close"),
                mx, my, () -> {
                    activeDrawer = null;
                    projClearGuard.disarm();
                    demoClearGuard.disarm();
                });

        if ("browse".equals(kind)) {
            fBold.draw(RtsI18n.zhEn("选材 · 槽位 ", "Materials · Slot ") + (hotbarIdx + 1),
                    x + 14, y + 10, pal.ink);
            ui.drawTextInputWithIcon(inBrowseSearch, x + 12, y + 36, w - 24, 28, RtsIcons.Icon.SEARCH);

            int listY = y + 72;
            int listH = Math.max(32, h - 82);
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
                int nameMax = Math.max(50, rowW - 70);
                fReg.draw(fReg.trim(it.displayName, nameMax), x + 44, ry + 4, pal.ink);
                if (hov) ui.deferTooltip(it.displayName, RtsI18n.zhEn("装入槽位 ", "Load into slot ") + (hotbarIdx + 1), mx, my);
                fSub.draw(RtsI18n.zhEn("库存 ", "Stock ") + it.stock, x + 44, ry + 18, pal.muted);
                ui.addHit(x + 12, ry, rowW - 30, 32, new Runnable() {
                    @Override
                    public void run() {
                        ItemStack st = it.iconStack != null ? it.iconStack : ItemKeyAdapter.toStack(it.key, 1);
                        if (st != null) {
                            setSlotStack(hotbarIdx, st);
                            applyHotbarSlot(hotbarIdx);
                        } else {
                            showToast(RtsI18n.zhEn("无法解析该方块图标：", "Cannot resolve block stack: ") + it.displayName);
                        }
                    }
                });
                ui.icon(x + 12 + rowW - 28, ry + 4, 24, RtsIcons.Icon.PLUS, "text",
                        RtsI18n.zhEn("加入任务列表 ×4", "Add to tasks ×4"), mx, my, () -> {
                            if (it.key == null) return;
                            int qIdx = RtsUiApi.crafting().addToQueue(it.key, 4);
                            showToast(qIdx >= 0
                                    ? RtsI18n.zhEn("已加入任务列表 ", "Added to tasks · ") + it.displayName + " ×4"
                                    : RtsI18n.zhEn("无法加入任务列表 ", "Cannot queue ") + it.displayName);
                        });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, cachedBrowseItems.size());
            if (cachedBrowseItems.isEmpty()) {
                List<String> eLines = fSub.wrap(RtsI18n.zhEn(
                        "未找到方块。试试搜索或从 NEI 选取。",
                        "No blocks found. Try searching or selecting in NEI."),
                        Math.max(80, w - 40), 3);
                ui.drawRow(x + 12, listY, w - 24, Math.max(48, 18 + eLines.size() * 15), false, false);
                int ey = listY + 10;
                for (String ln : eLines) { fSub.draw(ln, x + 20, ey, pal.muted); ey += 15; }
            }
        } else if ("planner".equals(kind)) {
            fBold.draw(RtsI18n.zhEn("Planner 产线", "Planner"), x + 14, y + 10, pal.ink);
            if (!GtnhPlannerCompat.isLoaded() || cachedPlannerNames.isEmpty() || cachedPlannerSnap == null) {
                ui.drawRow(x + 12, y + 50, w - 24, 52, false, false);
                fSub.draw(fSub.trim(GtnhPlannerCompat.isLoaded()
                        ? RtsI18n.zhEn("请先在 Planner 打开产线。",
                                "Open a line in Planner first.")
                        : RtsI18n.zhEn("未安装 GTNH Planner。", "gtnhplanner mod is not installed."), w - 40), x + 20, y + 66, pal.muted);
            } else {
                String[] pLbls = cachedPlannerNames.toArray(new String[0]);
                int pIdx = Math.max(0, Math.min(pLbls.length - 1, selectedPlannerIdx));
                ui.drawDropdown("b3d_planner_drop", x + 12, y + 36, w - 24, 28, pLbls[pIdx], pLbls, pIdx, mx, my, new java.util.function.IntConsumer() {
                    @Override
                    public void accept(int idx) {
                        selectedPlannerIdx = idx;
                        cachedPlannerSnap = GtnhPlannerCompat.readProductionLine(idx);
                    }
                });
                List<GtnhPlannerCompat.PlannedMachine> machines = cachedPlannerSnap.aggregatedMachines;
                int listY = y + 72;
                int listH = Math.max(32, h - 116);
                int rowStep = 36;
                int vis = Math.max(1, listH / rowStep);
                int sc = ui.registerScrollRegion("b3d_planner_list", x + 10, listY, w - 20, listH, machines.size(), vis);
                int rowW = machines.size() > vis ? (w - 30) : (w - 24);
                int ry = listY;
                for (int i = sc; i < machines.size() && ry + 32 <= listY + listH; i++) {
                    final GtnhPlannerCompat.PlannedMachine pm = machines.get(i);
                    boolean hov = mx >= x + 12 && mx < x + 12 + rowW && my >= ry && my < ry + 32;
                    ui.drawRow(x + 12, ry, rowW, 32, false, hov);
                    if (hov) ui.deferTooltip(pm.displayName, RtsI18n.zhEn("装入槽位 ", "Load into slot ") + (hotbarIdx + 1), mx, my);
                    if (pm.machineStack != null) LiquidWidgets.drawItemStack(mc, fr, pm.machineStack, x + 16, ry + 4);
                    fReg.draw(fReg.trim(pm.displayName, Math.max(40, rowW - 76)), x + 44, ry + 4, pal.ink);
                    fSub.draw((pm.multiblock ? RtsI18n.zhEn("多方块 · ", "Multiblock · ") : "")
                            + RtsI18n.zhEn("需 ×", "Need ×") + pm.requiredCount, x + 44, ry + 18, pal.muted);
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
                ui.drawIconTextButton(x + 12, y + h - 38, w - 24, 28, RtsIcons.Icon.PLUS,
                        RtsI18n.zhEn("全部加入列表", "Queue all machines"), "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        int n = 0;
                        for (GtnhPlannerCompat.PlannedMachine pm : cachedPlannerSnap.aggregatedMachines) {
                            if (pm.itemKey != null) { RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount); n++; }
                        }
                        showToast(RtsI18n.zhEn("已加入任务列表 " + n + " 类 Planner 产线机器", "Queued " + n + " Planner machine types"));
                    }
                }, null);
            }
        } else if ("proj".equals(kind)) {
            final List<ProjectionUiApi.ProjectionEntrySnapshot> list = getProjEntriesThrottled(projApi, nowMs);
            fBold.draw(RtsI18n.zhEn("投影队列", "Projections") + " (" + list.size() + ")", x + 14, y + 11, pal.ink);

            int listY = y + 36;
            int listH = Math.max(32, h - 80);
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
                if (mx >= x + 12 && mx < x + 12 + rowW - 54 && my >= ry && my < ry + 32) {
                    ui.deferTooltip(e.displayName, subTxt, mx, my);
                }
                ui.icon(x + 12 + rowW - 54, ry + 4, 24, RtsIcons.Icon.RESUME, "text",
                        RtsI18n.zhEn("旋转投影", "Rotate projection"), mx, my, () -> {
                            projApi.rotateProjection(e.pos, 1);
                            invalidateHudDataCaches();
                        });
                ui.icon(x + 12 + rowW - 28, ry + 4, 24, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("移除投影", "Remove projection"), mx, my, () -> {
                            projApi.removeProjection(e.pos);
                            invalidateHudDataCaches();
                        });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, list.size());
            if (list.isEmpty()) {
                fSub.draw(RtsI18n.zhEn("右键放置投影", "Right-click to place a projection"), x + 16, listY + 10, pal.muted);
            }

            int by = y + h - 38;
            ui.icon(x + 12, by, 28, RtsIcons.Icon.REFRESH, "ghost",
                    RtsI18n.zhEn("重试失败的投影", "Retry failed projections"), mx, my, () -> {
                        int n = projApi.retryFailed();
                        invalidateHudDataCaches();
                        showToast(RtsI18n.zhEn("已重试 ", "Retried ") + n);
                    });
            ui.icon(x + 46, by, 28, RtsIcons.Icon.MINUS, "ghost",
                    RtsI18n.zhEn("移除失败项", "Remove failed entries only"), mx, my, () -> {
                        int n = projApi.clearFailed();
                        invalidateHudDataCaches();
                        showToast(RtsI18n.zhEn("已移除失败项 ", "Removed failed entries ") + n);
                    });
            String projClearLbl = projClearGuard.isArmed(nowMs)
                    ? RtsI18n.zhEn("确认清空", "Confirm")
                    : RtsI18n.zhEn("清空", "Clear");
            ui.drawIconTextButton(x + w - 112, by, 100, 28, RtsIcons.Icon.TRASH, projClearLbl, "danger", mx, my, new Runnable() {
                @Override public void run() {
                    if (!projClearGuard.onClick(list.size(), GuiScreen.isShiftKeyDown(), System.currentTimeMillis())) {
                        showToast(ClearAllConfirmPolicy.confirmPrompt());
                        return;
                    }
                    projApi.clearAll();
                    invalidateHudDataCaches();
                    showToast(RtsI18n.zhEn("已清空幽灵投影队列 (可 Ctrl+Z 恢复)", "Cleared ghost projections (Ctrl+Z to undo)"));
                }
            }, null);
        } else if ("demo".equals(kind)) {
            final List<DemolitionUiApi.DemolitionEntrySnapshot> list = getDemoEntriesThrottled(demoApi, nowMs);
            fBold.draw(RtsI18n.zhEn("拆除队列", "Demolition") + " (" + list.size() + ")", x + 14, y + 11, pal.trmDanger());
            fSub.draw(RtsI18n.zhEn(
                    "避免范围工具 " + (demoSt.avoidAoETools ? "开" : "关") + " · 破后冷却 " + demoSt.postBreakCooldownTicks + "t",
                    "Avoid 3×3: " + (demoSt.avoidAoETools ? "ON" : "OFF") + " · Cooldown " + demoSt.postBreakCooldownTicks + "t"),
                    x + 14, y + 27, pal.muted);

            int listY = y + 46;
            int listH = Math.max(32, h - 90);
            int rowStep = 36;
            int vis = Math.max(1, listH / rowStep);
            int sc = ui.registerScrollRegion("b3d_demo_list", x + 10, listY, w - 20, listH, list.size(), vis);
            int rowW = list.size() > vis ? (w - 30) : (w - 24);
            int ry = listY;
            for (int i = sc; i < list.size() && ry + 32 <= listY + listH; i++) {
                final DemolitionUiApi.DemolitionEntrySnapshot d = list.get(i);
                ui.drawRow(x + 12, ry, rowW, 32, d.active, false);
                fReg.draw(fReg.trim(d.label.isEmpty() ? d.pos.toString() : d.label, Math.max(40, rowW - 38)), x + 18, ry + 4, pal.ink);
                String detail = (d.label.isEmpty() ? "" : d.pos + " · ") + d.status;
                fSub.draw(fSub.trim(detail, rowW - 38), x + 18, ry + 18, pal.muted);
                ui.icon(x + 12 + rowW - 28, ry + 4, 24, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("取消拆除", "Unmark block"), mx, my, () -> {
                            demoApi.removeTarget(d.pos);
                            invalidateHudDataCaches();
                        });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, list.size());
            if (list.isEmpty()) {
                fSub.draw(RtsI18n.zhEn("用拆除工具标记方块", "Mark blocks with the demolition tool"), x + 16, listY + 10, pal.muted);
            }

            int by = y + h - 38;
            ui.icon(x + 12, by, 28, demoSt.autoDemolishEnabled ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY, "primary",
                    demoSt.autoDemolishEnabled ? RtsI18n.zhEn("暂停拆除", "Pause demolition")
                            : RtsI18n.zhEn("开始拆除", "Start demolition"), mx, my, () -> {
                        boolean on = demoApi.toggleAutoDemolish();
                        invalidateHudDataCaches();
                        showToast(on ? RtsI18n.zhEn("自动拆除已开启", "Demolition started")
                                : RtsI18n.zhEn("自动拆除已暂停", "Demolition paused"));
                    });
            ui.icon(x + 46, by, 28, RtsIcons.Icon.REFRESH, "ghost",
                    RtsI18n.zhEn("重试拆除失败项", "Retry failed demolition"), mx, my, () -> {
                        int n = demoApi.retryFailed();
                        invalidateHudDataCaches();
                        showToast(RtsI18n.zhEn("已重试 ", "Retried ") + n);
                    });
            String demoClearLbl = demoClearGuard.isArmed(nowMs)
                    ? RtsI18n.zhEn("确认清空", "Confirm")
                    : RtsI18n.zhEn("清空", "Clear");
            ui.drawIconTextButton(x + w - 112, by, 100, 28, RtsIcons.Icon.TRASH, demoClearLbl, "danger", mx, my, new Runnable() {
                @Override public void run() {
                    if (!demoClearGuard.onClick(list.size(), GuiScreen.isShiftKeyDown(), System.currentTimeMillis())) {
                        showToast(ClearAllConfirmPolicy.confirmPrompt());
                        return;
                    }
                    demoApi.clearAll();
                    invalidateHudDataCaches();
                    showToast(RtsI18n.zhEn("已清空拆除队列 (可 Ctrl+Z 恢复)", "Cleared demolish queue (Ctrl+Z to undo)"));
                }
            }, null);
        } else {
            // 蓝图库抽屉
            fBold.draw(RtsI18n.zhEn("蓝图库", "Blueprints") + " (" + cachedBlueprints.size() + ")", x + 14, y + 11, pal.ink);
            ui.drawTextInputWithIcon(inBpSearch, x + 12, y + 36, w - 24, 28, RtsIcons.Icon.SEARCH);

            String bq = inBpSearch.value.trim().toLowerCase(Locale.ROOT);
            if (cachedBpFilterSrc != cachedBlueprints || !bq.equals(cachedBpFilterQuery)) {
                if (!bq.equals(cachedBpFilterQuery)) ui.setScrollOffset("b3d_bp_list", 0);
                cachedBpFilterSrc = cachedBlueprints;
                cachedBpFilterQuery = bq;
                List<BlueprintPanel.BlueprintSummary> built = new ArrayList<>();
                for (BlueprintPanel.BlueprintSummary b : cachedBlueprints) {
                    if (b.matches(bq)) built.add(b);
                }
                cachedFilteredBlueprints = built;
            }
            List<BlueprintPanel.BlueprintSummary> filtered = cachedFilteredBlueprints;
            int listY = y + 72;
            int listH = Math.max(32, h - 116);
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
                fSub.draw(fSub.trim(bp.sizeText + " · " + bp.blockCount + RtsI18n.zhEn(" 格", " blocks"), rowW - 12),
                        x + 18, ry + 18, pal.muted);
                if (mx >= x + 12 && mx < x + 12 + rowW && my >= ry && my < ry + 32) {
                    ui.deferTooltip(bp.name, sel ? RtsI18n.zhEn("取消选择", "Deselect") : RtsI18n.zhEn("预览蓝图", "Preview"), mx, my);
                }
                ui.addHit(x + 12, ry, rowW, 32, new Runnable() {
                    @Override
                    public void run() {
                        if (HudLogic.shouldDeselectBlueprintOnClick(bp.fileName, selectedBpFile)) {
                            selectedBpFile = "";
                            BlueprintPanel.clearSelectedBlueprint();
                            showToast(RtsI18n.zhEn("已取消选中蓝图", "Deselected blueprint"));
                        } else {
                            if (!BlueprintPanel.selectBlueprintForConsole(bp.fileName)) {
                                showToast(BlueprintPanel.lastStatusMessage());
                                return;
                            }
                            bpCaptureBoxMode = false;
                            areaBox.reset();
                            selectedBpFile = bp.fileName;
                            showToast(RtsI18n.zhEn(
                                    "已选中蓝图虚影：" + bp.name + "（再次点击或按 Esc 取消）",
                                    "Selected blueprint ghost: " + bp.name + " (Click again or Esc to clear)"));
                        }
                    }
                });
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, filtered.size());
            if (filtered.isEmpty()) {
                String hint = BlueprintPanel.isLibraryLoading() ? RtsI18n.zhEn("正在读取蓝图…", "Loading blueprints…")
                        : !bq.isEmpty() ? RtsI18n.zhEn("没有匹配的蓝图", "No matching blueprints.")
                        : RtsI18n.zhEn("点击下方「收集新蓝图」框选建筑。", "Click Capture below to select a build.");
                fSub.draw(fSub.trim(hint, w - 32), x + 16, listY + 10, pal.muted);
            }

            int by = y + h - 38;
            ui.drawIconTextButton(x + 12, by, w - 58, 28, RtsIcons.Icon.PLUS, RtsI18n.zhEn("收集新蓝图", "Capture blueprint"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    startBlueprintBoxCapture();
                }
            }, null);
            ui.icon(x + w - 40, by, 28, RtsIcons.Icon.REFRESH, "ghost",
                    RtsI18n.zhEn("刷新蓝图库", "Reload blueprints"), mx, my, () -> BlueprintPanel.reload(() -> {
                        cachedBlueprints = sCachedBlueprints = BlueprintPanel.listBlueprintSummaries();
                        showToast(BlueprintPanel.lastStatusMessage());
                    }));
        }
    }

    // ======================== 4. 底部居中上下文参数胶囊 ========================

    private void renderContextCapsule(FontRenderer fr, int leftEdge, int rightEdge, int centerMidX, int y,
                                      int mx, int my, RtsTheme.Palette pal,
                                      final ProjectionUiApi projApi, ProjectionUiApi.ProjectionStatusSnapshot projSt,
                                      final DemolitionUiApi demoApi, final DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        int maxW = Math.max(320, rightEdge - leftEdge - 28);
        int h = 36;
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(11.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);

        if (activeTool == Tool.SINGLE) {
            HotbarSlot cur = hotbar[hotbarIdx];
            boolean emptySlot = cur.stack == null;
            Minecraft mcLive = Minecraft.getMinecraft();
            MultiblockStructureExtractor.MultiblockBlueprint mbBp =
                    (!emptySlot && mcLive != null)
                            ? getActiveSlotMultiblockBlueprint(mcLive.theWorld)
                            : null;
            if (hasPinnedMultiblock()) {
                MultiblockStructureExtractor.MultiblockBlueprint pb = pinnedMultiblockBp;
                String lbl = RtsI18n.zhEn(
                        "已钉选多方块：" + pb.displayName + " (" + pb.blocks.size() + "块 · " + (multiblockRotSteps * 90) + "°)",
                        "Pinned MB: " + pb.displayName + " (" + pb.blocks.size() + " blocks · " + (multiblockRotSteps * 90) + "°)");
                int confirmW = 94, rotW = 62, cancelW = 58;
                int btnsW = confirmW + 5 + rotW + 5 + cancelW + 14;
                int w = Math.min(maxW, Math.max(380, (int) Math.ceil(fBold.width(lbl)) + btnsW + 24));
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                fBold.draw(fBold.trim(lbl, Math.max(80, w - btnsW - 14)), x + 12, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                int bx = x + w - btnsW + 2;
                ui.drawIconTextButton(bx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, RtsI18n.zhEn("确认投放", "Place"), "primary", mx, my, new Runnable() {
                    @Override public void run() { confirmPinnedMultiblock(Minecraft.getMinecraft()); }
                }, null);
                bx += confirmW + 5;
                ui.drawIconTextButton(bx, y + 5, rotW, 26, RtsIcons.Icon.RESUME, (multiblockRotSteps * 90) + "°", "ghost", mx, my, new Runnable() {
                    @Override public void run() { rotateMultiblock(1); }
                }, null);
                bx += rotW + 5;
                ui.drawIconTextButton(bx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消", "Cancel"), "danger", mx, my, new Runnable() {
                    @Override public void run() { cancelPinnedMultiblock(); showToast(RtsI18n.zhEn("已取消多方块预览", "Cancelled multiblock preview")); }
                }, null);
            } else {
                String label = emptySlot ? RtsI18n.zhEn("从 NEI 或选材面板选择方块", "Choose a block in NEI or Materials")
                        : mbBp == null ? cur.displayName + (cur.multiblock ? RtsI18n.zhEn(" · 只放控制器", " · Controller only") : "")
                        : mbBp.displayName + " · " + mbBp.sizeX + "×" + mbBp.sizeY + "×" + mbBp.sizeZ;
                boolean action = mbBp != null || (!emptySlot && cur.multiblock);
                int inset = action ? 58 : 24;
                int w = Math.min(maxW, (int) Math.ceil(fReg.width(label)) + inset);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                fReg.draw(fReg.trim(label, w - inset), x + 12, y + (h - fReg.height()) * 0.5, emptySlot ? pal.muted : pal.ink);
                if (mbBp != null) {
                    ui.icon(x + w - 34, y + 5, 26, RtsIcons.Icon.FIT, multiblockExpandEnabled ? "on" : "text",
                            multiblockExpandEnabled ? RtsI18n.zhEn("切回单方块", "Show single block")
                                    : RtsI18n.zhEn("展开多方块", "Expand multiblock"), mx, my, () -> {
                                multiblockExpandEnabled = !multiblockExpandEnabled;
                                cancelPinnedMultiblock();
                            });
                } else if (action) {
                    ui.icon(x + w - 34, y + 5, 26, RtsIcons.Icon.TARGET, "primary",
                            RtsI18n.zhEn("建造准星指向的多方块", "Build targeted multiblock"), mx, my,
                            () -> showToast(projApi.startStructureLibAutoBuildLookedBlock(64).message));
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
                fBold.draw(fBold.trim(RtsI18n.zhEn("选区就绪", "Ready"), labelMax),
                        x + 12, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                int bx = x + w - rightBlockW;
                ui.drawIconTextButton(bx, y + 5, hollowW, 26, null,
                        isHollow ? RtsI18n.zhEn("空心", "Hollow") : RtsI18n.zhEn("实心", "Solid"), "on", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        ShapeFillMode next = isHollow ? ShapeFillMode.FILL : ShapeFillMode.HOLLOW;
                        screen.setShapeFillMode(next);
                        showToast(RtsI18n.zhEn("填充模式：", "Fill mode: ")
                                + (next == ShapeFillMode.HOLLOW ? RtsI18n.zhEn("空心", "Hollow") : RtsI18n.zhEn("实心", "Solid")));
                    }
                }, null);
                bx += hollowW + 6;
                ui.drawIconTextButton(bx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, BoxConfirmLayout.confirmLabel(w), "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        boolean ok = screen.confirmPendingShapeBuild();
                        showToast(ok
                                ? RtsI18n.zhEn("已确认放置区域投影", "Confirmed shape projection batch")
                                : RtsI18n.zhEn("请先完成区域选点", "Complete shape points first"));
                    }
                }, null);
                bx += confirmW + 6;
                ui.drawIconTextButton(bx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消", "Cancel"), "danger", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        screen.cancelShapeBuildSession();
                        showToast(RtsI18n.zhEn("已取消当前区域选区", "Cancelled current shape selection"));
                    }
                }, null);
            } else {
                final BuildShape[] shapes = { BuildShape.SQUARE, BuildShape.WALL, BuildShape.LINE, BuildShape.CYLINDER, BuildShape.CIRCLE };
                String[] sLbls = {
                        maxW < 380 ? RtsI18n.zhEn("方块", "Box") : RtsI18n.zhEn("平面/方块", "Square"),
                        RtsI18n.zhEn("墙面", "Wall"),
                        RtsI18n.zhEn("直线", "Line"),
                        RtsI18n.zhEn("圆柱", "Cyl"),
                        RtsI18n.zhEn("圆环", "Ring")
                };
                int w = Math.min(maxW, hasSession ? 520 : 476);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int hollowW = 62;
                int cancelW = hasSession ? 26 : 0;
                int gapS = 4;
                int availShapes = w - 20 - hollowW - (hasSession ? cancelW + 6 : 0);
                int remS = availShapes - gapS * (shapes.length - 1);
                int firstW = Math.min(80, remS - 4 * 40);
                int otherW = (remS - firstW) / (shapes.length - 1);
                int cx = x + 8;
                BuildShape curS = controller != null ? controller.getBuildShape() : BuildShape.SQUARE;
                for (int i = 0; i < shapes.length; i++) {
                    final BuildShape bs = shapes[i];
                    final String sLbl = sLbls[i];
                    int bw = i == 0 ? firstW : otherW;
                    ui.drawIconTextButton(cx, y + 5, bw, 26, null, sLbl, curS == bs ? "on" : "ghost", mx, my, new Runnable() {
                        @Override public void run() {
                            if (controller != null) controller.setBuildShape(bs);
                            showToast(RtsI18n.zhEn("区域形状：", "Shape: ") + sLbl);
                        }
                    }, null);
                    cx += bw + gapS;
                }
                int hollowX = x + w - 8 - cancelW - (hasSession ? 6 : 0) - hollowW;
                ui.drawIconTextButton(hollowX, y + 5, hollowW, 26, null,
                        isHollow ? RtsI18n.zhEn("空心", "Hollow") : RtsI18n.zhEn("实心", "Solid"), "on", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        ShapeFillMode next = isHollow ? ShapeFillMode.FILL : ShapeFillMode.HOLLOW;
                        screen.setShapeFillMode(next);
                        showToast(RtsI18n.zhEn("填充模式：", "Fill mode: ")
                                + (next == ShapeFillMode.HOLLOW ? RtsI18n.zhEn("空心", "Hollow") : RtsI18n.zhEn("实心", "Solid")));
                    }
                }, null);
                if (hasSession) {
                    ui.icon(x + w - 8 - cancelW, y + 5, 26, RtsIcons.Icon.CLOSE, "text",
                            RtsI18n.zhEn("取消选区", "Cancel selection"), mx, my, screen::cancelShapeBuildSession);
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
                String statusLbl = RtsI18n.zhEn("保存蓝图 · ", "Capture · ") + selectionSummary();
                fBold.draw(fBold.trim(statusLbl, Math.max(80, w - rightBlock - 14)), x + 14, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                int bx = x + w - 8 - cancelW;
                ui.drawIconTextButton(bx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消", "Cancel"), "danger", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        bpCaptureBoxMode = false;
                        areaBox.reset();
                        showToast(RtsI18n.zhEn("已退出蓝图框选采集", "Exited blueprint capture"));
                    }
                }, null);
                if (saveW > 0) {
                    ui.drawIconTextButton(bx - 6 - saveW, y + 5, saveW, 26, RtsIcons.Icon.CHECK,
                            w < 440 ? RtsI18n.zhEn("保存蓝图", "Save") : RtsI18n.zhEn("保存蓝图 (Enter)", "Save (Enter)"),
                            "primary", mx, my, new Runnable() {
                                @Override public void run() { confirmActiveAreaBox(); }
                            }, null);
                }
            } else {
                boolean hasSelBp = !selectedBpFile.isEmpty();
                boolean pinnedBp = hasSelBp && BlueprintPanel.hasPinnedPreview();
                int w = Math.min(maxW, hasSelBp ? 436 : 252);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int end = x + w - 8;
                int cx = end - 3 * 32 - (pinnedBp ? 100 : 0) - 64;
                String label = hasSelBp ? resolveSelectedBlueprintDisplayName() : RtsI18n.zhEn("蓝图", "Blueprint");
                fBold.draw(fBold.trim(label, cx - x - 18), x + 12, y + (h - fBold.height()) * 0.5,
                        pinnedBp ? pal.trmAccentText() : pal.ink);
                if (pinnedBp) {
                    ui.drawIconTextButton(cx, y + 5, 94, 26, RtsIcons.Icon.CHECK,
                            RtsI18n.zhEn("确认放置", "Place"), "primary", mx, my, this::confirmBlueprintPreview, null);
                    cx += 100;
                }
                if (ui.drawIconTextButton(cx, y + 5, 60, 26, RtsIcons.Icon.RESUME,
                        (BlueprintPanel.getYRotationSteps() * 90) + "°", "text", mx, my, () -> {
                            if (!BlueprintPanel.rotateSelectedY90()) showToast(BlueprintPanel.lastStatusMessage());
                        }, null)) ui.deferTooltip(RtsI18n.zhEn("旋转蓝图 · R", "Rotate blueprint · R"), mx, my);
                ui.icon(end - 90, y + 5, 26, RtsIcons.Icon.FOLDER, "blueprint".equals(activeDrawer) ? "on" : "text",
                        RtsI18n.zhEn("蓝图库", "Library"), mx, my,
                        () -> activeDrawer = "blueprint".equals(activeDrawer) ? null : "blueprint");
                ui.icon(end - 58, y + 5, 26, RtsIcons.Icon.PLUS, hasSelBp ? "text" : "primary",
                        RtsI18n.zhEn("保存蓝图", "Capture blueprint"), mx, my, this::startBlueprintBoxCapture);
                if (hasSelBp) {
                    ui.icon(end - 26, y + 5, 26, RtsIcons.Icon.CLOSE, "text",
                            RtsI18n.zhEn("取消选择", "Deselect"), mx, my, () -> {
                                selectedBpFile = "";
                                BlueprintPanel.clearSelectedBlueprint();
                                showToast(RtsI18n.zhEn("已取消选中蓝图", "Deselected blueprint"));
                            });
                } else {
                    ui.icon(end - 26, y + 5, 26, RtsIcons.Icon.LIST, "text",
                            RtsI18n.zhEn("管理蓝图", "Manage blueprints"), mx, my,
                            () -> returnToCommander(LiquidCommanderScreen.Route.BLUEPRINTS));
                }
            }
        } else if (activeTool == Tool.CULLING) {
            java.util.List<com.gtnhrts.building.topdown.client.screen.culling.RtsCullingBox> cullBoxes = screen.getCullingBoxes();
            int cullCount = cullBoxes.size();
            int w = Math.min(maxW, 418);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            int rx = x + w - 34;
            ui.icon(rx, y + 5, 26, RtsIcons.Icon.RESUME, "text",
                    RtsI18n.zhEn("恢复全部隐藏区域", "Restore all hidden areas"), mx, my, () -> {
                        int cleared = screen.clearAllCullingBoxes();
                        areaBox.reset();
                        cullListOpen = false;
                        showToast(cleared > 0 ? RtsI18n.zhEn("已恢复区域 ", "Restored areas ") + cleared
                                : RtsI18n.zhEn("没有隐藏区域", "No hidden areas"));
                    });
            rx -= 32;
            ui.icon(rx, y + 5, 26, RtsIcons.Icon.LIST, cullListOpen ? "on" : "text",
                    RtsI18n.zhEn("隐藏区域", "Hidden areas") + " (" + cullCount + ")",
                    mx, my, () -> cullListOpen = !cullListOpen);
            rx -= 32;
            ui.icon(rx, y + 5, 26, RtsIcons.Icon.TARGET, cullSingleRevealMode ? "on" : "text",
                    cullSingleRevealMode ? RtsI18n.zhEn("框选隐藏", "Select areas to hide")
                            : RtsI18n.zhEn("逐个恢复", "Reveal individual blocks"), mx, my, () -> {
                        cullSingleRevealMode = !cullSingleRevealMode;
                        areaBox.reset();
                    });
            if (!cullSingleRevealMode && !areaBox.isIdle()) {
                rx -= 32;
                ui.icon(rx, y + 5, 26, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("取消选区", "Cancel selection"), mx, my, areaBox::reset);
            }
            if (!cullSingleRevealMode && areaBox.isReady()) {
                rx -= 32;
                ui.icon(rx, y + 5, 26, RtsIcons.Icon.CHECK, "primary",
                        RtsI18n.zhEn("确认隐藏 · Enter", "Hide selection · Enter"), mx, my, this::confirmActiveAreaBox);
            }
            String info = cullSingleRevealMode ? RtsI18n.zhEn("单格恢复", "Reveal block") : selectionSummary();
            fBold.draw(fBold.trim(info, rx - x - 18), x + 12, y + (h - fBold.height()) * 0.5,
                    cullSingleRevealMode ? pal.trmOk() : (areaBox.isReady() ? pal.trmWarn() : pal.ink));

            if (cullListOpen) {
                int popW = Math.min(w, 380);
                int rowH = 30;
                int shown = Math.min(cullBoxes.size(), 6);
                int popH = Math.max(58, 34 + Math.max(1, shown) * rowH + 8);
                int popX = x + w - popW;
                int popY = Math.max(12, y - popH - 8);
                recordPanel(popX, popY, popW, popH);
                CommanderSkin.window(pal, popX, popY, popW, popH, 0);
                RtsTrueTypeFont fCullSub = RtsTrueTypeFont.regular(11.0f);
                fBold.draw(RtsI18n.zhEn("隐藏区域", "Hidden areas"), popX + 12, popY + 9, pal.ink);
                if (cullBoxes.isEmpty()) {
                    fCullSub.draw(RtsI18n.zhEn("当前无隐藏范围。", "No hidden regions active."), popX + 12, popY + 34, pal.muted);
                } else {
                    int listTop = popY + 30;
                    int listH = popH - 36;
                    int vis = Math.max(1, listH / rowH);
                    int scroll = ui.registerScrollRegion("cull_box_list", popX + 6, listTop, popW - 12, listH, cullBoxes.size(), vis);
                    int ry = listTop;
                    for (int i = scroll; i < cullBoxes.size() && ry + 26 <= popY + popH - 4; i++) {
                        final com.gtnhrts.building.topdown.client.screen.culling.RtsCullingBox b = cullBoxes.get(i);
                        int bw = b.max().getX() - b.min().getX() + 1;
                        int bh = b.max().getY() - b.min().getY() + 1;
                        int bd = b.max().getZ() - b.min().getZ() + 1;
                        String desc = "#" + b.id() + "  " + bw + "×" + bh + "×" + bd
                                + "  (" + b.min().getX() + "," + b.min().getY() + "," + b.min().getZ() + ")";
                        ui.drawRow(popX + 8, ry, popW - 18, 26, false, false);
                        fCullSub.draw(fCullSub.trim(desc, popW - 102), popX + 14, ry + 7, pal.ink);
                        ui.drawIconTextButton(popX + popW - 84, ry + 2, 70, 22, null, RtsI18n.zhEn("恢复可见", "Restore"), "primary", mx, my, new Runnable() {
                            @Override
                            public void run() {
                                if (screen.removeCullingBox(b.id())) {
                                    showToast(RtsI18n.zhEn("已恢复隐藏范围 #" + b.id() + " 可见", "Restored hidden region #" + b.id()));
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
                String lbl = RtsI18n.zhEn("拆除 · ", "Demolish · ") + selectionSummary();
                fBold.draw(fBold.trim(lbl, Math.max(80, w - rightBlock - 14)), x + 12, y + (h - fBold.height()) * 0.5, pal.trmDanger());
                int rx = x + w - 8 - cancelW;
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消", "Cancel"), "ghost", mx, my, new Runnable() {
                    @Override public void run() { areaBox.reset(); showToast(RtsI18n.zhEn("已清空拆除框选区域", "Cleared demolish box selection")); }
                }, null);
                if (confirmW > 0) {
                    rx -= (confirmW + 6);
                    ui.drawIconTextButton(rx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK,
                            w < 450 ? RtsI18n.zhEn("确认拆除", "Demolish") : RtsI18n.zhEn("确认拆除 (Enter)", "Demolish (Enter)"),
                            "danger", mx, my, new Runnable() {
                                @Override public void run() { confirmActiveAreaBox(); }
                            }, null);
                }
            } else {
                int w = Math.min(maxW, 560);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int cx = x + 8;
                int dGap = 4;
                int modeW = (w - 16 - 26 - 4 * dGap) / 4;
                String[][] dm = {
                        { "SINGLE", RtsI18n.zhEn("添加单个方块", "Queue") },
                        { "BOX", RtsI18n.zhEn("框选", "Area") },
                        { "CONNECTED", RtsI18n.zhEn("连锁", "Chain") },
                        { "INSTANT", RtsI18n.zhEn("立即单拆", "Mine Now") }
                };
                for (final String[] m : dm) {
                    ui.drawIconTextButton(cx, y + 5, modeW, 26, null, m[1], m[0].equals(demoMode) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            demoMode = m[0];
                            areaBox.reset();
                            if ("BOX".equals(demoMode)) {
                                showToast(RtsI18n.zhEn(
                                        "选两个角 · 拖动手柄调整 · Enter 确认拆除",
                                        "Pick corners · Drag handles · Enter to demolish"));
                            } else {
                                showToast(RtsI18n.zhEn("拆除模式：", "Demolish mode: ") + m[1]);
                            }
                        }
                    }, null);
                    cx += modeW + dGap;
                }
                ui.icon(cx, y + 5, 26, demoSt.avoidAoETools ? RtsIcons.Icon.LOCK : RtsIcons.Icon.UNLOCK,
                        demoSt.avoidAoETools ? "on" : "danger", demoSt.avoidAoETools
                                ? RtsI18n.zhEn("已禁用范围工具，点击允许", "Area tools blocked. Click to allow")
                                : RtsI18n.zhEn("允许范围工具，点击禁用", "Area tools allowed. Click to block"),
                        mx, my, () -> demoApi.setAvoidAoETools(!demoSt.avoidAoETools));
            }
        } else if (activeTool == Tool.WRENCH) {
            final ForgeDirection[] dirs = { ForgeDirection.NORTH, ForgeDirection.EAST, ForgeDirection.SOUTH, ForgeDirection.WEST, ForgeDirection.UP, ForgeDirection.DOWN };
            String[] dLbls = {
                    RtsI18n.zhEn("北", "N"), RtsI18n.zhEn("东", "E"), RtsI18n.zhEn("南", "S"),
                    RtsI18n.zhEn("西", "W"), RtsI18n.zhEn("上", "U"), RtsI18n.zhEn("下", "D")
            };
            int w = Math.min(maxW, 286);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            int availDirs = w - 54;
            int dirGap = 4;
            int dirW = Math.max(22, Math.min(34, (availDirs - dirGap * (dirs.length - 1)) / dirs.length));
            int cx = x + 8;
            for (int i = 0; i < dirs.length; i++) {
                final ForgeDirection d = dirs[i];
                ui.drawIconTextButton(cx, y + 5, dirW, 26, null, dLbls[i], wrenchSide == d ? "on" : "ghost", mx, my, new Runnable() {
                    @Override public void run() { wrenchSide = d; }
                }, null);
                cx += dirW + dirGap;
            }
            ui.icon(x + w - 34, y + 5, 26, RtsIcons.Icon.TINKERS, "primary",
                    RtsI18n.zhEn("连接准星指向的管道或线缆", "Connect targeted pipe or cable"), mx, my, () -> {
                        BlockPos3 lp = RtsUiApi.world().getLookedBlockPos();
                        if (lp == null) {
                            showToast(RtsI18n.zhEn("请瞄准管道或线缆", "Target a pipe or cable"));
                            return;
                        }
                        showToast(RtsUiApi.world().wrenchConnect(lp, Collections.singletonList(wrenchSide)).message);
                    });
        } else if (activeTool == Tool.REGION) {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            var current = WorldBinding.get().overheadDraft();
            if (current != null) {
                int width = Math.min(maxW, 540);
                int left = centerMidX - width / 2;
                drawCapsuleBg(left, y, width, h, pal);
                BindingHud.badge(pal, BindingHud.icon(current), current.mode().rgb, left + 8, y + h / 2);
                boolean height = current.area.isReady();
                int actions = current.openOnPick() ? 76 : 108;
                int textWidth = width - actions - 38;
                fBold.draw(fBold.trimLabel(height ? current.prompt() : BindingHud.title(current), textWidth), left + 35, y + 10 - fBold.height() / 2, pal.ink);
                fReg.draw(fReg.trim(BindingHud.summary(current), textWidth), left + 35, y + 25 - fReg.height() / 2, pal.trmAccentText());
                LiquidGlassRenderer.drawRoundedRect(left + width - actions, y + 6, 1, h - 12, 0, pal.border);
                ui.icon(left + width - actions + 6, y+5, 26, RtsIcons.Icon.ROTATE, "text",
                        RtsI18n.zhEn("返回普通视角 · Tab", "Normal view · Tab"), mx, my, () -> WorldBinding.get().viewKey(Keyboard.KEY_TAB));
                if (!current.openOnPick()) ui.icon(left + width - 70, y+5, 26, RtsIcons.Icon.CHECK, "primary",
                        current.selecting() ? RtsI18n.zhEn("确认选择 · Enter", "Confirm · Enter")
                                : RtsI18n.zhEn("保存 · Enter", "Save · Enter"), mx, my, () -> finishSelection(true));
                ui.icon(left + width - 38, y+5, 26, RtsIcons.Icon.CLOSE, "text",
                        RtsI18n.zhEn("取消 · Esc", "Cancel · Esc"), mx, my, () -> finishSelection(false));
            } else if (draft != null && draft.machineIo != null) {
                drawMachineIoBar(draft.machineIo, centerMidX, maxW, y, h, mx, my, pal);
            } else if (draft != null || (isRegionBoxMode() && !areaBox.isIdle())) {
                int w = Math.min(maxW, 500);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int rx = x + w - 34;
                if (draft != null) {
                    ui.icon(rx, y + 5, 26, RtsIcons.Icon.CLOSE, "text", RtsI18n.zhEn("取消并返回", "Cancel and return"),
                            mx, my, this::cancelActiveRegionDraft);
                } else {
                    regionPageButton(rx, y + 5, mx, my);
                }
                if (!areaBox.isIdle()) {
                    rx -= 32;
                    ui.icon(rx, y + 5, 26, RtsIcons.Icon.REFRESH, "text",
                            RtsI18n.zhEn("重新框选", "Reset selection"), mx, my, areaBox::reset);
                }
                if (areaBox.isReady()) {
                    rx -= 32;
                    ui.icon(rx, y + 5, 26, RtsIcons.Icon.SAVE, "primary",
                            RtsI18n.zhEn("保存 · Enter", "Save · Enter"), mx, my, this::confirmActiveAreaBox);
                }
                String kind = draft == null ? regionAction.label() : formatDraftKindLabel(draft);
                String detail = selectionSummary();
                if (RegionDrawDraft.drawingFarm() && areaBox.isReady()) {
                    detail = areaBox.getWidth() + "×" + areaBox.getDepth()
                            + RtsI18n.zhEn(" · 作物架 Y=", " · Crop sticks Y=") + (areaBox.getMinY() + 1);
                }
                String label = kind + " · " + detail;
                if (draft != null && !draft.label.isBlank() && !draft.label.equals(kind)) {
                    label += " · " + draft.label;
                }
                fBold.draw(fBold.trim(label, rx - x - 18), x + 12, y + (h - fBold.height()) * 0.5,
                        regionKindColor(getRegionPreviewColorKind(), pal));
                if (mx >= x && mx < rx && my >= y && my < y + h) {
                    ui.deferTooltip(draft == null ? kind : draft.label, kind + " · " + detail, mx, my);
                }
            } else {
                int w = Math.min(maxW, 390);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                boolean isLineKind = regionAction == RegionAction.LINE;
                int jumpW = 26;
                int modeBtnW = w < 330 ? 70 : 100;
                RegionAction[] actions = RegionAction.values();
                String[] labels = new String[actions.length];
                for (RegionAction action : actions) labels[action.ordinal()] = action.label();
                ui.drawDropdown("b3d_region_target", x + 8, y + 5, w - 24 - jumpW - modeBtnW, 26,
                        regionAction.label(), labels, regionAction.ordinal(), mx, my, index -> {
                            areaBox.reset();
                            regionAction = actions[index];
                            if (regionAction == RegionAction.LINE) regionMode = "BOX";
                        });
                int modeX = x + w - 8 - jumpW - 4 - modeBtnW;
                if (isLineKind) {
                    ui.drawButton(null, modeX, y+5, modeBtnW, 26, RtsI18n.zhEn("编辑产线","Lines"),
                            "primary", mx, my, () -> returnToCommanderStorage("lines"));
                } else {
                    boolean isBox = "BOX".equals(regionMode);
                    ui.drawIconTextButton(modeX, y + 5, modeBtnW, 26, null,
                            isBox ? RtsI18n.zhEn("框选", "Box") : RtsI18n.zhEn("单格", "Single"),
                            isBox ? "primary" : "on", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            regionMode = "BOX".equals(regionMode) ? "SINGLE" : "BOX";
                            areaBox.reset();
                            showToast("BOX".equals(regionMode)
                                    ? RtsI18n.zhEn("选两个角 · 拖动手柄调整 · Enter 保存",
                                            "Pick corners · Drag handles · Enter to save")
                                    : singleRegionHint());
                        }
                    }, null);
                }
                regionPageButton(x + w - 8 - jumpW, y + 5, mx, my);
            }
        } else {
            int w = Math.min(maxW, 240);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            ui.drawIconTextButton(x + 6, y + 5, 88, 26, RtsIcons.Icon.WORLD,
                    RtsI18n.zhEn("寻路", "Walk"), "walk".equals(navAction) ? "on" : "text", mx, my, () -> navAction = "walk", null);
            ui.drawIconTextButton(x + 100, y + 5, 96, 26, RtsIcons.Icon.TARGET,
                    RtsI18n.zhEn("右键交互", "Use"), "use".equals(navAction) ? "on" : "text", mx, my, () -> navAction = "use", null);
            ui.icon(x + w - 34, y + 5, 26, RtsIcons.Icon.PLAY, "primary",
                    RtsI18n.zhEn("对准星目标执行", "Apply to targeted block"), mx, my, () -> {
                        WorldNavUiApi wn = RtsUiApi.world();
                        BlockPos3 lp = wn.getLookedBlockPos();
                        if (lp == null) showToast(RtsI18n.zhEn("准星未指向方块", "No block targeted"));
                        else executeNavToolAction(wn, lp);
                    });
        }
    }

    private void finishSelection(boolean save) {
        String message = WorldBinding.get().finishFromAbove(save);
        if (!message.isEmpty()) showToast(message);
    }

    private void regionPageButton(int x, int y, int mx, int my) {
        boolean line = regionAction == RegionAction.LINE;
        ui.icon(x, y, 26, RtsIcons.Icon.LIST, "text",
                line ? RtsI18n.zhEn("管理产线", "Manage lines") : RtsI18n.zhEn("工作区", "Work area"),
                mx, my, () -> {
                    if (line) returnToCommander(LiquidCommanderScreen.Route.LINES);
                    else returnToDevicePage();
                });
    }

    private void confirmBlueprintPreview() {
        if (BlueprintPanel.confirmPinnedPreview()) {
            invalidateHudDataCaches();
        } else {
            showToast(BlueprintPanel.lastStatusMessage());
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

    private void drawMachineIoBar(MachineIoDraft io, int centerX, int maxW, int y, int h, int mx, int my,
                                  RtsTheme.Palette palette) {
        int width = Math.min(maxW, 720);
        int x = centerX - width / 2;
        drawCapsuleBg(x, y, width, h, palette);
        int actionWidth = width >= 490 ? 72 : 34;
        int pointWidth = (width - 24 - actionWidth * 2) / 3;
        int left = x + 6;
        for (MachineIoDraft.Point point : MachineIoDraft.Point.values()) {
            BlockPos3 pos = io.pos(point);
            String label = point.label();
            if (pos != null) label += pointWidth >= 160 ? " " + pos : " ✓";
            var icon = switch (point) {
                case MACHINE -> RtsIcons.Icon.CUBE_3D;
                case INPUT -> RtsIcons.Icon.DOWNLOAD;
                case OUTPUT -> RtsIcons.Icon.SEND;
            };
            ui.drawIconTextButton(left, y + 5, pointWidth - 3, 26, pointWidth >= 100 ? icon : null, label,
                    io.next() == point ? "on" : "ghost", mx, my,
                    () -> { io.select(point); showToast(io.prompt()); }, null);
            left += pointWidth;
        }
        ui.drawIconTextButton(left, y + 5, actionWidth, 26, RtsIcons.Icon.CHECK,
                actionWidth > 40 ? RtsI18n.zhEn("保存", "Save") : "", io.ready() ? "primary" : "ghost",
                mx, my, this::saveMachineIo, null);
        ui.drawIconTextButton(left + actionWidth + 4, y + 5, actionWidth, 26, RtsIcons.Icon.CLOSE,
                actionWidth > 40 ? RtsI18n.zhEn("取消", "Back") : "", "ghost",
                mx, my, this::cancelActiveRegionDraft, null);
    }

    private void saveMachineIo() {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        if (draft == null || draft.machineIo == null) return;
        UiActionResult result = RegionDrawDraft.commitActive(null, null);
        if (!result.ok) {
            showToast(result.message);
            return;
        }
        areaBox.reset();
        postGlobalToast(result.message);
        returnFromRegionDraft(draft);
    }

    private void confirmActiveAreaBox() {
        if (!areaBox.isReady()) {
            showToast(RtsI18n.zhEn("请先在世界选定角点 1 与角点 2", "Select Corner 1 and Corner 2 in the world first"));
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
                showToast(RtsI18n.zhEn(
                        "已选定蓝图区域 " + sizeDesc + "，请在弹窗输入名称保存",
                        "Selected blueprint area " + sizeDesc + " · Enter a name in the dialog to save"));
            } else {
                showToast(RtsI18n.zhEn("选区内无可采集方块或正在保存其他蓝图", "No capturable blocks in box or another save is busy"));
            }
            return;
        }
        if (activeTool == Tool.CULLING) {
            boolean ok = screen != null && screen.addCullingBox(minX, minY, minZ, maxX, maxY, maxZ);
            areaBox.reset();
            showToast(ok
                    ? RtsI18n.zhEn(
                            "已隐藏遮蔽区域 " + sizeDesc + "（共 " + screen.getActiveCullingBoxCount() + " 个裁剪盒）",
                            "Hidden culling area " + sizeDesc + " (" + screen.getActiveCullingBoxCount() + " active boxes)")
                    : RtsI18n.zhEn("无法添加遮蔽裁剪盒", "Failed to add culling box"));
            return;
        }
        if (activeTool == Tool.REGION) {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null) {
                UiActionResult res = RegionDrawDraft.commitActive(pMin, pMax);
                areaBox.reset();
                if (RegionDrawDraft.getActive() == draft && !res.ok) {
                    showToast(res.message);
                    return;
                }
                String msg = (res != null && res.message != null && !res.message.isEmpty())
                        ? res.message : RtsI18n.zhEn("已保存 3D 区域 (" + sizeDesc + ")", "Saved 3D region (" + sizeDesc + ")");
                postGlobalToast(msg);
                returnFromRegionDraft(draft);
                return;
            }
            if (regionAction == RegionAction.LINE) {
                String nm = RtsI18n.zhEn("3D 产线 #", "3D Line #") + (RtsUiApi.lines().getAllLines().size() + 1);
                UiActionResult res = RtsUiApi.lines().createLineInRegion(nm, ProductionLine.Mode.PASSIVE, pMin, pMax);
                areaBox.reset();
                showToast((res != null && res.message != null && !res.message.isEmpty())
                        ? res.message : RtsI18n.zhEn("已创建 3D 产线区域：" + nm + " (" + sizeDesc + ")", "Created 3D line region: " + nm + " (" + sizeDesc + ")"));
            } else {
                var rules = com.gtnhrts.world.StorageAccessConfig.get();
                rules.ensureLoadedCurrent();
                String label = regionAction.label();
                var region = new com.gtnhrts.world.PassiveBlacklistStore.Region(label,
                        pMin.x, pMin.y, pMin.z, pMax.x, pMax.y, pMax.z);
                if (regionAction == RegionAction.PROTECT)
                    com.gtnhrts.world.PassiveBlacklistStore.get().addRegion(region);
                else rules.setRemovedArea(region, !regionAction.machines(), regionAction.removing());
                areaBox.reset();
                showToast(label + " · " + sizeDesc);
                invalidateHudDataCaches();
            }
        }
    }

    private void cancelActiveRegionDraft() {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        areaBox.reset();
        RegionDrawDraft.clear();
        postGlobalToast(RtsI18n.zhEn("已取消 3D 区域划定", "Cancelled 3D region selection"));
        returnFromRegionDraft(draft);
    }

    private void returnFromRegionDraft(RegionDrawDraft draft) {
        if (draft != null && draft.kind == RegionDrawDraft.TargetKind.WORK_AREA) {
            returnToCommanderStorage("areas");
        } else if (draft != null && RegionDrawDraft.ROUTE_CROPS.equals(draft.returnRouteName)) {
            returnToCommander(LiquidCommanderScreen.Route.SPECIAL);
        } else if (draft != null && RegionDrawDraft.ROUTE_LINES.equals(draft.returnRouteName)) {
            returnToCommander(LiquidCommanderScreen.Route.LINES);
        } else {
            returnToDevicePage();
        }
    }

    private void returnToDevicePage() {
        returnToCommanderStorage(regionAction.machines() ? "machines" : "storage");
    }

    private void returnToCommanderStorage(String tab) {
        if (controller != null && controller.isEnabled()) {
            controller.setLocalCameraEnabled(false, false);
        }
        LiquidCommanderScreen next = new LiquidCommanderScreen(LiquidCommanderScreen.Route.STORAGE);
        next.openStorageSubTab(tab);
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
                showToast(RtsI18n.zhEn("请先在热键槽或主手选择要交互使用的物品", "Select an item in hotbar slot or main hand first"));
                return;
            }
            showToast(wn.useItemOnBlock(pos, key, 1, ForgeDirection.UP).message);
        } else {
            showToast(wn.walkTo(pos, 1).message);
        }
    }

    private void drawCapsuleBg(int x, int y, int w, int h, RtsTheme.Palette pal) {
        recordPanel(x, y, w, h);
        CommanderSkin.panel(pal, x, y, w, h);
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
                            showToast(RtsI18n.zhEn("建筑朝向：", "Placement facing: ") + ProjectionManager.facingLabel(fd));
                        }
                    }));
        }
        cachedFacingMenuDir = currentFacing;
        cachedFacingMenuOpts = built;
        return built;
    }

    private void drawCoordinates(BuilderHudLayout hud, int mx, int my, RtsTheme.Palette p) {
        int w = hud.coordinates(), h = hud.inlineCoordinates() ? 17 : 54;
        int x = hud.right() - 10 - w, y = hud.dock() + (hud.inlineCoordinates() ? 57 : 0);
        var hit = screen.pickBlockHit();
        var pos = hit == null ? null : hit.getBlockPos();
        String coordinates = pos == null ? "—" : pos.getX() + "  " + pos.getY() + "  " + pos.getZ();
        String size = isAreaBoxModeActive() && areaBox.isReady()
                ? areaBox.getWidth() + " × " + areaBox.getHeight() + " × " + areaBox.getDepth() : "";
        String detail = !size.isEmpty() ? size : RtsI18n.zhEn("指向方块", "Target block");
        drawCapsuleBg(x,y,w,h,p);
        var font = RtsTrueTypeFont.mono(11, true);
        if (hud.inlineCoordinates()) {
            String label = size.isEmpty() ? coordinates : size;
            font.drawCentered(font.trim(label, w - 12),x + w * .5,y + (h - font.height()) * .5,p.ink);
        } else {
            var caption = RtsTrueTypeFont.regular(11);
            caption.drawCentered(caption.trim(detail,w - 12),x + w * .5,y + 16 - caption.height() * .5,
                    size.isEmpty() ? p.muted : p.trmAccentText());
            font.drawCentered(font.trim(coordinates,w - 12),x + w * .5,y + 36 - font.height() * .5,p.ink);
        }
        if (mx >= x && mx < x + w && my >= y && my < y + h)
            ui.deferTooltip("XYZ   " + coordinates,detail,mx,my);
    }

    private void renderBottomDock(Minecraft mc, FontRenderer fr, BuilderHudLayout hud,
                                  int h, int mx, int my, RtsTheme.Palette pal,
                                  final ProjectionUiApi projApi, final ProjectionUiApi.ProjectionStatusSnapshot projSt) {
        int x = hud.left() + 10, y = hud.dock();
        boolean compact = hud.compact();
        int slotSz = compact ? 30 : 40;
        int slotGap = compact ? 3 : 5;
        int slotsW = hotbar.length * slotSz + (hotbar.length - 1) * slotGap;
        int facW = compact ? 72 : 94;
        int size = compact ? 28 : 32;
        int ctlGap = compact ? 4 : 5;
        int controlsW = facW + 4 * (ctlGap + size);
        int totalW = 10 + slotsW + 16 + controlsW + 10;
        recordPanel(x, y, totalW, h);
        CommanderSkin.window(pal, x, y, totalW, h, 0);
        drawCoordinates(hud,mx,my,pal);

        // 6 个快捷栏槽位（左键切换选中槽位，空手右键清空该槽位！）
        int sx = x + 10;
        int sy = y + (h - slotSz) / 2;
        RtsTrueTypeFont fNum = RtsTrueTypeFont.mono(9.5f, true);
        int itemPad = Math.max(5, (slotSz - 24) / 2);
        for (int i = 0; i < hotbar.length; i++) {
            final int idx = i;
            HotbarSlot slot = hotbar[i];
            boolean active = i == hotbarIdx;
            boolean hov = mx >= sx && mx < sx + slotSz && my >= sy && my < sy + slotSz;
            CommanderSkin.backpackSlot(pal, sx, sy, slotSz, slotSz, hov, active, false);
            fNum.draw(String.valueOf(i + 1), sx + 4, sy + 2, active ? pal.trmAccentText() : pal.muted);
            if (slot.stack != null) {
                LiquidWidgets.drawItemStack(mc, fr, slot.stack, sx + itemPad, sy + itemPad + 1);
                if (slot.multiblock) LiquidGlassRenderer.drawCircle(sx + slotSz - 6, sy + 6, 3, pal.trmWarn());
            }
            if (hov) {
                String name = slot.stack == null ? RtsI18n.zhEn("空槽位", "Empty slot") : slot.displayName;
                if (slot.multiblock) name += RtsI18n.zhEn(" · 多方块", " · Multiblock");
                ui.deferTooltip(name, RtsI18n.zhEn("左键选中 · 空手右键清空", "Click to select · Empty-hand right-click to clear"), mx, my);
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
                        showToast(hadItem
                                ? RtsI18n.zhEn("已清空热键槽 [" + (idx + 1) + "]", "Cleared Slot [" + (idx + 1) + "]")
                                : RtsI18n.zhEn("热键槽 [" + (idx + 1) + "] 已为空", "Slot [" + (idx + 1) + "] is already empty"));
                    }
                }
            });
            sx += slotSz + slotGap;
        }

        // 细线分隔条
        int divX = x + 10 + slotsW + 8;
        LiquidGlassRenderer.drawRoundedRect(divX, y + 12, 1.0, h - 24, 0.5, pal.trmHairline());

        // 功能控制胶囊组
        int cx = divX + 8;
        int by = y + (h - size) / 2;

        // 朝向选择器（向上展开 TRM 北/东/南/西菜单；菜单关闭时零对象分配！）
        String facLbl = ProjectionManager.facingLabel(projSt.placementFacing);
        List<LiquidWidgets.MenuOption> facOpts = ui.isPopupOpen("b3d_facing")
                ? getOrBuildFacingMenuOptions(projApi, projSt.placementFacing)
                : Collections.<LiquidWidgets.MenuOption>emptyList();
        ui.drawMenuTrigger("b3d_facing", cx, by, facW, size, compact ? null : RtsIcons.Icon.WORLD, facLbl,
                false, true, false, RtsI18n.zhEn("建筑朝向", "Facing"), RtsI18n.zhEn("R 旋转", "R Rotate"), new Runnable() {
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

        ui.icon(cx, by, size, RtsIcons.Icon.CUBE_3D, projSt.projectionModeEnabled ? "on" : "text",
                projSt.projectionModeEnabled ? RtsI18n.zhEn("隐藏投影，已有建造任务继续执行", "Hide projections, keep existing build tasks running")
                        : RtsI18n.zhEn("显示投影", "Show projections"), mx, my, () -> {
                    projApi.toggleProjectionMode();
                    cancelPinnedMultiblock();
                    invalidateHudDataCaches();
                });
        cx += size + ctlGap;
        ui.icon(cx, by, size, RtsIcons.Icon.BOLT, projSt.autoBuildEnabled ? "on" : "text",
                projSt.autoBuildEnabled ? RtsI18n.zhEn("暂停自动建造", "Pause auto-build")
                        : RtsI18n.zhEn("开启自动建造", "Start auto-build"), mx, my, () -> {
                    boolean on = projApi.toggleAutoBuild();
                    invalidateHudDataCaches();
                    showToast(on ? RtsI18n.zhEn("自动建造已开启", "Auto-build started")
                            : RtsI18n.zhEn("自动建造已暂停", "Auto-build paused"));
                });
        cx += size + ctlGap;
        ui.icon(cx, by, size, RtsIcons.Icon.STORAGE, projSt.useAe2DirectPickBlock ? "on" : "text",
                projSt.useAe2DirectPickBlock ? RtsI18n.zhEn("关闭 AE2 直取", "Disable AE2 pull")
                        : RtsI18n.zhEn("开启 AE2 直取", "Enable AE2 pull"), mx, my, () -> {
                    projApi.setUseAe2DirectPickBlock(!projSt.useAe2DirectPickBlock);
                    invalidateHudDataCaches();
                });
        cx += size + ctlGap;
        ui.icon(cx, by, size, RtsIcons.Icon.STOP, "danger",
                RtsI18n.zhEn("急停所有建造和拆除任务", "Stop all building and demolition"), mx, my, () -> {
                    RtsUiApi.get().stopAll(true);
                    projApi.setAutoBuildEnabled(false);
                    RtsUiApi.demolition().setAutoDemolishEnabled(false);
                    invalidateHudDataCaches();
                    MuoniumIslandBridge.publishNotice(
                            RtsI18n.zhEn("一键急停", "Emergency Stop"),
                            RtsI18n.zhEn("3D 自动建造与拆除已全部停止", "Stopped all 3D auto-build and demolish tasks"),
                            "err");
                    showToast(RtsI18n.zhEn("已紧急停止所有自动建造与拆除", "Emergency stopped all auto-build and demolish tasks"));
                });
    }

    private String singleRegionHint() {
        if (regionAction == RegionAction.PROTECT) {
            return RtsI18n.zhEn("点击方块开启或关闭保护", "Single block · Click to toggle passive protection");
        }
        return RtsI18n.zhEn("单格模式 · 左键应用 · 右键解除拉黑",
                "Single block · LMB apply · RMB unblock");
    }

    private void returnToCommander(LiquidCommanderScreen.Route targetRoute) {
        if (controller != null && controller.isEnabled()) {
            controller.setLocalCameraEnabled(false, false);
        }
        Minecraft.getMinecraft().displayGuiScreen(new LiquidCommanderScreen(targetRoute));
    }

    // ======================== 输入路由（MC GUI 坐标 -> Hi-DPI CSS 像素） ========================

    private boolean draggingFlightZone;
    private int zoneStartX, zoneStartY;

    public boolean mouseClicked(int mcMouseX, int mcMouseY, int button) {
        if (screen == null) return false;
        Minecraft mc = screen.getMinecraft();
        if (mc == null) return false;
        UiScaleFrame.update(mc);
        int vmx = UiScaleFrame.fromMcGuiX(mcMouseX, screen.width);
        int vmy = UiScaleFrame.fromMcGuiY(mcMouseY, screen.height);

        if (overlays.isOpen()) {
            overlays.click(ui, vmx, vmy, button);
            NeiBridge.clearNeiTextFocus();
            invalidateHudDataCaches();
            return true;
        }
        if (ui.handleMouseClicked(vmx, vmy, button)) {
            NeiBridge.clearNeiTextFocus();
            invalidateHudDataCaches();
            return true;
        }
        if (containsMc(mcMouseX, mcMouseY)) {
            return true;
        }
        if ((button == 0 || button == 1) && screen.isWorldArea(mcMouseX, mcMouseY)) {
            var selection = WorldBinding.get().overheadDraft();
            if (selection != null) {
                var hit = screen.pickBlockHit();
                var p = hit == null ? null : hit.getBlockPos();
                draggingFlightZone = button == 0 && p != null && selection.flightZone() && selection.area.isIdle();
                zoneStartX = mcMouseX;
                zoneStartY = mcMouseY;
                showToast(WorldBinding.get().pickFromAbove(p == null ? null :
                        new BlockPos3(p.getX(),p.getY(),p.getZ()), button == 1));
                return true;
            }
            MachineIoDraft io = RegionDrawDraft.machineIo();
            if (activeTool == Tool.REGION && io != null) {
                if (button == 1) {
                    io.undo();
                    showToast(io.prompt());
                } else {
                    RayTraceResult hit = screen.pickBlockHit();
                    if (hit != null && hit.getBlockPos() != null) {
                        var p = hit.getBlockPos();
                        showToast(RtsUiApi.lines().pickMachineIo(new BlockPos3(p.getX(), p.getY(), p.getZ())).message);
                    } else showToast(io.prompt());
                }
                return true;
            }
            // Bug #16：单区域恢复（Shift+右键点击任意透视剔除框）及单方块显形模式
            if (activeTool == Tool.CULLING) {
                if (button == 1 && net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) {
                    com.gtnhrts.building.topdown.client.screen.culling.RtsCullingBox picked = screen.pickCullingBoxAtCursor();
                    if (picked != null && screen.removeCullingBox(picked.id())) {
                        showToast(RtsI18n.zhEn("已恢复区域 #", "Restored area #") + picked.id());
                        return true;
                    }
                    showToast(RtsI18n.zhEn("准星未指向任何隐藏范围", "Crosshair is not pointing at any hidden region"));
                    return true;
                }
                if (cullSingleRevealMode && button == 0) {
                    com.gtnhrts.building.topdown.platform.math.BlockPos revealed = screen.revealCulledBlockAtCursor();
                    if (revealed != null) {
                        showToast(RtsI18n.zhEn(
                                "已恢复单格可见 (" + revealed.getX() + ", " + revealed.getY() + ", " + revealed.getZ() + ")",
                                "Revealed block (" + revealed.getX() + ", " + revealed.getY() + ", " + revealed.getZ() + ")"));
                    } else {
                        showToast(RtsI18n.zhEn("准星位置未被隐藏（请指向已隐藏区域内的方块）", "Target block is not hidden (aim inside a culled region)"));
                    }
                    return true;
                }
            }
            // 统一的 3D 空间框选状态机，覆盖 DEMOLISH(BOX)、BLUEPRINT(采样)、CULLING 以及 REGION(BOX/草稿)：
            // 左键（button == 0）依次标定对角点 1 / 对角点 2；右键（button == 1）取消当前框选！
            if (isAreaBoxModeActive()) {
                if (button == 1) {
                    areaHandles.clear();
                    if (areaBox.cancelOnRightClick(button)) {
                        showToast(RtsI18n.zhEn("已取消当前框选", "Cancelled current box selection"));
                    }
                    return true;
                }
                // 先检查可见手柄，底面即使在地下也可以拖动。
                if (areaHandles.press(vmx, vmy)) return true;
                RayTraceResult hit = screen.pickBlockHit();
                if (hit != null && hit.getBlockPos() != null) {
                    int bx = hit.getBlockPos().getX();
                    int by = hit.getBlockPos().getY();
                    int bz = hit.getBlockPos().getZ();
                    if (areaBox.isIdle() || areaBox.isReady()) {
                        areaBox.setCornerA(bx, by, bz);
                        showToast(RtsI18n.zhEn("角点 1 ", "Corner 1 ") + "(" + bx + ", " + by + ", " + bz + ")");
                    } else {
                        if (RegionDrawDraft.drawingFarm()) {
                            if (by != areaBox.getMinY()) {
                                showToast(RtsI18n.zhEn("请在同一高度选角，Y=", "Pick a corner at Y=") + areaBox.getMinY());
                                return true;
                            }
                            areaBox.setCornerB(bx, by, bz);
                            return true;
                        }
                        areaBox.setCornerB(bx, by, bz);
                    }
                } else {
                    showToast(RtsI18n.zhEn("请将准星对准实体方块再点击选定角点", "Aim at a solid block to pick a corner"));
                }
                return true;
            }
            // 非放置类的专用单方块工具交互（DEMOLISH / WRENCH / REGION 单格 / NAV）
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
                        if (regionAction == RegionAction.PROTECT) {
                            boolean added = RtsUiApi.storage().togglePassiveBlock(pos);
                            showToast((added ? RtsI18n.zhEn("已保护 ", "Protected ") : RtsI18n.zhEn("已解除保护 ", "Unprotected ")) + pos);
                        } else {
                            boolean remove = button == 0 && regionAction.removing();
                            var rules = com.gtnhrts.world.StorageAccessConfig.get();
                            rules.setRemoved(List.of(pos), !regionAction.machines(), remove);
                            showToast((remove ? RtsI18n.zhEn("已拉黑 ", "Blacklisted ") : RtsI18n.zhEn("已解除拉黑 ", "Unblocked ")) + pos);
                        }
                        invalidateHudDataCaches();
                    } else if (activeTool == Tool.NAV) {
                        executeNavToolAction(RtsUiApi.world(), pos);
                    }
                }
                return true;
            }
        }
        return false;
    }

    public boolean mouseDragged(int mcMouseX, int mcMouseY) {
        if (draggingFlightZone && WorldBinding.get().overheadDraft() != null) return true;
        if (screen == null || screen.getMinecraft() == null) return false;
        UiScaleFrame.update(screen.getMinecraft());
        int x = UiScaleFrame.fromMcGuiX(mcMouseX, screen.width);
        int y = UiScaleFrame.fromMcGuiY(mcMouseY, screen.height);
        if (overlays.isOpen()) {
            if (!overlays.drag(x, y, 0, 0)) ui.handleMouseDragged(x);
            return true;
        }
        if (areaHandles.drag(x, y)) return true;
        ui.handleMouseDragged(x);
        return overlays.isOpen();
    }

    public boolean mouseReleased(int mcMouseX, int mcMouseY, int button) {
        ui.handleMouseReleased();
        if (button == 0 && draggingFlightZone) {
            draggingFlightZone = false;
            var draft = WorldBinding.get().overheadDraft();
            // 短点保留第一个角，拖到另一格松开则直接锁定矩形。
            if (draft != null && draft.flightZone() && !draft.area.isReady()
                    && Math.hypot(mcMouseX - zoneStartX, mcMouseY - zoneStartY) >= 3
                    && screen.isWorldArea(mcMouseX,mcMouseY) && !containsMc(mcMouseX,mcMouseY)) {
                var hit = screen.pickBlockHit();
                var p = hit == null ? null : hit.getBlockPos();
                if (p != null) {
                    var opposite = new BlockPos3(p.getX(),p.getY(),p.getZ());
                    if (!opposite.equals(draft.area.getCornerA()))
                        showToast(WorldBinding.get().pickFromAbove(opposite, false));
                }
            }
            return true;
        }
        if (screen != null && overlays.release(UiScaleFrame.fromMcGuiX(mcMouseX, screen.width),
                UiScaleFrame.fromMcGuiY(mcMouseY, screen.height), button)) return true;
        if (overlays.isOpen()) return true;
        if (button != 0 || areaHandles.activeFace() == null) return false;
        mouseDragged(mcMouseX, mcMouseY);
        areaHandles.release();
        return true;
    }

    public boolean mouseScrolled(double mcMouseX, double mcMouseY, double scrollY) {
        if (screen == null || screen.getMinecraft() == null || scrollY == 0.0D) return false;
        if (areaHandles.activeFace() != null) return true;
        int wheel = (int) Math.round(scrollY * 120.0D);
        if (wheel == 0) {
            wheel = scrollY > 0.0D ? 120 : -120;
        }
        UiScaleFrame.update(screen.getMinecraft());
        int vmx = UiScaleFrame.fromMcGuiX((int) Math.round(mcMouseX), screen.width);
        int vmy = UiScaleFrame.fromMcGuiY((int) Math.round(mcMouseY), screen.height);
        if (overlays.isOpen()) {
            overlays.scrollAt(vmx, vmy, wheel);
            return true;
        }
        var selection = WorldBinding.get().overheadDraft();
        if (selection != null && !containsMc(mcMouseX, mcMouseY)
                && selection.scrollHeight(scrollY, GuiScreen.isShiftKeyDown(), WorldBinding.altHeld())) {
            return true;
        }
        if (selection != null && selection.availableModes().size() > 1 && !containsMc(mcMouseX, mcMouseY)) {
            selection.cycleWheel(wheel);
            return true;
        }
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
            if (RegionDrawDraft.drawingFarm()) return true;
            boolean adjustBottom = false;
            boolean altDown = false;
            try {
                adjustBottom = GuiScreen.isShiftKeyDown();
                altDown = Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU);
            } catch (Throwable ignored) {}
            if (areaBox.adjustHeightFromScroll(scrollY, adjustBottom, altDown)) {
                showToast(RtsI18n.zhEn(
                        (adjustBottom ? ("底面 Y=" + areaBox.getMinY()) : ("顶面 Y=" + areaBox.getMaxY()))
                                + " · 尺寸 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                + " (" + areaBox.getVolume() + "格)",
                        (adjustBottom ? ("Bottom Y=" + areaBox.getMinY()) : ("Top Y=" + areaBox.getMaxY()))
                                + " · Size " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                + " (" + areaBox.getVolume() + " blocks)"));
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
        if (WorldBinding.get().overheadDraft() != null) {
            if (WorldBinding.get().viewKey(keyCode)) return true;
            if (keyCode == Keyboard.KEY_ESCAPE || keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                finishSelection(keyCode != Keyboard.KEY_ESCAPE);
                return true;
            }
        }

        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            if (activeTool == Tool.REGION && RegionDrawDraft.machineIo() != null) {
                saveMachineIo();
                return true;
            }
            if (isAreaBoxModeActive()) {
                confirmActiveAreaBox();
                return true;
            }
            if (hasPinnedMultiblock()) {
                confirmPinnedMultiblock(Minecraft.getMinecraft());
                return true;
            }
            if (activeTool == Tool.BLUEPRINT && !BlueprintPanel.isCaptureModeActive() && BlueprintPanel.hasPinnedPreview()) {
                confirmBlueprintPreview();
                return true;
            }
        }
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (ui.handleEscape()) return true;
            if (overlays.isOpen()) { overlays.close(ui); return true; }
            if (activeTool == Tool.REGION && RegionDrawDraft.machineIo() != null) {
                cancelActiveRegionDraft();
                return true;
            }
            if (activeDrawer != null) {
                activeDrawer = null;
                projClearGuard.disarm();
                demoClearGuard.disarm();
                return true;
            }
            if (hasPinnedMultiblock()) {
                cancelPinnedMultiblock();
                showToast(RtsI18n.zhEn("已取消多方块整机预览", "Cancelled multiblock preview"));
                return true;
            }
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null && draft.kind == RegionDrawDraft.TargetKind.WORK_AREA) {
                cancelActiveRegionDraft();
                return true;
            }
            if (isAreaBoxModeActive() && !areaBox.isIdle()) {
                areaBox.reset();
                showToast(RtsI18n.zhEn("已清空当前 3D 框选区域", "Cleared current 3D box selection"));
                return true;
            }
            if (bpCaptureBoxMode || BlueprintPanel.isCaptureModeActive()) {
                bpCaptureBoxMode = false;
                areaBox.reset();
                if (BlueprintPanel.isCaptureModeActive()) BlueprintPanel.cancelCaptureFromClick();
                showToast(RtsI18n.zhEn("已退出蓝图收集模式", "Exited blueprint capture mode"));
                return true;
            }
            if (activeTool == Tool.BLUEPRINT && (!selectedBpFile.isEmpty() || !getSelectedBlueprintFileSafe().isEmpty())) {
                selectedBpFile = "";
                BlueprintPanel.clearSelectedBlueprint();
                showToast(RtsI18n.zhEn("已取消选中蓝图", "Deselected blueprint"));
                return true;
            }
            if (RegionDrawDraft.getActive() != null) {
                cancelActiveRegionDraft();
                return true;
            }
            return false; // 交由 BuilderScreen 正常执行退出流程
        }
        if (overlays.isOpen()) return true;

        // 数字键 1-6 快速切换快捷栏槽位（仅在无文本输入框聚焦时生效）
        if (keyCode >= Keyboard.KEY_1 && keyCode <= Keyboard.KEY_6) {
            cancelPinnedMultiblock();
            applyHotbarSlot(keyCode - Keyboard.KEY_1);
            return true;
        }
        // Ctrl+Z 跨投影与拆除队列统一撤销
        if (keyCode == Keyboard.KEY_Z && GuiScreen.isCtrlKeyDown()) {
            performUnifiedUndo();
            return true;
        }
        // Ctrl+[ / Ctrl+] 切换材质风格，单独按方括号仍然调整相机移速。
        if (HudLogic.shouldCycleThemeOnBracketKey(typedChar, keyCode, GuiScreen.isCtrlKeyDown())) {
            RtsTheme.ThemeDef next = RtsTheme.cycle(HudLogic.themeCycleDirection(typedChar, keyCode));
            showToast(RtsI18n.zhEn("已切换主题：", "Theme switched: ") + next.shortName());
            return true;
        }
        return false;
    }

    private static String heightHint() {
        return RtsI18n.zhEn("输入高度 · 滚轮调顶 · Shift+滚轮调底 · Alt ±4 · Enter 确认",
                "Enter height · Wheel top · Shift+wheel base · Alt ±4 · Enter confirm");
    }

    private void renderHeight(FontRenderer fr, int center, int y, int mx, int my, RtsTheme.Palette pal) {
        var draft = WorldBinding.get().overheadDraft();
        if (draft == null ? !isAreaBoxModeActive() || !areaBox.isReady() || RegionDrawDraft.drawingFarm()
                : !draft.area.isReady()) {
            if (boxHeight.id.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
            displayedHeight = -1;
            return;
        }
        int height = draft == null ? areaBox.getHeight() : draft.height();
        if (height != displayedHeight || !boxHeight.id.equals(ui.getFocusedInputId())) {
            boxHeight.value = Integer.toString(height);
            displayedHeight = height;
        }
        int x = center - 96;
        drawCapsuleBg(x, y, 192, 36, pal);
        RtsTrueTypeFont.bold(12).draw(RtsI18n.zhEn("高度", "Height"), x + 9, y + 10, pal.ink);
        ui.drawTextInput(fr, boxHeight, x + 85, y + 5, 66, 26);
        for (int delta : new int[]{-1, 1}) {
            ui.icon(x + (delta < 0 ? 53 : 157), y + 5, 26, delta < 0 ? RtsIcons.Icon.MINUS : RtsIcons.Icon.PLUS,
                    "text", delta < 0 ? RtsI18n.zhEn("降低顶面", "Lower top") : RtsI18n.zhEn("升高顶面", "Raise top"),
                    mx, my, () -> {
                        if (draft != null) draft.scrollHeight(delta, false, false);
                        else areaBox.adjustHeight(delta, false);
                    });
        }
    }
}
