package com.gtnhrts.rts.addons.bees.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule.Condition;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule.ConditionState;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P125 pure model rules: identities, observed-only genome, rules, chance and diagnostics. */
final class BeeMutationRulesTest {

    private static final BeeSpeciesId FOREST = BeeSpeciesId.of("forestry", "speciesForest");
    private static final BeeSpeciesId MEADOW = BeeSpeciesId.of("forestry", "speciesMeadow");
    private static final BeeSpeciesId COMMON = BeeSpeciesId.of("forestry", "speciesCommon");

    @Test
    void speciesIdsAreStableCanonicalAndNeverDisplayNames() {
        assertEquals("forestry:speciesForest", FOREST.canonical());
        assertEquals(FOREST, BeeSpeciesId.parse("forestry:speciesForest"));
        assertEquals(0, FOREST.compareTo(FOREST));
        assertTrue(FOREST.compareTo(MEADOW) < 0);
        assertTrue(BeeSpeciesId.isValid("extrabees:species.alpha_1"));
        assertFalse(BeeSpeciesId.isValid("Forestry:speciesForest"));
        assertFalse(BeeSpeciesId.isValid("forestry:"));
        assertFalse(BeeSpeciesId.isValid("forestry:a:b"));
        assertFalse(BeeSpeciesId.isValid("forestry:../secret"));
        assertFalse(BeeSpeciesId.isValid("forestry:Forest Bee"));
        assertThrows(IllegalArgumentException.class, () -> BeeSpeciesId.parse("no-colon"));
        assertThrows(IllegalArgumentException.class, () -> BeeSpeciesId.parse(" forestry:x"));
        assertThrows(IllegalArgumentException.class, () -> BeeSpeciesId.of("Forestry", "x"));
        assertThrows(IllegalArgumentException.class, () -> BeeSpeciesId.of("forestry", ""));
        assertThrows(NullPointerException.class, () -> BeeSpeciesId.of(null, "x"));
    }

    @Test
    void genomeHoldsOnlySortedObservedTraitsAndNeverDefaults() {
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("speed", "fast");
        raw.put("nocturnal", "true");
        BeeGenome genome = new BeeGenome(raw);
        assertEquals(List.of("nocturnal", "speed"), new ArrayList<>(genome.traits().keySet()));
        assertEquals("fast", genome.trait("speed").orElseThrow());
        assertTrue(genome.hasTrait("nocturnal"));
        assertFalse(genome.hasTrait("fertility"));
        assertTrue(genome.trait("fertility").isEmpty());
        assertTrue(BeeGenome.empty().traits().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> genome.traits().put("x", "y"));
        assertEquals(BeeGenome.empty(), new BeeGenome(Map.of()));
        assertNotEquals(BeeGenome.empty(), genome);
        assertThrows(IllegalArgumentException.class, () -> new BeeGenome(Map.of("bad key", "x")));
        assertThrows(IllegalArgumentException.class, () -> new BeeGenome(Map.of("ok", "")));
        assertThrows(IllegalArgumentException.class, () -> new BeeGenome(Map.of("ok", "bad\nvalue")));
        assertThrows(NullPointerException.class, () -> new BeeGenome(null));
    }

    @Test
    void unitsKeepUnknownIdentityExplicitAndEvidenceIsActionableOnlyWhenObserved() {
        ItemKey key = ItemKey.of("forestry:beePrincess", 0, "");
        BeeEvidence confirmed = BeeEvidence.observed("inventory", "v1", 12L, Confidence.CONFIRMED, "slot=1");
        BeeEvidence observed = BeeEvidence.observed("hive", "v1", 12L, Confidence.OBSERVED, "slot=2");
        BeeEvidence estimated = BeeEvidence.observed("preview", "v1", 12L, Confidence.ESTIMATED, "");
        BeeEvidence unknown = BeeEvidence.observed("guess", "v1", 12L, Confidence.UNKNOWN, "");
        assertTrue(confirmed.actionable());
        assertTrue(observed.actionable());
        assertFalse(estimated.actionable());
        assertFalse(unknown.actionable());
        assertTrue(BeeEvidence.rule("catalog:test", "1", "rule=x").actionable());
        assertThrows(IllegalArgumentException.class, () -> BeeEvidence.observed("bad source", "v1", 0L,
                Confidence.OBSERVED, ""));
        assertThrows(IllegalArgumentException.class, () -> BeeEvidence.observed("src", "v1", -1L,
                Confidence.OBSERVED, ""));
        assertThrows(IllegalArgumentException.class, () -> BeeEvidence.observed("src", "v1", 0L,
                Confidence.OBSERVED, "x".repeat(161)));
        assertThrows(NullPointerException.class, () -> new BeeEvidence("src", "v1", 0L, null, ""));

        BeeUnit identified = BeeUnit.identified(key, FOREST, BeeUnitKind.PRINCESS, BeeGenome.empty(), observed);
        BeeUnit unknownUnit = BeeUnit.unknownSpecies(key, BeeUnitKind.PRINCESS, BeeGenome.empty(), estimated);
        assertTrue(identified.identityKnown());
        assertTrue(identified.actionable());
        assertFalse(unknownUnit.identityKnown());
        assertFalse(unknownUnit.actionable());
        assertNull(unknownUnit.species());
        assertEquals(key, unknownUnit.itemKey());
        assertEquals(Confidence.ESTIMATED, identified.withEvidence(estimated).evidence().confidence());
        assertEquals("", identified.withEvidence(estimated).evidence().detail());
        assertEquals("slot=1", identified.withEvidence(confirmed).evidence().detail());
        assertThrows(NullPointerException.class, () -> new BeeUnit(key, FOREST, null, BeeGenome.empty(), observed));
        assertThrows(NullPointerException.class, () -> BeeUnit.identified(key, null, BeeUnitKind.DRONE,
                BeeGenome.empty(), observed));
    }

