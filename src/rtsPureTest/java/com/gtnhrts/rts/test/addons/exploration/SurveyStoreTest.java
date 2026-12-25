package com.gtnhrts.rts.test.addons.exploration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pure model contract tests; DataStore-backed behavior is covered by r2Test. */
final class SurveyStoreTest {

    private static final ScopeId SCOPE = ScopeId.solo("SurveyWorld");
    private static final String SCOPE_KEY = ScopeKey.of(SCOPE).value();
    private static final ScanScope VEIN_BOX = ScanScope.of(0, 10, 0, 3, 13, 3);

    @Test
    void scanScopeNormalizesBoundsAndSaturatesHugeVolume() {
        ScanScope normalized = ScanScope.between(new BlockPos(5, 14, -1), new BlockPos(1, 10, 3));
        assertEquals(new ScanScope(1, 10, -1, 5, 14, 3), normalized);
        assertEquals(5L * 5L * 5L, normalized.volume());
        assertTrue(normalized.contains(new BlockPos(1, 10, -1)));
        assertFalse(normalized.contains(new BlockPos(0, 10, -1)));

        ScanScope overlapping = ScanScope.of(5, 14, 3, 8, 16, 6);
        assertTrue(normalized.intersects(overlapping));
        assertEquals(ScanScope.at(new BlockPos(5, 14, 3)), normalized.intersection(overlapping).orElseThrow());
        assertTrue(normalized.intersection(ScanScope.at(new BlockPos(9, 9, 9))).isEmpty());
        assertFalse(new ScanScope(0, 0, 0, 1, 1, 1).contains(normalized));
        assertThrows(IllegalArgumentException.class, () -> new ScanScope(2, 0, 0, 1, 1, 1));

        ScanScope enormous = new ScanScope(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
                Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, enormous.volume());
    }

    @Test
    void snapshotIsSortedImmutableAndRejectsDuplicateOrUnlinkedEvidence() {
        Deposit b = measured("b", "minecraft:iron_ore", 1, 10, 20, VEIN_BOX);
        Deposit a = measured("a", "minecraft:gold_ore", 1, 10, 20, VEIN_BOX);
        OreEvidence e2 = evidence("e2", "a", new BlockPos(1, 10, 1), "minecraft:gold_ore",
                EvidenceGrade.MEASURED, 1, 15);
        OreEvidence e1 = evidence("e1", "a", new BlockPos(2, 11, 1), "minecraft:gold_ore",
                EvidenceGrade.MEASURED, 1, 14);
        List<Deposit> deposits = new ArrayList<>(List.of(b, a));
        List<OreEvidence> evidence = new ArrayList<>(List.of(e2, e1));
        SurveySnapshot snapshot = new SurveySnapshot(SCOPE_KEY, 0, 4, deposits, evidence, List.of());

        assertEquals(List.of("a", "b"), snapshot.deposits().stream().map(Deposit::id).toList());
        assertEquals(List.of("e1", "e2"), snapshot.evidence().stream().map(OreEvidence::id).toList());
        assertEquals(1, snapshot.deposit("a").orElseThrow().samples());
        assertEquals(List.of("e1", "e2"), snapshot.evidenceFor("a").stream().map(OreEvidence::id).toList());
        assertEquals(4, snapshot.revision());
        assertEquals(20, snapshot.latestObservedAtTick());
        assertEquals(3, snapshot.latestWorldRevision());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.deposits().add(a));
        assertThrows(IllegalArgumentException.class,
                () -> new SurveySnapshot(SCOPE_KEY, 0, 1, List.of(a, a), List.of(), List.of()));

        OreEvidence outside = evidence("outside", "a", new BlockPos(99, 10, 1), "minecraft:gold_ore",
                EvidenceGrade.MEASURED, 1, 16);
        assertThrows(IllegalArgumentException.class,
                () -> new SurveySnapshot(SCOPE_KEY, 0, 1, List.of(a), List.of(outside), List.of()));
        OreEvidence orphan = evidence("orphan", "missing", new BlockPos(1, 10, 1), "minecraft:gold_ore",
                EvidenceGrade.MEASURED, 1, 16);
        assertThrows(IllegalArgumentException.class,
                () -> new SurveySnapshot(SCOPE_KEY, 0, 1, List.of(a), List.of(orphan), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new SurveySnapshot(SCOPE_KEY, 0, -1, List.of(a), List.of(), List.of()));
    }

