package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.UiScaleFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.ScaledResolution;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Bridges custom non-{@link GuiTextField} text inputs (such as {@link LiquidWidgets.TextInput} and
 * RTS container overlay search bars) to GTNH 2.9.0's {@code lwjgl3ify 3.x} SDL3 text-input lifecycle
 * ({@code SDL_StartTextInput} / {@code SDL_StopTextInput} / {@code SDL_SetTextInputArea}) and
 * {@code IMBlocker} focus hooks.
 *
 * <p>Uses a hidden vanilla {@link GuiTextField} proxy (zero compile-time dependency on {@code lwjgl3ify})
 * so {@code lwjgl3ify}'s {@code MixinGuiTextField} automatically activates OS IME input and aligns
 * the native IME candidate popup right at our Hi-DPI caret, while also remaining 100% safe under
 * headless JUnit tests and legacy LWJGL2 environments.</p>
 */
public final class ImeFocusBridge {

    private static volatile boolean lwjgl3ifyProbed;
    private static Method mBeginTextInput;
    private static Method mEndTextInput;
    private static Method mIsTextInputActive;
    private static Field fTextInputDepth;
    private static Field fTextBuffer;

    private GuiTextField proxyField;
    private boolean active;
    private boolean directBeginFallback;
    private int lastDisplayW = -1;
    private int lastDisplayH = -1;
    private int lastGuiScale = -1;
    private int cachedScaledW = 1;
    private int cachedScaledH = 1;

    /**
     * Pure-Java headless-testable policy deciding whether a printable character event should be skipped
     * to avoid double-typing when {@code lwjgl3ify 3.x} SDL3 text input is active.
     *
     * <p>When {@code SDL_StartTextInput} is enabled, pressing a printable physical key produces BOTH
     * a physical key event ({@code keyCode != 0}) AND a translated {@code SDL_EVENT_TEXT_INPUT} virtual
     * character event ({@code keyCode == 0}), whereas CJK IME commits arrive strictly with
     * {@code keyCode == 0}. Skipping printable non-Ctrl physical events prevents doubled ASCII input
     * while preserving all control keys (Backspace, Delete, Enter, arrows, Ctrl+A/C/V/X) and all CJK
     * IME commits.</p>
     */
    public static boolean shouldSkipDuplicatePhysicalChar(
            char ch, int keyCode, boolean ctrlDown, boolean sdlTextInputActive) {
        return sdlTextInputActive && !ctrlDown && keyCode != 0 && ch >= 32 && ch != 127;
    }

    /**
     * Normalizes an adapted key code (such as {@code rawKey == KEY_NONE ? rawChar + 256 : rawKey})
     * back to the physical LWJGL key code ({@code 0} for virtual/IME character events).
     */
    public static int normalizePhysicalKeyCode(int keyCode) {
        return (keyCode <= 0 || keyCode >= 256) ? 0 : keyCode;
    }

    /**
     * Pure-Java helper resolving whether SDL3 text input is active across both {@code lwjgl3ify 3.1+}
     * ({@code isTextInputActive()}) and GTNH 2.9.0's {@code lwjgl3ify 3.0.x} ({@code textInputDepth > 0}).
     */
    public static boolean resolveTextInputActive(Boolean methodResult, Number depthFieldValue) {
        if (methodResult != null) {
            return methodResult.booleanValue();
        }
        return depthFieldValue != null && depthFieldValue.intValue() > 0;
    }

    /** Returns {@code true} if {@code lwjgl3ify 3.x} SDL3 text input is currently active (supports both 3.0.x and 3.1+). */
    public static boolean isLwjgl3ifyTextInputActive() {
        ensureLwjgl3ifyProbed();
        Boolean methodRes = null;
        if (mIsTextInputActive != null) {
            try {
                Object res = mIsTextInputActive.invoke(null);
                if (res instanceof Boolean) {
                    methodRes = (Boolean) res;
                }
            } catch (Throwable ignored) {}
        }
        Number depthVal = null;
        if (methodRes == null && fTextInputDepth != null) {
            try {
                Object rawDepth = fTextInputDepth.get(null);
                if (rawDepth instanceof Number) {
                    depthVal = (Number) rawDepth;
                }
            } catch (Throwable ignored) {}
        }
        return resolveTextInputActive(methodRes, depthVal);
    }

    /**
     * Drains {@code lwjgl3ify}'s shared {@code TextFieldHandler.textBuffer} after our custom input
     * consumes text events, preventing unconsumed characters from leaking into a vanilla
     * {@link GuiTextField} (such as NEI's search bar) if focus switches directly.
     */
    public static void clearLwjgl3ifyTextBuffer() {
        ensureLwjgl3ifyProbed();
        if (fTextBuffer == null) return;
        try {
            Object raw = fTextBuffer.get(null);
            if (raw instanceof StringBuilder) {
                ((StringBuilder) raw).setLength(0);
            }
        } catch (Throwable ignored) {}
    }

