package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * 100% legit Survival right-click interaction using a specific item from the player's inventory
 * on a target world block face (e.g., filling a Tinkers' Seared Tank with Lava Cells,
 * lighting a Nether Portal with Flint and Steel, or applying Duct Tape to a Maintenance Hatch).
 */
public final class UseItemOnBlockAction implements IExecutionStep {
    private enum Phase {
        WALK,
        USE,
        SETTLE
    }

    private final BlockPos3 pos;
    private final ItemKey itemKey;
    private final int repeatCount;
    private final ForgeDirection preferredSide;

    private Phase phase = Phase.WALK;
    private boolean pathStarted;
    private int walkTicks;
    private int pathAttempts;
    private int swapWaitTicks;
    private int swapRetries;
    private int settleTicks;
    private int doneCount;
    private String failureReason = "";

    public UseItemOnBlockAction(BlockPos3 pos, ItemKey itemKey, int repeatCount, ForgeDirection preferredSide) {
        this.pos = pos;
        this.itemKey = itemKey;
        this.repeatCount = Math.max(1, repeatCount);
        this.preferredSide = preferredSide;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (pos == null || itemKey == null) {
            failureReason = "Invalid target or item";
            return Status.FAILED;
        }
        if (doneCount >= repeatCount) {
            GtnhRtsMod.LOG.info("[UseItem] Used {} x{} on @{}", itemKey.displayName, doneCount, pos);
            return Status.DONE;
        }

        switch (phase) {
            case WALK: {
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (InputOverrideHandler.findReachableBlockHit(mc, pos) != null) {
                    BaritoneEngine.get().cancel();
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.USE;
                    return Status.RUNNING;
                }
                walkTicks++;
                if (walkTicks > 600) {
                    BaritoneEngine.get().cancel();
                    failureReason = "Cannot reach block @" + pos + " (walk timeout)";
                    return Status.FAILED;
                }
                if (!pathStarted) {
                    if (pathAttempts >= 4) {
                        failureReason = "Cannot reach block @" + pos;
                        return Status.FAILED;
                    }
                    pathStarted = true;
                    boolean retry = pathAttempts > 0;
                    pathAttempts++;
                    BlockPos3 vantage = InputOverrideHandler.findBestLineOfSightStandPos(mc, pos, retry);
                    if (vantage != null) {
                        BaritoneEngine.get().setGoalAndPath(Goals.block(vantage));
                    } else {
                        BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 3));
                    }
                } else if (!BaritoneEngine.get().isBusy()) {
                    pathStarted = false;
                    if (InputOverrideHandler.findReachableBlockHit(mc, pos) != null
                            || mc.thePlayer.getDistanceSq(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) <= 20.25) {
                        walkTicks = 0;
                        pathAttempts = 0;
                        phase = Phase.USE;
                        return Status.RUNNING;
                    }
                    if (pathAttempts >= 4) {
                        failureReason = "Cannot reach block @" + pos;
                        return Status.FAILED;
                    }
                }
                return Status.RUNNING;
            }

            case USE: {
                com.gtnhrts.execution.HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                int slot = findMatchingSlot(mc);
                if (slot < 0) {
                    failureReason = "Missing item " + itemKey.displayName + " in inventory (" + doneCount + "/" + repeatCount + ")";
                    return Status.FAILED;
                }
                if (slot >= 9) {
                    if (++swapRetries > 6) {
                        failureReason = "Failed to swap " + itemKey.displayName + " (slot " + slot + ") into hotbar";
                        return Status.FAILED;
                    }
                    int targetHotbar = 8;
                    for (int i = 8; i >= 0; i--) {
                        if (mc.thePlayer.inventory.mainInventory[i] == null) {
                            targetHotbar = i;
                            break;
                        }
                    }
                    com.gtnhrts.execution.HeadlessContainerHelper.swapMainInventoryToHotbar(
                            mc, slot, targetHotbar, swapRetries >= 2);
                    swapWaitTicks = 3;
                    return Status.RUNNING;
                }
                swapRetries = 0;
                mc.thePlayer.inventory.currentItem = slot;
                mc.playerController.updateController();
                ItemStack held = mc.thePlayer.inventory.getCurrentItem();
                if (held == null || !ItemKeyAdapter.stackMatches(held, itemKey)) {
                    swapWaitTicks = 2;
                    return Status.RUNNING;
                }

                InputOverrideHandler.AimHit aim = InputOverrideHandler.findReachableBlockHit(mc, pos);
                if (aim == null && mc.thePlayer.getDistanceSq(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) > 20.25) {
                    pathStarted = false;
                    walkTicks = 0;
                    pathAttempts = 0;
                    phase = Phase.WALK;
                    return Status.RUNNING;
                }
                Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                int side;
                Vec3 hitVec;
                Rotation rot;
                boolean canUseDirectAim = aim != null && aim.hit != null && aim.hit.hitVec != null
                        && (preferredSide == null || preferredSide == ForgeDirection.UNKNOWN
                                || aim.hit.sideHit == preferredSide.ordinal());
                if (canUseDirectAim) {
                    side = aim.hit.sideHit;
                    hitVec = aim.hit.hitVec;
                    rot = aim.rotation;
                } else {
                    side = chooseSide(mc, eye);
                    double hx = pos.x + 0.5 + ForgeDirection.getOrientation(side).offsetX * 0.45;
                    double hy = pos.y + 0.5 + ForgeDirection.getOrientation(side).offsetY * 0.45;
                    double hz = pos.z + 0.5 + ForgeDirection.getOrientation(side).offsetZ * 0.45;
                    hitVec = Vec3.createVectorHelper(hx, hy, hz);
                    rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, hx, hy, hz);
                }
                mc.thePlayer.rotationYaw = rot.yaw;
                mc.thePlayer.rotationPitch = rot.pitch;
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, mc.thePlayer.onGround));
                }

                mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                        pos.x, pos.y, pos.z, side, hitVec);
                mc.thePlayer.swingItem();
                doneCount++;
                settleTicks = 6;
                phase = Phase.SETTLE;
                return Status.RUNNING;
            }

            case SETTLE: {
                if (--settleTicks <= 0) {
                    phase = Phase.USE;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private int findMatchingSlot(Minecraft mc) {
        ItemStack[] main = mc.thePlayer.inventory.mainInventory;
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(main.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = main[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, itemKey)) {
                return i;
            }
        }
        return -1;
    }

    private int chooseSide(Minecraft mc, Vec3 eye) {
        if (preferredSide != null && preferredSide != ForgeDirection.UNKNOWN) {
            return preferredSide.ordinal();
        }
        double dx = eye.xCoord - (pos.x + 0.5);
        double dy = eye.yCoord - (pos.y + 0.5);
        double dz = eye.zCoord - (pos.z + 0.5);
        if (Math.abs(dx) >= Math.abs(dz) && Math.abs(dx) >= Math.abs(dy)) {
            return dx >= 0 ? 5 : 4;
        }
        if (Math.abs(dz) >= Math.abs(dy)) {
            return dz >= 0 ? 3 : 2;
        }
        return dy >= 0 ? 1 : 0;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
    }

    @Override
    public String getStatusText() {
        String name = itemKey != null ? itemKey.displayName : RtsI18n.zhEn("物品", "Item");
        return RtsI18n.zhEn("使用 ", "Using ") + name + " @" + pos
                + " (" + doneCount + "/" + repeatCount + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }
}
