package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.navigation.world.ToolSet1710;
import com.rtsforeman.legacy.production.execution.ProductionJob.EmptyDrainContainerPolicy;
import com.rtsforeman.legacy.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class JobReservations {
    private final ProductionPlan plan;
    private final boolean[] completedStages;
    private final Map<Integer, ActiveMachineRun> runningStages;
    /**
     * 未启动原版熔炉的站点燃料预留（stageIndex → key→件数，由 ProductionJob 按 tick 刷新）。
     * 仅对 {@code run == null && !completedStages[i]} 的 stage 生效；调用方排除当前 stage 时不会被自己的燃料自锁。
     */
    private final Map<Integer, Map<ItemKey, Integer>> upcomingStationFuel;

    JobReservations(ProductionPlan plan, boolean[] completedStages, Map<Integer, ActiveMachineRun> runningStages) {
        this(plan, completedStages, runningStages, Collections.emptyMap());
    }

    JobReservations(ProductionPlan plan, boolean[] completedStages, Map<Integer, ActiveMachineRun> runningStages,
                    Map<Integer, Map<ItemKey, Integer>> upcomingStationFuel) {
        this.plan = plan;
        this.completedStages = completedStages;
        this.runningStages = runningStages;
        this.upcomingStationFuel = upcomingStationFuel != null ? upcomingStationFuel : Collections.emptyMap();
    }

    /** 只重用本单已完成的单把工具配方。不能消耗后续工序预留的原料或临时换用其他材质。 */
    ProductionPlan.PlannedStage replacementTool(ItemKey tool, Map<ItemKey, Integer> available) {
        if (!ProductionPlanner.isBestMaterialToolTarget(tool)
                || StorageCapacity.countMatching(available, tool) > 0) return null;
        for (int i = plan.stages.size() - 1; i >= 0; i--) {
            if (!completedStages[i]) continue;
            ProductionPlan.PlannedStage stage = plan.stages.get(i);
            if (!tool.equals(stage.recipe.primaryOutput)) continue;
            if (!stage.recipe.isCraftingRecipe() || stage.batches != 1 || stage.recipe.primaryOutputCount != 1
                    || !stage.requiredTools.isEmpty() || stage.consumedInputs.isEmpty()) return null;
            Map<ItemKey, Integer> reserved = protectedIngredients();
            for (Map.Entry<ItemKey, Integer> input : stage.consumedInputs.entrySet()) {
                ItemKey key = input.getKey();
                if (key.isFluid() || key.isSmelteryFluid() || key.meta == ItemKey.WILDCARD_META
                        || StorageCapacity.countMatching(available, key) - StorageCapacity.countMatching(reserved, key)
                                < input.getValue()) return null;
            }
            return stage;
        }
        return null;
    }

    /**
     * 汇总未完成工序及最终目标仍需保留的原料与工具。
     * 对已启动的运行中机器仅计入尚未装入机器的剩余待投固体/流体/催化剂，对最终固体目标扣除未完工阶段即将产出的份额。
     */
    Map<ItemKey, Integer> protectedIngredients() {
        Map<ItemKey, Integer> reserved = new LinkedHashMap<>();
        if (plan.target != null && plan.targetCount > 0) {
            if (!plan.target.isFluid() && !plan.target.isSmelteryFluid()) {
                int remPlannedOut = 0;
                for (int i = 0; i < plan.stages.size(); i++) {
                    if (completedStages[i]) continue;
                    ProductionPlan.PlannedStage s = plan.stages.get(i);
                    ItemKey out = s.recipe.primaryOutput;
                    if (out != null && (out.matches(plan.target) || plan.target.matches(out))) {
                        ActiveMachineRun run = runningStages.get(i);
                        int alreadyCollected = run != null ? Math.max(0, run.collectedOutput) : 0;
                        remPlannedOut += Math.max(0, s.expectedOutputCount - alreadyCollected);
                    }
                }
                int targetHold = FluidContainerReservationPolicy.computeEffectiveTargetSolidReservation(
                        plan.targetCount, remPlannedOut);
                if (targetHold > 0) {
                    reserved.merge(plan.target, targetHold, Integer::sum);
                }
            } else {
                reserved.merge(plan.target, plan.targetCount, Integer::sum);
            }
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ActiveMachineRun run = runningStages.get(i);
            if (run != null) {
                for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                }
                for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                }
                for (ItemKey cat : run.catalystsToLoad) {
                    if (cat != null) {
                        reserved.merge(cat, 1, Integer::sum);
                    }
                }
            } else {
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                }
                for (ItemKey tool : s.requiredTools) {
                    if (tool != null) {
                        reserved.merge(tool, 1, Integer::sum);
                    }
                }
                Map<ItemKey, Integer> stationFuel = upcomingStationFuel.get(i);
                if (stationFuel != null) {
                    for (Map.Entry<ItemKey, Integer> e : stationFuel.entrySet()) {
                        if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                            reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                        }
                    }
                }
            }
        }
        return reserved;
    }

    /** 统计整个任务要从现有库存中留出的实物，不含虚拟流体。 */
    Map<ItemKey, Integer> reservedSolidItems() {
        return solidReservationsExcluding(-1);
    }

    /** 从未完成工序的需求中扣除即将产出的物品。排除指定工序时仍保留它对其他工序的供给。 */
    Map<ItemKey, Integer> solidReservationsExcluding(int excludeStageIdx) {
        Map<ItemKey, Integer> consumedSolidDemand = new LinkedHashMap<>();
        Map<ItemKey, Integer> toolSolidHold = new LinkedHashMap<>();
        Map<ItemKey, Integer> futurePlannedSolidOutput = new LinkedHashMap<>();

        if (plan.target != null && plan.targetCount > 0
                && !plan.target.isFluid() && !plan.target.isSmelteryFluid()) {
            consumedSolidDemand.merge(plan.target, plan.targetCount, Integer::sum);
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            ActiveMachineRun run = runningStages.get(i);

            ItemKey out = s.recipe.primaryOutput;
            if (out != null && !out.isFluid() && !out.isSmelteryFluid()) {
                int alreadyCollected = run != null ? Math.max(0, run.collectedOutput) : 0;
                int remOut = Math.max(0, s.expectedOutputCount - alreadyCollected);
                if (remOut > 0) {
                    futurePlannedSolidOutput.merge(out, remOut, Integer::sum);
                }
            }
            if (run == null && s.recipe.outputChance >= 10000 && s.recipe.extraOutputs != null) {
                int safeBatches = Math.max(1, s.batches);
                for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex != null && ex.item != null && ex.count > 0
                            && !ex.item.isFluid() && !ex.item.isSmelteryFluid()) {
                        futurePlannedSolidOutput.merge(ex.item, ex.count * safeBatches, Integer::sum);
                    }
                }
            }

            if (i == excludeStageIdx) continue;
            if (run != null) {
                for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
                    ItemKey k = e.getKey();
                    int v = e.getValue() != null ? e.getValue() : 0;
                    if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                        consumedSolidDemand.merge(k, v, Integer::sum);
                    }
                }
                for (ItemKey cat : run.catalystsToLoad) {
                    if (cat != null && !cat.isFluid() && !cat.isSmelteryFluid()) {
                        toolSolidHold.merge(cat, 1, Integer::sum);
                    }
                }
            } else {
                for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                    ItemKey k = e.getKey();
                    int v = e.getValue() != null ? e.getValue() : 0;
                    if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                        consumedSolidDemand.merge(k, v, Integer::sum);
                    }
                }
                for (ItemKey tool : s.requiredTools) {
                    if (tool != null && !tool.isFluid() && !tool.isSmelteryFluid()) {
                        toolSolidHold.merge(tool, 1, Integer::sum);
                    }
                }
                // 未启动原版熔炉的燃料与配方输入同样是对现有库存的预留；运行中/已完成 stage 已在上方分支处理。
                Map<ItemKey, Integer> stationFuel = upcomingStationFuel.get(i);
                if (stationFuel != null) {
                    for (Map.Entry<ItemKey, Integer> e : stationFuel.entrySet()) {
                        ItemKey k = e.getKey();
                        int v = e.getValue() != null ? e.getValue() : 0;
                        if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                            consumedSolidDemand.merge(k, v, Integer::sum);
                        }
                    }
                }
            }
        }
        return FluidContainerReservationPolicy.computeNetExistingSolidReservations(
                consumedSolidDemand, futurePlannedSolidOutput, toolSolidHold);
    }

    /** 箱子里已留足的物品无需随身携带。数量不足时，差额必须保留在背包里。 */
    Map<ItemKey, Integer> playerReservationsExcluding(int excludeStageIdx) {
        Map<ItemKey, Integer> globalRes = solidReservationsExcluding(excludeStageIdx);
        if (globalRes.isEmpty()) {
            return globalRes;
        }
        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getStorageContentsSnapshot();
        Map<ItemKey, Integer> allChestSolid = FluidContainerReservationPolicy
                .collectAllOtherStoragesSolidStock(rawChestSnap, null);
        return FluidContainerReservationPolicy
                .computeLocalSolidReservationsAfterElsewhereStock(globalRes, allChestSolid);
    }

    /**
     * 采集玩家背包实时库存快照，并从虚拟 {@code fluid:<name>} 总量中精确剔除当前必须由玩家随身背包承担锁定的实体满流体单元/水桶，
     * 既防止前道随身实体水单元被误算为自由流体，又允许在存储箱已留足实体定额时正常识别刚取出的多余流体单元。
     */
    Map<ItemKey, Integer> playerStock(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return new LinkedHashMap<>();
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> remSolidReserve = playerReservationsExcluding(-1);
        if (!remSolidReserve.isEmpty() && mc.thePlayer.inventory != null) {
            for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                if (st == null || st.stackSize <= 0) continue;
                if (ToolSet1710.isUnusableForCrafting(st)) continue;
                FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
                ItemKey key = ItemKeyAdapter.fromStack(st);
                int locked = FluidContainerReservationPolicy.consumeMatchingReservation(remSolidReserve, key, st.stackSize);
                if (locked > 0) {
                    FluidContainerReservationPolicy.deductVirtualFluidMb(
                            inv, fs.getFluid().getName(), (long) locked * (long) fs.amount);
                }
            }
        }
        return inv;
    }

    /**
     * 采集「玩家背包 + 周边存储容器」全局可用库存快照，并从虚拟 {@code fluid:<name>} 中扣除实体预留满流体容器对应的毫桶数。
     */
    Map<ItemKey, Integer> availableStock(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return new LinkedHashMap<>();
        return excludeReservedFluids(StationRegistry.get().collectAvailableStock(mc.thePlayer));
    }

    Map<ItemKey, Integer> stockAfterReturn(Minecraft mc, BlockPos3 origin) {
        return excludeReservedFluids(StationRegistry.get().estimateStockAt(mc.thePlayer, origin));
    }

    private Map<ItemKey, Integer> excludeReservedFluids(Map<ItemKey, Integer> rawTotal) {
        Map<ItemKey, Integer> remSolidReserve = reservedSolidItems();
        if (remSolidReserve.isEmpty()) return rawTotal;
        Map<ItemKey, Integer> out = new LinkedHashMap<>(rawTotal);
        for (Map.Entry<ItemKey, Integer> e : rawTotal.entrySet()) {
            ItemKey k = e.getKey();
            int cnt = e.getValue() != null ? e.getValue() : 0;
            if (k == null || cnt <= 0 || k.isFluid() || k.isSmelteryFluid()) continue;
            int locked = FluidContainerReservationPolicy.consumeMatchingReservation(remSolidReserve, k, cnt);
            if (locked <= 0) continue;
            String fn = null;
            int perMb = 1000;
            ItemStack probe = ItemKeyAdapter.toStack(k);
            if (probe != null) {
                FluidStack fs = ItemKeyAdapter.getContainedFluid(probe);
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    fn = fs.getFluid().getName();
                    perMb = fs.amount;
                }
            }
            if (fn == null || fn.isEmpty()) {
                fn = FluidContainerReservationPolicy.resolveHeadlessContainedFluidName(k);
            }
            if (fn != null && !fn.isEmpty()) {
                FluidContainerReservationPolicy.deductVirtualFluidMb(out, fn, (long) locked * (long) perMb);
            }
        }
        return out;
    }

    /**
     * 汇总目标工序、所有并行运行中机器以及（可选）全部未完成工序所需的空排液容器保护键集合，保证取存保护严格对称。
     */
    Set<ItemKey> protectedDrainContainers(ProductionPlan.PlannedStage targetStage, boolean includeUpcoming) {
        DrainRequirements required = new DrainRequirements();
        required.include(targetStage);
        for (ActiveMachineRun run : runningStages.values()) {
            if (run != null) required.include(run.stage);
        }
        if (includeUpcoming) {
            for (int index = 0; index < plan.stages.size(); index++) {
                if (!completedStages[index]) required.include(plan.stages.get(index));
            }
        }
        var keep = new java.util.HashSet<>(EmptyDrainContainerPolicy.computeProtectedDrainContainerKeys(required.hasFluidWork,
                ItemKeyAdapter.getUniversalFluidCellKey(), required.allowStandardCells, required.allowBuckets));
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.returnCarrier != null) keep.add(run.returnCarrier);
        }
        return keep;
    }

    private static final class DrainRequirements {
        boolean hasFluidWork;
        boolean allowStandardCells;
        boolean allowBuckets;

        void include(ProductionPlan.PlannedStage stage) {
            if (stage == null) return;
            boolean consumesFluid = FluidContainers.stageConsumesFluid(stage);
            boolean producesFluid = stage.recipe.producesFluid();
            hasFluidWork |= consumesFluid || producesFluid;
            if (producesFluid && FluidContainers.isStageOutputFluidThousandMultiple(stage.recipe)) {
                allowStandardCells = true;
                if (!consumesFluid && FluidContainers.canAnyBucketAcceptStageOutputFluids(stage.recipe)) {
                    allowBuckets = true;
                }
            }
        }
    }
}
