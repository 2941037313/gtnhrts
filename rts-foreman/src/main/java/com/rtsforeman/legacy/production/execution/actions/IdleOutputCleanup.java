package com.rtsforeman.legacy.production.execution.actions;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.rtsforeman.legacy.production.execution.HotItemSafetyHelper;
import com.rtsforeman.legacy.production.execution.gui.ContainerSlotAdapter;
import com.rtsforeman.legacy.production.execution.gui.GuiClickDriver;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import static com.rtsforeman.legacy.production.execution.actions.IExecutionStep.Status;

/** 首次投料前与完工后均验证输出槽减少量和背包增量。只有开工前的旧产物影响订单基线。 */
final class IdleOutputCleanup {
    private final boolean finishing;

    IdleOutputCleanup() { this(false); }
    IdleOutputCleanup(boolean finishing) { this.finishing = finishing; }
    private ItemStack pending;
    private int beforePlayer, beforeOutput, wait;
    private Container window;
    boolean needsSpace;
    String failure = "";

    static boolean transferConfirmed(int inventoryGain, int outputLoss, int clicked) {
        return inventoryGain > 0 && inventoryGain == outputLoss && inventoryGain <= clicked;
    }

    private static boolean same(ItemStack a, ItemStack b) {
        return a != null && a.isItemEqual(b) && ItemStack.areItemStackTagsEqual(a, b);
    }

    private static int count(Iterable<Slot> slots, ItemStack sample) {
        int total = 0;
        for (Slot slot : slots) if (same(slot.getStack(), sample)) total += slot.getStack().stackSize;
        return total;
    }

    private static int outputCount(ContainerSlotAdapter slots, ItemStack sample) {
        Slot filled = slots.fluidContainerOutSlot;
        return count(slots.machineOutputSlots, sample)
                + (filled != null && same(filled.getStack(), sample) ? filled.getStack().stackSize : 0);
    }

    static boolean matchesWindow(Minecraft mc, Container open, BlockPos3 pos) {
        if (open == null) return false;
        if (!(open instanceof ModularContainer mui) || !(mui.getGuiData() instanceof PosGuiData data)) return true;
        return !(data instanceof gregtech.api.modularui2.CoverGuiData) && data.getTileEntity() != null
                && data.getTileEntity() == mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
    }

    Status tick(Minecraft mc, Container open, ContainerSlotAdapter slots, GuiClickDriver clicks, BlockPos3 pos,
                com.rtsforeman.legacy.production.execution.ActiveMachineRun run) {
        if (!matchesWindow(mc, open, pos)) {
            return fail("窗口与目标机器不符，已停止收取旧产物", pos);
        }
        if (pending != null && window != open) return fail("收取旧产物时窗口已变化", pos);
        if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, open)) {
            clicks.tick(mc);
            return Status.RUNNING;
        }
        if (pending != null) {
            if (++wait < 4) return Status.RUNNING;
            int received = count(slots.playerSlots, pending) - beforePlayer;
            int removed = beforeOutput - outputCount(slots, pending);
            if (!transferConfirmed(received, removed, pending.stackSize)) {
                if (wait < 30) return Status.RUNNING;
                return fail("未确认收取旧产物 " + pending.getDisplayName() + "，点击 " + pending.stackSize
                        + "，输出减少 " + removed + "，背包增加 " + received, pos);
            }
            if (!finishing) run.confirmPreviousOutput(mc);
            else com.rtsforeman.legacy.FailureLog.event("完工收取 @" + pos + " " + pending.getDisplayName() + " × " + received
                    + " recipe=" + run.stage.recipe.recipeId);
            pending = null;
            window = null;
        }
        Slot source = slots.fluidContainerOutSlot;
        for (Slot slot : slots.machineOutputSlots) {
            if (slot.getHasStack()) { source = slot; break; }
        }
        if (source == null || !source.getHasStack()) return Status.DONE;
        ItemStack stack = source.getStack();
        if (!source.canTakeStack(mc.thePlayer)) return fail("旧产物输出槽不可取", pos);
        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack)) {
            return fail("收取旧产物 " + stack.getDisplayName() + " 需要防热或防寒装备", pos);
        }
        if (MachineProcessAction.findPlayerDestinationSlot(slots, stack) == null) {
            needsSpace = true;
            return fail("背包空间不足，无法收取旧产物", pos);
        }
        if (!finishing) run.beforePreviousOutput(mc);
        pending = stack.copy();
        beforePlayer = count(slots.playerSlots, pending);
        beforeOutput = outputCount(slots, pending);
        wait = 0;
        window = open;
        clicks.enqueueShiftClick(open, source.slotNumber);
        return Status.RUNNING;
    }

    private Status fail(String why, BlockPos3 pos) {
        failure = (finishing ? why.replace("旧产物", "完工余料") : why) + " @" + pos;
        return Status.FAILED;
    }
}