    @Test
    void conditionsNormalizeAndDistinguishUnobservedUnknownAndViolated() {
        List<Condition> raw = List.of(Condition.unknown("b"), Condition.observed("a"),
                Condition.unobserved("c"), Condition.violated("d"));
        List<Condition> normalized = BeeMutationRule.normalizeConditions(raw);
        assertEquals(List.of("a", "b", "c", "d"), normalized.stream().map(Condition::key).toList());
        assertTrue(Condition.observed("a").satisfied());
        assertFalse(Condition.observed("a").uncertain());
        assertTrue(Condition.unobserved("c").uncertain());
        assertTrue(Condition.unknown("b").uncertain());
        assertTrue(Condition.violated("d").violated());
        assertFalse(Condition.violated("d").uncertain());
        assertThrows(UnsupportedOperationException.class, () -> normalized.add(Condition.observed("x")));
        assertThrows(IllegalArgumentException.class, () -> BeeMutationRule.normalizeConditions(
                List.of(Condition.observed("a"), Condition.unknown("a"))));
        assertThrows(IllegalArgumentException.class, () -> new Condition("bad key", ConditionState.OBSERVED));
        assertThrows(NullPointerException.class, () -> new Condition("ok", null));
        assertEquals(ConditionState.values().length, 4);
    }

