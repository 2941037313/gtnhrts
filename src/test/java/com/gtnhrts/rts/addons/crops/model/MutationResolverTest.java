package com.gtnhrts.rts.addons.crops.model;

import static com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.crops.model.CropDataSource.Snapshot;
import java.util.List;
import java.util.OptionalDouble;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** P121 mutation candidates: unordered pairs, all candidates, unknown thresholds and no promises. */
final class MutationResolverTest {

    private static final CropSpeciesId A = sp("alpha");
    private static final CropSpeciesId B = sp("beta");
    private static final CropSpeciesId C = sp("gamma");
    private static final CropSpeciesId D = sp("delta");
    private static final CropSpeciesId E = sp("epsilon");
    private static final CropSpeciesId X = sp("missing");

    private static final CropStats FULL = CropStats.of(5, 5, 5);
    private static final CropRequirement ENV = requirement(2, 9, CropRequirement.LightChannel.ANY);

    private CropCatalog catalog;

    @BeforeEach
    void setUp() {
        List<CropSpecies> species = List.of(
                species("alpha", simpleRequirement()), species("beta", simpleRequirement()),
                species("gamma", simpleRequirement()), species("delta", simpleRequirement()),
                species("epsilon", simpleRequirement()));
        List<MutationRule> rules = List.of(
                new MutationRule("r1", ParentPair.of(A, B), C, CropStats.ZERO, null, 0.5d, SOURCE, VERSION),
                new MutationRule("r2", ParentPair.of(A, B), D, CropStats.of(5, 5, 5), null, 2.0d, SOURCE, VERSION),
                new MutationRule("r3", ParentPair.of(A, B), C, CropStats.of(1, 0, 0), ENV, 1.0d, SOURCE, VERSION),
                new MutationRule("r4-self", ParentPair.of(A, A), E, CropStats.of(10, 0, 0), null, 1.5d,
                        SOURCE, VERSION));
        catalog = CropCatalog.build(List.of(Snapshot.ready(SOURCE, VERSION, species, rules, List.of())));
    }

    private static CropSite envSite(String soilBlock, Integer moisture, int waterSources, boolean coverage,
            boolean lightAvailable, int blockLight, int skyLight) {
        return new CropSite(new com.gtnhrts.rts.api.world.WorldPos(0, new com.gtnhrts.rts.api.world.BlockPos(0, 64, 0)),
                1L, 10L, true, CropSite.SoilFact.loaded(soilBlock, moisture),
                new CropSite.WaterFact(waterSources, coverage),
                lightAvailable ? CropSite.LightFact.observed(blockLight, skyLight) : CropSite.LightFact.unknown());
    }

    @Test
    void parentsAreUnorderedAndAllStructurallyPossibleCandidatesAreReturned() {
        MutationResolver.Resolution swapped = MutationResolver.resolve(catalog, B, A, FULL, FULL,
                envSite(FARMLAND, 2, 1, true, true, 9, 0));
        MutationResolver.Resolution forward = MutationResolver.resolve(catalog, A, B, FULL, FULL,
                envSite(FARMLAND, 2, 1, true, true, 9, 0));
        assertEquals(forward.candidates().size(), swapped.candidates().size());
        assertEquals(forward.candidates().stream().map(candidate -> candidate.ruleId()).toList(),
                swapped.candidates().stream().map(candidate -> candidate.ruleId()).toList());
        assertEquals(forward.unknownRequirements(), swapped.unknownRequirements());
        assertEquals(forward.unavailableReasons(), swapped.unavailableReasons());
        // All three rules for the pair are candidates; two of them share child C.
        assertEquals(List.of("r2", "r3", "r1"),
                forward.candidates().stream().map(MutationCandidate::ruleId).toList());
        assertEquals(2, forward.candidatesFor(C).size());
        assertTrue(forward.hasCandidates());
        assertEquals(OptionalDouble.of(2.0d), forward.highestWeight());
        assertEquals(List.of("r2"), forward.candidatesFor(D).stream().map(MutationCandidate::ruleId).toList());
        assertTrue(forward.candidatesFor(E).isEmpty());
        assertEquals(SOURCE, forward.candidates().get(0).sourceId());
        assertEquals(VERSION, forward.candidates().get(0).sourceVersion());
        assertEquals(2.0d, forward.candidates().get(0).weight());
        assertThrows(UnsupportedOperationException.class, () -> forward.candidates().clear());
        assertThrows(UnsupportedOperationException.class, () -> forward.unknownRequirements().clear());
        // A candidate is only a declared possible path, never a guaranteed result.
        assertFalse(forward.candidates().get(0).toString().contains("probability"));
    }