    @Test
    void needsRecheckStartsAfterIntervalAndOnlyForDepletedDeposits() {
        Deposit live = measured("live", "minecraft:iron_ore", 2, 10, 100, VEIN_BOX);
        Deposit depletedBase = measured("depleted", "minecraft:iron_ore", 2, 10, 100, VEIN_BOX);
        Deposit predicted = predicted("predicted", "minecraft:iron_ore", 10, 100);
        Deposit depleted = depletedBase.withDepleted(100, "fresh recheck observed no ore");
        SurveySnapshot snapshot = new SurveySnapshot(SCOPE_KEY, 0, 1, List.of(live, predicted, depleted),
                List.of(), List.of());

        assertTrue(snapshot.needsRecheck(129, 30).isEmpty());
        assertEquals(List.of("depleted"), snapshot.needsRecheck(130, 30));
        assertTrue(snapshot.needsRecheck(130, 31).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> snapshot.needsRecheck(130, 0));
        assertTrue(snapshot.depositsIn(VEIN_BOX).stream().anyMatch(d -> d.id().equals("predicted")));
        assertTrue(snapshot.depositsIn(ScanScope.at(new BlockPos(50, 50, 50))).isEmpty());
    }

    @Test
    void completeScanIsTheOnlyCoverageClaimAndPartialScansStayExplicit() {
        OreEvidence hit = evidence("hit", null, new BlockPos(0, 10, 0), "minecraft:iron_ore",
                EvidenceGrade.MEASURED, 1, 20);
        ScanResult complete = new ScanResult(SCOPE_KEY, 0, VEIN_BOX, 20, 3, 64, 64, 64, 0, 0,
                false, true, List.of(hit), List.of());
        assertTrue(complete.isCompleteCoverage());
        assertTrue(complete.coversFully(ScanScope.of(1, 11, 1, 2, 12, 2)));
        assertFalse(complete.coversFully(ScanScope.of(0, 10, 0, 4, 13, 3)));
        assertEquals(List.of(hit), complete.hits());

        ScanResult budget = new ScanResult(SCOPE_KEY, 0, VEIN_BOX, 21, 3, 16, 16, 16, 0, 0,
                true, false, List.of(), List.of(ScanResult.DIAG_BUDGET_EXHAUSTED));
        assertFalse(budget.complete());
        assertTrue(budget.diagnostics().contains(ScanResult.DIAG_BUDGET_EXHAUSTED));
        assertThrows(IllegalArgumentException.class,
                () -> new ScanResult(SCOPE_KEY, 0, VEIN_BOX, 21, 3, 64, 64, 63, 0, 1,
                        false, true, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ScanResult(SCOPE_KEY, 0, VEIN_BOX, 21, 3, 16, 16, 17, 0, 0,
                        true, false, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ScanResult(SCOPE_KEY, 0, VEIN_BOX, 21, 3, 64, 8, 8, 0, 0,
                        false, true, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ScanResult(SCOPE_KEY, 0, VEIN_BOX, 21, 3, 64, 16, 16, 0, 0,
                        true, false, List.of(), List.of(ScanResult.DIAG_BUDGET_EXHAUSTED)));

        SurveySnapshot onlyPartial = new SurveySnapshot(SCOPE_KEY, 0, 2, List.of(), List.of(), List.of(budget));
        assertFalse(onlyPartial.isFullyScanned(VEIN_BOX));
        assertTrue(onlyPartial.completeScanAreas().isEmpty());
        SurveySnapshot known = new SurveySnapshot(SCOPE_KEY, 0, 3, List.of(), List.of(), List.of(complete));
        assertTrue(known.isFullyScanned(ScanScope.of(1, 11, 1, 2, 12, 2)));
        assertEquals(List.of(VEIN_BOX), known.completeScanAreas());
    }

    @Test
    void predictionSharesCoordinatesWithMeasuredButStaysASeparateRecord() {
        Deposit live = measured("measured-1", "minecraft:iron_ore", 1, 100, 110, VEIN_BOX);
        Deposit guess = predicted("predicted-1", "minecraft:iron_ore", 100, 110);
        OreEvidence measuredEvidence = evidence("measured-evidence", live.id(), new BlockPos(1, 11, 1),
                "minecraft:iron_ore", EvidenceGrade.MEASURED, 1, 105);
        SurveySnapshot snapshot = new SurveySnapshot(SCOPE_KEY, 0, 1, List.of(guess, live),
                List.of(measuredEvidence), List.of());

        assertEquals(2, snapshot.deposits().size());
        assertEquals(EvidenceGrade.PREDICTED, snapshot.deposit(guess.id()).orElseThrow().grade());
        assertEquals(EvidenceGrade.MEASURED, snapshot.deposit(live.id()).orElseThrow().grade());
        assertEquals(1, snapshot.deposits().stream().filter(d -> d.grade().mayTarget()).count());
        assertTrue(snapshot.evidenceFor(guess.id()).isEmpty());
        assertEquals(List.of(measuredEvidence), snapshot.evidenceFor(live.id()));
    }

    @Test
    void depositAndEvidenceConstructorsEnforceGradeSpecificEvidence() {
        assertThrows(IllegalArgumentException.class,
                () -> measured("zero", "minecraft:iron_ore", 0, 1, 2, VEIN_BOX));
        assertThrows(IllegalArgumentException.class,
                () -> new Deposit("no-model", DepositKind.VEIN, 0, VEIN_BOX, "minecraft:iron_ore", null,
                        EvidenceGrade.PREDICTED, 0, 1, 2, "model", null, null, null, null, null, null));
        Deposit oil = new Deposit("oil", DepositKind.OIL_FIELD, 0, VEIN_BOX, null, "fluid:oil", EvidenceGrade.MEASURED,
                2, 1, 2, "survey", 120.5, 3.25, null, null, null, null);
        assertEquals("fluid:oil", oil.primaryKey());
        assertThrows(IllegalArgumentException.class,
                () -> new Deposit("oil-pressure", DepositKind.VEIN, 0, VEIN_BOX, "minecraft:iron_ore", null,
                        EvidenceGrade.MEASURED, 1, 1, 2, "survey", 1.0, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new OreEvidence("bad-confidence", null, 0, new BlockPos(1, 10, 1), "minecraft:iron_ore",
                        EvidenceGrade.MEASURED, Confidence.ESTIMATED, 1, 1, 1, "survey", null));
        assertThrows(IllegalArgumentException.class,
                () -> new OreEvidence("not-confirmed-depleted", null, 0, new BlockPos(1, 10, 1),
                        "minecraft:iron_ore", EvidenceGrade.DEPLETED, Confidence.OBSERVED, 0, 1, 1, "survey", null));
        assertThrows(IllegalArgumentException.class,
                () -> new OreEvidence("inferred-as-observed", null, 0, new BlockPos(1, 10, 1),
                        "minecraft:iron_ore", EvidenceGrade.INFERRED, Confidence.OBSERVED, 1, 1, 1, "survey", null));
        OreEvidence confirmedGone = new OreEvidence("gone", "measured-1", 0, new BlockPos(1, 11, 1),
                "minecraft:iron_ore", EvidenceGrade.DEPLETED, Confidence.CONFIRMED, 0, 120, 4, "recheck", null);
        assertEquals(0, confirmedGone.samples());
    }

    private static Deposit measured(String id, String oreKey, int samples, long first, long last, ScanScope bounds) {
        return new Deposit(id, DepositKind.VEIN, 0, bounds, oreKey, null, EvidenceGrade.MEASURED, samples,
                first, last, "world-snapshot", null, null, null, null, null, null);
    }

    private static Deposit predicted(String id, String oreKey, long first, long last) {
        return new Deposit(id, DepositKind.VEIN, 0, VEIN_BOX, oreKey, null, EvidenceGrade.PREDICTED, 0,
                first, last, "model:test", null, null, "model", "1", "digest", null);
    }

    private static OreEvidence evidence(String id, String depositId, BlockPos pos, String key,
            EvidenceGrade grade, int samples, long tick) {
        return new OreEvidence(id, depositId, 0, pos, key, grade, Confidence.OBSERVED, samples, tick, 3,
                "world-snapshot", null);
    }
}
