package com.gtnhrts.rts.step1.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.automation.plan.PlanSnapshotSource;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaCraftingIndex;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanFingerprint;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSnapshotSource;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Snapshot assembly tests: exact stock, unknown stock, goal exclusion, stations and fingerprints. */
final class RecipePlanSnapshotSourceTest {
    private final AtomicLong generation = new AtomicLong(1L);
    private final AtomicLong revision = new AtomicLong(7L);
    private final AtomicLong tick = new AtomicLong(100L);
    private final PlanFixtures.FakeStock stock = new PlanFixtures.FakeStock();
    private final PlanFixtures.FakeStations stations = new PlanFixtures.FakeStations();
    private final VanillaCraftingIndex index = new VanillaCraftingIndex(
            ctx -> PlanFixtures.furnaceSnapshot());
    private final RecipePlanSnapshotSource source = new RecipePlanSnapshotSource("world:test",
            generation::get, revision::get, tick::get, stations, stock, index);
    private final RecipeId furnaceId = PlanFixtures.furnaceRecipeId(index);

    RecipePlanSnapshotSourceTest() {
        stock.replace(PlanFixtures.COBBLE, 8);
        stock.with(PlanFixtures.COBBLE_NBT, 3);
        stock.with(PlanFixtures.FURNACE, 1);
        stations.snapshot = PlanFixtures.defaultStations(7L, 100L);
    }

    @Test
    void capturePinsRecipeExcludesGoalAndKeepsExactNbtStockSeparate() {
        RecipePlanSnapshotSource.Capture capture = source.capture(furnaceId, 2).orElseThrow();
        assertEquals(2, capture.quantity());
        assertEquals(2, capture.goalAmount());
        assertEquals(PlanFixtures.FURNACE, capture.outputKey());
        assertEquals(1, capture.outputPerCraft());
        assertEquals(100L, capture.tick());
        assertTrue(capture.stockKnown());
        assertTrue(capture.stationsTrusted());
        assertEquals("", capture.stockUnknownReason());
        assertEquals(PlanFixtures.TABLE_ID, capture.stationId());
        assertEquals(PlanFixtures.CHEST_ID, capture.storageId(), "player inventory entry is not a storage target");

        PlanSnapshotSource.Snapshot snapshot = capture.snapshot();
        assertEquals(1L, snapshot.generation());
        assertEquals(7L, snapshot.worldRevision());
        assertEquals(7L, snapshot.observation().worldRevision());
        assertEquals(100L, snapshot.observation().observedAtTick());
        assertEquals(Confidence.OBSERVED, snapshot.observation().confidence());
        assertTrue(snapshot.confirmedStockKnown());
        assertEquals(Map.of(PlanFixtures.COBBLE, 8, PlanFixtures.COBBLE_NBT, 3),
                snapshot.confirmedStock(), "goal excluded; plain and NBT cobblestone stay separate keys");
        assertFalse(snapshot.confirmedStock().containsKey(PlanFixtures.FURNACE));
        assertEquals(1, snapshot.stations().size());
        assertEquals(PlanFixtures.TABLE_ID, snapshot.stations().get(0).id().value());
        assertEquals(furnaceId.canonical(), snapshot.policy().pins().get(PlanFixtures.FURNACE).canonical());
        assertEquals(1, snapshot.catalog().recipes().size());
        assertEquals(furnaceId, snapshot.catalog().recipes().get(0).id());
        assertEquals("step1.vanilla.crafting", snapshot.catalog().catalogId());
        assertEquals(1L, snapshot.catalog().revision());
        assertEquals(7L, snapshot.topology().observation().worldRevision());

        // Identical facts produce identical fingerprints.
        RecipePlanFingerprint fingerprint = capture.fingerprint();
        assertEquals("world:test", fingerprint.worldKey());
        assertEquals(1L, fingerprint.generation());
        assertEquals(7L, fingerprint.worldRevision());
        assertTrue(fingerprint.stockKnown());
        assertEquals(1L, fingerprint.catalogRevision());
        RecipePlanSnapshotSource.Capture again = source.capture(furnaceId, 2).orElseThrow();
        assertEquals(fingerprint, again.fingerprint());
        assertTrue(fingerprint.matches(again.fingerprint()));
        assertEquals("", fingerprint.mismatch(again.fingerprint()));

        // Exact NBT counts never merge into the plain key: plain and NBT cobble stay separate.
        assertEquals(8, snapshot.confirmedStock().get(PlanFixtures.COBBLE));
        assertEquals(3, snapshot.confirmedStock().get(PlanFixtures.COBBLE_NBT));

        stock.replace(PlanFixtures.COBBLE, 7);
        stock.with(PlanFixtures.COBBLE_NBT, 3);
        stock.with(PlanFixtures.FURNACE, 1);
        RecipePlanSnapshotSource.Capture changedStock = source.capture(furnaceId, 2).orElseThrow();
        assertEquals("stock", fingerprint.mismatch(changedStock.fingerprint()));
    }

