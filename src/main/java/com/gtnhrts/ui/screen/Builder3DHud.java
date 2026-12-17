package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.DemolitionUiApi;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.MachineIoDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.StorageUiApi;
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
import com.gtnhrts.building.topdown.platform.math.RayTraceResult;
import com.gtnhrts.building.topdown.platform.registry.RtsRegistries;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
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
 * 取代 {@link BuilderScreen} 内旧版像素风 TopBar / BottomDock 的 1:1 Hi-DPI TRM-UI 3D 空间建造器 HUD。
 *
 * <p>在纯 OpenGL / Angelica Vulkan 的 Hi-DPI CSS 像素坐标系（{@link UiScaleFrame}）下完整实现
 * 已定稿的 {@code Builder3DWorkspace} 界面外框：
 * <ul>
 *   <li>顶部居中返回与模式胶囊（{@code ← 返回控制台 | 3D 建造空间 | Chip | NEI | ☾/☀}）</li>
 *   <li>左侧 48px 悬浮 8 工具垂直工具栏 + 撤销与设置按钮</li>
 *   <li>右上角可折叠触发胶囊 + 动画滑出抽屉（方块库 / 规划产线 / 投影队列 / 拆除队列 / 蓝图库）</li>
 *   <li>底部居中上下文参数胶囊（随 8 种工具动态切换专属参数）</li>
 *   <li>底部居中 6 槽位真实 ItemStack 快捷栏 + 朝向 / 投影开关 / 自动建造 / AE2 / 相机模式 / 急停</li>
 *   <li>严格位于 NEI 底部搜索栏上方的清爽快捷键提示行</li>
 * </ul></p>
 */
public final class Builder3DHud {

    public enum Tool {
        SINGLE(RtsIcons.Icon.CUBE_3D,
                "智能投影建造", "Smart Ghost Build",
                "单方块虚影 / 多方块 StructureLib 全息", "Single-block ghost / Multiblock StructureLib hologram"),
        BOX(RtsIcons.Icon.BLUEPRINTS,
                "框选区域铺设", "Box & Shape Fill",
                "方块 / 直线 / 墙面 / 平面 / 圆柱", "Square / Line / Wall / Circle / Cylinder"),
        BLUEPRINT(RtsIcons.Icon.LINES,
                "蓝图摆放与收集", "Blueprint Place & Capture",
                "切换蓝图虚影或 3D 框选+滚轮调高收集蓝图", "Place blueprint ghost or 3D box + wheel capture"),
        CULLING(RtsIcons.Icon.ORESIM,
                "隐藏遮蔽 / 裁剪", "Occlusion Culling",
                "3D 框选+滚轮调高隐藏区域方块", "3D box + wheel to hide obstructing blocks"),
        DEMOLISH(RtsIcons.Icon.STOP,
                "安全 1×1 / 框选拆除", "Safe 1×1 / Box Demolish",
                "逐格精准拆除或 3D 框选批量拆除", "Surgical 1×1 break or 3D box batch demolish"),
        WRENCH(RtsIcons.Icon.TINKERS,
                "格雷扳手连接", "GT Wrench Connect",
                "面向指定方块执行六向管道/线缆连接", "6-way pipe / cable connection on target block"),
        REGION(RtsIcons.Icon.STORAGE,
                "3D 区域与产线划区", "3D Regions & Line Zones",
                "白名单 / 黑名单 / 被动保护 / 产线区域双向联动", "Whitelist / Blacklist / Passive / Line 3D sync"),
        NAV(RtsIcons.Icon.WORLD,
                "寻路与右键交互", "Pathing & Right-Click",
                "自动寻路至准星或交互方块", "Navigate to crosshair or interact");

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

