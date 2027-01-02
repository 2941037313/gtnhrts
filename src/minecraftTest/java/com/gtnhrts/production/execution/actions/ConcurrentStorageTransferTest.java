package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConcurrentStorageTransferTest {
    private final Minecraft mc = mock(Minecraft.class);
    private final NetHandlerPlayClient link = mock(NetHandlerPlayClient.class);
    private final EntityClientPlayerMP player = mock(EntityClientPlayerMP.class);
    private final InventoryPlayer bag = new InventoryPlayer(player);
    private int slotCapacity = 64;
    private final InventoryBasic chest = new InventoryBasic("output", false, 27) {
        @Override public int getInventoryStackLimit() { return slotCapacity; }
    };
    private final ContainerChest window = new ContainerChest(bag, chest);
    private final List<Slot> storage = IntStream.range(0, 27).mapToObj(window::getSlot).toList();
    private final List<Slot> players = IntStream.range(27, 63).mapToObj(window::getSlot).toList();
    private final Item item = new Item();
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final ClickReceipts receipts = ClickReceipts.live();
    private short id;

    @Test void infinityChestRefillsTargetWhilePreviousOreStackLeaves() {
        var src = players.get(0);
        var dst = storage.get(1);
        src.putStack(new ItemStack(item, 64));
        storage.get(0).putStack(new ItemStack(item, 32));
        var move = new StorageTransferBalance(window, chest, src.getStack(), 64, players, storage);
        move.trackSplit(src, dst);
        doAnswer(call -> {
            bag.setItemStack(null);
            receipts.sent(link, 7, 1, 0, 0, ++id);
            return null;
        }).when(mc.playerController).windowClick(eq(7), eq(1), eq(0), eq(0), same(player));
        clicks.enqueueDeposit(window, src, dst, 64);
        for (int i = 0; i < 12 && id < 2; i++) {
            move.dispatch(mc, clicks, true);
            move.allowLineDeposit(bag);
            if (id == 1) {
                receipts.confirmed(link, 7, id, true);
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
                receipts.reset();
            }
        }
        assertEquals(2, id);
        receipts.confirmed(link, 7, id, false);
        storage.get(0).putStack(null);
        dst.putStack(new ItemStack(item, 64));
        receipts.windowApplied(link, window, 7);
        assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(link, window, 7));
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.RESYNCED, receipts.poll(link, window, 7));
        assertEquals(64, move.moved(window, chest, players, storage, false));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void partialShiftNeedsAcceptedBatchAndRealInventoryAfterClose(boolean deposit) {
        var from = deposit ? players : storage;
        var to = deposit ? storage : players;
        var sample = new ItemStack(item, 12);
        from.get(0).putStack(sample);
        for (var slot : to) slot.putStack(new ItemStack(item, 64));
        to.get(0).putStack(new ItemStack(item, 60));
        var balance = new StorageTransferBalance(window, chest, sample, 12, from, to);
        clicks.enqueueStorageShift(window, from.get(0).slotNumber);
        balance.dispatch(mc, clicks, deposit);
        assertEquals(1, id);
        assertEquals(-1, balance.afterClose(mc, deposit), "client prediction");
        receipts.confirmed(link, 7, id, true);
        assertEquals(ClickReceipts.Outcome.UNKNOWN, receipts.poll(link, null, 0));
        chest.setInventorySlotContents(0, null);
        assertEquals(4, balance.afterClose(mc, deposit));
        bag.setInventorySlotContents(9, null);
        assertEquals(-1, balance.afterClose(mc, deposit));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {4, 64})
    void rejectedInfinityPickupRequiresReplacementWindowAndCursorBeforeCreditingBag(int remaining) {
        slotCapacity = 4096;
        cappedPickup(1732, 64);
        bag.mainInventory[9] = new ItemStack(item, 64);
        bag.mainInventory[10] = new ItemStack(item, 64);
        var src = storage.get(0);
        var dst = players.get(2);
        var move = new StorageTransferBalance(window, chest, src.getStack(), 4, storage, players);
        move.trackSplit(src, dst);
        OutputPickup.enqueue(clicks, window, src, dst, 4, false);
        move.dispatch(mc, clicks, false);
        assertEquals(1668, src.getStack().stackSize);
        receipts.confirmed(link, 7, id, false);
        src.getStack().stackSize = 1728;
        receipts.windowApplied(link, window, 7);
        var held = bag.getItemStack();
        assertEquals(64, held.stackSize);
        assertEquals(-1, move.resyncedQuota(window, chest, link, held, 1728, remaining));
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 7));
        assertEquals(-1, move.resyncedQuota(window, chest, new Object(), held, 1728, remaining));
        assertEquals(-1, move.resyncedQuota(new ContainerChest(bag, chest), chest, link, held, 1728, remaining));
        assertEquals(-1, move.resyncedQuota(window, chest, link, new ItemStack(new Item(), 64), 1728, remaining));
        assertEquals(-1, move.resyncedQuota(window, chest, link, held, 1728, 0));
        assertEquals(remaining, move.resyncedQuota(window, chest, link, held, 1728, remaining));
        int[] credit = {0};
        if (remaining < 64) assertNull(move.recoverOutput(mc, window, chest, clicks, remaining, 1728,
                false, () -> true, n -> fail()));
        var repair = move.recoverOutput(mc, window, chest, clicks, remaining, 1728, true, () -> true, n -> credit[0] += n);
        assertNotNull(repair);
        receipts.reset();
        assertEquals(0, credit[0]);
        boolean done = false;
        for (int i = 0; i < 80 && !done; i++) {
            short before = id;
            done = repair.tick(mc);
            if (id != before) {
                assertEquals(0, credit[0]);
                receipts.confirmed(link, 7, id, true);
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
                receipts.reset();
            }
        }
        assertTrue(done);
        assertNull(bag.getItemStack());
        assertEquals(remaining, credit[0]);
        assertEquals(128 + remaining, MachineTransfer.carried(bag, new ItemStack(item)));
        assertEquals(1792 - remaining, src.getStack().stackSize);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void correctedShiftOfEightNeedsBothSidesAndNeverCreditsThePredictedTen(boolean deposit) {
        var from = deposit ? players : storage;
        var to = deposit ? storage : players;
        var source = from.get(0);
        var stack = new ItemStack(item, 10);
        source.putStack(stack);
        var transfer = new StorageTransferBalance(window, chest, stack, 10, from, to);
        clicks.enqueueStorageShift(window, source.slotNumber);
        settle(transfer, deposit);
        Slot target = to.stream().filter(Slot::getHasStack).findFirst().orElseThrow();
        target.putStack(new ItemStack(item, 8));
        assertEquals(-1, transfer.corrected(window, chest, from, to, false));
        source.putStack(new ItemStack(item, 2));
        assertEquals(8, transfer.corrected(window, chest, from, to, false));
        assertEquals(-1, transfer.corrected(window, new Object(), from, to, false));
        assertEquals(1, id);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,8", "true,8", "false,0", "true,0"})
    void rejectedShiftSettlesOnlyAfterWindowAndCursorWithoutRepeating(boolean deposit, int actual) {
        var from = deposit ? players : storage;
        var to = deposit ? storage : players;
        var source = from.get(0);
        source.putStack(new ItemStack(item, 10));
        var move = new StorageTransferBalance(window, chest, source.getStack(), 10, from, to);
        clicks.enqueueStorageShift(window, source.slotNumber);
        move.dispatch(mc, clicks, deposit);
        receipts.confirmed(link, 7, id, false);
        var target = to.stream().filter(Slot::getHasStack).findFirst().orElseThrow();
        target.putStack(actual == 0 ? null : new ItemStack(item, actual));
        source.putStack(new ItemStack(item, 10 - actual));
        receipts.windowApplied(link, window, 7);
        assertEquals(ClickReceipts.Outcome.PENDING, receipts.poll(link, window, 7));
        assertEquals(-1, move.corrected(window, chest, from, to, false));
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.RESYNCED, receipts.poll(link, window, 7));
        receipts.reset();
        assertEquals(actual, move.corrected(window, chest, from, to, false));
        assertEquals(1, id);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void serverMovesEightWhenTheClientPredictedOnlyFour(boolean deposit) {
        var from = deposit ? players : storage;
        var to = deposit ? storage : players;
        var source = from.get(0);
        source.putStack(new ItemStack(item, 10));
        var target = to.get(0);
        doAnswer(call -> {
            source.putStack(new ItemStack(item, 6));
            target.putStack(new ItemStack(item, 4));
            receipts.sent(link, 7, source.slotNumber, 0, 1, ++id);
            return null;
        }).when(mc.playerController).windowClick(eq(7), eq(source.slotNumber), eq(0), eq(1), same(player));
        var move = new StorageTransferBalance(window, chest, source.getStack(), 10, from, to);
        clicks.enqueueStorageShift(window, source.slotNumber);
        move.dispatch(mc, clicks, deposit);
        assertEquals(6, source.getStack().stackSize);
        receipts.confirmed(link, 7, id, false);
        source.putStack(new ItemStack(item, 2));
        target.putStack(new ItemStack(item, 8));
        receipts.windowApplied(link, window, 7);
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.RESYNCED, receipts.poll(link, window, 7));
        receipts.reset();
        assertEquals(8, move.moved(window, chest, from, to, false));
        // 到账后管道已经补回或转走东西。既不能把 8 改回 4，也不能再补点一次。
        storage.get(0).putStack(deposit ? null : new ItemStack(item, 10));
        assertEquals(8, move.moved(window, chest, from, to, false));
        assertEquals(8, move.afterClose(mc, deposit));
        if (!deposit) assertEquals(8, move.confirmedOutput(8));
        assertEquals(1, id);
    }

    @Test void filledCellPickupCreditsOnlyCompleteContainersThatLeftTheOutput() {
        var pickup = new StorageFetchAction.TankPickup(ItemKey.fluid("water"), 4000, 10000, 10);
        assertEquals(8, pickup.receivedCells(12000, 2));
        assertEquals(0, pickup.receivedCells(4000, 10));
        assertEquals(-1, pickup.receivedCells(12000, 1));
        assertEquals(-1, pickup.receivedCells(12500, 2));
    }

    @Test void acceptedShiftWithoutInventoryGainChangesSourceButCreditsNothing() {
        var sample = new ItemStack(item, 6);
        storage.get(0).putStack(sample);
        var move = new StorageTransferBalance(window, chest, sample, 6, storage, players);
        clicks.enqueueStorageShift(window, 0);
        move.dispatch(mc, clicks, false);
        assertFalse(move.shiftedAway(window, chest, link));
        receipts.confirmed(link, 7, id, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
        assertFalse(move.shiftedAway(window, chest, link));
        bag.clearInventory(null, -1);
        assertTrue(move.shiftedAway(window, chest, link));
        assertFalse(move.shiftedAway(window, new Object(), link));
        assertEquals(0, move.confirmedOutput(0));
    }

    @Test void losingTheOnlyExternalChestDoesNotLoseReceiptsOrTheOriginalFloor() {
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var box = new BlockPos3(12, 74, 37);
        var machine = WorldStation.gtMachine(box.up(), "gt.recipe.ore", "Hammer", 3, 0, -1);
        var recipe = new RecipeStep("ore", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(), List.of(), false, ItemKey.of("test:ore"), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, machine, 481, 481,
                Map.of(), List.of()), machine, 0);
        run.loadedOnce = true;
        run.collectedOutput = 32;
        run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(machine.pos, null, 13));
        var adjacent = new AdjacentOutput();
        adjacent.collect(run);
        assertEquals(IExecutionStep.Status.DONE, adjacent.visit(mc, run, n -> fail("no new receipt")));
        assertEquals(32, run.collectedOutput);
        assertEquals(13, run.outputBoxes.get(box).initialCount());
        assertFalse(run.isComplete());
    }

    @Test void adjacentChestGrewFromTenToElevenWhileNineteenWereDue() throws Exception {
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var box = new BlockPos3(7, 74, 39);
        var machine = WorldStation.gtMachine(box.up(), "gt.recipe.ore", "Hammer", 3, 0, -1);
        var key = ItemKey.of("test:dust");
        var recipe = new RecipeStep("dust", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(), List.of(), false, key, 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, machine, 384, 384,
                Map.of(), List.of()), machine, 0);
        run.collectedOutput = 365;
        run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(machine.pos, null, 0));
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        when(mc.theWorld.getTileEntity(box.x, box.y, box.z)).thenReturn(tile);
        run.baselineOutputHosts.put(box, new ActiveMachineRun.OutputHost(tile, link, null));
        chest.setInventorySlotContents(0, new ItemStack(item, 10));
        var src = storage.get(0);
        var dst = players.get(0);
        var pickup = new AdjacentOutput.Pickup(window, box, key, src, storage, players, 10, bag);
        pickup.balance.trackSplit(src, dst);
        OutputPickup.enqueue(clicks, window, src, dst, 10, false);
        pickup.balance.dispatch(mc, clicks, false);
        receipts.confirmed(link, 7, id, false);
        bag.setItemStack(new ItemStack(item, 11));
        receipts.windowApplied(link, window, 7);
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 7));
        var adjacent = new AdjacentOutput();
        adjacent.collect(run);
        for (var entry : Map.<String, Object>of("window", window, "windowId", 7, "pending", pickup).entrySet()) {
            var field = AdjacentOutput.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(adjacent, entry.getValue());
        }
        checkAdjacentReceipt(adjacent, run, box, key, machine);
    }

    private void checkAdjacentReceipt(AdjacentOutput adjacent, ActiveMachineRun run, BlockPos3 box, ItemKey key,
                                      WorldStation machine) {
        var access = mock(StorageAccessConfig.class);
        try (var gt = mockStatic(GtMachineInspector.class);
             var windows = mockStatic(com.gtnhrts.interaction.window.HeadlessContainerHelper.class);
             var rules = mockStatic(StorageAccessConfig.class)) {
            windows.when(() -> com.gtnhrts.interaction.window.HeadlessContainerHelper.getOpenServerContainer(mc))
                    .thenReturn(window);
            rules.when(StorageAccessConfig::get).thenReturn(access);
            when(access.isStorageReadable(eq(box), any(), eq(key))).thenReturn(true);
            gt.when(() -> GtMachineInspector.autoOutputBoxes(mc.theWorld, machine.pos, false)).thenReturn(List.of(box));
            var repair = adjacent.recoverCursor(mc, run, n -> run.collectedOutput += n);
            assertNotNull(repair);
            receipts.reset();
            assertFalse(repair.tick(mc));
            assertEquals(365, run.collectedOutput);
            receipts.confirmed(link, 7, id, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
            receipts.reset();
            assertTrue(repair.tick(mc));
            assertEquals(376, run.collectedOutput);
            assertEquals(11, MachineTransfer.carried(bag, new ItemStack(item)));
            assertFalse(adjacent.hasPendingTransfer());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 8, 38})
    void rejectedManualPickupCreditsOnlyTheResyncedBag(int received) {
        var src = storage.get(0);
        var dst = players.get(2);
        src.putStack(new ItemStack(item, 43));
        var move = new StorageTransferBalance(window, chest, src.getStack(), 38, storage, players);
        move.trackSplit(src, dst);
        clicks.enqueueLeftClick(window, 0);
        move.dispatch(mc, clicks, false);
        receipts.confirmed(link, 7, id, false);
        src.putStack(new ItemStack(item, 43 - received));
        dst.putStack(received > 0 ? new ItemStack(item, received) : null);
        bag.setItemStack(null);
        receipts.windowApplied(link, window, 7);
        assertEquals(-1, move.resyncedWithdrawal(window, chest, link, bag));
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 7));
        assertEquals(received, move.resyncedWithdrawal(window, chest, link, bag));
        dst.putStack(new ItemStack(item, received + 1));
        assertEquals(-1, move.resyncedWithdrawal(window, chest, link, bag));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {12, 45})
    void directBarrelOrderKeepsAtMost38AndReturnsTheRest(int corrected) throws Exception {
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        when(mc.theWorld.getTileEntity(12, 65, 18)).thenReturn(tile);
        var key = ItemKey.of("test:diamond");
        var fetch = StorageFetchAction.direct(new BlockPos3(12, 65, 18), key, 38);
        fetch.bindFetchWindow(window);
        var src = storage.get(0);
        src.putStack(new ItemStack(item, 43));
        var move = new StorageTransferBalance(window, tile, src.getStack(), 38, storage, players);
        move.trackSplit(src, players.get(2));
        var field = StorageFetchAction.class.getDeclaredField("pendingBalance");
        field.setAccessible(true);
        field.set(fetch, move);
        fetch.beginStorageMove(key, 0, 38, 38);
        clicks.enqueueLeftClick(window, 0);
        move.dispatch(mc, clicks, false);
        receipts.confirmed(link, 7, id, false);
        bag.setItemStack(new ItemStack(item, corrected));
        receipts.windowApplied(link, window, 7);
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 7));
        try (var config = mockStatic(StorageAccessConfig.class);
             var adapter = mockStatic(ItemKeyAdapter.class);
             var registry = mockStatic(StationRegistry.class)) {
            var access = mock(StorageAccessConfig.class);
            config.when(StorageAccessConfig::get).thenReturn(access);
            when(access.isStorageReadable(any(), isNull(), eq(key))).thenReturn(true);
            when(access.isStorageWritable(any(), isNull())).thenReturn(true);
            adapter.when(() -> ItemKeyAdapter.fromStack(any(ItemStack.class))).thenReturn(key);
            registry.when(StationRegistry::get).thenReturn(mock(StationRegistry.class));
            assertTrue(fetch.reconcileRejected(mc));
            assertEquals(38, fetch.remainingUnits(key));
            receipts.reset();
            for (int i = 0; i < 300 && fetch.hasPendingTransfer(); i++) {
                short before = id;
                fetch.tick(mc);
                if (before == id) continue;
                receipts.confirmed(link, 7, id, true);
                assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
                receipts.reset();
            }
            assertNull(bag.getItemStack());
            assertFalse(fetch.hasPendingTransfer());
            assertEquals(Math.min(38, corrected), MachineTransfer.carried(bag, new ItemStack(item)));
            assertEquals(Math.max(0, 38 - corrected), fetch.remainingUnits(key));
            assertEquals(Math.max(0, corrected - 38), src.getHasStack() ? src.getStack().stackSize : 0);
        }
    }

    @Test void barrelGrewBetweenDisplayAndPickup() {
        chest.setInventorySlotContents(0, new ItemStack(item, 2));
        var src = storage.get(0);
        var dst = players.get(2);
        var move = new StorageTransferBalance(window, chest, src.getStack(), 2, storage, players);
        move.trackSplit(src, dst);
        OutputPickup.enqueue(clicks, window, src, dst, 2, false);
        move.dispatch(mc, clicks, false);
        receipts.confirmed(link, 7, id, false);
        bag.setItemStack(new ItemStack(item, 4));
        receipts.windowApplied(link, window, 7);
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 7));
        assertEquals(4, move.resyncedQuota(window, chest, link, bag.getItemStack(), 0, 6));
        assertEquals(2, move.resyncedQuota(window, chest, link, bag.getItemStack(), 0, 2));
        assertEquals(1, move.resyncedQuota(window, chest, link, bag.getItemStack(), 3, 6));
        int[] credit = {0};
        var repair = move.recoverOutput(mc, window, chest, clicks, 4, 0, false, () -> true, n -> credit[0] += n);
        assertNotNull(repair);
        receipts.reset();
        assertFalse(repair.tick(mc));
        assertEquals(0, credit[0]);
        receipts.confirmed(link, 7, id, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
        receipts.reset();
        assertTrue(repair.tick(mc));
        assertEquals(4, credit[0]);
        assertNull(bag.getItemStack());
        assertEquals(4, MachineTransfer.carried(bag, new ItemStack(item)));
    }

    @Test void rejectedOutputWithEmptyCursorNeedsAFullResyncAndNoBagChange() {
        chest.setInventorySlotContents(0, new ItemStack(item, 2));
        var src = storage.get(0);
        var dst = players.get(2);
        var move = new StorageTransferBalance(window, chest, src.getStack(), 2, storage, players);
        move.trackSplit(src, dst);
        OutputPickup.enqueue(clicks, window, src, dst, 2, false);
        move.dispatch(mc, clicks, false);
        receipts.confirmed(link, 7, id, false);
        bag.setItemStack(null);
        receipts.windowApplied(link, window, 7);
        assertFalse(move.resyncedSourceClick(window, chest, link));
        receipts.cursorApplied(link, window);
        assertEquals(ClickReceipts.Outcome.REJECTED, receipts.poll(link, window, 7));
        assertTrue(move.resyncedSourceClick(window, chest, link));
        dst.putStack(new ItemStack(item, 1));
        assertFalse(move.resyncedSourceClick(window, chest, link));
    }

    @Test void drawerPartialReceiptWaitsForMatchingDecrease() {
        var request = new StorageFetchAction.DrawerWithdrawal(ItemKey.of("test:iron"), 5, 0, 90, 64);
        for (int i = 0; i < 8; ++i)
            assertEquals(StorageFetchAction.DrawerReceipt.WAIT, request.check(30, 0, 26));
        assertEquals(StorageFetchAction.DrawerReceipt.RECEIVED, request.check(30, 0, 65));
    }

    @Test void drawerLossIsNotAReceiptUnlessTheMissingStackActuallyArrivesInACarriedBag() throws Exception {
        var key = ItemKey.of("minecraft:sand");
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var stack = new ItemStack(item);
        var pending = StorageFetchAction.DrawerWithdrawal.begin(mc, tile, key, 19,
                new StorageDrawerBridge.SlotMatch(2, stack, 7), 1, 1, true);
        pending.check(mc, tile, 0, new StorageDrawerBridge.SlotMatch(2, stack, 6));
        assertEquals(0, pending.packedGain(0, 19));
        assertEquals(1, pending.packedGain(0, 20));
        assertEquals(0, pending.packedGain(0, 21));
    }

    @Test void pauseAfterEightOfTenCreditsEightOnceAndLeavesTwo() throws Exception {
        var pos = new BlockPos3(-29, 64, -1);
        var key = ItemKey.of("minecraft:sand");
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        when(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)).thenReturn(tile);
        var step = new StorageFetchAction(pos, Map.of(key, 10)).forStage(3);
        var stack = new ItemStack(item);
        var slot = new StorageDrawerBridge.SlotMatch(0, stack, 30);
        var pending = StorageFetchAction.DrawerWithdrawal.begin(mc, tile, key, 20, slot, 10, 1, true);
        var phase = StorageFetchAction.class.getDeclaredField("phase");
        var receipt = StorageFetchAction.class.getDeclaredField("pendingWithdrawal");
        phase.setAccessible(true);
        receipt.setAccessible(true);
        for (var state : phase.getType().getEnumConstants())
            if (state.toString().equals("DRAWER_FETCHING")) phase.set(step, state);
        receipt.set(step, pending);
        step.pauseSplit();
        bag.mainInventory[12] = new ItemStack(item, 28, 0);
        var access = mock(StorageAccessConfig.class);
        var stores = mock(StationRegistry.class);
        try (var rules = mockStatic(StorageAccessConfig.class); var registry = mockStatic(StationRegistry.class);
             var items = mockStatic(ItemKeyAdapter.class); var drawers = mockStatic(StorageDrawerBridge.class)) {
            rules.when(StorageAccessConfig::get).thenReturn(access);
            when(access.isStorageReadable(eq(pos), any(), eq(key))).thenReturn(true);
            registry.when(StationRegistry::get).thenReturn(stores);
            items.when(() -> ItemKeyAdapter.stackMatches(bag.mainInventory[12], key)).thenReturn(true);
            drawers.when(() -> StorageDrawerBridge.findMatchingSlot(tile, key))
                    .thenReturn(new StorageDrawerBridge.SlotMatch(0, stack, 22));
            for (int i = 0; i < 4; i++) assertEquals(IExecutionStep.Status.RUNNING, step.tick(mc));
            assertEquals(IExecutionStep.Status.DONE, step.tick(mc));
            assertEquals(IExecutionStep.Status.DONE, step.tick(mc));
            assertEquals(8, step.getTotalFetchedCount());
            assertEquals(2, step.remainingUnits(key));
            verify(stores, times(1)).rememberMove(pos, key, -8, false);
            drawers.verify(() -> StorageDrawerBridge.sendTakeClick(any(), any(), any(), anyInt(), anyBoolean()), never());
        }
    }

    @Test void onlyRetryAnUnchangedSolidDrawerAfterFreshServerUpdates() {
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var key = ItemKey.of("minecraft:sand");
        var sample = new ItemStack(item, 1, 0);
        var slot = new com.gtnhrts.compat.StorageDrawerBridge.SlotMatch(0, sample, 30);
        try (var drawer = mockStatic(com.gtnhrts.compat.FunctionalDrawer.class)) {
            drawer.when(() -> com.gtnhrts.compat.FunctionalDrawer.serverTick(mc)).thenReturn(10L);
            var missed = StorageFetchAction.DrawerWithdrawal.begin(mc, tile, key, 4, slot, 1, 1, false);
            var delayed = StorageFetchAction.DrawerWithdrawal.begin(mc, tile, key, 4, slot, 1, 1, false);
            var liquid = StorageFetchAction.DrawerWithdrawal.begin(mc, tile, ItemKey.fluid("oxygen"),
                    0, slot, 1, 1000, true);
            var fewer = new com.gtnhrts.compat.StorageDrawerBridge.SlotMatch(0, sample, 29);
            delayed.check(mc, tile, 4, fewer);
            for (int i = 0; i < 50; i++) {
                assertNotEquals(StorageFetchAction.DrawerReceipt.UNCHANGED, liquid.check(mc, tile, 0, slot));
                assertNotEquals(StorageFetchAction.DrawerReceipt.UNCHANGED, missed.check(mc, tile, 4, slot));
                assertNotEquals(StorageFetchAction.DrawerReceipt.UNCHANGED, delayed.check(mc, tile, 4, slot));
            }
            drawer.when(() -> com.gtnhrts.compat.FunctionalDrawer.serverTick(mc)).thenReturn(30L);
            liquid.check(mc, tile, 0, slot);
            assertEquals(StorageFetchAction.DrawerReceipt.WAIT, missed.check(mc, tile, 4, slot));
            delayed.check(mc, tile, 4, slot);
            drawer.when(() -> com.gtnhrts.compat.FunctionalDrawer.serverTick(mc)).thenReturn(50L);
            assertEquals(StorageFetchAction.DrawerReceipt.UNCERTAIN, liquid.check(mc, tile, 0, slot));
            assertEquals(StorageFetchAction.DrawerReceipt.UNCHANGED, missed.check(mc, tile, 4, slot));
            assertTrue(missed.facts(4, slot).contains("serverTimeAdvanced=true"));
            assertNotEquals(StorageFetchAction.DrawerReceipt.UNCHANGED, delayed.check(mc, tile, 4, slot));
            assertEquals(StorageFetchAction.DrawerReceipt.RECEIVED, delayed.check(mc, tile, 5, slot));
        }
    }

    @Test void changedDrawerCountBeforeDispatchDiscardsIntent() {
        var tile = mock(net.minecraft.tileentity.TileEntity.class);
        var stack = new ItemStack(item);
        var key = ItemKey.of("test:iron");
        var match = new com.gtnhrts.compat.StorageDrawerBridge.SlotMatch(0, stack, 12);
        try (var drawer = mockStatic(com.gtnhrts.compat.FunctionalDrawer.class)) {
            drawer.when(() -> com.gtnhrts.compat.FunctionalDrawer.isDrawer(tile)).thenReturn(true);
            var changed = new com.gtnhrts.compat.FunctionalDrawer.Slot(0, stack, 11, 64, false);
            drawer.when(() -> com.gtnhrts.compat.FunctionalDrawer.read(tile))
                    .thenReturn(new com.gtnhrts.compat.FunctionalDrawer.View(List.of(changed), false, false, false));
            assertNull(StorageFetchAction.DrawerWithdrawal.begin(mc, tile, key, 0, match, 1, 1, false));
            assertEquals(0, id);
        }
    }

    @Test void fullHotbarBorrowsOnlyAfterAcknowledgementAndPutsTheOriginalBack() {
        var inventory = new net.minecraft.inventory.Container() {
            { for (int i = 9; i < 36; i++) addSlotToContainer(new Slot(bag, i, 0, 0));
              for (int i = 0; i < 9; i++) addSlotToContainer(new Slot(bag, i, 0, 0)); }
            @Override public boolean canInteractWith(net.minecraft.entity.player.EntityPlayer p) { return p == player; }
        };
        player.inventoryContainer = player.openContainer = inventory;
        var tool = new Item().setMaxStackSize(1);
        for (int i = 0; i < 9; i++) bag.mainInventory[i] = new ItemStack(tool);
        bag.currentItem = 1;
        bag.mainInventory[4] = new ItemStack(item, 22, 3);
        var salt = new ItemStack(new Item(), 61);
        when(mc.playerController.windowClick(eq(0), anyInt(), eq(4), eq(2), same(player))).thenAnswer(call -> {
            int slot = call.getArgument(1);
            var result = inventory.slotClick(slot, 4, 2, player);
            receipts.sent(link, 0, slot, 4, 2, ++id);
            return result;
        });
        var hand = DrawerHand.borrow(mc, salt);
        assertNotNull(hand);
        assertFalse(hand.ready(mc, false));
        assertNull(bag.mainInventory[4]);
        assertEquals(22, bag.mainInventory[9].stackSize);
        receipts.confirmed(link, 0, id, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, inventory, 0));
        receipts.reset();
        mc.currentScreen = mock(net.minecraft.client.gui.inventory.GuiInventory.class);
        assertFalse(hand.ready(mc, false));
        mc.currentScreen = null;
        bag.currentItem = 4;
        assertFalse(hand.ready(mc, false));
        bag.currentItem = 1;
        assertEquals(1, id);
        assertTrue(hand.ready(mc, false));
        bag.mainInventory[4] = salt;
        assertFalse(hand.ready(mc, true));
        assertFalse(hand.ready(mc, true));
        receipts.confirmed(link, 0, id, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, inventory, 0));
        receipts.reset();
        assertTrue(hand.ready(mc, true));
        assertEquals(1, bag.currentItem);
        assertSame(tool, bag.mainInventory[1].getItem());
        assertEquals(22, bag.mainInventory[4].stackSize);
        assertEquals(3, bag.mainInventory[4].getItemDamage());
        assertSame(salt.getItem(), bag.mainInventory[9].getItem());
        assertEquals(61, bag.mainInventory[9].stackSize);
        assertEquals(2, id);
    }

    @BeforeEach void start() {
        receipts.reset();
        mc.thePlayer = player;
        player.inventory = bag;
        player.openContainer = window;
        window.windowId = 7;
        when(mc.getNetHandler()).thenReturn(link);
        mc.playerController = mock(PlayerControllerMP.class);
        when(mc.playerController.windowClick(eq(7), anyInt(), anyInt(), anyInt(), same(player))).thenAnswer(call -> {
            int slot = call.getArgument(1), button = call.getArgument(2), mode = call.getArgument(3);
            var result = window.slotClick(slot, button, mode, player);
            receipts.sent(link, 7, slot, button, mode, ++id);
            return result;
        });
        ClickReceipts.enterDispatch();
    }

    @AfterEach void finish() {
        ClickReceipts.leaveDispatch();
        receipts.reset();
    }

    private void settle(StorageTransferBalance move, boolean deposit) {
        for (int tick = 0; !clicks.isIdle() && tick < 80; tick++) {
            short start = id;
            move.dispatch(mc, clicks, deposit);
            if (start == id) continue;
            while (start != id) receipts.confirmed(link, 7, ++start, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
            receipts.reset();
        }
        assertTrue(clicks.isIdle());
        assertNull(bag.getItemStack());
    }

    // Infinity Chest's counter is not a cursor stack. Left-click withdraws at most
    // one real stack; another empty-hand click on the same slot withdraws another.
    private void cappedPickup(int count, int limit) {
        cappedPickup(count, limit, 0);
    }

    private void cappedPickup(int count, int limit, int refill) {
        chest.setInventorySlotContents(0, new ItemStack(item, 1));
        chest.getStackInSlot(0).stackSize = count;
        doAnswer(call -> {
            int button = call.getArgument(2);
            ItemStack source = chest.getStackInSlot(0);
            var before = source.copy();
            var held = bag.getItemStack();
            if (held == null) {
                assertEquals(0, button);
                bag.setItemStack(source.splitStack(Math.min(limit, source.stackSize)));
                source.stackSize += refill;
            } else {
                assertTrue(held.isItemEqual(source));
                int put = button == 0 ? held.stackSize : 1;
                source.stackSize += put;
                held.stackSize -= put;
                if (held.stackSize == 0) bag.setItemStack(null);
            }
            receipts.sent(link, 7, 0, button, 0, ++id);
            return before;
        }).when(mc.playerController).windowClick(eq(7), eq(0), anyInt(), eq(0), same(player));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void acceptedFifthStackWithConcurrentRefillSurvivesWindowCloseOnce(boolean extra) throws Exception {
        mc.theWorld = mock(net.minecraft.client.multiplayer.WorldClient.class);
        cappedPickup(384, 64, 64);
        for (int i = 9; i < 13; i++) bag.setInventorySlotContents(i, new ItemStack(item, 64));
        var key = ItemKey.of("test:ilmenite");
        var box = new BlockPos3(-39, 65, 30);
        var machine = WorldStation.gtMachine(box.up(), "gt.recipe.ore", "Ore processor", 3, 0, -1);
        var recipe = new RecipeStep("ore", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 10,
                List.of(), List.of(), false, key, 64, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, machine, 5, 320,
                Map.of(), List.of()), machine, 0);
        run.collectedOutput = extra ? 320 : 256;
        run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(machine.pos, null, 0));
        var source = storage.get(0);
        var target = players.get(12);
        int take = OutputPickup.amount(source, target, 64);
        assertEquals(64, take);
        var pickup = new AdjacentOutput.Pickup(window, box, key, source, storage, players, take, bag);
        OutputPickup.enqueue(clicks, window, source, target, take, false);
        pickup.balance.dispatch(mc, clicks, false);
        assertEquals(0, pickup.confirmed(bag));
        receipts.confirmed(link, 7, id, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
        receipts.reset();
        settle(pickup.balance, false);
        assertEquals(2, id);
        assertEquals(384, source.getStack().stackSize);
        assertEquals(64, bag.mainInventory[21].stackSize);
        assertFalse(pickup.balance.verified(), "replenishment cancelled the predicted source debit");
        assertEquals(64, pickup.received(window, box, storage, bag));
        bag.mainInventory[21].stackSize--;
        assertEquals(0, pickup.confirmed(bag));
        bag.mainInventory[21].stackSize++;
        bag.setInventorySlotContents(22, new ItemStack(item));
        assertEquals(0, pickup.confirmed(bag), "unexplained excess cannot confirm an inconsistent debit");
        bag.setInventorySlotContents(22, null);
        bag.setItemStack(new ItemStack(item));
        assertEquals(0, pickup.confirmed(bag));
        bag.setItemStack(null);

        var adjacent = new AdjacentOutput();
        adjacent.collect(run);
        for (var entry : Map.<String, Object>of("window", window, "windowId", 7,
                extra ? "pendingExtra" : "pending", pickup).entrySet()) {
            var field = AdjacentOutput.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(adjacent, entry.getValue());
        }
        player.openContainer = null;
        var access = mock(StorageAccessConfig.class);
        try (var gt = mockStatic(GtMachineInspector.class);
             var registry = mockStatic(StationRegistry.class);
             var rules = mockStatic(StorageAccessConfig.class)) {
            var stores = mock(StationRegistry.class);
            registry.when(StationRegistry::get).thenReturn(stores);
            rules.when(StorageAccessConfig::get).thenReturn(access);
            when(access.isStorageReadable(eq(box), any(), eq(key))).thenReturn(true);
            gt.when(() -> GtMachineInspector.autoOutputBoxes(mc.theWorld, machine.pos, false)).thenReturn(List.of(box));
            assertEquals(IExecutionStep.Status.RUNNING, adjacent.visit(mc, run, n -> run.collectedOutput += n));
            assertFalse(adjacent.hasPendingTransfer());
            assertEquals(IExecutionStep.Status.DONE, adjacent.visit(mc, run, n -> fail("duplicate credit")));
            assertEquals(320, run.collectedOutput);
            assertEquals(extra ? 64 : 0, run.receivedByproducts.getOrDefault(key, 0));
            verify(stores).rememberMove(box, key, -64, true);
            assertEquals(2, id);
        }
    }

    @Test void repeatedCraftSupplyFromBulkStorageDoesNotPickUpTheNextStackOnReturn() {
        cappedPickup(2816, 64);
        int stock = 2816;
        for (int take : new int[]{64, 64, 1, 17, 32, 47, 63, 64}) {
            bag.mainInventory[9] = null;
            var move = new StorageTransferBalance(window, chest, chest.getStackInSlot(0), take, storage, players);
            clicks.enqueueMoveExact(window, storage.get(0), players.get(0), take);
            short start = id;
            settle(move, false);
            assertEquals(stock -= take, chest.getStackInSlot(0).stackSize);
            assertEquals(take, bag.mainInventory[9].stackSize);
            assertEquals(take, move.moved(window, chest, storage, players, false));
            if (take == 64) assertEquals(2, id - start);
        }
    }

    @Test void actualPickupCountWinsEvenForASourceWithASmallerLimitThanTheItem() {
        cappedPickup(1024, 16);
        var move = new StorageTransferBalance(window, chest, chest.getStackInSlot(0), 16, storage, players);
        clicks.enqueueMoveExact(window, storage.get(0), players.get(0), 16);
        settle(move, false);
        assertEquals(1008, chest.getStackInSlot(0).stackSize);
        assertEquals(16, bag.mainInventory[9].stackSize);
        assertEquals(16, move.moved(window, chest, storage, players, false));
    }

    @Test void itemPickedUpIntoTheDestinationBetweenClicksIsNeverSwappedOrSpent() {
        for (boolean large : new boolean[]{false, true}) {
            if (large) cappedPickup(2816, 64);
            else chest.setInventorySlotContents(0, new ItemStack(item, 64));
            bag.mainInventory[9] = null;
            var move = new StorageTransferBalance(window, chest, chest.getStackInSlot(0), 64, storage, players);
            clicks.enqueueMoveExact(window, storage.get(0), players.get(0), 64);
            move.dispatch(mc, clicks, false);
            receipts.confirmed(link, 7, id, true);
            assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
            receipts.reset();
            assertEquals(64, bag.getItemStack().stackSize);
            // A magnet sends a different item into the bag slot reserved by the move.
            var other = bag.mainInventory[9] = new ItemStack(new Item(), 3);
            settle(move, false);
            assertSame(other, bag.mainInventory[9]);
            assertEquals(large ? 2816 : 64, chest.getStackInSlot(0).stackSize);
            assertEquals(0, move.moved(window, chest, storage, players, false));
        }
    }

    @Test void aPartlyFilledSlotThatLosesCapacityDoesNotStrandASplitStack() {
        bag.mainInventory[9] = new ItemStack(item, 32);
        chest.setInventorySlotContents(0, new ItemStack(item, 32));
        var move = new StorageTransferBalance(window, chest, chest.getStackInSlot(0), 32, storage, players);
        clicks.enqueueMoveExact(window, storage.get(0), players.get(0), 32);
        move.dispatch(mc, clicks, false);
        receipts.confirmed(link, 7, id, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
        receipts.reset();
        bag.mainInventory[9].stackSize++;
        settle(move, false);
        assertEquals(33, bag.mainInventory[9].stackSize);
        assertEquals(32, chest.getStackInSlot(0).stackSize);
    }

    private void ack() {
        receipts.confirmed(link, 7, id, true);
        assertEquals(ClickReceipts.Outcome.CONFIRMED, receipts.poll(link, window, 7));
        receipts.reset();
    }

    private int finishReturn(StorageTransferBalance move, boolean feeding, boolean writable) {
        var result = new java.util.concurrent.atomic.AtomicInteger(-1);
        var repair = move.recoverCursor(mc, window, chest, clicks, feeding, writable, () -> true, result::set);
        assertNotNull(repair);
        for (int i = 0; i < 60; i++) {
            short before = id;
            if (repair.tick(mc)) return result.get();
            if (id != before) ack();
        }
        fail("Cursor did not settle");
        return -1;
    }

    private StorageTransferBalance takeOneFromOutput() {
        var stack = new ItemStack(item, 48);
        chest.setInventorySlotContents(0, stack);
        var move = new StorageTransferBalance(window, chest, stack, 1, storage, players);
        move.trackSplit(storage.get(0), players.get(0));
        clicks.enqueueMoveExact(window, storage.get(0), players.get(0), 1);
        move.dispatch(mc, clicks, false);
        ack();
        assertEquals(48, bag.getItemStack().stackSize);
        return move;
    }

    @Test void aTemporaryChestDeltaAfterCursorReturnWaitsWithoutAnotherWithdrawal() {
        var move = takeOneFromOutput();
        var result = new java.util.concurrent.atomic.AtomicInteger(-1);
        var recovery = move.recoverCursor(mc, window, chest, clicks, false, true, () -> true, result::set);
        assertNotNull(recovery);
        for (int tick = 0; tick < 20 && bag.getItemStack() != null; tick++) {
            short before = id;
            assertFalse(recovery.tick(mc));
            if (id != before) ack();
        }
        assertNull(bag.getItemStack());
        short sent = id;
        chest.setInventorySlotContents(1, new ItemStack(item, 1));
        assertFalse(recovery.tick(mc));
        assertFalse(recovery.tick(mc));
        chest.setInventorySlotContents(1, null);
        assertTrue(recovery.tick(mc));
        assertEquals(1, result.get());
        assertEquals(sent, id);
    }

    @Test void aMagnetCannotStandInForTheReceiptOrForTheOriginalSourceStack() {
        bag.mainInventory[9] = new ItemStack(item, 63);
        var move = takeOneFromOutput();
        bag.mainInventory[9].stackSize++;
        for (int i = 0; i < 15 && id == 1; i++) move.dispatch(mc, clicks, false);
        assertEquals(2, id);
        assertNull(bag.getItemStack());
        assertEquals(-1, move.splitAfterPickup(window, chest, 1));
        ack();
        assertEquals(0, move.splitAfterPickup(window, chest, 1));
        assertEquals(-1, move.splitAfterPickup(window, new Object(), 1));
        assertEquals(-1, move.splitAfterPickup(window, chest, 2));
        var original = chest.getStackInSlot(0);
        chest.setInventorySlotContents(1, original.copy());
        original.setStackDisplayName("other");
        assertEquals(-1, move.splitAfterPickup(window, chest, 1));
    }

    @Test void interruptedOutputDoesNotCollectTheLinesPreexistingStock() {
        var move = takeOneFromOutput();
        bag.mainInventory[9] = new ItemStack(new Item());
        assertTrue(move.blockedTarget(bag.getItemStack()));
        assertEquals(1, finishReturn(move, false, true));
        assertEquals(47, chest.getStackInSlot(0).stackSize);
        assertEquals(1, bag.mainInventory[10].stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void readOnlyPortCannotReceiveSurplusEvenWhenTheSourceIsEmpty() {
        var move = takeOneFromOutput();
        assertThrows(ClickReceipts.Hold.class, () -> finishReturn(move, false, false));
        assertEquals(1, id);
        assertEquals(48, bag.getItemStack().stackSize);
        assertNull(bag.mainInventory[9]);
        assertNull(chest.getStackInSlot(0));
    }

    @Test void partialFeedReturnsUnspentInputToADifferentPlayerSlot() {
        var stack = new ItemStack(item, 12);
        bag.mainInventory[9] = stack;
        var move = new StorageTransferBalance(window, chest, stack, 5, players, storage);
        move.trackSplit(players.get(0), storage.get(0));
        clicks.enqueueMoveExact(window, players.get(0), storage.get(0), 5);
        move.dispatch(mc, clicks, true);
        ack();
        window.slotClick(0, 1, 0, player);
        window.slotClick(0, 1, 0, player);
        bag.mainInventory[9] = new ItemStack(new Item());
        assertEquals(2, finishReturn(move, true, false));
        assertEquals(2, chest.getStackInSlot(0).stackSize);
        assertEquals(10, bag.mainInventory[10].stackSize);
        assertNull(bag.getItemStack());
    }

    @Test void aMagnetDuringDepositRequiresThreeReadingsAndTheFullDestinationGain() {
        var stack = new ItemStack(item, 12);
        bag.setInventorySlotContents(9, stack);
        var move = new StorageTransferBalance(window, chest, stack, 12, players, storage);
        clicks.enqueueShiftClick(window, 27);
        settle(move, true);
        bag.setInventorySlotContents(9, new ItemStack(item, 1));
        assertEquals(-1, move.moved(window, chest, players, storage, false));
        assertEquals(-1, move.moved(window, chest, players, storage, false));
        assertEquals(12, move.moved(window, chest, players, storage, false));
        assertEquals(12, chest.getStackInSlot(0).stackSize);
    }

    @Test void hopperEmptiesDepositBeforeTheNextActionTick() {
        var stack = new ItemStack(item, 12);
        bag.setInventorySlotContents(9, stack);
        var move = new StorageTransferBalance(window, chest, stack, 12, players, storage);
        clicks.enqueueShiftClick(window, 27);
        settle(move, true);
        assertEquals(12, chest.getStackInSlot(0).stackSize);
        chest.setInventorySlotContents(0, null);
        assertEquals(12, move.moved(window, chest, players, storage, false));
        assertEquals(-1, move.moved(window, new Object(), players, storage, false));
        assertEquals(-1, move.moved(window, chest, players, storage, true));
        bag.setInventorySlotContents(9, new ItemStack(item, 1));
        assertEquals(-1, move.moved(window, chest, players, storage, false));
    }

    @Test void lostAckCannotBeHiddenByThePipe() {
        var stack = new ItemStack(item, 8);
        bag.setInventorySlotContents(9, stack);
        var move = new StorageTransferBalance(window, chest, stack, 8, players, storage);
        clicks.enqueueShiftClick(window, 27);
        move.dispatch(mc, clicks, true);
        receipts.reset();
        chest.setInventorySlotContents(0, null);
        assertEquals(-1, move.moved(window, chest, players, storage, false));
    }

    @Test void severalClicksLeaveTheBaselineAndExtraProductsWhileOnlyTheActualPickupIsCredited() {
        for (int take : new int[]{3, 8, 10}) {
            bag.setInventorySlotContents(9, null);
            var stack = new ItemStack(item, 13);
            chest.setInventorySlotContents(0, stack);
            var move = new StorageTransferBalance(window, chest, stack, take, storage, players);
            var src = window.getSlot(0);
            var dst = window.getSlot(27);
            int allowed = AdjacentOutput.available(13, 2, take + 5, 5);
            assertEquals(take, OutputPickup.amount(src, dst, allowed));
            OutputPickup.enqueue(clicks, window, src, dst, take, false);
            settle(move, false);
            assertEquals(13 - take, src.getStack().stackSize);
            assertEquals(take, dst.getStack().stackSize);
            src.getStack().stackSize += 7; // pipe replenishment
            dst.getStack().stackSize++; // magnetic pickup
            assertEquals(take, move.moved(window, chest, storage, players, false));
            dst.getStack().stackSize -= 2;
            assertEquals(-1, move.moved(window, chest, storage, players, false));
        }
    }

    @SuppressWarnings("unchecked")
    @Test void outputOnlySlotsCanGiveHalfButMustNeverAcceptSplitLeftovers() {
        Slot source = new Slot(chest, 0, 0, 0) {
            @Override public boolean isItemValid(ItemStack stack) { return false; }
        };
        source.slotNumber = 0;
        window.inventorySlots.set(0, source);
        var stack = new ItemStack(item, 9);
        source.putStack(stack);
        var destination = window.getSlot(27);
        assertEquals(0, OutputPickup.amount(source, destination, 4));
        assertThrows(ClickReceipts.Hold.class, () -> OutputPickup.enqueue(clicks, window, source, destination, 4, true));
        assertEquals(5, OutputPickup.amount(source, destination, 6));
        var move = new StorageTransferBalance(window, chest, stack, 5, storage, players);
        OutputPickup.enqueue(clicks, window, source, destination, 5, true);
        settle(move, false);
        assertEquals(4, source.getStack().stackSize);
        assertEquals(5, destination.getStack().stackSize);
    }
}
