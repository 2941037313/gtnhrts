package com.gtnhrts.rts.automation.recipe.other;

import java.util.*;

public final class OtherRecipeLimitations {
    private static final List<OtherLimitation> ALL = build();
    private OtherRecipeLimitations() { }

    private static List<OtherLimitation> build() {
        List<OtherLimitation> list = new ArrayList<>();
        add(list, "tinkers.smeltery", "tinkers.tool_station");
        add(list, "tinkers.smeltery", "tinkers.part_assembly");
        add(list, "tinkers.smeltery", "tinkers.infitool_assembly");
        add(list, "railcraft.coke_oven", "railcraft.full_bucket_fill");
        add(list, "railcraft.coke_oven", "railcraft.canning");
        add(list, "nasa.workbench", "nasa.tier2_plus");
        add(list, "chisel", "chisel.hand");
        add(list, "chisel", "chisel.tool_durability");
        add(list, "cauldron", "cauldron.water_mix");
        add(list, "water.fill", "water.infinite_source");
        add(list, "water.fill", "water.non_water_container");
        for (String gt : List.of("gt.cokeoven", "gt.industrialcokeoven", "chisel", "cauldron")) {
            if ("chisel".equals(gt) || "cauldron".equals(gt)) continue;
            add(list, gt, "gt.unregistered_special_map");
        }
        return List.copyOf(list);
    }
    private static void add(List<OtherLimitation> list, String sourceId, String key) {
        list.add(new OtherLimitation(sourceId, key, "global", Map.of()));
    }
    public static List<OtherLimitation> all() { return ALL; }
    public static List<OtherLimitation> of(String sourceId) {
        if (sourceId == null) throw new IllegalArgumentException("sourceId must not be null");
        List<OtherLimitation> result = new ArrayList<>();
        for (OtherLimitation limitation : ALL) {
            if (limitation.sourceId().equals(sourceId)) result.add(limitation);
        }
        return List.copyOf(result);
    }
}
