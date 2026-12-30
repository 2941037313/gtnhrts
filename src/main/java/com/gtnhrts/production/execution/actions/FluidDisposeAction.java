package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.compat.GtStorageTank;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.world.StationType;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidStack;

/**
 * 走向流体垃圾桶（{@code ExtraUtilities:trashcan:1} / 流体销毁方块），手持装有无用副产物流体的单元
 * （如剩余规划需求为 0 的多余氢气单元）对其右键排空，干净地回收空通用流体单元（UFC），防止流体单元池被占满锁死。
 */
public final class FluidDisposeAction implements IExecutionStep {

    /**
     * 面向 {@link FluidDisposeAction} 的可无头测试纯 Java 点击校验与超时策略。
     * 最多轮询等待 {@value #MAX_VERIFY_TICKS} tick 以接收服务端 {@code S2FPacketSetSlot} 槽位同步包，
     * 确保排空回笼的空单元被精确计数，绝不误报 {@code ZERO-CELL DEADLOCK}。
     */
    public static final class VerifyPolicy {
        public static final int MAX_WALK_TICKS = 1200;
        public static final int MAX_DISPOSE_CLICK_TICKS = 240;
        public static final int MAX_VERIFY_TICKS = 5;
        public static final int MAX_NO_PROGRESS_CLICKS = 8;

        public enum Outcome {
            PROGRESS,
            WAIT_MORE,
            NO_PROGRESS
        }

        private VerifyPolicy() {}

        public static Outcome evaluatePoll(int pendingBefore, int currentCount, int verifyTicks, int maxVerifyTicks) {
            if (currentCount < pendingBefore) {
                return Outcome.PROGRESS;
            }
            if (verifyTicks < maxVerifyTicks) {
                return Outcome.WAIT_MORE;
            }
            return Outcome.NO_PROGRESS;
        }

        public static int computeEmptiedDelta(int pendingBefore, int currentCount) {
            return Math.max(0, pendingBefore - currentCount);
        }

        public static boolean hasTimedOut(int walkTicks, int disposeClickTicks, int noProgressClicks) {
            return walkTicks > MAX_WALK_TICKS
                    || disposeClickTicks > MAX_DISPOSE_CLICK_TICKS
                    || noProgressClicks >= MAX_NO_PROGRESS_CLICKS;
        }
    }

    private final WorldStation trashStation;
    private final String fluidName;
    private int walkTicks;
    private int disposeClickTicks;
    private int selectWaitTicks;
    private int noProgressClicks;
    private int emptiedCount;
    private WalkAndOpenAction tankWalk;
    private final GuiClickDriver tankClicks = new GuiClickDriver();
    private Container tankWindow;
    private GtTankClick tankClick;
    private ItemStack insertedCell;
    private int emptyBefore;
    private int tankWait;
    private boolean collectingEmpty;
    private boolean walking;
    private boolean verifyingClick;
    private int pendingBefore;
    private int verifyTicks;
    private String failureReason = "";

    private final boolean returnToStorage;
    private com.gtnhrts.production.lines.ProductionLine feedLine, wasteSource;
    public FluidDisposeAction forWasteSource(com.gtnhrts.production.lines.ProductionLine line) {
        this.wasteSource = line;
        return this;
    }
    private net.minecraft.tileentity.TileEntity feedHost;
    private ItemStack feedSample;
    private ItemStack fixedReturn;
    private int feedCount, feedLimit = Integer.MAX_VALUE;

    /** GT 容器槽可退还注册的另一种空物品。世界右键仍只使用通用单元，避免放桶或放置储罐。 */
    record TankFeed(ItemStack source, FluidStack fluid, ItemStack fixedReturn, int amount) {
        static TankFeed select(ItemStack stack, boolean gtTank, int remaining, int space, boolean surface) {
            var feed = select(stack, gtTank, Integer.MAX_VALUE);
            if (feed == null || space <= 0) return null;
            int amount = feed.fluid.amount;
            if (amount > space) {
                if (!gtTank || !surface || feed.fixedReturn != null) return null;
                amount = space;
            }
            return amount > remaining ? null : new TankFeed(stack, feed.fluid, feed.fixedReturn, amount);
        }

