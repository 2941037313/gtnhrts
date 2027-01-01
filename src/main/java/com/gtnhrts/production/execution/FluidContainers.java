package com.gtnhrts.production.execution;

import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.production.execution.ProductionJob.EmptyDrainContainerPolicy;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

final class FluidContainers {
    private FluidContainers() {}

    static boolean stageConsumesFluid(ProductionPlan.PlannedStage stage) {
        if (stage == null) return false;
        for (ItemKey key : stage.consumedInputs.keySet()) {
            if (key.isFluid()) return true;
        }
        return false;
    }

    static int waveDemand(ProductionPlan.PlannedStage stage, int collected) {
        long units = 0;
        if (stage.recipe.primaryFluidInTank()) units += (Math.max(0L, (long) stage.expectedOutputCount - collected) + 999) / 1000;
        for (var extra : stage.recipe.extraOutputs) {
            if (extra.item.isFluid() && extra.count > 0) units += ((long) extra.count * stage.batches + 999) / 1000;
        }
        // 每种原料可借用一个周转容器。机内残液与实际排液缺口另由现场补给处理。
        if (units == 0) units = stage.consumedInputs.keySet().stream().filter(ItemKey::isFluid).count();
        return (int) Math.min(32, units);
    }

    static int drainCellTarget(ProductionPlan.PlannedStage stage, int collectedOutput, boolean collecting) {
        if (!stage.recipe.hasTankOutput()) return stage.recipe.primaryFluidInCells() ? 0 : 2;
        long remainingMb = MachineProcessAction.OutputFluidWaitPolicy.computeRemainingStageOutputFluidMb(
                stage.recipe.primaryFluidInTank(), stage.expectedOutputCount, collectedOutput, stage.batches,
                computeStageByproductFluidPerBatchMb(stage.recipe));
        int cells = (int) ((remainingMb + 999L) / 1000L);
        return Math.max(2, Math.min(32, cells + (collecting ? 1 : 0)));
    }

    /** 只有排液才预先准备空容器。供液若来自世界储罐，选定储罐后再按实际灌装量取用空容器。 */
    static void addStartContainers(Minecraft mc, ProductionPlan.PlannedStage stage, boolean consumesUncoveredFluid,
                                   Map<ItemKey, Integer> deficits, JobReservations reservations) {
        if (!stage.recipe.hasTankOutput() && (!consumesUncoveredFluid || stage.recipe.isMachineRecipe())) return;
        if (planLargeDrain(mc, stage, 0, deficits, reservations)) return;
        int wantCells = drainCellTarget(stage, 0, false) - returningCells(mc, stage.consumedInputs);
        boolean allowStandardCells = !consumesUncoveredFluid
                && stage.recipe.hasTankOutput()
                && (isStageOutputFluidThousandMultiple(stage.recipe)
                || ("railcraft:coke_oven".equals(stage.recipe.machineId)
                    && stage.recipe.primaryFluidInTank() && stage.expectedOutputCount >= 1000));
        boolean allowBuckets = allowStandardCells && canAnyBucketAcceptStageOutputFluids(stage.recipe);
        addEmptyFluidContainerDeficits(mc, deficits, wantCells,
                allowStandardCells && acceptsStandardCell(stage.recipe), allowBuckets, reservations.reservedSolidItems());
    }

    static Map<ItemKey, Integer> drainDemand(ProductionPlan.PlannedStage stage, int collected) {
        var demand = new LinkedHashMap<ItemKey, Integer>();
        if (stage.recipe.primaryFluidInTank() && collected < stage.expectedOutputCount)
            demand.put(stage.recipe.primaryOutput, stage.expectedOutputCount - collected);
        for (var extra : stage.recipe.extraOutputs) {
            if (extra.item.isFluid() && extra.count > 0)
                demand.merge(extra.item, (int) Math.min(Integer.MAX_VALUE, (long) extra.count * stage.batches),
                        StageSupplies::add);
        }
        return demand;
    }

    static DrainCargo cargo(Minecraft mc, Map<ItemKey, Integer> reserved) {
        var cargo = new DrainCargo();
        var pending = new LinkedHashMap<>(reserved);
        var bag = mc.thePlayer.inventory.mainInventory;
        for (int slot = 0; slot < ProductionInventory.limit(bag); slot++) {
            ItemStack stack = bag[slot];
            int count = ProductionInventory.availableInStack(stack, pending);
            if (count <= 0 || !ItemKeyAdapter.canSupplyMachineFluid(stack)) continue;
            boolean bulk = ItemKeyAdapter.isBulkFluidCarrier(stack);
            if (!bulk && !ItemKeyAdapter.isEmptyFluidContainer(stack)) continue;
            cargo.add(slot, stack.stackSize, count, (key, need) -> {
                var request = ItemKeyAdapter.toFluidStack(key, need);
                if (request == null) return null;
                int fill = bulk ? TankContainerFill.bulkFillAmount(stack, request, need, false)
                        : FluidGuiHelper.simulatedFillMb(stack, request);
                return new DrainCargo.Fit(fill, FluidCarrierChoice.score(stack, fill, need));
            });
        }
        return cargo;
    }

