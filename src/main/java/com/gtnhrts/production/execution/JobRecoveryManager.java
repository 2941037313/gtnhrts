package com.gtnhrts.production.execution;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.recipe.ToolReplacement;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * 按世界/维度持久化被中断的 {@link ProductionJob} 生产进度，以便在手动停止、断线重连、死亡或故障后
 * 玩家能够干净地恢复任务：自动回收运行中机器内的产物、根据实时背包余量重算剩余目标数量，并仅为未完成部分重新规划。
 */
public final class JobRecoveryManager {
    /** 专用产线端口和普通仓库可能位于同一只箱子，恢复模式绝不整箱搬空。 */
    record Delivery(ItemKey item, int requiredInBag, int quantity, String line, Map<BlockPos3, Integer> stored) {
        Delivery(ItemKey item, int requiredInBag, int quantity, String line) {
            this(item, requiredInBag, quantity, line, Map.of());
        }

        Delivery {
            stored = Map.copyOf(stored);
        }

        int missing(int bag, java.util.function.Predicate<BlockPos3> readable) {
            int remaining = requiredInBag - Math.max(0, bag);
            for (var entry : stored.entrySet()) {
                if (remaining <= 0) break;
                if (readable.test(entry.getKey())) remaining -= entry.getValue();
            }
            return Math.max(0, remaining);
        }

        /** Only an accepted manual transfer can increase this credit. A later withdrawal,
         * including taking the same items back into the bag, consumes it first. */
        Delivery transferred(BlockPos3 pos, int bagBefore, int bagNow, int chestBefore, int chestNow) {
            int held = stored.getOrDefault(pos, 0);
            int delta = chestNow - chestBefore;
            if (delta > 0 && delta != bagBefore - bagNow) delta = 0;
            int current = Math.max(0, Math.min(requiredInBag, Math.min(chestNow, add(Math.min(held, chestBefore), delta))));
            if (current == held) return this;
            var updated = new LinkedHashMap<>(stored);
            if (current == 0) updated.remove(pos);
            else updated.put(pos, current);
            return new Delivery(item, requiredInBag, quantity, line, updated);
        }
    }

    /** 共用进料总线的余量只记一次。各输入仓的实际消耗必须是整批。 */
    public record SharedReturn(int stage, int perBatch, int remaining) {
        public SharedReturn {
            if (stage < 0 || perBatch <= 0 || remaining < 0) throw new IllegalArgumentException("Invalid shared fluid amount");
        }
    }

    /** 输入槽的归属证据。只按本次确认注入的上限回收，保留管道及投料前的存量。 */
    public record FluidBalance(BlockPos3 port, BlockPos3 controller, int meta, String fluid,
                               int initial, int poured, int due, String lineId, SharedReturn shared) {
        public FluidBalance(BlockPos3 port, BlockPos3 controller, int meta, String fluid,
                            int initial, int poured, int due) {
            this(port, controller, meta, fluid, initial, poured, due, "", null);
        }

        public boolean matches(BlockPos3 position, WorldStation owner, String name) {
            return port.equals(position) && owner != null && controller.equals(owner.pos)
                    && meta == owner.metaTileId && fluid.equalsIgnoreCase(name);
        }

        public boolean pending() { return due > 0 || shared != null && shared.remaining > 0; }

        public boolean canReclaim(int now) {
            if (initial != 0 || now <= 0 || now > poured) return false;
            return shared == null ? port.equals(controller) || due <= 0 || now == due
                    : now <= shared.remaining && (poured - now) % shared.perBatch == 0;
        }

        private FluidBalance withShared(SharedReturn value) {
            return new FluidBalance(port, controller, meta, fluid, initial, poured, due, lineId, value);
        }

        /** 仅在原单机唯一的输入槽稳定为空时结清。没有回收实物，不计入收货。 */
        public FluidBalance emptyInput(BlockPos3 pos, WorldStation owner) {
            if (!pending() || shared != null || initial != 0 || !port.equals(controller)
                    || !matches(pos, owner, fluid) || owner.type != StationType.GT_SINGLEBLOCK) return this;
            return new FluidBalance(port, controller, meta, fluid, initial, 0, 0, lineId, null);
        }

        public FluidBalance received(int amount) {
            boolean single = shared == null && initial == 0 && port.equals(controller);
            if (amount <= 0 || amount > poured || !single && due > 0 && amount > due)
                throw new IllegalArgumentException("Invalid recovery amount");
            var next = shared == null ? null : new SharedReturn(shared.stage, shared.perBatch, shared.remaining - amount);
            return new FluidBalance(port, controller, meta, fluid, initial, !single && due == amount ? 0 : poured - amount,
                    Math.max(0, due - amount), lineId, next);
        }

        public void settle(List<FluidBalance> balances, int amount) {
            int index = balances.indexOf(this);
            var updated = received(amount);
            balances.set(index, updated);
            if (shared == null) return;
            for (int i = 0; i < balances.size(); i++) {
                var other = balances.get(i);
                if (i != index && shared.equals(other.shared) && fluid.equals(other.fluid))
                    balances.set(i, other.withShared(updated.shared));
            }
        }
    }

    static List<FluidBalance> balances(List<ActiveMachineRun> runs) {
        List<FluidBalance> out = new ArrayList<>();
        for (var run : runs) {
            if (run == null || run.assignedStation == null || run.checkingOldOutputs
                    || run.usesExternalInput() && !run.needsDirectInputs()) continue;
            var machine = run.assignedStation;
            String line = run.boundLine == null ? "" : run.boundLine.id;
            if (run.isMultiblock()) {
                run.pouredHatchFluids.forEach((pos, contents) -> {
                    var batch = run.parallel;
                    var owner = batch == null ? machine : batch.owner(pos);
                    if (owner == null) return;
                    contents.forEach((name, poured) -> {
                        int due = run.hatchReturns.at(pos).getOrDefault(name, 0);
                        var shared = batch != null && batch.sharedReturnMb() > 0 && name.equalsIgnoreCase(batch.sharedFluid())
                                ? new SharedReturn(run.stage.stageIndex, batch.sharedBatchMb(), batch.sharedReturnMb()) : null;
                        if ((run.isComplete() || !line.isEmpty()) && due == 0 && shared == null) return;
                        int limit = shared == null ? poured : poured - batch.receivedAt(pos);
                        out.add(new FluidBalance(pos, owner.pos, owner.metaTileId, name,
                                run.initialHatchFluids.getOrDefault(pos, Map.of()).getOrDefault(name, 0),
                                limit, due, line, shared));
                    });
                });
            } else {
                run.pouredByRunInputFluidMb.forEach((name, poured) -> {
                    int due = run.returnDue(name);
                    if ((run.isComplete() || !line.isEmpty()) && due == 0) return;
                    out.add(new FluidBalance(machine.pos, machine.pos, machine.metaTileId, name,
                            run.getInitialStandingInputFluidMb(name), run.outstandingPour(name), due, line, null));
                });
            }
        }
        return List.copyOf(out);
    }

