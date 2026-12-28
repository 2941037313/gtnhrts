package com.gtnhrts.navigation.pathing;

/** 只采样执行器实际按前进的普通地面步。跳过一次采样即中断本次碰墙观察。 */
final class WalkProgress {
    private static final int STALL_TICKS = 25;
    private static final double MIN_ADVANCE = 0.10;
    private int lastStep = -1;
    private int lastTick;
    private int collisionTicks;
    private double referenceDistance;

    /** 普通地面每刻保留 0.6 × 0.91 的水平速度。按已测惯性松键，高速装备多给半步的余量。 */
    static float throttle(double remaining, double velocity) {
        if (velocity <= .18) return 1;
        double afterCoast = remaining - velocity / (1 - .6 * .91);
        if (afterCoast > velocity * .86) return 1;
        if (afterCoast < -.36) return (float) Math.max(-1, (afterCoast + .30) / (velocity * 2));
        return 0;
    }

    boolean wasWalking(int step, int tick) {
        return lastStep == step && tick - lastTick == 1;
    }

    boolean observe(int step, int tick, double remaining, boolean collided) {
        if (!collided || !wasWalking(step, tick) || collisionTicks == 0
                || referenceDistance - remaining >= MIN_ADVANCE) {
            collisionTicks = 0;
            referenceDistance = remaining;
        }
        lastStep = step;
        lastTick = tick;
        if (collided) collisionTicks++;
        return collisionTicks >= STALL_TICKS;
    }
}
