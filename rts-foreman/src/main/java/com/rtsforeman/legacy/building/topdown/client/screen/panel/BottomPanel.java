package com.rtsforeman.legacy.building.topdown.client.screen.panel;


import com.rtsforeman.legacy.building.topdown.Config;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.popup.RtsCraftFeedbackPopup;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.record.CraftableEntry;
import com.rtsforeman.legacy.building.topdown.client.screen.blueprint.BlueprintPanel;
import com.rtsforeman.legacy.building.topdown.client.screen.layout.BottomPanelLayoutTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.layout.CategoryTypes;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.util.RtsCraftablesUiHelper;
import com.rtsforeman.legacy.building.topdown.client.util.RtsCreativeItemCatalog;
import com.rtsforeman.legacy.building.topdown.client.widget.WindowTextBox;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelBrowseLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelBlueprintLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelCategoryLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelCraftDockLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelCraftLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelGridLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelHeaderLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelSortLayout;
import com.rtsforeman.legacy.ui.kit.layout.BottomPanelToolLayout;
import com.rtsforeman.legacy.ui.kit.layout.RtsMainlineLayout;
import com.rtsforeman.legacy.ui.core.bottom.BottomBarUiAction;
import com.rtsforeman.legacy.ui.core.bottom.BottomBarUiReducer;
import com.rtsforeman.legacy.ui.core.bottom.BottomBarUiState;
import com.rtsforeman.legacy.ui.core.bottom.BottomBarUiTab;
import com.rtsforeman.legacy.ui.core.bottom.BottomBarUiTransition;
import com.rtsforeman.legacy.ui.kit.animation.SystemUiClock;
import com.rtsforeman.legacy.ui.kit.animation.UiEasing;
import com.rtsforeman.legacy.ui.kit.animation.UiSelectionAnimationSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiTextField;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import net.minecraft.util.ChatComponentTranslation;

import java.util.*;

import static com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreenConstants.*;

/**
 * 底部面板——统一承载存储网格、分类列表、合成、流体与蓝图的集中式 UI。
 * <p>
 * 生命周期由 {@link BuilderScreen} 统一编排。
 */
public final class BottomPanel {

    // ── 状态 ──
    BuilderScreen screen;
    ClientRtsController controller;

    public BottomPanelLayoutTypes.BottomPanelTab bottomPanelTab = BottomPanelLayoutTypes.BottomPanelTab.CREATIVE;
    public int pinPage = 0;
    public int categoryScroll = 0;
    public int craftScroll = 0;
    public final Set<String> expandedCategoryMods = new HashSet<>();

    public int hoveredEntry = -1;
    public int hoveredRecentEntry = -1;
    public int hoveredFluidEntry = -1;
    public int hoveredCreativeEntry = -1;
    public int hoveredCraftableEntry = -1;
    public int hoveredToolSlot = -1;
    public boolean hoveredEmptyHandSlot = false;
    public int hoveredPinIndex = -1;
    public int hoveredGuiBindingSlot = -1;
    public boolean hoveredPinPageButton = false;

