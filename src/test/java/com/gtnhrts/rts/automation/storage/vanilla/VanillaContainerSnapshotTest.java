package com.gtnhrts.rts.automation.storage.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;

/**
 * Headless provider fail-closed coverage. Real ItemStack/InventoryBasic/Container tests are
 * BLOCKED_MC_TEST_HARNESS: Item class initialization casts the JUnit AppClassLoader to Forge
 * LaunchClassLoader. No red Minecraft-initializing test is committed.
 */
final class VanillaContainerSnapshotTest {
    private static final String SCOPE = "world.p034";
    private static final VanillaStorageProvider.VanillaPlayerSource NO_PLAYER =
            (id, tick) -> VanillaStorageProvider.PlayerRead.unavailable("RTS-RES-001");

    private static StorageRef ref(VanillaKind kind) {
        return new StorageRef(VanillaStorageIds.encodeBlock(SCOPE, kind, 0, 3, 64, 5), kind.providerId());
    }

    @Test
    void unrecognizedOrThrowingLookupReturnsEmptyUnknownWithAdvancingRevision() {
        VanillaStorageProvider provider = new VanillaStorageProvider((key, tick) -> {
            throw new IllegalStateException("raw lookup failure must not escape");
        }, NO_PLAYER, new VanillaSnapshotBuilder(), VanillaKind.CHEST);
        StorageRef chest = ref(VanillaKind.CHEST);
        assertTrue(provider.supports(chest));
        StorageSnapshot first = provider.read(chest, 40L);
        assertEquals(Confidence.UNKNOWN, first.confidence());
        assertEquals(Source.CONTAINER, first.source());
        assertEquals(List.of("RTS-RES-001"), first.diagnosticCodes());
        assertTrue(first.entries().isEmpty());
        assertEquals(1L, first.revision());
        assertEquals(40L, first.observedAt());
        assertFalse(first.toString().contains("raw lookup"));
        StorageSnapshot second = provider.read(chest, 41L);
        assertEquals(2L, second.revision());
        assertEquals(Confidence.UNKNOWN, second.confidence());
        assertTrue(second.entries().isEmpty());
    }

    @Test
    void lookupSuppliedStableCodeIsForwardedAndUnknownOtherIsNormalized() {
        AtomicInteger calls = new AtomicInteger();
        VanillaStorageProvider provider = new VanillaStorageProvider((key, tick) -> {
            int call = calls.incrementAndGet();
            if (call == 1) return VanillaContainerLookup.LookupResult.unknown("RTS-RES-005");
            if (call == 2) return VanillaContainerLookup.LookupResult.unknown("NOT-A-CODE");
            return null;
        }, NO_PLAYER, VanillaKind.DOUBLE_CHEST);
        StorageRef ref = ref(VanillaKind.DOUBLE_CHEST);
        assertEquals(List.of("RTS-RES-005"), provider.read(ref, 1L).diagnosticCodes());
        assertEquals(List.of("RTS-RES-001"), provider.read(ref, 2L).diagnosticCodes());
        assertEquals(List.of("RTS-RES-001"), provider.read(ref, 3L).diagnosticCodes());
        assertEquals(4L, provider.read(ref, 4L).revision());
        assertEquals(4, calls.get());
    }

    @Test
    void wrongProviderKindMalformedIdAndNullRefFailBeforeAnyLookup() {
        AtomicInteger lookups = new AtomicInteger();
        VanillaStorageProvider provider = new VanillaStorageProvider((key, tick) -> {
            lookups.incrementAndGet();
            return VanillaContainerLookup.LookupResult.unknown("RTS-RES-001");
        }, NO_PLAYER, new VanillaSnapshotBuilder(), VanillaKind.CHEST);
        StorageId trapped = VanillaStorageIds.encodeBlock(SCOPE, VanillaKind.TRAPPED_CHEST, 0, 1, 2, 3);
        for (StorageRef ref : List.of(new StorageRef(trapped, "vanilla.chest"),
                new StorageRef(new StorageId("v1/bad scope/CHEST/0/1/1/1"), "vanilla.chest"),
                new StorageRef(new StorageId("v1/" + SCOPE + "/UNKNOWN/0/1/1/1"), "vanilla.chest"),
                new StorageRef(new StorageId("v1/" + SCOPE + "/CHEST/0/1/1"), "vanilla.chest"))) {
            assertFalse(provider.supports(ref));
            StorageSnapshot unknown = provider.read(ref, 1L);
            assertEquals(Confidence.UNKNOWN, unknown.confidence());
            assertEquals(List.of("RTS-RES-003"), unknown.diagnosticCodes());
            assertTrue(unknown.entries().isEmpty());
        }
        StorageSnapshot nullRef = provider.read(null, 1L);
        assertEquals(Confidence.UNKNOWN, nullRef.confidence());
        assertEquals(List.of("RTS-RES-003"), nullRef.diagnosticCodes());
        assertFalse(provider.supports(null));
        assertEquals(0, lookups.get());
    }

