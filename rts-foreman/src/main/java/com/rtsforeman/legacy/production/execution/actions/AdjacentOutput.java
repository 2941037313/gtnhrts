package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.production.execution.ActiveMachineRun;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.gui.ContainerSlotAdapter;
import com.rtsforeman.legacy.production.execution.gui.GuiClickDriver;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntityChest;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.rtsforeman.legacy.production.execution.actions.IExecutionStep.Status;

/** 投料前收取本组空闲机器的旧成品。外接箱只读采样，收货时只取新增的目标产物。 */
final class AdjacentOutput {
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final ArrayDeque<BlockPos3> queue = new ArrayDeque<>();
    private final Map<BlockPos3, WorldStation> preflightBuses = new LinkedHashMap<>();
    final IdleOutputCleanup oldOutputs = new IdleOutputCleanup();
    private final IdleOutputCleanup finalOutputs = new IdleOutputCleanup(true);
    private boolean finishing;
    private int emptyTicks;

    BlockPos3 currentBus() {
        return finishing ? queue.peek() : null;
    }
    private WalkAndOpenAction walk;
    private Container window;
    private int wait, beforeMove = -1;
    private boolean started;
    private boolean retriedSample;
    private ItemKey pendingExtra;
    private int beforeExtra, extraWait, requestedExtra;
    String failure = "";

    static int available(int current, int initial, int expected, int collected) {
        if (initial < 0) return 0;
        return Math.min(Math.max(0, current - initial), Math.max(0, expected - collected));
    }

    static String denied(BlockPos3 box) {
        return "未收齐成品，输出面旁的箱子不可取 @" + box + "，请检查仓储范围、名单和取物权限";
    }

    private static boolean readable(Minecraft mc, ActiveMachineRun run, BlockPos3 pos, BlockPos3 other) {
        var player = mc.thePlayer;
        var feet = new BlockPos3((int) Math.floor(player.posX), (int) Math.floor(player.posY + 0.52),
                (int) Math.floor(player.posZ));
        if (run.stage.recipe.primaryOutput.isFluid()) {
            return run.expectedSolidByproducts().keySet().stream().allMatch(
                    key -> readable(StorageAccessConfig.get(), feet, key, pos, other));
        }
        return readable(StorageAccessConfig.get(), feet, run.stage.recipe.primaryOutput, pos, other);
    }

    static boolean readable(StorageAccessConfig rules, BlockPos3 feet, ItemKey target, BlockPos3 pos, BlockPos3 other) {
        return rules.isStorageReadable(pos, feet, target) && (other == null || rules.isStorageReadable(other, feet, target));
    }

    /** 只认直接共用输入总线的高炉，不沿共墙关系继续向外找。输出也共用时走普通收料流程。 */
    static Map<BlockPos3, BlockPos3> splitOutputs(WorldStation station, Collection<WorldStation> peers) {
        Map<BlockPos3, BlockPos3> buses = new LinkedHashMap<>();
        for (BlockPos3 bus : station.outputBuses) buses.put(bus, station.pos);
        for (WorldStation peer : peers) {
            if (!station.sharesBlastInputWith(peer)) continue;
            for (BlockPos3 bus : peer.outputBuses) buses.putIfAbsent(bus, peer.pos);
        }
        return buses.size() > station.outputBuses.size() ? buses : Map.of();
    }

    private static boolean stillLinked(Minecraft mc, ActiveMachineRun run, BlockPos3 bus, BlockPos3 controller) {
        WorldStation peer = StationRegistry.get().getRecoveryStation(controller);
        return peer != null && peer.outputBuses.contains(bus)
                && (controller.equals(run.assignedStation.pos)
                    || (run.parallel != null && run.parallel.members.stream().anyMatch(m -> m.pos.equals(controller)))
                    || (run.assignedStation.sharesBlastInputWith(peer) && GtMachineInspector.isBlastOutputBus(mc.theWorld, peer, bus)))
                && StorageAccessConfig.get().isPublicStationPermitted(peer, null)
                && GtMachineInspector.liveItemBus(mc.theWorld, peer, bus, false)
                && GtMachineInspector.bindingLive(mc.theWorld, controller);
    }

