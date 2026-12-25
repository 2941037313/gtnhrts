package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.exploration.SurveyStore;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Single-thread-only local seed-tool facade for trusted assembly/UI code. It owns at most one
 * active seed session (therefore at most one per scope/dimension), never creates a session by
 * itself, never starts work in the background and clears the seed/candidates on close,
 * replacement/adoption or module disable. It has no command, chat, HTTP or persistence entry.
 */
public final class SeedToolService {

    /** Read-only survey snapshot source used by inference/validation; never used to write. */
    @FunctionalInterface
    public interface ObservationReader {
        SurveySnapshot read(ScopeId scope, int dimension, ScanScope box);
    }

    private final SeedModelRegistry registry;
    private final SeedPredictor predictor;
    private final PredictionWritePort writePort;
    private final ObservationReader reader;
    private final SeedDiagnostics diagnostics;
    private final SeedInference inference = new SeedInference();
    private final PredictionValidator validator = new PredictionValidator();
    private SeedSession active;
    private String lastReason;
    private SeedPredictionBatch lastBatch;
    private SeedPredictionRequest lastBatchRequest;

    /** Real P117 wiring: predicts through the atomic write port and reads via SurveyStore. */
    public SeedToolService(SeedModelRegistry registry, SurveyStore survey, SeedDiagnostics diagnostics) {
        this(registry, PredictionWritePort.survey(Objects.requireNonNull(survey, "survey")), diagnostics,
                survey::snapshot);
    }

