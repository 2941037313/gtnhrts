package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class CastingPickupTest {
    private final Object server = new Object();
    private final BlockPos3 pos = new BlockPos3(1, 65, -8);
    private final InventoryBasic table = new InventoryBasic("cast", true, 2);
    private final ItemStack ingot = new ItemStack(new Item());
    private final ItemStack[] bag = new ItemStack[37];
    private final CastingPickup pickup;

    @Test void inventoryBeforeTableUpdateDoesNotImmediatelyTriggerAnotherClick() {
        assertTrue(pickup.awaitingTableUpdate(table));
        table.setInventorySlotContents(1, null);
        assertFalse(pickup.awaitingTableUpdate(table));
    }

    @Test void staleTableCannotBlockAnAlreadyReceivedProductIndefinitely() {
        for (int i = 0; i < CastingPickup.SETTLE_TICKS; i++) assertTrue(pickup.awaitingTableUpdate(table));
        assertFalse(pickup.awaitingTableUpdate(table));
    }

    @Test void droppedCastCanBeAtThePlayerEvenWhenTheTableIsHigherAndFartherAway() {
        var feet = pos.offset(-4, -2, 1);
        var area = CastingPickup.dropArea(pos, feet);
        assertTrue(area.isVecInside(net.minecraft.util.Vec3.createVectorHelper(feet.x + 0.5, feet.y + 0.5, feet.z + 0.5)));
        assertTrue(area.isVecInside(net.minecraft.util.Vec3.createVectorHelper(pos.x + 0.5, pos.y + 1, pos.z + 0.5)));
        assertFalse(area.isVecInside(net.minecraft.util.Vec3.createVectorHelper(pos.x + 10, pos.y + 1, pos.z + 0.5)));
    }

    CastingPickupTest() {
        table.setInventorySlotContents(0, new ItemStack(new Item()));
        table.setInventorySlotContents(1, ingot.copy());
        pickup = new CastingPickup(server, pos, 3, table, bag);
    }

    private boolean retry() { return pickup.mayRetry(server, table, bag, true); }

    private void reply(Object link) {
        CastingPickup.blockChanged(link, 1, 65, -8);
        CastingPickup.blockChanged(link, 1, 65, -7);
    }

    @Test void onlyAcknowledgedUnchangedTableCanBeClickedAgain() {
        reply(new Object());
        CastingPickup.blockChanged(server, 1, 65, -8);
        CastingPickup.blockChanged(server, 1, 66, -8); // unrelated face
        for (int i = 0; i < 100; i++) assertFalse(retry());
        reply(server);
        for (int i = 1; i < CastingPickup.SETTLE_TICKS; i++) assertFalse(retry());
        assertTrue(retry());
    }

    @Test void deliveryBeforeTableSyncNeverRemovesTheMoldEvenIfTheIngotMovesAgain() {
        bag[3] = ingot.copy();
        assertFalse(retry());
        reply(server);
        bag[3] = null;
        for (int i = 0; i < 100; i++) assertFalse(retry());
    }

    @Test void clearedTableOrChangedMoldInvalidatesAnOldPickup() {
        reply(server);
        table.setInventorySlotContents(1, null);
        assertFalse(retry());
        table.setInventorySlotContents(1, ingot.copy());
        for (int i = 0; i < 100; i++) assertFalse(retry());
        var next = new CastingPickup(server, pos, 3, table, bag);
        reply(server);
        table.setInventorySlotContents(0, new ItemStack(new Item()));
        for (int i = 0; i < 100; i++) assertFalse(next.mayRetry(server, table, bag, true));
    }

    @Test void restartingTheFaucetOrReconnectingPreventsRetry() {
        reply(server);
        assertFalse(pickup.mayRetry(server, table, bag, false));
        for (int i = 0; i < 100; i++) assertFalse(retry());
        var next = new CastingPickup(server, pos, 3, table, bag);
        reply(server);
        for (int i = 0; i < 100; i++) assertFalse(next.mayRetry(new Object(), table, bag, true));
    }

    @Test void acceptsOnlyRealCapacityIncludingHotbarAndNeverBackhand() {
        Arrays.fill(bag, 0, 36, new ItemStack(new Item(), 64));
        assertFalse(CastingPickup.fits(bag, ingot));
        bag[0] = ingot.copy();
        bag[0].stackSize = 63;
        assertTrue(CastingPickup.fits(bag, ingot));
        ingot.stackSize = 2;
        assertFalse(CastingPickup.fits(bag, ingot));
        bag[34] = ingot.copy();
        assertTrue(CastingPickup.fits(bag, ingot));
        bag[34].setStackDisplayName("Different");
        assertFalse(CastingPickup.fits(bag, ingot));
    }
}
