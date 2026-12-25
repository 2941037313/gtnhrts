package com.gtnhrts.rts.addons.bees.model.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.bees.model.BeeCatalog;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeHiveState;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.addons.bees.model.BeeRoute;
import com.gtnhrts.rts.addons.bees.model.BeeRoutePlanner;
import com.gtnhrts.rts.addons.bees.model.BeeSourcePolicy;
import com.gtnhrts.rts.addons.bees.model.BeeSpeciesId;
import com.gtnhrts.rts.addons.bees.model.source.OptionalModProbe.ProbeResult;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P125 boundary 1/3/8/9: absent mods degrade explicitly and never affect unrelated sources. */
final class ForestryAbsentDegradeTest {

    private static final WorldPos POS = new WorldPos(0, new BlockPos(4, 70, -8));

    private static final class AbsentLoader extends ClassLoader {
        final AtomicInteger loads = new AtomicInteger();

        AbsentLoader() {
            super(null);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            loads.incrementAndGet();
            throw new ClassNotFoundException(name);
        }
    }

    private static WorldSnapshot snapshot(BlockView... blocks) {
        WorldPos origin = new WorldPos(0, new BlockPos(0, 64, 0));
        return new WorldSnapshot(1L, 0, 25L, new Observation(25L, 1L, "test", Confidence.OBSERVED),
                new PlayerView(origin, origin, BlockFace.NORTH, true, false, 0L), List.of(blocks), List.of());
    }

    private static BlockView block(WorldPos pos, boolean loaded, String blockId) {
        return new BlockView(pos.pos(), blockId, "", loaded, false, false, false, false, false, Set.of(),
                new Observation(25L, 1L, "test", Confidence.OBSERVED));
    }

