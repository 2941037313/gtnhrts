package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ItemMovements;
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
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.JobRecoveryManager;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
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
    private final StationRead inquiry = new StationRead();
    private com.gtnhrts.world.RemoteMteGuiProbe.Read outputSwitch;
    private BlockPos3 collecting;
    private boolean itemTransfer;
    private Container window;
    private int wait, windowId;
    private MultiblockWindow busWindow;
    private StorageFetchAction storageFetch;
    private int storageWanted, bagBefore;
    private net.minecraft.item.ItemStack storageCell;
    private Pickup pending;
    private boolean started;
    private boolean checkedAtMachine;
    private boolean retriedSample;
    private Pickup pendingExtra;
    private int extraWait;

    private BlockPos3 plainExtra, plainPrimary;
    private BlockPos3 verifiedBox;
    private long verifiedAt;

    // 收货行走和等回包期间不逐帧重扫整张管网。换目标、到达窗口时重新核对。
    private boolean linked(World world, BlockPos3 source, BlockPos3 box) {
        long now = world.getTotalWorldTime();
        if (box.equals(verifiedBox) && now >= verifiedAt && now - verifiedAt < 10) return true;
        verifiedBox = null;
        if (!GtMachineInspector.autoOutputBoxes(world, source, itemTransfer).contains(box)) return false;
        verifiedAt = now;
        verifiedBox = box;
        return true;
    }
    boolean confirmingExtra() { return pendingExtra != null; }

    boolean reconcileRejected(Minecraft mc) {
        if (storageFetch != null) return storageFetch.reconcileRejected(mc);
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null || open != window) return false;
        if (pending != null) {
            if (pending.window != open || pending.bag != mc.thePlayer.inventory
                    || !OutputPickup.emptyShift(mc, open, pending.id, pending.source.slotNumber,
                    MachineTransfer.carried(pending.bag, pending.stack) - pending.beforePlayer)) return false;
            plainPrimary = pending.box;
            pending = null;
        } else if (!discardEmptyShift(mc, open)) return false;
        clicks.clear();
        return true;
    }

    boolean discardEmptyShift(Minecraft mc, Container open) {
        var move = pendingExtra;
        if (move == null || open != move.window || move.bag != mc.thePlayer.inventory
                || !OutputPickup.emptyShift(mc, open, move.id, move.source.slotNumber,
                        MachineTransfer.carried(move.bag, move.stack) - move.beforePlayer)) return false;
        plainExtra = move.box;
        pendingExtra = null;
        extraWait = 0;
        return true;
    }

    boolean hasPendingTransfer() {
        return storageFetch != null && storageFetch.hasPendingTransfer()
                || pending != null || pendingExtra != null || oldOutputs.hasPendingTransfer()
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

    private static boolean singleBlockCells(ActiveMachineRun run) {
        return run.assignedStation.type == StationType.GT_SINGLEBLOCK && run.stage.recipe.primaryFluidInCells();
    }

    private static boolean readable(Minecraft mc, ActiveMachineRun run, BlockPos3 pos, BlockPos3 other) {
        var player = mc.thePlayer;
        var feet = new BlockPos3((int) Math.floor(player.posX), (int) Math.floor(player.posY + 0.52),
                (int) Math.floor(player.posZ));
        if (singleBlockCells(run)) {
            var cell = ItemKeyAdapter.primaryCell(run.stage.recipe);
            return cell != null && readable(StorageAccessConfig.get(), feet, ItemKeyAdapter.fromStack(cell), pos, other);
        }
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
                && run.boundLine.outputPorts.isEmpty() && !run.stage.recipe.primaryFluidInTank();
    }

    static boolean exports(Minecraft mc, BlockPos3 pos, Container open, String toggleName) {
        if (!(open instanceof ModularContainer gui) || !gui.getSyncManager().isOpen()
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
        var tile = gui.getGuiData() instanceof PosGuiData data ? data.getTileEntity()
                : com.gtnhrts.world.RemoteMteGuiProbe.actionTile(open);
        if (tile == null || tile != mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)) return false;
        var panel = gui.getSyncManager().getMainPSM();
        if (panel == null || !panel.isInitialised()) return false;
        var toggle = panel.findSyncHandlerNullable(toggleName, BooleanSyncValue.class);
        return toggle != null && toggle.getBoolValue();
    }

    private Status checkMachine(Minecraft mc, ActiveMachineRun run) {
        var station = run.assignedStation;
        if (run.loadedOnce || station.type != StationType.GT_SINGLEBLOCK || run.stage.recipe.primaryFluidInTank()
                || run.boundLine != null && !inputProxy(run)) return Status.DONE;
        var pos = station.getTelemetryPos();
        if (outputSwitch == null) {
            var candidates = GtMachineInspector.candidateOutputBoxes(mc.theWorld, pos);
            if (candidates.isEmpty() || candidates.equals(GtMachineInspector.autoOutputBoxes(mc.theWorld, pos, false)))
                return Status.DONE;
            outputSwitch = new com.gtnhrts.world.RemoteMteGuiProbe.Read(pos, "itemAutoOutput");
        }
        if (!run.directOperationPermitted()) return fail(mc, "机器权限已变化 @" + pos);
        return outputSwitch.pending(mc, (sync, open) ->
                itemTransfer = Boolean.TRUE.equals(sync.received(open, "itemAutoOutput"))) ? Status.RUNNING : Status.DONE;
    }

    static boolean hasDirectOutput(StationType type) {
        return type == StationType.GT_SINGLEBLOCK || type == StationType.VANILLA_FURNACE;
    }

    Status prepare(Minecraft mc, ActiveMachineRun run) {
        if (run.outputBoxesChecked) return Status.DONE;
        if (!tanks.isEmpty() && prepareDigitalTanks(mc, run)) return Status.RUNNING;
        if (!started) {
            Status inspected = checkMachine(mc, run);
            if (inspected != Status.DONE) return inspected;
            started = true;
            run.outputBoxes.clear();
            run.sharedFurnaceBuses.clear();
            run.inaccessibleOutputBox = null;
            var station = run.assignedStation;
            if (!run.loadedOnce && run.boundLine == null && station.type == StationType.GT_SINGLEBLOCK
                    && run.stage.recipe.primaryFluidInTank()) {
                for (var pos : tankOutlets(mc, run)) if (permittedTank(mc, run, pos)
                        && UnifiedStorageBridge.isGtDigitalTank(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)))
                    com.gtnhrts.world.WorkshopObservations.get().requestStorage(pos);
            }
            if (!run.loadedOnce && run.boundLine == null && station.type == StationType.GT_MULTIBLOCK) {
                var members = run.parallel == null ? List.of(station) : run.parallel.members;
                for (var member : members) {
                    for (var bus : member.outputBuses) preflightBuses.putIfAbsent(bus, member);
                }
                queue.addAll(preflightBuses.keySet());
            }
            if (!run.loadedOnce && (run.boundLine == null || inputProxy(run)) && (!run.stage.recipe.primaryOutput.isFluid()
                    || singleBlockCells(run)
                    || (station.type == StationType.GT_MULTIBLOCK && !run.expectedSolidByproducts().isEmpty()))) {
                Collection<BlockPos3> sources = station.type == StationType.GT_MULTIBLOCK ? station.outputBuses
                        : hasDirectOutput(station.type) ? List.of(station.getTelemetryPos()) : List.of();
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
                    queueBoxes(mc, run, source);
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

    // 远处派工时区块可能还没同步。到达后用已经打开的本机界面检查一次，仍在投料前取基线。
    boolean sampleOnArrival(Minecraft mc, ActiveMachineRun run, Container open) {
        if (checkedAtMachine || run.loadedOnce || run.boundLine != null
                || !hasDirectOutput(run.assignedStation.type)) return false;
        checkedAtMachine = true;
        var source = run.assignedStation.getTelemetryPos();
        if (run.stage.recipe.primaryFluidInTank()) {
            if (!run.hasUntouchedInputs() || !exports(mc, source, open, "fluidAutoOutput")) return false;
            // 到达时才加载的分支可以在第一次投料前补读一次。已有可信读数时无需重新开窗。
            for (var pos : tankOutlets(mc, run)) {
                if (!permittedTank(mc, run, pos)
                        || !UnifiedStorageBridge.isGtDigitalTank(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))) continue;
                var current = tank(mc, run, pos);
                if (current == null) tanks.add(pos);
                else run.outputTanks.put(pos, current);
            }
            if (tanks.isEmpty()) return false;
        } else {
            itemTransfer = exports(mc, source, open, "itemAutoOutput");
            queueBoxes(mc, run, source);
            if (queue.isEmpty()) return false;
        }
        started = true;
        run.outputBoxesChecked = false;
        return true;
    }

    private void queueBoxes(Minecraft mc, ActiveMachineRun run, BlockPos3 source) {
        for (var box : GtMachineInspector.autoOutputBoxes(mc.theWorld, source, itemTransfer)) {
            if (preflightBuses.containsKey(box)) continue;
            var saved = run.outputBoxes.get(box);
            if (saved != null && (!checkedAtMachine || saved.initialCount() >= 0 || !run.hasUntouchedInputs())) continue;
            if (run.stage.recipe.primaryOutput.isFluid() && !singleBlockCells(run) && GtMachineInspector.dedicatedItemStorage(
                    mc.theWorld.getTileEntity(box.x, box.y, box.z))) continue;
            var partner = StationRegistry.findPairedDoubleChestPos(mc.theWorld, box);
            if (partner != null && run.outputBoxes.containsKey(partner)) continue;
            if (run.otherRunPorts.contains(box) || partner != null && run.otherRunPorts.contains(partner)) continue;
            if (!readable(mc, run, box, partner)) {
                if (!singleBlockCells(run)) run.inaccessibleOutputBox = box;
                continue;
            }
            var tile = mc.theWorld.getTileEntity(box.x, box.y, box.z);
            if (tile != null) run.baselineOutputHosts.put(box, new ActiveMachineRun.OutputHost(tile, mc.getNetHandler(),
                    OpeningInventory.isBarrel(tile) ? OpeningInventory.capture(tile, box) : null));
            run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(source, partner, -1));
            queue.add(box);
        }
        if (run.outputBoxes.values().stream().anyMatch(info -> source.equals(info.source()))
                && hasDirectOutput(run.assignedStation.type)) run.inaccessibleOutputBox = null;
    }

    static WorldStation receiver(Minecraft mc, ActiveMachineRun run, Container open) {
        if (run.assignedStation.type != StationType.GT_SINGLEBLOCK || run.boundLine != null) return null;
        var pos = run.assignedStation.getTelemetryPos();
        boolean fluid = run.stage.recipe.primaryFluidInTank();
        if (!(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)
                instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)
                || !exports(mc, pos, open, fluid ? "fluidAutoOutput" : "itemAutoOutput")) return null;
        var face = gt.getFrontFacing();
        if (face == null || face == ForgeDirection.UNKNOWN) return null;
        WorldStation receiver = null;
        for (var end : GtMachineInspector.outlets(mc.theWorld,
                pos.offset(face.offsetX, face.offsetY, face.offsetZ), face, fluid)) {
            if (end.equals(pos) || run.outputBoxes.containsKey(end)) continue;
            var next = StationRegistry.get().getStationAt(end);
            if (next == null || next.type != StationType.GT_SINGLEBLOCK
                    || !StorageAccessConfig.get().isPublicStationPermitted(next, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) continue;
            if (receiver != null) return null;
            receiver = next;
        }
        return receiver;
    }

    static String receiverHint(Minecraft mc, ActiveMachineRun run, Container open) {
        var next = receiver(mc, run, open);
        if (next == null) return "";
        var sample = com.gtnhrts.world.WorkshopObservations.get().sample(next);
        var product = run.stage.recipe.primaryOutput;
        long count = sample == null || sample.conflict() ? 0 : sample.current().inputs().stream()
                .filter(row -> product.matches(row.key())).mapToLong(row -> row.amount()).sum();
        return "，出口通向" + next.displayName + (count > 0 ? "，输入中有" + product.displayName + " ×" + count
                + (product.isFluid() ? " L" : "") : "，请检查是否自动转入");
    }

    static String itemTrace(Minecraft mc, ActiveMachineRun run, Container open) {
        var pos = run.assignedStation.getTelemetryPos();
        var product = run.stage.recipe.primaryOutput;
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        String direction = "未读到输出面";
        if (tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt) {
            var face = gt.getFrontFacing();
            if (face != null && face != ForgeDirection.UNKNOWN) {
                var next = pos.offset(face.offsetX, face.offsetY, face.offsetZ);
                var dest = mc.theWorld.getTileEntity(next.x, next.y, next.z);
                direction = face + " " + next + " " + (dest == null ? "无方块实体" : dest.getClass().getSimpleName());
            }
        }
        return "核对 " + product.displayName + " 本单实收=" + run.collectedOutput + "/" + run.expectedHarvest()
                + " 背包=" + JobRecoveryManager.countTargetInInventory(mc, product) + " 输出面=" + direction
                + " 已读到开启自动输出=" + exports(mc, pos, open, "itemAutoOutput") + " 输出箱=" + run.outputBoxes;
    }

    private static List<BlockPos3> tankOutlets(Minecraft mc, ActiveMachineRun run) {
        var source = run.assignedStation.getTelemetryPos();
        if (!mc.theWorld.blockExists(source.x, source.y, source.z)
                || !(mc.theWorld.getTileEntity(source.x, source.y, source.z)
                instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity machine)) return List.of();
        var side = machine.getFrontFacing();
        if (side == null || side == ForgeDirection.UNKNOWN) return List.of();
        return GtMachineInspector.outlets(mc.theWorld, source.offset(side.offsetX, side.offsetY, side.offsetZ), side, true);
    }

    static int drawerBalance(com.gtnhrts.compat.FunctionalDrawer.Tanks drawer, ItemKey product) {
        if (drawer == null || drawer.creative()) return -1;
        long total = 0;
        for (var slot : drawer.slots()) {
            if (slot.amount() <= 0) continue;
            if (slot.key() == null) return -1;
            if (product.matches(slot.key())) total += slot.amount();
        }
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    // GT 在联机客户端的世界方块上可能一直是空罐。只在投料前补读一次。
    private boolean prepareDigitalTanks(Minecraft mc, ActiveMachineRun run) {
        var pos = tanks.element();
        if (run.hasUntouchedInputs() && permittedTank(mc, run, pos)) {
            if (inquiry.storage(pos)) return true;
            int amount = inquiry.balance(mc, run.stage.recipe.primaryOutput, false);
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (amount >= 0 && UnifiedStorageBridge.isGtDigitalTank(tile))
                run.outputTanks.put(pos, new ActiveMachineRun.OutputTank(pos, tile, amount));
        }
        inquiry.reset();
        tanks.remove();
        return !tanks.isEmpty();
    }

    private static boolean permittedTank(Minecraft mc, ActiveMachineRun run, BlockPos3 pos) {
        return !pos.equals(run.assignedStation.getTelemetryPos()) && !run.otherRunPorts.contains(pos)
                && mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                && StorageAccessConfig.get().isStorageReadable(pos, InputOverrideHandler.getPlayerFeet(mc.thePlayer),
                run.stage.recipe.primaryOutput);
    }

    private static ActiveMachineRun.OutputTank tank(Minecraft mc, ActiveMachineRun run, BlockPos3 pos) {
        var product = run.stage.recipe.primaryOutput;
        if (!permittedTank(mc, run, pos)) return null;
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (UnifiedStorageBridge.isGtDigitalTank(tile)) {
            var fresh = com.gtnhrts.world.WorkshopObservations.get().storageReply(pos, System.currentTimeMillis() - 1500);
            if (fresh == null) return null;
            int amount = StationRead.amount(fresh, product);
            return amount < 0 ? null : new ActiveMachineRun.OutputTank(pos, tile, amount);
        }
        if (com.gtnhrts.compat.FunctionalDrawer.isFluidDrawer(tile)) {
            int amount = drawerBalance(com.gtnhrts.compat.FunctionalDrawer.tanks(tile), product);
            return amount < 0 ? null : new ActiveMachineRun.OutputTank(pos, tile, amount);
        }
        var reading = UnifiedStorageBridge.readTank(tile);
        if (!reading.known()) return null;
        var liquid = reading.contents();
        if (liquid != null && (liquid.getFluid() == null
                || !product.getFluidName().equalsIgnoreCase(liquid.getFluid().getName()))) return null;
        return new ActiveMachineRun.OutputTank(pos, tile, liquid == null ? 0 : liquid.amount);
    }

    static void sampleTank(Minecraft mc, ActiveMachineRun run, Container open) {
        if (run.assignedStation.type != StationType.GT_SINGLEBLOCK || run.boundLine != null
                || !run.stage.recipe.primaryFluidInTank() || !run.hasUntouchedInputs()) return;
        if (!exports(mc, run.assignedStation.getTelemetryPos(), open, "fluidAutoOutput")) {
            run.outputTanks.clear();
            return;
        }
        for (var pos : tankOutlets(mc, run)) {
            var current = tank(mc, run, pos);
            if (current != null) run.outputTanks.put(pos, current);
        }
    }

    static String fluidTrace(Minecraft mc, ActiveMachineRun run, Container open) {
        var product = run.stage.recipe.primaryOutput;
        var output = FluidGuiHelper.findSingleblockOutputTankWith(open, product.getFluidName());
        var external = new java.util.StringJoiner("、").setEmptyValue("无可读输出罐");
        for (var pos : tankOutlets(mc, run)) {
            var current = tank(mc, run, pos);
            var before = run.outputTanks.get(pos);
            if (current != null) external.add(pos + " " + (before != null && current.tile() == before.tile()
                    ? before.before() + "→" : "未知→") + current.before() + " L");
            else if (before != null) external.add(pos + " " + before.before() + "→未同步");
        }
        return product.displayName + " 本机实收 " + run.collectedOutput + "/" + run.expectedHarvest()
                + " L，输出槽 " + (output == null ? "未见目标液体" : output.getValue().amount + " L")
                + "，外接 " + external + "，背包总量 " + JobRecoveryManager.countTargetInInventory(mc, product) + " L";
    }

    private final ArrayDeque<BlockPos3> tanks = new ArrayDeque<>();

    boolean collectTank(Minecraft mc, ActiveMachineRun run, Container open) {
        tanks.clear();
        if (run.outputTanks.isEmpty() || !exports(mc, run.assignedStation.getTelemetryPos(), open, "fluidAutoOutput"))
            return false;
        for (var pos : tankOutlets(mc, run)) if (run.outputTanks.containsKey(pos)) tanks.add(pos);
        return !tanks.isEmpty();
    }

    private boolean nextTank(Minecraft mc, ActiveMachineRun run) {
        while (!tanks.isEmpty() && !run.isComplete() && !run.outputBlockedByInventory) {
            var pos = tanks.element();
            var before = run.outputTanks.get(pos);
            if (before == null || !permittedTank(mc, run, pos)
                    || before.tile() != mc.theWorld.getTileEntity(pos.x, pos.y, pos.z)) {
                tanks.remove();
                inquiry.reset();
                continue;
            }
            int current;
            if (UnifiedStorageBridge.isGtDigitalTank(before.tile())) {
                if (inquiry.storage(pos)) return true;
                current = inquiry.balance(mc, run.stage.recipe.primaryOutput, false);
                inquiry.reset();
            } else {
                var now = tank(mc, run, pos);
                current = now == null ? -1 : now.before();
            }
            tanks.remove();
            storageWanted = before.available(current, run.expectedHarvest() - run.collectedOutput);
            if (storageWanted == 0) continue;
            var product = run.stage.recipe.primaryOutput;
            bagBefore = JobRecoveryManager.countTargetInInventory(mc, product);
            storageFetch = new StorageFetchAction(pos, Map.of(product, storageWanted));
            return true;
        }
        return false;
    }

    boolean collectMachine(Minecraft mc, ActiveMachineRun run, Container open) {
        var source = run.assignedStation.getTelemetryPos();
        itemTransfer = exports(mc, source, open, "itemAutoOutput");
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

    // 满单元仍可从机器直接收。取物前无法核实的箱子不参与本次收货，不能沿用无效基线。
    private Status unavailable(Minecraft mc, ActiveMachineRun run, String reason) {
        // A read-only visit has not moved anything. A missed baseline must not become zero stock.
        var box = queue.isEmpty() ? null : run.outputBoxes.get(queue.peek());
        boolean sampling = !run.loadedOnce && box != null && box.initialCount() < 0
                && (hasDirectOutput(run.assignedStation.type)
                || queue.peek().equals(collecting) && !queue.peek().equals(box.source()));
        if (!hasPendingTransfer() && !sampling && box != null && !queue.peek().equals(box.source())) {
            com.gtnhrts.FailureLog.event("本次跳过暂不可用的支路 " + reason);
            cancel(mc);
            queue.remove();
            // 只结束这一趟。保留投料前的原库存，下次收货重新查连接，不把支路的货算成已收。
            return queue.isEmpty() ? Status.DONE : Status.RUNNING;
        }
        if (hasPendingTransfer() || !sampling && !singleBlockCells(run)) return fail(mc, reason);
        com.gtnhrts.FailureLog.event("未取得输出箱库存，仅从原机收货 " + reason);
        cancel(mc);
        run.outputBoxes.remove(queue.remove());
        return queue.isEmpty() ? Status.DONE : Status.RUNNING;
    }

    private int cells(Minecraft mc, BlockPos3 pos, ActiveMachineRun run) {
        var sample = ItemKeyAdapter.primaryCell(run.stage.recipe);
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (UnifiedStorageBridge.isJabbaBarrel(tile)) return UnifiedStorageBridge.barrelCells(tile, sample);
        if (com.gtnhrts.compat.StorageDrawerBridge.isDrawerTile(tile)) {
            var slots = com.gtnhrts.compat.StorageDrawerBridge.exactCells(tile, sample);
            return slots == null ? -1 : (int) Math.min(Integer.MAX_VALUE,
                    slots.stream().mapToLong(slot -> slot.storedCount).sum());
        }
        return inquiry.cells();
    }

    private int storageCount(Minecraft mc, BlockPos3 pos, ItemKey key, boolean starting) {
        int count = inquiry.balance(mc, key, starting);
        if (count < 0 && GtMachineInspector.dedicatedItemStorage(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))) {
            // 木桶、抽屉可直接同步方块库存。没收到读数时才补读，仍未知就不猜零。
            StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, pos);
            count = inquiry.balance(mc, key, starting);
        }
        return count;
    }

    /** Read the starting balance remotely. Only actual old cargo warrants a trip to an idle bus. */
    private Status observeOutput(Minecraft mc, ActiveMachineRun run, BlockPos3 pos, WorldStation owner,
                                 ActiveMachineRun.OutputBox info, boolean bus) {
        var registry = StationRegistry.get();
        if (bus) {
            var member = owner != null ? owner : registry.getRecoveryStation(run.sharedFurnaceBuses.get(pos));
            if (member != null && inquiry.port(mc, member, pos)) return Status.RUNNING;
        } else if (inquiry.storage(pos, singleBlockCells(run) ? ItemKeyAdapter.primaryCell(run.stage.recipe) : null))
            return Status.RUNNING;
        var stock = bus ? inquiry.stock() : null;
        if (owner != null && stock != null && !stock.entries().isEmpty()) {
            inquiry.reset();
            collecting = pos;
            return Status.RUNNING;
        }
        if (finishing) {
            run.finishOutputReview(pos);
        } else {
            if (owner != null && stock != null && stock.complete() && stock.entries().isEmpty())
                run.recordEmptyBeforeLoad(pos);
            if (info != null) {
                java.util.function.ToIntFunction<ItemKey> count = key -> {
                    if (key == null) return -1;
                    if (!bus) return storageCount(mc, pos, key, true);
                    if (stock == null) return -1;
                    long seen = stock.entries().stream().filter(row -> key.matches(row.key()))
                            .mapToLong(com.gtnhrts.world.MachineReading.Content::amount).sum();
                    return seen > 0 || stock.complete() ? (int) Math.min(Integer.MAX_VALUE, seen) : -1;
                };
                var product = singleBlockCells(run) ? ItemKeyAdapter.fromStack(ItemKeyAdapter.primaryCell(run.stage.recipe))
                        : run.stage.recipe.primaryOutput;
                int initial = !bus && singleBlockCells(run) ? cells(mc, pos, run) : count.applyAsInt(product);
                if (!bus && initial < 0 && !GtMachineInspector.dedicatedItemStorage(
                    mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))) {
                    // 只有手边的箱子才允许原地补读。远处没有回报的箱子留到真正投料时再试。
                    inquiry.reset();
                    collecting = pos;
                    return Status.RUNNING;
                }
                run.outputBoxes.put(pos, new ActiveMachineRun.OutputBox(info.source(), info.partner(), initial));
                var extras = run.priorByproducts.computeIfAbsent(pos, ignored -> new LinkedHashMap<>());
                for (var key : run.expectedSolidByproducts().keySet()) extras.put(key, count.applyAsInt(key));
                com.gtnhrts.FailureLog.event("投料前遥测输出 @" + pos + " 原有=" + (initial < 0 ? "未知" : initial));
            }
        }
        inquiry.reset();
        queue.remove();
        return Status.RUNNING;
    }

    Status visit(Minecraft mc, ActiveMachineRun run, java.util.function.IntConsumer account) {
        if (account != null && storageFetch == null && !tanks.isEmpty())
            return nextTank(mc, run) ? Status.RUNNING : Status.DONE;
        if (storageFetch != null) {
            var status = storageFetch.tick(mc);
            if (status == Status.RUNNING) return status;
            var product = storageCell == null ? run.stage.recipe.primaryOutput : ItemKeyAdapter.fromStack(storageCell);
            int gained = (storageCell == null ? JobRecoveryManager.countTargetInInventory(mc, product)
                    : MachineTransfer.carried(mc.thePlayer.inventory, storageCell)) - bagBefore;
            int received = Math.min(gained, storageWanted - storageFetch.remainingUnits(product));
            if (received > 0) account.accept(storageCell == null ? received
                    : MachineProcessAction.receivedCellUnits(run, storageCell, received));
            if (status == Status.FAILED) {
                boolean alternative = run.stage.recipe.primaryFluidInTank() ? !tanks.isEmpty()
                        : queue.size() > 1 || run.outputBoxes.containsKey(queue.peek())
                        && !queue.peek().equals(run.outputBoxes.get(queue.peek()).source());
                if (!alternative || !storageFetch.canTryOtherStorage()) return fail(mc, storageFetch.getFailureReason());
                com.gtnhrts.FailureLog.event("换到其他已连接出口 " + storageFetch.getFailureReason());
                storageFetch.cancel(mc);
            }
            if (storageFetch.stoppedByInventorySpace()) run.outputBlockedByInventory = true;
            storageFetch = null;
            storageCell = null;
            if (run.stage.recipe.primaryFluidInTank()) {
                if (!tanks.isEmpty()) tanks.retainAll(tankOutlets(mc, run));
                if (nextTank(mc, run)) return Status.RUNNING;
            } else {
                queue.remove();
                if (!queue.isEmpty() && !run.isComplete() && !run.outputBlockedByInventory) return Status.RUNNING;
            }
            return Status.DONE;
        }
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
        var original = run.baselineOutputHosts.get(box);
        var live = original == null || !mc.theWorld.blockExists(box.x, box.y, box.z) ? null
                : mc.theWorld.getTileEntity(box.x, box.y, box.z);
        if (!bus) {
            if (!linked(mc.theWorld, info.source(), box)) {
                // 共用出料箱可能仍从另一条已登记总线接货，沿用同一个箱子的基线。
                var sources = run.parallel == null ? run.assignedStation.outputBuses : run.parallel.outputBuses;
                var other = sources.stream().filter(pos -> !run.otherRunPorts.contains(pos))
                        .filter(pos -> !pos.equals(info.source()) && linked(mc.theWorld, pos, box)).findFirst();
                if (other.isEmpty()) return unavailable(mc, run, "未找到原出料路径 " + info.source() + " → " + box);
                run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(other.get(), info.partner(), info.initialCount()));
            }
            if (live != null && !original.matches(live, mc.getNetHandler()))
                return unavailable(mc, run, "原出料箱已更换 @" + box);
            if (!Objects.equals(info.partner(), StationRegistry.findPairedDoubleChestPos(mc.theWorld, box)))
                return unavailable(mc, run, "出料双箱组合已变化 @" + box);
            if (!readable(mc, run, box, info.partner())) return unavailable(mc, run, denied(box));
        }
        if (window == null) {
            if (sampling && !box.equals(collecting)) return observeOutput(mc, run, box, owner, info, bus);
            if (!sampling && walk == null && !hasPendingTransfer()) {
                boolean skip;
                if (bus) {
                    var member = StationRegistry.get().getRecoveryStation(controller);
                    if (inquiry.port(mc, member, box)) return Status.RUNNING;
                    var stock = inquiry.stock();
                    skip = stock != null && stock.complete() && stock.entries().isEmpty();
                } else {
                    if (inquiry.storage(box, singleBlockCells(run) ? ItemKeyAdapter.primaryCell(run.stage.recipe) : null))
                        return Status.RUNNING;
                    var key = singleBlockCells(run) ? ItemKeyAdapter.fromStack(ItemKeyAdapter.primaryCell(run.stage.recipe))
                            : run.stage.recipe.primaryOutput;
                    int seen = singleBlockCells(run) ? cells(mc, box, run) : storageCount(mc, box, key, false);
                    if (GtMachineInspector.dedicatedItemStorage(mc.theWorld.getTileEntity(box.x, box.y, box.z))) {
                        // 抽屉、木桶和数字箱沿用各自的取货动作，不能把展示量当作普通槽堆。
                        inquiry.reset();
                        var sample = singleBlockCells(run) ? ItemKeyAdapter.primaryCell(run.stage.recipe) : null;
                        int units = sample == null ? 1 : MachineProcessAction.computeTargetUnitsContainedInInputStack(
                                sample, run.stage.recipe.primaryOutput, 1);
                        storageWanted = units <= 0 ? 0 : available(seen, info.initialCount(), remainingProduct(run) / units, 0);
                        if (storageWanted > 0) {
                            storageCell = sample;
                            bagBefore = sample == null ? JobRecoveryManager.countTargetInInventory(mc, key)
                                    : MachineTransfer.carried(mc.thePlayer.inventory, sample);
                            storageFetch = StorageFetchAction.direct(box, key, storageWanted).exactOutputCell(sample);
                            return Status.RUNNING;
                        }
                        skip = true;
                    } else skip = !moreByproducts(run) && (info.initialCount() < 0 || seen >= 0 && seen <= info.initialCount());
                }
                inquiry.reset();
                if (skip) {
                    queue.remove();
                    return Status.RUNNING;
                }
            }
            if (!bus && (lidBlocked(mc.theWorld, box) || lidBlocked(mc.theWorld, info.partner()))) {
                return unavailable(mc, run, "输出箱 @" + box + " 的箱盖被上方方块挡住，请把箱子移到机器侧面并调整输出方向，或换成能在下方打开的容器");
            }
            if (walk == null) {
                walk = bus ? new WalkAndOpenAction(box, "收取总线物品", controller)
                        : WalkAndOpenAction.storage(box, "收取自动输出", info.source());
                if (bus) walk.preferFurnaceStand(run);
                else if (sampling) walk.requireReachableStand();
            }
            Status status = walk.tick(mc);
            if (status == Status.FAILED) return unavailable(mc, run, walk.getFailureReason());
            if (status != Status.DONE) return Status.RUNNING;
            verifiedBox = null;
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
            if (!sampling && settleClosedPickup(mc, run, account)) return Status.RUNNING;
            if (hasPendingTransfer()) throw new ClickReceipts.Hold("收货回执未决时换窗，请核对 @" + box);
            // 连续开两个总线时上一个界面的关闭确认可能晚到。只读采样可以重开一次，取物中途不能重放点击。
            if (bus && sampling && !retriedSample && current == null && mc.thePlayer.inventory.getItemStack() == null) {
                retriedSample = true;
                emptyTicks = 0;
                window = null;
                return Status.RUNNING;
            }
            return unavailable(mc, run, (bus ? "并联机器输出总线已关闭 @" : "输出箱已关闭 @") + box);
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
            return unavailable(mc, run, "输出箱尚未同步 @" + box);
        }
        var slots = ContainerSlotAdapter.inspect(window, null, tile);
        List<Slot> outputs = bus ? slots.machineOutputSlots : slots.storageSlots;
        if (outputs.isEmpty() || slots.craftResultSlot != null
                || dropper && (!(window instanceof ContainerDispenser) || outputs.size() != 9)
                || !bus && tile instanceof net.minecraft.tileentity.TileEntityHopper && outputs.size() != 5
                || (!bus && tile instanceof TileEntityChest && outputs.size() != (info.partner() == null ? 27 : 54)))
            return unavailable(mc, run, "无法核对输出槽位 @" + box);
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
            collecting = null;
        }
        var cell = singleBlockCells(run) ? ItemKeyAdapter.primaryCell(run.stage.recipe) : null;
        int count = 0;
        Slot source = null;
        for (var slot : outputs) {
            if (slot.getHasStack() && (cell == null ? ItemKeyAdapter.stackMatches(slot.getStack(), run.stage.recipe.primaryOutput)
                    : MachineTransfer.count(slot.getStack(), cell) > 0)) {
                count += slot.getStack().stackSize;
                if (source == null) source = slot;
            }
        }
        if (pending != null) {
            int received = pending.received(window, box, outputs, mc.thePlayer.inventory);
            if (received == 0 && wait < 40) return Status.RUNNING;
            if (received <= 0 || sampling) throw new ClickReceipts.Hold("无法确认外接输出入包 @" + box);
            creditPrimary(run, received, account);
        }
        if (info != null && !run.expectedSolidByproducts().isEmpty()
                && (sampling || pendingExtra != null || source == null || count <= info.initialCount()
                    || remainingProduct(run) == 0)) {
            if (wait < 10) return Status.RUNNING;
            Status extra = handleByproducts(mc, run, box, window, slots, outputs, clicks, sampling, bus, false);
            if (extra != Status.DONE) return extra;
        }
        if (sampling) {
            if (count == 0 && wait < 10) return Status.RUNNING;
            if (info != null) run.outputBoxes.put(box, new ActiveMachineRun.OutputBox(info.source(), info.partner(), count));
            if (info != null) com.gtnhrts.FailureLog.event("投料前输出箱 " + info.source() + " → " + box
                    + " " + run.stage.recipe.primaryOutput.displayName + " ×" + count);
        } else if (cell != null || !run.stage.recipe.primaryOutput.isFluid()) {
            int remaining = remainingProduct(run);
            // 基线、增量与点击数都按同款实物计件，只有订单缺口和已收量使用升。
            int unit = cell == null ? 1 : MachineProcessAction.computeTargetUnitsContainedInInputStack(
                    cell, run.stage.recipe.primaryOutput, 1);
            int need = unit > 0 ? available(count, info.initialCount(), remaining / unit, 0) : 0;
            // 传送带与自动输出可能略晚于停机回包。在同一窗口只读等待，不重新点击或重开。
            if (need == 0 && !run.isComplete() && wait < (bus ? 10 : 30)) return Status.RUNNING;
            if (source != null && need > 0) {
                var stack = source.getStack();
                var dest = MachineProcessAction.findPlayerDestinationSlot(slots, stack);
                if (dest == null) {
                    run.outputBlockedByInventory = true;
                } else {
                    int take = OutputPickup.amount(source, dest, need);
                    if (take <= 0 || !source.canTakeStack(mc.thePlayer)) return unavailable(mc, run, "输出槽无法安全拆分 @" + box);
                    if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, stack))
                        return fail(mc, "取出外接成品需要防热或防寒装备 @" + box);
                    var item = cell == null ? run.stage.recipe.primaryOutput : ItemKeyAdapter.fromStack(stack);
                    if (!bus) StationRegistry.get().pendingStorageMove(box, stack);
                    pending = new Pickup(window, box, item, source, outputs, slots.playerSlots, take, mc.thePlayer.inventory);
                    if (!bus) pending.balance.trackSplit(source, dest);
                    OutputPickup.enqueue(clicks, window, source, dest, take, bus && !box.equals(plainPrimary));
                    plainPrimary = null;
                    advancePickup(mc, clicks);
                    wait = 0;
                    return Status.RUNNING;
                }
            }
        }
        if (!sampling && info != null && !bus)
            com.gtnhrts.FailureLog.event("核对输出箱 " + info.source() + " → " + box + " 原有=" + info.initialCount()
                    + " 现存=" + count + " 本单实收=" + run.collectedOutput + "/" + run.expectedHarvest());
        if (!bus) StationRegistry.get().recordOpenStorageContainer(box, window);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        window = null;
        queue.remove();
        collecting = null;
        retriedSample = false;
        if (!sampling && (run.isComplete() && !moreByproducts(run) || run.outputBlockedByInventory)) queue.clear();
        return Status.RUNNING;
    }

    private void creditPrimary(ActiveMachineRun run, int received, java.util.function.IntConsumer account) {
        var move = pending;
        pending = null;
        ItemMovements.machine(ItemMovements.Action.RECEIVE, move.key, received, false, move.box, -1, -1);
        account.accept(singleBlockCells(run) ? MachineProcessAction.receivedCellUnits(run, move.stack, received) : received);
    }

    private static int remainingProduct(ActiveMachineRun run) {
        int limit = run.expectedHarvest();
        if (run.hasSolidBatchLimit() && !run.isDirectSolidifier())
            limit = Math.min(limit, run.maximumOutput(run.primaryPerBatch()));
        return Math.max(0, limit - run.collectedOutput);
    }

    private static boolean moreByproducts(ActiveMachineRun run) {
        return run.expectedSolidByproducts().entrySet().stream().anyMatch(
                e -> run.receivedByproducts.getOrDefault(e.getKey(), 0) < e.getValue());
    }

    com.gtnhrts.interaction.click.CursorReturn recoverCursor(Minecraft mc, ActiveMachineRun run,
                                                            java.util.function.IntConsumer account) {
        var move = pending != null ? pending : pendingExtra;
        if (move == null || move.window != window || !move.box.equals(queue.peek())) return null;
        var box = move.box;
        var info = run.outputBoxes.get(box);
        var host = run.baselineOutputHosts.get(box);
        if (host == null || info == null || box.equals(info.source())) return null;
        boolean primary = move == pending;
        var extras = run.priorByproducts.get(box);
        int floor = primary ? info.initialCount() : extras == null ? -1 : extras.getOrDefault(move.key, -1);
        int quota = primary ? singleBlockCells(run) ? move.requested : remainingProduct(run)
                : run.expectedSolidByproducts().getOrDefault(move.key, 0) - run.receivedByproducts.getOrDefault(move.key, 0);
        int keep = move.balance.resyncedQuota(window, box, mc.getNetHandler(), move.bag.getItemStack(), floor, quota);
        if (keep < 0) return null;
        var rules = StorageAccessConfig.get();
        boolean returning = move.bag.getItemStack().stackSize > keep;
        return move.balance.recoverOutput(mc, window, box, clicks, keep, floor, returning, () -> {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            return window == HeadlessContainerHelper.getOpenServerContainer(mc) && move.bag == mc.thePlayer.inventory
                    && host.matches(mc.theWorld.getTileEntity(box.x, box.y, box.z), mc.getNetHandler())
                    && linked(mc.theWorld, info.source(), box) && readable(rules, feet, move.key, box, info.partner())
                    && Objects.equals(info.partner(), StationRegistry.findPairedDoubleChestPos(mc.theWorld, box))
                    && (!returning || rules.isStorageWritable(box, feet)
                        && (info.partner() == null || rules.isStorageWritable(info.partner(), feet)));
        }, moved -> {
            if (primary && moved > 0) creditPrimary(run, moved, account);
            else if (primary) pending = null;
            else {
                pendingExtra = null;
                if (moved > 0) {
                    run.recordSolidByproduct(move.key, moved);
                    ItemMovements.machine(ItemMovements.Action.RECEIVE, move.key, moved, false, box, -1, -1);
                }
            }
        });
    }

    boolean settleClosedPickup(Minecraft mc, ActiveMachineRun run, java.util.function.IntConsumer account) {
        var box = queue.peek();
        var move = pending != null ? pending : pendingExtra;
        if (move == null || move.window != window || move.id != windowId || !move.box.equals(box)
                || clicks.hasQueuedOps() || mc.thePlayer.inventory != move.bag || move.bag.getItemStack() != null) return false;
        int received = ClickReceipts.live().unsettled()
                ? move.balance.confirmedBeforeWindowLoss(mc.getNetHandler(), MachineTransfer.carried(move.bag, move.stack) - move.beforePlayer)
                : move.confirmed(move.bag);
        if (received <= 0) return false;
        if (move == pending) {
            creditPrimary(run, received, account);
        } else {
            pendingExtra = null;
            run.recordSolidByproduct(move.key, received);
            ItemMovements.machine(ItemMovements.Action.RECEIVE, move.key, received, false, box, -1, -1);
        }
        com.gtnhrts.FailureLog.event("输出箱换窗前已确认入包 @" + box + " " + move.key + " ×" + received);
        // 已结账的点击不能重放。尚有缺口时从同一箱重新读取可收数量。
        window = null;
        busWindow = null;
        clicks.clear();
        if (run.isComplete() && !moreByproducts(run)) queue.clear();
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
            ItemMovements.machine(ItemMovements.Action.RECEIVE, pendingExtra.key, delta, false, box, -1, -1);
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
            if (!bus) StationRegistry.get().pendingStorageMove(box, stack);
            pendingExtra = new Pickup(open, box, key, source, outputs, slots.playerSlots, requestedExtra, mc.thePlayer.inventory);
            extraWait = 0;
            if (!bus) pendingExtra.balance.trackSplit(source, dest);
            if (box.equals(plainExtra)) {
                plainExtra = null;
                OutputPickup.enqueue(driver, open, source, dest, requestedExtra, false);
            } else if (privateBus && requestedExtra == stack.stackSize) {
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
        if (storageFetch != null) return storageFetch.getStatusText();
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
        inquiry.reset();
        collecting = null;
        verifiedBox = null;
        if (outputSwitch != null) outputSwitch.cancel();
        if (storageFetch != null) storageFetch.cancel(mc);
        if (walk != null) walk.cancel(mc);
        clicks.clear();
        if (window != null && window == HeadlessContainerHelper.getOpenServerContainer(mc))
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        window = null;
        walk = null;
    }
}
