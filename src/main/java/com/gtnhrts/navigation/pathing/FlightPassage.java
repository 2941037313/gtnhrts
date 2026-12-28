package com.gtnhrts.navigation.pathing;

/**
 * 上下均为 GT 管线的水平通道。接触伤害按整格触发，不能以细管的碰撞箱判定净空。
 * floor 是下排上表面，ceiling 是上排下表面。只允许在入口外完成高度调整。
 */
record FlightPassage(int floor, int ceiling) {
    enum Entry { ALIGN, READY, DETOUR }

    // 给方块边界和浮点舍入留余量，站立玩家通过 2 格净空时有效高度窗口约为 0.15 格。
    private static final double MARGIN = .025;

    static boolean hasRoom(int gap, double height) { return height + 2 * MARGIN <= gap; }

    boolean tight() { return ceiling - floor == 2; }
    double middle(double height) { return (floor + ceiling - height) / 2; }

    private boolean fits(double feet, double height) {
        return feet >= floor + MARGIN && feet + height <= ceiling - MARGIN;
    }

    /** 悬停背包松键后的第一刻仍可能按上一刻的输入移动，提前松键观察实际停靠高度。 */
    boolean releaseHover(double feet, double height, double measured) {
        return fits(feet, height) || fits(feet + measured, height);
    }

    /** 已对准后仍须每刻复查，尤其是正接近入口时的高度修正和装备切换。 */
    boolean canCoast(double feet, double height, double velocity, double measured,
                     boolean nativeFlight, boolean hover) {
        if (!fits(feet, height)) return false;
        if (nativeFlight) return fits(feet + FlightMotion.nativeDrift(velocity), height);
        return (hover || !tight() && fits(feet + 2 * velocity, height))
                && fits(feet + 2 * measured, height);
    }

    /** 检查整个身体的当前位置和预计轨迹。不能在没有稳定悬停能力时靠反复点喷穿过两格缝隙。 */
    Entry entry(double feet, double height, double velocity, double measured,
                boolean nativeFlight, boolean hover) {
        if (!fits(middle(height), height) || tight() && !nativeFlight && !hover) return Entry.DETOUR;
        if (nativeFlight) {
            // 原版每次上升/下降键的总位移是固定的。最接近中心的一档都放不下时提前改道。
            double rest = feet + FlightMotion.nativeDrift(velocity);
            double step = FlightMotion.NATIVE_LIFT_STEP;
            double nearest = rest + Math.rint((middle(height) - rest) / step) * step;
            if (!fits(nearest, height)) return Entry.DETOUR;
            if (Math.abs(rest - middle(height)) > .2) return Entry.ALIGN;
        }
        // 非原版悬停时 motionY 可能仍包含重力。以实际高度变化确认是否稳住。
        double maxSpeed = tight() ? .02 : .18;
        if (Math.abs(measured) > maxSpeed || !canCoast(feet, height, velocity, measured, nativeFlight, hover)
                || Math.abs(feet - middle(height)) > .3) return Entry.ALIGN;
        return Entry.READY;
    }
}
