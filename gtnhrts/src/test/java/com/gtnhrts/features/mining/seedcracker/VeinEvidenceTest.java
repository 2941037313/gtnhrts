package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VeinEvidenceTest {
    private static GtnhVeinObs ore(int dim, int x, int y, int amount) {
        return new GtnhVeinObs(dim, "Overworld", x, 1, "iron", 12, y, amount);
    }

    @Test
    void ignoresDuplicatesOtherDimensionsAndContaminatedLayers() {
        var def = new VeinDef("iron", "", 10, 19, 1, 1, 1,
                1, "", 1, 2, "", 2, 3, "", 3, 4, "", 4);
        var points = List.of(ore(0, 1, 16, 44), ore(0, 1, 16, 90), ore(0, 4, 18, 80),
                ore(1, 1, 16, 55), ore(0, 7, 55, 90), ore(0, 10, 14, 10));
        assertEquals(new VeinEvidence(2, 2), VeinEvidence.check(13L, points, List.of(def), 1, 100, 8));
        assertEquals(VeinEvidence.NONE, VeinEvidence.check(13L, points, List.of(), 0, 100, 8));
    }

    @Test
    void partialLayerOverlapDoesNotVerifyACandidate() {
        assertTrue(GtnhSeedCrackerMath.coversLayer(21, 20, 28));
        assertFalse(GtnhSeedCrackerMath.coversLayer(21, 19, 27));
        assertFalse(GtnhSeedCrackerMath.coversLayer(21, 25, 31));
        assertTrue(GtnhSeedCrackerMath.coversLayer(21, 0, 255));
    }

    @Test
    void aSingleCoincidentalMatchNeverApprovesASeed() {
        assertFalse(new VeinEvidence(1, 1).supportsSeed());
        assertFalse(new VeinEvidence(2, 3).supportsSeed());
        assertTrue(new VeinEvidence(3, 4).supportsSeed());
        assertTrue(new VeinEvidence(7, 10).supportsSeed());
        assertFalse(new VeinEvidence(1, 2).contradictsSeed());
        assertTrue(new VeinEvidence(1, 3).contradictsSeed());
    }
}
