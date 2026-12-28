package com.gtnhrts.rts.automation.production.diag;

import com.gtnhrts.rts.autocore.production.diag.FailureEvidence;
import com.gtnhrts.rts.autocore.production.diag.FailureClassifier;
import com.gtnhrts.rts.api.plan.*;
import java.util.ArrayList;
import java.util.List;

/** Only references C04 codes/proofs; budget exhaustion is never material shortage. */
public final class PlanGapProjector {
    private PlanGapProjector() { }
    public static List<FailureEvidence> project(String orderId, int stageIndex, String stageId, PlanStatus status,
            List<PlanDiagnostic> diagnostics, List<ShortageProof> proofs, boolean terminalExhausted,
            boolean failuresAuthoritative, long tick) {
        List<FailureEvidence> out = new ArrayList<>();
        if (status == null) return List.of();
        boolean authoritativeProof = status == PlanStatus.NO_SOLUTION && terminalExhausted && failuresAuthoritative
                && proofs != null && !proofs.isEmpty();
        if (status == PlanStatus.BUDGET_EXHAUSTED) {
            out.add(FailureEvidence.of(orderId, stageIndex, stageId, "", "", "", "PLAN", "RTS-EXEC-016",
                    "planStatus:BUDGET_EXHAUSTED", tick, "BUDGET_EXHAUSTED"));
            return List.copyOf(out);
        }
        List<PlanDiagnostic> diags = diagnostics == null ? List.of() : diagnostics;
        if (diags.isEmpty() && status == PlanStatus.NO_SOLUTION) {
            out.add(FailureEvidence.of(orderId, stageIndex, stageId, "", "", "", "PLAN",
                    authoritativeProof ? "RTS-PLAN-003" : "RTS-PLAN-002",
                    authoritativeProof ? "shortageProof:" + proofs.get(0).cause() : "planStatus:NO_SOLUTION", tick,
                    authoritativeProof ? "PROVEN_SHORTAGE" : "NO_SOLUTION_UNPROVEN"));
            return List.copyOf(out);
        }
        for (PlanDiagnostic diag : diags) {
            FailureClassifier.Category category = FailureClassifier.classifyPlanGap(status, diag.code(),
                    authoritativeProof && proofs != null && !proofs.isEmpty() ? proofs.get(0) : null,
                    terminalExhausted, failuresAuthoritative);
            int idx = diag.stageIndex() >= 0 ? diag.stageIndex() : stageIndex;
            out.add(new FailureEvidence(orderId, idx, stageId, "", "", "", "PLAN", diag.code(), category,
                    "plan:" + diag.nodeKey(), tick, diag.severity().name(), ""));
        }
        return List.copyOf(out);
    }
}
