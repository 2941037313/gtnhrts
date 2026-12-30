package com.gtnhrts.interaction.click;

import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityFurnace;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.interaction.click.ClickReceipts.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class ClickPredictionTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "31,0,false,true", "0,0,false,true", "18,13,false,true", "32,0,false,true",
            "33,0,false,false", "31,2,false,false", "31,0,true,false", "0,-1,false,false"})
    void privateInputMayBeConsumedDuringShift(int gain, int rest, boolean cursor, boolean valid) {
        var player = new InventoryPlayer(null);
        var tile = new TileEntityFurnace();
        var window = new ContainerFurnace(player, tile);
        var link = new Object();
        var receipts = new ClickReceipts();
        var sand = new Item();
        tile.setInventorySlotContents(0, new ItemStack(sand, 32));
        assertTrue(receipts.arm(link, window, 0, 0, 0, 1));
        var prediction = new ClickPrediction(player, window, 0, 1);
        tile.setInventorySlotContents(0, null);
        player.setInventorySlotContents(10, new ItemStack(sand, 32));
        var input = ClickPrediction.MachineOutput.privateInput(32);
        receipts.sent(link, 0, 0, 0, 1, (short) 1);
        prediction.record(receipts, input);
        assertTrue(receipts.finishSend(true));
        receipts.confirmed(link, 0, (short) 1, false);
        player.setInventorySlotContents(10, gain == 0 ? null : new ItemStack(sand, gain));
        if (rest != 0) tile.setInventorySlotContents(0, rest < 0 ? new ItemStack(new Item()) : new ItemStack(sand, rest));
        if (cursor) player.setItemStack(new ItemStack(sand));
        receipts.windowApplied(link, window, 0);
        assertEquals(PENDING, receipts.poll(link, window, 0));
        receipts.cursorApplied(link, window);
        assertEquals(valid ? RESYNCED : REJECTED, receipts.poll(link, window, 0));
        if (valid) assertEquals(gain, input.received());
    }

    @Test void serverOnlyStorageShiftWaitsForTheWholeWindowAndCursorAndCreditsOnlyMatchingDelivery() {
        for (String change : new String[]{"take", "deposit", "cursor", "unmoved", "tags", "missing", "extra", "renumbered"}) {
            var player = new InventoryPlayer(null);
            var window = new net.minecraft.inventory.ContainerChest(player,
                    new net.minecraft.inventory.InventoryBasic("infinity", false, 243));
            window.windowId = 87;
            var link = new Object();
            var receipts = new ClickReceipts();
            int source = change.equals("deposit") ? 278 : 4;
            int destination = source == 4 ? 278 : 4;
            var lens = new ItemStack(new Item(), 1, 24528);
            window.getSlot(source).putStack(lens.copy());
            assertTrue(receipts.arm(link, window, 87, source, 0, 1));
            var prediction = new ClickPrediction(player, window, source, 1);
            receipts.sent(link, 87, source, 0, 1, (short) 1);
            prediction.recordStorageShift(receipts);
            assertTrue(receipts.finishSend(true));
            receipts.confirmed(link, 87, (short) 1, false);
            assertEquals(PENDING, receipts.poll(link, window, 87));
            if (!change.equals("unmoved")) window.getSlot(source).putStack(null);
            if (change.equals("tags")) {
                lens.setTagCompound(new NBTTagCompound());
                lens.getTagCompound().setString("variant", "other");
            }
            if (change.equals("extra")) lens.stackSize++;
            if (!change.equals("missing")) window.getSlot(destination).putStack(lens.copy());
            if (change.equals("cursor")) player.setItemStack(lens.copy());
            receipts.windowApplied(link, window, 87);
            assertEquals(PENDING, receipts.poll(link, window, 87));
            receipts.cursorApplied(link, window);
            var expected = change.equals("take") || change.equals("deposit") ? RESYNCED :
                    change.equals("renumbered") ? UNKNOWN : REJECTED;
            assertEquals(expected, receipts.poll(link, window, change.equals("renumbered") ? 88 : 87), change);
        }
    }

    @Test void outputBusCorrectionDoesNotCreditTheEightOldIngotsOrReplayThePredictedStack() {
        for (int gain : new int[]{0, 4, 64}) {
            var player = new InventoryPlayer(null);
            var tile = new TileEntityFurnace();
            var window = new ContainerFurnace(player, tile);
            var link = new Object();
            var receipts = new ClickReceipts();
            var item = new Item();
            tile.setInventorySlotContents(2, new ItemStack(item, 64));
            player.setInventorySlotContents(9, new ItemStack(item, 8));
            assertTrue(receipts.arm(link, window, 0, 2, 0, 1));
            var prediction = new ClickPrediction(player, window, 2, 1);
            var output = new ClickPrediction.MachineOutput(64);
            tile.setInventorySlotContents(2, null);
            player.setInventorySlotContents(10, new ItemStack(item, 64));
            receipts.sent(link, 0, 2, 0, 1, (short) 1);
            prediction.record(receipts, output);
            receipts.finishSend(true);
            receipts.confirmed(link, 0, (short) 1, false);
            player.setInventorySlotContents(10, gain == 0 ? null : new ItemStack(item, gain));
            receipts.windowApplied(link, window, 0);
            assertFalse(receipts.resyncedShift(link, window, 0, 2));
            receipts.cursorApplied(link, window);
            assertEquals(gain == 0 ? REJECTED : RESYNCED, receipts.poll(link, window, 0));
            assertEquals(gain == 0, receipts.resyncedShift(link, window, 0, 2));
            assertFalse(receipts.resyncedShift(link, window, 0, 1));
            assertEquals(gain, output.received());
        }
    }

    @Test void shiftPickupCreditsTheFullBatchThatFinishedWhileTheWindowWasSyncing() {
        for (String change : new String[]{"two", "merge", "split", "unrelated", "tooMany", "cursor", "tags",
                "replaced", "leftInMachine", "ordinary", "movedExisting"}) {
            var player = new InventoryPlayer(null);
            var tile = new TileEntityFurnace();
            var window = new ContainerFurnace(player, tile);
            var link = new Object();
            var receipts = new ClickReceipts();
            ItemStack one = new ItemStack(new Item(), 1);
            tile.setInventorySlotContents(2, one);
            int baseline = change.equals("merge") ? 3 : change.equals("split") ? 63 : 0;
            if (change.equals("movedExisting")) player.setInventorySlotContents(11, one.copy());
            if (baseline > 0) player.setInventorySlotContents(10, new ItemStack(one.getItem(), baseline));
            assertTrue(receipts.arm(link, window, 0, 2, 0, 1));
            var prediction = new ClickPrediction(player, window, 2, 1);
            tile.setInventorySlotContents(2, null);
            player.setInventorySlotContents(10, new ItemStack(one.getItem(), baseline + 1));
            var pickup = new ClickPrediction.MachineOutput(2);
            receipts.sent(link, 0, 2, 0, 1, (short) 4);
            prediction.record(receipts, change.equals("ordinary") ? null : pickup);
            assertEquals(!change.equals("ordinary"), pickup.matchesPickup(one, 2));
            assertFalse(pickup.matchesPickup(one, 0));
            assertFalse(pickup.matchesPickup(one, 3));
            assertTrue(receipts.finishSend(true));
            receipts.confirmed(link, 0, (short) 4, false);
            var delivered = new ItemStack(one.getItem(), baseline + 2);
            switch (change) {
                case "unrelated" -> player.setInventorySlotContents(9, new ItemStack(new Item(), 1));
                case "movedExisting" -> player.setInventorySlotContents(11, null);
                case "tooMany" -> delivered.stackSize++;
                case "cursor" -> player.setItemStack(one.copy());
                case "tags" -> {
                    delivered.setTagCompound(new NBTTagCompound());
                    delivered.getTagCompound().setString("fluid", "other");
                }
                case "replaced" -> delivered = new ItemStack(new Item(), 2);
                case "leftInMachine" -> tile.setInventorySlotContents(2, one.copy());
                case "split" -> {
                    delivered.stackSize = 64;
                    player.setInventorySlotContents(12, one.copy());
                }
            }
            player.setInventorySlotContents(10, delivered);
            receipts.windowApplied(link, window, 0);
            assertEquals(PENDING, receipts.poll(link, window, 0));
            receipts.cursorApplied(link, window);
            boolean valid = change.equals("two") || change.equals("merge") || change.equals("split")
                    || change.equals("unrelated") || change.equals("leftInMachine");
            assertEquals(valid ? RESYNCED : REJECTED, receipts.poll(link, window, 0), change);
            assertEquals(valid ? 2 : 0, pickup.received(), change);
        }
    }

    @Test void resyncedPickupRequiresTheSourceAndTheActualCursorIncludingNonemptyTags() {
        for (String change : new String[]{"empty", "damage", "charge", "count", "duplicate"}) {
            var inventory = new InventoryPlayer(null);
            var window = new ContainerFurnace(inventory, new TileEntityFurnace());
            window.windowId = 5;
            var link = new Object();
            var receipts = new ClickReceipts();
            ItemStack stack = new ItemStack(new Item(), 2);
            stack.setTagCompound(new NBTTagCompound());
            window.getSlot(0).putStack(stack);
            assertTrue(receipts.arm(link, window, 5, 0, 0, 0));
            var prediction = new ClickPrediction(inventory, window, 0, 0);
            inventory.setItemStack(window.getSlot(0).decrStackSize(2));
            receipts.sent(link, 5, 0, 0, 0, (short) 2);
            prediction.record(receipts);
            assertTrue(receipts.finishSend(true));
            receipts.confirmed(link, 5, (short) 2, false);
            if (change.equals("duplicate")) window.getSlot(0).putStack(stack.copy());
            receipts.windowApplied(link, window, 5);
            ItemStack server = stack.copy();
            switch (change) {
                case "empty" -> server.setTagCompound(null);
                case "damage" -> server.setItemDamage(2);
                case "charge" -> server.getTagCompound().setInteger("charge", 200);
                case "count" -> server.stackSize++;
            }
            inventory.setItemStack(server);
            receipts.cursorApplied(link, window);
            assertEquals(change.equals("empty") ? RESYNCED : REJECTED, receipts.poll(link, window, 5), change);
        }
    }
}
