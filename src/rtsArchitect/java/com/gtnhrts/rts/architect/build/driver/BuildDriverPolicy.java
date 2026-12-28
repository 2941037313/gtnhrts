package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildDriver;
import com.gtnhrts.rts.api.build.BuildStep;
import java.util.Objects;

/** Frozen retry/backoff/timeout policy for build steps. */
public final class BuildDriverPolicy {
    public static final int MAX_STEP_RETRIES = BuildDriver.MAX_STEP_RETRIES;
    public static final int STEP_RETRY_BACKOFF_TICKS = BuildDriver.STEP_RETRY_BACKOFF_TICKS;
    public static final int MAX_TIMEOUT_TICKS = 2400;

    private BuildDriverPolicy() { }

    public static int timeoutTicks(BuildStep step) {
        Objects.requireNonNull(step, "step");
        long value = 100L + 20L * Math.max(1, step.cells().size());
        return (int) Math.min(MAX_TIMEOUT_TICKS, value);
    }
}
