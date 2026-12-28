package com.gtnhrts.building.topdown.client.service;

import com.gtnhrts.building.topdown.client.network.RtsClientPacketGateway;
import com.gtnhrts.building.topdown.common.RtsEntities;
import com.gtnhrts.building.topdown.common.entity.RtsCameraEntity;
import com.gtnhrts.client.UnattendedMouse;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import com.gtnhrts.building.topdown.platform.math.MathHelper;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;

/**
 * 在客户端管理镜头环绕、平移、推拉缩放、旋转灵敏度、平滑插值以及本地渲染镜像镜头实体。
 * <p>
 * 从 {@link com.gtnhrts.building.topdown.client.controller.ClientRtsController} 拆分而来，
 * 用于缩减控制器体积并隔离镜头专属职责。
 */
public final class CameraOrbitService {

    // =========================================================================
    //  常量
    // =========================================================================

    private static final float ROT_INPUT_CLAMP = 20.0F;
    private static final float MAX_SMOOTH_ROTATE_ACCUMULATION = 160.0F;
    private static final float SMOOTH_TICK_SECONDS = 0.05F;
    private static final float MOVE_ACCELERATION_SECONDS = 0.055F;
    private static final float MOVE_DECELERATION_SECONDS = 0.050F;
    private static final float MOVE_SMOOTH_EPSILON = 0.002F;
    private static final float SCROLL_RESPONSE_SECONDS = 0.032F;
    private static final float SCROLL_SMOOTH_EPSILON = 0.0005F;
    private static final float MAX_SMOOTH_SCROLL_REMAINING = 64.0F;
    private static final float CAMERA_INPUT_EPSILON = 1.0e-4F;
    private static final int CAMERA_IDLE_HEARTBEAT_TICKS = 20;
    private static final int CAMERA_RESTORE_COOLDOWN_TICKS = 10;
    private static final float MAX_SMOOTH_FRAME_TICKS = 2.00F;

    // =========================================================================
    //  字段 —— 旋转鼠标捕获
    // =========================================================================

    private boolean rotateCaptured;
    private double restoreCursorX;
    private double restoreCursorY;

    // =========================================================================
    //  字段 —— 待处理输入累积
    // =========================================================================

    private float pendingPanX;
    private float pendingPanY;
    private float pendingScroll;
    private float pendingNetworkScroll;
    private float smoothScrollRemaining;
    private int pendingRotateSteps;
    private float pendingSmoothRotateX;
    private float pendingSmoothRotateY;

    // =========================================================================
    //  字段 —— 移动平滑插值
    // =========================================================================

    private float smoothForward;
    private float smoothStrafe;
    private float smoothVertical;
    private int cameraMoveHeartbeatTicks;
    private int cameraRestoreCooldownTicks;
    private long lastSmoothCameraFrameNanos;

    // =========================================================================
    //  字段 —— 灵敏度与平滑偏好设置
    // =========================================================================

    private final CameraSensitivitySettings settings = new CameraSensitivitySettings();

    // =========================================================================
    //  字段 —— 本地镜头姿态
    // =========================================================================

    private boolean localStateReady;
    private double localX;
    private double localY;
    private double localZ;
    private double localHeightOffset;
    private float localYawDeg;
    private float localPitchDeg;

    // 渲染姿态与逻辑姿态分离：逻辑姿态和服务端保持同一份输入积分，
    // 镜像相机只用这组视觉姿态做很短的帧间追随，避免双重积分造成漂移。
    private final CameraVisualPoseState visualPose = new CameraVisualPoseState();

    // =========================================================================
    //  字段 —— 镜像镜头与原视角恢复
    // =========================================================================

    private RtsCameraEntity localMirrorCamera;
    private final CameraViewRestoration viewRestoration = new CameraViewRestoration();
    private int serverCameraEntityId = -1;

    // =========================================================================
    //  生命周期 —— 启用 / 停用
    // =========================================================================

    /** 由控制器在收到镜头启用状态时调用（保存进入前的原视角）。 */
    public void capturePreviousView(Minecraft minecraft) {
        this.viewRestoration.capture(minecraft);
    }