        static TankFeed select(ItemStack stack, boolean gtTank, int remaining) {
            return select(stack, gtTank, remaining, FluidContainerRegistry::drainFluidContainer);
        }

        static TankFeed select(ItemStack stack, boolean gtTank, int remaining,
                               java.util.function.Function<ItemStack, ItemStack> drainRegistered) {
            if (stack == null || stack.stackSize <= 0 || !ItemKeyAdapter.canSupplyMachineFluid(stack)) return null;
            FluidStack fluid = gtTank ? ItemKeyAdapter.getContainedFluid(stack) : filledUniversalCell(stack);
            if (fluid == null || fluid.getFluid() == null || fluid.amount <= 0 || fluid.amount > remaining) return null;
            if (ItemKeyAdapter.isPartialFluidContainer(stack)) return new TankFeed(stack, fluid, null, fluid.amount);
            ItemStack one = stack.copy();
            one.stackSize = 1;
            ItemStack empty = drainRegistered.apply(one);
            if (empty == null || empty.stackSize != 1 || !ItemKeyAdapter.isEmptyFluidContainer(empty)) return null;
            return new TankFeed(stack, fluid, empty, fluid.amount);
        }
    }

    /** 单次只送一只已确认容量的容器，按空容器回执结算。不能用销毁授权为产线放行。 */
    static FluidDisposeAction feed(com.gtnhrts.production.lines.ProductionLine line, BlockPos3 pos,
                                   net.minecraft.tileentity.TileEntity host, TankFeed selected, Minecraft mc) {
        var step = returnToTank(WorldStation.storage(pos, line.name), selected.fluid.getFluid().getName(), 1);
        step.feedLine = line;
        step.feedHost = host;
        step.feedSample = selected.source.copy();
        step.fixedReturn = selected.fixedReturn;
        step.feedLimit = selected.amount;
        if (step.fixedReturn != null && !UnifiedStorageBridge.isGtDigitalTank(host))
            throw new ClickReceipts.Hold("进料罐类型已改变 @" + pos);
        step.feedCount = step.countMatchingCells(mc);
        return step;
    }

    void useOpenTank(Container open, Minecraft mc) {
        tankWindow = open;
        tankLink = mc.getNetHandler();
    }

    private boolean startedTankTransfer;

    private boolean unusedFeed() {
        return feedLine != null && tankWindow != null && storedMb == 0 && !startedTankTransfer
                && (tankClick == null || !tankClick.hasSentFluidClick());
    }