    public static final class RecoverySnapshot {
        public final List<FluidBalance> fluidBalances;
        final int confirmedOutput;
        final List<Delivery> pendingDeliveries;
        public final ItemKey target;
        public final int originalCount;
        public final String entryId;
        public final int baselineInvCount;
        public final boolean queueMode;
        private final boolean sharedInventory;
        final OrderIntermediates intermediates;
        public final List<BlockPos3> inFlightMachines;
        public final long savedAtMs;
        /** null 仅供兼容没有保存钉选的旧快照；空表表示本单启动时未钉选。 */
        public final Map<String, String> recipePins;
        public final Map<String, String> confirmedRecipes;
        /** 开工/恢复规划时该订单已承诺的合成树分支配方；兼容旧存档时默认为空表。 */
        public final Map<String, String> committedRecipes;
        /** Live receipts refer to this world's actual containers. Never reconstruct them from a disk snapshot. */
        final transient OrderStorageReturns returns;

        // A disk checkpoint has no authority to reopen a line. Keep only the live dispatch
        // and its original baseline, and allow a single collection pass before rechecking the bag.
        private transient Object lineWorld;
        private transient List<ActiveMachineRun> lineRuns = List.of();

        public boolean awaitsDelivery() { return !pendingDeliveries.isEmpty(); }

        public String deliverySummary() {
            return pendingDeliveries.stream().map(d -> d.line + " · " + d.item.displayName + " ×" + d.quantity)
                    .collect(java.util.stream.Collectors.joining(" / "));
        }

        ActiveMachineRun nextPickup(Minecraft mc, Delivery delivery, int missing) {
            if (mc.theWorld == null || mc.theWorld != lineWorld || missing != delivery.quantity
                    || !delivery.stored.isEmpty()) return null;
            for (var run : lineRuns) {
                if (!canCollect(run, delivery)
                        || com.gtnhrts.production.lines.ProductionLineStore.get().getLine(run.boundLine.id) != run.boundLine)
                    continue;
                lineRuns = lineRuns.stream().filter(other -> other != run).toList();
                return run;
            }
            return null;
        }

        static boolean canCollect(ActiveMachineRun run, Delivery delivery) {
            if (run.boundLine == null || !run.loadedOnce || run.checkingOldOutputs
                    || run.interruptedTransfer != null || run.outputDrainReceipt != null
                    || !run.stage.recipe.primaryOutput.equals(delivery.item) || outstandingOutput(run) != delivery.quantity
                    || !(run.usesExternalOutput() || run.boundLine.mode == ProductionLine.Mode.BLACK_BOX)) return false;
            var ports = run.boundLine.findOutputPortsFor(delivery.item);
            return !ports.isEmpty() && ports.stream().allMatch(p -> run.baselineOutputSnapshot.containsKey(p.pos));
        }

