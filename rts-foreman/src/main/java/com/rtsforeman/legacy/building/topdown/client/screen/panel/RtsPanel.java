package com.rtsforeman.legacy.building.topdown.client.screen.panel;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;

/**
 * 统一的 RTS 面板接口。
 * <p>
 * 所有 RTS UI 面板均实现本接口，并由 {@link BuilderScreen} 通过
 * init / tick / render / 事件分发生命周期统一调度。
 */
public interface RtsPanel {

    /** 初始化面板，每次屏幕初始化时调用 */
    default void init(BuilderScreen screen, ClientRtsController controller) {}

    /** 每游戏刻推进一次面板状态 */
    default void tick() {}

    /** 渲染面板内容 */
    default void render(LegacyGuiGraphics g, int mouseX, int mouseY, float partialTick) {}

    /** 渲染悬浮提示（在悬停检测之后调用） */
    default void renderOverlays(LegacyGuiGraphics g, int mouseX, int mouseY) {}

    // --- 输入事件 ---

    default boolean mouseClicked(double mouseX, double mouseY, int button) { return false; }

    default boolean mouseReleased(double mouseX, double mouseY, int button) { return false; }

    default boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) { return false; }

    default boolean mouseMoved(double mouseX, double mouseY) { return false; }

    default boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) { return false; }

    default boolean keyPressed(int keyCode, int scanCode, int modifiers) { return false; }

    default boolean keyReleased(int keyCode, int scanCode, int modifiers) { return false; }

    default boolean charTyped(char codePoint, int modifiers) { return false; }

    /** 当面板或屏幕关闭时调用 */
    default void close() {}
}
