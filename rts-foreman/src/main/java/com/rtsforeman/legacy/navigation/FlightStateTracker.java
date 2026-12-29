package com.rtsforeman.legacy.navigation;

/** 原版飞行有显式状态。推力式背包则需要结合连续空中速度，区分喷射、弹跳和自由落体。 */
final class FlightStateTracker {
    private int lastTick = Integer.MIN_VALUE;
    private double lastMotionY;
    private int thrustTicks;
    private boolean syntheticTakeoff;
    private boolean jetpackInFlight;
    private boolean flying;

    boolean sample(int tick, boolean grounded, boolean nativeFlight, boolean jetpackEnabled,
                   boolean hoverEnabled, boolean manualJump, boolean automaticJump, double motionY) {
        if (tick == lastTick) return flying;
        boolean continuous = lastTick == tick - 1;
        if (!continuous || grounded || !jetpackEnabled || nativeFlight) {
            thrustTicks = 0;
            jetpackInFlight = false;
            syntheticTakeoff = grounded && automaticJump;
        }
        if (jetpackEnabled && !grounded && !nativeFlight && !jetpackInFlight) {
            if (automaticJump) syntheticTakeoff = true;
            if (manualJump) syntheticTakeoff = false;

            // 普通跳跃在空中每 tick 约减少 0.08 格/t 的上升速度；喷射会抵消这一衰减。
            boolean sustainedLift = continuous && motionY >= lastMotionY - 0.025D;
            boolean manualThrust = manualJump && motionY > 0.0D;
            boolean hovering = hoverEnabled && Math.abs(motionY) <= 0.15D && !syntheticTakeoff;
            thrustTicks = sustainedLift && (manualThrust || hovering) ? thrustTicks + 1 : 0;
            jetpackInFlight = thrustTicks >= 2;
        }
        flying = !grounded && (nativeFlight || jetpackInFlight);
        lastMotionY = motionY;
        lastTick = tick;
        return flying;
    }
}