    static int collectSpace(Minecraft mc, ActiveMachineRun run, JobReservations reservations) {
        var stage = run.stage;
        if (!stage.recipe.primaryFluidInTank() || run.hasRemainingInputsToLoad() || run.usesExternalOutput()
                || run.hasFluidReturns() || !run.catalystsLoaded.isEmpty()
                || stage.recipe.extraOutputs.stream().anyMatch(o -> !o.item.isFluid())) return -1;
        return cargo(mc, reservations.playerReservationsForStage(stage)).allocate(drainDemand(stage, run.collectedOutput));
    }

    private record Carrier(ItemStack stack, ItemKey storedKey) {}

    /** Deduct each physical carrier once, even when several outputs use the same model. */
    static boolean planLargeDrain(Minecraft mc, ProductionPlan.PlannedStage stage, int collected,
                                  Map<ItemKey, Integer> deficits, JobReservations reservations) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null || !stage.recipe.hasTankOutput()
                || "railcraft:coke_oven".equals(stage.recipe.machineId)) return false;
        var demand = drainDemand(stage, collected);
        if (demand.isEmpty()) return false;
        var available = new LinkedHashMap<Carrier, Integer>();
        var pending = new LinkedHashMap<>(reservations.playerReservationsForStage(stage));
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            int count = ProductionInventory.availableInStack(stack, pending);
            if (count > 0 && ItemKeyAdapter.canSupplyMachineFluid(stack)
                    && (ItemKeyAdapter.isBulkFluidCarrier(stack) || ItemKeyAdapter.isEmptyFluidContainer(stack)))
                available.put(new Carrier(stack, null), count);
        }
        var reserved = reservations.reservedSolidItems();
        visitStoredRefills(reserved, (carrier, count) -> available.put(carrier, count));
        // The same models compete whether carried or in storage. Simulate the actual liquid below.
        var stocks = emptyStock(reserved, false);
        stocks.forEach((key, count) -> available.put(new Carrier(ItemKeyAdapter.toStack(key), key), count));
        if (available.isEmpty()) return false;
        var fetch = new LinkedHashMap<ItemKey, Integer>();
        boolean covered = true;
        for (var entry : demand.entrySet()) {
            int need = entry.getValue();
            while (need > 0) {
                var request = ItemKeyAdapter.toFluidStack(entry.getKey(), need);
                if (request == null) return false;
                Carrier best = null;
                int unit = 0;
                long bestScore = -1;
                for (var candidate : available.entrySet()) {
                if (candidate.getValue() <= 0) continue;
                    var stack = candidate.getKey().stack();
                if (stack == null || !FluidCarrierChoice.enabled(stack)) continue;
                    boolean bulk = ItemKeyAdapter.isBulkFluidCarrier(stack);
                    int fill = bulk ? TankContainerFill.bulkFillAmount(stack, request, need, false)
                            : FluidGuiHelper.simulatedFillMb(stack, request);
                    if (fill <= 0 || !bulk && fill > need) continue;
                    long score = FluidCarrierChoice.score(stack, fill, need);
                    // 多产液时优先续装同液罐，保留空罐给其他液体。
                if (demand.size() > 1 && bulk && ItemKeyAdapter.getContainedFluid(stack) != null)
                    score = FluidCarrierChoice.ranked(stack, (1L << 36) - 1);
                    if (score > bestScore) {
                        best = candidate.getKey();
                        bestScore = score;
                        unit = fill;
                    }
                }
                if (best == null) {
                    covered = false;
                    break;
                }
                // 先按整件取。余量重新试装，定量单元未必能接最后的零头。
                int take = Math.min(available.get(best), Math.max(1, need / unit));
                available.put(best, available.get(best) - take);
                // Limit this pickup and replan later waves against actual receipts.
                if (best.storedKey() != null) fetch.merge(best.storedKey(),
                    Math.min(take, Math.min(32, best.stack().getMaxStackSize())), StageSupplies::add);
                need = (int) Math.max(0, need - (long) unit * take);
            }
        }
        fetch.forEach((key, count) -> deficits.merge(key, count, Math::max));
        return covered;
    }

    private static void visitStoredRefills(Map<ItemKey, Integer> reserved, java.util.function.ObjIntConsumer<Carrier> visit) {
        for (var chest : StationRegistry.get().getStorageContentsSnapshot().values()) {
            for (var entry : chest.entrySet()) {
                var key = entry.getKey();
                if (!key.registryId.contains("#fluid=")
                        || FluidContainerReservationPolicy.countMatchingSolidReservation(reserved, key) > 0) continue;
                ItemKeyAdapter.visitRefillableTanks(key, entry.getValue(),
                        (stack, count) -> visit.accept(new Carrier(stack, key), count));
            }
        }
    }

    private static Map<ItemKey, Integer> emptyStock(Map<ItemKey, Integer> reserved, boolean bulkOnly) {
        var stock = new LinkedHashMap<ItemKey, Integer>();
        var pending = new LinkedHashMap<>(reserved);
        for (var chest : StationRegistry.get().getStorageContentsSnapshot().values()) {
            for (var entry : chest.entrySet()) {
                var key = entry.getKey();
                if (key.isFluid() || key.isSmelteryFluid() || key.registryId.contains("#") || entry.getValue() <= 0) continue;
                var stack = ItemKeyAdapter.toStack(key);
                if (stack == null || !ItemKeyAdapter.isEmptyFluidContainer(stack)
                        || !FluidCarrierChoice.enabled(stack)) continue;
                if ((bulkOnly || ItemKeyAdapter.isDedicatedFluidComponentStack(stack))
                        && !ItemKeyAdapter.isBulkFluidCarrier(stack)) continue;
                int free = entry.getValue() - FluidContainerReservationPolicy.consumeMatchingReservation(pending, key, entry.getValue());
                if (free > 0) stock.merge(key, free, StageSupplies::add);
            }
        }
        return stock;
    }

    /** 在进料时会倒空的通用单元可以直接装产物，同一叠只在本工序尚需的量内抵扣。 */
    static int returningCells(Minecraft mc, Map<ItemKey, Integer> inputs) {
        if (mc == null || mc.thePlayer == null || inputs.isEmpty()) return 0;
        var needed = new LinkedHashMap<String, Integer>();
        inputs.forEach((key, count) -> {
            if (key.isFluid() && count > 0) needed.put(key.getFluidName(), count);
        });
        if (needed.isEmpty()) return 0;
        int cells = 0;
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (stack == null || stack.stackSize <= 0
                    || !"IC2:itemFluidCell".equals(ItemKeyAdapter.getCachedRegistryId(stack.getItem()))
                    || !FluidCarrierChoice.enabled(stack)) continue;
            var fs = ItemKeyAdapter.getContainedFluid(stack);
            if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
            String name = fs.getFluid().getName();
            int remaining = needed.getOrDefault(name, 0);
            int used = Math.min(stack.stackSize, remaining / fs.amount);
            cells += used;
            needed.put(name, remaining - used * fs.amount);
        }
        return cells;
    }

    /** 仅供原始库存估算。已扣实体预留的执行快照必须走 StageSupplies.deficits，缺少液体键时不能重新折算。 */
    static int countFluidEquivalentInInventory(Map<ItemKey, Integer> playerInv, String fluidName) {
        if (playerInv == null || fluidName == null || fluidName.isEmpty()) return 0;
        int explicitFluidTotal = 0;
        boolean sawAnyExplicitFluidKey = false;
        for (Map.Entry<ItemKey, Integer> e : playerInv.entrySet()) {
            ItemKey k = e.getKey();
            int cnt = e.getValue() != null ? e.getValue() : 0;
            if (k == null) continue;
            if (k.isFluid()) {
                sawAnyExplicitFluidKey = true;
                if (cnt > 0 && fluidName.equalsIgnoreCase(k.getFluidName())) {
                    explicitFluidTotal = StageSupplies.add(explicitFluidTotal, cnt);
                }
            }
        }
        if (sawAnyExplicitFluidKey) {
            return explicitFluidTotal;
        }
        // 仅当快照中完全不存在受管理流体标记时才作为纯物品映射做容器折算。
        int containerFallback = 0;
        for (Map.Entry<ItemKey, Integer> e : playerInv.entrySet()) {
            ItemKey k = e.getKey();
            int cnt = e.getValue() != null ? e.getValue() : 0;
            if (k == null || cnt <= 0 || k.isFluid()) continue;
            String contained = FluidContainerReservationPolicy.resolveHeadlessContainedFluidName(k);
            if (contained != null && fluidName.equalsIgnoreCase(contained)) {
                containerFallback = StageSupplies.add(containerFallback, (int) Math.min(Integer.MAX_VALUE, (long) cnt * 1000));
            }
        }
        return containerFallback;
    }

    static int countTotalEmptyUniversalCells(Minecraft mc) {
        int inInv = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
        ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
        int inChests = 0;
        if (!FluidCarrierChoice.enabledKey(ufc)) return inInv;
        for (Map<ItemKey, Integer> chest : StationRegistry.get().getStorageContentsSnapshot().values()) {
            inChests = StageSupplies.add(inChests, StorageCapacity.countMatching(chest, ufc));
        }
        return StageSupplies.add(inInv, inChests);
    }

    /** 统计玩家主背包与所有可读仓储快照中的标准空单元（{@code IC2:itemCellEmpty}）总数，供整千毫桶流体产物排液评估使用。 */
    private static final ItemKey EMPTY_CELL = ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell");

    static boolean acceptsStandardCell(RecipeStep recipe) {
        if (!recipe.primaryFluidInTank()) return true;
        FluidStack fluid = FluidRegistry.getFluidStack(recipe.primaryOutput.getFluidName(), 1000);
        return FluidCarrierChoice.enabledKey(EMPTY_CELL)
                && FluidGuiHelper.canContainerAcceptFluid(ItemKeyAdapter.toStack(EMPTY_CELL), fluid);
    }

    /** 调度只估算能否带容器去收货。实际可装量由打开后的液槽决定，可能超过订单尾数。 */
    record DrainSupply(int small, int large) {
        int total() { return StageSupplies.add(small, large); }
    }

    static DrainSupply usableDrainContainers(Minecraft mc, ItemKey output, Map<ItemKey, Integer> reserved) {
        FluidStack fluid = ItemKeyAdapter.toFluidStack(output, 1000);
        if (fluid == null) return new DrainSupply(0, 0);
        var bulk = new LinkedHashMap<ItemKey, Integer>();
        Map<ItemKey, Integer> counts = new LinkedHashMap<>();
        if (mc != null && mc.thePlayer != null) {
            for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                if (st == null || st.stackSize <= 0 || !ItemKeyAdapter.canSupplyMachineFluid(st)) continue;
                boolean large = ItemKeyAdapter.isBulkFluidCarrier(st);
                if (large ? TankContainerFill.bulkFillAmount(st, fluid, 1000, false) <= 0
                        : !FluidGuiHelper.canContainerAcceptFluid(st, fluid)) continue;
                ItemKey key = ItemKeyAdapter.fromStack(st);
                if (key != null) (large ? bulk : counts).merge(key, st.stackSize, Integer::sum);
            }
        }
        visitStoredRefills(reserved, (carrier, count) -> {
            if (FluidCarrierChoice.enabled(carrier.stack())
                    && TankContainerFill.bulkFillAmount(carrier.stack(), fluid, 1000, false) > 0)
                bulk.merge(carrier.storedKey(), count, StageSupplies::add);
        });
        for (var entry : emptyStock(Map.of(), false).entrySet()) {
            var stack = ItemKeyAdapter.toStack(entry.getKey());
            boolean large = ItemKeyAdapter.isBulkFluidCarrier(stack);
            if (large ? TankContainerFill.bulkFillAmount(stack, fluid, 1000, false) > 0
                    : FluidGuiHelper.canContainerAcceptFluid(stack, fluid))
                (large ? bulk : counts).merge(entry.getKey(), entry.getValue(), StageSupplies::add);
        }
        return new DrainSupply(usableCount(counts, reserved), usableCount(bulk, reserved));
    }

    static int usableCount(Map<ItemKey, Integer> counts, Map<ItemKey, Integer> reserved) {
        int usable = 0;
        var pending = reserved == null ? null : new LinkedHashMap<>(reserved);
        for (Map.Entry<ItemKey, Integer> entry : counts.entrySet()) {
            int held = FluidContainerReservationPolicy.consumeMatchingReservation(pending, entry.getKey(), entry.getValue());
            usable = StageSupplies.add(usable, entry.getValue() - held);
        }
        return usable;
    }

    static int waterCarryRequirement(ProductionPlan.PlannedStage stage, ItemKey key,
                                      int remaining, ActiveMachineRun run) {
        if (!stage.recipe.isMachineRecipe() || !"water".equals(key.getFluidName())) return remaining;
        // 先按本轮扣除已携带的水，再挑箱子；同一基地可同时用桶和单元储水。
        return Math.min(remaining, Math.max(1000 * ProductionPlanner.BUCKETS_PER_WAVE,
                StorageCapacity.computeSingleBatchMinForKey(stage, run, key, 1000)));
    }

    /**
     * 检查玩家主背包是否已持有可用于从目标独立流体储罐或 GT 超级缸取液的兼容空流体容器。
     * 使用与实际取液相同的储罐交互和目标液体判断。
     */
    static boolean hasCompatibleEmptyFluidContainerInPlayerInv(Minecraft mc,
            FluidStack fluid, boolean standaloneTank) {
        return hasCompatibleEmptyFluidContainerInPlayerInv(mc, fluid, standaloneTank, 0, null);
    }

    static boolean hasCompatibleEmptyFluidContainerInPlayerInv(Minecraft mc, FluidStack fluid,
            boolean standaloneTank, int need, Map<ItemKey, Integer> reserved) {
        return carryVolume(mc, fluid, standaloneTank, need, reserved) > 0;
    }

    /** 一只空单元只能装一份。按实际可灌装升数合计，扣掉其它工序已预留的实体。 */
    static int carryVolume(Minecraft mc, FluidStack fluid, boolean standaloneTank, int need,
                           Map<ItemKey, Integer> reserved) {
        var source = standaloneTank ? TankContainerFill.Source.STANDALONE : TankContainerFill.Source.GUI;
        return carried(mc, fluid, source, Math.max(1, need), reserved).volume();
    }

    record Carried(int volume, long score, boolean refill, int inPlace) {}

    static Carried carried(Minecraft mc, FluidStack fluid, TankContainerFill.Source source, int need,
                           Map<ItemKey, Integer> reserved) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return new Carried(0, -1, false, 0);
        long best = -1;
        var pending = reserved == null ? null : new LinkedHashMap<>(reserved);
        long volume = 0;
        int inPlace = 0;
        boolean refill = false;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            int count = ProductionInventory.availableInStack(st, pending);
            if (count <= 0 || !FluidCarrierChoice.enabled(st)) continue;
            int fill = TankContainerFill.bulkFillAmount(st, fluid, need, source);
            if (fill > 0 && !ItemKeyAdapter.isEmptyFluidContainer(st)) {
                refill = true;
            }
            if (fill <= 0 && TankContainerFill.check(st, fluid, source, filled -> true) != TankContainerFill.UNAVAILABLE)
                fill = FluidGuiHelper.simulatedFillMb(st, fluid);
            if (st.stackSize == 1 && fill > 0 && ItemKeyAdapter.isBulkFluidCarrier(st))
                inPlace = Math.max(inPlace, fill);
            volume += (long) count * fill;
            best = Math.max(best, FluidCarrierChoice.score(st, fill, need));
        }
        return new Carried((int) Math.min(Integer.MAX_VALUE, volume), best, refill, inPlace);
    }

    /**
     * 当玩家前往独立流体储罐或 GT 超级缸取液但随身缺少兼容空容器时，
     * 从存有空流体单元或空桶的最近仓储中先行预取空容器，并把 {@code nextTargetHint} 指向该储罐以实现无缝折返取液。
     */
    static StorageFetchAction tryBuildEmptyContainerPreFetchForTank(Minecraft mc,
            Map<BlockPos3, Map<ItemKey, Integer>> chestSnap,
            Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap,
            Map<ItemKey, Integer> globalSolidReserve,
            BlockPos3 playerFeet,
            BlockPos3 tankPos,
            int tankFluidNeedMb,
            FluidStack fluid, TankContainerFill.Source source, Carried carried) {
        return prefetchEmpty(mc, chestSnap, rawChestSnap, globalSolidReserve, playerFeet, tankPos, tankFluidNeedMb,
                fluid, source, null, carried);
    }

    /** 原生 ME 流体和流体抽屉都不自带容器。只预取能实际装液的空容器，保留实物预留和可达规则。 */
    static StorageFetchAction prefetchForNativeFluid(Minecraft mc, Map<BlockPos3, Map<ItemKey, Integer>> chestSnap,
            Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap, Map<ItemKey, Integer> globalReserve,
            Map<ItemKey, Integer> playerReserve, BlockPos3 feet, BlockPos3 pos, Map<ItemKey, Integer> deficits,
            Map<ItemKey, Integer> inPlaceFills, java.util.function.Supplier<MultiblockBatch> batch) {
        var nativeStock = StationRegistry.get().ae2Fluids(pos);
        var tanks = WorldStation.isZeroWalkVirtualStorage(pos) || mc.theWorld == null ? null
                : FunctionalDrawer.tanks(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z));
        if (nativeStock.isEmpty() && tanks == null) return null;
        var group = batch.get();
        for (var deficit : deficits.entrySet()) {
            ItemKey key = deficit.getKey();
            if (key == null || !key.isFluid() || deficit.getValue() == null || deficit.getValue() <= 0) continue;
            int requested = group == null ? deficit.getValue() : Math.min(deficit.getValue(), group.portion(key));
            int available = StorageCapacity.countMatching(chestSnap.get(pos), key);
            if (requested <= 0 || available <= 0) continue;
            long nativeAmount = tanks == null ? nativeStock.getOrDefault(key, 0L) : available;
            if (nativeAmount <= 0 || available - nativeAmount >= requested) continue;
            int need = (int) Math.min(requested, nativeAmount);
            FluidStack request = ItemKeyAdapter.toFluidStack(key, need);
            if (request == null) continue;
            Function<ItemStack, UnifiedStorageBridge.FluidExchange> preview = stack -> {
                if (tanks == null) return UnifiedStorageBridge.ae2FluidExchange(stack, request);
                for (var tank : tanks.slots()) {
                    if (!key.equals(tank.key()) || tank.amount() <= 0) continue;
                    var exchange = tanks.withdrawal(tank, stack, need);
                    if (exchange != null) return exchange;
                }
                return null;
            };
            var pending = playerReserve == null ? null : new LinkedHashMap<>(playerReserve);
            long carrying = 0, score = -1;
            int inPlace = 0;
            boolean refill = false;
            for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                int count = ProductionInventory.availableInStack(stack, pending);
                if (count <= 0 || !FluidCarrierChoice.enabled(stack)) continue;
                var exchange = preview.apply(stack);
                if (exchange == null) continue;
                if (!ItemKeyAdapter.isEmptyFluidContainer(stack)) refill = true;
                if (tanks == null && stack.stackSize == 1 && ItemKeyAdapter.isBulkFluidCarrier(stack))
                    inPlace = Math.max(inPlace, exchange.amount());
                carrying += (long) count * exchange.amount();
                score = Math.max(score, FluidCarrierChoice.score(stack, exchange.amount(), need));
            }
            // One empty tank might match several ME fluids. Only credit the first refill before resampling.
            if (inPlace > 0 && inPlaceFills.isEmpty()) inPlaceFills.put(key, inPlace);
            var prefetch = prefetchEmpty(mc, chestSnap, rawChestSnap, globalReserve, feet, pos, need,
                    request, TankContainerFill.Source.GUI, preview, new Carried((int) Math.min(need, carrying), score, refill, inPlace));
            if (prefetch != null) return prefetch;
        }
        return null;
    }

    private static StorageFetchAction prefetchEmpty(Minecraft mc, Map<BlockPos3, Map<ItemKey, Integer>> chestSnap,
            Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap, Map<ItemKey, Integer> globalSolidReserve,
            BlockPos3 playerFeet, BlockPos3 tankPos, int tankFluidNeedMb, FluidStack fluid,
            TankContainerFill.Source source, Function<ItemStack, UnifiedStorageBridge.FluidExchange> preview, Carried carried) {
        if (chestSnap == null || chestSnap.isEmpty() || tankFluidNeedMb <= 0) return null;
        BlockPos3 bestChest = null;
        ItemKey bestEmptyKey = null;
        int bestTake = 0;
        boolean bestStackable = false;
        long bestScore = -1;
        double bestDistSq = Double.MAX_VALUE;

        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> ce : chestSnap.entrySet()) {
            BlockPos3 cPos = ce.getKey();
            Map<ItemKey, Integer> stock = ce.getValue();
            if (cPos == null || preview == null && cPos.equals(tankPos) || stock == null || stock.isEmpty()) continue;
            double distSq = WorldStation.effectiveStorageDistSq(cPos, playerFeet);
            Map<ItemKey, Integer> localReserve = null;
            for (Map.Entry<ItemKey, Integer> se : stock.entrySet()) {
                ItemKey ck = se.getKey();
                int avail = se.getValue() != null ? se.getValue() : 0;
                if (ck == null || avail <= 0 || ck.isFluid() || ck.isSmelteryFluid()) continue;
                if (ck.registryId.contains("#fluid=")) continue;
                if (FluidContainerReservationPolicy.countMatchingSolidReservation(globalSolidReserve, ck) > 0) {
                    if (localReserve == null) localReserve = FluidContainerReservationPolicy
                            .computeLocalChestSolidReservations(rawChestSnap, cPos, globalSolidReserve);
                    // 独立储罐本次只需找一种空容器，不能把整种材料的所有余量都视为已占用。
                    avail -= FluidContainerReservationPolicy.countMatchingSolidReservation(localReserve, ck);
                    if (avail <= 0) continue;
                }
                ItemStack probe = ItemKeyAdapter.toStack(ck);
                if (probe == null || probe.getItem() == null || !FluidCarrierChoice.enabled(probe)) continue;
                int fill;
                if (preview != null) {
                    var exchange = preview.apply(probe);
                    if (exchange == null) continue;
                    fill = exchange.amount();
                } else {
                    fill = TankContainerFill.bulkFillAmount(probe, fluid, tankFluidNeedMb, source);
                    if (fill == 0 && TankContainerFill.check(probe, fluid, source, filled -> true) == TankContainerFill.UNAVAILABLE) continue;
                }
                boolean stackable = probe.getMaxStackSize() > 1;
                int unit = fill > 0 ? fill : FluidGuiHelper.simulatedFillMb(probe, fluid);
                if (unit <= 0) continue;
                long score = FluidCarrierChoice.score(probe, unit, tankFluidNeedMb);
                // 先用随身同液大罐取一轮。仍有缺口时再按余量准备单元，保留玩家指定的容器偏好。
                if ((carried.refill() || carried.inPlace() > 0) && score <= carried.score()) continue;
                int shortage = tankFluidNeedMb - carried.volume();
                if (shortage <= 0 && (score <= carried.score()
                        || !FluidCarrierChoice.preferred(probe) && unit <= 1000)) continue;
                int want = carrierCount(shortage > 0 ? shortage : tankFluidNeedMb, unit, avail, probe.getMaxStackSize());
                boolean better = bestChest == null || score > bestScore || (score == bestScore && ((stackable && !bestStackable)
                        || (stackable == bestStackable && distSq < bestDistSq - 1.0E-6D)));
                if (better) {
                    bestChest = cPos;
                    bestEmptyKey = ck;
                    bestTake = want;
                    bestStackable = stackable;
                    bestDistSq = distSq;
                    bestScore = score;
                }
            }
        }
        if (bestChest == null || bestEmptyKey == null || bestTake <= 0) {
            return null;
        }
        Map<ItemKey, Integer> localReserve = FluidContainerReservationPolicy
                .computeLocalChestSolidReservations(rawChestSnap, bestChest, globalSolidReserve);
        int free = ProductionInventory.freeSlots(mc);
        if (free <= 1) {
            var container = ItemKeyAdapter.toStack(bestEmptyKey);
            int merge = container == null ? 0 : StorageCapacity.countMergeableContainerSpaceInPlayerInv(
                    mc, bestEmptyKey, container, container.getMaxStackSize());
            bestTake = TripCapacity.emptyCarriers(bestTake, free, merge);
            if (bestTake <= 0) return null;
        }
        return new StorageFetchAction(bestChest, Collections.singletonMap(bestEmptyKey, bestTake), tankPos)
                .withReservedSolidItems(localReserve);
    }

    /** 一次最多预取一叠，用实际可装的升数向上取整。 */
    static int carrierCount(int need, int unit, int stock, int maxStack) {
        if (need <= 0 || unit <= 0 || stock <= 0) return 0;
        return Math.min(stock, Math.min(Math.max(1, maxStack), 1 + (need - 1) / unit));
    }

    /** 计算配方单批次产出的所有副产物流体（{@code extraOutputs}）总毫桶数。 */
    private static int computeStageByproductFluidPerBatchMb(RecipeStep recipe) {
        if (recipe == null || recipe.extraOutputs == null) return 0;
        int sum = 0;
        for (RecipeStep.ItemAmount ex : recipe.extraOutputs) {
            if (ex != null && ex.item != null && ex.item.isFluid() && ex.count > 0) {
                sum = StageSupplies.add(sum, ex.count);
            }
        }
        return sum;
    }

    /** 判断配方产出的主流体与全部副产物流体单批产量是否均为 {@code 1000 mB} 的整数倍（决定能否使用标准空单元或空桶排液）。 */
    static boolean isStageOutputFluidThousandMultiple(RecipeStep recipe) {
        if (recipe == null) return false;
        if (recipe.primaryFluidInTank()) {
            if (recipe.primaryOutputCount <= 0 || (recipe.primaryOutputCount % 1000 != 0)) {
                return false;
            }
        }
        if (recipe.extraOutputs != null) {
            for (RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                if (ex != null && ex.item != null && ex.item.isFluid() && ex.count > 0) {
                    if (ex.count % 1000 != 0) {
                        return false;
                    }
                }
            }
        }
        return recipe.hasTankOutput();
    }

    /** 统计所有可读仓储站点中当前已记录的指定物品 {@code wanted} 库存总数。 */
    private static int countTotalStoredInReadableStorages(ItemKey wanted) {
        if (wanted == null) return 0;
        int total = 0;
        for (var stock : StationRegistry.get().getStorageContentsSnapshot().values()) {
            total = StageSupplies.add(total, StorageCapacity.countMatching(stock, wanted));
        }
        return total;
    }

    /**
     * 按“通用流体单元（UFC） -> 标准空单元（{@code IC2:itemCellEmpty}） -> 安全封顶限额内的铁桶/粘土桶”优先级分层补充空排液容器缺口。
     */
    static void addEmptyFluidContainerDeficits(Minecraft mc, Map<ItemKey, Integer> deficits,
                                                       int wantCells, boolean allowStandardCells,
                                                       boolean allowStandardBuckets, Map<ItemKey, Integer> reserved) {
        int emptyPartial = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
        if (emptyPartial >= wantCells) {
            return;
        }
        int remainingNeed = wantCells - emptyPartial;
        ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
        int ufcInStorage = FluidCarrierChoice.enabledKey(ufc) ? countTotalStoredInReadableStorages(ufc) : 0;
        if (ufcInStorage > 0) {
            int pullUfc = Math.min(remainingNeed, ufcInStorage);
            deficits.putIfAbsent(ufc, pullUfc);
            remainingNeed -= pullUfc;
            if (remainingNeed <= 0) {
                return;
            }
        }
        if (allowStandardCells && FluidCarrierChoice.enabledKey(EMPTY_CELL)) {
            ItemKey stdEmptyCell = EMPTY_CELL;
            int haveStdInInv = 0;
            if (mc != null && mc.thePlayer != null) {
                for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                    if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, stdEmptyCell)) {
                        haveStdInInv += st.stackSize;
                    }
                }
            }
            remainingNeed = Math.max(0, remainingNeed - haveStdInInv);
            if (remainingNeed <= 0) {
                return;
            }
            int stdInStorage = countTotalStoredInReadableStorages(stdEmptyCell);
            if (stdInStorage > 0) {
                int pullStd = Math.min(remainingNeed, stdInStorage);
                deficits.putIfAbsent(stdEmptyCell, pullStd);
                remainingNeed -= pullStd;
                if (remainingNeed <= 0) {
                    return;
                }
            }
        }
        if (remainingNeed == wantCells && (!allowStandardBuckets
                || FluidGuiHelper.countEmptyBucketOrFluidContainersInInventory(mc) == 0
                && countTotalStoredInReadableStorages(ItemKey.of("minecraft:bucket")) == 0
                && countTotalStoredInReadableStorages(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired")) == 0)) {
            var pending = new LinkedHashMap<>(reserved);
            if (mc != null && mc.thePlayer != null) {
                for (var item : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                    if (ItemKeyAdapter.isBulkFluidCarrier(item) && ItemKeyAdapter.isEmptyFluidContainer(item)
                            && FluidCarrierChoice.enabled(item)
                            && ProductionInventory.availableInStack(item, pending) > 0) return;
                }
            }
            emptyStock(pending, true).keySet().stream().max(java.util.Comparator.comparingLong(key -> {
                var stack = ItemKeyAdapter.toStack(key);
                return FluidCarrierChoice.score(stack, ItemKeyAdapter.getContainerCapacity(stack), 1000);
            })).ifPresent(key -> deficits.putIfAbsent(key, 1));
            return;
        }
        if (!allowStandardBuckets) return;
        int freeSlots = ProductionInventory.freeSlots(mc);
        int emptyAny = FluidGuiHelper.countEmptyBucketOrFluidContainersInInventory(mc);
        if (emptyAny >= wantCells) {
            return;
        }
        int rawNeed = Math.min(remainingNeed, wantCells - emptyAny);
        int need = EmptyDrainContainerPolicy.computeSafeBucketDrainCap(rawNeed, freeSlots, true);
        if (need <= 0) {
            return;
        }
        ItemKey ironBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
        ItemKey clayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");
        if (FluidCarrierChoice.enabledKey(ironBucket) && !StationRegistry.get().findStoragesContaining(ironBucket).isEmpty()) {
            deficits.putIfAbsent(ironBucket, need);
        } else if (FluidCarrierChoice.enabledKey(clayBucket) && !StationRegistry.get().findStoragesContaining(clayBucket).isEmpty()) {
            deficits.putIfAbsent(clayBucket, need);
        }
    }

    /** 校验原版空铁桶或烧制粘土桶是否至少能合法盛装该配方产出的某一种整桶流体（排除水银、氟气等无桶装形态的 GT 化工流体）。 */
    static boolean canAnyBucketAcceptStageOutputFluids(RecipeStep recipe) {
        if (recipe == null) return false;
        ItemStack ironProbe = ItemKeyAdapter.toStack(ItemKey.of("minecraft:bucket", 0, "Bucket"));
        ItemStack clayProbe = ItemKeyAdapter.toStack(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket"));
        if (ironProbe == null && clayProbe == null) {
            return false;
        }
        if (recipe.primaryFluidInTank()) {
            if (canEitherBucketFillFluidName(ironProbe, clayProbe, recipe.primaryOutput.getFluidName())) {
                return true;
            }
        }
        if (recipe.extraOutputs != null) {
            for (RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                if (ex != null && ex.item != null && ex.item.isFluid() && ex.count >= 1000) {
                    if (canEitherBucketFillFluidName(ironProbe, clayProbe, ex.item.getFluidName())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 检测原版空铁桶或烧制粘土桶原型是否支持装填 {@code 1000 mB} 的指定注册名流体。 */
    private static boolean canEitherBucketFillFluidName(ItemStack ironProbe, ItemStack clayProbe, String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        Fluid fl = FluidRegistry.getFluid(fluidName);
        if (fl == null) return false;
        FluidStack fs = new FluidStack(fl, 1000);
        return (ironProbe != null && FluidGuiHelper.canContainerAcceptFluid(ironProbe, fs))
                || (clayProbe != null && FluidGuiHelper.canContainerAcceptFluid(clayProbe, fs));
    }
}
