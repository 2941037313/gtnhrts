package com.gtnhrts.production.execution;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.MachineInputCheck;
import com.gtnhrts.production.execution.actions.OpeningInventory;
import com.gtnhrts.production.lines.AdaptiveHarvestTracker;
import com.gtnhrts.production.lines.MachineIoProgress;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.VirtualMachineShadow;
import com.gtnhrts.production.lines.VirtualMachineShadowManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.SolidifierCycle;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.MachineTimingModel;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.WorkshopObservations;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 玩家装填输入后离开去并行处理其他站点时，正在世界中异步运行的单方块机器或多方块工序的实时运行状态。
 */
public final class ActiveMachineRun {
    public final ProductionPlan.PlannedStage stage;
    /** 动态分配的兼容世界工作站（可能是第 2/3 台空闲的同类型机器，用于并行负载均衡！）。 */
    public final WorldStation assignedStation;
    public final Map<ItemKey, Integer> remainingItemsToLoad = new LinkedHashMap<>();
    /** Survives the handoff from loading to a later collection visit on the same machine. */
    public final MachineInputCheck inputCheck = new MachineInputCheck();
    public final Map<ItemKey, Integer> remainingFluidsToLoad = new LinkedHashMap<>();
    public final List<ItemKey> catalystsToLoad = new ArrayList<>();
    public final List<ItemKey> catalystsLoaded = new ArrayList<>();
    // 投料和收料是不同的动作，模具位置必须跟着工序保存。
    public final Map<ItemKey, BlockPos3> catalystBuses = new LinkedHashMap<>();
    private boolean initialSolidsChecked;

    /** Both ends of the player's transfer were observed in the original machine window. */
    boolean manualInput(BlockPos3 port, ItemKey key, int moved, int present) {
        var remaining = key.isFluid() ? remainingFluidsToLoad : remainingItemsToLoad;
        int need = remaining.getOrDefault(key, 0);
        int quota = parallel == null ? need : parallel.limit(port, key, need);
        if (moved <= 0 || quota <= 0 || present < moved || interruptedTransfer != null || outputDrainReceipt != null
                || boundLine != null || checkingOldOutputs || isComplete()) return false;
        if (key.isFluid()) {
            if (isMultiblock()) initialHatchFluids.computeIfAbsent(port, ignored -> new LinkedHashMap<>())
                    .putIfAbsent(key.getFluidName().toLowerCase(java.util.Locale.ROOT), present - moved);
            confirmFluidInput(port, key, moved, null);
        } else {
            initialSolidsChecked = true;
            int credited = Math.min(moved, quota);
            remaining.put(key, TransferBalance.remaining(need, credited));
            if (parallel != null) parallel.accepted(port, key, credited);
            if (isMultiblock()) loadedBusItems.computeIfAbsent(port, ignored -> new LinkedHashMap<>()).put(key, present);
            awaitingBusSupply = false;
        }
        creditedInputs = true;
        clearSatisfiedRequests();
        if (!hasRemainingInputsToLoad()) loadedOnce = true;
        beginHudObservation(System.currentTimeMillis());
        return true;
    }

    /** 首次装机才扣减已有原料。补投、暂停恢复和重新开窗都沿用同一本账。 */
    public boolean creditInitialSolids(Map<ItemKey, Integer> present) {
        if (initialSolidsChecked || loadedOnce || usesExternalInput()) return false;
        initialSolidsChecked = true;
        boolean credited = false;
        for (var entry : remainingItemsToLoad.entrySet()) {
            int count = Math.min(entry.getValue(), present.getOrDefault(entry.getKey(), 0));
            if (count <= 0) continue;
            entry.setValue(entry.getValue() - count);
            credited = true;
        }
        creditedInputs = credited;
        return credited;
    }

    /** 投料前用实际手里的物品查询熔炉。GT 熔炉会把烧炼产物做一次矿辞统一。 */
    public String smeltingMismatch(ItemStack input) {
        RecipeStep recipe = stage.recipe;
        if (recipe.kind != RecipeStep.Kind.SMELTING && !"gt.recipe.furnace".equals(recipe.machineId)) return null;
        ItemStack result = assignedStation.type == StationType.VANILLA_FURNACE
                ? FurnaceRecipes.smelting().getSmeltingResult(input)
                : gregtech.api.util.GTModHandler.getSmeltingOutput(input, false, null);
        if (result != null && result.stackSize == recipe.primaryOutputCount
                && ItemKeyAdapter.stackMatches(result, recipe.primaryOutput)) return null;
        String actual = result == null ? RtsI18n.zhEn("无产物", "nothing")
                : result.getDisplayName() + " ×" + result.stackSize;
        return RtsI18n.zhEnf("%s 中的 %s 会烧出 %s，配方要求 %s ×%d，已停止投料",
                "%s smelts %s into %s. Expected %s ×%d. Loading stopped.",
                assignedStation.displayName, input.getDisplayName(), actual,
                recipe.primaryOutput.displayName, recipe.primaryOutputCount);
    }

    public int collectedOutput;
    private int outputBagBefore = -1;
    private long receivedBefore, loadedBefore;
    private ItemMovements.Order outputOrder;

    private long downstreamLoads() {
        return outputOrder == null ? ItemMovements.loadedTotal(stage.recipe.primaryOutput)
                : outputOrder.downstreamLoads(stage.stageIndex, stage.recipe.primaryOutput);
    }

    /** A fallback for auto-output machines. Only a gain since this load can satisfy the order. */
    public void rememberOutputBag(int count) {
        if (outputBagBefore >= 0 || loadedOnce || collectedOutput != 0 || boundLine != null || parallel != null) return;
        outputBagBefore = count;
        receivedBefore = ItemMovements.receivedTotal(stage.recipe.primaryOutput);
        outputOrder = ItemMovements.activeOrder();
        loadedBefore = downstreamLoads();
    }

    public int unrecordedOutput(int count) {
        if (outputBagBefore < 0 || !loadedOnce || !(everSawActivity || sawActive) || hasRemainingInputsToLoad()) return 0;
        long known = ItemMovements.receivedTotal(stage.recipe.primaryOutput) - receivedBefore;
        // 下游已确认投走的量要加回来，原有库存和其他来源的收货仍各自扣除。
        long used = downstreamLoads() - loadedBefore;
        if (known < 0 || used < 0) return 0;
        long gain = TransferBalance.unrecorded((long) count - outputBagBefore + used, known, collectedOutput - forwardedOutput);
        return (int) Math.max(0, Math.min(gain, expectedHarvest() - collectedOutput));
    }
    /** 暂停会销毁当前动作，已经排出但未到包的主产物继续由原工序核账。 */
    public MachineProcessAction.OutputDrainReceipt outputDrainReceipt;
    public MachineProcessAction.InterruptedTransfer interruptedTransfer;
    /** Only confirmed deposits to the physical input bus, shared by all visits to this stage. */
    public final Map<BlockPos3, Map<ItemKey, Integer>> loadedBusItems = new LinkedHashMap<>();
    private long retryBatches;

    void recordRetryBatches(int additional) {
        if (additional <= 0) throw new IllegalArgumentException("Invalid retry batch count");
        retryBatches = Math.min(Integer.MAX_VALUE, retryBatches + additional);
    }

