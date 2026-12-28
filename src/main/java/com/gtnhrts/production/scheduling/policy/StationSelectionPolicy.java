package com.gtnhrts.production.scheduling.policy;

import com.gtnhrts.production.recipe.SolidifierCycle;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 工作站就近选择与并行机器资格判定策略（纯 Java 零副作用）。 */
public final class StationSelectionPolicy {
    public static final double TIC_CRAFTING_STATION_PREF_MARGIN = 8.0D;

    private StationSelectionPolicy() {}

    public static WorldStation selectNearestNonMachineStation(List<WorldStation> candidates,
                                                              ProductionPlan.PlannedStage stage,
                                                              BlockPos3 feet,
                                                              BlockPos3 openCraftingPos,
                                                              Set<BlockPos3> occupiedPositions) {
        if (stage == null) return null;
        if (stage.recipe.isCraftingRecipe()) {
            if (openCraftingPos != null
                    && (occupiedPositions == null || !occupiedPositions.contains(openCraftingPos))) {
                if (candidates != null) {
                    for (WorldStation cand : candidates) {
                        if (cand != null && cand.type == StationType.CRAFTING_STATION
                                && openCraftingPos.equals(cand.pos)
                                && cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                                        stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                            return cand;
                        }
                    }
                }
                if (stage.station != null && openCraftingPos.equals(stage.station.pos)) {
                    return stage.station;
                }
            }
            if (stage.station == null) {
                return null;
            }
            WorldStation portable = null;
            WorldStation bestAny = null;
            double bestAnyDist = Double.MAX_VALUE;
            WorldStation bestTic = null;
            double bestTicDist = Double.MAX_VALUE;
            if (candidates != null) {
                for (WorldStation cand : candidates) {
                    if (cand == null || cand.type != StationType.CRAFTING_STATION) continue;
                    if (occupiedPositions != null && occupiedPositions.contains(cand.pos)) continue;
                    if (!cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                            stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                        continue;
                    }
                    if (cand.isWirelessCraftingStation()) return cand;
                    if (cand.isPortableGrid()) {
                        if (portable == null || cand.craftingPriority() < portable.craftingPriority()) portable = cand;
                        continue;
                    }
                    double d = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0D;
                    if (d < bestAnyDist - 1.0E-6D
                            || (Math.abs(d - bestAnyDist) <= 1.0E-6D
                                    && cand.isTinkersCraftingStation()
                                    && (bestAny == null || !bestAny.isTinkersCraftingStation()))) {
                        bestAny = cand;
                        bestAnyDist = d;
                    }
                    if (cand.isTinkersCraftingStation() && d < bestTicDist - 1.0E-6D) {
                        bestTic = cand;
                        bestTicDist = d;
                    }
                }
            }
            if (portable != null) return portable;
            if (bestTic != null && bestAny != null
                    && bestTicDist <= bestAnyDist + TIC_CRAFTING_STATION_PREF_MARGIN + 1.0E-6D) {
                return bestTic;
            }
            if (bestAny != null) {
                return bestAny;
            }
            return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
        }

        if (stage.station == null) return null;
        RecipeStep.Kind kind = stage.recipe.kind;
        if (kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                || kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY
                || (kind == RecipeStep.Kind.TIC_CASTING_TABLE && !stage.recipe.supplied().isEmpty())
                || kind == RecipeStep.Kind.CHISEL
                || stage.recipe.isProductionLineRecipe()) {
            return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
        }

        boolean isCasting = (kind == RecipeStep.Kind.TIC_CASTING_TABLE
                || kind == RecipeStep.Kind.TIC_CASTING_BASIN);
        BlockPos3 reqSmeltery = isCasting ? stage.station.getLinkedSmelteryPos() : null;

        WorldStation best = null;
        double bestDist = Double.MAX_VALUE;
        if (candidates != null) {
            for (WorldStation cand : candidates) {
                if (cand == null) continue;
                if (occupiedPositions != null && occupiedPositions.contains(cand.pos)) continue;
                if (!cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                        stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                    continue;
                }
                if (isCasting && !Objects.equals(cand.getLinkedSmelteryPos(), reqSmeltery)) {
                    continue;
                }
                double d = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0D;
                if (d < bestDist - 1.0E-6D) {
                    bestDist = d;
                    best = cand;
                }
            }
        }
        if (best != null) return best;
        return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
    }

    public static boolean canPeerStationExecuteStage(WorldStation candidate, ProductionPlan.PlannedStage stage) {
        if (candidate == null || stage == null || stage.recipe == null) {
            return false;
        }
        RecipeStep recipe = stage.recipe;
        if (!candidate.supportsMachine(recipe.machineId, recipe.minTier, recipe.requiredHeat, recipe.requiresCleanroom)) {
            return false;
        }
        if (!candidate.supportsCircuit(recipe.requiredCircuit)) {
            return false;
        }
        if (stage.station != null && !stage.station.setup.equals(candidate.setup)) return false;
        if (!SolidifierCycle.canSubstitute(stage, candidate)) return false;
        return StageMetrics.machineSlots(stage).fits(candidate, recipe);
    }
}
