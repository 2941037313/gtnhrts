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
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.autocore.storage.registry.CatalogAssembler;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessDecision;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessEvaluator;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCandidate;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageIntent;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.automation.storage.registry.fakes.FakeStorageProvider;
import com.gtnhrts.rts.automation.storage.registry.fakes.FakeWorldQuery;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class StorageAccessPolicyTest {

    private static final String SCOPE = "scope:test-policy";
    private static final String PROVIDER = "vanilla.chest";
    private static final BlockPos POS = new BlockPos(12, 64, -3);
    private static final StorageProviderDescriptor WRITABLE = new StorageProviderDescriptor(PROVIDER,
            StorageCategory.CONTAINER, StorageAccessMode.READ_WRITE,
            EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
            Set.of("minecraft:chest"), Set.of(), false, false, 10);
    private static final FakeWorldQuery WORLD = new FakeWorldQuery(null, 5L);

    private static StorageCatalog catalog(ProviderDescriptorRegistry descriptors, String provider,
            StorageAccessMode candidateAccess, long observed) {
        StorageCandidate candidate = new StorageCandidate(POS, List.of(POS),
                StorageCategory.CONTAINER, provider, Source.CONTAINER, Confidence.OBSERVED, candidateAccess,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                null, null, observed);
        return CatalogAssembler.assemble(SCOPE, 0, 5L, observed, 0L, List.of(candidate),
                CatalogPolicy.standard(), descriptors, false);
    }

    private static StorageSnapshot validSnapshot(StorageRef ref, long observed, long amount) {
        return new StorageSnapshot(ref.id(), observed, 1L, Source.DIRECT, Confidence.CONFIRMED,
                List.of(new StorageEntry(new SlotRef(ref.id(), 0), ItemKey.of("minecraft:stone", 0, ""), amount,
                        Unit.COUNT, 64, Confidence.CONFIRMED, observed)), List.of());
    }

    @Test
    void registeredWritableStorageAuthorizesAllIntentsButDoesNotClaimWindowOrReceiptTruth() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        List<DiagnosticEvent> events = new ArrayList<>();
        StorageRegistry registry = new StorageRegistry(WORLD, descriptors, events::add);
        assertTrue(registry.registerProvider(new FakeStorageProvider(PROVIDER), WRITABLE, "core"));
        StorageCatalog catalog = catalog(descriptors, PROVIDER, StorageAccessMode.READ_WRITE, 100L);
        assertTrue(registry.apply(new DiscoveryResult(catalog, List.of())));
        StorageCatalog stored = registry.catalog().orElseThrow();
        StorageRef ref = catalog.entries().get(0).ref();
        for (StorageIntent intent : StorageIntent.values()) {
            StorageAccessDecision decision = registry.authorize(ref, intent, 120L);
            assertTrue(decision.allowed(), intent.name());
            assertEquals(StorageAccessMode.READ_WRITE, decision.effectiveMode());
            assertEquals("", decision.reasonCode());
        }
        assertTrue(registry.vetoes().isEmpty());
        assertEquals(List.of(), events);
        assertEquals(StorageAccessMode.READ_WRITE, StorageAccessMode.READ_WRITE.min(StorageAccessMode.READ_WRITE));
        assertEquals(StorageAccessMode.READ_ONLY, StorageAccessMode.READ_WRITE.min(StorageAccessMode.READ_ONLY));
        assertTrue(StorageAccessMode.READ_WRITE.allowsWrite());
        assertFalse(StorageAccessMode.READ_ONLY.allowsWrite());
    }

    @Test
    void readonlyDescriptorAndDeniedPolicyNeverPermitWrites() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        List<DiagnosticEvent> events = new ArrayList<>();
        StorageRegistry registry = new StorageRegistry(WORLD, descriptors, events::add);
        StorageProviderDescriptor readonly = new StorageProviderDescriptor("readonly.drawer",
                StorageCategory.CONTAINER, StorageAccessMode.READ_ONLY, EnumSet.of(StorageCapability.READ),
                Set.of("drawers:drawer"), Set.of(), false, false, 10);
        assertTrue(registry.registerProvider(new FakeStorageProvider("readonly.drawer"), readonly, "core"));
        StorageCatalog catalog = catalog(descriptors, "readonly.drawer", StorageAccessMode.READ_WRITE, 100L);
        assertTrue(registry.apply(new DiscoveryResult(catalog, List.of())));
        StorageRef ref = catalog.entries().get(0).ref();
        assertTrue(registry.authorize(ref, StorageIntent.READ, 1L).allowed());
        for (StorageIntent intent : List.of(StorageIntent.WITHDRAW, StorageIntent.DEPOSIT)) {
            StorageAccessDecision denied = registry.authorize(ref, intent, 1L);
            assertFalse(denied.allowed());
            assertEquals("RTS-RES-003", denied.reasonCode());
            assertTrue(denied.effectiveMode() != StorageAccessMode.READ_WRITE);
        }
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-RES-003")));
        assertTrue(registry.authorize(ref, StorageIntent.WITHDRAW, 1L).messageKey().contains("storage"));
        // A denied provider list filters the entry at assembly, so later authorization fails closed.
        ProviderDescriptorRegistry filtered = new ProviderDescriptorRegistry();
        StorageRegistry denyRegistry = new StorageRegistry(new FakeWorldQuery(null, 5L), filtered, event -> { });
        assertTrue(denyRegistry.registerProvider(new FakeStorageProvider(PROVIDER), WRITABLE, "core"));
        StorageCandidate candidate = new StorageCandidate(POS, List.of(POS),
                StorageCategory.CONTAINER, PROVIDER, Source.CONTAINER, Confidence.OBSERVED,
                StorageAccessMode.READ_WRITE, EnumSet.of(StorageCapability.READ), null, null, 100L);
        CatalogPolicy deny = new CatalogPolicy(8, 30, 20, true, EnumSet.allOf(StorageCategory.class),
                com.gtnhrts.rts.autocore.storage.registry.UnknownStorageAccess.READ_ONLY, Set.of(PROVIDER));
        StorageCatalog empty = CatalogAssembler.assemble(SCOPE, 0, 5L, 100L, 0L, List.of(candidate), deny,
                filtered, false);
        assertTrue(empty.entries().isEmpty());
        assertTrue(denyRegistry.apply(new DiscoveryResult(empty, List.of())));
        StorageRef absent = new StorageRef(com.gtnhrts.rts.autocore.storage.registry.StorageIdCodec.forBlock(
                SCOPE, 0, candidate), PROVIDER);
        StorageAccessDecision denied = denyRegistry.authorize(absent, StorageIntent.READ, 1L);
        assertFalse(denied.allowed());
        assertEquals("RTS-RES-003", denied.reasonCode());
    }

    @Test
    void unregisteredProviderFailsClosedForReadsWritesAndProviderLookup() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        List<DiagnosticEvent> events = new ArrayList<>();
        StorageRegistry registry = new StorageRegistry(WORLD, descriptors, events::add);
        StorageCatalog catalog = catalog(descriptors, "missing.provider", StorageAccessMode.READ_WRITE, 100L);
        assertTrue(registry.apply(new DiscoveryResult(catalog, List.of())));
        StorageRef ref = catalog.entries().get(0).ref();
        for (StorageIntent intent : StorageIntent.values()) {
            StorageAccessDecision denied = registry.authorize(ref, intent, 1L);
            assertFalse(denied.allowed());
            assertEquals("RTS-RES-003", denied.reasonCode());
            assertEquals(StorageAccessMode.DENIED, denied.effectiveMode());
        }
        StorageRegistryException missing = assertThrows(StorageRegistryException.class,
                () -> registry.providerFor(ref.id()));
        assertEquals("RTS-RES-003", missing.code());
        assertEquals("rts.automation.storage.registry.providerMissing", missing.messageKey());
    }

    @Test
    void vetoCanDowngradeOnlyAndFirstNonEmptyDecisionWinsWithoutMutatingCatalog() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        StorageRegistry registry = new StorageRegistry(WORLD, descriptors, event -> { });
        assertTrue(registry.registerProvider(new FakeStorageProvider(PROVIDER), WRITABLE, "core"));
        StorageCatalog catalog = catalog(descriptors, PROVIDER, StorageAccessMode.READ_WRITE, 100L);
        assertTrue(registry.apply(new DiscoveryResult(catalog, List.of())));
        StorageRef ref = catalog.entries().get(0).ref();
        int[] calls = new int[2];
        StorageCatalog stored = registry.catalog().orElseThrow();
        registry.registerVeto((entry, intent, tick) -> {
            calls[0]++;
            return intent == StorageIntent.READ ? Optional.empty()
                    : Optional.of(StorageAccessDecision.deny(StorageAccessMode.READ_ONLY,
                            "RTS-RES-003", "rts.core.storage.protected"));
        });
        registry.registerVeto((entry, intent, tick) -> {
            calls[1]++;
            return Optional.of(StorageAccessDecision.allow(StorageAccessMode.READ_WRITE));
        });
        StorageAccessDecision blockedWrite = registry.authorize(ref, StorageIntent.WITHDRAW, 120L);
        assertFalse(blockedWrite.allowed());
        assertEquals(StorageAccessMode.READ_ONLY, blockedWrite.effectiveMode());
        assertEquals("rts.core.storage.protected", blockedWrite.messageKey());
        assertEquals(1, calls[0]);
        assertEquals(0, calls[1], "first non-empty veto ends consultation");
        calls[0] = 0;
        calls[1] = 0;
        assertTrue(registry.authorize(ref, StorageIntent.READ, 120L).allowed());
        assertEquals(1, calls[0]);
        assertEquals(1, calls[1]);
        assertEquals(stored, registry.catalog().orElseThrow(), "authorize is read-only");
        registry.clearVetoes();
        assertTrue(registry.vetoes().isEmpty());
        assertTrue(registry.authorize(ref, StorageIntent.WITHDRAW, 120L).allowed(), "removing veto restores policy result");
    }

    @Test
    void throwingVetoFailsClosedAndEmitsSanitizedDiagnostic() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        List<DiagnosticEvent> events = new ArrayList<>();
        StorageRegistry registry = new StorageRegistry(WORLD, descriptors, events::add);
        assertTrue(registry.registerProvider(new FakeStorageProvider(PROVIDER), WRITABLE, "core"));
        StorageCatalog catalog = catalog(descriptors, PROVIDER, StorageAccessMode.READ_WRITE, 100L);
        assertTrue(registry.apply(new DiscoveryResult(catalog, List.of())));
        StorageRef ref = catalog.entries().get(0).ref();
        registry.registerVeto((entry, intent, tick) -> {
            throw new IllegalStateException("raw-secret-protection-detail");
        });
        StorageAccessDecision denied = registry.authorize(ref, StorageIntent.DEPOSIT, 121L);
        assertFalse(denied.allowed());
        assertEquals(StorageAccessMode.DENIED, denied.effectiveMode());
        assertEquals("RTS-RES-003", denied.reasonCode());
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-RES-003")
                && "vetoFailed".equals(e.fields().get("reason"))));
        assertTrue(events.stream().allMatch(e -> e.fields().values().stream().noneMatch(v -> v.contains("raw-secret"))));
        assertFalse(registry.authorize(ref, StorageIntent.READ, 121L).allowed(), "throw fails closed for read too");
        assertEquals(StorageAccessEvaluator.RESOURCE_DENIED, denied.reasonCode());
    }

    @Test
    void cachedPreviewIsNeverAuthorizationAndStaleCatalogIsStrictlyReadOnly() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        List<DiagnosticEvent> events = new ArrayList<>();
        FakeWorldQuery world = new FakeWorldQuery(null, 5L);
        StorageRegistry registry = new StorageRegistry(world, descriptors, events::add);
        FakeStorageProvider provider = new FakeStorageProvider(PROVIDER);
        assertTrue(registry.registerProvider(provider, WRITABLE, "core"));
        StorageCatalog catalog = catalog(descriptors, PROVIDER, StorageAccessMode.READ_WRITE, 100L);
        assertTrue(registry.apply(new DiscoveryResult(catalog, List.of())));
        StorageRef ref = catalog.entries().get(0).ref();
        provider.reader = r -> validSnapshot(r, 100L, 9L);
        StorageSnapshot live = registry.snapshot(ref);
        assertEquals(Confidence.CONFIRMED, live.confidence());
        assertTrue(registry.cached(ref.id()).isPresent());
        registry.registerVeto((e, i, t) -> i == StorageIntent.WITHDRAW
                ? Optional.of(StorageAccessDecision.deny(StorageAccessMode.DENIED, "RTS-RES-003",
                        "rts.core.storage.protected")) : Optional.empty());
        assertFalse(registry.authorize(ref, StorageIntent.WITHDRAW, 130L).allowed());
        assertTrue(registry.cached(ref.id()).isPresent(), "preview cache is not invalidated or made truthful by authorize");
        registry.clearVetoes();
        world.revision = 6L;
        assertEquals(List.of(), registry.knownStorages());
        assertTrue(registry.cached(ref.id()).isPresent(), "cached UI preview remains available but is not authorization");
        StorageAccessDecision staleRead = registry.authorize(ref, StorageIntent.READ, 131L);
        assertTrue(staleRead.allowed());
        assertEquals(StorageAccessMode.READ_ONLY, staleRead.effectiveMode());
        for (StorageIntent write : List.of(StorageIntent.WITHDRAW, StorageIntent.DEPOSIT)) {
            StorageAccessDecision denied = registry.authorize(ref, write, 131L);
            assertFalse(denied.allowed());
            assertEquals("RTS-RES-003", denied.reasonCode());
        }
        assertFalse(registry.apply(new DiscoveryResult(catalog, List.of())),
                "catalog with worldRevision below current world is ignored after world change");
        world.revision = 7L;
        assertEquals(List.of(), registry.knownStorages());
        assertTrue(registry.authorize(ref, StorageIntent.READ, 132L).allowed());
        assertFalse(registry.authorize(ref, StorageIntent.WITHDRAW, 132L).allowed());
    }
}
