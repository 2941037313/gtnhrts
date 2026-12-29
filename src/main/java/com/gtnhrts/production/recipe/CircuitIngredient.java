package com.gtnhrts.production.recipe;

import java.util.Map;

/** CoreMod NHItemList registers separate meta-0 items. GT MaterialsInit supplies the ore suffixes. */
public final class CircuitIngredient {
    private CircuitIngredient() {}

    private static final Map<String, String> TIERS = Map.ofEntries(
            Map.entry("ULV", "Primitive"), Map.entry("LV", "Basic"), Map.entry("MV", "Good"),
            Map.entry("HV", "Advanced"), Map.entry("EV", "Data"), Map.entry("IV", "Elite"),
            Map.entry("LuV", "Master"), Map.entry("ZPM", "Ultimate"), Map.entry("UV", "Superconductor"),
            Map.entry("UHV", "Infinite"), Map.entry("UEV", "Bio"), Map.entry("UIV", "Optical"),
            Map.entry("UMV", "Exotic"), Map.entry("UXV", "Cosmic"), Map.entry("MAX", "Transcendent"));
    private static final String PREFIX = "dreamcraft:Circuit";

    static String ore(ItemKey key) {
        if (key == null || key.meta != 0 || !key.registryId.startsWith(PREFIX)) return null;
        String suffix = TIERS.get(key.registryId.substring(PREFIX.length()));
        return suffix == null ? null : "circuit" + suffix;
    }

    public static boolean generic(ItemKey key) { return ore(key) != null; }
}
