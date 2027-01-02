package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.SchedulingSnapshot.BagSpace;
import com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import net.minecraft.client.Minecraft;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/** Counts outstanding receipts together, so two producers cannot both claim the same half-empty stack. */
final class TripCapacity {
    private final Function<ItemKey, BagSpace> space;
    private final Map<ItemKey, Integer> solids = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> fluids = new LinkedHashMap<>();
    private int otherSlots;

    TripCapacity(Function<ItemKey, BagSpace> space) {
        this.space = space;
    }

    TripCapacity copy() {
        var trial = new TripCapacity(space);
        trial.solids.putAll(solids);
        trial.fluids.putAll(fluids);
        trial.otherSlots = otherSlots;
        return trial;
    }

    static TripCapacity live(Minecraft mc) {
        Map<ItemKey, BagSpace> known = new LinkedHashMap<>();
        return new TripCapacity(key -> known.computeIfAbsent(key, item -> {
            var sample = mc == null ? null : ItemKeyAdapter.toStack(item);
            int limit = sample == null ? ProductionPlanner.estimateMaxStackSize(item) : sample.getMaxStackSize();
            int merge = sample == null ? 0 : StorageCapacity.countMergeableContainerSpaceInPlayerInv(mc, item, sample, limit);
            return new BagSpace(limit, merge);
        }));
    }

    void add(ItemKey item, long count) {
        if (count <= 0 || item.isSmelteryFluid()) return;
        var target = item.isFluid() ? fluids : solids;
        target.merge(item, (int) Math.min(Integer.MAX_VALUE, count), StageSupplies::add);
    }

    void includePrevious(Minecraft mc, PlannedStage stage) {
        if (mc == null || stage.station == null || stage.station.type != StationType.GT_SINGLEBLOCK) return;
        for (var stack : GtMachineInspector.visibleSingleblockOutputs(mc.theWorld, stage.station.getTelemetryPos())) {
            var key = ItemKeyAdapter.fromStack(stack);
            if (key == null || key.isFluid()) otherSlots++;
            else add(key, stack.stackSize);
        }
    }

    void expect(PlannedStage stage, int batches, ActiveMachineRun run) {
        if (stage == null || batches <= 0) return;
        var recipe = stage.recipe;
        int collected = run == null ? 0 : run.collectedOutput;
        long primary = Math.min(stage.expectedOutputCount, (long) recipe.primaryOutputCount * batches);
        if (recipe.primaryFluidInCells()) {
            otherSlots += (int) ((Math.max(0, primary - collected) + 63999) / 64000);
        } else {
            add(recipe.primaryOutput, primary - collected);
        }
        if (!recipe.extraOutputs.isEmpty()) {
            var extraTotals = new LinkedHashMap<ItemKey, Integer>();
            for (var extra : recipe.extraOutputs)
                extraTotals.merge(extra.item, extra.count, StageSupplies::add);
            extraTotals.forEach((item, perBatch) -> {
                int received = run == null ? 0 : item.isFluid()
                        ? run.receivedFluidExtras.getOrDefault(item.getFluidName().toLowerCase(java.util.Locale.ROOT), 0)
                        : run.receivedByproducts.getOrDefault(item, 0);
                add(item, (long) perBatch * batches - received);
            });
        }
        // In the initial input budget the tools are still in the bag. Only a confirmed load frees them.
        if (run != null) otherSlots += run.catalystsLoaded.size();
        var input = run == null ? stage.consumedInputs : run.remainingFluidsToLoad;
        for (var key : input.keySet()) if (key.isFluid() && input.get(key) > 0) otherSlots++;
    }

    boolean needsCarriers() { return !fluids.isEmpty(); }

    int slots(DrainCargo cargo) {
        long slots = otherSlots;
        for (var entry : solids.entrySet()) slots += space.apply(entry.getKey()).slots(entry.getValue());
        if (!fluids.isEmpty()) {
            int extra = cargo == null ? -1 : cargo.allocate(fluids);
            // Until a known compatible carrier is available, reserve space for each distinct fluid.
            slots += extra >= 0 ? extra : fluids.size();
        }
        return (int) Math.min(Integer.MAX_VALUE, slots);
    }

    int spare(int free, int fetched, DrainCargo cargo) {
        long reserved = Math.max(ProductionJob.MIN_FREE_SLOTS_AFTER_PREFETCH,
                (long) slots(cargo) + FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH);
        return (int) Math.max(0L, free - (long) fetched - reserved);
    }

    /**
     * Restrict the shopping list, never the job's total, machine counters or dependencies.
     * A machine can start a complete partial load and use its normal top-up path afterwards.
     * Do not divide a mix of alternative ingredients, tanks, consumable tools or chance recipes.
     */
    Map<ItemKey, Integer> firstLoad(PlannedStage stage, Map<ItemKey, Integer> bag,
                                    Map<ItemKey, Integer> required, int free) {
        if (!stage.consumedInputs.equals(required) || !divisible(stage)) return required;
        int count = loadThrough(stage, null, bag, 0, free);
        return count == stage.batches ? required : inputs(stage, null, count);
    }