    Status prepare(Minecraft mc, ActiveMachineRun run) {
        if (run.outputBoxesChecked) return Status.DONE;
        if (!started) {
            started = true;
            run.outputBoxes.clear();
            run.sharedFurnaceBuses.clear();
            run.inaccessibleOutputBox = null;
            var station = run.assignedStation;
            if (!run.loadedOnce && run.boundLine == null && station.type == StationType.GT_MULTIBLOCK) {
                var members = run.parallel == null ? List.of(station) : run.parallel.members;
                for (var member : members) {
                    for (var bus : member.outputBuses) preflightBuses.putIfAbsent(bus, member);
                }
                queue.addAll(preflightBuses.keySet());
            }
            if (!run.loadedOnce && run.boundLine == null && (!run.stage.recipe.primaryOutput.isFluid()
                    || (station.type == StationType.GT_MULTIBLOCK && !run.expectedSolidByproducts().isEmpty()))) {
                Collection<BlockPos3> sources = station.type == StationType.GT_MULTIBLOCK ? station.outputBuses
                        : station.type == StationType.GT_SINGLEBLOCK ? List.of(station.getTelemetryPos()) : List.of();
                if (run.parallel != null) {
                    for (var member : run.parallel.members) for (var bus : member.outputBuses) {
                        run.sharedFurnaceBuses.putIfAbsent(bus, member.pos);
                    }
                sources = run.parallel.outputBuses;
                } else if (!run.stage.recipe.primaryOutput.isFluid() && station.isBlastFurnace() && !station.inputBuses.isEmpty()) {
                    var peers = StationRegistry.get().getStationsOfType(StationType.GT_MULTIBLOCK);
                    run.sharedFurnaceBuses.putAll(splitOutputs(station, peers));
                    if (!run.sharedFurnaceBuses.isEmpty()) sources = run.sharedFurnaceBuses.keySet();
                }
                for (var source : sources) {
                // 分组内已在投料前清过的真实总线统一走机器收货。只对未参与分组的邻炉保留库存基线。
                if (run.parallel == null && run.sharedFurnaceBuses.containsKey(source)) {
                        run.outputBoxes.put(source, new ActiveMachineRun.OutputBox(source, null, -1));
                        if (!preflightBuses.containsKey(source)) queue.add(source);
                    }
                    var box = GtMachineInspector.getAutoOutputAdjacentInventoryPos(mc.theWorld, source);
                    if (box == null || run.outputBoxes.containsKey(box) || preflightBuses.containsKey(box)) continue;
                    var partner = StationRegistry.findPairedDoubleChestPos(mc.theWorld, box);
                    if (partner != null && run.outputBoxes.containsKey(partner)) continue;
                    if (!readable(mc, run, box, partner)) {
                        run.inaccessibleOutputBox = box;
                        continue;
                    }
                    run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(source, partner, -1));
                    queue.add(box);
                }
            }
        }
        Status status = visit(mc, run, null);
        if (status == Status.DONE) run.outputBoxesChecked = true;
        return status;
    }

    void collect(ActiveMachineRun run) {
        queue.clear();
        queue.addAll(run.outputBoxes.keySet());
    }

    Status finishBuses(Minecraft mc, ActiveMachineRun run) {
        if (!finishing) {
            queue.clear();
            queue.addAll(run.pendingOutputBuses().keySet());
            finishing = true;
        }
        return visit(mc, run, null);
    }

    Status visit(Minecraft mc, ActiveMachineRun run, Runnable account) {
        boolean sampling = account == null;
        if (queue.isEmpty()) return Status.DONE;
        BlockPos3 box = queue.element();
        var info = run.outputBoxes.get(box);
        WorldStation owner = sampling ? preflightBuses.get(box) : null;
        if (finishing) {
            BlockPos3 controller = run.pendingOutputBuses().get(box);
            if (controller == null || !stillLinked(mc, run, box, controller)
                    || !StorageAccessConfig.get().isMachinePartPermitted(box)) {
                return fail(mc, "完工时输出总线归属或权限已变化 @" + box);
            }
            owner = StationRegistry.get().getRecoveryStation(controller);
            if (owner == null) return fail(mc, "完工时控制器已变化 @" + controller);
        }
        if (owner == null && info == null) return fail(mc, "输出位置已变化 @" + box);
        BlockPos3 controller = owner == null ? run.sharedFurnaceBuses.get(info.source()) : owner.pos;
        boolean bus = owner != null || (controller != null && box.equals(info.source()));
        if (owner != null && (!GtMachineInspector.liveItemBus(mc.theWorld, owner, box, false)
                || !StorageAccessConfig.get().isPublicStationPermitted(owner, null)
                || !GtMachineInspector.bindingLive(mc.theWorld, owner.pos))) {
            return fail(mc, "机器输出总线或权限已变化 @" + box);
        }
        if (owner == null && controller != null && !stillLinked(mc, run, info.source(), controller)) {
            return fail(mc, "并联控制器或总线权限已变化 @" + info.source());
        }
        if (!bus && (!box.equals(GtMachineInspector.getAutoOutputAdjacentInventoryPos(mc.theWorld, info.source()))
                || !Objects.equals(info.partner(), StationRegistry.findPairedDoubleChestPos(mc.theWorld, box))
                || !readable(mc, run, box, info.partner()))) {
            return fail(mc, "输出面、箱子或仓储权限已变化 @" + box);
        }
        if (window == null) {
            if (walk == null) walk = new WalkAndOpenAction(box,
                bus ? "核对机器输出总线" : sampling ? "核对输出箱库存" : "收取自动输出", bus ? controller : info.source());
            Status status = walk.tick(mc);
            if (status == Status.FAILED) return fail(mc, walk.getFailureReason());
            if (status != Status.DONE) return Status.RUNNING;
            window = HeadlessContainerHelper.getOpenServerContainer(mc);
            walk = null;
            wait = 0;
        }
        Container current = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (window == null || window != current) {
            // 连续开两个总线时上一个界面的关闭确认可能晚到。只读采样可以重开一次，取物中途不能重放点击。
            if (bus && sampling && !retriedSample && current == null && mc.thePlayer.inventory.getItemStack() == null) {
                retriedSample = true;
                emptyTicks = 0;
                window = null;
                return Status.RUNNING;
            }
            return fail(mc, (bus ? "并联机器输出总线已关闭 @" : "输出箱已关闭 @") + box);
        }
        if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, window)) {
            emptyTicks = 0;
            clicks.tick(mc);
            return Status.RUNNING;
        }
        if (++wait < 4 || HeadlessContainerHelper.isAsyncSlotSyncPending(window, wait)) return Status.RUNNING;
        var tile = mc.theWorld.getTileEntity(box.x, box.y, box.z);
        var slots = ContainerSlotAdapter.inspect(window, null, tile);
        List<Slot> outputs = bus ? slots.machineOutputSlots : slots.storageSlots;
        if (outputs.isEmpty() || slots.craftResultSlot != null
                || (!bus && tile instanceof TileEntityChest && outputs.size() != (info.partner() == null ? 27 : 54)))
            return fail(mc, "无法核对输出槽位 @" + box);
        if (finishing) {
            if (wait < 10) return Status.RUNNING;
            Status result = finalOutputs.tick(mc, window, slots, clicks, box, run);
            if (result == Status.FAILED) {
                if (!finalOutputs.needsSpace) return fail(mc, finalOutputs.failure);
                run.outputBlockedByInventory = true;
                cancel(mc);
                return Status.DONE;
            }
            if (result != Status.DONE) {
                emptyTicks = 0;
                return result;
            }
            if (++emptyTicks < 4) return Status.RUNNING;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            window = null;
            emptyTicks = 0;
            retriedSample = false;
            queue.remove();
            run.confirmOutputBusEmpty(box);
            com.rtsforeman.legacy.FailureLog.event("完工已确认输出总线为空 @" + box + " recipe=" + run.stage.recipe.recipeId);
            return Status.RUNNING;
        }
        if (owner != null) {
            if (wait < 8) return Status.RUNNING;
            Status cleanup = oldOutputs.tick(mc, window, slots, clicks, box, run);
            if (cleanup == Status.FAILED) return fail(mc, oldOutputs.failure);
            if (cleanup != Status.DONE) return cleanup;
            run.recordEmptyBeforeLoad(box);
        }
        int count = 0;
        Slot source = null;
        for (var slot : outputs) {
            if (slot.getHasStack() && ItemKeyAdapter.stackMatches(slot.getStack(), run.stage.recipe.primaryOutput)) {
                count += slot.getStack().stackSize;
                if (source == null) source = slot;
            }
        }
        if (run.stage.recipe.primaryOutput.isFluid() && info != null) {
            if (wait < 10) return Status.RUNNING;
            Status extra = handleByproducts(mc, run, box, window, slots, outputs, clicks, sampling, bus);
            if (extra != Status.DONE) return extra;
        } else if (sampling) {
            if (count == 0 && wait < 10) return Status.RUNNING;
            if (info != null) run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(info.source(), info.partner(), count));
        } else {
            account.run();
            if (beforeMove >= 0 && run.collectedOutput <= beforeMove) {
                if (wait < 20) return Status.RUNNING;
                return fail(mc, "输出槽取货未确认 @" + box);
            }
            beforeMove = -1;
            int need = available(count, info.initialCount(), run.stage.expectedOutputCount, run.collectedOutput);
            if (need == 0 && !run.isComplete() && wait < 10) return Status.RUNNING;
            if (source != null && need > 0) {
                var stack = source.getStack();
                var dest = MachineProcessAction.findPlayerDestinationSlot(slots, stack);
                if (dest == null) {
                    run.outputBlockedByInventory = true;
                } else {
                    int space = Math.min(dest.getSlotStackLimit(), stack.getMaxStackSize())
                            - (dest.getHasStack() ? dest.getStack().stackSize : 0);
                    int take = Math.min(Math.min(need, space), stack.stackSize);
                    if (take <= 0 || !source.canTakeStack(mc.thePlayer)) return fail(mc, "输出槽无法取货 @" + box);
                    // 只出不进的总线不能把多取的半组放回原槽。遇到混在一起的历史库存时禁止整组搬走。
                    boolean whole = bus && (need >= stack.stackSize
                            || (info.initialCount() == 0 && run.canCollectWholeStack(box, stack.stackSize)));
                    if (bus && !whole && !source.isItemValid(stack)) {
                        return fail(mc, "并联机器输出中混有原库存，请单独收取 @" + box);
                    }
                    beforeMove = run.collectedOutput;
                    if (whole) clicks.enqueueShiftClick(window, source.slotNumber);
                    else clicks.enqueueMoveExact(window, source, dest, take);
                    wait = 0;
                    return Status.RUNNING;
                }
            }
        }
        if (!bus) StationRegistry.get().recordOpenStorageContainer(box, window);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        window = null;
        queue.remove();
        retriedSample = false;
        if (!sampling && ((!run.stage.recipe.primaryOutput.isFluid() && run.isComplete()) || run.outputBlockedByInventory)) queue.clear();
        return Status.RUNNING;
    }

    Status handleByproducts(Minecraft mc, ActiveMachineRun run, BlockPos3 box, Container open,
            ContainerSlotAdapter slots, List<Slot> outputs, GuiClickDriver driver, boolean sample, boolean bus) {
        if (pendingExtra != null) {
            if (++extraWait < 4) return Status.RUNNING;
            int delta = com.rtsforeman.legacy.production.execution.ProductionInventory.countSolidIncludingCursor(mc, pendingExtra) - beforeExtra;
            if (delta <= 0 || delta > requestedExtra) {
                if (extraWait < 40) return Status.RUNNING;
                failure = "无法确认固体副产物入包 @" + box + " " + pendingExtra.displayName;
                return Status.FAILED;
            }
            run.receivedByproducts.merge(pendingExtra, delta, Integer::sum);
            pendingExtra = null;
        }
        var baseline = run.priorByproducts.computeIfAbsent(box, ignored -> new LinkedHashMap<>());
        for (var expected : run.expectedSolidByproducts().entrySet()) {
            ItemKey key = expected.getKey();
            int count = 0;
            Slot source = null;
            for (Slot slot : outputs) {
                if (!slot.getHasStack() || !ItemKeyAdapter.stackMatches(slot.getStack(), key)) continue;
                count += slot.getStack().stackSize;
                if (source == null) source = slot;
            }
            if (sample) {
                baseline.put(key, count);
                continue;
            }
            int need = available(count, baseline.getOrDefault(key, bus ? 0 : -1), expected.getValue(),
                    run.receivedByproducts.getOrDefault(key, 0));
            if (need == 0 || source == null) continue;
            var stack = source.getStack();
            Slot dest = MachineProcessAction.findPlayerDestinationSlot(slots, stack);
            if (dest == null) {
                run.outputBlockedByInventory = true;
                return Status.DONE;
            }
            int space = Math.min(dest.getSlotStackLimit(), stack.getMaxStackSize())
                    - (dest.getHasStack() ? dest.getStack().stackSize : 0);
            requestedExtra = Math.min(Math.min(need, stack.stackSize), space);
            if (requestedExtra <= 0 || !source.canTakeStack(mc.thePlayer)
                    || (bus && stack.stackSize > need && !source.isItemValid(stack))) {
                failure = "无法安全分离副产物 @" + box + " " + key.displayName;
                return Status.FAILED;
            }
            pendingExtra = key;
            beforeExtra = com.rtsforeman.legacy.production.execution.ProductionInventory.countSolidIncludingCursor(mc, key);
            extraWait = 0;
            if (bus && requestedExtra == stack.stackSize) driver.enqueueShiftClick(open, source.slotNumber);
            else driver.enqueueMoveExact(open, source, dest, requestedExtra);
            return Status.RUNNING;
        }
        return Status.DONE;
    }

    String status() {
        if (finishing && !queue.isEmpty()) return "完工清理输出总线 " + queue.peek() + " · 剩余 " + queue.size();
        if (walk != null) return walk.getStatusText();
        return window == null ? null : "核对输出库存 " + queue.peek();
    }

    private Status fail(Minecraft mc, String reason) {
        failure = reason;
        cancel(mc);
        return Status.FAILED;
    }

    void cancel(Minecraft mc) {
        if (walk != null) walk.cancel(mc);
        clicks.clear();
        if (window != null && window == HeadlessContainerHelper.getOpenServerContainer(mc))
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        window = null;
        walk = null;
    }
}
