package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.production.execution.actions.MachineInputLoans;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 生产流程只能操作容器中映射的快捷栏和主背包。Backhand 在数组尾部追加的副手格
 * 既不能作为空位接收产物，也不能算作可供机器使用的材料。
 */
public final class ProductionInventory {
    private ProductionInventory() {}

    // 仅在客户端当前生产步内生效。回执仍读完整背包，选料时才扣除保管数量。
    private static MachineInputLoans held;
    private static ItemStack[] bag;

    static void protect(MachineInputLoans loans, ItemStack[] inventory) {
        held = loans;
        bag = inventory;
    }

    public static int usable(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0) return 0;
        int locked = held == null ? 0 : held.held(stack);
        if (locked == 0) return stack.stackSize;
        // 同 NBT 的分散堆叠按固定格序扣减一次。不能把同一份余量同时分给多格。
        for (int i = 0; i < limit(bag); i++) {
            if (bag[i] == stack) return Math.max(0, stack.stackSize - locked);
            if (ClickPrediction.sameKind(bag[i], stack)) locked = Math.max(0, locked - bag[i].stackSize);
        }
        return 0;
    }

    public static int limit(ItemStack[] inventory) {
        return inventory == null ? 0 : GtnhToolMatchLogic.sanitizeMainInventoryScanLength(inventory.length);
    }

    /** 只读遍历用的视图，保留原始槽位顺序和空格，不复制物品。 */
    public static List<ItemStack> slots(ItemStack[] inventory) {
        if (inventory == null) return List.of();
        return Arrays.asList(inventory).subList(0, limit(inventory));
    }

    /** 统计玩家主背包与当前鼠标光标所持物品栈中匹配 {@code key} 的固体物品总件数。 */
    public static int countSolidIncludingCursor(Minecraft mc, ItemKey key) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null || key == null) return 0;
        int sum = 0;
        for (ItemStack st : slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (cursor != null && cursor.stackSize > 0 && ItemKeyAdapter.stackMatches(cursor, key)) {
            sum += cursor.stackSize;
        }
        return sum;
    }

    /** 逐栈分摊同一份预留量。每次扫描传入新的、可写的预留副本。 */
    public static int availableInStack(ItemStack stack, Map<ItemKey, Integer> pendingReservations) {
        if (stack == null || stack.stackSize <= 0) return 0;
        int available = usable(stack);
        if (available == 0 || pendingReservations == null || pendingReservations.isEmpty()) return available;
        return available - ProductionJob.FluidContainerReservationPolicy.consumeMatchingReservation(
                pendingReservations, ItemKeyAdapter.fromStack(stack), available);
    }

    public static int freeSlots(Minecraft mc) {
        return freeSlots(mc, false);
    }

    /** 调度和开箱后都按玩家实际可用的背包格计数，排除保留格和副手。 */
    public static int freeSlots(Minecraft mc, boolean backpackOnly) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return 0;
        var inventory = mc.thePlayer.inventory.mainInventory;
        return backpackOnly ? freeBackpackSlots(inventory) : countFree(inventory, 0);
    }

    /** 取料计划可借用随身背包，窗口点击和拆堆仍只认玩家当前空格。 */
    public static int carrySlots(Minecraft mc) {
        int free = freeSlots(mc);
        if (mc == null || mc.thePlayer == null) return free;
        return free + com.gtnhrts.world.StationRegistry.get().freeCraftingBagSlots();
    }

    /** 蓄水仓拆分空单元时不能借用快捷栏。 */
    static int freeBackpackSlots(ItemStack[] inventory) {
        return countFree(inventory, 9);
    }

    static int countFree(ItemStack[] inventory, int first) {
        int free = 0;
        for (int i = first, end = limit(inventory); i < end; i++) {
            if (!ProductionHotbar.isReserved(i) && (inventory[i] == null || inventory[i].stackSize <= 0)) free++;
        }
        return free;
    }
}