        public static boolean shouldClearStorageBlock(int button, String kind, boolean boxMode) {
            return button == 1 && !boxMode && ("whitelist".equals(kind) || "blacklist".equals(kind));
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
    private String regionKind = "whitelist"; // 区域规则类型：whitelist | blacklist | passive | line
    private ProductionLine.Mode regionLineMode = ProductionLine.Mode.PASSIVE;
    private String navAction = "walk"; // 导航动作类型：walk | use
    private int selectedPlannerIdx = 0;
    private String selectedBpFile = "";
    private boolean multiblockExpandEnabled = true;
    private BlockPos3 pinnedMultiblockAnchor;
    private MultiblockStructureExtractor.MultiblockBlueprint pinnedMultiblockBp;
    private int multiblockRotSteps = 0;

    private LiquidWidgets.TextInput inBrowseSearch;
    private LiquidWidgets.TextInput inBpSearch;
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
    public void onClosed() {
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

    /** 返回 3D 区域高亮的颜色类别：{@code "whitelist"}、{@code "blacklist"}、{@code "passive"} 或 {@code "line"}。 */
    public String getRegionPreviewColorKind() {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        if (draft != null && draft.kind != null) {
            return HudLogic.regionColorKindForDraft(draft.kind.name(), regionKind);
        }
        return HudLogic.normalizeRegionColorKind(regionKind);
    }

    /** 当 4 种空间框选模式之一处于激活态时暴露共享的 3D 框选状态机（否则返回 null）。 */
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
        return activeTool == Tool.REGION && RegionDrawDraft.machineIo() == null
                && (RegionDrawDraft.getActive() != null || "line".equals(regionKind) || "BOX".equals(regionMode));
    }

    public boolean isAreaBoxModeActive() {
        if (activeTool == Tool.REGION && RegionDrawDraft.machineIo() != null) return false;
        return HudLogic.isAreaBoxMode(
                activeTool != null ? activeTool.name() : "",
                demoMode,
                bpCaptureBoxMode,
                regionMode,
                regionKind,
                RegionDrawDraft.getActive() != null);
    }

    /**
     * 为兼容性保留的旧版滚轮处理方法；完整保留多刻度连滚与 Alt（±4）大步长缩放。
     */
    public boolean handleMouseWheel(int wheelDelta) {
        if (wheelDelta == 0) return false;
        if (overlays.isOpen()) {
            overlays.scroll(wheelDelta);
            return true;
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
                        : RtsI18n.zhEn("已撤销上一步幽灵投影", "Undid last ghost projection"));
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
        activeTool = Tool.BLUEPRINT;
        bpCaptureBoxMode = true;
        activeDrawer = null;
        areaBox.reset();
        showToast(RtsI18n.zhEn(
                "已进入蓝图框选采集：左键点世界角点 1/2 · 右键取消 · 滚轮调高 (Shift 调底) · Enter 保存",
                "Blueprint capture: L-Click Corner 1/2 · R-Click cancel · Wheel height (Shift bottom) · Enter save"));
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
        if (pinnedMultiblockAnchor == null || pinnedMultiblockBp == null || mc == null || mc.theWorld == null) {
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
        for (MultiblockStructureExtractor.BlockSpec spec : sorted) {
            int[] off = MultiblockStructureExtractor.PureMath.rotateOffset(
                    spec.dx, spec.dy, spec.dz, rot);
            BlockPos3 wp = new BlockPos3(base.x + off[0], base.y + liftY + off[1], base.z + off[2]);
            ItemKey ik = ItemKey.of(spec.registryId, spec.meta, spec.displayName);
            ItemStack proto = ItemKeyAdapter.toStack(ik, 1);
            if (proto == null) continue;
            ItemKey resolvedKey = ItemKeyAdapter.fromStack(proto);
            if (resolvedKey == null) resolvedKey = ik;
            batch.add(new GhostProjection(
                    wp, resolvedKey, proto, spec.isController ? ctrlFacing : ForgeDirection.UNKNOWN, groupLabel, dimId));
        }
        int added = ProjectionManager.get()
                .addProjectionsBatch(mc.theWorld, batch, groupLabel);
        cancelPinnedMultiblock();
        invalidateHudDataCaches();
        if (added > 0) {
            showToast(RtsI18n.zhEn(
                    "已打包投放整机任务「" + bp.displayName + "」(" + added + " 个方块，自动合成+建造)",
                    "Queued multiblock '" + bp.displayName + "' (" + added + " blocks, auto-craft + build)"));
            MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("整机建造任务", "Multiblock Build"),
                    bp.displayName + RtsI18n.zhEn(" (" + added + "块)", " (" + added + " blocks)"), "ok");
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
            showToast(RtsI18n.zhEn(
                    "热键 [" + (idx + 1) + "] " + slot.displayName + (slot.multiblock ? " · 自动全息" : " · 幽灵投影"),
                    "Slot [" + (idx + 1) + "] " + slot.displayName + (slot.multiblock ? " · Auto Hologram" : " · Ghost Projection")));
        } else {
            if (HudLogic.shouldClearControllerOnHotbarSlot(slot.stack != null) && controller != null) {
                controller.clearSelectedItem();
            }
            lastSyncedSelectionId = "";
            showToast(RtsI18n.zhEn(
                    "热键 [" + (idx + 1) + "] 为空（已清空选中方块），可点右侧 NEI 或「选材与存储」装入",
                    "Slot [" + (idx + 1) + "] empty (selection cleared) · Pick from NEI or Blocks & Stock"));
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

            // 1. 顶部居中返回与模式胶囊（+ 活动 RegionDrawDraft 框选引导横幅）
            renderTopCapsule(fr, leftEdge, rightEdge, centerMidX, vmx, vmy, pal);
            RegionDrawDraft activeDraft = RegionDrawDraft.getActive();
            boolean draftBannerVisible = activeDraft != null && activeTool == Tool.REGION;
            if (draftBannerVisible) {
                renderRegionDraftBanner(centerMidX, centerW, activeDraft, pal);
            }

            // 2. 底部居中 6 槽位快捷栏 + 控制坞栏及动态快捷键提示行
            int bottomDockH = 54;
            int bottomDockY = vh - bottomReserve - bottomDockH - 20;
            renderBottomDock(mc, fr, leftEdge, rightEdge, centerMidX, bottomDockY, bottomDockH, vmx, vmy, pal, projApi, projSt);

            RtsTrueTypeFont fWhisp = RtsTrueTypeFont.regular(10.5f);
            String whisp;
            if (isAreaBoxModeActive()) {
                whisp = RtsI18n.zhEn(
                        "左键选角点 1/2 · 右键取消 · 滚轮调高 (Shift 调底 · Alt ±4) · Enter 确认 · Ctrl+移动旋转视角",
                        "L-Click Corner 1/2 · R-Click Cancel · Wheel Height (Shift Bottom · Alt ±4) · Enter Confirm · Ctrl+Move Orbit");
            } else if (activeTool == Tool.REGION) {
                whisp = singleRegionHint();
            } else if (activeTool == Tool.BLUEPRINT && !selectedBpFile.isEmpty()) {
                whisp = RtsI18n.zhEn(
                        "左/右键世界：放置蓝图 · R：旋转 90° · 再次点击蓝图或 Esc：取消蓝图 · Ctrl+移动旋转视角",
                        "Click World: Place Blueprint · R: Rotate 90° · Click again or Esc: Clear · Ctrl+Move Orbit");
            } else if (activeTool == Tool.DEMOLISH) {
                whisp = RtsI18n.zhEn(
                        "左键方块：加入安全拆除 · 右键方块：取消标记 · Ctrl+Z：撤销 · Ctrl+移动旋转视角",
                        "L-Click Block: Queue Safe Demolish · R-Click: Unmark · Ctrl+Z: Undo · Ctrl+Move Orbit");
            } else {
                whisp = RtsI18n.zhEn(
                        "右键世界：放置投影 · 左键虚影：移除 · Ctrl+移动：旋转视角 · WASD：移动 · 1–6：切热键 · R：旋转 · ESC：回控制台",
                        "R-Click: Place Ghost · L-Click Ghost: Remove · Ctrl+Move: Orbit · WASD: Pan · 1–6: Slot · R: Rotate · ESC: Console");
            }
            String whispTrim = fWhisp.trim(whisp, centerW - 24);
            int whispW = (int) Math.ceil(fWhisp.width(whispTrim)) + 18;
            int whispY = bottomDockY + bottomDockH + 4;
            LiquidGlassRenderer.drawRoundedRect(centerMidX - whispW * 0.5, whispY - 1, whispW, 17, 8.5,
                    RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.84f : 0.92f));
            fWhisp.drawCentered(whispTrim, centerMidX, whispY + 1.5, RtsTheme.withAlpha(pal.ink, 0.84f));

            // 3. 底部居中上下文参数胶囊（1:1 适配全部 8 种工具！）
            int ctxY = bottomDockY - 44;
            renderContextCapsule(fr, leftEdge, rightEdge, centerMidX, ctxY, vmx, vmy, pal, projApi, projSt, demoApi, demoSt);

            // 4. 左侧悬浮 48px 垂直 8 工具栏（+ 撤销与设置）
            renderLeftToolRail(leftEdge, vh, bottomReserve, vmx, vmy, pal, projApi, projSt, demoSt);

            // 5. 右上角可折叠触发胶囊 + 动画滑出抽屉
            renderRightTriggersAndDrawer(mc, fr, rightEdge, centerW, ctxY, vmx, vmy, pal, projApi, projSt, demoApi, demoSt);

            // 6. 先绘制模态面板（设置 / 数量选择器，以注册模态层级遮挡边界），再绘制 Toast 提示，最后绘制下拉菜单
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
        String msg = RtsI18n.zhEn(
                "正在划定「" + draft.label + "」(" + kindLbl + ") · 左键点角1/角2 · 右键取消 · 滚轮调高度 · Enter 保存",
                "Drawing '" + draft.label + "' (" + kindLbl + ") · L-Click Corner 1/2 · R-Click Cancel · Wheel Height · Enter Save");
        if (draft.kind == RegionDrawDraft.TargetKind.CROP_FARM)
            msg = "左键点同一高度的两个地面对角，至少 3×3 · 右键重选 · Enter 保存";
        if (draft.machineIo != null)
            msg = draft.machineIo.prompt() + RtsI18n.zhEn(" · 左键选择 · 右键退一步", " · Left pick · Right undo");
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
        if (draft == null || draft.kind == null) return RtsI18n.zhEn("区域", "Region");
        switch (draft.kind) {
            case CROP_FARM: return "杂交农田";
            case STORAGE_WHITELIST: return RtsI18n.zhEn("白名单大区", "Whitelist Zone");
            case STORAGE_BLACKLIST: return RtsI18n.zhEn("黑名单屏蔽区", "Blacklist Zone");
            case PASSIVE_PROTECTION: return RtsI18n.zhEn("被动产线保护", "Passive Protection");
            case PRODUCTION_LINE:
                return draft.existingLineId != null && !draft.existingLineId.isEmpty()
                        ? (RtsI18n.zhEn("重划产线 · ", "Redraw Line · ") + LiquidCommanderPages.formatLineModeLabel(draft.lineMode))
                        : (RtsI18n.zhEn("新建产线 · ", "New Line · ") + LiquidCommanderPages.formatLineModeLabel(draft.lineMode));
            default: return RtsI18n.zhEn("3D 区域", "3D Region");
        }
    }

    private static int regionKindColor(String kind, RtsTheme.Palette pal) {
        if ("blacklist".equals(kind)) return pal.trmDanger();
        if ("passive".equals(kind)) return pal.trmWarn();
        if ("line".equals(kind)) return pal.accent;
        return pal.trmOk();
    }

    // ======================== 1. 顶部居中返回与模式胶囊 ========================

    private void renderTopCapsule(FontRenderer fr, int leftEdge, int rightEdge, int centerMidX,
                                  int mx, int my, RtsTheme.Palette pal) {
        final boolean isDark = RtsTheme.active().base.dark;
        final boolean neiOn = RtsConfig.uiShowNeiSidebars;
        HotbarSlot cur = hotbar[hotbarIdx];
        String modeChip = activeTool == Tool.SINGLE
                ? (cur.stack == null
                        ? RtsI18n.zhEn("空槽位", "Empty Slot")
                        : (cur.multiblock ? RtsI18n.zhEn("多方块全息", "Multiblock") : RtsI18n.zhEn("单方块投影", "Single Ghost")))
                : activeTool.title();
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
        // 绝不遮挡右上角触发胶囊（约 164px 宽）
        int maxRight = rightEdge - 178;
        if (x + totalW > maxRight) x = Math.max(leftEdge + 8, maxRight - totalW);
        int y = 10;

        recordPanel(x, y, totalW, h);
        int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.95f : 0.98f);
        LiquidGlassRenderer.drawSdfPanel(x, y, totalW, h, 18.0, bg, bg, pal.trmHairline(), 1.0f,
                pal.dark ? 0.48f : 0.18f, 18.0f, 6.0f, 0f, -1f);

        int cx = x + pad;
        ui.drawIconTextButton(cx, y + 4, backW, 28, RtsIcons.Icon.CHEVRON_LEFT,
                compact ? RtsI18n.zhEn("主界面", "Console") : RtsI18n.zhEn("返回控制台", "Console"),
                "ghost", mx, my, new Runnable() {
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
            fTit.draw(RtsI18n.zhEn("3D 建造空间", "3D Builder"), cx, y + (h - fTit.height()) * 0.5, pal.ink);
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
                showToast(RtsConfig.uiShowNeiSidebars
                        ? RtsI18n.zhEn("已开启 NEI 双侧栏", "Enabled NEI Dual Sidebars")
                        : RtsI18n.zhEn("已隐藏 NEI 侧栏（全屏 3D 视野）", "Hidden NEI Sidebars (Fullscreen 3D)"));
            }
        }, null);
        cx += neiW + 6;

