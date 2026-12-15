package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.ConfigUiApi;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.compat.nei.RtsRecipeButton;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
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

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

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
            String digits = sanitizeInput(raw, fluid);
            int def = defaultQuantity(fluid);
            int max = maxQuantity(fluid);
            if (digits.isEmpty()) return def;
            try {
                long parsed = Long.parseLong(digits);
                if (parsed < MIN_QTY) return MIN_QTY;
                if (parsed > max) return max;
                return (int) parsed;
            } catch (NumberFormatException ignored) {
                return def;
            }
        }

        /** 将当前数量按 {@code delta} 增减并钳制在 {@code [1, 9999]} 范围内。 */
        public static int stepQuantity(String raw, int delta) {
            return stepQuantity(raw, delta, false);
        }

        public static int stepQuantity(String raw, int delta, boolean fluid) {
            int max = maxQuantity(fluid);
            long next = (long) parseQuantity(raw, fluid) + (long) delta;
            if (next < MIN_QTY) return MIN_QTY;
            if (next > max) return max;
            return (int) next;
        }

        /**
         * 数量选择器确认动作：
         * <ul>
         *   <li>{@link #OPEN_RECIPE_TREE}：普通回车 / 主按钮 —— 入队并扫描规划后打开「合成配方树」供玩家检查与切换配方；</li>
         *   <li>{@link #START_IMMEDIATELY}：Shift+回车 / 次按钮 —— 立即启动（或追加排队）自动合成；</li>
         *   <li>{@link #QUEUE_ONLY}：Ctrl+回车 / 第三按钮 —— 仅加入生产队列，不切换当前界面。</li>
         * </ul>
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
    private String settingsTab = "appearance"; // 设置标签页：appearance | mod | island
    private int scrollPx = 0;
    private int maxScrollPx = 0;
    private long lastOpenInitNanos = 0L;

    // 数量选择器模态状态（字段类型零 net.minecraft.* 引用，以便无头单元测试直接实例化）
    private ItemKey qtyKey;
    private Object qtyStackRaw;
    private String qtyDisplayName = "";
    private String qtyPinnedMachineId = "";
    private int qtyAvailableStock = 0;
    private LiquidWidgets.TextInput qtyInput;
    private Runnable qtyOnMutated;

    public boolean isOpen() {
        return activeSheet != Sheet.NONE;
    }

    public boolean isQuantityPickerOpen() {
        return activeSheet == Sheet.QUANTITY_PICKER;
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
        this.qtyOnMutated = onQueueMutated;
        this.qtyAvailableStock = queryStockOnce(key);

        boolean fluid = QuantityMath.isFluidUnit(key);
        String initVal = String.valueOf(QuantityMath.defaultQuantity(fluid));
        String placeholder = fluid
                ? RtsI18n.zhEn("输入流体量 mB (1000=1桶)", "Enter fluid mB (1000 = 1B)")
                : RtsI18n.zhEn("输入数量 (1-9999)", "Enter quantity (1-9999)");
        if (ui != null) {
            ui.closePopup();
            this.qtyInput = ui.registerInput("overlay_qty_input", initVal, placeholder, 10);
            this.qtyInput.imeEnabled = false;
            this.qtyInput.value = initVal;
            this.qtyInput.allSelected = true;
            ui.setFocusedInputId(this.qtyInput.id);
        }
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
        this.activeSheet = Sheet.NONE;
    }

    public void close(LiquidWidgets ui) {
        if (ui != null && qtyInput != null && qtyInput.id.equals(ui.getFocusedInputId())) {
            qtyInput.allSelected = false;
            ui.setFocusedInputId(null);
        }
        this.activeSheet = Sheet.NONE;
    }

    /** 面向无头单元测试的安全打开入口（零 ItemStack / Minecraft / LWJGL 类加载）。 */
    public void openQuantityPickerHeadless(LiquidWidgets ui, ItemKey key, String pinnedMachineId) {
        if (key == null) return;
        this.qtyKey = key;
        this.qtyStackRaw = null;
        this.qtyDisplayName = key.displayName != null ? key.displayName : key.registryId;
        this.qtyPinnedMachineId = pinnedMachineId != null ? pinnedMachineId.trim() : "";
        this.qtyOnMutated = null;
        this.qtyAvailableStock = 0;
        boolean fluid = QuantityMath.isFluidUnit(key);
        String initVal = String.valueOf(QuantityMath.defaultQuantity(fluid));
        String placeholder = fluid
                ? RtsI18n.zhEn("输入流体量 mB (1000=1桶)", "Enter fluid mB (1000 = 1B)")
                : RtsI18n.zhEn("输入数量 (1-9999)", "Enter quantity (1-9999)");
        if (ui != null) {
            ui.closePopup();
            this.qtyInput = ui.registerInput("overlay_qty_input", initVal, placeholder, 10);
            this.qtyInput.imeEnabled = false;
            this.qtyInput.value = initVal;
            this.qtyInput.allSelected = true;
            ui.setFocusedInputId(this.qtyInput.id);
        }
        open(Sheet.QUANTITY_PICKER);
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
        if (keyCode == Keyboard.KEY_BACK || keyCode == Keyboard.KEY_DELETE) {
            if (qtyInput.allSelected) {
                qtyInput.value = "";
                qtyInput.allSelected = false;
            } else if (!qtyInput.value.isEmpty()) {
                qtyInput.value = qtyInput.value.substring(0, qtyInput.value.length() - 1);
            }
            return true;
        }
        if ((ctrlDown && keyCode == Keyboard.KEY_A) || typedChar == 1) {
            qtyInput.allSelected = !qtyInput.value.isEmpty();
            return true;
        }
        boolean fluid = QuantityMath.isFluidUnit(qtyKey);
        if ((ctrlDown && keyCode == Keyboard.KEY_V) || typedChar == 22) {
            try {
                String clip = GuiScreen.getClipboardString();
                String clean = QuantityMath.sanitizeInput(clip, fluid);
                if (!clean.isEmpty()) {
                    qtyInput.value = String.valueOf(QuantityMath.parseQuantity(clean, fluid));
                    qtyInput.allSelected = false;
                }
            } catch (Throwable ignored) {}
            return true;
        }
        if (keyCode == Keyboard.KEY_UP || keyCode == Keyboard.KEY_ADD || typedChar == '+') {
            int step = fluid
                    ? (ctrlDown ? 64000 : (shiftDown ? 8000 : 1000))
                    : (ctrlDown ? 64 : (shiftDown ? 16 : 1));
            qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, step, fluid));
            qtyInput.allSelected = false;
            return true;
        }
        if (keyCode == Keyboard.KEY_DOWN || keyCode == Keyboard.KEY_SUBTRACT || typedChar == '-') {
            int step = fluid
                    ? (ctrlDown ? 64000 : (shiftDown ? 8000 : 1000))
                    : (ctrlDown ? 64 : (shiftDown ? 16 : 1));
            qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, -step, fluid));
            qtyInput.allSelected = false;
            return true;
        }
        char digit = resolveDigitChar(typedChar, keyCode, ctrlDown);
        if (digit != '\0') {
            String base = qtyInput.allSelected ? "" : qtyInput.value;
            qtyInput.allSelected = false;
            String next = QuantityMath.sanitizeInput(base + digit, fluid);
            qtyInput.value = next;
            return true;
        }
        // 在数量选择器打开期间吞掉其余所有按键（屏蔽 NEI 的 R/U/K/O、WASD、1-6 以及 B/G！）
        return true;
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
        int qty = QuantityMath.parseQuantity(qtyInput != null ? qtyInput.value : String.valueOf(QuantityMath.defaultQuantity(fluid)), fluid);
        ItemStack stack = (qtyStackRaw instanceof ItemStack) ? ((ItemStack) qtyStackRaw).copy() : null;
        boolean hasPin = qtyPinnedMachineId != null && !qtyPinnedMachineId.isEmpty();
        String name = (qtyDisplayName == null || qtyDisplayName.isEmpty()) ? qtyKey.displayName : qtyDisplayName;
        String qtyLabel = fluid ? (qty + " mB") : ("×" + qty);
        ProductionQueue.get().clearLastDiagnosticPlan();

        String msg;
        boolean openTree = (effectiveAction == QuantityMath.ConfirmAction.OPEN_RECIPE_TREE);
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
            if (busy) {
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
                        "正在生成 " + name + " " + qtyLabel + " 的配方树（右键节点可切换配方）",
                        "Building Recipe Tree for " + name + " " + qtyLabel + " (right-click a node to choose a recipe)");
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
                qtyInput.value = String.valueOf(
                        QuantityMath.stepQuantityByWheel(qtyInput.value, wheelDelta, shiftDown, ctrlDown, fluid));
                qtyInput.allSelected = false;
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
            sw = Math.min(504, Math.max(360, vw - 40));
            sh = 302;
            sx = (vw - sw) / 2;
            sy = Math.max(48, (vh - sh) / 2);
        } else {
            sw = Math.min(760, vw - 60);
            sh = Math.min(520, vh - 80);
            sx = (vw - sw) / 2;
            sy = Math.max(54, (vh - sh) / 2 + 10);
        }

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

        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(16f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);
        int headTextMax = Math.max(120, sw - 76);
        fTitle.draw(fTitle.trim(RtsI18n.zhEn("外观、运行与灵动岛设置", "Appearance, Runtime & Dynamic Island Settings"), headTextMax), sx + 22, sy + 18, pal.ink);
        fSub.draw(fSub.trim(RtsI18n.zhEn(
                "TRM-UI 浅色 / 深色 · 纯原生 GL / Angelica Vulkan Hi-DPI · ESC 或点击空白处关闭",
                "TRM-UI Light / Dark · Native GL / Angelica Vulkan Hi-DPI · ESC or click outside to close"), headTextMax), sx + 22, sy + 39, pal.muted);

        ui.drawIconButton(sx + sw - 42, sy + 18, 30, 30, RtsIcons.Icon.CLOSE, "text", mx, my, new Runnable() {
            @Override public void run() { close(ui); }
        });

        LiquidGlassRenderer.drawRoundedRect(sx + 18, sy + 60, sw - 36, 1, 0.5, pal.trmHairline());

        renderSettingsSheet(ui, sx + 22, sy + 72, sw - 44, sh - 92, mx, my, toast);
        if (trackFirst) {
            UiPerfTracker.recordFirstOpen("SettingsModal", lastOpenInitNanos, System.nanoTime() - t0);
        }
    }

    private void renderQuantityPickerBody(FontRenderer fr, final LiquidWidgets ui, int sx, int sy, int sw, int sh,
                                          int mx, int my, final Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        LiquidGlassRenderer.drawSheetGlassSurface(sx, sy, sw, sh, 16, pal.trmSurface());

        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(15.5f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.0f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.0f);

        final boolean fluid = QuantityMath.isFluidUnit(qtyKey);
        boolean hasPin = qtyPinnedMachineId != null && !qtyPinnedMachineId.isEmpty();
        int pad = 20;
        int innerW = sw - pad * 2;
        String title = fluid
                ? (hasPin
                        ? RtsI18n.zhEn("选择流体产量 (mB) · 已锁定配方", "Select Fluid Amount (mB) · Pinned")
                        : RtsI18n.zhEn("选择流体产量 (mB · 1000=1桶)", "Select Fluid Amount (mB · 1000 = 1B)"))
                : (hasPin
                        ? RtsI18n.zhEn("选择生产数量 · 已锁定配方", "Select Quantity · Recipe Pinned")
                        : RtsI18n.zhEn("选择生产数量", "Select Production Quantity"));
        fTitle.draw(fTitle.trim(title, innerW - 36), sx + pad, sy + 16, pal.ink);
        String subHint = fluid
                ? RtsI18n.zhEn("滚轮调数 (±1000 / Shift±8000 / Ctrl±64000 mB) · Enter 进配方树 · Shift+Enter 直接合成",
                        "Wheel (±1k / Shift±8k / Ctrl±64k mB) · Enter Recipe Tree · Shift+Enter Craft Now")
                : RtsI18n.zhEn("滚轮调数 (±1 / Shift±8 / Ctrl±64) · Enter 进配方树选配方 · Shift+Enter 直接合成",
                        "Wheel (±1 / Shift±8 / Ctrl±64) · Enter Recipe Tree · Shift+Enter Craft Now");
        fSub.draw(fSub.trim(subHint, innerW - 36), sx + pad, sy + 37, pal.muted);
        ui.drawIconButton(sx + sw - 42, sy + 15, 28, 28, RtsIcons.Icon.CLOSE, "text", mx, my, new Runnable() {
            @Override public void run() { close(ui); }
        });
        LiquidGlassRenderer.drawRoundedRect(sx + pad, sy + 56, innerW, 1, 0.5, pal.trmHairline());

        // 1. 真实 3D 物品图标 + 物品名称 + 实时仓储库存
        int itemY = sy + 66;
        ui.drawRow(sx + pad, itemY, innerW, 54, false, false);
        int iconBoxX = sx + pad + 10;
        int iconBoxY = itemY + 9;
        LiquidGlassRenderer.drawRoundedRect(iconBoxX, iconBoxY, 36, 36, 8.0, pal.trmSurface());
        if (qtyStackRaw instanceof ItemStack) {
            Minecraft mc = null;
            try { mc = Minecraft.getMinecraft(); } catch (Throwable ignored) {}
            if (mc != null && fr != null) {
                LiquidWidgets.drawItemStack(mc, fr, (ItemStack) qtyStackRaw, iconBoxX + 6, iconBoxY + 6);
            }
        }
        int textX = iconBoxX + 46;
        int textMaxW = Math.max(80, (sx + pad + innerW - 12) - textX);
        String dispName = qtyDisplayName.isEmpty() && qtyKey != null ? qtyKey.displayName : qtyDisplayName;
        fBold.draw(fBold.trim(dispName, textMaxW), textX, itemY + 9, pal.ink);
        String stockVal = fluid ? (qtyAvailableStock + " mB") : String.valueOf(qtyAvailableStock);
        String stockSub = RtsI18n.zhEn("当前可用库存：" + stockVal, "Available Stock: " + stockVal);
        if (hasPin) {
            stockSub += RtsI18n.zhEn(" · 锁定：", " · Pinned: ") + RtsI18n.pinSummary(qtyPinnedMachineId);
        }
        fSub.draw(fSub.trim(stockSub, textMaxW), textX, itemY + 29, pal.muted);

        // 2. 减号步进按钮 (−) + 自动聚焦数值输入框 + 加号步进按钮 (+)
        int inY = itemY + 66;
        int stepBtnW = 38;
        int inGap = 8;
        int inW = Math.max(100, innerW - stepBtnW * 2 - inGap * 2);
        ui.drawIconTextButton(sx + pad, inY, stepBtnW, 36, null, "−", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                int delta = fluid
                        ? (GuiScreen.isCtrlKeyDown() ? -64000 : (GuiScreen.isShiftKeyDown() ? -8000 : -1000))
                        : (GuiScreen.isCtrlKeyDown() ? -64 : (GuiScreen.isShiftKeyDown() ? -8 : -1));
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, delta, fluid));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, fluid ? -16000 : -16, fluid));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        });
        if (qtyInput != null) {
            qtyInput.placeholder = fluid
                    ? RtsI18n.zhEn("输入流体量 mB (1000=1桶)", "Enter fluid mB (1000 = 1B)")
                    : RtsI18n.zhEn("输入数量 (1-9999)", "Enter quantity (1-9999)");
            qtyInput.onEnter = new Runnable() {
                @Override
                public void run() {
                    boolean shift = false;
                    boolean ctrl = false;
                    try {
                        shift = GuiScreen.isShiftKeyDown();
                        ctrl = GuiScreen.isCtrlKeyDown();
                    } catch (Throwable ignored) {}
                    confirmQuantityPicker(ui, QuantityMath.resolveEnterAction(shift, ctrl), toast);
                }
            };
            ui.drawTextInputWithIcon(qtyInput, sx + pad + stepBtnW + inGap, inY, inW, 36, RtsIcons.Icon.CRAFTING);
        }
        ui.drawIconTextButton(sx + pad + stepBtnW + inGap + inW + inGap, inY, stepBtnW, 36, null, "+", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                int delta = fluid
                        ? (GuiScreen.isCtrlKeyDown() ? 64000 : (GuiScreen.isShiftKeyDown() ? 8000 : 1000))
                        : (GuiScreen.isCtrlKeyDown() ? 64 : (GuiScreen.isShiftKeyDown() ? 8 : 1));
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, delta, fluid));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, fluid ? 16000 : 16, fluid));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        });

        // 3. 7 个快捷数量预设胶囊（物品为 1..256，流体为 1B..64B）
        int chipY = inY + 48;
        int[] presets = fluid ? QuantityMath.FLUID_QUICK_PRESETS : QuantityMath.QUICK_PRESETS;
        int curQty = QuantityMath.parseQuantity(
                qtyInput != null ? qtyInput.value : String.valueOf(QuantityMath.defaultQuantity(fluid)), fluid);
        int chipGap = 6;
        int nChips = presets.length;
        int chipW = Math.max(36, (innerW - chipGap * (nChips - 1)) / nChips);
        int cx = sx + pad;
        for (int i = 0; i < nChips; i++) {
            final int preset = presets[i];
            int wThis = (i == nChips - 1) ? (sx + pad + innerW - cx) : chipW;
            String chipLbl = QuantityMath.formatPresetChip(preset, fluid);
            ui.drawIconTextButton(cx, chipY, wThis, 30, null, chipLbl,
                    curQty == preset ? "on" : "ghost", mx, my, new Runnable() {
                        @Override
                        public void run() {
                            if (qtyInput != null) {
                                qtyInput.value = String.valueOf(preset);
                                qtyInput.allSelected = false;
                                ui.setFocusedInputId(qtyInput.id);
                            }
                        }
                    }, null);
            cx += wThis + chipGap;
        }

        if (!ProductionQueue.get().getSuccessfulRoute(qtyKey).isEmpty()) {
            int routeY = chipY + 34;
            int forgetW = 100;
            String lastRecipe = ProductionQueue.get().getSuccessfulRoute(qtyKey).get(qtyKey.canonicalKey());
            String saved = RtsI18n.zhEn("上次成功：", "Last successful: ") + RtsI18n.pinSummary(lastRecipe);
            fSub.draw(fSub.trim(saved, innerW - forgetW - 8), sx + pad, routeY + 6, pal.ink);
            if (ui.drawIconTextButton(sx + sw - pad - forgetW, routeY, forgetW, 24, null,
                    RtsI18n.zhEn("钉选这张配方", "Pin recipe"), "ghost", mx, my, () -> {
                        RtsUiApi.crafting().pinRecipe(qtyKey, lastRecipe);
                        qtyPinnedMachineId = lastRecipe;
                        if (qtyOnMutated != null) qtyOnMutated.run();
                    }, null)) {
                ui.deferTooltip(RtsI18n.zhEn("将上次成功的成品配方设为 RTS 钉选。", "Pin the last successful recipe for this item."), mx, my);
            }
        }

        // 4. Footer Actions: 进配方树选配方 (Enter) | 直接合成 (Shift+Enter) | 仅入队 (Ctrl+Enter) | 取消 (Esc)
        int btnY = sy + sh - 52;
        int bGap = 6;
        int cancelW = Math.max(66, Math.min(82, innerW * 17 / 100));
        int queueOnlyW = Math.max(68, Math.min(84, innerW * 18 / 100));
        int craftNowW = Math.max(88, Math.min(110, innerW * 24 / 100));
        int openTreeW = Math.max(112, innerW - cancelW - queueOnlyW - craftNowW - bGap * 3);
        String treeBtnLabel = RtsI18n.zhEn("进配方树 (Enter)", "Recipe Tree (Enter)");
        String craftBtnLabel = TaskManager.get().isAutoControlActive()
                ? RtsI18n.zhEn("追加排队", "Enqueue")
                : RtsI18n.zhEn("直接合成", "Craft Now");
        int bx = sx + pad;
        ui.drawIconTextButton(bx, btnY, openTreeW, 34, RtsIcons.Icon.CRAFTING, treeBtnLabel, "primary", mx, my, new Runnable() {
            @Override public void run() { confirmQuantityPicker(ui, QuantityMath.ConfirmAction.OPEN_RECIPE_TREE, toast); }
        }, null);
        bx += openTreeW + bGap;
        ui.drawIconTextButton(bx, btnY, craftNowW, 34, RtsIcons.Icon.PLAY, craftBtnLabel, "on", mx, my, new Runnable() {
            @Override public void run() { confirmQuantityPicker(ui, QuantityMath.ConfirmAction.START_IMMEDIATELY, toast); }
        }, null);
        bx += craftNowW + bGap;
        ui.drawIconTextButton(bx, btnY, queueOnlyW, 34, RtsIcons.Icon.PLUS,
                RtsI18n.zhEn("仅入队", "Queue"), "ghost", mx, my, new Runnable() {
            @Override public void run() { confirmQuantityPicker(ui, QuantityMath.ConfirmAction.QUEUE_ONLY, toast); }
        }, null);
        bx += queueOnlyW + bGap;
        ui.drawIconTextButton(bx, btnY, Math.max(60, (sx + pad + innerW) - bx),
                34, RtsIcons.Icon.CLOSE, RtsI18n.zhEn("取消", "Cancel"), "ghost", mx, my, new Runnable() {
                    @Override public void run() { close(ui); }
                }, null);
    }

    private void renderSettingsSheet(LiquidWidgets ui, int x, int y, int w, int h, int mx, int my, final Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        final String[] stKeys = { "appearance", "mod", "island" };
        String[] stLabels = {
                RtsI18n.zhEn("外观与渲染", "Appearance"),
                RtsI18n.zhEn("模组运行配置", "Runtime Config"),
                RtsI18n.zhEn("灵动岛", "Dynamic Island")
        };
        RtsIcons.Icon[] stIcons = { RtsIcons.Icon.MOON, RtsIcons.Icon.SETTINGS, RtsIcons.Icon.ISLAND_DOT };
        int stIdx = "mod".equals(settingsTab) ? 1 : ("island".equals(settingsTab) ? 2 : 0);
        ui.drawSegmentControl("settings_tabs", x, y, w, 36, stLabels, stIcons, stIdx, mx, my, new IntConsumer() {
            @Override public void accept(int idx) { settingsTab = stKeys[idx]; scrollPx = 0; maxScrollPx = 0; }
        });

        int by = y + 46;
        int bh = Math.max(120, h - 46);
        int contentH;
        if ("appearance".equals(settingsTab)) {
            contentH = 282;
        } else if ("mod".equals(settingsTab)) {
            contentH = 374;
        } else {
            contentH = 298;
        }
        int viewH = Math.max(80, bh - 8);
        maxScrollPx = Math.max(0, contentH - viewH);
        scrollPx = Math.max(0, Math.min(maxScrollPx, scrollPx));
        boolean scrollable = maxScrollPx > 0;
        int cwAvail = scrollable ? (w - 8) : w;

        ui.drawCard(x, by, w, bh, false);

        Minecraft mc = null;
        try { mc = Minecraft.getMinecraft(); } catch (Throwable ignored) {}
        boolean clipped = false;
        if (mc != null && scrollable) {
            LiquidGlassRenderer.pushClip(mc, x + 2, by + 2, w - 4, bh - 4);
            clipped = true;
        }
        int clipTop = by + 2;
        int clipBot = by + bh - 2;
        int bodyBaseY = by - scrollPx;
        try {
            if ("appearance".equals(settingsTab)) {
                int curY = bodyBaseY + 16;

                // Row 1: TRM Light / Dark Segmented Toggle (ONLY TRM 浅色 & TRM 深色!)
                ui.drawRow(x + 16, curY, cwAvail - 32, 58, false, false);
                final String[] modeIds = { "trm-light", "trm-dark" };
                String[] modeLbls = { RtsI18n.zhEn("TRM 浅色", "TRM Light"), RtsI18n.zhEn("TRM 深色", "TRM Dark") };
                RtsIcons.Icon[] modeIcons = { RtsIcons.Icon.SUN, RtsIcons.Icon.MOON };
                int activeMode = RtsTheme.active().base.dark ? 1 : 0;
                final int segW = Math.min(188, Math.max(148, (cwAvail - 48) / 3));
                final int segX = x + cwAvail - 28 - segW;
                final int segY = curY + 13;
                int r1TextMax = Math.max(80, segX - (x + 30) - 10);
                fBold.draw(fBold.trim(RtsI18n.zhEn("TRM-UI 主题模式", "TRM-UI Theme Mode"), r1TextMax), x + 30, curY + 11, pal.ink);
                fSub.draw(fSub.trim(RtsI18n.zhEn(
                        "仅保留 TRM 浅色 (#f4f6f8 / #ffffff) 与 TRM 深色 (#171b22 / #1f242d)",
                        "Clean TRM Light (#f4f6f8 / #ffffff) and TRM Dark (#171b22 / #1f242d) palettes"), r1TextMax), x + 30, curY + 32, pal.muted);
                boolean segInteractive = segY >= clipTop && segY + 32 <= clipBot;
                ui.drawSegmentControl("settings_trm_mode", segX, segY, segW, 32, modeLbls, modeIcons, activeMode,
                        segInteractive ? mx : -9999, segInteractive ? my : -9999,
                        segInteractive ? new IntConsumer() {
                            @Override
                            public void accept(int idx) {
                                RtsTheme.select(modeIds[idx]);
                                RtsTheme.ThemeDef td = RtsTheme.active();
                                LiquidGlassRenderer.triggerThemeWave(segX + segW / 2, segY + 16, td.base.accent);
                                toast.accept(RtsI18n.zhEn("已切换主题：" + td.shortName,
                                        "Theme switched: " + (td.base.dark ? "TRM Dark" : "TRM Light")));
                            }
                        } : null);
                curY += 68;

                // 第 2 行：NEI 双侧栏联动显隐开关
                int neiHitTop = Math.max(clipTop, curY);
                int neiHitBot = Math.min(clipBot, curY + 52);
                boolean neiVisible = neiHitBot > neiHitTop;
                boolean neiHov = neiVisible && mx >= x + 16 && mx < x + cwAvail - 16 && my >= neiHitTop && my < neiHitBot;
                ui.drawRow(x + 16, curY, cwAvail - 32, 52, false, neiHov);
                int r2TextMax = Math.max(80, cwAvail - 108);
                fBold.draw(fBold.trim(RtsI18n.zhEn("NEI 双侧停靠栏兼容", "NEI Dual Sidebars"), r2TextMax), x + 30, curY + 9, pal.ink);
                fSub.draw(fSub.trim(RtsI18n.zhEn(
                        "在控制台两侧保留 GTNH 2.9.0 NEI 书签、物品栏与底部搜索框",
                        "Keep GTNH NEI Bookmarks, Item Grid, and Search Bar docked alongside RTS"), r2TextMax), x + 30, curY + 28, pal.muted);
                if (neiVisible) {
                    ui.addHit(x + 16, neiHitTop, cwAvail - 32, neiHitBot - neiHitTop, new Runnable() {
                        @Override
                        public void run() {
                            RtsConfig.uiShowNeiSidebars = !RtsConfig.uiShowNeiSidebars;
                            RtsConfig.save();
                            toast.accept(RtsConfig.uiShowNeiSidebars
                                    ? RtsI18n.zhEn("已开启 NEI 双侧停靠栏", "Enabled NEI Dual Sidebars")
                                    : RtsI18n.zhEn("已隐藏 NEI 侧栏（宽屏居中）", "Hidden NEI Sidebars (Widescreen Center)"));
                        }
                    });
                }
                ui.drawSwitch("settings_nei_sidebars", x + cwAvail - 70, curY + 16, RtsConfig.uiShowNeiSidebars, null);
                curY += 64;

                // 第 3 行：纯原生 GL / Vulkan 渲染后端状态信息卡片
                String backendChip = RtsI18n.zhEn("Vulkan & OpenGL 原生", "Vulkan & OpenGL Native");
                int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(backendChip)) + 16;
                fBold.draw(fBold.trim(RtsI18n.zhEn("渲染引擎与后端兼容性", "Renderer & Backend Compatibility"), Math.max(80, cwAvail - 44 - chipW)), x + 16, curY, pal.ink);
                ui.drawChip(null, x + cwAvail - 16 - chipW, curY - 2, backendChip, "ok");
                fSub.draw(fSub.trim(RtsI18n.zhEn(
                        "零外部原生库依赖 · 2x Hi-DPI 矢量圆角与字形图集 · 全分辨率抗锯齿",
                        "Zero external native DLLs · 2x Hi-DPI SDF rounded vectors & glyph atlas"), Math.max(100, cwAvail - 32)), x + 16, curY + 20, pal.muted);

                int cardY = curY + 42;
                int gap = 10;
                int cw = (cwAvail - 32 - gap * 2) / 3;
                String[][] infos = {
                        { RtsI18n.zhEn("当前 GPU 后端", "GPU Backend"), AngelicaHudHook.getBackendName(), AngelicaHudHook.isPostHudHooked() ? "Angelica POST_HUD" : "Forge Overlay" },
                        { RtsI18n.zhEn("图形管线", "Graphics Pipeline"), RtsI18n.zhEn("纯原生 GL / Vulkan", "Pure Native GL / Vulkan"), RtsI18n.zhEn("零外部 DLL 伴生包", "Zero external DLLs") },
                        { RtsI18n.zhEn("字体与图标", "Fonts & Icons"), RtsI18n.zhEn("2x 超采样图集", "2x Supersampled Atlas"), RtsI18n.zhEn("CJK + 31 矢量图标", "CJK + 31 Vector Icons") }
                };
                for (int i = 0; i < 3; i++) {
                    int cx = x + 16 + i * (cw + gap);
                    ui.drawRow(cx, cardY, cw, 68, false, false);
                    fSub.draw(fSub.trim(infos[i][0], cw - 24), cx + 12, cardY + 9, pal.muted);
                    fBold.draw(fBold.trim(infos[i][1], cw - 24), cx + 12, cardY + 27, pal.ink);
                    fSub.draw(fSub.trim(infos[i][2], cw - 24), cx + 12, cardY + 46, pal.muted);
                }
            } else if ("mod".equals(settingsTab)) {
                final ConfigUiApi cfg = RtsUiApi.config();
                ConfigUiApi.RuntimeConfigSnapshot cs = cfg.getSnapshot();
                int rowY = bodyBaseY + 14;
                int colW = (cwAvail - 44) / 2;

                drawSwitchRow(ui, x + 16, rowY, colW, RtsI18n.zhEn("显示顶部灵动岛 / HUD [", "Show Top Dynamic Island / HUD [") + com.gtnhrts.client.RtsKeyHandler.toggleHudKeyLabel() + "]", cs.showHud, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setShowHud(!cs.showHud); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, RtsI18n.zhEn("在世界中显示寻路路线", "Render Navigation Path in World"), cs.renderPath, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setRenderPath(!cs.renderPath); }
                });
                rowY += 44;

                drawSwitchRow(ui, x + 16, rowY, colW, RtsI18n.zhEn("AE2 无线终端直连拉取方块", "AE2 Wireless Direct Block Fetch"), cs.useAe2DirectPickBlock, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setUseAe2DirectPickBlock(!cs.useAe2DirectPickBlock); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, RtsI18n.zhEn("StructureLib 多方块全息自建", "StructureLib Multiblock Auto-Build"), cs.useStructureLibAutoBuild, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setUseStructureLibAutoBuild(!cs.useStructureLibAutoBuild); }
                });
                rowY += 44;

                drawSwitchRow(ui, x + 16, rowY, colW, RtsI18n.zhEn("安全拆除避开 3×3 范围工具", "Avoid 3×3 AoE Tools on Demolish"), cs.avoidAoEToolsForDemolition, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAvoidAoEToolsForDemolition(!cs.avoidAoEToolsForDemolition); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, RtsI18n.zhEn("允许寻路时疾跑加速", "Allow Sprinting During Pathing"), cs.allowSprint, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAllowSprint(!cs.allowSprint); }
                });
                rowY += 44;

                drawSwitchRow(ui, x + 16, rowY, colW, RtsI18n.zhEn("允许寻路放置垫脚方块", "Allow Pathing Block Placement"), cs.allowPathPlaceBlocks, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAllowPathPlaceBlocks(!cs.allowPathPlaceBlocks); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, RtsI18n.zhEn("允许寻路破坏方块开路", "Allow Pathing Block Breaking"), cs.allowPathBreakBlocks, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAllowPathBreakBlocks(!cs.allowPathBreakBlocks); }
                });
                rowY += 44;
                drawSwitchRow(ui, x + 16, rowY, colW, RtsI18n.zhEn("寻路时自动起飞", "Take off when navigating"),
                        cs.autoTakeoff, mx, my, clipTop, clipBot, () -> cfg.setAutoTakeoff(!cs.autoTakeoff));
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, RtsI18n.zhEn("允许自动化接管视角", "Allow automation camera control"),
                        cs.automationCamera, mx, my, clipTop, clipBot, () -> cfg.setAutomationCamera(!cs.automationCamera));
                rowY += 54;

                boolean sl1In = (rowY + 20 >= clipTop + 8) && (rowY + 36 <= clipBot - 8);
                fReg.draw(fReg.trim(RtsI18n.zhEn("周围站点扫描半径：" + cs.stationScanRadius + " 格", "Station Scan Radius: " + cs.stationScanRadius + "m"), colW), x + 16, rowY, pal.ink);
                ui.drawSlider("c_scan", x + 16, rowY + 20, colW, 8, 256, cs.stationScanRadius, sl1In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setStationScanRadius((int) Math.round(v)); }
                } : null);
                fReg.draw(fReg.trim(RtsI18n.zhEn("窗口点击节流间隔：" + cs.clickCooldownTicks + " tick", "Container Click Cooldown: " + cs.clickCooldownTicks + "t"), colW), x + 28 + colW, rowY, pal.ink);
                ui.drawSlider("c_par", x + 28 + colW, rowY + 20, colW, 0, 10, cs.clickCooldownTicks, sl1In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setClickCooldownTicks((int) Math.round(v)); }
                } : null);
                rowY += 56;

                boolean sl2In = (rowY + 20 >= clipTop + 8) && (rowY + 36 <= clipBot - 8);
                fReg.draw(fReg.trim(RtsI18n.zhEn("GT 工具最低保留耐久：" + cs.toolMinDurability, "Min Reserved GT Tool Durability: " + cs.toolMinDurability), colW), x + 16, rowY, pal.ink);
                ui.drawSlider("c_path", x + 16, rowY + 20, colW, 0, 100, cs.toolMinDurability, sl2In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setToolMinDurability((int) Math.round(v)); }
                } : null);
                fReg.draw(fReg.trim(RtsI18n.zhEn("单机等待超时：" + (cs.machineWaitTimeoutTicks / 20) + " 秒", "Machine Wait Timeout: " + (cs.machineWaitTimeoutTicks / 20) + "s"), colW), x + 28 + colW, rowY, pal.ink);
                ui.drawSlider("c_time", x + 28 + colW, rowY + 20, colW, 200, 24000, cs.machineWaitTimeoutTicks, sl2In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setMachineWaitTimeoutTicks((int) Math.round(v)); }
                } : null);
            } else {
                boolean mu = MuoniumIslandBridge.isMuoniumLoaded();
                boolean muActive = MuoniumIslandBridge.isMuoniumIslandActive();
                String muChip = muActive
                        ? RtsI18n.zhEn("三态已联动", "3-Way Linked")
                        : (mu ? RtsI18n.zhEn("已检测到联动", "Link Detected") : RtsI18n.zhEn("独立运行", "Standalone"));
                int muChipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(muChip)) + 16;
                fBold.draw(fBold.trim(RtsI18n.zhEn("顶部灵动岛控制（纯原生 GL / Vulkan 渲染）", "Top Dynamic Island (Native GL / Vulkan)"), Math.max(100, cwAvail - 48 - muChipW)), x + 18, bodyBaseY + 16, pal.ink);
                ui.drawChip(null, x + cwAvail - 18 - muChipW, bodyBaseY + 13, muChip, muActive ? "ok" : "accent");

                String islandSub = mu
                        ? RtsI18n.zhEn("已检测到 MuoniumPlayer：自动并入三态轮播（状态 → 音乐 → RTS队列）。",
                                "MuoniumPlayer detected: automatically joined 3-state rotation (Status → Music → RTS Queue).")
                        : RtsI18n.zhEn("关闭控制台或 3D 建造台后自动在屏幕顶部居中显示状态胶囊，左键点击展开控制卡。",
                                "Shows a centered top status capsule outside RTS screens; left-click to expand controls.");
                List<String> subLines = fSub.wrap(islandSub, Math.max(120, cwAvail - 36), 2);
                int subY = bodyBaseY + 39;
                for (String ln : subLines) {
                    fSub.draw(ln, x + 18, subY, pal.muted);
                    subY += 15;
                }

                int iy = Math.max(bodyBaseY + 70, subY + 6);
                fReg.draw(RtsI18n.zhEn("灵动岛胶囊样式：", "Capsule Style:"), x + 18, iy, pal.ink);
                final int[] styles = {
                        RtsDynamicIsland.STYLE_LIQUID_GLASS, RtsDynamicIsland.STYLE_PILL,
                        RtsDynamicIsland.STYLE_COMPACT, RtsDynamicIsland.STYLE_BOUNCE, RtsDynamicIsland.STYLE_MUSIC_CAPSULE
                };
                String[] styleLabels = new String[styles.length];
                int activeStyleIdx = 0;
                for (int i = 0; i < styles.length; i++) {
                    styleLabels[i] = RtsDynamicIsland.styleName(styles[i]);
                    if (RtsConfig.uiIslandStyle == styles[i]) activeStyleIdx = i;
                }
                boolean styIn = (iy + 24 >= clipTop) && (iy + 58 <= clipBot);
                ui.drawSegmentControl("settings_island_style", x + 18, iy + 24, cwAvail - 36, 34, styleLabels, null, activeStyleIdx,
                        styIn ? mx : -9999, styIn ? my : -9999,
                        styIn ? new IntConsumer() {
                            @Override
                            public void accept(int idx) {
                                int sid = styles[idx];
                                MuoniumIslandBridge.syncIslandStyle(sid);
                                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("灵动岛样式", "Island Style"), RtsDynamicIsland.styleName(sid), "info");
                                toast.accept(RtsI18n.zhEn("已切换灵动岛样式：", "Switched Island style: ") + RtsDynamicIsland.styleName(sid));
                            }
                        } : null);

                iy += 74;
                int colW = (cwAvail - 52) / 2;
                drawSwitchRow(ui, x + 18, iy, colW, RtsI18n.zhEn("自动轮播状态 / RTS 队列", "Auto-Rotate Status / RTS Queue"), RtsConfig.uiIslandRotate, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandRotate = !RtsConfig.uiIslandRotate; RtsConfig.save(); }
                });
                drawSwitchRow(ui, x + 34 + colW, iy, colW, RtsI18n.zhEn("显示实时 FPS", "Show Live FPS"), RtsConfig.uiIslandShowFps, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandShowFps = !RtsConfig.uiIslandShowFps; RtsConfig.save(); }
                });
                iy += 46;
                drawSwitchRow(ui, x + 18, iy, colW, RtsI18n.zhEn("显示服务器延迟 Ping", "Show Server Ping"), RtsConfig.uiIslandShowPing, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandShowPing = !RtsConfig.uiIslandShowPing; RtsConfig.save(); }
                });
                drawSwitchRow(ui, x + 34 + colW, iy, colW, RtsI18n.zhEn("显示当前时钟", "Show Clock"), RtsConfig.uiIslandShowClock, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandShowClock = !RtsConfig.uiIslandShowClock; RtsConfig.save(); }
                });

                iy += 54;
                boolean btnIn = (iy >= clipTop) && (iy + 34 <= clipBot);
                ui.drawIconTextButton(x + 18, iy, Math.min(196, cwAvail - 36), 34, RtsIcons.Icon.AI_SPARK,
                        RtsI18n.zhEn("发送灵动岛测试通知", "Send Test Notification"), "primary",
                        btnIn ? mx : -9999, btnIn ? my : -9999,
                        btnIn ? new Runnable() {
                            @Override
                            public void run() {
                                MuoniumIslandBridge.publishNotice(RtsI18n.zhEn("GTNH-RTS 灵动岛", "GTNH-RTS Island"),
                                        RtsI18n.zhEn("测试通知推送成功", "Test notification delivered"), "ok");
                                toast.accept(RtsI18n.zhEn("已推送灵动岛测试通知", "Sent Dynamic Island test notification"));
                            }
                        } : null, null);
            }
        } finally {
            if (clipped) {
                LiquidGlassRenderer.popClip();
            }
        }
        if (scrollable) {
            ui.drawThinScrollBar(x + w - 7, by + 8, bh - 16, scrollPx, viewH, contentH);
        }
    }

    private void drawSwitchRow(LiquidWidgets ui, int x, int y, int w, String label, boolean on,
                               int mx, int my, int clipTop, int clipBot, Runnable onToggle) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        int hitTop = Math.max(clipTop, y);
        int hitBot = Math.min(clipBot, y + 36);
        boolean visible = hitBot > hitTop;
        boolean hov = visible && mx >= x && mx < x + w && my >= hitTop && my < hitBot;
        ui.drawRow(x, y, w, 36, false, hov);
        RtsTrueTypeFont f = RtsTrueTypeFont.regular(12.5f);
        f.draw(f.trim(label, Math.max(36, w - 68)), x + 14, y + 10, pal.ink);
        if (visible) {
            ui.addHit(x, hitTop, w, hitBot - hitTop, onToggle);
        }
        ui.drawSwitch(label, x + w - 48, y + 8, on, null);
    }
}
