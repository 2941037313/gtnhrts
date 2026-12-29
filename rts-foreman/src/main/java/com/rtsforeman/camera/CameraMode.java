package com.rtsforeman.camera;

import com.rtsforeman.mixin.CameraEntityRendererAccess;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;
import net.minecraft.util.MovementInput;

import org.lwjgl.input.Mouse;

/**
 * The client-side "cursor orbit" view. Enter with {@code /rtsforeman view} (or {@code view on}).
 *
 * <p>The player keeps moving normally. The mouse becomes a visible cursor and no longer turns the
 * camera. Holding the middle mouse button and dragging orbits a third-person camera around a
 * sticky follow point; the wheel zooms. The camera uses vanilla third-person placement through a
 * client-only view entity, so the player is rendered in front of it and vanilla collision shortens
 * the boom near blocks.</p>
 *
 * <p>The cursor drives world picking ({@code CameraCursor} / {@code CameraInputRouter}): left click
 * acts on the block under the pointer, right click routes the player to it
 * ({@code AutoWalkController}) or opens a reachable interactive block. The HUD lives in
 * {@code com.rtsforeman.ui.hud} and our own windows go through {@code com.rtsforeman.ui.host.UiHost};
 * mouse routing is centralised in {@code com.rtsforeman.input.InputRouter}.</p>
 */
public final class CameraMode {

    // Viewing direction convention is the vanilla player one: positive pitch looks down.
    public static final float MIN_PITCH = 5.0F;
    public static final float MAX_PITCH = 85.0F;
    public static final float MIN_DISTANCE = 4.0F;
    public static final float MAX_DISTANCE = 48.0F;
    public static final float DEFAULT_DISTANCE = 12.0F;
    public static final float DEFAULT_PITCH = 30.0F;

    /** Time constants of the sticky follow, in seconds. Smaller is tighter. */
    public static final float STICKY_HORIZONTAL_SECONDS = 0.30F;
    public static final float STICKY_VERTICAL_SECONDS = 0.40F;
    public static final float DISTANCE_SMOOTH_SECONDS = 0.10F;
    /** A jump longer than this is a teleport/respawn: snap instead of letting the camera fly. */
    private static final double SNAP_DISTANCE = 24.0D;
    private static final float ZOOM_STEP = 1.5F;
    private static final int MIDDLE_BUTTON = 2;

    private static final CameraMode INSTANCE = new CameraMode();

    private boolean active;
    private EntityPlayerSP boundPlayer;
    private EntityLivingBase previousViewEntity;
    private CameraViewEntity viewEntity;
    private int savedThirdPersonView;
    private float savedThirdPersonDistance = 4.0F;

    private float yaw;
    private float pitch;
    private float targetDistance = DEFAULT_DISTANCE;
    private float renderedDistance = DEFAULT_DISTANCE;
    private double anchorX;
    private double anchorY;
    private double anchorZ;
    private boolean anchorReady;
    private long lastTickNanos;

    private boolean dragging;
    private int savedCursorX;
    private int savedCursorY;
    /** Mouse motion accumulated per rendered frame while dragging, consumed at the next tick. */
    private int pendingDragX;
    private int pendingDragY;
    /** Discard the first frame of relative motion, which still belongs to the cursor before grab. */
    private boolean dropNextDragSample;

    private CameraMode() {}

    public static CameraMode get() {
        return INSTANCE;
    }

    public static boolean isActive() {
        return INSTANCE.active;
    }

    // Read-only accessors for the in-game self-test harness (no gameplay effect).
    public float getYaw() {
        return yaw;
    }

    public float getPitch() {
        return pitch;
    }

    public float getTargetDistance() {
        return targetDistance;
    }

    /** Whether the vanilla mouse-look writes to the local player must be ignored this frame. */
    public static boolean shouldSuppressMouseLook(Minecraft mc, Object entity) {
        return INSTANCE.active && mc != null
                && entity == mc.thePlayer
                && mc.currentScreen == null
                && mc.inGameHasFocus;
    }

    /** Whether the wheel belongs to the camera rather than the hotbar. */
    public static boolean shouldCaptureMouseWheel(Minecraft mc) {
        return INSTANCE.active && mc != null && mc.currentScreen == null;
    }

    /** Whether vanilla mouse clicks that are bound to the middle button should be swallowed. */
    public static boolean shouldSuppressPickBlock(Minecraft mc) {
        return INSTANCE.active && mc != null && mc.currentScreen == null;
    }

    public boolean toggle(Minecraft mc) {
        return setEnabled(mc, !active);
    }

