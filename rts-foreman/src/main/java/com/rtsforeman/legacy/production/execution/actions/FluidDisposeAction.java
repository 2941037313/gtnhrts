package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.production.execution.ProductionInventory;
import com.rtsforeman.legacy.world.StorageAccessConfig;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.GtnhToolMatchLogic;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.WorldStation;
import com.rtsforeman.legacy.compat.GtStorageTank;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.production.execution.gui.ContainerSlotAdapter;
import com.rtsforeman.legacy.production.execution.gui.GuiClickDriver;
import com.rtsforeman.legacy.world.StationType;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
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
    private final int expectedCells;

    private int remainingMb = -1;
    private int pendingCellMb;

    public FluidDisposeAction expectVolume(int amountMb) {
        remainingMb = amountMb;
        return this;
    }

    /** 尚未把容器交给储罐时，回存失败只需放弃本次整理。 */
    public boolean canSkipReturn() {
        return returnToStorage && insertedCell == null && !verifyingClick;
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
        if (returnToStorage) return com.rtsforeman.legacy.client.RtsI18n.zhEn("回存余液 ", "Returning fluid ") + fluidName;
        return com.rtsforeman.legacy.client.RtsI18n.trf("gtnhrts.action.recycling_fluid",
                "Recycling %s cells at %s", fluidName, trashStation.displayName);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (tankWalk != null) {
            tankClicks.clear();
            tankWalk.cancel(mc);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        NavigationEngine.get().cancel();
    }

    @Override
    public Status tick(Minecraft mc) {
        if (trashStation != null && !StorageAccessConfig.get().isPublicStationPermitted(trashStation, null)) {
            failureReason = "工作站受保护，已停止交互 @" + trashStation.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Player not in world";
            return Status.FAILED;
        }
        if (returnToStorage) {
            var access = StorageAccessConfig.get();
            BlockPos3 p = trashStation.pos;
            if (trashStation.type != StationType.STORAGE || !access.isStorageWritable(p, null)
                    || !access.isStorageReadable(p, null)
                    || com.rtsforeman.legacy.world.StationRegistry.get().isAutomationBufferStorage(mc.theWorld, p)
                    || !UnifiedStorageBridge.isDisposalTank(mc.theWorld, p)) {
                return tankFailed("储罐已更换或禁止回存");
            }
        } else if (trashStation.type == StationType.STORAGE
                && (!StorageAccessConfig.get().canDisposeInto(trashStation.pos, InputOverrideHandler.getPlayerFeet(mc.thePlayer))
                    || !UnifiedStorageBridge.isDisposalTank(mc.theWorld, trashStation.pos))) {
            failureReason = "专用废液罐已解绑、不可用或禁止存入 @" + trashStation.pos;
            return Status.FAILED;
        }
        if (trashStation.type == StationType.STORAGE) {
            BlockPos3 p = trashStation.pos;
            var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
            if (tankWalk != null || UnifiedStorageBridge.isGtDigitalTank(tile)) return tickGtTank(mc, tile);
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
                if (now < pendingBefore && empty > emptyBefore) {
                    emptiedCount++;
                    debitReturned(1);
                    verifyingClick = false;
                    noProgressClicks = 0;
                    insertedCell = null;
                    com.rtsforeman.legacy.world.StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, trashStation.pos);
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
        pendingCellMb = filledUniversalCell(mc.thePlayer.inventory.mainInventory[slotIdx]).amount;
        if (trashStation.type == StationType.STORAGE) {
            BlockPos3 pos = trashStation.pos;
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            ItemStack held = mc.thePlayer.inventory.mainInventory[slotIdx];
            FluidStack liquid = ItemKeyAdapter.getContainedFluid(held);
            if (liquid == null || mc.thePlayer.isSneaking() || mc.thePlayer.capabilities.isCreativeMode
                    || !UnifiedStorageBridge.isStandaloneFluidTank(tile)
                    || (returnToStorage && !UnifiedStorageBridge.canReturnFluid(tile, liquid))) return Status.DONE;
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
        if (tankWalk == null) tankWalk = new WalkAndOpenAction(trashStation.pos, trashStation.displayName);
        if (tankWindow == null) {
            Status status = tankWalk.tick(mc);
            if (status == Status.FAILED) return tankFailed(tankWalk.getFailureReason());
            if (status != Status.DONE) return Status.RUNNING;
            tankWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
        }
        if (tankWindow == null || tankWindow != HeadlessContainerHelper.getOpenServerContainer(mc)
                || !GtStorageTank.matchesWindow(tankWindow, tile)) return tankFailed("废液罐窗口不匹配");
        if (!tankClicks.isIdle() || !tankClicks.ensureCursorEmpty(mc, tankWindow)) {
            tankClicks.tick(mc);
            return Status.RUNNING;
        }
        if (++tankWait > 100) return tankFailed("废液罐未返回空单元，请检查容量、槽位和背包空间");
        ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(tankWindow, trashStation, tile);
        if (slots.storageSlots.size() != 2) return Status.RUNNING;
        Slot in = slots.storageSlots.get(0), out = slots.storageSlots.get(1);
        if (in.getSlotIndex() != GtStorageTank.INPUT || out.getSlotIndex() != GtStorageTank.OUTPUT) {
            return tankFailed("无法识别废液罐的容器槽");
        }
        if (insertedCell != null) {
            if (collectingEmpty) {
                if (out.getHasStack() || countReturnedCells(slots) <= emptyBefore) return Status.RUNNING;
                emptiedCount++;
                debitReturned(1);
                com.rtsforeman.legacy.world.StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, trashStation.pos);
                insertedCell = null;
                collectingEmpty = false;
                tankWait = 0;
            } else {
                if (!out.getHasStack()) return Status.RUNNING;
                if (!isReturnedCell(out.getStack())) return tankFailed("废液罐未能完整排液");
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
        if (in.getHasStack() || out.getHasStack()) return tankFailed("废液罐容器槽已被占用");
        FluidStack current = UnifiedStorageBridge.readGtDigitalTank(tile);
        if (current != null && current.amount > 0 && current.getFluid() != null
                && !fluidName.equalsIgnoreCase(current.getFluid().getName())) return Status.RUNNING;
        for (Slot src : slots.playerSlots) {
            if (!isMatchingPartialCell(src.getStack())) continue;
            if (returnToStorage && !UnifiedStorageBridge.canReturnFluid(tile, ItemKeyAdapter.getContainedFluid(src.getStack()))) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                return Status.DONE;
            }
            insertedCell = src.getStack().copy();
            pendingCellMb = filledUniversalCell(insertedCell).amount;
            emptyBefore = countReturnedCells(slots);
            tankClicks.enqueueMoveExact(tankWindow, src, in, 1);
            return Status.RUNNING;
        }
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        return Status.DONE;
    }

    private boolean isReturnedCell(ItemStack stack) {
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
    }

    // 导航和连续排液期间若同种单元数量发生意外变化，停止操作，避免动到后来放入的物品。
    private boolean canEmptyNextCell(Minecraft mc) {
        if (returnToStorage ? !com.rtsforeman.legacy.RtsConfig.recycleFluidCells || !com.rtsforeman.legacy.RtsConfig.returnFluidToTanks
                : !com.rtsforeman.legacy.RtsConfig.canVoidByproduct(fluidName)) return false;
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
        FluidStack fs = filledUniversalCell(st);
        return fs != null && fluidName.equalsIgnoreCase(fs.getFluid().getName());
    }
}
