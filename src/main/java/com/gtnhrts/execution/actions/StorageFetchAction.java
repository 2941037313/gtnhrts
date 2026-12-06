package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.compat.StorageDrawerBridge;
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
import net.minecraftforge.common.util.ForgeDirection;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Walks to a known storage chest or Storage Drawer, extracts needed items via legit
 * {@code windowClick} (chests) or Storage Drawers' official {@code BlockClickMessage} (drawers),
 * and updates {@link StationRegistry} cache cleanly.
 */
public final class StorageFetchAction implements IExecutionStep {
    public static final int MAX_WITHDRAW_PACKETS_PER_VISIT = 256;

    /** Pure-Java headless-testable withdraw packet budget policy. */
    public static final class WithdrawCapPolicy {
        private WithdrawCapPolicy() {}

        public static boolean canSendNextWithdraw(int actionsSentSoFar) {
            return actionsSentSoFar >= 0 && actionsSentSoFar < MAX_WITHDRAW_PACKETS_PER_VISIT;
        }
    }

    private enum Phase {
        INIT,
        WIRELESS_OPEN,
        BACKPACK_OPEN,
        WALK_AND_OPEN,
        FETCHING,
        CLOSING,
        DRAWER_WALK,
        DRAWER_FETCHING
    }

    private final BlockPos3 chestPos;
    private final Map<ItemKey, Integer> remainingToTake;
    private BlockPos3 nextTargetHint;
    private final WalkAndOpenAction walkAction;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private Phase phase = Phase.INIT;
    private int syncWaitTicks;
    private int postFetchSettleTicks;
    private boolean fetchedAnything;
    private boolean loggedOpen;
    private int drawerCooldownTicks;
    private int drawerClicksDone;
    private int drawerStallTicks;
    private int drawerPendingSyncTicks;
    private int drawerLastInvCount = -1;
    private ItemKey drawerLastKey;
    private int lastLoggedDrawerSlot = -2;
    private int wirelessWaitTicks;
    private int wirelessRetries;
    private int ae2CooldownTicks;
    private int ae2LastInvCount = -1;
    private ItemKey ae2LastKey;
    private int ae2StallCount;
    private int ae2PacketsSent;
    private int totalFetchedCount;
    private String failureReason = "";

    public StorageFetchAction(BlockPos3 chestPos, Map<ItemKey, Integer> neededItems) {
        this(chestPos, neededItems, null);
    }

    public StorageFetchAction(BlockPos3 chestPos, Map<ItemKey, Integer> neededItems, BlockPos3 nextTargetHint) {
        this.chestPos = chestPos;
        this.remainingToTake = new LinkedHashMap<>(neededItems);
        this.nextTargetHint = nextTargetHint;
        this.walkAction = new WalkAndOpenAction(chestPos,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage", "Storage"),
                nextTargetHint);
    }

