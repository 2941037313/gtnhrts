package com.gtnhrts.production.scheduling.policy;

/** 熔炉后台自动挂起与烧制结束唤醒策略（纯 Java 零副作用）。 */
public final class FurnaceSuspendPolicy {
    public static final int MIN_SUSPEND_REMAINING_TICKS = 60;
    public static final int IDLE_WAIT_CONFIRM_TICKS = 5;
    public static final int POST_RESUME_GRACE_TICKS = 200;
    public static final int MAX_OVERTIME_VERIFY_TICKS = 60;

    private FurnaceSuspendPolicy() {}

    public static boolean shouldAutoSuspendForFurnace(boolean hasActiveStep,
                                                      boolean hasRunningFurnaceOrSmelter,
                                                      long maxRemainingTicks,
                                                      int idleWaitTicks) {
        return !hasActiveStep && hasRunningFurnaceOrSmelter
                && maxRemainingTicks >= MIN_SUSPEND_REMAINING_TICKS
                && idleWaitTicks >= IDLE_WAIT_CONFIRM_TICKS;
    }

    public static boolean shouldAutoSuspendSession(boolean hasActiveStep,
                                                   boolean hasRunningFurnaceOrSmelter,
                                                   long maxRemainingTicks,
                                                   int idleWaitTicks,
                                                   boolean watchLockedAutomation,
                                                   int postResumeGraceTicks) {
        if (watchLockedAutomation || postResumeGraceTicks > 0) {
            return false;
        }
        return shouldAutoSuspendForFurnace(hasActiveStep, hasRunningFurnaceOrSmelter, maxRemainingTicks, idleWaitTicks);
    }

    public static boolean isCookingComplete(boolean hasAnyStillWorking) {
        return !hasAnyStillWorking;
    }

    public static boolean shouldAutoResumeSuspendedFurnace(boolean userPaused,
                                                           boolean furnaceSuspended,
                                                           boolean anyStillWorking,
                                                           long maxRemainingTicks,
                                                           int overtimeSuspendedTicks) {
        if (userPaused || !furnaceSuspended) {
            return false;
        }
        if (isCookingComplete(anyStillWorking)) {
            return true;
        }
        return maxRemainingTicks <= 0L && overtimeSuspendedTicks >= MAX_OVERTIME_VERIFY_TICKS;
    }
}
