package com.gtnhrts.execution.actions;

import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;

/**
 * 通过 Baritone 合法引导玩家走到 {@code targetPos} 的原版触及距离内，
 * 瞄准方块的无遮挡可见表面发送右键点击，并等待其服务端 Container GUI 打开。
 */
public final class WalkAndOpenAction implements IExecutionStep {
    private enum Phase {
        INIT,
        WALKING,
        OPENING,
        WAITING_GUI
    }

    public static final int MAX_DRIFT_RETRIES = 4;

    private final BlockPos3 targetPos;
    private final String label;
    private final com.gtnhrts.execution.NativeGuiOpenAttempt<net.minecraft.inventory.Container> exactOpen;
    private BlockPos3 nextTargetHint;
    private Phase phase = Phase.INIT;
    private int waitTicks;
    private int openSettleTicks;
    private int openRetries;
    private int driftRetries;
    private boolean startedWithUnloadedTarget;
    private boolean triedSecondaryCompositeFallback;
    private boolean triedAdjacentFallback;
    private java.util.List<BlockPos3> vantageCandidates = null;
    private int vantageIndex = 0;
    private String failureReason = "";

    public WalkAndOpenAction(BlockPos3 targetPos, String label) {
        this(targetPos, label, null);
    }

    public WalkAndOpenAction(BlockPos3 targetPos, String label, BlockPos3 nextTargetHint) {
        this(targetPos, label, nextTargetHint, null);
    }

    WalkAndOpenAction(BlockPos3 targetPos, String label, BlockPos3 nextTargetHint,
                      com.gtnhrts.execution.NativeGuiOpenAttempt<net.minecraft.inventory.Container> exactOpen) {
        this.targetPos = targetPos;
        this.label = label;
        this.nextTargetHint = nextTargetHint;
        this.exactOpen = exactOpen;
    }

