package com.gtnhrts.production.execution;

import com.gtnhrts.compat.BogoSorterBridge;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.compat.tinkers.TinkersUpgrade;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.InventoryReturnSync;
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
    private static boolean sortAfterRestore;
    private static int selected, lastSelected, restoreIndex;
    // 工作台关闭后，服务端还可能补发产物和空单元的槽位。先等背包同步，再发换位点击。
    private static final int RESTORE_DELAY_TICKS = 4;
    private static int restoreDelay;

    // 快捷栏九格都由玩家占用时，借一格。原物品留在交换的主背包格，不能当作杂物卸走。
    private record Loan(int hotbar, int main, ItemStack parked) {}
    private static Loan loan;
    private static int restoreNotBefore;

    static void beginStep(Minecraft mc) {
        if (owner != mc.thePlayer) {
            loan = null;
            sortAfterRestore = false;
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
        if (!inStep || slot < 0) return false;
        if (loan != null && sameItem(owner.inventory.mainInventory[loan.main], loan.parked)) {
            if (slot == loan.main) return true;
            if (slot == loan.hotbar) return false;
        }
        return slot < 9 && original[slot] != null;
    }

    static int chooseSwapSlot(int preferred, boolean[] occupied) {
        int reserved = 0;
        for (int i = 0; i < 9; i++) {
            if (isReserved(i)) reserved |= 1 << i;
        }
        return HeadlessContainerHelper.HotbarSwapPolicy.chooseProductionSlot(preferred, occupied, reserved);
    }

    static void recordSwap(int main, int hotbar, ItemStack displaced) {
        if (!inStep || main < 9 || original[hotbar] == null || displaced == null) return;
        if (loan != null && sameItem(owner.inventory.mainInventory[loan.main], loan.parked)) return;
        if (sameItem(displaced, original[hotbar]) && sameItem(owner.inventory.mainInventory[main], displaced)) {
            loan = new Loan(hotbar, main, displaced);
            restoreNotBefore = -1;
        }
    }

    /** 操作结束后从原格换回。借位上即使收到了成品，也会在这一次交换中回到主背包。 */
    static boolean restoreLoan(Minecraft mc) {
        if (loan == null || owner == null || owner != mc.thePlayer || mc.playerController == null
                || owner.openContainer != owner.inventoryContainer || owner.inventory.getItemStack() != null
                || HeadlessContainerHelper.shouldYieldContainerActions(mc)) return false;
        // 等关窗后的窗口 0 槽位更新。太早交换会使迟到的成品包覆盖客户端刚还原的快捷栏。
        if (restoreNotBefore < 0) restoreNotBefore = owner.ticksExisted + RESTORE_DELAY_TICKS;
        if (owner.ticksExisted < restoreNotBefore || ClickReceipts.live().unsettled()
                || InventoryReturnSync.waiting(owner)) return true;
        Loan saved = loan;
        if (!sameItem(owner.inventory.mainInventory[saved.main], saved.parked)) {
            loan = null; // 已由动作还原，或原物品已被玩家移动。不要搜索并换走同款备用品。
            return false;
        }
        int source = HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, saved.main);
        if (source < 0) return false;
        HeadlessContainerHelper.playerInventoryWindowClick(mc, source, saved.hotbar, 2);
        loan = null;
        return true;
    }

    static void orderCompleted() {
        sortAfterRestore = true;
    }

    static void forget() {
        sortAfterRestore = false;
        loan = null;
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
                    if (loan != null && i == loan.hotbar) loan = null;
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
        if (restoreLoan(mc)) return;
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
                        && !sameAfterCraft(inv[slot], original[slot]) && sameAfterCraft(inv[i], original[slot])) {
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
        // Wait for the last hotbar swap. Consecutive orders share one final main-inventory sort.
        if (sortAfterRestore && com.gtnhrts.RtsConfig.sortAfterCrafting) {
            if (ClickReceipts.live().unsettled() || InventoryReturnSync.waiting(owner)) return;
            BogoSorterBridge.sortMainInventory(owner);
        }
        forget();
    }

    private static boolean sameItem(ItemStack a, ItemStack b) {
        return a != null && b != null && a.isItemEqual(b) && ItemStack.areItemStackTagsEqual(a, b);
    }

    static boolean sameAfterCraft(ItemStack current, ItemStack original) {
        if (sameItem(current, original)) return true;
        if (current == null || original == null || !current.isItemEqual(original)
                || !original.hasTagCompound() || !original.getTagCompound().hasKey("GT.ToolStats")) return false;
        var key = com.gtnhrts.production.recipe.ItemKeyAdapter.fromStack(original);
        return key != null && java.util.Objects.equals(
                OrderStorageReturns.identityTags(key, current.getTagCompound()),
                OrderStorageReturns.identityTags(key, original.getTagCompound()));
    }
}
