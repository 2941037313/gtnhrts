package com.gtnhrts.rts.automation.production.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.autocore.production.diag.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ProductionDiagnosticsContractTest {
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    static Receipt receipt(String id, ReceiptStatus status, long tick) {
        return new Receipt(id, ReceiptKind.COLLECT, STONE.canonical(), 5, status == ReceiptStatus.CONFIRMED ? 5 : 0,
                status, "host-ref", tick, "structured");
    }
    @Test void receiptStatusReaderNeverTreatsUnconfirmedPartialOrUnknownAsSuccess() {
        assertEquals("", ReceiptEvidenceReader.codeFor(ReceiptStatus.CONFIRMED));
        assertEquals("RTS-EXEC-008", ReceiptEvidenceReader.codeFor(ReceiptStatus.UNCONFIRMED));
        assertEquals("RTS-EXEC-009", ReceiptEvidenceReader.codeFor(ReceiptStatus.PARTIAL));
        assertEquals("RTS-EXEC-010", ReceiptEvidenceReader.codeFor(ReceiptStatus.STALE));
        assertEquals("RTS-EXEC-025", ReceiptEvidenceReader.codeFor(ReceiptStatus.FAILED));
        FailureEvidence unknown = ReceiptEvidenceReader.read("o", 0, "stage", "st", "run",
                receipt("r1", ReceiptStatus.UNCONFIRMED, 4L), 4L);
        assertEquals(FailureClassifier.Category.RECEIPT_WAIT, unknown.category());
        assertEquals("RTS-EXEC-008", unknown.code());
        assertEquals("UNCONFIRMED", unknown.state());
    }
    @Test void planGapBudgetIsNeverShortageAndOnlyAuthoritativeProofMayBeShortage() {
        PlanDiagnostic budget = new PlanDiagnostic("RTS-PLAN-016", PlanSeverity.WARN, "rts.automation.diag.budget",
                Map.of(), -1, "budget-node");
        List<FailureEvidence> b = PlanGapProjector.project("o", -1, "", PlanStatus.BUDGET_EXHAUSTED,
                List.of(budget), List.of(), false, false, 10L);
        assertEquals(1, b.size()); assertEquals(FailureClassifier.Category.BUDGET_EXHAUSTED, b.get(0).category());
        assertFalse(FailureClassifier.isShortage(b.get(0).category()));
        ShortageProof proof = new ShortageProof(STONE, 5, 0, ShortageCause.NO_RECIPE, List.of(), List.of(), List.of("no route"));
        List<FailureEvidence> unproven = PlanGapProjector.project("o", -1, "", PlanStatus.NO_SOLUTION,
                List.of(new PlanDiagnostic("RTS-PLAN-003", PlanSeverity.ERROR, "rts.automation.diag.noSolution", Map.of(), -1, "n")),
                List.of(proof), false, false, 10L);
        assertFalse(FailureClassifier.isShortage(unproven.get(0).category()));
        List<FailureEvidence> proven = PlanGapProjector.project("o", -1, "", PlanStatus.NO_SOLUTION,
                List.of(new PlanDiagnostic("RTS-PLAN-003", PlanSeverity.ERROR, "rts.automation.diag.noSolution", Map.of(), -1, "n")),
                List.of(proof), true, true, 10L);
        assertEquals(FailureClassifier.Category.MATERIAL_SHORTAGE, proven.get(0).category());
        assertEquals("RTS-PLAN-003", proven.get(0).code());
    }
    @Test void collectorProjectsCancelAe2LpAndPublisherEmitsBoundedUnidirectionalEvents() {
        StageRun stage = new StageRun(0, "stage-0", 1, StageState.COLLECTING, Optional.of("station-a"),
                Optional.empty(), Optional.empty(), List.of(receipt("r-unconfirmed", ReceiptStatus.UNCONFIRMED, 5L),
                        receipt("r-stale", ReceiptStatus.STALE, 6L), receipt("r-ok", ReceiptStatus.CONFIRMED, 7L)), 0);
        CancelReport cancel = new CancelReport(List.of("claim-released"), List.of("r-unconfirmed"), List.of("run-left"),
                List.of("ae2:req-1", "lp:order-1"), true);
        Ae2Request ae2 = new Ae2Request("req-1", "o", "stage-0", null, Ae2RequestKind.WITHDRAW_EXISTING, "grid", "term",
                STONE.canonical(), 5, 0, Ae2RequestState.SUBMITTED, 1L, "evidence");
        LpOrder lp = new LpOrder("order-1", "world", "player", STONE.canonical(), 5, new com.gtnhrts.rts.api.blueprint.GridPos(0, 0, 0),
                LpOrderState.PARTIAL, 1L, 2L, "order.file");
        ProductionDiagnosticCollector.Facts facts = new ProductionDiagnosticCollector.Facts("o", 1, 9L, PlanStatus.READY,
                List.of(stage), List.of(), List.of(), List.of(), cancel, List.of(), List.of(ae2), List.of(lp), false, false);
        ProductionDiagnosticCollector.Report report = new ProductionDiagnosticCollector().collect(facts);
        assertTrue(report.evidence().stream().anyMatch(e -> e.code().equals("RTS-EXEC-008")));
        assertTrue(report.evidence().stream().anyMatch(e -> e.code().equals("RTS-EXEC-010")));
        assertTrue(report.evidence().stream().anyMatch(e -> e.category() == FailureClassifier.Category.LP));
        assertTrue(report.evidence().stream().anyMatch(e -> e.category() == FailureClassifier.Category.AE2));
        assertTrue(report.evidence().stream().allMatch(e -> e.category() != FailureClassifier.Category.MATERIAL_SHORTAGE),
                "cancel/pending requests are not material shortage");
        assertFalse(CancelReportProjector.project("o", cancel, 9L).failed(), "cancel is not failure");
        List<DiagnosticEvent> events = new ArrayList<>();
        DiagnosticSink sink = events::add;
        DiagPublisher publisher = new DiagPublisher(sink, "production.diag");
        int emitted = publisher.publish(report);
        assertTrue(emitted > 0); assertEquals(emitted, events.size());
        for (DiagnosticEvent e : events) {
            assertNull(e.exceptionClass()); assertNull(e.stackRef());
            assertTrue(e.fields().keySet().stream().allMatch(k -> Set.of("stageIndex", "category", "code", "tick", "state", "messageKey").contains(k)));
            assertTrue(e.fields().values().stream().noneMatch(v -> v.contains("\n") || v.contains("java.")));
            assertEquals(0L, e.atMs());
        }
        int before = events.size(); publisher.publish(report);
        assertEquals(before, events.size(), "same report duplicate evidence not emitted twice");
    }
}
