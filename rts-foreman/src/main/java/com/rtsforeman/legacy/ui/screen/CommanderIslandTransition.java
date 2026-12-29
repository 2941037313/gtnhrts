package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import com.rtsforeman.legacy.ui.island.RtsDynamicIsland;
import com.rtsforeman.legacy.ui.island.motion.PlayerIslandMotion;
import com.rtsforeman.legacy.ui.island.motion.TransitionCurveCache;

/**
 * 完整复刻自 MuoniumPlayer v2.7.1-gtnh.3 的灵动岛至主窗口形态过渡控制器
 * （直接由内置的 {@link PlayerIslandMotion} 与 {@link TransitionCurveCache#MOTION} 驱动
 * {@code PlayerIslandTransition} 语义）。
 *
 * <p>生命周期：
 * <ul>
 *   <li>{@code IDLE -> OPENING}：捕获当前灵动岛（或展开态卡片）的锚点边界，收起并隐藏 HUD 上的真实灵动岛，
 *       并使用 MuoniumPlayer 原汁原味的六通道临界阻尼解析弹簧（{@code 880ms / 3.0 = 293ms}）
 *       平滑展开为全高 {@link LiquidCommanderScreen} 窗口。</li>
 *   <li>{@code OPEN}：在更高的控制台窗口占据顶部区域期间，保持灵动岛完全隐藏。</li>
 *   <li>{@code OPEN/OPENING -> CLOSING}：保留当前边界与瞬时速度，平滑折叠收回至顶部居中的紧凑态灵动岛胶囊
 *       （{@code 650ms / 3.0 = 217ms}）。</li>
 *   <li>{@code CLOSING -> IDLE}：干净地交接回 HUD 灵动岛，并触发 MuoniumPlayer 原版的
 *       260ms {@code beginPlayerAbsorbImpact()} 挤压拉伸接住回弹波。</li>
 * </ul>
 */
public final class CommanderIslandTransition {

    private static final int IDLE = 0;
    private static final int OPENING = 1;
    private static final int OPEN = 2;
    private static final int CLOSING = 3;

    /** 复刻 MuoniumPlayer HudConfig.playerFadeSpeed 默认倍率（3.0x -> 约 293ms 展开，约 217ms 关闭）。 */
    public static final float DEFAULT_SPEED = 3.0f;

    private static final PlayerIslandMotion MOVEMENT = new PlayerIslandMotion();
    private static final PlayerIslandMotion.Sample FRAME = new PlayerIslandMotion.Sample();

    private static int state = IDLE;
    private static float speed = DEFAULT_SPEED;

    private static double startX, startY, startW, startH, startR;
    private static double capsuleX, capsuleY, capsuleW, capsuleH, capsuleR;
    private static double targetX, targetY, targetW, targetH, targetR;

    private CommanderIslandTransition() {}

    /** 从当前灵动岛边界开始展开（或反向恢复展开）为全高控制台窗口。 */
    public static void open(double screenW, double tx, double ty, double tw, double th, double tr, float speedMultiplier) {
        float prevSpeed = speed;
        speed = clampSpeed(speedMultiplier);
        boolean fresh = (state == IDLE);

        double[] live = captureLiveIslandBounds(screenW);
        double[] compact = captureCompactIslandBounds(screenW);
        capsuleX = compact[0];
        capsuleY = compact[1];
        capsuleW = compact[2];
        capsuleH = compact[3];
        capsuleR = compact[4];

        if (fresh) {
            startX = live[0];
            startY = live[1];
            startW = live[2];
            startH = live[3];
            startR = live[4];
            MOVEMENT.snap(startX, startY, startW, startH, startR, 0.0);
        }

        targetX = tx;
        targetY = ty;
        targetW = Math.max(1.0, tw);
        targetH = Math.max(1.0, th);
        targetR = tr;
        MOVEMENT.setPanel(targetX, targetY, targetW, targetH);

        RtsDynamicIsland.get().beginPlayerSurfaceTransition();
        MuoniumIslandBridge.notifyPlayerSurfaceBegin();

        if (state == OPEN) {
            MOVEMENT.snap(targetX, targetY, targetW, targetH, targetR, 1.0);
            MOVEMENT.resetClock();
        } else if (fresh || state == CLOSING) {
            MOVEMENT.retarget(targetX, targetY, targetW, targetH, targetR, 1.0,
                    openDuration(), false, true);
            state = OPENING;
        } else if (state == OPENING && (prevSpeed != speed || !MOVEMENT.targets(targetX, targetY, targetW, targetH, targetR))) {
            MOVEMENT.retarget(targetX, targetY, targetW, targetH, targetR, 1.0,
                    Math.max(MOVEMENT.remainingMillis() * prevSpeed / speed, openDuration() * 0.20),
                    false, false);
        }
        MOVEMENT.sample(0.0, FRAME);
    }

    /** 将控制台窗口平滑折叠收回至顶部居中的紧凑态灵动岛胶囊。 */
    public static void close(double screenW) {
        if (state == OPENING || state == OPEN) {
            double[] compact = captureCompactIslandBounds(screenW);
            capsuleX = compact[0];
            capsuleY = compact[1];
            capsuleW = compact[2];
            capsuleH = compact[3];
            capsuleR = compact[4];
            MOVEMENT.retarget(capsuleX, capsuleY, capsuleW, capsuleH, capsuleR, 0.0,
                    closeDuration(), true, true);
            RtsDynamicIsland.get().preparePlayerAbsorb();
            MuoniumIslandBridge.notifyPlayerPrepareAbsorb();
            state = CLOSING;
            MOVEMENT.sample(0.0, FRAME);
        }
    }