    public void setNextTargetHint(BlockPos3 nextTargetHint) {
        this.nextTargetHint = nextTargetHint;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    public BlockPos3 getTargetPos() {
        return targetPos;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Player not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                // 出发寻路前先关闭任何无关的服务端容器（绝不关闭 RTS 自身的 BuilderScreen！）
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                InputOverrideHandler.AimHit directHit = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
                double initHorizSpeed = Math.hypot(mc.thePlayer.motionX, mc.thePlayer.motionZ);
                if (directHit != null && (isWithinSafeEarlyCancelMargin(mc, directHit) || initHorizSpeed <= 0.03D)) {
                    BaritoneEngine.get().cancel();
                    phase = Phase.OPENING;
                    return Status.RUNNING;
                }
                BaritoneEngine.get().setGoalAndPath(buildPrimaryApproachGoal(mc, false));
                phase = Phase.WALKING;
                return Status.RUNNING;
            }

            case WALKING: {
                // 若初始时 targetPos 位于未加载区块，如今走近后区块已加载，则升级一次为带视线（LOS）的复合目标
                if (startedWithUnloadedTarget
                        && mc.theWorld.blockExists(targetPos.x, targetPos.y, targetPos.z)
                        && InputOverrideHandler.getPlayerFeet(mc.thePlayer).distSq(targetPos) <= 28.0D * 28.0D) {
                    startedWithUnloadedTarget = false;
                    vantageCandidates = null;
                    vantageIndex = 0;
                    BaritoneEngine.get().setGoalAndPath(buildPrimaryApproachGoal(mc, false));
                }

                InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
                if (hit != null && isWithinSafeEarlyCancelMargin(mc, hit)) {
                    BaritoneEngine.get().cancel();
                    phase = Phase.OPENING;
                    return Status.RUNNING;
                }
                BaritoneEngine.State st = BaritoneEngine.get().getState();
                if (st == BaritoneEngine.State.ARRIVED) {
                    // 到达目标点且移动速度归零站稳后，校验交互触及距离与视线
                    if (InputOverrideHandler.findReachableBlockHit(mc, targetPos) != null) {
                        phase = Phase.OPENING;
                        return Status.RUNNING;
                    }
                    // 宣告失败前，依次尝试其余按优劣排序的无遮挡视线（LOS）候选站位格
                    BlockPos3 nextVantage = popNextVantage(mc, true);
                    if (nextVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(nextVantage));
                        return Status.RUNNING;
                    }
                    if (!triedAdjacentFallback) {
                        triedAdjacentFallback = true;
                        BaritoneEngine.get().setGoalAndPath(new Goals.GoalAdjacentBlock(targetPos));
                        return Status.RUNNING;
                    }
                    failureReason = "Arrived near " + label + " @" + targetPos + " but block face is obstructed";
                    return Status.FAILED;
                }
                if (st == BaritoneEngine.State.FAILED) {
                    // 若首轮复合目标仅包含隔墙共享的视线盲区点，接下来尝试全部剩余的精确 LOS 站位格
                    if (!triedSecondaryCompositeFallback && vantageCandidates != null && vantageIndex < vantageCandidates.size()) {
                        triedSecondaryCompositeFallback = true;
                        java.util.List<com.gtnhrts.baritone.api.Goal> remGoals = new java.util.ArrayList<>();
                        while (vantageIndex < vantageCandidates.size() && remGoals.size() < 6) {
                            remGoals.add(Goals.block(vantageCandidates.get(vantageIndex++)));
                        }
                        if (!remGoals.isEmpty()) {
                            BaritoneEngine.get().setGoalAndPath(
                                    remGoals.size() == 1 ? remGoals.get(0) : Goals.composite(remGoals));
                            return Status.RUNNING;
                        }
                    }
                    BlockPos3 nextVantage = popNextVantage(mc, false);
                    if (nextVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(nextVantage));
                        return Status.RUNNING;
                    }
                    if (!triedAdjacentFallback) {
                        triedAdjacentFallback = true;
                        BaritoneEngine.get().setGoalAndPath(new Goals.GoalAdjacentBlock(targetPos));
                        return Status.RUNNING;
                    }
                    failureReason = "Cannot path to " + label + " @" + targetPos + ": "
                            + BaritoneEngine.get().getLastFailureReason();
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case OPENING: {
                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
                if (aim == null) {
                    // 因惯性滑出触及范围；限制最大重试次数，严防动量来回震荡导致死循环
                    driftRetries++;
                    if (driftRetries > MAX_DRIFT_RETRIES) {
                        failureReason = "Repeatedly drifted out of reach of " + label + " @" + targetPos;
                        return Status.FAILED;
                    }
                    BaritoneEngine.get().setGoalAndPath(buildPrimaryApproachGoal(mc, false));
                    phase = Phase.WALKING;
                    return Status.RUNNING;
                }
                int playerSelection = mc.thePlayer.inventory.currentItem;
                try {
                    if (!selectSafeInteractionHotbarSlot(mc)) {
                        failureReason = "No safe hand for opening " + label + " @" + targetPos;
                        return Status.FAILED;
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.runAutoContainerOpen(exactOpen,
                            () -> BaritoneEngine.get().input().rightClickBlockNow(mc, aim));
                } finally {
                    if (mc.thePlayer.inventory.currentItem != playerSelection) {
                        mc.thePlayer.inventory.currentItem = playerSelection;
                        mc.playerController.updateController();
                    }
                }
                waitTicks = 0;
                openSettleTicks = 0;
                phase = Phase.WAITING_GUI;
                return Status.RUNNING;
            }

            case WAITING_GUI: {
                if (com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    net.minecraft.inventory.Container open =
                            com.gtnhrts.execution.HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (com.gtnhrts.execution.HeadlessContainerHelper.isAsyncSlotSyncPending(open, waitTicks)) {
                        waitTicks++;
                        openSettleTicks = 0;
                        return Status.RUNNING;
                    }
                    // 在收到 S2DPacketOpenWindow / SLOT_REG 后短暂等待，让 S30PacketWindowItems / MUI 同步包填满容器槽位
                    openSettleTicks++;
                    if (openSettleTicks >= 3) {
                        return Status.DONE;
                    }
                    return Status.RUNNING;
                }
                openSettleTicks = 0;
                waitTicks++;
                if (waitTicks > 30) {
                    openRetries++;
                    if (openRetries >= 3) {
                        failureReason = "Timed out opening GUI of " + label + " @" + targetPos;
                        return Status.FAILED;
                    }
                    // 若在当前格子右键未能打开 GUI，进一步贴近到更近的无遮挡视线站位格重试
                    BlockPos3 nextVantage = popNextVantage(mc, true);
                    if (nextVantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(nextVantage));
                        phase = Phase.WALKING;
                        return Status.RUNNING;
                    }
                    phase = Phase.OPENING;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private boolean isWithinSafeEarlyCancelMargin(Minecraft mc, InputOverrideHandler.AimHit hit) {
        if (hit == null || hit.hit == null || hit.hit.hitVec == null) return false;
        double rawReach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        double dx = hit.hit.hitVec.xCoord - eye.xCoord;
        double dy = hit.hit.hitVec.yCoord - eye.yCoord;
        double dz = hit.hit.hitVec.zCoord - eye.zCoord;
        double hitDistSq = dx * dx + dy * dy + dz * dz;
        double horizSpeed = Math.hypot(mc.thePlayer.motionX, mc.thePlayer.motionZ);
        return com.gtnhrts.baritone.pathing.MobilityMath.canEarlyCancelWalkForOpen(hitDistSq, rawReach, horizSpeed);
    }

    private com.gtnhrts.baritone.api.Goal buildPrimaryApproachGoal(Minecraft mc, boolean excludeCurrentFeet) {
        if (!mc.theWorld.blockExists(targetPos.x, targetPos.y, targetPos.z)) {
            startedWithUnloadedTarget = true;
            return new Goals.GoalGetToBlock(targetPos);
        }
        startedWithUnloadedTarget = false;
        InputOverrideHandler.VantagePlan plan = InputOverrideHandler.computeLineOfSightVantagePlan(
                mc, targetPos, excludeCurrentFeet, nextTargetHint);
        this.vantageCandidates = plan.allRankedVantages;
        if (!plan.primaryCompositeVantages.isEmpty()) {
            java.util.Set<BlockPos3> primarySet = new java.util.HashSet<>(plan.primaryCompositeVantages);
            java.util.List<BlockPos3> fallbackRemaining = new java.util.ArrayList<>();
            for (BlockPos3 p : plan.allRankedVantages) {
                if (!primarySet.contains(p)) {
                    fallbackRemaining.add(p);
                }
            }
            this.vantageCandidates = fallbackRemaining;
            this.vantageIndex = 0;
            java.util.List<com.gtnhrts.baritone.api.Goal> losGoals = new java.util.ArrayList<>(plan.primaryCompositeVantages.size());
            for (BlockPos3 p : plan.primaryCompositeVantages) {
                losGoals.add(Goals.block(p));
            }
            return losGoals.size() == 1 ? losGoals.get(0) : Goals.composite(losGoals);
        }
        this.vantageIndex = 0;
        return new Goals.GoalGetToBlock(targetPos);
    }

    private BlockPos3 popNextVantage(Minecraft mc, boolean excludeCurrentFeet) {
        if (vantageCandidates == null) {
            vantageCandidates = InputOverrideHandler.findLineOfSightStandCandidates(
                    mc, targetPos, excludeCurrentFeet, nextTargetHint);
            vantageIndex = 0;
        }
        while (vantageIndex < vantageCandidates.size() && vantageIndex < 8) {
            BlockPos3 cand = vantageCandidates.get(vantageIndex++);
            if (excludeCurrentFeet && cand.equals(InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
                continue;
            }
            return cand;
        }
        return null;
    }

    @Override
    public String getStatusText() {
        switch (phase) {
            case WALKING: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.walking", "Walking to %s @%s", label, targetPos);
            case OPENING: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.opening", "Opening %s", label);
            case WAITING_GUI: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.waiting_gui", "Waiting for %s GUI", label);
            default: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.preparing", "Preparing to visit %s", label);
        }
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
        if (phase == Phase.WAITING_GUI || phase == Phase.OPENING) {
            com.gtnhrts.execution.HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        }
        com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    /**
     * 避免手持扳手、螺丝刀、软锤、流体容器或可放置方块去右键 GT 机器 / 多方块仓室
     * （否则可能误旋转机器朝向、切换设置、灌入流体或在机器表面放上方块，而不是打开 GUI）。
     * 点击前通过 {@code updateController()}（C09PacketHeldItemChange）同步快捷栏选中槽位。
     */
    private static boolean selectSafeInteractionHotbarSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        int cur = mc.thePlayer.inventory.currentItem;
        ItemStack held = (cur >= 0 && cur < 9) ? mc.thePlayer.inventory.mainInventory[cur] : null;
        if (!isRiskyRightClickItem(held)) {
            return true;
        }
        int bestSlot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null) {
                bestSlot = i;
                break;
            }
            if (bestSlot < 0 && !isRiskyRightClickItem(st)) {
                bestSlot = i;
            }
        }
        if (bestSlot >= 0 && bestSlot != cur) {
            mc.thePlayer.inventory.currentItem = bestSlot;
            if (mc.playerController != null) {
                mc.playerController.updateController();
            }
            return true;
        }
        // Bug #100：若快捷栏全部 9 个槽位都拿着高风险工具/方块，从主背包（9..35）把安全物品或空槽交换到 8 号槽！
        if (bestSlot < 0) {
            for (int i = 9; i < 36; i++) {
                ItemStack st = mc.thePlayer.inventory.mainInventory[i];
                if (st == null || !isRiskyRightClickItem(st)) {
                    return com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 8)
                            && !isRiskyRightClickItem(mc.thePlayer.inventory.getCurrentItem());
                }
            }
        }
        return false;
    }

    private static boolean isRiskyRightClickItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        if (stack.getItem() instanceof ItemBlock) return true;
        if (com.gtnhrts.compat.BackpackStorageBridge.isAnyBackpackItem(stack)) return true;
        // Bug #100：GT5u 的 MetaGeneratedItem（gt.metaitem.01/.02/.03）对矿粉/锭/矿石/模具也全局实现了 IFluidContainerItem！
        // 因此仅将真正装有流体或真正可装流体的空流体容器视为高风险右键物品！
        if (com.gtnhrts.recipe.ItemKeyAdapter.getContainedFluid(stack) != null
                || com.gtnhrts.recipe.ItemKeyAdapter.isEmptyFluidContainer(stack)) {
            return true;
        }
        if (stack.getItem() instanceof net.minecraft.item.ItemFlintAndSteel
                || stack.getItem() instanceof net.minecraft.item.ItemFireball
                || stack.getItem() instanceof net.minecraft.item.ItemBucket
                || stack.getItem() instanceof net.minecraft.item.ItemHoe
                || stack.getItem() instanceof net.minecraft.item.ItemShears
                || stack.getItem() instanceof net.minecraft.item.ItemFishingRod) {
            return true;
        }
        try {
            if (FluidContainerRegistry.isContainer(stack)) return true;
        } catch (Throwable ignored) {}
        String cls = stack.getItem().getClass().getName().toLowerCase();
        if (cls.contains("metageneratedtool") || cls.contains("gt_meta_tool")
                || cls.contains("itemgttoolbox") || cls.contains("itemtoolbox")
                || cls.contains("wrench") || cls.contains("screwdriver") || cls.contains("mallet")
                || cls.contains("crowbar") || cls.contains("soldering") || cls.contains("wirecutter")
                || cls.contains("chisel") || cls.contains("wirelessterminal") || cls.contains("wirelesscrafting")
                || cls.contains("flintandsteel") || cls.contains("lighter") || cls.contains("wand")
                || cls.contains("constructabletrigger") || cls.contains("projector") || cls.contains("spray")
                || cls.contains("defoliageaxe") || cls.contains("healingaxe")) {
            return true;
        }
        String unloc = stack.getItem().getUnlocalizedName(stack);
        if (unloc != null) {
            String l = unloc.toLowerCase();
            return l.contains("wrench") || l.contains("screwdriver") || l.contains("mallet")
                    || l.contains("crowbar") || l.contains("soldering") || l.contains("bucket")
                    || l.contains("cell") || l.contains("flintandsteel") || l.contains("chisel")
                    || l.contains("wireless") || l.contains("projector") || l.contains("wand")
                    || l.contains("ducttape") || l.contains("spray") || l.contains("toolbox");
        }
        return false;
    }
}