    @Test
    void playerSourceUnavailableUsesPlayerInventorySourceAndNeverFallsBackToContainer() {
        StorageId id = VanillaStorageIds.encodePlayer(SCOPE, new java.util.UUID(0L, 7L));
        StorageRef ref = new StorageRef(id, VanillaKind.PLAYER.providerId());
        VanillaStorageProvider player = new VanillaStorageProvider(
                (key, tick) -> { throw new AssertionError("player must not use block lookup"); },
                NO_PLAYER, new VanillaSnapshotBuilder(), VanillaKind.PLAYER);
        assertTrue(player.supports(ref));
        StorageSnapshot snapshot = player.read(ref, 8L);
        assertEquals(Confidence.UNKNOWN, snapshot.confidence());
        assertEquals(Source.PLAYER_INVENTORY, snapshot.source());
        assertEquals(List.of("RTS-RES-001"), snapshot.diagnosticCodes());
        assertEquals(1L, snapshot.revision());
        assertTrue(snapshot.entries().isEmpty());
    }

    @Test
    void nullInventoryBuilderFailsClosedWithoutThrowingOrInventingEntries() {
        StorageId id = VanillaStorageIds.encodeBlock(SCOPE, VanillaKind.CHEST, 0, 1, 1, 1);
        StorageSnapshot snapshot = new VanillaSnapshotBuilder().build(id, Source.CONTAINER, null,
                VanillaKind.CHEST, 2L, 3L);
        assertEquals(Confidence.UNKNOWN, snapshot.confidence());
        assertEquals(List.of("RTS-RES-001"), snapshot.diagnosticCodes());
        assertTrue(snapshot.entries().isEmpty());
        assertEquals(2L, snapshot.observedAt());
        assertEquals(3L, snapshot.revision());
    }

    @Test
    void vanillaKindAndStorageIdConstantsAreStableAndPlayerSourceIsScoped() {
        assertEquals(27, VanillaKind.CHEST.storageSlots());
        assertEquals(63, VanillaKind.CHEST.windowSlots());
        assertEquals(54, VanillaKind.DOUBLE_CHEST.storageSlots());
        assertEquals(90, VanillaKind.DOUBLE_CHEST.windowSlots());
        assertEquals(5, VanillaKind.HOPPER.storageSlots());
        assertEquals(41, VanillaKind.HOPPER.windowSlots());
        assertEquals(3, VanillaKind.FURNACE.storageSlots());
        assertEquals(39, VanillaKind.FURNACE.windowSlots());
        assertEquals(36, VanillaKind.PLAYER.storageSlots());
        assertEquals(36, VanillaKind.PLAYER.windowSlots());
        assertEquals(10, VanillaKind.CRAFTING_TABLE.storageSlots());
        assertEquals(46, VanillaKind.CRAFTING_TABLE.windowSlots());
        assertEquals("vanilla.double_chest", VanillaKind.DOUBLE_CHEST.providerId());
        assertEquals("vanilla.crafting_table", VanillaKind.CRAFTING_TABLE.providerId());
        assertEquals(Optional.empty(), VanillaStorageIds.decode(new StorageId("not-an-id")));
        StorageId id = VanillaStorageIds.encodeBlock(SCOPE, VanillaKind.CHEST, -1, -2, 70, 8);
        assertEquals("v1/" + SCOPE + "/CHEST/-1/-2/70/8", id.value());
        VanillaStorageIds.BlockKey key = (VanillaStorageIds.BlockKey) VanillaStorageIds.decode(id).orElseThrow();
        assertEquals(VanillaKind.CHEST, key.kind());
        assertEquals(-1, key.dimension());
    }

