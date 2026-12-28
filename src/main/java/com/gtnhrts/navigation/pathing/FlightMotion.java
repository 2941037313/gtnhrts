package com.gtnhrts.navigation.pathing;

import java.util.function.IntPredicate;
import java.util.function.IntToDoubleFunction;

/** 只产生移动、跳跃和潜行按键。升降与水平修正分别计算，避免正对脚下目标仍持续前进。 */
public final class FlightMotion {
    // 1.7.10 EntityLivingBase 在空气中每刻保留的水平速度。只预测位移，实际运动由游戏处理。
    private static final double AIR_DRAG = 0.91;
    private static final double LIFT_DRAG = 0.6;
    static final double NATIVE_LIFT_STEP = 0.15 / (1 - LIFT_DRAG);
    private static final double STOP_SPEED = 0.025;
    private static final double CENTER_RADIUS = 0.18;
    public static final double HEIGHT_OFFSET = 0.22;

    private FlightMotion() {}

    public enum Lift { ASCEND, DESCEND, COAST }

    static double nativeDrift(double velocity) { return velocity / (1 - LIFT_DRAG); }

    /** 原版每按一刻增减 0.15，松键后每刻保留 60%。预测余程，避免平飞时反复潜行减速。 */
    public static Lift nativeLift(double dy, double velocity, boolean landing) {
        // 普通飞行持续下降的上一刻残速约为 -0.225。只给异常加速留制动，不在正常落地时隔刻松键。
        if (landing) return velocity < -0.26 ? Lift.COAST : Lift.DESCEND;
        double remaining = dy - nativeDrift(velocity);
        if (remaining > 0.20) return Lift.ASCEND;
        if (remaining < -0.20) return Lift.DESCEND;
        return Lift.COAST;
    }

    public static Lift vertical(double dy, double velocity, boolean canDescend, boolean landing) {
        if (landing) {
            if (velocity < -0.26) return canDescend ? Lift.COAST : Lift.ASCEND;
            return canDescend ? Lift.DESCEND : Lift.COAST;
        }
        // 升降键有惯性。目标附近先松键，不直接反向加速。
        // 普通推力背包松键即下坠，不能等到跌出当前格才补推力。提前约三刻调节喷射。
        if (!canDescend) return velocity < -.26 || dy - 3 * velocity > -.04 ? Lift.ASCEND : Lift.COAST;
        if (dy > 0.08 && velocity * 1.5 < dy) return Lift.ASCEND;
        if (dy < -0.13 && velocity * 1.5 > dy) return Lift.DESCEND;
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

    /** 降到箱子或下半砖所在格时，只有脚下仍有可站立的顶面才沿用落点所在层。 */
    public static int landingLayer(double feetY, IntToDoubleFunction safeSurface) {
        int current = MobilityMath.computeFeetBlockY(feetY, false);
        int standing = MobilityMath.computeFeetBlockY(feetY, true);
        return standing > current && safeSurface.applyAsDouble(standing) <= feetY ? standing : current;
    }

    public static boolean settled(double speed, double motionY) {
        return speed <= STOP_SPEED && Math.abs(motionY) <= 0.13;
    }

    /** 停机后还会滑行，尤其不能在只有一格宽的落脚处带速松键。 */
    public static boolean centered(double dx, double dz, double vx, double vz) {
        return Math.hypot(dx, dz) <= CENTER_RADIUS && Math.hypot(vx, vz) <= STOP_SPEED
                && Math.hypot(dx - vx / (1 - AIR_DRAG), dz - vz / (1 - AIR_DRAG)) <= 0.32;
    }

    /** 进入下降段后，只有真正偏出可用空间才中断。小幅位置修正不应把目标切回巡航高度。 */
    static boolean descending(boolean started, boolean open, double dx, double dz, double vx, double vz) {
        if (open) return Math.hypot(dx, dz) < (started ? 1.0 : .85) && Math.hypot(vx, vz) < (started ? .28 : .22);
        if (!started) return centered(dx, dz, vx, vz);
        return Math.max(Math.abs(dx), Math.abs(dz)) <= .19
                && Math.max(Math.abs(dx - vx), Math.abs(dz - vz)) <= .19;
    }

    /** forward 是 [-1,1] 内的 MovementInput。制动用后退，不让装备误读为向前喷射。 */
    public record Horizontal(float yaw, float forward, boolean sprint) {}

    public static Horizontal horizontal(double dx, double dz, double vx, double vz,
                                        double acceleration, boolean allowSprint) {
        double distance = Math.hypot(dx, dz);
        double speed = Math.hypot(vx, vz);
        if (centered(dx, dz, vx, vz) || speed < .08
                && Math.hypot(dx - vx / (1 - AIR_DRAG), dz - vz / (1 - AIR_DRAG)) < .14) {
            return new Horizontal(0, 0, false);
        }

        // 估计松开加速、持续后退所需的距离。背包额外的正向推力不能算作反向制动力。
        double a = Math.max(0.001, acceleration * 0.98);
        double stopping = 0;
        for (double v = speed; v > a; v = (v - a) * AIR_DRAG) stopping += v - a;
        // 末段按当前速度收短前瞻，避免已经减到步速仍花十几刻慢慢挪向中心。
        // 已经进到中心范围却还有余速时，反算恰好能滑到中心的速度，免得松键后滑出落点。
        double lead = distance <= CENTER_RADIUS ? 1 / (1 - AIR_DRAG)
                : Math.max(2, 1.65 + stopping / Math.max(speed, 0.001));
        double x = dx / lead - vx, z = dz / lead - vz;
        double correction = Math.hypot(x, z);
        if (correction < 0.001) return new Horizontal(0, 0, false);
        boolean reverse = x * vx + z * vz < 0;
        float throttle = (float) Math.min(1, correction / a);
        float yaw = (float) Math.toDegrees(reverse ? Math.atan2(x, -z) : Math.atan2(-x, z));
        boolean sprint = allowSprint && !reverse && throttle == 1
                && distance > Math.max(3, speed * (lead + 2) + 2 * a);
        return new Horizontal(yaw, reverse ? -throttle : throttle, sprint);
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
