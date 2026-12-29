package ganymedes01.etfuturum.inventory;

import ganymedes01.etfuturum.tileentities.TileEntityBarrel;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;

public class ContainerChestGeneric extends ContainerChest {
    public ContainerChestGeneric(InventoryPlayer bag, TileEntityBarrel barrel) {
        super(bag, barrel);
    }
}
