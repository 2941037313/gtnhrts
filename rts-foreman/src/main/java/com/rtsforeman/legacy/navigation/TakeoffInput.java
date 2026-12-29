package com.rtsforeman.legacy.navigation;

/** 每个阶段保持一个玩家 tick，给游戏留出能读到的松键间隔。 */
public final class TakeoffInput {
    public static final int SECOND_PRESS = 3;
    private TakeoffInput() {}

    public static boolean jumpDown(int elapsed, boolean alreadyFlying) {
        return alreadyFlying || elapsed == 1 || elapsed >= SECOND_PRESS;
    }
}
