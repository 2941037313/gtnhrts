package com.gtnhrts.production.execution;

import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.ProductionJob.EmptyDrainContainerPolicy;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class JobReservations {
    com.gtnhrts.production.execution.actions.MachineInputLoans inputs;
    private ProductionPlan plan;

    // 局部减量不改变工序编号，保留已在背包里备好的其他工序原料和工具。
    void usePlan(ProductionPlan current) { plan = current; }
    private final boolean[] completedStages;
    private final Map<Integer, ActiveMachineRun> runningStages;
    private Map<ItemKey, Integer> earlierOrders = Map.of();
    private Map<ItemKey, Integer> otherOrders = Map.of();

    JobReservations(ProductionPlan plan, boolean[] completedStages, Map<Integer, ActiveMachineRun> runningStages) {
        this.plan = plan;
        this.completedStages = completedStages;
        this.runningStages = runningStages;
    }

    void queueStock(Map<ItemKey, Integer> earlier, Map<ItemKey, Integer> others) {
        earlierOrders = earlier;
        otherOrders = others;
    }

    /** 只扣尚未投料的净需求。合批产物在真实收货前不能算进现货，也不重复预留已投进去的粉和气体。 */
    Map<ItemKey, Integer> outstanding() {
        Map<ItemKey, Integer> need = new LinkedHashMap<>(), future = new LinkedHashMap<>();
        for (var stage : plan.stages) {
            if (completedStages[stage.stageIndex]) continue;
            var run = runningStages.get(stage.stageIndex);
            if (run == null) stage.consumedInputs.forEach((k,n) -> allocate(need,future,k,n));
            else {
                run.remainingItemsToLoad.forEach((k,n) -> allocate(need,future,k,n));
                run.remainingFluidsToLoad.forEach((k,n) -> allocate(need,future,k,n));
            }
            int left = stage.expectedOutputCount - (run == null ? 0 : run.collectedOutput);
            if (left > 0) future.merge(stage.recipe.primaryOutput,left,StageSupplies::add);
            if (stage.recipe.outputChance == 10000) for (var extra : stage.actualExtraOutputs()) {
                int count = run == null ? extra.count : run.plannedByproduct(extra.count)
                        - run.receivedByproducts.getOrDefault(extra.item, 0);
                if (count > 0) future.merge(extra.item,count,StageSupplies::add);
            }
        }
        plan.products.forEach((key, n) -> allocate(need, future, key, n));
        return need;
    }

    private static void allocate(Map<ItemKey,Integer> need, Map<ItemKey,Integer> future, ItemKey key, int n) {
        if (n <= 0 || key == null) return;
        if (!key.isFluid() && !key.isSmelteryFluid()) {
            hold(need, future, key, n, null, -1);
            return;
        }
        int used = Math.min(n, future.getOrDefault(key,0));
        if (used > 0) future.put(key, future.get(key) - used);
        if (n > used) need.merge(key,n-used,StageSupplies::add);
    }

    Map<ItemKey,Integer> afterEarlierOrders(Map<ItemKey,Integer> stock) {
        if (earlierOrders.isEmpty()) return stock;
        var available = new LinkedHashMap<>(stock);
        com.gtnhrts.production.recipe.ProductionQueue.deductBaseResources(available,earlierOrders);
        return available;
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

    /** A staging visit and all in-flight machines share the same bag. Keep their unspent inputs even
     * when the deposit picker relaxes its protection of distant future stages. */
    private final Set<Integer> staged = new java.util.HashSet<>();

    void staged(int index) {
        if (index >= 0 && index < plan.stages.size()) staged.add(index);
    }

    void reserveSiblingFluids(ActiveMachineRun run) {
        var supply = run.sharedInputSupply;
        String shared = supply == null ? null : supply.input().getFluidName().toLowerCase(Locale.ROOT);
        int previous = shared == null ? 0 : run.sharedFluidDemandMb.getOrDefault(shared, 0);
        run.sharedFluidDemand.clear();
        run.sharedFluidDemandMb.clear();
        run.committedFluidDemandMb.clear();
        for (var key : run.remainingFluidsToLoad.keySet()) {
            int committed = Math.max(0, otherOrders.getOrDefault(key, 0));
            int total = committed;
            for (var stage : plan.stages) {
                int index = stage.stageIndex;
                if (index == run.stage.stageIndex || completedStages[index]) continue;
                var active = runningStages.get(index);
                var remaining = active == null ? stage.consumedInputs : active.remainingFluidsToLoad;
                int need = remaining.getOrDefault(key, 0);
                if (need <= 0) continue;
                total = StageSupplies.add(total, need);
                if (active != null || staged.contains(index)) committed = StageSupplies.add(committed, need);
            }
            if (total <= 0) continue;
            String name = key.getFluidName().toLowerCase(Locale.ROOT);
            run.sharedFluidDemand.add(name);
            run.sharedFluidDemandMb.put(name, total);
            if (committed > 0) run.committedFluidDemandMb.put(name, committed);
        }
        if (supply != null) {
            // 补取目标是整只容器的液量加上其他工序的预留。重算后只替换预留部分。
            int current = run.sharedFluidDemandMb.getOrDefault(shared, 0);
            if (current == 0 || run.remainingFluidsToLoad.getOrDefault(supply.input(), 0) <= 0)
                run.sharedInputSupply = null;
            else if (current != previous)
                run.sharedInputSupply = new ActiveMachineRun.SharedInputSupply(supply.input(),
                        supply.requiredInBag() - previous + current);
        }
    }

    Set<ItemKey> loadingInputs(int... preparing) {
        Set<ItemKey> keep = new java.util.LinkedHashSet<>();
        otherOrders.forEach((key, n) -> { if (n > 0) keep.add(key); });
        for (var run : runningStages.values()) {
            keep.addAll(run.getRemainingTopUpDeficits().keySet());
            keep.addAll(run.catalystsToLoad);
        }
        staged.removeIf(i -> completedStages[i] || runningStages.containsKey(i));
        Set<Integer> pending = new java.util.HashSet<>(staged);
        for (int i : preparing) pending.add(i);
        for (int i : pending) {
            if (i < 0 || i >= plan.stages.size() || completedStages[i] || runningStages.containsKey(i)) continue;
            var stage = plan.stages.get(i);
            keep.addAll(stage.consumedInputs.keySet());
            keep.addAll(stage.requiredTools);
        }
        return keep;
    }

    /**
     * 汇总未完成工序及最终目标仍需保留的原料与工具。
     * 对已启动的运行中机器仅计入尚未装入机器的剩余待投固体/流体/催化剂，对最终固体目标扣除未完工阶段即将产出的份额。
     */
    Map<ItemKey, Integer> protectedIngredients() {
        Map<ItemKey, Integer> reserved = new LinkedHashMap<>();
        Set<ItemKey> tools = new HashSet<>();
        for (var product : plan.products.entrySet()) {
            var target = product.getKey();
            int targetCount = product.getValue();
            if (targetCount <= 0) continue;
            if (!target.isFluid() && !target.isSmelteryFluid()) {
                int remPlannedOut = 0;
                for (int i = 0; i < plan.stages.size(); i++) {
                    if (completedStages[i]) continue;
                    ProductionPlan.PlannedStage s = plan.stages.get(i);
                    ItemKey out = s.recipe.primaryOutput;
                    if (out != null && (out.matches(target) || target.matches(out))) {
                        ActiveMachineRun run = runningStages.get(i);
                        int alreadyCollected = run != null ? Math.max(0, run.collectedOutput) : 0;
                        remPlannedOut = StageSupplies.add(remPlannedOut, Math.max(0, s.expectedOutputCount - alreadyCollected));
                    }
                }
                int targetHold = FluidContainerReservationPolicy.computeEffectiveTargetSolidReservation(
                        targetCount, remPlannedOut);
                if (targetHold > 0) {
                    reserved.merge(target, targetHold, StageSupplies::add);
                }
            } else {
                reserved.merge(target, targetCount, StageSupplies::add);
            }
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ActiveMachineRun run = runningStages.get(i);
            if (run != null) {
                for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), StageSupplies::add);
                    }
                }
                for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), StageSupplies::add);
                    }
                }
                for (ItemKey cat : run.catalystsToLoad) {
                    if (cat != null && tools.add(cat)) {
                        reserved.merge(cat, 1, StageSupplies::add);
                    }
                }
            } else {
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), StageSupplies::add);
                    }
                }
                for (ItemKey tool : s.requiredTools) {
                    if (tool != null && tools.add(tool)) {
                        reserved.merge(tool, 1, StageSupplies::add);
                    }
                }
            }
        }
        otherOrders.forEach((k,n) -> reserved.merge(k,n,StageSupplies::add));
        return reserved;
    }

    /** 统计整个任务要从现有库存中留出的实物，不含虚拟流体。 */
    Map<ItemKey, Integer> reservedSolidItems() {
        return solidReservationsExcluding(-1);
    }

    /** 按工序顺序结算。后续返还的桶或单元不能抵扣开工时必需的那一只。 */
    Map<ItemKey, Integer> solidReservationsExcluding(int excludeStageIdx) {
        Map<ItemKey, Integer> reserve = new LinkedHashMap<>();
        var owners = ProductionRecorder.observing() ? new ArrayList<ProductionRecorder.Hold>() : null;
        Map<ItemKey, Integer> future = new LinkedHashMap<>();
        Set<ItemKey> tools = new HashSet<>();
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            var stage = plan.stages.get(i);
            var run = runningStages.get(i);
            if (i != excludeStageIdx) {
                var inputs = run == null ? stage.consumedInputs : run.remainingItemsToLoad;
                var sorted = new ArrayList<>(inputs.entrySet());
                for (var tool : run == null ? stage.requiredTools : run.catalystsToLoad) {
                    if (tool != null && tools.add(tool)) sorted.add(Map.entry(tool, 1));
                }
                // 与实际备料使用同样的匹配顺序，防止前序产物先被通配需求占用。
                if (!future.isEmpty() && sorted.size() > 1)
                    sorted.sort(Comparator.comparingInt(input -> StageSupplies.rank(input.getKey())));
                for (var input : sorted) hold(reserve, future, input.getKey(), input.getValue(), owners, i);
            }
            // 排除本工序的需求时仍保留它对后续工序的供给。已收到的部分已经在现实库存中。
            ItemKey primary = stage.recipe.primaryOutput;
            Map<ItemKey, Integer> products = new LinkedHashMap<>();
            if (!primary.isFluid() && !primary.isSmelteryFluid()) products.put(primary, stage.expectedOutputCount);
            if (stage.recipe.outputChance >= 10000) {
                for (RecipeStep.ItemAmount extra : stage.actualExtraOutputs()) {
                    if (extra == null || extra.item == null || extra.count <= 0
                            || extra.item.isFluid() || extra.item.isSmelteryFluid()) continue;
                    products.merge(extra.item, run == null ? extra.count : run.plannedByproduct(extra.count), StageSupplies::add);
                }
            }
            for (var product : products.entrySet()) {
                var key = product.getKey();
                int received = run == null ? 0 : primary.equals(key)
                        ? run.collectedOutput : run.receivedByproducts.getOrDefault(key, 0);
                int left = product.getValue() - Math.max(0, received);
                if (left > 0) future.merge(key, left, StageSupplies::add);
            }
        }
        plan.products.forEach((key, n) -> hold(reserve, future, key, n, owners, -1));
        ProductionRecorder.observe(r -> r.reservations("SOLID_RESERVE", excludeStageIdx, reserve, owners));
        return reserve;
    }

    private static void hold(Map<ItemKey, Integer> reserve, Map<ItemKey, Integer> future, ItemKey key, int amount,
                             java.util.List<ProductionRecorder.Hold> owners, int stage) {
        if (key == null || amount <= 0 || key.isFluid() || key.isSmelteryFluid()) return;
        int produced = FluidContainerReservationPolicy.consumeMatchingReservation(future, key, amount);
        if (amount > produced) reserve.merge(key, amount - produced, StageSupplies::add);
        if (owners != null && amount > produced) owners.add(new ProductionRecorder.Hold(stage, key.canonicalKey(), amount - produced));
    }

    Map<ItemKey, Integer> globalReservationsExcluding(int excludeStageIdx) {
        Map<ItemKey, Integer> globalRes = solidReservationsExcluding(excludeStageIdx);
        otherOrders.forEach((k,n) -> {
            if (!k.isFluid() && !k.isSmelteryFluid()) globalRes.merge(k,n,StageSupplies::add);
        });
        return globalRes;
    }

    /** 箱子里已留足的物品无需随身携带。数量不足时，差额必须保留在背包里。 */
    Map<ItemKey, Integer> playerReservationsExcluding(int excludeStageIdx) {
        var globalRes = globalReservationsExcluding(excludeStageIdx);
        if (globalRes.isEmpty()) {
            ProductionRecorder.observe(r -> r.reservations("CARRIED_RESERVE", excludeStageIdx, globalRes, null));
            return globalRes;
        }
        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getStorageContentsSnapshot();
        Map<ItemKey, Integer> allChestSolid = FluidContainerReservationPolicy
                .collectAllOtherStoragesSolidStock(rawChestSnap, null);
        var local = FluidContainerReservationPolicy
                .computeLocalSolidReservationsAfterElsewhereStock(globalRes, allChestSolid);
        ProductionRecorder.observe(r -> r.reservations("CARRIED_RESERVE", excludeStageIdx, local, null));
        return local;
    }

    /**
     * 采集玩家背包实时库存快照，并从虚拟 {@code fluid:<name>} 总量中精确剔除当前必须由玩家随身背包承担锁定的实体满流体单元/水桶，
     * 既防止前道随身实体水单元被误算为自由流体，又允许在存储箱已留足实体定额时正常识别刚取出的多余流体单元。
     */
    Map<ItemKey, Integer> playerStock(Minecraft mc) {
        return playerStockForStage(mc, null);
    }

    Map<ItemKey, Integer> playerReservationsForStage(ProductionPlan.PlannedStage stage) {
        return reserveCarriedInputs(playerReservationsExcluding(-1), stage);
    }

    /** 手中一只满单元，箱内另一只。当前配方既需要实物又需要液体时，手中这只必须优先保留为实物。 */
    Map<ItemKey, Integer> reserveCarriedInputs(Map<ItemKey, Integer> local, ProductionPlan.PlannedStage stage) {
        if (stage == null) return local;
        Map<ItemKey, Integer> merged = new LinkedHashMap<>(local);
        var run = runningStages.get(stage.stageIndex);
        Map<ItemKey, Integer> mandatory = new LinkedHashMap<>();
        var inputs = run == null ? stage.consumedInputs : run.remainingItemsToLoad;
        for (var e : inputs.entrySet()) {
            ItemKey key = e.getKey();
            if (key != null && !key.isFluid() && !key.isSmelteryFluid() && e.getValue() > 0)
                mandatory.put(key, e.getValue());
        }
        for (var tool : run == null ? stage.requiredTools : run.catalystsToLoad) {
            if (tool != null && !tool.isFluid() && !tool.isSmelteryFluid())
                mandatory.merge(tool, 1, StageSupplies::add);
        }
        mandatory.forEach((key, count) -> merged.merge(key, count, Math::max));
        return merged;
    }

    Map<ItemKey, Integer> playerStockForStage(Minecraft mc, ProductionPlan.PlannedStage stage) {
        if (mc == null || mc.thePlayer == null) return new LinkedHashMap<>();
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        if (inputs != null) inputs.subtract(inv);
        Map<ItemKey, Integer> remSolidReserve = playerReservationsForStage(stage);
        if (!remSolidReserve.isEmpty() && mc.thePlayer.inventory != null) {
            for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                if (st == null || st.stackSize <= 0) continue;
                if (ToolSet1710.isUnusableForCrafting(st) || !ItemKeyAdapter.canSupplyMachineFluid(st)) continue;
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
        return excludeReservedFluids(afterEarlierOrders(StationRegistry.get().collectAvailableStock(mc.thePlayer)));
    }

    Map<ItemKey, Integer> stockAfterReturn(Minecraft mc, BlockPos3 origin) {
        return excludeReservedFluids(afterEarlierOrders(StationRegistry.get().estimateStockAt(mc.thePlayer, origin)));
    }

    private Map<ItemKey, Integer> excludeReservedFluids(Map<ItemKey, Integer> rawTotal) {
        if (inputs != null) inputs.subtract(rawTotal);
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
            if (probe != null && !ItemKeyAdapter.canSupplyMachineFluid(probe)) continue;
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
        // For a known liquid the live slot allocation protects only the required stacks.
        // Keep generic keys as a fallback for future stages and unknown input residues.
        if (targetStage != null && !targetStage.recipe.hasTankOutput()) required.include(targetStage);
        for (ActiveMachineRun run : runningStages.values()) {
            if (run != null && !run.stage.recipe.hasTankOutput()) required.include(run.stage);
        }
        if (includeUpcoming) {
            for (int index = 0; index < plan.stages.size(); index++) {
                if (!completedStages[index] && !runningStages.containsKey(index)
                        && !staged.contains(index) && plan.stages.get(index) != targetStage)
                    required.include(plan.stages.get(index));
            }
        }
        var keep = new java.util.HashSet<>(EmptyDrainContainerPolicy.computeProtectedDrainContainerKeys(required.hasFluidWork,
                ItemKeyAdapter.getUniversalFluidCellKey(), required.allowStandardCells, required.allowBuckets));
        keep.removeIf(key -> !FluidCarrierChoice.enabledKey(key));
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.returnCarrier != null) keep.add(run.returnCarrier);
            keep.addAll(run.returnCarriers);
        }
        return keep;
    }

    /** Whole stacks are moved on deposit, so exclude every slot with a positive allocation. */
    Set<Integer> drainSlots(Minecraft mc, ProductionPlan.PlannedStage target) {
        var empties = new LinkedHashMap<ItemKey, Integer>();
        for (var run : runningStages.values())
            StageSupplies.fillContainers(run).forEach((key, count) -> empties.merge(key, count, StageSupplies::add));
        if (empties.isEmpty() && staged.isEmpty() && (target == null || !target.recipe.hasTankOutput())
                && runningStages.values().stream().noneMatch(run -> run.drainSupply.pending()
                        || run.stage.recipe.hasTankOutput() || run.hasFluidReturns())) return Set.of();
        var cargo = FluidContainers.cargo(mc, playerReservationsForStage(target));
        var inventory = mc.thePlayer.inventory.mainInventory;
        for (int slot = 0; !empties.isEmpty() && slot < ProductionInventory.limit(inventory); slot++) {
            var stack = inventory[slot];
            if (stack == null || stack.stackSize <= 0) continue;
            int taken = FluidContainerReservationPolicy.consumeMatchingReservation(
                    empties, ItemKeyAdapter.fromStack(stack), ProductionInventory.usable(stack));
            if (taken > 0) cargo.reserve(slot, taken);
        }
        for (var run : runningStages.values()) {
            var demand = FluidContainers.drainDemand(run.stage, run.collectedOutput);
            if (run.borrowedMb > 0 && run.borrowedFluid != null)
                demand.merge(ItemKey.fluid(run.borrowedFluid), run.borrowedMb, StageSupplies::add);
            // 两个双向仓的余液需要分开抽取，清包时也不能合并成一只罐的容量。
            boolean resupplyCovered = false;
            if (run.hatchReturns.pending() && run.canTopUpSplitOxygen("oxygen")) {
                var bag = mc.thePlayer.inventory.mainInventory;
                // 没有原罐可续装的仓先留空罐，不能让另一个仓按优先级抢走唯一的空罐。
                var ports = new ArrayList<>(run.hatchReturns.ports());
                ports.sort(Comparator.comparing(run.partialHatchCarriers::containsKey));
                for (var port : ports) {
                    int due = run.hatchReturns.at(port).getOrDefault("oxygen", 0);
                    if (due <= 0) continue;
                    var original = run.partialHatchCarriers.get(port);
                    cargo.allocate(Map.of(ItemKey.fluid("oxygen"), due), slot ->
                            ItemKeyAdapter.isEmptyFluidContainer(bag[slot])
                                    || original != null && ItemStack.areItemStacksEqual(bag[slot], original)
                                    || run.reclaimedOxygenTank != null && ItemStack.areItemStacksEqual(bag[slot], run.reclaimedOxygenTank));
                    if (!run.drainSupply.previous() && port.equals(run.drainSupply.port())) resupplyCovered = true;
                }
            }
            if (!resupplyCovered) run.drainSupply.reserve(cargo, demand);
            cargo.allocate(demand);
        }
        for (int index : staged) {
            if (!completedStages[index] && !runningStages.containsKey(index)
                    && (target == null || target.stageIndex != index))
                cargo.allocate(FluidContainers.drainDemand(plan.stages.get(index), 0));
        }
        if (target != null && !runningStages.containsKey(target.stageIndex))
            cargo.allocate(FluidContainers.drainDemand(target, 0));
        return cargo.reserved().keySet();
    }

    private static final class DrainRequirements {
        boolean hasFluidWork;
        boolean allowStandardCells;
        boolean allowBuckets;

        void include(ProductionPlan.PlannedStage stage) {
            if (stage == null) return;
            boolean consumesFluid = FluidContainers.stageConsumesFluid(stage);
            boolean producesFluid = stage.recipe.hasTankOutput();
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