    public String craftSearchDraft;
    public int lastCraftablesStorageRevision = -1;
    String creativeCategory = "all";
    String creativeSearch = "";
    int creativePage = 0;
    private final UiSelectionAnimationSet<BottomBarUiTab> tabAnimations =
            new UiSelectionAnimationSet<>(SystemUiClock.INSTANCE,
                    Arrays.asList(BottomBarUiTab.values()),
                    110L, UiEasing.EASE_OUT_CUBIC);
    private final BottomPanelInputRouter inputRouter =
            new BottomPanelInputRouter(this);

    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        this.controller = controller;
    }

    // ── 渲染 ──

    public void render(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BottomPanelLayoutTypes.BottomPanelLayout layout = resolveBottomPanelLayout();
        String selectedStatus = selectedPlacementStatusText();
        BottomPanelHeaderLayout header =
                resolveHeaderLayout(layout, selectedStatus);
        BottomBarUiState core = BottomBarUiAdapter.snapshot(
                this, layout, selectedStatus, header.pluginVisible);
        BottomBarUiTab activeTab = core.activeTab;
        BottomPanelHeaderRenderer.render(
                g, screen.font(), header, core, tabAnimations,
                Config.isUiAnimationsEnabled(),
                translated("screen.rtsbuilding.creative.tab"),
                translated("screen.rtsbuilding.storage.tab"),
                translated("screen.rtsbuilding.blueprints.tab"),
                translated("screen.rtsbuilding.plugins.short"),
                mouseX, mouseY);

        if (activeTab == BottomBarUiTab.BLUEPRINTS) {
            BottomPanelHeaderLayout.Area content =
                    resolveBlueprintLayout(layout).content;
            BlueprintPanel.render(
                    g, screen.font(), this.controller,
                    content.x, content.y, content.width, content.height,
                    mouseX, mouseY);
            return;
        }

        BottomPanelSortLayout sortLayout = BottomPanelSortLayout.resolve(
                layout.sortX(), layout.sortY());
        BottomPanelSortRenderer.render(
                g, screen.font(), sortLayout,
                core.sortLabel, core.sortAscending);
        BottomPanelCraftDockLayout craftDockLayout = resolveCraftDockLayout(layout);
        this.hoveredGuiBindingSlot = BottomPanelCraftDockRenderer.render(
                g, screen.font(), core.toolSlots, this.controller,
                craftDockLayout, mouseX, mouseY);

        BottomPanelCategoryLayout categoryLayout = resolveCategoryLayout(
                layout, core.categories.size(), core.categoryScroll);
        this.categoryScroll = categoryLayout.scroll;
        BottomPanelCategoryRenderer.render(
                g, screen.font(),
                translated("screen.rtsbuilding.storage.category"),
                core.categories, categoryLayout);

        int storageX = layout.storageX();
        int storageY = layout.storageY();
        int storageW = layout.storageW();
        int craftPanelX = layout.craftPanelX();
        int mainStorageW = layout.mainStorageW();
        BottomPanelBrowseLayout browseLayout = resolveBrowseLayout(layout);

        if (screen.getSearchBox() != null) {
            if (!screen.getSearchBox().isFocused()) {
                syncSearchBoxForActiveTab();
            }
            GuiTextField sb = screen.getSearchBox();
            sb.xPosition = browseLayout.searchField.x;
            sb.yPosition = browseLayout.searchField.y;
            sb.width = browseLayout.searchField.width;
            sb.height = browseLayout.searchField.height;
            if (sb instanceof WindowTextBox) {
                ((WindowTextBox) sb).renderWidget(g, mouseX, mouseY, partialTick);
            } else {
                sb.drawTextBox();
            }
        }

        BottomPanelBrowseRenderer.renderControls(
                g, screen.font(), browseLayout,
                core.searchFocused, !core.search.isEmpty(),
                core.page, core.pageCount);

        renderToolArea(g, core, mouseX, mouseY, storageX, layout.toolY(), mainStorageW);

        int gridY = layout.gridY();
        int gridH = layout.gridH();
        int craftPanelY = layout.craftPanelY();
        int craftPanelH = layout.craftPanelH();
        if (activeTab == BottomBarUiTab.CREATIVE) {
            BottomPanelGridLayout.Layout grids = BottomPanelGridLayout.creative(
                    storageX, gridY, mainStorageW, gridH, SLOT, STORAGE_RECENT_GAP);
            BottomPanelGridLayout.GridView creativeView = gridView(
                    grids.main, core.creativeEntries.size(), 0);
            BottomPanelGridLayout.GridView recentView = gridView(
                    grids.recent, core.recentEntries.size(), 0);
            this.hoveredCreativeEntry = BottomPanelGridRenderer.renderCreative(
                    g, screen.font(), core.creativeEntries, creativeEntriesForCurrentFilter(),
                    creativeView, mouseX, mouseY);
            this.hoveredRecentEntry = BottomPanelGridRenderer.renderRecent(
                    g, screen.font(), core.recentEntries, this.controller.getRecentEntries(),
                    recentView, mouseX, mouseY);
            return;
        }
        int fluidW = getFluidStripWidth(mainStorageW);
        BottomPanelGridLayout.Layout grids = BottomPanelGridLayout.storage(
                storageX, gridY, mainStorageW, gridH, SLOT, STORAGE_RECENT_GAP, fluidW, 4);
        if (!grids.fluid.isEmpty()) {
            this.hoveredFluidEntry = BottomPanelGridRenderer.renderFluid(
                    g, screen.font(), core.fluidEntries, this.controller.getFluidEntries(),
                    gridView(grids.fluid, core.fluidEntries.size(), 0), mouseX, mouseY);
        }
        BottomPanelGridLayout.GridView storageView =
                gridView(grids.main, core.storageEntries.size(), 0);
        this.controller.updateStoragePageSize(storageView.capacity);
        this.hoveredEntry = BottomPanelGridRenderer.renderStorage(
                g, screen.font(), core.storageEntries, this.controller.getStorageEntries(),
                storageView, mouseX, mouseY, this.controller.isStorageLinked());
        this.hoveredRecentEntry = BottomPanelGridRenderer.renderRecent(
                g, screen.font(), core.recentEntries, this.controller.getRecentEntries(),
                gridView(grids.recent, core.recentEntries.size(), 0), mouseX, mouseY);
        renderCraftablesPanel(g, core, mouseX, mouseY, craftPanelX, craftPanelY, CRAFT_PANEL_W, craftPanelH, partialTick);
    }

    public void renderCraftFeedback(LegacyGuiGraphics g) {
        RtsCraftFeedbackPopup.render(g, screen.font(), screen.width,
                RtsMainlineLayout.TOP_H + 6, this.controller);
    }

    // ── 标签页渲染 ──

    String selectedPlacementStatusText() {
        if (this.controller.hasSelectedFluid()) {
            return screen.text("screen.rtsbuilding.status.selected_fluid", this.controller.getSelectedFluidLabel());
        }
        if (!this.controller.getSelectedItemLabel().isEmpty()) {
            return screen.text("screen.rtsbuilding.status.selected_item", screen.selectedItemStatusLabel());
        }
        if (this.controller.isEmptyHandSelected()) {
            return screen.text("screen.rtsbuilding.status.selected_empty_hand");
        }
        return screen.text("screen.rtsbuilding.status.selected_none");
    }

    BottomPanelLayoutTypes.BottomPanelTab activeBottomPanelTab() {
        if (this.bottomPanelTab == BottomPanelLayoutTypes.BottomPanelTab.CREATIVE && !isCreativePlayer()) {
            return BottomPanelLayoutTypes.BottomPanelTab.STORAGE;
        }
        if (this.bottomPanelTab == BottomPanelLayoutTypes.BottomPanelTab.BLUEPRINTS && !hasBlueprintAccess()) {
            return BottomPanelLayoutTypes.BottomPanelTab.STORAGE;
        }
        return this.bottomPanelTab;
    }

    /** 返回玩家当前是否真的看得到服务端储存页内容。 */
    public boolean isStorageBrowserVisible() {
        return activeBottomPanelTab() == BottomPanelLayoutTypes.BottomPanelTab.STORAGE;
    }

    boolean hasBlueprintAccess() {
        return Config.areBlueprintsEnabled();
    }

    boolean isCreativePlayer() {
        // 投影模式下，生存模式同样开放方块/机器目录标签页（仅生成客户端幽灵投影）；
        // 服务端模式下则与原版创造模式规则一致，同时保留存储与蓝图标签页。
        if (com.rtsforeman.legacy.building.projection.ProjectionManager.get().isProjectionModeEnabled()) {
            return true;
        }
        Minecraft mc = Minecraft.getMinecraft();
        return mc != null && mc.thePlayer != null && mc.thePlayer.capabilities.isCreativeMode;
    }

    // ── 工具栏 ── 快捷栏 / 置顶槽位 ──

    private void renderToolArea(LegacyGuiGraphics g, BottomBarUiState core,
            int mouseX, int mouseY, int storageX, int rowY, int storageW) {
        if (Minecraft.getMinecraft() == null || Minecraft.getMinecraft().thePlayer == null) {
            return;
        }

        BottomPanelToolLayout tools = BottomPanelToolLayout.standard(
                storageX, rowY, storageW,
                this.controller.getQuickSlotCount(), this.pinPage);
        this.pinPage = tools.pinPage();
        BottomPanelToolRenderer.HoverResult hover = BottomPanelToolRenderer.render(
                g, screen.font(), core,
                Minecraft.getMinecraft().thePlayer.inventory,
                this.controller, tools, mouseX, mouseY);
        this.hoveredToolSlot = hover.hotbarIndex;
        this.hoveredEmptyHandSlot = hover.emptyHand;
        this.hoveredPinIndex = hover.pinIndex;
        this.hoveredPinPageButton = hover.pinPager;
    }

    // ── 分类面板 ──

    static BottomPanelGridLayout.GridView gridView(
            BottomPanelGridLayout.GridArea area, int entryCount, int page) {
        return BottomPanelGridLayout.resolve(area, SLOT, SLOT - 2, entryCount, page);
    }

    // ── 合成面板 ──

    private void renderCraftablesPanel(LegacyGuiGraphics g, BottomBarUiState core,
            int mouseX, int mouseY, int x, int y, int width, int height, float partialTick) {
        syncCraftSearchValueFromController();
        List<CraftableEntry> sourceEntries = this.controller.getCraftableEntries();
        BottomPanelCraftLayout craftLayout = BottomPanelCraftLayout.resolve(
                x, y, width, height, core.craftableEntries.size(), this.craftScroll);
        this.craftScroll = craftLayout.scroll;
        this.hoveredCraftableEntry = BottomPanelCraftRenderer.render(
                g, screen.font(), screen.getCraftSearchBox(), core, sourceEntries,
                craftLayout, mouseX, mouseY, partialTick);
    }

    private void syncCraftSearchValueFromController() {
        GuiTextField csb = screen.getCraftSearchBox();
        if (csb == null || csb.isFocused()) {
            return;
        }
        String expected = this.craftSearchDraft == null ? "" : this.craftSearchDraft;
        if (!expected.equals(csb.getText())) {
            csb.setText(expected);
        }
    }

    private static String normalizeCraftSearchDraft(String value) {
        return RtsCraftablesUiHelper.normalizeSearchDraft(value);
    }

    public void openCraftQuantityDialog(CraftableEntry entry) {
        screen.blurSearchFocus();
        screen.openCraftQuantityWindow(entry);
    }

    public void submitCraftQuantityDialogIfReady() {
        screen.submitCraftQuantityWindowIfReady();
    }

    // ── 合成停靠栏 ──

    // ── 点击处理 ──

    public boolean handleClick(double mouseX, double mouseY) {
        return inputRouter.mousePressed(mouseX, mouseY, 0);
    }

    public boolean handleRightClick(double mouseX, double mouseY) {
        return inputRouter.mousePressed(mouseX, mouseY, 1);
    }

    public boolean handleMouseScrolled(double mouseX, double mouseY, double scrollY) {
        return inputRouter.mouseScrolled(mouseX, mouseY, scrollY);
    }

    /**
     * 统一让生产输入先经过 Core reducer，再由平台适配器执行网络、背包或窗口副作用。
     * BottomPanel 仍是编排 owner，但不再各自发明分页/搜索/分类状态转移。
     */
    BottomBarUiTransition dispatchCore(BottomBarUiAction action) {
        BottomBarUiState state = snapshotCore(resolveBottomPanelLayout());
        BottomBarUiTransition transition = BottomBarUiReducer.apply(state, action);
        BottomBarUiAdapter.apply(this, transition);
        return transition;
    }

    /**
     * 头部绘制与输入都从同一份 Kit 几何快照读取页签和右侧入口，避免窄屏下各自推导可见性。
     */
    BottomPanelHeaderLayout resolveHeaderLayout(
            BottomPanelLayoutTypes.BottomPanelLayout layout,
            String selectedStatus) {
        return BottomPanelHeaderLayout.resolve(
                layout.panelX(), layout.panelY(),
                layout.panelW(), layout.panelH(),
                isCreativePlayer(), hasBlueprintAccess(),
                screen.font().getStringWidth(selectedStatus), true);
    }

    BottomBarUiState snapshotCore(
            BottomPanelLayoutTypes.BottomPanelLayout layout) {
        String selectedStatus = selectedPlacementStatusText();
        BottomPanelHeaderLayout header =
                resolveHeaderLayout(layout, selectedStatus);
        return BottomBarUiAdapter.snapshot(
                this, layout, selectedStatus, header.pluginVisible);
    }

    /** 分类滚动共享 Core 的边界钳制，滚轮与上下箭头因此完全同义。 */
    // ── 内部点击处理 ──

    public void handleStorageSearchChanged(String value) {
        dispatchCore(BottomBarUiAction.value(BottomBarUiAction.Type.SET_SEARCH,
                value == null ? "" : value));
    }

    /** 仅供生产适配器执行 Core 已裁定的搜索副作用，避免监听器递归。 */
    void applyStorageSearchValue(String value) {
        String next = value == null ? "" : value;
        if (activeBottomPanelTab() == BottomPanelLayoutTypes.BottomPanelTab.CREATIVE) {
            this.creativeSearch = next;
            this.creativePage = 0;
            return;
        }
        this.controller.setStorageSearch(next);
    }

    void syncSearchBoxForActiveTab() {
        GuiTextField sb = screen.getSearchBox();
        if (sb == null) {
            return;
        }
        String expected = activeBottomPanelTab() == BottomPanelLayoutTypes.BottomPanelTab.CREATIVE
                ? this.creativeSearch
                : this.controller.getStorageSearch();
        if (!expected.equals(sb.getText())) {
            sb.setText(expected);
        }
    }

    public void applyCraftSearchDraft() {
        GuiTextField csb = screen.getCraftSearchBox();
        String next = normalizeCraftSearchDraft(csb == null ? this.craftSearchDraft : csb.getText());
        this.craftSearchDraft = next;
        if (csb != null && !next.equals(csb.getText())) {
            csb.setText(next);
        }
        dispatchCore(BottomBarUiAction.value(BottomBarUiAction.Type.SET_CRAFT_SEARCH, next));
        dispatchCore(BottomBarUiAction.simple(BottomBarUiAction.Type.APPLY_CRAFT_SEARCH));
    }

    // ── 布局与尺寸计算 ──

    public BottomPanelLayoutTypes.BottomPanelLayout resolveBottomPanelLayout() {
        RtsMainlineLayout.BottomPanel layout = RtsMainlineLayout.bottomPanel(
                screen.width, screen.height, this.panelHeight);
        this.panelHeight = layout.panelH;

        return new BottomPanelLayoutTypes.BottomPanelLayout(
                layout.panelX, layout.panelY, layout.panelW, layout.panelH,
                layout.sortX, layout.sortY, layout.craftDockX, layout.craftDockY,
                layout.categoryX, layout.categoryY, layout.categoryH,
                layout.storageX, layout.storageY, layout.storageW,
                layout.craftPanelX, layout.mainStorageW, layout.searchW, layout.pagerX,
                layout.toolY, layout.gridY, layout.gridH, layout.storageRows,
                layout.craftPanelY, layout.craftPanelH);
    }

    int panelHeight = DEFAULT_BOTTOM_H;

    public int getBottomY() {
        return resolveBottomPanelLayout().panelY();
    }

    public int getFloatingPanelAvailableHeight(int panelY) {
        return Math.max(0, getBottomY() - panelY - 6);
    }

    public boolean isInsideBottomPanel(double mouseX, double mouseY) {
        return resolveBottomPanelLayout().contains(mouseX, mouseY);
    }

    public boolean isWorldArea(double mouseX, double mouseY) {
        return mouseY > TOP_H && !isInsideBottomPanel(mouseX, mouseY);
    }

    void adjustBottomPanelSize(int direction) {
        int dynamicMaxH = Math.max(MIN_BOTTOM_H, Math.min(MAX_BOTTOM_H, screen.height - TOP_H - 16));
        int minH = Math.min(dynamicMaxH, Math.max(MIN_BOTTOM_H, minimumBottomHeightForGridRows(MIN_STORAGE_GRID_ROWS)));
        this.panelHeight = MathHelper.clamp(this.panelHeight + (direction * SLOT), minH, dynamicMaxH);
    }

    private int minimumBottomHeightForGridRows(int rows) {
        int gridTopOffset = BOTTOM_PANEL_HEADER_H + 4 + 17 + TOOL_AREA_H + 4;
        return gridTopOffset + BOTTOM_PANEL_PADDING + (Math.max(1, rows) * SLOT);
    }

    BottomPanelCraftDockLayout resolveCraftDockLayout(
            BottomPanelLayoutTypes.BottomPanelLayout layout) {
        return BottomPanelCraftDockLayout.resolve(
                layout.craftDockX(), layout.craftDockY(),
                this.controller.getGuiBindingCount());
    }

    static BottomPanelCategoryLayout resolveCategoryLayout(
            BottomPanelLayoutTypes.BottomPanelLayout layout,
            int totalRows,
            int scroll) {
        return BottomPanelCategoryLayout.resolve(
                layout.categoryX(), layout.categoryY(),
                BottomPanelCategoryLayout.WIDTH, layout.categoryH(),
                totalRows, scroll);
    }

    static BottomPanelBrowseLayout resolveBrowseLayout(
            BottomPanelLayoutTypes.BottomPanelLayout layout) {
        return BottomPanelBrowseLayout.resolve(
                layout.storageX(), layout.storageY(),
                layout.searchW(), layout.pagerX());
    }

    private static BottomPanelBlueprintLayout resolveBlueprintLayout(
            BottomPanelLayoutTypes.BottomPanelLayout layout) {
        return BottomPanelBlueprintLayout.resolve(
                layout.panelX(), layout.panelY(),
                layout.panelW(), layout.panelH());
    }

    // ── 分类构建 ──

    List<CategoryTypes.CategoryRow> buildCategoryRows() {
        String allLabel = translated("screen.rtsbuilding.creative.all");
        if (activeBottomPanelTab() == BottomPanelLayoutTypes.BottomPanelTab.CREATIVE) {
            return BottomPanelCategoryBuilder.creativeRows(
                    this.creativeCategory,
                    this.expandedCategoryMods,
                    allLabel,
                    RtsCreativeItemCatalog.get().categories());
        }
        return BottomPanelCategoryBuilder.storageRows(
                this.controller.getStorageCategories(),
                this.controller.getStorageCategory(),
                this.expandedCategoryMods,
                allLabel);
    }

    private String activeCategoryToken() {
        return activeBottomPanelTab() == BottomPanelLayoutTypes.BottomPanelTab.CREATIVE
                ? this.creativeCategory
                : this.controller.getStorageCategory();
    }

    List<RtsCreativeItemCatalog.CreativeEntry> creativeEntriesForCurrentFilter() {
        return RtsCreativeItemCatalog.get().entries(this.creativeCategory, this.creativeSearch);
    }

    private int creativePageCount(int width, int height) {
        int cols = Math.max(1, width / SLOT);
        int rows = Math.max(1, height / SLOT);
        int maxSlots = Math.max(1, cols * rows);
        return Math.max(1, (int) Math.ceil(creativeEntriesForCurrentFilter().size() / (double) maxSlots));
    }

    public RtsCreativeItemCatalog.CreativeEntry getCreativeEntryForTooltip(int index) {
        List<RtsCreativeItemCatalog.CreativeEntry> entries = creativeEntriesForCurrentFilter();
        return index >= 0 && index < entries.size() ? entries.get(index) : null;
    }

    void toggleCategoryExpansion(String modNamespace) {
        if (isBlank(modNamespace)) {
            return;
        }
        if (this.expandedCategoryMods.contains(modNamespace)) {
            this.expandedCategoryMods.remove(modNamespace);
        } else {
            this.expandedCategoryMods.add(modNamespace);
        }
    }

    // ── 置顶 / 工具栏辅助方法 ──

    void setSelectedToolSlot(int slot) {
        if (Minecraft.getMinecraft() == null || Minecraft.getMinecraft().thePlayer == null) {
            return;
        }
        Minecraft.getMinecraft().thePlayer.inventory.currentItem = MathHelper.clamp(slot, 0, 8);
    }

    int getFluidStripWidth(int storageWidth) {
        int wanted = SLOT * 2;
        if (storageWidth < wanted + SLOT * 3) {
            return 0;
        }
        return wanted;
    }

    // ── 排序标签 ──

    // ── 工具方法 ──

    public void syncCraftablesPanelState() {
        if (this.lastCraftablesStorageRevision != this.controller.getStorageRevision()) {
            this.lastCraftablesStorageRevision = this.controller.getStorageRevision();
            this.controller.requestCraftables();
        }
        syncCraftSearchValueFromController();
    }

    private static String translated(String key) {
        return new ChatComponentTranslation(key).getFormattedText();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
