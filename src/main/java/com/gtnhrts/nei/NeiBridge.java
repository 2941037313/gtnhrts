package com.gtnhrts.nei;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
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
 * Guarded GTNH 2.9.0 NEI integration:
 * <ul>
 *   <li>Registers {@link RtsNeiGuiHandler} so NEI's left Bookmark Panel and right Item Grid render cleanly
 *       beside unified {@link BuilderScreen} (and standalone {@link RtsCommanderGui}).</li>
 *   <li>Registers {@link RtsRecipeButtonHandler} so every NEI recipe page gets an [R] / [S] RTS button.</li>
 *   <li>Intercepts left-clicks on BOTH NEI's Item Grid and Bookmark Panel inside {@link BuilderScreen} to
 *       select blocks/machines for Ghost Projection or add items to the Auto-Crafting Production Queue
 *       (with ZERO NEI cheat-give packets!).</li>
 *   <li>Supports hover hotkey [K] inside any inventory/NEI GUI to add the hovered item straight to the RTS queue.</li>
 * </ul>
 */
public final class NeiBridge {
    private static boolean initialized;

    /** Pure-Java headless-testable NEI sidebar click routing policy (zero MC/NEI/LWJGL class references). */
    public static final class SidebarClickPolicy {
        public enum Action {
            NONE,
            OPEN_USAGE,
            OPEN_QUANTITY_PICKER,
            SELECT_PROJECTION
        }

        private SidebarClickPolicy() {}

