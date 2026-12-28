package com.gtnhrts.rts.automation.production.diag;

import com.gtnhrts.rts.autocore.production.diag.*;
import com.gtnhrts.rts.api.plan.*;
import java.util.ArrayList;
import java.util.List;

/** Pure read-only projection of host-injected immutable facts; never reads world/store or acts. */
public final class ProductionDiagnosticCollector {
    public record Facts(String orderId, int planGeneration, long tick, PlanStatus planStatus,
            List<StageRun> stages, List<Receipt> extraReceipts, List<PlanDiagnostic> planDiagnostics,
            List<ShortageProof> shortageProofs, CancelReport cancelReport, List<PortClaim> portClaims,
            List<Ae2Request> ae2Requests, List<LpOrder> lpOrders, boolean terminalExhausted,
            boolean failuresAuthoritative) {
        public Facts {
            orderId = orderId == null ? "" : orderId;
            stages = List.copyOf(stages == null ? List.of() : stages);
            extraReceipts = List.copyOf(extraReceipts == null ? List.of() : extraReceipts);
            planDiagnostics = List.copyOf(planDiagnostics == null ? List.of() : planDiagnostics);
            shortageProofs = List.copyOf(shortageProofs == null ? List.of() : shortageProofs);
            portClaims = List.copyOf(portClaims == null ? List.of() : portClaims);
            ae2Requests = List.copyOf(ae2Requests == null ? List.of() : ae2Requests);
            lpOrders = List.copyOf(lpOrders == null ? List.of() : lpOrders);
            if (planGeneration < 0 || tick < 0) throw new IllegalArgumentException("generation/tick");
        }
    }
    public record Report(String orderId, int planGeneration, long tick, List<FailureEvidence> evidence,
            List<EvidenceChain> chains) {
        public List<FailureEvidence> incomplete() {
            return evidence.stream().filter(e -> e.category() == FailureClassifier.Category.EVIDENCE_INCOMPLETE).toList();
        }
    }
    public Report collect(Facts facts) {
        if (facts == null) throw new IllegalArgumentException("facts");
        List<FailureEvidence> rows = new ArrayList<>();
        for (int i = 0; i < facts.stages().size(); i++) {
            StageRun stage = facts.stages().get(i);
            rows.addAll(ReceiptEvidenceReader.read(facts.orderId(), i, stage, facts.tick()));
        }
        for (Receipt receipt : facts.extraReceipts()) {
            if (receipt.status() == ReceiptStatus.CONFIRMED) continue;
            rows.add(ReceiptEvidenceReader.read(facts.orderId(), -1, "", "", "", receipt, facts.tick()));
        }
        rows.addAll(PlanGapProjector.project(facts.orderId(), -1, "", facts.planStatus(), facts.planDiagnostics(),
                facts.shortageProofs(), facts.terminalExhausted(), facts.failuresAuthoritative(), facts.tick()));
        CancelReportProjector.Projection cancel = CancelReportProjector.project(facts.orderId(), facts.cancelReport(), facts.tick());
        rows.addAll(cancel.evidence());
        for (Ae2Request req : facts.ae2Requests()) {
            String code = switch (req.state()) {
                case CONFIRMED -> "";
                case PERMISSION_DENIED -> "RTS-EXEC-018";
                case STORAGE_UNAVAILABLE -> "RTS-EXEC-019";
                case WINDOW_INTERRUPTED -> "RTS-EXEC-020";
                case TIMEOUT -> "RTS-EXEC-021";
                case FAILED -> "RTS-EXEC-017";
                default -> "RTS-EXEC-008";
            };
            if (!code.isEmpty()) rows.add(FailureEvidence.of(facts.orderId(), -1, req.stageId(), "", "", "",
                    "AE2", code, req.requestId(), facts.tick(), req.state().name()));
        }
        for (LpOrder order : facts.lpOrders()) {
            String code = switch (order.state()) {
                case FULFILLED -> "";
                case TIMEOUT -> "RTS-EXEC-022";
                case STALE -> "RTS-EXEC-021";
                default -> "RTS-EXEC-023";
            };
            if (!code.isEmpty()) rows.add(FailureEvidence.of(facts.orderId(), -1, "", "", "", "",
                    "LP", code, order.orderId(), facts.tick(), order.state().name()));
        }
        List<FailureEvidence> normalized = EvidenceOrder.normalize(rows);
        List<EvidenceChain> chains = new ArrayList<>();
        List<FailureEvidence> chained = new ArrayList<>();
        for (FailureEvidence row : normalized) {
            EvidenceChain chain = EvidenceChain.check(row);
            chains.add(chain); chained.add(chain.evidence());
        }
        return new Report(facts.orderId(), facts.planGeneration(), facts.tick(), List.copyOf(chained), List.copyOf(chains));
    }
}
