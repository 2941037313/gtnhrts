package com.gtnhrts.navigation.pathing;

import java.util.function.IntPredicate;

/** 只产生移动、跳跃和潜行按键。升降与水平修正分别计算，避免正对脚下目标仍持续前进。 */
public final class FlightMotion {
    private FlightMotion() {}

    public enum Lift { ASCEND, DESCEND, COAST }

    public static Lift vertical(double dy, double velocity, boolean canDescend, boolean landing) {
        if (landing) {
            if (velocity < -0.26) return canDescend ? Lift.COAST : Lift.ASCEND;
            return canDescend ? Lift.DESCEND : Lift.COAST;
        }
        // 升降键有惯性。目标附近先松键，不直接反向加速。
        if (dy > 0.08 && velocity * 1.5 < dy) return Lift.ASCEND;
        if (dy < -0.13 && canDescend && velocity * 1.5 > dy) return Lift.DESCEND;
        if (!canDescend && velocity < -0.10 && dy > -0.28) return Lift.ASCEND;
        if (velocity < -0.38 && dy > -1.3) return Lift.ASCEND;
        return Lift.COAST;
    }

    public static boolean canLand(int currentY, IntPredicate inGoal, IntPredicate support, IntPredicate clear) {
        for (int y = currentY; y >= Math.max(1, currentY - 4); y--) {
            if (!inGoal.test(y)) return false;
            if (support.test(y)) return true;
            if (!clear.test(y)) return false;
        }
        return false;
    }

    public static boolean settled(double speed, double motionY) {
        return speed <= 0.09 && Math.abs(motionY) <= 0.13;
    }

    /** 在接近停靠点或转入垂直路线时，提前抵消水平惯性。 */
    public static float steer(double dx, double dz, double vx, double vz) {
        double offset = dx * dx + dz * dz;
        double speed = Math.hypot(vx, vz);
        if (offset <= 0.19 * 0.19 && speed <= 0.055) return Float.NaN;
        double lead = Math.min(4, 1.5 + speed * 4);
        double x = dx - vx * lead, z = dz - vz * lead;
        if (x * x + z * z < 0.09 * 0.09) return Float.NaN;
        return (float) Math.toDegrees(Math.atan2(-x, z));
    }

    /** 以离目标的距离为准，水平环绕或贴顶空转不会刷新进展。 */
    static final class Progress {
        private int step = -1;
        private int stalled;
        private double best;

        boolean stuck(int index, double distance) {
            if (index != step || distance < best - 0.08) {
                step = index;
                best = distance;
                stalled = 0;
                return false;
            }
            return ++stalled >= 35;
        }
    }
}
