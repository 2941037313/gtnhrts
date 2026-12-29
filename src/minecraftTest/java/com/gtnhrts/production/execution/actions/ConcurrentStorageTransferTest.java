package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import java.util.List;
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
    private final InventoryBasic chest = new InventoryBasic("output", false, 27);
    private final ContainerChest window = new ContainerChest(bag, chest);
    private final List<Slot> storage = IntStream.range(0, 27).mapToObj(window::getSlot).toList();
    private final List<Slot> players = IntStream.range(27, 63).mapToObj(window::getSlot).toList();
    private final Item item = new Item();
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final ClickReceipts receipts = ClickReceipts.live();
    private short id;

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
