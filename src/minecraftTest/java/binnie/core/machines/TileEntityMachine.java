package binnie.core.machines;

import net.minecraft.tileentity.TileEntityDispenser;

/** Only the reflective inventory identity used by the client is needed in the test runtime. */
public class TileEntityMachine extends TileEntityDispenser {
    public int capacity = 400;
    @Override public int getSizeInventory() { return capacity; }
    public TileEntityMachine getMachine() { return this; }
    public TileEntityMachine getPackage() { return this; }
    public String getUID() { return "diamond.compartment"; }
}