    /** Already fed batches still need space until their outputs have actually been collected.
     * A top-up can only reduce the original request (which may itself be capped by the input bus). */
    Map<ItemKey, Integer> refill(ActiveMachineRun run, Map<ItemKey, Integer> bag,
                                 Map<ItemKey, Integer> request, int free) {
        var stage = run.stage;
        if (request.isEmpty() || (run.boundLine != null && run.autoFeed == null)) return request;
        if (!divisible(stage) || !stage.consumedInputs.keySet().containsAll(request.keySet())) {
            // 混合配方不能切整单，但可少带一些进料箱的主料，保留直投副料和容器。
            var feeder = run.autoFeed;
            if (feeder == null || feeder.material.isFluid() || !request.containsKey(feeder.material)) return request;
            var capped = new LinkedHashMap<>(request);
            int need = capped.remove(feeder.material);
            var trial = copy();
            capped.forEach(trial::add);
            int room = free - trial.slots(null) - FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH;
            int take = space.apply(feeder.material).fit(need, room);
            capped.put(feeder.material, Math.min(need, Math.max(feeder.perBatch, take)));
            return capped;
        }
        int fed = fed(run);
        if (fed >= stage.batches) return request;
        int count = loadThrough(stage, run, bag, fed, free);
        if (count == stage.batches) return request;
        var missing = StageSupplies.deficits(bag, inputs(stage, run, count), stage);
        var capped = new LinkedHashMap<ItemKey, Integer>();
        request.forEach((key, amount) -> {
            int take = Math.min(amount, missing.getOrDefault(key, 0));
            if (take > 0) capped.put(key, take);
        });
        return capped;
    }

    static int fed(ActiveMachineRun run) {
        return run.fullyFedBatches();
    }

    /** 下一趟取料可以被背包容量裁成零。已投齐的那一波仍可收货。 */
    static boolean outstandingWave(ActiveMachineRun run) {
        return run.boundLine == null && run.fedOutputStillDue() && divisible(run.stage);
    }

    // 例如这趟只欠 127，下一批也要同一种矿。只填满本来就要占的格子，不多占背包。
    static int roundTrip(int take, int available, int stack, int merge, int futureNeed) {
        if (stack <= 1 || take <= 0 || take % stack == 0 || futureNeed <= 0) return take;
        int extra = stack - take % stack;
        if (extra > take % stack || extra > futureNeed || extra > available - take) return take;
        int tail = Math.max(0, take - merge) % stack;
        return (take + extra <= merge || tail > 0 && tail + extra <= stack) ? take + extra : take;
    }

    /** 只计算要拿的实物。已携带的罐能原位装液，一组拆成空、满两种时才另留一格。 */
    record LoadSpace(int slots, boolean split) {
        static LoadSpace of(int amount, int unit, int stack, int merge, int inPlace, boolean fluid) {
            if (amount <= inPlace) return new LoadSpace(0, false);
            int items = 1 + (amount - inPlace - 1) / Math.max(1, unit);
            int fresh = Math.max(0, items - merge);
            return new LoadSpace(fresh == 0 ? 0 : 1 + (fresh - 1) / Math.max(1, stack),
                    fluid && stack > 1 && (items > 1 || merge > 0));
        }
    }

    /** 已开工的机器只补当前这批。未入机的余数也包括本批已经部分投过的材料。 */
    static Map<ItemKey, Integer> refillGaps(ActiveMachineRun run, Map<ItemKey, Integer> deficits) {
        var gaps = new LinkedHashMap<ItemKey, Integer>();
        if (run.outputBlockedByInventory || run.drainSupply.pending() || run.boundLine != null) return gaps;
        for (var entry : deficits.entrySet()) {
            var key = entry.getKey();
            int total = run.stage.consumedInputs.getOrDefault(key, 0);
            int left = (key.isFluid() ? run.remainingFluidsToLoad : run.remainingItemsToLoad).getOrDefault(key, 0);
            if (total <= 0 || left <= 0 || run.stage.batches <= 0 || total % run.stage.batches != 0) continue;
            int batch = total / run.stage.batches;
            int missing = 1 + (left - 1) % batch;
            gaps.put(key, Math.min(entry.getValue(), missing));
        }
        return gaps;
    }

    /** 首批直接装机只需给旧产物、实际缺料和拆分后的容器留位。 */
    int directLoadSlots(PlannedStage stage, Map<ItemKey, Integer> missing) {
        return directLoadSlots(stage, missing, Map.of());
    }

    int directLoadSlots(PlannedStage stage, Map<ItemKey, Integer> missing, Map<ItemKey, LoadSpace> known) {
        if (stage.recipe.kind != RecipeStep.Kind.GT_MACHINE || missing.isEmpty()
                || stage.recipe.inventoryOnlyContainer() != null || ProductionJob.bucketSlotGrowth(stage) > 0)
            return -1;
        int slots = slots(null);
        for (var entry : missing.entrySet()) {
            var item = entry.getKey();
            if (item.isSmelteryFluid() || item.isWaterOrConcreteBucket()
                    || !stage.consumedInputs.containsKey(item)) return -1;
            var packing = known.get(item);
            if (packing != null) slots += packing.slots() + (packing.split() ? 1 : 0);
            else if (item.isFluid()) return -1;
            else slots += space.apply(item).slots(entry.getValue());
        }
        return slots;
    }

