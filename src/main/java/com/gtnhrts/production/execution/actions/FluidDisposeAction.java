package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.GtnhToolMatchLogic;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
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
    private boolean walking;
    private boolean verifyingClick;
    private int pendingBefore;
    private int verifyTicks;
    private String failureReason = "";

    public FluidDisposeAction(WorldStation trashStation, String fluidName) {
        this.trashStation = trashStation;
        this.fluidName = fluidName;
    }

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
        return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.recycling_fluid",
                "Recycling %s cells at %s", fluidName, trashStation.displayName);
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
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
            VerifyPolicy.Outcome outcome = VerifyPolicy.evaluatePoll(
                    pendingBefore, now, verifyTicks, VerifyPolicy.MAX_VERIFY_TICKS);
            if (outcome == VerifyPolicy.Outcome.PROGRESS) {
                emptiedCount += VerifyPolicy.computeEmptiedDelta(pendingBefore, now);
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

        int slotIdx = findMatchingFluidCellSlot(mc);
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
        NavigationEngine.get().input().rightClickBlockNow(mc, hit);
        int immediateNow = countMatchingCells(mc);
        if (immediateNow < pendingBefore) {
            emptiedCount += VerifyPolicy.computeEmptiedDelta(pendingBefore, immediateNow);
            noProgressClicks = 0;
            verifyingClick = false;
        } else {
            verifyingClick = true;
            verifyTicks = 0;
        }
        return Status.RUNNING;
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

    private boolean isMatchingPartialCell(ItemStack st) {
        // FIX-052：GT 大型流体单元（32405..32420）与星系专用罐不支持对流体垃圾桶右键排液，严格排除以防 emptied=0 污染黑名单
        if (st == null || st.stackSize <= 0
                || ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                || !ItemKeyAdapter.isPartialFluidContainer(st)) {
            return false;
        }
        FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
        return fs != null && fs.getFluid() != null && fs.amount > 0
                && fluidName.equalsIgnoreCase(fs.getFluid().getName());
    }
}
