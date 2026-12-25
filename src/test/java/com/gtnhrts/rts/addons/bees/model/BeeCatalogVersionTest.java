package com.gtnhrts.rts.addons.bees.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeMutationRule.Condition;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P125 catalog versioning, determinism and incomplete-data binding. */
final class BeeCatalogVersionTest {

    private static final BeeSpeciesId A = BeeSpeciesId.of("forestry", "speciesA");
    private static final BeeSpeciesId B = BeeSpeciesId.of("forestry", "speciesB");
    private static final BeeSpeciesId C = BeeSpeciesId.of("forestry", "speciesC");

    private static BeeMutationRule rule(BeeSpeciesId a, BeeSpeciesId b, BeeSpeciesId c, List<Condition> conditions,
            Double chance, String version) {
        return new BeeMutationRule(a, b, c, conditions, chance, "forestry", version);
    }

    private static BeeProductRule product(BeeSpeciesId species, String itemId, int count, Double chance,
            String version) {
        return new BeeProductRule(species, List.of(ResourceAmount.items(ItemKey.of(itemId, 0, ""), count)),
                List.of(Condition.unknown("productConditions")), chance, "forestry", version);
    }

    @Test
    void versionIsStableAcrossInsertionOrderAndChangesWithEveryContentPart() {
        BeeMutationRule ab = rule(A, B, C, List.of(Condition.observed("day")), 0.1d, "v1");
        BeeMutationRule ba = rule(B, A, C, List.of(), null, "v1");
        BeeProductRule pa = product(A, "minecraft:honeyDrop", 1, 0.5d, "v1");
        Map<String, String> versionsOne = new LinkedHashMap<>();
        versionsOne.put("forestry", "4.2.5");
        versionsOne.put("gendustry", "1.9.13");
        Map<String, String> versionsTwo = new LinkedHashMap<>();
        versionsTwo.put("gendustry", "1.9.13");
        versionsTwo.put("forestry", "4.2.5");
        BeeCatalog first = new BeeCatalog(List.of(C, A, B), List.of(ba, ab), List.of(pa), versionsOne);
        BeeCatalog second = new BeeCatalog(Set.of(B, C, A), List.of(ab, ba), List.of(pa), versionsTwo);
        assertEquals(first.version(), second.version());
        assertEquals(64, first.version().length());
        assertTrue(first.version().matches("[0-9a-f]{64}"));
        assertEquals(SourceStatus.READY, first.status());
        assertEquals(List.of("forestry", "gendustry"), new ArrayList<>(first.sourceVersions().keySet()));
        assertEquals(List.of(A, B, C), new ArrayList<>(first.species()));
        assertTrue(first.knowsSpecies(B));
        assertFalse(first.knowsSpecies(BeeSpeciesId.of("forestry", "speciesZ")));
        assertFalse(first.knowsSpecies(null));

        List<String> changed = new ArrayList<>();
        changed.add(new BeeCatalog(List.of(A, B, C), List.of(ab, ba), List.of(pa),
                Map.of("forestry", "4.2.6", "gendustry", "1.9.13")).version());
        changed.add(new BeeCatalog(List.of(A, B, C), List.of(ab, ba), List.of(pa),
                Map.of("forestry", "4.2.5", "gendustry", "1.9.14")).version());
        changed.add(new BeeCatalog(List.of(A, B, C, BeeSpeciesId.of("forestry", "speciesD")), List.of(ab, ba),
                List.of(pa), versionsTwo).version());
        changed.add(new BeeCatalog(List.of(A, B, C), List.of(
                rule(A, B, C, List.of(Condition.observed("day")), 0.2d, "v1"), ba), List.of(pa), versionsTwo).version());
        changed.add(new BeeCatalog(List.of(A, B, C), List.of(
                rule(A, B, C, List.of(Condition.unknown("day")), 0.1d, "v1"), ba), List.of(pa), versionsTwo).version());
        changed.add(new BeeCatalog(List.of(A, B, C), List.of(ab, ba), List.of(
                product(A, "minecraft:honeyDrop", 1, 0.6d, "v1")), versionsTwo).version());
        changed.add(new BeeCatalog(List.of(A, B, C), List.of(ab, ba), List.of(pa), versionsTwo, SourceStatus.PARTIAL,
                List.of()).version());
        for (String version : changed) {
            assertNotEquals(first.version(), version);
        }
    }

