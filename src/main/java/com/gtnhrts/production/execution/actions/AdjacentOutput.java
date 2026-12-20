package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntityChest;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status;

/** 单方块和多方块总线共用的输出箱访问。只从亲自开箱确认过的库存增量中收货。 */
final class AdjacentOutput {
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final ArrayDeque<BlockPos3> queue = new ArrayDeque<>();
    private WalkAndOpenAction walk;
    private Container window;
    private int wait, beforeMove = -1;
    private boolean started;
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
        return readable(StorageAccessConfig.get(), feet, run.stage.recipe.primaryOutput, pos, other);
    }

    static boolean readable(StorageAccessConfig rules, BlockPos3 feet, ItemKey target, BlockPos3 pos, BlockPos3 other) {
        return rules.isStorageReadable(pos, feet, target) && (other == null || rules.isStorageReadable(other, feet, target));
    }

    Status prepare(Minecraft mc, ActiveMachineRun run) {
        if (run.outputBoxesChecked) return Status.DONE;
        if (!started) {
            started = true;
            run.outputBoxes.clear();
            run.inaccessibleOutputBox = null;
            var station = run.assignedStation;
            if (!run.loadedOnce && run.boundLine == null && !run.stage.recipe.primaryOutput.isFluid()) {
                List<BlockPos3> sources = station.type == StationType.GT_MULTIBLOCK ? station.outputBuses
                        : station.type == StationType.GT_SINGLEBLOCK ? List.of(station.getTelemetryPos()) : List.of();
                for (var source : sources) {
                    var box = GtMachineInspector.getAutoOutputAdjacentInventoryPos(mc.theWorld, source);
                    if (box == null || run.outputBoxes.containsKey(box)) continue;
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

    Status visit(Minecraft mc, ActiveMachineRun run, Runnable account) {
        boolean sampling = account == null;
        if (queue.isEmpty()) return Status.DONE;
        BlockPos3 box = queue.element();
        var info = run.outputBoxes.get(box);
        if (!box.equals(GtMachineInspector.getAutoOutputAdjacentInventoryPos(mc.theWorld, info.source()))
                || !Objects.equals(info.partner(), StationRegistry.findPairedDoubleChestPos(mc.theWorld, box))
                || !readable(mc, run, box, info.partner())) {
            return fail(mc, "输出面、箱子或仓储权限已变化 @" + box);
        }
        if (window == null) {
            if (walk == null) walk = new WalkAndOpenAction(box, sampling ? "核对输出箱库存" : "收取自动输出", info.source());
            Status status = walk.tick(mc);
            if (status == Status.FAILED) return fail(mc, walk.getFailureReason());
            if (status != Status.DONE) return Status.RUNNING;
            window = HeadlessContainerHelper.getOpenServerContainer(mc);
            walk = null;
            wait = 0;
        }
        if (window == null || window != HeadlessContainerHelper.getOpenServerContainer(mc))
            return fail(mc, "输出箱已关闭 @" + box);
        if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, window)) {
            clicks.tick(mc);
            return Status.RUNNING;
        }
        if (++wait < 4 || HeadlessContainerHelper.isAsyncSlotSyncPending(window, wait)) return Status.RUNNING;
        var tile = mc.theWorld.getTileEntity(box.x, box.y, box.z);
        var slots = ContainerSlotAdapter.inspect(window, null, tile);
        if (slots.storageSlots.isEmpty() || slots.craftResultSlot != null
                || (tile instanceof TileEntityChest && slots.storageSlots.size() != (info.partner() == null ? 27 : 54)))
            return fail(mc, "无法核对输出箱槽位 @" + box);
        int count = 0;
        Slot source = null;
        for (var slot : slots.storageSlots) {
            if (slot.getHasStack() && ItemKeyAdapter.stackMatches(slot.getStack(), run.stage.recipe.primaryOutput)) {
                count += slot.getStack().stackSize;
                if (source == null) source = slot;
            }
        }
        if (sampling) {
            if (count == 0 && wait < 10) return Status.RUNNING;
            run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(info.source(), info.partner(), count));
        } else {
            account.run();
            if (beforeMove >= 0 && run.collectedOutput <= beforeMove) {
                if (wait < 20) return Status.RUNNING;
                return fail(mc, "输出箱取货未确认 @" + box);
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
                    if (take <= 0 || !source.canTakeStack(mc.thePlayer)) return fail(mc, "输出箱无法取货 @" + box);
                    beforeMove = run.collectedOutput;
                    clicks.enqueueMoveExact(window, source, dest, take);
                    wait = 0;
                    return Status.RUNNING;
                }
            }
        }
        StationRegistry.get().recordOpenStorageContainer(box, window);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        window = null;
        queue.remove();
        if (!sampling && (run.isComplete() || run.outputBlockedByInventory)) queue.clear();
        return Status.RUNNING;
    }

    String status() {
        if (walk != null) return walk.getStatusText();
        return window == null ? null : "核对自动输出箱 " + queue.peek();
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
