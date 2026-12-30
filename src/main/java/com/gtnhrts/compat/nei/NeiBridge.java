package com.gtnhrts.compat.nei;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay;
import codechicken.nei.BookmarkPanel;
import codechicken.nei.Button;
import codechicken.nei.ItemPanel;
import codechicken.nei.ItemPanels;
import codechicken.nei.ItemsGrid;
import codechicken.nei.Label;
import codechicken.nei.LayoutManager;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.NEIClientUtils;
import codechicken.nei.PanelWidget;
import codechicken.nei.SearchField;
import codechicken.nei.TextField;
import codechicken.nei.Widget;
import codechicken.nei.api.GuiInfo;
import codechicken.nei.guihook.GuiContainerManager;
import codechicken.nei.guihook.IContainerDrawHandler;
import codechicken.nei.guihook.IContainerInputHandler;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.GuiUsageRecipe;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * 带安全保护的 GTNH 2.9.0 NEI 集成桥接层：
 * <ul>
 *   <li>注册 {@link RtsNeiGuiHandler}，使 NEI 左侧书签面板与右侧物品网格能干净地渲染在
 *       统一建造界面 {@link BuilderScreen}（以及独立界面 {@link RtsCommanderGui}）两侧。</li>
 *   <li>注册 {@link RtsRecipeButtonHandler}，为可识别的 NEI 配方添加预览或选方按钮。</li>
 *   <li>拦截 {@link BuilderScreen} 内对 NEI 物品网格与书签面板的左键点击，将其用于选择虚影投影方块/机器
 *       或加入自动合成生产队列（绝不发送任何 NEI 作弊刷物品数据包！）。</li>
 *   <li>支持在任意背包/NEI 界面内对鼠标悬停物品按下快捷键 [K]，直接将其加入 RTS 生产队列。</li>
 * </ul>
 */
public final class NeiBridge {
    private static boolean initialized;

    /** 纯 Java 无头可测试的 NEI 侧边栏点击路由策略（零 MC/NEI/LWJGL 类引用）。 */
    public static final class SidebarClickPolicy {
        public enum Action {
            NONE,
            OPEN_USAGE,
            OPEN_QUANTITY_PICKER,
            SELECT_PROJECTION
        }

        private SidebarClickPolicy() {}

        public static String rightClickRecipeMode() {
            // GuiUsageRecipe chooses the direction. Its query ID describes the input type.
            return "item";
        }

        public static Action resolveClickAction(int button,
                                                boolean isBuilderScreen,
                                                boolean isCommanderScreen,
                                                boolean shiftDown,
                                                boolean isPlaceableBlock) {
            if (!isBuilderScreen && !isCommanderScreen) return Action.NONE;
            if (button == 1) return Action.OPEN_USAGE;
            if (button != 0) return Action.NONE;
            if (isBuilderScreen) {
                return (shiftDown || !isPlaceableBlock) ? Action.OPEN_QUANTITY_PICKER : Action.SELECT_PROJECTION;
            }
            return Action.OPEN_QUANTITY_PICKER;
        }
    }

    /** 纯 Java 无头可测试的换肤 RTS 界面 Esc 与背包键键盘路由策略。 */
    public static final class KeyRoutingPolicy {
        public enum KeyAction {
            DELEGATE,
            UNFOCUS_NEI_TEXT,
            CLOSE_POPUP_OR_MODAL,
            ANIMATED_CLOSE,
            BLOCK_CLOSE_WHILE_TYPING
        }

        private KeyRoutingPolicy() {}

        public static KeyAction resolveCommanderKey(int keyCode,
                                                    int inventoryKeyCode,
                                                    boolean neiTextFieldFocused,
                                                    boolean rtsInputFocused,
                                                    boolean popupOpen,
                                                    boolean modalOpen) {
            if (neiTextFieldFocused) {
                if (keyCode == 1) { // KEY_ESCAPE
                    return KeyAction.UNFOCUS_NEI_TEXT;
                }
                if (inventoryKeyCode != 0 && keyCode == inventoryKeyCode) {
                    return KeyAction.BLOCK_CLOSE_WHILE_TYPING;
                }
                return KeyAction.DELEGATE;
            }
            if (rtsInputFocused) {
                return KeyAction.DELEGATE;
            }
            if (keyCode == 1) { // KEY_ESCAPE
                if (popupOpen || modalOpen) {
                    return KeyAction.CLOSE_POPUP_OR_MODAL;
                }
                return KeyAction.ANIMATED_CLOSE;
            }
            if (modalOpen) {
                return KeyAction.DELEGATE;
            }
            if (inventoryKeyCode != 0 && keyCode == inventoryKeyCode) {
                return KeyAction.ANIMATED_CLOSE;
            }
            return KeyAction.DELEGATE;
        }
    }