        final int waveX = cx + themeW / 2;
        final int waveY = y + 18;
        ui.drawIconTextButton(cx, y + 4, themeW, 28, isDark ? RtsIcons.Icon.MOON : RtsIcons.Icon.SUN,
                isDark ? RtsI18n.zhEn("深色", "Dark") : RtsI18n.zhEn("浅色", "Light"), "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        RtsTheme.select(isDark ? "trm-light" : "trm-dark");
                        RtsTheme.ThemeDef td = RtsTheme.active();
                        LiquidGlassRenderer.triggerThemeWave(waveX, waveY, td.base.accent);
                        showToast(RtsI18n.zhEn("已切换主题：", "Theme switched: ") + td.shortName());
                    }
                }, null);
    }

    // ======================== 2. 左侧 48px 悬浮 8 工具垂直栏 ========================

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

        // 细线分隔条
        LiquidGlassRenderer.drawRoundedRect(x + 11, cy + 2, railW - 22, 1.0, 0.5, pal.trmHairline());
        cy += 9;

        // 带投影与拆除合并可撤销计数角标的撤销按钮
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

        // 设置按钮
        ui.drawIconButton(x + 6, cy, btnSz, btnSz, RtsIcons.Icon.SETTINGS, "text", mx, my, new Runnable() {
            @Override public void run() { overlays.open(LiquidOverlays.Sheet.SETTINGS); }
        });

        // 紧贴悬停工具右侧显示的清晰悬浮提示框
        if (hoveredTool != null && !overlays.isOpen() && !ui.isPopupOpen()) {
            RtsTrueTypeFont fB = RtsTrueTypeFont.bold(11.5f);
            RtsTrueTypeFont fS = RtsTrueTypeFont.regular(10.5f);
            String hTitle = hoveredTool.title();
            String hDesc = hoveredTool.desc();
            int tipW = Math.max((int) Math.ceil(fB.width(hTitle)), (int) Math.ceil(fS.width(hDesc))) + 22;
            int tipX = x + railW + 8;
            int tipY = hoveredY - 2;
            LiquidGlassRenderer.drawSdfPanel(tipX, tipY, tipW, 40, 9.0, pal.trmSurface(), pal.trmSurface(), pal.trmLine(), 1.0f,
                    pal.dark ? 0.45f : 0.16f, 14.0f, 4.0f, 0f, -1f);
            fB.draw(hTitle, tipX + 11, tipY + 6, pal.ink);
            fS.draw(hDesc, tipX + 11, tipY + 21, pal.muted);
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
            showToast(RtsI18n.zhEn(
                    "隐藏遮蔽：左键选角点 1/2 · 右键取消 · 滚轮调高度 · Enter 隐藏遮蔽",
                    "Occlusion Culling: L-Click Corner 1/2 · R-Click Cancel · Wheel Height · Enter Hide"));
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
                if (draft.machineIo != null) {
                    showToast(draft.machineIo.prompt());
                    return;
                }
                if (RegionDrawDraft.drawingFarm()) {
                    showToast("请左键点两处地面对角，Enter 保存农田");
                    return;
                }
                showToast(RtsI18n.zhEn(
                        "正在 3D 划定「" + draft.label + "」：左键选角点 1/2 · 右键取消 · 滚轮调高 · Enter 保存",
                        "Drawing 3D region '" + draft.label + "': L-Click Corner 1/2 · R-Click Cancel · Wheel Height · Enter Save"));
                return;
            }
            activeDrawer = null;
        }
        showToast(RtsI18n.zhEn("当前工具：", "Active tool: ") + t.title());
    }

    // ======================== 3. 右上角可折叠触发胶囊 + 滑出抽屉 ========================

    private void renderRightTriggersAndDrawer(Minecraft mc, FontRenderer fr, int rightEdge, int centerW,
                                              int ctxY, int mx, int my, RtsTheme.Palette pal,
                                              final ProjectionUiApi projApi, ProjectionUiApi.ProjectionStatusSnapshot projSt,
                                              final DemolitionUiApi demoApi, DemolitionUiApi.DemolitionStatusSnapshot demoSt) {
        final String[] dKeys = { "browse", "planner", "proj", "demo" };
        String[] dLabels = {
                RtsI18n.zhEn("选材与存储", "Blocks & Stock"),
                RtsI18n.zhEn("Planner 产线", "Planner") + " (" + cachedPlannerNames.size() + ")",
                RtsI18n.zhEn("投影队列", "Projections") + " (" + projSt.totalCount + ")",
                RtsI18n.zhEn("安全拆除", "Demolish") + " (" + demoSt.queueSize + ")"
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
            fBold.draw(RtsI18n.zhEn("选材与关联存储", "Blocks & Linked Storage"), x + 14, y + 11, pal.ink);
            fSub.draw(RtsI18n.zhEn(
                    "点击装入当前热键槽 [" + (hotbarIdx + 1) + "] 并开始投影",
                    "Click to load into Slot [" + (hotbarIdx + 1) + "] for ghost building"), x + 14, y + 27, pal.muted);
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
                fSub.draw(RtsI18n.zhEn("库存 ", "Stock ") + it.stock, x + 44, ry + 18, pal.muted);
                ui.addHit(x + 12, ry, Math.max(40, rowW - 48), 32, new Runnable() {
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
                ui.drawIconTextButton(x + 12 + rowW - 44, ry + 4, 40, 24, null, RtsI18n.zhEn("+队", "+Q"), "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (it.key == null) return;
                        int qIdx = RtsUiApi.crafting().addToQueue(it.key, 4);
                        showToast(qIdx >= 0
                                ? RtsI18n.zhEn("已加入合成队列：" + it.displayName + " ×4", "Queued for crafting: " + it.displayName + " ×4")
                                : RtsI18n.zhEn("无法加入合成队列：" + it.displayName, "Cannot queue item: " + it.displayName));
                    }
                }, null);
                ry += rowStep;
            }
            ui.drawThinScrollBar(x + w - 10, listY + 2, listH - 4, sc, vis, cachedBrowseItems.size());
            if (cachedBrowseItems.isEmpty()) {
                List<String> eLines = fSub.wrap(RtsI18n.zhEn(
                        "暂无可放置方块/机器。请先在主界面扫描仓储，或输入关键词搜索 / 点击右侧 NEI。",
                        "No placeable blocks/machines yet. Scan storage in Console, search above, or click NEI."),
                        Math.max(80, w - 40), 3);
                ui.drawRow(x + 12, listY, w - 24, Math.max(48, 18 + eLines.size() * 15), false, false);
                int ey = listY + 10;
                for (String ln : eLines) { fSub.draw(ln, x + 20, ey, pal.muted); ey += 15; }
            }
        } else if ("planner".equals(kind)) {
            fBold.draw(RtsI18n.zhEn("Planner 产线设计投影", "GTNH Planner Line Projection"), x + 14, y + 11, pal.ink);
            fSub.draw(RtsI18n.zhEn("点击机器装入热键槽 · 支持缺机加队列", "Click machine to load slot · Queue missing machines"), x + 14, y + 27, pal.muted);
            if (!GtnhPlannerCompat.isLoaded() || cachedPlannerNames.isEmpty() || cachedPlannerSnap == null) {
                ui.drawRow(x + 12, y + 50, w - 24, 52, false, false);
                fSub.draw(fSub.trim(GtnhPlannerCompat.isLoaded()
                        ? RtsI18n.zhEn("未读取到打开的 GTNH Planner 产线，请在 Planner 中打开方案。",
                                "No open GTNH Planner line detected. Open a plan in Planner first.")
                        : RtsI18n.zhEn("未安装 gtnhplanner 模组。", "gtnhplanner mod is not installed."), w - 40), x + 20, y + 66, pal.muted);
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
                        RtsI18n.zhEn("产线机器全部加入队列", "Queue All Planned Machines"), "primary", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        int n = 0;
                        for (GtnhPlannerCompat.PlannedMachine pm : cachedPlannerSnap.aggregatedMachines) {
                            if (pm.itemKey != null) { RtsUiApi.crafting().addToQueue(pm.itemKey, pm.requiredCount); n++; }
                        }
                        showToast(RtsI18n.zhEn("已入队 " + n + " 类 Planner 产线机器", "Queued " + n + " Planner machine types"));
                    }
                }, null);
            }
        } else if ("proj".equals(kind)) {
            final List<ProjectionUiApi.ProjectionEntrySnapshot> list = getProjEntriesThrottled(projApi, nowMs);
            fBold.draw(RtsI18n.zhEn("幽灵投影队列", "Ghost Projections") + " (" + list.size() + ")", x + 14, y + 11, pal.ink);
            fSub.draw(RtsI18n.zhEn("支持单条旋转、删除与失败项一键重试", "Rotate, remove, or retry failed projections"), x + 14, y + 27, pal.muted);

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
            if (list.isEmpty()) {
                fSub.draw(RtsI18n.zhEn("当前无幽灵投影。在 3D 世界右键即可放置。", "No ghost projections. Right-click in 3D world to place."), x + 16, listY + 10, pal.muted);
            }

            int bw = (w - 34) / 3;
            int by = y + h - 38;
            ui.drawIconTextButton(x + 12, by, bw, 28, null, RtsI18n.zhEn("重试失败", "Retry"), "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    int n = projApi.retryFailed();
                    invalidateHudDataCaches();
                    showToast(RtsI18n.zhEn("已重试失败投影：" + n + " 项", "Retried failed projections: " + n));
                }
            }, null);
            ui.drawIconTextButton(x + 17 + bw, by, bw, 28, null, RtsI18n.zhEn("清失败", "Drop Fail"), "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    int n = projApi.clearFailed();
                    invalidateHudDataCaches();
                    showToast(RtsI18n.zhEn("已清除失败项：" + n + " 项", "Cleared failed projections: " + n));
                }
            }, null);
            String projClearLbl = projClearGuard.isArmed(nowMs)
                    ? RtsI18n.zhEn("确认清空", "Confirm")
                    : RtsI18n.zhEn("清空", "Clear");
            ui.drawIconTextButton(x + 22 + bw * 2, by, bw, 28, null, projClearLbl, "danger", mx, my, new Runnable() {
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
            fBold.draw(RtsI18n.zhEn("安全 1×1 拆除队列", "Safe 1×1 Demolish Queue") + " (" + list.size() + ")", x + 14, y + 11, pal.trmDanger());
            fSub.draw(RtsI18n.zhEn(
                    "防 3×3: " + (demoSt.avoidAoETools ? "开" : "关") + " · 破后冷却 " + demoSt.postBreakCooldownTicks + "t",
                    "Avoid 3×3: " + (demoSt.avoidAoETools ? "ON" : "OFF") + " · Cooldown " + demoSt.postBreakCooldownTicks + "t"),
                    x + 14, y + 27, pal.muted);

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
            if (list.isEmpty()) {
                fSub.draw(RtsI18n.zhEn("拆除队列为空。选「安全 1×1 拆除」工具后点击方块。", "Demolish queue empty. Select Demolish tool & click blocks."), x + 16, listY + 10, pal.muted);
            }

            int bw = (w - 34) / 3;
            int by = y + h - 38;
            ui.drawIconTextButton(x + 12, by, bw, 28, demoSt.autoDemolishEnabled ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY,
                    demoSt.autoDemolishEnabled ? RtsI18n.zhEn("暂停", "Pause") : RtsI18n.zhEn("执行", "Run"), "primary", mx, my, new Runnable() {
                        @Override public void run() {
                            boolean on = demoApi.toggleAutoDemolish();
                            invalidateHudDataCaches();
                            showToast(RtsI18n.zhEn("自动拆除：", "Auto-Demolish: ") + (on ? RtsI18n.zhEn("已开启", "ON") : RtsI18n.zhEn("已暂停", "Paused")));
                        }
                    }, null);
            ui.drawIconTextButton(x + 17 + bw, by, bw, 28, null, RtsI18n.zhEn("重试", "Retry"), "ghost", mx, my, new Runnable() {
                @Override public void run() {
                    int n = demoApi.retryFailed();
                    invalidateHudDataCaches();
                    showToast(RtsI18n.zhEn("已重试失败拆除：" + n + " 项", "Retried failed demolish targets: " + n));
                }
            }, null);
            String demoClearLbl = demoClearGuard.isArmed(nowMs)
                    ? RtsI18n.zhEn("确认清空", "Confirm")
                    : RtsI18n.zhEn("清空", "Clear");
            ui.drawIconTextButton(x + 22 + bw * 2, by, bw, 28, null, demoClearLbl, "danger", mx, my, new Runnable() {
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
            fBold.draw(RtsI18n.zhEn("蓝图库切换", "Blueprint Library") + " (" + cachedBlueprints.size() + ")", x + 14, y + 11, pal.ink);
            fSub.draw(RtsI18n.zhEn("点击激活 3D 虚影 · 再次点击已选蓝图取消", "Click to activate 3D ghost · Click again to deselect"), x + 14, y + 27, pal.muted);
            ui.drawTextInputWithIcon(inBpSearch, x + 12, y + 44, w - 24, 28, RtsIcons.Icon.SEARCH);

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
                fSub.draw((sel ? RtsI18n.zhEn("已选中 · 再点取消 · ", "Selected · Click to clear · ") : "")
                        + bp.sizeText + " · " + bp.blockCount + RtsI18n.zhEn(" 格", " blocks"), x + 18, ry + 18, pal.muted);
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

            int halfW = (w - 30) / 2;
            int by = y + h - 38;
            ui.drawIconTextButton(x + 12, by, halfW, 28, RtsIcons.Icon.PLUS, RtsI18n.zhEn("收集新蓝图", "Capture New"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    startBlueprintBoxCapture();
                }
            }, null);
            ui.drawIconTextButton(x + 18 + halfW, by, halfW, 28, RtsIcons.Icon.RESUME, RtsI18n.zhEn("刷新库", "Reload"), "ghost", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlueprintPanel.reload(() -> {
                        cachedBlueprints = sCachedBlueprints = BlueprintPanel.listBlueprintSummaries();
                        showToast(BlueprintPanel.lastStatusMessage());
                    });
                }
            }, null);
        }
    }

    // ======================== 4. 底部居中上下文参数胶囊 ========================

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
                boolean hasMbPreview = mbBp != null;
                String chipTxt = emptySlot ? RtsI18n.zhEn("当前空热键槽", "Empty Slot")
                        : (hasMbPreview
                        ? RtsI18n.zhEn("整机预览：" + mbBp.blocks.size() + "块", "MB Preview: " + mbBp.blocks.size())
                        : (cur.multiblock ? RtsI18n.zhEn("自动匹配：多方块控制器", "Auto: Multiblock") : RtsI18n.zhEn("自动匹配：单方块投影", "Auto: Single Block")));
                int cw = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(chipTxt)) + 16;
                String info = emptySlot
                        ? RtsI18n.zhEn("空槽位不显示放置投影 · 点击右侧 NEI 或右上「选材与存储」装入方块",
                                "Empty slot suppresses preview · Click NEI or Blocks & Stock to load")
                        : (hasMbPreview
                                ? RtsI18n.zhEn(
                                        mbBp.displayName + " (" + mbBp.sizeX + "×" + mbBp.sizeY + "×" + mbBp.sizeZ + ") · 右键钉选 · R 旋转",
                                        mbBp.displayName + " (" + mbBp.sizeX + "×" + mbBp.sizeY + "×" + mbBp.sizeZ + ") · R-Click pin · R rotate")
                                : (cur.displayName + (cur.multiblock
                                        ? RtsI18n.zhEn(" → StructureLib 全息自建", " → StructureLib Auto-Build")
                                        : RtsI18n.zhEn(" → 虚拟幽灵投影", " → Ghost Projection"))));
                int toggleW = hasMbPreview ? 104 : 0;
                int extraBtnW = (!emptySlot && cur.multiblock && !hasMbPreview) ? 116 : 0;
                int rightExtra = (toggleW > 0 ? toggleW + 8 : 0) + (extraBtnW > 0 ? extraBtnW + 8 : 0);
                int txtW = Math.min(maxW - cw - rightExtra - 38, (int) Math.ceil(fReg.width(info)) + 8);
                int w = Math.min(maxW, 12 + cw + 8 + txtW + rightExtra + 12);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                ui.drawChip(fr, x + 10, y + 7, chipTxt, emptySlot ? "muted" : ((hasMbPreview || cur.multiblock) ? "warn" : "accent"));
                fReg.draw(fReg.trim(info, txtW), x + 18 + cw, y + (h - fReg.height()) * 0.5, emptySlot ? pal.muted : pal.ink);
                if (toggleW > 0) {
                    ui.drawIconTextButton(x + w - toggleW - 8, y + 5, toggleW, 26, null,
                            multiblockExpandEnabled
                                    ? RtsI18n.zhEn("整机展开:开", "Full MB: ON")
                                    : RtsI18n.zhEn("整机展开:关", "Full MB: OFF"),
                            multiblockExpandEnabled ? "on" : "ghost", mx, my, new Runnable() {
                                @Override public void run() {
                                    multiblockExpandEnabled = !multiblockExpandEnabled;
                                    cancelPinnedMultiblock();
                                    showToast(multiblockExpandEnabled
                                            ? RtsI18n.zhEn("已开启多方块整机展开预览", "Enabled full multiblock preview")
                                            : RtsI18n.zhEn("已切回单方块投影模式", "Switched to single-block ghost mode"));
                                }
                            }, null);
                } else if (extraBtnW > 0) {
                    ui.drawIconTextButton(x + w - extraBtnW - 8, y + 5, extraBtnW, 26, RtsIcons.Icon.AI_SPARK,
                            RtsI18n.zhEn("准星全息自建", "Hologram Build"), "primary", mx, my, new Runnable() {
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
                fBold.draw(fBold.trim(RtsI18n.zhEn("选区已就绪 · 按 Enter 确认放置", "Shape ready · Press Enter to confirm"), labelMax),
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
                        RtsI18n.zhEn("平面/方块", "Square"),
                        RtsI18n.zhEn("墙面", "Wall"),
                        RtsI18n.zhEn("直线", "Line"),
                        RtsI18n.zhEn("圆柱", "Cyl"),
                        RtsI18n.zhEn("圆环", "Ring")
                };
                int w = Math.min(maxW, hasSession ? 520 : 476);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                fBold.draw(RtsI18n.zhEn("区域形状", "Shape"), x + 12, y + (h - fBold.height()) * 0.5, pal.ink);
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
                    ui.drawIconTextButton(x + w - 8 - cancelW, y + 5, cancelW, 26, null, RtsI18n.zhEn("取消", "Cancel"), "danger", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            screen.cancelShapeBuildSession();
                            showToast(RtsI18n.zhEn("已取消当前区域选区", "Cancelled current shape selection"));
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
                    statusLbl = RtsI18n.zhEn(
                            "蓝图采集 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                    + " (" + areaBox.getVolume() + "格) · 滚轮调高",
                            "Capture " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                    + " (" + areaBox.getVolume() + " blocks) · Wheel height");
                } else if (areaBox.hasCornerA()) {
                    statusLbl = RtsI18n.zhEn("蓝图采集：已选角点 1 · 点世界选角点 2", "Capture: Corner 1 set · Click Corner 2");
                } else {
                    statusLbl = RtsI18n.zhEn("蓝图采集：左键点世界角点 1/2 · 滚轮调高度", "Capture: L-Click Corner 1/2 · Wheel height");
                }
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
                int w = Math.min(maxW, pinnedBp ? 616 : (hasSelBp ? 554 : 504));
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                if (hasSelBp) {
                    String bpName = resolveSelectedBlueprintDisplayName();
                    int confirmW = pinnedBp ? 96 : 0;
                    int rotW = 72;
                    int clearW = 84;
                    int libW = 74;
                    int capW = 84;
                    int btnsW = (pinnedBp ? confirmW + 5 : 0) + rotW + 5 + clearW + 5 + libW + 5 + capW + 10;
                    int lblMax = Math.max(56, w - btnsW - 18);
                    String prefix = pinnedBp ? RtsI18n.zhEn("已钉选：", "Pinned: ") : RtsI18n.zhEn("蓝图：", "BP: ");
                    fBold.draw(fBold.trim(prefix + bpName, lblMax), x + 12, y + (h - fBold.height()) * 0.5, pal.trmAccentText());
                    int cx = x + w - btnsW + 2;
                    if (pinnedBp) {
                        ui.drawIconTextButton(cx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, RtsI18n.zhEn("确认放置", "Confirm"), "primary", mx, my, new Runnable() {
                            @Override public void run() {
                                confirmBlueprintPreview();
                            }
                        }, null);
                        cx += confirmW + 5;
                    }
                    ui.drawIconTextButton(cx, y + 5, rotW, 26, RtsIcons.Icon.RESUME, (BlueprintPanel.getYRotationSteps() * 90) + "°", "ghost", mx, my, new Runnable() {
                        @Override public void run() {
                            if (BlueprintPanel.rotateSelectedY90()) {
                                showToast(RtsI18n.zhEn("蓝图已旋转至 ", "Blueprint rotated to ") + (BlueprintPanel.getYRotationSteps() * 90) + "°");
                            } else {
                                showToast(BlueprintPanel.lastStatusMessage());
                            }
                        }
                    }, null);
                    cx += rotW + 5;
                    ui.drawIconTextButton(cx, y + 5, clearW, 26, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消蓝图", "Clear BP"), "danger", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            selectedBpFile = "";
                            BlueprintPanel.clearSelectedBlueprint();
                            showToast(RtsI18n.zhEn("已取消选中蓝图", "Deselected blueprint"));
                        }
                    }, null);
                    cx += clearW + 5;
                    ui.drawIconTextButton(cx, y + 5, libW, 26, RtsIcons.Icon.BLUEPRINTS, RtsI18n.zhEn("蓝图库", "Library"), "blueprint".equals(activeDrawer) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override public void run() { activeDrawer = "blueprint".equals(activeDrawer) ? null : "blueprint"; }
                    }, null);
                    cx += libW + 5;
                    ui.drawIconTextButton(cx, y + 5, Math.max(68, x + w - cx - 8), 26, RtsIcons.Icon.PLUS, RtsI18n.zhEn("收集蓝图", "Capture"), pinnedBp ? "ghost" : "primary", mx, my, new Runnable() {
                        @Override public void run() { startBlueprintBoxCapture(); }
                    }, null);
                } else {
                    fBold.draw(RtsI18n.zhEn("蓝图工具", "Blueprints"), x + 12, y + (h - fBold.height()) * 0.5, pal.ink);
                    int cx = x + 76;
                    ui.drawIconTextButton(cx, y + 5, 92, 26, RtsIcons.Icon.RESUME,
                            RtsI18n.zhEn("旋转 ", "Rot ") + (BlueprintPanel.getYRotationSteps() * 90) + "°", "ghost", mx, my, new Runnable() {
                        @Override public void run() {
                            if (BlueprintPanel.rotateSelectedY90()) {
                                showToast(RtsI18n.zhEn("蓝图已旋转至 ", "Blueprint rotated to ") + (BlueprintPanel.getYRotationSteps() * 90) + "°");
                            } else {
                                showToast(BlueprintPanel.lastStatusMessage());
                            }
                        }
                    }, null);
                    cx += 98;
                    ui.drawIconTextButton(cx, y + 5, 92, 26, RtsIcons.Icon.BLUEPRINTS, RtsI18n.zhEn("蓝图库", "Library"), "blueprint".equals(activeDrawer) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override public void run() { activeDrawer = "blueprint".equals(activeDrawer) ? null : "blueprint"; }
                    }, null);
                    cx += 98;
                    ui.drawIconTextButton(cx, y + 5, 100, 26, RtsIcons.Icon.PLUS, RtsI18n.zhEn("收集蓝图", "Capture"), "primary", mx, my, new Runnable() {
                        @Override public void run() { startBlueprintBoxCapture(); }
                    }, null);
                    cx += 106;
                    ui.drawIconTextButton(cx, y + 5, Math.max(76, x + w - cx - 8), 26, null, RtsI18n.zhEn("管理全部", "Manage"), "ghost", mx, my, new Runnable() {
                        @Override public void run() { returnToCommander(LiquidCommanderScreen.Route.BLUEPRINTS); }
                    }, null);
                }
            }
        } else if (activeTool == Tool.CULLING) {
            java.util.List<com.gtnhrts.building.topdown.client.screen.culling.RtsCullingBox> cullBoxes = screen.getCullingBoxes();
            int cullCount = cullBoxes.size();
            int w = Math.min(maxW, 650);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            String modeLbl = cullSingleRevealMode ? RtsI18n.zhEn("单格恢复", "Reveal 1×1") : RtsI18n.zhEn("框选隐藏", "Box Hide");
            int modeW = 80;
            String listLbl = RtsI18n.zhEn("区域(", "Boxes(") + cullCount + ")";
            int listW = Math.max(72, (int) Math.ceil(RtsTrueTypeFont.regular(12.0f).width(listLbl)) + 18);
            String restoreLbl = RtsI18n.zhEn("全恢复", "Show All");
            int restoreW = 68;
            int cancelW = (!cullSingleRevealMode && !areaBox.isIdle()) ? 56 : 0;
            int confirmW = (!cullSingleRevealMode && areaBox.isReady()) ? 88 : 0;
            int rightBlock = modeW + listW + restoreW + 10
                    + (cancelW > 0 ? cancelW + 5 : 0) + (confirmW > 0 ? confirmW + 5 : 0) + 18;
            String info;
            if (cullSingleRevealMode) {
                info = RtsI18n.zhEn(
                        "单格恢复：左键点已隐藏方块恢复单格可见 · Shift+右键恢复整盒",
                        "Reveal 1×1: L-Click hidden block to reveal · Shift+R-Click box to restore");
            } else if (areaBox.isReady()) {
                info = RtsI18n.zhEn(
                        "隐藏遮蔽 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                + " (" + areaBox.getVolume() + "格) · 滚轮调高",
                        "Cull Box " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                + " (" + areaBox.getVolume() + " blocks) · Wheel height");
            } else if (areaBox.hasCornerA()) {
                info = RtsI18n.zhEn("隐藏遮蔽：已选角点 1 · 点世界选角点 2", "Culling: Corner 1 set · Click Corner 2");
            } else {
                info = RtsI18n.zhEn("隐藏遮蔽：左键框选隐藏 · Shift+右键恢复单个范围", "Culling: L-Click box to hide · Shift+R-Click to restore box");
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
                    showToast(cleared > 0
                            ? RtsI18n.zhEn("已清除 " + cleared + " 个裁剪盒并恢复全部可见", "Cleared " + cleared + " culling boxes · All blocks visible")
                            : RtsI18n.zhEn("当前无遮蔽裁剪盒，全部方块已可见", "No culling boxes active · All blocks visible"));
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
                    showToast(cullSingleRevealMode
                            ? RtsI18n.zhEn("已切换为「单格恢复」：点击被隐藏的方块即可恢复单个可见", "Switched to Reveal 1×1: Click hidden blocks to reveal")
                            : RtsI18n.zhEn("已切换为「框选隐藏」", "Switched to Box Hide"));
                }
            }, null);
            if (cancelW > 0) {
                rx -= (cancelW + 5);
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, null, RtsI18n.zhEn("取消", "Cancel"), "ghost", mx, my, new Runnable() {
                    @Override public void run() { areaBox.reset(); showToast(RtsI18n.zhEn("已取消当前遮蔽框选", "Cancelled culling selection")); }
                }, null);
            }
            if (confirmW > 0) {
                rx -= (confirmW + 5);
                ui.drawIconTextButton(rx, y + 5, confirmW, 26, RtsIcons.Icon.CHECK, RtsI18n.zhEn("确认隐藏", "Hide Box"), "primary", mx, my, new Runnable() {
                    @Override public void run() { confirmActiveAreaBox(); }
                }, null);
            }

            // 位于透视剔除（CULLING）胶囊正上方的可展开单区域恢复气泡窗（修复 Bug #16）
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
                fBold.draw(RtsI18n.zhEn("已隐藏范围列表（单个恢复可见）", "Hidden Culling Boxes (Restore Individually)"), popX + 12, popY + 9, pal.ink);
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
                String lbl = areaBox.isReady()
                        ? RtsI18n.zhEn(
                                "框选拆除 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                        + " (" + areaBox.getVolume() + "格) · 滚轮调高",
                                "Box Demolish " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                        + " (" + areaBox.getVolume() + " blocks) · Wheel height")
                        : RtsI18n.zhEn("框选拆除：已选角点 1 · 点世界选角点 2", "Box Demolish: Corner 1 set · Click Corner 2");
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
                fBold.draw(RtsI18n.zhEn("安全拆除", "Demolish"), x + 12, y + (h - fBold.height()) * 0.5, pal.trmDanger());
                int cx = x + 70;
                int availD = Math.max(220, (x + w - 8) - cx);
                int dGap = 4;
                int modeCount = 5; // SINGLE | BOX | CONNECTED | INSTANT | 防3×3
                int modeW = Math.max(48, (availD - dGap * (modeCount - 1)) / modeCount);
                String[][] dm = {
                        { "SINGLE", RtsI18n.zhEn("单格入队", "1×1 Queue") },
                        { "BOX", RtsI18n.zhEn("框选批量", "Box Batch") },
                        { "CONNECTED", RtsI18n.zhEn("同类连锁", "Connected") },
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
                                        "框选批量拆除：左键选角点 1/2 · 滚轮调高度 · Enter 确认",
                                        "Box Demolish: L-Click Corner 1/2 · Wheel height · Enter confirm"));
                            } else {
                                showToast(RtsI18n.zhEn("拆除模式：", "Demolish mode: ") + m[1]);
                            }
                        }
                    }, null);
                    cx += modeW + dGap;
                }
                ui.drawIconTextButton(cx, y + 5, Math.max(52, (x + w - 8) - cx), 26, null,
                        RtsI18n.zhEn("防3×3:", "No3×3:") + (demoSt.avoidAoETools ? RtsI18n.zhEn("开", "ON") : RtsI18n.zhEn("关", "OFF")),
                        demoSt.avoidAoETools ? "on" : "ghost", mx, my, new Runnable() {
                            @Override public void run() { demoApi.setAvoidAoETools(!demoSt.avoidAoETools); }
                        }, null);
            }
        } else if (activeTool == Tool.WRENCH) {
            final ForgeDirection[] dirs = { ForgeDirection.NORTH, ForgeDirection.EAST, ForgeDirection.SOUTH, ForgeDirection.WEST, ForgeDirection.UP, ForgeDirection.DOWN };
            String[] dLbls = {
                    RtsI18n.zhEn("北", "N"), RtsI18n.zhEn("东", "E"), RtsI18n.zhEn("南", "S"),
                    RtsI18n.zhEn("西", "W"), RtsI18n.zhEn("上", "U"), RtsI18n.zhEn("下", "D")
            };
            int w = Math.min(maxW, 466);
            int x = centerMidX - w / 2;
            drawCapsuleBg(x, y, w, h, pal);
            fBold.draw(RtsI18n.zhEn("格雷扳手面", "Wrench Side"), x + 12, y + (h - fBold.height()) * 0.5, pal.ink);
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
            ui.drawIconTextButton(cx + 2, y + 5, Math.max(96, (x + w - 8) - (cx + 2)), 26, RtsIcons.Icon.TINKERS,
                    RtsI18n.zhEn("连接准星方块", "Connect Look"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    BlockPos3 lp = RtsUiApi.world().getLookedBlockPos();
                    if (lp == null) { showToast(RtsI18n.zhEn("准星未指向线缆/管道", "Crosshair is not pointing at a pipe/cable")); return; }
                    showToast(RtsUiApi.world().wrenchConnect(lp, Collections.singletonList(wrenchSide)).message);
                }
            }, null);
        } else if (activeTool == Tool.REGION) {
            RegionDrawDraft draft = RegionDrawDraft.getActive();
            if (draft != null && draft.machineIo != null) {
                drawMachineIoBar(draft.machineIo, centerMidX, maxW, y, h, mx, my, pal);
            } else if (draft != null) {
                int w = Math.min(maxW, 588);
                int x = centerMidX - w / 2;
                drawCapsuleBg(x, y, w, h, pal);
                int cancelW = 114;
                int resetW = !areaBox.isIdle() ? 56 : 0;
                int saveW = areaBox.isReady() ? (w < 480 ? 96 : 146) : 0;
                int rightBlock = cancelW + (resetW > 0 ? resetW + 5 : 0) + (saveW > 0 ? saveW + 5 : 0) + 14;
                String lbl;
                if (areaBox.isReady()) {
                    lbl = RtsI18n.zhEn(
                            "已划定 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                    + " (" + areaBox.getVolume() + "格) · 滚轮调高",
                            "Selected " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                    + " (" + areaBox.getVolume() + " blocks) · Wheel height");
                } else if (areaBox.hasCornerA()) {
                    lbl = RtsI18n.zhEn(
                            "划定「" + draft.label + "」· 已选角点 1，请点角点 2",
                            "Drawing '" + draft.label + "' · Corner 1 set, click Corner 2");
                } else {
                    lbl = RtsI18n.zhEn(
                            "划定「" + draft.label + "」· 左键选世界角点 1 与角点 2",
                            "Drawing '" + draft.label + "' · L-Click Corner 1 & Corner 2");
                }
                if (RegionDrawDraft.drawingFarm() && areaBox.isReady()) {
                    lbl = "农田 " + areaBox.getWidth() + "×" + areaBox.getDepth() + " · 作物架 Y=" + (areaBox.getMinY()+1);
                }
                fBold.draw(fBold.trim(lbl, Math.max(70, w - rightBlock - 14)), x + 12, y + (h - fBold.height()) * 0.5,
                        regionKindColor(getRegionPreviewColorKind(), pal));
                int rx = x + w - 8 - cancelW;
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消并返回", "Cancel & Back"), "danger", mx, my, new Runnable() {
                    @Override public void run() { cancelActiveRegionDraft(); }
                }, null);
                if (resetW > 0) {
                    rx -= (resetW + 5);
                    ui.drawIconTextButton(rx, y + 5, resetW, 26, null, RtsI18n.zhEn("重选", "Reset"), "ghost", mx, my, new Runnable() {
                        @Override public void run() { areaBox.reset(); showToast(RtsI18n.zhEn("已清空选区，请重新点选角点 1/2", "Selection cleared · Pick Corner 1/2 again")); }
                    }, null);
                }
                if (saveW > 0) {
                    rx -= (saveW + 5);
                    ui.drawIconTextButton(rx, y + 5, saveW, 26, RtsIcons.Icon.CHECK,
                            w < 480 ? RtsI18n.zhEn("确认保存", "Save") : RtsI18n.zhEn("确认保存 (Enter)", "Save (Enter)"),
                            "primary", mx, my, new Runnable() {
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
                        ? RtsI18n.zhEn(
                                kName + " " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                        + " (" + areaBox.getVolume() + "格) · 滚轮调高",
                                kName + " " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                        + " (" + areaBox.getVolume() + " blocks) · Wheel height")
                        : RtsI18n.zhEn(kName + "：已选角点 1 · 点世界选角点 2", kName + ": Corner 1 set · Click Corner 2");
                fBold.draw(fBold.trim(lbl, Math.max(70, w - rightBlock - 14)), x + 12, y + (h - fBold.height()) * 0.5,
                        regionKindColor(regionKind, pal));
                int rx = x + w - 8 - jumpW;
                final boolean isLineKind = "line".equals(regionKind);
                ui.drawIconTextButton(rx, y + 5, jumpW, 26, null,
                        isLineKind ? RtsI18n.zhEn("去产线页", "Lines Page") : RtsI18n.zhEn("去名单页", "Lists Page"),
                        "ghost", mx, my, new Runnable() {
                    @Override
                    public void run() {
                        if (isLineKind) returnToCommander(LiquidCommanderScreen.Route.LINES);
                        else returnToCommanderStorageLists();
                    }
                }, null);
                rx -= (cancelW + 5);
                ui.drawIconTextButton(rx, y + 5, cancelW, 26, null, RtsI18n.zhEn("取消", "Cancel"), "danger", mx, my, new Runnable() {
                    @Override public void run() { areaBox.reset(); showToast(RtsI18n.zhEn("已清空当前区域框选", "Cleared current region box")); }
                }, null);
                if (saveW > 0) {
                    rx -= (saveW + 5);
                    ui.drawIconTextButton(rx, y + 5, saveW, 26, RtsIcons.Icon.CHECK,
                            w < 480 ? RtsI18n.zhEn("确认保存", "Save") : RtsI18n.zhEn("确认保存 (Enter)", "Save (Enter)"),
                            "primary", mx, my, new Runnable() {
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
                        { "whitelist", RtsI18n.zhEn("白名单", "Whitelist") },
                        { "blacklist", RtsI18n.zhEn("黑名单", "Blacklist") },
                        { "passive", RtsI18n.zhEn("被动保护", "Passive") },
                        { "line", RtsI18n.zhEn("产线区域", "Prod Line") }
                };
                for (final String[] rk : rks) {
                    ui.drawIconTextButton(cx, y + 5, rkW, 26, null, rk[1], rk[0].equals(regionKind) ? "on" : "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            regionKind = rk[0];
                            areaBox.reset();
                            if ("line".equals(regionKind)) {
                                regionMode = "BOX";
                                showToast(RtsI18n.zhEn(
                                        "产线区域 (" + LiquidCommanderPages.formatLineModeLabel(regionLineMode) + ")：左键选角点 1/2 · 滚轮调高",
                                        "Line Zone (" + LiquidCommanderPages.formatLineModeLabel(regionLineMode) + "): L-Click Corner 1/2 · Wheel height"));
                            } else {
                                showToast(RtsI18n.zhEn("3D 区域目标：", "3D Region Target: ") + rk[1]
                                        + ("BOX".equals(regionMode)
                                        ? RtsI18n.zhEn("（框选区域）", " (Box Zone)")
                                        : " · " + singleRegionHint()));
                            }
                        }
                    }, null);
                    cx += rkW + rkGap;
                }
                int modeX = x + w - 8 - jumpW - 4 - modeBtnW;
                if (isLineKind) {
                    String lmLbl = regionLineMode == ProductionLine.Mode.BLACK_BOX
                            ? RtsI18n.zhEn("黑箱外包", "Black-Box")
                            : (regionLineMode == ProductionLine.Mode.SINGLE_MACHINE_PROXY
                            ? RtsI18n.zhEn("外置 IO", "External IO")
                            : RtsI18n.zhEn("被动产线", "Passive"));
                    ui.drawIconTextButton(modeX, y + 5, modeBtnW, 26, null, lmLbl, "primary", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (regionLineMode == ProductionLine.Mode.PASSIVE) regionLineMode = ProductionLine.Mode.BLACK_BOX;
                            else if (regionLineMode == ProductionLine.Mode.BLACK_BOX) {
                                areaBox.reset();
                                RegionDrawDraft.beginProductionLine("", ProductionLine.Mode.SINGLE_MACHINE_PROXY);
                                showToast(RegionDrawDraft.machineIo().prompt());
                                return;
                            }
                            else regionLineMode = ProductionLine.Mode.PASSIVE;
                            showToast(RtsI18n.zhEn("产线模式已切换：", "Line mode: ") + LiquidCommanderPages.formatLineModeLabel(regionLineMode));
                        }
                    }, null);
                } else {
                    boolean isBox = "BOX".equals(regionMode);
                    ui.drawIconTextButton(modeX, y + 5, modeBtnW, 26, null,
                            isBox ? RtsI18n.zhEn("框选区域", "Box Zone") : RtsI18n.zhEn("单格切换", "1×1 Toggle"),
                            isBox ? "primary" : "on", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            regionMode = "BOX".equals(regionMode) ? "SINGLE" : "BOX";
                            areaBox.reset();
                            showToast("BOX".equals(regionMode)
                                    ? RtsI18n.zhEn("框选区域模式：左键点世界角点 1/2 · 滚轮调高度 · Enter 保存",
                                            "Box Zone Mode: L-Click Corner 1/2 · Wheel height · Enter save")
                                    : singleRegionHint());
                        }
                    }, null);
                }
                ui.drawIconTextButton(x + w - 8 - jumpW, y + 5, jumpW, 26, null,
                        isLineKind ? RtsI18n.zhEn("去产线页", "Lines Page") : RtsI18n.zhEn("去名单页", "Lists Page"),
                        "ghost", mx, my, new Runnable() {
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
            fBold.draw(RtsI18n.zhEn("寻路与交互", "Path & Use"), x + 14, y + (h - fBold.height()) * 0.5, pal.ink);
            ui.drawIconTextButton(x + 88, y + 5, 114, 26, RtsIcons.Icon.WORLD, RtsI18n.zhEn("自动寻路", "Navigate"), "walk".equals(navAction) ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() { navAction = "walk"; }
            }, null);
            ui.drawIconTextButton(x + 208, y + 5, 86, 26, null, RtsI18n.zhEn("右键交互", "Right-Click"), "use".equals(navAction) ? "on" : "ghost", mx, my, new Runnable() {
                @Override public void run() { navAction = "use"; }
            }, null);
            ui.drawIconTextButton(x + 300, y + 5, Math.max(76, x + w - (x + 300) - 8), 26, RtsIcons.Icon.PLAY, RtsI18n.zhEn("执行准星", "Run Look"), "primary", mx, my, new Runnable() {
                @Override
                public void run() {
                    WorldNavUiApi wn = RtsUiApi.world();
                    BlockPos3 lp = wn.getLookedBlockPos();
                    if (lp == null) { showToast(RtsI18n.zhEn("准星未指向方块", "Crosshair is not pointing at a block")); return; }
                    executeNavToolAction(wn, lp);
                }
            }, null);
        }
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

    private static String formatRegionKindShort(String kind, ProductionLine.Mode lineMode) {
        if ("blacklist".equals(kind)) return RtsI18n.zhEn("黑名单区", "Blacklist");
        if ("passive".equals(kind)) return RtsI18n.zhEn("被动保护区", "Passive");
        if ("line".equals(kind)) return RtsI18n.zhEn("产线(", "Line(") + LiquidCommanderPages.formatLineModeLabel(lineMode) + ")";
        return RtsI18n.zhEn("白名单区", "Whitelist");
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
            ui.drawIconTextButton(left, y + 5, pointWidth - 3, 26, null, label,
                    io.next() == point ? "primary" : "ghost", mx, my,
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
        if (RegionDrawDraft.machineIo() == null) return;
        UiActionResult result = RegionDrawDraft.commitActive(null, null);
        if (!result.ok) {
            showToast(result.message);
            return;
        }
        areaBox.reset();
        postGlobalToast(result.message);
        returnFromRegionDraft("LINES");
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
                String retRoute = draft.returnRouteName;
                UiActionResult res = RegionDrawDraft.commitActive(pMin, pMax);
                areaBox.reset();
                if (draft.kind == RegionDrawDraft.TargetKind.CROP_FARM && !res.ok) {
                    showToast(res.message);
                    return;
                }
                String msg = (res != null && res.message != null && !res.message.isEmpty())
                        ? res.message : RtsI18n.zhEn("已保存 3D 区域 (" + sizeDesc + ")", "Saved 3D region (" + sizeDesc + ")");
                postGlobalToast(msg);
                returnFromRegionDraft(retRoute);
                return;
            }
            if ("line".equals(regionKind)) {
                String nm = RtsI18n.zhEn("3D 产线 #", "3D Line #") + (RtsUiApi.lines().getAllLines().size() + 1);
                UiActionResult res = RtsUiApi.lines().createLineInRegion(nm, regionLineMode, pMin, pMax);
                areaBox.reset();
                showToast((res != null && res.message != null && !res.message.isEmpty())
                        ? res.message : RtsI18n.zhEn("已创建 3D 产线区域：" + nm + " (" + sizeDesc + ")", "Created 3D line region: " + nm + " (" + sizeDesc + ")"));
            } else if ("blacklist".equals(regionKind)) {
                String nm = RtsI18n.zhEn("3D 黑名单区 #", "3D Blacklist #") + (RtsUiApi.storage().getConfig().blacklistRegions.size() + 1);
                RtsUiApi.storage().addBlacklistRegion(nm, pMin, pMax);
                areaBox.reset();
                showToast(RtsI18n.zhEn("已保存黑名单区域：" + nm + " (" + sizeDesc + ")", "Saved blacklist region: " + nm + " (" + sizeDesc + ")"));
            } else if ("passive".equals(regionKind)) {
                String nm = RtsI18n.zhEn("3D 被动保护区 #", "3D Passive Zone #") + (RtsUiApi.storage().getPassiveBlockedRegions().size() + 1);
                RtsUiApi.storage().addPassiveRegion(nm, pMin, pMax);
                areaBox.reset();
                showToast(RtsI18n.zhEn("已保存被动保护区域：" + nm + " (" + sizeDesc + ")", "Saved passive protection region: " + nm + " (" + sizeDesc + ")"));
            } else {
                String nm = RtsI18n.zhEn("3D 白名单区 #", "3D Whitelist #") + (RtsUiApi.storage().getConfig().whitelistRegions.size() + 1);
                RtsUiApi.storage().addWhitelistRegion(nm, pMin, pMax);
                areaBox.reset();
                showToast(RtsI18n.zhEn("已保存白名单区域：" + nm + " (" + sizeDesc + ")", "Saved whitelist region: " + nm + " (" + sizeDesc + ")"));
            }
        }
    }

    private void cancelActiveRegionDraft() {
        RegionDrawDraft draft = RegionDrawDraft.getActive();
        String ret = draft != null ? draft.returnRouteName : "STORAGE";
        areaBox.reset();
        RegionDrawDraft.clear();
        postGlobalToast(RtsI18n.zhEn("已取消 3D 区域划定", "Cancelled 3D region selection"));
        returnFromRegionDraft(ret);
    }

    private void returnFromRegionDraft(String returnRouteName) {
        if (RegionDrawDraft.ROUTE_CROPS.equals(returnRouteName)) {
            returnToCommander(LiquidCommanderScreen.Route.SPECIAL);
        } else if ("LINES".equalsIgnoreCase(returnRouteName)) {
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
                            showToast(RtsI18n.zhEn("建筑朝向：", "Placement facing: ") + ProjectionManager.facingLabel(fd));
                        }
                    }));
        }
        cachedFacingMenuDir = currentFacing;
        cachedFacingMenuOpts = built;
        return built;
    }

    // ======================== 5. 底部居中 6 槽位快捷栏 + 控制坞栏 ========================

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

        // 6 个快捷栏槽位（左键切换选中槽位，空手右键清空该槽位！）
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
                    fTiny.drawCentered(RtsI18n.zhEn("全息", "MB"), sx + slotSz - 11, sy + 2, pal.dark ? 0xFF14181F : 0xFFFFFFFF);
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
                        showToast(hadItem
                                ? RtsI18n.zhEn("已清空热键槽 [" + (idx + 1) + "]", "Cleared Slot [" + (idx + 1) + "]")
                                : RtsI18n.zhEn("热键槽 [" + (idx + 1) + "] 已为空", "Slot [" + (idx + 1) + "] is already empty"));
                    }
                }
            });
            sx += slotSz + slotGap;
        }

        // 细线分隔条
        int divX = x + 10 + slotsW + divPad;
        LiquidGlassRenderer.drawRoundedRect(divX, y + 12, 1.0, h - 24, 0.5, pal.trmHairline());

        // 功能控制胶囊组
        int cx = divX + divPad + 1;
        int by = y + (h - 32) / 2;

        // 朝向选择器（向上展开 TRM 北/东/南/西菜单；菜单关闭时零对象分配！）
        String facLbl = ProjectionManager.facingLabel(projSt.placementFacing);
        List<LiquidWidgets.MenuOption> facOpts = ui.isPopupOpen("b3d_facing")
                ? getOrBuildFacingMenuOptions(projApi, projSt.placementFacing)
                : Collections.<LiquidWidgets.MenuOption>emptyList();
        ui.drawMenuTrigger("b3d_facing", cx, by, facW, 32, RtsIcons.Icon.WORLD, facLbl,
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

        ui.drawIconTextButton(cx, by, projW, 32, null,
                RtsI18n.zhEn("投影:", "Ghost:") + (projSt.projectionModeEnabled ? RtsI18n.zhEn("开", "ON") : RtsI18n.zhEn("关", "OFF")),
                projSt.projectionModeEnabled ? "primary" : "ghost", mx, my, new Runnable() {
                    @Override public void run() {
                        boolean on = projApi.toggleProjectionMode();
                        invalidateHudDataCaches();
                        showToast(RtsI18n.zhEn("幽灵投影：", "Ghost Projections: ") + (on ? RtsI18n.zhEn("已开启", "Visible") : RtsI18n.zhEn("已隐藏", "Hidden")));
                    }
                }, null);
        cx += projW + ctlGap;

        ui.drawIconTextButton(cx, by, autoW, 32, RtsIcons.Icon.BOLT,
                RtsI18n.zhEn("自建:", "Auto:") + (projSt.autoBuildEnabled ? RtsI18n.zhEn("开", "ON") : RtsI18n.zhEn("关", "OFF")),
                projSt.autoBuildEnabled ? "primary" : "ghost", mx, my, new Runnable() {
                    @Override public void run() {
                        boolean on = projApi.toggleAutoBuild();
                        invalidateHudDataCaches();
                        showToast(RtsI18n.zhEn("自动建造：", "Auto-Build: ") + (on ? RtsI18n.zhEn("已开启", "ON") : RtsI18n.zhEn("已暂停", "Paused")));
                    }
                }, null);
        cx += autoW + ctlGap;

        ui.drawIconTextButton(cx, by, ae2W, 32, null, RtsI18n.zhEn("AE2直拉", "AE2 Pull"), projSt.useAe2DirectPickBlock ? "on" : "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                boolean next = !projSt.useAe2DirectPickBlock;
                projApi.setUseAe2DirectPickBlock(next);
                invalidateHudDataCaches();
                showToast(RtsI18n.zhEn("AE2 无线直拉：", "AE2 Wireless Direct: ") + (next ? RtsI18n.zhEn("已开启", "ON") : RtsI18n.zhEn("已关闭", "OFF")));
            }
        }, null);
        cx += ae2W + ctlGap;

        ui.drawIconTextButton(cx, by, stopW, 32, RtsIcons.Icon.STOP, RtsI18n.zhEn("急停", "Stop"), "danger", mx, my, new Runnable() {
            @Override
            public void run() {
                RtsUiApi.get().stopAll(true);
                projApi.setAutoBuildEnabled(false);
                RtsUiApi.demolition().setAutoDemolishEnabled(false);
                invalidateHudDataCaches();
                MuoniumIslandBridge.publishNotice(
                        RtsI18n.zhEn("一键急停", "Emergency Stop"),
                        RtsI18n.zhEn("3D 自动建造与拆除已全部停止", "Stopped all 3D auto-build and demolish tasks"),
                        "err");
                showToast(RtsI18n.zhEn("已紧急停止所有自动建造与拆除", "Emergency stopped all auto-build and demolish tasks"));
            }
        }, null);
    }

    private String singleRegionHint() {
        if ("passive".equals(regionKind)) {
            return RtsI18n.zhEn("单格模式 · 点击方块切换被动保护", "Single block · Click to toggle passive protection");
        }
        return RtsI18n.zhEn("单格模式 · 左键切换名单 · 右键只清除这一格",
                "Single block · Left-click to toggle · Right-click to clear this block");
    }

    private void returnToCommander(LiquidCommanderScreen.Route targetRoute) {
        if (controller != null && controller.isEnabled()) {
            controller.setLocalCameraEnabled(false, false);
        }
        Minecraft.getMinecraft().displayGuiScreen(new LiquidCommanderScreen(targetRoute));
    }

    // ======================== 输入路由（MC GUI 坐标 -> Hi-DPI CSS 像素） ========================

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
                        showToast(RtsI18n.zhEn("已恢复隐藏范围 #" + picked.id() + " 可见", "Restored hidden region #" + picked.id()));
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
                    if (areaBox.cancelOnRightClick(button)) {
                        showToast(RtsI18n.zhEn("已取消当前框选", "Cancelled current box selection"));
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
                        showToast(RtsI18n.zhEn(
                                "已选定角点 1 (" + bx + ", " + by + ", " + bz + ") · 再点世界选角点 2 · 右键取消",
                                "Corner 1 (" + bx + ", " + by + ", " + bz + ") · Click Corner 2 · R-Click cancel"));
                    } else {
                        if (RegionDrawDraft.drawingFarm()) {
                            if (by != areaBox.getMinY()) {
                                showToast("请选择地面 Y=" + areaBox.getMinY() + " 的另一角，右键可重选");
                                return true;
                            }
                            areaBox.setCornerB(bx,by,bz);
                            showToast("农田 " + areaBox.getWidth() + "×" + areaBox.getDepth()
                                    + " · 作物架 Y=" + (by+1) + " · Enter 保存");
                            return true;
                        }
                        areaBox.setCornerB(bx, by, bz);
                        showToast(RtsI18n.zhEn(
                                "选区就绪 " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                        + " (" + areaBox.getVolume() + "格) · 滚轮调高 (Shift调底 · Alt±4) · Enter确认 · 右键取消",
                                "Box ready " + areaBox.getWidth() + "×" + areaBox.getHeight() + "×" + areaBox.getDepth()
                                        + " (" + areaBox.getVolume() + " blocks) · Wheel height (Shift bottom · Alt±4) · Enter confirm"));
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
                        StorageUiApi st = RtsUiApi.storage();
                        if (HudLogic.shouldClearStorageBlock(button, regionKind, isAreaBoxModeActive())) {
                            showToast(st.clearStorageBlock(pos).message);
                        } else if ("blacklist".equals(regionKind)) {
                            boolean added = st.toggleBlacklistBlock(pos);
                            showToast((added
                                    ? RtsI18n.zhEn("已加入存储黑名单：", "Added to storage blacklist: ")
                                    : RtsI18n.zhEn("已移出存储黑名单：", "Removed from storage blacklist: ")) + pos);
                        } else if ("passive".equals(regionKind)) {
                            boolean added = st.togglePassiveBlock(pos);
                            showToast((added
                                    ? RtsI18n.zhEn("已加入被动保护黑名单：", "Added to passive protection: ")
                                    : RtsI18n.zhEn("已移出被动保护黑名单：", "Removed from passive protection: ")) + pos);
                        } else {
                            boolean added = st.toggleWhitelistBlock(pos);
                            showToast((added
                                    ? RtsI18n.zhEn("已加入存储白名单：", "Added to storage whitelist: ")
                                    : RtsI18n.zhEn("已移出存储白名单：", "Removed from storage whitelist: ")) + pos);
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

        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            if (activeTool == Tool.REGION && RegionDrawDraft.machineIo() != null) {
                saveMachineIo();
                return true;
            }
            if (hasPinnedMultiblock()) {
                confirmPinnedMultiblock(Minecraft.getMinecraft());
                return true;
            }
            if (isAreaBoxModeActive()) {
                confirmActiveAreaBox();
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
        // Ctrl+[ / Ctrl+] 切换 TRM 深浅色主题（裸按 [ / ] 保持绑定为 BuilderScreen 相机移速调节！）
        if (HudLogic.shouldCycleThemeOnBracketKey(typedChar, keyCode, GuiScreen.isCtrlKeyDown())) {
            RtsTheme.ThemeDef next = RtsTheme.cycle(HudLogic.themeCycleDirection(typedChar, keyCode));
            showToast(RtsI18n.zhEn("已切换主题：", "Theme switched: ") + next.shortName());
            return true;
        }
        return false;
    }
}