    private static void ensureLwjgl3ifyProbed() {
        if (lwjgl3ifyProbed) return;
        synchronized (ImeFocusBridge.class) {
            if (lwjgl3ifyProbed) return;
            try {
                Class<?> cls = Class.forName("me.eigenraven.lwjgl3ify.client.TextFieldHandler");
                try {
                    mBeginTextInput = cls.getMethod("beginTextInput");
                } catch (Throwable ignored) {}
                try {
                    mEndTextInput = cls.getMethod("endTextInput", GuiTextField.class);
                } catch (Throwable ignored) {}
                try {
                    mIsTextInputActive = cls.getMethod("isTextInputActive");
                } catch (Throwable ignored) {}
                try {
                    Field depthField = cls.getDeclaredField("textInputDepth");
                    depthField.setAccessible(true);
                    fTextInputDepth = depthField;
                } catch (Throwable ignored) {}
                try {
                    fTextBuffer = cls.getField("textBuffer");
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {
                // Not running under lwjgl3ify 3.x (e.g. headless JUnit test or legacy LWJGL2)
            }
            lwjgl3ifyProbed = true;
        }
    }

    public boolean isActive() {
        return active;
    }

    /** Activates or deactivates OS IME text input symmetrically (strictly idempotent). */
    public void setActive(boolean shouldBeActive) {
        if (shouldBeActive == active) {
            // Re-assert proxy focus if another GuiTextField (e.g. NEI) cleared TextFieldHandler.focusedTextInput
            if (active) {
                reassertProxyFocusIfNeeded();
            }
            return;
        }
        active = shouldBeActive;
        if (shouldBeActive) {
            activateNative();
        } else {
            deactivateNative();
        }
    }

    /** Releases IME focus unconditionally (safe to invoke from {@code onGuiClosed()} / headless tests). */
    public void release() {
        if (!active && !directBeginFallback && (proxyField == null || !proxyField.isFocused())) {
            return;
        }
        active = false;
        deactivateNative();
    }

    /**
     * Synchronizes the hidden {@link GuiTextField} proxy's screen rectangle in virtual CSS pixels
     * ({@link UiScaleFrame}) so {@code lwjgl3ify}'s {@code SDL_SetTextInputArea} places the native
     * IME candidate popup directly below the active caret.
     */
    public void updateCandidateRectVirtual(double caretVirtualX, double inputVirtualY,
                                           double inputVirtualW, double inputVirtualH) {
        if (!active) return;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.displayWidth <= 0 || mc.displayHeight <= 0) return;
            int guiScale = mc.gameSettings != null ? mc.gameSettings.guiScale : 0;
            if (mc.displayWidth != lastDisplayW || mc.displayHeight != lastDisplayH || guiScale != lastGuiScale) {
                ScaledResolution sr = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
                cachedScaledW = Math.max(1, sr.getScaledWidth());
                cachedScaledH = Math.max(1, sr.getScaledHeight());
                lastDisplayW = mc.displayWidth;
                lastDisplayH = mc.displayHeight;
                lastGuiScale = guiScale;
            }
            int sw = cachedScaledW;
            int sh = cachedScaledH;
            int mcX = UiScaleFrame.toMcGuiX(caretVirtualX, sw);
            int mcY = UiScaleFrame.toMcGuiY(inputVirtualY, sh);
            int mcW = Math.max(8, UiScaleFrame.toMcGuiX(caretVirtualX + inputVirtualW, sw) - mcX);
            int mcH = Math.max(10, UiScaleFrame.toMcGuiY(inputVirtualY + inputVirtualH, sh) - mcY);
            updateCandidateRectMcGui(mcX, mcY, mcW, mcH);
        } catch (Throwable ignored) {}
    }

    /** Synchronizes the hidden {@link GuiTextField} proxy rectangle directly in Minecraft GUI coordinates. */
    public void updateCandidateRectMcGui(int mcX, int mcY, int mcW, int mcH) {
        if (!active) return;
        GuiTextField proxy = ensureProxyField();
        if (proxy == null) return;
        try {
            proxy.xPosition = mcX;
            proxy.yPosition = mcY;
            proxy.width = Math.max(4, mcW);
            proxy.height = Math.max(8, mcH);
            proxy.setVisible(true);
        } catch (Throwable ignored) {}
    }

    private GuiTextField ensureProxyField() {
        if (proxyField != null) return proxyField;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return null;
            FontRenderer fr = mc.fontRenderer;
            if (fr == null) return null;
            GuiTextField gtf = new GuiTextField(fr, 0, 0, 120, 14);
            gtf.setEnableBackgroundDrawing(false);
            gtf.setVisible(true);
            gtf.setCanLoseFocus(true);
            gtf.setMaxStringLength(1);
            this.proxyField = gtf;
            return gtf;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void reassertProxyFocusIfNeeded() {
        GuiTextField proxy = ensureProxyField();
        if (proxy != null) {
            try {
                ensureLwjgl3ifyProbed();
                boolean hasTextInputSensor = (mIsTextInputActive != null || fTextInputDepth != null);
                boolean needRebegin = hasTextInputSensor && !isLwjgl3ifyTextInputActive();
                if (!proxy.isFocused() || needRebegin) {
                    if (proxy.isFocused()) {
                        proxy.setFocused(false);
                    }
                    proxy.setVisible(true);
                    proxy.setFocused(true);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void activateNative() {
        clearLwjgl3ifyTextBuffer();
        GuiTextField proxy = ensureProxyField();
        if (proxy != null) {
            try {
                proxy.setVisible(true);
                proxy.setFocused(true);
            } catch (Throwable ignored) {}
        }
        // Fallback if lwjgl3ify's MixinGuiTextField did not activate text input (or proxy unavailable)
        ensureLwjgl3ifyProbed();
        if (mBeginTextInput != null && !isLwjgl3ifyTextInputActive()) {
            try {
                mBeginTextInput.invoke(null);
                directBeginFallback = true;
            } catch (Throwable ignored) {}
        }
    }

    private void deactivateNative() {
        clearLwjgl3ifyTextBuffer();
        if (proxyField != null) {
            try {
                if (proxyField.isFocused()) {
                    proxyField.setFocused(false);
                }
            } catch (Throwable ignored) {}
        }
        if (directBeginFallback) {
            directBeginFallback = false;
            ensureLwjgl3ifyProbed();
            if (mEndTextInput != null) {
                try {
                    mEndTextInput.invoke(null, new Object[] { null });
                } catch (Throwable ignored) {}
            }
        }
    }
}
