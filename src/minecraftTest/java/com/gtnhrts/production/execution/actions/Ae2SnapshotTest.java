package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status;
import com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class Ae2SnapshotTest {
    private final Container window = new Container() {
        @Override public boolean canInteractWith(EntityPlayer player) { return true; }
    };

    @Test void onlyAReceivedEmptyUpdateCanClearAnEarlierInventory() {
        Ae2SyncWindow sync = new Ae2SyncWindow();
        window.windowId = 1;
        int ticks = 0;
        for (Ae2Status status : List.of(Ae2Status.UNPOWERED, Ae2Status.UNAVAILABLE, Ae2Status.UNSYNCED)) {
            var unavailable = new Ae2Snapshot(status, List.of(), 1);
            for (int t = 0; t < Ae2SyncWindow.MAX_TICKS; t++)
                assertFalse(sync.ready(++ticks, window, unavailable));
        }
        assertFalse(sync.ready(++ticks, window, new Ae2Snapshot(Ae2Status.EMPTY, List.of(), 0)));
        var received = new Ae2Snapshot(Ae2Status.EMPTY, List.of(), 2);
        for (int t = 0; t < 24; t++) assertFalse(sync.ready(++ticks, window, received));
        assertTrue(sync.ready(++ticks, window, received));
        assertFalse(sync.ready(++ticks, window, new Ae2Snapshot(Ae2Status.UNPOWERED, List.of(), 0)));
        assertFalse(sync.ready(++ticks, window, received));
    }

    @Test void changingQuantitiesDoNotStarveSyncButChangingPreciseKeysDoesResetIt() {
        Ae2SyncWindow sync = new Ae2SyncWindow();
        window.windowId = 5;
        Item item = new Item();
        ItemStack stack = new ItemStack(item, 1, 7);
        stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setInteger("variant", 1);
        for (int tick = 1; tick <= 27; tick++) {
            var sample = new Ae2Snapshot(Ae2Status.AVAILABLE, List.of(new StoredEntry(stack, tick)), tick);
            assertEquals(tick >= 25, sync.ready(tick, window, sample));
        }
        var other = stack.copy();
        other.getTagCompound().setInteger("variant", 2);
        var changed = new Ae2Snapshot(Ae2Status.AVAILABLE, List.of(new StoredEntry(other, 27)), 28);
        assertFalse(sync.ready(28, window, changed));
        assertTrue(sync.ready(44, window, changed));
        assertThrows(UnsupportedOperationException.class, () -> changed.entries().clear());
    }

    @Test void changingNativeVolumeIsStableButAChannelToggleOrDifferentLiquidNeedsANewObservation() {
        var sync = new Ae2SyncWindow();
        window.windowId = 7;
        var water = ItemKey.fluid("water");
        for (int tick = 1; tick <= 25; tick++) {
            var sample = new Ae2Snapshot(Ae2Status.AVAILABLE, List.of(), tick, Map.of(water, (long) tick), true);
            assertEquals(tick == 25, sync.ready(tick, window, sample));
        }
        var rubber = new Ae2Snapshot(Ae2Status.AVAILABLE, List.of(), 26, Map.of(ItemKey.fluid("molten.rubber"), 144L), true);
        assertFalse(sync.ready(26, window, rubber));
        assertTrue(sync.ready(42, window, rubber));
        var empty = new Ae2Snapshot(Ae2Status.EMPTY, List.of(), 27, Map.of(), true);
        assertFalse(sync.ready(43, window, empty));
        assertTrue(sync.ready(59, window, empty));
        var filtered = new Ae2Snapshot(Ae2Status.EMPTY, List.of(), 27, Map.of(), false);
        assertFalse(sync.ready(60, window, filtered));
        assertTrue(sync.ready(76, window, filtered));
        assertThrows(UnsupportedOperationException.class, () -> rubber.fluids().clear());
    }
}
