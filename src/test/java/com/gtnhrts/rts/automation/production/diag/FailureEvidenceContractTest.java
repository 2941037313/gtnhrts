package com.gtnhrts.rts.automation.production.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.autocore.production.diag.*;
import com.gtnhrts.rts.api.plan.*;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class FailureEvidenceContractTest {
    @Test void diagnosticEvidenceIsDistinctFromP057TypedEvidence() {
        assertNotEquals(FailureEvidence.class, com.gtnhrts.rts.autocore.plan.core.FailureEvidence.class);
        assertEquals("com.gtnhrts.rts.autocore.production.diag", FailureEvidence.class.getPackageName());
        assertEquals("com.gtnhrts.rts.autocore.plan.core", com.gtnhrts.rts.autocore.plan.core.FailureEvidence.class.getPackageName());
    }
    @Test void incompleteChainIsExplicitAndNeverGuessesStationOrQuantity() {
        FailureEvidence broken = FailureEvidence.of("", 0, "", "", "", "", "LOAD", "RTS-EXEC-003", "", -1L, "");
        EvidenceChain chain = EvidenceChain.check(broken);
        assertFalse(chain.complete());
        assertTrue(chain.missingLinks().contains("order"));
        assertTrue(chain.missingLinks().contains("evidenceRef"));
        assertTrue(chain.missingLinks().contains("tick"));
        assertEquals("RTS-EXEC-008", chain.evidence().code());
        assertEquals(FailureClassifier.Category.EVIDENCE_INCOMPLETE, chain.evidence().category());
        assertEquals("", chain.evidence().stationId());
        assertEquals("", chain.evidence().machineRunId());
        assertEquals("", chain.evidence().receiptId());
    }
    @Test void cancelProjectionListsEveryFieldSeparatelyWithoutFailureOrCleanup() {
        CancelReport report = new CancelReport(List.of("released-a"), List.of("receipt-unknown"), List.of("machine-left"),
                List.of("ae2:req-a", "lp:order-a"), true);
        CancelReportProjector.Projection p = CancelReportProjector.project("order-a", report, 20L);
        assertFalse(p.failed());
        assertEquals(report, p.report());
        assertEquals(4, p.evidence().size());
        assertTrue(p.evidence().stream().anyMatch(e -> e.code().equals("RTS-EXEC-008")));
        assertTrue(p.evidence().stream().anyMatch(e -> e.code().equals("RTS-EXEC-028") && e.state().equals("MACHINE_LEFTOVER")));
        assertTrue(p.evidence().stream().anyMatch(e -> e.code().equals("RTS-EXEC-017") && e.evidenceRef().equals("ae2:req-a")));
        assertTrue(p.evidence().stream().anyMatch(e -> e.code().equals("RTS-EXEC-023") && e.evidenceRef().equals("lp:order-a")));
        assertTrue(p.evidence().stream().noneMatch(e -> e.category() == FailureClassifier.Category.MATERIAL_SHORTAGE));
    }
    @Test void collectorKeepsOriginalCodesAndDropsOldGenerationThroughStructuredInputs() {
        Receipt r = new Receipt("r1", ReceiptKind.COLLECT, "key", 5, 0, ReceiptStatus.UNCONFIRMED, "src", 3L, "e");
        StageRun stage = new StageRun(0, "stage-0", 1, StageState.COLLECTING, Optional.empty(), Optional.empty(),
                Optional.empty(), List.of(r, r), 0);
        ProductionDiagnosticCollector.Facts facts = new ProductionDiagnosticCollector.Facts("o", 1, 3L, PlanStatus.READY,
                List.of(stage), List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(), false, false);
        List<FailureEvidence> ev = new ProductionDiagnosticCollector().collect(facts).evidence();
        assertEquals(1, ev.size()); assertEquals("RTS-EXEC-008", ev.get(0).code());
        assertFalse(StageDiff.accepts(0, 1));
        assertTrue(StageDiff.accepts(1, 1));
    }
}
