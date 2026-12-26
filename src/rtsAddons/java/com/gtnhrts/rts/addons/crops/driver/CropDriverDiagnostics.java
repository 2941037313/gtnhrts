package com.gtnhrts.rts.addons.crops.driver;

import com.gtnhrts.rts.api.core.TaskFailure;
import java.util.Map;
import java.util.Objects;

/** Stable 201–208 crop-driver diagnostic table; no coordinates/seed values/chat/log payloads. */
public final class CropDriverDiagnostics {
    public static final int PARAMS = 201;
    public static final int PLAN_INFEASIBLE = 202;
    public static final int BUDGET_OR_STALL = 203;
    public static final int REPLAN_BUDGET = 204;
    public static final int FIELD_OR_PARENT_CONFLICT = 205;
    public static final int DATA_CORRUPT = 206;
    public static final int PROTECTED_SOURCE = 207;
    public static final int STOCK_MISMATCH = 208;
    public static final String MESSAGE_PREFIX = "rts.crops.driver.diag.";

    public record Diagnostic(int code, String messageKey, String detail) {
        public Diagnostic {
            if (code < 201 || code > 208) throw new IllegalArgumentException("diagnostic code must be 201..208");
            Objects.requireNonNull(messageKey, "messageKey");
            Objects.requireNonNull(detail, "detail");
            if (!messageKey.equals(keyFor(code)) || detail.isBlank() || detail.length() > 128
                    || !detail.matches("[A-Za-z0-9_.:-]+")) {
                throw new IllegalArgumentException("invalid diagnostic");
            }
        }

        public Map<String, String> args() {
            return Map.of("code", Integer.toString(code), "detail", detail);
        }
    }

    private CropDriverDiagnostics() {
    }

    public static String keyFor(int code) {
        if (code < 201 || code > 208) throw new IllegalArgumentException("diagnostic code must be 201..208");
        return MESSAGE_PREFIX + code;
    }

    public static Diagnostic of(int code, String detail) {
        return new Diagnostic(code, keyFor(code), detail);
    }

    public static TaskFailure failure(int code, String detail) {
        Diagnostic diagnostic = of(code, detail);
        return new TaskFailure("RTS-CORE-001", diagnostic.messageKey(), diagnostic.args(), true);
    }
}
