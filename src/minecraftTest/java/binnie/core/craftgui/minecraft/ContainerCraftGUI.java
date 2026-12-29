package binnie.core.craftgui.minecraft;

import binnie.core.machines.TileEntityMachine;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;

/** The GUI retains its opening tile and its own tab slots through client block updates. */
public class ContainerCraftGUI extends Container {
    public record Window(TileEntityMachine tile) {
        public TileEntityMachine getInventory() { return tile; }
    }

    private final Window window;

    public ContainerCraftGUI(InventoryPlayer bag, TileEntityMachine tile) {
        window = new Window(tile);
        var tabs = new InventoryBasic("diamond", false, tile.getSizeInventory());
        for (int i = 0; i < tabs.getSizeInventory(); i++) addSlotToContainer(new Slot(tabs, i, 0, 0));
        for (int i = 0; i < 36; i++) addSlotToContainer(new Slot(bag, i, 0, 0));
    }

    @Override public boolean canInteractWith(EntityPlayer player) { return true; }
}
