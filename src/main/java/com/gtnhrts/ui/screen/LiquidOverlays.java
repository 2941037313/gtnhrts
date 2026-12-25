package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.ConfigUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.compat.nei.RtsRecipeButton;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiPerfTracker;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;

/**
 * 供 {@link LiquidCommanderScreen} 与 {@link Builder3DHud} 共享的清爽 TRM-UI 模态面板：
 * <ul>
 *   <li>{@link Sheet#SETTINGS}：外观与渲染后端、模组运行时配置以及灵动岛设置；</li>
 *   <li>{@link Sheet#QUANTITY_PICKER}：NEI 左键选物及配方按钮触发的生产数量选择模态窗。</li>
 * </ul>
 */
public final class LiquidOverlays {

    public enum Sheet {
        NONE,
        SETTINGS,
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
         * 数量选择器确认动作：
         * <ul>
         *   <li>{@link #OPEN_RECIPE_TREE}：普通回车打开逐层手选树。界面更改配方时默认自动补全其他步骤；</li>
         *   <li>{@link #START_IMMEDIATELY}：Shift+回车 / 主按钮 —— 立即启动（或追加排队）自动合成；</li>
         *   <li>{@link #QUEUE_ONLY}：Ctrl+回车 / 更多 —— 仅加入生产队列，不切换当前界面。</li>
         * </ul>
         */
        public enum ConfirmAction {
            OPEN_RECIPE_TREE,
            EDIT_WITH_AUTO,
            START_IMMEDIATELY,
            QUEUE_ONLY
        }

        public static ConfirmAction resolveEnterAction(boolean shiftDown, boolean ctrlDown) {
            if (ctrlDown) return ConfirmAction.QUEUE_ONLY;
            if (shiftDown) return ConfirmAction.START_IMMEDIATELY;
            return ConfirmAction.OPEN_RECIPE_TREE;
        }

        /** 普通回车/小键盘回车默认先进配方树；Shift+回车立即启动或追加排队。 */
        public static boolean shouldStartImmediatelyOnEnter(boolean shiftDown) {
            return resolveEnterAction(shiftDown, false) == ConfirmAction.START_IMMEDIATELY;
        }

        /** 数量选择器中每格鼠标滚轮的步进量：默认 ±1，按住 Shift 为 ±8，按住 Ctrl 为 ±64。 */
        public static int wheelStepDelta(int wheelDelta, boolean shiftDown, boolean ctrlDown) {
            return wheelStepDelta(wheelDelta, shiftDown, ctrlDown, false);
        }

        public static int wheelStepDelta(int wheelDelta, boolean shiftDown, boolean ctrlDown, boolean fluid) {
            if (wheelDelta == 0) return 0;
            int dir = wheelDelta > 0 ? 1 : -1;
            int notches = LiquidWidgets.computeWheelNotches(wheelDelta);
            int unit = fluid
                    ? (ctrlDown ? 64000 : (shiftDown ? 8000 : 1000))
                    : (ctrlDown ? 64 : (shiftDown ? 8 : 1));
            return dir * notches * unit;
        }

        public static int stepQuantityByWheel(String raw, int wheelDelta, boolean shiftDown, boolean ctrlDown) {
            return stepQuantityByWheel(raw, wheelDelta, shiftDown, ctrlDown, false);
        }

        public static int stepQuantityByWheel(String raw, int wheelDelta, boolean shiftDown, boolean ctrlDown, boolean fluid) {
            return stepQuantity(raw, wheelStepDelta(wheelDelta, shiftDown, ctrlDown, fluid), fluid);
        }
    }

    private Sheet activeSheet = Sheet.NONE;
    private Sheet renderedSheet = Sheet.NONE;
    private float sheetAnim = 0.0f;
    private boolean automationSettings;
    private int scrollPx = 0;
    private int maxScrollPx = 0;
    private long lastOpenInitNanos = 0L;
    private int lastSheetX, lastSheetY, lastSheetW, lastSheetH;

    // 数量选择器模态状态（字段类型零 net.minecraft.* 引用，以便无头单元测试直接实例化）
    private ItemKey qtyKey;
    private Object qtyStackRaw;
    private String qtyDisplayName = "";
    private String qtyPinnedMachineId = "";
    private String manualRecipeHint;

    void setManualRecipeHint(String pin) {
        manualRecipeHint = pin == null || pin.isBlank() ? null : pin;
        if (manualRecipeHint != null) qtyLastRecipe = null;
    }

    String manualRecipePin() {
        return qtyPinnedMachineId.isEmpty() && manualRecipeHint != null ? manualRecipeHint : qtyPinnedMachineId;
    }
    private String qtyLastRecipe;
    private int qtyAvailableStock = 0;
    private LiquidWidgets.TextInput qtyInput;
    private String evaluatedText;
    private QuantityExpression.Result evaluatedQuantity;
    private Runnable qtyOnMutated;
    private java.util.concurrent.CompletableFuture<ProductionPlan> quantityPreview;
    private int previewCount = -1, previewRevision, previewScan;
    private long previewAfter;
    private String previewPin;
    private boolean moreQuantityActions;

    private void cancelPreview() {
        if (quantityPreview != null) quantityPreview.cancel(false);
        quantityPreview = null;
        previewCount = -1;
        moreQuantityActions = false;
    }

    /** 数量稳定后只提交一次只读试算，旧请求不能更新新数字或改动队列。 */
    private ProductionPlan planForAmount(int amount) {
        if (!isQuantityPickerOpen()) return null;
        int revision = StorageAccessConfig.get().getRevision();
        int scan = StationRegistry.get().getServerScanRevision();
        long now = System.nanoTime();
        if (amount != previewCount || revision != previewRevision || scan != previewScan
                || !java.util.Objects.equals(previewPin, qtyPinnedMachineId)) {
            if (quantityPreview != null) quantityPreview.cancel(false);
            quantityPreview = null;
            previewPin = qtyPinnedMachineId;
            previewCount = amount;
            previewRevision = revision;
            previewScan = scan;
            previewAfter = now + 180_000_000L;
        }
        if (amount <= 0 || now < previewAfter) return null;
        if (quantityPreview == null && !ClientWarmupManager.get().isStationScanPending())
            quantityPreview = RtsUiApi.crafting().previewTerminalOrder(qtyKey, amount, qtyPinnedMachineId);
        if (quantityPreview == null || !quantityPreview.isDone() || quantityPreview.isCompletedExceptionally()) return null;
        return quantityPreview.getNow(null);
    }

    static String previewSummary(ProductionPlan plan) {
        if (plan == null) return RtsI18n.zhEn("正在核对材料和机器…", "Checking materials and machines…");
        if (!plan.success) {
            if (!plan.routeStationShortfalls.isEmpty()) return plan.routeStationShortfalls;
            if (!plan.routeMaterialShortfalls.isEmpty()) return RtsI18n.zhEn("缺少 ", "Missing ") + plan.routeMaterialShortfalls;
            return plan.availabilitySummary();
        }
        long seconds = Math.max(1, (plan.getTotalCriticalPathTicks() + 19L) / 20L);
        return RtsI18n.zhEn("材料齐全 · " + plan.stages.size() + " 道工序 · 加工约 " + seconds + " 秒",
                "Ready · " + plan.stages.size() + " steps · ~" + seconds + " s processing");
    }
    private java.util.function.IntConsumer reviewQuantity;

    void setQuantityReview(java.util.function.IntConsumer review) {
        reviewQuantity = review;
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

    public void open(Sheet sheet) {
        long t0 = System.nanoTime();
        Sheet next = sheet != null ? sheet : Sheet.NONE;
        this.activeSheet = next;
        if (next != Sheet.NONE) {
            this.renderedSheet = next;
        }
        this.scrollPx = 0;
        this.maxScrollPx = 0;
        if (next == Sheet.SETTINGS) {
            this.lastOpenInitNanos = System.nanoTime() - t0;
        }
    }

    /** 为选中的 NEI 物品或配方打开 TRM-UI 液态玻璃数量选择模态窗。 */
    public void openQuantityPicker(LiquidWidgets ui, ItemKey key, ItemStack stack,
                                   String pinnedMachineId, Runnable onQueueMutated) {
        if (key == null && stack != null) {
            try { key = ItemKeyAdapter.fromRecipeOrNeiStack(stack); } catch (Throwable ignored) {}
        }
        if (key == null) return;

        ItemStack preview = stack != null ? stack.copy() : null;
        if (preview == null) {
            try { preview = ItemKeyAdapter.toStack(key, 1); } catch (Throwable ignored) {}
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
            disp = key.displayName != null ? key.displayName : key.registryId;
        }
        this.qtyDisplayName = disp;
        this.qtyPinnedMachineId = pinnedMachineId != null ? pinnedMachineId.trim() : "";
        this.manualRecipeHint = null;
        this.qtyOnMutated = onQueueMutated;
        reviewQuantity = null;
        this.qtyAvailableStock = queryStockOnce(key);
        if (Minecraft.getMinecraft() != null && Minecraft.getMinecraft().theWorld != null
                && !TaskManager.get().terminalBusy()) RtsUiApi.crafting().refreshChoiceStations();
        this.qtyLastRecipe = qtyPinnedMachineId.isEmpty()
                ? ProductionQueue.get().getSuccessfulRoute(key).get(key.canonicalKey()) : null;

        initQuantityInput(ui, key);
        try { NeiBridge.clearNeiTextFocus(); } catch (Throwable ignored) {}
        open(Sheet.QUANTITY_PICKER);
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
        if (ui != null && qtyInput != null && qtyInput.id.equals(ui.getFocusedInputId())) {
            qtyInput.allSelected = false;
            ui.setFocusedInputId(null);
        }
        this.activeSheet = Sheet.NONE;
    }

    /** 面向无头单元测试的安全打开入口（零 ItemStack / Minecraft / LWJGL 类加载）。 */
    public void openQuantityPickerHeadless(LiquidWidgets ui, ItemKey key, String pinnedMachineId) {
        if (key == null) return;
        cancelPreview();
        this.qtyKey = key;
        this.qtyStackRaw = null;
        this.qtyDisplayName = key.displayName != null ? key.displayName : key.registryId;
        this.qtyPinnedMachineId = pinnedMachineId != null ? pinnedMachineId.trim() : "";
        this.manualRecipeHint = null;
        this.qtyOnMutated = null;
        reviewQuantity = null;
        this.qtyAvailableStock = 0;
        this.qtyLastRecipe = null;
        initQuantityInput(ui, key);
        open(Sheet.QUANTITY_PICKER);
    }

    private void initQuantityInput(LiquidWidgets ui, ItemKey key) {
        qtyInput = null;
        evaluatedText = null;
        if (ui == null) return;
        boolean fluid = QuantityMath.isFluidUnit(key);
        String initial = Integer.toString(QuantityMath.defaultQuantity(fluid));
        ui.closePopup();
        qtyInput = ui.registerInput("overlay_qty_input", initial, fluid ? "1–1,000,000 mB" : "1–9,999",
                QuantityExpression.MAX_LENGTH);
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
        if (activeSheet != Sheet.QUANTITY_PICKER) return false;
        if (keyCode == Keyboard.KEY_ESCAPE) {
            close(ui);
            return true;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            confirmQuantityPicker(ui, QuantityMath.resolveEnterAction(shiftDown, ctrlDown), toast);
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
            int step = fluid ? (ctrlDown ? 64000 : shiftDown ? 8000 : 1000)
                    : (ctrlDown ? 64 : shiftDown ? 16 : 1);
            adjustQuantity(keyCode == Keyboard.KEY_UP ? step : -step, fluid);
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

    private static String quantityError(QuantityExpression.Error error, boolean fluid) {
        return switch (error) {
            case DIVIDE_BY_ZERO -> RtsI18n.zhEn("除数不能为 0", "Cannot divide by zero");
            case FRACTION -> RtsI18n.zhEn("结果必须是整数", "Result must be a whole number");
            case RANGE -> RtsI18n.zhEn("数量范围 ", "Allowed range  ") + (fluid ? "1–1,000,000 mB" : "1–9,999");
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

    private void confirmQuantityPicker(LiquidWidgets ui, QuantityMath.ConfirmAction action, Consumer<String> toast) {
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
        ItemStack stack = (qtyStackRaw instanceof ItemStack) ? ((ItemStack) qtyStackRaw).copy() : null;
        boolean hasPin = qtyPinnedMachineId != null && !qtyPinnedMachineId.isEmpty();
        String name = (qtyDisplayName == null || qtyDisplayName.isEmpty()) ? qtyKey.displayName : qtyDisplayName;
        String qtyLabel = fluid ? (qty + " mB") : ("×" + qty);
        if (reviewQuantity != null && effectiveAction == QuantityMath.ConfirmAction.OPEN_RECIPE_TREE) {
            var review = reviewQuantity;
            close(ui);
            review.accept(qty);
            return;
        }
        ProductionQueue.get().clearLastDiagnosticPlan();

        String msg;
        boolean openTree = effectiveAction == QuantityMath.ConfirmAction.OPEN_RECIPE_TREE
                || effectiveAction == QuantityMath.ConfirmAction.EDIT_WITH_AUTO;
        if (effectiveAction == QuantityMath.ConfirmAction.START_IMMEDIATELY) {
            UiActionResult res = RtsUiApi.crafting().enqueueOrStart(qtyKey, stack, qty, qtyPinnedMachineId);
            msg = (res != null && res.message != null && !res.message.isEmpty())
                    ? res.message
                    : RtsI18n.zhEn("已加入并启动：" + name + " " + qtyLabel, "Queued & started: " + name + " " + qtyLabel);
            try {
                MuoniumIslandBridge.publishNotice(
                        TaskManager.get().isAutoControlActive()
                                ? RtsI18n.zhEn("已追加排队", "Queued")
                                : RtsI18n.zhEn("立即合成", "Craft Now"),
                        name + " " + qtyLabel, (res != null && res.ok) ? "ok" : "warn");
            } catch (Throwable ignored) {}
        } else {
            boolean busy = false;
            try { busy = TaskManager.get().isAutoControlActive(); } catch (Throwable ignored) {}
            int idx;
            if (openTree) {
                // 手选树是独立订单。即使队列里已有同名物品，也不改动它的数量和配方。
                idx = effectiveAction == QuantityMath.ConfirmAction.OPEN_RECIPE_TREE
                        ? ProductionQueue.get().addManualTreeEntry(qtyKey, stack, qty, manualRecipePin())
                        : ProductionQueue.get().addNewEntryWithPinnedRecipe(qtyKey, stack, qty, manualRecipePin());
            } else if (busy) {
                idx = ProductionQueue.get().addNewEntryWithPinnedRecipe(qtyKey, stack, qty, qtyPinnedMachineId);
            } else {
                idx = hasPin
                        ? ProductionQueue.get().addWithPinnedRecipe(qtyKey, stack, qty, qtyPinnedMachineId)
                        : ProductionQueue.get().addOrIncrement(qtyKey, stack, qty);
            }
            if (idx >= 0) {
                ProductionQueue.get().setSelectedIndex(idx);
            }
            try {
                RtsUiApi.crafting().requestQueuePreview();
            } catch (Throwable ignored) {}
            if (openTree) {
                msg = RtsI18n.zhEn(
                        "配方树  " + name + " " + qtyLabel,
                        "Recipe Tree  " + name + " " + qtyLabel);
                try {
                    MuoniumIslandBridge.publishNotice(
                            RtsI18n.zhEn("选择配方", "Pick Recipes"),
                            name + " " + qtyLabel, "ok");
                } catch (Throwable ignored) {}
            } else {
                msg = RtsI18n.zhEn(
                        "已加入生产队列：" + name + " " + qtyLabel + (hasPin ? "（已锁定配方）" : ""),
                        "Added to queue: " + name + " " + qtyLabel + (hasPin ? " (Recipe Pinned)" : ""));
                try {
                    MuoniumIslandBridge.publishNotice(
                            RtsI18n.zhEn("已加入生产队列", "Added to Queue"),
                            name + " " + qtyLabel, "ok");
                } catch (Throwable ignored) {}
            }
        }
        Runnable cb = this.qtyOnMutated;
        close(ui);
        if (cb != null) {
            cb.run();
        }
        if (openTree) {
            try {
                RtsRecipeButton.openRtsRecipeTreeScreen(Minecraft.getMinecraft());
            } catch (Throwable ignored) {}
        }
        if (toast != null) {
            toast.accept(msg);
        }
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
                adjustQuantity(QuantityMath.wheelStepDelta(wheelDelta, shiftDown, ctrlDown, fluid), fluid);
            }
            return;
        }
        int step = wheelDelta > 0 ? -36 : 36;
        scrollPx = Math.max(0, Math.min(maxScrollPx, scrollPx + step));
    }

    /** 暴露给无头单元测试的方法，用于校验不同视口高度下的模态窗滚动偏移钳制逻辑。 */
    public int getScrollPx() {
        return scrollPx;
    }

    public void setMaxScrollForTest(int max) {
        this.maxScrollPx = Math.max(0, max);
        this.scrollPx = Math.max(0, Math.min(this.maxScrollPx, this.scrollPx));
    }

    public void render(FontRenderer fr, LiquidWidgets ui, int vw, int vh, int mx, int my, Consumer<String> toast) {
        if (activeSheet != Sheet.NONE) {
            renderedSheet = activeSheet;
            sheetAnim = Math.min(1.0f, sheetAnim + ui.dt() / 0.19f);
        } else if (sheetAnim > 0.004f) {
            sheetAnim = Math.max(0.0f, sheetAnim - ui.dt() / 0.22f);
            if (sheetAnim <= 0.004f) {
                renderedSheet = Sheet.NONE;
                return;
            }
        } else {
            return;
        }
        if (renderedSheet == Sheet.NONE) return;

        float eased = LiquidWidgets.easeOutCubic(sheetAnim);
        boolean interactive = activeSheet != Sheet.NONE;

        LiquidGlassRenderer.drawRoundedRect(0, 0, vw, vh, 0, RtsTheme.withAlpha(0xFF0A0E14, 0.36f * eased));

        int sw, sh, sx, sy;
        if (renderedSheet == Sheet.QUANTITY_PICKER) {
            sw = Math.min(428, vw - 24);
            sh = Math.min(qtyLastRecipe == null ? 256 : 288, Math.max(218, vh - 12));
            sx = (vw - sw) / 2;
            sy = Math.max(0, (vh - sh) / 2);
        } else {
            sw = Math.min(662, vw - 32);
            sh = Math.min(automationSettings ? 268 : RtsConfig.showHud ? 424 : 286, vh - 32);
            sx = (vw - sw) / 2;
            sy = (vh - sh) / 2;
        }
        lastSheetX = sx;
        lastSheetY = sy;
        lastSheetW = sw;
        lastSheetH = sh;

        if (interactive) {
            ui.beginModalLayer();
            ui.addHit(0, 0, vw, vh, new Runnable() {
                @Override public void run() { close(ui); }
            });
            ui.addHit(sx, sy, sw, sh, new Runnable() {
                @Override public void run() {}
            });
        }

        if (eased < 0.996f) {
            float scale = 0.962f + 0.038f * eased;
            float dy = (1.0f - eased) * 10.0f;
            float cx = sx + sw * 0.5f;
            float cy = sy + sh * 0.5f;
            LiquidGlassRenderer.pushAlpha(eased);
            GL11.glPushMatrix();
            try {
                GL11.glTranslatef(0f, dy, 0f);
                GL11.glTranslatef(cx, cy, 0f);
                GL11.glScalef(scale, scale, 1.0f);
                GL11.glTranslatef(-cx, -cy, 0f);
                renderSheetBody(fr, ui, sx, sy, sw, sh, mx, my, toast);
            } finally {
                GL11.glPopMatrix();
                LiquidGlassRenderer.popAlpha();
            }
            return;
        }
        renderSheetBody(fr, ui, sx, sy, sw, sh, mx, my, toast);
    }

    private void renderSheetBody(FontRenderer fr, LiquidWidgets ui, int sx, int sy, int sw, int sh, int mx, int my, Consumer<String> toast) {
        if (renderedSheet == Sheet.QUANTITY_PICKER) {
            renderQuantityPickerBody(fr, ui, sx, sy, sw, sh, mx, my, toast);
            return;
        }
        boolean trackFirst = renderedSheet == Sheet.SETTINGS && !UiPerfTracker.hasLogged("SettingsModal");
        long t0 = trackFirst ? System.nanoTime() : 0L;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        LiquidGlassRenderer.drawSheetGlassSurface(sx, sy, sw, sh, 16, pal.trmSurface());

        int tabsW = Math.min(268, sw - 188);
        RtsTrueTypeFont.bold(16).draw(RtsI18n.zhEn("设置", "Settings"), sx + 22, sy + 20, pal.ink);
        if (mx >= sx + 18 && mx < sx + 90 && my >= sy + 14 && my < sy + 44) {
            ui.deferTooltip(AngelicaHudHook.getBackendName(),
                    AngelicaHudHook.isPostHudHooked() ? "Angelica POST_HUD" : "Forge Overlay", mx, my);
        }
        ui.drawSegmentControl("settings_tabs", sx + (sw - tabsW) / 2, sy + 13, tabsW, 32,
                new String[]{ RtsI18n.zhEn("界面", "Display"), RtsI18n.zhEn("自动化", "Automation") },
                new RtsIcons.Icon[]{ RtsIcons.Icon.PALETTE, RtsIcons.Icon.SETTINGS }, automationSettings ? 1 : 0,
                mx, my, idx -> {
                    automationSettings = idx == 1;
                    scrollPx = 0;
                    maxScrollPx = 0;
                });
        if (ui.drawIconButton(sx + sw - 46, sy + 14, 30, 30, RtsIcons.Icon.CLOSE, "text", mx, my, () -> close(ui))) {
            ui.deferTooltip(RtsI18n.zhEn("关闭", "Close"), "Esc", mx, my);
        }
        LiquidGlassRenderer.drawRoundedRect(sx + 18, sy + 56, sw - 36, 1, 0, pal.trmHairline());
        renderSettingsSheet(ui, sx + 18, sy + 62, sw - 36, sh - 74, mx, my, toast);
        if (trackFirst) {
            UiPerfTracker.recordFirstOpen("SettingsModal", lastOpenInitNanos, System.nanoTime() - t0);
        }
    }

    private void renderQuantityPickerBody(FontRenderer fr, LiquidWidgets ui, int sx, int sy, int sw, int sh,
                                          int mx, int my, Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        LiquidGlassRenderer.drawSheetGlassSurface(sx, sy, sw, sh, 14, pal.trmSurface());
        boolean fluid = QuantityMath.isFluidUnit(qtyKey);
        int x = sx + 18, w = sw - 36;
        int right = x + w;
        RtsTrueTypeFont title = RtsTrueTypeFont.bold(15);
        RtsTrueTypeFont small = RtsTrueTypeFont.regular(11.5f);

        // 用物品本身做标题。库存只在打开时读取，避免逐帧扫描仓库。
        int textX = x;
        if (qtyStackRaw instanceof ItemStack stack && fr != null) {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null) {
                LiquidGlassRenderer.drawRoundedRect(x, sy + 16, 38, 38, 8, pal.trmWorkspaceBg());
                LiquidWidgets.drawItemStack(mc, fr, stack, x + 7, sy + 23);
                textX += 49;
            }
        }
        int maxW = right - textX - 32;
        String name = qtyDisplayName.isEmpty() && qtyKey != null ? qtyKey.displayName : qtyDisplayName;
        String stock = RtsI18n.zhEn("库存 ", "In stock  ") + qtyAvailableStock + (fluid ? " mB" : "");
        if (!qtyPinnedMachineId.isEmpty()) {
            stock += RtsI18n.zhEn("   ·   已锁定 ", "   ·   Pinned  ") + RtsI18n.pinSummary(qtyPinnedMachineId);
        } else if (manualRecipeHint != null) {
            stock += RtsI18n.zhEn("   ·   手选沿用 ", "   ·   Manual recipe  ") + RtsI18n.pinSummary(manualRecipeHint);
        }
        title.draw(title.trim(name, maxW), textX, sy + 15, pal.ink);
        small.draw(small.trim(stock, maxW), textX, sy + 38, pal.muted);
        if (mx >= x && mx < right - 32 && my >= sy + 14 && my < sy + 54
                && (title.width(name) > maxW || small.width(stock) > maxW)) {
            ui.deferTooltip(name, stock, mx, my);
        }
        if (ui.drawIconButton(right - 26, sy + 15, 26, 26, RtsIcons.Icon.CLOSE, "text", mx, my, () -> close(ui))) {
            ui.deferTooltip(RtsI18n.zhEn("取消", "Cancel"), "Esc", mx, my);
        }

        int inputY = sy + 68;
        int labelW = fluid ? 86 : 62;
        small.draw(fluid ? RtsI18n.zhEn("产量 (mB)", "Amount (mB)") : RtsI18n.zhEn("数量", "Quantity"),
                x, inputY + 10, pal.ink);
        drawQuantityStep(ui, x + labelW, inputY, -1, fluid, mx, my);
        if (qtyInput != null) {
            qtyInput.onEnter = () -> confirmQuantityPicker(ui, QuantityMath.resolveEnterAction(
                    GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown()), toast);
            ui.drawTextInput(fr, qtyInput, x + labelW + 40, inputY, w - labelW - 80, 34);
        }
        drawQuantityStep(ui, right - 34, inputY, 1, fluid, mx, my);

        int[] presets = fluid ? QuantityMath.FLUID_QUICK_PRESETS : QuantityMath.QUICK_PRESETS;
        QuantityExpression.Result result = quantityResult(fluid);
        int amount = result.amount();
        String preview = result.valid() ? "= " + amount + (fluid ? " mB" : "") : quantityError(result.error(), fluid);
        small.draw(preview, x, inputY + 39, result.valid() ? pal.trmAccentText() : pal.trmWarn());
        String example = RtsI18n.zhEn("例 ", "e.g. ") + (fluid ? "(2 + 4) × 1000" : "(64 + 8) × 2");
        if (qtyInput != null && qtyInput.allSelected && small.width(preview) + small.width(example) + 12 < w) {
            small.draw(example, right - small.width(example), inputY + 39, pal.muted);
        }
        for (int i = 0; i < presets.length; i++) {
            int preset = presets[i];
            int left = x + i * (w + 5) / presets.length;
            int next = x + (i + 1) * (w + 5) / presets.length;
            if (ui.drawIconTextButton(left, inputY + 63, next - left - 5, 27, null,
                    QuantityMath.formatPresetChip(preset, fluid), amount == preset ? "on" : "ghost", mx, my,
                    () -> {
                        setQuantity(preset);
                        if (qtyInput != null) ui.setFocusedInputId(qtyInput.id);
                    }, null) && fluid) {
                ui.deferTooltip(preset + " mB", RtsI18n.zhEn("1 桶 = 1000 mB", "1 bucket = 1000 mB"), mx, my);
            }
        }

        if (qtyLastRecipe != null && sh >= 280) {
            int routeY = inputY + 100;
            String saved = RtsI18n.zhEn("上次使用  ", "Last used  ") + RtsI18n.pinSummary(qtyLastRecipe);
            small.draw(small.trim(saved, w - 36), x, routeY + 5, pal.muted);
            boolean savedPattern = qtyLastRecipe.equals(ProductionQueue.get().patternFor(qtyKey));
            if (ui.drawIconButton(right - 26, routeY, 26, 26, RtsIcons.Icon.PIN, savedPattern ? "on" : "text",
                    mx, my, savedPattern ? null : () -> {
                        boolean ok = ProductionQueue.get().savePattern(qtyKey, qtyLastRecipe);
                        if (ok) {
                            qtyPinnedMachineId = "";
                            RtsUiApi.crafting().requestQueuePreview();
                            if (qtyOnMutated != null) qtyOnMutated.run();
                        }
                        if (toast != null) toast.accept(ok ? RtsI18n.zhEn("已保存样板", "Pattern saved")
                                : RtsI18n.zhEn("未能保存样板，请检查配方", "Could not save pattern. Check the recipe."));
                    })) {
                ui.deferTooltip(savedPattern ? RtsI18n.zhEn("已保存样板", "Pattern saved")
                        : RtsI18n.zhEn("保存样板 · 今后使用这张配方", "Save pattern for future orders"), saved, mx, my);
            }
        }

        int buttonY = sy + sh - 48;
        var plan = planForAmount(result.valid() ? amount : 0);
        if (result.valid() && sh >= 238) {
            String detail = quantityPreview != null && quantityPreview.isCompletedExceptionally()
                    ? RtsI18n.zhEn("暂时无法试算，开工时会重新核对", "Preview unavailable, rechecking on start")
                    : previewSummary(plan);
            small.draw(small.trim(detail, w), x, buttonY - 27, plan == null ? pal.muted : plan.success ? pal.trmOk() : pal.trmWarn());
            if (mx >= x && mx < right && my >= buttonY - 30 && my < buttonY) ui.deferTooltip(detail, mx, my);
        }
        boolean busy = TaskManager.get().terminalBusy();
        int primary = Math.min(164, (w - 44) / 2);
        int secondary = w - primary - 50;
        boolean showQueueOnly = moreQuantityActions;
        var secondaryAction = showQueueOnly ? QuantityMath.ConfirmAction.QUEUE_ONLY
                : reviewQuantity == null ? QuantityMath.ConfirmAction.EDIT_WITH_AUTO : QuantityMath.ConfirmAction.OPEN_RECIPE_TREE;
        String secondaryLabel = showQueueOnly ? RtsI18n.zhEn("仅入队", "Queue only")
                : reviewQuantity == null ? RtsI18n.zhEn("更改配方", "Recipe") : RtsI18n.zhEn("查看用料", "Details");
        if (ui.drawButton(fr, x, buttonY, secondary, 34, secondaryLabel, "ghost", mx, my,
                () -> confirmQuantityPicker(ui, secondaryAction, toast))) {
            ui.deferTooltip(secondaryLabel, showQueueOnly ? "Ctrl + Enter" : reviewQuantity != null
                    ? "Enter" : RtsI18n.zhEn("自动补全其他步骤 · Enter 逐层手选", "Auto-fill other steps · Enter for manual selection"), mx, my);
        }
        ui.icon(x + secondary + 7, buttonY, 34, RtsIcons.Icon.MORE, showQueueOnly ? "on" : "text",
                RtsI18n.zhEn("更多 · 仅入队，暂不启动", "More · Queue without starting"), mx, my,
                () -> moreQuantityActions = !moreQuantityActions);
        if (ui.drawIconTextButton(right - primary, buttonY, primary, 34, w >= 320 ? RtsIcons.Icon.PLAY : null,
                busy ? RtsI18n.zhEn("加入队列", "Queue") : RtsI18n.zhEn("开始合成", "Start"),
                result.valid() ? "primary" : "text", mx, my, result.valid()
                        ? () -> confirmQuantityPicker(ui, QuantityMath.ConfirmAction.START_IMMEDIATELY, toast) : null, null)) {
            ui.deferTooltip(busy ? RtsI18n.zhEn("排到现有任务之后", "Craft after queued tasks")
                    : RtsI18n.zhEn("启动前重新核对库存", "Recheck stock and start"), "Shift + Enter", mx, my);
        }
    }

    private void drawQuantityStep(LiquidWidgets ui, int x, int y, int direction, boolean fluid, int mx, int my) {
        int unit = QuantityMath.defaultQuantity(fluid);
        if (ui.drawIconTextButton(x, y, 34, 34, direction < 0 ? RtsIcons.Icon.MINUS : RtsIcons.Icon.PLUS,
                "", "ghost", mx, my, () -> {
                    if (qtyInput != null) ui.setFocusedInputId(qtyInput.id);
                    adjustQuantity(QuantityMath.wheelStepDelta(direction,
                            GuiScreen.isShiftKeyDown(), GuiScreen.isCtrlKeyDown(), fluid), fluid);
                }, () -> adjustQuantity(direction * 16 * unit, fluid))) {
            String sign = direction < 0 ? "−" : "+";
            ui.deferTooltip(RtsI18n.zhEn("点击或滚轮 ", "Click or scroll  ") + sign + unit + (fluid ? " mB" : ""),
                    "Shift " + sign + 8 * unit + "    Ctrl " + sign + 64 * unit
                            + RtsI18n.zhEn("    右键 ", "    Right click ") + sign + 16 * unit, mx, my);
        }
    }

    private void adjustQuantity(int delta, boolean fluid) {
        QuantityExpression.Result result = quantityResult(fluid);
        if (result.valid()) setQuantity(QuantityMath.stepQuantity(result.amount(), delta, fluid));
    }

    private void setQuantity(int amount) {
        if (qtyInput == null) return;
        String value = Integer.toString(amount);
        qtyInput.commitEdit(new LiquidWidgets.TextEditPolicy.EditState(value, value.length(), false));
    }

    private void renderSettingsSheet(LiquidWidgets ui, int x, int y, int w, int h, int mx, int my, Consumer<String> toast) {
        int contentH = automationSettings ? 182 : (RtsConfig.showHud ? 348 : 202);
        maxScrollPx = Math.max(0, contentH - h);
        scrollPx = Math.min(maxScrollPx, Math.max(0, scrollPx));
        int top = y - scrollPx;
        int bottom = y + h;
        boolean scroll = maxScrollPx > 0;
        int width = scroll ? w - 10 : w;
        ConfigUiApi cfg = RtsUiApi.config();
        ConfigUiApi.RuntimeConfigSnapshot cs = cfg.getSnapshot();
        if (scroll) LiquidGlassRenderer.pushClip(Minecraft.getMinecraft(), x, y, width, h);
        try {
            if (automationSettings) {
                drawAutomation(ui, x, top, width, mx, my, y, bottom, cfg, cs);
            } else {
                drawDisplay(ui, x, top, width, mx, my, y, bottom, cfg, cs, toast);
            }
        } finally {
            if (scroll) LiquidGlassRenderer.popClip();
        }
        if (scroll) ui.drawThinScrollBar(x + w - 6, y, h, scrollPx, h, contentH);
    }

    private void drawDisplay(LiquidWidgets ui, int x, int top, int w, int mx, int my, int clipTop, int clipBot,
                             ConfigUiApi cfg, ConfigUiApi.RuntimeConfigSnapshot cs, Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont heading = RtsTrueTypeFont.bold(13);
        int col = (w - 18) / 2;
        int right = x + w - col;
        int themeW = Math.min(col - 20, 196);
        int themeX = x + w - themeW - 10;
        int themeY = top + 6;
        heading.draw(RtsI18n.zhEn("主题", "Theme"), x + 10, top + 14, pal.ink);
        ui.drawSegmentControl("settings_trm_mode", themeX, themeY, themeW, 32,
                new String[]{ RtsI18n.zhEn("浅色", "Light"), RtsI18n.zhEn("深色", "Dark") },
                new RtsIcons.Icon[]{ RtsIcons.Icon.SUN, RtsIcons.Icon.MOON }, RtsTheme.active().base.dark ? 1 : 0,
                mx, my, themeY >= clipTop && themeY + 32 <= clipBot ? idx -> {
                    RtsTheme.select(idx == 0 ? "trm-light" : "trm-dark");
                    LiquidGlassRenderer.triggerThemeWave(themeX + themeW / 2, themeY + 16, RtsTheme.active().base.accent);
                } : null);
        drawSwitchRow(ui, x, top + 48, col, RtsI18n.zhEn("显示 NEI 侧栏", "NEI sidebars"),
                RtsConfig.uiShowNeiSidebars, mx, my, clipTop, clipBot, () -> {
                    RtsConfig.uiShowNeiSidebars = !RtsConfig.uiShowNeiSidebars;
                    RtsConfig.save();
                });
        drawSwitchRow(ui, right, top + 48, col, RtsI18n.zhEn("显示寻路路线", "Show path"),
                cs.renderPath, mx, my, clipTop, clipBot, () -> cfg.setRenderPath(!cs.renderPath));
        drawSettingSlider(ui, "ui_cmd_width", x + 10, top + 92, w - 20,
                RtsI18n.zhEn("指挥台宽度（左右 NEI 自动缩放）", "Commander width (NEI auto-scales)"),
                RtsConfig.uiCommanderWidthPercent + "%",
                CommanderLayout.MIN_WIDTH_PERCENT, CommanderLayout.MAX_WIDTH_PERCENT,
                CommanderLayout.clampWidthPercent(RtsConfig.uiCommanderWidthPercent),
                clipTop, clipBot, v -> {
                    int next = CommanderLayout.clampWidthPercent((int) Math.round(v));
                    if (next != RtsConfig.uiCommanderWidthPercent) {
                        RtsConfig.uiCommanderWidthPercent = next;
                        RtsConfig.save();
                    }
                });
        LiquidGlassRenderer.drawRoundedRect(x + 10, top + 144, w - 20, 1, 0, pal.trmHairline());

        String hud = RtsI18n.zhEn("显示灵动岛", "Show HUD");
        if (drawSwitchRow(ui, x, top + 156, col, hud, cs.showHud, mx, my, clipTop, clipBot,
                () -> cfg.setShowHud(!cs.showHud))) {
            String key = com.gtnhrts.client.RtsKeyHandler.toggleHudKeyLabel();
            String link = MuoniumIslandBridge.isMuoniumIslandActive() ? RtsI18n.zhEn("已连接 MuoniumPlayer", "Linked to MuoniumPlayer")
                    : MuoniumIslandBridge.isMuoniumLoaded() ? RtsI18n.zhEn("已检测到 MuoniumPlayer", "MuoniumPlayer detected") : "";
            ui.deferTooltip(hud + "  [" + key + "]", link, mx, my);
        }
        if (!cs.showHud) return;
        int noticeY = top + 160;
        if (noticeY >= clipTop && noticeY + 28 <= clipBot && ui.drawIconButton(x + w - 40, noticeY, 28, 28,
                RtsIcons.Icon.SEND, "text", mx, my, () -> {
                    String msg = RtsI18n.zhEn("灵动岛测试通知", "HUD test notification");
                    MuoniumIslandBridge.publishNotice("GTNH-RTS", msg, "ok");
                    toast.accept(msg);
                })) {
            ui.deferTooltip(RtsI18n.zhEn("发送灵动岛测试通知", "Send a test notification"), mx, my);
        }

        int styleY = top + 202;
        int[] styles = { RtsDynamicIsland.STYLE_LIQUID_GLASS, RtsDynamicIsland.STYLE_PILL,
                RtsDynamicIsland.STYLE_COMPACT, RtsDynamicIsland.STYLE_BOUNCE, RtsDynamicIsland.STYLE_MUSIC_CAPSULE };
        String[] labels = { RtsI18n.zhEn("玻璃", "Glass"), RtsI18n.zhEn("经典", "Classic"),
                RtsI18n.zhEn("紧凑", "Compact"), RtsI18n.zhEn("回弹", "Bounce"), RtsI18n.zhEn("音乐", "Music") };
        int active = 0;
        for (int i = 0; i < styles.length; i++) if (RtsConfig.uiIslandStyle == styles[i]) active = i;
        ui.drawSegmentControl("settings_island_style", x + 10, styleY, w - 20, 34, labels, null, active, mx, my,
                styleY >= clipTop && styleY + 34 <= clipBot ? idx -> {
                    MuoniumIslandBridge.syncIslandStyle(styles[idx]);
                    MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("灵动岛样式", "HUD style"),
                            RtsDynamicIsland.styleName(styles[idx]), "info");
                } : null);
        drawSwitchRow(ui, x, top + 250, col, RtsI18n.zhEn("轮播状态和队列", "Rotate status and queue"),
                RtsConfig.uiIslandRotate, mx, my, clipTop, clipBot, () -> {
                    RtsConfig.uiIslandRotate = !RtsConfig.uiIslandRotate;
                    RtsConfig.save();
                });
        drawSwitchRow(ui, right, top + 250, col, RtsI18n.zhEn("显示帧率", "Show FPS"),
                RtsConfig.uiIslandShowFps, mx, my, clipTop, clipBot, () -> {
                    RtsConfig.uiIslandShowFps = !RtsConfig.uiIslandShowFps;
                    RtsConfig.save();
                });
        drawSwitchRow(ui, x, top + 294, col, RtsI18n.zhEn("显示延迟", "Show ping"),
                RtsConfig.uiIslandShowPing, mx, my, clipTop, clipBot, () -> {
                    RtsConfig.uiIslandShowPing = !RtsConfig.uiIslandShowPing;
                    RtsConfig.save();
                });
        drawSwitchRow(ui, right, top + 294, col, RtsI18n.zhEn("显示时钟", "Show clock"),
                RtsConfig.uiIslandShowClock, mx, my, clipTop, clipBot, () -> {
                    RtsConfig.uiIslandShowClock = !RtsConfig.uiIslandShowClock;
                    RtsConfig.save();
                });
    }

    private void drawAutomation(LiquidWidgets ui, int x, int top, int w, int mx, int my, int clipTop, int clipBot,
                                ConfigUiApi cfg, ConfigUiApi.RuntimeConfigSnapshot cs) {
        int row = top + 4;
        drawSwitchRow(ui, x, row, w, RtsI18n.zhEn("寻路时疾跑", "Sprint while moving"),
                cs.allowSprint, mx, my, clipTop, clipBot, () -> cfg.setAllowSprint(!cs.allowSprint));
        drawSwitchRow(ui, x, row + 44, w, RtsI18n.zhEn("允许自动起飞", "Auto takeoff"),
                cs.autoTakeoff, mx, my, clipTop, clipBot, () -> cfg.setAutoTakeoff(!cs.autoTakeoff));
        drawSwitchRow(ui, x, row + 88, w, RtsI18n.zhEn("允许自动转动视角", "Allow camera control"),
                cs.automationCamera, mx, my, clipTop, clipBot, () -> cfg.setAutomationCamera(!cs.automationCamera));
        drawSwitchRow(ui, x, row + 132, w, RtsI18n.zhEn("显示工作区边界", "Show work area boundaries"),
                RtsConfig.showAccessOverlay, mx, my, clipTop, clipBot, () -> {
                    RtsConfig.showAccessOverlay = !RtsConfig.showAccessOverlay;
                    RtsConfig.save();
                });
    }

    private void drawSettingSlider(LiquidWidgets ui, String id, int x, int y, int w, String title, String value,
                                   int min, int max, int current, int clipTop, int clipBot, DoubleConsumer change) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont font = RtsTrueTypeFont.regular(12.5f);
        int valueW = (int) Math.ceil(font.width(value));
        font.draw(font.trim(title, w - valueW - 6), x, y, pal.ink);
        font.draw(value, x + w - valueW, y, pal.trmAccentText());
        ui.drawSlider(id, x, y + 21, w, min, max, current, y >= clipTop && y + 37 <= clipBot ? change : null);
    }

    private boolean drawSwitchRow(LiquidWidgets ui, int x, int y, int w, String label, boolean on,
                                  int mx, int my, int clipTop, int clipBot, Runnable onToggle) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        int hitTop = Math.max(clipTop, y);
        int hitBot = Math.min(clipBot, y + 36);
        boolean hover = mx >= x && mx < x + w && my >= hitTop && my < hitBot;
        if (hover) LiquidGlassRenderer.drawRoundedRect(x, y, w, 36, 7, pal.trmInkHover());
        RtsTrueTypeFont font = RtsTrueTypeFont.regular(12.5f);
        font.draw(font.trim(label, w - 64), x + 10, y + 10, pal.ink);
        if (hover && font.width(label) > w - 64) ui.deferTooltip(label, mx, my);
        if (hitBot > hitTop) ui.addHit(x, hitTop, w, hitBot - hitTop, onToggle);
        ui.drawSwitch(label, x + w - 46, y + 8, on, null);
        return hover;
    }
}
