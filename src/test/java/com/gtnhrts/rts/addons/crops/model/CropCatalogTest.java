package com.gtnhrts.rts.addons.crops.model;

import static com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.crops.model.CropDataSource.Snapshot;
import com.gtnhrts.rts.addons.crops.model.CropDataSource.Status;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P121 catalog/model value validation, source merging, conflicts, provenance and version digests. */
final class CropCatalogTest {

    private static MutationRule rule(String id, CropSpeciesId a, CropSpeciesId b, CropSpeciesId child,
            double weight, String sourceId, String version) {
        return new MutationRule(id, ParentPair.of(a, b), child, CropStats.ZERO, null, weight, sourceId, version);
    }

    private static Snapshot ready(String sourceId, String version, List<CropSpecies> species,
            List<MutationRule> rules, String... diagnostics) {
        return Snapshot.ready(sourceId, version, species, rules, List.of(diagnostics));
    }

    @Test
    void canonicalIdsPairsStatsAndTiersRejectInvalidOrNonCanonicalValues() {
        CropSpeciesId a = CropSpeciesId.of("test", "alpha");
        CropSpeciesId b = CropSpeciesId.of("test", "beta");
        assertEquals("test:alpha", a.canonical());
        assertEquals(a, CropSpeciesId.parse("test:alpha"));
        assertTrue(CropSpeciesId.isValid("cropsnh:potato"));
        assertFalse(CropSpeciesId.isValid("Test:alpha"));
        assertFalse(CropSpeciesId.isValid("test:Alpha"));
        assertFalse(CropSpeciesId.isValid("test:"));
        assertFalse(CropSpeciesId.isValid("test:a:b"));
        assertFalse(CropSpeciesId.isValid("test:../escape"));
        assertThrows(IllegalArgumentException.class, () -> CropSpeciesId.parse("NoColon"));
        assertThrows(IllegalArgumentException.class, () -> CropSpeciesId.of("test", "Bad Name"));
        assertTrue(a.compareTo(b) < 0);

        assertEquals(ParentPair.of(a, b), ParentPair.of(b, a));
        assertEquals(a, ParentPair.of(b, a).first());
        assertEquals(b, ParentPair.of(b, a).second());
        assertEquals("test:alpha+test:beta", ParentPair.of(b, a).canonical());
        assertTrue(ParentPair.of(a, b).contains(a));
        assertFalse(ParentPair.of(a, b).contains(CropSpeciesId.of("test", "gamma")));
        assertEquals(ParentPair.of(a, a), ParentPair.of(a, a));

        assertEquals(1, CropTier.first().level());
        assertEquals(100, CropTier.of(100).level());
        assertThrows(IllegalArgumentException.class, () -> CropTier.of(0));
        assertThrows(IllegalArgumentException.class, () -> CropTier.of(101));
        assertEquals(CropStats.ZERO, CropStats.of(0, 0, 0));
        assertTrue(CropStats.ZERO.isZero());
        assertTrue(CropStats.of(5, 6, 7).meets(CropStats.of(5, 5, 5)));
        assertFalse(CropStats.of(4, 6, 7).meets(CropStats.of(5, 5, 5)));
        assertThrows(IllegalArgumentException.class, () -> CropStats.of(-1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> CropStats.of(0, 32, 0));
    }

    @Test
    void requirementSpeciesAndRuleValueObjectsAreDataDrivenImmutableAndValidated() {
        CropRequirement req = requirement(3, 9, CropRequirement.LightChannel.ANY);
        assertEquals(Set.of(FARMLAND), req.soil().allowedBlockIds());
        assertEquals(3, req.soil().minMoisture());
        assertEquals(4, req.water().horizontalRadius());
        assertEquals(0, req.water().minDy());
        assertEquals(1, req.water().maxDy());
        assertEquals(9, req.light().minStrength());
        assertThrows(UnsupportedOperationException.class, () -> req.soil().allowedBlockIds().add("test:x"));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Soil.of(Set.of(), 0));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Soil.of(Set.of("BadId"), 0));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Soil.of(Set.of(FARMLAND), 8));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Water.of(Set.of(), 4, 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Water.of(Set.of(WATER), -1, 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Water.of(Set.of(WATER), 17, 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Water.of(Set.of(WATER), 4, 2, 1));
        assertThrows(IllegalArgumentException.class,
                () -> CropRequirement.Light.of(16, CropRequirement.LightChannel.SKY));
        assertThrows(NullPointerException.class,
                () -> CropRequirement.Light.of(9, null));

        // Input block ids are normalized to a deterministic immutable sorted set.
        CropRequirement multi = new CropRequirement(
                CropRequirement.Soil.of(new LinkedHashSet<>(List.of("test:z", FARMLAND, "test:a")), 0),
                CropRequirement.Water.of(Set.of(WATER), 4, 0, 1),
                CropRequirement.Light.of(0, CropRequirement.LightChannel.BLOCK));
        assertEquals(List.of("minecraft:farmland", "test:a", "test:z"),
                new ArrayList<>(multi.soil().allowedBlockIds()));

        CropSpecies species = species("alpha", req);
        assertEquals("rts.crops.model.species.alpha", species.nameKey());
        assertEquals(1, species.seedKeys().size());
        assertEquals(1, species.productKeys().size());
        assertEquals("test", species.sourceId());
        assertEquals("v1", species.sourceVersion());
        assertThrows(UnsupportedOperationException.class, () -> species.seedKeys().clear());
        assertThrows(UnsupportedOperationException.class, () -> species.productKeys().clear());
        assertThrows(IllegalArgumentException.class, () -> new CropSpecies(sp("x"), "display name with spaces",
                CropTier.first(), CropStats.ZERO, List.of(key("test:a")), List.of(key("test:b")), req, "test", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new CropSpecies(sp("x"), "rts.crops.species.x",
                CropTier.first(), CropStats.ZERO, List.of(), List.of(key("test:b")), req, "test", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new CropSpecies(sp("x"), "rts.crops.species.x",
                CropTier.first(), CropStats.ZERO, List.of(key("test:a"), key("test:a")),
                List.of(key("test:b")), req, "test", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new CropSpecies(sp("x"), "rts.crops.species.x",
                CropTier.first(), CropStats.ZERO, List.of(key("test:a")), List.of(key("test:a")),
                req, "Bad Source", "v1"));
        assertThrows(IllegalArgumentException.class, () -> new CropSpecies(sp("x"), "rts.crops.species.x",
                CropTier.first(), CropStats.ZERO, List.of(key("test:a")), List.of(key("test:b")),
                req, "test", ""));

        MutationRule rule = new MutationRule("rule-1", ParentPair.of(CropSpeciesId.of("test", "beta"),
                CropSpeciesId.of("test", "alpha")), CropSpeciesId.of("test", "child"), CropStats.of(2, 3, 4),
                req, 0.25d, "test", "v1");
        assertEquals(ParentPair.of(CropSpeciesId.of("test", "alpha"), CropSpeciesId.of("test", "beta")),
                rule.parents());
        assertEquals(0.25d, rule.weight());
        assertEquals("rule-1@test:v1", rule.signature());
        assertTrue(rule.requiresParentStats());
        assertEquals(new MutationCandidate(rule), new MutationCandidate(rule));
        assertEquals(0.25d, new MutationCandidate(rule).weight());
        for (double bad : List.of(0.0d, -1.0d, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException.class, () -> new MutationRule("rule-1",
                    ParentPair.of(CropSpeciesId.of("test", "alpha"), CropSpeciesId.of("test", "beta")),
                    CropSpeciesId.of("test", "child"), CropStats.ZERO, null, bad, "test", "v1"));
        }
        assertThrows(IllegalArgumentException.class, () -> new MutationRule("bad rule id",
                ParentPair.of(CropSpeciesId.of("test", "alpha"), CropSpeciesId.of("test", "beta")),
                CropSpeciesId.of("test", "child"), CropStats.ZERO, null, 1.0d, "test", "v1"));
    }

    @Test
    void catalogBuildSortsContentTracksSourcesAndDigestsDeterministically() {
        CropSpeciesId a = sp("alpha");
        CropSpeciesId b = sp("beta");
        CropSpeciesId c = sp("gamma");
        CropSpecies speciesA = species("alpha", simpleRequirement(), "base", "1.0");
        CropSpecies speciesB = species("beta", simpleRequirement(), "base", "1.0");
        CropSpecies speciesC = species("gamma", simpleRequirement(), "base", "1.0");
        MutationRule r1 = rule("r1", b, a, c, 0.5d, "base", "1.0");
        MutationRule r2 = rule("r2", a, b, c, 2.0d, "base", "1.0");
        Snapshot base = ready("base", "1.0", List.of(speciesC, speciesA, speciesB), List.of(r2, r1));
        Snapshot optional = ready("cropsnh", "2.0.0", List.of(), List.of(), "cropsNhMappedWarning");

        CropCatalog one = CropCatalog.build(List.of(base, optional));
        CropCatalog two = CropCatalog.build(List.of(base, optional));
        assertEquals(one.version(), two.version());
        assertEquals(one.digest(), one.version());
        assertEquals(64, one.version().length());
        assertTrue(one.version().matches("[0-9a-f]{64}"));
        assertEquals(List.of(a, b, c), one.species().stream().map(CropSpecies::id).toList());
        assertEquals(speciesA, one.speciesById(a).orElseThrow());
        assertTrue(one.speciesById(sp("missing")).isEmpty());
        assertTrue(one.speciesById(null).isEmpty());
        assertEquals(List.of(r1, r2), one.mutationsFor(ParentPair.of(a, b)));
        assertEquals(List.of(r1, r2), one.mutationsFor(ParentPair.of(b, a)));
        assertEquals(List.of(r1, r2), one.mutationsFor(b, a));
        assertTrue(one.mutationsFor(a, c).isEmpty());
        assertTrue(one.mutationsFor((ParentPair) null).isEmpty());
        assertTrue(one.mutationsFor((CropSpeciesId) null, a).isEmpty());
        assertEquals(List.of("base", "cropsnh"), one.availableSources());
        assertTrue(one.hasSource("base"));
        assertFalse(one.hasSource("unknown"));
        assertEquals(List.of("cropsNhMappedWarning"), one.diagnostics());
        assertEquals(2, one.sources().size());
        assertEquals("base", one.sources().get(0).sourceId());
        assertEquals(Status.READY, one.sources().get(0).status());
        assertTrue(one.sources().get(0).digest().matches("[0-9a-f]{64}"));
        assertTrue(one.usable());
        assertThrows(UnsupportedOperationException.class, () -> one.species().clear());
        assertThrows(UnsupportedOperationException.class, () -> one.mutationsFor(a, b).clear());
        assertThrows(UnsupportedOperationException.class, () -> one.availableSources().clear());
        assertThrows(UnsupportedOperationException.class, () -> one.sources().clear());

        // Source registration order does not change the digest when there are no conflicts.
        assertEquals(one.version(), CropCatalog.build(List.of(optional, base)).version());

        // Any content change changes the digest.
        Set<String> versions = new TreeSet<>();
        versions.add(one.version());
        versions.add(CropCatalog.build(List.of(ready("base", "1.1", List.of(
                species("alpha", simpleRequirement(), "base", "1.1"),
                species("beta", simpleRequirement(), "base", "1.1"),
                species("gamma", simpleRequirement(), "base", "1.1")),
                List.of(rule("r1", b, a, c, 0.5d, "base", "1.1"), rule("r2", a, b, c, 2.0d, "base", "1.1"))),
                optional)).version());
        versions.add(CropCatalog.build(List.of(ready("base", "1.0", List.of(speciesA, speciesB, speciesC),
                List.of(r1, rule("r2", a, b, c, 2.5d, "base", "1.0"))), optional)).version());
        versions.add(CropCatalog.build(List.of(ready("base", "1.0", List.of(speciesA, speciesB, speciesC),
                List.of(r1, r2)), ready("cropsnh", "2.0.1", List.of(), List.of()))).version());
        versions.add(CropCatalog.build(List.of(ready("base", "1.0", List.of(speciesA, speciesB, speciesC,
                species("delta", requirement(1, 9, CropRequirement.LightChannel.BLOCK), "base", "1.0")),
                List.of(r1, r2)), optional)).version());
        versions.add(CropCatalog.build(List.of(base, Snapshot.unavailable("cropsnh", "2.0.0",
                "optionalSourceUnavailable:cropsnh:missing"))).version());
        assertEquals(6, versions.size());
    }

    @Test
    void duplicatesAndConflictsAreRejectedDiagnosedAndNeverOverwritten() {
        CropSpeciesId a = sp("alpha");
        CropSpeciesId b = sp("beta");
        CropSpeciesId c = sp("gamma");
        CropSpecies baseA = species("alpha", requirement(0, 9, CropRequirement.LightChannel.ANY), "base", "1.0");
        CropSpecies optionalA = species("alpha", requirement(7, 15, CropRequirement.LightChannel.BLOCK),
                "cropsnh", "2.0.0");
        CropSpecies optionalB = species("beta", simpleRequirement(), "cropsnh", "2.0.0");
        CropSpecies wrongProvenance = species("gamma", simpleRequirement(), "other_source", "2.0.0");
        MutationRule baseRule = rule("shared-rule", a, b, b, 1.0d, "base", "1.0");
        MutationRule optionalRule = rule("shared-rule", a, a, c, 3.0d, "cropsnh", "2.0.0");
        MutationRule unknownSpeciesRule = rule("ghost-rule", a, CropSpeciesId.of("test", "ghost"), c, 1.0d,
                "base", "1.0");
        MutationRule wrongRuleProvenance = rule("wrong-source", a, b, c, 1.0d, "other_source", "2.0.0");

        Snapshot base = ready("base", "1.0", List.of(baseA), List.of(baseRule, unknownSpeciesRule),
                "baseWarning");
        Snapshot optional = ready("cropsnh", "2.0.0", List.of(optionalA, optionalB, optionalA, wrongProvenance),
                List.of(optionalRule, wrongRuleProvenance), "optionalWarning");
        CropCatalog catalog = CropCatalog.build(List.of(base, optional));

        // One species entry per id; the first declaration (base) stays intact and is never overwritten.
        assertEquals(2, catalog.species().size());
        assertEquals(baseA, catalog.speciesById(a).orElseThrow());
        assertEquals(0, catalog.speciesById(a).orElseThrow().requirement().soil().minMoisture());
        assertEquals(optionalB, catalog.speciesById(b).orElseThrow());
        assertTrue(catalog.speciesById(c).isEmpty(), "undeclared species is not created from a rule");
        assertEquals(1, catalog.mutationsFor(a, b).stream().filter(r -> r.ruleId().equals("shared-rule")).count());
        assertEquals("base", catalog.mutationsFor(a, b).get(0).sourceId());
        assertTrue(catalog.mutationsFor(a, a).isEmpty());
        assertTrue(catalog.diagnostics().contains("duplicateSpecies:" + a.canonical()));
        assertTrue(catalog.diagnostics().contains("speciesSourceMismatch:" + c.canonical()));
        assertTrue(catalog.diagnostics().contains("duplicateMutationRule:shared-rule"));
        assertTrue(catalog.diagnostics().contains("mutationSourceMismatch:wrong-source"));
        assertTrue(catalog.diagnostics().contains("mutationUnknownSpecies:ghost-rule"));
        assertTrue(catalog.diagnostics().contains("baseWarning"));
        assertTrue(catalog.diagnostics().contains("optionalWarning"));
        assertEquals(List.of("base", "cropsnh"), catalog.availableSources());

        // Duplicate source ids are diagnosed and the duplicate snapshot is ignored.
        CropCatalog duplicateSource = CropCatalog.build(List.of(
                ready("base", "1.0", List.of(species("alpha", simpleRequirement(), "base", "1.0")), List.of()),
                ready("base", "9.9", List.of(species("beta", simpleRequirement(), "base", "9.9")), List.of())));
        assertTrue(duplicateSource.diagnostics().contains("duplicateSource:base"));
        assertEquals(1, duplicateSource.species().size());
        assertEquals(sp("alpha"), duplicateSource.species().iterator().next().id());

        // Non-ready snapshots never leak entries and keep their diagnostics.
        CropCatalog unavailable = CropCatalog.build(List.of(
                Snapshot.unavailable("base", "1.0", "baseOffline")));
        assertFalse(unavailable.usable());
        assertTrue(unavailable.species().isEmpty());
        assertEquals(List.of("baseOffline"), unavailable.diagnostics());
        assertEquals(List.of(Status.UNAVAILABLE), unavailable.sources().stream().map(CropCatalog.SourceInfo::status).toList());
        CropCatalog disabledSnapshot = CropCatalog.build(List.of(Snapshot.disabled("base", "1.0")));
        assertTrue(disabledSnapshot.diagnostics().contains("sourceUnavailable:base"));
        assertEquals(CropCatalog.disabled().version(), CropCatalog.disabled().version());
        assertTrue(CropCatalog.disabled().diagnostics().contains("moduleDisabled"));
        assertFalse(CropCatalog.disabled().usable());
        assertTrue(CropCatalog.unavailable("custom").diagnostics().contains("custom"));
    }

    @Test
    void registryHandlesDisabledBaseFailureOptionalFailureAndFreshRebuilds() {
        CropSpeciesId a = sp("alpha");
        CropSpeciesId b = sp("beta");
        CropSpecies baseSpecies = species("alpha", simpleRequirement(), "base", "1.0");
        CropSpecies optionalSpecies = species("beta", simpleRequirement(), "cropsnh", "2.0.0");
        AtomicInteger baseLoads = new AtomicInteger();
        AtomicInteger optionalLoads = new AtomicInteger();
        CropDataSource base = new CropDataSource() {
            @Override
            public String sourceId() {
                return "base";
            }

            @Override
            public Snapshot load() {
                baseLoads.incrementAndGet();
                return ready("base", "1.0", List.of(baseSpecies), List.of());
            }
        };
        CropDataSource optional = new CropDataSource() {
            @Override
            public String sourceId() {
                return "cropsnh";
            }

            @Override
            public Snapshot load() {
                optionalLoads.incrementAndGet();
                return ready("cropsnh", "2.0.0", List.of(optionalSpecies), List.of());
            }
        };

        // Disabled registry builds no catalog entries and probes no source at all.
        CropCatalogRegistry disabled = CropCatalogRegistry.disabled(base);
        assertFalse(disabled.enabled());
        CropCatalog disabledCatalog = disabled.catalog();
        assertFalse(disabledCatalog.usable());
        assertTrue(disabledCatalog.diagnostics().contains("moduleDisabled"));
        assertEquals(0, baseLoads.get());
        assertEquals(0, optionalLoads.get());

        CropCatalogRegistry registry = new CropCatalogRegistry(base, List.of(optional), true);
        CropCatalog first = registry.catalog();
        CropCatalog second = registry.catalog();
        assertEquals(2, baseLoads.get());
        assertEquals(2, optionalLoads.get());
        assertEquals(List.of("base", "cropsnh"), first.availableSources());
        assertEquals(first.version(), second.version());
        assertEquals(Set.of(a, b), Set.of(first.speciesById(a).orElseThrow().id(),
                first.speciesById(b).orElseThrow().id()));

        // Optional source load exception/failure is isolated; the base catalog still works.
        CropDataSource brokenOptional = new CropDataSource() {
            @Override
            public String sourceId() {
                return "cropsnh";
            }

            @Override
            public Snapshot load() {
                throw new IllegalStateException("secret boom text");
            }
        };
        CropCatalog isolated = new CropCatalogRegistry(base, List.of(brokenOptional), true).catalog();
        assertEquals(List.of("base"), isolated.availableSources());
        assertTrue(isolated.diagnostics().contains("sourceLoadFailed:cropsnh"));
        assertFalse(isolated.diagnostics().stream().anyMatch(token -> token.contains("secret") || token.contains("boom")));
        assertTrue(isolated.speciesById(a).isPresent());
        assertEquals(Status.UNAVAILABLE, isolated.sources().stream()
                .filter(info -> info.sourceId().equals("cropsnh")).findFirst().orElseThrow().status());

        CropDataSource nullOptional = new CropDataSource() {
            @Override
            public String sourceId() {
                return "cropsnh";
            }

            @Override
            public Snapshot load() {
                return null;
            }
        };
        CropCatalog nullHandled = new CropCatalogRegistry(base, List.of(nullOptional), true).catalog();
        assertTrue(nullHandled.diagnostics().contains("sourceLoadReturnedNull:cropsnh"));

        CropDataSource mismatchOptional = new CropDataSource() {
            @Override
            public String sourceId() {
                return "cropsnh";
            }

            @Override
            public Snapshot load() {
                return ready("other", "2.0.0", List.of(), List.of());
            }
        };
        CropCatalog mismatched = new CropCatalogRegistry(base, List.of(mismatchOptional), true).catalog();
        assertTrue(mismatched.diagnostics().contains("sourceIdMismatch:other"));

        // Base failure does not crash; optional sources are not loaded when base is unavailable.
        int before = optionalLoads.get();
        CropDataSource brokenBase = new CropDataSource() {
            @Override
            public String sourceId() {
                return "base";
            }

            @Override
            public Snapshot load() {
                throw new IllegalStateException("base broke");
            }
        };
        CropCatalog baseFailed = new CropCatalogRegistry(brokenBase, List.of(optional), true).catalog();
        assertFalse(baseFailed.usable());
        assertTrue(baseFailed.diagnostics().contains("sourceLoadFailed:base"));
        assertEquals(before, optionalLoads.get());
        assertTrue(baseFailed.species().isEmpty());

        // Optional appearance changes the digest even though the base is identical.
        CropCatalog withoutOptional = new CropCatalogRegistry(base, List.of(), true).catalog();
        assertNotEquals(withoutOptional.version(), first.version());
    }

    @Test
    void snapshotAndSnapshotReadyValidateImmutableCollections() {
        Snapshot ready = Snapshot.ready("base", "1.0", List.of(
                species("alpha", simpleRequirement()), species("beta", simpleRequirement())), List.of(),
                List.of("z", "a", "a"));
        assertEquals("base", ready.sourceId());
        assertEquals(List.of("a", "z"), ready.diagnostics());
        assertThrows(UnsupportedOperationException.class, () -> ready.species().clear());
        assertThrows(UnsupportedOperationException.class, () -> ready.diagnostics().clear());
        CropCatalog mismatch = CropCatalog.build(List.of(Snapshot.ready("base", "1.0",
                List.of(species("alpha", simpleRequirement())), List.of(), List.of())));
        assertTrue(mismatch.diagnostics().contains("speciesSourceMismatch:" + sp("alpha").canonical()));
        assertThrows(IllegalArgumentException.class, () -> new Snapshot("base", "1.0", Status.UNAVAILABLE,
                List.of(species("alpha", simpleRequirement())), List.of(), List.of("x")));
        assertThrows(IllegalArgumentException.class, () -> Snapshot.ready("Bad Source", "1.0", List.of(), List.of(),
                List.of()));
        assertThrows(IllegalArgumentException.class, () -> Snapshot.ready("base", "1.0", List.of(), List.of(),
                List.of("bad\ntoken")));
        assertThrows(NullPointerException.class, () -> CropCatalog.build(null));
        assertThrows(NullPointerException.class, () -> new CropCatalogRegistry(null, List.of(), true));
        assertThrows(NullPointerException.class, () -> new CropCatalogRegistry(
                CropDataSource.base("base", "1.0", List.of(), List.of()), java.util.Arrays.asList((CropDataSource) null),
                true));
        assertEquals(List.of(), CropDataSource.base("base", "1.0", List.of(), List.of()).load().species());
        assertEquals(Status.UNAVAILABLE,
                CropDataSource.unavailable("base", "1.0", "offline").load().status());
    }
}