    /** 普通工作台填格后可以把成品放回用空的材料格。只借给当前配方，不顺带预取。 */
    int craftSlots(PlannedStage stage, Map<ItemKey, Integer> missing) {
        if (!stage.recipe.isCraftingRecipe() || !stage.recipe.extraOutputs.isEmpty()
                || ProductionJob.bucketSlotGrowth(stage) > 0 || missing.isEmpty()) return -1;
        int slots = 0;
        boolean freesSlot = false;
        for (var entry : missing.entrySet()) {
            var item = entry.getKey();
            if (!stage.consumedInputs.containsKey(item) || item.isFluid() || item.isSmelteryFluid()
                    || item.isWaterOrConcreteBucket()) return -1;
            var room = space.apply(item);
            if (room.stackLimit() < 2 || room.slots(entry.getValue()) > 1) return -1;
            slots += room.slots(entry.getValue());
            if (stage.batches == 1 && room.mergeSpace() == 0
                    && entry.getValue().equals(stage.consumedInputs.get(item))) freesSlot = true;
        }
        return slots + Math.max(0, space.apply(stage.recipe.primaryOutput).slots(stage.expectedOutputCount)
                - (freesSlot ? 1 : 0));
    }

    /** 通常保留一格。确认整批能直接装机时，只为首批差额借用最后一格。 */
    static int firstBatchTopUp(int take, int wanted, int availableSlots, int stack, int merge,
                               int carried, int batch, boolean fitsDirectly) {
        int gap = batch - carried;
        if (take >= gap || availableSlots < (fitsDirectly ? 1 : 2) || stack <= 1 || gap > wanted
                || gap > (long) stack + merge) return take;
        return gap;
    }

    // 同一格既可以接一只满罐，又可以在投完后放回空罐。只有拆成两摞才另需一格。
    static int firstFluidTopUp(int wanted, int availableSlots, int unit, int stack, int carried, int batch) {
        if (availableSlots < 1 || carried >= batch || wanted <= 0 || unit <= 0) return 0;
        long needed = Math.max((long) unit, (long) batch - carried);
        int take = (int) Math.min(wanted, Math.min(needed, (long) unit * Math.max(1, stack)));
        return availableSlots == 1 ? Math.min(take, unit) : take;
    }

    static int emptyCarriers(int wanted, int free, int merge) {
        if (free < 1) return 0;
        if (free == 1) return Math.min(wanted, Math.max(1, merge));
        return wanted;
    }

    private static boolean divisible(PlannedStage stage) {
        var recipe = stage.recipe;
        if (stage.batches < 2 || recipe.kind != RecipeStep.Kind.GT_MACHINE || recipe.outputChance != 10000
                || recipe.hasChancedInputs() || recipe.producesFluid() || recipe.isTreeFarm()
                || !stage.requiredTools.isEmpty() || !recipe.controllerItems().isEmpty()
                || recipe.inventoryOnlyContainer() != null || !recipe.supplied().isEmpty()
                || stage.consumedInputs.isEmpty()) return false;
        for (var e : stage.consumedInputs.entrySet()) {
            if (e.getKey().isFluid() || e.getKey().isSmelteryFluid() || e.getKey().isWaterOrConcreteBucket()
                    || e.getValue() <= 0 || e.getValue() % stage.batches != 0) return false;
        }
        return true;
    }

    private int loadThrough(PlannedStage stage, ActiveMachineRun run, Map<ItemKey, Integer> bag, int fed, int free) {
        if (fits(stage, run, bag, stage.batches, free)) return stage.batches;
        // Harvest an outstanding wave before fetching again if even the next recipe would crowd it out.
        int lo = run != null && (long) fed * stage.recipe.primaryOutputCount > run.collectedOutput ? fed : fed + 1;
        int hi = stage.batches - 1;
        while (lo < hi) {
            int middle = lo + (hi - lo + 1) / 2;
            if (fits(stage, run, bag, middle, free)) lo = middle;
            else hi = middle - 1;
        }
        return lo;
    }

    private boolean fits(PlannedStage stage, ActiveMachineRun run, Map<ItemKey, Integer> bag, int batches, int free) {
        var trial = copy();
        trial.expect(stage, batches, run);
        StageSupplies.deficits(bag, inputs(stage, run, batches), stage).forEach(trial::add);
        return trial.slots(null) <= free - FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH;
    }

    private static Map<ItemKey, Integer> inputs(PlannedStage stage, ActiveMachineRun run, int batches) {
        Map<ItemKey, Integer> slice = new LinkedHashMap<>();
        stage.consumedInputs.forEach((key, total) -> {
            int loaded = run == null ? 0 : Math.max(0, total - run.remainingItemsToLoad.getOrDefault(key, 0));
            int needed = total / stage.batches * batches - loaded;
            if (needed > 0) slice.put(key, needed);
        });
        return slice;
    }
}
