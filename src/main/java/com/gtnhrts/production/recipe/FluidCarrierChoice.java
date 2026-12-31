package com.gtnhrts.production.recipe;

import com.gtnhrts.RtsConfig;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;

/** Compare only candidates already validated for the actual source, liquid and destination. */
public final class FluidCarrierChoice {
    private FluidCarrierChoice() {}

    public static boolean flask(String id) {
        return id != null && id.regionMatches(true, 0, "gregtech:gt.Volumetric_Flask", 0,
                "gregtech:gt.Volumetric_Flask".length());
    }

    /** Empty and filled versions of a fixed bucket/cell must share one switch. */
    public static String model(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return "";
        if (!(stack.getItem() instanceof IFluidContainerItem)) {
            try {
                if (FluidContainerRegistry.isFilledContainer(stack)) {
                    ItemStack empty = FluidContainerRegistry.drainFluidContainer(stack.copy());
                    if (empty != null && empty.getItem() != null) stack = empty;
                }
            } catch (RuntimeException | LinkageError ignored) {}
        }
        String id = ItemKeyAdapter.getCachedRegistryId(stack.getItem());
        if (id == null || id.isEmpty()) return "";
        String key = id + "@" + stack.getItemDamage();
        return flask(id) ? key + "~" + ItemKeyAdapter.getContainerCapacity(stack) : key;
    }

    public static boolean enabled(ItemStack stack) {
        var order = RtsConfig.fluidCarrierOrder;
        return !order.hasDisabled() || order.enabled(model(stack));
    }

    public static boolean enabledKey(ItemKey key) {
        if (key == null) return false;
        String id = key.registryId;
        int suffix = id.indexOf('#');
        return RtsConfig.fluidCarrierOrder.enabled((suffix < 0 ? id : id.substring(0, suffix)) + "@" + key.meta);
    }

    private static boolean legacy(ItemStack stack, String id) {
        String preference = RtsConfig.preferredFluidContainer;
        return switch (preference) {
            case "UFC" -> "IC2:itemFluidCell".equalsIgnoreCase(id);
            case "METAL" -> ItemKeyAdapter.isGtLargeFluidCell(stack);
            case "TANK" -> ItemKeyAdapter.isBulkFluidCarrier(stack) && !ItemKeyAdapter.isGtLargeFluidCell(stack);
            case "AUTO" -> false;
            default -> preference.equalsIgnoreCase(id + "@" + stack.getItemDamage());
        };
    }

    /** Earlier equipment first. This same ordering is used by the settings page and by automation. */
    public static int priority(ItemStack stack) {
        if (stack == null) return -1;
        String key = model(stack);
        var order = RtsConfig.fluidCarrierOrder;
        int index = order.priority(key, 0);
        if (index != 0) return index;
        int separator = key.lastIndexOf('@');
        String id = separator < 0 ? "" : key.substring(0, separator);
        int rank;
        if ("IC2:itemFluidCell".equalsIgnoreCase(id)) rank = 490_000;
        else if ("IC2:itemCellEmpty".equalsIgnoreCase(id)) rank = 495_000;
        else if ("IguanaTweaksTConstruct:clayBucketFired".equalsIgnoreCase(id)) rank = 470_000;
        else if ("minecraft:bucket".equalsIgnoreCase(id)) rank = 460_000;
        else if (ItemKeyAdapter.isGtLargeFluidCell(stack)) rank = 440_000 - stack.getItemDamage();
        else if (flask(id)) rank = 390_000 - Math.min(90_000, ItemKeyAdapter.getContainerCapacity(stack) / 1000);
        else if ("gregtech:gt.blockmachines".equalsIgnoreCase(id)) rank = 290_000 - stack.getItemDamage();
        else rank = 200_000;
        if (!order.customized() && legacy(stack, id)) rank += 500_000;
        return rank;
    }

    public static boolean preferred(ItemStack stack) {
        if (stack == null) return false;
        if (RtsConfig.fluidCarrierOrder.customized()) return enabled(stack);
        return legacy(stack, ItemKeyAdapter.getCachedRegistryId(stack.getItem()));
    }

    public static long ranked(ItemStack source, long withinModel) {
        int rank = priority(source);
        return rank < 0 ? -1 : ((long) rank << 36) + withinModel;
    }

    /** A list edit alone never authorizes an oversized direct fill. Preserve the old explicit preference. */
    public static long tankScore(ItemStack source, int added, int need, boolean direct) {
        if (!enabled(source)) return -1;
        if (direct && added > need && (RtsConfig.fluidCarrierOrder.customized() || !preferred(source)))
            return (long) Integer.MAX_VALUE - added;
        return score(source, added, need);
    }

    public static long score(ItemStack source, int added, int need) {
        if (source == null || added <= 0 || need <= 0) return -1;
        boolean bulk = ItemKeyAdapter.isBulkFluidCarrier(source);
        boolean refill = bulk && !ItemKeyAdapter.isEmptyFluidContainer(source);
        boolean covers = added >= need;
        int rank = 0;
        if (refill && covers) rank += 6;
        else if (bulk && need > 1000 && added > 1000) rank += covers ? 5 : 4;
        else if (!bulk) rank += ItemKeyAdapter.isPartialFluidContainer(source) ? 3 : 2;
        else if (refill) rank++;
        long tie = covers ? 2L * Integer.MAX_VALUE - added : added;
        return ranked(source, ((long) rank << 33) + tie);
    }
}