        public RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount,
                                boolean queueMode, List<BlockPos3> inFlightMachines, long savedAtMs) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    null, Collections.emptyMap(), Collections.emptyMap());
        }

        public RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                Map<String, String> confirmedRecipes) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, Collections.emptyMap());
        }

        public RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                Map<String, String> confirmedRecipes, Map<String, String> committedRecipes) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, null);
        }

        private RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                 List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                 Map<String, String> confirmedRecipes, Map<String, String> committedRecipes, String entryId) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs, recipePins,
                    confirmedRecipes, committedRecipes, entryId, 0, List.of());
        }

        private RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                 List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                 Map<String, String> confirmedRecipes, Map<String, String> committedRecipes, String entryId,
                                 int confirmedOutput, List<Delivery> pendingDeliveries) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs, recipePins,
                    confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries, List.of());
        }

        private RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                 List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                 Map<String, String> confirmedRecipes, Map<String, String> committedRecipes, String entryId,
                                 int confirmedOutput, List<Delivery> pendingDeliveries, List<FluidBalance> balances) {
            this(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs, recipePins,
                    confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries, balances,
                    new OrderStorageReturns(), false, OrderIntermediates.EMPTY);
        }

        private RecoverySnapshot(ItemKey target, int originalCount, int baselineInvCount, boolean queueMode,
                                 List<BlockPos3> inFlightMachines, long savedAtMs, Map<String, String> recipePins,
                                 Map<String, String> confirmedRecipes, Map<String, String> committedRecipes, String entryId,
                                 int confirmedOutput, List<Delivery> pendingDeliveries, List<FluidBalance> balances,
                                 OrderStorageReturns returns, boolean sharedInventory, OrderIntermediates intermediates) {
            this.intermediates = intermediates;
            this.sharedInventory = sharedInventory;
            this.returns = returns;
            this.fluidBalances = List.copyOf(balances);
            // A player can lower and then raise the total while the last fed batch is coming out.
            // Preserve the receipt even when the current total is smaller than the delivery.
            this.confirmedOutput = Math.max(0, confirmedOutput);
            this.pendingDeliveries = List.copyOf(pendingDeliveries);
            this.entryId = entryId;
            this.recipePins = recipePins == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(recipePins));
            this.confirmedRecipes = confirmedRecipes == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(confirmedRecipes));
            this.committedRecipes = committedRecipes == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(committedRecipes));
            this.target = target;
            this.originalCount = Math.max(1, originalCount);
            this.baselineInvCount = Math.max(0, baselineInvCount);
            this.queueMode = queueMode;
            this.inFlightMachines = inFlightMachines == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(inFlightMachines));
            this.savedAtMs = savedAtMs;
        }

        static RecoverySnapshot beginOrder(Minecraft mc, ItemKey target, int count, boolean queueMode,
                                           Map<String, String> recipePins) {
            return beginOrder(mc, target, count, queueMode, recipePins, Collections.emptyMap());
        }

        static RecoverySnapshot beginOrder(Minecraft mc, ItemKey target, int count, boolean queueMode,
                                           Map<String, String> recipePins, Map<String, String> committedRecipes) {
            return new RecoverySnapshot(target, count, countTargetInInventory(mc, target), queueMode,
                    Collections.emptyList(), System.currentTimeMillis(), recipePins,
                    Collections.emptyMap(), committedRecipes)
                    .withIntermediates(OrderIntermediates.begin(target, recipePins, item -> countTargetInInventory(mc, item)));
        }

        RecoverySnapshot withIntermediates(OrderIntermediates value) {
            if (value.equals(intermediates)) return this;
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines,
                    savedAtMs, recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput,
                    pendingDeliveries, fluidBalances, returns, sharedInventory, value);
        }

        /** 并行订单共用背包，只有本单的产物回执才能增加交付进度。 */
        RecoverySnapshot sharingInventory() {
            if (sharedInventory) return this;
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines,
                    savedAtMs, recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput,
                    pendingDeliveries, fluidBalances, returns, true, intermediates);
        }

        public RecoverySnapshot bind(String id) {
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines,
                    savedAtMs, recipePins, confirmedRecipes, committedRecipes, id, confirmedOutput, pendingDeliveries,
                    fluidBalances, returns, sharedInventory, intermediates);
        }

        RecoverySnapshot withPreviousOutput(int received) {
            if (received <= 0) return this;
            int baseline = (int) Math.min(Integer.MAX_VALUE, (long) baselineInvCount + received);
            return new RecoverySnapshot(target, originalCount, baseline, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    fluidBalances, returns, sharedInventory, intermediates);
        }

        /** 重规划只更新机器清单。初始库存和原订单数量必须始终成对保存。 */
        public RecoverySnapshot checkpoint(boolean queueMode, List<BlockPos3> machines, long savedAtMs) {
            return checkpoint(queueMode, machines, savedAtMs, confirmedRecipes);
        }

        RecoverySnapshot checkpoint(boolean queueMode, List<BlockPos3> machines, long savedAtMs,
                                            Map<String, String> confirmed) {
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, machines, savedAtMs,
                    recipePins, confirmed, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    fluidBalances, returns, sharedInventory, intermediates);
        }

        RecoverySnapshot retryChancedOutput(ItemKey output) {
            if (output == null || ProductionQueue.lookupPinnedValue(recipePins, output) != null
                    || ProductionQueue.stockOnly(recipePins, output)) return this;
            var confirmed = new LinkedHashMap<>(confirmedRecipes);
            var committed = new LinkedHashMap<>(committedRecipes);
            confirmed.remove(output.canonicalKey());
            committed.remove(output.canonicalKey());
            return forEntry(originalCount, recipePins, confirmed, committed);
        }

        RecoverySnapshot forEntry(int requested, Map<String, String> pins) {
            return forEntry(requested, pins, committedRecipes);
        }

        RecoverySnapshot forEntry(int requested, Map<String, String> pins, Map<String, String> committed) {
            return forEntry(requested, pins, confirmedRecipes, committed);
        }

        private RecoverySnapshot forEntry(int requested, Map<String, String> pins,
                                          Map<String, String> confirmed, Map<String, String> committed) {
            var resized = new RecoverySnapshot(target, requested, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    pins, confirmed, committed, entryId, confirmedOutput, pendingDeliveries,
                    fluidBalances, returns, sharedInventory, intermediates);
            resized.lineWorld = lineWorld;
            resized.lineRuns = lineRuns;
            return resized;
        }

        RecoverySnapshot checkpointJob(Minecraft mc, boolean runningQueue, ProductionJob job) {
            var runs = job.recoveryRuns();
            var saved = checkpoint(runningQueue, collectInFlightPositions(runs), System.currentTimeMillis(),
                    job.getConfirmedRecipes()).withProgress(job.getPlan(), job::isStageCompleted, runs,
                    item -> countTargetInInventory(mc, item), job.partialCraftProduct(), job.partialCraftItems());
            if (mc != null && saved.awaitsDelivery() && job.lineTransfersSettled()) {
                saved.lineWorld = mc.theWorld;
                saved.lineRuns = runs.stream().filter(run -> run.boundLine != null).toList();
            }
            return saved;
        }

        RecoverySnapshot withProgress(ProductionPlan plan, java.util.function.IntPredicate completed,
                                      List<ActiveMachineRun> runs, java.util.function.ToIntFunction<ItemKey> inBag) {
            return withProgress(plan, completed, runs, inBag, null, 0);
        }

        private RecoverySnapshot withProgress(ProductionPlan plan, java.util.function.IntPredicate completed,
                                              List<ActiveMachineRun> runs, java.util.function.ToIntFunction<ItemKey> inBag,
                                              ItemKey partialProduct, int partialCraft) {
            // 暂存期间工作台工序还未完成，但已确认的批次不能因卸货而丢失。
            long received = Math.max(0L, (long) originalCount - plan.targetCount)
                    + (target.equals(partialProduct) ? partialCraft : 0);
            Map<ItemKey, Integer> outstanding = new LinkedHashMap<>();
            Map<ItemKey, String> lines = new LinkedHashMap<>();
            for (var stage : plan.stages) {
                if (completed.test(stage.stageIndex) && stage.recipe.primaryOutput.matches(target))
                    received += Math.max(0, stage.expectedOutputCount);
            }
            for (var run : runs) {
                if (run == null || run.checkingOldOutputs || completed.test(run.stage.stageIndex)) continue;
                var item = run.stage.recipe.primaryOutput;
                if (item.matches(target)) received += Math.max(0, Math.min(run.collectedOutput, run.stage.expectedOutputCount));
                if (run.boundLine == null || run.boundLine.mode == ProductionLine.Mode.PASSIVE) continue;
                if (run.boundLine.mode == ProductionLine.Mode.BLACK_BOX && !run.hasUntouchedInputs()) {
                    for (var extra : run.stage.recipe.extraOutputs) {
                        long remaining = (long) run.batchesAvailableForHarvest() * extra.count
                                - run.lineExtras.getOrDefault(extra.item, 0);
                        if (remaining <= 0) continue;
                        outstanding.merge(extra.item, (int) Math.min(Integer.MAX_VALUE, remaining), JobRecoveryManager::add);
                        lines.putIfAbsent(extra.item, run.boundLine.name);
                    }
                }
                int pending = outstandingOutput(run);
                if (pending <= 0) continue;
                outstanding.merge(item, pending, JobRecoveryManager::add);
                lines.merge(item, run.boundLine.name, (a, b) -> a.equals(b) ? a : a + " / " + b);
            }
            List<Delivery> deliveries = new ArrayList<>();
            outstanding.forEach((item, count) -> deliveries.add(new Delivery(item,
                    add(inBag.applyAsInt(item), count), count, lines.get(item))));
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId,
                    (int) Math.max(confirmedOutput, Math.min(Integer.MAX_VALUE, received)),
                    deliveries, balances(runs), returns, sharedInventory,
                    intermediates.checkpoint(plan, completed, runs, inBag, partialProduct, partialCraft));
        }

        RecoverySnapshot withFluidBalances(List<FluidBalance> current) {
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    current, returns, sharedInventory, intermediates);
        }

        RecoverySnapshot withReturns(OrderStorageReturns live) {
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    fluidBalances, live, sharedInventory, intermediates);
        }

        RecoverySnapshot withDeliveries(List<Delivery> pending) {
            if (pending.equals(pendingDeliveries)) return this;
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pending,
                    fluidBalances, returns, sharedInventory, intermediates);
        }

        /** A paused job may be checkpointed again after its player has already started
         * collecting. Preserve the original baseline and receipts for that same batch. */
        RecoverySnapshot preserveDeliveries(RecoverySnapshot previous) {
            if (previous == null || pendingDeliveries.isEmpty() || !Objects.equals(entryId, previous.entryId)
                    || !target.equals(previous.target) || originalCount != previous.originalCount
                    || confirmedOutput != previous.confirmedOutput) return this;
            List<Delivery> pending = new ArrayList<>();
            for (Delivery delivery : pendingDeliveries) {
                Delivery prior = previous.pendingDeliveries.stream().filter(old -> old.item.equals(delivery.item)
                        && old.line.equals(delivery.line) && old.quantity == delivery.quantity).findFirst().orElse(null);
                pending.add(prior == null ? delivery : prior);
            }
            return withDeliveries(pending);
        }

        RecoverySnapshot deliveriesReceived() {
            if (pendingDeliveries.isEmpty()) return this;
            int delivered = confirmedOutput;
            for (Delivery delivery : pendingDeliveries) {
                if (delivery.item.matches(target)) delivered = add(delivered, delivery.quantity);
            }
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, delivered, List.of(),
                    fluidBalances, returns, sharedInventory, intermediates.delivered(pendingDeliveries));
        }

        RecoverySnapshot receivedTarget(int quantity) {
            if (quantity <= 0) return this;
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, add(confirmedOutput, quantity),
                    pendingDeliveries, fluidBalances, returns, sharedInventory, intermediates);
        }

        RecoverySnapshot afterHarvest(int inventory) {
            int delivered = confirmedOutput;
            for (var delivery : pendingDeliveries) {
                if (delivery.item.matches(target) && inventory >= delivery.requiredInBag)
                    delivered = add(delivered, delivery.quantity);
            }
            return new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, List.of(), savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId,
                    Math.max(delivered, originalCount - computeRemaining(inventory)),
                    List.of(), List.of(), returns, sharedInventory, intermediates);
        }

        /** 现场实收与已确认进度可能是同一批产物，不能相加。 */
        public int computeRemaining(int currentInvCount) {
            // A controller receipt cannot settle a kit. The planner subtracts each confirmed component.
            if (ProductionQueue.isKit(recipePins)) return originalCount;
            int produced = sharedInventory ? confirmedOutput
                    : Math.max(confirmedOutput, Math.max(0, currentInvCount) - baselineInvCount);
            return Math.max(0, originalCount - produced);
        }

        boolean needsHarvest() {
            return !inFlightMachines.isEmpty() || !pendingDeliveries.isEmpty() || hasPendingReturns();
        }

        boolean hasPendingReturns() {
            return fluidBalances.stream().anyMatch(FluidBalance::pending);
        }

        boolean matchesOrder(String id, ItemKey item) {
            return item != null && target.equals(item) && (entryId == null || entryId.equals(id));
        }

        private boolean hasSameProgress(RecoverySnapshot previous) {
            return previous != null && Objects.equals(entryId, previous.entryId) && Objects.equals(target, previous.target)
                    && originalCount == previous.originalCount && baselineInvCount == previous.baselineInvCount
                    && fluidBalances.equals(previous.fluidBalances) && intermediates.equals(previous.intermediates)
                    && confirmedOutput == previous.confirmedOutput && pendingDeliveries.equals(previous.pendingDeliveries)
                    && queueMode == previous.queueMode && sharedInventory == previous.sharedInventory
                    && inFlightMachines.equals(previous.inFlightMachines)
                    && Objects.equals(recipePins, previous.recipePins) && confirmedRecipes.equals(previous.confirmedRecipes)
                    && committedRecipes.equals(previous.committedRecipes);
        }
    }

    private static final JobRecoveryManager INSTANCE = new JobRecoveryManager();
    private RecoverySnapshot memorySnapshot;
    private String checkedWorldDimKey = "";
    private boolean diskCheckedForKey;
    private boolean snapshotSavedToDisk;
    private File lastSnapshotFile;
    private final Map<String, RecoverySnapshot> parked = new LinkedHashMap<>();
    private File parkedWorld;

    private JobRecoveryManager() {}

    public static JobRecoveryManager get() {
        return INSTANCE;
    }

    /** 在世界卸载或断开连接时重置内存快照与磁盘未命中缓存。 */
    public void clearMemoryCache() {
        this.memorySnapshot = null;
        this.checkedWorldDimKey = "";
        this.diskCheckedForKey = false;
        this.snapshotSavedToDisk = false;
        this.lastSnapshotFile = null;
        parked.clear();
        parkedWorld = null;
    }

    private static int add(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }

    static int outstandingOutput(ActiveMachineRun run) {
        if (run.boundLine == null || run.boundLine.mode == ProductionLine.Mode.PASSIVE
                || run.hasUntouchedInputs() || run.stage.consumedInputs.isEmpty()) return 0;
        // 只有整批已投物料可以有待收产物，尚未投出的批次仍由规划器处理。
        int fed = ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                run.stage.batches, run.stage.consumedInputs, run.remainingItemsToLoad, run.remainingFluidsToLoad);
        long expected = Math.min(run.stage.expectedOutputCount, (long) fed * run.stage.recipe.primaryOutputCount);
        return (int) Math.max(0, expected - run.collectedOutput);
    }

    public static List<BlockPos3> collectInFlightPositions(List<ActiveMachineRun> runningRuns) {
        Set<BlockPos3> machines = new LinkedHashSet<>();
        if (runningRuns != null) {
            for (ActiveMachineRun r : runningRuns) {
                if (r == null || r.checkingOldOutputs) continue;
                // 专用产线端口使用订单级的待收清单，不能作为普通机器位置去清仓。
                if (r.boundLine != null) continue;
                if (r.assignedStation != null && r.assignedStation.pos != null
                        && !WorldStation.AE2_WIRELESS_POS.equals(r.assignedStation.pos)) {
                    machines.add(r.assignedStation.pos);
                    if (r.parallel != null) {
                        for (var member : r.parallel.members) machines.add(member.pos);
                    }
                }
            }
        }
        return new ArrayList<>(machines);
    }

    public void saveActiveProgress(Minecraft mc, ItemKey target, int originalCount,
                                   int baselineInvCount, boolean queueMode,
                                   List<ActiveMachineRun> runningRuns) {
        if (target == null || originalCount <= 0) return;
        saveSnapshotDirect(mc, new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode,
                collectInFlightPositions(runningRuns), System.currentTimeMillis()));
    }

    void saveActiveProgress(Minecraft mc, RecoverySnapshot order, boolean queueMode, ProductionJob job) {
        saveSnapshotDirect(mc, order.checkpointJob(mc, queueMode, job));
    }

    public void saveSnapshotDirect(Minecraft mc, RecoverySnapshot snap) {
        if (snap == null) return;
        String key = resolveWorldDimKey(mc);
        // 等待同一台机器时，每秒检查仍会触发。仅当恢复所需的数据有变化时重写快照。
        if (snapshotSavedToDisk && key != null && key.equals(checkedWorldDimKey)
                && snap.hasSameProgress(memorySnapshot)) {
            memorySnapshot = snap;
            return;
        }
        this.memorySnapshot = snap;
        this.checkedWorldDimKey = key != null ? key : "";
        this.diskCheckedForKey = true;
        File f = resolveFile(mc, true);
        lastSnapshotFile = f;
        snapshotSavedToDisk = f != null && tryWriteSnapshot(f, snap);
    }

    /** 主文件仍供旧版本和“继续合成”使用。让出角色时把这单单独落盘，不覆盖其他在途订单。 */
    static File orderFile(File world, String id) {
        if (world == null || id == null || !id.matches("[a-zA-Z0-9_-]{1,100}")) return null;
        return new File(world.getParentFile(), world.getName() + ".order-" + id);
    }

    private void bindParked(File world) {
        if (Objects.equals(world, parkedWorld)) return;
        parked.clear();
        parkedWorld = world;
        if (world == null) return;
        var files = world.getParentFile().listFiles((dir, name) -> name.startsWith(world.getName() + ".order-"));
        if (files == null) return;
        for (var file : files) {
            var snapshot = readSnapshot(file);
            if (snapshot != null && file.equals(orderFile(world, snapshot.entryId))) parked.put(snapshot.entryId, snapshot);
        }
    }

    void saveParked(Minecraft mc, RecoverySnapshot snapshot) {
        var world = resolveFile(mc, true);
        var file = orderFile(world, snapshot.entryId);
        if (file == null) return;
        bindParked(world);
        if (snapshot.hasSameProgress(parked.get(snapshot.entryId)) || tryWriteSnapshot(file, snapshot))
            parked.put(snapshot.entryId, snapshot);
    }

    RecoverySnapshot loadForOrder(Minecraft mc, String id) {
        var latest = load(mc);
        if (id == null) return latest;
        bindParked(resolveFile(mc, false));
        var own = parked.get(id);
        if (latest != null && id.equals(latest.entryId) && (own == null || latest.savedAtMs >= own.savedAtMs))
            return latest;
        return own;
    }

    public RecoverySnapshot load(Minecraft mc) {
        String key = resolveWorldDimKey(mc);
        if (key == null) return null;
        if (key.equals(checkedWorldDimKey)) {
            if (memorySnapshot != null) return memorySnapshot;
            if (diskCheckedForKey) return null;
        }
        File f = resolveFile(mc, false);
        lastSnapshotFile = f;
        RecoverySnapshot loaded = (f != null && f.isFile()) ? readSnapshot(f) : null;
        bindParked(f);
        if (loaded != null) {
            var moreRecent = parked.get(loaded.entryId);
            if (moreRecent != null && moreRecent.savedAtMs > loaded.savedAtMs) loaded = moreRecent;
        } else loaded = parked.values().stream()
                .max(java.util.Comparator.comparingLong(s -> s.savedAtMs)).orElse(null);
        this.checkedWorldDimKey = key;
        this.diskCheckedForKey = true;
        this.memorySnapshot = loaded;
        this.snapshotSavedToDisk = loaded != null;
        return loaded;
    }

    /** 卸载时 theWorld 可能已经为空或指向下一维度，只能更新同一订单原先的文件。 */
    void saveBeforeWorldChange(RecoverySnapshot snapshot) {
        if (snapshot == null || lastSnapshotFile == null || memorySnapshot == null
                || !Objects.equals(snapshot.entryId, memorySnapshot.entryId)
                || !snapshot.target.equals(memorySnapshot.target)) return;
        if (!snapshot.pendingDeliveries.isEmpty()) {
            // 世界已卸载时背包不可读。不能把待收条件重置成从零开始。
            List<Delivery> pending = new ArrayList<>();
            for (Delivery current : snapshot.pendingDeliveries) {
                int baseline = current.item.matches(snapshot.target) ? snapshot.baselineInvCount : 0;
                for (Delivery old : memorySnapshot.pendingDeliveries) {
                    if (old.item.equals(current.item)) baseline = old.requiredInBag - old.quantity;
                }
                pending.add(new Delivery(current.item, add(baseline, current.quantity), current.quantity, current.line));
            }
            snapshot = new RecoverySnapshot(snapshot.target, snapshot.originalCount, snapshot.baselineInvCount,
                    snapshot.queueMode, snapshot.inFlightMachines, snapshot.savedAtMs, snapshot.recipePins,
                    snapshot.confirmedRecipes, snapshot.committedRecipes, snapshot.entryId, snapshot.confirmedOutput,
                    pending, snapshot.fluidBalances, snapshot.returns, snapshot.sharedInventory, snapshot.intermediates)
                    .preserveDeliveries(memorySnapshot);
        }
        if (!snapshotSavedToDisk || !snapshot.hasSameProgress(memorySnapshot)) tryWriteSnapshot(lastSnapshotFile, snapshot);
    }

    public boolean hasRecoverable(Minecraft mc) {
        return load(mc) != null;
    }

    public void clear(Minecraft mc) {
        bindParked(resolveFile(mc, false));
        for (var id : parked.keySet()) orderFile(parkedWorld, id).delete();
        parked.clear();
        clearLatest(mc);
    }

    private void clearLatest(Minecraft mc) {
        String key = resolveWorldDimKey(mc);
        this.memorySnapshot = null;
        this.snapshotSavedToDisk = false;
        this.checkedWorldDimKey = key != null ? key : "";
        this.diskCheckedForKey = true;
        File f = resolveFile(mc, false);
        if (f != null && f.exists()) {
            f.delete();
        }
    }

    /**
     * [FIX-062 / DOT-STOP-QUEUE]：仅当当前持久化的恢复快照与被用户显式取消（{@code STOP}）的目标物品匹配时才精准清除该快照，
     * 既彻底防止已取消旧单被误恢复，又绝不误删其他无关快照。
     */
    public boolean clearIfTargetMatches(Minecraft mc, ItemKey cancelledTarget) {
        if (cancelledTarget == null) {
            return false;
        }
        RecoverySnapshot snap = load(mc);
        if (snap != null && snap.target != null
                && (snap.target.matches(cancelledTarget) || cancelledTarget.matches(snap.target))) {
            return clearForOrder(mc, snap.entryId, cancelledTarget);
        }
        return false;
    }

    boolean clearForOrder(Minecraft mc, String entryId, ItemKey target) {
        RecoverySnapshot saved = load(mc);
        bindParked(resolveFile(mc, false));
        var old = parked.get(entryId);
        boolean removed = old != null && old.matchesOrder(entryId, target);
        if (removed) {
            orderFile(parkedWorld, entryId).delete();
            parked.remove(entryId);
        }
        if (saved == null || !saved.matchesOrder(entryId, target)) return removed;
        clearLatest(mc);
        parked.values().stream().max(java.util.Comparator.comparingLong(s -> s.savedAtMs))
                .ifPresent(other -> saveSnapshotDirect(mc, other));
        return true;
    }

    /** 统计玩家当前主背包中匹配的物品数量（流体目标则统计毫桶 mB 数）。 */
    public static int countTargetInInventory(Minecraft mc, ItemKey target) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null || target == null) return 0;
        if (target.isFluid()) {
            return FluidGuiHelper.countFluidInPlayerInventory(mc, target.getFluidName());
        }
        if (target.isSmelteryFluid()) {
            return com.gtnhrts.world.StationRegistry.get().countAccessibleMelt(mc, target);
        }
        int sum = 0;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, target)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static String resolveWorldDimKey(Minecraft mc) {
        if (mc == null || mc.mcDataDir == null || mc.theWorld == null) return null;
        String worldKey = StorageCacheStore.resolveCurrentWorldKey(mc);
        if (worldKey == null || worldKey.isEmpty()) return null;
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        return worldKey + "_d" + dim;
    }

    private static File resolveFile(Minecraft mc, boolean createDir) {
        String key = resolveWorldDimKey(mc);
        if (key == null) return null;
        File dir = new File(new File(mc.mcDataDir, "config/gtnhrts"), "recovery");
        if (createDir && !dir.exists()) dir.mkdirs();
        return new File(dir, key + ".properties");
    }

    /**
     * 从成功规划的 {@link ProductionPlan} 提取本单已承诺的合成树分支配方，供受阻重试/重启恢复保真使用。
     */
    public static Map<String, String> collectPlanBranchPins(ProductionPlan plan, Map<String, String> activePins) {
        if (plan == null || !plan.success) return Collections.emptyMap();
        Map<String, String> collected = new LinkedHashMap<>();
        Set<String> conflicted = new LinkedHashSet<>();
        if (plan.rootTree != null) {
            collectTreeBranchPins(plan.rootTree, activePins, collected, conflicted);
        }
        if (plan.stages != null) {
            for (ProductionPlan.PlannedStage stage : plan.stages) {
                if (stage == null || stage.recipe == null) continue;
                if (stage.stageIndex <= plan.fluidCellBootstrapStageIndex) continue;
                recordBranchStep(stage.recipe.primaryOutput, stage.recipe, activePins, collected, conflicted);
            }
        }
        return collected.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(collected);
    }

    private static void collectTreeBranchPins(RecipeTreeNode node,
                                              Map<String, String> activePins,
                                              Map<String, String> collected,
                                              Set<String> conflicted) {
        if (node == null) return;
        if (node.item != null && node.recipe != null) {
            recordBranchStep(node.item, node.recipe, activePins, collected, conflicted);
        } else if (node.item != null && node.fromStockCount > 0 && !node.catalyst && !node.missing
                && ProductionQueue.lookupPinnedValue(activePins, node.item) == null
                && !conflicted.contains(node.item.canonicalKey())) {
            // 原树里直接取用的原料一旦断供，应报该原料的缺口，不额外展开一条生产链。
            // 同一种物料若还要补做，实际生产步骤始终优先于库存叶节点。
            collected.putIfAbsent(node.item.canonicalKey(), ProductionQueue.ORDER_STOCK);
        }
        for (RecipeTreeNode child : node.children) {
            collectTreeBranchPins(child, activePins, collected, conflicted);
        }
    }

    private static void recordBranchStep(ItemKey item,
                                         RecipeStep step,
                                         Map<String, String> activePins,
                                         Map<String, String> collected,
                                         Set<String> conflicted) {
        if (item == null || step == null) return;
        RecipeStep physical = step.canonicalIndexedRecipe();
        if (physical == null || ToolReplacement.isReplacement(physical.recipeId)
                || ToolReplacement.isReplacement(step.recipeId)) {
            return;
        }
        if (ProductionQueue.stockOnly(activePins, item)) {
            return;
        }
        String key = item.canonicalKey();
        if (conflicted.contains(key)) return;
        String existing = ProductionQueue.lookupPinnedValue(activePins, item);
        String pin = (existing != null && !existing.isBlank() && PinnedRecipeSpec.matchesExactRecipe(physical, existing))
                ? existing
                : PinnedRecipeSpec.encodeIndexedChoice(physical);
        if (pin == null || pin.isBlank()) return;
        String prev = collected.get(key);
        if (prev == null || ProductionQueue.ORDER_STOCK.equals(prev)) {
            collected.put(key, pin);
        } else if (!prev.equals(pin)) {
            String prevId = PinnedRecipeSpec.recipeIdentityOf(prev);
            String curId = PinnedRecipeSpec.recipeIdentityOf(pin);
            if (prevId.isEmpty() || !prevId.equals(curId)) {
                collected.remove(key);
                conflicted.add(key);
            }
        }
    }

    /**
     * 合并先前波次已承诺的分支与本次重规划新承诺的分支：
     * 已显式清除或改为只用库存的物品从旧分支移除，本次新选中的分支覆盖旧记录，未重算到的早先子分支继续保留。
     */
    public static Map<String, String> mergeCommittedRecipes(Map<String, String> previousCommitted,
                                                            Map<String, String> newPlanCommitted,
                                                            Map<String, String> activePins,
                                                            Set<String> clearedKeys) {
        Map<String, String> merged = new LinkedHashMap<>();
        if (previousCommitted != null) {
            for (Map.Entry<String, String> e : previousCommitted.entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (k == null || v == null || v.isBlank()) continue;
                if (clearedKeys != null && clearedKeys.contains(k)) continue;
                ItemKey item = ItemKey.fromCanonicalKey(k);
                if (item != null && ProductionQueue.stockOnly(activePins, item)
                        && !ProductionQueue.ORDER_STOCK.equals(v)) continue;
                if (item != null && ProductionQueue.ORDER_STOCK.equals(v)
                        && !ProductionQueue.stockOnly(activePins, item)) continue;
                merged.put(k, v);
            }
        }
        if (newPlanCommitted != null) {
            for (Map.Entry<String, String> e : newPlanCommitted.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().isBlank()) {
                    merged.put(e.getKey(), e.getValue());
                }
            }
        }
        return merged.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(merged);
    }

    public static void writeSnapshot(File file, RecoverySnapshot snap) {
        if (file == null || snap == null) return;
        tryWriteSnapshot(file, snap);
    }

    private static boolean tryWriteSnapshot(File file, RecoverySnapshot snap) {
        Properties p = new Properties();
        if (snap.entryId != null) p.setProperty("entryId", snap.entryId);
        p.setProperty("registryId", snap.target.registryId);
        p.setProperty("meta", Integer.toString(snap.target.meta));
        p.setProperty("displayName", snap.target.displayName);
        p.setProperty("originalCount", Integer.toString(snap.originalCount));
        p.setProperty("baselineInvCount", Integer.toString(snap.baselineInvCount));
        snap.intermediates.write(p);
        if (snap.sharedInventory) p.setProperty("sharedInventory", "true");
        p.setProperty("queueMode", Boolean.toString(snap.queueMode));
        p.setProperty("confirmedOutput", Integer.toString(snap.confirmedOutput));
        p.setProperty("fluidCount", Integer.toString(snap.fluidBalances.size()));
        for (int i = 0; i < snap.fluidBalances.size(); i++) {
            var t = snap.fluidBalances.get(i);
            p.setProperty("fluid." + i, t.port.x + "," + t.port.y + "," + t.port.z + ","
                    + t.controller.x + "," + t.controller.y + "," + t.controller.z + "," + t.meta + ","
                    + t.initial + "," + t.poured + "," + t.due + "," + t.fluid);
            if (!t.lineId.isEmpty()) p.setProperty("fluidLine." + i, t.lineId);
            if (t.shared != null) p.setProperty("fluidGroup." + i,
                    t.shared.stage + "," + t.shared.perBatch + "," + t.shared.remaining);
        }
        p.setProperty("deliveries", Integer.toString(snap.pendingDeliveries.size()));
        for (int i = 0; i < snap.pendingDeliveries.size(); i++) {
            Delivery delivery = snap.pendingDeliveries.get(i);
            String prefix = "delivery." + i + ".";
            p.setProperty(prefix + "item", delivery.item.canonicalKey());
            p.setProperty(prefix + "name", delivery.item.displayName);
            p.setProperty(prefix + "required", Integer.toString(delivery.requiredInBag));
            p.setProperty(prefix + "quantity", Integer.toString(delivery.quantity));
            p.setProperty(prefix + "line", delivery.line);
            int index = 0;
            for (var entry : delivery.stored.entrySet()) {
                BlockPos3 pos = entry.getKey();
                p.setProperty(prefix + "stored." + index++, pos.x + "," + pos.y + "," + pos.z + "," + entry.getValue());
            }
            p.setProperty(prefix + "stored", Integer.toString(index));
        }
        p.setProperty("savedAtMs", Long.toString(snap.savedAtMs));
        if (snap.recipePins != null) {
            p.setProperty("hasRecipePins", "true");
            snap.recipePins.forEach((item, pin) -> p.setProperty("pin." + item, pin));
        }
        snap.confirmedRecipes.forEach((item, pin) -> p.setProperty("confirmed." + item, pin));
        snap.committedRecipes.forEach((item, pin) -> p.setProperty("committed." + item, pin));
        StringBuilder mb = new StringBuilder();
        for (BlockPos3 pos : snap.inFlightMachines) {
            if (mb.length() > 0) mb.append(';');
            mb.append(pos.x).append(',').append(pos.y).append(',').append(pos.z);
        }
        p.setProperty("inFlightMachines", mb.toString());
        java.nio.file.Path tmp = null;
        try {
            var target = file.toPath().toAbsolutePath();
            tmp = Files.createTempFile(target.getParent(), "job-", ".tmp");
            try (var w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                p.store(w, "GTNH-RTS Interruption Recovery Snapshot");
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception t) {
            GtnhRtsMod.LOG.warn("[JobRecovery] Failed to write recovery snapshot: {}", t.toString());
            return false;
        } finally {
            if (tmp != null) try { Files.deleteIfExists(tmp); } catch (Exception ignored) {}
        }
    }

    public static RecoverySnapshot readSnapshot(File file) {
        if (file == null || !file.isFile()) return null;
        Properties p = new Properties();
        try (InputStreamReader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(r);
            String reg = p.getProperty("registryId", "").trim();
            if (reg.isEmpty()) return null;
            int meta = Integer.parseInt(p.getProperty("meta", "0").trim());
            String name = p.getProperty("displayName", reg);
            int orig = Integer.parseInt(p.getProperty("originalCount", "1").trim());
            int base = Integer.parseInt(p.getProperty("baselineInvCount", "0").trim());
            boolean qMode = Boolean.parseBoolean(p.getProperty("queueMode", "false").trim());
            long savedAt = Long.parseLong(p.getProperty("savedAtMs", "0").trim());
            List<BlockPos3> machines = new ArrayList<>();
            String rawM = p.getProperty("inFlightMachines", "").trim();
            if (!rawM.isEmpty()) {
                for (String token : rawM.split(";")) {
                    String[] xyz = token.split(",");
                    if (xyz.length == 3) {
                        machines.add(new BlockPos3(
                                Integer.parseInt(xyz[0].trim()),
                                Integer.parseInt(xyz[1].trim()),
                                Integer.parseInt(xyz[2].trim())));
                    }
                }
            }
            Map<String, String> pins = new LinkedHashMap<>();
            Map<String, String> confirmed = new LinkedHashMap<>();
            Map<String, String> committed = new LinkedHashMap<>();
            for (String key : p.stringPropertyNames()) {
                if (key.startsWith("pin.")) pins.put(key.substring("pin.".length()), p.getProperty(key));
                if (key.startsWith("confirmed.")) confirmed.put(key.substring("confirmed.".length()), p.getProperty(key));
                if (key.startsWith("committed.")) committed.put(key.substring("committed.".length()), p.getProperty(key));
            }
            int done = Integer.parseInt(p.getProperty("confirmedOutput", "0"));
            int count = Integer.parseInt(p.getProperty("deliveries", "0"));
            if (count < 0 || count > p.size()) return null;
            List<Delivery> deliveries = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String prefix = "delivery." + i + ".";
                var item = ItemKey.fromCanonicalKey(p.getProperty(prefix + "item"));
                int required = Integer.parseInt(p.getProperty(prefix + "required"));
                int quantity = Integer.parseInt(p.getProperty(prefix + "quantity"));
                if (item == null || required <= 0 || quantity <= 0 || quantity > required) return null;
                Map<BlockPos3, Integer> stored = new LinkedHashMap<>();
                int locations = Integer.parseInt(p.getProperty(prefix + "stored", "0"));
                if (locations < 0 || locations > p.size()) return null;
                for (int j = 0; j < locations; j++) {
                    var row = p.getProperty(prefix + "stored." + j, "").split(",");
                    if (row.length != 4) return null;
                    int[] v = java.util.Arrays.stream(row).mapToInt(Integer::parseInt).toArray();
                    if (v[3] <= 0 || v[3] > required || stored.put(new BlockPos3(v[0], v[1], v[2]), v[3]) != null) return null;
                }
                deliveries.add(new Delivery(ItemKey.fromSavedTarget(item.registryId, item.meta,
                        p.getProperty(prefix + "name", item.displayName)), required, quantity, p.getProperty(prefix + "line", ""),
                        stored));
            }
            int n = Integer.parseInt(p.getProperty("fluidCount", "0"));
            if (n < 0 || n > p.size()) return null;
            var balances = new ArrayList<FluidBalance>();
            for (int i = 0; i < n; i++) {
                var row = p.getProperty("fluid." + i, "").split(",", 11);
                if (row.length != 11 || row[10].isBlank()) return null;
                int[] v = java.util.Arrays.stream(row,0,10).mapToInt(Integer::parseInt).toArray();
                if (v[7] < 0 || v[8] < 0 || v[9] < 0 || v[9] > v[8]) return null;
                var group = p.getProperty("fluidGroup." + i);
                SharedReturn shared = null;
                if (group != null) {
                    int[] parts = java.util.Arrays.stream(group.split(",")).mapToInt(Integer::parseInt).toArray();
                    if (parts.length != 3 || v[9] != 0) return null;
                    shared = new SharedReturn(parts[0], parts[1], parts[2]);
                }
                balances.add(new FluidBalance(new BlockPos3(v[0],v[1],v[2]), new BlockPos3(v[3],v[4],v[5]),
                        v[6],row[10],v[7],v[8],v[9], p.getProperty("fluidLine." + i, ""), shared));
            }
            return new RecoverySnapshot(ItemKey.fromSavedTarget(reg, meta, name), orig, base, qMode, machines, savedAt,
                    Boolean.parseBoolean(p.getProperty("hasRecipePins")) ? pins : null, confirmed, committed,
                    p.getProperty("entryId"), done, deliveries, balances, new OrderStorageReturns(),
                    Boolean.parseBoolean(p.getProperty("sharedInventory", "false")), OrderIntermediates.read(p));
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[JobRecovery] Failed to read recovery snapshot: {}", t.toString());
            return null;
        }
    }
}
