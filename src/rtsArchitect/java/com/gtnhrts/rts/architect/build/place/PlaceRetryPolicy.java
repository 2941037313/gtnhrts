package com.gtnhrts.rts.architect.build.place;

import com.gtnhrts.rts.api.build.BuildDriver;
import java.util.Map;

/** Pure classification/counting only. No sleep/thread/tick; P090 owns the 20-tick backoff. */
public final class PlaceRetryPolicy {
    public enum Decision { NO_RETRY, RETRY_SCHEDULED, EXHAUSTED }
    public record Verdict(Decision decision, int attempts, int nextAttempt, int delayTicks, String errorCode) { }
    public static final int MAX_RETRIES = BuildDriver.MAX_STEP_RETRIES;
    public static final int BACKOFF_TICKS = BuildDriver.STEP_RETRY_BACKOFF_TICKS;
    public static boolean transientEvidence(Map<String,String> evidence, String code) { return evidence != null && "true".equals(evidence.get("retryable")); }
    /** attempts is the 1-based count of the attempt that just failed. */
    public Verdict afterFailure(int attempts, String errorCode, Map<String,String> evidence) {
        if (attempts < 1) throw new IllegalArgumentException("attempts");
        if (!transientEvidence(evidence, errorCode)) return new Verdict(Decision.NO_RETRY, attempts, attempts, 0, errorCode == null ? "" : errorCode);
        if (attempts > MAX_RETRIES) return new Verdict(Decision.EXHAUSTED, attempts, attempts, 0, "RTS-BLD-034");
        return new Verdict(Decision.RETRY_SCHEDULED, attempts, attempts + 1, BACKOFF_TICKS, "RTS-BLD-034");
    }
}
