package com.gtnhrts.rts.test.addons.exploration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

final class EvidenceGradeTest {

    @Test
    void onlyMeasuredEvidenceMayBeUsedAsAMiningTarget() {
        for (EvidenceGrade grade : EvidenceGrade.values()) {
            assertTrue(grade == EvidenceGrade.MEASURED == grade.mayTarget(), grade.name());
        }
        assertTrue(EvidenceGrade.MEASURED.mayTarget());
        assertFalse(EvidenceGrade.PREDICTED.mayTarget());
        assertFalse(EvidenceGrade.INFERRED.mayTarget());
        assertFalse(EvidenceGrade.DEPLETED.mayTarget());
        assertFalse(EvidenceGrade.UNKNOWN.mayTarget());
    }

    @Test
    void predictionAndRecheckFlagsAreExclusive() {
        for (EvidenceGrade grade : EvidenceGrade.values()) {
            assertTrue(grade.isPrediction() == (grade == EvidenceGrade.PREDICTED), grade.name());
            assertTrue(grade.requiresRecheck() == (grade == EvidenceGrade.DEPLETED), grade.name());
        }
        assertTrue(EvidenceGrade.DEPLETED.requiresRecheck());
        assertTrue(EvidenceGrade.PREDICTED.isPrediction());
    }

    @Test
    void enumSetKeepsAllFiveFrozenGrades() {
        assertTrue(EnumSet.allOf(EvidenceGrade.class).equals(EnumSet.of(
                EvidenceGrade.MEASURED, EvidenceGrade.INFERRED, EvidenceGrade.PREDICTED,
                EvidenceGrade.DEPLETED, EvidenceGrade.UNKNOWN)));
    }
}
