package com.rtsforeman.camera;

import com.rtsforeman.RtsForeman;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.World;

import org.lwjgl.input.Mouse;

/**
 * World-side cursor logic of the cursor view: what a right click on a block means, and which block
 * vanilla sees under the pointer.
 *
 * <p>Mouse entry points go through {@code com.rtsforeman.input.InputRouter} first (our HUD widgets
 * win over the world). Only when no widget consumed the event does the router fall through to this
 * class. Right click: a block under the cursor is either used immediately (interactive block
 * already in reach) or becomes a navigation goal. Right-clicking again while already
 * walking retargets the walk (new target overrides the old one; no queue). Left click / held-left stay with
 * vanilla once the HUD did not consume them, targeting the cursor-targeted {@code objectMouseOver}
 * installed below.</p>
 */
public final class CameraInputRouter {

    private CameraInputRouter() {}

    /**
     * Called from the cancellable {@code Minecraft.func_147121_67...} (right-click use) hook.
     * Returns true when the vanilla use action must not run.
     */
    public static boolean onWorldRightClick(Minecraft mc) {
        if (mc == null || !CameraMode.isActive()) return false;
        if (mc.currentScreen != null || mc.thePlayer == null || mc.theWorld == null) return false;
        if (AutoWalkController.get().isWaitingForGui()) {
            // 已发出右键、正在等容器 GUI 弹出（最多 50 tick）：再右键忽略，避免连点重复发包。
            // 走路途中（WALKING）不再忽略 —— 继续往下 pick，命中新目标就由 beginWalk 改道。
            RtsForeman.LOG.info("[camera] right-click ignored: waiting for GUI");
            return true;
        }

        MovingObjectPosition hit = CameraCursor.pickBlock(mc, 1.0F);
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            ScaledResolution sr = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
            CameraViewEntity view = CameraMode.get().viewEntityForCursor();
            RtsForeman.LOG.info("[camera] right-click: cursor pick null; mouse=" + Mouse.getX() + "," + Mouse.getY()
                    + " eventMouse=" + Mouse.getEventX() + "," + Mouse.getEventY()
                    + " display=" + mc.displayWidth + "x" + mc.displayHeight
                    + " scaled=" + sr.getScaledWidth() + "x" + sr.getScaledHeight()
                    + " viewYaw=" + (view == null ? "null" : view.rotationYaw + "/" + view.prevRotationYaw)
                    + " viewPitch=" + (view == null ? "null" : view.rotationPitch + "/" + view.prevRotationPitch)
                    + " boom=" + CameraMode.get().renderedDistanceForCursor()
                    + " viewPos=" + (view == null ? "null" : view.posX + "," + view.posY + "," + view.posZ));
            return false;
        }

        return commandBlock(mc, hit);
    }

    /** Common dispatch for a resolved world click, including the in-game navigation scenario. */
    public static boolean commandBlock(Minecraft mc, MovingObjectPosition hit) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || !CameraMode.isActive()
                || mc.currentScreen != null || hit == null || hit.hitVec == null
                || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return false;
        boolean interactive = isInteractive(mc.theWorld, hit.blockX, hit.blockY, hit.blockZ);
        RtsForeman.LOG.info("[camera] right-click pick=" + hit.blockX + "," + hit.blockY + "," + hit.blockZ
                + " side=" + hit.sideHit + " interactive=" + interactive
                + " reach=" + CameraCursor.withinReach(mc, hit));
        AutoWalkController.get().beginWalk(mc, hit, interactive);
        return true;
    }

    /**
     * Called at the TAIL of {@code EntityRenderer.getMouseOver}. Replaces vanilla's center-screen
     * ray (and its entity pick) with the block under the visible cursor. Only blocks within normal
     * player reach are exposed as {@code objectMouseOver}; farther targets are walk destinations.
     */
    public static void afterGetMouseOver(Minecraft mc, float partialTicks) {
        if (mc == null || mc.theWorld == null || !CameraMode.isActive()) return;
        if (mc.currentScreen != null) return;
        MovingObjectPosition hit = CameraCursor.pickBlock(mc, partialTicks);
        mc.pointedEntity = null;
        if (hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
                && CameraCursor.withinReach(mc, hit)) {
            mc.objectMouseOver = hit;
        } else {
            mc.objectMouseOver = null;
        }
    }

    /** Called from the wheel redirect in Minecraft.runTick (via {@code InputRouter.onWheel}). */
    public static void onWheel(InventoryPlayer inventory, int amount) {
        Minecraft mc = Minecraft.getMinecraft();
        if (CameraMode.shouldCaptureMouseWheel(mc)) {
            CameraMode.get().onMouseWheel(amount);
        } else {
            inventory.changeCurrentItem(amount);
        }
    }

    /** Client-side heuristic: a machine/container is something with a tile entity or a GUI block. */
    static boolean isInteractive(World world, int x, int y, int z) {
        if (world.getTileEntity(x, y, z) != null) return true;
        Block block = world.getBlock(x, y, z);
        return block == Blocks.crafting_table
                || block == Blocks.anvil
                || block == Blocks.enchanting_table
                || block == Blocks.beacon;
    }
}
