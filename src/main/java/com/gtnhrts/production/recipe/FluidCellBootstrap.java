package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionPlanner.FluidCellBootstrapPolicy;
import com.gtnhrts.production.recipe.RecipeSearch.RawStage;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

final class FluidCellBootstrap {
    private FluidCellBootstrap() {}

    static List<Integer> quantities(List<RawStage> stages, List<WorldStation> availableStations,
                                    Map<ItemKey, Integer> initialStock, Map<ItemKey, Integer> available, ItemKey cellKey) {
        if (!FluidCarrierChoice.enabledKey(cellKey) || !planRequiresFluidCells(stages)) return Collections.emptyList();
        if (hasPortableCapacity(stages, available, initialStock, FluidCellBootstrap::fillable))
            return Collections.emptyList();
        // 附近有垃圾桶不能降低备料量。仅在所有副产液都被指定去处时减少预估。
        boolean hasFluidTrash = allByproductsRouted(stages);
        int maxStageCells = maxFluidOutputCells(stages);
        int fluidStageCount = countFluidBearingStages(stages);
        int singleblockDrainCells = computeTotalSingleblockNonTrashDrainCells(stages);
        int[] nonThousandStats = inspectNonThousandAndSubCapByproductCells(stages);
        int mandatoryUfcBaseline = FluidCellBootstrapPolicy.computeMandatoryUfcBaseline(
                nonThousandStats[0],
                nonThousandStats[1],
                nonThousandStats[2],
                FluidCellBootstrapPolicy.SINGLEBLOCK_RESIDUAL_TANK_BUFFER_CELLS,
                hasFluidTrash);
        int targetCells = Math.max(
                mandatoryUfcBaseline,
                FluidCellBootstrapPolicy.computeTargetEmptyFluidCells(
                        maxStageCells, fluidStageCount, singleblockDrainCells, hasFluidTrash));
        // 即使每次搬运都用新单元，小单也用不到默认的整组储备。大批排液继续沿用原来的容量限制。
        int upperBound = handlingLimit(stages, fluidStageCount, hasFluidTrash ? 0 : nonThousandStats[2]);
        targetCells = Math.min(targetCells, upperBound);
        mandatoryUfcBaseline = Math.min(mandatoryUfcBaseline, targetCells);
        boolean allowStdCellsCount = com.gtnhrts.RtsConfig.fluidCarrierOrder.enabled("IC2:itemCellEmpty@0")
                && (areOverflowOutputFluidsThousandMultiple(stages)
                || (targetCells > mandatoryUfcBaseline && mandatoryUfcBaseline > 0));
        int existingUfcOnly = countEmptyCellsInStock(available, cellKey, false);
        int existingStdOnly = allowStdCellsCount
                ? Math.max(0, countEmptyCellsInStock(available, cellKey, true) - existingUfcOnly)
                : 0;
        int existingEmptyCells = FluidCellBootstrapPolicy.computeEffectiveExistingCells(
                existingUfcOnly, existingStdOnly, targetCells, mandatoryUfcBaseline);
        if (existingEmptyCells >= targetCells) return Collections.emptyList();

        int[] rawCaps = {targetCells, 192, 128, 96, 64, 48, 36, 24, 16, 12};
        List<Integer> attempts = new ArrayList<>(rawCaps.length);
        for (int cap : rawCaps) {
            int capped = Math.min(targetCells, cap);
            int want = capped - existingEmptyCells;
            if (want > 0 && !attempts.contains(want)) {
                attempts.add(want);
            }
        }
        // 即使备不齐整批周转量，也应尝试先做一只可装零头的通用单元。旧产液另按现场液位补给。
        if (existingUfcOnly == 0 && !attempts.contains(1)
                && stages.stream().anyMatch(s -> s.recipe.hasTankOutput())) attempts.add(1);
        return attempts;
    }

