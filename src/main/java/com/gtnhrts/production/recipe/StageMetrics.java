package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class StageMetrics {
    private StageMetrics() {}

    /** 将消耗单一流体超过 16,000L 的多批次阶段拆分为子块，使约 24 个通用流体单元即可胜任任意规模的生产。 */
    static final int MAX_FLUID_CHUNK_MB = 16000;
    /** 将重复的固体加工阶段合并为单次批量运行，单阶段最多合并 4 整组（256 个物品）。 */
    static final int MAX_SOLID_CONSOLIDATED_ITEMS = 256;

    /** 固体共用、单一流体按整桶消耗时，各炉可以从同一条总线领取完整批次。 */
    public static boolean canShareBlastFeed(RecipeStep recipe) {
        if (!"gt.recipe.blastfurnace".equals(recipe.machineId) || recipe.hasChancedInputs()
                || recipe.outputChance < 10000 || recipe.producesFluid() || !recipe.controllerItems().isEmpty()
                || recipe.inventoryOnlyContainer() != null) return false;
        boolean solid = false, fluid = false;
        for (var input : recipe.inputs) {
            if (input.isProgrammedCircuit) continue;
            if (input.nonConsumed || input.alternatives.isEmpty() || input.count <= 0) return false;
            if (input.alternatives.get(0).isFluid()) {
                if (fluid || input.count % 1000 != 0) return false;
                fluid = true;
            } else {
                solid = true;
            }
        }
        return solid && fluid;
    }

    /** 控制器均分批次，同一物理仓的所有控制器合用一次仓容。按最先装满的仓限制整组波次。 */
    static int inputFluidLimit(RecipeStep recipe, WorldStation station, List<WorldStation> stations, int perBatch) {
        if (station == null) return MAX_FLUID_CHUNK_MB;
        int single = station.inputFluidVolume(MAX_FLUID_CHUNK_MB);
        if (perBatch <= 0 || !station.isBlastFurnace() || station.inputBuses.size() != 1
                || station.inputHatches.size() != 1 || !canShareBlastFeed(recipe)) return single;
        var slots = machineSlots(recipe);
        Map<BlockPos3, Integer> controllers = new LinkedHashMap<>();
        Map<BlockPos3, Integer> capacities = new LinkedHashMap<>();
        int members = 0;
        for (var peer : stations) {
            if (!peer.isBlastFurnace() || !peer.inputBuses.equals(station.inputBuses)
                    || !peer.machineId.equals(station.machineId)
                    || !peer.supportsMachine(recipe.machineId, recipe.minTier, recipe.requiredHeat, recipe.requiresCleanroom)
                    || !peer.supportsCircuit(recipe.requiredCircuit) || !slots.fits(peer, recipe)) continue;
            int capacity = peer.inputFluidVolume(0);
            if (peer.inputHatches.size() != 1 || capacity <= 0) return single;
            var hatch = peer.inputHatches.get(0);
            controllers.merge(hatch, 1, Integer::sum);
            capacities.merge(hatch, capacity, Math::min);
            members++;
        }
        if (controllers.size() < 2) return single;
        int rounds = Integer.MAX_VALUE;
        for (var entry : controllers.entrySet()) {
            rounds = Math.min(rounds, capacities.get(entry.getKey()) / perBatch / entry.getValue());
        }
        return Math.max(single, (int) Math.min(Integer.MAX_VALUE, (long) rounds * members * perBatch));
    }

    /** 有实物配方格时每格可铺一组。抽象配方、工具和容器仍沿用原来的携带上限。 */
    static int handCraftWaveBatches(RecipeStep recipe) {
        if (!recipe.isCraftingRecipe()) return Integer.MAX_VALUE;
        if (!recipe.craftingGrid.isEmpty() && recipe.extraOutputs.isEmpty()) {
            int perSlot = 64;
            boolean plain = false;
            for (var input : recipe.craftingGrid) {
                if (input == null) continue;
                if (input.nonConsumed || input.isProgrammedCircuit || input.count != 1 || input.alternatives.isEmpty()) {
                    plain = false;
                    break;
                }
                int stack = ProductionPlanner.estimateMaxStackSize(input.alternatives.get(0));
                if (stack <= 1) {
                    plain = false;
                    break;
                }
                plain = true;
                perSlot = Math.min(perSlot, stack);
            }
            if (plain) return perSlot;
        }
        Map<ItemKey, Integer> perBatch = new LinkedHashMap<>();
        for (IngredientSpec input : recipe.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit || input.alternatives.isEmpty()) continue;
            ItemKey key = input.alternatives.get(0);
            if (!key.isFluid() && !key.isSmelteryFluid() && ProductionPlanner.estimateMaxStackSize(key) > 1)
                perBatch.merge(key, Math.max(1, input.count), Integer::sum);
        }
        int limit = Integer.MAX_VALUE;
        for (Map.Entry<ItemKey, Integer> entry : perBatch.entrySet()) {
            limit = Math.min(limit, Math.max(1, ProductionPlanner.estimateMaxStackSize(entry.getKey()) / entry.getValue()));
        }
        return limit;
    }

    /** 统计映射表中数值大于 0 的非流体实体物品键种类数。 */
    static int countDistinctSolidKeys(Map<ItemKey, Integer> map) {
        if (map == null || map.isEmpty()) return 0;
        int cnt = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            ItemKey k = e.getKey();
            if (k != null && e.getValue() != null && e.getValue() > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                cnt++;
            }
        }
        return cnt;
    }

    public static int machineSolidInputs(RecipeStep step, Map<ItemKey, Integer> consumed) {
        int solids = countDistinctSolidKeys(consumed);
        IngredientSpec container = step.inventoryOnlyContainer();
        if (container != null && solids > 0) {
            for (ItemKey key : consumed.keySet()) {
                if (!key.isFluid() && !key.isSmelteryFluid() && container.accepts(key)
                        && consumed.getOrDefault(key, 0) > 0) return solids - 1;
            }
        }
        return solids;
    }

    /** 初选、并行拆分和执行改派共用物理槽位约束。满单元直灌只有液体输出，副产物另计。 */
    public record MachineSlots(int fluidIn, int fluidOut, int itemIn, int itemOut, boolean fluidPrimary) {
        public boolean fits(WorldStation station, RecipeStep step) {
            if (!fitsPhysical(station, step)) return false;
            var filters = station.setup.filters();
            if (step.physical() == step && station.setup.supplies().isEmpty() && !filters.restrictsInputs()) return true;
            var variant = step.physical().atStation(station);
            if (variant == null || !variant.supplied().equals(step.supplied())) return false;
            if (filters.restrictsInputs()) for (var in : step.inputs) {
                if (!in.nonConsumed && !in.isProgrammedCircuit && in != step.inventoryOnlyContainer()
                        && in.alternatives.stream().noneMatch(filters::acceptsInput)) return false;
            }
            return true;
        }

        /** 菜单与规划共享单台设备的匹配条件。只检查能力与设备配置，库存和跨工序约束由整单规划判断。 */
        RecipeStep matchStation(WorldStation station, RecipeStep step) {
            if (!station.supportsMachine(step.machineId, step.minTier, step.requiredHeat, step.requiresCleanroom)
                    || !station.supportsCircuit(step.requiredCircuit)) return null;
            if (step.isTreeFarm() && (station.inputBuses.size() != 1 || station.outputBuses.isEmpty())) return null;
            if (step.kind == RecipeStep.Kind.WATER_FILL && station.type == StationType.STORAGE
                    && !InGameRecipeSource.WaterContainer.canFillAtTank(step, station)) return null;
            if (!fitsPhysical(station, step)) return null;
            var local = step.physical().atStation(station);
            if (local == null || step.physical() != step && !local.supplied().equals(step.supplied())) return null;
            return local;
        }

        /** 初选时先核实完整配方需要的物理槽位，再按设备生成携带清单。 */
        boolean fitsPhysical(WorldStation station, RecipeStep step) {
            if (!station.setup.allows(step)) return false;
            return station.supportsPhysicalCapacity(fluidIn, fluidOut, itemIn, itemOut,
                    step.requiredCircuit, fluidPrimary, step.primaryOutputSlotIndex);
        }
    }

    public static MachineSlots machineSlots(RecipeStep step) {
        step = step.physical();
        return new MachineSlots(countDistinctFluidInputs(step), countDistinctFluidOutputs(step),
                countDistinctItemInputs(step), countDistinctItemOutputs(step),
                step.primaryOutput.isFluid() || step.drainsOutputTank());
    }

    public static MachineSlots machineSlots(ProductionPlan.PlannedStage stage) {
        RecipeStep step = stage.recipe;
        MachineSlots base = machineSlots(step);
        int fluidIn = 0;
        for (var entry : stage.consumedInputs.entrySet()) {
            if (entry.getKey().isFluid() && entry.getValue() > 0) fluidIn++;
        }
        int itemIn = machineSolidInputs(step, stage.consumedInputs) + stage.requiredTools.size();
        return new MachineSlots(Math.max(fluidIn, base.fluidIn), base.fluidOut,
                Math.max(itemIn, base.itemIn), base.itemOut, base.fluidPrimary);
    }

    static int countCellItemInputs(RecipeStep step) {
        int c = 0;
        for (IngredientSpec in : step.inputs) {
            if (in.isProgrammedCircuit || in.alternatives.isEmpty()) continue;
            ItemKey k = in.alternatives.get(0);
            if (!k.isFluid()) {
                if (k.registryId != null && k.registryId.contains("#fluid=")) {
                    c++;
                    continue;
                }
                boolean hasCellOre = false;
                for (String tag : k.oreTags) {
                    if (tag != null && tag.startsWith("cell") && !tag.equalsIgnoreCase("cellEmpty")) {
                        hasCellOre = true;
                        break;
                    }
                }
                if (hasCellOre) {
                    c++;
                    continue;
                }
                String name = k.displayName != null ? k.displayName.toLowerCase() : "";
                if ((name.endsWith(" cell") || name.contains("cell ")) && !name.contains("empty")) {
                    c++;
                }
            }
        }
        return c;
    }

    static int countDistinctFluidInputs(RecipeStep step) {
        int c = 0;
        for (IngredientSpec in : step.inputs) {
            if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && in.alternatives.get(0).isFluid()) {
                c++;
            }
        }
        return c;
    }

    static int countDistinctFluidOutputs(RecipeStep step) {
        if (step.actualFluidOutputSlots >= 0) {
            return step.actualFluidOutputSlots;
        }
        int c = step.primaryOutput.isFluid() || step.drainsOutputTank() ? 1 : 0;
        for (RecipeStep.ItemAmount ex : step.extraOutputs) {
            if (ex.item.isFluid()) c++;
        }
        return c;
    }

    static int countDistinctItemInputs(RecipeStep step) {
        int c = 0;
        for (IngredientSpec in : step.inputs) {
            if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && !in.alternatives.get(0).isFluid()) {
                c++;
            }
        }
        // 焦炉满桶与单流体槽机器直灌配方在末尾额外追加的空桶/空单元仅留存于玩家背包用于点击输出流体槽取液，不占用机器物理固体输入槽位
        if (c > 0 && step.inventoryOnlyContainer() != null) {
            c--;
        }
        return c;
    }

    static int countDistinctItemOutputs(RecipeStep step) {
        int c = step.primaryOutput.isFluid() || step.drainsOutputTank() ? 0 : 1;
        for (RecipeStep.ItemAmount ex : step.extraOutputs) {
            if (!ex.item.isFluid()) c++;
        }
        return c;
    }

    static long durationTicks(RecipeStep recipe, WorldStation station, int batches) {
        if (recipe == null) return 1L;
        if (recipe.enderIo() != null) return (long) recipe.enderIo().ticks(station) * Math.max(1, batches);
        int stationTier = station != null ? station.tier : recipe.minTier;
        int overclocks = Math.max(0, stationTier - Math.max(1, recipe.minTier));
        int divisor = 1 << Math.min(4, overclocks);
        int perBatch = Math.max(1, recipe.durationTicks / divisor);
        return (long) perBatch * Math.max(1, batches);
    }
}
