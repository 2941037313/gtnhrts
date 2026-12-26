package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.planner.RecipeTreeSummary;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** A read-only projection. The planner is the sole source of shortages, tools and byproduct credits. */
final class OrderMaterials {
    record Line(ItemKey key, int needed, int available, int missing, int making) {}
    record Hint(int batches, int produced, int perBatch) {
        int remainder(int requested) { return Math.max(0, produced - requested); }
    }

    static List<Line> rows(ProductionPlan plan) {
        if (plan == null) return List.of();
        var summary = RecipeTreeSummary.from(plan);
        var keys = new LinkedHashSet<>(summary.missing.keySet());
        keys.addAll(summary.materials.keySet());
        keys.addAll(summary.intermediates.keySet());
        var result = new ArrayList<Line>();
        for (var key : keys) {
            int used = summary.materials.getOrDefault(key, 0);
            int missing = summary.missing.getOrDefault(key, 0);
            int available = plan.initialStockSnapshot.getOrDefault(key, 0);
            int making = summary.intermediates.getOrDefault(key, 0);
            result.add(new Line(key, Math.max(missing, used), available, missing, making));
        }
        return List.copyOf(result);
    }

    static Hint hint(ProductionPlan plan) {
        if (plan == null || plan.rootTree == null || plan.rootTree.hasUnverifiedBranch) return null;
        var step = plan.rootTree.recipe;
        if (step == null || step.kind == RecipeStep.Kind.PASSIVE_LINE || step.outputChance < 10000
                || step.primaryOutputCount < 1 || step.hasChancedInputs() || !step.primaryOutput.matches(plan.target)) return null;
        return hint(plan.targetCount, step.primaryOutputCount);
    }

    static Hint hint(int amount, int perBatch) {
        if (perBatch <= 0 || amount <= 0) return null;
        int batches = 1 + (amount - 1) / perBatch;
        long produced = (long) batches * perBatch;
        return produced > Integer.MAX_VALUE ? null : new Hint(batches, (int) produced, perBatch);
    }

    static int stepBatches(int current, int direction, boolean shift, boolean control, int perBatch, int limit) {
        if (perBatch < 1 || current < 1 || direction == 0 || limit < perBatch) return current;
        long batches = 1 + (current - 1) / perBatch;
        if (control) batches = direction > 0 ? batches * 2 : (batches + 1) / 2;
        else batches += (long) Integer.signum(direction) * (shift ? 16 : 1);
        return (int) Math.max(1, Math.min(limit / perBatch, batches)) * perBatch;
    }

    static String split(int amount, int stackSize, boolean fluid) {
        if (amount <= 0) return "";
        if (fluid) {
            if (amount < 1000) return amount + " L";
            return (amount / 1000) + zhEn(" 桶", amount < 2000 ? " bucket" : " buckets") + (amount % 1000 == 0 ? "" : " + " + (amount % 1000) + " L");
        }
        if (stackSize <= 1 || amount < stackSize) return amount + zhEn(" 件", amount == 1 ? " item" : " items");
        int rest = amount % stackSize;
        return amount / stackSize + zhEn(" 组 × ", amount / stackSize == 1 ? " stack × " : " stacks × ") + stackSize
                + (rest == 0 ? "" : " + " + rest + zhEn(" 件", rest == 1 ? " item" : " items"));
    }

    static String amount(ItemKey key, int n) {
        return n + (TerminalCatalog.fluid(key) ? " L" : "");
    }

    static String recipePolicy() {
        return ProductionQueue.get().requiresPatterns()
                ? zhEn("只用已存配方", "Saved recipes only") : zhEn("已存配方优先", "Prefer saved recipes");
    }

    enum Status { CHECKING, READY, SHORT, NO_DEVICE, UNAVAILABLE }

    static Status status(ProductionPlan plan, boolean unavailable) {
        if (plan == null) return unavailable ? Status.UNAVAILABLE : Status.CHECKING;
        if (plan.success) return Status.READY;
        if (!plan.routeStationShortfalls.isBlank() || plan.missing.stream().anyMatch(g -> g.stationMissing)) return Status.NO_DEVICE;
        if (plan.missing.stream().anyMatch(g -> g.missingPattern() || g.unavailablePin())) return Status.UNAVAILABLE;
        return plan.missing.stream().anyMatch(g -> g.item != null && g.missingCount > 0) ? Status.SHORT : Status.UNAVAILABLE;
    }

    static String source(ItemKey item, String pin, ProductionPlan plan) {
        var queue = ProductionQueue.get();
        if (pin != null && !pin.isBlank()) {
            boolean saved = queue.patternChoices().stream().anyMatch(p -> p.key().equals(item.canonicalKey())
                    && com.gtnhrts.production.recipe.PinnedRecipeSpec.sameSavedChoice(p.pin(), pin));
            return saved ? zhEn("用已存配方", "Saved recipe") : zhEn("手选", "Manual");
        }
        if (plan != null && plan.rootTree != null && plan.rootTree.recipe != null) {
            if (queue.usesPattern(plan.rootTree.recipe)) return zhEn("用已存配方", "Saved recipe");
        } else if (queue.patternFor(item) != null) return zhEn("用已存配方", "Saved recipe");
        return queue.requiresPatterns() ? zhEn("未指定", "Unspecified") : zhEn("自动选择", "Automatic");
    }

    static String issue(ProductionPlan plan) {
        if (plan == null || plan.success) return "";
        if (!plan.routeStationShortfalls.isBlank()) return plan.routeStationShortfalls;
        for (var gap : plan.missing) if (gap.stationMissing || gap.item == null) return gap.reason;
        for (var gap : plan.missing) if (gap.missingPattern()) return gap.item.displayName + " · " + gap.reason;
        for (var gap : plan.missing) if (gap.missingCount > 0)
            return zhEn("还缺 ", "Need ") + gap.item.displayName + " " + amount(gap.item, gap.missingCount);
        return plan.availabilitySummary();
    }

    private OrderMaterials() {}
}