    public BlockPos3 getChestPos() {
        return chestPos;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    public void setNextTargetHint(BlockPos3 nextTargetHint) {
        this.nextTargetHint = nextTargetHint;
        this.walkAction.setNextTargetHint(nextTargetHint);
    }

    public StorageFetchAction withNextTargetHint(BlockPos3 hint) {
        setNextTargetHint(hint);
        return this;
    }

    public int getTotalFetchedCount() {
        return totalFetchedCount;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                if (StationRegistry.AE2_WIRELESS_POS.equals(chestPos)) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    phase = Phase.WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                if (com.gtnhrts.compat.BackpackStorageBridge.isVirtualBackpackPos(chestPos)) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    phase = Phase.BACKPACK_OPEN;
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                if (StorageDrawerBridge.isDrawerTile(te)) {
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    if (isWithinDrawerReach(mc)) {
                        phase = Phase.DRAWER_FETCHING;
                    } else {
                        BlockPos3 standGoal = computeDrawerFrontStandPos(mc, te);
                        BaritoneEngine.get().setGoalAndPath(
                                new Goals.GoalNear(standGoal, computeDrawerApproachRadius(nextTargetHint)));
                        phase = Phase.DRAWER_WALK;
                    }
                } else {
                    phase = Phase.WALK_AND_OPEN;
                }
                return Status.RUNNING;
            }

            case WIRELESS_OPEN: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (com.gtnhrts.compat.UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    phase = Phase.FETCHING;
                    syncWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    return Status.RUNNING;
                }
                if (wirelessWaitTicks > 0) {
                    wirelessWaitTicks--;
                    return Status.RUNNING;
                }
                if (wirelessRetries >= 6) {
                    failureReason = "Failed to open AE2 Wireless Terminal (check power/range/link)";
                    com.gtnhrts.execution.HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                int res = com.gtnhrts.compat.UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc);
                if (res < 0) {
                    failureReason = "Missing linked AE2 Wireless Terminal in inventory";
                    return Status.FAILED;
                }
                if (res > 0) {
                    com.gtnhrts.execution.HeadlessContainerHelper.markAutoContainerOpenRequested();
                }
                wirelessRetries++;
                wirelessWaitTicks = (res == 0) ? 3 : 12;
                return Status.RUNNING;
            }