    /** Enables or disables the view and restores every vanilla value it borrowed. */
    public boolean setEnabled(Minecraft mc, boolean enabled) {
        if (mc == null || mc.gameSettings == null) return false;
        if (enabled) {
            if (active) return true;
            if (mc.theWorld == null || mc.thePlayer == null) return false;

            EntityPlayerSP player = mc.thePlayer;
            active = true;
            boundPlayer = player;
            previousViewEntity = mc.renderViewEntity;
            savedThirdPersonView = mc.gameSettings.thirdPersonView;
            savedThirdPersonDistance = 4.0F;
            if ((Object) mc.entityRenderer instanceof CameraEntityRendererAccess) {
                savedThirdPersonDistance = ((CameraEntityRendererAccess) (Object) mc.entityRenderer)
                        .rtsforeman$getThirdPersonDistance();
            }

            yaw = player.rotationYaw;
            // 相机视角里人物朝向只跟移动（applyCameraRelativeMovement）；进入时把俯仰归零，
            // 不沿用进视角前的抬头/低头（中键俯仰只转镜头，不再写玩家 pitch）。
            player.rotationPitch = 0.0F;
            pitch = DEFAULT_PITCH;
            targetDistance = DEFAULT_DISTANCE;
            renderedDistance = DEFAULT_DISTANCE;
            anchorX = player.posX;
            anchorY = player.posY;
            anchorZ = player.posZ;
            anchorReady = true;
            lastTickNanos = 0L;
            dragging = false;
            pendingDragX = 0;
            pendingDragY = 0;
            dropNextDragSample = false;

            createViewEntity(mc);
            mc.gameSettings.thirdPersonView = 1;
            mc.renderViewEntity = viewEntity;
            if ((Object) mc.entityRenderer instanceof CameraEntityRendererAccess) {
                ((CameraEntityRendererAccess) (Object) mc.entityRenderer)
                        .rtsforeman$setThirdPersonDistance(renderedDistance);
            }
            return true;
        }
        if (!active) return false;
        deactivate(mc);
        return true;
    }

    /** Called once at the end of every client tick. All exceptions are handled by the caller. */
    public void onClientTick(Minecraft mc) {
        if (active) CameraMouseEventCapture.ensureRegistered();
        if (!active) return;
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            deactivate(mc);
            return;
        }

        EntityPlayerSP player = mc.thePlayer;
        if (player.isDead || player.getHealth() <= 0.0F) {
            deactivate(mc);
            return;
        }

        if (player != boundPlayer || viewEntity == null || viewEntity.worldObj != mc.theWorld) {
            boundPlayer = player;
            anchorX = player.posX;
            anchorY = player.posY;
            anchorZ = player.posZ;
            anchorReady = true;
            createViewEntity(mc);
        }

        long now = System.nanoTime();
        float dt = lastTickNanos == 0L ? 0.05F : (float) ((now - lastTickNanos) / 1_000_000_000.0D);
        lastTickNanos = now;
        if (dt < 0.001F) dt = 0.001F;
        if (dt > 0.25F) dt = 0.25F;

        boolean canControl = mc.currentScreen == null && mc.inGameHasFocus;
        if (dragging) {
            if (!canControl || !Mouse.isButtonDown(MIDDLE_BUTTON) || !Mouse.isCreated()) {
                endDrag(mc);
            }
        } else if (canControl && Mouse.isCreated() && Mouse.isButtonDown(MIDDLE_BUTTON)) {
            beginDrag();
        }

        if (dragging) {
            if (pendingDragX != 0 || pendingDragY != 0) {
                float degreesPerPixel = mouseDegreesPerPixel(mc.gameSettings);
                yaw += pendingDragX * degreesPerPixel;
                pitch = MathHelper.clamp_float(
                        pitch - pendingDragY * degreesPerPixel, MIN_PITCH, MAX_PITCH);
                pendingDragX = 0;
                pendingDragY = 0;
            }
        } else {
            pendingDragX = 0;
            pendingDragY = 0;
        }

        double targetX = player.posX;
        double targetY = player.posY;
        double targetZ = player.posZ;
        if (!anchorReady) {
            anchorX = targetX;
            anchorY = targetY;
            anchorZ = targetZ;
            anchorReady = true;
        } else {
            double snapDx = anchorX - targetX;
            double snapDy = anchorY - targetY;
            double snapDz = anchorZ - targetZ;
            if (snapDx * snapDx + snapDy * snapDy + snapDz * snapDz > SNAP_DISTANCE * SNAP_DISTANCE) {
                anchorX = targetX;
                anchorY = targetY;
                anchorZ = targetZ;
            } else {
                anchorX += (targetX - anchorX) * expAlpha(dt, STICKY_HORIZONTAL_SECONDS);
                anchorZ += (targetZ - anchorZ) * expAlpha(dt, STICKY_HORIZONTAL_SECONDS);
                anchorY += (targetY - anchorY) * expAlpha(dt, STICKY_VERTICAL_SECONDS);
            }
        }