    @Test
    void nullParentStatsYieldOnlyRulesWithoutThresholdsAndExplicitUnknownReasons() {
        MutationResolver.Resolution unknown = MutationResolver.resolve(catalog, A, B, null, null);
        assertEquals(List.of("r1"),
                unknown.candidates().stream().map(MutationCandidate::ruleId).toList());
        assertTrue(unknown.unknownRequirements().contains("statsUnknown:r2:" + A.canonical()));
        assertTrue(unknown.unknownRequirements().contains("statsUnknown:r2:" + B.canonical()));
        assertTrue(unknown.unknownRequirements().contains("statsUnknown:r3:" + A.canonical()));
        assertTrue(unknown.unknownRequirements().contains("statsUnknown:r3:" + B.canonical()));
        assertTrue(unknown.unavailableReasons().isEmpty());

        // One parent unknown: threshold rule still needs that parent's stats.
        MutationResolver.Resolution oneUnknown = MutationResolver.resolve(catalog, A, B, FULL, null);
        assertEquals(List.of("r1"), oneUnknown.candidates().stream().map(MutationCandidate::ruleId).toList());
        assertTrue(oneUnknown.unknownRequirements().contains("statsUnknown:r2:" + B.canonical()));
        assertTrue(oneUnknown.unknownRequirements().contains("statsUnknown:r3:" + B.canonical()));
        assertTrue(oneUnknown.unknownRequirements().stream().noneMatch(token -> token.endsWith(":" + A.canonical())));
    }

    @Test
    void belowThresholdRulesAreUnavailableAndNoOtherRuleIsSubstituted() {
        CropStats lowGrowth = CropStats.of(4, 5, 5);
        MutationResolver.Resolution low = MutationResolver.resolve(catalog, A, B, lowGrowth, FULL);
        // r2 fails for parentA growth 4 < 5; r3 still needs environment, r1 has no threshold.
        assertTrue(low.unavailableReasons().contains("statsBelowThreshold:r2:" + A.canonical()));
        assertTrue(low.unknownRequirements().contains("environmentUnknown:r3"));
        assertEquals(List.of("r1"), low.candidates().stream().map(MutationCandidate::ruleId).toList());

        CropStats tooLowForAll = CropStats.of(0, 0, 0);
        MutationResolver.Resolution none = MutationResolver.resolve(catalog, A, B, tooLowForAll, tooLowForAll);
        assertTrue(none.unavailableReasons().contains("statsBelowThreshold:r2:" + A.canonical()));
        assertTrue(none.unavailableReasons().contains("statsBelowThreshold:r2:" + B.canonical()));
        assertTrue(none.unavailableReasons().contains("statsBelowThreshold:r3:" + A.canonical()));
        assertTrue(none.unavailableReasons().contains("statsBelowThreshold:r3:" + B.canonical()));
        assertEquals(List.of("r1"), none.candidates().stream().map(MutationCandidate::ruleId).toList());
    }

