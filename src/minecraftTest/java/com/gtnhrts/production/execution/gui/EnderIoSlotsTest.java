package com.gtnhrts.production.execution.gui;

import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.world.EnderIoMachine;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.interaction.click.ContainerSlotAdapter.enderIoSlots;
import static com.gtnhrts.world.EnderIoMachine.*;
import static org.junit.jupiter.api.Assertions.*;

class EnderIoSlotsTest {
    private final InventoryBasic tile = new InventoryBasic("machine", true, 10);
    private final InventoryBasic other = new InventoryBasic("other", true, 10);

    private static class Window extends Container {
        @Override public boolean canInteractWith(EntityPlayer player) { return true; }
        void add(InventoryBasic inventory, int index) {
            addSlotToContainer(new Slot(inventory, index, 0, 0));
        }
    }

    @Test void determinesPositionsByTileIndexEvenWhenWindowOrderDiffers() {
        for (var machine : EnderIoMachine.values()) {
            var window = new Window();
            int count = machine.firstOutput + machine.outputs;
            for (int i = count; i >= 0; i--) {
                window.add(other, i);
                window.add(tile, i);
            }
            var slots = enderIoSlots(window, tile, machine);
            assertNotNull(slots);
            assertEquals(count, slots.length, "capacitor stays out");
            for (int i = 0; i < count; i++) {
                assertEquals(i, slots[i].getSlotIndex());
                assertSame(tile, slots[i].inventory);
            }
        }
        assertEquals(1, SAG.inputs);
        assertEquals(2, SAG.firstOutput);
        assertEquals(6, SLICE.inputs);
        assertEquals(8, SLICE.firstOutput);
        assertEquals(3, ALLOY.inputs);
        assertEquals(3, ALLOY.firstOutput);
    }

    @Test void missingDuplicatedOrReboundSlotsRejectTheWholeWindow() {
        for (var machine : EnderIoMachine.values()) {
            var window = new Window();
            for (int i = 1; i < machine.firstOutput + machine.outputs; i++) window.add(tile, i);
            window.add(other, 0);
            assertNull(enderIoSlots(window, tile, machine));
            window.add(tile, 0);
            assertNotNull(enderIoSlots(window, tile, machine));
            window.getSlot(0).slotNumber = 1;
            assertNull(enderIoSlots(window, tile, machine));
            window.getSlot(0).slotNumber = 0;
            window.add(tile, 1);
            assertNull(enderIoSlots(window, tile, machine));
        }
    }
}
