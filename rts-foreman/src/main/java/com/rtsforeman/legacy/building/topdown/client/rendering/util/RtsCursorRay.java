package com.rtsforeman.legacy.building.topdown.client.rendering.util;

import com.rtsforeman.legacy.building.topdown.platform.client.MinecraftCompat;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * RTS 世界交互与悬停高亮共享的鼠标射线。
 *
 * <p>优先基于每帧 {@code RenderWorldLastEvent}（{@code EventPriority.HIGHEST}）捕获的真实
 * OpenGL {@code GL_MODELVIEW_MATRIX} / {@code GL_PROJECTION_MATRIX} / {@code GL_VIEWPORT}
 * 做双精度精确反投影，确保与画面中渲染的每一个方块像素级完全对齐（自动涵盖 MC 1.7.10
 * {@code EntityRenderer.orientCamera} 的 {@code f1 = yOffset - 1.62F} 纵向相机高度、
 * 第一人称 {@code -0.1F} Z 平移、飞行/疾跑/水下/缩放动态 FOV 以及任意分辨率与 GUI 缩放）。</p>
 *
 * <p>若当前帧相机姿态较上次渲染帧已发生变化或尚未捕获 GL 矩阵，则退回到与 MC 1.7.10
 * {@code EntityRenderer.orientCamera} 完全等价的解析相机公式，同样保证 0 偏移。</p>
 */
public final class RtsCursorRay {
    private static final long MAX_SNAPSHOT_AGE_NANOS = 250_000_000L;
    private static final long MAX_FOV_CACHE_AGE_NANOS = 1_000_000_000L;
    private static final double MAX_ORIGIN_SANITY_DRIFT_SQ = 0.75D * 0.75D;
    private static final double MIN_CENTER_DIR_DOT = 0.90D;

    private static final FloatBuffer MODELVIEW_BUF = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION_BUF = GLAllocation.createDirectFloatBuffer(16);
    private static final IntBuffer VIEWPORT_BUF = GLAllocation.createDirectIntBuffer(16);

    private static volatile CapturedFrame capturedFrame;
    private static volatile boolean fovReflectionResolved;
    private static Field fovModifierHandField;
    private static Field fovModifierHandPrevField;

    private RtsCursorRay() {
    }

