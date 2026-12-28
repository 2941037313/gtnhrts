package com.gtnhrts.rts.autocore.production.diag;

import java.util.ArrayList;
import java.util.List;

/** Explicit link checks. Missing links stay missing and mark evidence incomplete (RTS-EXEC-008). */
public record EvidenceChain(boolean complete, List<String> missingLinks, FailureEvidence evidence) {
    public EvidenceChain {
        missingLinks = List.copyOf(missingLinks);
        if (evidence == null) throw new IllegalArgumentException("evidence");
    }
    public static EvidenceChain check(FailureEvidence e) {
        List<String> missing = new ArrayList<>();
        if (e.orderId().isBlank()) missing.add("order");
        boolean orderLevel = e.category() == FailureClassifier.Category.AE2
                || e.category() == FailureClassifier.Category.LP
                || e.category() == FailureClassifier.Category.RECOVERY_CANCEL
                || e.category() == FailureClassifier.Category.BUDGET_EXHAUSTED;
        if (!orderLevel && (e.stageIndex() < 0 || e.stageId().isBlank())) missing.add("stage");
        if (e.code().isBlank()) missing.add("code");
        if (e.evidenceRef().isBlank()) missing.add("evidenceRef");
        if (e.tick() < 0) missing.add("tick");
        if (missing.isEmpty()) return new EvidenceChain(true, List.of(), e);
        FailureEvidence incomplete = new FailureEvidence(e.orderId(), e.stageIndex(), e.stageId(), "", "", "",
                e.action(), "RTS-EXEC-008", FailureClassifier.Category.EVIDENCE_INCOMPLETE, e.evidenceRef(), e.tick(),
                "evidenceIncomplete", e.dedupeKey());
        return new EvidenceChain(false, missing, incomplete);
    }
}
