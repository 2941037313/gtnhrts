package com.gtnhrts.navigation;

/** 每个阶段保持一个玩家 tick，给游戏留出能读到的松键间隔。 */
public final class TakeoffInput {
    public static final int SECOND_PRESS = 3;
    private TakeoffInput() {}

    /** 已经飞行时，7 刻内再次按下跳跃会切回步行。持续上升可以保持按住。 */
    static final class InFlightJump {
        private int pressTick;
        private int heldTick;
        private boolean armed;

        // 启动飞行的双击由起飞阶段控制。交给巡航时，第二次按下仍计入原版的双击窗口。
        boolean launch(int tick, int elapsed, boolean alreadyFlying) {
            boolean down = jumpDown(elapsed, alreadyFlying);
            if (down) {
                if (!armed || tick - heldTick > 1) pressTick = tick;
                armed = true;
                heldTick = tick;
            }
            return down;
        }

        boolean apply(int tick, boolean requested) {
            if (!requested) return false;
            if (armed && tick - heldTick > 1 && tick - pressTick < 8) return false;
            if (!armed || tick - heldTick > 1) pressTick = tick;
            armed = true;
            heldTick = tick;
            return true;
        }
    }

    public static boolean jumpDown(int elapsed, boolean alreadyFlying) {
        return alreadyFlying || elapsed == 1 || elapsed >= SECOND_PRESS;
    }
}
