package com.gtnhrts.compat;

/** AE 的整组点击不能指定数量。按实际物品上限和每个容器携带的毫桶数判断，避免一次取走过多单元。 */
final class Ae2Withdrawal {
    private Ae2Withdrawal() {}

    static String action(boolean fullStack) {
        return fullStack ? "SHIFT_CLICK" : "PICKUP_SINGLE";
    }

    static boolean canTakeStack(int requested, int maxStack, int unitsPerItem) {
        return unitsPerItem > 0 && maxStack > 0 && requested >= (long) maxStack * unitsPerItem;
    }
}
