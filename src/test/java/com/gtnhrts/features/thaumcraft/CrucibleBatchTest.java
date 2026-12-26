package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleSnapshot;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CrucibleBatchTest {
    @Test
    void extraCatalystsUseOnlyTheConfirmedSurplusAndStockOutsideTheBag() {
        assertEquals(3, CrucibleBatch.catalystsToFetch(3, 12, 0));
        assertEquals(1, CrucibleBatch.catalystsToFetch(3, 13, 12));
        assertEquals(0, CrucibleBatch.catalystsToFetch(3, 12, 12));
        assertEquals(0, CrucibleBatch.catalystsToFetch(0, 12, 0));
    }

    @Test
    void twoProductsAtThreeEachUseOneNinePointSourceAndOneExtraCatalyst() {
        var recipe = Map.of("terra", 3);
        assertEquals(Map.of("terra", 6), CrucibleBatch.missing(recipe, Map.of(), 2));
        assertEquals(Map.of(), CrucibleBatch.missing(recipe, Map.of("terra", 9), 2));
        assertEquals(1, CrucibleBatch.extraCrafts(recipe, boiling(Map.of("terra", 9 - 6))));
        assertEquals(0, CrucibleBatch.extraCrafts(recipe, boiling(Map.of("terra", 2))));
    }

    @Test
    void extrasRequireEveryAspectAndCannotBeExtendedByUnrelatedAspects() {
        var recipe = Map.of("terra", 3, "victus", 2);
        assertEquals(2, CrucibleBatch.extraCrafts(recipe, boiling(Map.of("terra", 11, "victus", 5))));
        assertEquals(0, CrucibleBatch.extraCrafts(recipe, boiling(Map.of("terra", 10, "aer", 30))));
        assertEquals(Map.of("victus", 1), CrucibleBatch.missing(recipe, Map.of("terra", 10, "victus", 5), 3));
        assertEquals(0, CrucibleBatch.extraCrafts(Map.of(), boiling(Map.of("terra", 3))));
        assertEquals(0, CrucibleBatch.extraCrafts(Map.of("terra", 0), boiling(Map.of("terra", 3))));
    }

    @Test
    void onlyCurrentBoilingWaterIsBudgetedForExtras() {
        var recipe = Map.of("aer", 2);
        assertEquals(0, CrucibleBatch.extraCrafts(recipe, new CrucibleSnapshot(null, 150, 1000, 1000, recipe)));
        assertEquals(0, CrucibleBatch.extraCrafts(recipe, new CrucibleSnapshot(null, 151, 49, 1000, recipe)));
        assertEquals(1, CrucibleBatch.extraCrafts(recipe, new CrucibleSnapshot(null, 151, 99, 1000, Map.of("aer", 14))));
    }

    @Test
    void plansForNetGainAndCurrentWaterWithoutOverflow() {
        assertEquals(2, CrucibleBatch.plannedCrafts(3, 2, 1000, 8));
        assertEquals(1, CrucibleBatch.plannedCrafts(300, 1, 50, 8));
        assertEquals(0, CrucibleBatch.plannedCrafts(0, 1, 50, 8));
        assertEquals(8, CrucibleBatch.plannedCrafts(Integer.MAX_VALUE, 1, 1000, 8));
        assertEquals(Map.of("aer", Integer.MAX_VALUE),
                CrucibleBatch.missing(Map.of("aer", Integer.MAX_VALUE), Map.of(), 8));
    }

    private static CrucibleSnapshot boiling(Map<String, Integer> aspects) {
        return new CrucibleSnapshot(null, 180, 1000, 1000, aspects);
    }
}
