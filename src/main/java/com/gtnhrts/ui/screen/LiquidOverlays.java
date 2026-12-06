package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.ConfigUiApi;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionQueue;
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
 * Clean TRM-UI modal sheets shared by {@link LiquidCommanderScreen} and {@link Builder3DHud}:
 * <ul>
 *   <li>{@link Sheet#SETTINGS}: Appearance &amp; Rendering, Mod Runtime Config, and Dynamic Island;</li>
 *   <li>{@link Sheet#QUANTITY_PICKER}: NEI left-click &amp; recipe-button production quantity picker modal.</li>
 * </ul>
 */
public final class LiquidOverlays {

    public enum Sheet {
        NONE,
        SETTINGS,
        QUANTITY_PICKER
    }

    /** Pure-Java headless-safe numeric quantity parsing &amp; clamping helpers (zero {@code net.minecraft.*} / LWJGL refs). */
    public static final class QuantityMath {
        public static final int MIN_QTY = 1;
        public static final int MAX_QTY = 9999;
        public static final int[] QUICK_PRESETS = { 1, 8, 16, 32, 64, 128, 256 };

        private QuantityMath() {}

        public static int clamp(int value) {
            return Math.max(MIN_QTY, Math.min(MAX_QTY, value));
        }

        /** Extracts ASCII digits only (max 4 digits); preserves empty string while user is clearing/retyping. */
        public static String sanitizeInput(String raw) {
            if (raw == null || raw.isEmpty()) return "";
            StringBuilder sb = new StringBuilder(4);
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c >= '0' && c <= '9') {
                    sb.append(c);
                    if (sb.length() >= 4) break;
                }
            }
            // Strip redundant leading zeros (e.g. "0064" -> "64", "000" -> "0")
            int start = 0;
            while (start < sb.length() - 1 && sb.charAt(start) == '0') {
                start++;
            }
            return sb.substring(start);
        }

        /** Parses user input into a valid clamped quantity in {@code [1, 9999]} (defaults to {@code 1}). */
        public static int parseQuantity(String raw) {
            String digits = sanitizeInput(raw);
            if (digits.isEmpty()) return MIN_QTY;
            try {
                long parsed = Long.parseLong(digits);
                if (parsed < MIN_QTY) return MIN_QTY;
                if (parsed > MAX_QTY) return MAX_QTY;
                return (int) parsed;
            } catch (NumberFormatException ignored) {
                return MIN_QTY;
            }
        }

        /** Steps current quantity by {@code delta} and clamps to {@code [1, 9999]}. */
        public static int stepQuantity(String raw, int delta) {
            long next = (long) parseQuantity(raw) + (long) delta;
            if (next < MIN_QTY) return MIN_QTY;
            if (next > MAX_QTY) return MAX_QTY;
            return (int) next;
        }

        /** Plain Enter/NumpadEnter starts or enqueues immediately; Shift+Enter adds to queue without starting. */
        public static boolean shouldStartImmediatelyOnEnter(boolean shiftDown) {
            return !shiftDown;
        }

        /** Mouse wheel delta per notch in Quantity Picker: ±1 normal, ±8 with Shift, ±64 with Ctrl. */
        public static int wheelStepDelta(int wheelDelta, boolean shiftDown, boolean ctrlDown) {
            if (wheelDelta == 0) return 0;
            int dir = wheelDelta > 0 ? 1 : -1;
            int notches = LiquidWidgets.computeWheelNotches(wheelDelta);
            int unit = ctrlDown ? 64 : (shiftDown ? 8 : 1);
            return dir * notches * unit;
        }

        public static int stepQuantityByWheel(String raw, int wheelDelta, boolean shiftDown, boolean ctrlDown) {
            return stepQuantity(raw, wheelStepDelta(wheelDelta, shiftDown, ctrlDown));
        }
    }

    private Sheet activeSheet = Sheet.NONE;
    private Sheet renderedSheet = Sheet.NONE;
    private float sheetAnim = 0.0f;
    private String settingsTab = "appearance"; // appearance | mod | island
    private int scrollPx = 0;
    private int maxScrollPx = 0;
    private long lastOpenInitNanos = 0L;

    // Quantity Picker modal state (zero net.minecraft.* field types so headless unit tests instantiate cleanly)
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

    /** Opens the TRM-UI Liquid Glass Quantity Picker modal for a NEI item/recipe selection. */
    public void openQuantityPicker(LiquidWidgets ui, ItemKey key, ItemStack stack,
                                   String pinnedMachineId, Runnable onQueueMutated) {
        if (key == null && stack != null) {
            try { key = ItemKeyAdapter.fromStack(stack); } catch (Throwable ignored) {}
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

        if (ui != null) {
            ui.closePopup();
            this.qtyInput = ui.registerInput("overlay_qty_input", "1", "输入数量 (1-9999)", 8);
            this.qtyInput.imeEnabled = false;
            this.qtyInput.value = "1";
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

    /** Headless-safe opener for unit tests (zero ItemStack / Minecraft / LWJGL class loading). */
    public void openQuantityPickerHeadless(LiquidWidgets ui, ItemKey key, String pinnedMachineId) {
        if (key == null) return;
        this.qtyKey = key;
        this.qtyStackRaw = null;
        this.qtyDisplayName = key.displayName != null ? key.displayName : key.registryId;
        this.qtyPinnedMachineId = pinnedMachineId != null ? pinnedMachineId.trim() : "";
        this.qtyOnMutated = null;
        this.qtyAvailableStock = 0;
        if (ui != null) {
            ui.closePopup();
            this.qtyInput = ui.registerInput("overlay_qty_input", "1", "输入数量 (1-9999)", 8);
            this.qtyInput.imeEnabled = false;
            this.qtyInput.value = "1";
            this.qtyInput.allSelected = true;
            ui.setFocusedInputId(this.qtyInput.id);
        }
        open(Sheet.QUANTITY_PICKER);
    }

    public String getQuantityInputValue() {
        return qtyInput != null ? qtyInput.value : "";
    }

    /**
     * Handles all keyboard input exclusively while the Quantity Picker modal is open so NEI shortcuts,
     * camera keys, and hotbar slots never conflict. Returns {@code true} whenever consumed.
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
            confirmQuantityPicker(ui, QuantityMath.shouldStartImmediatelyOnEnter(shiftDown), toast);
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
        if ((ctrlDown && keyCode == Keyboard.KEY_V) || typedChar == 22) {
            try {
                String clip = GuiScreen.getClipboardString();
                String clean = QuantityMath.sanitizeInput(clip);
                if (!clean.isEmpty()) {
                    qtyInput.value = String.valueOf(QuantityMath.parseQuantity(clean));
                    qtyInput.allSelected = false;
                }
            } catch (Throwable ignored) {}
            return true;
        }
        if (keyCode == Keyboard.KEY_UP || keyCode == Keyboard.KEY_ADD || typedChar == '+') {
            int step = ctrlDown ? 64 : (shiftDown ? 16 : 1);
            qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, step));
            qtyInput.allSelected = false;
            return true;
        }
        if (keyCode == Keyboard.KEY_DOWN || keyCode == Keyboard.KEY_SUBTRACT || typedChar == '-') {
            int step = ctrlDown ? 64 : (shiftDown ? 16 : 1);
            qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, -step));
            qtyInput.allSelected = false;
            return true;
        }
        char digit = resolveDigitChar(typedChar, keyCode, ctrlDown);
        if (digit != '\0') {
            String base = qtyInput.allSelected ? "" : qtyInput.value;
            qtyInput.allSelected = false;
            String next = QuantityMath.sanitizeInput(base + digit);
            qtyInput.value = next;
            return true;
        }
        // Swallow all other keys while Quantity Picker is open (blocks NEI R/U/K/O, WASD, 1-6, B/G!)
        return true;
    }

    /**
     * Pure-Java headless-testable digit resolver (zero LWJGL/Minecraft class references, Bug #3):
     * resolves ASCII digits ('0'..'9'), full-width Chinese IME digits ('０'..'９'), and LWJGL keycodes.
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
            // LWJGL 2/3 standard scan/key codes (KEY_1=2 .. KEY_9=10, KEY_0=11; NUMPAD 71..82)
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

    private void confirmQuantityPicker(LiquidWidgets ui, boolean startImmediately, Consumer<String> toast) {
        if (qtyKey == null) {
            close(ui);
            return;
        }
        int qty = QuantityMath.parseQuantity(qtyInput != null ? qtyInput.value : "1");
        ItemStack stack = (qtyStackRaw instanceof ItemStack) ? ((ItemStack) qtyStackRaw).copy() : null;
        boolean hasPin = qtyPinnedMachineId != null && !qtyPinnedMachineId.isEmpty();
        String name = qtyDisplayName.isEmpty() ? qtyKey.displayName : qtyDisplayName;
        String msg;
        if (startImmediately) {
            UiActionResult res = RtsUiApi.crafting().enqueueOrStart(qtyKey, stack, qty, qtyPinnedMachineId);
            msg = (res != null && res.message != null && !res.message.isEmpty())
                    ? res.message
                    : ("已加入并启动：" + name + " ×" + qty);
            MuoniumIslandBridge.publishNotice(
                    com.gtnhrts.execution.TaskManager.get().isAutoControlActive() ? "已追加排队" : "立即合成",
                    name + " ×" + qty, (res != null && res.ok) ? "ok" : "warn");
        } else {
            int idx = hasPin
                    ? ProductionQueue.get().addWithPinnedRecipe(qtyKey, stack, qty, qtyPinnedMachineId)
                    : ProductionQueue.get().addOrIncrement(qtyKey, stack, qty);
            try {
                if (!com.gtnhrts.execution.TaskManager.get().isAutoControlActive()) {
                    RtsUiApi.crafting().scanAndReplanQueue();
                }
            } catch (Throwable ignored) {}
            msg = "已加入生产队列：" + name + " ×" + qty + (hasPin ? "（已锁定配方）" : "");
            MuoniumIslandBridge.publishNotice("已加入生产队列", name + " ×" + qty, "ok");
        }
        Runnable cb = this.qtyOnMutated;
        close(ui);
        if (cb != null) {
            cb.run();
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
                qtyInput.value = String.valueOf(
                        QuantityMath.stepQuantityByWheel(qtyInput.value, wheelDelta, shiftDown, ctrlDown));
                qtyInput.allSelected = false;
            }
            return;
        }
        int step = wheelDelta > 0 ? -36 : 36;
        scrollPx = Math.max(0, Math.min(maxScrollPx, scrollPx + step));
    }

    /** Exposed for headless unit tests verifying modal scroll clamping across viewport heights. */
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
            sw = Math.min(472, Math.max(340, vw - 48));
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
        fTitle.draw(fTitle.trim("外观、运行与灵动岛设置", headTextMax), sx + 22, sy + 18, pal.ink);
        fSub.draw(fSub.trim("TRM-UI 浅色 / 深色 · 纯原生 GL / Angelica Vulkan Hi-DPI · ESC 或点击空白处关闭", headTextMax), sx + 22, sy + 39, pal.muted);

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

        boolean hasPin = qtyPinnedMachineId != null && !qtyPinnedMachineId.isEmpty();
        int pad = 20;
        int innerW = sw - pad * 2;
        String title = hasPin ? "选择生产数量 · 已锁定配方" : "选择生产数量";
        fTitle.draw(fTitle.trim(title, innerW - 36), sx + pad, sy + 16, pal.ink);
        fSub.draw(fSub.trim("滚轮调数 (±1 / Shift±8 / Ctrl±64) · Enter 立即合成 · Shift+Enter 仅入队", innerW - 36), sx + pad, sy + 37, pal.muted);
        ui.drawIconButton(sx + sw - 42, sy + 15, 28, 28, RtsIcons.Icon.CLOSE, "text", mx, my, new Runnable() {
            @Override public void run() { close(ui); }
        });
        LiquidGlassRenderer.drawRoundedRect(sx + pad, sy + 56, innerW, 1, 0.5, pal.trmHairline());

        // 1. Real 3D Item Icon + Name + Live Stock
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
        String stockSub = "当前可用库存：" + qtyAvailableStock;
        if (hasPin) {
            stockSub += " · 锁定：" + RtsI18n.machineName(qtyPinnedMachineId);
        }
        fSub.draw(fSub.trim(stockSub, textMaxW), textX, itemY + 29, pal.muted);

        // 2. Stepper (−) + Auto-Focused Numeric Input + Stepper (+)
        int inY = itemY + 66;
        int stepBtnW = 38;
        int inGap = 8;
        int inW = Math.max(100, innerW - stepBtnW * 2 - inGap * 2);
        ui.drawIconTextButton(sx + pad, inY, stepBtnW, 36, null, "−", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                int delta = GuiScreen.isCtrlKeyDown() ? -64 : (GuiScreen.isShiftKeyDown() ? -8 : -1);
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, delta));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, -16));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        });
        if (qtyInput != null) {
            qtyInput.onEnter = new Runnable() {
                @Override
                public void run() {
                    boolean shift = false;
                    try { shift = GuiScreen.isShiftKeyDown(); } catch (Throwable ignored) {}
                    confirmQuantityPicker(ui, QuantityMath.shouldStartImmediatelyOnEnter(shift), toast);
                }
            };
            ui.drawTextInputWithIcon(qtyInput, sx + pad + stepBtnW + inGap, inY, inW, 36, RtsIcons.Icon.CRAFTING);
        }
        ui.drawIconTextButton(sx + pad + stepBtnW + inGap + inW + inGap, inY, stepBtnW, 36, null, "+", "ghost", mx, my, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                int delta = GuiScreen.isCtrlKeyDown() ? 64 : (GuiScreen.isShiftKeyDown() ? 8 : 1);
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, delta));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (qtyInput == null) return;
                qtyInput.value = String.valueOf(QuantityMath.stepQuantity(qtyInput.value, 16));
                qtyInput.allSelected = false;
                ui.setFocusedInputId(qtyInput.id);
            }
        });

        // 3. 7 Quick Quantity Chips (1, 8, 16, 32, 64, 128, 256)
        int chipY = inY + 48;
        int curQty = QuantityMath.parseQuantity(qtyInput != null ? qtyInput.value : "1");
        int chipGap = 6;
        int nChips = QuantityMath.QUICK_PRESETS.length;
        int chipW = Math.max(36, (innerW - chipGap * (nChips - 1)) / nChips);
        int cx = sx + pad;
        for (int i = 0; i < nChips; i++) {
            final int preset = QuantityMath.QUICK_PRESETS[i];
            int wThis = (i == nChips - 1) ? (sx + pad + innerW - cx) : chipW;
            ui.drawIconTextButton(cx, chipY, wThis, 30, null, String.valueOf(preset),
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

        // 4. Footer Actions: 立即合成 / 追加排队 (Enter) | 仅入队列 (Shift+Enter) | 取消 (Esc)
        int btnY = sy + sh - 52;
        int bGap = 8;
        int cancelW = 88;
        int queueOnlyW = 98;
        int craftNowW = Math.max(124, innerW - cancelW - queueOnlyW - bGap * 2);
        String craftBtnLabel = com.gtnhrts.execution.TaskManager.get().isAutoControlActive()
                ? "追加排队 (Enter)" : "立即合成 (Enter)";
        ui.drawIconTextButton(sx + pad, btnY, craftNowW, 34, RtsIcons.Icon.PLAY, craftBtnLabel, "primary", mx, my, new Runnable() {
            @Override public void run() { confirmQuantityPicker(ui, true, toast); }
        }, null);
        ui.drawIconTextButton(sx + pad + craftNowW + bGap, btnY, queueOnlyW, 34, RtsIcons.Icon.PLUS, "仅入队列", "ghost", mx, my, new Runnable() {
            @Override public void run() { confirmQuantityPicker(ui, false, toast); }
        }, null);
        ui.drawIconTextButton(sx + pad + craftNowW + bGap + queueOnlyW + bGap, btnY,
                Math.max(70, (sx + pad + innerW) - (sx + pad + craftNowW + bGap + queueOnlyW + bGap)),
                34, RtsIcons.Icon.CLOSE, "取消 (Esc)", "ghost", mx, my, new Runnable() {
                    @Override public void run() { close(ui); }
                }, null);
    }

    private void renderSettingsSheet(LiquidWidgets ui, int x, int y, int w, int h, int mx, int my, final Consumer<String> toast) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(13.5f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(12.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);

        final String[] stKeys = { "appearance", "mod", "island" };
        String[] stLabels = { "外观与渲染", "模组运行配置", "灵动岛" };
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
            contentH = 330;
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
                String[] modeLbls = { "TRM 浅色", "TRM 深色" };
                RtsIcons.Icon[] modeIcons = { RtsIcons.Icon.SUN, RtsIcons.Icon.MOON };
                int activeMode = RtsTheme.active().base.dark ? 1 : 0;
                final int segW = Math.min(188, Math.max(148, (cwAvail - 48) / 3));
                final int segX = x + cwAvail - 28 - segW;
                final int segY = curY + 13;
                int r1TextMax = Math.max(80, segX - (x + 30) - 10);
                fBold.draw(fBold.trim("TRM-UI 主题模式", r1TextMax), x + 30, curY + 11, pal.ink);
                fSub.draw(fSub.trim("仅保留 TRM 浅色 (#f4f6f8 / #ffffff) 与 TRM 深色 (#171b22 / #1f242d)", r1TextMax), x + 30, curY + 32, pal.muted);
                boolean segInteractive = segY >= clipTop && segY + 32 <= clipBot;
                ui.drawSegmentControl("settings_trm_mode", segX, segY, segW, 32, modeLbls, modeIcons, activeMode,
                        segInteractive ? mx : -9999, segInteractive ? my : -9999,
                        segInteractive ? new IntConsumer() {
                            @Override
                            public void accept(int idx) {
                                RtsTheme.select(modeIds[idx]);
                                RtsTheme.ThemeDef td = RtsTheme.active();
                                LiquidGlassRenderer.triggerThemeWave(segX + segW / 2, segY + 16, td.base.accent);
                                toast.accept("已切换主题：" + td.shortName);
                            }
                        } : null);
                curY += 68;

                // Row 2: NEI Dual Sidebars Toggle
                int neiHitTop = Math.max(clipTop, curY);
                int neiHitBot = Math.min(clipBot, curY + 52);
                boolean neiVisible = neiHitBot > neiHitTop;
                boolean neiHov = neiVisible && mx >= x + 16 && mx < x + cwAvail - 16 && my >= neiHitTop && my < neiHitBot;
                ui.drawRow(x + 16, curY, cwAvail - 32, 52, false, neiHov);
                int r2TextMax = Math.max(80, cwAvail - 108);
                fBold.draw(fBold.trim("NEI 双侧停靠栏兼容", r2TextMax), x + 30, curY + 9, pal.ink);
                fSub.draw(fSub.trim("在控制台两侧保留 GTNH 2.9.0 NEI 书签、物品栏与底部搜索框", r2TextMax), x + 30, curY + 28, pal.muted);
                if (neiVisible) {
                    ui.addHit(x + 16, neiHitTop, cwAvail - 32, neiHitBot - neiHitTop, new Runnable() {
                        @Override
                        public void run() {
                            RtsConfig.uiShowNeiSidebars = !RtsConfig.uiShowNeiSidebars;
                            RtsConfig.save();
                            toast.accept(RtsConfig.uiShowNeiSidebars ? "已开启 NEI 双侧停靠栏" : "已隐藏 NEI 侧栏（宽屏居中）");
                        }
                    });
                }
                ui.drawSwitch("settings_nei_sidebars", x + cwAvail - 70, curY + 16, RtsConfig.uiShowNeiSidebars, null);
                curY += 64;

                // Row 3: Pure Native GL / Vulkan Renderer Status Cards
                String backendChip = "Vulkan & OpenGL 原生";
                int chipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(backendChip)) + 16;
                fBold.draw(fBold.trim("渲染引擎与后端兼容性", Math.max(80, cwAvail - 44 - chipW)), x + 16, curY, pal.ink);
                ui.drawChip(null, x + cwAvail - 16 - chipW, curY - 2, backendChip, "ok");
                fSub.draw(fSub.trim("零外部原生库依赖 · 2x Hi-DPI 矢量圆角与字形图集 · 全分辨率抗锯齿", Math.max(100, cwAvail - 32)), x + 16, curY + 20, pal.muted);

                int cardY = curY + 42;
                int gap = 10;
                int cw = (cwAvail - 32 - gap * 2) / 3;
                String[][] infos = {
                        { "当前 GPU 后端", AngelicaHudHook.getBackendName(), AngelicaHudHook.isPostHudHooked() ? "Angelica POST_HUD" : "Forge Overlay" },
                        { "图形管线", "纯原生 GL / Vulkan", "零外部 DLL 伴生包" },
                        { "字体与图标", "2x 超采样图集", "CJK + 31 矢量图标" }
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

                drawSwitchRow(ui, x + 16, rowY, colW, "显示顶部灵动岛 / HUD [" + com.gtnhrts.client.RtsKeyHandler.toggleHudKeyLabel() + "]", cs.showHud, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setShowHud(!cs.showHud); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, "世界内渲染 Baritone 寻路路径", cs.renderPath, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setRenderPath(!cs.renderPath); }
                });
                rowY += 44;

                drawSwitchRow(ui, x + 16, rowY, colW, "AE2 无线终端直连拉取方块", cs.useAe2DirectPickBlock, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setUseAe2DirectPickBlock(!cs.useAe2DirectPickBlock); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, "StructureLib 多方块全息自建", cs.useStructureLibAutoBuild, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setUseStructureLibAutoBuild(!cs.useStructureLibAutoBuild); }
                });
                rowY += 44;

                drawSwitchRow(ui, x + 16, rowY, colW, "安全拆除避开 3×3 范围工具", cs.avoidAoEToolsForDemolition, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAvoidAoEToolsForDemolition(!cs.avoidAoEToolsForDemolition); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, "允许寻路时疾跑加速", cs.allowSprint, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAllowSprint(!cs.allowSprint); }
                });
                rowY += 44;

                drawSwitchRow(ui, x + 16, rowY, colW, "允许寻路放置垫脚方块", cs.allowPathPlaceBlocks, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAllowPathPlaceBlocks(!cs.allowPathPlaceBlocks); }
                });
                drawSwitchRow(ui, x + 28 + colW, rowY, colW, "允许寻路破坏方块开路", cs.allowPathBreakBlocks, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { cfg.setAllowPathBreakBlocks(!cs.allowPathBreakBlocks); }
                });
                rowY += 54;

                boolean sl1In = (rowY + 20 >= clipTop + 8) && (rowY + 36 <= clipBot - 8);
                fReg.draw(fReg.trim("周围站点扫描半径：" + cs.stationScanRadius + " 格", colW), x + 16, rowY, pal.ink);
                ui.drawSlider("c_scan", x + 16, rowY + 20, colW, 8, 256, cs.stationScanRadius, sl1In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setStationScanRadius((int) Math.round(v)); }
                } : null);
                fReg.draw(fReg.trim("窗口点击节流间隔：" + cs.clickCooldownTicks + " tick", colW), x + 28 + colW, rowY, pal.ink);
                ui.drawSlider("c_par", x + 28 + colW, rowY + 20, colW, 0, 10, cs.clickCooldownTicks, sl1In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setClickCooldownTicks((int) Math.round(v)); }
                } : null);
                rowY += 56;

                boolean sl2In = (rowY + 20 >= clipTop + 8) && (rowY + 36 <= clipBot - 8);
                fReg.draw(fReg.trim("GT 工具最低保留耐久：" + cs.toolMinDurability, colW), x + 16, rowY, pal.ink);
                ui.drawSlider("c_path", x + 16, rowY + 20, colW, 0, 100, cs.toolMinDurability, sl2In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setToolMinDurability((int) Math.round(v)); }
                } : null);
                fReg.draw(fReg.trim("单机等待超时：" + (cs.machineWaitTimeoutTicks / 20) + " 秒", colW), x + 28 + colW, rowY, pal.ink);
                ui.drawSlider("c_time", x + 28 + colW, rowY + 20, colW, 200, 24000, cs.machineWaitTimeoutTicks, sl2In ? new DoubleConsumer() {
                    @Override public void accept(double v) { cfg.setMachineWaitTimeoutTicks((int) Math.round(v)); }
                } : null);
            } else {
                boolean mu = MuoniumIslandBridge.isMuoniumLoaded();
                boolean muActive = MuoniumIslandBridge.isMuoniumIslandActive();
                String muChip = muActive ? "三态已联动" : (mu ? "已检测到联动" : "独立运行");
                int muChipW = (int) Math.ceil(RtsTrueTypeFont.bold(11.0f).width(muChip)) + 16;
                fBold.draw(fBold.trim("顶部灵动岛控制（纯原生 GL / Vulkan 渲染）", Math.max(100, cwAvail - 48 - muChipW)), x + 18, bodyBaseY + 16, pal.ink);
                ui.drawChip(null, x + cwAvail - 18 - muChipW, bodyBaseY + 13, muChip, muActive ? "ok" : "accent");

                String islandSub = mu
                        ? "已检测到 MuoniumPlayer：自动并入三态轮播（状态 → 音乐 → RTS队列）。"
                        : "关闭控制台或 3D 建造台后自动在屏幕顶部居中显示状态胶囊，左键点击展开控制卡。";
                List<String> subLines = fSub.wrap(islandSub, Math.max(120, cwAvail - 36), 2);
                int subY = bodyBaseY + 39;
                for (String ln : subLines) {
                    fSub.draw(ln, x + 18, subY, pal.muted);
                    subY += 15;
                }

                int iy = Math.max(bodyBaseY + 70, subY + 6);
                fReg.draw("灵动岛胶囊样式：", x + 18, iy, pal.ink);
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
                                MuoniumIslandBridge.publishNotice("灵动岛样式", RtsDynamicIsland.styleName(sid), "info");
                                toast.accept("已切换灵动岛样式：" + RtsDynamicIsland.styleName(sid));
                            }
                        } : null);

                iy += 74;
                int colW = (cwAvail - 52) / 2;
                drawSwitchRow(ui, x + 18, iy, colW, "自动轮播状态 / RTS 队列", RtsConfig.uiIslandRotate, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandRotate = !RtsConfig.uiIslandRotate; RtsConfig.save(); }
                });
                drawSwitchRow(ui, x + 34 + colW, iy, colW, "显示实时 FPS", RtsConfig.uiIslandShowFps, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandShowFps = !RtsConfig.uiIslandShowFps; RtsConfig.save(); }
                });
                iy += 46;
                drawSwitchRow(ui, x + 18, iy, colW, "显示服务器延迟 Ping", RtsConfig.uiIslandShowPing, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandShowPing = !RtsConfig.uiIslandShowPing; RtsConfig.save(); }
                });
                drawSwitchRow(ui, x + 34 + colW, iy, colW, "显示当前时钟", RtsConfig.uiIslandShowClock, mx, my, clipTop, clipBot, new Runnable() {
                    @Override public void run() { RtsConfig.uiIslandShowClock = !RtsConfig.uiIslandShowClock; RtsConfig.save(); }
                });

                iy += 54;
                boolean btnIn = (iy >= clipTop) && (iy + 34 <= clipBot);
                ui.drawIconTextButton(x + 18, iy, Math.min(196, cwAvail - 36), 34, RtsIcons.Icon.AI_SPARK, "发送灵动岛测试通知", "primary",
                        btnIn ? mx : -9999, btnIn ? my : -9999,
                        btnIn ? new Runnable() {
                            @Override
                            public void run() {
                                MuoniumIslandBridge.publishNotice("GTNH-RTS 灵动岛", "测试通知推送成功", "ok");
                                toast.accept("已推送灵动岛测试通知");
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
