package com.gtnhrts.ui.screen;

import com.gtnhrts.muonium.core.screens.ncm.PlayerIslandMotion;
import com.gtnhrts.muonium.core.screens.ncm.TransitionCurveCache;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;

/**
 * Verbatim MuoniumPlayer v2.7.1-gtnh.3 island-to-window morph transition controller
 * ({@code PlayerIslandTransition} semantics powered directly by vendored {@link PlayerIslandMotion}
 * and {@link TransitionCurveCache#MOTION}).
 *
 * <p>Lifecycle:
 * <ul>
 *   <li>{@code IDLE -> OPENING}: Captures the live Dynamic Island (or expanded card) anchor bounds,
 *       retracts/hides the real HUD Dynamic Island, and unfolds smoothly into the full-height
 *       {@link LiquidCommanderScreen} window using MuoniumPlayer's exact 6-channel critically damped
 *       analytic spring ({@code 880ms / 3.0 = 293ms}).</li>
 *   <li>{@code OPEN}: Dynamic Island stays completely hidden while the taller console occupies its top space.</li>
 *   <li>{@code OPEN/OPENING -> CLOSING}: Preserves current bounds &amp; velocity and folds smoothly back
 *       into the top-center compact Dynamic Island capsule ({@code 650ms / 3.0 = 217ms}).</li>
 *   <li>{@code CLOSING -> IDLE}: Hands off cleanly to the HUD Dynamic Island and fires MuoniumPlayer's
 *       exact 260ms {@code beginPlayerAbsorbImpact()} squash-and-stretch catch wave.</li>
 * </ul>
 */
public final class CommanderIslandTransition {

    private static final int IDLE = 0;
    private static final int OPENING = 1;
    private static final int OPEN = 2;
    private static final int CLOSING = 3;

    /** Verbatim MuoniumPlayer HudConfig.playerFadeSpeed default (3.0x -> ~293ms open, ~217ms close). */
    public static final float DEFAULT_SPEED = 3.0f;

    private static final PlayerIslandMotion MOVEMENT = new PlayerIslandMotion();
    private static final PlayerIslandMotion.Sample FRAME = new PlayerIslandMotion.Sample();

    private static int state = IDLE;
    private static float speed = DEFAULT_SPEED;

    private static double startX, startY, startW, startH, startR;
    private static double capsuleX, capsuleY, capsuleW, capsuleH, capsuleR;
    private static double targetX, targetY, targetW, targetH, targetR;

    private CommanderIslandTransition() {}

    /** Begins (or reverses) opening from the live Dynamic Island bounds into the full-height console window. */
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

    /** Smoothly folds the console window back into the top-center compact Dynamic Island capsule. */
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

    /** External screen switch abort (preserves absorb impact if normal animated close already reached IDLE). */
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

    /** Advances the verbatim analytic motion clock once per rendered frame. */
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
            // Keep HUD Dynamic Island cleanly retracted while Commander screen remains open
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

    /** Emphasized M3 curve sample matching PlayerIslandTransition surface/edge accent pulse. */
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
