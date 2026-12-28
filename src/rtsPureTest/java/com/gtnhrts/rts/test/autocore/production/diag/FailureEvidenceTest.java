package com.gtnhrts.rts.test.autocore.production.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.autocore.production.diag.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import org.junit.jupiter.api.Test;
final class FailureEvidenceTest {
    @Test void codeClassificationSeparatesBudgetUnknownAndShortage() {
        assertEquals(FailureClassifier.Category.BUDGET_EXHAUSTED, FailureClassifier.classify("RTS-EXEC-016"));
        assertEquals(FailureClassifier.Category.STOCK_UNKNOWN, FailureClassifier.classify("RTS-EXEC-001"));
        assertEquals(FailureClassifier.Category.MATERIAL_SHORTAGE, FailureClassifier.classify("RTS-EXEC-003"));
        assertEquals(FailureClassifier.Category.AE2, FailureClassifier.classify("RTS-EXEC-018"));
        assertEquals(FailureClassifier.Category.LP, FailureClassifier.classify("RTS-EXEC-022"));
        assertEquals(FailureClassifier.Category.RECOVERY_CANCEL, FailureClassifier.classify("RTS-EXEC-027"));
        assertNotEquals(FailureClassifier.Category.MATERIAL_SHORTAGE, FailureClassifier.classifyPlanGap(PlanStatus.BUDGET_EXHAUSTED, "RTS-PLAN-016", null, false, false));
        assertNotEquals(FailureClassifier.Category.MATERIAL_SHORTAGE, FailureClassifier.classifyPlanGap(PlanStatus.NO_SOLUTION, "RTS-PLAN-003", null, false, false));
        ShortageProof proof = new ShortageProof(ItemKey.of("minecraft:stone", 0, ""), 5, 0, ShortageCause.NO_RECIPE,
                List.of(), List.of(), List.of("no route"));
        assertEquals(FailureClassifier.Category.MATERIAL_SHORTAGE, FailureClassifier.classifyPlanGap(PlanStatus.NO_SOLUTION, "RTS-PLAN-003", proof, true, true));
    }
    @Test void missingEvidenceLinksBecomeIncompleteAndNeverInventStationOrReason() {
        FailureEvidence missing = FailureEvidence.of("order", -1, "", "", "", "", "COLLECT", "", "", 3L, "UNKNOWN");
        EvidenceChain chain = EvidenceChain.check(missing);
        assertFalse(chain.complete());
        assertTrue(chain.missingLinks().contains("stage"));
        assertTrue(chain.missingLinks().contains("evidenceRef"));
        assertEquals("RTS-EXEC-008", chain.evidence().code());
        assertEquals(FailureClassifier.Category.EVIDENCE_INCOMPLETE, chain.evidence().category());
        assertEquals("", chain.evidence().stationId());
        assertEquals("", chain.evidence().machineRunId());
    }
    @Test void legacyAndTextNeverDetermineCategory() {
        assertEquals(FailureClassifier.Category.EVIDENCE_INCOMPLETE, FailureClassifier.classify("material shortage"));
        assertEquals(FailureClassifier.Category.UNKNOWN, FailureClassifier.classify("RTS-RES-001"));
        assertNotEquals(FailureClassifier.Category.MATERIAL_SHORTAGE, FailureClassifier.classify("RTS-EXEC-025"));
    }
}
