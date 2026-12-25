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