    @Test
    void mutationRulesKeepNullableChanceAndIncompleteConditionsUncertain() {
        List<Condition> conditions = List.of(Condition.unknown("flower:red"), Condition.observed("day"));
        BeeMutationRule rule = new BeeMutationRule(MEADOW, FOREST, COMMON, conditions, null, "forestry", "v1");
        assertEquals(MEADOW, rule.parentA());
        assertEquals(FOREST, rule.parentB());
        assertEquals(COMMON, rule.child());
        assertNull(rule.chance());
        assertFalse(rule.conditionsSatisfied());
        assertFalse(rule.hasViolatedCondition());
        assertEquals(List.of("flower:red"), rule.uncertainConditionKeys());
        assertEquals(List.of("day", "flower:red"), rule.conditions().stream().map(Condition::key).toList());
        assertEquals("forestry:speciesMeadow+forestry:speciesForest->forestry:speciesCommon@forestry:v1",
                rule.signature());
        assertTrue(rule.toString().contains("->forestry:speciesCommon"));

        BeeMutationRule certain = new BeeMutationRule(MEADOW, FOREST, COMMON, List.of(Condition.observed("day")),
                0.42d, "forestry", "v1");
        assertTrue(certain.conditionsSatisfied());
        assertEquals(0.42d, certain.chance());
        BeeMutationRule violated = new BeeMutationRule(MEADOW, FOREST, COMMON, List.of(Condition.violated("rain")),
                1.0d, "forestry", "v1");
        assertTrue(violated.hasViolatedCondition());
        assertFalse(violated.conditionsSatisfied());
        for (Double bad : List.of(-0.01d, 1.01d, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException.class, () -> new BeeMutationRule(MEADOW, FOREST, COMMON,
                    List.of(), bad, "forestry", "v1"));
        }
        assertThrows(IllegalArgumentException.class, () -> new BeeMutationRule(MEADOW, FOREST, COMMON,
                List.of(), null, "bad source", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new BeeMutationRule(MEADOW, FOREST, COMMON,
                List.of(), null, "forestry", "bad version!"));
        assertThrows(NullPointerException.class, () -> new BeeMutationRule(null, FOREST, COMMON,
                List.of(), null, "forestry", "v1"));
        assertNotEquals(certain, new BeeMutationRule(MEADOW, FOREST, COMMON, List.of(Condition.observed("day")),
                0.43d, "forestry", "v1"));
    }

    @Test
    void productRulesUseCanonicalOutputsAndNeverTreatChanceAsGuarantee() {
        ItemKey honey = ItemKey.of("minecraft:honeyDrop", 0, "");
        ItemKey comb = ItemKey.of("forestry:beeComb", 1, "");
        BeeProductRule rule = new BeeProductRule(FOREST,
                List.of(ResourceAmount.items(honey, 2), ResourceAmount.items(comb, 1)),
                List.of(Condition.unknown("productConditions")), null, "forestry", "v1");
        assertEquals(FOREST, rule.species());
        assertEquals(List.of(comb.canonical(), honey.canonical()),
                rule.outputs().stream().map(output -> output.key().canonical()).toList());
        assertNull(rule.chance());
        assertFalse(rule.conditionsSatisfied());
        assertEquals(List.of("productConditions"), rule.uncertainConditionKeys());
        assertTrue(rule.signature().startsWith(FOREST.canonical() + "->"));
        assertThrows(UnsupportedOperationException.class, () -> rule.outputs().clear());

        BeeProductRule certain = new BeeProductRule(FOREST, List.of(ResourceAmount.items(comb, 3)),
                List.of(Condition.observed("rain")), 0.5d, "forestry", "v2");
        assertTrue(certain.conditionsSatisfied());
        assertEquals(0.5d, certain.chance());
        assertThrows(IllegalArgumentException.class, () -> new BeeProductRule(FOREST, List.of(), List.of(),
                null, "forestry", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new BeeProductRule(FOREST,
                List.of(ResourceAmount.items(comb, 0)), List.of(), null, "forestry", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new BeeProductRule(FOREST,
                List.of(ResourceAmount.items(comb, 1), ResourceAmount.items(comb, 2)), List.of(), null,
                "forestry", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new BeeProductRule(FOREST,
                List.of(ResourceAmount.items(comb, 1)), List.of(), 2.0d, "forestry", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new BeeProductRule(FOREST,
                List.of(ResourceAmount.items(comb, 1)), List.of(), null, "bad source", "v1"));
    }

    @Test
    void diagnosticsHaveOnlyTheFrozenCodesAndStableMessageKeys() {
        List<String> codes = List.of(
                BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE,
                BeeDiagnostics.REFLECTION_DEGRADED,
                BeeDiagnostics.HIVE_UNREADABLE,
                BeeDiagnostics.IDENTITY_UNKNOWN,
                BeeDiagnostics.RULE_INCOMPLETE,
                BeeDiagnostics.NO_ROUTE,
                BeeDiagnostics.LAST_SOURCE_PROTECTED,
                BeeDiagnostics.SNAPSHOT_STALE,
                BeeDiagnostics.CATALOG_VERSION_MISMATCH,
                BeeDiagnostics.REFLECTION_REFUSED);
        assertEquals(10, codes.size());
        assertEquals(10, codes.stream().distinct().count());
        for (int i = 0; i < codes.size(); i++) {
            assertEquals("RTS-BEES-" + (101 + i), codes.get(i));
            String key = BeeDiagnostics.messageKeyFor(codes.get(i));
            assertTrue(key.startsWith("rts.bees.model."));
            BeeDiagnostic diagnostic = BeeDiagnostics.of(codes.get(i), "detail" + i);
            assertEquals(codes.get(i), diagnostic.code());
            assertEquals(key, diagnostic.messageKey());
            assertEquals(codes.get(i) + "|" + key + "|detail" + i, diagnostic.stableKey());
        }
        assertThrows(IllegalArgumentException.class, () -> BeeDiagnostics.of("RTS-BEES-100", "x"));
        assertThrows(IllegalArgumentException.class, () -> BeeDiagnostics.of("RTS-BEES-111", "x"));
        assertThrows(IllegalArgumentException.class, () -> new BeeDiagnostic("RTS-BEES-101",
                "wrong.prefix", "x"));
        assertThrows(IllegalArgumentException.class, () -> BeeDiagnostics.of("RTS-BEES-101", "bad\ndetail"));
        List<BeeDiagnostic> normalized = BeeDiagnostics.normalize(List.of(
                BeeDiagnostics.of("RTS-BEES-108", "b"),
                BeeDiagnostics.of("RTS-BEES-102", "a"),
                BeeDiagnostics.of("RTS-BEES-108", "b"),
                BeeDiagnostics.of("RTS-BEES-101", "c")));
        assertEquals(List.of("RTS-BEES-101", "RTS-BEES-102", "RTS-BEES-108"),
                normalized.stream().map(BeeDiagnostic::code).toList());
        assertEquals(List.of("RTS-BEES-101", "RTS-BEES-102", "RTS-BEES-108"),
                BeeDiagnostics.codes(normalized));
        assertTrue(BeeDiagnostics.contains(normalized, "RTS-BEES-102"));
        assertFalse(BeeDiagnostics.contains(normalized, "RTS-BEES-109"));
        assertEquals(4, SourceStatus.values().length);
        assertTrue(SourceStatus.READY.usable());
        assertTrue(SourceStatus.PARTIAL.usable());
        assertFalse(SourceStatus.UNAVAILABLE.usable());
        assertFalse(SourceStatus.DISABLED.usable());
    }
}