    boolean lostUnusedWindow(Minecraft mc) {
        return unusedFeed() && (tankWindow != HeadlessContainerHelper.getOpenServerContainer(mc)
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc) || !GtStorageTank.matchesWindow(tankWindow, feedHost));
    }

    boolean pendingLineClick() { return tankClick != null || insertedCell != null || verifyingClick || tankClicks.hasQueuedOps(); }

    private boolean canFillTank(net.minecraft.tileentity.TileEntity tile, FluidStack contents) {
        return feedLine != null || wasteSource != null ? UnifiedStorageBridge.canReturnFluid(tile, contents, true)
                : UnifiedStorageBridge.canReturnFluid(tile, contents);
    }
    private FluidStack contentsOf(ItemStack stack) {
        return feedSample != null ? ItemKeyAdapter.getContainedFluid(stack) : filledUniversalCell(stack);
    }

    private final int expectedCells;

    private int remainingMb = -1;
    private int pendingCellMb;
    private int storedMb, tankReselections;
    private boolean partialReturn;
    private Object tankLink;

    public int storedMb() { return storedMb; }

    private void settleTankClick(int stored) {
        int changed = tankClick.cellCount();
        if (stored <= 0 || stored > (long) changed * pendingCellMb)
            throw new ClickReceipts.Hold("储罐回存量超过容器实量 @" + trashStation.pos);
        partialReturn = stored != (long) changed * pendingCellMb;
        if (!partialReturn) emptiedCount += changed;
        if (remainingMb >= 0) remainingMb = Math.max(0, remainingMb - stored);
        recordStored(stored);
        tankClick = null;
        tankReselections = tankWait = 0;
    }

    private void recordStored(int amount) {
        storedMb = (int) Math.min(Integer.MAX_VALUE, (long) storedMb + amount);
        var key = ItemKey.fluid(fluidName);
        if (feedLine != null) {
            ItemMovements.machine(ItemMovements.Action.LOAD, key, amount, true, trashStation.pos, -1, -1);
        } else {
            ItemMovements.move(ItemMovements.Action.STORE, key, amount,
                    ItemMovements.bag(-1), ItemMovements.at(trashStation.pos, -1));
            if (returnToStorage) com.gtnhrts.world.StationRegistry.get().rememberMove(trashStation.pos, key, amount, false);
        }
    }

    public boolean tryAcceptBeforeWindowLoss(Minecraft mc) {
        var receipts = ClickReceipts.live();
        if (tankClick == null || tankLink != mc.getNetHandler() || tankLink == null
                || HeadlessContainerHelper.getOpenServerContainer(mc) != null
                || mc.thePlayer.inventory.getItemStack() != null || receipts.unsettled()
                && (!receipts.owns(tankWindow) || !receipts.allAcceptedOnSameConnection(tankLink))) return false;
        int stored = tankClick.afterClose(mc);
        if (stored > 0) settleTankClick(stored);
        else if (tankClick.hasSentFluidClick()) return false;
        else {
            tankClick = null;
            tankReselections++;
        }
        tankClicks.clear();
        tankWindow = null;
        tankWalk = null;
        return true;
    }

    public FluidDisposeAction expectVolume(int amountMb) {
        remainingMb = amountMb;
        return this;
    }

    /** 尚未把容器交给储罐时，回存失败只需放弃本次整理。 */
    public boolean canSkipReturn() {
        return returnToStorage && insertedCell == null && !verifyingClick && tankClick == null;
    }

    public FluidDisposeAction(WorldStation trashStation, String fluidName, int expectedCells) {
        this(trashStation, fluidName, false, expectedCells);
    }

    private FluidDisposeAction(WorldStation station, String fluidName, boolean returnToStorage, int expectedCells) {
        this.expectedCells = expectedCells;
        this.trashStation = station;
        this.fluidName = fluidName;
        this.returnToStorage = returnToStorage;
    }

    public static FluidDisposeAction returnToTank(WorldStation tank, String fluidName, int expectedCells) {
        return new FluidDisposeAction(tank, fluidName, true, expectedCells);
    }

    /** 仅把刚从高炉抽回的一只原罐存入 GT 储罐，不走废液或手持右击路径。 */
    public static FluidDisposeAction returnOxygenTank(WorldStation tank, ItemStack carrier) {
        var action = returnToTank(tank, "oxygen", 1);
        action.feedSample = carrier.copy();
        return action;
    }

    public boolean isStorageReturn() { return returnToStorage; }

    public BlockPos3 getTargetPos() {
        return trashStation.pos;
    }

    public String getFluidName() {
        return fluidName;
    }

    public int getEmptiedCount() {
        return emptiedCount;
    }

    @Override
    public String getStatusText() {
        if (returnToStorage) return com.gtnhrts.client.RtsI18n.zhEn("回存余液 ", "Returning fluid ") + fluidName;
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.recycling_fluid",
                "Recycling %s cells at %s", fluidName, trashStation.displayName);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (tankWalk != null || tankWindow != null) {
            tankClicks.clear();
            if (tankWalk != null) tankWalk.cancel(mc);
            if (tankWindow != null && tankWindow == HeadlessContainerHelper.getOpenServerContainer(mc)
                    && !HeadlessContainerHelper.isPlayerOwnedWindow(mc))
                HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        NavigationEngine.get().cancel();
    }

    @Override
    public Status tick(Minecraft mc) {
        if (!returnToStorage && wasteSource == null) return tankFailed("没有对应机器的副产液授权");
        if (feedLine == null && wasteSource == null && trashStation != null && !StorageAccessConfig.get().isPublicStationPermitted(trashStation, null)) {
            failureReason = "工作站受保护，已停止交互 @" + trashStation.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Player not in world";
            return Status.FAILED;
        }
        if (wasteSource != null) {
            BlockPos3 pos = trashStation.pos;
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            var sink = wasteSource.setup.waste();
            if (tile == null || tile.isInvalid() || !StorageAccessConfig.get().permitsWaste(wasteSource, pos, fluidName)
                    || (sink.trash() ? !tile.getClass().getName().contains("TrashCanFluids")
                            : !UnifiedStorageBridge.isDisposalTank(mc.theWorld, pos))) return tankFailed("废液设施或授权已变化");
        } else if (feedLine != null) {
            var p = trashStation.pos;
            if (feedHost == null || feedHost.isInvalid() || mc.theWorld.getTileEntity(p.x,p.y,p.z) != feedHost
                    || !StorageAccessConfig.get().isLinePortPermitted(feedLine, p)
                    || !feedLine.isInputPort(p) || !UnifiedStorageBridge.isDisposalTank(mc.theWorld, p))
                return tankFailed("产线储罐或权限已变化");
        } else if (returnToStorage) {
            var access = StorageAccessConfig.get();
            BlockPos3 p = trashStation.pos;
            if (trashStation.type != StationType.STORAGE || !access.isStorageWritable(p, null)
                    || !access.isStorageReadable(p, null)
                    || com.gtnhrts.world.StationRegistry.get().isAutomationBufferStorage(mc.theWorld, p)
                    || !UnifiedStorageBridge.isDisposalTank(mc.theWorld, p)) {
                return tankFailed("储罐已更换或禁止回存");
            }
        }
        if (trashStation.type == StationType.STORAGE) {
            BlockPos3 p = trashStation.pos;
            var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
            if (tankWalk != null || UnifiedStorageBridge.isGtDigitalTank(tile)) return tickGtTank(mc, tile);
            if (feedSample != null && feedLine == null) return Status.DONE;
        }
        if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.RUNNING;
        }

        // 必须先轮询处理跨 tick 的 VERIFY_CLICK 状态，再去检查 findMatchingFluidCellSlot < 0，
        // 确保最后一个经由服务端 S2FPacketSetSlot 同步回来的空单元必定被计入 emptiedCount！
        if (verifyingClick) {
            disposeClickTicks++;
            verifyTicks++;
            int now = countMatchingCells(mc);
            if (trashStation.type == StationType.STORAGE) {
                int empty = 0;
                for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                    if (isReturnedCell(stack)) empty += stack.stackSize;
                }
                if (now == pendingBefore - 1 && empty == emptyBefore + 1) {
                    emptiedCount++;
                    debitReturned(1);
                    verifyingClick = false;
                    noProgressClicks = 0;
                    insertedCell = null;
                    com.gtnhrts.world.StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, trashStation.pos);
                } else if (verifyTicks >= 40) {
                    NavigationEngine.get().cancel();
                    return Status.DONE;
                }
                return Status.RUNNING;
            }
            VerifyPolicy.Outcome outcome = VerifyPolicy.evaluatePoll(
                    pendingBefore, now, verifyTicks, VerifyPolicy.MAX_VERIFY_TICKS);
            if (outcome == VerifyPolicy.Outcome.PROGRESS) {
                int delta = VerifyPolicy.computeEmptiedDelta(pendingBefore, now);
                emptiedCount += delta;
                debitReturned(delta);
                noProgressClicks = 0;
                verifyingClick = false;
            } else if (outcome == VerifyPolicy.Outcome.WAIT_MORE) {
                return Status.RUNNING;
            } else {
                verifyingClick = false;
                noProgressClicks++;
                selectWaitTicks = 1;
            }
        }

        int slotIdx = canEmptyNextCell(mc) ? findMatchingFluidCellSlot(mc) : -1;
        if (slotIdx < 0) {
            NavigationEngine.get().cancel();
            GtnhRtsMod.LOG.info("[FluidDispose] Recycled {} unneeded {} cell(s) at {}@{}",
                    emptiedCount, fluidName, trashStation.displayName, trashStation.pos);
            return Status.DONE;
        }

        if (VerifyPolicy.hasTimedOut(walkTicks, disposeClickTicks, noProgressClicks)) {
            NavigationEngine.get().cancel();
            GtnhRtsMod.LOG.info("[FluidDispose] Finished {} recycle attempt (emptied={}, walkTicks={}, clickTicks={}, noProg={})",
                    fluidName, emptiedCount, walkTicks, disposeClickTicks, noProgressClicks);
            return Status.DONE;
        }

        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, trashStation.pos);
        if (hit == null) {
            walkTicks++;
            if (!walking || !NavigationEngine.get().isBusy()) {
                NavigationEngine.get().setGoalAndPath(new Goals.GoalGetToBlock(trashStation.pos));
                walking = true;
            }
            return Status.RUNNING;
        }

        if (walking) {
            NavigationEngine.get().cancel();
            walking = false;
        }

        disposeClickTicks++;
        if (selectWaitTicks > 0) {
            selectWaitTicks--;
            return Status.RUNNING;
        }

        // 若匹配的流体单元位于主背包（槽位 9..35），先将其交换至快捷栏 0 号槽
        if (slotIdx >= 9) {
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slotIdx, 0);
            selectWaitTicks = 2;
            return Status.RUNNING;
        }

        // 右键交互前必须先向服务端发包同步当前选中的快捷栏槽位（C09PacketHeldItemChange）！
        if (mc.thePlayer.inventory.currentItem != slotIdx) {
            mc.thePlayer.inventory.currentItem = slotIdx;
            mc.playerController.updateController();
            selectWaitTicks = 2;
            return Status.RUNNING;
        }
        mc.playerController.updateController();

        pendingBefore = countMatchingCells(mc);
        pendingCellMb = contentsOf(mc.thePlayer.inventory.mainInventory[slotIdx]).amount;
        if (trashStation.type == StationType.STORAGE) {
            BlockPos3 pos = trashStation.pos;
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            ItemStack held = mc.thePlayer.inventory.mainInventory[slotIdx];
            FluidStack liquid = ItemKeyAdapter.getContainedFluid(held);
            if (liquid == null || mc.thePlayer.isSneaking() || mc.thePlayer.capabilities.isCreativeMode
                    || !UnifiedStorageBridge.isStandaloneFluidTank(tile)
                    || !canFillTank(tile, liquid)) return Status.DONE;
            insertedCell = held.copy();
            emptyBefore = 0;
            for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                if (isReturnedCell(stack)) emptyBefore += stack.stackSize;
            }
            if (held.stackSize > 1 && mc.thePlayer.inventory.getFirstEmptyStack() < 0
                    && emptyBefore == 0) return Status.DONE;
            // 半满 IC2 单元潜行右击会继续取液，回存必须普通右击。
            HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
            InputOverrideHandler.rightClickBlockWithSneak(mc, held, pos.x, pos.y, pos.z,
                    hit.hit.sideHit, hit.hit.hitVec, false);
            verifyingClick = true;
            verifyTicks = 0;
            return Status.RUNNING;
        }
        NavigationEngine.get().input().rightClickBlockNow(mc, hit);
        int immediateNow = countMatchingCells(mc);
        if (immediateNow < pendingBefore) {
            int delta = VerifyPolicy.computeEmptiedDelta(pendingBefore, immediateNow);
            emptiedCount += delta;
            debitReturned(delta);
            noProgressClicks = 0;
            verifyingClick = false;
        } else {
            verifyingClick = true;
            verifyTicks = 0;
        }
        return Status.RUNNING;
    }

    /** GT 独立罐使用容器槽。一次只投入一件，取回空单元并等库存同步后再计数。 */
    private Status tickGtTank(Minecraft mc, net.minecraft.tileentity.TileEntity tile) {
        if (!UnifiedStorageBridge.isGtDigitalTank(tile)) return tankFailed("废液罐已变更");
        if (tankWindow != null && HeadlessContainerHelper.getOpenServerContainer(mc) == null && tankClick != null
                && !tryAcceptBeforeWindowLoss(mc)) {
            if (++tankWait < 100) return Status.RUNNING;
            throw new ClickReceipts.Hold("回存关窗后未确认容器变化 @" + trashStation.pos);
        }
        if (tankWindow == null && (partialReturn || emptiedCount >= expectedCells || tankReselections > 3))
            return Status.DONE;
        if (tankWindow == null) {
            if (tankWalk == null) tankWalk = new WalkAndOpenAction(trashStation.pos, trashStation.displayName);
            Status status = tankWalk.tick(mc);
            if (status == Status.FAILED) return tankFailed(tankWalk.getFailureReason());
            if (status != Status.DONE) return Status.RUNNING;
            tankWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
            tankLink = mc.getNetHandler();
        }
        if (tankWindow == null || tankWindow != HeadlessContainerHelper.getOpenServerContainer(mc)
                || !GtStorageTank.matchesWindow(tankWindow, tile)) return tankFailed("废液罐窗口不匹配");
        if (tankClick != null) {
            startedTankTransfer |= tankClicks.hasQueuedOps();
            int stored = tankClick.advance(mc, tankWindow, tile, tankClicks);
            if (stored == 0) return Status.RUNNING;
            if (stored < 0) {
                tankClick = null;
                if (++tankReselections <= 3) return Status.RUNNING;
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                return Status.DONE;
            }
            settleTankClick(stored);
            com.gtnhrts.world.StationRegistry.get().recordOpenStorageContainer(trashStation.pos, tankWindow);
        }
        if (!tankClicks.isIdle() || !tankClicks.ensureCursorEmpty(mc, tankWindow)) {
            startedTankTransfer = true;
            tankClicks.tick(mc);
            return Status.RUNNING;
        }
        if (++tankWait > 100) return tankFailed("废液罐未返回空单元，请检查容量、槽位和背包空间");
        ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(tankWindow, trashStation, tile);
        if (insertedCell != null) {
            if (slots.storageSlots.size() != 2
                    || slots.storageSlots.get(0).getSlotIndex() != GtStorageTank.INPUT
                    || slots.storageSlots.get(1).getSlotIndex() != GtStorageTank.OUTPUT)
                return tankFailed("无法识别废液罐的容器槽");
            Slot out = slots.storageSlots.get(1);
            if (collectingEmpty) {
                if (out.getHasStack() || countReturnedCells(slots) <= emptyBefore) return Status.RUNNING;
                emptiedCount++;
                debitReturned(1);
                com.gtnhrts.world.StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, trashStation.pos);
                insertedCell = null;
                collectingEmpty = false;
                tankWait = 0;
            } else {
                if (!out.getHasStack()) return Status.RUNNING;
                if (!isReturnedCell(out.getStack()) || out.getStack().stackSize != 1)
                    return tankFailed("储罐未退回预期的单个空容器");
                tankClicks.enqueueShiftClick(tankWindow, out.slotNumber);
                collectingEmpty = true;
                return Status.RUNNING;
            }
        }
        if (tankWait < 5) return Status.RUNNING;
        if (!canEmptyNextCell(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.DONE;
        }
        var reading = UnifiedStorageBridge.readTank(tile);
        if (!reading.known()) return Status.RUNNING;
        boolean acceptEmpty = feedLine != null || wasteSource != null || com.gtnhrts.RtsConfig.useEmptyFluidTanks;
        FluidStack current = reading.contents();
        for (Slot src : slots.playerSlots) {
            if (!src.canTakeStack(mc.thePlayer) || !isMatchingPartialCell(src.getStack())) continue;
            var held = contentsOf(src.getStack());
            if (held == null || (current == null ? !acceptEmpty : !current.isFluidEqual(held))) continue;
            pendingCellMb = held.amount;
            tankClick = GtTankClick.put(mc, tankClicks, tankWindow, tile, slots, src,
                    feedLine != null ? 1 : expectedCells - emptiedCount, false, feedLimit);
            if (tankClick != null) return Status.RUNNING;
            var in = GtTankClick.legacyInput(tankWindow, tile, slots, src.getStack(), feedLimit, acceptEmpty);
            if (in == null || slots.storageSlots.size() != 2
                    || slots.storageSlots.get(1).getSlotIndex() != GtStorageTank.OUTPUT) continue;
            insertedCell = src.getStack().copy();
            emptyBefore = countReturnedCells(slots);
            tankClicks.enqueueMoveExact(tankWindow, src, in.slot(), 1);
            return Status.RUNNING;
        }
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        return Status.DONE;
    }

    private boolean isReturnedCell(ItemStack stack) {
        if (fixedReturn != null) return stack != null && fixedReturn.isItemEqual(stack)
                && ItemStack.areItemStackTagsEqual(fixedReturn, stack);
        return stack != null && stack.getItem() == insertedCell.getItem() && ItemKeyAdapter.isEmptyFluidContainer(stack);
    }

    private int countReturnedCells(ContainerSlotAdapter slots) {
        int count = 0;
        for (Slot slot : slots.playerSlots) if (isReturnedCell(slot.getStack())) count += slot.getStack().stackSize;
        return count;
    }

    private Status tankFailed(String reason) {
        failureReason = reason + " @" + trashStation.pos;
        return Status.FAILED;
    }

    private int findMatchingFluidCellSlot(Minecraft mc) {
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (isMatchingPartialCell(st)) return i;
        }
        return -1;
    }

    private int countMatchingCells(Minecraft mc) {
        int sum = 0;
        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                mc.thePlayer.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (isMatchingPartialCell(st)) sum += st.stackSize;
        }
        return sum;
    }

    private void debitReturned(int delta) {
        if (remainingMb >= 0) remainingMb = Math.max(0, remainingMb - pendingCellMb * delta);
        if (pendingCellMb > 0 && delta > 0 && (returnToStorage || feedLine != null))
            recordStored(Math.multiplyExact(pendingCellMb, delta));
    }

    // 导航和连续排液期间若同种单元数量发生意外变化，停止操作，避免动到后来放入的物品。
    private boolean canEmptyNextCell(Minecraft mc) {
        if (partialReturn) return false;
        if (feedLine != null) return emptiedCount == 0 && countMatchingCells(mc) == feedCount;
        if (!returnToStorage && !StorageAccessConfig.get().permitsWaste(wasteSource, trashStation.pos, fluidName)) return false;
        if (emptiedCount >= expectedCells || countMatchingCells(mc) != expectedCells - emptiedCount) return false;
        if (remainingMb < 0) return true;
        long actual = 0;
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (isMatchingPartialCell(stack)) actual += (long) filledUniversalCell(stack).amount * stack.stackSize;
        }
        return actual == remainingMb;
    }

    /** 回收空通用单元时，量子缸、专用罐等容器一律不参与。 */
    public static FluidStack filledUniversalCell(ItemStack st) {
        if (st == null || st.stackSize <= 0 || st.getItem() == null
                || !"IC2:itemFluidCell".equals(ItemKeyAdapter.getCachedRegistryId(st.getItem()))
                || !ItemKeyAdapter.isPartialFluidContainer(st)) return null;
        FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
        return fs != null && fs.getFluid() != null && fs.amount > 0 ? fs : null;
    }

    private boolean isMatchingPartialCell(ItemStack st) {
        if (feedSample != null) return st != null && st.isItemEqual(feedSample)
                && ItemStack.areItemStackTagsEqual(st, feedSample);
        FluidStack fs = filledUniversalCell(st);
        return fs != null && fluidName.equalsIgnoreCase(fs.getFluid().getName());
    }
}