    @Test
    void environmentRequirementCanBeValidUnknownOrUnsatisfied() {
        // Valid environment lets r3 become a candidate.
        MutationResolver.Resolution valid = MutationResolver.resolve(catalog, A, B, FULL, FULL,
                envSite(FARMLAND, 2, 1, true, true, 9, 0));
        assertTrue(valid.candidates().stream().anyMatch(candidate -> candidate.ruleId().equals("r3")));
        assertTrue(valid.unknownRequirements().isEmpty());
        // Insufficient moisture is an observed violation -> unavailable, no candidate.
        MutationResolver.Resolution invalid = MutationResolver.resolve(catalog, A, B, FULL, FULL,
                envSite(FARMLAND, 1, 1, true, true, 9, 0));
        assertFalse(invalid.candidates().stream().anyMatch(candidate -> candidate.ruleId().equals("r3")));
        assertTrue(invalid.unavailableReasons().contains("environmentUnsatisfied:r3"));
        // Incomplete water coverage / missing light are unknown, not failures or passes.
        MutationResolver.Resolution unknownWater = MutationResolver.resolve(catalog, A, B, FULL, FULL,
                envSite(FARMLAND, 2, 1, false, true, 9, 0));
        assertTrue(unknownWater.unknownRequirements().contains("environmentUnknown:r3"));
        assertFalse(unknownWater.candidates().stream().anyMatch(candidate -> candidate.ruleId().equals("r3")));
        MutationResolver.Resolution unknownLight = MutationResolver.resolve(catalog, A, B, FULL, FULL,
                envSite(FARMLAND, 2, 1, true, false, 0, 0));
        assertTrue(unknownLight.unknownRequirements().contains("environmentUnknown:r3"));
        // No environment site at all -> unknown for the rule that declares one; other rules remain.
        MutationResolver.Resolution noSite = MutationResolver.resolve(catalog, A, B, FULL, FULL);
        assertTrue(noSite.unknownRequirements().contains("environmentUnknown:r3"));
        assertEquals(List.of("r2", "r1"),
                noSite.candidates().stream().map(MutationCandidate::ruleId).toList());
    }

    @Test
    void explicitSelfCrossRuleUsesOneObservedStatsArgumentAndHonorsThreshold() {
        MutationResolver.Resolution meets = MutationResolver.resolve(catalog, A, A,
                CropStats.of(10, 0, 0), null);
        assertEquals(List.of("r4-self"), meets.candidates().stream().map(MutationCandidate::ruleId).toList());
        assertTrue(meets.unknownRequirements().isEmpty());
        MutationResolver.Resolution below = MutationResolver.resolve(catalog, A, A,
                CropStats.of(9, 0, 0), null);
        assertTrue(below.candidates().isEmpty());
        assertEquals(OptionalDouble.empty(), below.highestWeight());
        assertTrue(below.unavailableReasons().contains("statsBelowThreshold:r4-self:" + A.canonical()));
        MutationResolver.Resolution unknown = MutationResolver.resolve(catalog, A, A, null, null);
        assertTrue(unknown.candidates().isEmpty());
        assertTrue(unknown.unknownRequirements().contains("statsUnknown:r4-self:" + A.canonical()));
    }

    @Test
    void unknownParentsAndMissingRulesNeverFallBackToSimilarNames() {
        MutationResolver.Resolution unknownParent = MutationResolver.resolve(catalog, A, X, FULL, FULL);
        assertTrue(unknownParent.candidates().isEmpty());
        assertTrue(unknownParent.unavailableReasons().contains("unknownParent:" + X.canonical()));
        assertEquals(OptionalDouble.empty(), unknownParent.highestWeight());

        MutationResolver.Resolution noRule = MutationResolver.resolve(catalog, C, D, FULL, FULL);
        assertTrue(noRule.candidates().isEmpty());
        assertTrue(noRule.unavailableReasons().contains("noRuleForPair:" + ParentPair.of(C, D).canonical()));
        assertTrue(noRule.unknownRequirements().isEmpty());
        assertFalse(noRule.hasCandidates());
        assertEquals(List.of(), noRule.candidatesFor(A));

        assertThrows(NullPointerException.class, () -> MutationResolver.resolve(null, A, B, FULL, FULL));
        assertThrows(NullPointerException.class, () -> MutationResolver.resolve(catalog, null, B, FULL, FULL));
        assertThrows(NullPointerException.class, () -> MutationResolver.resolve(catalog, A, null, FULL, FULL));
        assertThrows(NullPointerException.class, () -> new MutationResolver.Resolution(null, B, List.of(),
                List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MutationResolver.Resolution(A, B, List.of(),
                List.of("bad\ntoken"), List.of()));
    }
}