    private NeiBridge() {}

    public static synchronized void init() {
        if (initialized) return;
        if (!Loader.isModLoaded("NotEnoughItems")) {
            GtnhRtsMod.LOG.info("NotEnoughItems not detected; NEI integration disabled.");
            return;
        }
        try {
            NeiImpl.register();
            initialized = true;
            GtnhRtsMod.LOG.info("GTNH 2.9.0 NEI integration registered (unified BuilderScreen bookmarks/grid, click/drag, recipe [R] button).");
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("Failed to register NEI integration: {}", e.getMessage());
        }
    }

    // GT builds this map lazily. Let the first population finish on the client thread before
    // NEI fans out across recipe handlers, which can otherwise read the map mid-resize.
    private static void prepareRecipeLookup() {
        if (!com.gtnhrts.world.GtMachineInspector.isGregTechLoaded()) return;
        try {
            gregtech.api.util.GTOreDictUnificator.getNonUnifiedStacks(new ItemStack[0]);
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.debug("Could not prepare GregTech's NEI item alternatives", e);
        }
    }

    public static void openUsagesFor(ItemStack stack) {
        openUsagesFor(null, stack);
    }

    public static void openUsagesFor(ItemKey key, ItemStack stack) {
        if ((key == null && stack == null) || !Loader.isModLoaded("NotEnoughItems")) return;
        prepareRecipeLookup();
        try {
            if (stack != null && GuiUsageRecipe.openRecipeGui(SidebarClickPolicy.rightClickRecipeMode(), stack.copy())) return;
            var fluid = key == null ? null : ItemKeyAdapter.toFluidStack(key, 1000);
            if (fluid != null) GuiUsageRecipe.openRecipeGui("liquid", fluid);
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("Failed to open NEI usages: {}", e.getMessage());
        }
    }

    // NEI 的一张卡可能先展示固体副产物。仅在这次打开的配方页中保留玩家实际查找的目标。
    private static final java.util.Map<GuiScreen, ItemKey> queriedProducts = new java.util.WeakHashMap<>();

    static ItemKey queriedProduct(GuiScreen screen) { return queriedProducts.get(screen); }

    public static void openRecipesFor(ItemStack stack) {
        openRecipesFor(null, stack);
    }

    public static void openRecipesFor(ItemKey key, ItemStack stack) {
        if ((key == null && stack == null) || !Loader.isModLoaded("NotEnoughItems")) return;
        prepareRecipeLookup();
        try {
            NeiImpl.openRecipes(key, stack);
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("Failed to open NEI recipe view: {}", e.getMessage());
        }
    }

    /** 当 NEI 底部搜索框正处于输入焦点时返回 true（此时 RTS 快捷键与 WASD 应让位给打字输入）。 */
    public static boolean hiddenIngredient(ItemKey key) {
        if (!initialized || key == null || key.isFluid()) return false;
        var stack = ItemKeyAdapter.toStack(key);
        return stack != null && NeiImpl.hiddenIngredient(stack);
    }

