package com.gtnhrts.production.execution.gui;

import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerFurnace;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntityFurnace;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.execution.gui.ClickReceipts.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class ClickPredictionTest {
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
                    || change.equals("unrelated");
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