    /** Injectable form for tests/local assembly with separate read and write seams. */
    public SeedToolService(SeedModelRegistry registry, PredictionWritePort writePort,
            SeedDiagnostics diagnostics, ObservationReader reader) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.writePort = Objects.requireNonNull(writePort, "writePort");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.predictor = new SeedPredictor(registry);
    }

    /** Whether a seed is currently held in memory for this service. */
    public synchronized boolean hasActiveSession() {
        return active != null && active.isActive();
    }

    public synchronized Optional<SeedSessionId> sessionId() {
        return active == null ? Optional.empty() : Optional.of(active.id());
    }

    /** Active session handle exposing only opaque id/scope/dimension, never the seed value. */
    public synchronized Optional<SeedSession> activeSession() {
        return Optional.ofNullable(active);
    }

    /** Stable reason code of the most recent failed/denied operation, if any. */
    public synchronized Optional<String> lastReason() {
        return Optional.ofNullable(lastReason);
    }

    /**
     * Explicitly enters a seed. Any previous session/candidates are invalidated first.
     * Invalid input leaves no active session and emits SEED.INPUT.INVALID without echoing input.
     */
    public synchronized boolean open(String raw, ScopeId scope, int dimension) {
        invalidateActive();
        Optional<SeedInput> parsed = SeedParser.parse(raw);
        if (parsed.isEmpty()) {
            fail(SeedDiagnostics.CODE_INPUT_INVALID, Severity.WARN, null, "open", Map.of());
            return false;
        }
        if (scope == null || (scope.kind() != ScopeKind.SOLO && scope.kind() != ScopeKind.MULTIPLAYER)) {
            fail(SeedDiagnostics.CODE_REQUEST_INVALID, Severity.WARN, null, "open", Map.of());
            return false;
        }
        active = new SeedSession(SeedSessionId.random(), parsed.get(), scope, dimension);
        lastReason = null;
        return true;
    }

    /** Clears the private seed reference and all candidates. No storage is touched. */
    public synchronized boolean close() {
        if (active == null) {
            return false;
        }
        invalidateActive();
        lastReason = null;
        return true;
    }

    /**
     * Explicitly selects a previously returned candidate id as the new active seed. Unknown or
     * stale ids are rejected without changing the current session. Candidates are one-shot:
     * successful adoption invalidates the old session (and with it every old candidate id).
     */
    public synchronized boolean adopt(String candidateId) {
        if (active == null || !active.isActive()) {
            fail(SeedDiagnostics.CODE_SESSION_INVALID, Severity.WARN, null, "adopt", Map.of());
            return false;
        }
        Optional<SeedInput> chosen = active.candidateInput(candidateId);
        if (chosen.isEmpty()) {
            fail(SeedDiagnostics.CODE_CANDIDATE_INVALID, Severity.WARN, active.id(), "adopt", Map.of());
            return false;
        }
        ScopeId scope = active.scope();
        int dimension = active.dimension();
        SeedInput nextSeed = chosen.get();
        active.invalidate();
        active = new SeedSession(SeedSessionId.random(), nextSeed, scope, dimension);
        clearBatchCache();
        lastReason = null;
        return true;
    }

    /**
     * Runs verified prediction, enforces budgets before model invocation, writes PREDICTED
     * records atomically through P117 and returns the batch only after that write succeeds.
     */
    public synchronized Optional<SeedPredictionBatch> predict(SeedPredictionRequest request) {
        if (active == null || !active.isActive()) {
            fail(SeedDiagnostics.CODE_SESSION_INVALID, Severity.WARN, null, "predict", Map.of());
            return Optional.empty();
        }
        if (request == null) {
            fail(SeedDiagnostics.CODE_REQUEST_INVALID, Severity.WARN, active.id(), "predict", Map.of());
            return Optional.empty();
        }
        if (lastBatch != null && request.equals(lastBatchRequest)) {
            lastReason = null;
            return Optional.of(lastBatch);
        }
        SeedPredictionBatch batch;
        try {
            batch = predictor.predict(active, request);
        } catch (SeedPredictor.Failure failure) {
            fail(failure.reasonCode(), Severity.WARN, active.id(), "predict",
                    fields(request, failure.count(), failure.limit()));
            return Optional.empty();
        } catch (RuntimeException modelFailure) {
            fail(SeedDiagnostics.CODE_MODEL_UNAVAILABLE, Severity.ERROR, active.id(), "predict",
                    fields(request, -1, -1));
            return Optional.empty();
        }
        try {
            writePort.writeBatch(active.scope(), batch);
        } catch (RuntimeException writeFailure) {
            fail(SeedDiagnostics.CODE_WRITE_FAILED, Severity.ERROR, active.id(), "predict",
                    fields(request, batch.records().size(), -1));
            return Optional.empty();
        }
        lastReason = null;
        lastBatch = batch;
        lastBatchRequest = request;
        return Optional.of(batch);
    }

    /**
     * Bounded inference against current P117 observations read through the read seam. Every run
     * replaces candidate ids; no result is persisted and adopting remains an explicit call.
     */
    public synchronized SeedInferenceResult infer(SeedInferenceRequest request) {
        if (active == null || !active.isActive()) {
            fail(SeedDiagnostics.CODE_SESSION_INVALID, Severity.WARN, null, "infer", Map.of());
            return SeedInferenceResult.failed(SeedInferenceResult.Status.MODEL_UNAVAILABLE, 0, 0);
        }
        if (request == null || request.dimension() != active.dimension()) {
            fail(SeedDiagnostics.CODE_REQUEST_INVALID, Severity.WARN, active.id(), "infer", Map.of());
            return SeedInferenceResult.failed(SeedInferenceResult.Status.MODEL_UNAVAILABLE, 0, 0);
        }
        SurveySnapshot snapshot;
        try {
            snapshot = reader.read(active.scope(), request.dimension(), request.box());
        } catch (RuntimeException readFailure) {
            fail(SeedDiagnostics.CODE_OBSERVATION_UNAVAILABLE, Severity.ERROR, active.id(), "infer",
                    fields(request));
            return SeedInferenceResult.failed(SeedInferenceResult.Status.MODEL_UNAVAILABLE, 0, 0);
        }
        if (snapshot == null || !snapshot.scope().equals(active.scopeKey())
                || snapshot.dimension() != request.dimension()) {
            fail(SeedDiagnostics.CODE_OBSERVATION_UNAVAILABLE, Severity.ERROR, active.id(), "infer",
                    fields(request));
            return SeedInferenceResult.failed(SeedInferenceResult.Status.MODEL_UNAVAILABLE, 0, 0);
        }
        SeedInference.Draft draft = inference.inferDraft(registry, request, snapshot.deposits());
        active.replaceCandidates(draft.candidateInputs());
        SeedInferenceResult result = draft.result();
        if (result.status() == SeedInferenceResult.Status.BUDGET_EXCEEDED) {
            fail(SeedDiagnostics.CODE_BUDGET_EXCEEDED, Severity.WARN, active.id(), "infer",
                    fields(request));
        } else if (result.status() == SeedInferenceResult.Status.MODEL_UNAVAILABLE) {
            fail(SeedDiagnostics.CODE_MODEL_UNAVAILABLE, Severity.WARN, active.id(), "infer",
                    fields(request));
        } else {
            lastReason = null;
        }
        return result;
    }

    /**
     * Read-only validation of the requested verified model's predictions for this active
     * session's scope/dimension. A MISS is possible only under complete scan coverage; missing
     * P117 observations produce an explicit unavailable report, never fabricated PENDING rows.
     */
    public synchronized PredictionValidationReport validate(SeedPredictionRequest request) {
        if (active == null || !active.isActive()) {
            fail(SeedDiagnostics.CODE_SESSION_INVALID, Severity.WARN, null, "validate", Map.of());
            if (request == null) {
                throw new IllegalArgumentException(SeedDiagnostics.CODE_REQUEST_INVALID);
            }
            return PredictionValidationReport.unavailable(request.scopeKey(), request.dimension(),
                    request.box(), request.modelId(), request.modelVersion(),
                    SeedDiagnostics.CODE_SESSION_INVALID);
        }
        if (request == null) {
            fail(SeedDiagnostics.CODE_REQUEST_INVALID, Severity.WARN, active.id(), "validate", Map.of());
            throw new IllegalArgumentException(SeedDiagnostics.CODE_REQUEST_INVALID);
        }
        if (!request.sessionId().equals(active.id()) || !request.scopeKey().equals(active.scopeKey())
                || request.dimension() != active.dimension()) {
            fail(SeedDiagnostics.CODE_REQUEST_INVALID, Severity.WARN, active.id(), "validate",
                    fields(request));
            return PredictionValidationReport.unavailable(request.scopeKey(), request.dimension(),
                    request.box(), request.modelId(), request.modelVersion(),
                    SeedDiagnostics.CODE_REQUEST_INVALID);
        }
        SurveySnapshot snapshot;
        try {
            snapshot = reader.read(active.scope(), request.dimension(), request.box());
        } catch (RuntimeException readFailure) {
            fail(SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE, Severity.ERROR, active.id(), "validate",
                    fields(request));
            return PredictionValidationReport.unavailable(request.scopeKey(), request.dimension(),
                    request.box(), request.modelId(), request.modelVersion(),
                    SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE);
        }
        if (snapshot == null || !snapshot.scope().equals(active.scopeKey())
                || snapshot.dimension() != request.dimension()) {
            fail(SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE, Severity.ERROR, active.id(), "validate",
                    fields(request));
            return PredictionValidationReport.unavailable(request.scopeKey(), request.dimension(),
                    request.box(), request.modelId(), request.modelVersion(),
                    SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE);
        }
        try {
            PredictionValidationReport report = validator.validate(snapshot, request);
            lastReason = null;
            return report;
        } catch (RuntimeException validationFailure) {
            fail(SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE, Severity.ERROR, active.id(), "validate",
                    fields(request));
            return PredictionValidationReport.unavailable(request.scopeKey(), request.dimension(),
                    request.box(), request.modelId(), request.modelVersion(),
                    SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE);
        }
    }

    /** Used by SeedModule.disable/unload: closes the session without any automatic re-open. */
    synchronized void disable() {
        close();
    }

    private void invalidateActive() {
        if (active != null) {
            active.invalidate();
            active = null;
        }
        clearBatchCache();
    }

    private void clearBatchCache() {
        lastBatch = null;
        lastBatchRequest = null;
    }

    private void fail(String reasonCode, Severity severity, SeedSessionId sessionId, String operation,
            Map<String, String> fields) {
        lastReason = reasonCode;
        diagnostics.emit(reasonCode, severity, sessionId == null ? null : sessionId.value(), operation, fields);
    }

    private static Map<String, String> fields(SeedPredictionRequest request, long count, long limit) {
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("modelId", request.modelId());
        fields.put("modelVersion", request.modelVersion());
        fields.put("dimension", Integer.toString(request.dimension()));
        if (count >= 0) {
            fields.put("count", Long.toString(Math.min(count, Integer.MAX_VALUE)));
        }
        if (limit >= 0) {
            fields.put("limit", Long.toString(Math.min(limit, Integer.MAX_VALUE)));
        }
        return fields;
    }

    private static Map<String, String> fields(SeedPredictionRequest request) {
        return fields(request, -1L, -1L);
    }

    private static Map<String, String> fields(SeedInferenceRequest request) {
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("modelId", request.modelId());
        fields.put("modelVersion", request.modelVersion());
        fields.put("dimension", Integer.toString(request.dimension()));
        fields.put("limit", Integer.toString(request.maxCandidates()));
        return fields;
    }
}
