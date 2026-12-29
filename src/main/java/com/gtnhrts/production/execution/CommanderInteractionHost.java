package com.gtnhrts.production.execution;

import net.minecraft.item.ItemStack;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.interaction.InteractionHost;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.inventory.Container;

/**
 * 指挥官模组提供给独立交互底座的宿主实现，将任务管理、RTS 界面识别和快捷栏保护集中在一处注入。
 */
public enum CommanderInteractionHost implements InteractionHost {
    INSTANCE;

    @Override
    public boolean isMeteringCell() {
        var job = TaskManager.get().getActiveJob();
        return job != null && !job.isPausedOrSuspended() && job.meteringCell();
    }

    @Override
    public boolean isAutoControlActive() {
        return TaskManager.get().isAutoControlActive();
    }

    @Override
    public boolean isContainerAutomationActive() {
        return TaskManager.get().isContainerAutomationActive();
    }

    @Override
    public boolean isRtsVirtualScreen(GuiScreen screen) {
        return screen instanceof BuilderScreen || screen instanceof LiquidCommanderScreen;
    }

    @Override
    public boolean isRtsDummyContainer(Container container) {
        return container instanceof RtsDummyContainer;
    }

    @Override
    public boolean isScreenHoldingLocalStack(GuiScreen screen) {
        return screen instanceof LiquidCommanderScreen commander && commander.holdingTerminalStack();
    }

    @Override
    public void notifyUser(String message) {
        TaskManager.get().setNotice(message);
    }

    @Override
    public void onInspectionClick(Minecraft mc, BlockPos3 pos) {
        TaskManager.get().inspectionClick(mc, pos);
    }

    @Override
    public void onInspectionWindow(Minecraft mc, Container container) {
        TaskManager.get().inspectionWindow(mc, container);
    }

    @Override
    public void onManualUseRequested(BlockPos3 pos) {
        ManualDelivery.live().requested(pos);
    }

    @Override
    public void onHotbarSwap(int main, int hotbar, ItemStack displaced) {
        ProductionHotbar.recordSwap(main, hotbar, displaced);
    }

    @Override
    public boolean reservedInventorySlot(int slot) {
        return ProductionHotbar.isReserved(slot);
    }

    @Override
    public int chooseHotbarSwapSlot(int preferred, boolean[] occupied) {
        return ProductionHotbar.chooseSwapSlot(preferred, occupied);
    }
}
