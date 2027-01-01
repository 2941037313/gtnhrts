package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status;

/** 用输出槽减量和背包增量确认收货。腾位置收的旧物单独记账。 */
final class IdleOutputCleanup {
    private final boolean finishing;

    IdleOutputCleanup() { this(false); }
    IdleOutputCleanup(boolean finishing) { this.finishing = finishing; }
    private ItemStack pending;
    private Slot sourceSlot;
    private ClickPrediction.MachineOutput output;
    private int beforePlayer, beforeOutput, wait;
    private Container window;
    private int windowId;
    private ItemKey finishingKey;

    boolean hasPendingTransfer() { return pending != null; }
    boolean needsSpace, unavailableSlot;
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
        if (open instanceof ModularContainer remote && remote.getGuiData() instanceof
                gregtech.api.modularui2.ProxiedMteGui.ProxiedMteGuiData) return false;
        if (!(open instanceof ModularContainer mui) || !(mui.getGuiData() instanceof PosGuiData data)) return true;
        return !(data instanceof gregtech.api.modularui2.CoverGuiData) && data.getTileEntity() != null
                && data.getTileEntity() == mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
    }

    Status tick(Minecraft mc, Container open, ContainerSlotAdapter slots, GuiClickDriver clicks, BlockPos3 pos,
                ActiveMachineRun run) {
        return tick(mc, open, slots, clicks, pos, run, false);
    }

    /** 收料期间只清无关固体，主产物和副产物仍走正常的收货、配额和进度路径。 */
    Status tick(Minecraft mc, Container open, ContainerSlotAdapter slots, GuiClickDriver clicks, BlockPos3 pos,
                ActiveMachineRun run, boolean unrelatedOnly) {
        if (!matchesWindow(mc, open, pos)) {
            return fail("窗口与目标机器不符，已停止收取旧产物", pos);
        }
        if (pending != null && (window != open || windowId != open.windowId)) return fail("收取旧产物时窗口已变化", pos);
        if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, open)) {
            clicks.tick(mc);
            return Status.RUNNING;
        }
        if (pending != null) {
            if (++wait < 4) return Status.RUNNING;
            int received = count(slots.playerSlots, pending) - beforePlayer;
            int removed = beforeOutput - outputCount(slots, pending);
            boolean confirmed = output == null ? transferConfirmed(received, removed, pending.stackSize)
                    : open.getSlot(sourceSlot.slotNumber) == sourceSlot
                    && (!sourceSlot.getHasStack() || ClickPrediction.sameKind(pending, sourceSlot.getStack()))
                    && (output.received() > 0 ? received == output.received()
                            : transferConfirmed(received, removed, pending.stackSize) || output.matchesPickup(pending, received));
            if (!confirmed) {
                if (wait < 30) return Status.RUNNING;
                return fail("未确认收取旧产物 " + pending.getDisplayName() + "，点击 " + pending.stackSize
                        + "，输出减少 " + removed + "，背包增加 " + received, pos);
            }
            ItemMovements.machine(finishingKey != null ? ItemMovements.Action.RECEIVE : ItemMovements.Action.PREVIOUS,
                    ItemKeyAdapter.fromStack(pending), received, false, pos, sourceSlot.getSlotIndex(), -1);
            if (finishingKey == null) run.confirmPreviousOutput(mc);
            else run.creditCleanup(finishingKey, received);
            if (finishing) com.gtnhrts.FailureLog.event("完工收取 @" + pos + " " + pending.getDisplayName() + " × " + received
                    + " recipe=" + run.stage.recipe.recipeId);
            pending = null;
            sourceSlot = null;
            output = null;
            window = null;
            // 选下一格之前让多方块动作复查控制器，不能在同一刻继续清正在加工的总线。
            if (!finishing && run.isMultiblock()) return Status.RUNNING;
        }
        Slot source = unrelatedOnly ? null : slots.fluidContainerOutSlot;
        for (Slot slot : slots.machineOutputSlots) {
            if (!slot.getHasStack()) continue;
            var stack = slot.getStack();
            if (unrelatedOnly && run.isRecipeOutput(stack)) continue;
            if (finishing && run.surplusOnBus(pos, ItemKeyAdapter.fromStack(stack), stack.stackSize)) continue;
            source = slot;
            break;
        }
        if (source == null || !source.getHasStack()) return Status.DONE;
        ItemStack stack = source.getStack();
        finishingKey = null;
        if (finishing && run.isRecipeOutput(stack)) {
            var key = ItemKeyAdapter.fromStack(stack);
            if (!run.mayClearRemainder(pos, key, stack.stackSize)) return Status.DONE;
            finishingKey = key;
        }
        unavailableSlot = !source.canTakeStack(mc.thePlayer);
        if (unavailableSlot) return fail("旧产物输出槽不可取", pos);
        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack)) {
            return fail("收取旧产物 " + stack.getDisplayName() + " 需要防热或防寒装备", pos);
        }
        if (MachineProcessAction.findPlayerDestinationSlot(slots, stack) == null) {
            needsSpace = true;
            return fail("背包空间不足，无法收取旧产物", pos);
        }
        if (finishingKey == null) run.beforePreviousOutput(mc);
        pending = stack.copy();
        beforePlayer = count(slots.playerSlots, pending);
        beforeOutput = outputCount(slots, pending);
        wait = 0;
        window = open;
        windowId = open.windowId;
        sourceSlot = source;
        if (run.sharedOutputPorts.contains(pos) || run.sharedFurnaceBuses.containsKey(pos))
            clicks.enqueueShiftClick(open, source.slotNumber);
        else output = OutputPickup.shiftPrivate(clicks, open, source);
        clicks.tick(mc);
        return Status.RUNNING;
    }

    private Status fail(String why, BlockPos3 pos) {
        failure = (finishing ? why.replace("旧产物", "完工余料") : why) + " @" + pos;
        return Status.FAILED;
    }
}
