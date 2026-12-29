package com.rtsforeman.camera;

import com.rtsforeman.RtsForeman;
import com.rtsforeman.legacy.client.AutoInputGuard;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goal;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.MovingObjectPosition;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.List;

/** Converts RTS cursor commands to shared navigation goals. Never writes movement keys or yaw. */
public final class AutoWalkController {
    private static final AutoWalkController INSTANCE = new AutoWalkController();
    private static final int WAIT_GUI_TICKS = 50;
    private static final int MAX_WALK_TICKS = 20 * 90;
    private BlockPos3 target;
    private Block block;
    private boolean interactive;
    private boolean waiting;
    private int side;
    private int ticks;

    private AutoWalkController() {}

    public static AutoWalkController get() { return INSTANCE; }
    public boolean isBusy() { return target != null; }
    public boolean isWaitingForGui() { return waiting; }
    public BlockPos3 target() { return target; }

    public void beginWalk(Minecraft mc, MovingObjectPosition hit, boolean use) {
        if (waiting || mc == null || mc.thePlayer == null || mc.theWorld == null || hit == null
                || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK || AutoInputGuard.watchLocked) return;
        BlockPos3 pos = new BlockPos3(hit.blockX, hit.blockY, hit.blockZ);
        boolean direct = use && CameraCursor.withinReach(mc, hit);
        Goal goal = null;
        if (!direct) {
            if (use) {
                List<Goal> stands = new ArrayList<>();
                for (BlockPos3 stand : InputOverrideHandler.computeLineOfSightVantagePlan(mc, pos, true, null)
                        .primaryCompositeVantages) stands.add(Goals.block(stand));
                goal = stands.isEmpty() ? Goals.getToBlock(pos) : Goals.composite(stands);
            } else {
                int y = InputOverrideHandler.isPassableStandSpace(mc.theWorld, pos.x, pos.y, pos.z)
                        ? pos.y : pos.y + 1;
                goal = Goals.block(new BlockPos3(pos.x, y, pos.z));
            }
        }
        RtsForeman.LOG.info("[ForemanNav] {} target={} interactive={} direct={}",
                target == null ? "command" : "retarget", pos, use, direct);
        target = pos;
        block = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        side = hit.sideHit;
        interactive = use;
        ticks = 0;
        try {
            NavigationEngine.get().command(mc, goal);
            if (direct) interact(mc, hit);
        } catch (RuntimeException e) {
            cancel();
            throw e;
        }
    }

    private void interact(Minecraft mc, MovingObjectPosition hit) {
        NavigationEngine.get().input().stopAll(mc);
        HeadlessContainerHelper.markManualContainerOpenRequested();
        waiting = true;
        ticks = 0;
        boolean sent = mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, mc.thePlayer.getHeldItem(),
                target.x, target.y, target.z, hit.sideHit, hit.hitVec);
        if (!sent) {
            fail(mc, "右键交互没有成功。");
            return;
        }
        TaskManager.get().notifyStorageRightClicked(target);
    }

    public void cancel() {
        if (target != null) NavigationEngine.get().finishCommand();
        target = null;
        block = null;
        waiting = false;
    }

    private void fail(Minecraft mc, String message) {
        RtsForeman.LOG.warn("[ForemanNav] {} {}", target, message);
        cancel();
        mc.thePlayer.addChatMessage(new ChatComponentText(EnumChatFormatting.YELLOW + "[RTS Foreman] " + message));
    }

    /** END tick observes the result of the single START tick executor. */
    public void onClientTick(Minecraft mc) {
        if (target == null) return;
        NavigationEngine nav = NavigationEngine.get();
        if (!nav.commanding() || !CameraMode.isActive() || mc.theWorld == null || mc.thePlayer == null
                || mc.currentScreen != null || !mc.inGameHasFocus || mc.thePlayer.isDead) {
            cancel();
            return;
        }
        if (waiting) {
            if (++ticks > WAIT_GUI_TICKS) fail(mc, "右键后没有打开界面。");
            return;
        }
        if (++ticks > MAX_WALK_TICKS) {
            fail(mc, "前往目标超时。");
            return;
        }
        if (nav.isBusy()) return;
        if (nav.getState() != NavigationEngine.State.ARRIVED) {
            fail(mc, "无法到达目标 " + target + " " + nav.getLastFailureReason());
            return;
        }
        RtsForeman.LOG.info("[ForemanNav] arrived {}", target);
        if (!interactive) {
            cancel();
            return;
        }
        if (mc.theWorld.getBlock(target.x, target.y, target.z) != block) {
            fail(mc, "目标方块已改变。");
            return;
        }
        var aim = InputOverrideHandler.findReachableBlockSideHit(mc, target, ForgeDirection.getOrientation(side), false);
        if (aim == null) aim = InputOverrideHandler.findReachableBlockHit(mc, target);
        if (aim == null) {
            fail(mc, "目标不可触及或被遮挡。");
            return;
        }
        interact(mc, aim.hit);
    }
}
