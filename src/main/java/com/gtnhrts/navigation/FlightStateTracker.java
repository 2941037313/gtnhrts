package com.gtnhrts.navigation;

/** 原版飞行有显式状态。推力式背包则需要结合连续空中速度，区分喷射、弹跳和自由落体。 */
final class FlightStateTracker {
    private int lastTick = Integer.MIN_VALUE;
    private double lastMotionY;
    private int thrustTicks;
    private int levelTicks;
    private boolean waitingForLift;
    private boolean syntheticTakeoff;
    private boolean jetpackInFlight;
    private boolean flying;

    /** 设备刚进入视野时先采几帧，避免在判明悬停前就把空中目标判成不可达。 */
    boolean pending() { return waitingForLift; }

    boolean sample(int tick, boolean grounded, boolean nativeFlight, boolean jetpackEnabled,
                   boolean hoverEnabled, boolean manualJump, boolean automaticJump, double motionY) {
        if (tick == lastTick && !grounded && (jetpackEnabled || nativeFlight)) {
            if (nativeFlight) {
                flying = true;
                waitingForLift = false;
            }
            return flying;
        }
        boolean continuous = lastTick == tick - 1;
        if (!continuous || grounded || !jetpackEnabled || nativeFlight) {
            thrustTicks = 0;
            levelTicks = 0;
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
            // 部分模组只报告背包在工作，没有悬停标志。稳定滞空必须持续多个玩家刻，
            // 跳跃顶点、下落限速或机器人自己按跳跃键都不能作为飞行证明。
            boolean level = Math.abs(motionY) <= 0.05D && !syntheticTakeoff;
            levelTicks = level ? levelTicks + 1 : 0;
            jetpackInFlight = thrustTicks >= 2 || levelTicks >= 4;
        }
        flying = !grounded && (nativeFlight || jetpackInFlight);
        waitingForLift = !grounded && !flying && jetpackEnabled && !syntheticTakeoff
                && (levelTicks > 0 || hoverEnabled && Math.abs(motionY) <= 0.15D || manualJump && motionY > 0.0D);
        lastMotionY = motionY;
        lastTick = tick;
        return flying;
    }
}
