package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;

import java.util.Map;
import java.util.function.Consumer;

/**
 * 供 {@link LiquidCommanderScreen} 与 {@link Builder3DHud} 共享的清爽 TRM-UI 模态面板：
 * <ul>
 *   <li>{@link Sheet#SETTINGS}：界面、任务提示和自动化选项；</li>
 *   <li>{@link Sheet#QUANTITY_PICKER}：NEI 左键选物及配方按钮触发的生产数量选择模态窗。</li>
 * </ul>
 */
public final class LiquidOverlays {
    private final Consumer<ProductionQueue.QueueEntry> openTree;

    public LiquidOverlays() {
        this(LiquidOverlays::showTree);
    }

    public LiquidOverlays(Consumer<ProductionQueue.QueueEntry> openTree) {
        this.openTree = java.util.Objects.requireNonNull(openTree);
    }

    private static LiquidCommanderScreen openCommander(LiquidCommanderScreen.Route route) {
        var camera = com.gtnhrts.building.topdown.client.controller.ClientRtsController.get();
        if (camera.isEnabled()) camera.setLocalCameraEnabled(false, false);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.currentScreen instanceof LiquidCommanderScreen screen) return screen;
        var screen = new LiquidCommanderScreen(route);
        mc.displayGuiScreen(screen);
        return screen;
    }

    private static void showTree(ProductionQueue.QueueEntry draft) {
        openCommander(LiquidCommanderScreen.Route.QUEUE).openPatternTree(draft);
    }

    public enum Sheet {
        NONE,
        SETTINGS,
        CONFIRM,
        QUEUE,
        QUANTITY_PICKER
    }

    /** 纯 Java 无头安全的数值数量解析与边界钳制辅助类（零 {@code net.minecraft.*} / LWJGL 引用）。 */
    public static final class QuantityMath {
        public static final int MIN_QTY = 1;
        public static final int MAX_QTY = 9999;
        public static final int DEFAULT_FLUID_QTY = 1000;
        public static final int MAX_FLUID_QTY = 1_000_000;
        public static final int[] QUICK_PRESETS = { 1, 8, 16, 32, 64, 128, 256 };
        public static final int[] FLUID_QUICK_PRESETS = { 1000, 2000, 4000, 8000, 16000, 32000, 64000 };

        private QuantityMath() {}

        public static boolean isFluidUnit(ItemKey key) {
            return key != null && (key.isFluid() || key.isSmelteryFluid());
        }

        public static int defaultQuantity(boolean fluid) {
            return fluid ? DEFAULT_FLUID_QTY : MIN_QTY;
        }

        public static int maxQuantity(boolean fluid) {
            return fluid ? MAX_FLUID_QTY : MAX_QTY;
        }

        public static String formatPresetChip(int preset, boolean fluid) {
            if (!fluid) return String.valueOf(preset);
            if (preset >= 1000 && preset % 1000 == 0) {
                return (preset / 1000) + "B";
            }
            return preset + "L";
        }

        public static int clamp(int value) {
            return Math.max(MIN_QTY, Math.min(MAX_QTY, value));
        }

        public static int clamp(int value, boolean fluid) {
            return Math.max(MIN_QTY, Math.min(maxQuantity(fluid), value));
        }

        /** 仅提取 ASCII 数字（最多 4 位）；在用户清空重输期间保留空字符串状态。 */
        public static String sanitizeInput(String raw) {
            return sanitizeInput(raw, false);
        }

        /** 仅提取 ASCII 数字（普通物品最多 4 位，流体 mB 数量最多 7 位）。 */
        public static String sanitizeInput(String raw, boolean fluid) {
            if (raw == null || raw.isEmpty()) return "";
            int maxDigits = fluid ? 7 : 4;
            StringBuilder sb = new StringBuilder(maxDigits);
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c >= '0' && c <= '9') {
                    sb.append(c);
                    if (sb.length() >= maxDigits) break;
                }
            }
            // 去除多余的前导零（例如 "0064" -> "64"，"000" -> "0"）
            int start = 0;
            while (start < sb.length() - 1 && sb.charAt(start) == '0') {
                start++;
            }
            return sb.substring(start);
        }

        /** 将用户输入解析并钳制为 {@code [1, 9999]} 范围内的有效数量（默认回退为 {@code 1}）。 */
        public static int parseQuantity(String raw) {
            return parseQuantity(raw, false);
        }

        /** 将用户输入解析为合法钳制数量（普通物品默认 {@code 1}，流体默认 {@code 1000} mB）。 */
        public static int parseQuantity(String raw, boolean fluid) {
            QuantityExpression.Result result = QuantityExpression.evaluate(raw, maxQuantity(fluid));
            if (result.valid()) return result.amount();
            // 兼容旧调用方的数字后缀和默认值。下单界面直接校验算式，不使用此回退。
            if (raw == null || !raw.matches("[0-9]+[a-zA-Z]*")) return defaultQuantity(fluid);
            int value = 0;
            for (int i = 0; i < raw.length() && Character.isDigit(raw.charAt(i)); i++) {
                value = value * 10 + raw.charAt(i) - '0';
                if (value >= maxQuantity(fluid)) return maxQuantity(fluid);
            }
            return clamp(value, fluid);
        }

        /** 将当前数量按 {@code delta} 增减并钳制在 {@code [1, 9999]} 范围内。 */
        public static int stepQuantity(String raw, int delta) {
            return stepQuantity(raw, delta, false);
        }

        public static int stepQuantity(String raw, int delta, boolean fluid) {
            return stepQuantity(parseQuantity(raw, fluid), delta, fluid);
        }

        private static int stepQuantity(int amount, int delta, boolean fluid) {
            int max = maxQuantity(fluid);
            long next = (long) amount + delta;
            if (next < MIN_QTY) return MIN_QTY;
            if (next > max) return max;
            return (int) next;
        }

        /**
         * 回车只打开独立合成树，Shift + 回车确认开工，Ctrl + 回车只追加到队尾。
         */
        public enum ConfirmAction {
            OPEN_RECIPE_TREE,
            START_IMMEDIATELY,
            QUEUE_ONLY
        }

        public static ConfirmAction resolveEnterAction(boolean shiftDown, boolean ctrlDown) {
            if (ctrlDown) return ConfirmAction.QUEUE_ONLY;
            if (shiftDown) return ConfirmAction.START_IMMEDIATELY;
            return ConfirmAction.OPEN_RECIPE_TREE;
        }

        /** 普通回车/小键盘回车默认先进合成树；Shift+回车立即启动或追加排队。 */
        public static boolean shouldStartImmediatelyOnEnter(boolean shiftDown) {
            return resolveEnterAction(shiftDown, false) == ConfirmAction.START_IMMEDIATELY;
        }

        /** 数量选择器中每格鼠标滚轮的步进量：默认 ±1，按住 Shift 为 ±10，按住 Ctrl 为 ±64。 */
        public static int wheelStepDelta(int wheelDelta, boolean shiftDown, boolean ctrlDown) {
            return wheelStepDelta(wheelDelta, shiftDown, ctrlDown, false);
        }

        public static int wheelStepDelta(int wheelDelta, boolean shiftDown, boolean ctrlDown, boolean fluid) {
            if (wheelDelta == 0) return 0;
            int dir = wheelDelta > 0 ? 1 : -1;
            int notches = LiquidWidgets.computeWheelNotches(wheelDelta);
            int unit = fluid
                    ? (ctrlDown ? 64000 : (shiftDown ? 10000 : 1000))
                    : (ctrlDown ? 64 : (shiftDown ? 10 : 1));
            return dir * notches * unit;
        }

        public static int stepQuantityByWheel(String raw, int wheelDelta, boolean shiftDown, boolean ctrlDown) {
            return stepQuantityByWheel(raw, wheelDelta, shiftDown, ctrlDown, false);
        }

        public static int stepQuantityByWheel(String raw, int wheelDelta, boolean shiftDown, boolean ctrlDown, boolean fluid) {
            int amount = parseQuantity(raw, fluid);
            return stepQuantity(amount, adjustment(amount, wheelDelta, shiftDown, ctrlDown, fluid), fluid);
        }

        /** 从默认的一件或一桶起调，第一步直接到 10 或 64。多格滚轮只扣一次初始值。 */
        static int adjustment(int amount, int direction, boolean shift, boolean ctrl, boolean fluid) {
            int delta = wheelStepDelta(direction, shift, ctrl, fluid);
            if (!shift && !ctrl) return delta;
            int initial = defaultQuantity(fluid);
            if (delta > 0 && amount == initial) return delta - initial;
            if (delta < 0 && amount % initial == 0 && amount + delta <= 0) return initial - amount;
            return delta;
        }
    }

    private Sheet activeSheet = Sheet.NONE;
    private final CommanderSettings settings = new CommanderSettings();
    private long lastOpenInitNanos = 0L;
    private int lastSheetX, lastSheetY, lastSheetW, lastSheetH;

    // 数量选择器模态状态（字段类型零 net.minecraft.* 引用，以便无头单元测试直接实例化）
    private CommanderBounds dock;
    void dock(CommanderBounds bounds) { dock = bounds; }
    private ItemKey qtyKey;
    private Object qtyStackRaw;
    private ItemKey qtyDisplayKey;
    private String qtyDisplayName = "";
    private String qtyRecipePin = "";
    private String qtyLastRecipe;
    private String editQueueEntryId;
    private int qtyAvailableStock = 0;
    private LiquidWidgets.TextInput qtyInput;
    private String evaluatedText;
    private QuantityExpression.Result evaluatedQuantity;
    private Runnable qtyOnMutated;
    private java.util.concurrent.CompletableFuture<ProductionPlan> quantityPreview;
    private int previewCount = -1, previewRevision, previewScan;
    private final PreviewStock stockCheck = new PreviewStock();
    private ProductionPlan displayedQuantity;
    private long nextStockCheck;
    private long previewAfter;
    private String previewPin;
    private final CommanderWindow modalWindow = new CommanderWindow();
    private final OrderSheet orderSheet = new OrderSheet();
    private long lineRevision;
    private long pinRevision;
    private boolean releaseWindow;

    interface Decision {
        CommanderBounds bounds(int w, int h);
        void build(CommanderWidgets k, Runnable cancel, Runnable proceed);
        Runnable accept();
    }

    private Decision confirmation;

    void confirm(LiquidWidgets ui, Decision decision) {
        ui.closePopup();
        ui.setFocusedInputId(null);
        open(Sheet.CONFIRM);
        confirmation = decision;
    }

    private void cancelPreview() {
        confirmation = null;
        settings.finish();
        if (quantityPreview != null) quantityPreview.cancel(false);
        quantityPreview = null;
        displayedQuantity = null;
        stockCheck.clear();
        previewCount = -1;
        modalWindow.invalidate();
        releaseWindow = true;
    }

    /** 数量稳定后只提交一次只读试算，旧请求不能更新新数字或改动队列。 */
    private ProductionPlan planForAmount(int amount) {
        if (!isQuantityPickerOpen()) return null;
        int revision = StorageAccessConfig.get().getRevision();
        int scan = StationRegistry.get().getStorageRevision();
        long now = System.nanoTime();
        long lines = com.gtnhrts.production.lines.ProductionLineStore.get().getRevision();
        long pins = ProductionQueue.get().manualPinsRevision();
        if (amount != previewCount || revision != previewRevision || lineRevision != lines || pinRevision != pins
                || !java.util.Objects.equals(previewPin, qtyRecipePin)) {
            if (quantityPreview != null) quantityPreview.cancel(false);
            quantityPreview = null;
            if (revision != previewRevision || lineRevision != lines || pinRevision != pins
                    || !java.util.Objects.equals(previewPin, qtyRecipePin)) displayedQuantity = null;
            previewPin = qtyRecipePin;
            previewCount = amount;
            lineRevision = lines;
            pinRevision = pins;
            previewRevision = revision;
            previewScan = scan;
            previewAfter = now + 180_000_000L;
        }
        if (amount <= 0 || now < previewAfter) return null;
        // A terminal may deliver its inventory after opening the order sheet. Never interrupt a
        // running preview on each slot packet or restart the user's input debounce.
        if (scan != previewScan && quantityPreview != null && quantityPreview.isDone() && now >= nextStockCheck) {
            previewScan = scan;
            nextStockCheck = now + 400_000_000L;
            var stock = RtsUiApi.crafting().getAvailableStockMap();
            if (stockCheck.changed(displayedQuantity, stock)) quantityPreview = null;
            qtyAvailableStock = queryStockOnce(qtyDisplayKey);
        }
        if (quantityPreview == null && (!ClientWarmupManager.get().isStationScanPending()
                || com.gtnhrts.compat.ServerUtilitiesClaims.previewArea() != null)) {
            var editing = editQueueEntryId == null ? null : ProductionQueue.get().findByEntryId(editQueueEntryId);
            if (editQueueEntryId != null && editing == null) return null;
            stockCheck.capture(RtsUiApi.crafting().getAvailableStockMap());
            previewScan = StationRegistry.get().getStorageRevision();
            nextStockCheck = now + 400_000_000L;
            qtyAvailableStock = queryStockOnce(qtyDisplayKey);
            quantityPreview = editing == null
                    ? RtsUiApi.crafting().previewTerminalOrder(qtyKey, amount, qtyRecipePin)
                    : RtsUiApi.crafting().previewTerminalOrder(editing, amount);
        }
        if (quantityPreview != null && quantityPreview.isDone()) {
            displayedQuantity = quantityPreview.isCompletedExceptionally() ? null : quantityPreview.getNow(null);
        }
        return displayedQuantity != null && displayedQuantity.targetCount == amount ? displayedQuantity : null;
    }

    static String previewSummary(ProductionPlan plan) {
        if (plan == null) return RtsI18n.zhEn("正在核对材料和机器…", "Checking materials and machines…");
        if (!plan.success) {
            if (!plan.routeStationShortfalls.isEmpty()) return plan.routeStationShortfalls;
            if (!plan.routeMaterialShortfalls.isEmpty()) return RtsI18n.zhEn("缺少 ", "Missing ") + plan.routeMaterialShortfalls;
            return plan.availabilitySummary();
        }
        return RtsI18n.zhEn("材料齐全 · ", "Ready · ") + OrderTiming.summary(plan, plan.timeline(), false);
    }

    public boolean isOpen() {
        return activeSheet != Sheet.NONE;
    }

    public boolean isQuantityPickerOpen() {
        return activeSheet == Sheet.QUANTITY_PICKER;
    }

    /** 返回当前打开模态窗在 CSS 虚拟坐标系下的边界 {@code [x, y, w, h]}，关闭时返回 {@code null}。 */
    public int[] getActiveSheetBoundsCss() {
        if (activeSheet == Sheet.NONE || lastSheetW <= 0 || lastSheetH <= 0) return null;
        return new int[] { lastSheetX, lastSheetY, lastSheetW, lastSheetH };
    }

    int[] avoidRect(GuiScreen screen) {
        int[] css = getActiveSheetBoundsCss();
        if (css == null || screen == null || screen.width <= 0 || screen.height <= 0) return null;
        return new CommanderBounds(css[0], css[1], css[2], css[3]).toMcGui(screen.width, screen.height);
    }

    void tick() {
        if (isOpen()) modalWindow.tick();
    }

    void openToolPicker(ToolMaterialPicker picker) {
        open(Sheet.SETTINGS);
        settings.openPicker(picker);
    }

    void returnToFlightZones(String message) {
        openSettings(com.gtnhrts.ui.core.settings.SettingsSectionId.MOVEMENT);
        settings.openNoFlyZones();
        settings.message(message);
    }

    void settingsMessage(String message) { settings.message(message); }

    boolean settingsOpen() { return activeSheet == Sheet.SETTINGS; }

    void openSettings(com.gtnhrts.ui.core.settings.SettingsSectionId section) {
        open(Sheet.SETTINGS);
        settings.open(section);
    }

    public void open(Sheet sheet) {
        long t0 = System.nanoTime();
        Sheet next = sheet != null ? sheet : Sheet.NONE;
        this.activeSheet = next;
        lastSheetW = lastSheetH = 0;
        modalWindow.invalidate();
        if (next == Sheet.SETTINGS) {
            settings.open(com.gtnhrts.ui.core.settings.SettingsSectionId.DISPLAY);
            this.lastOpenInitNanos = System.nanoTime() - t0;
        }
    }

    /** 为选中的 NEI 物品或配方打开 TRM-UI 液态玻璃数量选择模态窗。 */
    public void openQuantityPicker(LiquidWidgets ui, ItemKey key, ItemStack stack,
                                   String recipePin, Runnable onQueueMutated) {
        if (key == null && stack != null) {
            try { key = ItemKeyAdapter.fromRecipeOrNeiStack(stack); } catch (Throwable ignored) {}
        }
        if (key == null) return;

        ItemKey output = PinnedRecipeSpec.pinnedOutputOverride(recipePin);
        qtyDisplayKey = output != null ? output : key;
        ItemStack preview = output == null && stack != null ? stack.copy() : null;
        if (preview == null) {
            try { preview = ItemKeyAdapter.toStack(qtyDisplayKey, 1); } catch (Throwable ignored) {}
        }
        if (preview != null) {
            preview.stackSize = 1;
        }

        cancelPreview();
        this.qtyKey = key;
        this.qtyStackRaw = preview;
        String disp = "";
        if (preview != null) {
            try { disp = preview.getDisplayName(); } catch (Throwable ignored) {}
        }
        if (disp == null || disp.trim().isEmpty()) {
            disp = RecipeLabels.name(qtyDisplayKey);
        }
        this.qtyDisplayName = disp;
        this.qtyRecipePin = recipePin != null ? recipePin.trim() : "";
        this.editQueueEntryId = null;
        this.qtyOnMutated = onQueueMutated;
        this.qtyAvailableStock = queryStockOnce(qtyDisplayKey);
        if (Minecraft.getMinecraft() != null && Minecraft.getMinecraft().theWorld != null
                && !TaskManager.get().terminalBusy()) RtsUiApi.crafting().refreshChoiceStations();
        this.qtyLastRecipe = qtyRecipePin.isEmpty()
                ? ProductionQueue.get().getSuccessfulRoute(key).get(key.canonicalKey()) : null;

        initQuantityInput(ui, key);
        try { NeiBridge.clearNeiTextFocus(); } catch (Throwable ignored) {}
        open(Sheet.QUANTITY_PICKER);
    }

    public void openQueueQuantityEditor(LiquidWidgets ui, ProductionQueue.QueueEntry entry, Runnable onQueueMutated) {
        if (entry == null || entry.target == null) return;
        String pin = ProductionQueue.get().recipeForRepeat(entry);
        openQuantityPicker(ui, entry.target, entry.getIconStack(), pin, onQueueMutated);
        this.editQueueEntryId = entry.entryId;
        prefillQuantity(Math.max(1, entry.getCount()));
    }

    /** Preselect a quantity without confirming the order. */
    void prefillQuantity(int amount) {
        if (qtyInput == null || amount <= 0) return;
        String text = Integer.toString(amount);
        qtyInput.commitEdit(new LiquidWidgets.TextEditPolicy.EditState(text, text.length(), true));
    }

    private static int queryStockOnce(ItemKey key) {
        if (key == null) return 0;
        try {
            Map<ItemKey, Integer> stockMap = RtsUiApi.crafting().getAvailableStockMap();
            if (stockMap == null || stockMap.isEmpty()) return 0;
            Integer exact = stockMap.get(key);
            if (exact != null && exact > 0) return exact;
            String canon = key.canonicalKey();
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : stockMap.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0
                        && canon.equals(e.getKey().canonicalKey())) {
                    sum += e.getValue();
                }
            }
            return sum;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public void close() {
        cancelPreview();
        this.activeSheet = Sheet.NONE;
    }

    public void close(LiquidWidgets ui) {
        cancelPreview();
        if (ui != null && ToolMaterialPicker.SEARCH_ID.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
        if (ui != null && qtyInput != null && qtyInput.id.equals(ui.getFocusedInputId())) {
            qtyInput.allSelected = false;
            ui.setFocusedInputId(null);
        }
        this.activeSheet = Sheet.NONE;
    }

    /** 面向无头单元测试的安全打开入口（零 ItemStack / Minecraft / LWJGL 类加载）。 */
    public void openQuantityPickerHeadless(LiquidWidgets ui, ItemKey key, String recipePin) {
        if (key == null) return;
        cancelPreview();
        this.qtyKey = key;
        this.qtyStackRaw = null;
        this.qtyDisplayName = key.displayName != null ? key.displayName : key.registryId;
        this.qtyRecipePin = recipePin != null ? recipePin.trim() : "";
        this.qtyOnMutated = null;
        this.qtyDisplayKey = key;
        this.editQueueEntryId = null;
        this.qtyAvailableStock = 0;
        this.qtyLastRecipe = null;
        initQuantityInput(ui, key);
        open(Sheet.QUANTITY_PICKER);
    }

    private void initQuantityInput(LiquidWidgets ui, ItemKey key) {
        qtyInput = null;
        orderSheet.resetWheel();
        evaluatedText = null;
        if (ui == null) return;
        boolean fluid = QuantityMath.isFluidUnit(key);
        String initial = Integer.toString(QuantityMath.defaultQuantity(fluid));
        ui.closePopup();
        qtyInput = ui.registerInput(OrderSheet.INPUT, initial, fluid ? "1–1,000,000 L" : "1–9,999",
                QuantityExpression.MAX_LENGTH);
        qtyInput.placeholder = RtsI18n.zhEn("输入数量或滚轮调整", "Type or scroll to adjust");
        ui.setScrollOffset("order_materials", 0);
        qtyInput.imeEnabled = false;
        qtyInput.commitEdit(new LiquidWidgets.TextEditPolicy.EditState(initial, initial.length(), true));
        ui.setFocusedInputId(qtyInput.id);
    }

    public String getQuantityInputValue() {
        return qtyInput != null ? qtyInput.value : "";
    }

    /**
     * 在数量选择模态窗打开期间独占处理全部键盘输入，防止与 NEI 快捷键、相机移动键
     * 及快捷栏数字键发生冲突。事件被消费时返回 {@code true}。
     */
    public boolean handleKeyTyped(LiquidWidgets ui, char typedChar, int keyCode, Consumer<String> toast) {
        boolean shiftDown = false;
        boolean ctrlDown = false;
        try {
            shiftDown = GuiScreen.isShiftKeyDown();
            ctrlDown = GuiScreen.isCtrlKeyDown();
        } catch (Throwable ignored) {}
        return handleKeyTyped(ui, typedChar, keyCode, shiftDown, ctrlDown, toast);
    }

    public boolean handleKeyTyped(LiquidWidgets ui, char typedChar, int keyCode,
                                  boolean shiftDown, boolean ctrlDown, Consumer<String> toast) {
        if (activeSheet == Sheet.CONFIRM) {
            if (keyCode == Keyboard.KEY_ESCAPE) close(ui);
            return true;
        }
        if (activeSheet == Sheet.SETTINGS) {
            settings.handleKey(ui, typedChar, keyCode, ctrlDown, () -> close(ui));
            return true;
        }
        if (activeSheet != Sheet.QUANTITY_PICKER) return false;
        if (keyCode == Keyboard.KEY_ESCAPE) {
            close(ui);
            return true;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            if (editQueueEntryId != null) applyQueueQuantityEdit(ui, toast);
            else confirmQuantityPicker(ui, QuantityMath.resolveEnterAction(shiftDown, ctrlDown), toast);
            return true;
        }
        if (qtyInput == null) {
            return true;
        }
        if (ui != null) {
            ui.setFocusedInputId(qtyInput.id);
        }
        boolean fluid = QuantityMath.isFluidUnit(qtyKey);
        if (keyCode == Keyboard.KEY_UP || keyCode == Keyboard.KEY_DOWN) {
            adjustQuantity(keyCode == Keyboard.KEY_UP ? 1 : -1, shiftDown, ctrlDown, fluid);
            return true;
        }
        qtyInput.syncCaret();
        var current = new LiquidWidgets.TextEditPolicy.EditState(qtyInput.value, qtyInput.caretPos, qtyInput.allSelected);
        if ((ctrlDown && keyCode == Keyboard.KEY_V) || typedChar == 22) {
            String clip;
            try { clip = GuiScreen.getClipboardString(); } catch (Throwable ignored) { return true; }
            if (clip == null || clip.isEmpty()) return true;
            if (clip.length() + (current.allSelected ? 0 : current.value.length()) > QuantityExpression.MAX_LENGTH) {
                if (toast != null) toast.accept(quantityError(QuantityExpression.Error.TOO_LONG, fluid));
                return true;
            }
            qtyInput.commitEdit(LiquidWidgets.TextEditPolicy.applyPaste(current, clip, QuantityExpression.MAX_LENGTH));
            return true;
        }
        char ch = quantityChar(typedChar, keyCode, shiftDown, ctrlDown);
        if (ch >= 32 && ch != 127 && !current.allSelected && current.value.length() >= QuantityExpression.MAX_LENGTH) {
            if (toast != null) toast.accept(quantityError(QuantityExpression.Error.TOO_LONG, fluid));
            return true;
        }
        qtyInput.commitEdit(LiquidWidgets.TextEditPolicy.applyKey(current, ch, keyCode, ctrlDown, QuantityExpression.MAX_LENGTH));
        return true;
    }

    private static char quantityChar(char ch, int code, boolean shift, boolean ctrl) {
        if (ctrl) return ch == 1 || ch == 127 ? ch : '\0';
        // Shift+8/9/0 的字符优先于数字键码，兼容只上报键码的小键盘。
        if (ch >= 32 || ch == 1) return QuantityExpression.normalize(ch);
        return switch (code) {
            case Keyboard.KEY_ADD -> '+';
            case Keyboard.KEY_SUBTRACT, Keyboard.KEY_MINUS -> '-';
            case Keyboard.KEY_MULTIPLY -> '*';
            case Keyboard.KEY_DIVIDE, Keyboard.KEY_SLASH -> '/';
            case Keyboard.KEY_EQUALS -> shift ? '+' : '\0';
            case Keyboard.KEY_8 -> shift ? '*' : '8';
            case Keyboard.KEY_9 -> shift ? '(' : '9';
            case Keyboard.KEY_0 -> shift ? ')' : '0';
            default -> resolveDigitChar(ch, code, false);
        };
    }

    private QuantityExpression.Result quantityResult(boolean fluid) {
        String raw = getQuantityInputValue();
        if (!raw.equals(evaluatedText)) {
            evaluatedQuantity = QuantityExpression.evaluate(raw, QuantityMath.maxQuantity(fluid));
            evaluatedText = raw;
        }
        return evaluatedQuantity;
    }

    static String quantityError(QuantityExpression.Error error, boolean fluid) {
        return switch (error) {
            case DIVIDE_BY_ZERO -> RtsI18n.zhEn("除数不能为 0", "Cannot divide by zero");
            case FRACTION -> RtsI18n.zhEn("结果必须是整数", "Result must be a whole number");
            case RANGE -> RtsI18n.zhEn("数量范围 ", "Allowed range  ") + (fluid ? "1–1,000,000 L" : "1–9,999");
            case TOO_LONG -> RtsI18n.zhEn("算式过长，最多 64 个字符", "Maximum 64 characters");
            case SYNTAX -> RtsI18n.zhEn("请输入数量或完整算式", "Enter a quantity or a complete expression");
        };
    }

    /**
     * 纯 Java 无头可测试的数字键解析器（零 LWJGL/Minecraft 类引用，修复 Bug #3）：
     * 统一解析 ASCII 数字（'0'..'9'）、中文输入法全角数字（'０'..'９'）以及 LWJGL 主键盘/小键盘键码。
     */
    public static final class DigitKeyPolicy {
        private DigitKeyPolicy() {}

        public static char resolveDigitChar(char typedChar, int keyCode, boolean ctrlDown) {
            if (ctrlDown) return '\0';
            if (typedChar >= '0' && typedChar <= '9') {
                return typedChar;
            }
            if (typedChar >= '\uFF10' && typedChar <= '\uFF19') {
                return (char) ('0' + (typedChar - '\uFF10'));
            }
            // LWJGL 2/3 标准扫描键码（主键盘 KEY_1=2 .. KEY_9=10, KEY_0=11；小键盘 NUMPAD 71..82）
            switch (keyCode) {
                case 11:
                case 82: return '0';
                case 2:
                case 79: return '1';
                case 3:
                case 80: return '2';
                case 4:
                case 81: return '3';
                case 5:
                case 75: return '4';
                case 6:
                case 76: return '5';
                case 7:
                case 77: return '6';
                case 8:
                case 71: return '7';
                case 9:
                case 72: return '8';
                case 10:
                case 73: return '9';
                default: return '\0';
            }
        }
    }

    public static char resolveDigitChar(char typedChar, int keyCode, boolean ctrlDown) {
        return DigitKeyPolicy.resolveDigitChar(typedChar, keyCode, ctrlDown);
    }

    private void applyQueueQuantityEdit(LiquidWidgets ui, Consumer<String> toast) {
        if (qtyKey == null || editQueueEntryId == null) {
            close(ui);
            return;
        }
        boolean fluid = QuantityMath.isFluidUnit(qtyKey);
        QuantityExpression.Result result = quantityResult(fluid);
        if (!result.valid()) {
            if (toast != null) toast.accept(quantityError(result.error(), fluid));
            return;
        }
        int qty = result.amount();
        boolean ok = RtsUiApi.crafting().setQueueEntryCount(editQueueEntryId, qty);
        Runnable cb = this.qtyOnMutated;
        close(ui);
        if (cb != null) cb.run();
        if (toast != null) {
            toast.accept(ok ? RtsI18n.zhEn("已修改数量 · ", "Quantity updated · ") + qtyDisplayName + " "
                    + (fluid ? (qty + " L") : ("×" + qty))
                    : RtsI18n.zhEn("无法修改该任务数量", "Could not update order quantity"));
        }
    }

    private void confirmQuantityPicker(LiquidWidgets ui, QuantityMath.ConfirmAction action, Consumer<String> toast) {
        confirmQuantityPicker(ui, action, toast, false);
    }

    private void confirmQuantityPicker(LiquidWidgets ui, QuantityMath.ConfirmAction action, Consumer<String> toast,
                                       boolean first) {
        if (qtyKey == null) {
            close(ui);
            return;
        }
        QuantityMath.ConfirmAction effectiveAction = action != null ? action : QuantityMath.ConfirmAction.OPEN_RECIPE_TREE;
        boolean fluid = QuantityMath.isFluidUnit(qtyKey);
        QuantityExpression.Result result = quantityResult(fluid);
        if (!result.valid()) {
            if (toast != null) toast.accept(quantityError(result.error(), fluid));
            return;
        }
        int qty = result.amount();
        if (effectiveAction == QuantityMath.ConfirmAction.START_IMMEDIATELY) {
            var plan = planForAmount(qty);
            if (plan == null || !plan.success) {
                if (toast != null) toast.accept(plan == null ? RtsI18n.zhEn("正在检查材料和机器…", "Checking supplies…")
                        : OrderMaterials.issue(plan));
                return;
            }
        }
        ItemStack stack = (qtyStackRaw instanceof ItemStack) ? ((ItemStack) qtyStackRaw).copy() : null;
        boolean hasPin = !qtyRecipePin.isEmpty();
        String name = (qtyDisplayName == null || qtyDisplayName.isEmpty()) ? qtyKey.displayName : qtyDisplayName;
        String qtyLabel = fluid ? (qty + " L") : ("×" + qty);
        // Inspecting or editing a route is never a queue mutation, including when opened from NEI.
        if (effectiveAction == QuantityMath.ConfirmAction.OPEN_RECIPE_TREE) {
            var draft = new ProductionQueue.QueueEntry(qtyKey, stack, qty, qtyRecipePin);
            close(ui);
            openTree.accept(draft);
            if (toast != null) toast.accept(RtsI18n.zhEn("合成树 · ", "Crafting tree · ") + name + " " + qtyLabel);
            return;
        }
        String msg;
        if (effectiveAction == QuantityMath.ConfirmAction.START_IMMEDIATELY) {
            ProductionQueue.get().clearLastDiagnosticPlan();
            boolean wasBusy = TaskManager.get().willAppendOrder();
            UiActionResult res = RtsUiApi.crafting().enqueueOrStart(qtyKey, stack, qty, qtyRecipePin);
            msg = (res != null && res.message != null && !res.message.isEmpty())
                    ? res.message
                    : RtsI18n.zhEn("已开始合成 " + name + " " + qtyLabel, "Queued & started: " + name + " " + qtyLabel);
            try {
                MuoniumIslandBridge.publishNotice(
                        res != null && !res.ok ? RtsI18n.zhEn("无法合成", "Could not start")
                                : wasBusy ? RtsI18n.zhEn("已加入任务列表", "Added to tasks")
                                : RtsI18n.zhEn("已开始合成", "Crafting"),
                        name + " " + qtyLabel, (res != null && res.ok) ? "ok" : "warn");
            } catch (Throwable ignored) {}
        } else {
            if (!RtsUiApi.crafting().enqueueOnly(new ProductionQueue.QueueEntry(qtyKey, stack, qty, qtyRecipePin),
                    false, first)) return;
            msg = OrderSheet.queued(first) + " · " + name + " " + qtyLabel
                    + (hasPin ? RtsI18n.zhEn("（已指定做法）", " (Recipe pinned)") : "");
            try {
                MuoniumIslandBridge.publishNotice(
                        OrderSheet.queued(first), name + " " + qtyLabel, "ok");
            } catch (Throwable ignored) {}
        }
        Runnable cb = this.qtyOnMutated;
        close(ui);
        if (cb != null) cb.run();
        if (toast != null) toast.accept(msg);
    }

    public void scroll(int wheelDelta) {
        boolean shiftDown = false;
        boolean ctrlDown = false;
        try {
            shiftDown = GuiScreen.isShiftKeyDown();
            ctrlDown = GuiScreen.isCtrlKeyDown();
        } catch (Throwable ignored) {}
        scroll(wheelDelta, shiftDown, ctrlDown);
    }

    public void scroll(int wheelDelta, boolean shiftDown, boolean ctrlDown) {
        if (wheelDelta == 0) return;
        if (activeSheet == Sheet.QUANTITY_PICKER) {
            if (qtyInput != null) {
                boolean fluid = QuantityMath.isFluidUnit(qtyKey);
                adjustQuantity(wheelDelta, shiftDown, ctrlDown, fluid);
            }
            return;
        }
    }

    public void render(FontRenderer fr, LiquidWidgets ui, int vw, int vh, int mx, int my, Consumer<String> toast) {
        if (releaseWindow) {
            modalWindow.release();
            releaseWindow = false;
        }
        if (activeSheet == Sheet.QUEUE && Minecraft.getMinecraft().currentScreen instanceof LiquidCommanderScreen screen) {
            var board = screen.queueBoard();
            var bounds = QueuePanel.bounds(screen.queueAnchor(), vw, vh, board.orderCount());
            beginModal(ui, bounds);
            modalWindow.render(screen, ui, bounds, board.queueKey(), mx, my, 0,
                    k -> board.queuePanel(k, () -> close(ui)));
            return;
        }
        if (activeSheet == Sheet.QUANTITY_PICKER) {
            drawOrder(fr, ui, vw, vh, mx, my, toast);
            return;
        }
        if (activeSheet == Sheet.CONFIRM) {
            var owner = Minecraft.getMinecraft().currentScreen;
            var decision = confirmation;
            if (owner == null || decision == null) return;
            var bounds = decision.bounds(vw,vh);
            LiquidGlassRenderer.drawRoundedRect(0, 0, vw, vh, 0, 0x80000000);
            beginModal(ui,bounds);
            modalWindow.render(owner,ui,bounds,decision,mx,my,0,k -> decision.build(k, () -> close(ui), () -> {
                if (confirmation != decision || activeSheet != Sheet.CONFIRM) return;
                close(ui);
                decision.accept().run();
            }));
            return;
        }
        if (activeSheet != Sheet.SETTINGS) return;
        var owner = Minecraft.getMinecraft().currentScreen;
        if (owner == null) return;
        boolean first = !UiPerfTracker.hasLogged("SettingsModal");
        long start = first ? System.nanoTime() : 0;
        var bounds = settings.modalBounds(vw, vh);
        LiquidGlassRenderer.drawRoundedRect(0, 0, vw, vh, 0, 0x80000000);
        beginModal(ui, bounds);
        modalWindow.render(owner, ui, bounds, settings.view(), mx, my, 0, k -> settings.build(k, toast, () -> close(ui)));
        if (first) UiPerfTracker.recordFirstOpen("SettingsModal", lastOpenInitNanos, System.nanoTime() - start);
    }

    private void beginModal(LiquidWidgets ui, CommanderBounds bounds) {
        lastSheetX = bounds.x();
        lastSheetY = bounds.y();
        lastSheetW = bounds.w();
        lastSheetH = bounds.h();
        ui.beginModalLayer();
    }

    private void drawOrder(FontRenderer fr, LiquidWidgets ui, int vw, int vh, int mx, int my, Consumer<String> toast) {
        if (qtyKey == null || qtyInput == null) return;
        var owner = Minecraft.getMinecraft().currentScreen;
        if (owner == null) return;
        boolean fluid = QuantityMath.isFluidUnit(qtyKey);
        var result = quantityResult(fluid);
        int qty = result.valid() ? result.amount() : 0;
        var plan = planForAmount(qty);
        int width = Math.min(454, vw - 24), height = Math.min(548, vh - 24);
        var bounds = dock != null ? dock : new CommanderBounds((vw - width) / 2, (vh - height) / 2, width, height);
        if (dock == null) LiquidGlassRenderer.drawRoundedRect(0, 0, vw, vh, 0, 0x80000000);
        // An order opened with the screen can spend several frames behind the opening animation.
        // Only restore the initial focus on first display, never after a click into the material list.
        if (lastSheetW == 0 && !ui.hasFocusedInput()) ui.setFocusedInputId(qtyInput.id);
        beginModal(ui, bounds);
        var preview = new OrderSheet.Preview(qtyDisplayKey, qty, result.valid() ? "" : quantityError(result.error(), fluid),
                plan == null && result.valid() && displayedQuantity != null && displayedQuantity.targetCount != qty
                        ? displayedQuantity : plan,
                quantityPreview != null && quantityPreview.isCompletedExceptionally(), TaskManager.get().willAppendOrder(),
                qtyRecipePin, qtyLastRecipe, qtyAvailableStock, editQueueEntryId != null);
        var icon = qtyStackRaw instanceof ItemStack stack ? stack : null;
        var queue = ProductionQueue.get();
        modalWindow.render(owner, ui, bounds, java.util.List.of(preview, queue.manualPinsRevision()), mx, my, 0, k -> {
            var parent = editQueueEntryId == null ? null : queue.findByEntryId(editQueueEntryId);
            String selected = qtyRecipePin.isEmpty() ? queue.patternFor(qtyKey) : qtyRecipePin;
            var shortcut = OrderShortcuts.pattern(queue, qtyKey, plan == null ? null : plan.rootTree, selected, qtyLastRecipe);
            orderSheet.build(k, preview, icon, new OrderSheet.Events() {
                    public void close() { LiquidOverlays.this.close(ui); }
                    public void preset(int amount) {
                        var latest = quantityResult(fluid);
                        setQuantity(OrderSheet.presetCount(qtyKey, latest.valid() ? latest.amount() : 0,
                                amount, GuiScreen.isShiftKeyDown()));
                        ui.setFocusedInputId(qtyInput.id);
                    }
                    public void adjust(int direction) {
                        ui.setFocusedInputId(qtyInput.id);
                        adjustQuantity(direction, GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(), fluid);
                    }
                    public void editPattern() {
                        ItemKey targetKey = qtyKey;
                        String pin = !qtyRecipePin.isEmpty() ? qtyRecipePin
                                : ProductionQueue.lookupPinnedValue(ProductionQueue.get().patterns(), targetKey);
                        if ((pin == null || pin.isEmpty()) && qtyLastRecipe != null) pin = qtyLastRecipe;
                        close();
                        openCommander(LiquidCommanderScreen.Route.CRAFTING).editPattern(targetKey, pin);
                    }
                    public void openTree() {
                        confirmQuantityPicker(ui, QuantityMath.ConfirmAction.OPEN_RECIPE_TREE, toast);
                    }
                    public void machine(ItemKey machine) {
                        if (plan == null || plan != displayedQuantity || plan.targetCount != qty) return;
                        var source = new LiquidCommanderScreen.PreviewReturn(qtyKey, qtyRecipePin, qty, editQueueEntryId);
                        close();
                        openCommander(LiquidCommanderScreen.Route.HOME).openMachine(machine, source);
                    }
                    public void enqueue() {
                        if (editQueueEntryId == null) confirmQuantityPicker(ui, QuantityMath.ConfirmAction.QUEUE_ONLY,
                                toast, GuiScreen.isShiftKeyDown());
                    }
                    public void submit() {
                        if (editQueueEntryId != null) {
                            applyQueueQuantityEdit(ui, toast);
                        } else {
                            confirmQuantityPicker(ui, QuantityMath.ConfirmAction.START_IMMEDIATELY, toast);
                        }
                    }
                    public void retry() {
                        cancelPreview();
                        RtsUiApi.crafting().refreshChoiceStations();
                    }
                    public boolean canSavePattern() { return shortcut.canSave(); }
                    public void makeFirst(ItemKey item) {
                        if (plan == null || plan != displayedQuantity || plan.targetCount != qty
                                || editQueueEntryId != null && (parent == null || queue.findByEntryId(editQueueEntryId) != parent))
                            return;
                        OrderShortcuts.makeFirst(queue, parent, plan.rootTree, item, tab -> {
                            LiquidOverlays.this.close(ui);
                            openCommander(LiquidCommanderScreen.Route.HOME).showChildOrder(tab);
                        }, RtsUiApi.crafting()::requestQueuePreview);
                    }
                    public void savePattern() {
                        boolean ok = shortcut.save(queue, () -> {
                            qtyLastRecipe = null;
                            modalWindow.invalidate();
                            RtsUiApi.crafting().requestQueuePreview();
                            if (qtyOnMutated != null) qtyOnMutated.run();
                        });
                        if (toast != null) toast.accept(ok ? RtsI18n.zhEn("已保存样板", "Pattern saved")
                                : RtsI18n.zhEn("无法保存样板，请检查做法", "Check the method before saving the pattern"));
                    }
                    public void input(int x, int y, int w, int h, int mouseX, int mouseY) {
                        qtyInput.onEnter = () -> {
                            if (editQueueEntryId != null) applyQueueQuantityEdit(ui, toast);
                            else confirmQuantityPicker(ui, QuantityMath.resolveEnterAction(
                                    GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown()), toast);
                        };
                        ui.drawTextInput(fr, qtyInput, x, y, w, h);
                    }
                });
        });
    }

    void click(LiquidWidgets ui, int mx, int my, int button) {
        if (activeSheet == Sheet.QUEUE) {
            if (!modalWindow.press(mx, my, button)) {
                close(ui);
                if (button == 1 && Minecraft.getMinecraft().currentScreen instanceof LiquidCommanderScreen screen
                        && screen.queueAnchor().contains(mx, my)) screen.focusQueue();
            }
            return;
        }
        if (ui.handleMouseClicked(mx, my, button)) return;
        if (!isOpen() || modalWindow.press(mx, my, button)) return;
        if (button == 0 && settingsOpen() && settings.canDismissOutside()) close(ui);
    }

    boolean drag(int x, int y, int button, long time) {
        return isOpen() && modalWindow.drag(x, y, button, time);
    }

    boolean release(int x, int y, int button) {
        boolean handled = modalWindow.up(x, y, button);
        settings.saveWidth();
        return handled;
    }

    void scrollAt(int x, int y, int delta) {
        if (activeSheet == Sheet.SETTINGS || activeSheet == Sheet.QUEUE || isQuantityPickerOpen() && !orderSheet.acceptsWheel(x, y)) {
            modalWindow.wheel(x, y, delta);
        } else scroll(delta);
    }

    void dispose() {
        close();
        modalWindow.release();
    }

    void suspendModal() { modalWindow.release(); }

    private void adjustQuantity(int direction, boolean shift, boolean ctrl, boolean fluid) {
        QuantityExpression.Result result = quantityResult(fluid);
        if (!result.valid()) return;
        int delta = QuantityMath.adjustment(result.amount(), direction, shift, ctrl, fluid);
        setQuantity(QuantityMath.stepQuantity(result.amount(), delta, fluid));
    }

    private void setQuantity(int amount) {
        if (qtyInput == null) return;
        String value = Integer.toString(amount);
        qtyInput.commitEdit(new LiquidWidgets.TextEditPolicy.EditState(value, value.length(), false));
    }

}