            case BACKPACK_OPEN: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    phase = Phase.FETCHING;
                    syncWaitTicks = 0;
                    return Status.RUNNING;
                }
                if (wirelessWaitTicks > 0) {
                    wirelessWaitTicks--;
                    return Status.RUNNING;
                }
                if (wirelessRetries >= 6) {
                    failureReason = "Failed to open carried/worn backpack @" + chestPos;
                    com.gtnhrts.execution.HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.FAILED;
                }
                int res = com.gtnhrts.compat.BackpackStorageBridge.tryOpenVirtualBackpack(mc, chestPos);
                if (res < 0) {
                    failureReason = "Carried/worn backpack no longer present @" + chestPos;
                    return Status.FAILED;
                }
                if (res > 0) {
                    com.gtnhrts.execution.HeadlessContainerHelper.markAutoContainerOpenRequested();
                }
                wirelessRetries++;
                wirelessWaitTicks = (res == 0) ? 3 : 10;
                return Status.RUNNING;
            }

            case DRAWER_WALK: {
                if (isWithinDrawerReach(mc)) {
                    BaritoneEngine.get().cancel();
                    phase = Phase.DRAWER_FETCHING;
                    return Status.RUNNING;
                }
                BaritoneEngine.State bst = BaritoneEngine.get().getState();
                if (bst == BaritoneEngine.State.ARRIVED) {
                    if (isWithinDrawerReach(mc)) {
                        phase = Phase.DRAWER_FETCHING;
                        return Status.RUNNING;
                    }
                    TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                    BlockPos3 standGoal = computeDrawerFrontStandPos(mc, te);
                    BaritoneEngine.get().setGoalAndPath(new Goals.GoalNear(standGoal, 1));
                    return Status.RUNNING;
                }
                if (bst == BaritoneEngine.State.FAILED) {
                    failureReason = "Cannot path to Storage Drawer @" + chestPos + ": "
                            + BaritoneEngine.get().getLastFailureReason();
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case DRAWER_FETCHING: {
                if (drawerCooldownTicks > 0) {
                    drawerCooldownTicks--;
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                if (!StorageDrawerBridge.isDrawerTile(te)) {
                    StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                    return Status.DONE;
                }
                if (!isWithinDrawerReach(mc)) {
                    BlockPos3 standGoal = computeDrawerFrontStandPos(mc, te);
                    BaritoneEngine.get().setGoalAndPath(
                            new Goals.GoalNear(standGoal, computeDrawerApproachRadius(nextTargetHint)));
                    phase = Phase.DRAWER_WALK;
                    return Status.RUNNING;
                }

                // Measure real inventory delta from the previous click so remaining count stays exact!
                if (drawerLastKey != null && drawerLastInvCount >= 0) {
                    int nowCount = countInPlayerMainInv(mc, drawerLastKey);
                    int gained = Math.max(0, nowCount - drawerLastInvCount);
                    if (gained > 0) {
                        int prevNeed = remainingToTake.getOrDefault(drawerLastKey, 0);
                        remainingToTake.put(drawerLastKey, Math.max(0, prevNeed - gained));
                        totalFetchedCount += drawerLastKey.isFluid() ? Math.max(1, (gained + 999) / 1000) : gained;
                        drawerStallTicks = 0;
                        drawerPendingSyncTicks = 0;
                        fetchedAnything = true;
                        drawerLastKey = null;
                        drawerLastInvCount = -1;
                    } else {
                        drawerPendingSyncTicks++;
                        if (drawerPendingSyncTicks < 8) {
                            // Wait up to 8 ticks for integrated/remote server S2FPacketSetSlot before re-clicking
                            return Status.RUNNING;
                        }
                        drawerPendingSyncTicks = 0;
                        drawerStallTicks++;
                        if (drawerStallTicks >= 4) {
                            // Stop retrying this key if inventory is full or drawer is empty/locked
                            remainingToTake.put(drawerLastKey, 0);
                            drawerStallTicks = 0;
                        }
                        drawerLastKey = null;
                        drawerLastInvCount = -1;
                    }
                }

                if (!WithdrawCapPolicy.canSendNextWithdraw(drawerClicksDone)) {
                    StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                    return Status.DONE;
                }

                // Find next needed ItemKey present in this Storage Drawer
                for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                    int need = req.getValue();
                    if (need <= 0) continue;
                    ItemKey key = req.getKey();
                    StorageDrawerBridge.SlotMatch match = StorageDrawerBridge.findMatchingSlot(te, key);
                    if (match == null || match.storedCount <= 0) continue;

                    int freeSpace = countPlayerMainInvSpaceFor(mc, match.prototype);
                    if (freeSpace <= 0) {
                        failureReason = "Player inventory full while fetching " + key.displayName + " from Drawer @" + chestPos;
                        return Status.FAILED;
                    }

                    int maxStack = Math.max(1, match.prototype.getMaxStackSize());
                    int itemsNeeded;
                    if (key.isFluid()) {
                        net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(match.prototype);
                        int perCellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        itemsNeeded = Math.max(1, (need + perCellMb - 1) / perCellMb);
                    } else {
                        itemsNeeded = need;
                    }

                    // For solid materials, take a full stack whenever >=16 needed and inventory has space;
                    // for fluid cells, only take a full stack when a full stack of cells is genuinely needed.
                    boolean takeFullStack = key.isFluid()
                            ? (itemsNeeded >= maxStack && freeSpace >= maxStack)
                            : (itemsNeeded >= maxStack || (itemsNeeded >= 16 && freeSpace >= maxStack));
                    if (takeFullStack && freeSpace < maxStack) {
                        takeFullStack = false;
                    }

                    int side = StorageDrawerBridge.getFrontSide(te);
                    float[] hit = StorageDrawerBridge.computeHitCoordsForSlot(mc.theWorld, chestPos, te, match.slotIndex);
                    drawerLastKey = key;
                    drawerLastInvCount = countInPlayerMainInv(mc, key);

                    boolean sent = StorageDrawerBridge.sendTakeClick(mc, chestPos, side, hit[0], hit[1], hit[2], takeFullStack);
                    if (!sent) {
                        failureReason = "Failed to click Storage Drawer @" + chestPos;
                        return Status.FAILED;
                    }
                    drawerClicksDone++;
                    drawerPendingSyncTicks = 0;
                    drawerCooldownTicks = 2; // Minimum 2 ticks for server inventory sync packet
                    if (!loggedOpen || match.slotIndex != lastLoggedDrawerSlot) {
                        loggedOpen = true;
                        lastLoggedDrawerSlot = match.slotIndex;
                        GtnhRtsMod.LOG.info("[StorageFetch] Withdrawing from Storage Drawer@{} slot={} side={} hit=({},{},{}) item={} need={} takeStack={}",
                                chestPos, match.slotIndex, side, hit[0], hit[1], hit[2], key.displayName, need, takeFullStack);
                    }
                    return Status.RUNNING;
                }

                // All needed items from this drawer satisfied!
                StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, chestPos);
                return Status.DONE;
            }

            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = walkAction.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.FETCHING;
                }
                return Status.RUNNING;
            }

            case FETCHING: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    failureReason = "Storage GUI closed unexpectedly";
                    return Status.FAILED;
                }
                if (!clicker.isIdle()) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (!clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                // Special path for Applied Energistics 2 ME Terminals & Wireless Terminals (ContainerMEMonitorable) (#74/#75)
                if (com.gtnhrts.compat.UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    if (ae2CooldownTicks > 0) {
                        ae2CooldownTicks--;
                        return Status.RUNNING;
                    }
                    // Measure REAL inventory delta after server processed the previous AE2 PacketInventoryAction!
                    if (ae2LastKey != null && ae2LastInvCount >= 0) {
                        int nowCount = countInPlayerMainInv(mc, ae2LastKey);
                        int gained = Math.max(0, nowCount - ae2LastInvCount);
                        if (gained > 0) {
                            int prevNeed = remainingToTake.getOrDefault(ae2LastKey, 0);
                            remainingToTake.put(ae2LastKey, Math.max(0, prevNeed - gained));
                            totalFetchedCount += ae2LastKey.isFluid() ? Math.max(1, (gained + 999) / 1000) : gained;
                            ae2StallCount = 0;
                            fetchedAnything = true;
                        } else {
                            ae2StallCount++;
                            if (ae2StallCount >= 4) {
                                if (!fetchedAnything) {
                                    failureReason = "Player inventory full or AE2 withdraw stalled while fetching " + ae2LastKey.displayName;
                                    ae2LastKey = null;
                                    ae2LastInvCount = -1;
                                    phase = Phase.CLOSING;
                                    return Status.RUNNING;
                                }
                                remainingToTake.put(ae2LastKey, 0);
                                ae2StallCount = 0;
                            }
                        }
                        ae2LastKey = null;
                        ae2LastInvCount = -1;
                    }
                    if (!WithdrawCapPolicy.canSendNextWithdraw(ae2PacketsSent)) {
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                    for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                        int need = req.getValue();
                        if (need <= 0) continue;
                        ItemKey key = req.getKey();
                        if (!hasPlayerMainInvSpaceForKey(mc, key)) {
                            if (!fetchedAnything) {
                                failureReason = "Player inventory full while fetching " + key.displayName;
                            }
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        int itemsNeeded = key.isFluid() ? Math.max(1, (need + 999) / 1000) : need;
                        int before = countInPlayerMainInv(mc, key);
                        // SHIFT_CLICK pulls up to 1 stack directly to inventory; PICKUP_SINGLE pulls 1 item to cursor (then ensureCursorEmpty stores it!)
                        boolean fullStack = itemsNeeded >= 16;
                        if (com.gtnhrts.compat.UnifiedStorageBridge.tryWithdrawFromOpenAe2Terminal(mc, open, key, fullStack)) {
                            if (!loggedOpen) {
                                loggedOpen = true;
                                GtnhRtsMod.LOG.info("[StorageFetch] AE2 Terminal@{} withdrawing {}x {} (fullStack={})",
                                        chestPos, itemsNeeded, key.displayName, fullStack);
                            }
                            ae2LastKey = key;
                            ae2LastInvCount = before;
                            ae2PacketsSent++;
                            ae2CooldownTicks = 2;
                            return Status.RUNNING;
                        }
                    }
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                TileEntity te = mc.theWorld.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                WorldStation station = StationRegistry.get().getStationAt(chestPos);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);

                int nonEmptyStorage = 0;
                for (Slot s : slots.storageSlots) {
                    if (s.getHasStack()) nonEmptyStorage++;
                }
                // Wait for S30PacketWindowItems before concluding a chest is empty and clobbering cache
                if (nonEmptyStorage == 0 && !fetchedAnything && syncWaitTicks < 20) {
                    syncWaitTicks++;
                    return Status.RUNNING;
                }

                // Refresh cache with live container contents
                StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                if (!loggedOpen) {
                    loggedOpen = true;
                    GtnhRtsMod.LOG.info("[StorageFetch] Chest@{} container={} storageSlots={} (nonEmpty={}) playerSlots={} need={}",
                            chestPos, open.getClass().getSimpleName(), slots.storageSlots.size(), nonEmptyStorage,
                            slots.playerSlots.size(), remainingToTake);
                }

                // Find next still-needed item present in this storage
                boolean queuedAny = false;
                for (Map.Entry<ItemKey, Integer> req : remainingToTake.entrySet()) {
                    int need = req.getValue();
                    if (need <= 0) continue;
                    ItemKey key = req.getKey();
                    // Pick best-matching chest slot: for partial fluid requests (e.g. 144L / 432L), prefer exact/smallest fitting cell!
                    Slot chosenSlot = null;
                    int bestSmallFluidMb = Integer.MAX_VALUE;
                    for (Slot s : slots.storageSlots) {
                        ItemStack st = s.getStack();
                        if (st == null || st.stackSize <= 0) continue;
                        if (!ItemKeyAdapter.stackMatches(st, key)) continue;
                        if (key.isFluid()) {
                            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                            int perCellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                            if (perCellMb == need) {
                                chosenSlot = s;
                                break;
                            }
                            if (need < 1000 && perCellMb >= need && perCellMb < bestSmallFluidMb) {
                                bestSmallFluidMb = perCellMb;
                                chosenSlot = s;
                            } else if (chosenSlot == null) {
                                chosenSlot = s;
                            }
                        } else {
                            chosenSlot = s;
                            break;
                        }
                    }
                    if (chosenSlot != null) {
                        Slot s = chosenSlot;
                        ItemStack st = s.getStack();
                        Slot dest = findPlayerDestinationSlot(slots, st);
                        if (dest == null) {
                            failureReason = "Player inventory full while fetching " + key.displayName;
                            phase = Phase.CLOSING;
                            return Status.RUNNING;
                        }
                        int dstSpace = dest.getHasStack()
                                ? (dest.getStack().getMaxStackSize() - dest.getStack().stackSize)
                                : st.getMaxStackSize();
                        int maxFit = Math.max(1, Math.min(st.stackSize, dstSpace));
                        int takeItems;
                        int satisfiedAmount;
                        if (key.isFluid()) {
                            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                            int perCellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                            int cellsNeeded = Math.max(1, (need + perCellMb - 1) / perCellMb);
                            takeItems = Math.min(maxFit, cellsNeeded);
                            satisfiedAmount = takeItems * perCellMb;
                        } else {
                            takeItems = Math.min(need, maxFit);
                            satisfiedAmount = takeItems;
                        }
                        int totalSpaceForStack = countPlayerSpaceFor(slots, st);
                        if (takeItems >= st.stackSize && totalSpaceForStack >= st.stackSize) {
                            GtnhRtsMod.LOG.info("[StorageFetch] Shift-taking {}x {} (slot {}, satisfies {})",
                                    takeItems, key.displayName, s.slotNumber, satisfiedAmount);
                            clicker.enqueueShiftClick(open, s.slotNumber);
                        } else {
                            GtnhRtsMod.LOG.info("[StorageFetch] Moving {}x {} (slot {} -> {}, dstSpace={}, satisfies {})",
                                    takeItems, key.displayName, s.slotNumber, dest.slotNumber, dstSpace, satisfiedAmount);
                            clicker.enqueueMoveExact(open, s, dest, takeItems);
                        }
                        req.setValue(Math.max(0, need - satisfiedAmount));
                        fetchedAnything = true;
                        totalFetchedCount += takeItems;
                        postFetchSettleTicks = 0;
                        queuedAny = true;
                    }
                    if (queuedAny) break;
                }

                if (!queuedAny) {
                    postFetchSettleTicks++;
                    if (postFetchSettleTicks >= 2) {
                        phase = Phase.CLOSING;
                    }
                }
                return Status.RUNNING;
            }

            case CLOSING: {
                Container open = com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    StationRegistry.get().recordOpenStorageContainer(chestPos, open);
                    com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
            }
        }
        return Status.RUNNING;
    }

    private static Slot findPlayerDestinationSlot(ContainerSlotAdapter slots, ItemStack sample) {
        Slot empty = null;
        for (Slot s : slots.playerSlots) {
            ItemStack cur = s.getStack();
            if (cur == null) {
                if (empty == null) empty = s;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                    && cur.stackSize < cur.getMaxStackSize()) {
                return s;
            }
        }
        return empty;
    }

    private static int countPlayerSpaceFor(ContainerSlotAdapter slots, ItemStack sample) {
        int space = 0;
        int maxStack = Math.max(1, sample.getMaxStackSize());
        for (Slot s : slots.playerSlots) {
            ItemStack cur = s.getStack();
            if (cur == null) {
                space += maxStack;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                    && cur.stackSize < maxStack) {
                space += (maxStack - cur.stackSize);
            }
        }
        return space;
    }

    private boolean isWithinDrawerReach(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        // Mirrors TileEntityDrawers.onBlockClicked reach check: player.getDistanceSq(x+0.5, y-1, z+0.5) <= (reach+1)^2 (~30.25)
        double dx = mc.thePlayer.posX - (chestPos.x + 0.5D);
        double dy = mc.thePlayer.posY - (chestPos.y - 1.0D);
        double dz = mc.thePlayer.posZ - (chestPos.z + 0.5D);
        return dx * dx + dy * dy + dz * dz <= 20.0D;
    }

    public static int computeDrawerApproachRadius(BlockPos3 nextTargetHint) {
        return (nextTargetHint != null && !WorldStation.isZeroWalkVirtualStorage(nextTargetHint)) ? 1 : 2;
    }

    /**
     * Pure-Java stand-goal bias for {@code DRAWER_WALK}: shifts the front stand tile up to 1 block laterally/outward
     * toward {@code nextTargetHint} while staying strictly inside {@code TileEntityDrawers.onBlockClicked} reach.
     */
    public static BlockPos3 biasDrawerStandGoal(BlockPos3 frontStandPos,
                                                BlockPos3 drawerPos,
                                                int frontOffsetX,
                                                int frontOffsetZ,
                                                BlockPos3 nextTargetHint) {
        if (frontStandPos == null || drawerPos == null
                || nextTargetHint == null || WorldStation.isZeroWalkVirtualStorage(nextTargetHint)) {
            return frontStandPos;
        }
        int hx = nextTargetHint.x - frontStandPos.x;
        int hz = nextTargetHint.z - frontStandPos.z;
        int tx = (frontOffsetX == 0) ? Integer.signum(hx) : 0;
        int tz = (frontOffsetZ == 0) ? Integer.signum(hz) : 0;
        int ox = (hx * frontOffsetX > 1) ? Integer.signum(frontOffsetX) : 0;
        int oz = (hz * frontOffsetZ > 1) ? Integer.signum(frontOffsetZ) : 0;
        if (tx == 0 && tz == 0 && ox == 0 && oz == 0) {
            return frontStandPos;
        }
        BlockPos3 cand = new BlockPos3(frontStandPos.x + tx + ox, frontStandPos.y, frontStandPos.z + tz + oz);
        double dx = (double) cand.x - (double) drawerPos.x;
        double dy = (double) cand.y - ((double) drawerPos.y - 1.0D);
        double dz = (double) cand.z - (double) drawerPos.z;
        if (dx * dx + dy * dy + dz * dz <= 18.0D) {
            return cand;
        }
        return frontStandPos;
    }

    private BlockPos3 computeDrawerFrontStandPos(Minecraft mc, TileEntity te) {
        int side = StorageDrawerBridge.getFrontSide(te);
        ForgeDirection fd = ForgeDirection.getOrientation(side);
        int offX = fd.offsetY == 0 ? fd.offsetX : 0;
        int offZ = fd.offsetY == 0 ? fd.offsetZ : 0;
        int fx = chestPos.x + offX;
        int fz = chestPos.z + offZ;
        // Drop Y down to floor level so 3-4 block tall drawer walls always produce a walkable stand goal in front of the wall!
        int fy = chestPos.y;
        if (mc != null && mc.theWorld != null) {
            int minDrop = Math.max(1, chestPos.y - 4);
            while (fy > minDrop && mc.theWorld.isAirBlock(fx, fy - 1, fz)) {
                fy--;
            }
        }
        BlockPos3 base = new BlockPos3(fx, fy, fz);
        BlockPos3 biased = biasDrawerStandGoal(base, chestPos, offX, offZ, nextTargetHint);
        if (!biased.equals(base) && mc != null && mc.theWorld != null) {
            if (mc.theWorld.isAirBlock(biased.x, biased.y, biased.z)
                    && mc.theWorld.isAirBlock(biased.x, biased.y + 1, biased.z)
                    && !mc.theWorld.isAirBlock(biased.x, biased.y - 1, biased.z)) {
                return biased;
            }
            return base;
        }
        return biased;
    }

    private static int countInPlayerMainInv(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || key == null) return 0;
        int total = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            if (!ItemKeyAdapter.stackMatches(st, key)) continue;
            if (key.isFluid()) {
                net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                int perCell = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                total += perCell * st.stackSize;
            } else {
                total += st.stackSize;
            }
        }
        return total;
    }

    private static boolean hasPlayerMainInvSpaceForKey(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        for (ItemStack cur : mc.thePlayer.inventory.mainInventory) {
            if (cur == null || cur.stackSize <= 0) return true;
            if (key != null && !key.isFluid() && ItemKeyAdapter.stackMatches(cur, key)
                    && cur.stackSize < cur.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private static int countPlayerMainInvSpaceFor(Minecraft mc, ItemStack sample) {
        if (mc == null || mc.thePlayer == null || sample == null) return 0;
        int maxStack = Math.max(1, sample.getMaxStackSize());
        int space = 0;
        for (ItemStack cur : mc.thePlayer.inventory.mainInventory) {
            if (cur == null) {
                space += maxStack;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)
                    && cur.stackSize < maxStack) {
                space += (maxStack - cur.stackSize);
            }
        }
        return space;
    }

    @Override
    public String getStatusText() {
        if (StationRegistry.AE2_WIRELESS_POS.equals(chestPos) || (chestPos != null && chestPos.y < -500)) {
            return com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.fetching_ae2", "Fetching materials from AE2 Wireless Terminal");
        }
        if (phase == Phase.WALK_AND_OPEN) return walkAction.getStatusText();
        if (phase == Phase.DRAWER_WALK) {
            return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.walking", "Walking to %s @%s",
                    com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.storage_drawer", "Storage Drawer"), chestPos);
        }
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.fetching", "Fetching materials from Storage @%s", chestPos);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        walkAction.cancel(mc);
        BaritoneEngine.get().cancel();
        clicker.clear();
        com.gtnhrts.execution.HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
