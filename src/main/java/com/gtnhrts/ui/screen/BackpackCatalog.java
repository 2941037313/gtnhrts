package com.gtnhrts.ui.screen;

import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.BackpackStorageBridge.CarriedBackpack;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.screen.ItemPriorityPage.Model;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

final class BackpackCatalog {
    static Map<String, Model> read() {
        var rows = new LinkedHashMap<String, Model>();
        var nei = codechicken.nei.ItemList.items;
        if (nei != null) for (var stack : nei) add(rows, stack);
        for (Object value : Item.itemRegistry) {
            if (!(value instanceof Item item) || !BackpackStorageBridge.isBackpackClassOrRegistry(
                    item.getClass().getName(), ItemKeyAdapter.getCachedRegistryId(item))) continue;
            try {
                var variants = new ArrayList<ItemStack>();
                if (item.getHasSubtypes()) item.getSubItems(item, item.getCreativeTab(), variants);
                if (variants.isEmpty()) add(rows, new ItemStack(item));
                for (var stack : variants) add(rows, stack);
            } catch (RuntimeException | LinkageError ignored) { /* Some items need actual bag NBT. */ }
        }
        var mc = Minecraft.getMinecraft();
        for (var bag : BackpackStorageBridge.scanPlayerBackpacks(mc.thePlayer)) {
            rows.putIfAbsent(bag.model, new Model(bag.model, ItemStack.copyItemStack(bag.item), bag.displayName, 0));
        }
        return rows;
    }

    private static void add(Map<String, Model> rows, ItemStack stack) {
        if (!BackpackStorageBridge.isAnyBackpackItem(stack)) return;
        try {
            var id = BackpackStorageBridge.model(stack);
            if (id.isEmpty() || rows.containsKey(id)) return;
            var icon = stack.copy();
            icon.stackSize = 1;
            rows.put(id, new Model(id, icon, icon.getDisplayName(), 0));
        } catch (RuntimeException | LinkageError ignored) { /* Skip invalid variants. */ }
    }

    static void unload(CommanderWidgets k, List<CarriedBackpack> bags, Consumer<String> toast) {
        k.title(k.header.inset(k.pad, 0).after(34), zhEn("选择背包卸货", "Unload a backpack"));
        k.paint(k.body.top(32), (w,h,o) -> text(zhEn("只卸矿物到附近仓储，其他物品留在包里。", "Move ores to nearby storage. Leave other items in the bag."),
                4,0,w - 8,h,12,k.colors.muted));
        if (bags.isEmpty()) {
            k.paint(k.body.below(32), (w,h,o) -> center(zhEn("身上没有可以卸货的背包", "No eligible backpacks equipped or carried"),
                    0,0,w,h,13,k.colors.muted));
            return;
        }
        k.virtualList("backpack_unload", k.body.below(34), bags.size(), 39, 24, null, i -> bags.get(i).item,
                (i,w,h,over) -> {
                    var bag = bags.get(i);
                    String where = bag.kind == BackpackStorageBridge.KIND_MAIN_INV
                            ? zhEn("物品栏 ", "Slot ") + (bag.slotIndex + 1) : zhEn("穿戴", "Equipped");
                    text(bag.displayName, 40, 0, w - 185, h, 13, k.colors.ink);
                    right(where, w - 144, 0, 80, h, 12, k.colors.muted);
                    right(zhEn("卸货", "Unload"), w - 62, 0, 54, h, 12, k.colors.accent);
                }, (i,button) -> {
                    if (button != 0) return;
                    if (TaskManager.get().unloadBackpack(bags.get(i))) Minecraft.getMinecraft().displayGuiScreen(null);
                    else toast.accept(zhEn("请先结束当前操作，再选择卸货", "Finish the current action before unloading"));
                });
    }
}
