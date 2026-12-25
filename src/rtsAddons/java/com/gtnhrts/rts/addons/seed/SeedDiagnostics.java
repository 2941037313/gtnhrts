package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * P010 diagnostic facade for the seed module. Only whitelisted non-secret fields are emitted;
 * exception text, raw input, seeds, coordinates and candidates never reach the sink. Sink
 * failures are swallowed so diagnostics cannot break a session or write path.
 */
public final class SeedDiagnostics {

    public static final String MODULE_ID = "seed";
    public static final String CODE_INPUT_INVALID = "SEED.INPUT.INVALID";
    public static final String CODE_MODEL_UNAVAILABLE = "SEED.MODEL.UNAVAILABLE";
    public static final String CODE_BUDGET_EXCEEDED = "SEED.BUDGET_EXCEEDED";
    public static final String CODE_SESSION_INVALID = "SEED.SESSION.INVALID";
    public static final String CODE_REQUEST_INVALID = "SEED.REQUEST.INVALID";
    public static final String CODE_WRITE_FAILED = "SEED.WRITE.FAILED";
    public static final String CODE_CANDIDATE_INVALID = "SEED.CANDIDATE.INVALID";
    public static final String CODE_VALIDATION_UNAVAILABLE = "SEED.VALIDATION.UNAVAILABLE";
    public static final String CODE_OBSERVATION_UNAVAILABLE = "SEED.OBSERVATION.UNAVAILABLE";

    public static final String KEY_INPUT_INVALID = "rts.seed.diag.inputInvalid";
    public static final String KEY_MODEL_UNAVAILABLE = "rts.seed.diag.modelUnavailable";
    public static final String KEY_BUDGET_EXCEEDED = "rts.seed.diag.budgetExceeded";
    public static final String KEY_SESSION_INVALID = "rts.seed.diag.sessionInvalid";
    public static final String KEY_REQUEST_INVALID = "rts.seed.diag.requestInvalid";
    public static final String KEY_WRITE_FAILED = "rts.seed.diag.writeFailed";
    public static final String KEY_CANDIDATE_INVALID = "rts.seed.diag.candidateInvalid";
    public static final String KEY_VALIDATION_UNAVAILABLE = "rts.seed.diag.validationUnavailable";
    public static final String KEY_OBSERVATION_UNAVAILABLE = "rts.seed.diag.observationUnavailable";

    private final DiagnosticSink sink;
    private final AtomicLong sequence = new AtomicLong();

    public SeedDiagnostics(DiagnosticSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    /**
     * Emits one deterministic-clock event. The reason code and session/operation ids are shape
     * checked rather than echoed if malformed; fields pass through the privacy whitelist.
     */
    public void emit(String reasonCode, Severity severity, String sessionId, String operationId,
            Map<String, String> fields) {
        Objects.requireNonNull(severity, "severity");
        if (reasonCode == null || !reasonCode.matches("SEED\\.[A-Z][A-Z0-9_.]{0,63}")) {
            throw new IllegalArgumentException("invalid seed diagnostic reason");
        }
        LinkedHashMap<String, String> requested = new LinkedHashMap<>();
        if (fields != null) {
            requested.putAll(fields);
        }
        requested.put("reason", reasonCode);
        Map<String, String> safeFields = SeedPrivacy.safeDiagnosticFields(requested);
        String safeSession = safeSessionId(sessionId);
        String safeOperation = operationId != null && operationId.matches("[A-Za-z][A-Za-z0-9_.-]{0,31}")
                ? operationId : "seed";
        DiagnosticEvent event = new DiagnosticEvent(sequence.incrementAndGet(), 0L, MODULE_ID, reasonCode,
                severity, safeOperation, safeSession, safeFields, null, null);
        try {
            sink.emit(event);
        } catch (RuntimeException ignored) {
            // Diagnostics are best-effort and must not surface exception text or disrupt the caller.
        }
    }

    private static String safeSessionId(String sessionId) {
        return sessionId != null && sessionId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                ? sessionId : "none";
    }
}