    @Test
    void craftingTableIsBlockOnlyAndNeverAStorageProvider() {
        VanillaContainerLookup.LookupResult blockOnly = VanillaContainerLookup.LookupResult.blockOnly(VanillaKind.CRAFTING_TABLE);
        assertEquals(VanillaContainerLookup.Status.BLOCK_ONLY, blockOnly.status());
        assertTrue(blockOnly.first() == null && blockOnly.second() == null);
        assertEquals(VanillaKind.CRAFTING_TABLE, blockOnly.kind());
        assertEquals("", blockOnly.code());
        assertThrows(IllegalArgumentException.class, () -> new VanillaContainerLookup.LookupResult(
                VanillaContainerLookup.Status.BLOCK_ONLY, null, null, null, ""));
        assertThrows(IllegalArgumentException.class, () -> new VanillaContainerLookup.LookupResult(
                VanillaContainerLookup.Status.BLOCK_ONLY, null, null, VanillaKind.CRAFTING_TABLE, "RTS-RES-005"));
        assertThrows(IllegalArgumentException.class, () -> new VanillaContainerLookup.LookupResult(
                VanillaContainerLookup.Status.BLOCK_ONLY, inventoryStub(46, false), null, VanillaKind.CRAFTING_TABLE, ""));

        AtomicInteger lookups = new AtomicInteger();
        VanillaStorageProvider provider = new VanillaStorageProvider((key, tick) -> {
            lookups.incrementAndGet();
            return VanillaContainerLookup.LookupResult.blockOnly(VanillaKind.CRAFTING_TABLE);
        }, NO_PLAYER, new VanillaSnapshotBuilder(), VanillaKind.CRAFTING_TABLE);
        StorageRef ref = ref(VanillaKind.CRAFTING_TABLE);
        assertFalse(provider.supports(ref), "crafting table is a window target, not a storage provider");
        StorageSnapshot snapshot = provider.read(ref, 5L);
        assertEquals(Confidence.UNKNOWN, snapshot.confidence());
        assertEquals(Source.CONTAINER, snapshot.source());
        assertEquals(List.of("RTS-RES-003"), snapshot.diagnosticCodes());
        assertTrue(snapshot.entries().isEmpty());
        assertEquals(5L, snapshot.observedAt());
        assertEquals(1L, snapshot.revision());
        assertEquals(2L, provider.read(ref, 6L).revision());
        assertEquals(0, lookups.get(), "crafting-table provider must fail closed before any block lookup");
    }

    private static net.minecraft.inventory.IInventory inventoryStub(int size, boolean throwOnRead) {
        return (net.minecraft.inventory.IInventory) Proxy.newProxyInstance(
                VanillaContainerSnapshotTest.class.getClassLoader(),
                new Class<?>[] {net.minecraft.inventory.IInventory.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getSizeInventory": return size;
                        case "getStackInSlot":
                            if (throwOnRead) throw new IllegalStateException("injected raw read failure");
                            return null;
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy == args[0];
                        case "toString": return "stub-inventory";
                        default:
                            Class<?> type = method.getReturnType();
                            if (type == boolean.class) return false;
                            if (type == int.class) return 0;
                            if (type == long.class) return 0L;
                            return null;
                    }
                });
    }

    @Test
    void emptyIInventoryStubYieldsObservedEmptySnapshotWithoutLoadingItemClass() {
        String scope = "world.p034";
        StorageId id = VanillaStorageIds.encodeBlock(scope, VanillaKind.CHEST, 0, 2, 3, 4);
        StorageRef ref = new StorageRef(id, "vanilla.chest");
        net.minecraft.inventory.IInventory empty = inventoryStub(27, false);
        VanillaStorageProvider provider = new VanillaStorageProvider((key, tick) ->
                VanillaContainerLookup.LookupResult.found(empty, VanillaKind.CHEST), NO_PLAYER,
                new VanillaSnapshotBuilder(), VanillaKind.CHEST);
        StorageSnapshot snapshot = provider.read(ref, 12L);
        assertEquals(Confidence.OBSERVED, snapshot.confidence());
        assertEquals(Source.CONTAINER, snapshot.source());
        assertTrue(snapshot.entries().isEmpty(), "empty inventory has no occupied entries, not zero entries invented");
        assertEquals(List.of(), snapshot.diagnosticCodes());
        assertEquals(12L, snapshot.observedAt());
        assertEquals(1L, snapshot.revision());
        assertEquals(2L, provider.read(ref, 13L).revision());
    }

    @Test
    void wrongSizeOrThrowingInventoryStubReturnsWholeUnknownWithoutPartialEntries() {
        StorageId id = VanillaStorageIds.encodeBlock("world.p034", VanillaKind.HOPPER, 0, 1, 2, 3);
        StorageRef ref = new StorageRef(id, "vanilla.hopper");
        net.minecraft.inventory.IInventory wrongSize = inventoryStub(6, false);
        VanillaStorageProvider sizeProvider = new VanillaStorageProvider((key, tick) ->
                VanillaContainerLookup.LookupResult.found(wrongSize, VanillaKind.HOPPER), NO_PLAYER,
                new VanillaSnapshotBuilder(), VanillaKind.HOPPER);
        StorageSnapshot badSize = sizeProvider.read(ref, 1L);
        assertEquals(Confidence.UNKNOWN, badSize.confidence());
        assertEquals(List.of("RTS-RES-015"), badSize.diagnosticCodes());
        assertTrue(badSize.entries().isEmpty());
        net.minecraft.inventory.IInventory throwing = inventoryStub(5, true);
        VanillaStorageProvider throwProvider = new VanillaStorageProvider((key, tick) ->
                VanillaContainerLookup.LookupResult.found(throwing, VanillaKind.HOPPER), NO_PLAYER,
                new VanillaSnapshotBuilder(), VanillaKind.HOPPER);
        StorageSnapshot failed = throwProvider.read(ref, 1L);
        assertEquals(Confidence.UNKNOWN, failed.confidence());
        assertEquals(List.of("RTS-RES-001"), failed.diagnosticCodes());
        assertTrue(failed.entries().isEmpty());
    }
}
