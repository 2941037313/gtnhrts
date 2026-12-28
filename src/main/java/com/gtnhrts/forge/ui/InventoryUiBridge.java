package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.automation.item.ItemDisplayReader;
import com.gtnhrts.rts.ui.commander.InventoryPage;
import java.util.ArrayList;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;

/** Client tick only. Main inventory includes the hotbar, not armour, the cursor or external containers. */
final class InventoryUiBridge implements Supplier<InventoryPage.Snapshot> {
    private final ItemDisplayReader names = new ItemDisplayReader();

    @Override public InventoryPage.Snapshot get() {
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.thePlayer.inventory == null)
            return InventoryPage.Snapshot.unavailable();
        var slots = mc.thePlayer.inventory.mainInventory;
        if (slots == null) return InventoryPage.Snapshot.unavailable();
        var rows = new ArrayList<InventoryPage.Row>();
        for (int slot = 0; slot < slots.length; slot++) {
            var stack = slots[slot];
            if (stack == null || stack.stackSize <= 0) continue;
            var display = names.read(stack);
            rows.add(new InventoryPage.Row(slot, display.plainName(), display.iconKey(), stack.stackSize));
        }
        return new InventoryPage.Snapshot(slots.length, rows);
    }
}
