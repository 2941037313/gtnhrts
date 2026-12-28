package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.api.core.TaskFailure;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Stable append-only driver diagnostics; details are bounded tokens and never raw exceptions. */
public final class BeeDriverDiagnostics {
    public static final String PARAMS_INVALID = "RTS-BEES-201";
    public static final String HIVE_UNAVAILABLE = "RTS-BEES-202";
    public static final String SOURCE_MISSING = "RTS-BEES-203";
    public static final String NO_ROUTE = "RTS-BEES-204";
    public static final String WAIT_EXHAUSTED = "RTS-BEES-205";
    public static final String COLLECT_FAILED = "RTS-BEES-206";
    public static final String LAST_SOURCE_PROTECTED = "RTS-BEES-207";
    public static final String FIELD_CONFLICT = "RTS-BEES-208";
    public static final String RESUMED_UNCERTAIN = "RTS-BEES-209";
    public static final String RECORD_INVALID = "RTS-BEES-210";
    private static final Pattern DETAIL = Pattern.compile("[A-Za-z0-9_.:-]{1,96}");
    private static final Map<String, String> KEYS = Map.of(
            PARAMS_INVALID, "rts.bees.driver.diag.params",
            HIVE_UNAVAILABLE, "rts.bees.driver.diag.hiveUnavailable",
            SOURCE_MISSING, "rts.bees.driver.diag.sourceMissing",
            NO_ROUTE, "rts.bees.driver.diag.noRoute",
            WAIT_EXHAUSTED, "rts.bees.driver.diag.waitExhausted",
            COLLECT_FAILED, "rts.bees.driver.diag.collectFailed",
            LAST_SOURCE_PROTECTED, "rts.bees.driver.diag.lastSourceProtected",
            FIELD_CONFLICT, "rts.bees.driver.diag.fieldConflict",
            RESUMED_UNCERTAIN, "rts.bees.driver.diag.resumedUncertain",
            RECORD_INVALID, "rts.bees.driver.diag.recordInvalid");

    public record Diagnostic(String code, String messageKey, String detail) {
        public Diagnostic {
            Objects.requireNonNull(code, "code");
            if (!KEYS.containsKey(code)) throw new IllegalArgumentException("unknown bee driver diagnostic");
            Objects.requireNonNull(detail, "detail");
            if (!DETAIL.matcher(detail).matches()) throw new IllegalArgumentException("diagnostic detail must be a stable token");
            messageKey = Objects.requireNonNull(KEYS.get(code), "messageKey");
        }
    }

    private BeeDriverDiagnostics() { }

    public static String messageKey(String code) {
        String key = KEYS.get(code);
        if (key == null) throw new IllegalArgumentException("unknown bee driver diagnostic");
        return key;
    }

    public static Diagnostic of(String code, String detail) { return new Diagnostic(code, messageKey(code), detail); }

    public static TaskFailure failure(String code, String detail) {
        Diagnostic diagnostic = of(code, detail);
        return new TaskFailure(code, diagnostic.messageKey(), Map.of("detail", diagnostic.detail()), false);
    }

    public static boolean isKnown(String code) { return code != null && KEYS.containsKey(code); }
}
