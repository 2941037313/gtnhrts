package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.plan.ToolOperation;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure deterministic Tinkers planner. It only reads already observed immutable views; it never
 * touches a world, NBT, registry, reservation ledger or interaction port.
 */
public final class TinkersPlanner {
    private TinkersPlanner() { }

    /** Immutable observation set supplied by the host for one planning pass. */
    public record Context(
            TinkersStatus status,
            List<TinkersToolState> tools,
            List<TinkersStation> stations,
            TinkersStock stock,
            List<TinkersRecipe> recipes,
            long revision) {
        public Context {
            Objects.requireNonNull(status, "status");
            tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
            stations = List.copyOf(Objects.requireNonNull(stations, "stations"));
            stock = Objects.requireNonNull(stock, "stock");
            recipes = List.copyOf(Objects.requireNonNull(recipes, "recipes"));
            if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
        }
    }

    public static TinkersPlan plan(TinkersJobRequest request, Context ctx) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(ctx, "ctx");
        long rev = ctx.revision();
        if (ctx.status() != TinkersStatus.AVAILABLE) {
            return simple(TinkersPlan.Status.UNAVAILABLE, request.operation(), "", rev,
                    "rts.automation.tinkers.reason.unavailable", "TOOL", request.toolId().isEmpty()
                            ? request.toolClass() : request.toolId());
        }
        TinkersToolState selected = findTool(ctx.tools(), request.toolId());
        if (request.operation() == ToolOperation.INSPECT) {
            if (selected == null) {
                return simple(TinkersPlan.Status.NEEDS_SELECTION, ToolOperation.INSPECT, "", rev,
                        "rts.automation.tinkers.reason.selectTool", "TOOL", request.toolId());
            }
            if (!selected.safe()) {
                return simple(TinkersPlan.Status.UNSAFE_TOOL, ToolOperation.INSPECT, selected.toolId(), rev,
                        "rts.automation.tinkers.reason.toolUnsafe", "TOOL", selected.toolId());
            }
            return new TinkersPlan(TinkersPlan.Status.READY, ToolOperation.INSPECT, selected.toolId(),
                    List.of(), Map.of(), Map.of(), List.of(), "rts.automation.tinkers.reason.inspectOnly", rev);
        }
        if (request.operation() == ToolOperation.BUILD_NEW) {
            if (!request.newBuildConfirmed()) {
                return simple(TinkersPlan.Status.NEEDS_CONFIRMATION, ToolOperation.BUILD_NEW, "", rev,
                        "rts.automation.tinkers.reason.newBuildNeedsConfirmation", "RECIPE", request.toolClass());
            }
            TinkersRecipe recipe = findRecipe(ctx.recipes(), request);
            if (recipe == null) {
                return simple(TinkersPlan.Status.BLOCKED, ToolOperation.BUILD_NEW, "", rev,
                        "rts.automation.tinkers.reason.noRecipe", "RECIPE", request.toolClass());
            }
            return readyOrGap(request, recipe, ctx, "", rev);
        }
        // REPLACE_PART (also the frozen mapping for an upgrade request carrying upgradeId).
        if (selected == null) {
            return simple(TinkersPlan.Status.NEEDS_SELECTION, request.operation(), "", rev,
                    "rts.automation.tinkers.reason.toolMissing", "TOOL", request.toolId());
        }
        if (!selected.safe()) {
            return simple(TinkersPlan.Status.UNSAFE_TOOL, request.operation(), selected.toolId(), rev,
                    "rts.automation.tinkers.reason.toolUnsafe", "TOOL", selected.toolId());
        }
        boolean upgrade = !request.upgradeId().isEmpty();
        if (upgrade) {
            if (selected.freeUpgradeSlots() <= 0 && !selected.hasModifier(request.upgradeId())) {
                return simple(TinkersPlan.Status.BLOCKED, request.operation(), selected.toolId(), rev,
                        "rts.automation.tinkers.reason.upgradeSlotFull", "RECIPE", request.upgradeId());
            }
        } else {
            TinkersToolState.Part current = selected.part(request.targetSlot());
            if (current != null && current.materialId().equals(request.targetMaterial())) {
                return new TinkersPlan(TinkersPlan.Status.UNCHANGED, request.operation(), selected.toolId(),
                        List.of(), Map.of(), Map.of(), List.of(), "rts.automation.tinkers.reason.noChange", rev);
            }
        }
        TinkersRecipe recipe = findRecipe(ctx.recipes(), request);
        if (recipe == null) {
            String key = upgrade ? request.upgradeId() : request.targetSlot() + ":" + request.targetMaterial();
            return simple(TinkersPlan.Status.BLOCKED, request.operation(), selected.toolId(), rev,
                    "rts.automation.tinkers.reason.noRecipe", "RECIPE", key);
        }
        return readyOrGap(request, recipe, ctx, selected.toolId(), rev);
    }

    private static TinkersPlan readyOrGap(TinkersJobRequest request, TinkersRecipe recipe, Context ctx,
            String targetToolId, long rev) {
        List<TinkersPlan.Gap> gaps = new ArrayList<>();
        Set<TinkersStationType> requiredStations = new LinkedHashSet<>();
        for (TinkersStep step : recipe.steps()) requiredStations.add(step.stationType());
        for (TinkersStationType type : requiredStations) {
            boolean present = false;
            for (TinkersStation station : ctx.stations()) {
                if (station.type() == type && station.usable()) { present = true; break; }
            }
            if (!present) gaps.add(new TinkersPlan.Gap("STATION", type.name(), 1, "rts.automation.tinkers.reason.stationMissing"));
        }
        Map<ItemKey, Integer> neededItems = new LinkedHashMap<>();
        Map<FluidKey, Integer> neededFluids = new LinkedHashMap<>();
        for (TinkersStep step : recipe.steps()) {
            mergeItems(neededItems, step.consumeItems());
            mergeItems(neededItems, step.reusableItems());
            mergeFluids(neededFluids, step.consumeFluids());
            mergeFluids(neededFluids, step.reusableFluids());
        }
        boolean missingMaterial = false;
        for (Map.Entry<ItemKey, Integer> entry : neededItems.entrySet()) {
            int missing = entry.getValue() - ctx.stock().items(entry.getKey());
            if (missing > 0) {
                missingMaterial = true;
                gaps.add(new TinkersPlan.Gap("ITEM", entry.getKey().canonical(), missing,
                        "rts.automation.tinkers.reason.missingMaterial"));
            }
        }
        for (Map.Entry<FluidKey, Integer> entry : neededFluids.entrySet()) {
            int missing = entry.getValue() - ctx.stock().fluids(entry.getKey());
            if (missing > 0) {
                missingMaterial = true;
                gaps.add(new TinkersPlan.Gap("FLUID", entry.getKey().canonical(), missing,
                        "rts.automation.tinkers.reason.missingMaterial"));
            }
        }
        if (!gaps.isEmpty()) {
            boolean onlyStations = true;
            for (TinkersPlan.Gap gap : gaps) if (!"STATION".equals(gap.kind())) onlyStations = false;
            TinkersPlan.Status status = missingMaterial ? TinkersPlan.Status.MISSING_MATERIALS
                    : TinkersPlan.Status.MISSING_STATION;
            String reason = missingMaterial ? "rts.automation.tinkers.reason.missingMaterial"
                    : "rts.automation.tinkers.reason.stationMissing";
            if (!onlyStations && missingMaterial) reason = "rts.automation.tinkers.reason.missingMaterial";
            return new TinkersPlan(status, request.operation(), targetToolId, List.of(), neededItems,
                    neededFluids, gaps, reason, rev);
        }
        String reason = request.operation() == ToolOperation.BUILD_NEW ? "rts.automation.tinkers.reason.newBuildReady"
                : (request.upgradeId().isEmpty() ? "rts.automation.tinkers.reason.replaceReady"
                : "rts.automation.tinkers.reason.upgradeReady");
        return new TinkersPlan(TinkersPlan.Status.READY, request.operation(), targetToolId, recipe.steps(),
                neededItems, neededFluids, List.of(), reason, rev);
    }

    private static TinkersPlan simple(TinkersPlan.Status status, ToolOperation operation, String toolId,
            long rev, String reason, String gapKind, String gapKey) {
        String key = gapKey == null || gapKey.isBlank() ? "tinkers" : gapKey;
        return new TinkersPlan(status, operation, toolId, List.of(), Map.of(), Map.of(),
                List.of(new TinkersPlan.Gap(gapKind, key, 1, reason)), reason, rev);
    }

    private static TinkersToolState findTool(List<TinkersToolState> tools, String toolId) {
        if (toolId == null || toolId.isEmpty()) return null;
        for (TinkersToolState tool : tools) if (tool.toolId().equals(toolId)) return tool;
        return null;
    }

    private static TinkersRecipe findRecipe(List<TinkersRecipe> recipes, TinkersJobRequest request) {
        for (TinkersRecipe recipe : recipes) {
            if (recipe.operation() != request.operation()) continue;
            if (!recipe.toolClass().equals(request.toolClass())) continue;
            if (request.operation() == ToolOperation.BUILD_NEW) return recipe;
            if (!request.upgradeId().isEmpty()) {
                if (recipe.targetUpgrade().equals(request.upgradeId())) return recipe;
            } else if (recipe.targetSlot().equals(request.targetSlot())
                    && recipe.targetMaterial().equals(request.targetMaterial())) {
                return recipe;
            }
        }
        return null;
    }

    private static void mergeItems(Map<ItemKey, Integer> into, Map<ItemKey, Integer> add) {
        for (Map.Entry<ItemKey, Integer> entry : add.entrySet()) {
            into.merge(entry.getKey(), entry.getValue(), Math::addExact);
        }
    }

    private static void mergeFluids(Map<FluidKey, Integer> into, Map<FluidKey, Integer> add) {
        for (Map.Entry<FluidKey, Integer> entry : add.entrySet()) {
            into.merge(entry.getKey(), entry.getValue(), Math::addExact);
        }
    }
}
