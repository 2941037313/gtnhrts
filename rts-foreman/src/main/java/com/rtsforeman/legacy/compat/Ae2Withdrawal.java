package com.rtsforeman.legacy.compat;

import com.rtsforeman.legacy.production.recipe.ItemKey;

/** AE 的整组点击不能指定数量。按实际物品上限和每个容器携带的毫桶数判断，避免一次取走过多单元。 */
final class Ae2Withdrawal {
    private Ae2Withdrawal() {}

    static boolean requiresRealStack(ItemKey wanted) {
        if (wanted.isFluid() || wanted.registryId.contains("#fluid=")
                || "IC2:itemFluidCell".equals(wanted.registryId)
                || "IC2:itemCellEmpty".equals(wanted.registryId)) return true;
        for (String tag : wanted.oreTags) {
            if (tag != null && tag.startsWith("cell") && tag.length() > 4
                    && Character.isUpperCase(tag.charAt(4))) return true;
        }
        return false;
    }

    static boolean canTakeStack(int requested, int maxStack, int unitsPerItem) {
        return unitsPerItem > 0 && maxStack > 0 && requested >= (long) maxStack * unitsPerItem;
    }
}
