package com.gtnhrts.production.execution;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.tinkers.TinkersUpgrade;
import com.gtnhrts.interaction.click.ClickPrediction;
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
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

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
            if (delta > 0 && new TransferBalance(Integer.MAX_VALUE, bagBefore - bagNow, delta).paired() < 0)
                delta = 0;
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

    /** 只有独立出液口的实收能佐证这批共用总线上的副产物。旧快照没有这项证据。 */
    public record BlastOutput(BlockPos3 bus, BlockPos3 drain, String fluid, int remainingMb, ItemKey item, int count) {
        public BlastOutput received(int mb) {
            return mb > remainingMb ? null : new BlastOutput(bus, drain, fluid, remainingMb - mb, item, count);
        }

        public BlastOutput collected(int amount) {
            return amount >= count ? null : new BlastOutput(bus, drain, fluid, remainingMb, item, count - amount);
        }

        static BlastOutput pending(ActiveMachineRun run) {
            var group = run.parallel;
            if (group == null || !run.assignedStation.isBlastFurnace() || !run.stage.recipe.primaryFluidInTank()
                    || run.boundLine != null
                    || group.buses.size() != 1 || !run.loadedBusItems.containsKey(group.buses.get(0))
                    || group.hatches.size() != 1 || run.remainingFluidsToLoad.size() != 1
                    || group.outputs.size() != 1 || group.outputBuses.size() != 1) return null;
            var bus = group.outputBuses.get(0);
            var drain = group.outputs.get(0);
            var extras = run.expectedSolidByproducts();
            if (!run.uncontestedOutput(bus) || !run.externalOutputPorts.contains(bus)
                    || run.externalOutputPorts.contains(drain) || extras.size() != 1
                    || run.isComplete() && !run.pendingOutputBuses().containsKey(bus)) return null;
            int fed = ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                    run.stage.batches, run.stage.consumedInputs, run.remainingItemsToLoad, run.remainingFluidsToLoad);
            var item = extras.keySet().iterator().next();
            int planned = run.machineBatches(run.stage.batches);
            if (planned == 0) return null;
            int count = extras.get(item) / planned * run.machineBatches(fed) - run.receivedByproducts.getOrDefault(item, 0);
            int gas = run.primaryPerBatch() * fed - run.collectedOutput;
            return count > 0 && gas >= 0 ? new BlastOutput(bus, drain, run.stage.recipe.primaryOutput.getFluidName(),
                    gas, item, count) : null;
        }
    }

    /** 原半罐只认对应入口。实收归位后，同一工序的另一口可接着用这只罐。 */
    public record OxygenTanks(int stage, String original, String reclaimed, int keep, Map<ItemKey, Integer> reserved) {
        private static String identity(ItemStack stack) {
            if (stack == null || stack.stackSize != 1) return "";
            var kind = RecoverySnapshot.CellKind.of(stack, ItemKey.fluid("oxygen"));
            return kind == null ? "" : kind.id + "@" + kind.damage + ":" + kind.amount + ":" + kind.tags;
        }

        private boolean owns(String id) {
            return !id.isEmpty() && (id.equals(original) || id.equals(reclaimed));
        }

        public boolean matches(ItemStack stack) {
            return (!original.isEmpty() || !reclaimed.isEmpty()) && owns(identity(stack));
        }

        private static OxygenTanks read(Properties p, int index) {
            var value = p.getProperty("oxygenTanks." + index);
            if (value == null) return null;
            var row = value.split(",", -1);
            if (row.length != 4) return null;
            try {
                int stage = Integer.parseInt(row[0]), keep = Integer.parseInt(row[1]);
                if (stage < 0 || keep < 0) return null;
                Map<ItemKey, Integer> reserved = new LinkedHashMap<>();
                String prefix = "oxygenReserve." + index + ".";
                for (String key : p.stringPropertyNames()) if (key.startsWith(prefix)) {
                    var item = ItemKey.fromCanonicalKey(key.substring(prefix.length()));
                    int count = Integer.parseInt(p.getProperty(key));
                    if (item == null || count <= 0) return null;
                    reserved.put(item, count);
                }
                return new OxygenTanks(stage, row[2], row[3], keep, Map.copyOf(reserved));
            } catch (NumberFormatException ignored) {
                return null; // 可选原罐凭据不可用时，仍可用空罐回收。
            }
        }
    }

    /** 输入槽的归属证据。只按本次确认注入的上限回收，保留管道及投料前的存量。 */
    public record FluidBalance(BlockPos3 port, BlockPos3 controller, int meta, String fluid,
                               int initial, int poured, int due, String lineId, SharedReturn shared, BlastOutput blast,
                               int oxygenPerBatch, OxygenTanks tanks) {
        public FluidBalance(BlockPos3 port, BlockPos3 controller, int meta, String fluid,
                            int initial, int poured, int due, String lineId, SharedReturn shared, BlastOutput blast,
                            int oxygenPerBatch) {
            this(port, controller, meta, fluid, initial, poured, due, lineId, shared, blast, oxygenPerBatch, null);
        }

        public FluidBalance(BlockPos3 port, BlockPos3 controller, int meta, String fluid,
                            int initial, int poured, int due, String lineId, SharedReturn shared, BlastOutput blast) {
            this(port, controller, meta, fluid, initial, poured, due, lineId, shared, blast, 0);
        }

        public FluidBalance(BlockPos3 port, BlockPos3 controller, int meta, String fluid,
                            int initial, int poured, int due, String lineId, SharedReturn shared) {
            this(port, controller, meta, fluid, initial, poured, due, lineId, shared, null);
        }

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

        /** 只有新快照里已完工的独立高炉输入口有这项证据。旧记录继续按原量核对。 */
        public FluidBalance afterConsumption(int live) {
            if (oxygenPerBatch <= 0 || live >= due || initial != 0 || !fluid.equals("oxygen")
                    || !lineId.isEmpty() || shared != null || new FluidDelivery(oxygenPerBatch, true)
                    .extraBatches(due, live) < 0) return this;
            return received(due - live);
        }

        private FluidBalance withShared(SharedReturn value) {
            return new FluidBalance(port, controller, meta, fluid, initial, poured, due, lineId, value);
        }

        public FluidBalance withBlastOutput(BlastOutput value) {
            return new FluidBalance(port, controller, meta, fluid, initial, poured, due, lineId, shared, value,
                    oxygenPerBatch, tanks);
        }

        /** 原机唯一输入槽已稳定为空。没有回收实物，不计入收货。 */
        public FluidBalance emptyInput(BlockPos3 pos, WorldStation owner) {
            if (!pending() || shared != null || initial != 0 || !matches(pos, owner, fluid)) return this;
            if (owner.isBlastFurnace() && owner.inputHatches.contains(port) && lineId.isEmpty()
                    && fluid.equals("oxygen") && due > 0 && due <= poured) return received(due);
            if (!port.equals(controller) || owner.type != StationType.GT_SINGLEBLOCK) return this;
            return new FluidBalance(port, controller, meta, fluid, initial, 0, 0, lineId, null);
        }

        public FluidBalance received(int amount) {
            boolean single = shared == null && initial == 0 && port.equals(controller);
            if (amount <= 0 || amount > poured || !single && due > 0 && amount > due)
                throw new IllegalArgumentException("Invalid recovery amount");
            var next = shared == null ? null : new SharedReturn(shared.stage, shared.perBatch, shared.remaining - amount);
            return new FluidBalance(port, controller, meta, fluid, initial, !single && due == amount ? 0 : poured - amount,
                    Math.max(0, due - amount), lineId, next, blast, oxygenPerBatch, due > amount ? tanks : null);
        }

        public void carryOxygenTank(List<FluidBalance> balances, ItemStack source, ItemStack returned) {
            if (tanks == null || returned == null) return;
            var prior = OxygenTanks.identity(source);
            if (!tanks.owns(prior) && !ItemKeyAdapter.isEmptyFluidContainer(source)) return;
            String id = OxygenTanks.identity(returned);
            for (int i = 0; i < balances.size(); i++) {
                var b = balances.get(i);
                if (b.tanks == null || b.tanks.stage != tanks.stage || b.due <= 0) continue;
                String original = b.port.equals(port) && b.tanks.original.equals(prior) ? "" : b.tanks.original;
                var next = new OxygenTanks(tanks.stage, original, id, b.tanks.keep, b.tanks.reserved);
                balances.set(i, new FluidBalance(b.port, b.controller, b.meta, b.fluid, b.initial, b.poured,
                        b.due, b.lineId, b.shared, b.blast, b.oxygenPerBatch, next));
            }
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
        return balances(runs, Map.of());
    }

    private static List<FluidBalance> balances(List<ActiveMachineRun> runs, Map<ItemKey, Integer> reserved) {
        List<FluidBalance> out = new ArrayList<>();
        for (var run : runs) {
            if (run == null || run.assignedStation == null || run.checkingOldOutputs
                    || run.usesExternalInput() && !run.needsDirectInputs()) continue;
            var machine = run.assignedStation;
            String line = run.boundLine == null ? "" : run.boundLine.id;
            if (run.isMultiblock()) {
                var blast = BlastOutput.pending(run);
                run.pouredHatchFluids.forEach((pos, contents) -> {
                    var batch = run.parallel;
                    var owner = batch == null ? machine : batch.owner(pos);
                    if (owner == null) return;
                    contents.forEach((name, poured) -> {
                        int due = run.hatchReturns.at(pos).getOrDefault(name, 0);
                        var shared = batch != null && batch.sharedReturnMb() > 0 && name.equalsIgnoreCase(batch.sharedFluid())
                                ? new SharedReturn(run.stage.stageIndex, batch.sharedBatchMb(), batch.sharedReturnMb()) : null;
                        if ((run.isComplete() || !line.isEmpty()) && due == 0 && shared == null && blast == null) return;
                        int limit = shared == null ? poured : poured - batch.receivedAt(pos);
                        // 已收齐主产、只等共用总线的副产时，保留凭据不能重新取得已消耗的氧。
                        if (blast != null && run.isComplete() && due == 0) limit = 0;
                        int perBatch = run.isComplete() && run.splitOxygenReturn(pos, name)
                                ? FluidDelivery.forInput(run.stage, name).perBatch() : 0;
                        var tanks = perBatch <= 0 ? null : new OxygenTanks(run.stage.stageIndex,
                                OxygenTanks.identity(run.partialHatchCarriers.get(pos)),
                                OxygenTanks.identity(run.reclaimedOxygenTank),
                                run.committedFluidDemandMb.getOrDefault("oxygen", 0), reserved);
                        out.add(new FluidBalance(pos, owner.pos, owner.metaTileId, name,
                                run.initialHatchFluids.getOrDefault(pos, Map.of()).getOrDefault(name, 0),
                                limit, due, line, shared, blast, perBatch, tanks));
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
        private OrderTransfers transfers = new OrderTransfers();
        public OrderTransfers transfers() { return transfers; }
        private RecoverySnapshot keepTransfers(RecoverySnapshot next) {
            next.transfers = transfers;
            next.lineWorld = lineWorld;
            return next;
        }
        public final List<BlockPos3> inFlightMachines;
        public final long savedAtMs;
        /** null 仅供兼容没有保存钉选的旧快照；空表表示本单启动时未钉选。 */
        public final Map<String, String> recipePins;
        public final Map<String, String> confirmedRecipes;
        /** 开工/恢复规划时该订单已承诺的合成树分支配方；兼容旧存档时默认为空表。 */
        public final Map<String, String> committedRecipes;
        /** Live receipts refer to this world's actual containers. Never reconstruct them from a disk snapshot. */
        final transient OrderStorageReturns returns;

        // 只有本世界的在途派工可开原输出口。每趟记下出发时的缺口，空跑不能触发连续开窗。
        private transient Object lineWorld;
        boolean liveIn(Minecraft mc) { return lineWorld != null && lineWorld == mc.theWorld; }
        private record LineVisit(ItemKey item, int missing, int emptyVisits) {}
        private transient Map<ActiveMachineRun, LineVisit> lineRuns = Map.of();

        // 只对照原配方的实物，不从存档构造物品。普通固定单元没有标签，定量单元还要核对装量和完整 NBT。
        private record CellKind(String id, int damage, int amount, String tags) {
            static CellKind of(ItemStack stack, ItemKey target) {
                if (stack == null || stack.getItem() == null) return null;
                try {
                    String id = ItemKeyAdapter.getCachedRegistryId(stack.getItem());
                    if (id.isBlank() || id.startsWith("item:")) return null; // 数字编号不能跨启动使用
                    var fluid = ItemKeyAdapter.getContainedFluid(stack);
                    if (fluid == null || fluid.amount <= 0 || !target.getFluidName().equalsIgnoreCase(fluid.getFluid().getName()))
                        return null;
                    String tags = "-";
                    if (stack.hasTagCompound() && !stack.getTagCompound().hasNoTags()) {
                        tags = TinkersUpgrade.fingerprint(stack);
                        if (tags.isEmpty()) return null;
                    }
                    return new CellKind(id, stack.getItemDamage(), fluid.amount, tags);
                } catch (RuntimeException | LinkageError unavailable) {
                    return null;
                }
            }
        }

        private record CellOutput(TileEntity tile, ItemStack sample, String machine, int meta, CellKind kind,
                                  ItemKey fluid, int remaining) {
            boolean matches(WorldStation station, BlockPos3 pos) {
                return station != null && station.type == StationType.GT_SINGLEBLOCK && pos.equals(station.pos)
                        && meta == station.metaTileId && machine.equals(station.machineId);
            }
        }
        private transient Map<BlockPos3, CellOutput> cellOutputs = Map.of();

        private boolean tracksCells(ItemKey fluid) {
            return fluid.isFluid() && (fluid.equals(target)
                    || intermediates.items().containsKey(fluid) && !ProductionQueue.useStock(recipePins, fluid));
        }

        private Map<BlockPos3, String> cellProgress() {
            if (cellOutputs.isEmpty()) return Map.of();
            var progress = new LinkedHashMap<BlockPos3, String>();
            cellOutputs.forEach((pos, out) -> {
                if (out.kind != null && out.meta > 0 && !out.machine.isBlank())
                    progress.put(pos, out.remaining + "," + out.meta + "," + out.machine + "," + out.kind.damage
                            + "," + out.kind.amount + "," + out.kind.tags + "," + out.kind.id
                            + (out.fluid.equals(target) ? "" : "," + out.fluid.getFluidName()));
            });
            return progress;
        }

        private void readCells(Properties p) {
            for (var pos : inFlightMachines) {
                String raw = p.getProperty(cellKey(pos));
                if (raw == null) continue;
                try {
                    var row = raw.split(",", 8);
                    if (row.length < 7 || row[2].isBlank() || row[6].isBlank()) continue;
                    // 旧凭证只有七列，始终属于订单目标。中间料另存派工时的主产物流体。
                    var fluid = row.length == 7 ? target : ItemKey.fluid(row[7]);
                    if (!tracksCells(fluid)) continue;
                    int remaining = Integer.parseInt(row[0]), meta = Integer.parseInt(row[1]);
                    var kind = new CellKind(row[6], Integer.parseInt(row[3]), Integer.parseInt(row[4]), row[5]);
                    if (remaining < 0 || meta <= 0 || kind.damage < 0 || kind.amount <= 0
                            || !kind.tags.matches("-|[0-9a-f]{64}")) continue;
                    if (cellOutputs.isEmpty()) cellOutputs = new LinkedHashMap<>();
                    cellOutputs.put(pos, new CellOutput(null, null, row[2], meta, kind, fluid, remaining));
                } catch (NumberFormatException ignored) {
                    // 可选凭证损坏不影响原订单和其他机器。
                }
            }
        }

        private static String cellKey(BlockPos3 pos) {
            return "cellOutput." + pos.x + "," + pos.y + "," + pos.z;
        }

        private RecoverySnapshot keepCells(RecoverySnapshot next) {
            next.cellOutputs = cellOutputs;
            next.transfers = transfers;
            next.lineRuns = lineRuns;
            next.lineWorld = lineWorld;
            return next;
        }

        public boolean expectsCells(BlockPos3 pos, TileEntity tile) {
            var output = cellOutputs.get(pos);
            if (output == null || tile == null || tile.isInvalid()) return false;
            if (output.tile != null) return output.tile == tile;
            // 读档后第一次收货核对实际机型，随后仍只认这一台实体。余额归零也不能改计同名液槽。
            if (!output.matches(GtMachineInspector.inspectTileEntity(tile, pos), pos)) return false;
            cellOutputs.put(pos, new CellOutput(tile, null, output.machine, output.meta, output.kind,
                    output.fluid, output.remaining));
            return true;
        }

        public ItemKey cellFluid(BlockPos3 pos, TileEntity tile) {
            return expectsCells(pos, tile) ? cellOutputs.get(pos).fluid : null;
        }

        public int receiveCells(BlockPos3 pos, TileEntity tile, ItemStack stack, int units) {
            var output = cellOutputs.get(pos);
            if (output == null || tile == null || output.tile != tile || units <= 0 || output.remaining <= 0) return 0;
            if (output.sample != null && !ClickPrediction.sameKind(output.sample, stack)) return 0;
            if (output.kind != null && !output.kind.equals(CellKind.of(stack, output.fluid))) return 0;
            int received = Math.min(output.remaining, units);
            cellOutputs.put(pos, new CellOutput(tile, output.sample, output.machine, output.meta, output.kind,
                    output.fluid, output.remaining - received));
            return received;
        }

        public boolean awaitsDelivery() { return !pendingDeliveries.isEmpty(); }

        public String deliverySummary() {
            return pendingDeliveries.stream().map(d -> d.line + " · " + d.item.displayName + " ×" + d.quantity)
                    .collect(java.util.stream.Collectors.joining(" / "));
        }

        ActiveMachineRun liveOutput(Minecraft mc, Delivery delivery, BlockPos3 pos) {
            if (!liveIn(mc) || !pendingDeliveries.contains(delivery)) return null;
            for (var run : lineRuns.keySet()) {
                if (!canCollect(run, delivery)
                        || com.gtnhrts.production.lines.ProductionLineStore.get().getLine(run.boundLine.id) != run.boundLine)
                    continue;
                var access = com.gtnhrts.world.StorageAccessConfig.get();
                var host = run.baselineOutputHosts.get(pos);
                if (host == null || host.link() == null || !access.isLinePermitted(run.boundLine)
                        || !access.isLinePortPermitted(run.boundLine, pos)
                        || !host.matches(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), mc.getNetHandler())
                        || run.boundLine.findOutputPortsFor(delivery.item).stream().noneMatch(p -> p.pos.equals(pos))) continue;
                return run;
            }
            return null;
        }

        // Only the accepted change at this same output above its preload floor can reduce a live run.
        ActiveMachineRun manualPickup(Minecraft mc, Delivery delivery, BlockPos3 pos, int before, int after, int gain) {
            if (new TransferBalance(delivery.quantity, gain, before - after).paired() <= 0) return null;
            var run = liveOutput(mc, delivery, pos);
            if (run == null) return null;
            boolean primary = run.stage.recipe.primaryOutput.equals(delivery.item);
            var baseline = primary ? run.baselineOutputSnapshot : run.lineBaselines.get(delivery.item);
            if (!baseline.containsKey(pos) || after < baseline.get(pos)) return null;
            if (primary) run.collectedOutput += gain;
            else run.lineExtras.merge(delivery.item, gain, JobRecoveryManager::add);
            // An older snapshot can be queried before the next checkpoint. Only a witnessed pickup
            // authorizes narrowing that snapshot's first visit.
            lineRuns.put(run, new LineVisit(delivery.item, delivery.quantity, -1));
            return run;
        }

        ActiveMachineRun nextPickup(Minecraft mc, Delivery delivery, int missing) {
            if (mc.theWorld == null || mc.theWorld != lineWorld || missing <= 0 || missing > delivery.quantity
                    || !delivery.stored.isEmpty()) return null;
            for (var entry : lineRuns.entrySet()) {
                var run = entry.getKey();
                var previous = entry.getValue();
                if (previous != null && !previous.item.equals(delivery.item)) previous = null;
                if (previous == null && missing != delivery.quantity) continue;
                boolean eligible = canCollect(run, delivery, missing);
                if (!eligible || com.gtnhrts.production.lines.ProductionLineStore.get().getLine(run.boundLine.id) != run.boundLine)
                    continue;
                // 只有原输出口且已确认收货和背包缺口同步减少时才续收，重连后的旧记录不能授权点击。
                if (previous != null && previous.emptyVisits >= 0) {
                    if (!run.boundLine.findOutputPortsFor(delivery.item).stream().allMatch(port -> {
                        var host = run.baselineOutputHosts.get(port.pos);
                        return host != null && host.link() != null && host.link() == mc.getNetHandler()
                                && (host.barrel() != null || run.oversizedOutputs.contains(port.pos)
                                && host.matches(mc.theWorld.getTileEntity(
                                        port.pos.x, port.pos.y, port.pos.z), mc.getNetHandler()));
                    })) continue;
                    if (previous.missing > 0 && missing >= previous.missing) {
                        // 只有动作确实空跑结束，才允许下次手动继续。本次仍返回待收，不能自动循环。
                        if (previous.missing == missing && run.emptyCollectVisits > previous.emptyVisits)
                            entry.setValue(new LineVisit(delivery.item, 0, run.emptyCollectVisits));
                        return null;
                    }
                }
                entry.setValue(new LineVisit(delivery.item, missing, run.emptyCollectVisits));
                return run;
            }
            return null;
        }

        static boolean canCollect(ActiveMachineRun run, Delivery delivery) {
            return canCollect(run, delivery, delivery.quantity);
        }

        private static boolean canCollect(ActiveMachineRun run, Delivery delivery, int missing) {
            if (run.boundLine == null || !run.loadedOnce || run.checkingOldOutputs
                    || run.interruptedTransfer != null || run.outputDrainReceipt != null
                    || !(run.usesExternalOutput() || run.boundLine.mode == ProductionLine.Mode.BLACK_BOX)) return false;
            var ports = run.boundLine.findOutputPortsFor(delivery.item);
            if (ports.isEmpty()) return false;
            if (run.stage.recipe.primaryOutput.equals(delivery.item)) return outstandingOutput(run) == missing
                    && ports.stream().allMatch(p -> run.baselineOutputSnapshot.containsKey(p.pos));
            var baseline = run.lineBaselines.get(delivery.item);
            if (!run.collectsExtra(delivery.item) || baseline == null
                    || !ports.stream().allMatch(p -> baseline.containsKey(p.pos))) return false;
            for (var extra : run.stage.recipe.extraOutputs) if (extra.item.equals(delivery.item))
                return (long) run.batchesAvailableForHarvest() * extra.count - run.lineExtras.getOrDefault(delivery.item, 0) == missing;
            return false;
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
            return keepCells(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines,
                    savedAtMs, recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput,
                    pendingDeliveries, fluidBalances, returns, sharedInventory, value));
        }

        /** 并行订单共用背包，只有本单的产物回执才能增加交付进度。 */
        RecoverySnapshot sharingInventory() {
            if (sharedInventory) return this;
            return keepCells(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines,
                    savedAtMs, recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput,
                    pendingDeliveries, fluidBalances, returns, true, intermediates));
        }

        public RecoverySnapshot bind(String id) {
            return keepTransfers(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines,
                    savedAtMs, recipePins, confirmedRecipes, committedRecipes, id, confirmedOutput, pendingDeliveries,
                    fluidBalances, returns, sharedInventory, intermediates));
        }

        RecoverySnapshot withPreviousOutput(int received) {
            if (received <= 0) return this;
            int baseline = (int) Math.min(Integer.MAX_VALUE, (long) baselineInvCount + received);
            return keepCells(new RecoverySnapshot(target, originalCount, baseline, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    fluidBalances, returns, sharedInventory, intermediates));
        }

        /** 重规划只更新机器清单。初始库存和原订单数量必须始终成对保存。 */
        public RecoverySnapshot checkpoint(boolean queueMode, List<BlockPos3> machines, long savedAtMs) {
            return checkpoint(queueMode, machines, savedAtMs, confirmedRecipes);
        }

        RecoverySnapshot checkpoint(boolean queueMode, List<BlockPos3> machines, long savedAtMs,
                                            Map<String, String> confirmed) {
            return keepTransfers(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, machines, savedAtMs,
                    recipePins, confirmed, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    fluidBalances, returns, sharedInventory, intermediates));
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
            return keepCells(resized);
        }

        RecoverySnapshot checkpointJob(Minecraft mc, boolean runningQueue, ProductionJob job) {
            var runs = job.recoveryRuns();
            // 收齐主产与结清仓室、借用工具是两个时刻。仍有余额的控制器必须保留。
            var pendingRuns = runs.stream().filter(run -> !job.manualCompletion(run) && !job.isStageCompleted(run.stage.stageIndex)
                    || run.hasFluidReturns() || !run.catalystsLoaded.isEmpty()
                    || run.interruptedTransfer != null || run.outputDrainReceipt != null).toList();
            if (mc != null) rememberLocations(pendingRuns);
            var saved = checkpoint(runningQueue, collectInFlightPositions(pendingRuns), System.currentTimeMillis(),
                    job.getConfirmedRecipes()).withProgress(job.getPlan(), job::producedStage, runs,
                    mc == null ? null : item -> countTargetInInventory(mc, item),
                    job.partialCraftProduct(), job.partialCraftItems(), job.oxygenReturnReservations(runs),
                    job.extraReceipts());
            var current = new OrderTransfers();
            current.merge(job.transfers());
            for (var run : pendingRuns) current.track(run);
            current.merge(transfers);
            saved.transfers = current;
            if (mc != null) saved.lineWorld = mc.theWorld;
            if (mc != null && saved.awaitsDelivery() && job.lineTransfersSettled()) {
                saved.lineRuns = new LinkedHashMap<>();
                for (var run : pendingRuns) if (run.boundLine != null) saved.lineRuns.put(run, null);
            }
            for (var run : runs) {
                var fluid = run.stage.recipe.primaryOutput;
                if (!tracksCells(fluid) || run.boundLine != null || run.checkingOldOutputs || !run.loadedOnce
                        || run.assignedStation == null || run.assignedStation.type != StationType.GT_SINGLEBLOCK
                        || run.stage.consumedInputs.isEmpty() || job.isStageCompleted(run.stage.stageIndex)) continue;
                var sample = ItemKeyAdapter.primaryCell(run.stage.recipe);
                if (sample == null) continue;
                var station = run.assignedStation;
                var pos = station.pos;
                // 卸载时只能使用本次派工的控制器，不能去下一世界取同坐标的实体。
                var tile = mc == null || mc.theWorld == null ? null : mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                if (mc != null && (tile == null || tile.isInvalid())) continue;
                var copy = sample.copy();
                var kind = CellKind.of(copy, fluid);
                if (tile == null && kind == null) continue;
                if (saved.cellOutputs.isEmpty()) saved.cellOutputs = new LinkedHashMap<>();
                saved.cellOutputs.put(pos, new CellOutput(tile, copy, station.machineId, station.metaTileId,
                        kind, fluid, outstandingFedOutput(run)));
            }
            return saved;
        }

        RecoverySnapshot withProgress(ProductionPlan plan, java.util.function.IntPredicate completed,
                                      List<ActiveMachineRun> runs, java.util.function.ToIntFunction<ItemKey> inBag) {
            return withProgress(plan, completed, runs, inBag, null, 0, Map.of(), Map.of());
        }

        private RecoverySnapshot withProgress(ProductionPlan plan, java.util.function.IntPredicate completed,
                                              List<ActiveMachineRun> runs, java.util.function.ToIntFunction<ItemKey> inBag,
                                              ItemKey partialProduct, int partialCraft, Map<ItemKey, Integer> reserved,
                                              Map<ItemKey, Integer> extras) {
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
                if (!run.hasUntouchedInputs()) {
                    for (var extra : run.stage.recipe.extraOutputs) {
                        if (!run.collectsExtra(extra.item)) continue;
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
                    add(inBag == null ? 0 : inBag.applyAsInt(item), count), count, lines.get(item))));
            return keepTransfers(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId,
                    (int) Math.max(confirmedOutput, Math.min(Integer.MAX_VALUE, received)),
                    deliveries, balances(runs, reserved), returns, sharedInventory,
                    intermediates.checkpoint(plan, completed, runs, inBag, partialProduct, partialCraft, extras)));
        }

        RecoverySnapshot withFluidBalances(List<FluidBalance> current) {
            return keepCells(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    current, returns, sharedInventory, intermediates));
        }

        RecoverySnapshot withReturns(OrderStorageReturns live) {
            return keepCells(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pendingDeliveries,
                    fluidBalances, live, sharedInventory, intermediates));
        }

        RecoverySnapshot withDeliveries(List<Delivery> pending) {
            if (pending.equals(pendingDeliveries)) return this;
            return keepCells(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, confirmedOutput, pending,
                    fluidBalances, returns, sharedInventory, intermediates));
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
            return keepCells(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, delivered, List.of(),
                    fluidBalances, returns, sharedInventory, intermediates.delivered(pendingDeliveries)));
        }

        RecoverySnapshot receivedTarget(int quantity) {
            if (quantity <= 0) return this;
            return keepCells(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, inFlightMachines, savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId, add(confirmedOutput, quantity),
                    pendingDeliveries, fluidBalances, returns, sharedInventory, intermediates));
        }

        RecoverySnapshot afterHarvest(int inventory) {
            int delivered = confirmedOutput;
            for (var delivery : pendingDeliveries) {
                if (delivery.item.matches(target) && inventory >= delivery.requiredInBag)
                    delivered = add(delivered, delivery.quantity);
            }
            return keepTransfers(new RecoverySnapshot(target, originalCount, baselineInvCount, queueMode, List.of(), savedAtMs,
                    recipePins, confirmedRecipes, committedRecipes, entryId,
                    Math.max(delivered, originalCount - computeRemaining(inventory)),
                    List.of(), List.of(), returns, sharedInventory, intermediates));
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

        private boolean hasSameProgress(Saved saved) {
            if (saved == null) return false;
            var previous = saved.snapshot;
            return Objects.equals(entryId, previous.entryId) && Objects.equals(target, previous.target)
                    && originalCount == previous.originalCount && baselineInvCount == previous.baselineInvCount
                    && transfers.same(previous.transfers) && transfers.balances().equals(saved.due)
                    && fluidBalances.equals(previous.fluidBalances) && intermediates.equals(previous.intermediates)
                    && confirmedOutput == previous.confirmedOutput && pendingDeliveries.equals(previous.pendingDeliveries)
                    && queueMode == previous.queueMode && sharedInventory == previous.sharedInventory
                    && inFlightMachines.equals(previous.inFlightMachines) && cellProgress().equals(saved.cells)
                    && Objects.equals(recipePins, previous.recipePins) && confirmedRecipes.equals(previous.confirmedRecipes)
                    && committedRecipes.equals(previous.committedRecipes);
        }
    }

    // 回收动作与后续快照共享待收余额。缓存必须另外保留写盘时的值，不能拿同一个可变表比较。
    private record Saved(RecoverySnapshot snapshot, Map<BlockPos3, String> cells,
                         Map<OrderTransfers.OutputGroup, Integer> due) {
        Saved(RecoverySnapshot snapshot) { this(snapshot, snapshot.cellProgress(), snapshot.transfers.balances()); }
    }

    private static final JobRecoveryManager INSTANCE = new JobRecoveryManager();
    private Saved memorySnapshot;
    private String checkedWorldDimKey = "";
    private boolean diskCheckedForKey;
    private boolean snapshotSavedToDisk;
    private File lastSnapshotFile;
    private final Map<String, Saved> parked = new LinkedHashMap<>();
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
        return outstandingFedOutput(run);
    }

    private static int outstandingFedOutput(ActiveMachineRun run) {
        // 只有整批已投物料可以有待收产物，尚未投出的批次仍由规划器处理。
        return outstandingFedOutput(run, fedBatches(run));
    }

    private static int fedBatches(ActiveMachineRun run) {
        return ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                run.stage.batches, run.stage.consumedInputs, run.remainingItemsToLoad, run.remainingFluidsToLoad);
    }

    private static int outstandingFedOutput(ActiveMachineRun run, int fed) {
        long expected = Math.min(run.stage.expectedOutputCount, (long) fed * run.stage.recipe.primaryOutputCount);
        return (int) Math.max(0, expected - run.collectedOutput);
    }

    // 断点只负责续单。位置另存入玩家所在存档和维度的仓储缓存，取消断点不删除线索。
    static void rememberLocations(List<ActiveMachineRun> runs) {
        var registry = com.gtnhrts.world.StationRegistry.get();
        for (var run : runs) {
            if (run.assignedStation == null || run.boundLine != null || run.checkingOldOutputs) continue;
            var products = new LinkedHashSet<ItemKey>();
            products.add(run.stage.recipe.primaryOutput);
            for (var out : run.stage.recipe.extraOutputs) products.add(out.item);
            var boxes = new LinkedHashSet<>(run.outputBoxes.keySet());
            boxes.addAll(run.reservedDestinations);
            for (var pos : boxes) registry.rememberStorage(pos, products);
            if (!run.stage.consumedInputs.isEmpty() && !run.hasUntouchedInputs())
                recordOutputs(run, boxes, fedBatches(run));
            products.addAll(run.stage.consumedInputs.keySet());
            for (var station : MachinePorts.controllers(run)) registry.rememberMachine(station, products);
        }
    }

    static void settleLocations(ActiveMachineRun run) {
        recordOutputs(run, Set.of(), 0);
    }

    private static void recordOutputs(ActiveMachineRun run, Set<BlockPos3> boxes, int fed) {
        var registry = com.gtnhrts.world.StationRegistry.get();
        var recipe = run.stage.recipe;
        for (var station : MachinePorts.controllers(run)) {
            registry.recordPendingOutput(station, recipe.primaryOutput, boxes, outstandingFedOutput(run, fed) > 0);
            for (var extra : recipe.extraOutputs) if (!extra.item.equals(recipe.primaryOutput))
                registry.recordPendingOutput(station, extra.item, boxes,
                        (long) run.machineBatches(fed) * extra.count > run.receivedByproducts.getOrDefault(extra.item, 0));
        }
    }

    public static List<BlockPos3> collectInFlightPositions(List<ActiveMachineRun> runningRuns) {
        Set<BlockPos3> machines = new LinkedHashSet<>();
        if (runningRuns != null) {
            for (ActiveMachineRun r : runningRuns) {
                if (r == null || r.checkingOldOutputs || r.hasUntouchedInputs() && r.interruptedTransfer == null
                        && !r.loadedOnce && !r.creditedInputs && !r.hasFluidReturns()) continue;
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
            memorySnapshot = new Saved(snap);
            return;
        }
        this.memorySnapshot = new Saved(snap);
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
            if (snapshot != null && file.equals(orderFile(world, snapshot.entryId))) parked.put(snapshot.entryId, new Saved(snapshot));
        }
    }

    void saveParked(Minecraft mc, RecoverySnapshot snapshot) {
        var world = resolveFile(mc, true);
        var file = orderFile(world, snapshot.entryId);
        if (file == null) return;
        bindParked(world);
        if (snapshot.hasSameProgress(parked.get(snapshot.entryId)) || tryWriteSnapshot(file, snapshot))
            parked.put(snapshot.entryId, new Saved(snapshot));
    }

    void reserveMachines(Minecraft mc, Set<BlockPos3> occupied) {
        var latest = load(mc);
        if (latest != null) occupied.addAll(latest.inFlightMachines);
        for (var saved : parked.values()) occupied.addAll(saved.snapshot.inFlightMachines);
        for (var pos : List.copyOf(occupied)) {
            var station = com.gtnhrts.world.StationRegistry.get().getRecoveryStation(pos);
            if (station != null) MachineDispatch.reservePorts(station, occupied);
        }
    }

    RecoverySnapshot loadForOrder(Minecraft mc, String id) {
        var latest = load(mc);
        if (id == null) return latest;
        bindParked(resolveFile(mc, false));
        var own = parked.get(id);
        if (latest != null && id.equals(latest.entryId) && (own == null || latest.savedAtMs >= own.snapshot.savedAtMs))
            return latest;
        return own == null ? null : own.snapshot;
    }

    public RecoverySnapshot load(Minecraft mc) {
        String key = resolveWorldDimKey(mc);
        if (key == null) return null;
        if (key.equals(checkedWorldDimKey)) {
            if (memorySnapshot != null) return memorySnapshot.snapshot;
            if (diskCheckedForKey) return null;
        }
        File f = resolveFile(mc, false);
        lastSnapshotFile = f;
        RecoverySnapshot loaded = (f != null && f.isFile()) ? readSnapshot(f) : null;
        bindParked(f);
        if (loaded != null) {
            var moreRecent = parked.get(loaded.entryId);
            if (moreRecent != null && moreRecent.snapshot.savedAtMs > loaded.savedAtMs) loaded = moreRecent.snapshot;
        } else loaded = parked.values().stream().map(Saved::snapshot)
                .max(java.util.Comparator.comparingLong(s -> s.savedAtMs)).orElse(null);
        this.checkedWorldDimKey = key;
        this.diskCheckedForKey = true;
        this.memorySnapshot = loaded == null ? null : new Saved(loaded);
        this.snapshotSavedToDisk = loaded != null;
        return loaded;
    }

    /** 卸载时 theWorld 可能已经为空或指向下一维度，只能更新同一订单原先的文件。 */
    void saveBeforeWorldChange(RecoverySnapshot snapshot) {
        if (snapshot == null || lastSnapshotFile == null || memorySnapshot == null
                || !Objects.equals(snapshot.entryId, memorySnapshot.snapshot.entryId)
                || !snapshot.target.equals(memorySnapshot.snapshot.target)) return;
        // 卸载时读不到背包。保留同一订单最后核实的固体和满单元余额，恢复时再用背包增量核对。
        snapshot = snapshot.withIntermediates(snapshot.intermediates.preserveCollected(memorySnapshot.snapshot.intermediates));
        if (!snapshot.pendingDeliveries.isEmpty()) {
            // 世界已卸载时背包不可读。不能把待收条件重置成从零开始。
            List<Delivery> pending = new ArrayList<>();
            for (Delivery current : snapshot.pendingDeliveries) {
                int baseline = current.item.matches(snapshot.target) ? snapshot.baselineInvCount : 0;
                for (Delivery old : memorySnapshot.snapshot.pendingDeliveries) {
                    if (old.item.equals(current.item)) baseline = old.requiredInBag - old.quantity;
                }
                pending.add(new Delivery(current.item, add(baseline, current.quantity), current.quantity, current.line));
            }
            snapshot = snapshot.withDeliveries(pending).preserveDeliveries(memorySnapshot.snapshot);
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
        boolean removed = old != null && old.snapshot.matchesOrder(entryId, target);
        if (removed) {
            orderFile(parkedWorld, entryId).delete();
            parked.remove(entryId);
        }
        if (saved == null || !saved.matchesOrder(entryId, target)) return removed;
        clearLatest(mc);
        parked.values().stream().map(Saved::snapshot).max(java.util.Comparator.comparingLong(s -> s.savedAtMs))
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
        return planBranches(plan, activePins).committed();
    }

    record PlanBranches(Map<String, String> committed, Set<String> mixed) {}

    static PlanBranches planBranches(ProductionPlan plan, Map<String, String> activePins) {
        if (plan == null || !plan.success) return new PlanBranches(Map.of(), Set.of());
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
        return new PlanBranches(Collections.unmodifiableMap(collected), Set.copyOf(conflicted));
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
        snap.transfers.write(p);
        if (snap.sharedInventory) p.setProperty("sharedInventory", "true");
        p.setProperty("queueMode", Boolean.toString(snap.queueMode));
        p.setProperty("confirmedOutput", Integer.toString(snap.confirmedOutput));
        snap.cellProgress().forEach((pos, row) -> p.setProperty(RecoverySnapshot.cellKey(pos), row));
        p.setProperty("fluidCount", Integer.toString(snap.fluidBalances.size()));
        for (int i = 0; i < snap.fluidBalances.size(); i++) {
            var t = snap.fluidBalances.get(i);
            p.setProperty("fluid." + i, t.port.x + "," + t.port.y + "," + t.port.z + ","
                    + t.controller.x + "," + t.controller.y + "," + t.controller.z + "," + t.meta + ","
                    + t.initial + "," + t.poured + "," + t.due + "," + t.fluid);
            if (!t.lineId.isEmpty()) p.setProperty("fluidLine." + i, t.lineId);
            if (t.oxygenPerBatch > 0) p.setProperty("oxygenPerBatch." + i, Integer.toString(t.oxygenPerBatch));
            if (t.tanks != null) {
                var tanks = t.tanks;
                p.setProperty("oxygenTanks." + i, tanks.stage + "," + tanks.keep + ","
                        + tanks.original + "," + tanks.reclaimed);
                String prefix = "oxygenReserve." + i + ".";
                tanks.reserved.forEach((key, count) -> p.setProperty(prefix + key.canonicalKey(), count.toString()));
            }
            if (t.shared != null) p.setProperty("fluidGroup." + i,
                    t.shared.stage + "," + t.shared.perBatch + "," + t.shared.remaining);
            var b = t.blast;
            if (b != null) p.setProperty("blastOutput." + i, b.bus.x + "," + b.bus.y + "," + b.bus.z + ","
                    + b.drain.x + "," + b.drain.y + "," + b.drain.z + "," + b.remainingMb + "," + b.count
                    + "," + b.fluid + "," + b.item.canonicalKey());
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
                BlastOutput blast = null;
                var output = p.getProperty("blastOutput." + i);
                if (output != null) {
                    var fields = output.split(",", 10);
                    if (fields.length != 10) return null;
                    int[] b = java.util.Arrays.stream(fields, 0, 8).mapToInt(Integer::parseInt).toArray();
                    var item = ItemKey.fromCanonicalKey(fields[9]);
                    if (item == null || item.isFluid() || b[6] < 0 || b[7] <= 0) return null;
                    blast = new BlastOutput(new BlockPos3(b[0], b[1], b[2]), new BlockPos3(b[3], b[4], b[5]),
                            fields[8], b[6], item, b[7]);
                }
                balances.add(new FluidBalance(new BlockPos3(v[0],v[1],v[2]), new BlockPos3(v[3],v[4],v[5]),
                        v[6],row[10],v[7],v[8],v[9], p.getProperty("fluidLine." + i, ""), shared, blast,
                        Integer.parseInt(p.getProperty("oxygenPerBatch." + i, "0")), OxygenTanks.read(p, i)));
            }
            var snapshot = new RecoverySnapshot(ItemKey.fromSavedTarget(reg, meta, name), orig, base, qMode, machines, savedAt,
                    Boolean.parseBoolean(p.getProperty("hasRecipePins")) ? pins : null, confirmed, committed,
                    p.getProperty("entryId"), done, deliveries, balances, new OrderStorageReturns(),
                    Boolean.parseBoolean(p.getProperty("sharedInventory", "false")), OrderIntermediates.read(p));
            snapshot.readCells(p);
            snapshot.transfers = OrderTransfers.read(p);
            return snapshot;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[JobRecovery] Failed to read recovery snapshot: {}", t.toString());
            return null;
        }
    }
}
