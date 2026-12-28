package com.gtnhrts.rts.test.autocore.production.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.autocore.production.diag.*;
import java.util.List;
import org.junit.jupiter.api.Test;
final class EvidenceOrderTest {
    @Test void stableOrderUsesTickOrderStageReceiptCodeRef() {
        FailureEvidence b = FailureEvidence.of("o2", 0, "s", "", "", "r2", "A", "RTS-EXEC-008", "ref", 5L, "UNCONFIRMED");
        FailureEvidence a = FailureEvidence.of("o1", 1, "s", "", "", "r1", "A", "RTS-EXEC-009", "ref", 5L, "PARTIAL");
        FailureEvidence c = FailureEvidence.of("o1", 0, "s", "", "", "", "A", "RTS-EXEC-003", "ref", 4L, "FAILED");
        assertEquals(List.of(c, a, b), EvidenceOrder.order(List.of(b, a, c)));
        assertEquals(List.of(c, a, b), EvidenceOrder.order(List.of(c, b, a)));
    }
    @Test void sameReceiptSameCodeSameStageDedupeKeepsEarliestProofAndLatestState() {
        FailureEvidence early = FailureEvidence.of("o", 0, "s", "st", "run", "r", "COLLECT", "RTS-EXEC-008", "ref-1", 1L, "UNCONFIRMED");
        FailureEvidence late = FailureEvidence.of("o", 0, "s", "st2", "run", "r", "COLLECT", "RTS-EXEC-008", "ref-2", 2L, "STALE");
        List<FailureEvidence> out = EvidenceOrder.dedupe(List.of(late, early));
        assertEquals(1, out.size());
        assertEquals("ref-1", out.get(0).evidenceRef());
        assertEquals("STALE", out.get(0).state());
        assertEquals(1L, out.get(0).tick());
    }
    @Test void differentReceiptOrCodeIsNotDropped() {
        FailureEvidence a = FailureEvidence.of("o", 0, "s", "", "", "r1", "A", "RTS-EXEC-008", "ref", 1L, "X");
        FailureEvidence b = FailureEvidence.of("o", 0, "s", "", "", "r2", "A", "RTS-EXEC-008", "ref", 1L, "X");
        FailureEvidence c = FailureEvidence.of("o", 0, "s", "", "", "r1", "A", "RTS-EXEC-010", "ref", 1L, "X");
        assertEquals(3, EvidenceOrder.dedupe(List.of(a, b, c)).size());
    }
}
