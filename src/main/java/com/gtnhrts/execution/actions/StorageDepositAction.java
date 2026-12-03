package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.Set;

/**
 * Walks to a base storage chest and offloads items not needed by the immediately upcoming stage
 * whenever player inventory free space gets low during long multi-tier production chains.
 * Updates {@link StationRegistry} storage cache on close so downstream stages fetch them back seamlessly.
 */
public final class StorageDepositAction implements IExecutionStep {
    private enum Phase {
        WALK_AND_OPEN,
        WIRELESS_OPEN,
        DEPOSITING,
        CLOSING
    }

    private final BlockPos3 chestPos;
    private final Set<ItemKey> keepForNextStage;
    private final int targetFreeSlots;
    private final WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private Phase phase = Phase.WALK_AND_OPEN;
    private int wirelessWaitTicks;
    private int wirelessRetries;
    private int depositedCount;
    private int depositAttempts;
    private int syncWaitTicks;
    private boolean syncedContainer;
    private boolean hadItemWithNoStorageSpace;
    private int lastClickedPlayerSlot = -1;
    private int lastClickedSlotStackBefore = -1;
    private int postClickSyncWaitTicks;
    private final java.util.Set<Integer> rejectedPlayerSlots = new java.util.HashSet<>();
    private String failureReason = "";