    @Test
    void disabledSourceNeitherProbesNorReadsAndKeepsItsStatus() {
        AbsentLoader loader = new AbsentLoader();
        AtomicInteger versionCalls = new AtomicInteger();
        ForestryBeeSource source = new ForestryBeeSource(loader, id -> {
            versionCalls.incrementAndGet();
            return "4.2.5";
        }, () -> {
            throw new IllegalStateException("main-thread guard must not be consulted while disabled");
        }, false, null);

        ProbeResult probe = source.probe();
        assertEquals(BeeDiagnostics.SourceStatus.DISABLED, probe.status());
        assertFalse(probe.usable());
        assertTrue(probe.diagnostics().isEmpty());
        BeeCatalog catalog = source.catalog();
        assertEquals(BeeDiagnostics.SourceStatus.DISABLED, catalog.status());
        assertFalse(catalog.usable());
        assertTrue(catalog.species().isEmpty());
        assertTrue(catalog.diagnostics().isEmpty());
        assertEquals(64, catalog.version().length());

        WorldSnapshot snapshot = snapshot(block(POS, true, "forestry:apiary"));
        BeeHiveModel hive = source.readHive(catalog, snapshot, POS, new Object());
        assertEquals(BeeHiveState.UNKNOWN, hive.state());
        assertFalse(hive.loaded());
        assertFalse(hive.emptyConfirmed());
        assertEquals(BeeDiagnostics.SourceStatus.DISABLED, hive.sourceStatus());
        assertTrue(hive.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertEquals(0, loader.loads.get());
        assertEquals(0, versionCalls.get());
    }

    @Test
    void absentForestryCatalogIsUnavailableWith101AndEmptyData() {
        AbsentLoader loader = new AbsentLoader();
        ForestryBeeSource source = ForestryBeeSource.enabled(loader, id -> "4.2.5", () -> true, null);
        ProbeResult probe = source.probe();
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, probe.status());
        assertEquals(List.of("RTS-BEES-101"), probe.diagnostics().stream().map(d -> d.code()).toList());
        assertEquals("optionalModAbsent:forestry", probe.diagnostics().get(0).detail());
        assertEquals("4.2.5", probe.version());
        assertEquals(1, loader.loads.get());

        BeeCatalog catalog = source.catalog();
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, catalog.status());
        assertFalse(catalog.usable());
        assertTrue(catalog.species().isEmpty());
        assertTrue(catalog.rules().isEmpty());
        assertTrue(catalog.products().isEmpty());
        assertTrue(catalog.diagnosticCodes().contains(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE));
        assertEquals("optionalModAbsent:forestry", catalog.diagnostics().get(0).detail());
        assertEquals(64, catalog.version().length());
        // probe() is not cached across calls (no static or hidden cache): catalog() probes again,
        // and neither call attempted API reflection beyond the presence class.
        assertEquals(2, loader.loads.get());
        assertFalse(ForestryBeeSource.disabled().enabled());
        assertTrue(ForestryBeeSource.enabled(loader, null, () -> true, null).enabled());
    }

    @Test
    void loadedForestryHiveWithoutModIsUnknownPartialNeverEmpty() {
        AbsentLoader loader = new AbsentLoader();
        ForestryBeeSource source = ForestryBeeSource.enabled(loader, id -> "4.2.5", () -> true, null);
        WorldSnapshot snapshot = snapshot(block(POS, true, "forestry:apiary"));
        BeeHiveModel hive = source.readHive(source.catalog(), snapshot, POS, null);
        assertTrue(hive.loaded());
        assertEquals(BeeHiveState.UNKNOWN, hive.state());
        assertFalse(hive.emptyConfirmed());
        assertFalse(hive.actionable());
        assertEquals(Confidence.UNKNOWN, hive.confidence());
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, hive.sourceStatus());
        assertTrue(hive.hasDiagnostic(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE));
        assertTrue(hive.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
    }

    @Test
    void unloadedMissingOrForeignDimensionHivesAreNeverReadOrForced() {
        AbsentLoader loader = new AbsentLoader();
        ForestryBeeSource source = ForestryBeeSource.enabled(loader, id -> "4.2.5", () -> true, null);
        BeeCatalog catalog = BeeCatalog.empty(BeeDiagnostics.SourceStatus.UNAVAILABLE,
                List.of(BeeDiagnostics.of(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE, "optionalModAbsent:forestry")));

        // Unloaded placeholder (even with a forestry-looking id) is not read.
        WorldSnapshot unloadedSnapshot = snapshot(block(POS, false, "forestry:apiary"));
        BeeHiveModel unloaded = source.readHive(catalog, unloadedSnapshot, POS, new Object());
        assertEquals(BeeHiveState.UNKNOWN, unloaded.state());
        assertFalse(unloaded.loaded());
        assertTrue(unloaded.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertEquals(0, loader.loads.get());

        // Block absent from the snapshot is not forced to load.
        WorldPos elsewhere = new WorldPos(0, new BlockPos(40, 70, 40));
        BeeHiveModel missing = source.readHive(catalog, snapshot(block(POS, true, "forestry:apiary")), elsewhere,
                new Object());
        assertEquals(BeeHiveState.UNKNOWN, missing.state());
        assertFalse(missing.loaded());
        assertTrue(missing.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertEquals(0, loader.loads.get());

        // A position in another dimension than the snapshot is inconsistent -> 108 + 103.
        WorldPos otherDimension = new WorldPos(1, POS.pos());
        BeeHiveModel foreign = source.readHive(catalog, snapshot(block(POS, true, "forestry:apiary")),
                otherDimension, new Object());
        assertEquals(BeeHiveState.UNKNOWN, foreign.state());
        assertFalse(foreign.loaded());
        assertTrue(foreign.hasDiagnostic(BeeDiagnostics.SNAPSHOT_STALE));
        assertTrue(foreign.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertEquals(0, loader.loads.get());

        // A loaded block of an unrelated family is not assumed to be a Forestry apiary.
        WorldSnapshot stoneSnapshot = snapshot(block(POS, true, "minecraft:stone"));
        BeeHiveModel stone = source.readHive(catalog, stoneSnapshot, POS, new Object());
        assertEquals(BeeHiveState.UNKNOWN, stone.state());
        assertTrue(stone.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));
        assertEquals(0, loader.loads.get());
    }

    @Test
    void gendustryAbsentIsUnavailable101WhileCropsNhAbsenceHasNoEffectOnBeeDecisions() {
        AbsentLoader gendustryLoader = new AbsentLoader();
        GendustryBeeSource gendustry = GendustryBeeSource.enabled(gendustryLoader, id -> "1.9.13", () -> true, null);
        ProbeResult gendustryProbe = gendustry.probe();
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, gendustryProbe.status());
        assertEquals("RTS-BEES-101", gendustryProbe.diagnostics().get(0).code());
        assertEquals("optionalModAbsent:gendustry", gendustryProbe.diagnostics().get(0).detail());
        BeeCatalog extension = gendustry.extensionCatalog();
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, extension.status());
        assertTrue(extension.diagnosticCodes().contains(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE));
        assertTrue(extension.species().isEmpty());

        // A loaded industrial apiary without Gendustry is UNKNOWN, never guessed as a plain apiary.
        WorldSnapshot snapshot = snapshot(block(POS, true, "gendustry:apiary"));
        BeeHiveModel hive = gendustry.readHive(extension, snapshot, POS, null);
        assertEquals(BeeHiveState.UNKNOWN, hive.state());
        assertFalse(hive.emptyConfirmed());
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, hive.sourceStatus());
        assertTrue(hive.hasDiagnostic(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE));
        assertTrue(hive.hasDiagnostic(BeeDiagnostics.HIVE_UNREADABLE));

        // CropsNH absence returns the key unchanged, with no diagnostic and no effect on planning.
        AbsentLoader cropsLoader = new AbsentLoader();
        CropsNhKeySource cropsNh = CropsNhKeySource.enabled(cropsLoader, id -> "2.0.0", () -> true);
        ProbeResult cropsProbe = cropsNh.probe();
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, cropsProbe.status());
        assertEquals("optionalModAbsent:cropsnh", cropsProbe.diagnostics().get(0).detail());
        ResourceAmount amount = ResourceAmount.items(ItemKey.of("forestry:beeComb", 2, ""), 4L);
        CropsNhKeySource.Alignment alignment = cropsNh.align(amount);
        assertSame(amount, alignment.amount());
        assertFalse(alignment.aligned());
        assertEquals(BeeDiagnostics.SourceStatus.UNAVAILABLE, alignment.cropsNhStatus());
        assertTrue(alignment.diagnostics().isEmpty());

        BeeSpeciesId a = BeeSpeciesId.of("forestry", "speciesA");
        BeeSpeciesId b = BeeSpeciesId.of("forestry", "speciesB");
        BeeSpeciesId c = BeeSpeciesId.of("forestry", "speciesC");
        BeeCatalog catalog = new BeeCatalog(List.of(a, b, c),
                List.of(new com.gtnhrts.rts.addons.bees.model.BeeMutationRule(a, b, c, List.of(), null, "test", "v1")),
                List.of(), Map.of("test", "v1"));
        BeeStock stock = BeeStock.of(List.of(
                new com.gtnhrts.rts.addons.bees.model.BeeUnit(ItemKey.of("test:bee", 0, "a"),
                        a, BeeUnitKind.PRINCESS, com.gtnhrts.rts.addons.bees.model.BeeGenome.empty(),
                        com.gtnhrts.rts.addons.bees.model.BeeEvidence.observed("test", "v1", 25L,
                                Confidence.OBSERVED, "")),
                new com.gtnhrts.rts.addons.bees.model.BeeUnit(ItemKey.of("test:bee", 0, "b"),
                        b, BeeUnitKind.DRONE, com.gtnhrts.rts.addons.bees.model.BeeGenome.empty(),
                        com.gtnhrts.rts.addons.bees.model.BeeEvidence.observed("test", "v1", 25L,
                                Confidence.OBSERVED, ""))), List.of());
        BeeRoute route = BeeRoutePlanner.plan(catalog, stock, c, BeeSourcePolicy.none());
        assertTrue(route.found());
        assertEquals(1, route.steps().size());
        assertTrue(route.uncertainties().isEmpty());
        assertFalse(route.hasDiagnostic(BeeDiagnostics.OPTIONAL_MOD_UNAVAILABLE));
        assertFalse(route.hasDiagnostic(BeeDiagnostics.IDENTITY_UNKNOWN));

        CropsNhKeySource disabledCrops = CropsNhKeySource.disabled();
        assertFalse(disabledCrops.enabled());
        assertEquals(BeeDiagnostics.SourceStatus.DISABLED, disabledCrops.probe().status());
        CropsNhKeySource.Alignment disabledAlignment = disabledCrops.align(amount);
        assertFalse(disabledAlignment.aligned());
        assertTrue(disabledAlignment.diagnostics().isEmpty());
        assertFalse(GendustryBeeSource.disabled().enabled());
        assertEquals(BeeDiagnostics.SourceStatus.DISABLED, GendustryBeeSource.disabled().probe().status());
    }

    @Test
    void snapshotHelpersAndModelDistinguishUnloadedFromEmpty() {
        BeeHiveModel unloaded = BeeHiveModel.unloaded(POS, com.gtnhrts.rts.addons.bees.model.BeeHiveKind.APIARY, 25L,
                BeeDiagnostics.SourceStatus.PARTIAL, List.of());
        assertFalse(unloaded.emptyConfirmed());
        assertEquals(0, unloaded.dim());
        assertThrows(NullPointerException.class,
                () -> ForestryBeeSource.enabled(null, null, () -> true, null));
        assertThrows(NullPointerException.class, () -> GendustryBeeSource.enabled(null, null, () -> true, null));
        assertThrows(NullPointerException.class, () -> CropsNhKeySource.enabled(null, null, () -> true));
        assertThrows(NullPointerException.class, () -> CropsNhKeySource.enabled(new AbsentLoader(), null, null).align(null));
    }
}
