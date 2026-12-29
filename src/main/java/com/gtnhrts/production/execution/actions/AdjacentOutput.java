package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerDispenser;
import net.minecraft.inventory.Slot;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityDropper;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.gtnhrts.production.execution.actions.IExecutionStep.Status;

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
    private Container inspectedMachine;
    private boolean itemTransfer;
    private Container window;
    private int wait, windowId;
    private MultiblockWindow busWindow;
    private Pickup pending;
    private boolean started;
    private boolean retriedSample;
    private Pickup pendingExtra;
    private int extraWait;

    boolean hasPendingTransfer() {
        return pending != null || pendingExtra != null || oldOutputs.hasPendingTransfer()
                || finalOutputs.hasPendingTransfer() || clicks.hasQueuedOps();
    }

    /** A transfer is credited once, only from its actual source and the same exact player stack. */
    static final class Pickup {
        final Container window;
        final int id;
        final BlockPos3 box;
        final ItemKey key;
        final net.minecraft.item.ItemStack stack;
        final int beforePlayer, beforeOutput, requested;
        private final InventoryPlayer bag;
        final StorageTransferBalance balance;
        private final Slot source;
        ClickPrediction.MachineOutput output;

        Pickup(Container window, BlockPos3 box, ItemKey key, Slot source, List<Slot> outputs,
               List<Slot> players, int requested, InventoryPlayer bag) {
            this.window = window;
            id = window.windowId;
            this.box = box;
            this.key = key;
            this.requested = requested;
            this.source = source;
            stack = source.getStack().copy();
            balance = new StorageTransferBalance(window, box, stack, requested, outputs, players);
            this.bag = bag;
            beforePlayer = MachineTransfer.carried(bag, stack);
            beforeOutput = count(outputs);
        }

        private int count(List<Slot> slots) {
            int n = 0;
            for (Slot s : slots) {
                var current = s.getStack();
                if (current != null && stack.isItemEqual(current)
                        && net.minecraft.item.ItemStack.areItemStackTagsEqual(stack, current)) n += current.stackSize;
            }
            return n;
        }

        private boolean ready(InventoryPlayer inventory) {
            return inventory == bag && bag.getItemStack() == null && !ClickReceipts.live().unsettled();
        }

        int confirmed(InventoryPlayer inventory) {
            if (!ready(inventory)) return 0;
            return balance.confirmedOutput(MachineTransfer.carried(bag, stack) - beforePlayer);
        }

        int received(Container current, BlockPos3 pos, List<Slot> outputs, InventoryPlayer inventory) {
            if (current != window || current.windowId != id || !box.equals(pos)) return -1;
            if (!ready(inventory)) return 0;
            int gain = MachineTransfer.carried(bag, stack) - beforePlayer;
            if (output != null && (balance.verified() || output.received() > 0)) {
                if (current.getSlot(source.slotNumber) != source
                        || source.getHasStack() && MachineTransfer.count(source.getStack(), stack) == 0) return -1;
                if (output.received() > 0) return gain == output.received() ? gain : 0;
                return gain > 0 && gain <= Math.min(stack.getMaxStackSize(), source.getSlotStackLimit()) ? gain : 0;
            }
            int confirmed = balance.confirmedOutput(gain);
            if (confirmed > 0 || balance.verified()) return confirmed;
            // 仅收到重同步而没有完整 S32 时，仍可用原窗口两端吻合的实物差额核对。
            int loss = beforeOutput - count(outputs);
            if (gain > requested || loss > requested || gain < 0 || loss < 0) return -1;
            return IdleOutputCleanup.transferConfirmed(gain, loss, requested) ? gain : 0;
        }
    }

    String failure = "";

    static int available(int current, int initial, int expected, int collected) {
        if (initial < 0) return 0;
        return Math.min(Math.max(0, current - initial), Math.max(0, expected - collected));
    }

    void advancePickup(Minecraft mc, GuiClickDriver driver) {
        var move = pending != null ? pending : pendingExtra;
        if (move != null) move.balance.dispatch(mc, driver, false);
        else driver.tick(mc);
    }

    static String denied(BlockPos3 box) {
        return "未收齐成品，输出面旁的箱子不可取 @" + box + "，请检查仓储范围、名单和取物权限";
    }

    /** 与原版 BlockChest 的开盖限制一致。模组箱子沿用各自的开窗逻辑。 */
    private static boolean lidBlocked(World world, BlockPos3 box) {
        if (box == null) return false;
        var block = world.getBlock(box.x, box.y, box.z);
        return (block == Blocks.chest || block == Blocks.trapped_chest)
                && world.isSideSolid(box.x, box.y + 1, box.z, ForgeDirection.DOWN);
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

    /** 仅代理投料的单机仍由机器自身收货，必须在向输入箱投料前采样。 */
    static boolean inputProxy(ActiveMachineRun run) {
        return run.usesMachineIo() && run.assignedStation != null
                && run.assignedStation.type == StationType.GT_SINGLEBLOCK
                && run.boundLine.outputPorts.isEmpty() && !run.stage.recipe.primaryOutput.isFluid();
    }

    private static boolean exportsItems(Minecraft mc, BlockPos3 pos, Container open) {
        if (!(open instanceof ModularContainer gui) || !(gui.getGuiData() instanceof PosGuiData data)
                || data.getTileEntity() != mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)
                || !gui.getSyncManager().isOpen() || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
        var panel = gui.getSyncManager().getMainPSM();
        if (panel == null || !panel.isInitialised()) return false;
        var toggle = panel.findSyncHandlerNullable("itemAutoOutput", BooleanSyncValue.class);
        return toggle != null && toggle.getBoolValue();
    }

    /** 只对有候选箱子的单机等候本次开窗的初始同步。关闭导出时让普通投料继续使用原窗口。 */
    private Status checkMachine(Minecraft mc, ActiveMachineRun run) {
        var station = run.assignedStation;
        if (run.loadedOnce || station.type != StationType.GT_SINGLEBLOCK || run.stage.recipe.primaryOutput.isFluid()
                || run.boundLine != null && !inputProxy(run)) return Status.DONE;
        var pos = station.getTelemetryPos();
        if (walk == null) {
            var candidates = GtMachineInspector.candidateOutputBoxes(mc.theWorld, pos);
            if (candidates.isEmpty() || candidates.equals(GtMachineInspector.autoOutputBoxes(mc.theWorld, pos, false)))
                return Status.DONE;
            walk = WalkAndOpenAction.blueprintMachine(pos, station.displayName);
        }
        if (!run.directOperationPermitted()) return fail(mc, "机器权限已变化 @" + pos);
        Status status = walk.tick(mc);
        if (status == Status.FAILED) return fail(mc, walk.getFailureReason());
        if (status != Status.DONE) return status;
        walk = null;
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        itemTransfer = exportsItems(mc, pos, open);
        if (run.boundLine == null && GtMachineInspector.autoOutputBoxes(mc.theWorld, pos, itemTransfer).isEmpty())
            inspectedMachine = open;
        else HeadlessContainerHelper.closeServerContainerSafely(mc);
        return Status.DONE;
    }

    boolean takeInspectedMachine(Minecraft mc) {
        var open = inspectedMachine;
        inspectedMachine = null;
        return open != null && open == HeadlessContainerHelper.getOpenServerContainer(mc);
    }

    Status prepare(Minecraft mc, ActiveMachineRun run) {
        if (run.outputBoxesChecked) return Status.DONE;
        if (!started) {
            Status inspected = checkMachine(mc, run);
            if (inspected != Status.DONE) return inspected;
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
            if (!run.loadedOnce && (run.boundLine == null || inputProxy(run)) && (!run.stage.recipe.primaryOutput.isFluid()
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
                    // 其他工序仍在操作的总线，即使毗邻同一台高炉也不能采样或取货。
                    if (run.otherRunPorts.contains(source)) return fail(mc, "输出端口已分配给其他工序 @" + source);
                    if (run.parallel == null && run.sharedFurnaceBuses.containsKey(source)) {
                        run.outputBoxes.put(source, new ActiveMachineRun.OutputBox(source, null, -1));
                        if (!preflightBuses.containsKey(source)) queue.add(source);
                    }
                    for (var box : GtMachineInspector.autoOutputBoxes(mc.theWorld, source, itemTransfer)) {
                        if (run.outputBoxes.containsKey(box) || preflightBuses.containsKey(box)) continue;
                        var partner = StationRegistry.findPairedDoubleChestPos(mc.theWorld, box);
                        if (partner != null && run.outputBoxes.containsKey(partner)) continue;
                        if (run.otherRunPorts.contains(box) || (partner != null && run.otherRunPorts.contains(partner)))
                            return fail(mc, "输出箱仍由其他工序使用 @" + box);
                        if (!readable(mc, run, box, partner)) {
                            run.inaccessibleOutputBox = box;
                            continue;
                        }
                        run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(source, partner, -1));
                        queue.add(box);
                    }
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

    boolean collectMachine(Minecraft mc, ActiveMachineRun run, Container open) {
        var source = run.assignedStation.getTelemetryPos();
        itemTransfer = exportsItems(mc, source, open);
        collect(run);
        queue.retainAll(GtMachineInspector.autoOutputBoxes(mc.theWorld, source, itemTransfer));
        return !queue.isEmpty();
    }

    Status finishBuses(Minecraft mc, ActiveMachineRun run) {
        if (!finishing) {
            queue.clear();
            queue.addAll(run.pendingOutputBuses().keySet());
            finishing = true;
        }
        return visit(mc, run, null);
    }

    Status visit(Minecraft mc, ActiveMachineRun run, java.util.function.IntConsumer account) {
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
        if (!bus && (!GtMachineInspector.autoOutputBoxes(mc.theWorld, info.source(), itemTransfer).contains(box)
                || !Objects.equals(info.partner(), StationRegistry.findPairedDoubleChestPos(mc.theWorld, box))
                || !readable(mc, run, box, info.partner()))) {
            return fail(mc, "输出面、箱子或仓储权限已变化 @" + box);
        }
        if (window == null) {
            if (!bus && (lidBlocked(mc.theWorld, box) || lidBlocked(mc.theWorld, info.partner()))) {
                return fail(mc, "输出箱 @" + box + " 的箱盖被上方方块挡住，请把箱子移到机器侧面并调整输出方向，或换成能在下方打开的容器");
            }
            if (walk == null) walk = bus ? new WalkAndOpenAction(box, "核对机器输出总线", controller)
                    : WalkAndOpenAction.storage(box, sampling ? "核对输出箱库存" : "收取自动输出", info.source());
            Status status = walk.tick(mc);
            if (status == Status.FAILED) return fail(mc, walk.getFailureReason());
            if (status != Status.DONE) return Status.RUNNING;
            window = HeadlessContainerHelper.getOpenServerContainer(mc);
            windowId = window == null ? -1 : window.windowId;
            walk = null;
            if (bus && window != null) {
                var actualOwner = owner != null ? owner : StationRegistry.get().getRecoveryStation(controller);
                if (actualOwner == null) return fail(mc, "无法核实输出总线控制器 @" + controller);
                var members = run.parallel == null ? List.of(actualOwner) : run.parallel.members;
                busWindow = MultiblockWindow.capture(mc, box, MultiblockTransfers.Port.OUTPUT_BUS, members);
                if (busWindow == null) return fail(mc, "输出窗口无法对应当前总线 @" + box);
            }
            wait = 0;
        }
        Container current = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (window == null || window != current || current.windowId != windowId) {
            if (!sampling && settleClosedPickup(mc, run, box, account)) {
                // 已结账的点击不能重放。尚有缺口时从同一箱重新读取可收数量。
                window = null;
                busWindow = null;
                clicks.clear();
                if (run.isComplete() && !moreByproducts(run)) queue.clear();
                return Status.RUNNING;
            }
            if (hasPendingTransfer()) throw new ClickReceipts.Hold("收货回执未决时换窗，请核对 @" + box);
            // 连续开两个总线时上一个界面的关闭确认可能晚到。只读采样可以重开一次，取物中途不能重放点击。
            if (bus && sampling && !retriedSample && current == null && mc.thePlayer.inventory.getItemStack() == null) {
                retriedSample = true;
                emptyTicks = 0;
                window = null;
                return Status.RUNNING;
            }
            return fail(mc, (bus ? "并联机器输出总线已关闭 @" : "输出箱已关闭 @") + box);
        }
        if (bus && (busWindow == null || !busWindow.valid(mc))) return fail(mc, "输出总线实例已发生变化 @" + box);
        if (!clicks.isIdle() || !clicks.ensureCursorEmpty(mc, window)) {
            emptyTicks = 0;
            advancePickup(mc, clicks);
            return Status.RUNNING;
        }
        if (++wait < 4 || HeadlessContainerHelper.isAsyncSlotSyncPending(window, wait)) return Status.RUNNING;
        var tile = mc.theWorld.getTileEntity(box.x, box.y, box.z);
        boolean dropper = !bus && tile instanceof TileEntityDropper;
        if (ChestWindowSync.waiting(window) || dropper && !ChestWindowSync.received(window)) {
            if (wait < 80) return Status.RUNNING;
            return fail(mc, "输出箱尚未同步 @" + box);
        }
        var slots = ContainerSlotAdapter.inspect(window, null, tile);
        List<Slot> outputs = bus ? slots.machineOutputSlots : slots.storageSlots;
        if (outputs.isEmpty() || slots.craftResultSlot != null
                || dropper && (!(window instanceof ContainerDispenser) || outputs.size() != 9)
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
            com.gtnhrts.FailureLog.event("完工已核对本批输出，保留额外库存 @" + box + " recipe=" + run.stage.recipe.recipeId);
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
        if (pending != null) {
            int received = pending.received(window, box, outputs, mc.thePlayer.inventory);
            if (received == 0 && wait < 40) return Status.RUNNING;
            if (received <= 0 || sampling) throw new ClickReceipts.Hold("无法确认外接输出入包 @" + box);
            pending = null;
            account.accept(received);
        }
        if (info != null && !run.expectedSolidByproducts().isEmpty()) {
            if (wait < 10) return Status.RUNNING;
            Status extra = handleByproducts(mc, run, box, window, slots, outputs, clicks, sampling, bus, false);
            if (extra != Status.DONE) return extra;
        }
        if (sampling) {
            if (count == 0 && wait < 10) return Status.RUNNING;
            if (info != null) run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(info.source(), info.partner(), count));
        } else if (!run.stage.recipe.primaryOutput.isFluid()) {
            int need = available(count, info.initialCount(), run.expectedHarvest(), run.collectedOutput);
            if (run.hasSolidBatchLimit() && !run.isDirectSolidifier())
                need = Math.min(need, Math.max(0, run.maximumOutput(run.primaryPerBatch()) - run.collectedOutput));
            // 传送带与自动输出可能略晚于停机回包。在同一窗口只读等待，不重新点击或重开。
            if (need == 0 && !run.isComplete() && wait < (bus ? 10 : 30)) return Status.RUNNING;
            if (source != null && need > 0) {
                var stack = source.getStack();
                var dest = MachineProcessAction.findPlayerDestinationSlot(slots, stack);
                if (dest == null) {
                    run.outputBlockedByInventory = true;
                } else {
                    int take = OutputPickup.amount(source, dest, need);
                    if (take <= 0 || !source.canTakeStack(mc.thePlayer)) return fail(mc, "输出槽无法安全拆分 @" + box);
                    if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack))
                        return fail(mc, "取出外接成品需要防热或防寒装备 @" + box);
                    pending = new Pickup(window, box, run.stage.recipe.primaryOutput, source,
                            outputs, slots.playerSlots, take, mc.thePlayer.inventory);
                    OutputPickup.enqueue(clicks, window, source, dest, take, bus);
                    advancePickup(mc, clicks);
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
        if (!sampling && (run.isComplete() && !moreByproducts(run) || run.outputBlockedByInventory)) queue.clear();
        return Status.RUNNING;
    }

    private static boolean moreByproducts(ActiveMachineRun run) {
        return run.expectedSolidByproducts().entrySet().stream().anyMatch(
                e -> run.receivedByproducts.getOrDefault(e.getKey(), 0) < e.getValue());
    }

    private boolean settleClosedPickup(Minecraft mc, ActiveMachineRun run, BlockPos3 box,
                                       java.util.function.IntConsumer account) {
        var move = pending != null ? pending : pendingExtra;
        if (move == null || move.window != window || move.id != windowId || !move.box.equals(box)
                || clicks.hasQueuedOps()) return false;
        int received = move.confirmed(mc.thePlayer.inventory);
        if (received <= 0) return false;
        if (move == pending) {
            pending = null;
            account.accept(received);
        } else {
            pendingExtra = null;
            run.recordSolidByproduct(move.key, received);
        }
        com.gtnhrts.FailureLog.event("输出箱换窗前已确认入包 @" + box + " " + move.key + " ×" + received);
        return true;
    }

    Status handleByproducts(Minecraft mc, ActiveMachineRun run, BlockPos3 box, Container open,
            ContainerSlotAdapter slots, List<Slot> outputs, GuiClickDriver driver, boolean sample, boolean bus, boolean privateBus) {
        if (pendingExtra != null) {
            if (++extraWait < 4) return Status.RUNNING;
            int delta = pendingExtra.received(open, box, outputs, mc.thePlayer.inventory);
            if (delta == 0 && extraWait < 40) return Status.RUNNING;
            if (delta <= 0) throw new ClickReceipts.Hold("无法核实固体副产物收货 @" + box);
            run.recordSolidByproduct(pendingExtra.key, delta);
            pendingExtra = null;
        }
        var baseline = run.priorByproducts.computeIfAbsent(box, ignored -> new LinkedHashMap<>());
        for (var expected : run.expectedSolidByproducts().entrySet()) {
            ItemKey key = expected.getKey();
            if (!bus) {
                var info = run.outputBoxes.get(box);
                var feet = com.gtnhrts.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (info == null || !readable(StorageAccessConfig.get(), feet, key, box, info.partner())) continue;
            }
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
            int prior = baseline.getOrDefault(key, bus ? 0 : -1);
            int received = run.receivedByproducts.getOrDefault(key, 0);
            int need = available(count, prior, expected.getValue(), received);
            if (need == 0 || source == null) continue;
            var stack = source.getStack();
            Slot dest = MachineProcessAction.findPlayerDestinationSlot(slots, stack);
            if (dest == null) {
                run.outputBlockedByInventory = true;
                return Status.DONE;
            }
            int requestedExtra = OutputPickup.amount(source, dest, need);
            if (requestedExtra <= 0) continue; // 不可拆的额外副产物留在原槽。
            if (!source.canTakeStack(mc.thePlayer)
                    || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack)) {
                failure = "无法安全分离副产物 @" + box + " " + key.displayName;
                return Status.FAILED;
            }
            pendingExtra = new Pickup(open, box, key, source, outputs, slots.playerSlots, requestedExtra, mc.thePlayer.inventory);
            extraWait = 0;
            if (privateBus && requestedExtra == stack.stackSize) {
                pendingExtra.output = OutputPickup.shiftPrivate(driver, open, source);
            } else {
                OutputPickup.enqueue(driver, open, source, dest, requestedExtra, bus);
            }
            advancePickup(mc, driver);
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
        if (hasPendingTransfer()) throw new ClickReceipts.Hold(reason);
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