    /**
     * 在 {@code RenderWorldLastEvent} 开始时、任何叠加层修改 {@code GL_MODELVIEW_MATRIX} 之前，
     * 捕获当前活动的 3D 世界 OpenGL 矩阵。
     */
    public static void captureRenderMatrices(Minecraft minecraft, float partialTicks) {
        if (minecraft == null || minecraft.renderViewEntity == null
                || minecraft.displayWidth <= 0 || minecraft.displayHeight <= 0) {
            return;
        }
        try {
            MODELVIEW_BUF.clear();
            PROJECTION_BUF.clear();
            VIEWPORT_BUF.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MODELVIEW_BUF);
            GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, PROJECTION_BUF);
            GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT_BUF);

            double[] mv = new double[16];
            double[] proj = new double[16];
            for (int i = 0; i < 16; i++) {
                mv[i] = MODELVIEW_BUF.get(i);
                proj[i] = PROJECTION_BUF.get(i);
            }
            int vpW = VIEWPORT_BUF.get(2);
            int vpH = VIEWPORT_BUF.get(3);
            if (vpW <= 0 || vpH <= 0 || !RtsCursorRayMath.isValidPerspectiveProjection(proj)) {
                return;
            }

            Entity camera = minecraft.renderViewEntity;
            double viewerX;
            double viewerY;
            double viewerZ;
            RenderManager rm = RenderManager.instance;
            if (rm != null && Double.isFinite(rm.viewerPosX)
                    && Double.isFinite(rm.viewerPosY) && Double.isFinite(rm.viewerPosZ)) {
                viewerX = rm.viewerPosX;
                viewerY = rm.viewerPosY;
                viewerZ = rm.viewerPosZ;
            } else {
                viewerX = camera.lastTickPosX + (camera.posX - camera.lastTickPosX) * partialTicks;
                viewerY = camera.lastTickPosY + (camera.posY - camera.lastTickPosY) * partialTicks;
                viewerZ = camera.lastTickPosZ + (camera.posZ - camera.lastTickPosZ) * partialTicks;
            }

            RtsCursorRayMath.Ray centerCheck = RtsCursorRayMath.unprojectNdcRay(
                    0.0D, 0.0D, mv, proj, viewerX, viewerY, viewerZ);
            if (centerCheck == null) {
                return;
            }

            // 防御第一人称 RTS 视角下被污染或非世界空间的 modelview 矩阵栈：
            // 真实光学中心必须位于 (viewerX, viewerY + 1.62 - yOffset, viewerZ) 附近，
            // 且屏幕中心反投影射线必须与镜头实体的前向朝向对齐。
            if (minecraft.gameSettings != null && minecraft.gameSettings.thirdPersonView == 0) {
                double expectedY = viewerY + (RtsCursorRayMath.MC_1710_EYE_BASELINE - camera.yOffset);
                double ex = centerCheck.ox - viewerX;
                double ey = centerCheck.oy - expectedY;
                double ez = centerCheck.oz - viewerZ;
                if (ex * ex + ey * ey + ez * ez > MAX_ORIGIN_SANITY_DRIFT_SQ) {
                    return;
                }
                double yawRad = Math.toRadians(
                        camera.prevRotationYaw + (camera.rotationYaw - camera.prevRotationYaw) * partialTicks);
                double pitchRad = Math.toRadians(
                        camera.prevRotationPitch + (camera.rotationPitch - camera.prevRotationPitch) * partialTicks);
                double fwdX = -Math.sin(yawRad) * Math.cos(pitchRad);
                double fwdY = -Math.sin(pitchRad);
                double fwdZ = Math.cos(yawRad) * Math.cos(pitchRad);
                double dot = centerCheck.dx * fwdX + centerCheck.dy * fwdY + centerCheck.dz * fwdZ;
                if (dot < MIN_CENTER_DIR_DOT) {
                    return;
                }
            }

            double fallbackFov = minecraft.gameSettings != null ? minecraft.gameSettings.fovSetting : 70.0D;
            double effectiveFov = RtsCursorRayMath.extractVerticalFovDegrees(proj, fallbackFov);

            capturedFrame = new CapturedFrame(
                    mv, proj,
                    minecraft.displayWidth, minecraft.displayHeight,
                    viewerX, viewerY, viewerZ,
                    camera.getEntityId(),
                    camera.posX, camera.posY, camera.posZ,
                    camera.rotationYaw, camera.rotationPitch,
                    effectiveFov,
                    System.nanoTime());
        } catch (Throwable ignored) {
            // 保留上一帧矩阵快照，或干净地回退到精确解析的 MC 1.7.10 镜头射线。
        }
    }

    @FunctionalInterface
    public interface Projector {
        /** 返回标准化屏幕坐标，镜头后的点返回 null。 */
        double[] project(double x, double y, double z);
    }

    /** 让 HUD 手柄和世界拾取使用同一帧的镜头。每帧只需取一次，绘制时无需再读 GL。 */
    public static Projector worldProjector(Minecraft mc) {
        Entity camera = mc.renderViewEntity;
        if (camera == null || mc.displayHeight <= 0 || mc.displayWidth <= 0) return null;
        CapturedFrame frame = capturedFrame;
        long now = System.nanoTime();
        if (frame != null && frame.matches(camera, mc.displayWidth, mc.displayHeight, now)) {
            return (x, y, z) -> RtsCursorRayMath.projectWorldToNdc(x, y, z, frame.modelview,
                    frame.projection, frame.viewerX, frame.viewerY, frame.viewerZ);
        }

        float tick = MinecraftCompat.renderPartialTicks(mc);
        double vx = camera.lastTickPosX + (camera.posX - camera.lastTickPosX) * tick;
        double vy = camera.lastTickPosY + (camera.posY - camera.lastTickPosY) * tick;
        double vz = camera.lastTickPosZ + (camera.posZ - camera.lastTickPosZ) * tick;
        double[] view = RtsCursorRayMath.buildMc1710ModelView(camera.yOffset,
                camera.prevRotationYaw + (camera.rotationYaw - camera.prevRotationYaw) * tick,
                camera.prevRotationPitch + (camera.rotationPitch - camera.prevRotationPitch) * tick,
                mc.gameSettings != null && mc.gameSettings.thirdPersonView == 0
                        ? RtsCursorRayMath.MC_1710_FIRST_PERSON_Z_SHIFT : 0.0D);
        double[] projection = RtsCursorRayMath.buildPerspective(resolveEffectiveFovDegrees(mc, tick, frame, now),
                (double) mc.displayWidth / mc.displayHeight, 0.05D, 1024.0D);
        return (x, y, z) -> RtsCursorRayMath.projectWorldToNdc(x, y, z, view, projection, vx, vy, vz);
    }

    public static Snapshot capture(Minecraft minecraft) {
        Entity camera = minecraft == null ? null : minecraft.renderViewEntity;
        if (minecraft == null || camera == null) {
            return new Snapshot(Vec3d.ZERO, new Vec3d(0.0D, 0.0D, -1.0D));
        }

        double width = Math.max(1.0D, minecraft.displayWidth);
        double height = Math.max(1.0D, minecraft.displayHeight);
        double ndcX = Mouse.isCreated()
                ? RtsCursorRayMath.pixelCenterToNdc(Mouse.getX(), 0.0D, width)
                : 0.0D;
        double ndcY = Mouse.isCreated()
                ? RtsCursorRayMath.pixelCenterToNdc(Mouse.getY(), 0.0D, height)
                : 0.0D;

        long nowNanos = System.nanoTime();
        CapturedFrame frame = capturedFrame;
        if (frame != null && frame.matches(camera, minecraft.displayWidth, minecraft.displayHeight, nowNanos)) {
            RtsCursorRayMath.Ray unprojected = RtsCursorRayMath.unprojectNdcRay(
                    ndcX, ndcY,
                    frame.modelview, frame.projection,
                    frame.viewerX, frame.viewerY, frame.viewerZ);
            if (unprojected != null) {
                return new Snapshot(
                        new Vec3d(unprojected.ox, unprojected.oy, unprojected.oz),
                        new Vec3d(unprojected.dx, unprojected.dy, unprojected.dz));
            }
        }

        // 精确解析的 MC 1.7.10 EntityRenderer.orientCamera 回退方案（即便镜头在
        // RenderWorldLastEvent 与鼠标输入之间发生了移动，或在首帧捕获前调用，也能保持零偏差）。
        float partialTicks = MinecraftCompat.renderPartialTicks(minecraft);
        double viewerX = camera.lastTickPosX + (camera.posX - camera.lastTickPosX) * partialTicks;
        double viewerY = camera.lastTickPosY + (camera.posY - camera.lastTickPosY) * partialTicks;
        double viewerZ = camera.lastTickPosZ + (camera.posZ - camera.lastTickPosZ) * partialTicks;
        double yawDeg = camera.prevRotationYaw + (camera.rotationYaw - camera.prevRotationYaw) * partialTicks;
        double pitchDeg = camera.prevRotationPitch + (camera.rotationPitch - camera.prevRotationPitch) * partialTicks;
        double effectiveFov = resolveEffectiveFovDegrees(minecraft, partialTicks, frame, nowNanos);
        double zShift = (minecraft.gameSettings != null && minecraft.gameSettings.thirdPersonView == 0)
                ? RtsCursorRayMath.MC_1710_FIRST_PERSON_Z_SHIFT
                : 0.0D;

        RtsCursorRayMath.Ray analytical = RtsCursorRayMath.computeMc1710AnalyticalRay(
                viewerX, viewerY, viewerZ,
                camera.yOffset,
                yawDeg, pitchDeg,
                effectiveFov, width / height,
                ndcX, ndcY,
                zShift);
        return new Snapshot(
                new Vec3d(analytical.ox, analytical.oy, analytical.oz),
                new Vec3d(analytical.dx, analytical.dy, analytical.dz));
    }

    private static double resolveEffectiveFovDegrees(Minecraft minecraft, float partialTicks,
                                                     CapturedFrame frame, long nowNanos) {
        if (frame != null && (nowNanos - frame.capturedAtNanos) <= MAX_FOV_CACHE_AGE_NANOS
                && frame.effectiveFovDeg >= 5.0D && frame.effectiveFovDeg <= 175.0D) {
            return frame.effectiveFovDeg;
        }
        double baseFov = minecraft.gameSettings != null ? minecraft.gameSettings.fovSetting : 70.0D;
        if (minecraft.entityRenderer == null) {
            return baseFov;
        }
        ensureFovFields();
        if (fovModifierHandField != null && fovModifierHandPrevField != null) {
            try {
                float cur = fovModifierHandField.getFloat(minecraft.entityRenderer);
                float prev = fovModifierHandPrevField.getFloat(minecraft.entityRenderer);
                float mod = prev + (cur - prev) * partialTicks;
                if (Float.isFinite(mod) && mod > 0.05F && mod < 3.0F) {
                    return baseFov * mod;
                }
            } catch (IllegalAccessException | RuntimeException ignored) {
            }
        }
        return baseFov;
    }

    private static void ensureFovFields() {
        if (fovReflectionResolved) {
            return;
        }
        fovReflectionResolved = true;
        fovModifierHandField = findField(EntityRenderer.class, "fovModifierHand", "field_78507_R");
        fovModifierHandPrevField = findField(EntityRenderer.class, "fovModifierHandPrev", "field_78506_S");
    }

    private static Field findField(Class<?> owner, String... names) {
        for (String name : names) {
            try {
                Field f = owner.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException | SecurityException ignored) {
            }
        }
        return null;
    }

    private static final class CapturedFrame {
        final double[] modelview;
        final double[] projection;
        final int displayW;
        final int displayH;
        final double viewerX;
        final double viewerY;
        final double viewerZ;
        final int cameraEntityId;
        final double camPosX;
        final double camPosY;
        final double camPosZ;
        final float camYaw;
        final float camPitch;
        final double effectiveFovDeg;
        final long capturedAtNanos;

        CapturedFrame(double[] modelview, double[] projection,
                      int displayW, int displayH,
                      double viewerX, double viewerY, double viewerZ,
                      int cameraEntityId,
                      double camPosX, double camPosY, double camPosZ,
                      float camYaw, float camPitch,
                      double effectiveFovDeg, long capturedAtNanos) {
            this.modelview = modelview;
            this.projection = projection;
            this.displayW = displayW;
            this.displayH = displayH;
            this.viewerX = viewerX;
            this.viewerY = viewerY;
            this.viewerZ = viewerZ;
            this.cameraEntityId = cameraEntityId;
            this.camPosX = camPosX;
            this.camPosY = camPosY;
            this.camPosZ = camPosZ;
            this.camYaw = camYaw;
            this.camPitch = camPitch;
            this.effectiveFovDeg = effectiveFovDeg;
            this.capturedAtNanos = capturedAtNanos;
        }

        boolean matches(Entity camera, int curDisplayW, int curDisplayH, long nowNanos) {
            return (nowNanos - capturedAtNanos) <= MAX_SNAPSHOT_AGE_NANOS
                    && displayW == curDisplayW
                    && displayH == curDisplayH
                    && cameraEntityId == camera.getEntityId()
                    && Math.abs(camPosX - camera.posX) < 1.0E-3D
                    && Math.abs(camPosY - camera.posY) < 1.0E-3D
                    && Math.abs(camPosZ - camera.posZ) < 1.0E-3D
                    && Math.abs(camYaw - camera.rotationYaw) < 1.0E-2F
                    && Math.abs(camPitch - camera.rotationPitch) < 1.0E-2F;
        }
    }

    public static Snapshot of(Vec3d origin, Vec3d direction) {
        return new Snapshot(
                origin == null ? Vec3d.ZERO : origin,
                direction == null ? new Vec3d(0.0D, 0.0D, -1.0D) : direction);
    }

    public static final class Snapshot {
        private final Vec3d origin;
        private final Vec3d direction;

        private Snapshot(Vec3d origin, Vec3d direction) {
            this.origin = origin;
            this.direction = direction;
        }

        public Vec3d origin() {
            return origin;
        }

        public Vec3d direction() {
            return direction;
        }
    }
}