    /**
     * 每种实际消耗和产出的流体分别向上取整，每道涉液工序另留一个周转单元。
     * 没有垃圾桶时还为槽内残液留出与副产物等量的空间，最多预留一整槽。
     */
    private static int handlingLimit(List<RawStage> stages, int fluidStages, int byproductCells) {
        long limit = fluidStages + Math.min(byproductCells, FluidCellBootstrapPolicy.SINGLEBLOCK_RESIDUAL_TANK_BUFFER_CELLS);
        for (RawStage stage : stages) {
            for (Map.Entry<ItemKey, Integer> input : stage.consumedInputs.entrySet()) {
                if (input.getKey().isFluid()) limit += cellsFor(input.getValue());
            }
            if (stage.recipe.primaryFluidInTank()) limit += cellsFor(stage.expectedOutputCount);
            for (RecipeStep.ItemAmount extra : stage.recipe.extraOutputs) {
                if (extra.item.isFluid()) limit += cellsFor((long) extra.count * stage.batches);
            }
            if (limit >= 320) return 320;
        }
        return Math.max(2, (int) limit);
    }

    /** 对只需供给、不产出的液体，还可沿用原有随身控量单元。不可据此推断排液空间。 */
    private static boolean suppliedByCarriers(ItemKey fluid, long required, Map<ItemKey, Integer> stock,
                                               Map<ItemKey, Integer> available) {
        if (stock == null || stock.getOrDefault(fluid, 0) < required) return false;
        for (var held : stock.entrySet()) {
            ItemKey key = held.getKey();
            if (fluid.equals(key) && required <= SolidifierCycle.MAX_CELL_MB
                    && key.canMeterFromCell((int) required)) return true;
            if (!FluidCarrierChoice.enabledKey(key) || key.isFluid() || held.getValue() <= 0 || !key.registryId.contains("#fluid=")
                    || !fluid.getFluidName().equalsIgnoreCase(ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key))
                    || available.getOrDefault(key, 0) <= 0 || !key.bulkContents().isEmpty()) continue;
            if (ItemKeyAdapter.MatchLogic.hasMatchingBaseRegistry("IC2:itemFluidCell", key.registryId)
                    || ItemKeyAdapter.isGtLargeFluidCellKey(key)
                    || ItemKeyAdapter.isBulkFluidCarrier(ItemKeyAdapter.toStack(key))) return true;
        }
        return false;
    }

    /** 只记实际可用的实体容器。按工序先投料再收液，同液中间产物无需再占一份供液空间。 */
    private static final class Volume {
        // free 可为负，负数表示尚需空罐承接的部分，peak 只记录最大缺口。
        long held, free, peak, consumed, inCells;
        boolean produced;
        void consume(long amount) {
            // 上游满单元可直接供液。用掉后不假定它能接收别的排液，也不能再次供液。
            long fromCells = Math.min(inCells, amount);
            inCells -= fromCells;
            amount -= fromCells;
            if (amount == 0) return;
            consumed += amount;
            peak = Math.max(peak, amount - held - free);
            long used = Math.min(held, amount);
            held -= used;
            free += used;
        }
        void produce(long amount) {
            produced = true;
            held += amount;
            free -= amount;
            peak = Math.max(peak, -free);
        }
    }

    static boolean hasPortableCapacity(List<RawStage> stages, Map<ItemKey, Integer> available) {
        return hasPortableCapacity(stages, available, FluidCellBootstrap::fillable);
    }

    static boolean hasPortableCapacity(List<RawStage> stages, Map<ItemKey, Integer> available,
                                       java.util.function.ToIntBiFunction<ItemKey, ItemKey> capacity) {
        return hasPortableCapacity(stages, available, null, capacity);
    }

    private static boolean hasPortableCapacity(List<RawStage> stages, Map<ItemKey, Integer> available,
                                                Map<ItemKey, Integer> initial,
                                                java.util.function.ToIntBiFunction<ItemKey, ItemKey> capacity) {
        if (available == null) return false;
        Map<ItemKey, Volume> volumes = new java.util.LinkedHashMap<>();
        var empty = new java.util.LinkedHashMap<ItemKey, Integer>();
        for (var entry : available.entrySet()) {
            var key = entry.getKey();
            int count = entry.getValue();
            if (key.isFluid() || key.isSmelteryFluid() || count <= 0 || !FluidCarrierChoice.enabledKey(key)) continue;
            if (!key.bulkContents().isEmpty()) {
                // 相同物品键可能对应多种装量。若已有部分作实体原料预留，不能猜剩下的是哪一只。
                var cells = key.bulkContents();
                if (cells.stream().mapToLong(ItemKey.CarriedCell::count).sum() > count) continue;
                String name = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key);
                if (name == null) continue;
                var fluid = ItemKey.fluid(name);
                var volume = volumes.computeIfAbsent(fluid, ignored -> new Volume());
                for (var cell : cells) {
                    volume.held += (long) cell.amount() * cell.count();
                    volume.free += (long) (cell.capacity() - cell.amount()) * cell.count();
                }
            } else if (!key.registryId.contains("#")) {
                empty.put(key, count);
            }
        }
        boolean handled = false;
        for (var stage : stages) {
            if (!stage.recipe.isMachineRecipe() && (stage.recipe.hasFluidInputs() || stage.recipe.producesFluid()))
                return false;
            if ("railcraft:coke_oven".equals(stage.recipe.machineId) && stage.recipe.producesFluid()) return false;
            for (var input : stage.consumedInputs.entrySet()) {
                if (!input.getKey().isFluid()) continue;
                handled = true;
                volumes.computeIfAbsent(input.getKey(), ignored -> new Volume()).consume(input.getValue());
            }
            if (stage.recipe.primaryOutput.isFluid()) {
                handled = true;
                var volume = volumes.computeIfAbsent(stage.recipe.primaryOutput, ignored -> new Volume());
                if (stage.recipe.primaryFluidInCells()) volume.inCells += stage.expectedOutputCount;
                else volume.produce(stage.expectedOutputCount);
            }
            for (var extra : stage.recipe.extraOutputs) {
                if (!extra.item.isFluid()) continue;
                handled = true;
                volumes.computeIfAbsent(extra.item, ignored -> new Volume()).produce((long) extra.count * stage.batches);
            }
        }
        if (!handled) return false;
        var needs = new ArrayList<>(volumes.entrySet());
        needs.removeIf(entry -> {
            var volume = entry.getValue();
            return volume.peak <= 0 || !volume.produced
                    && suppliedByCarriers(entry.getKey(), volume.consumed, initial, available);
        });
        return allocateEmpty(needs, empty, capacity);
    }

    private static boolean allocateEmpty(List<Map.Entry<ItemKey, Volume>> needs, Map<ItemKey, Integer> empty,
                                         java.util.function.ToIntBiFunction<ItemKey, ItemKey> capacity) {
        // 先安排只能由少数罐子接收的液体。每个罐型对每种液体只模拟一次。
        record Demand(long amount, Map<ItemKey, Integer> sizes) {}
        var demands = new ArrayList<Demand>();
        for (var entry : needs) {
            var sizes = new java.util.LinkedHashMap<ItemKey, Integer>();
            for (var key : empty.keySet()) {
                int size = capacity.applyAsInt(key, entry.getKey());
                if (size > 0) sizes.put(key, size);
            }
            if (sizes.isEmpty()) return false;
            demands.add(new Demand(entry.getValue().peak, sizes));
        }
        demands.sort(java.util.Comparator.comparingInt((Demand d) -> d.sizes().size())
                .thenComparing(java.util.Comparator.comparingLong(Demand::amount).reversed()));
        for (var demand : demands) {
            long need = demand.amount();
            while (need > 0) {
                ItemKey best = null;
                int unit = 0;
                for (var entry : demand.sizes().entrySet()) {
                    if (empty.get(entry.getKey()) <= 0) continue;
                    int size = entry.getValue();
                    if (size > 0 && (unit < need ? size > unit : size >= need && size < unit)) {
                        unit = size;
                        best = entry.getKey();
                    }
                }
                if (best == null) return false;
                int used = (int) Math.min(empty.get(best), 1 + (need - 1) / unit);
                empty.put(best, empty.get(best) - used);
                need -= (long) used * unit;
            }
        }
        return true;
    }

    private static int fillable(ItemKey key, ItemKey fluid) {
        try {
            var stack = ItemKeyAdapter.toStack(key);
            if (!FluidCarrierChoice.enabled(stack) || !ItemKeyAdapter.isBulkFluidCarrier(stack) || !ItemKeyAdapter.isEmptyFluidContainer(stack)) return 0;
            int capacity = ItemKeyAdapter.getContainerCapacity(stack);
            return com.gtnhrts.production.execution.TankContainerFill.bulkFillAmount(
                    stack, ItemKeyAdapter.toFluidStack(fluid, capacity), capacity, false);
        } catch (LinkageError | RuntimeException unavailable) {
            return 0;
        }
    }

    private static long cellsFor(long mb) {
        return (Math.max(0L, mb) + 999L) / 1000L;
    }

    private static boolean planRequiresFluidCells(List<RawStage> stages) {
        long totalByproductFluidMb = 0L;
        for (RawStage s : stages) {
            if (s.recipe.primaryFluidInTank() || s.recipe.hasFluidInputs()) {
                return true;
            }
            for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                if (ex.item.isFluid() && ex.count > 0) {
                    totalByproductFluidMb += (long) ex.count * Math.max(1, s.batches);
                }
            }
        }
        return totalByproductFluidMb > 16000L;
    }

    /** 统计计划中涉及流体输入、流体主产物或流体副产物的原始阶段数（最少返回 1）。 */
    private static int countFluidBearingStages(List<RawStage> stages) {
        int count = 0;
        for (RawStage s : stages) {
            boolean hasFl = s.recipe.primaryFluidInTank() || s.recipe.hasFluidInputs();
            if (!hasFl) {
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        hasFl = true;
                        break;
                    }
                }
            }
            if (hasFl) count++;
        }
        return Math.max(1, count);
    }

    /**
     * 统计计划中单个阶段产出流体（含超出单方块 16,000 mB 储罐容量的流体副产物）所需的峰值流体单元数（下限为 1）。
     */
    private static int maxFluidOutputCells(List<RawStage> stages) {
        int max = 1;
        for (RawStage s : stages) {
            if (s.recipe.primaryFluidInTank()) {
                int cells = (int) cellsFor(s.expectedOutputCount);
                if (cells > max) max = cells;
            } else {
                long byMb = 0L;
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        byMb += (long) ex.count * Math.max(1, s.batches);
                    }
                }
                if (byMb > 16000L) {
                    int cells = (int) Math.min(320L, (byMb + 999L) / 1000L);
                    if (cells > max) max = cells;
                }
            }
        }
        return max;
    }

    private static boolean allByproductsRouted(List<RawStage> stages) {
        boolean any = false;
        for (var stage : stages) for (var extra : stage.recipe.extraOutputs) {
            if (!extra.item.isFluid() || extra.count <= 0) continue;
            var sink = stage.station == null ? null : stage.station.setup.waste();
            if (sink == null || !sink.accepts(extra.item.getFluidName())) return false;
            any = true;
        }
        return any;
    }

    /**
     * 累计所有非多方块单机阶段在基地无流体垃圾桶时为排空超容流体/副产物流体所需的空流体单元总数（上限 320）。
     */
    private static int computeTotalSingleblockNonTrashDrainCells(List<RawStage> stages) {
        int totalCells = 0;
        for (RawStage s : stages) {
            if (s.station != null && s.station.type == StationType.GT_MULTIBLOCK) {
                continue;
            }
            if (s.recipe.primaryFluidInTank()) {
                if (s.expectedOutputCount > 16000) {
                    totalCells += FluidCellBootstrapPolicy.computeSingleblockStageDrainCells(
                            s.expectedOutputCount, 16000, true);
                }
            } else {
                long byMb = 0L;
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        byMb += (long) ex.count * Math.max(1, s.batches);
                    }
                }
                totalCells += FluidCellBootstrapPolicy.computeSingleblockStageDrainCells(byMb, 16000, false);
            }
        }
        return Math.min(320, totalCells);
    }

    /**
     * 统计计划中非 {@code 1000L} 整数倍流体工序的峰值单元数、工序数，以及在无流体垃圾桶时会被单方块机器抽空并占用 UFC 的
     * {@code <= 16,000L} 副产物流体单元数（如 {@code 7000L fluorine} 先占走 7 个 UFC 后导致下游 {@code 576L molten.glass} 断单元）。
     */
    private static int[] inspectNonThousandAndSubCapByproductCells(List<RawStage> stages) {
        int maxNonThousandCells = 0;
        int nonThousandStages = 0;
        int subCapByproductCells = 0;
        for (RawStage s : stages) {
            boolean stageNonThousand = false;
            int stageCells = 0;
            if (s.recipe.hasFluidInputs()) {
                for (IngredientSpec in : s.recipe.inputs) {
                    if (!in.alternatives.isEmpty() && in.alternatives.get(0).isFluid() && (in.count % 1000 != 0)) {
                        stageNonThousand = true;
                        stageCells = Math.max(stageCells, (int) Math.min(320, cellsFor((long) in.count * Math.max(1, s.batches))));
                    }
                }
            }
            if (s.recipe.primaryFluidInTank()) {
                if (s.recipe.primaryOutputCount % 1000 != 0 || s.expectedOutputCount % 1000 != 0) {
                    stageNonThousand = true;
                    stageCells = Math.max(stageCells, (int) cellsFor(s.expectedOutputCount));
                }
            } else if (s.station == null || s.station.type != StationType.GT_MULTIBLOCK) {
                long byMb = 0L;
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex.item.isFluid() && ex.count > 0) {
                        byMb += (long) ex.count * Math.max(1, s.batches);
                        if (ex.count % 1000 != 0) {
                            stageNonThousand = true;
                        }
                    }
                }
                if (byMb > 0L && byMb <= 16000L) {
                    subCapByproductCells += (int) ((byMb + 999L) / 1000L);
                }
            }
            if (stageNonThousand) {
                nonThousandStages++;
                maxNonThousandCells = Math.max(maxNonThousandCells, Math.max(1, stageCells));
            }
        }
        return new int[]{maxNonThousandCells, nonThousandStages, Math.min(192, subCapByproductCells)};
    }

    /**
     * 判断计划中全部流体输入与流体产出是否均为 1000 mB 的整数倍且存在超 16,000 mB 的溢流排液，
     * 以决定普通 IC2 空单元（{@code IC2:itemCellEmpty}）能否安全参与排液单元库存抵扣。
     */
    private static boolean areOverflowOutputFluidsThousandMultiple(List<RawStage> stages) {
        boolean sawOverflow = false;
        for (RawStage s : stages) {
            if (s.recipe.hasFluidInputs()) {
                for (IngredientSpec in : s.recipe.inputs) {
                    if (!in.alternatives.isEmpty() && in.alternatives.get(0).isFluid() && (in.count % 1000 != 0)) {
                        return false;
                    }
                }
            }
            if (s.recipe.primaryFluidInTank()) {
                if (s.recipe.primaryOutputCount % 1000 != 0) return false;
                if (s.expectedOutputCount > 16000) sawOverflow = true;
            }
            for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                if (ex.item.isFluid() && ex.count > 0) {
                    if (ex.count % 1000 != 0) return false;
                    if ((long) ex.count * Math.max(1, s.batches) > 16000L) sawOverflow = true;
                }
            }
        }
        return sawOverflow;
    }

    /**
     * 统计库存中的空流体单元数量；当 {@code includeStandardEmptyCells == true} 时同步计入普通空单元 {@code IC2:itemCellEmpty}。
     */
    private static int countEmptyCellsInStock(Map<ItemKey, Integer> stock, ItemKey cellKey, boolean includeStandardEmptyCells) {
        ItemKey stdCell = includeStandardEmptyCells ? ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell") : null;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() <= 0) continue;
            ItemKey k = e.getKey();
            if (k.matches(cellKey) || (stdCell != null && !stdCell.matches(cellKey) && k.matches(stdCell))) {
                sum = (int) Math.min(Integer.MAX_VALUE, (long) sum + e.getValue());
            }
        }
        return sum;
    }
}
