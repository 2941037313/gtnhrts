package com.rtsforeman.legacy.building.topdown.client.input;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.RtsCraftTerminalScreen;
import com.rtsforeman.legacy.building.topdown.common.persist.RtsClientUiStateStore;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;

/**
 * 容器叠层输入资格的唯一策略。
 *
 * <p>策略只回答某个屏幕是否属于叠层输入域，不读取鼠标位置、不改变 UI 状态，
 * 更不执行库存或网络副作用。路由器必须先经过这里，避免各事件入口维护不同门禁。</p>
 */
final class RtsClientInputPolicy {
    private RtsClientInputPolicy() {
    }

    static boolean isOverlayContainer(GuiScreen screen) {
        if (!(screen instanceof GuiContainer)
                || screen instanceof BuilderScreen
                || screen instanceof RtsCraftTerminalScreen
                || ((GuiContainer) screen).inventorySlots instanceof com.rtsforeman.legacy.ui.planner.RtsDummyContainer) {
            return false;
        }
        String cls = screen.getClass().getName();
        return !cls.startsWith("codechicken.nei.")
                && (!cls.startsWith("com.rtsforeman.legacy.") || cls.startsWith("com.rtsforeman.legacy.building.topdown."));
    }

    static boolean canHandleOverlayInput(GuiScreen screen) {
        return ClientRtsController.get().canUseStorageOverlay()
                && RtsClientUiStateStore.isContainerOverlayEnabled()
                && isOverlayContainer(screen);
    }
}