        renderedDistance += (targetDistance - renderedDistance)
                * expAlpha(dt, DISTANCE_SMOOTH_SECONDS);
        if (Math.abs(targetDistance - renderedDistance) < 0.0005F) {
            renderedDistance = targetDistance;
        }

        if (canControl && !dragging) ensureCursorVisible(mc);

        applyPose(mc, player);
    }

    /**
     * Called at the start of every rendered frame, after LWJGL has polled mouse movement and
     * before vanilla renders. Accumulating here (instead of once per tick) keeps drag speed
     * independent of frame rate.
     */
    public void onRenderTick() {
        if (!active) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.gameSettings == null) return;

        // F5 must not leave our view while the mode is active. Reset before vanilla renders.
        if (mc.currentScreen == null) mc.gameSettings.thirdPersonView = 1;

        if (dragging) {
            if (dropNextDragSample) {
                pendingDragX = 0;
                pendingDragY = 0;
                dropNextDragSample = false;
            } else {
                pendingDragX += Mouse.getDX();
                pendingDragY += Mouse.getDY();
            }
        }
    }

    /** Called from the wheel redirect. Amount is vanilla's wheel delta (positive = zoom in). */
    public void onMouseWheel(int amount) {
        if (!active || amount == 0) return;
        targetDistance = MathHelper.clamp_float(
                targetDistance - (float) amount * ZOOM_STEP, MIN_DISTANCE, MAX_DISTANCE);
    }

    private void createViewEntity(Minecraft mc) {
        viewEntity = new CameraViewEntity(mc.theWorld);
        viewEntity.setPosition(anchorX, anchorY, anchorZ);
        viewEntity.prevPosX = anchorX;
        viewEntity.prevPosY = anchorY;
        viewEntity.prevPosZ = anchorZ;
        viewEntity.lastTickPosX = anchorX;
        viewEntity.lastTickPosY = anchorY;
        viewEntity.lastTickPosZ = anchorZ;
        viewEntity.prevRotationYaw = yaw;
        viewEntity.rotationYaw = yaw;
        viewEntity.prevRotationPitch = pitch;
        viewEntity.rotationPitch = pitch;
    }

    private void applyPose(Minecraft mc, EntityPlayerSP player) {
        CameraViewEntity view = viewEntity;
        if (view == null) return;

        double oldX = view.posX;
        double oldY = view.posY;
        double oldZ = view.posZ;

        view.setPosition(anchorX, anchorY, anchorZ);
        view.prevPosX = oldX;
        view.prevPosY = oldY;
        view.prevPosZ = oldZ;
        view.lastTickPosX = oldX;
        view.lastTickPosY = oldY;
        view.lastTickPosZ = oldZ;

        view.prevRotationYaw = view.rotationYaw;
        view.prevRotationPitch = view.rotationPitch;
        view.rotationYaw = yaw;
        view.rotationPitch = pitch;

        // 人物朝向只由移动决定（见 applyCameraRelativeMovement / AutoWalkController）：
        // 中键拖镜头只改上面 view 的 yaw/pitch，不再把镜头朝向复制给 player.rotationYaw/Pitch。

        if (mc.gameSettings.thirdPersonView != 1) mc.gameSettings.thirdPersonView = 1;
        if (mc.renderViewEntity != view) mc.renderViewEntity = view;
        if ((Object) mc.entityRenderer instanceof CameraEntityRendererAccess) {
            ((CameraEntityRendererAccess) (Object) mc.entityRenderer)
                    .rtsforeman$setThirdPersonDistance(renderedDistance);
        }
    }

    /**
     * 相机相对 WASD + 人物只跟移动方向（2026-12-24 用户口径：人物朝向只和移动有关，不再跟中键镜头转）。
     *
     * <p>把键盘 forward/strafe（vanilla 已按潜行 ×0.3 缩放）按相机 yaw 换成世界方向 → 玩家转向该移动方向，
     * 并改写成「沿 rotationYaw 前进」的单一 moveForward（长度保持 sqrt(f²+s²)），交给原版 moveFlying 走。
     * 原版公式：dx = strafe·cos − forward·sin，dz = forward·cos + strafe·sin（strafe +1 = 左）。</p>
     *
     * <p>无移动输入 → 不动朝向；未开相机 / 开界面 / 骑乘 → 不参与（骑乘仍按原版旧朝向，本轮不处理）。
     * 由 {@code MixinMovementInputFromOptionsAutoWalk} 在 {@code MovementInputFromOptions.updatePlayerMoveState}
     * RETURN 之后调用（每 tick，原版采样键盘之后、使用物品减速与疾跑判定之前）。</p>
     */
    public void applyCameraRelativeMovement(Minecraft mc, MovementInput input) {
        if (!active || input == null || mc == null || mc.thePlayer == null || mc.currentScreen != null) return;
        if (mc.thePlayer.isRiding()) return;
        float f = input.moveForward;
        float s = input.moveStrafe;
        if (Math.abs(f) < 1.0E-4F && Math.abs(s) < 1.0E-4F) return; // 没按移动键 → 朝向保持上次
        double rad = yaw * Math.PI / 180.0D;
        double sin = Math.sin(rad);
        double cos = Math.cos(rad);
        double dx = -f * sin + s * cos; // 前 = (-sin, cos)，左 = (cos, sin)（与 CameraCursor / AutoWalk 的 yaw 约定一致）
        double dz = f * cos + s * sin;
        if (dx * dx + dz * dz < 1.0E-8) return;
        mc.thePlayer.rotationYaw = (float) (Math.atan2(-dx, dz) * (180.0D / Math.PI));
        input.moveForward = (float) Math.sqrt((double) f * f + (double) s * s);
        input.moveStrafe = 0.0F;
    }

    /** Package-private hooks used by CameraCursor; the view entity is the source of the pose. */
    CameraViewEntity viewEntityForCursor() {
        return viewEntity;
    }

    float renderedDistanceForCursor() {
        return renderedDistance;
    }

    private void beginDrag() {
        dragging = true;
        pendingDragX = 0;
        pendingDragY = 0;
        dropNextDragSample = true;
        savedCursorX = Mouse.getX();
        savedCursorY = Mouse.getY();
        // Grab only while dragging, so the orbit can go past the window edge. The cursor is
        // restored to its pre-drag position on release.
        Mouse.setGrabbed(true);
    }

    private void endDrag(Minecraft mc) {
        if (!dragging) return;
        dragging = false;
        pendingDragX = 0;
        pendingDragY = 0;
        dropNextDragSample = false;
        if (Mouse.isCreated()) {
            Mouse.setGrabbed(false);
            Mouse.setCursorPosition(savedCursorX, savedCursorY);
        }
        if (mc != null && mc.currentScreen == null && active) {
            ensureCursorVisible(mc);
        }
    }

    private static void ensureCursorVisible(Minecraft mc) {
        if (mc == null || mc.currentScreen != null || !mc.inGameHasFocus) return;
        if (Mouse.isCreated() && Mouse.isGrabbed()) Mouse.setGrabbed(false);
    }

    private void deactivate(Minecraft mc) {
        active = false;
        if (dragging) endDrag(mc);

        if (mc != null) {
            try {
                if (viewEntity != null && mc.renderViewEntity == viewEntity) {
                    mc.renderViewEntity = previousViewEntity != null ? previousViewEntity : mc.thePlayer;
                }
                if (mc.gameSettings != null && viewEntity != null) {
                    mc.gameSettings.thirdPersonView = savedThirdPersonView;
                }
                if (viewEntity != null && mc.entityRenderer != null
                        && (Object) mc.entityRenderer instanceof CameraEntityRendererAccess) {
                    ((CameraEntityRendererAccess) (Object) mc.entityRenderer)
                            .rtsforeman$setThirdPersonDistance(savedThirdPersonDistance);
                }
                if (mc.currentScreen == null && mc.inGameHasFocus && mc.thePlayer != null
                        && mc.theWorld != null && Mouse.isCreated() && !Mouse.isGrabbed()) {
                    mc.mouseHelper.grabMouseCursor();
                }
            } catch (Throwable ignored) {
                // Restoring best-effort state must never throw out of a client tick.
            }
        }

        dragging = false;
        pendingDragX = 0;
        pendingDragY = 0;
        dropNextDragSample = false;
        viewEntity = null;
        boundPlayer = null;
        previousViewEntity = null;
        anchorReady = false;
        lastTickNanos = 0L;
    }

    private static float expAlpha(float dt, float timeConstantSeconds) {
        return 1.0F - (float) Math.exp(-dt / timeConstantSeconds);
    }

    private static float mouseDegreesPerPixel(GameSettings settings) {
        float f = settings.mouseSensitivity * 0.6F + 0.2F;
        float f2 = f * f * f * 8.0F;
        return f2 * 0.15F;
    }
}