    @Test
    void unknownStockStaysUnknownAndNeverZeroFillsTheSnapshot() {
        stock.known = false;
        stock.unknownReason = "rts.step1.stock.not_checked";
        RecipePlanSnapshotSource.Capture capture = source.capture(furnaceId, 1).orElseThrow();
        assertFalse(capture.stockKnown());
        assertFalse(capture.snapshot().confirmedStockKnown());
        assertTrue(capture.snapshot().confirmedStock().isEmpty(),
                "unknown stock must not be exposed as zero/partial counts");
        assertEquals(Confidence.UNKNOWN, capture.snapshot().observation().confidence());
        assertEquals("rts.step1.stock.not_checked", capture.stockUnknownReason());
        // Returning to known stock changes the fingerprint's known flag.
        RecipePlanFingerprint unknown = capture.fingerprint();
        stock.known = true;
        RecipePlanSnapshotSource.Capture known = source.capture(furnaceId, 1).orElseThrow();
        assertEquals("stockKnown", unknown.mismatch(known.fingerprint()));
    }

    @Test
    void partialStationScanIsUntrustedAndNotReportedAsNoStation() {
        stations.available = false;
        stations.snapshot = PlanFixtures.stationSnapshot(7L, 100L, List.of(),
                PlanFixtures.defaultStorage(7L), false, List.of("RTS-WORLD-002"));
        RecipePlanSnapshotSource.Capture capture = source.capture(furnaceId, 1).orElseThrow();
        assertTrue(capture.stockKnown());
        assertFalse(capture.stationsTrusted());
        assertTrue(capture.snapshot().stations().isEmpty());
        assertEquals(Confidence.UNKNOWN, capture.snapshot().observation().confidence());
        assertTrue(capture.fingerprint().stationDigest().startsWith(
                RecipePlanSnapshotSource.UNTRUSTED_STATION_PREFIX));
        assertEquals(List.of("RTS-WORLD-002"), capture.stationStatusCodes());
        // Once trusted again, the station digest changes and the old preview stale reason is stations.
        RecipePlanFingerprint untrusted = capture.fingerprint();
        stations.available = true;
        stations.snapshot = PlanFixtures.defaultStations(7L, 100L);
        RecipePlanSnapshotSource.Capture trusted = source.capture(furnaceId, 1).orElseThrow();
        assertTrue(trusted.stationsTrusted());
        assertEquals("stations", untrusted.mismatch(trusted.fingerprint()));
        assertEquals(1, trusted.snapshot().stations().size());
    }

    @Test
    void worldGenerationStorageAndCatalogChangesAreVisibleInTheFingerprint() {
        RecipePlanSnapshotSource.Capture base = source.capture(furnaceId, 1).orElseThrow();
        RecipePlanFingerprint fingerprint = base.fingerprint();

        revision.set(8L);
        stations.snapshot = PlanFixtures.defaultStations(8L, 100L);
        assertEquals("worldRevision", fingerprint.mismatch(
                source.capture(furnaceId, 1).orElseThrow().fingerprint()));

        revision.set(7L);
        stations.snapshot = PlanFixtures.defaultStations(7L, 100L);
        generation.set(2L);
        assertEquals("generation", fingerprint.mismatch(
                source.capture(furnaceId, 1).orElseThrow().fingerprint()));

        generation.set(1L);
        stations.snapshot = PlanFixtures.stationSnapshot(7L, 100L,
                List.of(PlanFixtures.craftingStation(100L, 7L)),
                List.of(new com.gtnhrts.rts.automation.step1.contract.Step1StationSource.StorageCatalogEntry(
                        "st1:other_chest", "vanilla.chest", "vanilla.chest", "0", 9, 64, 9, true,
                        java.util.OptionalInt.empty(), "")),
                true, List.of());
        assertEquals("storage", fingerprint.mismatch(
                source.capture(furnaceId, 1).orElseThrow().fingerprint()));

        stations.snapshot = PlanFixtures.defaultStations(7L, 100L);
        index.refresh(101L);
        assertEquals("catalogRevision", fingerprint.mismatch(
                source.capture(furnaceId, 1).orElseThrow().fingerprint()));
    }

    @Test
    void otherQueriesAndGoalAwareReadUseTheSameRealIndex() {
        assertEquals(furnaceId, source.capture(furnaceId, 1).orElseThrow().recipeId());
        assertTrue(source.capture(RecipeId.parse("vanilla:crafting/shaped/3x3/0000000000000000"), 1).isEmpty());
        assertTrue(source.capture(furnaceId, 0).isEmpty());
        assertTrue(source.capture(furnaceId, 65).isEmpty());

        PlanSnapshotSource.Snapshot forGoal = source.read(new Goal(PlanFixtures.FURNACE, 1)).orElseThrow();
        assertEquals(1, forGoal.catalog().recipes().size());
        assertFalse(forGoal.confirmedStock().containsKey(PlanFixtures.FURNACE));
        assertTrue(forGoal.policy().pins().containsKey(PlanFixtures.FURNACE));
        assertEquals(8, forGoal.confirmedStock().get(PlanFixtures.COBBLE));

        PlanSnapshotSource.Snapshot unpinned = source.read().orElseThrow();
        assertTrue(unpinned.policy().pins().isEmpty());
        assertTrue(unpinned.confirmedStock().containsKey(PlanFixtures.FURNACE));
        assertEquals(1, unpinned.catalog().recipes().size());
    }
}
