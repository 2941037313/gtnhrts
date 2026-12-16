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
                                    Map<ItemKey, Integer> initialStock, ItemKey cellKey) {
        if (cellKey == null || !planRequiresFluidCells(stages)) return Collections.emptyList();
        // 综合非整千流体工序的刚性 UFC 底线与无流体垃圾桶时单方块大宗排液需求计算目标空单元数，
        // 并严格限制普通空单元（IC2:itemCellEmpty）只能抵扣超出刚性 UFC 底线的整千排液部分
        boolean hasFluidTrash = hasStationOfType(availableStations, StationType.FLUID_TRASH);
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
        boolean allowStdCellsCount = areOverflowOutputFluidsThousandMultiple(stages)
                || (targetCells > mandatoryUfcBaseline && mandatoryUfcBaseline > 0);
        int existingUfcOnly = countEmptyCellsInStock(initialStock, cellKey, false);
        int existingStdOnly = allowStdCellsCount
                ? Math.max(0, countEmptyCellsInStock(initialStock, cellKey, true) - existingUfcOnly)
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
            if (stage.recipe.primaryOutput.isFluid()) limit += cellsFor(stage.expectedOutputCount);
            for (RecipeStep.ItemAmount extra : stage.recipe.extraOutputs) {
                if (extra.item.isFluid()) limit += cellsFor((long) extra.count * stage.batches);
            }
            if (limit >= 320) return 320;
        }
        return Math.max(2, (int) limit);
    }

    private static long cellsFor(long mb) {
        return (Math.max(0L, mb) + 999L) / 1000L;
    }

    private static boolean planRequiresFluidCells(List<RawStage> stages) {
        long totalByproductFluidMb = 0L;
        for (RawStage s : stages) {
            if (s.recipe.primaryOutput.isFluid() || s.recipe.hasFluidInputs()) {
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
            boolean hasFl = s.recipe.primaryOutput.isFluid() || s.recipe.hasFluidInputs();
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
            if (s.recipe.primaryOutput.isFluid()) {
                int cells = (s.expectedOutputCount + 999) / 1000;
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

    /** 检查可用工作站列表中是否存在指定类型的站点（例如流体垃圾桶 {@link StationType#FLUID_TRASH}）。 */
    private static boolean hasStationOfType(List<WorldStation> stations, StationType type) {
        if (stations == null || type == null) return false;
        for (WorldStation ws : stations) {
            if (ws != null && ws.type == type) return true;
        }
        return false;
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
            if (s.recipe.primaryOutput.isFluid()) {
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
                        stageCells = Math.max(stageCells, (in.count * Math.max(1, s.batches) + 999) / 1000);
                    }
                }
            }
            if (s.recipe.primaryOutput.isFluid()) {
                if (s.recipe.primaryOutputCount % 1000 != 0 || s.expectedOutputCount % 1000 != 0) {
                    stageNonThousand = true;
                    stageCells = Math.max(stageCells, (s.expectedOutputCount + 999) / 1000);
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
            if (s.recipe.primaryOutput.isFluid()) {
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
                sum += e.getValue();
            }
        }
        return sum;
    }
}