    @Test
    void violationsOfDeclaredSpeciesAndDuplicateSignaturesAreRejected() {
        BeeMutationRule ab = rule(A, B, C, List.of(), null, "v1");
        BeeCatalog catalog = new BeeCatalog(List.of(A, B, C), List.of(ab), List.of(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(A, B), List.of(ab), List.of(),
                Map.of()));
        BeeSpeciesId undeclared = BeeSpeciesId.of("forestry", "speciesUndeclared");
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(A, B), List.of(
                rule(A, B, undeclared, List.of(), null, "v1")), List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(A, B, C), List.of(ab, ab),
                List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(A, B, C), List.of(ab),
                List.of(product(A, "minecraft:honeyDrop", 1, null, "v1"),
                        product(A, "minecraft:honeyDrop", 1, null, "v1")), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(A), List.of(), List.of(
                product(C, "minecraft:honeyDrop", 1, null, "v1")), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(), List.of(), List.of(),
                Map.of("Forestry", "4.2.5")));
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(), List.of(), List.of(),
                Map.of("forestry", "")));
        assertThrows(IllegalArgumentException.class, () -> new BeeCatalog(List.of(), List.of(), List.of(),
                Map.of("forestry", "bad\u0001version")));
        assertThrows(NullPointerException.class, () -> new BeeCatalog(null, List.of(), List.of(), Map.of()));
        assertThrows(NullPointerException.class, () -> new BeeCatalog(List.of(), List.of(), List.of(), null));
        assertEquals(1, catalog.rulesProducing(C).size());
        assertTrue(catalog.rulesProducing(A).isEmpty());
        assertEquals(List.of(), catalog.productsFor(A));
        assertTrue(catalog.productsFor(null).isEmpty());
        assertTrue(catalog.rulesProducing(null).isEmpty());
    }

    @Test
    void catalogCollectionsAreImmutableAndLookupsAreStable() {
        BeeMutationRule first = rule(A, B, C, List.of(), null, "v1");
        BeeMutationRule second = rule(B, C, A, List.of(), 0.25d, "v1");
        BeeProductRule pa = product(A, "minecraft:honeyDrop", 2, null, "v1");
        BeeProductRule pb = product(B, "forestry:beeComb", 1, 0.75d, "v1");
        BeeCatalog catalog = new BeeCatalog(List.of(A, B, C), List.of(second, first), List.of(pb, pa),
                Map.of("forestry", "4.2.5"));
        assertThrows(UnsupportedOperationException.class, () -> catalog.species().add(A));
        assertThrows(UnsupportedOperationException.class, () -> catalog.rules().clear());
        assertThrows(UnsupportedOperationException.class, () -> catalog.products().clear());
        assertThrows(UnsupportedOperationException.class, () -> catalog.sourceVersions().put("x", "y"));
        assertEquals(List.of(C), catalog.rulesProducing(C).stream().map(BeeMutationRule::child).toList());
        assertEquals(first, catalog.rulesProducing(C).get(0));
        assertEquals(List.of(pa), catalog.productsFor(A));
        assertEquals(List.of(pb), catalog.productsFor(B));
        assertEquals("forestry:speciesA+forestry:speciesB->forestry:speciesC@forestry:v1",
                catalog.rulesProducing(C).get(0).signature());
    }

    @Test
    void emptyAndPartialCatalogsCarryStatusAndDiagnostics() {
        BeeDiagnostic missing = BeeDiagnostics.of(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE, "optionalModAbsent:forestry");
        BeeCatalog unavailable = BeeCatalog.empty(SourceStatus.UNAVAILABLE, List.of(missing, missing));
        assertEquals(SourceStatus.UNAVAILABLE, unavailable.status());
        assertFalse(unavailable.usable());
        assertTrue(unavailable.species().isEmpty());
        assertTrue(unavailable.rules().isEmpty());
        assertTrue(unavailable.products().isEmpty());
        assertEquals(1, unavailable.diagnostics().size());
        assertEquals("optionalModAbsent:forestry", unavailable.diagnostics().get(0).detail());
        assertTrue(unavailable.diagnosticCodes().contains("RTS-BEES-101"));
        assertEquals(64, unavailable.version().length());
        BeeCatalog disabled = BeeCatalog.empty(SourceStatus.DISABLED, List.of());
        assertFalse(disabled.usable());
        assertTrue(disabled.diagnostics().isEmpty());
        assertNotEquals(unavailable.version(), disabled.version());
        BeeCatalog partial = new BeeCatalog(List.of(A), List.of(), List.of(), Map.of("forestry", "4.2.5"),
                SourceStatus.PARTIAL, List.of(BeeDiagnostics.of(BeeDiagnostics.REFLECTION_DEGRADED, "memberMissing")));
        assertTrue(partial.usable());
        assertEquals(1, partial.diagnostics().size());
    }
}