        public static String rightClickRecipeMode() {
            return "usage";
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

    /** Pure-Java headless-testable keyboard routing policy for Esc &amp; Inventory key in skinned RTS screens. */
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

    public static void openRecipesFor(ItemStack stack) {
        openRecipesFor(null, stack);
    }

    public static void openRecipesFor(ItemKey key, ItemStack stack) {
        if ((key == null && stack == null) || !Loader.isModLoaded("NotEnoughItems")) return;
        try {
            NeiImpl.openRecipes(key, stack);
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("Failed to open NEI recipe view: {}", e.getMessage());
        }
    }

    /** Returns true when NEI's bottom search bar is currently focused (so RTS hotkeys & WASD yield to typing). */
    public static boolean isSearchFieldFocused() {
        if (!initialized || !Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return NeiImpl.isSearchFocused();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true when either NEI's search bar OR item quantity text field is focused. */
    public static boolean isAnyTextFieldFocused() {
        if (!initialized || !Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return NeiImpl.isAnyTextFieldFocused();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Unfocuses NEI's search and quantity inputs when the player focuses an RTS console input. */
    public static void clearNeiTextFocus() {
        if (!initialized || !Loader.isModLoaded("NotEnoughItems")) return;
        try {
            NeiImpl.clearTextFocus();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Prepares NEI layout for TRM-UI RTS screens ({@link LiquidCommanderScreen} and {@link BuilderScreen}):
     * <ul>
     *   <li>Installs {@code CommanderNeiDrawProxy} once so NEI never draws legacy stone buttons or black boxes on our screens.</li>
     *   <li>Deletes bottom-left {@code options}, {@code bookmarksButton}, and GTNH Planner's {@code OpenFlowchartButton}
     *       from both draw &amp; control widget sets so zero vanilla/planner buttons protrude.</li>
     *   <li>Strips skinned NEI controls (search bar, quantity bar, page/group buttons) from {@code drawWidgets} ONLY
     *       while keeping them 100% active in {@code controlWidgets}, and returns their live geometry &amp; states
     *       so {@link com.gtnhrts.ui.screen.TrNeiSkinRenderer} renders them natively in Hi-DPI TRM-UI!</li>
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

    /** Returns true when NEI is loaded and not hidden by the player (e.g. via NEI's hide toggle). */
    public static boolean isNeiVisible() {
        if (!Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return NeiImpl.isVisible();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** Returns true when GTNH 2.9.0 NEI sidebars + bottom search are active inside {@link LiquidCommanderScreen}. */
    public static boolean isCommanderNeiActive() {
        return RtsConfig.uiShowNeiSidebars && isNeiVisible();
    }

    /** Re-runs NEI layout immediately after toggling sidebars or resizing bounds. */
    public static void refreshLayout(GuiContainer gui) {
        if (gui == null || !Loader.isModLoaded("NotEnoughItems")) return;
        try {
            NeiImpl.refreshLayout(gui);
        } catch (Throwable ignored) {
        }
    }

    /** Live NEI Left Bookmark Panel bounds {@code [x, y, w, h]} in MC GUI coords, or {@code null}. */
    public static int[] getBookmarkPanelBounds() {
        if (!Loader.isModLoaded("NotEnoughItems")) return null;
        try {
            return NeiImpl.bookmarkPanelBounds();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Live NEI Right Item Panel bounds {@code [x, y, w, h]} in MC GUI coords, or {@code null}. */
    public static int[] getItemPanelBounds() {
        if (!Loader.isModLoaded("NotEnoughItems")) return null;
        try {
            return NeiImpl.itemPanelBounds();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Live NEI Bottom Search Field bounds {@code [x, y, w, h]} in MC GUI coords, or {@code null}. */
    public static int[] getSearchFieldBounds() {
        if (!Loader.isModLoaded("NotEnoughItems")) return null;
        try {
            return NeiImpl.searchFieldBounds();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Number of items currently stored in NEI's Left Bookmark Panel (0 if empty or unavailable). */
    public static int getBookmarkCount() {
        if (!Loader.isModLoaded("NotEnoughItems")) return 0;
        try {
            return NeiImpl.bookmarkCount();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** True if NEI currently has a hovered item stack under the cursor (e.g. showing tooltip / Shift+Z 3D preview). */
    public static boolean isItemHovered(GuiContainer gui) {
        if (gui == null || !Loader.isModLoaded("NotEnoughItems")) return false;
        try {
            return GuiContainerManager.getStackMouseOver(gui) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class NeiImpl implements IContainerInputHandler {
        private static final NeiImpl INSTANCE = new NeiImpl();

        private static Field fDrawWidgets;
        private static Field fControlWidgets;
        private static Field fToggleGroups;
        private static Field fTextFieldInternal;
        private static java.lang.reflect.Method mTextFieldSetDimensions;
        private static java.lang.reflect.Method mTextFieldInitInternal;
        private static boolean reflectionInitialized;
        private static boolean drawProxyInstalled;

        static void register() {
            GuiInfo.guiHandlers.addFirst(new RtsNeiGuiHandler());
            GuiContainerManager.inputHandlers.addFirst(INSTANCE);
            MinecraftForge.EVENT_BUS.register(new RtsRecipeButtonHandler());
            ensureDrawProxyInstalled();
        }

        private static void ensureReflection() {
            if (reflectionInitialized) return;
            reflectionInitialized = true;
            try {
                fDrawWidgets = LayoutManager.class.getDeclaredField("drawWidgets");
                fDrawWidgets.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                fControlWidgets = LayoutManager.class.getDeclaredField("controlWidgets");
                fControlWidgets.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                fToggleGroups = ItemPanel.class.getDeclaredField("toggleGroups");
                fToggleGroups.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                fTextFieldInternal = TextField.class.getDeclaredField("field");
                fTextFieldInternal.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                mTextFieldSetDimensions = TextField.class.getDeclaredMethod("setDimensionsAndColor");
                mTextFieldSetDimensions.setAccessible(true);
            } catch (Throwable ignored) {}
            try {
                mTextFieldInitInternal = TextField.class.getDeclaredMethod("initInternalTextField");
                mTextFieldInitInternal.setAccessible(true);
            } catch (Throwable ignored) {}
        }

        /**
         * Cold-start fix: because TRM-UI removes {@code LayoutManager.searchField} and {@code quantity} from NEI's
         * {@code drawWidgets}, NEI's {@code TextField.draw()} never runs before the first click, leaving its inner
         * vanilla {@link GuiTextField} at {@code (0,0,0,0)} so {@code GuiTextField.mouseClicked()} immediately drops
         * focus on left-click. Always sync the inner {@link GuiTextField} dimensions right after {@code LayoutManager.layout()}.
         */
        private static void syncSkinnedTextFieldBounds(TextField tf) {
            if (tf == null || tf.w <= 4 || tf.h <= 4) return;
            ensureReflection();
            try {
                if (fTextFieldInternal != null && fTextFieldInternal.get(tf) == null && mTextFieldInitInternal != null) {
                    mTextFieldInitInternal.invoke(tf);
                }
                if (mTextFieldSetDimensions != null) {
                    mTextFieldSetDimensions.invoke(tf);
                    return;
                }
            } catch (Throwable ignored) {}
            try {
                if (fTextFieldInternal != null) {
                    Object raw = fTextFieldInternal.get(tf);
                    if (raw instanceof GuiTextField) {
                        GuiTextField gtf = (GuiTextField) raw;
                        gtf.xPosition = tf.x + 2;
                        gtf.yPosition = tf.y + 2;
                        gtf.width = Math.max(4, tf.w - 4);
                        gtf.height = Math.max(4, tf.h - 4);
                    }
                }
            } catch (Throwable ignored) {}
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

        @SuppressWarnings("unchecked")
        private static Set<Widget> getWidgetSet(Field field) {
            ensureReflection();
            if (field == null) return null;
            try {
                return (Set<Widget>) field.get(null);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static Button getItemPanelToggleGroups() {
            ensureReflection();
            if (fToggleGroups == null || ItemPanels.itemPanel == null) return null;
            try {
                return (Button) fToggleGroups.get(ItemPanels.itemPanel);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static int getCursorPosition(TextField tf) {
            ensureReflection();
            String txt = tf != null ? tf.text() : "";
            int fallback = txt != null ? txt.length() : 0;
            if (fTextFieldInternal == null || tf == null) return fallback;
            try {
                Object raw = fTextFieldInternal.get(tf);
                if (raw instanceof GuiTextField) {
                    return Math.max(0, Math.min(fallback, ((GuiTextField) raw).getCursorPosition()));
                }
            } catch (Throwable ignored) {}
            return fallback;
        }

        private static boolean isSkinnedRtsScreen(GuiContainer gui) {
            return gui instanceof LiquidCommanderScreen || gui instanceof BuilderScreen;
        }

        /**
         * Deleted on RTS TRM-UI screens ({@link LiquidCommanderScreen} &amp; {@link BuilderScreen}):
         * bottom-left NEI Options &amp; Bookmarks stone buttons AND GTNH Planner's injected OpenFlowchartButton ('P').
         */
        private static boolean isDeletedCommanderWidget(Widget w) {
            if (w == null) return false;
            if (w == LayoutManager.options || w == LayoutManager.bookmarksButton) {
                return true;
            }
            String cls = w.getClass().getName();
            if (cls.startsWith("com.gtnhplanner.")) {
                return true;
            }
            return false;
        }

        /** Rendered natively in MuoniumPlayer Skija Liquid Glass instead of NEI's legacy stone/black boxes. */
        private static boolean isSkinnedCommanderWidget(Widget w) {
            if (w == null) return false;
            if (w == LayoutManager.searchField
                    || w == LayoutManager.quantity
                    || w == LayoutManager.less
                    || w == LayoutManager.more) {
                return true;
            }
            ItemPanel ip = ItemPanels.itemPanel;
            if (ip != null) {
                if (w == ip.pagePrev || w == ip.pageNext || w == ip.pageLabel || w == getItemPanelToggleGroups()) {
                    return true;
                }
            }
            BookmarkPanel bp = ItemPanels.bookmarkPanel;
            if (bp != null) {
                if (w == bp.pagePrev || w == bp.pageNext || w == bp.pageLabel
                        || w == bp.namespacePrev || w == bp.namespaceNext
                        || w == bp.namespaceLabel || w == bp.pullBookmarkedItems) {
                    return true;
                }
            }
            return false;
        }

        /**
         * IMPORTANT: NEI's {@code WidgetZOrder.compare(a, b)} returns {@code 1} (never {@code 0}) for equal Z,
         * so {@code TreeSet.remove(w)} / {@code TreeSet.contains(w)} CANNOT match elements!
         * Always iterate and match by reference identity ({@code ==}) using {@link Iterator#remove()}.
         */
        private static void stripCommanderWidgets() {
            Set<Widget> drawSet = getWidgetSet(fDrawWidgets);
            if (drawSet != null) {
                for (Iterator<Widget> it = drawSet.iterator(); it.hasNext(); ) {
                    Widget w = it.next();
                    if (isDeletedCommanderWidget(w) || isSkinnedCommanderWidget(w)) {
                        it.remove();
                    }
                }
            }
            Set<Widget> ctrlSet = getWidgetSet(fControlWidgets);
            if (ctrlSet != null) {
                for (Iterator<Widget> it = ctrlSet.iterator(); it.hasNext(); ) {
                    Widget w = it.next();
                    if (isDeletedCommanderWidget(w)) {
                        it.remove();
                    }
                }
            }
        }

        private static boolean containsByIdentity(Set<Widget> set, Widget target) {
            if (set == null || target == null) return false;
            for (Widget w : set) {
                if (w == target) return true;
            }
            return false;
        }

        static NeiCommanderOverlayData prepareCommanderRender(GuiContainer gui, int mcMouseX, int mcMouseY) {
            ensureDrawProxyInstalled();
            if (!isVisible() || !RtsConfig.uiShowNeiSidebars) {
                stripCommanderWidgets();
                return null;
            }
            LayoutManager.layout(gui);
            stripCommanderWidgets();
            syncSkinnedTextFieldBounds(LayoutManager.searchField);
            syncSkinnedTextFieldBounds(LayoutManager.quantity);

            Set<Widget> ctrlSet = getWidgetSet(fControlWidgets);
            List<NeiButtonSnapshot> buttons = new ArrayList<>();
            List<NeiLabelSnapshot> labels = new ArrayList<>();

            // Green box: bottom SearchField
            NeiFieldSnapshot searchSnap = null;
            if (LayoutManager.searchField != null
                    && LayoutManager.searchField.w > 4 && LayoutManager.searchField.h > 4
                    && containsByIdentity(ctrlSet, LayoutManager.searchField)) {
                SearchField sf = LayoutManager.searchField;
                String raw = sf.text() != null ? sf.text() : "";
                boolean noRes = !raw.isEmpty()
                        && ItemPanels.itemPanel != null
                        && ItemPanels.itemPanel.getItems() != null
                        && ItemPanels.itemPanel.getItems().isEmpty();
                String placeholder = "搜索 NEI 物品...";
                try {
                    String tr = NEIClientUtils.translate("inventory.search.placeholder");
                    if (tr != null && !tr.trim().isEmpty() && !"inventory.search.placeholder".equals(tr)) {
                        placeholder = tr;
                    }
                } catch (Throwable ignored) {}
                searchSnap = new NeiFieldSnapshot(
                        sf.x, sf.y, sf.w, sf.h,
                        raw, placeholder,
                        sf.focused(), sf.contains(mcMouseX, mcMouseY),
                        getCursorPosition(sf),
                        SearchField.searchInventories(),
                        noRes, false);
            }

            // Bottom-right yellow box: Quantity field + Less (-) + More (+)
            int rightFooterBottomMc = -1;
            NeiFieldSnapshot qtySnap = null;
            if (LayoutManager.quantity != null
                    && LayoutManager.quantity.w > 4 && LayoutManager.quantity.h > 4
                    && containsByIdentity(ctrlSet, LayoutManager.quantity)) {
                TextField qf = LayoutManager.quantity;
                String raw = qf.text() != null ? qf.text() : "";
                boolean focused = qf.focused();
                String shown = (!focused && (raw.isEmpty() || "0".equals(raw))) ? "" : raw;
                String qtyDefault = "一组";
                try {
                    String tr = NEIClientUtils.translate("itempanel.quantity.default");
                    if (tr != null && !tr.trim().isEmpty() && !"itempanel.quantity.default".equals(tr)) {
                        qtyDefault = tr;
                    }
                } catch (Throwable ignored) {}
                qtySnap = new NeiFieldSnapshot(
                        qf.x, qf.y, qf.w, qf.h,
                        shown, qtyDefault,
                        focused, qf.contains(mcMouseX, mcMouseY),
                        getCursorPosition(qf),
                        false, false, true);
                rightFooterBottomMc = Math.max(rightFooterBottomMc, qf.y + qf.h);
            }
            if (addButtonIfPresent(buttons, ctrlSet, LayoutManager.less, NeiButtonKind.MINUS, mcMouseX, mcMouseY)) {
                rightFooterBottomMc = Math.max(rightFooterBottomMc, LayoutManager.less.y + LayoutManager.less.h);
            }
            if (addButtonIfPresent(buttons, ctrlSet, LayoutManager.more, NeiButtonKind.PLUS, mcMouseX, mcMouseY)) {
                rightFooterBottomMc = Math.max(rightFooterBottomMc, LayoutManager.more.y + LayoutManager.more.h);
            }

            // Top-right yellow box: ItemPanel < 1/6 G >
            ItemPanel ip = ItemPanels.itemPanel;
            if (ip != null) {
                Button tg = getItemPanelToggleGroups();
                boolean hasPrev = addButtonIfPresent(buttons, ctrlSet, ip.pagePrev, NeiButtonKind.PREV, mcMouseX, mcMouseY);
                boolean hasNext = addButtonIfPresent(buttons, ctrlSet, ip.pageNext, NeiButtonKind.NEXT, mcMouseX, mcMouseY);
                boolean hasGroups = addButtonIfPresent(buttons, ctrlSet, tg, NeiButtonKind.GROUPS, mcMouseX, mcMouseY);
                Button rightAnchor = hasGroups ? tg : (hasNext ? ip.pageNext : null);
                addLabelCenteredBetween(labels, ctrlSet, ip.pageLabel, hasPrev ? ip.pagePrev : null, rightAnchor);
            }

            // Left bookmark panel controls (only present when bookmarks exist)
            BookmarkPanel bp = ItemPanels.bookmarkPanel;
            if (bp != null) {
                boolean hasBpPrev = addButtonIfPresent(buttons, ctrlSet, bp.pagePrev, NeiButtonKind.PREV, mcMouseX, mcMouseY);
                boolean hasBpNext = addButtonIfPresent(buttons, ctrlSet, bp.pageNext, NeiButtonKind.NEXT, mcMouseX, mcMouseY);
                addLabelCenteredBetween(labels, ctrlSet, bp.pageLabel, hasBpPrev ? bp.pagePrev : null, hasBpNext ? bp.pageNext : null);
                boolean hasNsPrev = addButtonIfPresent(buttons, ctrlSet, bp.namespacePrev, NeiButtonKind.PREV, mcMouseX, mcMouseY);
                boolean hasNsNext = addButtonIfPresent(buttons, ctrlSet, bp.namespaceNext, NeiButtonKind.NEXT, mcMouseX, mcMouseY);
                addLabelCenteredBetween(labels, ctrlSet, bp.namespaceLabel, hasNsPrev ? bp.namespacePrev : null, hasNsNext ? bp.namespaceNext : null);
                addButtonIfPresent(buttons, ctrlSet, bp.pullBookmarkedItems, NeiButtonKind.PULL, mcMouseX, mcMouseY);
            }

            return new NeiCommanderOverlayData(searchSnap, qtySnap, buttons, labels, rightFooterBottomMc);
        }

        private static boolean addButtonIfPresent(List<NeiButtonSnapshot> out, Set<Widget> ctrlSet, Button btn,
                                                  NeiButtonKind kind, int mcMouseX, int mcMouseY) {
            if (btn == null || btn.w <= 2 || btn.h <= 2 || !containsByIdentity(ctrlSet, btn)) return false;
            boolean disabled = (btn.state & 3) == 2;
            boolean active = (btn.state & 3) == 1;
            boolean hovered = !disabled && (btn.state & 4) == 0 && btn.contains(mcMouseX, mcMouseY);
            String lbl = "";
            try {
                String rl = btn.getRenderLabel();
                if (rl != null) lbl = rl;
            } catch (Throwable ignored) {
                if (btn.label != null) lbl = btn.label;
            }
            out.add(new NeiButtonSnapshot(btn.x, btn.y, btn.w, btn.h, lbl, kind, hovered, active, disabled));
            return true;
        }

        private static void addLabelCenteredBetween(List<NeiLabelSnapshot> out, Set<Widget> ctrlSet, Label lbl,
                                                    Button leftBtn, Button rightBtn) {
            if (lbl == null || lbl.text == null || lbl.text.isEmpty() || !containsByIdentity(ctrlSet, lbl)) return;
            int cx = lbl.x;
            int cy = lbl.y + 4;
            if (leftBtn != null && rightBtn != null) {
                int gapLeft = leftBtn.x + leftBtn.w;
                int gapRight = rightBtn.x;
                if (gapRight > gapLeft + 8) {
                    cx = (gapLeft + gapRight) / 2;
                }
                cy = leftBtn.y + leftBtn.h / 2;
            } else if (leftBtn != null) {
                cy = leftBtn.y + leftBtn.h / 2;
            } else if (rightBtn != null) {
                cy = rightBtn.y + rightBtn.h / 2;
            }
            out.add(new NeiLabelSnapshot(cx, cy, lbl.text));
        }

        private static final class CommanderNeiDrawProxy implements IContainerDrawHandler {
            private final IContainerDrawHandler delegate;

            CommanderNeiDrawProxy(IContainerDrawHandler delegate) {
                this.delegate = delegate;
            }

            @Override
            public void onPreDraw(GuiContainer gui) {
                delegate.onPreDraw(gui);
                if (isSkinnedRtsScreen(gui)) {
                    stripCommanderWidgets();
                }
            }

            @Override
            public void renderObjects(GuiContainer gui, int mousex, int mousey) {
                if (!isSkinnedRtsScreen(gui)) {
                    delegate.renderObjects(gui, mousex, mousey);
                    return;
                }
                if (NEIClientConfig.isHidden()) {
                    return;
                }
                boolean hideForTransition = (gui instanceof LiquidCommanderScreen)
                        && ((LiquidCommanderScreen) gui).shouldHideNeiForTransition();
                LayoutManager.layout(gui);
                stripCommanderWidgets();
                if (NEIClientConfig.isEnabled() && !hideForTransition) {
                    try {
                        LayoutManager.getLayoutStyle().drawBackground(GuiContainerManager.getManager(gui));
                    } catch (Throwable ignored) {}
                    Set<Widget> drawSet = getWidgetSet(fDrawWidgets);
                    if (drawSet != null) {
                        for (Widget w : drawSet) {
                            w.draw(mousex, mousey);
                        }
                    }
                }
                GL11.glEnable(GL11.GL_LIGHTING);
                GL11.glEnable(GL11.GL_DEPTH_TEST);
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
            getSubpanelMouseDown(sub); // ensure field resolved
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
            if (com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.isOpen()) {
                // Bug #3: GTNH NEI overwrites GuiContainer.handleKeyboardInput() without calling super,
                // so forward keystrokes directly to StandaloneQuantityPickerOverlay here!
                com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.get().handleKeyTyped(keyChar, keyCode);
                return true;
            }
            // Guard bot-driven server containers against Esc / E closing the GUI mid-click inside NEI's loop
            Minecraft mc = Minecraft.getMinecraft();
            if (com.gtnhrts.execution.TaskManager.get().isAutoControlActive()
                    && gui != null && !com.gtnhrts.client.AutoInputGuard.isUserInteractiveGui(mc, gui)) {
                return com.gtnhrts.client.AutoInputGuard.handleBotContainerKey(mc, keyCode, GuiScreen.isShiftKeyDown());
            }
            // Modal overlay isolation: consume ALL keys before NEI LayoutManager can steal R/U/A/O/Backspace!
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

            // Do not hijack typing keys while in NEI's search bar or quantity field, EXCEPT Esc unfocuses NEI cleanly!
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

            // Allow closing standalone TRM-UI LiquidCommanderScreen cleanly with its toggle key [B]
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

            boolean isFluid = key.isFluid() || key.isSmelteryFluid();
            int quickCount = RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(
                    GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(), hovered.getMaxStackSize(), isFluid);
            if (quickCount > 0) {
                com.gtnhrts.execution.TaskManager.get().enqueueOrStart(key, hovered, quickCount, null);
                String qtyLbl = isFluid ? (" " + quickCount + " mB") : (" x" + quickCount);
                MuoniumIslandBridge.publishNotice(
                        com.gtnhrts.execution.TaskManager.get().isAutoControlActive()
                                ? com.gtnhrts.client.RtsI18n.zhEn("已追加排队", "Queued")
                                : com.gtnhrts.client.RtsI18n.zhEn("立即合成", "Craft Now"),
                        hovered.getDisplayName() + qtyLbl, "ok");
                if (gui instanceof BuilderScreen) {
                    ((BuilderScreen) gui).onQueueMutatedFromNei();
                } else if (gui instanceof LiquidCommanderScreen) {
                    ((LiquidCommanderScreen) gui).onQueueMutatedFromNei();
                }
                return true;
            }
            if (gui instanceof BuilderScreen && ((BuilderScreen) gui).getBuilder3dHud() != null) {
                ((BuilderScreen) gui).getBuilder3dHud().openQuantityPicker(key, hovered);
            } else if (gui instanceof LiquidCommanderScreen) {
                ((LiquidCommanderScreen) gui).openQuantityPicker(key, hovered, null);
            } else {
                com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.get().open(key, hovered, null);
            }
            return true;
        }

        @Override
        public boolean mouseClicked(GuiContainer gui, int mousex, int mousey, int button) {
            if (com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.isOpen()) {
                clearPanelMouseDownSlots();
                return true;
            }
            // Modal overlay isolation: route click directly to the open TRM-UI modal and block NEI LayoutManager!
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
                    return false; // Let BuilderScreen's radial wheel consume clicks exclusively
                }
            }
            // Swallow clicks on deleted bottom-left NEI Options/Bookmarks/Planner buttons even if NEI is disabled
            if (isSkinnedRtsScreen(gui) && !NEIClientConfig.isEnabled()) {
                if ((LayoutManager.options != null && LayoutManager.options.contains(mousex, mousey))
                        || (LayoutManager.bookmarksButton != null && LayoutManager.bookmarksButton.contains(mousex, mousey))) {
                    return true;
                }
                Set<Widget> ctrlSet = getWidgetSet(fControlWidgets);
                if (ctrlSet != null) {
                    for (Widget w : ctrlSet) {
                        if (isDeletedCommanderWidget(w) && w.contains(mousex, mousey)) {
                            return true;
                        }
                    }
                }
            }
            boolean isRtsScreen = (gui instanceof BuilderScreen)
                    || (gui instanceof LiquidCommanderScreen);
            if (isRtsScreen && button == 2) {
                if (getHoveredSlot(ItemPanels.itemPanel, mousex, mousey) != null
                        || getHoveredSlot(ItemPanels.bookmarkPanel, mousex, mousey) != null) {
                    return true; // Block middle-click NEI cheat give packets while in RTS screens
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
            // Bug #5: Handle GTNH NEI bottom subpanels (historyPanel 2x4 & craftablesPanel)
            // so left-clicking them selects the block/item in RTS instead of opening NEI GuiCraftingRecipe!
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

            // Consume NEI mouseDownSlot / subpanel mouseDownItemIndex so NEI NEVER opens recipes or cheat-gives!
            if (activePanel != null) {
                activePanel.mouseDownSlot = -1;
            }
            if (activeSubpanel != null) {
                clearSubpanelMouseDown(activeSubpanel);
            }

            SidebarClickPolicy.Action action = SidebarClickPolicy.resolveClickAction(
                    button, isBuilder, isLiquid, GuiScreen.isShiftKeyDown(), stack.getItem() instanceof ItemBlock);
            if (action == SidebarClickPolicy.Action.OPEN_USAGE) {
                // Right-click on NEI sidebar item opens Usage ("usage"), NOT duplicate Left-Click ("item")!
                ProductionQueue.get().clearPendingResolution();
                GuiUsageRecipe.openRecipeGui(SidebarClickPolicy.rightClickRecipeMode(), stack.copy());
                return;
            }

            // Left-click: open TRM-UI Quantity Picker (or select projection in BuilderScreen)
            if (action == SidebarClickPolicy.Action.SELECT_PROJECTION && isBuilder) {
                RtsNeiGuiHandler.selectForProjection(stack);
            } else if (action == SidebarClickPolicy.Action.OPEN_QUANTITY_PICKER) {
                ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(stack);
                if (key != null) {
                    if (isBuilder && ((BuilderScreen) gui).getBuilder3dHud() != null) {
                        ((BuilderScreen) gui).getBuilder3dHud().openQuantityPicker(key, stack);
                    } else if (isLiquid) {
                        ((LiquidCommanderScreen) gui).openQuantityPicker(key, stack, null);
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
            if (com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay.isOpen()) {
                return true;
            }
            // Block NEI item-grid page scrolling when a TRM-UI modal is open OR 3D AreaBoxSelection is adjusting height
            // (do not invoke modal/HUD scroll here; handleMouseInput() consumes the wheel event once without double-scroll).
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