    public static boolean isSearchFieldFocused() {
        if (!initialized || !Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return NeiImpl.isSearchFocused();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 当 NEI 搜索框或物品数量输入框任一处于焦点状态时返回 true。 */
    public static boolean isAnyTextFieldFocused() {
        if (!initialized || !Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return NeiImpl.isAnyTextFieldFocused();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 当玩家聚焦 RTS 控制台输入框时，取消 NEI 搜索框与数量框的焦点。 */
    public static void clearNeiTextFocus() {
        if (!initialized || !Loader.isModLoaded("NotEnoughItems")) return;
        try {
            NeiImpl.clearTextFocus();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 为 TRM-UI RTS 界面（{@link LiquidCommanderScreen} 与 {@link BuilderScreen}）准备 NEI 布局：
     * <ul>
     *   <li>单次安装 {@code CommanderNeiDrawProxy}，防止 NEI 在我们的界面上绘制旧式石头按钮或黑底框。</li>
     *   <li>从绘制与交互控件集合中同时移除左下角 {@code options}、{@code bookmarksButton} 以及 GTNH Planner 的
     *       {@code OpenFlowchartButton}，杜绝原版/规划器按钮突兀外露。</li>
     *   <li>仅从 {@code drawWidgets} 中剥离已换肤的 NEI 控件（搜索框、数量栏、翻页/分组按钮），
     *       同时在 {@code controlWidgets} 中保留其 100% 交互能力，并返回实时几何坐标与状态，
     *       交由 {@link com.gtnhrts.ui.screen.TrNeiSkinRenderer} 以高分屏 TRM-UI 原生风格绘制！</li>
     * </ul>
     */
    public static NeiCommanderOverlayData prepareCommanderRender(GuiContainer gui, int mcMouseX, int mcMouseY) {
        if (gui == null || !Loader.isModLoaded("NotEnoughItems")) return null;
        try {
            return NeiImpl.prepareCommanderRender(gui, mcMouseX, mcMouseY);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public enum NeiButtonKind {
        PREV, NEXT, MINUS, PLUS, GROUPS, PULL, GENERIC
    }

    public static final class NeiButtonSnapshot {
        public final int x, y, w, h;
        public final String label;
        public final NeiButtonKind kind;
        public final boolean hovered;
        public final boolean active;
        public final boolean disabled;

        public NeiButtonSnapshot(int x, int y, int w, int h, String label, NeiButtonKind kind,
                                 boolean hovered, boolean active, boolean disabled) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.label = label != null ? label : "";
            this.kind = kind;
            this.hovered = hovered;
            this.active = active;
            this.disabled = disabled;
        }
    }

    public static final class NeiLabelSnapshot {
        public final int cx, cy;
        public final String text;

        public NeiLabelSnapshot(int cx, int cy, String text) {
            this.cx = cx;
            this.cy = cy;
            this.text = text != null ? text : "";
        }
    }

    public static final class NeiFieldSnapshot {
        public final int x, y, w, h;
        public final String text;
        public final String placeholder;
        public final boolean focused;
        public final boolean hovered;
        public final int cursorPos;
        public final boolean inventorySearchMode;
        public final boolean noResults;
        public final boolean centered;

        public NeiFieldSnapshot(int x, int y, int w, int h, String text, String placeholder,
                                boolean focused, boolean hovered, int cursorPos,
                                boolean inventorySearchMode, boolean noResults, boolean centered) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.text = text != null ? text : "";
            this.placeholder = placeholder != null ? placeholder : "";
            this.focused = focused;
            this.hovered = hovered;
            this.cursorPos = cursorPos;
            this.inventorySearchMode = inventorySearchMode;
            this.noResults = noResults;
            this.centered = centered;
        }
    }

    public static final class NeiCommanderOverlayData {
        public final NeiFieldSnapshot searchField;
        public final NeiFieldSnapshot quantityField;
        public final List<NeiButtonSnapshot> buttons;
        public final List<NeiLabelSnapshot> labels;
        public final int rightFooterBottomMc;

        public NeiCommanderOverlayData(NeiFieldSnapshot searchField, NeiFieldSnapshot quantityField,
                                       List<NeiButtonSnapshot> buttons, List<NeiLabelSnapshot> labels,
                                       int rightFooterBottomMc) {
            this.searchField = searchField;
            this.quantityField = quantityField;
            this.buttons = buttons;
            this.labels = labels;
            this.rightFooterBottomMc = rightFooterBottomMc;
        }
    }

    /** 当 NEI 已加载且未被玩家手动隐藏（如通过 NEI 隐藏开关）时返回 true。 */
    public static boolean isNeiVisible() {
        if (!Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return NeiImpl.isVisible();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 当 {@link LiquidCommanderScreen} 内的 GTNH 2.9.0 NEI 左右侧边栏与底部搜索框处于启用状态时返回 true。 */
    public static boolean isCommanderNeiActive() {
        return RtsConfig.uiShowNeiSidebars && isNeiVisible();
    }

    /** 当 3D 俯视建造 {@link BuilderScreen} 内的 NEI 侧边栏处于启用状态时返回 true（默认关闭）。 */
    public static boolean isBuilderNeiActive() {
        return RtsConfig.uiShowBuilderNeiSidebars && isNeiVisible();
    }

    /** Logical size of an NEI slot at the player's current GUI scale. */
    public static int inventorySlotSize(int logicalWidth, int guiWidth) {
        if (guiWidth > 0 && isCommanderNeiActive()) {
            try {
                int px = NeiImpl.slotSize();
                if (px > 0) return Math.round((float) px * logicalWidth / guiWidth);
            } catch (RuntimeException | LinkageError unavailable) {}
        }
        return 28;
    }

    /** Null means NEI has no live search box, which is different from an empty query. */
    public static String inventoryQuery() {
        if (!isCommanderNeiActive()) return null;
        try {
            return NeiImpl.inventoryQuery();
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    public static void inventoryQuery(String text) {
        if (text == null || !Loader.isModLoaded("NotEnoughItems")) return;
        try {
            NeiImpl.inventoryQuery(text);
        } catch (RuntimeException | LinkageError unavailable) {}
    }

    /** 在切换侧边栏显隐或调整窗口尺寸后立即重新执行 NEI 布局计算。 */
    public static void refreshLayout(GuiContainer gui) {
        if (gui == null || !Loader.isModLoaded("NotEnoughItems")) return;
        try {
            NeiImpl.refreshLayout(gui);
        } catch (Throwable ignored) {
        }
    }

    /** 返回 MC GUI 坐标系下 NEI 左侧书签面板的实时边界 {@code [x, y, w, h]}，不可用时返回 {@code null}。 */
    public static int[] getBookmarkPanelBounds() {
        if (!Loader.isModLoaded("NotEnoughItems")) return null;
        try {
            return NeiImpl.bookmarkPanelBounds();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 返回 MC GUI 坐标系下 NEI 右侧物品面板的实时边界 {@code [x, y, w, h]}，不可用时返回 {@code null}。 */
    public static int[] getItemPanelBounds() {
        if (!Loader.isModLoaded("NotEnoughItems")) return null;
        try {
            return NeiImpl.itemPanelBounds();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 返回 MC GUI 坐标系下 NEI 底部搜索框的实时边界 {@code [x, y, w, h]}，不可用时返回 {@code null}。 */
    public static int[] getSearchFieldBounds() {
        if (!Loader.isModLoaded("NotEnoughItems")) return null;
        try {
            return NeiImpl.searchFieldBounds();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 返回 NEI 左侧书签面板当前收藏的物品数量（为空或不可用时返回 0）。 */
    public static int getBookmarkCount() {
        if (!Loader.isModLoaded("NotEnoughItems")) return 0;
        try {
            return NeiImpl.bookmarkCount();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 若当前鼠标光标下存在 NEI 悬停物品（例如正在显示物品提示框或 Shift+Z 3D 预览），返回 true。 */
    public static boolean isItemHovered(GuiContainer gui) {
        if (gui == null || !Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return GuiContainerManager.getStackMouseOver(gui) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class NeiImpl implements IContainerInputHandler {
        static boolean hiddenIngredient(ItemStack stack) {
            return codechicken.nei.api.ItemInfo.isHidden(stack);
        }

        private static final NeiImpl INSTANCE = new NeiImpl();

        private static boolean drawProxyInstalled;

        static void register() {
            GuiInfo.guiHandlers.addFirst(new RtsNeiGuiHandler());
            GuiContainerManager.inputHandlers.addFirst(INSTANCE);
            MinecraftForge.EVENT_BUS.register(new RtsRecipeButtonHandler());
            ensureDrawProxyInstalled();
        }

        static void ensureDrawProxyInstalled() {
            if (drawProxyInstalled) return;
            try {
                int size = GuiContainerManager.drawHandlers.size();
                for (int i = 0; i < size; i++) {
                    IContainerDrawHandler handler = GuiContainerManager.drawHandlers.get(i);
                    if (handler instanceof CommanderNeiDrawProxy) {
                        drawProxyInstalled = true;
                        return;
                    }
                    if (handler instanceof LayoutManager) {
                        GuiContainerManager.drawHandlers.set(i, new CommanderNeiDrawProxy(handler));
                        drawProxyInstalled = true;
                        GtnhRtsMod.LOG.info("Installed CommanderNeiDrawProxy over NEI LayoutManager at index {}.", i);
                        return;
                    }
                }
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("Failed to install CommanderNeiDrawProxy: {}", t.toString());
            }
        }

        static NeiCommanderOverlayData prepareCommanderRender(GuiContainer gui, int mcMouseX, int mcMouseY) {
            ensureDrawProxyInstalled();
            return null;
        }

        private static final class CommanderNeiDrawProxy implements IContainerDrawHandler {
            private final IContainerDrawHandler delegate;

            CommanderNeiDrawProxy(IContainerDrawHandler delegate) {
                this.delegate = delegate;
            }

            @Override
            public void onPreDraw(GuiContainer gui) {
                delegate.onPreDraw(gui);
            }

            @Override
            public void renderObjects(GuiContainer gui, int mousex, int mousey) {
                if (gui instanceof LiquidCommanderScreen
                        && ((LiquidCommanderScreen) gui).shouldHideNeiForTransition()) {
                    return;
                }
                delegate.renderObjects(gui, mousex, mousey);
            }

            @Override
            public void postRenderObjects(GuiContainer gui, int mousex, int mousey) {
                delegate.postRenderObjects(gui, mousex, mousey);
            }

            @Override
            public void renderSlotUnderlay(GuiContainer gui, Slot slot) {
                delegate.renderSlotUnderlay(gui, slot);
            }

            @Override
            public void renderSlotOverlay(GuiContainer gui, Slot slot) {
                delegate.renderSlotOverlay(gui, slot);
            }
        }

        static void openRecipes(ItemKey key, ItemStack stack) {
            boolean opened = false;
            net.minecraftforge.fluids.FluidStack fs = key != null
                    ? ItemKeyAdapter.toFluidStack(key, 1000)
                    : ItemKeyAdapter.getFluidOrDisplayFluid(stack);
            if (key != null && key.isSmelteryFluid() && fs != null) {
                opened = GuiCraftingRecipe.openRecipeGui("liquid", fs);
            }
            if (!opened && stack != null) {
                opened = GuiCraftingRecipe.openRecipeGui("item", stack);
            }
            if (!opened && fs != null) {
                opened = GuiCraftingRecipe.openRecipeGui("liquid", fs);
            }
            if (!opened) {
                ProductionQueue.get().clearPendingResolution();
            } else if (Minecraft.getMinecraft().currentScreen instanceof GuiCraftingRecipe gui) {
                ItemKey requested = key != null ? key : ItemKeyAdapter.fromRecipeOrNeiStack(stack);
                if (requested != null) queriedProducts.put(gui, requested);
            }
        }

        static boolean isSearchFocused() {
            return LayoutManager.searchField != null && LayoutManager.searchField.focused();
        }

        static boolean isAnyTextFieldFocused() {
            return (LayoutManager.searchField != null && LayoutManager.searchField.focused())
                    || (LayoutManager.quantity != null && LayoutManager.quantity.focused());
        }

        static void clearTextFocus() {
            if (LayoutManager.searchField != null && LayoutManager.searchField.focused()) {
                LayoutManager.searchField.setFocus(false);
            }
            if (LayoutManager.quantity != null && LayoutManager.quantity.focused()) {
                LayoutManager.quantity.setFocus(false);
            }
        }

        static boolean isVisible() {
            return NEIClientConfig.isEnabled() && !NEIClientConfig.isHidden();
        }

        static void refreshLayout(GuiContainer gui) {
            LayoutManager.layout(gui);
        }

        static int slotSize() { return codechicken.nei.ItemsGrid.SLOT_SIZE; }

        static String inventoryQuery() {
            return LayoutManager.searchField == null ? null : LayoutManager.searchField.text();
        }

        static void inventoryQuery(String text) {
            if (LayoutManager.searchField != null && !text.equals(LayoutManager.searchField.text()))
                LayoutManager.searchField.setText(text);
        }

        static int[] bookmarkPanelBounds() {
            return widgetBounds(ItemPanels.bookmarkPanel);
        }

        static int[] itemPanelBounds() {
            return widgetBounds(ItemPanels.itemPanel);
        }

        static int[] searchFieldBounds() {
            return widgetBounds(LayoutManager.searchField);
        }

        static int[] widgetBounds(codechicken.nei.Widget w) {
            if (w == null || w.w <= 4 || w.h <= 4) return null;
            return new int[] { w.x, w.y, w.w, w.h };
        }

        static int bookmarkCount() {
            if (ItemPanels.bookmarkPanel == null) return 0;
            java.util.ArrayList<ItemStack> items = ItemPanels.bookmarkPanel.getItems();
            return items != null ? items.size() : 0;
        }

        private static java.lang.reflect.Field fSubpanelMouseDown;
        private static boolean subpanelFieldSearched;

        private static int getSubpanelMouseDown(codechicken.nei.AbstractSubpanel<?> sub) {
            if (sub == null) return -1;
            if (!subpanelFieldSearched) {
                subpanelFieldSearched = true;
                try {
                    fSubpanelMouseDown = codechicken.nei.AbstractSubpanel.class.getDeclaredField("mouseDownItemIndex");
                    fSubpanelMouseDown.setAccessible(true);
                } catch (Throwable ignored) {
                    fSubpanelMouseDown = null;
                }
            }
            if (fSubpanelMouseDown == null) return -1;
            try {
                return fSubpanelMouseDown.getInt(sub);
            } catch (Throwable ignored) {
                return -1;
            }
        }

        private static void clearSubpanelMouseDown(codechicken.nei.AbstractSubpanel<?> sub) {
            if (sub == null) return;
            getSubpanelMouseDown(sub); // 确保反射字段已完成解析
            if (fSubpanelMouseDown != null) {
                try {
                    fSubpanelMouseDown.setInt(sub, -1);
                } catch (Throwable ignored) {}
            }
        }

        private static codechicken.nei.AbstractSubpanel<?>[] getItemSubpanels() {
            if (ItemPanels.itemPanel == null) return new codechicken.nei.AbstractSubpanel<?>[0];
            return new codechicken.nei.AbstractSubpanel<?>[] {
                    ItemPanels.itemPanel.historyPanel,
                    ItemPanels.itemPanel.craftablesPanel
            };
        }

        private static void clearPanelMouseDownSlots() {
            if (ItemPanels.itemPanel != null) {
                ItemPanels.itemPanel.mouseDownSlot = -1;
                clearSubpanelMouseDown(ItemPanels.itemPanel.historyPanel);
                clearSubpanelMouseDown(ItemPanels.itemPanel.craftablesPanel);
            }
            if (ItemPanels.bookmarkPanel != null) {
                ItemPanels.bookmarkPanel.mouseDownSlot = -1;
            }
        }

        @Override
        public boolean keyTyped(GuiContainer gui, char keyChar, int keyCode) {
            if (StandaloneQuantityPickerOverlay.isOpen()) {
                // Bug #3：GTNH NEI 重写了 GuiContainer.handleKeyboardInput() 且不调用 super，
                // 因此需在此处直接将按键事件转发给 StandaloneQuantityPickerOverlay！
                StandaloneQuantityPickerOverlay.get().handleKeyTyped(keyChar, keyCode);
                return true;
            }
            // 保护自动化操作中的服务端容器界面，防止在 NEI 事件循环内误按 Esc / E 中途关掉 GUI
            Minecraft mc = Minecraft.getMinecraft();
            if (TaskManager.get().isAutoControlActive()
                    && gui != null && !isAnyTextFieldFocused()
                    && !AutoInputGuard.isUserInteractiveGui(mc, gui)) {
                return AutoInputGuard.handleBotContainerKey(mc, keyCode, GuiScreen.isShiftKeyDown());
            }
            // 模态弹窗隔离：在 NEI LayoutManager 抢占 R/U/A/O/Backspace 之前吞掉所有按键事件！
            if (gui instanceof LiquidCommanderScreen && ((LiquidCommanderScreen) gui).isModalOpen()) {
                ((LiquidCommanderScreen) gui).handleModalKeyTyped(keyChar, keyCode);
                return true;
            }
            if (gui instanceof BuilderScreen) {
                Builder3DHud hud = ((BuilderScreen) gui).getBuilder3dHud();
                if (hud != null && hud.isOverlayBlocking()) {
                    hud.keyTyped(keyChar, keyCode);
                    return true;
                }
            }

            // 在 NEI 搜索框或数量框打字时不劫持输入按键，但保留 Esc 键用于干净地退出输入框焦点！
            try {
                if (isAnyTextFieldFocused()) {
                    if (keyCode == Keyboard.KEY_ESCAPE
                            && (gui instanceof LiquidCommanderScreen || gui instanceof BuilderScreen)) {
                        clearTextFocus();
                        return true;
                    }
                    return false;
                }
            } catch (Throwable ignored) {}

            if (gui instanceof LiquidCommanderScreen screen && screen.terminalKey(keyCode)) return true;

            // 允许使用开关快捷键 [B] 干净地关闭独立的 TRM-UI LiquidCommanderScreen
            if (keyCode == RtsKeyHandler.getOpenRtsKeyCode() && keyCode != Keyboard.KEY_NONE) {
                if (gui instanceof LiquidCommanderScreen && !((LiquidCommanderScreen) gui).hasFocusedInput()) {
                    ((LiquidCommanderScreen) gui).requestAnimatedClose();
                    return true;
                }
            }

            if (gui instanceof LiquidCommanderScreen && ((LiquidCommanderScreen) gui).hasFocusedInput()) {
                return ((LiquidCommanderScreen) gui).handleFocusedInputKeyTyped(keyChar, keyCode);
            }
            if (gui instanceof BuilderScreen) {
                Builder3DHud hud = ((BuilderScreen) gui).getBuilder3dHud();
                if (hud != null && hud.hasFocusedInput()) {
                    return hud.keyTyped(keyChar, keyCode);
                }
            }

            int bind = RtsKeyHandler.getProduceKeyCode();
            if (bind == Keyboard.KEY_NONE || keyCode != bind) {
                return false;
            }

            ItemStack hovered = GuiContainerManager.getStackMouseOver(gui);
            if (hovered == null || hovered.getItem() == null) {
                return false;
            }

            ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(hovered);
            if (key == null) {
                return false;
            }

            // 新建样板选成品时始终先打开 NEI 配方，快捷键不能跳过这一步直接下单。
            if (gui instanceof LiquidCommanderScreen screen && screen.isPatternEditor()) {
                openRecipesFor(key, hovered);
                return true;
            }
            if (RtsRecipeButton.orderHoveredOutput(gui, key, hovered)) return true;
            int quickCount = RecipeButtonOrder.quickCount(key, hovered);
            if (quickCount > 0) {
                String message = RecipeButtonOrder.quickCraft(key, hovered, quickCount, null);
                if (gui instanceof BuilderScreen builder) builder.onQueueMutatedFromNei(message);
                else if (gui instanceof LiquidCommanderScreen commander) commander.onQueueMutatedFromNei(message);
                return true;
            }
            if (gui instanceof BuilderScreen && ((BuilderScreen) gui).getBuilder3dHud() != null) {
                ((BuilderScreen) gui).getBuilder3dHud().openQuantityPicker(key, hovered);
            } else if (gui instanceof LiquidCommanderScreen) {
                ((LiquidCommanderScreen) gui).openQuantityPicker(key, hovered, null);
            } else {
                StandaloneQuantityPickerOverlay.get().open(key, hovered, null);
            }
            return true;
        }

        @Override
        public boolean mouseClicked(GuiContainer gui, int mousex, int mousey, int button) {
            if (StandaloneQuantityPickerOverlay.isOpen()) {
                clearPanelMouseDownSlots();
                return true;
            }
            // 模态弹窗隔离：将点击直接路由至当前打开的 TRM-UI 模态窗，并阻断 NEI LayoutManager！
            if (gui instanceof LiquidCommanderScreen && ((LiquidCommanderScreen) gui).isModalOpen()) {
                clearPanelMouseDownSlots();
                ((LiquidCommanderScreen) gui).handleModalMouseClicked(mousex, mousey, button);
                return true;
            }
            if (gui instanceof BuilderScreen) {
                BuilderScreen bs = (BuilderScreen) gui;
                Builder3DHud hud = bs.getBuilder3dHud();
                if (hud != null && hud.isOverlayBlocking()) {
                    clearPanelMouseDownSlots();
                    hud.mouseClicked(mousex, mousey, button);
                    return true;
                }
                if (bs.isRadialWheelOpen()) {
                    return false; // 让 BuilderScreen 的径向轮盘独占消费鼠标点击
                }
            }
            boolean isRtsScreen = (gui instanceof BuilderScreen)
                    || (gui instanceof LiquidCommanderScreen);
            if (isRtsScreen && button == 2) {
                if (getHoveredSlot(ItemPanels.itemPanel, mousex, mousey) != null
                        || getHoveredSlot(ItemPanels.bookmarkPanel, mousex, mousey) != null) {
                    return true; // 在 RTS 界面中拦截鼠标中键触发的 NEI 作弊刷物品数据包
                }
                for (codechicken.nei.AbstractSubpanel<?> sub : getItemSubpanels()) {
                    if (sub != null && sub.getSlotMouseOver(mousex, mousey) != null) {
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public void onMouseUp(GuiContainer gui, int mousex, int mousey, int button) {
            if (gui instanceof LiquidCommanderScreen && ((LiquidCommanderScreen) gui).isModalOpen()) {
                clearPanelMouseDownSlots();
                return;
            }
            if (gui instanceof BuilderScreen) {
                BuilderScreen bs = (BuilderScreen) gui;
                if (bs.getBuilder3dHud() != null && bs.getBuilder3dHud().isOverlayBlocking()) {
                    clearPanelMouseDownSlots();
                    return;
                }
                if (bs.isRadialWheelOpen()) {
                    return;
                }
            }
            boolean isBuilder = gui instanceof BuilderScreen;
            boolean isLiquid = gui instanceof LiquidCommanderScreen;
            if (!isBuilder && !isLiquid) return;
            if (button != 0 && button != 1) return;

            PanelWidget<?> activePanel = null;
            codechicken.nei.AbstractSubpanel<?> activeSubpanel = null;
            ItemsGrid.ItemsGridSlot slot = null;
            if (isPanelReady(ItemPanels.itemPanel)) {
                ItemsGrid.ItemsGridSlot s = ItemPanels.itemPanel.getSlotMouseOver(mousex, mousey);
                if (s != null && s.slotIndex == ItemPanels.itemPanel.mouseDownSlot) {
                    activePanel = ItemPanels.itemPanel;
                    slot = s;
                }
            }
            if (slot == null && isPanelReady(ItemPanels.bookmarkPanel)) {
                ItemsGrid.ItemsGridSlot s = ItemPanels.bookmarkPanel.getSlotMouseOver(mousex, mousey);
                if (s != null && s.slotIndex == ItemPanels.bookmarkPanel.mouseDownSlot) {
                    activePanel = ItemPanels.bookmarkPanel;
                    slot = s;
                }
            }
            // Bug #5：兼容处理 GTNH NEI 底部子面板（historyPanel 2x4 历史记录与 craftablesPanel 可合成面板），
            // 使左键点击它们时在 RTS 中选中对应方块/物品，而不是打开 NEI 配方界面 GuiCraftingRecipe！
            if (slot == null) {
                for (codechicken.nei.AbstractSubpanel<?> sub : getItemSubpanels()) {
                    if (sub == null) continue;
                    int downIdx = getSubpanelMouseDown(sub);
                    if (downIdx < 0) continue;
                    ItemsGrid.ItemsGridSlot s = sub.getSlotMouseOver(mousex, mousey);
                    if (s != null && s.itemIndex == downIdx) {
                        activeSubpanel = sub;
                        slot = s;
                        break;
                    }
                }
            }
            if ((activePanel == null && activeSubpanel == null) || slot == null) return;

            ItemStack stack = slot.getItemStack();
            if (stack == null || stack.getItem() == null) return;

            // 清除 NEI 的 mouseDownSlot 与子面板 mouseDownItemIndex 状态，彻底防止松开鼠标时打开配方或作弊刷物品！
            if (activePanel != null) {
                activePanel.mouseDownSlot = -1;
            }
            if (activeSubpanel != null) {
                clearSubpanelMouseDown(activeSubpanel);
            }

            SidebarClickPolicy.Action action = SidebarClickPolicy.resolveClickAction(
                    button, isBuilder, isLiquid, GuiScreen.isShiftKeyDown(), stack.getItem() instanceof ItemBlock);
            if (action == SidebarClickPolicy.Action.OPEN_USAGE) {
                // 右键点击 NEI 侧边栏物品时打开用途查询（"usage"），而非重复触发左键配方查询（"item"）！
                ProductionQueue.get().clearPendingResolution();
                openUsagesFor(stack);
                return;
            }

            // 左键点击：打开 TRM-UI 数量选择器（或在 BuilderScreen 中选中作为虚影投影方块）
            if (action == SidebarClickPolicy.Action.SELECT_PROJECTION && isBuilder) {
                RtsNeiGuiHandler.selectForProjection(stack);
            } else if (action == SidebarClickPolicy.Action.OPEN_QUANTITY_PICKER) {
                ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(stack);
                if (key != null) {
                    if (isBuilder && ((BuilderScreen) gui).getBuilder3dHud() != null) {
                        ((BuilderScreen) gui).getBuilder3dHud().openQuantityPicker(key, stack);
                    } else if (isLiquid) {
                        LiquidCommanderScreen screen = (LiquidCommanderScreen) gui;
                        if (screen.isPatternEditor()) openRecipesFor(key, stack);
                        else screen.openQuantityPicker(key, stack, null);
                    }
                }
            }
        }

        private static ItemsGrid.ItemsGridSlot getHoveredSlot(ItemPanel panel, int mousex, int mousey) {
            return panel != null ? panel.getSlotMouseOver(mousex, mousey) : null;
        }

        private static ItemsGrid.ItemsGridSlot getHoveredSlot(BookmarkPanel panel, int mousex, int mousey) {
            return panel != null ? panel.getSlotMouseOver(mousex, mousey) : null;
        }

        private static boolean isPanelReady(PanelWidget<?> panel) {
            return panel != null && panel.draggedStack == null && panel.mouseDownSlot >= 0;
        }

        @Override
        public void onKeyTyped(GuiContainer gui, char keyChar, int keyID) {}

        @Override
        public boolean lastKeyTyped(GuiContainer gui, char keyChar, int keyID) {
            return false;
        }

        @Override
        public void onMouseClicked(GuiContainer gui, int mousex, int mousey, int button) {}

        @Override
        public boolean mouseScrolled(GuiContainer gui, int mousex, int mousey, int scrolled) {
            if (StandaloneQuantityPickerOverlay.isOpen()) {
                return true;
            }
            // 当 TRM-UI 模态窗打开或 3D AreaBoxSelection 正在调节高度时，拦截 NEI 物品网格滚轮翻页
            // （此处不再重复调用模态窗/HUD 滚轮逻辑，由 handleMouseInput() 统一消费一次滚轮事件，避免双重滚动）。
            if (gui instanceof LiquidCommanderScreen && ((LiquidCommanderScreen) gui).isModalOpen()) {
                return true;
            }
            if (gui instanceof BuilderScreen) {
                BuilderScreen bs = (BuilderScreen) gui;
                Builder3DHud hud = bs.getBuilder3dHud();
                if (hud != null && (hud.isOverlayBlocking()
                        || (bs.isWorldArea(mousex, mousey)
                            && hud.getActiveAreaSelection() != null
                            && hud.getActiveAreaSelection().isReady()))) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void onMouseScrolled(GuiContainer gui, int mousex, int mousey, int scrolled) {}

        @Override
        public void onMouseDragged(GuiContainer gui, int mousex, int mousey, int button, long heldTime) {}
    }
}
