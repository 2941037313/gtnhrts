package com.gtnhrts.compat.nei;

import com.gtnhrts.production.execution.gui.ClickReceipts;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.gtnhrts.compat.nei.NeiCraftingOverlayHelper.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class NeiCraftingOverlayTest {
    // 测试环境不运行 NEI 给 GuiContainer 注入 manager 的 ASM。
    public static class Manager {
        static final GuiContainer foreground = mock(GuiCrafting.class);
        public static Object getManager() { return foreground; }
        public static Object getManager(GuiContainer gui) { return gui == foreground ? foreground : null; }
    }

    private final Container window = new Container() {
        { addSlotToContainer(new Slot(new InventoryBasic("grid", false, 1), 0, 0, 0)); }
        @Override public boolean canInteractWith(EntityPlayer player) { return true; }
    };

    @Test void backgroundTableMustHaveItsOwnManagerBeforeClearing() throws ReflectiveOperationException {
        var table = mock(GuiCrafting.class);
        table.inventorySlots = window;
        assertFalse(hasClickManager(Manager.class, table));
        assertTrue(hasClickManager(Manager.class, Manager.foreground));
    }

    @Test void onlyAnUnchangedDefaultTransferWithoutClicksCanUseManualFilling() {
        var stack = new ItemStack(new Item(), 4);
        window.getSlot(0).putStack(stack);
        var before = List.of(stack.copy());
        assertEquals(0, checkedTransfer(window, before, 0, 4, false, true));
        assertThrows(ClickReceipts.Hold.class, () -> checkedTransfer(window, before, 0, 4, true, true));
        assertThrows(ClickReceipts.Hold.class, () -> checkedTransfer(window, before, 0, 4, false, false));
        assertThrows(ClickReceipts.Hold.class, () -> checkedTransfer(window, before, 5, 4, true, true));
        assertEquals(4, checkedTransfer(window, before, 4, 4, false, false));
        stack.stackSize--;
        assertThrows(ClickReceipts.Hold.class, () -> checkedTransfer(window, before, 0, 4, false, true));
        window.getSlot(0).putStack(null);
        assertThrows(ClickReceipts.Hold.class, () -> checkedTransfer(window, before, 0, 4, false, true));
    }
}
