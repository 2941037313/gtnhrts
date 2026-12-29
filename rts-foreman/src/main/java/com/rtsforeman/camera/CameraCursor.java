package com.rtsforeman.camera;

import com.rtsforeman.mixin.CameraEntityRendererAccess;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;

import org.lwjgl.input.Mouse;

/**
 * Cursor-to-world ray for the cursor orbit view.
 *
 * <p>The pointer position is converted through the camera's FOV/aspect into a world-space ray.
 * The ray starts at the real (collision-shortened) third-person camera position, not at the
 * player's eye. Picking reaches far enough to select a block to walk to; vanilla interaction is
 * still limited to the player's normal reach by {@link CameraInputRouter}.</p>
 */
final class CameraCursor {

    static final double PICK_DISTANCE = 96.0D;
    private static int lastMouseX = Integer.MIN_VALUE;
    private static int lastMouseY = Integer.MIN_VALUE;
    private static final float RAD_TO_DEG = (float) (180.0D / Math.PI);
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0D);

    private CameraCursor() {}

    /**
     * lwjgl3ify's Mouse.getX()/getY() stay at 0 while the cursor is ungrabbed. The absolute
     * coordinates carried by each mouse event are valid, but only while Minecraft is inside its
     * Mouse.next() loop; FML fires InputEvent.MouseInputEvent there. CameraMouseEventCapture
     * stores those two values for use from the tick/render paths.
     */
    static void recordMouseEvent(int x, int y) {
        lastMouseX = x;
        lastMouseY = y;
    }

    /**
     * Block hit under the visible mouse cursor, or null for sky / no world.
     * Must be called on the client thread.
     */
    static MovingObjectPosition pickBlock(Minecraft mc, float partialTicks) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || !CameraMode.isActive()) return null;
        CameraMode cam = CameraMode.get();
        CameraViewEntity view = cam.viewEntityForCursor();
        if (view == null || !Mouse.isCreated()) return null;

        float yaw = view.prevRotationYaw + (view.rotationYaw - view.prevRotationYaw) * partialTicks;
        float pitch = view.prevRotationPitch + (view.rotationPitch - view.prevRotationPitch) * partialTicks;
        double yawRad = yaw * DEG_TO_RAD;
        double pitchRad = pitch * DEG_TO_RAD;
        double cosPitch = Math.cos(pitchRad);
        double lookX = -Math.sin(yawRad) * cosPitch;
        double lookY = -Math.sin(pitchRad);
        double lookZ = Math.cos(yawRad) * cosPitch;

        double eyeX = view.prevPosX + (view.posX - view.prevPosX) * partialTicks;
        double eyeY = view.prevPosY + (view.posY - view.prevPosY) * partialTicks + 1.62D;
        double eyeZ = view.prevPosZ + (view.posZ - view.prevPosZ) * partialTicks;

        // Match the vanilla third-person collision so the ray starts where the rendered camera is.
        double boom = cam.renderedDistanceForCursor();
        Vec3 eye = Vec3.createVectorHelper(eyeX, eyeY, eyeZ);
        for (int k = 0; k < 8; ++k) {
            float sx = (float) ((k & 1) * 2 - 1) * 0.1F;
            float sy = (float) ((k >> 1 & 1) * 2 - 1) * 0.1F;
            float sz = (float) ((k >> 2 & 1) * 2 - 1) * 0.1F;
            Vec3 from = Vec3.createVectorHelper(eyeX + sx, eyeY + sy, eyeZ + sz);
            Vec3 to = Vec3.createVectorHelper(
                    eyeX - lookX * boom + sx + sz,
                    eyeY - lookY * boom + sy,
                    eyeZ - lookZ * boom + sz);
            MovingObjectPosition hit = mc.theWorld.rayTraceBlocks(from, to);
            if (hit != null) {
                double hitDistance = hit.hitVec.distanceTo(eye);
                if (hitDistance < boom) boom = hitDistance;
            }
        }
        if (boom < 0.01D) boom = 0.01D;

        double cameraX = eyeX - lookX * boom;
        double cameraY = eyeY - lookY * boom;
        double cameraZ = eyeZ - lookZ * boom;

        float fov = 70.0F;
        try {
            fov = ((CameraEntityRendererAccess) (Object) mc.entityRenderer)
                    .rtsforeman$getFovModifier(partialTicks, true);
        } catch (Throwable ignored) {
            fov = mc.gameSettings.fovSetting;
        }
        if (fov < 1.0F) fov = 1.0F;

        ScaledResolution resolution = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight);
        int scaledWidth = resolution.getScaledWidth();
        int scaledHeight = resolution.getScaledHeight();
        int rawMouseX = lastMouseX == Integer.MIN_VALUE ? Mouse.getEventX() : lastMouseX;
        int rawMouseY = lastMouseY == Integer.MIN_VALUE ? Mouse.getEventY() : lastMouseY;
        double cursorGuiX = (double) rawMouseX * scaledWidth / mc.displayWidth;
        double cursorGuiY = scaledHeight - (double) rawMouseY * scaledHeight / mc.displayHeight - 1.0D;
        double ndcX = (cursorGuiX + 0.5D) * 2.0D / scaledWidth - 1.0D;
        // cursorGuiY starts at the top of the screen, but NDC +Y is up in OpenGL.
        double ndcY = 1.0D - (cursorGuiY + 0.5D) * 2.0D / scaledHeight;

        double aspect = (double) mc.displayWidth / Math.max(1, mc.displayHeight);
        double tanHalfFov = Math.tan(fov * 0.5D * (Math.PI / 180.0D));

        // right = normalize(look x worldUp); up = right x look. Works for any yaw (pitch is clamped).
        double rightX = -lookZ;
        double rightZ = lookX;
        double rightLen = Math.sqrt(rightX * rightX + rightZ * rightZ);
        if (rightLen < 1.0E-5D) {
            rightX = 1.0D;
            rightZ = 0.0D;
            rightLen = 1.0D;
        }
        rightX /= rightLen;
        rightZ /= rightLen;

        double upX = -rightZ * lookY;
        double upY = rightZ * lookX - rightX * lookZ;
        double upZ = rightX * lookY;

        double dirX = lookX + rightX * (ndcX * aspect * tanHalfFov) + upX * (ndcY * tanHalfFov);
        double dirY = lookY + upY * (ndcY * tanHalfFov);
        double dirZ = lookZ + rightZ * (ndcX * aspect * tanHalfFov) + upZ * (ndcY * tanHalfFov);
        double len = Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
        if (len < 1.0E-6D) return null;
        dirX /= len;
        dirY /= len;
        dirZ /= len;

        Vec3 start = Vec3.createVectorHelper(cameraX, cameraY, cameraZ);
        Vec3 end = Vec3.createVectorHelper(
                cameraX + dirX * PICK_DISTANCE,
                cameraY + dirY * PICK_DISTANCE,
                cameraZ + dirZ * PICK_DISTANCE);
        return mc.theWorld.rayTraceBlocks(start, end);
    }

    /** Vanilla survival/creative block reach measured from the player's eye to the hit point. */
    static boolean withinReach(Minecraft mc, MovingObjectPosition hit) {
        if (mc == null || mc.thePlayer == null || hit == null || hit.hitVec == null) return false;
        EntityPlayerSP player = mc.thePlayer;
        Vec3 eye = Vec3.createVectorHelper(player.posX, player.posY + (double) player.getEyeHeight(), player.posZ);
        double reach = mc.playerController.getBlockReachDistance();
        return eye.distanceTo(hit.hitVec) <= reach + 0.05D;
    }

    static Vec3 playerEye(Minecraft mc) {
        EntityPlayerSP player = mc.thePlayer;
        return Vec3.createVectorHelper(player.posX, player.posY + (double) player.getEyeHeight(), player.posZ);
    }
}
