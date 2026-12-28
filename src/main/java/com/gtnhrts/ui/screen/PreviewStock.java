package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PlanStock;
import com.gtnhrts.production.recipe.ProductionPlan;

import java.util.List;
import java.util.Map;

/** Compare the two actual inventory samples. A diagnostic plan can contain only a subset of the first one. */
final class PreviewStock {
    private Map<ItemKey, Integer> sampled = Map.of();
    private PlanStock demand;

    void capture(Map<ItemKey, Integer> items) {
        sampled = Map.copyOf(items);
        demand = null;
    }

    void clear() {
        capture(Map.of());
    }

    boolean changed(ProductionPlan plan, Map<ItemKey, Integer> live) {
        if (ItemKey.sameObservedStock(sampled, live)) return false;
        if (plan == null || plan.stages.isEmpty() && plan.baseResourcesUsed.isEmpty()) return true;
        if (demand == null) demand = new PlanStock(List.of(plan), ItemKeyAdapter.getUniversalFluidCellKey());
        if (demand.hasNewSource(sampled, live) || !demand.same(sampled, live)) return true;
        sampled = Map.copyOf(live);
        return false;
    }
}
