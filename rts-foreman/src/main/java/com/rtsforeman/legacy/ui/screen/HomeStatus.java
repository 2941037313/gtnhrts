package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

final class HomeStatus {
    enum Machine {
        BLOCKED, CHECK_OUTPUT, LOADING, PROCESSING, RESERVED, IDLE, UNKNOWN, EXCLUDED;

        boolean busy() { return this != IDLE && this != UNKNOWN && this != EXCLUDED; }
    }

    static Machine machine(Boolean active, boolean assigned, boolean needsInput, boolean blocked,
                           boolean observedWork, boolean allowed) {
        if (assigned && blocked) return Machine.BLOCKED;
        if (Boolean.TRUE.equals(active)) return Machine.PROCESSING;
        if (assigned && needsInput) return Machine.LOADING;
        if (assigned && Boolean.FALSE.equals(active) && observedWork) return Machine.CHECK_OUTPUT;
        if (assigned) return Machine.RESERVED;
        if (!allowed) return Machine.EXCLUDED;
        return active == null ? Machine.UNKNOWN : Machine.IDLE;
    }

    static String count(ItemKey key, int quantity) {
        return key != null && (key.isFluid() || key.isSmelteryFluid()) ? quantity + " mB" : "×" + quantity;
    }

    static int orderSize(ItemKey key) {
        return key.isFluid() || key.isSmelteryFluid() ? 1000 : 1;
    }

    static String detail(ProductionPlan plan) {
        if (plan.success) return zhEn(plan.stages.size() + " 道工序", plan.stages.size() + " steps");
        if (!plan.routeStationShortfalls.isBlank()) return plan.routeStationShortfalls;
        for (var gap : plan.missing) {
            if (gap.stationMissing || gap.item == null || gap.missingCount < 1) continue;
            return zhEn("缺 ", "Missing ") + gap.item.displayName + " " + count(gap.item, gap.missingCount)
                    + (plan.missing.size() > 1 ? "  +" + (plan.missing.size() - 1) : "");
        }
        return plan.availabilitySummary();
    }

    private HomeStatus() {}
}