    public StorageDepositAction(BlockPos3 chestPos, Set<ItemKey> keepForNextStage, int targetFreeSlots) {
        this.chestPos = chestPos;
        this.keepForNextStage = keepForNextStage;
        this.targetFreeSlots = targetFreeSlots;
        this.walkAction = new WalkAndOpenAction(chestPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"));
    }

    public BlockPos3 getChestPos() {
        return chestPos;
    }

    public int getDepositedCount() {
        return depositedCount;
    }

    public int getDepositAttempts() {
        return depositAttempts;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        switch (phase) {
            case WALK_AND_OPEN: {
                if (StationRegistry.AE2_WIRELESS_POS.equals(chestPos)) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    phase = Phase.WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.DEPOSITING;
                }
                return Status.RUNNING;
            }

            case WIRELESS_OPEN: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (com.gtnhrts.compat.UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    phase = Phase.DEPOSITING;
                    syncWaitTicks = 0;
                    return Status.RUNNING;
                }
                if (wirelessWaitTicks > 0) {
                    wirelessWaitTicks--;
                    return Status.RUNNING;
                }
                if (wirelessRetries >= 6) {
                    failureReason = "Failed to open AE2 Wireless Terminal for deposit";
                    com.gtnhrts.execution.HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                int res = com.gtnhrts.compat.UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc);
                if (res < 0) {
                    failureReason = "Missing linked AE2 Wireless Terminal";
                    return Status.FAILED;
                }
                if (res > 0) {
                    com.gtnhrts.execution.HeadlessContainerHelper.markAutoContainerOpenRequested();
                }
                wirelessRetries++;
                wirelessWaitTicks = (res == 0) ? 3 : 12;
                return Status.RUNNING;
            }

            case DEPOSITING: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    return Status.DONE;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                WorldStation station = StationRegistry.get().getStationAt(chestPos);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                int nonEmptyPlayer = 0;
                int freePlayer = 0;
                for (Slot ps : slots.playerSlots) {
                    if (ps.getHasStack()) nonEmptyPlayer++;
                    else freePlayer++;
                }
                // Wait for S30PacketWindowItems to populate slots before checking freePlayer or overwriting chest cache!
                if (nonEmptyPlayer == 0 && depositedCount == 0 && syncWaitTicks < 20) {
                    syncWaitTicks++;
                    return Status.RUNNING;
                }
                syncedContainer = true;
                // Verify previous shift-click actually reduced the source player slot; if rejected (e.g. PatternChest/restricted slot),
                // blacklist that player slot for this container so we NEVER loop infinitely!
                if (lastClickedPlayerSlot >= 0) {
                    if (postClickSyncWaitTicks > 0) {
                        postClickSyncWaitTicks--;
                        return Status.RUNNING;
                    }
                    int nowSize = 0;
                    for (Slot ps : slots.playerSlots) {
                        if (ps.slotNumber == lastClickedPlayerSlot && ps.getHasStack()) {
                            nowSize = ps.getStack().stackSize;
                            break;
                        }
                    }
                    if (nowSize >= lastClickedSlotStackBefore) {
                        rejectedPlayerSlots.add(lastClickedPlayerSlot);
                    } else {
                        depositedCount++;
                    }
                    lastClickedPlayerSlot = -1;
                    lastClickedSlotStackBefore = -1;
                }
                if (freePlayer >= targetFreeSlots || depositAttempts >= 40
                        || (depositedCount == 0 && rejectedPlayerSlots.size() >= 3)) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                // Pick a player slot that is NOT needed by the upcoming stage (keep up to 1 stack of empty Universal Fluid Cells, Wireless Terminal, Healing Axe)
                boolean isAe2Term = com.gtnhrts.compat.UnifiedStorageBridge.isAe2MonitorableContainer(open);
                boolean keptOneEmptyFluidStack = false;
                Slot fallbackTool = null;
                for (Slot ps : slots.playerSlots) {
                    if (rejectedPlayerSlots.contains(ps.slotNumber)) continue;
                    ItemStack st = ps.getStack();
                    if (st == null || st.stackSize <= 0) continue;
                    if (com.gtnhrts.compat.UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
                    if (!(st.getItem() instanceof net.minecraft.item.ItemBlock)
                            && ItemKeyAdapter.isEmptyFluidContainer(st)
                            && ItemKeyAdapter.isPartialFluidContainer(st)) {
                        if (!keptOneEmptyFluidStack) {
                            keptOneEmptyFluidStack = true;
                            continue;
                        }
                    }
                    if (shouldKeep(st)) continue;
                    if (!isAe2Term) {
                        Slot dst = findStorageDest(slots, st);
                        if (dst == null) {
                            hadItemWithNoStorageSpace = true;
                            continue;
                        }
                    }
                    if (st.getMaxStackSize() == 1 && ItemKeyAdapter.getContainedFluid(st) == null) {
                        if (fallbackTool == null) fallbackTool = ps;
                        continue;
                    }
                    GtnhRtsMod.LOG.info("[StorageDeposit] Shift-offloading {}x {} to chest@{}",
                            st.stackSize, st.getDisplayName(), chestPos);
                    lastClickedPlayerSlot = ps.slotNumber;
                    lastClickedSlotStackBefore = st.stackSize;
                    postClickSyncWaitTicks = isAe2Term ? 2 : 0;
                    depositAttempts++;
                    clicker.enqueueShiftClick(open, ps.slotNumber);
                    return Status.RUNNING;
                }
                if (fallbackTool != null) {
                    ItemStack st = fallbackTool.getStack();
                    GtnhRtsMod.LOG.info("[StorageDeposit] Shift-offloading tool/single {}x {} to chest@{}",
                            st.stackSize, st.getDisplayName(), chestPos);
                    lastClickedPlayerSlot = fallbackTool.slotNumber;
                    lastClickedSlotStackBefore = st.stackSize;
                    postClickSyncWaitTicks = isAe2Term ? 2 : 0;
                    depositAttempts++;
                    clicker.enqueueShiftClick(open, fallbackTool.slotNumber);
                    return Status.RUNNING;
                }
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (syncedContainer) {
                        StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                    }
                    if (depositedCount == 0 && (rejectedPlayerSlots.size() >= 3 || hadItemWithNoStorageSpace)) {
                        StationRegistry.get().markStorageReadOnlyForDeposit(chestPos);
                        GtnhRtsMod.LOG.info("[StorageDeposit] Marked storage@{} read-only/full for deposits (rejections={}, noSpace={})",
                                chestPos, rejectedPlayerSlots.size(), hadItemWithNoStorageSpace);
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                return Status.DONE;
            }
        }
        return Status.RUNNING;
    }

    private boolean shouldKeep(ItemStack st) {
        for (ItemKey k : keepForNextStage) {
            if (ItemKeyAdapter.stackMatches(st, k)) {
                return true;
            }
        }
        return false;
    }

    private static Slot findStorageDest(ContainerSlotAdapter slots, ItemStack sample) {
        Slot empty = null;
        for (Slot s : slots.storageSlots) {
            if (!s.isItemValid(sample)) continue;
            ItemStack cur = s.getStack();
            if (cur == null) {
                if (empty == null) empty = s;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                    && cur.stackSize + sample.stackSize <= cur.getMaxStackSize()) {
                return s;
            }
        }
        return empty;
    }

    @Override
    public String getStatusText() {
        if (phase == Phase.WALK_AND_OPEN) return walkAction.getStatusText();
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.offloading",
                "Offloading overflow items (%d) to Storage @%s", depositedCount, chestPos);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        walkAction.cancel(mc);
        clicker.clear();
        com.gtnhrts.execution.HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
