package com.gtnhrts.rts.api.build;

/**
 * Runtime driver boundary for an immutable build plan. Drivers execute only through unified
 * instructions and never mutate the plan; pause/cancel stop issuing new actions, and any already
 * delivered demolition is reported for an explicit repair order rather than being replayed or
 * rolled back. Failure retries default to {@link #MAX_STEP_RETRIES} with a
 * {@link #STEP_RETRY_BACKOFF_TICKS} tick backoff before exhausting the step.
 */
public interface BuildDriver {

    /** Maximum automatic retries per step before {@code RTS-BLD-034}. */
    int MAX_STEP_RETRIES = 2;

    /** Tick backoff between retries of the same step. */
    int STEP_RETRY_BACKOFF_TICKS = 20;

    void tick(String planId);

    void pause(String planId);

    void cancel(String planId);
}
