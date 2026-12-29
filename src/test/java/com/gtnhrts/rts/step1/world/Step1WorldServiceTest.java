package com.gtnhrts.rts.step1.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource.Snapshot;
import com.gtnhrts.rts.automation.step1.contract.Step1StationSource.StorageCatalogEntry;
import com.gtnhrts.rts.automation.step1.world.Step1WorldDiscovery;
import com.gtnhrts.rts.automation.step1.world.Step1WorldService;
import com.gtnhrts.rts.automation.step1.world.Step1WorldStatus;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaStorageIds;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * W2 headless evidence: real WorldQuery + StorageDiscoveryService + StationScanner + P029/P040
 * target/standing stack over the in-memory {@link WorldFixture}. No live client, no container open,
 * no item counts and no click are involved (knownCount stays empty everywhere).
 */
final class Step1WorldServiceTest {

    // ------------------------------------------------------------------ discovery

    @Test
    void discoversChestAndCraftingTableWithStableTargetsAndNoContentRead() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2).table(-3, 1);
        assertTrue(f.service.refresh());
        assertTrue(f.service.available());
        assertEquals(List.of(), f.service.statusCodes());

        Snapshot snapshot = f.service.snapshot().orElseThrow();
        assertTrue(snapshot.complete());
        assertFalse(snapshot.stations().isEmpty());
        assertEquals(f.revision(), snapshot.worldRevision());
        assertEquals(f.tick.get(), snapshot.tick());
        assertEquals(Confidence.OBSERVED, snapshot.observation().confidence());
        assertEquals(snapshot.worldRevision(), snapshot.observation().worldRevision());
        assertEquals(snapshot.tick(), snapshot.observation().observedAtTick());
        assertEquals(25, f.service.scopeKey().length());
        assertTrue(f.service.scopeKey().startsWith("w"));
        assertEquals(f.service.scopeKey(), f.service.scopeKey());

        // Catalog: player entry (informational) + the real chest; counts are never read here.
        StorageCatalogEntry player = entry(snapshot, "player");
        StorageCatalogEntry chest = entry(snapshot, "vanilla.chest");
        assertEquals(2, snapshot.storageEntries().size());
        assertEquals("player.inventory", player.providerId());
        assertEquals("st1:", player.storageId().substring(0, 4));
        assertTrue(player.reachable());
        for (StorageCatalogEntry entry : snapshot.storageEntries()) {
            assertTrue(entry.knownCount().isEmpty(), "W2 never opens containers or reads counts");
            assertEquals("0", entry.dimKey());
        }
        String chestId = VanillaStorageIds.encodeBlock(f.service.scopeKey(), VanillaKind.CHEST, 0, 3, 65, 2).value();
        assertEquals(chestId, chest.storageId());
        assertEquals("vanilla.chest", chest.kind());
        assertEquals("vanilla.chest", chest.providerId());
        assertEquals(3, chest.x());
        assertEquals(65, chest.y());
        assertEquals(2, chest.z());
        assertTrue(chest.reachable());
        assertEquals("", chest.reasonKey());

        // Stations: only usable crafting.table / vanilla.furnace block stations are exposed.
        assertEquals(1, snapshot.stations().size());
        assertEquals(snapshot.stations(), f.service.stations(), "stations() mirrors snapshot().stations()");
        Station table = snapshot.stations().get(0);
        assertEquals("crafting.table@0:-3,65,1", table.id().value());
        assertEquals("crafting.table", table.spec().machineGroup());
        assertEquals(Optional.of(table), f.service.craftingTable());
        assertEquals(Optional.of(table), f.service.station(table.id()));

        InteractionTarget tableTarget = f.service.targetFor(table).orElseThrow();
        assertEquals(new WorldPos(0, new BlockPos(-3, 65, 1)), tableTarget.pos());
        assertEquals(BlockFace.UP, tableTarget.face());
        assertEquals("vanilla.crafting_table", tableTarget.expectedType());
        assertEquals(Step1WorldService.TARGET_MAX_REACH_MM, tableTarget.maxReachMm());
        assertTrue(tableTarget.requiredCapabilities().isEmpty());

        StorageRef chestRef = ref(chestId, "vanilla.chest");
        InteractionTarget chestTarget = f.service.targetFor(chestRef).orElseThrow();
        assertEquals(new WorldPos(0, new BlockPos(3, 65, 2)), chestTarget.pos());
        assertEquals(BlockFace.UP, chestTarget.face());
        assertEquals("vanilla.chest", chestTarget.expectedType());
        assertEquals(chestTarget, f.service.windowDirectory().targetFor(chestRef).orElseThrow());

        // Player inventory is never a clickable block target.
        assertTrue(f.service.targetFor(ref(player.storageId(), "player.inventory")).isEmpty());

        // Lazy standing spots: P040 nearest-first, bounded and deterministic.
        List<StandingSpot> spots = f.service.standingSpots(chestTarget);
        assertFalse(spots.isEmpty());
        assertTrue(spots.size() <= 8);
        assertEquals(spots, f.service.standingSpots(chestTarget));
        assertEquals(spots, f.service.standingSpots(chestTarget));
        assertEquals(new BlockPos(2, 65, 2), spots.get(0).feet().pos(),
                "cheapest P040 spot is the adjacent west cell");
        for (int i = 1; i < spots.size(); i++) {
            assertTrue(spots.get(i - 1).cost() <= spots.get(i).cost(), "nearest-first order");
        }
        for (StandingSpot spot : spots) {
            assertEquals(0, spot.feet().dimension());
            assertEquals(WorldFixture.FEET_Y, spot.feet().pos().y());
            assertTrue(spot.facing() != BlockFace.UP && spot.facing() != BlockFace.DOWN);
            assertTrue(spot.eyeReach() > 0.0d && spot.eyeReach() <= 4.5d);
            assertTrue(spot.aimY() == 66.0d, "UP face aim height");
        }
        assertFalse(f.service.standingSpots(tableTarget).isEmpty());

        WorldSnapshot worldSnapshot = f.service.worldSnapshot().orElseThrow();
        assertEquals(f.revision(), worldSnapshot.revision());
        assertEquals(new WorldPos(0, new BlockPos(0, 65, 0)), f.service.playerFeet().orElseThrow());
        assertEquals(new WorldPos(0, new BlockPos(0, 65, 0)), worldSnapshot.player().feet());
    }

    @Test
    void doubleChestIsRemappedToDoubleKindAndStorageId() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2).chest(4, 2);
        assertTrue(f.service.refresh());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        StorageCatalogEntry doubleChest = entry(snapshot, "vanilla.double_chest");
        assertEquals(2, snapshot.storageEntries().size());
        assertEquals("vanilla.double_chest", doubleChest.kind());
        assertEquals("vanilla.double_chest", doubleChest.providerId());
        assertEquals(VanillaStorageIds.encodeBlock(f.service.scopeKey(), VanillaKind.DOUBLE_CHEST, 0, 3, 65, 2)
                .value(), doubleChest.storageId());
        assertEquals(3, doubleChest.x());
        assertEquals(2, doubleChest.z());
        assertTrue(doubleChest.reachable());

        StorageRef doubleRef = ref(doubleChest.storageId(), "vanilla.double_chest");
        InteractionTarget target = f.service.targetFor(doubleRef).orElseThrow();
        assertEquals("vanilla.double_chest", target.expectedType());
        assertEquals(new WorldPos(0, new BlockPos(3, 65, 2)), target.pos());
        assertFalse(f.service.standingSpots(target).isEmpty());
        // A double chest must not be addressed as a single chest.
        assertTrue(f.service.targetFor(ref(doubleChest.storageId(), "vanilla.chest")).isEmpty());
    }

    @Test
    void trappedDoubleChestAlsoUsesDoubleKind() {
        WorldFixture f = new WorldFixture();
        f.target(3, WorldFixture.FEET_Y, 2, WorldFixture.trappedChest());
        f.target(4, WorldFixture.FEET_Y, 2, WorldFixture.trappedChest());
        assertTrue(f.service.refresh());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        StorageCatalogEntry entry = entry(snapshot, "vanilla.double_chest");
        assertEquals(VanillaStorageIds.encodeBlock(f.service.scopeKey(), VanillaKind.DOUBLE_CHEST, 0, 3, 65, 2)
                .value(), entry.storageId());
        assertTrue(f.service.targetFor(ref(entry.storageId(), "vanilla.double_chest")).isPresent());
    }

    @Test
    void trappedChestHopperAndFurnaceKindsWithFurnaceAsStorageAndStation() {
        WorldFixture f = new WorldFixture();
        f.target(3, WorldFixture.FEET_Y, 2, WorldFixture.trappedChest());
        f.target(5, WorldFixture.FEET_Y, 2, WorldFixture.hopper());
        f.furnace(-3, 2);
        assertTrue(f.service.refresh());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        assertEquals(4, snapshot.storageEntries().size());
        StorageCatalogEntry trapped = entry(snapshot, "vanilla.trapped_chest");
        assertEquals(VanillaStorageIds.encodeBlock(f.service.scopeKey(), VanillaKind.TRAPPED_CHEST, 0, 3, 65, 2)
                .value(), trapped.storageId());
        StorageCatalogEntry hopper = entry(snapshot, "vanilla.hopper");
        assertEquals(VanillaStorageIds.encodeBlock(f.service.scopeKey(), VanillaKind.HOPPER, 0, 5, 65, 2)
                .value(), hopper.storageId());
        StorageCatalogEntry furnace = entry(snapshot, "vanilla.furnace");
        assertEquals(VanillaStorageIds.encodeBlock(f.service.scopeKey(), VanillaKind.FURNACE, 0, -3, 65, 2)
                .value(), furnace.storageId());

        for (String provider : List.of("vanilla.trapped_chest", "vanilla.hopper", "vanilla.furnace")) {
            StorageCatalogEntry entry = entry(snapshot, provider);
            StorageRef ref = ref(entry.storageId(), provider);
            InteractionTarget target = f.service.targetFor(ref).orElseThrow();
            assertEquals(provider, target.expectedType());
            assertFalse(f.service.standingSpots(target).isEmpty());
        }

        // The furnace is both a container target and the vanilla.furnace block station.
        assertEquals(Optional.empty(), f.service.craftingTable());
        assertEquals(1, snapshot.stations().size());
        Station station = snapshot.stations().get(0);
        assertEquals("vanilla.furnace@0:-3,65,2", station.id().value());
        assertEquals("vanilla.furnace", station.spec().machineGroup());
        InteractionTarget stationTarget = f.service.targetFor(station).orElseThrow();
        assertEquals("vanilla.furnace", stationTarget.expectedType());
        assertEquals(stationTarget, f.service.targetFor(ref(furnace.storageId(), "vanilla.furnace")).orElseThrow());
    }

    @Test
    void unknownStorageEntriesStayNonTargetableWithoutInvalidatingTheScan() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2).table(-3, 1);
        f.source.putBlock(5, WorldFixture.FEET_Y, 2, WorldFixture.solid("mod:drawer", true));
        f.tile(5, WorldFixture.FEET_Y, 2, "mod:drawer", "drawers.tile", true);
        f.source.putBlock(6, WorldFixture.FEET_Y, 2, WorldFixture.solid("mod:generic", true));
        f.tile(6, WorldFixture.FEET_Y, 2, "mod:generic", "generic.tile", false);
        assertTrue(f.service.refresh());
        assertTrue(f.service.available());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        assertTrue(snapshot.complete());
        assertEquals(List.of(), f.service.statusCodes(),
                "an unclassified drawer is a per-entry unknown, not a world-level unknown");

        StorageCatalogEntry unknown = entry(snapshot, "unknown");
        assertEquals("unknown", unknown.kind());
        assertEquals("unknown", unknown.providerId());
        assertFalse(unknown.reachable());
        assertEquals("RTS-RES-003", unknown.reasonKey());
        assertTrue(unknown.storageId().startsWith("st1:"));
        assertTrue(unknown.knownCount().isEmpty());
        // Non-inventory tiles are not catalogued at all.
        assertTrue(snapshot.storageEntries().stream().noneMatch(e -> e.x() == 6 && e.z() == 2));

        StorageRef unknownRef = ref(unknown.storageId(), "unknown");
        assertTrue(f.service.targetFor(unknownRef).isEmpty());
        // The real chest and table remain reachable and trusted despite the unknown drawer.
        StorageCatalogEntry chest = entry(snapshot, "vanilla.chest");
        assertTrue(f.service.targetFor(ref(chest.storageId(), "vanilla.chest")).isPresent());
        assertEquals(1, snapshot.stations().size());
        assertEquals(1, f.service.stations().size());
    }

    @Test
    void radiusIsBoundedAndConfigurable() {
        WorldFixture narrow = new WorldFixture(8);
        narrow.chest(9, 0);
        assertTrue(narrow.service.refresh());
        assertEquals(1, narrow.service.snapshot().orElseThrow().storageEntries().size(),
                "a chest 9 blocks away is outside radius 8");
        assertTrue(narrow.service.targetFor(ref(chestId(narrow, 9, 0), "vanilla.chest")).isEmpty());

        WorldFixture wide = new WorldFixture(12);
        wide.chest(9, 0);
        assertTrue(wide.service.refresh());
        assertTrue(wide.service.available());
        Snapshot snapshot = wide.service.snapshot().orElseThrow();
        assertEquals(2, snapshot.storageEntries().size());
        assertTrue(snapshot.complete());
        assertTrue(wide.service.targetFor(ref(chestId(wide, 9, 0), "vanilla.chest")).isPresent());
        assertEquals(List.of(), wide.service.statusCodes());

        assertThrows(IllegalArgumentException.class, () -> new WorldFixture(17));
        assertThrows(IllegalArgumentException.class, () -> new WorldFixture(-1));
    }

    // ------------------------------------------------------------------ unloaded / unscanned / unknown

    @Test
    void unloadedChunksArePartialAndNeverReportedAsEmptyOk() {
        WorldFixture f = new WorldFixture(8, false); // only chunk (0,0) loaded
        f.chest(3, 2);
        assertFalse(f.service.refresh());
        assertFalse(f.service.available());
        Snapshot partial = f.service.snapshot().orElseThrow();
        assertFalse(partial.complete(), "partial coverage must not claim completeness");
        assertEquals(Confidence.UNKNOWN, partial.observation().confidence());
        List<String> codes = f.service.statusCodes();
        assertTrue(codes.contains(Step1WorldStatus.UNLOADED), "unloaded must be explicit: " + codes);
        assertFalse(codes.contains(Step1WorldStatus.NOT_SCANNED));
        assertFalse(codes.contains(Step1WorldStatus.UNKNOWN));
        assertTrue(partial.storageEntries().stream().anyMatch(e -> "vanilla.chest".equals(e.kind())),
                "loaded facts are still reported");
        assertTrue(f.service.targetFor(ref(chestId(f, 3, 2), "vanilla.chest")).isEmpty(),
                "P040 refuses an untrusted observation; the chest is not reported reachable");
        StorageCatalogEntry chest = entry(partial, "vanilla.chest");
        assertFalse(chest.reachable());
        assertFalse(chest.knownCount().isPresent());

        // Loading the remaining chunks makes the same scan complete; no stale partial fact remains.
        f.loadChunk(-1, 0).loadChunk(0, -1).loadChunk(-1, -1);
        assertTrue(f.service.refresh());
        assertTrue(f.service.available());
        assertTrue(f.service.snapshot().orElseThrow().complete());
        assertEquals(List.of(), f.service.statusCodes());
        assertTrue(f.service.targetFor(ref(chestId(f, 3, 2), "vanilla.chest")).isPresent());
    }

    @Test
    void unscannedAndDisposedAreDistinctFromAnEmptyWorld() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        String refId = chestId(f, 3, 2);
        StorageRef ref = ref(refId, "vanilla.chest");

        assertFalse(f.service.available());
        assertEquals(List.of(Step1WorldStatus.NOT_SCANNED), f.service.statusCodes());
        assertTrue(f.service.snapshot().isEmpty());
        assertTrue(f.service.worldSnapshot().isEmpty());
        assertTrue(f.service.playerFeet().isEmpty());
        assertTrue(f.service.targetFor(ref).isEmpty());
        assertTrue(f.service.standingSpots(new InteractionTarget(new WorldPos(0, new BlockPos(3, 65, 2)),
                BlockFace.UP, "vanilla.chest", Set.of(), 4500L)).isEmpty());
        assertTrue(f.service.craftingTable().isEmpty());

        assertTrue(f.service.install());
        assertTrue(f.service.available());
        assertTrue(f.service.targetFor(ref).isPresent());

        f.service.dispose();
        assertTrue(f.service.disposed());
        assertFalse(f.service.available());
        assertEquals(List.of(Step1WorldStatus.NOT_SCANNED), f.service.statusCodes());
        assertTrue(f.service.snapshot().isEmpty());
        assertTrue(f.service.worldSnapshot().isEmpty());
        assertTrue(f.service.playerFeet().isEmpty());
        assertTrue(f.service.targetFor(ref).isEmpty());
        f.tick.set(50L);
        f.service.onTick();
        assertTrue(f.service.snapshot().isEmpty(), "a disposed service must not rescan");
        assertFalse(f.service.refresh());
        assertTrue(f.service.snapshot().isEmpty());

        // Re-install on the same world scans again; nothing from before the dispose leaks.
        assertTrue(f.service.install());
        assertTrue(f.service.available());
        assertTrue(f.service.targetFor(ref).isPresent());
    }

    @Test
    void refreshFailureClearsToUnknownNotEmpty() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        StorageRef ref = ref(chestId(f, 3, 2), "vanilla.chest");
        assertTrue(f.service.install());
        assertTrue(f.service.targetFor(ref).isPresent());
        f.sink.clear();

        // Player disappears (world unload): definite unknown, empty snapshot, no stale catalog.
        f.source.player(null);
        assertFalse(f.service.refresh());
        assertFalse(f.service.available());
        assertEquals(List.of(Step1WorldStatus.UNKNOWN), f.service.statusCodes());
        assertTrue(f.service.snapshot().isEmpty(), "failure must not expose an empty-but-OK catalog");
        assertTrue(f.service.worldSnapshot().isEmpty());
        assertTrue(f.service.playerFeet().isEmpty());
        assertTrue(f.service.targetFor(ref).isEmpty());
        assertTrue(f.service.craftingTable().isEmpty());
        assertTrue(f.service.standingSpots(new InteractionTarget(new WorldPos(0, new BlockPos(3, 65, 2)),
                BlockFace.UP, "vanilla.chest", Set.of(), 4500L)).isEmpty(),
                "a failed refresh publishes no target/standing facts");
        List<DiagnosticEvent> events = f.sink.events();
        assertTrue(events.stream().anyMatch(e -> Step1WorldStatus.UNKNOWN.equals(e.reasonCode())),
                "failure is diagnosable");
        assertTrue(events.stream().allMatch(e -> e.fields().values().stream()
                .noneMatch(v -> v.contains("secret") || v.contains("Exception"))),
                "diagnostics never carry raw exception text");

        // World identity unavailable is also a failure, not an empty world.
        f.source.player(WorldFixture.playerAt(0, WorldFixture.FEET_Y, 0));
        f.source.identity(null);
        assertFalse(f.service.refresh());
        assertEquals(List.of(Step1WorldStatus.UNKNOWN), f.service.statusCodes());
        assertTrue(f.service.snapshot().isEmpty());

        // Recovery publishes fresh facts again.
        f.source.identity(WorldFixture.IDENTITY);
        assertTrue(f.service.refresh());
        assertTrue(f.service.available());
        assertEquals(List.of(), f.service.statusCodes());
        assertTrue(f.service.targetFor(ref).isPresent());
    }

    @Test
    void throwingWorldQueryBecomesUnknownWithoutLeakingTheException() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        WorldQuery broken = new WorldQuery() {
            @Override
            public WorldSnapshot snapshot(ViewScope scope) {
                throw new IllegalStateException("raw-secret-world-error");
            }

            @Override
            public long revision() {
                return 0L;
            }
        };
        var discovery = Step1WorldDiscovery.newDiscovery(broken, f.tiles,
                Step1WorldDiscovery.stableScopeKeys(f.source), f.sink);
        Step1WorldService service = new Step1WorldService(broken, f.source, discovery, f.ticker, f.sink, 8);
        assertFalse(service.refresh());
        assertFalse(service.available());
        assertEquals(List.of(Step1WorldStatus.UNKNOWN), service.statusCodes());
        assertTrue(service.snapshot().isEmpty());
        assertTrue(service.worldSnapshot().isEmpty());
        List<DiagnosticEvent> events = f.sink.events();
        DiagnosticEvent last = events.get(events.size() - 1);
        assertEquals(Step1WorldStatus.UNKNOWN, last.reasonCode());
        assertEquals("exception", last.fields().get("reason"));
        assertTrue(events.stream().allMatch(e -> e.fields().values().stream()
                .noneMatch(v -> v.contains("raw-secret"))));
    }

    // ------------------------------------------------------------------ target / standing verification

    @Test
    void blockedChestIsNeverReportedReachable() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        enclose(3, 2, f);
        StorageRef ref = ref(chestId(f, 3, 2), "vanilla.chest");
        assertTrue(f.service.refresh());
        assertTrue(f.service.available(), "the scan itself is complete; the chest is simply unreachable");
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        assertTrue(snapshot.complete());
        StorageCatalogEntry chest = entry(snapshot, "vanilla.chest");
        assertFalse(chest.reachable(), "prechecked target with no standing spot is not reachable");
        assertEquals(Step1WorldStatus.NOT_REACHABLE, chest.reasonKey());
        assertTrue(f.service.statusCodes().contains(Step1WorldStatus.NOT_REACHABLE));
        assertTrue(f.service.targetFor(ref).isEmpty());
        InteractionTarget manual = new InteractionTarget(new WorldPos(0, new BlockPos(3, 65, 2)),
                BlockFace.UP, "vanilla.chest", Set.of(), 4500L);
        assertTrue(f.service.standingSpots(manual).isEmpty());
        assertTrue(f.service.standingSpots(manual).isEmpty(), "blocked stays blocked, never guessed");
    }

    @Test
    void lazyTargetVerificationFlipsUnverifiedTargetToUnreachableAndBack() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        f.service.setMaxReachPrechecks(0);
        enclose(3, 2, f);
        StorageRef ref = ref(chestId(f, 3, 2), "vanilla.chest");
        assertTrue(f.service.refresh());
        Snapshot before = f.service.snapshot().orElseThrow();
        StorageCatalogEntry chest = entry(before, "vanilla.chest");
        assertTrue(chest.reachable(), "block-level mapping before lazy reach verification");
        assertEquals("", chest.reasonKey());
        assertFalse(f.service.statusCodes().contains(Step1WorldStatus.NOT_REACHABLE),
                "nothing was standing-verified yet, so no unreachable conclusion is published");

        // Lazy verification computes P040 standing spots from the stored observation: blocked => fail.
        assertTrue(f.service.targetFor(ref).isEmpty());
        assertTrue(f.service.standingSpots(new InteractionTarget(new WorldPos(0, new BlockPos(3, 65, 2)),
                BlockFace.UP, "vanilla.chest", Set.of(), 4500L)).isEmpty());
        Snapshot after = f.service.snapshot().orElseThrow();
        StorageCatalogEntry blocked = entry(after, "vanilla.chest");
        assertFalse(blocked.reachable());
        assertEquals(Step1WorldStatus.NOT_REACHABLE, blocked.reasonKey());
        assertTrue(f.service.statusCodes().contains(Step1WorldStatus.NOT_REACHABLE));

        // Opening the pocket and rescanning makes it reachable again; the lazy cache is per scan.
        f.removeBlock(3, WorldFixture.FEET_Y + 1, 2); // remove the cap above the chest
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                f.removeBlock(3 + dx, WorldFixture.FEET_Y, 2 + dz);
                f.removeBlock(3 + dx, WorldFixture.FEET_Y + 1, 2 + dz);
            }
        }
        assertTrue(f.service.refresh());
        assertTrue(f.service.targetFor(ref).isPresent());
        assertTrue(entry(f.service.snapshot().orElseThrow(), "vanilla.chest").reachable());
        assertEquals(List.of(), f.service.statusCodes());
    }

    @Test
    void targetForFailsClosedWhenTargetRemovedOrReplaced() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        StorageRef ref = ref(chestId(f, 3, 2), "vanilla.chest");
        assertTrue(f.service.refresh());
        assertTrue(f.service.targetFor(ref).isPresent());

        // Removed without a rescan: live block check reports absent, never the old target.
        f.removeBlock(3, WorldFixture.FEET_Y, 2);
        assertTrue(f.service.targetFor(ref).isEmpty());
        StorageCatalogEntry absent = entry(f.service.snapshot().orElseThrow(), "vanilla.chest");
        assertFalse(absent.reachable());
        assertEquals("RTS-INT-001", absent.reasonKey());
        assertTrue(f.service.statusCodes().contains(Step1WorldStatus.NOT_REACHABLE));

        // Restore + rescan: reachable again.
        f.target(3, WorldFixture.FEET_Y, 2, WorldFixture.chest());
        assertTrue(f.service.refresh());
        assertTrue(f.service.targetFor(ref).isPresent());

        // Replaced by a different block without a rescan: type mismatch, not a chest target.
        f.target(3, WorldFixture.FEET_Y, 2, WorldFixture.STONE);
        assertTrue(f.service.targetFor(ref).isEmpty());
        StorageCatalogEntry replaced = entry(f.service.snapshot().orElseThrow(), "vanilla.chest");
        assertFalse(replaced.reachable());
        assertEquals("RTS-INT-005", replaced.reasonKey());

        // After a rescan the replaced storage is gone from the catalog entirely.
        assertTrue(f.service.refresh());
        assertTrue(f.service.snapshot().orElseThrow().storageEntries().stream()
                .noneMatch(e -> "vanilla.chest".equals(e.kind())));
        assertTrue(f.service.targetFor(ref).isEmpty());
        assertEquals(List.of(), f.service.statusCodes());
    }

    @Test
    void targetForRejectsForeignUnknownAndPlayerRefs() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        f.service.setMaxReachPrechecks(0);
        assertTrue(f.service.refresh());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        StorageCatalogEntry chest = entry(snapshot, "vanilla.chest");
        StorageCatalogEntry player = entry(snapshot, "player");

        assertTrue(f.service.targetFor((StorageRef) null).isEmpty());
        assertTrue(f.service.targetFor(new StorageRef(new StorageId("garbage"), "vanilla.chest")).isEmpty());
        assertTrue(f.service.targetFor(new StorageRef(new StorageId("v1/w000000/CHEST/0/3/65/2"),
                "vanilla.chest")).isEmpty(), "foreign scope token is never accepted");
        assertTrue(f.service.targetFor(new StorageRef(new StorageId("v1/" + f.service.scopeKey()
                + "/CHEST/0/9/65/9"), "vanilla.chest")).isEmpty(), "uncatalogued position is never invented");
        assertTrue(f.service.targetFor(ref(chest.storageId(), "vanilla.double_chest")).isEmpty(),
                "providerId must match the encoded kind");
        assertTrue(f.service.targetFor(ref(chest.storageId(), "player.inventory")).isEmpty());
        assertTrue(f.service.targetFor(ref(player.storageId(), "player.inventory")).isEmpty(),
                "player inventory has no clickable block target");
        assertTrue(f.service.targetFor(ref(chest.storageId(), "vanilla.chest")).isPresent());

        // standingSpots only accepts a target that belongs to the current catalog.
        InteractionTarget foreignType = new InteractionTarget(new WorldPos(0, new BlockPos(3, 65, 2)),
                BlockFace.UP, "vanilla.double_chest", Set.of(), 4500L);
        assertTrue(f.service.standingSpots(foreignType).isEmpty());
        InteractionTarget foreignPos = new InteractionTarget(new WorldPos(0, new BlockPos(9, 65, 9)),
                BlockFace.UP, "vanilla.chest", Set.of(), 4500L);
        assertTrue(f.service.standingSpots(foreignPos).isEmpty());
        assertTrue(f.service.standingSpots(null).isEmpty());
        assertTrue(f.service.standingSpots(new InteractionTarget(new WorldPos(1, new BlockPos(3, 65, 2)),
                BlockFace.UP, "vanilla.chest", Set.of(), 4500L)).isEmpty());
    }

    @Test
    void p043GenericContainerProviderIsAcceptedForDecodedBlockRefsOnly() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2).chest(4, 2); // double chest at x=3..4
        f.chest(6, 2);             // separate single chest
        assertTrue(f.service.refresh());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        StorageCatalogEntry doubleChest = entry(snapshot, "vanilla.double_chest");
        StorageCatalogEntry singleChest = entry(snapshot, "vanilla.chest");

        // P043 StorageFlowOrchestrator.ref() emits providerId "container" for Source.CONTAINER
        // snapshots; the flow passes that ref straight to WindowExecutor.openStorage.
        StorageRef genericDouble = ref(doubleChest.storageId(), "container");
        InteractionTarget viaGeneric = f.service.targetFor(genericDouble).orElseThrow();
        assertEquals("vanilla.double_chest", viaGeneric.expectedType());
        assertEquals(f.service.targetFor(ref(doubleChest.storageId(), "vanilla.double_chest")).orElseThrow(),
                viaGeneric, "generic alias resolves to the same verified target");
        assertEquals(viaGeneric, f.service.windowDirectory().targetFor(genericDouble).orElseThrow(),
                "the directory delegate used by WindowExecutor accepts the flow token");
        assertFalse(f.service.standingSpots(viaGeneric).isEmpty());
        InteractionTarget singleViaGeneric = f.service
                .targetFor(ref(singleChest.storageId(), "container")).orElseThrow();
        assertEquals("vanilla.chest", singleViaGeneric.expectedType());
        assertEquals(new WorldPos(0, new BlockPos(6, 65, 2)), singleViaGeneric.pos());

        // The alias never relaxes the id/scope/catalog/live checks.
        assertTrue(f.service.targetFor(ref(doubleChest.storageId(), "player.inventory")).isEmpty());
        assertTrue(f.service.targetFor(ref(doubleChest.storageId(), "some.other.provider")).isEmpty(),
                "only the decoded kind's provider and the frozen generic token are accepted");
        assertTrue(f.service.targetFor(ref("v1/w000000/DOUBLE_CHEST/0/3/65/2", "container")).isEmpty(),
                "foreign scope token is still rejected with the alias");
        assertTrue(f.service.targetFor(ref("st1:00000000000000000000000000000000", "container")).isEmpty(),
                "opaque discovery ids are not block targets even with the alias");
        assertTrue(f.service.targetFor(ref(doubleChest.storageId() + "x", "container")).isEmpty());
        assertTrue(f.service.targetFor(ref("v1/" + f.service.scopeKey() + "/DOUBLE_CHEST/0/9/65/9",
                "container")).isEmpty(), "uncatalogued position is never invented");

        // Removed target with the generic token still fails closed through the live block check.
        f.removeBlock(3, WorldFixture.FEET_Y, 2);
        assertTrue(f.service.targetFor(genericDouble).isEmpty());
        assertEquals("RTS-INT-001",
                entry(f.service.snapshot().orElseThrow(), "vanilla.double_chest").reasonKey());
    }

    @Test
    void blockedCraftingTableIsNotExposedAsAUsableStation() {
        WorldFixture f = new WorldFixture();
        f.table(3, 2);
        enclose(3, 2, f);
        assertTrue(f.service.refresh());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        assertTrue(snapshot.stations().isEmpty(), "only usable, standable workbenches are exposed");
        assertTrue(f.service.craftingTable().isEmpty());
        assertTrue(f.service.statusCodes().contains(Step1WorldStatus.NOT_REACHABLE));
        assertTrue(f.service.available(), "the observation itself is complete");
        StorageCatalogEntry none = snapshot.storageEntries().stream()
                .filter(e -> !"player".equals(e.kind())).findFirst().orElse(null);
        assertNull(none, "no container was invented for the blocked table");
    }

    @Test
    void standingSpotsSkipACellOccupiedByAnEntity() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        f.entityAt(2, WorldFixture.FEET_Y, 2, "minecraft:zombie", false);
        assertTrue(f.service.refresh());
        InteractionTarget target = f.service.targetFor(ref(chestId(f, 3, 2), "vanilla.chest")).orElseThrow();
        List<StandingSpot> spots = f.service.standingSpots(target);
        assertFalse(spots.isEmpty());
        assertTrue(spots.stream().noneMatch(s -> s.feet().equals(new WorldPos(0, new BlockPos(2, 65, 2)))),
                "a body-occupying entity removes that standing cell");
        // The player-model entity must never block its own standing cells.
        WorldFixture withPlayerEntity = new WorldFixture();
        withPlayerEntity.chest(3, 2);
        withPlayerEntity.entityAt(2, WorldFixture.FEET_Y, 2, "minecraft:player", true);
        assertTrue(withPlayerEntity.service.refresh());
        InteractionTarget playerTarget = withPlayerEntity.service
                .targetFor(ref(chestId(withPlayerEntity, 3, 2), "vanilla.chest")).orElseThrow();
        assertEquals(new BlockPos(2, 65, 2),
                withPlayerEntity.service.standingSpots(playerTarget).get(0).feet().pos());
    }

    // ------------------------------------------------------------------ world revision / cross-world

    @Test
    void onTickRefreshesOnRevisionChangeOrIntervalAndRebuildsTargets() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        f.service.setRefreshIntervalTicks(10);
        assertTrue(f.service.install());
        Snapshot first = f.service.snapshot().orElseThrow();
        long firstRevision = first.worldRevision();
        assertEquals(1L, first.tick());
        assertEquals(2, first.storageEntries().size());

        // Same tick, no revision change, interval not elapsed: no rescan.
        f.target(5, WorldFixture.FEET_Y, 2, WorldFixture.chest());
        f.tick.set(2L);
        f.service.onTick(2L);
        assertEquals(firstRevision, f.service.snapshot().orElseThrow().worldRevision());
        assertEquals(2, f.service.snapshot().orElseThrow().storageEntries().size());

        // A foreign snapshot observes the change and bumps the world revision. Revision-triggered
        // rescans are cooldown-bounded so foreign-scope snapshot noise cannot scan every tick.
        f.observeSameScope();
        long bumped = f.revision();
        assertTrue(bumped > firstRevision);
        f.tick.set(3L);
        f.service.onTick(3L); // 2 ticks since last attempt: cooldown not met
        assertEquals(firstRevision, f.service.snapshot().orElseThrow().worldRevision());
        f.tick.set(6L);
        f.service.onTick(6L); // 5 ticks since last attempt and revision changed: immediate rescan
        Snapshot second = f.service.snapshot().orElseThrow();
        assertEquals(bumped, second.worldRevision());
        assertEquals(6L, second.tick());
        assertEquals(3, second.storageEntries().size(), "the new chest is published with the new revision");
        assertTrue(f.service.available());

        // No revision change and interval not elapsed: no rescan even after block edits.
        f.removeBlock(3, WorldFixture.FEET_Y, 2);
        f.target(-3, WorldFixture.FEET_Y, 2, WorldFixture.chest());
        f.tick.set(13L); // 13 - 6 == 7 ticks
        f.service.onTick(13L);
        assertEquals(6L, f.service.snapshot().orElseThrow().tick());

        // The interval drives the next rescan and picks up the moved chest.
        f.tick.set(16L); // 16 - 6 == 10 ticks
        f.service.onTick(16L);
        Snapshot third = f.service.snapshot().orElseThrow();
        assertEquals(16L, third.tick());
        assertTrue(third.worldRevision() > second.worldRevision(), "block change bumped the revision");
        StorageCatalogEntry moved = entry(third, "vanilla.chest");
        assertEquals(-3, moved.x());
        assertTrue(f.service.targetFor(ref(chestId(f, 3, 2), "vanilla.chest")).isEmpty(),
                "the old position is gone");
        assertTrue(f.service.targetFor(ref(chestId(f, -3, 2), "vanilla.chest")).isPresent());
        assertFalse(f.service.targetFor(ref(chestId(f, 5, 2), "vanilla.chest")).isEmpty());
    }

    @Test
    void changingWorldIdentityInvalidatesOldRefsAndNeverLeaksAPreviousWorld() {
        WorldFixture f = new WorldFixture();
        f.chest(3, 2);
        assertTrue(f.service.refresh());
        String oldScope = f.service.scopeKey();
        StorageRef oldRef = ref(chestId(f, 3, 2), "vanilla.chest");
        assertTrue(f.service.targetFor(oldRef).isPresent());
        InteractionTarget oldTarget = f.service.targetFor(oldRef).orElseThrow();

        // World switch: identity changes before any rescan.
        f.source.identity("w2-test:other-world|0|9999");
        assertNotEquals(oldScope, f.service.scopeKey());
        assertFalse(f.service.available(), "a different world identity is never 'available'");
        assertTrue(f.service.targetFor(oldRef).isEmpty(), "old-world refs are never resolved");
        assertTrue(f.service.standingSpots(oldTarget).isEmpty());
        assertTrue(f.service.craftingTable().isEmpty());

        // Rescan in the new world: old refs remain dead; new refs use the new scope token.
        f.removeBlock(3, WorldFixture.FEET_Y, 2);
        f.target(4, WorldFixture.FEET_Y, 2, WorldFixture.chest());
        assertTrue(f.service.refresh());
        assertTrue(f.service.available());
        Snapshot snapshot = f.service.snapshot().orElseThrow();
        StorageCatalogEntry chest = entry(snapshot, "vanilla.chest");
        String newScope = f.service.scopeKey();
        assertNotEquals(oldScope, newScope);
        assertTrue(chest.storageId().startsWith("v1/" + newScope + "/CHEST/0/"),
                "storage ids are namespaced by the stable world-session scope");
        assertTrue(f.service.targetFor(oldRef).isEmpty());
        assertTrue(f.service.targetFor(ref(chest.storageId(), "vanilla.chest")).isPresent());
        assertEquals(List.of(), f.service.statusCodes());
    }

    // ------------------------------------------------------------------ helpers

    private static StorageRef ref(String storageId, String providerId) {
        return new StorageRef(new StorageId(storageId), providerId);
    }

    private static String chestId(WorldFixture f, int x, int z) {
        return VanillaStorageIds.encodeBlock(f.service.scopeKey(), VanillaKind.CHEST, 0, x,
                WorldFixture.FEET_Y, z).value();
    }

    private static StorageCatalogEntry entry(Snapshot snapshot, String kind) {
        return snapshot.storageEntries().stream()
                .filter(e -> kind.equals(e.kind()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no catalog entry kind=" + kind + " in "
                        + snapshot.storageEntries()));
    }

    /**
     * Solid stone pocket around a target: ring at feet and feet+1 plus a cap above it, so neither a
     * side cell nor the cell above the target can stand and click it.
     */
    private static void enclose(int x, int z, WorldFixture f) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    f.wall(x, WorldFixture.FEET_Y + 1, z); // cap above the target
                    continue;
                }
                f.wall(x + dx, WorldFixture.FEET_Y, z + dz);
                f.wall(x + dx, WorldFixture.FEET_Y + 1, z + dz);
            }
        }
    }
}
