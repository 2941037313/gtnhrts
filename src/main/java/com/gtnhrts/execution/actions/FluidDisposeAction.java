package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

/**
 * Walks to a Fluid Trash Can ({@code ExtraUtilities:trashcan:1} / fluid void block) and right-clicks
 * unneeded byproduct fluid cells (e.g. excess Hydrogen with 0 remaining plan demand) onto it to recover
 * empty Universal Fluid Cells cleanly without ever locking up the player's cell pool.
 */
public final class FluidDisposeAction implements IExecutionStep {
    private final WorldStation trashStation;
    private final String fluidName;
    private int ticks;
    private int selectWaitTicks;
    private int noProgressClicks;
    private int emptiedCount;
    private boolean walking;
    private String failureReason = "";

    public FluidDisposeAction(WorldStation trashStation, String fluidName) {
        this.trashStation = trashStation;
        this.fluidName = fluidName;
    }

    public BlockPos3 getTargetPos() {
        return trashStation.pos;
    }

    public String getFluidName() {
        return fluidName;
    }

    public int getEmptiedCount() {
        return emptiedCount;
    }

    @Override
    public String getStatusText() {
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.recycling_fluid",
                "Recycling %s cells at %s", fluidName, trashStation.displayName);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Player not in world";
            return Status.FAILED;
        }
        ticks++;
        if (ticks > 200 || noProgressClicks >= 8) {
            BaritoneEngine.get().cancel();
            GtnhRtsMod.LOG.info("[FluidDispose] Finished {} recycle attempt (emptied={}, ticks={}, noProg={})",
                    fluidName, emptiedCount, ticks, noProgressClicks);
            return Status.DONE;
        }
        if (com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.RUNNING;
        }

        int slotIdx = findMatchingFluidCellSlot(mc);
        if (slotIdx < 0) {
            BaritoneEngine.get().cancel();
            GtnhRtsMod.LOG.info("[FluidDispose] Recycled {} unneeded {} cell(s) at {}@{}",
                    emptiedCount, fluidName, trashStation.displayName, trashStation.pos);
            return Status.DONE;
        }

        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, trashStation.pos);
        if (hit == null) {
            if (!walking || !BaritoneEngine.get().isBusy()) {
                BaritoneEngine.get().setGoalAndPath(new Goals.GoalGetToBlock(trashStation.pos));
                walking = true;
            }
            return Status.RUNNING;
        }

        if (walking) {
            BaritoneEngine.get().cancel();
            walking = false;
        }

        if (selectWaitTicks > 0) {
            selectWaitTicks--;
            return Status.RUNNING;
        }

        // Move the matching cell stack to hotbar slot 0 if it is in the main backpack (9..35)
        if (slotIdx >= 9) {
            com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slotIdx, 0);
            selectWaitTicks = 2;
            return Status.RUNNING;
        }

        // Sync hotbar selection to server (C09PacketHeldItemChange) BEFORE right-clicking!
        if (mc.thePlayer.inventory.currentItem != slotIdx) {
            mc.thePlayer.inventory.currentItem = slotIdx;
            selectWaitTicks = 2;
            return Status.RUNNING;
        }

        int before = countMatchingCells(mc);
        BaritoneEngine.get().input().rightClickBlockNow(mc, hit);
        int after = countMatchingCells(mc);
        if (after < before) {
            emptiedCount += (before - after);
            noProgressClicks = 0;
        } else {
            noProgressClicks++;
            selectWaitTicks = 2;
        }
        return Status.RUNNING;
    }

    private int findMatchingFluidCellSlot(Minecraft mc) {
        for (int i = 0; i < mc.thePlayer.inventory.mainInventory.length; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (isMatchingPartialCell(st)) return i;
        }
        return -1;
    }

    private int countMatchingCells(Minecraft mc) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (isMatchingPartialCell(st)) sum += st.stackSize;
        }
        return sum;
    }

    private boolean isMatchingPartialCell(ItemStack st) {
        if (st == null || st.stackSize <= 0 || !ItemKeyAdapter.isPartialFluidContainer(st)) return false;
        FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
        return fs != null && fs.getFluid() != null && fs.amount > 0
                && fluidName.equalsIgnoreCase(fs.getFluid().getName());
    }
}
