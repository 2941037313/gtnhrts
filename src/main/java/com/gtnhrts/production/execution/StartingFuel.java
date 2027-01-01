package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.MachineProcessAction.FurnaceFuelLogic;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Map;
import java.util.function.ToIntFunction;

/** 首次开窗后只补一炉首件的实际缺口，不顺带取后续原料。 */
record StartingFuel(BlockPos3 chest, ItemKey key, int count) {
    static boolean fuelCandidate(ItemKey key) {
        return FurnaceFuelLogic.coalFuel(key) || switch (key.registryId) {
            case "minecraft:log", "minecraft:log2", "minecraft:planks" -> true;
            default -> false;
        };
    }

    static int topUp(int wanted, int free, int stackLimit, int mergeSpace, int duration, int burn) {
        int room = free > 0 ? stackLimit : mergeSpace;
        return burn <= 0 ? 0 : Math.min(Math.min(wanted, room), 1 + (Math.max(1, duration) - 1) / burn);
    }

    static StartingFuel choose(Map<BlockPos3, Map<ItemKey, Integer>> storage, Map<ItemKey, Integer> reserve, BlockPos3 feet,
                               int ticks, ToIntFunction<ItemKey> burn) {
        if (ticks <= 0) return null;
        StartingFuel best = null;
        double nearest = Double.MAX_VALUE;
        for (var chest : storage.entrySet()) {
            double distance = WorldStation.effectiveStorageDistSq(chest.getKey(), feet);
            if (chest.getValue().keySet().stream().noneMatch(StartingFuel::fuelCandidate)) continue;
            var local = new java.util.LinkedHashMap<>(FluidContainerReservationPolicy
                    .computeLocalChestSolidReservations(storage, chest.getKey(), reserve));
            for (var item : chest.getValue().entrySet()) {
                if (!fuelCandidate(item.getKey())) continue;
                boolean dedicated = FurnaceFuelLogic.coalFuel(item.getKey());
                if (best != null) {
                    boolean bestIsCoal = FurnaceFuelLogic.coalFuel(best.key);
                    if (!dedicated && bestIsCoal) continue;
                    if (dedicated == bestIsCoal && distance >= nearest) continue;
                }
                int held = FluidContainerReservationPolicy.consumeMatchingReservation(local, item.getKey(), item.getValue());
                if (held >= item.getValue()) continue;
                int rate = burn.applyAsInt(item.getKey());
                int n = FurnaceFuelLogic.computeFuelItemsToLoad(ticks, rate, item.getValue() - held, 64);
                if (n > 0 && (long) n * rate >= ticks) {
                    nearest = distance;
                    best = new StartingFuel(chest.getKey(), item.getKey(), n);
                    if (dedicated) break;
                }
            }
        }
        return best;
    }
}
