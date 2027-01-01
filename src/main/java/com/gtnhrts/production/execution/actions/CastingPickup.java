package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.ref.WeakReference;

/**
 * TConstruct's client accepts a right click even when nothing happened on the server.
 * A second click on a stale table would take the cast. Only retry after the vanilla
 * block-use response (clicked block then adjacent block), plus a settling interval
 * with the same two table slots and no sign of a delivery. No synthetic packets.
 */
public final class CastingPickup {
    static final int SETTLE_TICKS = 12;
    static final int MAX_ATTEMPTS = 3;

    /** 匠魂背包放不下时由 AbilityHelper 在玩家脚边生成实体，玩家可能隔着几格点击。 */
    static net.minecraft.util.AxisAlignedBB dropArea(BlockPos3 table, BlockPos3 feet) {
        return net.minecraft.util.AxisAlignedBB.getBoundingBox(
                Math.min(table.x, feet.x) - 2, Math.min(table.y, feet.y) - 1, Math.min(table.z, feet.z) - 2,
                Math.max(table.x, feet.x) + 3, Math.max(table.y, feet.y) + 3, Math.max(table.z, feet.z) + 3);
    }

    private static volatile WeakReference<CastingPickup> active = new WeakReference<>(null);

    private final Object link;
    private final BlockPos3 table;
    private final BlockPos3 adjacent;
    private final ItemStack lower, upper;
    private final int before;
    private boolean sawTable;
    private volatile boolean answered;
    private boolean changed;
    private int stableTicks;
    private int deliveredTicks;

    boolean awaitingTableUpdate(IInventory slots) {
        return ClickPrediction.same(lower, slots.getStackInSlot(0)) && ClickPrediction.same(upper, slots.getStackInSlot(1))
                && ++deliveredTicks <= SETTLE_TICKS;
    }

    CastingPickup(Object link, BlockPos3 table, int side, IInventory slots, ItemStack[] bag) {
        this.link = link;
        this.table = table;
        ForgeDirection face = ForgeDirection.getOrientation(side);
        adjacent = table.offset(face.offsetX, face.offsetY, face.offsetZ);
        lower = ItemStack.copyItemStack(slots.getStackInSlot(0));
        upper = ItemStack.copyItemStack(slots.getStackInSlot(1));
        before = count(bag);
        // Exactly one interaction may be pending, including when other tables are cooling.
        active = new WeakReference<>(this);
    }

    public static void blockChanged(Object link, int x, int y, int z) {
        CastingPickup receipt = active.get();
        if (receipt == null || receipt.answered || link == null || link != receipt.link) return;
        if (receipt.sawTable && matches(receipt.adjacent, x, y, z)) receipt.answered = true;
        receipt.sawTable = matches(receipt.table, x, y, z);
    }

    private static boolean matches(BlockPos3 pos, int x, int y, int z) {
        return pos.x == x && pos.y == y && pos.z == z;
    }

    private int count(ItemStack[] bag) {
        int count = 0;
        for (ItemStack stack : ProductionInventory.slots(bag)) {
            if (ClickPrediction.sameKind(stack, upper == null ? lower : upper)) count += stack.stackSize;
        }
        return count;
    }

    boolean mayRetry(Object currentLink, IInventory slots, ItemStack[] bag, boolean idle) {
        changed |= currentLink != link || !idle || !ClickPrediction.same(lower, slots.getStackInSlot(0))
                || !ClickPrediction.same(upper, slots.getStackInSlot(1)) || count(bag) != before;
        return !changed && answered && ++stableTicks >= SETTLE_TICKS;
    }

    static boolean fits(ItemStack[] bag, ItemStack item) {
        if (item == null || item.stackSize <= 0) return false;
        int needed = item.stackSize;
        int limit = Math.min(64, item.getMaxStackSize());
        for (ItemStack stack : ProductionInventory.slots(bag)) {
            if (stack == null) needed -= limit;
            else if (stack.isStackable() && stack.isItemEqual(item) && ItemStack.areItemStackTagsEqual(stack, item))
                needed -= Math.max(0, limit - stack.stackSize);
            if (needed <= 0) return true;
        }
        return false;
    }
}
