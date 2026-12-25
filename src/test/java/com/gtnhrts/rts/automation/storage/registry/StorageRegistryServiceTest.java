package com.gtnhrts.rts.automation.storage.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.autocore.storage.registry.CatalogAssembler;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCandidate;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.automation.storage.registry.fakes.FakeStorageProvider;
import com.gtnhrts.rts.automation.storage.registry.fakes.FakeWorldQuery;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class StorageRegistryServiceTest {

    private static final String SCOPE = "scope:test-registry";
    private static final BlockPos POS = new BlockPos(12, 64, -3);
    private static final StorageProviderDescriptor DESCRIPTOR = new StorageProviderDescriptor("vanilla.chest",
            StorageCategory.CONTAINER, StorageAccessMode.READ_WRITE,
            EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
            Set.of("minecraft:chest"), Set.of("chest"), false, false, 10);
    private static final FakeWorldQuery WORLD = new FakeWorldQuery(null, 5L);

    private static StorageCandidate candidate() {
        return new StorageCandidate(POS, List.of(POS),
                StorageCategory.CONTAINER, "vanilla.chest", Source.CONTAINER, Confidence.OBSERVED,
                StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                null, null, 100L);
    }

    private static StorageCatalog catalog(ProviderDescriptorRegistry descriptors, long worldRevision, long observed) {
        StorageCandidate c = candidate();
        return CatalogAssembler.assemble(SCOPE, 0, worldRevision, observed, 0L, List.of(c),
                CatalogPolicy.standard(), descriptors, false);
    }

    private static StorageRef ref(StorageCatalog catalog) {
        return catalog.entries().get(0).ref();
    }

    private static StorageEntry entry(StorageRef ref, long amount) {
        return new StorageEntry(new SlotRef(ref.id(), 0), ItemKey.of("minecraft:stone", 0, ""), amount,
                Unit.COUNT, 64, Confidence.CONFIRMED, 100L);
    }

    private static StorageSnapshot observed(StorageRef ref, long observedAt, long amount, Confidence confidence) {
        List<StorageEntry> entries = confidence == Confidence.UNKNOWN || amount == 0L
                ? List.of() : List.of(entry(ref, amount));
        return new StorageSnapshot(ref.id(), observedAt, 2L, Source.DIRECT, confidence, entries, List.of());
    }

    @Test
    void registrationRoutesProviderAndAppliesFreshCatalogWithKnownStorages() {
        List<DiagnosticEvent> events = new ArrayList<>();
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        FakeWorldQuery world = new FakeWorldQuery(null, 5L);
        StorageRegistry registry = new StorageRegistry(world, descriptors, events::add);
        FakeStorageProvider provider = new FakeStorageProvider("vanilla.chest");
        assertTrue(registry.registerProvider(provider, DESCRIPTOR, "core"));
        assertFalse(registry.registerProvider(new FakeStorageProvider("vanilla.chest"), DESCRIPTOR, "other"));
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-MOD-010")));
        assertFalse(registry.registerProvider(new FakeStorageProvider("other.provider"), DESCRIPTOR, "core"));
        assertFalse(registry.registerProvider(provider, DESCRIPTOR, " "));
        StorageCatalog built = catalog(descriptors, 5L, 100L);
        DiscoveryResult result = new DiscoveryResult(built, List.of());
        assertTrue(registry.apply(result));
        StorageRef ref = ref(built);
        assertEquals(SCOPE, registry.catalog().orElseThrow().scopeKey());
        assertEquals(List.of(ref), registry.knownStorages());
        assertEquals(provider, registry.providerFor(ref.id()));
        assertEquals(1L, registry.catalog().orElseThrow().revision());
        assertEquals(Optional.empty(), registry.cached(ref.id()));
        assertTrue(registry.unregisterProvider("vanilla.chest"));
        assertFalse(registry.unregisterProvider("vanilla.chest"));
        assertTrue(registry.catalog().orElseThrow().find(ref.id()).orElseThrow().reasonCode().equals("RTS-RES-003"));
        assertFalse(registry.catalog().orElseThrow().find(ref.id()).orElseThrow().providerRegistered());
        StorageRegistryException missing = assertThrows(StorageRegistryException.class, () -> registry.providerFor(ref.id()));
        assertEquals("RTS-RES-003", missing.code());
        assertEquals(Set.of(), descriptors.find("vanilla.chest").map(d -> Set.of()).orElse(Set.of()));
    }

    @Test
    void snapshotAlwaysRereadsAndOnlyConfirmedOrObservedValidSnapshotsEnterMonotonicCache() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        FakeWorldQuery world = new FakeWorldQuery(null, 5L);
        StorageRegistry registry = new StorageRegistry(world, descriptors, event -> { });
        FakeStorageProvider provider = new FakeStorageProvider("vanilla.chest");
        assertTrue(registry.registerProvider(provider, DESCRIPTOR, "core"));
        StorageCatalog built = catalog(descriptors, 5L, 100L);
        assertTrue(registry.apply(new DiscoveryResult(built, List.of())));
        StorageRef ref = ref(built);
        provider.reader = r -> observed(r, 100L, 5L, Confidence.OBSERVED);
        StorageSnapshot first = registry.snapshot(ref);
        assertEquals(5L, first.entries().get(0).amount());
        assertEquals(100L, first.observedAt());
        assertEquals(Optional.of(first), registry.cached(ref.id()));
        assertEquals(1, provider.readCount);
        assertEquals(ref, provider.lastRef);
        provider.reader = r -> observed(r, 101L, 7L, Confidence.CONFIRMED);
        StorageSnapshot second = registry.snapshot(ref);
        assertEquals(2, provider.readCount);
        assertEquals(7L, registry.cached(ref.id()).orElseThrow().entries().get(0).amount());
        provider.reader = r -> observed(r, 99L, 3L, Confidence.CONFIRMED);
        StorageSnapshot older = registry.snapshot(ref);
        assertEquals(3L, older.entries().get(0).amount());
        assertEquals(7L, registry.cached(ref.id()).orElseThrow().entries().get(0).amount(), "older snapshot must not overwrite cache");
        provider.reader = r -> observed(r, 200L, 0L, Confidence.UNKNOWN);
        StorageSnapshot unknown = registry.snapshot(ref);
        assertEquals(Confidence.UNKNOWN, unknown.confidence());
        assertTrue(unknown.entries().isEmpty());
        assertEquals(7L, registry.cached(ref.id()).orElseThrow().entries().get(0).amount(), "UNKNOWN never clears valid cache");
        provider.reader = r -> observed(r, 201L, 0L, Confidence.CONFIRMED);
        StorageSnapshot empty = registry.snapshot(ref);
        assertEquals(Confidence.CONFIRMED, registry.cached(ref.id()).orElseThrow().confidence());
        assertTrue(registry.cached(ref.id()).orElseThrow().entries().isEmpty(), "CONFIRMED empty is explicit empty, not UNKNOWN");
        assertEquals(201L, empty.observedAt());
        assertEquals(Confidence.CONFIRMED, registry.snapshot(ref, 250L).confidence());
        assertEquals(250L, provider.lastTick);
        assertEquals(6, provider.readCount);
    }

    @Test
    void missingUnsupportedThrowingAndMalformedSnapshotsReturnUnknownNeverConfirmedEmptyOrZero() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        FakeWorldQuery world = new FakeWorldQuery(null, 5L);
        List<DiagnosticEvent> events = new ArrayList<>();
        StorageRegistry registry = new StorageRegistry(world, descriptors, events::add);
        StorageCatalog built = catalog(descriptors, 5L, 100L);
        StorageRef ref = built.entries().get(0).ref();
        StorageSnapshot noProvider = registry.snapshot(ref);
        assertEquals(Confidence.UNKNOWN, noProvider.confidence());
        assertTrue(noProvider.entries().isEmpty());
        assertTrue(noProvider.diagnosticCodes().contains("RTS-RES-003"));
        assertThrows(StorageRegistryException.class, () -> registry.providerFor(ref.id()));
        FakeStorageProvider provider = new FakeStorageProvider("vanilla.chest");
        assertTrue(registry.registerProvider(provider, DESCRIPTOR, "core"));
        assertTrue(registry.apply(new DiscoveryResult(catalog(descriptors, 5L, 100L), List.of())));
        provider.reader = r -> observed(r, 100L, 7L, Confidence.CONFIRMED);
        assertEquals(7L, registry.cached(ref.id()).orElseGet(() -> registry.snapshot(ref)).entries().get(0).amount());
        StorageSnapshot baseline = registry.cached(ref.id()).orElseThrow();
        provider.reader = r -> { throw new IllegalStateException("raw-secret-provider-message"); };
        provider.failure = null;
        provider.reader = r -> { throw new IllegalStateException("raw-secret-provider-message"); };
        StorageSnapshot throwing = registry.snapshot(ref);
        assertEquals(Confidence.UNKNOWN, throwing.confidence());
        assertEquals(List.of("RTS-RES-003"), throwing.diagnosticCodes());
        provider.reader = r -> observed(r, 120L, 9L, Confidence.CONFIRMED);
        provider.failure = new IllegalArgumentException("raw-secret-provider-field");
        assertEquals(Confidence.UNKNOWN, registry.snapshot(ref).confidence());
        assertEquals(baseline, registry.cached(ref.id()).orElseThrow());
        provider.failure = null;
        provider.reader = r -> null;
        assertEquals(Confidence.UNKNOWN, registry.snapshot(ref).confidence());
        StorageId foreignId = new StorageId("st1:ffffffffffffffffffffffffffffffff");
        provider.reader = r -> new StorageSnapshot(foreignId, 130L, 1L, Source.DIRECT, Confidence.CONFIRMED,
                List.of(), List.of());
        assertEquals(Confidence.UNKNOWN, registry.snapshot(ref).confidence());
        provider.reader = r -> new StorageSnapshot(ref.id(), 130L, 1L, Source.DIRECT, Confidence.CONFIRMED,
                List.of(new StorageEntry(new SlotRef(foreignId, 0), ItemKey.of("minecraft:stone", 0, ""), 1L,
                        Unit.COUNT, 0, Confidence.CONFIRMED, 130L)), List.of());
        assertEquals(Confidence.UNKNOWN, registry.snapshot(ref).confidence());
        provider.reader = r -> new StorageSnapshot(ref.id(), 130L, 1L, Source.DIRECT, Confidence.CONFIRMED,
                List.of(entry(ref, 1L), entry(ref, 2L)), List.of());
        assertEquals(Confidence.UNKNOWN, registry.snapshot(ref).confidence());
        provider.reader = r -> new StorageSnapshot(ref.id(), 130L, 1L, Source.DIRECT, Confidence.CONFIRMED,
                List.of(new StorageEntry(new SlotRef(ref.id(), 0), ItemKey.of("Bad Id", 0, ""), 1L,
                        Unit.COUNT, 0, Confidence.CONFIRMED, 130L)), List.of());
        assertEquals(Confidence.UNKNOWN, registry.snapshot(ref).confidence());
        assertEquals(baseline, registry.cached(ref.id()).orElseThrow(), "invalid snapshots never overwrite valid cache");
        provider.supports = false;
        int reads = provider.readCount;
        assertEquals(Confidence.UNKNOWN, registry.snapshot(ref).confidence());
        assertEquals(reads, provider.readCount, "unsupported provider is not read");
        assertThrows(StorageRegistryException.class, () -> registry.providerFor(ref.id()));
        assertTrue(events.stream().allMatch(e -> e.fields().values().stream().noneMatch(v -> v.contains("raw-secret"))));
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-RES-003")));
    }

    @Test
    void staleCatalogHidesKnownStoragesRejectsOldApplyAndFreshRevisionReplacesIt() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        FakeWorldQuery world = new FakeWorldQuery(null, 5L);
        StorageRegistry registry = new StorageRegistry(world, descriptors, event -> { });
        FakeStorageProvider provider = new FakeStorageProvider("vanilla.chest");
        assertTrue(registry.registerProvider(provider, DESCRIPTOR, "core"));
        StorageCatalog old = catalog(descriptors, 5L, 100L);
        assertTrue(registry.apply(new DiscoveryResult(old, List.of())));
        StorageRef ref = ref(old);
        provider.reader = r -> observed(r, 100L, 5L, Confidence.CONFIRMED);
        registry.snapshot(ref);
        assertTrue(registry.cached(ref.id()).isPresent());
        world.revision = 6L;
        assertEquals(List.of(), registry.knownStorages(), "stale catalog is hidden rather than returned as fresh");
        assertFalse(registry.apply(new DiscoveryResult(old, List.of())));
        assertEquals(5L, registry.catalog().orElseThrow().worldRevision());
        assertEquals(1L, registry.catalog().orElseThrow().revision());
        StorageCatalog fresh = catalog(descriptors, 6L, 106L);
        assertEquals(ref.id(), ref(fresh).id());
        assertTrue(registry.apply(new DiscoveryResult(fresh, List.of("RTS-INT-007"))));
        assertEquals(6L, registry.catalog().orElseThrow().worldRevision());
        assertEquals(2L, registry.catalog().orElseThrow().revision());
        assertEquals(List.of(ref(fresh)), registry.knownStorages());
        assertEquals(Optional.empty(), registry.cached(ref.id()), "new world revision drops previews from old world");
        assertTrue(registry.catalog().orElseThrow().diagnosticCodes().contains("RTS-INT-007"));
        world.revisionFailure = new IllegalStateException("revision unavailable");
        assertEquals(List.of(), registry.knownStorages());
        assertFalse(registry.apply(new DiscoveryResult(fresh, List.of())));
    }
}
