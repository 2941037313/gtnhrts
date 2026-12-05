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

    /**
     * Pure-Java headless-testable click verification &amp; timeout policy for {@link FluidDisposeAction}.
     * Polls up to {@value #MAX_VERIFY_TICKS} ticks for server {@code S2FPacketSetSlot} syncs so emptied cells
     * are accurately counted and never trigger false {@code ZERO-CELL DEADLOCK}.
     */
    public static final class VerifyPolicy {
        public static final int MAX_WALK_TICKS = 1200;
        public static final int MAX_DISPOSE_CLICK_TICKS = 240;
        public static final int MAX_VERIFY_TICKS = 5;
        public static final int MAX_NO_PROGRESS_CLICKS = 8;

        public enum Outcome {
            PROGRESS,
            WAIT_MORE,
            NO_PROGRESS
        }

        private VerifyPolicy() {}

        public static Outcome evaluatePoll(int pendingBefore, int currentCount, int verifyTicks, int maxVerifyTicks) {
            if (currentCount < pendingBefore) {
                return Outcome.PROGRESS;
            }
            if (verifyTicks < maxVerifyTicks) {
                return Outcome.WAIT_MORE;
            }
            return Outcome.NO_PROGRESS;
        }

        public static int computeEmptiedDelta(int pendingBefore, int currentCount) {
            return Math.max(0, pendingBefore - currentCount);
        }

        public static boolean hasTimedOut(int walkTicks, int disposeClickTicks, int noProgressClicks) {
            return walkTicks > MAX_WALK_TICKS
                    || disposeClickTicks > MAX_DISPOSE_CLICK_TICKS
                    || noProgressClicks >= MAX_NO_PROGRESS_CLICKS;
        }
    }

    private final WorldStation trashStation;
    private final String fluidName;
    private int walkTicks;
    private int disposeClickTicks;
    private int selectWaitTicks;
    private int noProgressClicks;
    private int emptiedCount;
    private boolean walking;
    private boolean verifyingClick;
    private int pendingBefore;
    private int verifyTicks;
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
        if (com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
            com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.RUNNING;
        }

        // Poll multi-tick VERIFY_CLICK BEFORE checking findMatchingFluidCellSlot < 0 so the final emptied cell
        // synced via server S2FPacketSetSlot is always credited to emptiedCount!
        if (verifyingClick) {
            disposeClickTicks++;
            verifyTicks++;
            int now = countMatchingCells(mc);
            VerifyPolicy.Outcome outcome = VerifyPolicy.evaluatePoll(
                    pendingBefore, now, verifyTicks, VerifyPolicy.MAX_VERIFY_TICKS);
            if (outcome == VerifyPolicy.Outcome.PROGRESS) {
                emptiedCount += VerifyPolicy.computeEmptiedDelta(pendingBefore, now);
                noProgressClicks = 0;
                verifyingClick = false;
            } else if (outcome == VerifyPolicy.Outcome.WAIT_MORE) {
                return Status.RUNNING;
            } else {
                verifyingClick = false;
                noProgressClicks++;
                selectWaitTicks = 1;
            }
        }

        int slotIdx = findMatchingFluidCellSlot(mc);
        if (slotIdx < 0) {
            BaritoneEngine.get().cancel();
            GtnhRtsMod.LOG.info("[FluidDispose] Recycled {} unneeded {} cell(s) at {}@{}",
                    emptiedCount, fluidName, trashStation.displayName, trashStation.pos);
            return Status.DONE;
        }

        if (VerifyPolicy.hasTimedOut(walkTicks, disposeClickTicks, noProgressClicks)) {
            BaritoneEngine.get().cancel();
            GtnhRtsMod.LOG.info("[FluidDispose] Finished {} recycle attempt (emptied={}, walkTicks={}, clickTicks={}, noProg={})",
                    fluidName, emptiedCount, walkTicks, disposeClickTicks, noProgressClicks);
            return Status.DONE;
        }

        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, trashStation.pos);
        if (hit == null) {
            walkTicks++;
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

        disposeClickTicks++;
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
            mc.playerController.updateController();
            selectWaitTicks = 2;
            return Status.RUNNING;
        }
        mc.playerController.updateController();

        pendingBefore = countMatchingCells(mc);
        BaritoneEngine.get().input().rightClickBlockNow(mc, hit);
        int immediateNow = countMatchingCells(mc);
        if (immediateNow < pendingBefore) {
            emptiedCount += VerifyPolicy.computeEmptiedDelta(pendingBefore, immediateNow);
            noProgressClicks = 0;
            verifyingClick = false;
        } else {
            verifyingClick = true;
            verifyTicks = 0;
        }
        return Status.RUNNING;
    }

    private int findMatchingFluidCellSlot(Minecraft mc) {
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (isMatchingPartialCell(st)) return i;
        }
        return -1;
    }

    private int countMatchingCells(Minecraft mc) {
        int sum = 0;
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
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
