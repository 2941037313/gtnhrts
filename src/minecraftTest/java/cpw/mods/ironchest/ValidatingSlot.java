package cpw.mods.ironchest;

import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

/** 模拟铁箱的物品过滤槽，保留原版 Slot 的拾取行为。 */
public final class ValidatingSlot extends Slot {
    public ValidatingSlot(IInventory storage, int index) {
        super(storage, index, 0, 0);
    }

    @Override public boolean isItemValid(ItemStack stack) {
        return inventory.isItemValidForSlot(getSlotIndex(), stack);
    }
}
