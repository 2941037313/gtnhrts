package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Aggregated, non-negative material demand. In this pure block model items are derived from
 * PLACE/REPLACE (and optionally CONFIG); fluids/tools maps are extension categories for adapters.
 */
public record MaterialBill(Map<ItemKey,Integer> items, Map<FluidKey,Integer> fluids, Map<ItemKey,Integer> tools, int total) {
    public MaterialBill {
        items = sortedItems(items); fluids = sortedFluids(fluids); tools = sortedItems(tools);
        if (total < 0) throw new IllegalArgumentException("total must be >= 0");
    }
    private static Map<ItemKey,Integer> sortedItems(Map<ItemKey,Integer> input) {
        TreeMap<ItemKey,Integer> t = new TreeMap<>(java.util.Comparator.comparing(ItemKey::canonical));
        for (Map.Entry<ItemKey,Integer> e : input.entrySet()) { if (e.getValue()==null || e.getValue()<0) throw new IllegalArgumentException("negative material amount"); if(e.getValue()>0)t.put(e.getKey(),e.getValue()); }
        return Collections.unmodifiableMap(new LinkedHashMap<>(t));
    }
    private static Map<FluidKey,Integer> sortedFluids(Map<FluidKey,Integer> input) {
        TreeMap<FluidKey,Integer> t = new TreeMap<>(java.util.Comparator.comparing(FluidKey::canonical));
        for (Map.Entry<FluidKey,Integer> e : input.entrySet()) { if (e.getValue()==null || e.getValue()<0) throw new IllegalArgumentException("negative fluid amount"); if(e.getValue()>0)t.put(e.getKey(),e.getValue()); }
        return Collections.unmodifiableMap(new LinkedHashMap<>(t));
    }
    public static MaterialBill empty() { return new MaterialBill(Map.of(),Map.of(),Map.of(),0); }
    public static int sum(Map<?,Integer> map) { long s=0; for(Integer v:map.values()) s+=v; return s>Integer.MAX_VALUE?Integer.MAX_VALUE:(int)s; }
}
