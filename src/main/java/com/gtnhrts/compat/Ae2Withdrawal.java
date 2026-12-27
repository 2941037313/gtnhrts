package com.gtnhrts.compat;

/** AE 的整组点击不能指定数量。按实际物品上限和每个容器携带的毫桶数判断，避免一次取走过多单元。 */
final class Ae2Withdrawal {
    private Ae2Withdrawal() {}

    // A modern ME terminal can add to a matching cursor. Bound both the number of
    // ordinary pickup actions and the total count, even if its stock changes in flight.
    static final int MAX_BURST = 16;

    record Batch(String action, int packets, int maxItems, boolean cursor) {}

    /** 先拿半组/整组，按实收数滚回零头。仅当比原来的半组加逐个取更省包时才用。 */
    static Batch rounded(int need, int maxStack, long stock, int room, int budget) {
        if (need <= 1 || need >= maxStack || room < need || stock < need) return null;
        int half = (maxStack + 1) / 2;
        int amount = need < half ? half : maxStack;
        int excess = amount - need;
        int regular = need < half ? need : 1 + need - half;
        if (excess > MAX_BURST || 1 + excess >= regular || 1 + excess > budget) return null;
        return new Batch(amount == half ? "SPLIT_OR_PLACE_SINGLE" : "PICKUP_OR_SET_DOWN", 1, amount, true);
    }

    static Batch plan(boolean fullStack, int requested, int maxStack, long stock, int room,
                      int packetBudget, boolean allowBatch) {
        if (packetBudget <= 0 || maxStack <= 0 || stock <= 0) return null;
        if (fullStack) return new Batch(action(true), 1, maxStack, false);
        if (room <= 0) return null;
        if (!allowBatch || requested <= 1) return new Batch(action(false), 1, 1, true);
        int limit = Math.min(room, Math.min(requested, maxStack));
        // AE2 takes ceil(min(stock, stackLimit) / 2). Only use it if even a stock
        // increase before delivery could not overdraw the order or its landing slot.
        int half = maxStack / 2 + maxStack % 2;
        if (half > 1 && limit >= half && stock >= half)
            return new Batch("SPLIT_OR_PLACE_SINGLE", 1, half, true);
        int count = (int) Math.min(stock, Math.min(limit, Math.min(packetBudget, MAX_BURST)));
        return new Batch(action(false), count, count, true);
    }

    static String action(boolean fullStack) {
        return fullStack ? "SHIFT_CLICK" : "PICKUP_SINGLE";
    }

    static boolean canTakeStack(int requested, int maxStack, int unitsPerItem) {
        return unitsPerItem > 0 && maxStack > 0 && requested >= (long) maxStack * unitsPerItem;
    }
}
