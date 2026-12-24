package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 用容器 NBT 副本模拟由 GT 槽位返回的量具、原单元和余液。物品栏与光标按真实 ItemStack 核算。 */
class MeteredPortionTest {
    private final Item flask = new Item(), cell = new Item(), tank = new Item();
    private static final String RUBBER = "molten.rubber";

    private static ItemStack fill(Item item, int capacity, int amount) {
        ItemStack stack = new ItemStack(item);
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("Capacity", capacity);
        if (amount > 0) {
            tag.setString("FluidName", RUBBER);
            tag.setInteger("Amount", amount);
        }
        stack.setTagCompound(tag);
        return stack;
    }

    private MeteredPortion fromTank(int need) {
        return new MeteredPortion(fill(tank, 64000, 16000), RUBBER, 16000, need,
                fill(flask, need, 0), fill(flask, need, need), null, null, null);
    }

    @Test
    void smallDosePreservesOriginalTankAndRejectsDifferentAmountOrFluid() {
        var dose = fromTank(72);
        assertEquals(16000, dose.initialTankAmount());
        assertEquals(15928, dose.finalTankAmount());
        assertTrue(MeteredPortion.same(dose.input(), fill(flask, 72, 0)));
        assertTrue(dose.matches(fill(flask, 72, 72)));
        assertFalse(dose.matches(fill(flask, 72, 71)));
        assertFalse(dose.matches(fill(flask, 1000, 72)));
        var other = fill(flask, 72, 72);
        other.getTagCompound().setString("FluidName", "water");
        assertFalse(dose.matches(other));
        assertTrue(dose.advance());
        assertThrows(IllegalArgumentException.class, () -> fromTank(0));
        assertThrows(IllegalArgumentException.class, () -> fromTank(1000));
    }

    @Test
    void largeCellMustBeRecoveredWithExactRemainderBeforeRemovingEmptyTank() {
        var dose = new MeteredPortion(fill(tank, 64000, 0), RUBBER, 16000, 72,
                fill(flask, 72, 0), fill(flask, 72, 72), fill(cell, 16000, 16000),
                fill(cell, 16000, 0), fill(cell, 16000, 15928));
        assertEquals(0, dose.initialTankAmount());
        assertEquals(0, dose.tankBefore());
        assertTrue(MeteredPortion.same(dose.input(), fill(cell, 16000, 16000)));
        assertTrue(MeteredPortion.same(dose.output(), fill(cell, 16000, 0)));
        assertFalse(dose.advance());
        assertEquals(16000, dose.tankBefore());
        assertFalse(dose.recoveringCell());
        assertTrue(MeteredPortion.same(dose.input(), fill(flask, 72, 0)));
        assertTrue(dose.matches(dose.output()));
        assertFalse(dose.advance());
        assertTrue(dose.recoveringCell());
        assertEquals(15928, dose.tankBefore());
        assertTrue(MeteredPortion.same(dose.input(), fill(cell, 16000, 0)));
        assertFalse(MeteredPortion.same(dose.output(), fill(cell, 16000, 16000)));
        assertTrue(MeteredPortion.same(dose.output(), fill(cell, 16000, 15928)));
        assertTrue(dose.advance());
        assertEquals(0, dose.finalTankAmount());
    }

    @Test
    void movingFlaskToCursorIsNotDeliveryAndDoesNotAuthorizeAnyOtherFlask() {
        var dose = fromTank(72);
        var player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("box", false, 27));
        var slots = ContainerSlotAdapter.inspect(window, null, null);
        player.setInventorySlotContents(9, fill(flask, 1000, 72));
        assertNull(dose.select(slots, RUBBER, 72, Map.of()));
        player.setInventorySlotContents(10, fill(flask, 72, 72));
        player.setInventorySlotContents(11, fill(flask, 72, 0));
        assertNull(dose.select(slots, RUBBER, 36, Map.of()));
        assertNull(dose.select(slots, "water", 72, Map.of()));
        var choice = dose.select(slots, RUBBER, 72, Map.of());
        assertEquals(10, choice.slot.getSlotIndex());
        assertEquals(1, choice.maxPourableCount);
        assertEquals(72, dose.carried(player.mainInventory, null));
        player.setInventorySlotContents(10, null);
        assertEquals(72, dose.carried(player.mainInventory, fill(flask, 72, 72)));
        assertFalse(dose.receivedEmpty(player.mainInventory, null));
        assertTrue(dose.receivedEmpty(player.mainInventory, fill(flask, 72, 0)));
        assertEquals(0, dose.carried(player.mainInventory, fill(flask, 72, 0)));
        assertFalse(dose.confirmed(player.mainInventory, null, 72));
        assertFalse(dose.confirmed(player.mainInventory, fill(flask, 72, 0), 71));
        assertFalse(dose.confirmed(player.mainInventory, fill(flask, 1000, 0), 72));
        assertTrue(dose.confirmed(player.mainInventory, fill(flask, 72, 0), 72));
    }
}
