package com.gtnhrts.rts.test.addons.exploration.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import org.junit.jupiter.api.Test;

/** API-level oracle; production prediction filter/style behavior is asserted only in r2Test. */
final class PredictionSeparationTest {
    @Test
    void predictedNeverTargetsAndMeasuredIsTheOnlyMayTargetGrade() {
        assertTrue(EvidenceGrade.MEASURED.mayTarget());
        for (EvidenceGrade grade : EvidenceGrade.values()) {
            if (grade != EvidenceGrade.MEASURED) assertFalse(grade.mayTarget(), grade.name());
        }
        assertTrue(EvidenceGrade.PREDICTED.isPrediction());
        assertFalse(EvidenceGrade.INFERRED.isPrediction());
        assertFalse(EvidenceGrade.PREDICTED.mayTarget());
        assertFalse(EvidenceGrade.PREDICTED.requiresRecheck());
        assertTrue(EvidenceGrade.DEPLETED.requiresRecheck());
    }
}
