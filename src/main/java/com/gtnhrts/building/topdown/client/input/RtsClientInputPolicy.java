package com.gtnhrts.building.topdown.client.input;

import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.building.topdown.client.screen.standalone.RtsCraftTerminalScreen;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;

/**
 * 容器叠层输入资格的唯一策略。
 *
 * <p>策略只回答某个屏幕是否属于叠层输入域，不读取鼠标位置、不改变 UI 状态，
 * 更不执行库存或网络副作用。路由器必须先经过这里，避免各事件入口维护不同门禁。</p>
 */
public final class RtsClientInputPolicy {
    private RtsClientInputPolicy() {
    }

    public static boolean isOverlayContainer(GuiScreen screen) {
        if (!(screen instanceof GuiContainer)
                || screen instanceof BuilderScreen
                || screen instanceof RtsCraftTerminalScreen
                || ((GuiContainer) screen).inventorySlots instanceof com.gtnhrts.ui.planner.RtsDummyContainer) {
            return false;
        }
        String cls = screen.getClass().getName();
        return !cls.startsWith("codechicken.nei.")
                && (!cls.startsWith("com.gtnhrts.") || cls.startsWith("com.gtnhrts.building.topdown."));
    }

    static boolean canHandleOverlayInput(GuiScreen screen) {
        return ClientRtsController.get().canUseStorageOverlay()
                && RtsClientUiStateStore.isContainerOverlayEnabled()
                && isOverlayContainer(screen);
    }
}
