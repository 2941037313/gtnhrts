package com.gtnhrts.production.execution.gui;

import appeng.container.slot.SlotCraftingMatrix;
import appeng.container.slot.SlotCraftingTerm;
import appeng.container.slot.SlotDisabled;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.InventoryCraftResult;
import net.minecraft.inventory.Slot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AeTerminalSlotsTest {
    private final InventoryBasic inventory = new InventoryBasic("grid", true, 9);

    private List<Slot> terminalSlots() {
        List<Slot> slots = new ArrayList<>();
        slots.add(new Slot(inventory, 0, 0, 0));
        for (int i = 8; i >= 0; i--) slots.add(new SlotCraftingMatrix(null, inventory, i, 0, 0));
        slots.add(new SlotCraftingTerm(null, null, null, null, inventory, inventory,
                new InventoryCraftResult(), 0, 0, null));
        return slots;
    }

    @Test
    void matrixUsesInventoryOrderAndNeverIncludesAuxiliaryOrLockedSlots() {
        ContainerSlotAdapter adapter = new ContainerSlotAdapter();
        Slot player = new Slot(inventory, 1, 0, 0);
        adapter.playerSlots.add(player);
        adapter.playerSlots.add(new SlotDisabled(inventory, 2, 0, 0));
        List<Slot> slots = terminalSlots();
        adapter.inspectAeSlots(slots);
        assertEquals(List.of(player), adapter.playerSlots);
        assertTrue(adapter.storageSlots.isEmpty());
        assertSame(slots.get(10), adapter.craftResultSlot);
        assertEquals(9, adapter.craftGridSlots.size());
        for (int i = 0; i < 9; i++) assertSame(slots.get(9 - i), adapter.craftGridSlots.get(i));
    }

    @Test
    void missingOrDuplicateInputsAndResultsNeverExposeAPartialGrid() {
        for (int index : new int[]{3, 10}) {
            List<Slot> slots = terminalSlots();
            Slot removed = slots.remove(index);
            assertNoGrid(slots);
            slots.add(removed);
            slots.add(removed);
            assertNoGrid(slots);
        }
    }

    private static void assertNoGrid(List<Slot> slots) {
        ContainerSlotAdapter adapter = new ContainerSlotAdapter();
        adapter.inspectAeSlots(slots);
        assertTrue(adapter.craftGridSlots.isEmpty());
        assertNull(adapter.craftResultSlot);
        assertTrue(adapter.storageSlots.isEmpty());
    }
}
