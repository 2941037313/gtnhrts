package com.gtnhrts.rts.automation.storage.recovery;

import com.gtnhrts.rts.automation.interact.diag.*;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import java.util.*;

/** Pure mapper of read-only recovery failures to P048 facts/reports; never emits a window click. */
public final class RecoveryEvidenceMapper {
    public InteractionDiagFacts toDiagFacts(String intentId, TransferRecoveryReadOutcome outcome, long observedAtTick) {
        Objects.requireNonNull(intentId, "intentId"); Objects.requireNonNull(outcome, "outcome");
        if (intentId.isBlank() || observedAtTick < 0L) throw new IllegalArgumentException("mapping arguments");
        if (outcome.status() == TransferRecoveryReadStatus.READ) throw new IllegalArgumentException("READ is not a failure");
        String session = outcome.sessionId().isBlank() ? intentId : outcome.sessionId();
        if (session.length() > 128 || session.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("session");
        LinkedHashMap<String,String> extra = new LinkedHashMap<>();
        extra.put("stage", "reopen");
        extra.put("code", outcome.status().name().toLowerCase(Locale.ROOT));
        Observation observed = new Observation(observedAtTick, 0L, "recovery-read", Confidence.OBSERVED);
        try {
            // Let P048 derive its natural code from valid evidence; recovery never invents a window fact.
            InteractionDiagFacts probe = new InteractionDiagFacts(session, intentId, InteractionDiagPhase.OPEN, null,
                    outcome.evidence(), null, null, observed, null, observedAtTick, extra);
            String natural = InteractionDiagFactory.classify(probe);
            return new InteractionDiagFacts(session, intentId, InteractionDiagPhase.OPEN, natural, outcome.evidence(),
                    null, null, observed, null, observedAtTick, extra);
        } catch (RuntimeException unusableEvidence) {
            // Evidence that P048 cannot classify is omitted; a generic WINDOW_NOT_CONFIRMED is still recorded.
            return new InteractionDiagFacts(session, intentId, InteractionDiagPhase.OPEN, InteractionDiagCodes.WINDOW_NOT_CONFIRMED,
                    null, null, null, observed, null, observedAtTick, Map.of("stage", "reopen"));
        }
    }
    public InteractionDiagReport toDiagnosticReport(InteractionDiagRecorder recorder, String intentId,
            TransferRecoveryReadOutcome outcome, long observedAtTick) {
        Objects.requireNonNull(recorder, "recorder");
        return recorder.record(toDiagFacts(intentId, outcome, observedAtTick));
    }
    /** Maps concrete P048 reason classes; recovery RES codes remain in coordinator diagnosticCodes. */
    public String toInteractionReason(TransferRecoveryReadOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        // P048 deterministic natural classification for absent window evidence is WINDOW_NOT_CONFIRMED.
        if (outcome.evidence() == null) return InteractionDiagCodes.WINDOW_NOT_CONFIRMED;
        if (outcome.reasonCode() != null && outcome.reasonCode().startsWith("RTS-INT-")
                && InteractionDiagCodes.isKnown(outcome.reasonCode())) return outcome.reasonCode();
        return switch (outcome.status()) {
            case WRONG_WINDOW -> InteractionDiagCodes.WRONG_WINDOW;
            case WINDOW_LOST -> InteractionDiagCodes.WINDOW_LOST;
            case TIMEOUT -> InteractionDiagCodes.SNAPSHOT_STALE;
            case UNSUPPORTED -> InteractionDiagCodes.UNSUPPORTED;
            case OPEN_FAILED -> InteractionDiagCodes.WINDOW_NOT_CONFIRMED;
            case PENDING, READ -> InteractionDiagCodes.WINDOW_NOT_CONFIRMED;
        };
    }
    public String toRecoveryDiagnosticCode(TransferRecoveryReadStatus status) {
        Objects.requireNonNull(status, "status");
        return switch (status) {
            case WRONG_WINDOW -> "RTS-RES-005";
            case WINDOW_LOST, TIMEOUT, OPEN_FAILED -> "RTS-RES-001";
            case UNSUPPORTED -> "RTS-RES-015";
            case PENDING, READ -> "RTS-RES-001";
        };
    }
}
