package com.gtnhrts.rts.test.autocore.storage.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.autocore.storage.registry.CatalogAssembler;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCandidate;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalogEntry;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageIdCodec;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.autocore.storage.registry.UnknownStorageAccess;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class CatalogAssemblerTest {

    static final BlockPos POS = new BlockPos(12, 64, -3);
    static final BlockPos EAST = new BlockPos(13, 64, -3);

    static StorageProviderDescriptor descriptor(String id, StorageCategory category, StorageAccessMode access,
            Set<StorageCapability> caps, Set<String> blocks, Set<String> tiles, boolean networkScoped,
            boolean requiresIdentity, int priority) {
        return new StorageProviderDescriptor(id, category, access, caps, blocks, tiles,
                networkScoped, requiresIdentity, priority);
    }

    static ProviderDescriptorRegistry registryWithChest() {
        ProviderDescriptorRegistry registry = new ProviderDescriptorRegistry();
        assertTrue(registry.register(descriptor("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                Set.of("minecraft:chest"), Set.of("chest"), false, false, 10), "core"));
        return registry;
    }

    static StorageCandidate candidate(BlockPos anchor, List<BlockPos> blocks, StorageCategory category,
            String provider, Confidence confidence, StorageAccessMode access, Set<StorageCapability> caps,
            String networkKey) {
        return new StorageCandidate(anchor, blocks, category, provider, Source.CONTAINER, confidence, access,
                caps, networkKey, null, 100L);
    }

    private static StorageCatalog assemble(List<StorageCandidate> candidates, CatalogPolicy policy,
            ProviderDescriptorRegistry descriptors, boolean partial) {
        return CatalogAssembler.assemble(StorageIdCodecTest.SCOPE, 0, 5L, 100L, 3L, candidates, policy,
                descriptors, partial);
    }

    @Test
    void singleLoadedRegisteredChestBecomesObservedStableReadWriteEntry() {
        ProviderDescriptorRegistry descriptors = registryWithChest();
        StorageCandidate c = candidate(POS, List.of(POS), StorageCategory.CONTAINER, "vanilla.chest",
                Confidence.OBSERVED, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT), null);
        StorageCatalog catalog = assemble(List.of(c), CatalogPolicy.standard(), descriptors, false);
        assertEquals(1, catalog.entries().size());
        StorageCatalogEntry entry = catalog.entries().get(0);
        StorageId expectedId = StorageIdCodec.forBlock(StorageIdCodecTest.SCOPE, 0, c);
        assertEquals(expectedId, entry.id());
        assertEquals("vanilla.chest", entry.providerId());
        assertEquals(StorageCategory.CONTAINER, entry.category());
        assertEquals(Source.CONTAINER, entry.source());
        assertEquals(Confidence.OBSERVED, entry.confidence());
        assertEquals(StorageAccessMode.READ_WRITE, entry.accessMode());
        assertTrue(entry.providerRegistered());
        assertTrue(entry.networkKnown());
        assertEquals(null, entry.reasonCode());
        assertEquals(expectedId, catalog.find(expectedId).orElseThrow().id());
        assertEquals(expectedId, catalog.at(POS).orElseThrow().id());
        assertEquals(expectedId, catalog.at(new com.gtnhrts.rts.api.world.WorldPos(0, POS)).orElseThrow().id());
        assertTrue(catalog.at(new com.gtnhrts.rts.api.world.WorldPos(1, POS)).isEmpty());
        assertEquals(5L, catalog.worldRevision());
        assertEquals(100L, catalog.observedAtTick());
        assertEquals(3L, catalog.revision());
        assertFalse(catalog.truncated());
        assertFalse(catalog.partialCoverage());
        assertEquals(List.of(), catalog.diagnosticCodes());
        assertEquals(catalog, assemble(List.of(c), CatalogPolicy.standard(), descriptors, false));
    }

    @Test
    void unregisteredProviderAndUnknownCategoryNeverBecomeWritable() {
        List<DiagnosticEvent> events = new ArrayList<>();
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry(events::add);
        StorageCandidate unregistered = new StorageCandidate(POS, List.of(POS), StorageCategory.CONTAINER,
                "missing.provider", Source.CONTAINER, Confidence.OBSERVED, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW), null, null, 1L);
        StorageCatalog catalog = assemble(List.of(unregistered), CatalogPolicy.standard(), descriptors, false);
        StorageCatalogEntry entry = catalog.entries().get(0);
        assertFalse(entry.providerRegistered());
        assertEquals(StorageAccessMode.READ_ONLY, entry.accessMode());
        assertEquals(Set.of(StorageCapability.READ), entry.capabilities());
        assertEquals("RTS-RES-003", entry.reasonCode());
        assertEquals(List.of("RTS-RES-003"), catalog.diagnosticCodes());

        StorageCandidate unknown = new StorageCandidate(POS, List.of(POS), StorageCategory.UNKNOWN, "unknown",
                Source.INFERRED, Confidence.UNKNOWN, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.DEPOSIT), null, "RTS-RES-003", 1L);
        StorageCatalog included = assemble(List.of(unknown), CatalogPolicy.standard(), descriptors, false);
        assertEquals(1, included.entries().size());
        StorageCatalogEntry unknownEntry = included.entries().get(0);
        assertEquals(StorageCategory.UNKNOWN, unknownEntry.category());
        assertEquals(StorageAccessMode.READ_ONLY, unknownEntry.accessMode());
        assertTrue(unknownEntry.reasonCode().equals("RTS-RES-003"));
        CatalogPolicy exclude = new CatalogPolicy(8, 20, 10, true, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.EXCLUDE, Set.of());
        assertEquals(0, assemble(List.of(unknown), exclude, descriptors, false).entries().size());
    }

    @Test
    void denyListAndCategoryFilterOmitCandidatesAndCapabilitiesNeverExceedDescriptor() {
        ProviderDescriptorRegistry descriptors = registryWithChest();
        StorageCandidate overclaiming = candidate(POS, List.of(POS), StorageCategory.CONTAINER, "vanilla.chest",
                Confidence.OBSERVED, StorageAccessMode.READ_WRITE,
                EnumSet.allOf(StorageCapability.class), null);
        CatalogPolicy deny = new CatalogPolicy(8, 20, 10, true, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of("vanilla.chest"));
        assertEquals(0, assemble(List.of(overclaiming), deny, descriptors, false).entries().size());
        CatalogPolicy onlyMachines = new CatalogPolicy(8, 20, 10, true,
                EnumSet.of(StorageCategory.MACHINE), UnknownStorageAccess.READ_ONLY, Set.of());
        assertEquals(0, assemble(List.of(overclaiming), onlyMachines, descriptors, false).entries().size());
        StorageCatalogEntry entry = assemble(List.of(overclaiming), CatalogPolicy.standard(), descriptors, false)
                .entries().get(0);
        assertEquals(EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                entry.capabilities());
        assertThrows(UnsupportedOperationException.class, () -> entry.capabilities().add(StorageCapability.NETWORK));
    }

    @Test
    void sameIdAdjacentCandidatesMergeBlocksAtMinimumAnchorButCapabilitiesIntersect() {
        ProviderDescriptorRegistry descriptors = registryWithChest();
        StorageCandidate first = new StorageCandidate(POS, List.of(POS), StorageCategory.CONTAINER,
                "vanilla.chest", Source.CONTAINER, Confidence.CONFIRMED, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                null, null, 100L);
        StorageCandidate second = new StorageCandidate(POS, List.of(POS, EAST), StorageCategory.CONTAINER,
                "vanilla.chest", Source.CONTAINER, Confidence.OBSERVED, StorageAccessMode.READ_ONLY,
                EnumSet.of(StorageCapability.READ, StorageCapability.DEPOSIT), null, null, 101L);
        StorageCatalog catalog = assemble(List.of(second, first), CatalogPolicy.standard(), descriptors, false);
        assertEquals(1, catalog.entries().size());
        StorageCatalogEntry entry = catalog.entries().get(0);
        assertEquals(List.of(POS, EAST), entry.blocks());
        assertEquals(POS, entry.anchor());
        assertEquals(StorageAccessMode.READ_ONLY, entry.accessMode());
        assertEquals(Set.of(StorageCapability.READ, StorageCapability.DEPOSIT), entry.capabilities());
        assertEquals(Confidence.OBSERVED, entry.confidence());
        assertEquals(101L, entry.observedAtTick());
        assertEquals(entry.id(), catalog.at(POS).orElseThrow().id());
        assertEquals(entry.id(), catalog.at(EAST).orElseThrow().id());
        assertThrows(UnsupportedOperationException.class, () -> catalog.entries().clear());
    }

    @Test
    void networkScopedWithoutExplicitNetworkKeyIsUnknownReadOnlyWith013AndDistinctIdWithKey() {
        ProviderDescriptorRegistry descriptors = new ProviderDescriptorRegistry();
        descriptors.register(descriptor("ae2.terminal", StorageCategory.AE2_TERMINAL,
                StorageAccessMode.READ_WRITE, EnumSet.allOf(StorageCapability.class), Set.of(),
                Set.of("ae2.tile"), true, true, 1), "core");
        StorageCandidate missingKey = candidate(POS, List.of(POS), StorageCategory.AE2_TERMINAL,
                "ae2.terminal", Confidence.OBSERVED, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW), null);
        StorageCatalogEntry unknown = assemble(List.of(missingKey), CatalogPolicy.standard(), descriptors, false)
                .entries().get(0);
        assertFalse(unknown.networkKnown());
        assertEquals(StorageAccessMode.READ_ONLY, unknown.accessMode());
        assertEquals(Confidence.UNKNOWN, unknown.confidence());
        assertEquals("RTS-RES-013", unknown.reasonCode());
        assertEquals("RTS-RES-013", assemble(List.of(missingKey), CatalogPolicy.standard(), descriptors, false)
                .diagnosticCodes().get(0));
        StorageCandidate keyedA = candidate(POS, List.of(POS), StorageCategory.AE2_TERMINAL,
                "ae2.terminal", Confidence.CONFIRMED, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW), "network-alpha");
        StorageCandidate keyedB = candidate(POS, List.of(POS), StorageCategory.AE2_TERMINAL,
                "ae2.terminal", Confidence.CONFIRMED, StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW), "network-beta");
        StorageCatalog two = assemble(List.of(keyedA, keyedB), CatalogPolicy.standard(), descriptors, false);
        assertEquals(2, two.entries().size());
        assertNotEquals(two.entries().get(0).id(), two.entries().get(1).id());
        assertNotEquals(unknown.id(), two.entries().get(0).id());
        assertTrue(two.entries().stream().allMatch(e -> e.networkKnown() && e.providerRegistered()
                && e.reasonCode() == null && e.accessMode() == StorageAccessMode.READ_WRITE));
        assertEquals(two.entries().get(1).id(), catalogIdFor(two, "ae2.terminal", "network-beta"));
    }

    private static StorageId catalogIdFor(StorageCatalog catalog, String provider, String networkKey) {
        return StorageIdCodec.forNetwork(StorageIdCodecTest.SCOPE, 0, POS, provider, networkKey);
    }

    @Test
    void entriesSortDeterministicallyThenTruncatePrefixWithDiagnosticAndPartialFlag() {
        ProviderDescriptorRegistry descriptors = registryWithChest();
        BlockPos west = new BlockPos(11, 64, -3);
        BlockPos higher = new BlockPos(12, 65, -3);
        StorageCandidate late = candidate(higher, List.of(higher), StorageCategory.CONTAINER, "vanilla.chest",
                Confidence.OBSERVED, StorageAccessMode.READ_WRITE, EnumSet.of(StorageCapability.READ), null);
        StorageCandidate first = candidate(west, List.of(west), StorageCategory.CONTAINER, "vanilla.chest",
                Confidence.OBSERVED, StorageAccessMode.READ_WRITE, EnumSet.of(StorageCapability.READ), null);
        StorageCandidate middle = candidate(POS, List.of(POS), StorageCategory.CONTAINER, "vanilla.chest",
                Confidence.OBSERVED, StorageAccessMode.READ_WRITE, EnumSet.of(StorageCapability.READ), null);
        CatalogPolicy capOne = new CatalogPolicy(8, 10, 1, false, EnumSet.allOf(StorageCategory.class),
                UnknownStorageAccess.READ_ONLY, Set.of());
        StorageCatalog capped = assemble(List.of(late, middle, first), capOne, descriptors, false);
        assertEquals(1, capped.entries().size());
        assertEquals(west, capped.entries().get(0).anchor());
        assertTrue(capped.truncated());
        assertTrue(capped.diagnosticCodes().contains("RTS-INT-007"));
        StorageCatalog full = assemble(List.of(late, middle, first), CatalogPolicy.standard(), descriptors, true);
        assertEquals(List.of(west, POS, higher), full.entries().stream().map(StorageCatalogEntry::anchor).toList());
        assertFalse(full.truncated());
        assertTrue(full.partialCoverage());
        assertEquals(List.of("RTS-INT-007"), full.diagnosticCodes());
        assertThrows(IllegalArgumentException.class, () -> CatalogAssembler.assemble(" ", 0, 0, 0, 0,
                List.of(), CatalogPolicy.standard(), descriptors, false));
    }
}
