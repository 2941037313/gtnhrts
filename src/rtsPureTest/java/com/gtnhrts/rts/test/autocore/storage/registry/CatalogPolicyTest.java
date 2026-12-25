package com.gtnhrts.rts.test.autocore.storage.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.autocore.storage.registry.UnknownStorageAccess;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class CatalogPolicyTest {

    private static StorageProviderDescriptor desc(String id, StorageCategory category,
            StorageAccessMode access, Set<String> blocks, Set<String> tiles, int priority) {
        return new StorageProviderDescriptor(id, category, access,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                blocks, tiles, false, false, priority);
    }

    @Test
    void standardPolicyHasConservativeDefaultsAndBoundedLimits() {
        CatalogPolicy policy = CatalogPolicy.standard();
        assertEquals(8, policy.scanRadius());
        assertEquals(512, policy.maxCandidates());
        assertEquals(256, policy.maxEntries());
        assertTrue(policy.includePlayerInventory());
        assertEquals(EnumSet.allOf(StorageCategory.class), policy.allowedCategories());
        assertEquals(UnknownStorageAccess.READ_ONLY, policy.unknownAccess());
        assertEquals(Set.of(), policy.denyProviderIds());
        assertEquals(UnknownStorageAccess.READ_ONLY, UnknownStorageAccess.valueOf("READ_ONLY"));
        assertEquals(UnknownStorageAccess.EXCLUDE, UnknownStorageAccess.values()[1]);
    }

    @Test
    void invalidPolicyBoundsAndNullsAreRejected() {
        Set<StorageCategory> all = EnumSet.allOf(StorageCategory.class);
        assertThrows(IllegalArgumentException.class, () -> new CatalogPolicy(-1, 10, 5, true, all, UnknownStorageAccess.READ_ONLY, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CatalogPolicy(17, 10, 5, true, all, UnknownStorageAccess.READ_ONLY, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CatalogPolicy(8, 0, 5, true, all, UnknownStorageAccess.READ_ONLY, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CatalogPolicy(8, 10, 0, true, all, UnknownStorageAccess.READ_ONLY, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CatalogPolicy(8, 2, 3, true, all, UnknownStorageAccess.READ_ONLY, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CatalogPolicy(8, 10, 5, true, Set.of(), UnknownStorageAccess.READ_ONLY, Set.of()));
        assertThrows(NullPointerException.class, () -> new CatalogPolicy(8, 10, 5, true, null, UnknownStorageAccess.READ_ONLY, Set.of()));
        assertThrows(NullPointerException.class, () -> new CatalogPolicy(8, 10, 5, true, all, null, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CatalogPolicy(8, 10, 5, true, all, UnknownStorageAccess.READ_ONLY, Set.of("Bad Id")));
    }

    @Test
    void descriptorValidatesIdsCategoryAndCanonicalizesRuleKeys() {
        StorageProviderDescriptor descriptor = new StorageProviderDescriptor("vanilla.chest", StorageCategory.CONTAINER,
                StorageAccessMode.READ_WRITE,
                EnumSet.of(StorageCapability.READ, StorageCapability.WITHDRAW, StorageCapability.DEPOSIT),
                Set.of("MINECRAFT:CHEST"), Set.of("Chest"), false, false, 5);
        assertEquals(Set.of("minecraft:chest"), descriptor.blockIds());
        assertEquals(Set.of("Chest"), descriptor.tileTypeIds());
        assertThrows(UnsupportedOperationException.class, () -> descriptor.capabilities().add(StorageCapability.FLUID));
        assertThrows(IllegalArgumentException.class, () -> desc("Bad", StorageCategory.CONTAINER, StorageAccessMode.READ_ONLY, Set.of(), Set.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> desc("unknown", StorageCategory.CONTAINER, StorageAccessMode.READ_ONLY, Set.of(), Set.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> desc("a.b", StorageCategory.UNKNOWN, StorageAccessMode.READ_ONLY, Set.of(), Set.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> desc("a.b", StorageCategory.CONTAINER, StorageAccessMode.READ_ONLY, Set.of("NoColon"), Set.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> desc("a.b", StorageCategory.CONTAINER, StorageAccessMode.READ_ONLY, Set.of(), Set.of(" "), 0));
        assertThrows(RuntimeException.class, () -> desc("a.b", StorageCategory.CONTAINER, null, Set.of(), Set.of(), 0));
    }

    @Test
    void registryRejectsDuplicatesAndRuleConflictsKeepingFirstAndDiagnosingMod010() {
        List<DiagnosticEvent> events = new ArrayList<>();
        ProviderDescriptorRegistry registry = new ProviderDescriptorRegistry(events::add);
        StorageProviderDescriptor chest = desc("vanilla.chest", StorageCategory.CONTAINER, StorageAccessMode.READ_WRITE,
                Set.of("minecraft:chest"), Set.of("chest"), 10);
        assertTrue(registry.register(chest, "core"));
        assertFalse(registry.register(desc("vanilla.chest", StorageCategory.CONTAINER, StorageAccessMode.READ_WRITE,
                Set.of("minecraft:trapped_chest"), Set.of(), 1), "other"));
        assertEquals(1, events.size());
        assertEquals("RTS-MOD-010", events.get(0).reasonCode());
        assertEquals("duplicate-provider", events.get(0).fields().get("reason"));
        assertEquals(chest, registry.find("vanilla.chest").orElseThrow());
        assertFalse(registry.register(desc("other.block", StorageCategory.MACHINE, StorageAccessMode.READ_ONLY,
                Set.of("minecraft:chest"), Set.of(), 99), "other"));
        assertEquals("block-rule-conflict", events.get(1).fields().get("reason"));
        assertFalse(registry.register(desc("other.tile", StorageCategory.MACHINE, StorageAccessMode.READ_ONLY,
                Set.of(), Set.of("chest"), 99), "other"));
        assertEquals("tile-rule-conflict", events.get(2).fields().get("reason"));
        assertFalse(registry.register(desc("blank.owner", StorageCategory.MACHINE, StorageAccessMode.READ_ONLY,
                Set.of(), Set.of("machine"), 0), " "));
        assertTrue(events.size() >= 4);
        assertEquals(1, registry.all().size());
    }

    @Test
    void registryMatchingOrdersByPriorityThenProviderIdAndUnregisterIsIdempotent() {
        ProviderDescriptorRegistry registry = new ProviderDescriptorRegistry();
        registry.register(desc("low.rule", StorageCategory.MACHINE, StorageAccessMode.READ_ONLY,
                Set.of("minecraft:blast_furnace"), Set.of(), 1), "m1");
        registry.register(desc("zeta.rule", StorageCategory.CONTAINER, StorageAccessMode.READ_ONLY,
                Set.of("minecraft:furnace"), Set.of(), 5), "m2");
        registry.register(desc("alpha.rule", StorageCategory.MACHINE, StorageAccessMode.READ_ONLY,
                Set.of(), Set.of("furnace"), 5), "m3");
        List<StorageProviderDescriptor> matched = registry.matching("minecraft:furnace", "furnace");
        assertEquals(List.of("alpha.rule", "zeta.rule"),
                matched.stream().map(StorageProviderDescriptor::providerId).toList());
        assertEquals(List.of("low.rule"), registry.matching("minecraft:blast_furnace", null).stream()
                .map(StorageProviderDescriptor::providerId).toList());
        assertTrue(registry.matching(null, null).isEmpty());
        assertEquals("m2", registry.ownerOf("zeta.rule").orElseThrow());
        assertTrue(registry.unregister("zeta.rule"));
        assertFalse(registry.unregister("zeta.rule"));
        assertTrue(registry.find("zeta.rule").isEmpty());
        assertEquals(List.of("alpha.rule"),
                registry.matching("minecraft:furnace", "furnace").stream().map(StorageProviderDescriptor::providerId).toList());
        assertTrue(registry.all().stream().allMatch(d -> d.priority() == 5 || d.priority() == 1));
        assertEquals("zeta.rule".toLowerCase(Locale.ROOT), "zeta.rule");
    }
}