    /** 外部界面切换导致的中断退出（若常规关闭动画已落定至 IDLE，则保留吸收回弹动效）。 */
    public static void abort() {
        if (state == IDLE) {
            return;
        }
        RtsDynamicIsland.get().cancelPlayerSurfaceTransition();
        MuoniumIslandBridge.notifyPlayerSurfaceCancel();
        state = IDLE;
        MOVEMENT.snap(capsuleX, capsuleY, Math.max(1.0, capsuleW), Math.max(1.0, capsuleH), capsuleR, 0.0);
        MOVEMENT.resetClock();
        MOVEMENT.sample(0.0, FRAME);
    }

    /** 每个渲染帧推进一次解析运动时钟。 */
    public static void tick(double screenW, double tx, double ty, double tw, double th, double tr) {
        boolean layoutChanged = (tx != targetX || ty != targetY || tw != targetW || th != targetH || tr != targetR);
        targetX = tx;
        targetY = ty;
        targetW = Math.max(1.0, tw);
        targetH = Math.max(1.0, th);
        targetR = tr;
        MOVEMENT.setPanel(targetX, targetY, targetW, targetH);

        if (state == OPEN) {
            if (layoutChanged) {
                MOVEMENT.snap(targetX, targetY, targetW, targetH, targetR, 1.0);
            }
            // 在指挥台界面保持打开期间，使 HUD 灵动岛维持收起隐藏状态
            RtsDynamicIsland.get().keepPlayerSurfaceHidden();
            MuoniumIslandBridge.notifyPlayerSurfaceBegin();
        } else if (state == OPENING && !MOVEMENT.targets(targetX, targetY, targetW, targetH, targetR)) {
            MOVEMENT.retarget(targetX, targetY, targetW, targetH, targetR, 1.0,
                    Math.max(MOVEMENT.remainingMillis(), openDuration() * 0.20), false, false);
        } else if (state == CLOSING && layoutChanged) {
            double[] compact = captureCompactIslandBounds(screenW);
            capsuleX = compact[0];
            capsuleY = compact[1];
            capsuleW = compact[2];
            capsuleH = compact[3];
            capsuleR = compact[4];
            if (!MOVEMENT.targets(capsuleX, capsuleY, capsuleW, capsuleH, capsuleR)) {
                MOVEMENT.retarget(capsuleX, capsuleY, capsuleW, capsuleH, capsuleR, 0.0,
                        Math.max(MOVEMENT.remainingMillis(), closeDuration() * 0.20), true, false);
            }
        }

        boolean wasOpening = (state == OPENING);
        MOVEMENT.tick(System.nanoTime());

        if (wasOpening && !MOVEMENT.isRunning()) {
            state = OPEN;
            RtsDynamicIsland.get().finishPlayerSurfaceTransition();
        } else if (state == CLOSING && !MOVEMENT.isRunning()) {
            state = IDLE;
            RtsDynamicIsland.get().beginPlayerAbsorbImpact();
            MuoniumIslandBridge.notifyPlayerAbsorbImpact();
        }
        MOVEMENT.sample(0.0, FRAME);
    }

    public static boolean isRunning() {
        return state == OPENING || state == CLOSING;
    }

    public static boolean isOpening() {
        return state == OPENING;
    }

    public static boolean isClosing() {
        return state == CLOSING;
    }

    public static boolean isOpen() {
        return state == OPEN;
    }

    public static boolean isFinished() {
        return state == IDLE;
    }

    public static PlayerIslandMotion.Sample currentSample() {
        return FRAME;
    }

    /** 与 PlayerIslandTransition 表面/边缘强调脉冲对齐的 M3 强调曲线采样。 */
    public static double motionCurve(double t) {
        return TransitionCurveCache.MOTION.at(t);
    }

    private static double[] captureLiveIslandBounds(double screenW) {
        double[] mu = MuoniumIslandBridge.getLiveIslandBounds();
        if (mu != null && mu.length >= 5 && mu[2] > 4.0 && mu[3] > 4.0) {
            return mu;
        }
        return RtsDynamicIsland.get().getLiveAnchorBounds(screenW);
    }

    private static double[] captureCompactIslandBounds(double screenW) {
        double[] mu = MuoniumIslandBridge.getCompactIslandBounds();
        if (mu != null && mu.length >= 5 && mu[2] > 4.0 && mu[3] > 4.0) {
            return mu;
        }
        return RtsDynamicIsland.get().getCompactAnchorBounds(screenW);
    }

    private static double openDuration() {
        return PlayerIslandMotion.OPEN_MILLIS / speed;
    }

    private static double closeDuration() {
        return PlayerIslandMotion.CLOSE_MILLIS / speed;
    }

    private static float clampSpeed(float value) {
        return Float.isFinite(value) ? Math.max(0.30f, Math.min(3.00f, value)) : DEFAULT_SPEED;
    }
}
