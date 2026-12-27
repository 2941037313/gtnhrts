package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.compat.tinkers.TinkersUpgrade;
import com.gtnhrts.production.recipe.ToolReplacement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.item.ItemStack;

/** 记录一单生产开始时玩家摆好的快捷栏。所有实际换位仍经过服务端的普通容器点击。 */
final class ProductionHotbar {
    private static EntityClientPlayerMP owner;
    private static final ItemStack[] original = new ItemStack[9];
    private static final ItemStack[] lastVisible = new ItemStack[9];
    private static boolean watchingInventory;
    private static boolean inStep;
    private static int selected, lastSelected, restoreIndex;
    // 工作台关闭后，服务端还可能补发产物和空单元的槽位。先等背包同步，再发换位点击。
    private static final int RESTORE_DELAY_TICKS = 4;
    private static int restoreDelay;

    static final class SlotNeeded extends RuntimeException {
        private SlotNeeded() { super(null, null, false, false); }
    }

    static void beginStep(Minecraft mc) {
        if (owner != mc.thePlayer) {
            owner = mc.thePlayer;
            for (int i = 0; i < 9; i++) original[i] = ItemStack.copyItemStack(owner.inventory.mainInventory[i]);
            selected = owner.inventory.currentItem;
        } else if (owner.inventory.currentItem != lastSelected) {
            selected = owner.inventory.currentItem;
        }
        inStep = true;
        restoreIndex = 0;
        restoreDelay = RESTORE_DELAY_TICKS;
    }

    static void endStep() {
        lastSelected = owner.inventory.currentItem;
        inStep = false;
    }

    static boolean isReserved(int slot) {
        return inStep && slot >= 0 && slot < 9 && original[slot] != null;
    }

    static int chooseSwapSlot(int preferred, boolean[] occupied) {
        int reserved = 0;
        for (int i = 0; i < 9; i++) {
            if (isReserved(i)) reserved |= 1 << i;
        }
        int candidate = HeadlessContainerHelper.HotbarSwapPolicy.chooseProductionSlot(preferred, occupied, reserved);
        if (candidate >= 0) return candidate;
        // 在公共换槽入口中止本 tick，外层保留当前工序，防止调用方继续拿错误的物品右键。
        throw new SlotNeeded();
    }

    static void forget() {
        owner = null;
        inStep = false;
        watchingInventory = false;
    }

    static void observeInventory(Minecraft mc, boolean visible) {
        if (owner != mc.thePlayer) { forget(); return; }
        if (owner == null) return;
        if (visible || watchingInventory) {
            for (int i = 0; i < 9; i++) {
                ItemStack stack = owner.inventory.mainInventory[i];
                if (watchingInventory && !ItemStack.areItemStacksEqual(lastVisible[i], stack)) {
                    original[i] = ItemStack.copyItemStack(stack);
                }
                lastVisible[i] = ItemStack.copyItemStack(stack);
            }
        }
        watchingInventory = visible;
    }

    /** 换件后的工具就是原件。否则收尾时会把背包里同款的备用工具换回快捷栏。 */
    static void acceptToolUpgrade(ToolReplacement change) {
        if (!inStep || owner == null || change == null || change.inventorySlot() >= original.length) return;
        int slot = change.inventorySlot();
        ItemStack result = owner.inventory.mainInventory[slot];
        if (change.before().equals(TinkersUpgrade.fingerprint(original[slot]))
                && change.after().equals(TinkersUpgrade.fingerprint(result))) {
            original[slot] = result.copy();
        }
    }

    static void finish(Minecraft mc) {
        if (owner == null || owner != mc.thePlayer || mc.playerController == null) return;
        if (mc.currentScreen != null || owner.openContainer != owner.inventoryContainer
                || owner.inventory.getItemStack() != null) return;
        if (restoreDelay > 0) {
            restoreDelay--;
            return;
        }
        if (owner.inventory.currentItem == lastSelected && lastSelected != selected) {
            owner.inventory.currentItem = selected;
            lastSelected = selected;
            mc.playerController.updateController();
        }
        ItemStack[] inv = owner.inventory.mainInventory;
        while (restoreIndex < 9) {
            int slot = restoreIndex++;
            int main = -1;
            for (int i = 9; i < 36; i++) {
                // 空位临时装入的材料放回主背包；归还从合成格返回主背包的原工具。
                if (original[slot] == null && inv[slot] != null && inv[i] == null
                        || original[slot] != null && original[slot].getMaxStackSize() == 1
                        && !sameItem(inv[slot], original[slot]) && sameItem(inv[i], original[slot])) {
                    main = i;
                    break;
                }
            }
            if (main >= 0) {
                HeadlessContainerHelper.playerInventoryWindowClick(mc,
                        HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, main), slot, 2);
                return;
            }
        }
        forget();
    }

    private static boolean sameItem(ItemStack a, ItemStack b) {
        return a != null && b != null && a.isItemEqual(b) && ItemStack.areItemStackTagsEqual(a, b);
    }
}
