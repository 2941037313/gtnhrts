package com.gtnhrts.rts.automation.storage.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalogEntry;
import com.gtnhrts.rts.autocore.storage.registry.StorageIdCodec;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.autocore.storage.registry.UnknownStorageAccess;
import com.gtnhrts.rts.automation.storage.registry.fakes.FakeWorldQuery;
import com.gtnhrts.rts.automation.world.TileEntityIdentity;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class StorageDiscoveryContractTest {

    private static final String SCOPE = "scope:test-discovery";
    private static final BlockPos CHEST = new BlockPos(2, 64, 3);
    private static final BlockPos EAST = new BlockPos(3, 64, 3);
    private static final WorldPos CENTER = new WorldPos(0, new BlockPos(0, 64, 0));
    private static final Observation OBS = new Observation(100L, 5L, "fixture",
            com.gtnhrts.rts.api.world.Confidence.OBSERVED);

    private static BlockView block(BlockPos pos, String id, String state, boolean loaded) {
        return new BlockView(pos, id, state, loaded, true, true, false, false, true, Set.of(), OBS);
    }

    private static WorldSnapshot snapshot(long revision, List<BlockView> blocks) {
        WorldPos feet = new WorldPos(0, new BlockPos(0, 64, 0));
        PlayerView player = new PlayerView(new WorldPos(0, new BlockPos(0, 65, 0)), feet,
                BlockFace.NORTH, true, false, 0L);
        return new WorldSnapshot(revision, 0, 100L,
                new Observation(100L, revision, "fixture", com.gtnhrts.rts.api.world.Confidence.OBSERVED),
                player, blocks, List.of());
    }

    private static ProviderDescriptorRegistry registry() {
        ProviderDescriptorRegistry registry = new ProviderDescriptorRegistry();
        assertTrue(registry.register(new StorageProviderDescriptor("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                Set.of("minecraft:chest"), Set.of("chest"), false, false, 10), "core"));
        assertTrue(registry.register(new StorageProviderDescriptor("player.inventory", StorageCategory.PLAYER_INVENTORY,
                StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT,
                        StorageCapability.PLAYER_SLOTS),
                Set.of(), Set.of(), false, false, 20), "core"));
        return registry;
    }

    private static StorageDiscoveryService service(FakeWorldQuery world, ProviderDescriptorRegistry registry,
            List<DiagnosticEvent> events) {
        return new StorageDiscoveryService(world, world, scope -> SCOPE, events::add, registry);
    }

    private static ViewScope scope() {
        return new ViewScope(0, CENTER, 8);
    }

    @Test
    void loadedRegisteredSingleChestIsObservedContainerReadWriteWithStableIdAndOrder() {
        FakeWorldQuery world = new FakeWorldQuery(snapshot(5L, List.of(block(CHEST, "minecraft:chest",
                "facing=north,type=single", true))), 5L);
        world.tiles = List.of(new TileEntityIdentity(CHEST, "minecraft:chest", "chest", true));
        List<DiagnosticEvent> events = new ArrayList<>();
        CatalogPolicy policy = new CatalogPolicy(8, 512, 256, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        StorageDiscoveryService service = service(world, registry(), events);
        DiscoveryResult result = service.discover(scope(), policy, 100L);
        StorageCatalog catalog = result.catalog();
        assertEquals(SCOPE, catalog.scopeKey());
        assertEquals(0, catalog.dimension());
        assertEquals(5L, catalog.worldRevision());
        assertEquals(100L, catalog.observedAtTick());
        assertEquals(1, catalog.entries().size());
        StorageCatalogEntry entry = catalog.entries().get(0);
        assertEquals(StorageCategory.CONTAINER, entry.category());
        assertEquals("vanilla.chest", entry.providerId());
        assertEquals(Source.CONTAINER, entry.source());
        assertEquals(Confidence.OBSERVED, entry.confidence());
        assertEquals(StorageAccessMode.READ_WRITE, entry.accessMode());
        assertTrue(entry.providerRegistered());
        assertTrue(entry.networkKnown());
        assertEquals(CHEST, entry.anchor());
        assertEquals(List.of(CHEST), entry.blocks());
        assertEquals(StorageIdCodec.forBlock(SCOPE, 0,
                new com.gtnhrts.rts.autocore.storage.registry.StorageCandidate(CHEST, List.of(CHEST),
                        StorageCategory.CONTAINER, "vanilla.chest", Source.CONTAINER, Confidence.OBSERVED,
                        StorageAccessMode.READ_WRITE, entry.capabilities(), null, null, 100L)), entry.id());
        assertEquals(entry.id(), catalog.at(CHEST).orElseThrow().id());
        assertFalse(catalog.partialCoverage());
        assertFalse(catalog.truncated());
        assertEquals(1, world.snapshotCalls);
        assertEquals(1, world.tileCalls);
        DiscoveryResult repeated = service.discover(scope(), policy, 100L);
        assertEquals(catalog.entries(), repeated.catalog().entries());
        assertEquals(entry.id(), repeated.catalog().entries().get(0).id());
        assertEquals(List.of(), events);
    }

    @Test
    void doubleChestMergesOnlyWhenBothLoadedHalvesAdjacentSameBlockAndSingleHalfDoesNotGuess() {
        FakeWorldQuery world = new FakeWorldQuery(snapshot(5L, List.of(
                block(EAST, "minecraft:chest", "facing=north,type=right", true),
                block(CHEST, "minecraft:chest", "facing=north,type=left", true))), 5L);
        world.tiles = List.of(new TileEntityIdentity(CHEST, "minecraft:chest", "chest", true),
                new TileEntityIdentity(EAST, "minecraft:chest", "chest", true));
        CatalogPolicy policy = new CatalogPolicy(8, 512, 256, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        StorageCatalog doubled = service(world, registry(), new ArrayList<>()).discover(scope(), policy, 100L).catalog();
        assertEquals(1, doubled.entries().size());
        StorageCatalogEntry entry = doubled.entries().get(0);
        assertEquals(List.of(CHEST, EAST), entry.blocks());
        assertEquals(CHEST, entry.anchor());
        assertEquals(entry.id(), doubled.at(CHEST).orElseThrow().id());
        assertEquals(entry.id(), doubled.at(EAST).orElseThrow().id());

        world.snapshot = snapshot(5L, List.of(block(EAST, "minecraft:chest", "facing=north,type=right", true),
                block(CHEST, "minecraft:chest", "facing=north,type=left", false)));
        world.tiles = List.of(new TileEntityIdentity(EAST, "minecraft:chest", "chest", true));
        StorageCatalog single = service(world, registry(), new ArrayList<>()).discover(scope(), policy, 100L).catalog();
        assertEquals(1, single.entries().size());
        assertTrue(single.partialCoverage());
        assertEquals(List.of("RTS-INT-007"), single.diagnosticCodes());
        assertEquals(List.of(EAST), single.entries().get(0).blocks());
        assertEquals(EAST, single.entries().get(0).anchor());
        assertTrue(single.at(CHEST).isEmpty());
    }

    @Test
    void unknownInventoryLikeIsInferredReadOnlyAndExcludeOmitsItWithoutGuessingOtherTiles() {
        BlockPos unknownPos = new BlockPos(4, 64, 3);
        BlockPos otherPos = new BlockPos(5, 64, 3);
        BlockPos chestPos = new BlockPos(6, 64, 3);
        FakeWorldQuery world = new FakeWorldQuery(snapshot(5L, List.of(
                block(unknownPos, "mod:drawer", "variant=oak", true),
                block(otherPos, "mod:generic_tile", "x=0", true),
                block(chestPos, "minecraft:chest", "single", true))), 5L);
        world.tiles = List.of(new TileEntityIdentity(unknownPos, "mod:drawer", "drawers.tile", true),
                new TileEntityIdentity(otherPos, "mod:generic_tile", "generic.tile", false),
                new TileEntityIdentity(chestPos, "minecraft:chest", "chest", false));
        // First pass has no descriptors at all: only inventoryLike unknown + non-inventory block ignored.
        ProviderDescriptorRegistry empty = new ProviderDescriptorRegistry();
        CatalogPolicy include = new CatalogPolicy(8, 512, 256, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        StorageCatalog listed = service(world, empty, new ArrayList<>()).discover(scope(), include, 100L).catalog();
        assertEquals(1, listed.entries().size());
        StorageCatalogEntry entry = listed.entries().get(0);
        assertEquals(StorageCategory.UNKNOWN, entry.category());
        assertEquals("unknown", entry.providerId());
        assertEquals(StorageAccessMode.READ_ONLY, entry.accessMode());
        assertEquals(Source.INFERRED, entry.source());
        assertEquals(Confidence.UNKNOWN, entry.confidence());
        assertEquals("RTS-RES-003", entry.reasonCode());
        assertFalse(entry.providerRegistered());
        assertEquals(List.of(unknownPos), entry.blocks());
        CatalogPolicy exclude = new CatalogPolicy(8, 512, 256, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.EXCLUDE, Set.of());
        assertEquals(0, service(world, empty, new ArrayList<>()).discover(scope(), exclude, 100L).catalog().entries().size());
        // Registered providers classify matching chest/tile; non-inventory unmatched tile is still ignored.
        ProviderDescriptorRegistry registered = registry();
        StorageCatalog withDescriptor = service(world, registered, new ArrayList<>()).discover(scope(), include, 100L).catalog();
        assertEquals(2, withDescriptor.entries().size());
        StorageCatalogEntry known = withDescriptor.entries().stream().filter(e -> e.providerId().equals("vanilla.chest")).findFirst().orElseThrow();
        assertEquals(StorageCategory.CONTAINER, known.category());
        assertEquals("RTS-RES-003", withDescriptor.entries().stream().filter(e -> e.category() == StorageCategory.UNKNOWN).findFirst().orElseThrow().reasonCode());
    }

    @Test
    void partialSnapshotAndThrowingQueriesFailClosedWithIntegrityDiagnostic() {
        BlockPos loadedPos = new BlockPos(7, 64, 3);
        FakeWorldQuery world = new FakeWorldQuery(snapshot(9L, List.of(block(loadedPos, "minecraft:chest", "single", true))), 9L);
        world.snapshot = new WorldSnapshot(9L, 0, 100L,
                new Observation(100L, 9L, "fixture", com.gtnhrts.rts.api.world.Confidence.UNKNOWN),
                snapshot(9L, List.of()).player(), List.of(block(loadedPos, "minecraft:chest", "single", true)),
                List.of());
        CatalogPolicy policy = new CatalogPolicy(8, 512, 256, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        DiscoveryResult result = service(world, registry(), new ArrayList<>()).discover(scope(), policy, 100L);
        assertTrue(result.catalog().partialCoverage());
        assertTrue(result.catalog().diagnosticCodes().contains("RTS-INT-007"));
        assertTrue(result.diagnostics().contains("RTS-INT-007"));
        assertEquals(1, result.catalog().entries().size());
        FakeWorldQuery broken = new FakeWorldQuery(snapshot(9L, List.of()), 9L);
        broken.snapshotFailure = new IllegalStateException("raw-secret-world-error");
        List<DiagnosticEvent> events = new ArrayList<>();
        DiscoveryResult failed = service(broken, registry(), events).discover(scope(), policy, 100L);
        assertEquals(0, failed.catalog().entries().size());
        assertTrue(failed.catalog().partialCoverage());
        assertEquals(List.of("RTS-INT-007"), failed.catalog().diagnosticCodes());
        assertTrue(events.stream().anyMatch(event -> event.reasonCode().equals("RTS-INT-007")));
        assertTrue(events.stream().allMatch(event -> event.fields().values().stream().noneMatch(v -> v.contains("raw-secret"))));
    }

    @Test
    void playerInventoryCandidateUsesScopeBoundPlayerIdAndPolicyToggle() {
        FakeWorldQuery world = new FakeWorldQuery(snapshot(5L, List.of()), 5L);
        List<DiagnosticEvent> events = new ArrayList<>();
        CatalogPolicy include = CatalogPolicy.standard();
        StorageCatalog catalog = service(world, registry(), events).discover(scope(), include, 100L).catalog();
        assertEquals(1, catalog.entries().size());
        StorageCatalogEntry player = catalog.entries().get(0);
        assertEquals("player.inventory", player.providerId());
        assertEquals(StorageCategory.PLAYER_INVENTORY, player.category());
        assertEquals(Source.PLAYER_INVENTORY, player.source());
        assertEquals(Confidence.OBSERVED, player.confidence());
        assertEquals(StorageAccessMode.READ_WRITE, player.accessMode());
        assertTrue(player.providerRegistered());
        assertTrue(player.networkKnown());
        assertTrue(player.capabilities().contains(StorageCapability.PLAYER_SLOTS));
        UUID playerId = UUID.nameUUIDFromBytes(("gtnhrts-r2/player-inventory/v1:" + SCOPE)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(StorageIdCodec.forPlayerInventory(SCOPE, 0, playerId), player.id());
        assertNotEquals(StorageIdCodec.forBlock(SCOPE, 0, new com.gtnhrts.rts.autocore.storage.registry.StorageCandidate(
                CENTER.pos(), List.of(CENTER.pos()), StorageCategory.PLAYER_INVENTORY, "player.inventory",
                Source.PLAYER_INVENTORY, Confidence.OBSERVED, StorageAccessMode.READ_WRITE,
                player.capabilities(), null, null, 100L)), player.id());
        CatalogPolicy excludePlayers = new CatalogPolicy(8, 512, 256, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        assertEquals(0, service(world, registry(), events).discover(scope(), excludePlayers, 100L).catalog().entries().size());
    }

    @Test
    void policyScanRadiusOnlyNarrowsCallerViewAndIsPassedToBothQueries() {
        FakeWorldQuery world = new FakeWorldQuery(snapshot(5L, List.of()), 5L);
        CatalogPolicy narrow = new CatalogPolicy(2, 20, 10, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        ViewScope caller = new ViewScope(0, CENTER, 8);
        DiscoveryResult result = service(world, registry(), new ArrayList<>()).discover(caller, narrow, 77L);
        assertEquals(0, result.catalog().entries().size());
        assertEquals(2, world.lastSnapshotScope.radius());
        assertEquals(2, world.lastTileScope.radius());
        assertEquals(77L, world.lastTileTick);
        CatalogPolicy none = new CatalogPolicy(0, 20, 10, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        service(world, registry(), new ArrayList<>()).discover(caller, none, 77L);
        assertEquals(0, world.lastSnapshotScope.radius());
    }
}
