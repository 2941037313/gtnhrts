package com.gtnhrts.production.recipe;

import com.gtnhrts.RtsConfig;
import net.minecraft.item.ItemStack;

/** Compare only candidates already validated for the actual source, liquid and destination. */
public final class FluidCarrierChoice {
    private FluidCarrierChoice() {}

    public static boolean preferred(ItemStack stack) {
        String preference = RtsConfig.preferredFluidContainer;
        if (stack == null || "AUTO".equals(preference)) return false;
        String id = ItemKeyAdapter.getCachedRegistryId(stack.getItem());
        return switch (preference) {
            case "UFC" -> "IC2:itemFluidCell".equalsIgnoreCase(id);
            case "METAL" -> ItemKeyAdapter.isGtLargeFluidCell(stack);
            case "TANK" -> ItemKeyAdapter.isBulkFluidCarrier(stack) && !ItemKeyAdapter.isGtLargeFluidCell(stack);
            default -> id != null && preference.equalsIgnoreCase(id + "@" + stack.getItemDamage());
        };
    }

    /** Direct requests prefer an exact or smaller fill unless the player chose this carrier. */
    public static long tankScore(ItemStack source, int added, int need, boolean direct) {
        if (direct && added > need && !preferred(source)) return (long) Integer.MAX_VALUE - added;
        return score(source, added, need);
    }

    public static long score(ItemStack source, int added, int need) {
        if (source == null || added <= 0 || need <= 0) return -1;
        boolean bulk = ItemKeyAdapter.isBulkFluidCarrier(source);
        boolean refill = bulk && !ItemKeyAdapter.isEmptyFluidContainer(source);
        boolean covers = added >= need;
        boolean selected = preferred(source);
        int rank = selected ? 8 : 0;
        if (refill && covers) rank += 6;
        else if (bulk && need > 1000 && added > 1000) rank += covers ? 5 : 4;
        else if (!bulk) rank += ItemKeyAdapter.isPartialFluidContainer(source) ? 3 : 2;
        else if (refill) rank++;
        // At equal coverage avoid unnecessary surplus. The metal preset favors the largest unit.
        long tie = "METAL".equals(RtsConfig.preferredFluidContainer) && selected
                ? ItemKeyAdapter.getContainerCapacity(source)
                : covers ? 2L * Integer.MAX_VALUE - added : added;
        return ((long) rank << 33) + tie;
    }
}
