package com.rtsforeman.legacy.building.topdown.client.service;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;

/**
 * 客户端镜头环绕、平移、推拉缩放、旋转灵敏度、平滑插值及本地渲染镜像镜头实体的服务接口。
 *
 * <p>提供 RTS 模式的完整镜头生命周期管理，包括视角捕获与恢复、本地预测、输入累积及服务端同步。
 */
public interface ICameraOrbitService {

    // ======================== 生命周期 —— 启用 / 停用 ========================

    /**
     * 在 RTS 模式接管前捕获玩家当前的镜头实体与视角设置，以便退出时恢复。
     */
    void capturePreviousView(Minecraft minecraft);

    /**
     * 应用服务端下发的镜头姿态（锚点、高度偏移、偏航角、俯仰角）并重置所有输入累积量。
     */
    void applyEnabledPose(double anchorX, double anchorY, double anchorZ,
                          double heightOffset, float yawDeg, float pitchDeg);

    /** 清除全部镜头状态（正常停用）。 */
    void clearState();

    /** 在玩家死亡时清除镜头状态（部分清理）。 */
    void clearStateOnDeath();

    /** 恢复玩家之前的镜头实体与视角设置。 */
    void restorePreviousView(Minecraft minecraft, Entity fallbackEntity);

    /** 设置 RTS 镜头视角（第一人称、关闭视角摇晃、关闭动态 FOV 效果）。 */
    void applyRtsView(Minecraft minecraft);

    /** 清除已保存的待恢复光标位置。 */
    void clearRestoreCursor();

    /** 重置所有输入累积量（平移、滚轮、旋转、指数平滑状态及时间戳）。 */
    void resetInputAccumulation();

    // ======================== 服务端实体 ID ========================

    void setServerCameraEntityId(int id);

    int getServerCameraEntityId();

    void resetServerCameraEntityId();

    // ======================== 本地状态 ========================

    boolean isLocalStateReady();

    void setLocalStateReady(boolean ready);

    // ======================== 旋转捕获 ========================

    void beginRotateCapture(double cursorX, double cursorY);

    void endRotateCapture(double fallbackX, double fallbackY);

    boolean isRotateCaptured();

    // ======================== 灵敏度 ========================

    float getRotateSensitivity();

    void increaseRotateSensitivity();

    void decreaseRotateSensitivity();

    String getInputSensitivityLabel();

    int getInputSensitivityIndex();

    int getInputSensitivityPresetCount();

    void setInputSensitivityByFraction(double fraction);

    void cycleInputSensitivity();

    // ======================== 平滑镜头 ========================

    boolean isSmoothCamera();

    void setSmoothCamera(boolean smoothCamera);

    void toggleSmoothCamera();

    // ======================== 反转平移拖拽 ========================

    boolean isInvertPanDragX();

    void setInvertPanDragX(boolean invert);

    void toggleInvertPanDragX();

    boolean isInvertPanDragY();

    void setInvertPanDragY(boolean invert);

    void toggleInvertPanDragY();

    // ======================== 本地姿态读取方法 ========================

    double getLocalX();

    double getLocalY();

    double getLocalZ();

    double getLocalHeightOffset();

    float getLocalYawDeg();

    float getLocalPitchDeg();

    net.minecraft.entity.Entity getLocalMirrorCamera();

    // ======================== 输入入队 ========================

    void queuePanDrag(double dragX, double dragY);

    void queueRotateDrag(double dragX, double dragY);

    void queueScroll(double scrollY);

    void queueRotateQuarter(int direction);

    // ======================== 每 tick 更新 ========================

    /**
     * 处理当前 tick 累积的镜头输入并发送镜头移动数据包。
     */
    void tick(Minecraft minecraft, double anchorX, double anchorY, double anchorZ, double maxRadius);

    // ======================== 镜像镜头与视觉帧 ========================

    /**
     * 确保本地镜像镜头实体存在并同步视觉镜头帧。
     */
    void syncVisualCameraFrame(Minecraft minecraft, double anchorX, double anchorY, double anchorZ,
                               double maxRadius, boolean rtsEnabled);

    // ======================== 边界限制 ========================

    /**
     * 更新用于限制镜头位置范围的边界锚点。
     */
    void setBounds(double anchorX, double anchorY, double anchorZ, double maxRadius);
}
