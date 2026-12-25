package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;

/** Immutable pure input assembled by P057/P058; never reads stock or world itself. */
public record ProbabilityInput(int stageIndex, Recipe recipe, int batches,
        Map<ResourceKey, Integer> confirmedStock, Map<ResourceKey, Integer> committedByOtherStages,
        Map<ResourceKey, Integer> unconfirmedSupply, Map<ItemKey, Integer> toolUses,
        List<ToolStock> toolStocks, Set<ItemKey> toolReplacementRoutes, FuelStock fuelStock,
        boolean allowChancedTarget) {
    public ProbabilityInput {
        if (stageIndex < 0) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": stageIndex must be >= 0");
        if (recipe == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": recipe required");
        if (batches < 1) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": batches must be >= 1");
        confirmedStock = resourceMap(confirmedStock, "confirmedStock");
        committedByOtherStages = resourceMap(committedByOtherStages, "committedByOtherStages");
        unconfirmedSupply = resourceMap(unconfirmedSupply, "unconfirmedSupply");
        toolUses = toolUses(toolUses);
        if (toolStocks == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": toolStocks required");
        List<ToolStock> sortedStocks = new ArrayList<>();
        for (ToolStock stock : toolStocks)
            if (stock == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": null tool stock");
            else sortedStocks.add(stock);
        sortedStocks.sort(Comparator.comparing((ToolStock s) -> s.tool().canonical())
                .thenComparingInt(ToolStock::remainingUsesPerItem).thenComparingInt(ToolStock::itemCount));
        toolStocks = List.copyOf(sortedStocks);
        LinkedHashSet<ItemKey> routes = new LinkedHashSet<>();
        if (toolReplacementRoutes == null)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": toolReplacementRoutes required");
        List<ItemKey> sortedRoutes = new ArrayList<>(toolReplacementRoutes);
        if (sortedRoutes.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": null replacement route");
        sortedRoutes.sort(Comparator.comparing(ItemKey::canonical));
        for (ItemKey route : sortedRoutes) routes.add(route);
        toolReplacementRoutes = Collections.unmodifiableSet(routes);
        fuelStock = fuelStock == null ? FuelStock.empty() : fuelStock;
    }
    static Map<ResourceKey, Integer> resourceMap(Map<ResourceKey, Integer> source, String name) {
        if (source == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": " + name + " required");
        TreeMap<ResourceKey, Integer> sorted = new TreeMap<>(Comparator.comparing(ResourceKey::canonical));
        for (Map.Entry<ResourceKey, Integer> e : source.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() < 0)
                throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": invalid " + name + " entry");
            sorted.put(e.getKey(), e.getValue());
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
    private static Map<ItemKey, Integer> toolUses(Map<ItemKey, Integer> source) {
        if (source == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": toolUses required");
        TreeMap<ItemKey, Integer> sorted = new TreeMap<>(Comparator.comparing(ItemKey::canonical));
        for (Map.Entry<ItemKey, Integer> e : source.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() < 0)
                throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": invalid toolUses entry");
            sorted.put(e.getKey(), e.getValue());
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