    public int maximumOutput(int perBatch) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, (long) stage.batches + retryBatches + extraFluidBatches)
                * Math.max(0, perBatch));
    }
    public boolean outputBlockedByInventory;
    public boolean awaitingBusSupply;
    /** 到达机器后才发现随身短缺，沿用同一台机器和已确认的投料进度回库补取。 */
    public ItemKey missingCarriedInput;

    public boolean waitingForInput() {
        if (missingCarriedInput == null || isComplete()) return false;
        var remaining = missingCarriedInput.isFluid() ? remainingFluidsToLoad : remainingItemsToLoad;
        return remaining.getOrDefault(missingCarriedInput, 0) > 0;
    }

    /** 只在下一批确实缺液时要货。还在加工或等槽位腾空时继续收货。 */
    public void requestFluidIfShort(ItemKey key, boolean active) {
        if (active || lastFluidLoadStoppedByTankFull || boundLine != null || !directInput(key)
                || stage.recipe.piped(key.getFluidName()) || isComplete()) return;
        int total = stage.consumedInputs.getOrDefault(key, 0);
        int left = remainingFluidsToLoad.getOrDefault(key, 0);
        long next = 1L + collectedOutput / Math.max(1, primaryPerBatch());
        if (left > 0 && (long) (total - left) * stage.batches < next * total) missingCarriedInput = key;
    }

    public final Map<BlockPos3, String> lastInputBusContents = new LinkedHashMap<>();
    public final Map<BlockPos3, String> lastOutputBusContents = new LinkedHashMap<>();
    // 仅解释最近一次读窗，不作为实收，也不把几个共用口的数字累加。
    private final Map<BlockPos3, Integer> lastPrimary = new LinkedHashMap<>();

    public void observePrimary(BlockPos3 port, int amount) {
        if (amount > 0) lastPrimary.put(port, amount);
        else lastPrimary.remove(port);
    }

    public void collectedAt(BlockPos3 port, int amount) {
        lastPrimary.computeIfPresent(port, (key, old) -> old > amount ? old - amount : null);
    }

    public boolean outstandingAt(BlockPos3 port) {
        return lastPrimary.containsKey(port) && !isComplete();
    }

    /** 一次空提示不能抹掉窗口里还没领走的货。完整的槽位复读可以更新位置，但不能增加实收。 */
    public boolean skipEmptyOutlet(BlockPos3 port, WorkshopObservations.Contents stock) {
        if (stock == null || !stock.complete() || !stock.entries().isEmpty()) return false;
        if (outstandingAt(port)) {
            if (!"MTEGUI".equals(stock.source()) && !"LOCAL".equals(stock.source())) return false;
            observePrimary(port, 0);
        }
        return true;
    }

    public String pendingOutputHint() {
        int seen = visibleOutput(System.currentTimeMillis());
        if (seen == 0 && lastPrimary.isEmpty()) return "";
        boolean fresh = seen > 0;
        if (!fresh) seen = lastPrimary.values().iterator().next();
        return (fresh ? "出口可见 " : "上次检查出口看到 ") + stage.recipe.primaryOutput.displayName + " ×" + seen
                + (stage.recipe.primaryOutput.isFluid() ? " L" : "") + "，本单还差 "
                + Math.max(0, expectedHarvest() - collectedOutput) + "，请核对出口和接收容器";
    }

    public boolean hasDirectSolidsToLoad() {
        return remainingItemsToLoad.entrySet().stream().anyMatch(e -> e.getValue() > 0 && directInput(e.getKey()));
    }

    public boolean requestBusSupply(boolean active, boolean carried) {
        awaitingBusSupply = !active && !carried && !isComplete() && !waitingForFirstOutput()
                && hasDirectSolidsToLoad() && !TripCapacity.outstandingWave(this);
        if (awaitingBusSupply) emptyCollectVisits = 0;
        return awaitingBusSupply;
    }

    public void recordSolidByproduct(ItemKey key, int received) {
        if (received <= 0) return;
        receivedByproducts.merge(key, received, Math::addExact);
        emptyCollectVisits = 0;
        everSawActivity = true;
    }

    public String busDiagnostic() {
        // 只输出物品 ID 和数量，避免把 Map 的大括号与物品 ID 组合成类似 NBT 的原始文本。
        return " remainingItemsToLoad=" + ProductionSnapshot.amounts(remainingItemsToLoad).entrySet()
                + " remainingFluidsToLoad=" + ProductionSnapshot.amounts(remainingFluidsToLoad).entrySet()
                + "\n inputBuses=" + lastInputBusContents.entrySet() + "\n outputBuses=" + lastOutputBusContents.entrySet();
    }

    public final DrainResupply drainSupply = new DrainResupply();

    /** 开窗发现只能整只倾倒时，先为其余工序带足同种流体。取物后仍要重读原机。 */
    public record SharedInputSupply(ItemKey input, long requiredInBag) {
        public int missing(long carried) {
            return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, requiredInBag - Math.max(0L, carried)));
        }
    }

    public SharedInputSupply sharedInputSupply;

    // 玩家代做、手动补投都可能先消除缺料，剩下的只是等待机器出货。
    private void clearSatisfiedRequests() {
        if (sharedInputSupply != null && remainingFluidsToLoad.getOrDefault(sharedInputSupply.input(), 0) <= 0)
            sharedInputSupply = null;
        if (!waitingForInput()) missingCarriedInput = null;
        if (awaitingBusSupply && !hasDirectSolidsToLoad()) awaitingBusSupply = false;
    }
    private int bestSupplyGap = Integer.MAX_VALUE;
    private int stalledSupplyTrips;

    /** 多只箱子分散存放时，只要实际缺口在缩小就继续取。重复读到旧快照时有限次重试。 */
    boolean canFetchSharedInput(int missing) {
        if (missing <= 0) return false;
        if (missing < bestSupplyGap) {
            bestSupplyGap = missing;
            stalledSupplyTrips = 0;
        }
        return stalledSupplyTrips++ < 8;
    }

    void resetSharedInputProgress() {
        bestSupplyGap = Integer.MAX_VALUE;
        stalledSupplyTrips = 0;
    }

    public boolean needsResupply() {
        return drainSupply.pending() || sharedInputSupply != null;
    }
    /** 末批加工完成且输出槽已稳定清空。 */
    public boolean solidifierSettled;
    /** Bound to the original tile and slot across the load and collection visits. */
    public MachineProcessAction.MountedMold mountedMold;
    public MachineProcessAction.CastingSwitch castingSwitch;
    /** 只在控量大单元的实际投液回执到达后设置。 */
    public boolean meteredCast;
    private int extraFluidBatches;
    public boolean extraFluidReported;

    public int expectedHarvest() {
        return (int) Math.min(Integer.MAX_VALUE, (long) stage.expectedOutputCount
                + (long) extraFluidBatches * primaryPerBatch());
    }

    public int extraFluidBatches() { return extraFluidBatches; }

    /** 已抵扣的底液包含在多倒量中，未抵扣的底液只在这里加一次。 */
    private int plannedRemainder(int perBatch) {
        long left = returnLimit() - ((long) stage.batches + extraFluidBatches) * perBatch;
        return left < borrowedMb || left > Integer.MAX_VALUE ? -1 : (int) left;
    }

    /** 按末次投液后实际启动的整批数量核销，后续必须收齐对应产物。 */
    public boolean finishCellAt(int remaining) {
        if (borrowedFluid == null || !FluidDelivery.ordinaryCellRecipe(stage, ItemKey.fluid(borrowedFluid))) return false;
        var delivery = FluidDelivery.forInput(stage, borrowedFluid);
        int surplus = plannedRemainder(delivery.perBatch());
        int extra = delivery.extraBatches(surplus, remaining);
        if (extra < 0) return false;
        borrowedMb = surplus;
        if (extra > 0) {
            extraFluidBatches += extra;
            reduceOutstandingFluid(extra * delivery.perBatch());
        }
        return true;
    }

    /** 无法分装时只放行末只普通单元。小于一批的余量仍在输入槽，后续按实测值抵扣。 */
    public int useLastCell() {
        if (borrowedFluid == null) return 0;
        int per = FluidDelivery.forInput(stage, borrowedFluid).perBatch();
        if (per <= 0 || borrowedMb > 1000 || !finishCellAt(borrowedMb % per))
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("无法核对末只单元的装量");
        int left = borrowedMb;
        if (left > 0) reduceOutstandingFluid(left);
        return left;
    }

    private int extraCastItems;

    public int extraCastItems() { return extraCastItems; }

    /** 最多收取已投余液能供给的额外整批，核销还须核对停机后的液位。 */
    public int pickupLimit() {
        long limit = maximumOutput(primaryPerBatch());
        if ((meteredCast || castingSwitch != null) && extraCastItems == 0 && borrowedFluid != null) {
            int per = FluidDelivery.forInput(stage, borrowedFluid).perBatch();
            if (per > 0) limit += (long) (Math.max(0, plannedRemainder(per)) / per) * primaryPerBatch();
        }
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, limit - collectedOutput));
    }
    /** The SAG mill can still be grinding after a bonus roll satisfies the order. */
    public boolean sagSettled;
    public final long loadedAtTick;
    public long lastVisitTick;
    public boolean sawActive;
    private int activeControllers;
    final WorkshopTiming.Cycle cycle = new WorkshopTiming.Cycle();
    final BatchPickup pickup = new BatchPickup();
    private int outputTankFree = -1;

    /** 只用于安排下一趟。取走物品时，副产液体可能仍留在原槽里。 */
    public void observeOutputTank(int capacity, int stored) {
        outputTankFree = capacity > 0 && stored >= 0 && stored <= capacity ? capacity - stored : -1;
    }

    int outputTankFree() { return outputTankFree; }
    private long observedSince;
    private long visitFinishedMs;
    long observedSince() { return observedSince; }

    // The HUD can start between execution samples, including while job ticks are frozen.
    private long hudSince;
    void beginHudObservation(long now) {
        if (hudSince == 0 && observedSince == 0 && (loadedOnce || fullyFedBatches() > 0)) hudSince = now;
    }
    long hudSince() { return observedSince > 0 ? observedSince : hudSince; }
    MachineReading.Sample lastSample() { return reading; }
    private boolean sampledCycle;
    boolean sampledCycle() { return sampledCycle; }
    private WorldStation litMember;
    WorldStation litMember() { return litMember; }

    // Read only the latest sampled lights. During split loading one furnace can
    // start before the other hatches are filled and loadedOnce becomes true.
    boolean litForHud(long tick) {
        return activeControllers > 0 && activityTick >= tick - 1
                && (loadedOnce || !stage.consumedInputs.isEmpty() && fullyFedBatches() > 0);
    }
    private MachineReading.Sample reading;
    private MachineReading.Sample advancingMember;
    private int observedOutput;
    private int visibleInPorts;
    private List<MachineReading.Content> inputPorts = List.of();
    private long portsObservedAt;
    private OutputSpace outputSpace = OutputSpace.UNKNOWN;
    private boolean outletsEmpty;
    private final List<MachineReading.Sample> memberClocks = new ArrayList<>();

    List<MachineReading.Sample> memberClocks() { return memberClocks; }

    List<WorkshopObservations.Bay> bays(boolean output, long since) {
        if (!isMultiblock()) return List.of();
        var ports = WorkshopObservations.get();
        if (parallel != null) return ports.bays(output ? parallel.outputBuses : parallel.buses,
                output ? parallel.outputs : parallel.hatches, since);
        return ports.bays(output ? assignedStation.outputBuses : assignedStation.inputBuses,
                output ? assignedStation.outputHatches : assignedStation.inputHatches, since);
    }

    void observePorts(List<WorkshopObservations.Bay> inputs, List<WorkshopObservations.Bay> outputs, long now) {
        portsObservedAt = now;
        inputPorts = WorkshopObservations.stock(inputs);
        visibleInPorts = amount(WorkshopObservations.stock(outputs), stage.recipe.primaryOutput);
        outputSpace = OutputSpace.estimate(stage.recipe, Math.max(1, primaryPerBatch()), outputs);
        boolean fluid = stage.recipe.primaryFluidInTank();
        int count = fluid ? (parallel == null ? assignedStation.outputHatches : parallel.outputs).size()
                : (parallel == null ? assignedStation.outputBuses : parallel.outputBuses).size();
        int empty = 0;
        for (var bay : outputs) if (bay.fluid() == fluid && bay.stock() != null
                && bay.stock().complete() && bay.stock().entries().isEmpty()) empty++;
        outletsEmpty = count > 0 && empty == count;
    }

    boolean emptyOutlets(long now) {
        return outletsEmpty && lastPrimary.isEmpty() && now - portsObservedAt < 500
                && outputBoxes.isEmpty() && externalOutputPorts.isEmpty();
    }

    OutputSpace outputSpace(long now) {
        return now - portsObservedAt < 500 ? outputSpace : OutputSpace.UNKNOWN;
    }

    private long nextPickupReading;

    void requestPickupReading(long tick, long now) {
        if (boundLine != null || !loadedOnce || isComplete() || tick < nextPickupReading
                || assignedStation == null || stage.recipe.kind != RecipeStep.Kind.GT_MACHINE) return;
        long left = outputCheckAt() - tick;
        if (left > 30 || left < 0) return;
        nextPickupReading = tick + 20;
        var observations = WorkshopObservations.get();
        boolean fluid = stage.recipe.primaryFluidInTank();
        if (fluid) for (var pos : outputTanks.keySet()) observations.requestStorage(pos);
        if (parallel == null) observations.beforePickup(assignedStation, fluid, now);
        else for (var member : parallel.members) observations.beforePickup(member, fluid, now);
    }

    int observedActiveControllers() { return activeControllers; }
    boolean hudStopped() { return controllerStoppedAt >= 0 && activeControllers == 0; }
    private long controllerStoppedAt = -1;
    private long firstOutputDue = -1;
    private int observedSingleCycle, lastInputCount = -1, lastReceipt;
    private long nextSingleDue = -1;

    /** A falling input count or a receipt gives the next batch time to finish.
     * Reopening an unchanged machine never extends this deadline or credits output. */
    public boolean waitingForSingleBatch(int present) {
        if (!loadedOnce || isComplete() || boundLine != null || assignedStation.type != StationType.GT_SINGLEBLOCK)
            return false;
        if (present < lastInputCount || collectedOutput > lastReceipt) {
            int estimated = WorldStation.estimateDurationTicksOn(assignedStation, stage.recipe, 1);
            nextSingleDue = activityTick + Math.max(40, Math.max(estimated, observedSingleCycle));
        }
        lastInputCount = present;
        lastReceipt = collectedOutput;
        return activityTick < nextSingleDue;
    }
    private long steamWaveEnd = -1;
    private long solidRefillAt = -1;
    private long solidWaveEnd = -1;
    private int lastFedBatches;
    private long steamWaveDeadline = -1;
    private boolean saturatesOutputSlot;
    /** [FIX-065]：本波次投料加工期间是否曾观测到机器运转或已实收部分产出（不受单次部分收料重置 {@link #sawActive} 影响，仅在概率重试新波次补投时复位）。 */
    public boolean everSawActivity;
    public boolean loadedOnce;
    /** [FIX-034]：上次补液访问是否因机器流体槽已满而中止（为 false 表示仅因玩家单波次携带的不可堆叠流体桶倒完，可立即取下一波续倒！）。 */
    public boolean lastFluidLoadStoppedByTankFull;
    public int emptyCollectVisits;
    private final com.gtnhrts.world.PipeTransit transit = new com.gtnhrts.world.PipeTransit();
    private boolean inTransit;

    public boolean awaitingDelivery() {
        return inTransit && !hasRemainingInputsToLoad() && !outputBlockedByInventory;
    }

    public String transitDetail() {
        return transit.detail().isEmpty() ? "" : " 上次观测=" + transit.detail();
    }
    private long activityTick, lastMultiblockVisit = -1, lastMultiblockActivity = -1;

    /** The run outlives individual bus windows. Only spaced, idle observations count toward a stall. */
    public boolean countEmptyMultiblockVisit() {
        if (waitingForFirstOutput() || progressing() || activeControllers > 0
                || lastMultiblockActivity >= 0 && activityTick - lastMultiblockActivity < 60) {
            emptyCollectVisits = 0;
            return false;
        }
        if (lastMultiblockVisit >= 0 && activityTick - lastMultiblockVisit < 40) return false;
        lastMultiblockVisit = activityTick;
        emptyCollectVisits++;
        return true;
    }
    /** 上次开窗确认未烧完且已断火的输入数量。用于下次收料前按实际缺口取燃料。 */
    public int unlitFurnaceInputs;
    /** [FIX-029 / BUG-029]：输出流体槽已满但玩家与仓储无可用空单元时的连续零进展访问次数（防无限开关窗死循环）。 */
    public int waitingForCellsVisits;
    /** 仅能使用安全容器收液时，不提前调度补料。 */
    public boolean safeFluidOnly;
    private int treeCycleStart = -1;

    public void treeToolInserted() {
        treeCycleStart = collectedOutput;
        loadedOnce = true;
    }

    /** A tree farm runs continuously with a tool present. Reinsert only after a verified harvest. */
    public boolean requestNextTreeCycle() {
        if (!stage.recipe.isTreeFarm() || treeCycleStart < 0 || collectedOutput <= treeCycleStart
                || isComplete() || outputBlockedByInventory || !catalystsLoaded.isEmpty()
                || !catalystsToLoad.isEmpty() || stage.requiredTools.size() != 1) return false;
        treeCycleStart = -1;
        catalystsToLoad.addAll(stage.requiredTools);
        return true;
    }
    /** [FIX-029]：当前卡在机器输出流体槽内等待空流体容器抽取的流体注册名（用于日志诊断与定向回收空单元）。 */
    public String waitingOutputFluidName = "";
    /** Bug #107：当概率产出工序已完成全部已装填批次，但总产出仍未达到 expectedOutputCount 时置位。 */
    public boolean chancedShortfall;
    public int chancedLocalRetries;
    /** 可选绑定的 ProductionLine（SINGLE_MACHINE_PROXY、BLACK_BOX 或 PASSIVE），用于显式端口路由。 */
    public ProductionLine boundLine;
    public AutomaticFeed autoFeed;

    public boolean refillDue() {
        return autoFeed == null || autoFeed.refill(System.currentTimeMillis());
    }
    /** 在历次投料/补料访问中已排入 VirtualMachineShadow 的完整配方批次数。 */
    public int fedShadowBatches;
    /** 4 级自适应零手动定时器收获追踪器（供 BLACK_BOX 与 PASSIVE 产线使用）。 */
    public AdaptiveHarvestTracker harvestTracker;
    private MachineIoProgress machineIo;
    /** 按输出端口保存本轮投料前的目标物品存量，补料时不能覆盖。 */
    public final Map<BlockPos3, Integer> baselineOutputSnapshot = new LinkedHashMap<>();
    public final Map<ItemKey, Map<BlockPos3, Integer>> lineBaselines = new LinkedHashMap<>();
    public final Map<ItemKey, Integer> lineExtras = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> inputChoice = new LinkedHashMap<>();

    public ProductionLine.PortBinding nextInput(ItemKey key, int ordinal) {
        var choices = boundLine.inputsFor(key);
        if (choices.isEmpty()) return null;
        int i = inputChoice.computeIfAbsent(key, ignored -> ordinal % choices.size());
        return choices.get(i % choices.size());
    }

    public void fullInput(ItemKey key, BlockPos3 pos) {
        var options = boundLine.inputsFor(key);
        if (options.size() < 2) return;
        int index = inputChoice.getOrDefault(key, 0);
        if (options.get(index).pos.equals(pos)) inputChoice.put(key,(index+1) % options.size());
    }
    public final Map<BlockPos3, net.minecraft.tileentity.TileEntity> lineTankHosts = new LinkedHashMap<>();

    public boolean collectsExtra(ItemKey extra) {
        if (!ProductionLineRecipeBridge.routedExtra(boundLine, stage.recipe.primaryOutput, extra)) return false;
        // A sampled route remains a liability if access is revoked later. A disabled, unsampled
        // proxy port must not turn an inaccessible byproduct into a prerequisite for completion.
        return boundLine.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY
                || !lineBaselines.getOrDefault(extra, java.util.Map.of()).isEmpty()
                || ProductionLineRecipeBridge.canDeliver(boundLine, extra);
    }

    public String pendingLineOutput() {
        if (isComplete() && boundLine != null) {
            for (var extra : stage.recipe.extraOutputs) {
                if (!collectsExtra(extra.item)) continue;
                long expected = (long) extra.count * stage.batches;
                int received = lineExtras.getOrDefault(extra.item, 0);
                if (received < expected) return extra.item.displayName + " " + received + "/" + expected;
            }
        }
        return stage.recipe.primaryOutput.displayName + " " + collectedOutput + "/" + expectedHarvest();
    }

    public boolean lineOutputsComplete() {
        if (!isComplete()) return false;
        if (boundLine != null) {
            for (var extra : stage.recipe.extraOutputs)
                if (collectsExtra(extra.item) && lineExtras.getOrDefault(extra.item, 0) < (long) extra.count * stage.batches) return false;
        }
        return true;
    }
    /** 木桶开合会重建客户端实体。方块、朝向和容量必须在采样时保存。 */
    public record OutputHost(TileEntity tile, Object link, OpeningInventory barrel) {
        public boolean matches(TileEntity live, Object connection) {
            return link == connection && (barrel != null ? barrel.matches(live)
                    : tile != null && tile == live && !tile.isInvalid());
        }
    }
    public final Map<BlockPos3, OutputHost> baselineOutputHosts = new LinkedHashMap<>();
    public final java.util.Set<BlockPos3> oversizedOutputs = new java.util.HashSet<>();
    /** 投料前的双箱关系决定库存基线的范围，拆分或合并后不可沿用旧数量。 */
    public final Map<BlockPos3, BlockPos3> baselineChestPartners = new LinkedHashMap<>();

    /** 普通任务存入的同类货不算新产物，取走旧货也不应让下一批少收。 */
    void outputChestTransfer(BlockPos3 pos, BlockPos3 partner, ItemKey item, int moved) {
        var tank = outputTanks.get(pos);
        if (tank != null && item.matches(stage.recipe.primaryOutput))
            outputTanks.put(pos, new OutputTank(pos, tank.tile(), shifted(tank.before(), moved)));
        var box = outputBoxes.containsKey(pos) ? pos : partner;
        var before = box == null ? null : outputBoxes.get(box);
        if (before != null && before.initialCount() >= 0 && !box.equals(before.source())
                && java.util.Objects.equals(before.partner(), box.equals(pos) ? partner : pos)) {
            if (item.matches(stage.recipe.primaryOutput))
                outputBoxes.put(box, new OutputBox(before.source(), before.partner(), shifted(before.initialCount(), moved)));
            var extras = priorByproducts.get(box);
            if (extras != null) extras.replaceAll((key, count) -> item.matches(key) ? shifted(count, moved) : count);
        }
        if (boundLine == null || boundLine.mode == ProductionLine.Mode.PASSIVE) return;
        var port = boundLine.isOutputPort(pos) ? pos : partner;
        if (port == null || !boundLine.isOutputPort(port)) return;
        var other = port.equals(pos) ? partner : pos;
        if (!java.util.Objects.equals(baselineChestPartners.get(port), other)) return;
        if (item.matches(stage.recipe.primaryOutput)) baselineOutputSnapshot.computeIfPresent(port, (p, old) -> shifted(old, moved));
        lineBaselines.forEach((key, counts) -> {
            if (item.matches(key)) counts.computeIfPresent(port, (p, old) -> shifted(old, moved));
        });
    }

    private static int shifted(int old, int moved) {
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, (long) old + moved));
    }

    // 机器装料与收货可能是多次访问，基线只在首次装料前记录。
    public record OutputBox(BlockPos3 source, BlockPos3 partner, int initialCount) {}
    public final Map<BlockPos3, OutputBox> outputBoxes = new LinkedHashMap<>();
    public final Map<BlockPos3, Map<ItemKey, Integer>> priorByproducts = new LinkedHashMap<>();
    public final Map<ItemKey, Integer> receivedByproducts = new LinkedHashMap<>();

    /** GT can list the same primary output again in later output slots. Count those
     * guaranteed slots once in the primary budget, never again as a side product. */
    public int primaryPerBatch() {
        if (stage.recipe.primaryFluidInCells()) return stage.recipe.primaryOutputCount;
        long units = stage.recipe.primaryOutputCount;
        for (var extra : stage.recipe.extraOutputs) {
            if (extra.item != null && extra.count > 0 && extra.item.equals(stage.recipe.primaryOutput))
                units += extra.count;
        }
        return (int) Math.min(Integer.MAX_VALUE, units);
    }

    public boolean exceedsPhysicalYield(int nextStack) {
        // SAG has chance rolls and grinding-ball bonuses, including duplicates of the primary.
        // Old output is drained before loading and real receipts are counted separately.
        return !EnderIoMachine.SAG.id.equals(stage.recipe.machineId) && hasSolidBatchLimit() && !isDirectSolidifier()
                && (long) collectedOutput + nextStack > maximumOutput(primaryPerBatch());
    }

    public boolean isRecipeOutput(ItemStack stack) {
        if (ItemKeyAdapter.stackMatches(stack, stage.recipe.primaryOutput)) return true;
        for (var extra : stage.recipe.extraOutputs) {
            if (extra.item != null && !extra.item.isFluid() && ItemKeyAdapter.stackMatches(stack, extra.item)) return true;
        }
        return false;
    }

    public Map<ItemKey, Integer> expectedSolidByproducts() {
        Map<ItemKey, Integer> result = new LinkedHashMap<>();
        for (var extra : stage.recipe.extraOutputs) {
            if (extra.item == null || extra.item.isFluid() || extra.count <= 0
                    || extra.item.equals(stage.recipe.primaryOutput)) continue;
            result.merge(extra.item, maximumByproduct(extra.count),
                    (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
        }
        return result;
    }
    /** 共用输入、分开输出时，记录每条输出总线和对应控制器。取物时还要复查权限和原有数量。 */
    public final Map<BlockPos3, BlockPos3> sharedFurnaceBuses = new LinkedHashMap<>();
    private final java.util.Set<BlockPos3> clearedOutputs = new java.util.LinkedHashSet<>();
    private final java.util.Set<BlockPos3> initiallyEmptyBuses = new java.util.HashSet<>();

    public void recordEmptyBeforeLoad(BlockPos3 pos) {
        if (!loadedOnce && !isComplete()) initiallyEmptyBuses.add(pos);
    }

    private boolean externalActivitySeen;

    boolean uncontestedOutput(BlockPos3 bus) {
        return initiallyEmptyBuses.contains(bus) && !externalActivitySeen && !otherRunPorts.contains(bus);
    }

    public boolean canCollectWholeStack(BlockPos3 bus, int amount) {
        return amount > 0 && amount <= remainingBusOutput(bus);
    }

    public int remainingBusOutput(BlockPos3 bus) {
        if (assignedStation == null || bus == null || stage.recipe.primaryOutput.isFluid()) return 0;
        boolean direct = assignedStation.outputBuses.contains(bus)
                || parallel != null && parallel.outputBuses.contains(bus);
        if (!direct && !sharedFurnaceBuses.containsKey(bus)) return 0;
        // An empty preflight permits rounding to a whole recipe batch, never unrelated stock.
        int limit = stage.expectedOutputCount;
        if (direct && initiallyEmptyBuses.contains(bus)) limit = Math.max(limit, maximumOutput(primaryPerBatch()));
        return Math.max(0, limit - collectedOutput);
    }

    /** A known product beyond the run's quota must remain in the bus, even during cleanup. */
    public boolean surplusOnBus(BlockPos3 bus, ItemKey item, int count) {
        if (item == null || count <= 0 || !isComplete()) return false;
        if (item.matches(stage.recipe.primaryOutput)) return count > remainingBusOutput(bus);
        for (var extra : expectedSolidByproducts().entrySet()) {
            if (item.matches(extra.getKey()))
                return count > extra.getValue() - receivedByproducts.getOrDefault(extra.getKey(), 0);
        }
        return false;
    }

    /** 共用输出要核对收货量。投料前清出的旧货不算本批收货。 */
    public final java.util.Set<BlockPos3> sharedOutputPorts = new java.util.HashSet<>();
    public final java.util.Set<BlockPos3> externalOutputPorts = new java.util.HashSet<>();
    public final Map<String, Integer> receivedFluidExtras = new LinkedHashMap<>();
    public final java.util.Set<BlockPos3> otherRunPorts = new java.util.HashSet<>();
    final Map<BlockPos3, Integer> externalControllers = new LinkedHashMap<>();

    /** A different controller can start working after dispatch. Its materials cannot be attributed to this group. */
    public BlockPos3 activeExternalController(net.minecraft.world.World world) {
        if (world == null) return null;
        for (var owner : externalControllers.entrySet()) {
            BlockPos3 pos = owner.getKey();
            if (!world.blockExists(pos.x, pos.y, pos.z)) continue;
            TileEntity tile = world.getTileEntity(pos.x, pos.y, pos.z);
            if (tile != null && Boolean.TRUE.equals(GtMachineInspector.observedActivity(tile, owner.getValue()))) {
                externalActivitySeen = true;
                return pos;
            }
        }
        return null;
    }
    public final java.util.Set<BlockPos3> reservedDestinations = new java.util.HashSet<>();

    public boolean mayClearRemainder(BlockPos3 bus, ItemKey key, int amount) {
        if (key == null || amount <= 0 || !pendingOutputBuses().containsKey(bus)) return false;
        // A linked but unassigned neighbour was sampled, not cleaned. Its baseline never belongs to us.
        if (!initiallyEmptyBuses.contains(bus)) return false;
        if (key.matches(stage.recipe.primaryOutput)) return canCollectWholeStack(bus, amount);
        for (var extra : expectedSolidByproducts().entrySet()) {
            if (key.matches(extra.getKey()))
                return amount <= extra.getValue() - receivedByproducts.getOrDefault(extra.getKey(), 0);
        }
        // Some GT recipes do not describe incidental returns. Keep existing cleanup for a
        // private, verified empty output only. Shared buses require an explicit entitlement.
        return !sharedOutputPorts.contains(bus) && !sharedFurnaceBuses.containsKey(bus);
    }

    public void creditCleanup(ItemKey item, int received) {
        if (item.matches(stage.recipe.primaryOutput)) {
            collectedOutput = Math.addExact(collectedOutput, received);
            return;
        }
        for (var key : expectedSolidByproducts().keySet()) {
            if (item.matches(key)) {
                receivedByproducts.merge(key, received, Math::addExact);
                return;
            }
        }
    }

    private boolean playerCollectedAll;
    // 玩家补足的数量满足订单，但没有观察到对应的机器出料动作。
    private int providedByPlayer;
    private int replacedBatches;

    // 补来的主产物能免掉尚未投料的批次，但这几批不会在原机生成副产物。
    int machineBatches(int planned) { return Math.max(0, planned - replacedBatches); }

    int plannedByproduct(int total) {
        return replacedBatches == 0 || stage.batches <= 0 ? total
                : (int) ((long) total * machineBatches(stage.batches) / stage.batches);
    }

    public int maximumByproduct(int perBatch) {
        return (int) Math.min(Integer.MAX_VALUE,
                (machineBatches(stage.batches) + retryBatches + extraFluidBatches) * Math.max(0, perBatch));
    }

    private boolean hasRecordedFeed() {
        return creditedInputs || !loadedBusItems.isEmpty() || !pouredByRunInputFluidMb.isEmpty();
    }

    public int playerSupply() { return providedByPlayer; }

    int pendingDuringPause(long now) {
        var sample = reading();
        boolean working = progressing() || sample != null && !sample.conflict()
                && Boolean.TRUE.equals(sample.current().work().active());
        int visible = visibleOutput(now);
        int fed = uncollectedFedOutput();
        // 实投记录跨越遥测空档。只有完整配套的投料才占用待收数量，单独投过一种原料不算开工。
        int pending = working || hasRecordedFeed() ? fed : Math.min(fed, visible);
        return Math.min(Math.max(0, expectedHarvest() - collectedOutput), pending);
    }

    void creditPlayerSupply(int amount, int pending) {
        int before = fullyFedBatches();
        providedByPlayer += amount;
        collectedOutput += amount;
        reconcilePlayerOutput(pending);
        if ((hasRecordedFeed() || pending > 0) && stage.recipe.outputChance == 10000 && !stage.recipe.hasChancedInputs()) {
            int replaced = fullyFedBatches() - before;
            if (replaced > 0) {
                replacedBatches += replaced;
                if (isComplete()) reconcilePlayerOutput();
            }
        }
    }

    /** 成品够了就撤销尚未执行的补料，绝不据此伪造投液记录、清除尾液或归还模具。 */
    void reconcilePlayerOutput() { reconcilePlayerOutput(0); }

    private void reconcilePlayerOutput(int pending) {
        if (collectedOutput <= 0) return;
        int done = isComplete() ? stage.batches : stage.recipe.outputChance == 10000
                ? Math.min(stage.batches, StageSupplies.add(collectedOutput, pending) / Math.max(1, primaryPerBatch())) : 0;
        if (done > 0 && stage.batches > 0) {
            for (var entry : stage.consumedInputs.entrySet()) {
                var key = entry.getKey();
                var left = key.isFluid() ? remainingFluidsToLoad : remainingItemsToLoad;
                int cap = entry.getValue() - (int) ((long) entry.getValue() * done / stage.batches);
                left.computeIfPresent(key, (k, old) -> Math.min(old, cap));
            }
        }
        clearSatisfiedRequests();
        if (!isComplete()) return;
        catalystsToLoad.clear();
        playerCollectedAll = collectedOutput >= maximumOutput(primaryPerBatch())
                && !stage.recipe.hasChancedInputs() && stage.recipe.outputChance == 10000
                && stage.recipe.optionalProducts().isEmpty()
                && expectedSolidByproducts().entrySet().stream()
                        .allMatch(e -> receivedByproducts.getOrDefault(e.getKey(), 0) >= e.getValue());
    }

    /** Direct machine ports only. A neighbouring chest may contain unrelated inventory. */
    public Map<BlockPos3, BlockPos3> pendingOutputBuses() {
        Map<BlockPos3, BlockPos3> pending = new LinkedHashMap<>();
        if (boundLine != null || !isMultiblock() || !isComplete() || playerCollectedAll) return pending;
        var members = parallel == null ? List.of(assignedStation) : parallel.members;
        for (var member : members) {
            for (var bus : member.outputBuses) pending.putIfAbsent(bus, member.pos);
        }
        sharedFurnaceBuses.forEach((bus, controller) -> {
            // A linked neighbour with pre-existing stock is a sampled output, never a cleanup target.
            OutputBox box = outputBoxes.get(bus);
            if (box == null || box.initialCount() == 0) pending.putIfAbsent(bus, controller);
        });
        pending.keySet().removeAll(clearedOutputs);
        return pending;
    }

    public void confirmOutputBusEmpty(BlockPos3 bus) {
        finishOutputReview(bus);
    }

    /** End the optional sweep without asserting an empty starting balance or adding to receipts. */
    public void finishOutputReview(BlockPos3 bus) {
        if (pendingOutputBuses().containsKey(bus)) clearedOutputs.add(bus);
    }

    /** 仅在本次收货已实收整批、没有未收副产物时复用本轮空槽读数。投料前的空槽不能作为完工回执。 */
    public void confirmCollectedBuses(java.util.Set<BlockPos3> emptyThisVisit) {
        if (!loadedOnce || !isComplete() || stage.recipe.primaryOutput.isFluid()
                || collectedOutput < maximumOutput(primaryPerBatch())
                || expectedSolidByproducts().entrySet().stream()
                .anyMatch(e -> receivedByproducts.getOrDefault(e.getKey(), 0) < e.getValue())) return;
        for (BlockPos3 bus : emptyThisVisit) confirmOutputBusEmpty(bus);
    }
    public MultiblockBatch parallel;
    /** 其他独立派发的工序仍需相同液体时，本次不能提前把它们的份额倒入当前机器。 */
    public final java.util.Set<String> sharedFluidDemand = new java.util.HashSet<>();
    /** 其他订单和本单所有未投完工序的需求总量，含尚未开工的工序。 */
    public final Map<String, Integer> sharedFluidDemandMb = new LinkedHashMap<>();
    /** 上述总量中，其他订单、在途或已取料工序的份额，临时多倒后能退回也不能借用。 */
    public final Map<String, Integer> committedFluidDemandMb = new LinkedHashMap<>();
    /** 单机本次多倒的余量，后续工序还要使用。回访时按实际槽位核对。 */
    public final FluidDelivery.Returns hatchReturns = new FluidDelivery.Returns();
    /** 记录本单投料或回收后半罐的实测装量及标签，只对仍欠退的输入仓有效。 */
    public final Map<BlockPos3, ItemStack> partialHatchCarriers = new LinkedHashMap<>();
    /** 投料完成后的容器实物。连续用同一只大罐投多个仓时，早先的液量已失效。 */
    public final Map<String, ItemStack> lastPourCarriers = new LinkedHashMap<>();

    public boolean canCycleHatch(String name) {
        return boundLine == null && hasSolidBatchLimit() && !stage.recipe.piped(name)
                && stage.consumedInputs.containsKey(ItemKey.fluid(name))
                && !stage.recipe.hasChancedInputs()
                && stage.consumedInputs.keySet().stream().filter(ItemKey::isFluid).count() == 1;
    }
    /** 本单用空罐实收的氧。装不下下一口时，可将它存回同液储罐再来。 */
    public ItemStack reclaimedOxygenTank;
    public String borrowedFluid;
    public int borrowedMb;
    public ItemKey returnCarrier;
    private final Map<String, Integer> furtherReturns = new LinkedHashMap<>();
    final java.util.Set<ItemKey> returnCarriers = new java.util.LinkedHashSet<>();

    public boolean hasFluidReturns() {
        return borrowedMb > 0 || hatchReturns.pending() || parallel != null && parallel.sharedReturnMb() > 0;
    }

    /** 两套独立入口已按整批发完粉，补氧时才可把能收回的多倒量与后续需求分开。 */
    public boolean canTopUpSplitOxygen(String name) {
        return parallel != null && parallel.independentBlastFeeds && boundLine == null && !externalActivitySeen
                && "oxygen".equalsIgnoreCase(name) && hasSolidBatchLimit() && !hasDirectSolidsToLoad()
                && stage.consumedInputs.containsKey(ItemKey.fluid(name))
                && parallel.hatches.stream().noneMatch(otherRunPorts::contains)
                && !stage.recipe.piped(name) && getInitialStandingInputFluidMb(name) == 0
                && stage.consumedInputs.keySet().stream().filter(ItemKey::isFluid).count() == 1;
    }

    /** 本单从空仓开始投氧，且该口已足额，才能把液位差按配方耗量核销。 */
    public boolean splitOxygenReturn(BlockPos3 port, String name) {
        return canTopUpSplitOxygen(name) && parallel.hatches.contains(port)
                && initialHatchFluids.getOrDefault(port, Map.of()).getOrDefault("oxygen", -1) == 0
                && parallel.limit(port, ItemKey.fluid(name), Integer.MAX_VALUE) == 0
                && hatchReturns.at(port).getOrDefault("oxygen", 0) > 0;
    }

    int returnDue(String name) {
        return name.equalsIgnoreCase(borrowedFluid) ? borrowedMb : furtherReturns.getOrDefault(name, 0);
    }

    private final java.util.Set<String> spentStandingInput = new java.util.HashSet<>();

    /** Deduct the initial tank reading exactly once. Only this order's later excess may remain in a private tank. */
    public int creditStandingInput(ItemKey input, int measuredMb) {
        int need = remainingFluidsToLoad.getOrDefault(input, 0);
        if (measuredMb <= 0 || need <= 0 || need != stage.consumedInputs.getOrDefault(input, 0)) return need;
        String name = input.getFluidName().toLowerCase(java.util.Locale.ROOT);
        if (getPouredInputFluidMb(name) != 0) return need;
        int remaining = Math.max(0, need - measuredMb);
        remainingFluidsToLoad.put(input, remaining);
        if (assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK && boundLine == null
                && measuredMb == getInitialStandingInputFluidMb(name)
                && FluidDelivery.forInput(stage, name).solidLimited()
                && FluidDelivery.canReclaimOverfillWithInitialResidual(stage.recipe.piped(name), measuredMb, need)) {
            spentStandingInput.add(name);
        }
        return remaining;
    }

    /**
     * 例如杆模两根共需 144 L，开局的 8 L 不足一炉，整只 144 L 倒入后仍只够两炉。
     * 撤销这一次抵扣，让实收的 144 L 全额计入本单。原有 8 L 不登记为可回收余液。
     */
    public boolean preserveStandingInput(ItemKey input, int measuredMb, int cellMb) {
        if (input == null || !input.isFluid() || !isDirectSolidifier() || parallel != null
                || loadedOnce || everSawActivity || collectedOutput != 0
                || stage.consumedInputs.size() != 1 || stage.requiredTools.size() != 1
                || measuredMb <= 0 || cellMb != stage.consumedInputs.getOrDefault(input, 0)
                || (long) remainingFluidsToLoad.getOrDefault(input, 0) + measuredMb != cellMb) return false;
        String name = input.getFluidName().toLowerCase(java.util.Locale.ROOT);
        if (getInitialStandingInputFluidMb(name) != measuredMb || getPouredInputFluidMb(name) != 0
                || stage.recipe.piped(name) || reusedRemainders.contains(name)
                || sharedFluidDemand.contains(name) || sharedFluidDemandMb.getOrDefault(name, 0) > 0
                || measuredMb >= FluidDelivery.forInput(stage, name).perBatch()) return false;
        remainingFluidsToLoad.put(input, cellMb);
        return true;
    }

    /** 独立槽位本身不接管道、未混入不可核销的外部存量时，本单多倒出的余液才归本机暂留。 */
    public boolean canOwnInputRemainder(String name) {
        if (name == null || assignedStation == null || parallel != null || stage.recipe.piped(name)) return false;
        String key = name.toLowerCase(java.util.Locale.ROOT);
        return getInitialStandingInputFluidMb(key) == 0 || reusedRemainders.contains(key)
                || boundLine == null && spentStandingInput.contains(key);
    }

    /** 未预留的少量余液可以留在独立输入槽，下次开机再按实测液位抵扣。 */
    public boolean canKeepInput(String name) {
        if (!canOwnInputRemainder(name)) return false;
        String key = name.toLowerCase(java.util.Locale.ROOT);
        return !sharedFluidDemand.contains(key) && sharedFluidDemandMb.getOrDefault(key, 0) == 0;
    }

    /**
     * 同订单其他工序仍需相同流体时，只有已知其余待投总量且本次倒入后背包仍余有足量未预留液体，
     * 才允许把整只容器无法分装的尾数暂留在独立输入槽内。
     */
    public boolean canKeepInputWithSpareSupply(String name, long remainingUnreservedInventoryMb, long extraLocalNeedMb) {
        if (!canOwnInputRemainder(name) || remainingUnreservedInventoryMb < 0L || extraLocalNeedMb < 0L) return false;
        String key = name.toLowerCase(java.util.Locale.ROOT);
        int siblingNeed = sharedFluidDemandMb.getOrDefault(key, 0);
        if (siblingNeed <= 0) return !sharedFluidDemand.contains(key) && remainingUnreservedInventoryMb >= extraLocalNeedMb;
        return remainingUnreservedInventoryMb - extraLocalNeedMb >= siblingNeed;
    }

    public boolean canKeepInputWithSpareSupply(String name, long remainingUnreservedInventoryMb) {
        return canKeepInputWithSpareSupply(name, remainingUnreservedInventoryMb, 0L);
    }

    /** 只有已被槽位与背包回执证实的数量才可冲减需求、建立退液义务。 */
    public int confirmFluidInput(BlockPos3 port, ItemKey input, int amount, ItemKey emptyCarrier) {
        return confirmFluidInput(port, input, amount, emptyCarrier, false);
    }

    public int confirmFluidInput(BlockPos3 port, ItemKey input, int amount, ItemKey emptyCarrier, boolean keepRemainder) {
        return confirmFluidInput(port, input, amount, emptyCarrier, keepRemainder, -1L).credited();
    }

    /** 退液记录和槽内残液缓存必须共用同一次回执的判定，避免同一份余液重复记账。 */
    public record FluidCredit(int credited, int retained) {}

    public FluidCredit confirmFluidInput(BlockPos3 port, ItemKey input, int amount, ItemKey emptyCarrier,
                                         boolean keepRemainder, long remainingUnreservedInventoryMb) {
        int need = remainingFluidsToLoad.getOrDefault(input, 0);
        if (need <= 0 || amount <= 0 || input == null || !input.isFluid())
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("未找到对应的流体投料需求");
        String name = input.getFluidName().toLowerCase(java.util.Locale.ROOT);
        boolean coversGroup = parallel != null && parallel.finishesSharedFeed(input,
                parallel.limit(port, input, need), amount, need);
        int credited = parallel == null ? Math.min(amount, need) : parallel.confirmPour(port, input, need, amount);
        // Only redistribute after the actual pour. No second trip or empty cell for a zero remainder.
        if (coversGroup) for (var other : parallel.hatches) {
            if (!other.equals(port)) credited += parallel.reassignToFedFurnaces(other, input, need - credited);
        }
        if (credited <= 0) throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("仓室配额已变化 @" + port);
        int remainingStageNeed = need - credited;
        remainingFluidsToLoad.put(input, remainingStageNeed);
        resetSharedInputProgress();
        recordPouredInputFluid(name, amount);
        boolean keep = keepRemainder && amount > credited
                && (remainingUnreservedInventoryMb >= 0L
                        ? canKeepInputWithSpareSupply(name, remainingUnreservedInventoryMb, remainingStageNeed)
                        : canKeepInput(name));
        if (isMultiblock()) {
            pouredHatchFluids.computeIfAbsent(port, ignored -> new LinkedHashMap<>()).merge(name, amount, Math::addExact);
            if (!keep && (parallel == null || !parallel.canShareFeed(input) || parallel.hatches.size() == 1))
                hatchReturns.poured(port, name, amount, credited);
        } else if (!keep && amount > credited) {
            if (borrowedFluid == null || name.equals(borrowedFluid)) {
                borrowedFluid = name;
                borrowedMb = Math.addExact(borrowedMb, amount - credited);
            } else furtherReturns.merge(name, amount - credited, Math::addExact);
        }
        if (!keep && amount > credited && emptyCarrier != null) {
            returnCarrier = emptyCarrier;
            returnCarriers.add(emptyCarrier);
        }
        lastFluidLoadStoppedByTankFull = false;
        return new FluidCredit(credited, keep ? amount - credited : 0);
    }

    private int returnedInputMb;

    int outstandingPour(String name) {
        return Math.max(0, getPouredInputFluidMb(name) - (name.equals(borrowedFluid) ? returnedInputMb : 0));
    }

    /** 计划耗量不是实际扣液量。独立输入槽最多可取回底液和本单实投量，分次抽取逐次扣减。 */
    private long returnLimit() {
        if (borrowedFluid == null || boundLine != null || parallel != null || assignedStation == null
                || assignedStation.type != StationType.GT_SINGLEBLOCK || stage.recipe.piped(borrowedFluid))
            return borrowedMb;
        return (long) getInitialStandingInputFluidMb(borrowedFluid)
                + getPouredInputFluidMb(borrowedFluid) - returnedInputMb;
    }

    public boolean matchesReturnLevel(int measured) {
        return measured >= borrowedMb && measured <= returnLimit();
    }

    /** A verified empty private tank has nothing left to collect. This is not a receipt. */
    public boolean retireEmptyInputRemainder() {
        if (borrowedMb <= 0 || borrowedFluid == null || assignedStation == null
                || assignedStation.type != StationType.GT_SINGLEBLOCK || boundLine != null || parallel != null
                || !isComplete() || hasRemainingInputsToLoad() || isDirectSolidifier() || castingSwitch != null
                || stage.recipe.piped(borrowedFluid) || getPouredInputFluidMb(borrowedFluid) < borrowedMb
                || getInitialStandingInputFluidMb(borrowedFluid) != 0) return false;
        reduceOutstandingFluid(borrowedMb);
        returnedInputMb = 0;
        return true;
    }

    public void confirmReturn(int amount) {
        confirmReturn(amount, borrowedMb);
    }

    public void confirmReturn(int amount, int before) {
        if (amount <= 0 || borrowedMb <= 0 || amount > returnLimit() || !matchesReturnLevel(before))
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("余液实收超过本次投料及原机同种底液");
        borrowedMb = before;
        int credited = Math.min(borrowedMb, amount);
        returnedInputMb = credited == borrowedMb ? 0 : Math.addExact(returnedInputMb, amount);
        reduceOutstandingFluid(credited);
    }

    private boolean runningBatchCharged;

    /** 收齐后机器又开了一批。仅扣已消耗的本机余液，产物仍须实际取到才入账。 */
    public boolean accountRunningBatch(int remainingMb) {
        if (runningBatchCharged || borrowedFluid == null || remainingMb < 0 || remainingMb >= borrowedMb
                || assignedStation == null || assignedStation.type != StationType.GT_SINGLEBLOCK
                || !isComplete() || parallel != null || isDirectSolidifier() || castingSwitch != null
                || stage.recipe.piped(borrowedFluid) || !directInput(ItemKey.fluid(borrowedFluid))) return false;
        int used = borrowedMb - remainingMb;
        if (used != FluidDelivery.forInput(stage, borrowedFluid).perBatch()) return false;
        runningBatchCharged = true;
        reduceOutstandingFluid(used);
        return true;
    }

    /** 控量有速度限制，事后对账没有。实收产物和输入槽扣液必须同时覆盖每个额外整批。 */
    public boolean reconcileExtraCast(int remainingMb) {
        if (extraCastItems > 0 || boundLine != null || parallel != null || assignedStation == null
                || assignedStation.type != StationType.GT_SINGLEBLOCK || hasRemainingInputsToLoad()
                || borrowedFluid == null || !furtherReturns.isEmpty() || remainingMb >= borrowedMb) return false;
        var input = ItemKey.fluid(borrowedFluid);
        if (isDirectSolidifier() ? !solidifierSettled || !FluidDelivery.ordinaryCellRecipe(stage, input)
                : !FluidDelivery.controlledInput(stage, input)) return false;
        var delivery = FluidDelivery.forInput(stage, borrowedFluid);
        int batches = delivery.extraBatches(plannedRemainder(delivery.perBatch()), remainingMb);
        long items = (long) batches * primaryPerBatch();
        long planned = ((long) stage.batches + extraFluidBatches) * primaryPerBatch();
        if (batches <= 0 || collectedOutput < Math.max(expectedHarvest(), planned) + items) return false;
        reduceOutstandingFluid(borrowedMb - remainingMb);
        extraCastItems = (int) items;
        return true;
    }

    private void reduceOutstandingFluid(int amount) {
        borrowedMb -= amount;
        if (borrowedMb == 0) {
            borrowedFluid = null;
            if (furtherReturns.isEmpty()) {
                returnCarrier = null;
                returnCarriers.clear();
            } else {
                borrowedFluid = furtherReturns.keySet().iterator().next();
                borrowedMb = furtherReturns.remove(borrowedFluid);
            }
        }
    }
    public final Map<BlockPos3, Map<String, Integer>> initialHatchFluids = new LinkedHashMap<>();
    public final Map<BlockPos3, Map<String, Integer>> pouredHatchFluids = new LinkedHashMap<>();
    public record OutputTank(BlockPos3 pos, TileEntity tile, int before) {
        public int available(int current, int remaining) {
            return Math.min(Math.max(0, remaining), Math.max(0, current - before));
        }
    }
    public final Map<BlockPos3, OutputTank> outputTanks = new LinkedHashMap<>();
    // 只观察直接接收产物的下游机器。读到它的输入不会增加背包实收。
    public WorldStation outputReceiver;
    MachineHandoff handoff;
    int forwardedOutput;
    private TileEntity receiverTile;

    public void observeReceiver(Minecraft mc, WorldStation next) {
        if (loadedOnce || !hasUntouchedInputs()) return;
        outputReceiver = next;
        if (next == null) {
            handoff = null;
            receiverTile = null;
            return;
        }
        var pos = next.getTelemetryPos();
        receiverTile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        handoff = new MachineHandoff(stage.recipe.primaryOutput);
        var observations = WorkshopObservations.get();
        observations.watch(next);
        handoff.observe(observations.sample(next), false);
    }

    boolean sameReceiver(Minecraft mc) {
        if (outputReceiver == null || receiverTile == null || receiverTile.isInvalid()) return false;
        var pos = outputReceiver.getTelemetryPos();
        return mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                && mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) == receiverTile;
    }
    public boolean outputBoxesChecked;
    // 本工序目标可能只是中间件。恢复快照按整单目标计数，清理时收到的同名旧货也要扣掉。
    ItemKey orderTarget;
    int previousTargetGained;
    public boolean checkingOldOutputs;
    final Map<BlockPos3, Integer> manualOutputFloor = new LinkedHashMap<>();
    // 接手前的进度不属于本单。异步等待仍占用原机，回访必须重新走清旧货与投料入口。
    public long oldBatchWake;
    public int restartVisits;
    /** 各炉投料前的 GT 显示结果。未变化的旧失败不能解释本批。 */
    public final Map<BlockPos3, String> priorRecipeReports = new LinkedHashMap<>();
    public int controllerProbes;
    private long lastBlastProgress = -1;

    public void recordMachineProgress() {
        controllerProbes = 0;
        lastBlastProgress = activityTick;
    }

    /** 运行灯只说明周期尚未结束。长时间没有实收或进度增长时，允许回控制器核对。 */
    public boolean needsBlastCheck() {
        return monitorsController() && loadedOnce && !isComplete()
                && (!hasRemainingInputsToLoad() || fedOutputStillDue()) && !waitingForFirstOutput() && !progressing()
                && lastBlastProgress >= 0 && activityTick - lastBlastProgress >= waitLimit(true);
    }

    private boolean monitorsController() {
        return assignedStation != null && (assignedStation.blast != null || assignedStation.isSteamMultiblock());
    }

    public boolean fedOutputStillDue() {
        return loadedOnce && stage.recipe.outputChance >= 10000 && !stage.recipe.hasChancedInputs()
                && (long) fullyFedBatches() * stage.recipe.primaryOutputCount > collectedOutput;
    }

    public int oldProgress = -1, oldStalledTicks, oldCycles;
    public boolean waitingOldBatch, creditedInputs;
    public final Map<Integer, Integer> displacedSlots = new LinkedHashMap<>();
    public final Map<Integer, Integer> displacedLevel = new LinkedHashMap<>();
    private int previousTargetBefore = -1;

    public void beforePreviousOutput(Minecraft mc) {
        if (orderTarget != null) previousTargetBefore = JobRecoveryManager.countTargetInInventory(mc, orderTarget);
    }

    public void confirmPreviousOutput(Minecraft mc) {
        if (previousTargetBefore < 0) return;
        int now = JobRecoveryManager.countTargetInInventory(mc, orderTarget);
        previousTargetGained += Math.max(0, now - previousTargetBefore);
        previousTargetBefore = -1;
    }

    public BlockPos3 inaccessibleOutputBox;
    /** [FIX-059]：是否已在首次装料前采样记录过机器输入流体槽的常备初始存量。 */
    public boolean recordedInitialInputTanks;
    /** [FIX-059]：本轮工序装料前机器输入流体槽原本已有的常备/管道输入流体毫桶基线（按小写流体注册名索引）。 */
    public final Map<String, Integer> initialStandingInputFluidMb = new LinkedHashMap<>();
    /** 本次已核对并抵扣的上单余量与管道常备液分开。 */
    public final java.util.Set<String> reusedRemainders = new java.util.HashSet<>();
    /** [FIX-059]：本轮工序由玩家容器实际倾倒进入机器输入流体槽的流体毫桶累计量（按小写流体注册名索引）。 */
    public final Map<String, Integer> pouredByRunInputFluidMb = new LinkedHashMap<>();

    /** 记录本工序首次倾倒前机器输入槽中已有的常备流体毫桶基线（同名流体仅首次写入生效）。 */
    public void recordInitialStandingInputFluid(String fluidName, int amountMb) {
        if (fluidName == null || fluidName.isEmpty() || amountMb <= 0) return;
        String key = fluidName.trim().toLowerCase(java.util.Locale.ROOT);
        if (!key.isEmpty()) {
            initialStandingInputFluidMb.putIfAbsent(key, amountMb);
        }
    }

    /** 累加本工序由玩家流体容器实际倒入机器输入槽的流体毫桶数。 */
    public void recordPouredInputFluid(String fluidName, int amountMb) {
        if (fluidName == null || fluidName.isEmpty() || amountMb <= 0) return;
        String key = fluidName.trim().toLowerCase(java.util.Locale.ROOT);
        if (!key.isEmpty()) {
            pouredByRunInputFluidMb.merge(key, amountMb, Integer::sum);
        }
    }

    /** 查询本工序开局前机器输入槽内记录的指定流体常备毫桶基线。 */
    public int getInitialStandingInputFluidMb(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return 0;
        return initialStandingInputFluidMb.getOrDefault(fluidName.trim().toLowerCase(java.util.Locale.ROOT), 0);
    }

    /** 查询本工序由玩家流体容器实际倒入机器输入槽的指定流体总毫桶数。 */
    public int getPouredInputFluidMb(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return 0;
        return pouredByRunInputFluidMb.getOrDefault(fluidName.trim().toLowerCase(java.util.Locale.ROOT), 0);
    }

    /**
     * 纯 Java 可无头测试的概率产出波次耗尽判定与轮询活跃标志复位契约（FIX-065 / BUG-065 / BUG-054）：
     * <ul>
     *   <li>仅当机器当前仍在运转、尚有未装填余料或机器输入槽内仍留有非催化剂原料时，才允许在部分收料关窗时重置短轮询标志 {@code sawActive}；</li>
     *   <li>一旦全部计划原料均已装机且机器输入槽已被彻底消耗清空并停机（{@code loadedOnce || everActiveOrCollected}），
     *       无论此前部分收料是否清空过 {@code sawActive}，也无论超频极速机器是否在 0 产出下瞬间跑完，均必须精准进入 {@code chancedShortfall} 自动补跑/差额重规划！</li>
     * </ul>
     */
    public static final class ChancedRunPolicy {
        private ChancedRunPolicy() {}

        public static boolean shouldResetPollSawActive(boolean hasRemainingInputsToLoad,
                                                       boolean hasNonCatalystInputInMachine,
                                                       boolean machineCurrentlyActive) {
            return machineCurrentlyActive || hasRemainingInputsToLoad || hasNonCatalystInputInMachine;
        }

        public static boolean isChancedBatchWaveExhausted(int outputChance,
                                                          boolean loadedOnce,
                                                          boolean everActiveOrCollected,
                                                          boolean hasRemainingInputsToLoad,
                                                          boolean hasNonCatalystInputInMachine,
                                                          boolean machineCurrentlyActive) {
            return outputChance < 10000
                    && (loadedOnce || everActiveOrCollected)
                    && !hasRemainingInputsToLoad
                    && !hasNonCatalystInputInMachine
                    && !machineCurrentlyActive;
        }
    }

    /**
     * 纯 Java 单方块固体产物提前完成与满组检测：
     * 当输出槽已有 {@code >= neededRem} 个产物，或多组工序（{@code expectedOutputCount > 64}）
     * 在输出槽中已攒满一整组（{@code >= 64}）时，立即前往收取。
     */
    public static boolean shouldVisitForSolidOutputSlot(int inOut, int neededRem, int expectedOutputCount, long sinceVisit) {
        return sinceVisit >= 40L
                && neededRem > 0
                && (inOut >= neededRem || (expectedOutputCount > 64 && inOut >= 64));
    }

    public ActiveMachineRun(ProductionPlan.PlannedStage stage, long nowTick) {
        this(stage, stage.station, nowTick);
    }

    public ActiveMachineRun(ProductionPlan.PlannedStage stage, WorldStation assignedStation, long nowTick) {
        this.stage = stage;
        this.assignedStation = assignedStation != null ? assignedStation : stage.station;
        this.loadedAtTick = nowTick;
        this.lastVisitTick = nowTick;
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (e.getValue() <= 0) continue;
            if (e.getKey().isFluid()) {
                remainingFluidsToLoad.put(e.getKey(), e.getValue());
            } else {
                remainingItemsToLoad.put(e.getKey(), e.getValue());
            }
        }
        this.catalystsToLoad.addAll(stage.requiredTools);
    }

    /** 仅按批次实际消耗的固体才能限产。编程电路和模具属于 requiredTools。 */
    public boolean hasSolidBatchLimit() {
        return hasSolidBatchLimit(stage);
    }

    public static boolean hasSolidBatchLimit(ProductionPlan.PlannedStage stage) {
        var inventoryOnly = stage.recipe.inventoryOnlyContainer();
        for (var entry : stage.consumedInputs.entrySet()) {
            ItemKey key = entry.getKey();
            if (key.isFluid() || key.isSmelteryFluid() || entry.getValue() < Math.max(1, stage.batches)) continue;
            if (inventoryOnly != null && inventoryOnly.accepts(key)) continue;
            if (stage.requiredTools.stream().noneMatch(tool -> tool.matches(key) || key.matches(tool))) return true;
        }
        return false;
    }


    /** 任一输入已扣减、催化剂已放入或机器已有进度时，不能把这一批重新派给其他机器。 */
    public boolean hasUntouchedInputs() {
        if (loadedOnce || sawActive || outputDrainReceipt != null || interruptedTransfer != null || !loadedBusItems.isEmpty()
                || everSawActivity || collectedOutput != 0 || !catalystsLoaded.isEmpty()
                || !catalystsToLoad.equals(stage.requiredTools) || !pouredByRunInputFluidMb.isEmpty()) return false;
        for (var input : stage.consumedInputs.entrySet()) {
            if (input.getValue() <= 0) continue;
            var remaining = input.getKey().isFluid() ? remainingFluidsToLoad : remainingItemsToLoad;
            if (!input.getValue().equals(remaining.get(input.getKey()))) return false;
        }
        return true;
    }

    /** 产量达标只表示可以停止投料。收回本轮模具和尾料后，调度器才能释放机器。 */
    public boolean isComplete() {
        return collectedOutput >= expectedHarvest();
    }

    public boolean isDirectSolidifier() {
        return boundLine == null && assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK
                && "gt.recipe.fluidsolidifier".equals(stage.recipe.machineId);
    }

    /** A removable mold with a known owner can limit a whole-cell pour. A small initial balance
     * must have been credited in full and be consumed by the very first cycle. */
    public boolean canWatchMold(String fluid, int need, int amount) {
        if (!isDirectSolidifier() || parallel != null || !SolidifierCycle.canMeter(assignedStation, stage.recipe)
                || stage.consumedInputs.size() != 1 || stage.requiredTools.size() != 1
                || !catalystsToLoad.isEmpty() || !(catalystsLoaded.equals(stage.requiredTools)
                        || catalystsLoaded.isEmpty() && mountedMold != null && !mountedMold.held())
                || loadedOnce || sawActive || everSawActivity || collectedOutput != 0 || hasFluidReturns()
                || need <= 0 || amount <= need
                || getPouredInputFluidMb(fluid) != 0) return false;
        var only = stage.consumedInputs.entrySet().iterator().next();
        int perBatch = FluidDelivery.forInput(stage, fluid).perBatch();
        int initial = getInitialStandingInputFluidMb(fluid);
        if (stage.recipe.piped(fluid) || amount > assignedStation.inputFluidVolume(
                SolidifierCycle.standardCapacity(assignedStation)) - initial) return false;
        if (initial > 0 && (sharedFluidDemand.contains(fluid) || sharedFluidDemandMb.getOrDefault(fluid, 0) > 0
                || stage.recipe.piped(fluid))) return false;
        return only.getKey().isFluid() && only.getKey().getFluidName().equalsIgnoreCase(fluid)
                && only.getValue() - initial == need && remainingFluidsToLoad.getOrDefault(only.getKey(), 0) == need
                && initial < perBatch && amount - need >= perBatch;
    }

    /** 余液足以再开工时，必须持续观察到取模或开关控量结束。 */
    public boolean watchingMold() {
        if (!isDirectSolidifier() || borrowedMb <= 0 || borrowedFluid == null
                || catalystsLoaded.isEmpty() && castingSwitch == null) return false;
        int perBatch = FluidDelivery.forInput(stage, borrowedFluid).perBatch();
        return perBatch > 0 && borrowedMb >= perBatch;
    }

    public boolean canReleaseStation() {
        if (castingSwitch != null || mountedMold != null && mountedMold.held()) return false;
        if (!lineOutputsComplete() || hasFluidReturns() || needsResupply() || interruptedTransfer != null || outputDrainReceipt != null) return false;
        if (boundLine == null && isMultiblock()) {
            return !outputBlockedByInventory && catalystsLoaded.isEmpty() && pendingOutputBuses().isEmpty();
        }
        if (usesMachineIo() && !catalystsLoaded.isEmpty()) return false;
        if (assignedStation != null && assignedStation.type == StationType.ENDER_IO)
            return !outputBlockedByInventory && (!EnderIoMachine.SAG.id.equals(assignedStation.machineId) || sagSettled);
        if (boundLine != null || assignedStation == null || assignedStation.type != StationType.GT_SINGLEBLOCK) return true;
        return !outputBlockedByInventory && catalystsLoaded.isEmpty()
                && (!isDirectSolidifier() || solidifierSettled);
    }

    public boolean hasRemainingInputsToLoad() {
        // 外置物品箱只运送消耗品，常驻模具不会通过管道反复投放。
        if ((!usesMachineIo() || needsDirectInputs()) && !catalystsToLoad.isEmpty()) return true;
        for (int v : remainingItemsToLoad.values()) {
            if (v > 0) return true;
        }
        for (int v : remainingFluidsToLoad.values()) {
            if (v > 0) return true;
        }
        return false;
    }

    public boolean locksTool(ItemKey tool) {
        if (tool == null) return false;
        for (ItemKey c : catalystsLoaded) {
            if (c.matches(tool) || tool.matches(c)) return true;
        }
        for (ItemKey c : catalystsToLoad) {
            if (c.matches(tool) || tool.matches(c)) return true;
        }
        return false;
    }

    public boolean isWorkingInWorld(Minecraft mc) {
        if (mc == null || mc.theWorld == null || assignedStation == null) return false;
        BlockPos3 tpos = assignedStation.getTelemetryPos();
        TileEntity te = mc.theWorld.getTileEntity(tpos.x, tpos.y, tpos.z);
        if (assignedStation.type == StationType.ENDER_IO) return EnderIoMachine.active(te);
        if (assignedStation.type == StationType.RAILCRAFT_COKE_OVEN && te != null) {
            return MachineProcessAction.isRailcraftCokeOvenCooking(te);
        }
        if (te instanceof TileEntityFurnace) {
            TileEntityFurnace furnace = (TileEntityFurnace) te;
            net.minecraft.item.ItemStack output = furnace.getStackInSlot(2);
            if (output != null && ItemKeyAdapter.stackMatches(output, stage.recipe.primaryOutput)
                    && (output.stackSize >= stage.expectedOutputCount - collectedOutput
                    || output.stackSize >= output.getMaxStackSize())) {
                return false;
            }
            if (furnace.isBurning()) return true;
            return mc.theWorld.getBlock(tpos.x, tpos.y, tpos.z)
                    == net.minecraft.init.Blocks.lit_furnace;
        }
        if (parallel != null) return countActiveControllers(mc) > 0;
        return processing(assignedStation, GtMachineInspector.isMachineActive(te));
    }

    public static boolean processing(WorldStation station, boolean lamp) {
        if (station == null || station.type != StationType.GT_SINGLEBLOCK
                && station.type != StationType.GT_MULTIBLOCK) return lamp;
        var sample = WorkshopObservations.get().sample(station);
        return sample == null ? lamp : sample.processing(System.currentTimeMillis(), lamp);
    }

    private int countActiveControllers(Minecraft mc) {
        int count = 0;
        litMember = null;
        for (WorldStation member : parallel.members) {
            BlockPos3 p = member.pos;
            if (processing(member, GtMachineInspector.isMachineActive(mc.theWorld.getTileEntity(p.x, p.y, p.z)))) {
                if (count == 0) litMember = member;
                count++;
            }
        }
        return count;
    }

    int controllerCount() {
        return parallel == null ? 1 : parallel.members.size();
    }

    public boolean usesMachineIo() {
        return boundLine != null && boundLine.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY;
    }

    public boolean usesExternalInput() {
        return usesMachineIo() && stage.consumedInputs.keySet().stream().anyMatch(boundLine::routesInput);
    }

    public boolean usesExternalOutput() {
        return usesMachineIo() && boundLine.routesOutput(stage.recipe.primaryOutput);
    }

    public boolean directInput(ItemKey key) {
        return !usesMachineIo() || !boundLine.routesInput(key);
    }

    public boolean needsDirectInputs() {
        return stage.consumedInputs.keySet().stream().anyMatch(this::directInput);
    }

    public boolean pendingInput(boolean direct) {
        for (var items : List.of(remainingItemsToLoad, remainingFluidsToLoad))
            for (var entry : items.entrySet()) if (entry.getValue() > 0 && directInput(entry.getKey()) == direct) return true;
        return false;
    }

    /** 外置箱只能装下一批时，也要及时补齐机内投入，避免机器与进料箱相互等待。 */
    public boolean readyForDirectLoad() {
        if (!usesMachineIo() || isComplete()) return false;
        if (!pendingInput(false)) return pendingInput(true) || !loadedOnce;
        if (!pendingInput(true)) return false;
        var external = ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(stage.batches,
                stage.consumedInputs, remainingItemsToLoad, remainingFluidsToLoad, boundLine::routesInput);
        return external > batchesAvailableForHarvest();
    }

    /** 只有同一条有效产线的本次派工可以操作未代理的通道。 */
    public boolean directOperationPermitted() {
        var rules = com.gtnhrts.world.StorageAccessConfig.get();
        if (!usesMachineIo()) return rules.canOperateDirectly(assignedStation);
        return boundLine.ownsMachine(assignedStation.pos) && (needsDirectInputs() || !usesExternalOutput())
                && rules.isLinePermitted(boundLine) && rules.isPublicStationPermitted(assignedStation, null);
    }

    /** 只绑定出料口时，必须先看过旧货，才允许直接向机器投第一批料。 */
    public boolean needsOutputCheckBeforeDirectLoad() {
        return usesExternalOutput() && !usesExternalInput() && !loadedOnce && baselineOutputSnapshot.isEmpty();
    }

    /** 直投机器没有输入箱的搬运回执，按机器已确认的每种原料数量核算完整批次。 */
    public int batchesAvailableForHarvest() {
        if (!usesMachineIo() && (boundLine == null || boundLine.mode != ProductionLine.Mode.BLACK_BOX)) return stage.batches;
        if (usesExternalInput() && !needsDirectInputs()) return fedShadowBatches;
        return ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                stage.batches, stage.consumedInputs, remainingItemsToLoad, remainingFluidsToLoad);
    }

    public MachineIoProgress machineIo() {
        if (machineIo == null) {
            long items = stage.expectedOutputCount;
            for (int count : remainingItemsToLoad.values()) items += count;
            machineIo = new MachineIoProgress(loadedAtTick, estimatedAssignedDurationTicks(), items);
        }
        return machineIo;
    }

    public void updateActivity(Minecraft mc, long nowTick) {
        int count = parallel != null && mc != null && mc.theWorld != null
                ? countActiveControllers(mc) : (isWorkingInWorld(mc) ? 1 : 0);
        if (mc != null && mc.theWorld != null) observeWorkshop(System.currentTimeMillis());
        observeActivity(count, nowTick);
        inTransit = false;
        if (loadedOnce && !checkingOldOutputs && boundLine == null && !isComplete() && assignedStation != null
                && mc != null && mc.theWorld != null && stage.recipe.kind == RecipeStep.Kind.GT_MACHINE) {
            boolean fluid = stage.recipe.primaryFluidInTank();
            Iterable<BlockPos3> sources = !isMultiblock() ? List.of(assignedStation.getTelemetryPos())
                    : parallel == null ? (fluid ? assignedStation.outputHatches : assignedStation.outputBuses)
                    : (fluid ? parallel.outputs : parallel.outputBuses);
            inTransit = transit.observe(mc.theWorld, sources, stage.recipe.primaryOutput, collectedOutput);
        }
    }

    // 暂停和执行时读相同的真实端口与机器样本。这里不推进调度、不点窗口、不改变订单实收。
    void observeWorkshop(long now) {
        advancingMember = null;
        memberClocks.clear();
        if (assignedStation != null && (boundLine == null || usesMachineIo())
                && stage.recipe.kind == RecipeStep.Kind.GT_MACHINE) {
            var observations = WorkshopObservations.get();
            if (parallel != null || usesMachineIo()) {
                // 各控制器分别校时，共用出口的库存只读一次。代理产线仍以绑定的出口为准。
                if (!loadedOnce) observedSince = 0;
                else if (observedSince == 0) observedSince = now;
                for (var member : parallel == null ? List.of(assignedStation) : parallel.members) {
                    observations.watch(member);
                    var sample = observations.sample(member);
                    if (loadedOnce && advancing(sample, now)) advancingMember = sample;
                    if (loadedOnce && parallel != null && sample != null && sample.current().observedMs() >= observedSince)
                        memberClocks.add(sample);
                }
            } else {
                observations.watch(assignedStation);
                if (outputReceiver != null) {
                    observations.watch(outputReceiver);
                    if (handoff != null) handoff.observe(observations.sample(outputReceiver), loadedOnce || creditedInputs);
                }
                observeReading(observations.sample(assignedStation), now);
            }
            if (loadedOnce && boundLine == null && isMultiblock() && now - portsObservedAt >= 250) {
                long since = Math.max(observedSince, now - MachineReading.VALID_MS);
                observePorts(bays(false, since), bays(true, Math.max(since, visitFinishedMs + 1)), now);
            }
        }
    }

    void observeReading(MachineReading.Sample sample, long now) {
        reading = null;
        observedOutput = 0;
        if (!loadedOnce) {
            observedSince = 0;
            sampledCycle = false;
            return;
        }
        if (observedSince == 0) observedSince = now;
        if (sample == null || sample.current().observedMs() < observedSince || !sample.current().recent(now)) return;
        reading = sample;
        sampledCycle = true;
        if (sample.current().interrupted() || sample.stalled()) cycle.invalidate();
        var work = sample.current().work();
        if (!sample.conflict() && assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK
                && Boolean.TRUE.equals(work.active()) && work.total() != null && work.total() > 0)
            observedSingleCycle = work.total();
        if (sample.conflict() || isSteamProcess()) return;
        for (var content : sample.current().outputs()) {
            if (stage.recipe.primaryOutput.equals(content.key())) observedOutput = StageSupplies.add(observedOutput, content.amount());
        }
    }

    MachineReading.Sample reading() {
        return reading != null && reading.current().recent(System.currentTimeMillis()) ? reading : null;
    }

    public boolean progressing() {
        long now = System.currentTimeMillis();
        return advancing(reading, now) || advancing(advancingMember, now);
    }

    private boolean advancing(MachineReading.Sample sample, long now) {
        // 运行灯与进度可能不同步。连续增长只用于避免误停，冲突样本不能用于估算交付时间。
        return sample != null && sample.previous() != null
                && sample.previous().observedMs() >= observedSince && sample.progressing(now);
    }

    boolean unreliableReading() {
        var sample = reading();
        return sample != null && sample.unreliable();
    }

    long observedRemaining(long now) {
        if (reading == null || !loadedOnce || activeControllers != 1 || controllerCount() != 1
                || hasRemainingInputsToLoad() || stage.recipe.outputChance < 10000 || stage.recipe.hasChancedInputs()
                || chancedShortfall || interruptedTransfer != null || outputBlockedByInventory || isSteamProcess()) return -1;
        return reading.deliveryTicks(stage.recipe.primaryOutput, expectedHarvest() - collectedOutput, observedSince, now);
    }

    void observeActivity(int count, long nowTick) {
        activityTick = nowTick;
        if (checkingOldOutputs && !loadedOnce && !isMultiblock()) return;
        if (loadedOnce && monitorsController()
                && (lastBlastProgress < 0 || progressing())) recordMachineProgress();
        cycle.observe(this, nowTick, count);
        if (count > 0) {
            lastMultiblockActivity = nowTick;
            if (isMultiblock()) emptyCollectVisits = 0;
        }
        if (count < activeControllers) controllerStoppedAt = nowTick;
        // 相邻两批之间可能短暂熄灯，重新启动后旧的停机时间不能触发整批验货。
        if ((steamWaveEnd >= 0 || pickup.tracking()) && count == controllerCount()) controllerStoppedAt = -1;
        activeControllers = count;
        // 大单首批就能开工。首批固体、液体和工具到齐后开始计时，开关窗口和后续补料不能续期。
        if (firstOutputDue < 0 && loadedOnce && boundLine == null && assignedStation != null
                && (assignedStation.type == StationType.GT_SINGLEBLOCK || isMultiblock())
                && stage.recipe.outputChance >= 10000 && !stage.recipe.hasChancedInputs()
                && catalystsToLoad.isEmpty() && fullyFedBatches() > 0) {
            firstOutputDue = nowTick + Math.max(40, WorldStation.estimateDurationTicksOn(assignedStation, stage.recipe, 1));
        }
        if (firstOutputDue > 0 && nowTick >= firstOutputDue) firstOutputDue = 0;
        boolean active = count > 0;
        if (usesMachineIo()) machineIo().observe(nowTick, advancingMember != null || active && !needsBlastCheck());
        if (autoFeed != null) autoFeed.observe(active || advancingMember != null, collectedOutput, System.currentTimeMillis());
        if (active) {
            sawActive = true;
            everSawActivity = true;
        }
    }

    // A partial load can already produce whole batches. A light or stock alone grants no quota.
    int uncollectedFedOutput() {
        if (stage.consumedInputs.isEmpty()) return loadedOnce ? Math.max(0, stage.expectedOutputCount - collectedOutput) : 0;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L,
                (long) fullyFedBatches() * primaryPerBatch() - collectedOutput));
    }

    int fullyFedBatches() {
        return ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                stage.batches, stage.consumedInputs, remainingItemsToLoad, remainingFluidsToLoad);
    }

    /** 首批投齐但信号可能滞后。期间仍可随时开窗收货，不能把短暂空窗判成停机。 */
    public boolean waitingForFirstOutput() {
        return firstOutputDue > 0 && collectedOutput == 0
                && inaccessibleOutputBox == null && !outputBlockedByInventory && interruptedTransfer == null;
    }

    /** 基于动态分配工作站计算的超频后预计运行耗时（支持更高电压等级的并行同型机器）。 */
    public int estimatedAssignedDurationTicks() {
        if (stage == null) return 20;
        if (assignedStation != null && assignedStation.tier > 0) {
            return WorldStation.estimateDurationTicksOn(assignedStation, stage.recipe, stage.batches);
        }
        return stage.estimatedDurationTicks();
    }

    public int waitLimit(boolean stalled) {
        int floor = stalled ? com.gtnhrts.RtsConfig.machineStallTimeoutTicks : com.gtnhrts.RtsConfig.machineWaitTimeoutTicks;
        long estimate = WorldStation.estimateDurationTicksOn(assignedStation, stage.recipe, stalled ? 1 : stage.batches);
        int factor = isMultiblock() ? 2 : 1;
        return (int) Math.min(Integer.MAX_VALUE, Math.max((long) floor * factor,
                Math.max(estimate * 2L, (long) stage.recipe.durationTicks * (stalled ? 1 : stage.batches))
                        + (stalled ? 100 : 1200) * factor));
    }

    /** 蒸汽单方块/多方块（研磨、压缩、锻造锤、合金炉、提取机、蒸汽熔炉）使用确定性节拍与控制器状态等候。 */
    boolean isSteamProcess() {
        if (assignedStation == null || stage == null) return false;
        return MachineTimingModel.isDeterministicSteamMachine(
                stage.recipe.machineId,
                stage.recipe.producesFluid(),
                boundLine != null,
                assignedStation.isBronzeSteam(),
                assignedStation.isHighPressureSteam(),
                assignedStation.isSteamMultiblock());
    }

    public boolean willSaturateOutputSlot() {
        return saturatesOutputSlot;
    }

    /** 只从本次已实投的批次推算下一次验货时刻，不能把未投的原料计入等待。 */
    void finishVisit(long now) {
        lastVisitTick = now;
        visitFinishedMs = System.currentTimeMillis();
        pickup.visit(this, now);
        if (pickup.tracking()) {
            // 刚才窗口中、取走之前的存量不能催促下一趟收货。
            observedSince = visitFinishedMs;
            observedOutput = visibleInPorts = 0;
            inputPorts = List.of();
            portsObservedAt = 0;
            outputSpace = OutputSpace.UNKNOWN;
            outletsEmpty = false;
            memberClocks.clear();
        }
        long scheduled = solidRefillAt;
        long previousEnd = solidWaveEnd;
        solidRefillAt = solidWaveEnd = -1;
        if (!loadedOnce || assignedStation == null || boundLine != null) return;
        boolean steam = isSteamProcess();
        // A deterministic solid input can be topped up before a slow machine runs dry. The
        // clock is only a reason to bring stock. The container still confirms every movement.
        boolean solid = assignedStation.type == StationType.GT_SINGLEBLOCK && stage.consumedInputs.size() == 1
                && !stage.recipe.producesFluid() && !stage.recipe.hasChancedInputs() && stage.recipe.outputChance >= 10000;
        boolean refill = solid && remainingItemsToLoad.values().stream().anyMatch(n -> n > 0);
        if (!steam && !refill) return;
        int fed = fullyFedBatches();
        int perBatch = Math.max(1, stage.recipe.primaryOutputCount);
        int received = collectedOutput / perBatch;
        int batches = fed - received;
        if (assignedStation.type == StationType.GT_SINGLEBLOCK) {
            batches = Math.min(batches, Math.max(1, 64 / perBatch));
        }
        int controllers = Math.max(1, controllerCount());
        long rounds = (Math.max(0L, batches) + controllers - 1) / controllers;
        int cycle = steam && observedSingleCycle > 0 ? observedSingleCycle
                : WorldStation.estimateDurationTicksOn(assignedStation, stage.recipe, 1);
        long wave = rounds * cycle;
        if (solid && controllers == 1 && batches > 0 && batches == fed - received) {
            // A top-up does not restart the batch already in the machine. Keep its remaining
            // ticks only while the observed output agrees with the previous single-slot estimate.
            long oldWork = (long) (lastFedBatches - received) * cycle;
            long left = previousEnd - now;
            if (activeControllers == 1 && fed >= lastFedBatches && left > 0
                    && left <= oldWork && oldWork - left < cycle) {
                wave -= oldWork - left;
            }
            solidWaveEnd = now + wave;
        }
        if (steam) {
            var schedule = MachineTimingModel.computeSteamWaveSchedule(now, fed, collectedOutput, perBatch,
                    assignedStation.type == StationType.GT_SINGLEBLOCK, controllers, cycle);
            saturatesOutputSlot = schedule.willSaturateOutputSlot();
            steamWaveEnd = now + wave;
            steamWaveDeadline = saturatesOutputSlot ? schedule.activeDeadlineTick()
                    : steamWaveEnd + ProductionJob.FurnaceSuspendPolicy.MAX_OVERTIME_VERIFY_TICKS;
        }
        // Do not re-arm after a probe with no new confirmed input. Leave short jobs alone.
        if (refill && fed > lastFedBatches && wave >= StagePriority.LONG_OPERATION) {
            solidRefillAt = now + wave - Math.min(80, wave / 2);
        } else if (refill && scheduled > now && fed == lastFedBatches && batches > 0) {
            // An earlier output inspection did not consume or postpone the scheduled delivery.
            solidRefillAt = scheduled;
        }
        lastFedBatches = fed;
    }

    /** A scheduled delivery can be due while the previous wave is still running. */
    boolean refillWaveDue(long tick) {
        return furnaceWaveDue(tick) || solidRefillDue(tick);
    }

    boolean solidRefillDue(long tick) {
        return solidRefillAt >= 0 && tick >= solidRefillAt && !isComplete() && !chancedShortfall
                && !outputBlockedByInventory && interruptedTransfer == null && outputDrainReceipt == null
                && emptyCollectVisits == 0 && waitingForCellsVisits == 0 && hasRemainingInputsToLoad();
    }

    /** 估算熔炉/机器挂起倒计时所需的剩余加工 tick 数（Bug #15）。 */
    /** 排程可以参考上次实测速度，验货、超时和重试仍用原有时钟。 */
    long scheduledRemaining(long nowTick) {
        if (stage == null || assignedStation == null || boundLine != null || isSteamProcess()
                || stage.recipe.kind != com.gtnhrts.production.recipe.RecipeStep.Kind.GT_MACHINE)
            return estimateRemainingTicks(nowTick);
        long live = observedRemaining(System.currentTimeMillis());
        return live >= 0 ? live : cycle.remaining(this, nowTick);
    }

    public long estimateRemainingTicks(long nowTick) {
        if (stage == null) return 0L;
        if (steamWaveEnd >= 0) return Math.max(0L, steamWaveEnd - nowTick);
        long totalEst = estimatedAssignedDurationTicks();
        long elapsed = Math.max(0L, nowTick - loadedAtTick);
        return Math.max(0L, totalEst - elapsed);
    }

    /** 加工信号可能滞后。控制器部分停机后提前核对，持续运行时也要定期检查实际输出。 */
    static long nextOutputCheck(long lastVisit, long stoppedAt, int estimatedTicks, int controllers) {
        long estimate = (long) estimatedTicks / Math.max(1, controllers);
        long periodic = lastVisit + Math.max(100L, Math.min(300L, estimate + 20L));
        return stoppedAt > lastVisit ? Math.min(periodic, Math.max(lastVisit + 20, stoppedAt + 5)) : periodic;
    }

    boolean steamStopPending(long now) {
        return steamWaveEnd >= 0 && activeControllers == 0 && controllerStoppedAt > lastVisitTick
                && now < controllerStoppedAt + 5;
    }

    int visibleInput(ItemKey key, long now) {
        var sample = reading();
        int inSlots = sample != null && !sample.conflict() ? amount(sample.current().inputs(), key) : 0;
        return now - portsObservedAt < 500 ? Math.max(inSlots, amount(inputPorts, key)) : inSlots;
    }

    private static int amount(List<MachineReading.Content> contents, ItemKey key) {
        int total = 0;
        for (var content : contents) if (key.equals(content.key())) total = StageSupplies.add(total, content.amount());
        return total;
    }

    int visibleOutput(long now) {
        int slot = reading != null && !reading.conflict() && reading.current().recent(now) ? observedOutput : 0;
        return now - portsObservedAt < 500 ? Math.max(slot, visibleInPorts) : slot;
    }

    private boolean pickupStopPending(long now) {
        return pickup.tracking() && activeControllers == 0 && controllerStoppedAt > lastVisitTick
                && now < controllerStoppedAt + 5 && !progressing();
    }

    private long outputCheckAt() {
        if (pickup.due() >= 0) return pickup.due();
        // 蒸汽机在连续加工中无需每 5～15 秒重开窗口；输出槽将满 64 时提前 12 tick 预掏空，末波按停机信号或兜底死线收取。
        if (steamWaveEnd >= 0 && activeControllers > 0 && controllerStoppedAt <= lastVisitTick) {
            return steamWaveDeadline >= 0
                    ? steamWaveDeadline
                    : steamWaveEnd + ProductionJob.FurnaceSuspendPolicy.MAX_OVERTIME_VERIFY_TICKS;
        }
        return nextOutputCheck(lastVisitTick, controllerStoppedAt, estimatedAssignedDurationTicks(), controllerCount());
    }

    // 只让本次访问之后的新读数提前唤醒收货。能看到成品不代表已装进背包。
    private boolean outputReady(long tick) {
        if (tick <= lastVisitTick || !loadedOnce || checkingOldOutputs || emptyCollectVisits != 0
                || outputBlockedByInventory || waitingForCellsVisits > 0 || hasRemainingInputsToLoad()) return false;
        int need = expectedHarvest() - collectedOutput;
        if (need <= 0) return false;
        long now = System.currentTimeMillis();
        if (portsObservedAt > visitFinishedMs && now - portsObservedAt < 500 && visibleInPorts >= need) return true;
        return reading != null && !reading.conflict() && reading.current().observedMs() > visitFinishedMs
                && reading.current().recent(now) && observedOutput > 0
                && (observedOutput >= need || Boolean.TRUE.equals(reading.current().work().outputBlocked()));
    }

    boolean checksMachineOutput() {
        return loadedOnce && boundLine == null && assignedStation != null
                && (assignedStation.type == StationType.GT_SINGLEBLOCK || isMultiblock()
                    || assignedStation.type == StationType.RAILCRAFT_COKE_OVEN || assignedStation.type == StationType.ENDER_IO);
    }

    /** 这是下次调度检查的时间，不承诺机器一定已经完工。 */
    long ticksToOutputCheck(long now) {
        if (!checksMachineOutput()) return -1;
        if (isComplete() || !steamStopPending(now) && outputReady(now)) return 0;
        if (steamStopPending(now) || pickupStopPending(now)) return controllerStoppedAt + 5 - now;
        int estimate = estimatedAssignedDurationTicks();
        long due = outputCheckAt();
        if (activeControllers == 0 && pickup.due() < 0) {
            long idleWait = sawActive ? 5L : Math.max(25L, Math.min(80L, (long) estimate + 10));
            due = Math.min(due, lastVisitTick + idleWait);
        }
        return Math.max(0L, due - now);
    }

    String outputWaitText(long now) {
        long ticks = ticksToOutputCheck(now);
        if (ticks < 0) return "";
        String counts = RtsI18n.zhEn("已收 ", "Collected ") + collectedOutput + "/" + expectedHarvest();
        if (isComplete()) return counts + RtsI18n.zhEn(" · 正在收尾", " · Finishing");
        if (outputBlockedByInventory) return counts + RtsI18n.zhEn(" · 等待背包空间", " · Need inventory space");
        if (waitingForCellsVisits > 0) return counts + RtsI18n.zhEn(" · 等待空容器", " · Need empty containers");
        if (hasRemainingInputsToLoad()) return counts + RtsI18n.zhEn(" · 等待补料", " · Waiting for inputs");
        if (ticks == 0) return counts + RtsI18n.zhEn(" · 待核对产物", " · Output check due");
        long seconds = (ticks + 19L) / 20L;
        return counts + RtsI18n.zhEn(" · " + seconds + "秒后核对产物", " · Check output in " + seconds + "s");
    }

    /** 仅用于已通过收货资格和防烫检查的候选。补投和等待空单元的工序仍按原规则调度。 */
    boolean prioritizeOutputVisit(long now) {
        if (!checksMachineOutput()) return false;
        if (isComplete()) return true;
        if (hasRemainingInputsToLoad() || waitingForCellsVisits > 0 || outputBlockedByInventory) return false;
        return ticksToOutputCheck(now) == 0;
    }

    String controllerSummary() {
        return "运行控制器=" + activeControllers + "/" + controllerCount()
                + " 最近停机tick=" + controllerStoppedAt + " 上次访问tick=" + lastVisitTick;
    }

    /**
     * 判断当前异步运行的工作站是否应当前往访问，以收取已完成产物或补充剩余输入。
     *
     * <p>共用总线的机器可以先收取已完成的部分，其余机器按停机、补料或输出容量决定访问时间。
     */
    // A furnace can only hold one stack. The full order can be hours longer than
    // the wave actually loaded, and the fire can stay lit after the last item.
    boolean furnaceWaveDue(long now) {
        if (!loadedOnce || assignedStation == null || assignedStation.type != StationType.VANILLA_FURNACE
                || stage.recipe.kind != RecipeStep.Kind.SMELTING || stage.consumedInputs.size() != 1
                || boundLine != null || isComplete()) return false;
        var input = stage.consumedInputs.entrySet().iterator().next();
        long pending = Math.max(0, remainingItemsToLoad.getOrDefault(input.getKey(), 0));
        long total = Math.max(1, input.getValue());
        long unloaded = (pending * stage.batches + total - 1) / total;
        long queued = stage.batches - unloaded - collectedOutput / Math.max(1, stage.recipe.primaryOutputCount);
        if (queued <= 0) return false;
        int perBatch = WorldStation.estimateDurationTicksOn(assignedStation, stage.recipe, 1);
        return now - lastVisitTick >= Math.max(10L, queued * perBatch);
    }

    IdleDispatchGate.Machine idleSignal(Minecraft mc, long nowTick) {
        int output = 0;
        if (assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK) {
            ItemKey key = stage.recipe.primaryOutput;
            output = stage.recipe.primaryFluidInTank()
                    ? GtMachineInspector.getSingleblockOutputFluidAmount(mc.theWorld, assignedStation.pos, key.getFluidName())
                    : GtMachineInspector.getSingleblockOutputItemCount(mc.theWorld, assignedStation.pos, key);
        } else if (assignedStation != null && assignedStation.type == StationType.VANILLA_FURNACE) {
            var pos = assignedStation.getTelemetryPos();
            if (mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) instanceof TileEntityFurnace furnace) {
                var stack = furnace.getStackInSlot(2);
                if (stack != null) output = stack.stackSize;
            }
        }
        return new IdleDispatchGate.Machine(stage.stageIndex, activeControllers, collectedOutput, output,
                isReadyForVisit(mc, nowTick, output), refillWaveDue(nowTick) && !steamStopPending(nowTick),
                isComplete(), outputBlockedByInventory);
    }

    public boolean isReadyForVisit(Minecraft mc, long nowTick) {
        return isReadyForVisit(mc, nowTick, null);
    }

    private boolean isReadyForVisit(Minecraft mc, long nowTick, Integer sampledOutput) {
        if (oldBatchWake > 0) return nowTick >= oldBatchWake;
        if (lineOutputsComplete() || outputDrainReceipt != null || interruptedTransfer != null) return true;
        if (waitingForInput() || awaitingBusSupply && hasDirectSolidsToLoad()) return true;
        if (boundLine != null) {
            return isProductionLineReadyForVisit(mc, nowTick);
        }
        boolean active = (sampledOutput == null ? isWorkingInWorld(mc) : activeControllers > 0)
                || pickup.due() >= 0 && progressing();
        if (active) {
            sawActive = true;
            everSawActivity = true;
        }
        if (steamStopPending(nowTick)) return false;
        long sinceVisit = nowTick - lastVisitTick;
        if (outputReady(nowTick)) return true;
        // 大单仍按批收取。未知容量才用普通一组作为提示，已测得的大总线无需每 64 个就跑一趟。
        if (sinceVisit >= 40 && loadedOnce && !checkingOldOutputs && emptyCollectVisits == 0
                && !outputBlockedByInventory && !hasRemainingInputsToLoad() && !stage.recipe.primaryOutput.isFluid()
                && !outputSpace.measured() && visibleOutput(System.currentTimeMillis()) >= 64) return true;
        boolean paced = pickup.due() >= 0;
        if (sinceVisit >= 10 && reading() != null && !reading.conflict()
                && Boolean.TRUE.equals(reading.current().work().outputBlocked())) return true;
        // 与空访计数共用两秒间隔。新产物或补料仍可随时唤醒，不反复查同一次停机。
        if (isMultiblock() && lastMultiblockVisit >= 0 && nowTick - lastMultiblockVisit < 40
                && emptyCollectVisits > 0 && lastPrimary.isEmpty() && !hasRemainingInputsToLoad()
                && visibleOutput(System.currentTimeMillis()) == 0 && !outputBlockedByInventory) return false;
        if (awaitingDelivery() && visibleOutput(System.currentTimeMillis()) <= 0) return false;
        if (pickupStopPending(nowTick)) return false;
        if (checksMachineOutput() && nowTick >= outputCheckAt()) return true;

        // 关闭容器后槽位可能未同步，到预计时间后重新开窗核对产物。
        if (loadedOnce && assignedStation != null && assignedStation.type == StationType.VANILLA_FURNACE
                && (furnaceWaveDue(nowTick) || estimateRemainingTicks(nowTick) == 0) && sinceVisit >= 10) {
            return true;
        }
        // 1. 机器此前处于运行态且刚刚彻底加工完毕 -> 立即收取！
        if (sawActive && !active && sinceVisit >= 5) {
            return true;
        }
        // 2. 机器当前未激活（可能在首次观测前就已极速完成，或处于空闲/待检查状态）
        if (!active) {
            int expected = stage != null ? estimatedAssignedDurationTicks() : 30;
            int waitIdle = Math.max(25, Math.min(80, expected + 10));
            if (sinceVisit >= waitIdle) {
                return true;
            }
        }
        // 3. 机器仍需补充更多输入原料（多组固体或多槽流体批次）：
        //    - 固体输入：等待机器处理完当前组（!active）且服务端已运行至少 >=25 tick 启动加工！
        //    - 流体输入：若机器流体槽容量小于所需总流体量，允许每 15 秒（300 tick）补液一次。
        if (hasRemainingInputsToLoad()) {
            if (!active && sinceVisit >= (sawActive ? 5 : 25)) return true;
            boolean hasFluidRem = false;
            for (int v : remainingFluidsToLoad.values()) {
                if (v > 0) { hasFluidRem = true; break; }
            }
            // [FIX-034]：若上次因机器流体槽已满而停倒，则等待 300 tick（15 秒）供机器消耗；
            // 若仅因单波次随身携带的不可堆叠流体桶倒空（lastFluidLoadStoppedByTankFull == false），则仅隔 10 tick 立即触发下一波提取续倒！
            if (hasFluidRem && (!paced || !lastFluidLoadStoppedByTankFull) && sinceVisit >= (lastFluidLoadStoppedByTankFull ? 300 : 10)) {
                return true;
            }
        }
        // 4. Bug #96b：单方块输出流体槽内的目标流体已足以完成当前工序时提前取液
        //    （例如倒入 5000L 石油生产 2004L 润滑油——无需卡住干等剩余 992L 多余石油处理完！）。
        if (stage != null && stage.recipe.primaryFluidInTank()
                && assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK
                && sinceVisit >= 40) {
            int neededRem = expectedHarvest() - collectedOutput;
            if (neededRem > 0) {
                int inTank = sampledOutput != null ? sampledOutput : GtMachineInspector.getSingleblockOutputFluidAmount(
                        mc.theWorld, assignedStation.pos, stage.recipe.primaryOutput.getFluidName());
                if (inTank >= neededRem || (stage.recipe.primaryOutputSlotIndex >= 0 && inTank >= 64000)) {
                    return true;
                }
            }
        }
        // 4b. 所有固体 GT_SINGLEBLOCK 工序通用的提前取货与 >64 输出槽满组防堵保护：
        //     一旦输出槽数量 >= neededRem，或 >64 的大批量在输出槽攒满 64 个一整组，立即收取！
        if (stage != null && !stage.recipe.primaryOutput.isFluid()
                && !stage.recipe.primaryOutput.isSmelteryFluid()
                && assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK
                && sinceVisit >= 40) {
            int neededRem = expectedHarvest() - collectedOutput;
            if (neededRem > 0) {
                int inOut = sampledOutput != null ? sampledOutput : GtMachineInspector.getSingleblockOutputItemCount(
                        mc.theWorld, assignedStation.pos, stage.recipe.primaryOutput);
                if (shouldVisitForSolidOutputSlot(inOut, neededRem, expectedHarvest(), sinceVisit)) {
                    return true;
                }
            }
        }
        // 5. 仅针对超大流体批次（>16kL）启用溢出保护，防止输出流体槽满溢却不暂停
        if (stage != null && stage.recipe.primaryFluidInTank()
                && !paced && stage.expectedOutputCount > 16000 && sinceVisit >= 600) {
            return true;
        }
        // 6. 没有可用的实投批次或加工节拍时，多方块大单沿用原来的定时巡查。
        if (!paced && stage != null && assignedStation != null && assignedStation.type == StationType.GT_MULTIBLOCK
                && sinceVisit >= 300
                && (hasRemainingInputsToLoad()
                        || stage.expectedOutputCount > 64
                        || (stage.recipe.producesFluid() && !stage.recipe.primaryOutput.isFluid()))) {
            return true;
        }
        return false;
    }

    /**
     * 判断该运行中工序是否可以零现场等待地立即收取
     * （无剩余待装填输入、已满足访问条件，且满足以下任一：已停止工作、在 {@code ProductionLine} 上就绪，
     * 或属于输出已满足剩余需求/已满整组的 {@code GT_SINGLEBLOCK}）。
     */
    public boolean isReadyToCollectNow(Minecraft mc, long nowTick) {
        if (hasRemainingInputsToLoad()) return false;
        if (!isReadyForVisit(mc, nowTick)) return false;
        if (boundLine != null || outputReady(nowTick)) return true;
        if (isMultiblock() && visibleOutput(System.currentTimeMillis()) > 0) return true;
        if (!isWorkingInWorld(mc)) return true;
        if (stage != null && assignedStation != null && assignedStation.type == StationType.GT_SINGLEBLOCK
                && mc != null && mc.theWorld != null) {
            int neededRem = stage.expectedOutputCount - collectedOutput;
            if (neededRem <= 0) return true;
            if (stage.recipe.primaryFluidInTank()) {
                int inTank = GtMachineInspector.getSingleblockOutputFluidAmount(
                        mc.theWorld, assignedStation.pos, stage.recipe.primaryOutput.getFluidName());
                return inTank >= neededRem || (stage.recipe.primaryOutputSlotIndex >= 0 && inTank >= 64000);
            }
            if (!stage.recipe.primaryOutput.isSmelteryFluid()) {
                int inOut = GtMachineInspector.getSingleblockOutputItemCount(
                        mc.theWorld, assignedStation.pos, stage.recipe.primaryOutput);
                return shouldVisitForSolidOutputSlot(inOut, neededRem, stage.expectedOutputCount, nowTick - lastVisitTick);
            }
        }
        return false;
    }

    public Map<ItemKey, Integer> getRemainingTopUpDeficits() {
        Map<ItemKey, Integer> req = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : remainingItemsToLoad.entrySet()) {
            if (e.getValue() > 0) req.put(e.getKey(), e.getValue());
        }
        for (Map.Entry<ItemKey, Integer> e : remainingFluidsToLoad.entrySet()) {
            if (e.getValue() > 0) req.put(e.getKey(), e.getValue());
        }
        return req;
    }

    public String shortLabel() {
        String where = assignedStation != null ? assignedStation.displayName
                : com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.machine", "Machine");
        return "#" + (stage.stageIndex + 1) + " " + where + " (" + collectedOutput + "/" + stage.expectedOutputCount
                + " " + stage.recipe.primaryOutput.displayName + ")";
    }

    private boolean isProductionLineReadyForVisit(Minecraft mc, long nowTick) {
        long sinceVisit = nowTick - lastVisitTick;
        if (usesMachineIo()) {
            if (autoFeed != null) {
                if (autoFeed.recover() > 0 || readyForDirectLoad()) return true;
                if (pendingInput(false) && refillDue() && sinceVisit >= 20) return true;
                if (pickup.due() >= 0) return nowTick >= pickup.due() && sinceVisit >= 20;
                return machineIo().shouldVisit(sinceVisit, emptyCollectVisits, false, false);
            }
            VirtualMachineShadow sh = VirtualMachineShadowManager.get().getByLineId(boundLine.id);
            int neededRem = Math.max(1, stage.expectedOutputCount - collectedOutput);
            boolean predictedReady = sh != null && sh.getPredictedOutputCount(stage.recipe.primaryOutput) >= neededRem;
            if (pickup.due() >= 0 && !predictedReady && !hasRemainingInputsToLoad())
                return nowTick >= pickup.due() && sinceVisit >= 20;
            return machineIo().shouldVisit(sinceVisit, emptyCollectVisits, hasRemainingInputsToLoad(), predictedReady);
        }

        // BLACK_BOX 与 PASSIVE 产线：由 4 级零手动定时器的 AdaptiveHarvestTracker 驱动！
        if (harvestTracker == null) {
            return sinceVisit >= 40;
        }
        if (!harvestTracker.tickAndShouldProbe(nowTick)) {
            return false;
        }
        // 第 1 级（客户端同步的抽屉 Storage Drawer / 木桶 Barrel / GT 超级箱 Super Chest）：精确增量 delta > 0 前零开箱！
        if (harvestTracker.getTier() == AdaptiveHarvestTracker.Tier.CLIENT_SYNCED_DIRECT
                && mc != null && mc.theWorld != null) {
            boolean anyDelta = false;
            for (ProductionLine.PortBinding pb : boundLine.findOutputPortsFor(stage.recipe.primaryOutput)) {
                if (pb.isAe2()) continue;
                TileEntity te = mc.theWorld.getTileEntity(pb.pos.x, pb.pos.y, pb.pos.z);
                if (te != null && StorageDrawerBridge.isClientSyncedStorage(te)) {
                    Map<ItemKey, Integer> live = StorageDrawerBridge.readContents(te);
                    int cur = 0;
                    if (live != null) {
                        for (Map.Entry<ItemKey, Integer> e : live.entrySet()) {
                            if (e.getKey() != null && e.getKey().matches(stage.recipe.primaryOutput)) {
                                cur += Math.max(0, e.getValue());
                            }
                        }
                    }
                    int base = baselineOutputSnapshot.getOrDefault(pb.pos, 0);
                    if (boundLine.mode == ProductionLine.Mode.PASSIVE ? (cur > 0) : (cur > base)) {
                        anyDelta = true;
                        break;
                    }
                }
            }
            if (!anyDelta) {
                harvestTracker.recordEmptyProbe();
                return false;
            }
        }
        return true;
    }

    public boolean isMultiblock() {
        return assignedStation != null && assignedStation.type == StationType.GT_MULTIBLOCK;
    }

    public boolean isProductionLineRun() {
        return boundLine != null;
    }
}
