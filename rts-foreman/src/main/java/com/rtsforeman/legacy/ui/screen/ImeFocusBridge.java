package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.ui.glass.UiScaleFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.ScaledResolution;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 将自定义的非 {@link GuiTextField} 文本输入框（如 {@link LiquidWidgets.TextInput} 及 RTS 容器叠加层搜索栏）
 * 桥接至 GTNH 2.9.0 的 {@code lwjgl3ify 3.x} SDL3 文本输入生命周期
 * （{@code SDL_StartTextInput} / {@code SDL_StopTextInput} / {@code SDL_SetTextInputArea}）与
 * {@code IMBlocker} 焦点钩子。
 *
 * <p>借助隐藏的原版 {@link GuiTextField} 代理对象（对 {@code lwjgl3ify} 零编译期依赖），
 * 让 {@code lwjgl3ify} 的 {@code MixinGuiTextField} 自动激活操作系统输入法（IME），并将原生候选词弹窗
 * 精准对齐到 Hi-DPI 光标正下方，同时在无头 JUnit 测试与旧版 LWJGL2 环境下保持 100% 安全。</p>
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
     * 纯 Java 无头可测试判定策略：决定当 {@code lwjgl3ify 3.x} SDL3 文本输入处于激活态时，
     * 是否跳过某个可打印字符事件以避免双倍重复输入。
     *
     * <p>启用 {@code SDL_StartTextInput} 后，按下可打印物理按键会同时产生一个物理按键事件（{@code keyCode != 0}）
     * 和一个翻译后的 {@code SDL_EVENT_TEXT_INPUT} 虚拟字符事件（{@code keyCode == 0}），
     * 而中日韩 IME 上屏文本严格以 {@code keyCode == 0} 到达。跳过未按住 Ctrl 的可打印物理按键事件
     * 即可消除 ASCII 双重输入，同时完整保留所有控制键（Backspace、Delete、Enter、方向键、Ctrl+A/C/V/X）
     * 与全部 CJK 输入法上屏内容。</p>
     */
    public static boolean shouldSkipDuplicatePhysicalChar(
            char ch, int keyCode, boolean ctrlDown, boolean sdlTextInputActive) {
        return sdlTextInputActive && !ctrlDown && keyCode != 0 && ch >= 32 && ch != 127;
    }

    /**
     * 将适配转换后的键码（如 {@code rawKey == KEY_NONE ? rawChar + 256 : rawKey}）
     * 还原为底层物理 LWJGL 键码（虚拟字符与 IME 上屏事件还原为 {@code 0}）。
     */
    public static int normalizePhysicalKeyCode(int keyCode) {
        return (keyCode <= 0 || keyCode >= 256) ? 0 : keyCode;
    }

    /**
     * 纯 Java 辅助方法：兼容判定 {@code lwjgl3ify 3.1+}（{@code isTextInputActive()}）与
     * GTNH 2.9.0 所用的 {@code lwjgl3ify 3.0.x}（{@code textInputDepth > 0}）下 SDL3 文本输入是否处于激活态。
     */
    public static boolean resolveTextInputActive(Boolean methodResult, Number depthFieldValue) {
        if (methodResult != null) {
            return methodResult.booleanValue();
        }
        return depthFieldValue != null && depthFieldValue.intValue() > 0;
    }

    /** 若当前 {@code lwjgl3ify 3.x} 的 SDL3 文本输入处于激活态则返回 {@code true}（兼容 3.0.x 与 3.1+）。 */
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
     * 在自定义输入框消费完文本事件后清空 {@code lwjgl3ify} 共享的 {@code TextFieldHandler.textBuffer}，
     * 防止直接切换焦点时残留字符泄漏进原版 {@link GuiTextField}（如 NEI 搜索栏）。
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
                // 未运行在 lwjgl3ify 3.x 环境下（例如无头 JUnit 测试或旧版 LWJGL2）
            }
            lwjgl3ifyProbed = true;
        }
    }

    public boolean isActive() {
        return active;
    }

    /** 对称地激活或停用操作系统 IME 文本输入（严格幂等）。 */
    public void setActive(boolean shouldBeActive) {
        if (shouldBeActive == active) {
            // 若其他 GuiTextField（如 NEI）清空了 TextFieldHandler.focusedTextInput，则重新声明代理焦点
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

    /** 无条件释放 IME 焦点（可在 {@code onGuiClosed()} 或无头测试中安全调用）。 */
    public void release() {
        if (!active && !directBeginFallback && (proxyField == null || !proxyField.isFocused())) {
            return;
        }
        active = false;
        deactivateNative();
    }

    /**
     * 以虚拟 CSS 像素（{@link UiScaleFrame}）同步隐藏 {@link GuiTextField} 代理的屏幕矩形，
     * 使 {@code lwjgl3ify} 的 {@code SDL_SetTextInputArea} 将原生输入法候选窗精准定位在当前光标正下方。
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

    /** 直接以 Minecraft GUI 缩放坐标同步隐藏 {@link GuiTextField} 代理的屏幕矩形。 */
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
        // 若 lwjgl3ify 的 MixinGuiTextField 未能激活文本输入（或代理对象不可用）时的兜底回退处理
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