    /** 由控制器在收到镜头启用状态时调用（应用初始镜头姿态）。 */
    public void applyEnabledPose(double anchorX, double anchorY, double anchorZ,
                                  double heightOffset, float yawDeg, float pitchDeg) {
        this.localHeightOffset = heightOffset;
        this.localYawDeg = yawDeg;
        this.localPitchDeg = pitchDeg;
        this.localX = anchorX;
        this.localY = anchorY + heightOffset;
        this.localZ = anchorZ;
        this.localStateReady = true;

        this.pendingPanX = 0.0F;
        this.pendingPanY = 0.0F;
        this.pendingScroll = 0.0F;
        this.pendingNetworkScroll = 0.0F;
        this.smoothScrollRemaining = 0.0F;
        this.pendingRotateSteps = 0;
        this.pendingSmoothRotateX = 0.0F;
        this.pendingSmoothRotateY = 0.0F;
        this.smoothForward = 0.0F;
        this.smoothStrafe = 0.0F;
        this.smoothVertical = 0.0F;
        this.cameraMoveHeartbeatTicks = 0;
        this.cameraRestoreCooldownTicks = 0;
        this.lastSmoothCameraFrameNanos = 0L;
        snapVisualPoseToLocal();
    }

    /** 由控制器在正常关闭镜头时调用。 */
    public void clearState() {
        endRotateCapture(0.0D, 0.0D);
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && (mc.renderViewEntity == this.localMirrorCamera || mc.theWorld == null)) {
                mc.renderViewEntity = mc.thePlayer;
            }
        } catch (Throwable ignored) {
        }
        this.viewRestoration.clear();
        this.localMirrorCamera = null;
        this.localStateReady = false;
        this.lastSmoothCameraFrameNanos = 0L;
        this.cameraMoveHeartbeatTicks = 0;
        this.cameraRestoreCooldownTicks = 0;
        this.pendingPanX = 0.0F;
        this.pendingPanY = 0.0F;
        this.pendingScroll = 0.0F;
        this.pendingNetworkScroll = 0.0F;
        this.smoothScrollRemaining = 0.0F;
        this.pendingRotateSteps = 0;
        this.pendingSmoothRotateX = 0.0F;
        this.pendingSmoothRotateY = 0.0F;
        this.smoothForward = 0.0F;
        this.smoothStrafe = 0.0F;
        this.smoothVertical = 0.0F;
        this.visualPose.clear();
    }

    /** 由控制器在玩家死亡导致关闭镜头时调用。 */
    public void clearStateOnDeath() {
        this.localStateReady = false;
        this.cameraMoveHeartbeatTicks = 0;
        this.cameraRestoreCooldownTicks = 0;
        this.lastSmoothCameraFrameNanos = 0L;
        this.smoothForward = 0.0F;
        this.smoothStrafe = 0.0F;
        this.smoothVertical = 0.0F;
        this.smoothScrollRemaining = 0.0F;
        this.pendingNetworkScroll = 0.0F;
        this.pendingSmoothRotateX = 0.0F;
        this.pendingSmoothRotateY = 0.0F;
        this.visualPose.clear();
        this.viewRestoration.clear();
        this.localMirrorCamera = null;
    }

    /** 恢复玩家进入 RTS 前的镜头实体与视角设置。 */
    public void restorePreviousView(Minecraft minecraft, Entity fallbackEntity) {
        if (minecraft == null) {
            this.viewRestoration.clear();
            return;
        }
        if (minecraft.theWorld == null && fallbackEntity == null) {
            this.viewRestoration.clear();
            minecraft.renderViewEntity = null;
            return;
        }
        this.viewRestoration.restore(minecraft, fallbackEntity);
        this.viewRestoration.clear();
    }

    /** 设置 RTS 镜头视角（第一人称、关闭视角摇晃、关闭动态 FOV 效果）。 */
    public void applyRtsView(Minecraft minecraft) {
        this.viewRestoration.applyRts(minecraft);
    }

    /**
     * 清除待恢复的光标位置，确保下次启用镜头时历史捕获状态为空。
     */
    public void clearRestoreCursor() {
        this.restoreCursorX = 0.0D;
        this.restoreCursorY = 0.0D;
    }

    /**
     * 重置输入累积量（平移、滚轮、旋转）以及平滑镜头时间戳。
     */
    public void resetInputAccumulation() {
        this.pendingPanX = 0.0F;
        this.pendingPanY = 0.0F;
        this.pendingScroll = 0.0F;
        this.pendingNetworkScroll = 0.0F;
        this.smoothScrollRemaining = 0.0F;
        this.pendingRotateSteps = 0;
        this.pendingSmoothRotateX = 0.0F;
        this.pendingSmoothRotateY = 0.0F;
        this.smoothForward = 0.0F;
        this.smoothStrafe = 0.0F;
        this.smoothVertical = 0.0F;
        this.cameraMoveHeartbeatTicks = 0;
        this.cameraRestoreCooldownTicks = 0;
        this.lastSmoothCameraFrameNanos = 0L;
    }

    // =========================================================================
    //  服务端镜头实体 ID
    // =========================================================================

    public void setServerCameraEntityId(int id) {
        this.serverCameraEntityId = id;
    }

    public int getServerCameraEntityId() { return this.serverCameraEntityId; }

    public void resetServerCameraEntityId() {
        this.serverCameraEntityId = -1;
    }

    // =========================================================================
    //  本地状态就绪标记
    // =========================================================================

    public boolean isLocalStateReady() { return this.localStateReady; }

    public void setLocalStateReady(boolean ready) {
        this.localStateReady = ready;
    }

    // =========================================================================
    //  旋转捕获控制
    // =========================================================================

    public static float[] computeCtrlMouseRotationDelta(int rawDx, int rawDy, float sensitivityScale) {
        return com.gtnhrts.building.projection.ProjectionMath.computeCtrlMouseRotationDelta(rawDx, rawDy, sensitivityScale);
    }

    public void beginRotateCapture(double cursorX, double cursorY) {
        if (this.rotateCaptured || UnattendedMouse.active(Minecraft.getMinecraft())) {
            return;
        }
        this.rotateCaptured = true;
        this.restoreCursorX = cursorX;
        this.restoreCursorY = cursorY;
        if (Mouse.isCreated()) {
            Mouse.setGrabbed(true);
            // 清空首次抓取鼠标时的初始位移增量，避免按下 Ctrl 瞬间发生视角跳变
            Mouse.getDX();
            Mouse.getDY();
        }
    }

    public void endRotateCapture(double fallbackX, double fallbackY) {
        if (!this.rotateCaptured) {
            return;
        }
        this.rotateCaptured = false;
        if (!UnattendedMouse.active(Minecraft.getMinecraft()) && Mouse.isCreated()) {
            if (Mouse.isGrabbed()) {
                Mouse.setGrabbed(false);
            }
            double x = this.restoreCursorX == 0.0D ? fallbackX : this.restoreCursorX;
            double y = this.restoreCursorY == 0.0D ? fallbackY : this.restoreCursorY;
            if (x > 0.0D || y > 0.0D) {
                Mouse.setCursorPosition((int) Math.round(x), (int) Math.round(y));
            }
            Mouse.getDX();
            Mouse.getDY();
        }
    }

    public boolean isRotateCaptured() {
        return this.rotateCaptured;
    }

    /**
     * 当在 BuilderScreen 中按住 Ctrl 时，在每个渲染帧直接采样硬件原始鼠标移动。
     * 彻底消除 20Hz GuiScreen tick 卡顿以及整数 GUI 缩放带来的量化阶梯感。
     */
    private void pollCtrlMouseRotation(Minecraft minecraft, boolean rtsEnabled) {
        boolean canRotate = rtsEnabled
                && this.localStateReady
                && minecraft != null
                && minecraft.currentScreen instanceof com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen
                && ((com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen) minecraft.currentScreen).canCtrlRotateCamera()
                && Display.isCreated()
                && Display.isActive()
                && Keyboard.isCreated()
                && Mouse.isCreated();

        boolean ctrlHeld = canRotate
                && (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL));

        if (!ctrlHeld) {
            if (this.rotateCaptured) {
                endRotateCapture(0.0D, 0.0D);
            }
            return;
        }

        if (!this.rotateCaptured) {
            beginRotateCapture(Mouse.getX(), Mouse.getY());
            return;
        }

        int rawDx = Mouse.getDX();
        int rawDy = Mouse.getDY();
        if (rawDx == 0 && rawDy == 0) {
            return;
        }

        float sens = getRotateViewSensitivityScale() * this.settings.rotate();
        float[] delta = computeCtrlMouseRotationDelta(rawDx, rawDy, sens);
        float rotX = delta[0];
        float rotY = delta[1];

        // 直接以完整渲染帧率应用旋转（不受 20Hz ROT_INPUT_CLAMP 量化限制）
        applyLocalPrediction(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, rotX, rotY, 0.0F, 0, false);
        this.visualPose.snapRotation(this.localYawDeg, this.localPitchDeg, this.localStateReady);

        // 累积有界旋转增量，以便在下一 tick 保持服务端镜头偏航/俯仰角同步
        this.pendingSmoothRotateX = MathHelper.clamp(
                this.pendingSmoothRotateX + rotX,
                -MAX_SMOOTH_ROTATE_ACCUMULATION, MAX_SMOOTH_ROTATE_ACCUMULATION);
        this.pendingSmoothRotateY = MathHelper.clamp(
                this.pendingSmoothRotateY + rotY,
                -MAX_SMOOTH_ROTATE_ACCUMULATION, MAX_SMOOTH_ROTATE_ACCUMULATION);
    }

    // =========================================================================
    //  灵敏度设置
    // =========================================================================

    public float getRotateSensitivity() {
        return this.settings.rotate();
    }

    public void increaseRotateSensitivity() {
        this.settings.increaseRotate();
    }

    public void decreaseRotateSensitivity() {
        this.settings.decreaseRotate();
    }

    public String getInputSensitivityLabel() {
        return this.settings.inputLabel();
    }

    public int getInputSensitivityIndex() {
        return this.settings.inputIndex();
    }

    public int getInputSensitivityPresetCount() {
        return this.settings.presetCount();
    }

    public void setInputSensitivityByFraction(double fraction) {
        this.settings.setInputFraction(fraction);
    }

    public void cycleInputSensitivity() {
        this.settings.cycleInput();
    }

    private float getInputSensitivityScale() {
        return this.settings.inputScale();
    }

    public String getPanDragSensitivityLabel() {
        return this.settings.panLabel();
    }

    public int getPanDragSensitivityIndex() {
        return this.settings.panIndex();
    }

    public void setPanDragSensitivityByFraction(double fraction) {
        this.settings.setPanFraction(fraction);
    }

    public String getRotateViewSensitivityLabel() {
        return this.settings.viewLabel();
    }

    public int getRotateViewSensitivityIndex() {
        return this.settings.viewIndex();
    }

    public void setRotateViewSensitivityByFraction(double fraction) {
        this.settings.setViewFraction(fraction);
    }

    public String getKeyboardMoveSensitivityLabel() {
        return this.settings.keyboardLabel();
    }

    public int getKeyboardMoveSensitivityIndex() {
        return this.settings.keyboardIndex();
    }

    public void setKeyboardMoveSensitivityByFraction(double fraction) {
        this.settings.setKeyboardFraction(fraction);
    }

    public String getWheelZoomSensitivityLabel() {
        return this.settings.wheelLabel();
    }

    public int getWheelZoomSensitivityIndex() {
        return this.settings.wheelIndex();
    }

    public void setWheelZoomSensitivityByFraction(double fraction) {
        this.settings.setWheelFraction(fraction);
    }

    private float getPanDragSensitivityScale() {
        return this.settings.panScale();
    }

    private float getRotateViewSensitivityScale() {
        return this.settings.viewScale();
    }

    private float getKeyboardMoveSensitivityScale() {
        return this.settings.keyboardScale();
    }

    private float getWheelZoomSensitivityScale() {
        return this.settings.wheelScale();
    }

    // =========================================================================
    //  平滑镜头设置
    // =========================================================================

    public boolean isSmoothCamera() {
        return this.settings.smooth();
    }

    public void setSmoothCamera(boolean smoothCamera) {
        if (this.settings.smooth() != smoothCamera) {
            this.lastSmoothCameraFrameNanos = 0L;
            this.smoothForward = 0.0F;
            this.smoothStrafe = 0.0F;
            this.smoothVertical = 0.0F;
            if (smoothCamera) {
                this.smoothScrollRemaining = MathHelper.clamp(
                        this.smoothScrollRemaining + this.pendingScroll,
                        -MAX_SMOOTH_SCROLL_REMAINING,
                        MAX_SMOOTH_SCROLL_REMAINING);
                this.pendingScroll = 0.0F;
            } else {
                this.pendingScroll += this.smoothScrollRemaining;
                this.smoothScrollRemaining = 0.0F;
            }
            snapVisualPoseToLocal();
        }
        this.settings.setSmooth(smoothCamera);
    }

    public void toggleSmoothCamera() {
        setSmoothCamera(!this.settings.smooth());
    }

    // =========================================================================
    //  反转平移拖拽
    // =========================================================================

    public boolean isInvertPanDragX() {
        return this.settings.invertPanX();
    }

    public void setInvertPanDragX(boolean invert) {
        this.settings.setInvertPanX(invert);
    }

    public void toggleInvertPanDragX() {
        this.settings.setInvertPanX(!this.settings.invertPanX());
    }

    public boolean isInvertPanDragY() {
        return this.settings.invertPanY();
    }

    public void setInvertPanDragY(boolean invert) {
        this.settings.setInvertPanY(invert);
    }

    public void toggleInvertPanDragY() {
        this.settings.setInvertPanY(!this.settings.invertPanY());
    }

    // =========================================================================
    //  本地镜头姿态读取方法
    // =========================================================================

    public double getLocalX() { return this.localX; }

    public double getLocalY() { return this.localY; }

    public double getLocalZ() { return this.localZ; }

    public double getLocalHeightOffset() { return this.localHeightOffset; }

    public float getLocalYawDeg() { return this.localYawDeg; }

    public float getLocalPitchDeg() { return this.localPitchDeg; }

    public RtsCameraEntity getLocalMirrorCamera() { return this.localMirrorCamera; }

    // =========================================================================
    //  输入入队方法
    // =========================================================================

    public void queuePanDrag(double dragX, double dragY) {
        float signedDragX = (float) dragX;
        float signedDragY = (float) dragY;
        float scale = getPanDragSensitivityScale();
        float panX = (this.settings.invertPanX() ? signedDragX : -signedDragX) * scale;
        float panY = (this.settings.invertPanY() ? signedDragY : -signedDragY) * scale;
        this.pendingPanX += panX;
        this.pendingPanY += panY;
        if (this.settings.smooth()) {
            applyImmediateCameraInput(0.0F, 0.0F, 0.0F, panX, panY, 0.0F, 0.0F, 0.0F, 0, false);
        }
    }

    public void queueRotateDrag(double dragX, double dragY) {
        // 鼠标旋转不再经过速度 EMA：每个输入事件立刻更新目标朝向，松手即停。
        applyImmediateRotation((float) dragX, (float) dragY);
    }

    public void queueScroll(double scrollY) {
        float scroll = (float) scrollY * getWheelZoomSensitivityScale();
        if (this.settings.smooth()) {
            this.smoothScrollRemaining = MathHelper.clamp(
                    this.smoothScrollRemaining + scroll,
                    -MAX_SMOOTH_SCROLL_REMAINING,
                    MAX_SMOOTH_SCROLL_REMAINING);
        } else {
            this.pendingScroll += scroll;
        }
    }

    public void queueRotateQuarter(int direction) {
        this.pendingRotateSteps += direction;
        if (this.settings.smooth()) {
            applyImmediateCameraInput(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, direction, false);
        }
    }

    // =========================================================================
    //  即时镜头输入（供平滑镜头逐帧使用）
    // =========================================================================

    private void applyImmediateRotation(float dragX, float dragY) {
        if (!this.localStateReady) {
            return;
        }
        float sens = getRotateViewSensitivityScale() * this.settings.rotate();
        float requestedYaw = MathHelper.clamp(dragX * sens, -ROT_INPUT_CLAMP, ROT_INPUT_CLAMP);
        float requestedPitch = MathHelper.clamp(dragY * sens, -ROT_INPUT_CLAMP, ROT_INPUT_CLAMP);
        float nextYawTotal = MathHelper.clamp(
                this.pendingSmoothRotateX + requestedYaw,
                -MAX_SMOOTH_ROTATE_ACCUMULATION, MAX_SMOOTH_ROTATE_ACCUMULATION);
        float nextPitchTotal = MathHelper.clamp(
                this.pendingSmoothRotateY + requestedPitch,
                -MAX_SMOOTH_ROTATE_ACCUMULATION, MAX_SMOOTH_ROTATE_ACCUMULATION);
        float yawDelta = nextYawTotal - this.pendingSmoothRotateX;
        float pitchDelta = nextPitchTotal - this.pendingSmoothRotateY;
        this.pendingSmoothRotateX = nextYawTotal;
        this.pendingSmoothRotateY = nextPitchTotal;
        applyLocalPrediction(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, yawDelta, pitchDelta, 0.0F, 0, false);
        this.visualPose.snapRotation(this.localYawDeg, this.localPitchDeg, this.localStateReady);
        snapVisualMirrorCameraPose();
    }

    private void applyImmediateCameraInput(float forward, float strafe, float vertical,
                                            float panX, float panY, float rotateX, float rotateY,
                                            float scroll, int rotateSteps, boolean fast) {
        if (!this.localStateReady) {
            return;
        }
        applyLocalPrediction(forward, strafe, vertical, panX, panY, rotateX, rotateY, scroll, rotateSteps, fast);
        snapVisualMirrorCameraPose();
    }

    // =========================================================================
    //  每 tick 更新
    // =========================================================================

    /**
     * 与帧率无关的前后/左右/垂直三轴逐帧速度平滑推进步骤。
     */
    public static float[] stepSmoothAxes(float smoothForward, float smoothStrafe, float smoothVertical,
                                         float targetForward, float targetStrafe, float targetVertical,
                                         float frameSeconds) {
        float nextForward = RtsCameraSmoothingMath.approachAxis(
                smoothForward, targetForward, frameSeconds,
                MOVE_ACCELERATION_SECONDS, MOVE_DECELERATION_SECONDS, MOVE_SMOOTH_EPSILON);
        float nextStrafe = RtsCameraSmoothingMath.approachAxis(
                smoothStrafe, targetStrafe, frameSeconds,
                MOVE_ACCELERATION_SECONDS, MOVE_DECELERATION_SECONDS, MOVE_SMOOTH_EPSILON);
        float nextVertical = RtsCameraSmoothingMath.approachAxis(
                smoothVertical, targetVertical, frameSeconds,
                MOVE_ACCELERATION_SECONDS, MOVE_DECELERATION_SECONDS, MOVE_SMOOTH_EPSILON);
        return new float[] { nextForward, nextStrafe, nextVertical };
    }

    /**
     * 处理当前 tick 累积的镜头输入，并向服务端发送镜头移动数据包。
     *
     * @param minecraft Minecraft 实例
     * @param anchorX   当前 RTS 锚点 X
     * @param anchorY   当前 RTS 锚点 Y
     * @param anchorZ   当前 RTS 锚点 Z
     * @param maxRadius 当前 RTS 最大活动半径
     */
    public void tick(Minecraft minecraft, double anchorX, double anchorY, double anchorZ, double maxRadius) {
        // 将服务内部的锚点字段与控制器的最新值保持同步，
        // 确保 applyLocalPrediction 与视觉帧同步使用正确且最新的
        // 边界范围。
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.maxRadius = maxRadius;

        CameraInputSampler.Input cameraInput = CameraInputSampler.read(minecraft);
        float keyboardScale = getKeyboardMoveSensitivityScale();
        if (this.settings.smooth()) {
            // 当渲染帧处于活动状态时，applySmoothFrameMovement 会在每帧使用精确 frameSeconds
            // 推进 smoothForward/Strafe/Vertical；仅在首帧渲染前才回退为按 tick 步进。
            if (this.lastSmoothCameraFrameNanos == 0L) {
                float[] stepped = stepSmoothAxes(
                        this.smoothForward, this.smoothStrafe, this.smoothVertical,
                        cameraInput.forward(), cameraInput.strafe(), cameraInput.vertical(),
                        SMOOTH_TICK_SECONDS);
                this.smoothForward = stepped[0];
                this.smoothStrafe = stepped[1];
                this.smoothVertical = stepped[2];
            }
        } else {
            this.smoothForward = cameraInput.forward();
            this.smoothStrafe = cameraInput.strafe();
            this.smoothVertical = cameraInput.vertical();
        }
        float forward = this.smoothForward * keyboardScale;
        float strafe = this.smoothStrafe * keyboardScale;
        float vertical = this.smoothVertical * keyboardScale;
        boolean fast = cameraInput.fast();

        // 本地目标已在鼠标事件到达时更新；tick 只把同一批有界输入同步给服务端。
        float rotateXForTick = this.pendingSmoothRotateX;
        float rotateYForTick = this.pendingSmoothRotateY;
        float localScrollForTick = this.settings.smooth() ? 0.0F : this.pendingScroll;
        float scrollForTick = this.pendingScroll + this.pendingNetworkScroll;
        if (Math.abs(rotateXForTick) < CAMERA_INPUT_EPSILON) {
            rotateXForTick = 0.0F;
        }
        if (Math.abs(rotateYForTick) < CAMERA_INPUT_EPSILON) {
            rotateYForTick = 0.0F;
        }
        if (Math.abs(scrollForTick) < CAMERA_INPUT_EPSILON) {
            scrollForTick = 0.0F;
        }

        boolean hasCameraInput = forward != 0.0F || strafe != 0.0F || vertical != 0.0F
                || Math.abs(this.pendingPanX) > CAMERA_INPUT_EPSILON
                || Math.abs(this.pendingPanY) > CAMERA_INPUT_EPSILON
                || rotateXForTick != 0.0F || rotateYForTick != 0.0F
                || scrollForTick != 0.0F || this.pendingRotateSteps != 0;
        if (hasCameraInput && !this.settings.smooth()) {
            this.applyLocalPrediction(
                    forward, strafe, vertical,
                    this.pendingPanX, this.pendingPanY,
                    0.0F, 0.0F,
                    localScrollForTick, this.pendingRotateSteps, fast);
        }

        if (this.serverCameraEntityId >= 0) {
            if (hasCameraInput || ++this.cameraMoveHeartbeatTicks >= CAMERA_IDLE_HEARTBEAT_TICKS) {
                RtsClientPacketGateway.sendCameraMove(
                        forward, strafe,
                        hasCameraInput ? vertical : 0.0F,
                        hasCameraInput ? this.pendingPanX : 0.0F,
                        hasCameraInput ? this.pendingPanY : 0.0F,
                        hasCameraInput ? rotateXForTick : 0.0F,
                        hasCameraInput ? rotateYForTick : 0.0F,
                        hasCameraInput ? scrollForTick : 0.0F,
                        hasCameraInput ? this.pendingRotateSteps : 0,
                        fast);
                this.cameraMoveHeartbeatTicks = 0;
            }
        } else if (minecraft != null && minecraft.thePlayer != null) {
            // 纯客户端镜头模式：无需服务端数据包即可平滑跟随玩家锚点，
            // 但当玩家正在 BuilderScreen 中主动放置投影且后台自动合成/建造正在驱动玩家行走时除外
            // （Bug #17：保持用户当前 3D 视口稳定不晃动！）。
            boolean freezeAnchorForBuilder =
                    (minecraft.currentScreen instanceof com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen)
                    && com.gtnhrts.production.execution.TaskManager.get().isAutoControlActive();
            if (!freezeAnchorForBuilder) {
                this.anchorX = Math.floor(minecraft.thePlayer.posX) + 0.5D;
                this.anchorY = minecraft.thePlayer.posY;
                this.anchorZ = Math.floor(minecraft.thePlayer.posZ) + 0.5D;
                com.gtnhrts.building.topdown.client.controller.ClientRtsController.get()
                        .syncLocalAnchor(this.anchorX, this.anchorY, this.anchorZ);
            }
        }

        this.pendingPanX = 0.0F;
        this.pendingPanY = 0.0F;
        this.pendingScroll = 0.0F;
        this.pendingNetworkScroll = 0.0F;
        this.pendingRotateSteps = 0;
        this.pendingSmoothRotateX = 0.0F;
        this.pendingSmoothRotateY = 0.0F;
    }

    // =========================================================================
    //  镜像镜头与视觉帧同步
    // =========================================================================

    /**
     * 确保本地镜像镜头实体存在并同步视觉镜头帧。
     * 由逐帧事件以及服务端初始姿态同步调用；普通客户端 tick 不再推进视觉时间基。
     */
    public void syncVisualCameraFrame(Minecraft minecraft, double anchorX, double anchorY, double anchorZ,
                                       double maxRadius, boolean rtsEnabled) {
        if (!rtsEnabled || !this.localStateReady) {
            return;
        }
        if (minecraft.theWorld == null) {
            return;
        }

        this.ensureLocalMirrorCamera(minecraft);
        if (this.localMirrorCamera == null) {
            return;
        }

        float frameSeconds = smoothFrameDeltaSeconds();
        if (this.settings.smooth()) {
            applySmoothFrameMovement(minecraft, frameSeconds);
            updateVisualPose(frameSeconds);
        } else {
            this.lastSmoothCameraFrameNanos = 0L;
            snapVisualPoseToLocal();
        }

        // 在指数平滑更新之后，按完整渲染帧率采样按住 Ctrl + 鼠标移动，
        // 立即对齐视觉偏航角/俯仰角，实现 60-144 FPS 零延迟丝滑旋转。
        pollCtrlMouseRotation(minecraft, rtsEnabled);

        snapVisualMirrorCameraPose();

        if (minecraft.renderViewEntity != this.localMirrorCamera) {
            if (this.cameraRestoreCooldownTicks <= 0) {
                com.gtnhrts.building.topdown.platform.client.MinecraftCompat.setRenderViewEntity(minecraft, this.localMirrorCamera);
                this.cameraRestoreCooldownTicks = CAMERA_RESTORE_COOLDOWN_TICKS;
            } else {
                this.cameraRestoreCooldownTicks--;
            }
        } else if (this.cameraRestoreCooldownTicks > 0) {
            this.cameraRestoreCooldownTicks--;
        }
    }

    private float smoothFrameDeltaSeconds() {
        long now = System.nanoTime();
        if (this.lastSmoothCameraFrameNanos == 0L) {
            this.lastSmoothCameraFrameNanos = now;
            return 0.0F;
        }

        long elapsed = now - this.lastSmoothCameraFrameNanos;
        this.lastSmoothCameraFrameNanos = now;
        if (elapsed <= 0L) {
            return 0.0F;
        }
        return MathHelper.clamp(
                elapsed / 1_000_000_000.0F,
                0.0F,
                MAX_SMOOTH_FRAME_TICKS * SMOOTH_TICK_SECONDS);
    }

    private void applySmoothFrameMovement(Minecraft minecraft, float frameSeconds) {
        float tickDelta = frameSeconds / SMOOTH_TICK_SECONDS;
        if (tickDelta <= CAMERA_INPUT_EPSILON) {
            return;
        }

        CameraInputSampler.Input input = CameraInputSampler.read(minecraft);
        this.smoothForward = RtsCameraSmoothingMath.approachAxis(
                this.smoothForward, input.forward(), frameSeconds,
                MOVE_ACCELERATION_SECONDS, MOVE_DECELERATION_SECONDS, MOVE_SMOOTH_EPSILON);
        this.smoothStrafe = RtsCameraSmoothingMath.approachAxis(
                this.smoothStrafe, input.strafe(), frameSeconds,
                MOVE_ACCELERATION_SECONDS, MOVE_DECELERATION_SECONDS, MOVE_SMOOTH_EPSILON);
        this.smoothVertical = RtsCameraSmoothingMath.approachAxis(
                this.smoothVertical, input.vertical(), frameSeconds,
                MOVE_ACCELERATION_SECONDS, MOVE_DECELERATION_SECONDS, MOVE_SMOOTH_EPSILON);

        float scrollForFrame = 0.0F;
        if (Math.abs(this.smoothScrollRemaining) > SCROLL_SMOOTH_EPSILON) {
            RtsCameraSmoothingMath.DecayStep scrollStep =
                    RtsCameraSmoothingMath.consumeRemaining(
                            this.smoothScrollRemaining,
                            frameSeconds,
                            SCROLL_RESPONSE_SECONDS,
                            SCROLL_SMOOTH_EPSILON);
            scrollForFrame = scrollStep.consumed();
            this.smoothScrollRemaining = scrollStep.remaining();
            this.pendingNetworkScroll += scrollForFrame;
        }

        if (Math.abs(this.smoothForward) <= MOVE_SMOOTH_EPSILON
                && Math.abs(this.smoothStrafe) <= MOVE_SMOOTH_EPSILON
                && Math.abs(this.smoothVertical) <= MOVE_SMOOTH_EPSILON
                && Math.abs(scrollForFrame) <= SCROLL_SMOOTH_EPSILON) {
            return;
        }

        applyLocalPrediction(
                this.smoothForward * getKeyboardMoveSensitivityScale() * tickDelta,
                this.smoothStrafe * getKeyboardMoveSensitivityScale() * tickDelta,
                this.smoothVertical * getKeyboardMoveSensitivityScale() * tickDelta,
                0.0F, 0.0F, 0.0F, 0.0F, scrollForFrame, 0, input.fast());
    }

    private void updateVisualPose(float frameSeconds) {
        this.visualPose.update(localX, localY, localZ, localYawDeg, localPitchDeg, localStateReady, frameSeconds);
    }

    private void snapVisualPoseToLocal() {
        this.visualPose.snap(localX, localY, localZ, localYawDeg, localPitchDeg, localStateReady);
    }

    private void snapVisualMirrorCameraPose() {
        if (this.localMirrorCamera != null) {
            if (!this.visualPose.ready()) {
                snapVisualPoseToLocal();
            }
            this.localMirrorCamera.snapTo(
                    this.visualPose.x(), this.visualPose.y(), this.visualPose.z(),
                    this.visualPose.yaw(), this.visualPose.pitch());
        }
    }

    private void ensureLocalMirrorCamera(Minecraft minecraft) {
        if (minecraft.theWorld == null) {
            this.localMirrorCamera = null;
            return;
        }
        if (this.localMirrorCamera != null && this.localMirrorCamera.worldObj == minecraft.theWorld) {
            return;
        }
        this.localMirrorCamera = new RtsCameraEntity(RtsEntities.RTS_CAMERA_ENTITY.get(), minecraft.theWorld);
        if (!this.visualPose.ready()) {
            snapVisualPoseToLocal();
        }
        this.localMirrorCamera.snapTo(
                this.visualPose.x(), this.visualPose.y(), this.visualPose.z(),
                this.visualPose.yaw(), this.visualPose.pitch());
    }

    // =========================================================================
    //  本地移动预测
    // =========================================================================

    private void applyLocalPrediction(float forward, float strafe, float vertical,
                                       float panX, float panY, float rotateX, float rotateY,
                                       float scroll, int rotateSteps, boolean fast) {
        CameraMotionSolver.Pose pose = CameraMotionSolver.solve(
                new CameraMotionSolver.Pose(localX, localY, localZ, localHeightOffset, localYawDeg, localPitchDeg),
                new CameraMotionSolver.Bounds(anchorX, anchorY, anchorZ, maxRadius),
                new CameraMotionSolver.Input(forward, strafe, vertical, panX, panY, rotateX, rotateY, scroll, rotateSteps, fast));
        this.localX = pose.x();
        this.localY = pose.y();
        this.localZ = pose.z();
        this.localHeightOffset = pose.heightOffset();
        this.localYawDeg = pose.yawDeg();
        this.localPitchDeg = pose.pitchDeg();
    }

    // 注：anchorX、anchorY、anchorZ、maxRadius 作为服务内部字段保存，
    // 并通过专用方法更新。
    private double anchorX;
    private double anchorY;
    private double anchorZ;
    private double maxRadius;

    /**
     * 更新用于限制镜头位置范围的边界锚点。
     */
    public void setBounds(double anchorX, double anchorY, double anchorZ, double maxRadius) {
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.maxRadius = maxRadius;
    }

    // =========================================================================
    //  内部辅助方法
    // =========================================================================

}
