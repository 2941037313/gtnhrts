package com.gtnhrts.rts.automation.storage.modded;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class ModdedReadOnlyProviderTest {
    private static final class Fixture extends ModdedReaders {
        RawSnapshot raw = new RawSnapshot(List.of(), List.of(), List.of()); ReadFailure failure; RuntimeException runtime; int calls; ModdedRef last; long lastTick;
        @Override public RawSnapshot read(ModdedRef ref, ModdedKind kind, long tick) throws ReadFailure {
            calls++; last = ref; lastTick = tick; if (runtime != null) throw runtime; if (failure != null) throw failure; return raw;
        }
    }
    private static final class Harness {
        final ModdedKind kind; final Fixture readers = new Fixture(); final StorageId id = new StorageId("modded-1"); final StorageRef ref;
        final ModdedStorageProvider provider; final AtomicInteger resolves = new AtomicInteger(); RuntimeException resolverFailure;
        Harness(ModdedKind kind) {
            this.kind = kind; ref = new StorageRef(id, kind.providerId());
            ModdedProbe probe = availableProbe();
            provider = new ModdedStorageProvider(kind, r -> {
                resolves.incrementAndGet(); if (resolverFailure != null) throw resolverFailure;
                if (!kind.providerId().equals(r.providerId())) return Optional.empty();
                return Optional.of(kind == ModdedKind.BACKPACK ? ModdedRef.bag("backpack", "local-player", 3) : ModdedRef.block(kind.providerId(), -7, 120, -6, 300));
            }, probe, readers);
        }
        ModdedSlotSpec spec(int index, ResourceKind type, int cap) { return new ModdedSlotSpec(index, type, cap, false, false); }
    }
    private static ModdedReaders.RawItem item(int slot, long count) { return new ModdedReaders.RawItem(slot, "minecraft:stone", 2, "{}", count, 0); }
    private static ModdedReaders.RawFluid fluid(int tank, String name, long amount, int cap) { return new ModdedReaders.RawFluid(tank, name, "", amount, cap); }
    private static ModdedProbe availableProbe() {
        Map<ModdedKind, String> names = new EnumMap<>(ModdedKind.class);
        for (ModdedKind k : ModdedKind.values()) if (k.modId() != null) names.put(k, String.class.getName());
        return new ModdedProbe(ModdedReadOnlyProviderTest.class.getClassLoader(), mod -> true, names);
    }
    private static void assertUnknown(StorageSnapshot snapshot, String code) {
        assertEquals(Confidence.UNKNOWN, snapshot.confidence()); assertTrue(snapshot.entries().isEmpty()); assertEquals(List.of(code), snapshot.diagnosticCodes());
    }
    @Test void drawersExposeLargeLongCountsAndReadOnlySpecsWithMonotonicRevisions() throws Exception {
        Harness h = new Harness(ModdedKind.DRAWER);
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(
                new ModdedReaders.RawItem(2, "minecraft:iron_ingot", 1, "{}", 64, 1024),
                new ModdedReaders.RawItem(0, "minecraft:stone", 2, "{}", 5_000_000_000L, 0)),
                List.of(), List.of(h.spec(2, ResourceKind.ITEM, 1024), h.spec(0, ResourceKind.ITEM, 0)));
        StorageSnapshot first = h.provider.read(h.ref, 100);
        assertEquals(Confidence.OBSERVED, first.confidence()); assertEquals(Source.CONTAINER, first.source()); assertEquals(100, first.observedAt()); assertEquals(1, first.revision()); assertTrue(first.diagnosticCodes().isEmpty());
        assertEquals(2, first.entries().size()); StorageEntry zero = first.entries().get(0);
        assertEquals(0, zero.slot().index()); assertEquals(ItemKey.of("minecraft:stone", 2, "{}"), zero.key()); assertEquals(5_000_000_000L, zero.amount()); assertEquals(Unit.COUNT, zero.unit()); assertEquals(0, zero.slotCapacity()); assertEquals(Confidence.OBSERVED, zero.confidence());
        StorageEntry two = first.entries().get(1); assertEquals(2, two.slot().index()); assertEquals(64, two.amount()); assertEquals(1024, two.slotCapacity());
        ModdedRef resolved = h.readers.last; assertEquals(new ModdedRef("drawer", -7, 120, -6, 300, null, -1), resolved); assertEquals(100, h.readers.lastTick);
        List<ModdedSlotSpec> specs = h.provider.specs(resolved);
        assertEquals(2, specs.size()); assertEquals(0, specs.get(0).index()); assertEquals(1024, specs.get(1).capacity()); assertTrue(specs.stream().noneMatch(s -> s.canInsert() || s.canExtract()));
        assertThrows(UnsupportedOperationException.class, () -> specs.add(h.spec(9, ResourceKind.ITEM, 1)));
        StorageSnapshot second = h.provider.read(h.ref, 105); assertEquals(2, second.revision()); assertEquals(105, second.observedAt()); assertEquals(2, h.resolves.get());
        StorageId otherId = new StorageId("modded-2"); StorageSnapshot other = h.provider.read(new StorageRef(otherId, "drawer"), 105); assertEquals(1, other.revision()); assertEquals(otherId, other.id());
        assertTrue(h.provider.supports(h.ref)); assertFalse(h.provider.supports(new StorageRef(h.id, "vanilla.chest"))); assertEquals("drawer", h.provider.providerId());
    }
    @Test void gtTankIsMachineFluidObservationAndEmptyIsOnlyObservedAfterReadSuccess() throws Exception {
        Harness h = new Harness(ModdedKind.GT_TANK);
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(), List.of(fluid(0, "water", 8000, 16000)), List.of(h.spec(0, ResourceKind.FLUID, 16000)));
        StorageSnapshot wet = h.provider.read(h.ref, 200);
        assertEquals(Source.MACHINE, wet.source()); assertEquals(Confidence.OBSERVED, wet.confidence()); assertEquals(1, wet.entries().size());
        StorageEntry entry = wet.entries().get(0); assertEquals(FluidKey.of("water", ""), entry.key()); assertEquals(8000L, entry.amount()); assertEquals(Unit.MB, entry.unit()); assertEquals(16000, entry.slotCapacity()); assertEquals(0, entry.slot().index());
        List<ModdedSlotSpec> specs = h.provider.specs(h.readers.last); assertEquals(1, specs.size()); assertFalse(specs.get(0).canInsert() || specs.get(0).canExtract());
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(), List.of(), List.of()); StorageSnapshot empty = h.provider.read(h.ref, 201);
        assertEquals(Confidence.OBSERVED, empty.confidence()); assertTrue(empty.entries().isEmpty()); assertTrue(empty.diagnosticCodes().isEmpty()); assertEquals(2, empty.revision());
        h.readers.failure = new ModdedReaders.ReadFailure("RTS-RES-003", "missing-getTankInfo-do-not-display"); StorageSnapshot unavailable = h.provider.read(h.ref, 202);
        assertUnknown(unavailable, "RTS-RES-003"); assertEquals(Source.MACHINE, unavailable.source()); assertEquals(3, unavailable.revision()); assertEquals(202, unavailable.observedAt());
        assertFalse(unavailable.toString().contains("getTankInfo"));
    }
    @Test void gtMachineCombinesItemAndFluidSurfacesButPartialUnsyncedReadIsEntirelyUnknown() {
        Harness h = new Harness(ModdedKind.GT_MACHINE);
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(new ModdedReaders.RawItem(0, "gregtech:gt.dust", 0, "", 2, 64)),
                List.of(fluid(0, "steam", 500, 4000)), List.of(h.spec(0, ResourceKind.ITEM, 64), h.spec(1, ResourceKind.FLUID, 4000)));
        StorageSnapshot observed = h.provider.read(h.ref, 300);
        assertEquals(Confidence.OBSERVED, observed.confidence()); assertEquals(Source.MACHINE, observed.source()); assertEquals(2, observed.entries().size());
        assertTrue(observed.entries().stream().anyMatch(e -> e.key() instanceof ItemKey && e.amount() == 2)); assertTrue(observed.entries().stream().anyMatch(e -> e.key() instanceof FluidKey && e.amount() == 500));
        h.readers.failure = new ModdedReaders.ReadFailure("RTS-RES-003", "client-not-synced"); assertUnknown(h.provider.read(h.ref, 301), "RTS-RES-003");
        h.readers.failure = new ModdedReaders.ReadFailure("RTS-RES-005", "kind-mismatch"); assertUnknown(h.provider.read(h.ref, 302), "RTS-RES-005");
        h.readers.failure = null; h.readers.runtime = new IllegalStateException("secret-stack-world"); StorageSnapshot failed = h.provider.read(h.ref, 303);
        assertUnknown(failed, "RTS-RES-001"); assertEquals(4, failed.revision()); assertFalse(failed.toString().contains("secret-stack-world"));
        assertTrue(h.provider.specs(h.readers.last).isEmpty(), "after runtime failure specs cannot pretend available");
    }
    @Test void backpackUsesResolvedLocalItemSlotAndEnforcesHalfKiBAndSlotBounds() {
        Harness h = new Harness(ModdedKind.BACKPACK);
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(new ModdedReaders.RawItem(4, "minecraft:apple", 0, "", 3, 64)), List.of(), List.of(h.spec(4, ResourceKind.ITEM, 64)));
        StorageSnapshot observed = h.provider.read(h.ref, 400); assertEquals(Confidence.OBSERVED, observed.confidence()); assertEquals(Source.CONTAINER, observed.source()); assertEquals(1, observed.entries().size());
        assertEquals(3L, observed.entries().get(0).amount()); assertEquals(new SlotRef(h.id, 4), observed.entries().get(0).slot());
        ModdedRef target = h.readers.last; assertEquals("local-player", target.playerUuid()); assertTrue(target.backpack()); assertEquals(3, target.itemSlot()); assertEquals(400, h.readers.lastTick);
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(), List.of(), List.of()); StorageSnapshot empty = h.provider.read(h.ref, 401); assertEquals(Confidence.OBSERVED, empty.confidence()); assertTrue(empty.entries().isEmpty());
        h.readers.failure = new ModdedReaders.ReadFailure("RTS-RES-003", "unknown-backpack-format"); assertUnknown(h.provider.read(h.ref, 402), "RTS-RES-003");
        List<ModdedReaders.RawItem> many = new ArrayList<>(); for (int i = 0; i < 257; i++) many.add(new ModdedReaders.RawItem(i, "minecraft:apple", 0, "", 1, 64));
        h.readers.failure = null; h.readers.raw = new ModdedReaders.RawSnapshot(many, List.of(), List.of()); assertUnknown(h.provider.read(h.ref, 403), "RTS-RES-015"); assertEquals(5, h.provider.read(h.ref, 404).revision());
        ModdedStorageProvider unresolved = new ModdedStorageProvider(ModdedKind.BACKPACK, ref -> Optional.empty(), availableProbe(), h.readers);
        assertUnknown(unresolved.read(h.ref, 405), "RTS-RES-003");
    }
    @Test void genericInventoryAndFluidAreReadOnlyContainerFactsAndMixedOrUnsupportedIsUnknown() {
        Harness inv = new Harness(ModdedKind.GENERIC_INVENTORY);
        inv.readers.raw = new ModdedReaders.RawSnapshot(List.of(item(1, 12)), List.of(), List.of(inv.spec(1, ResourceKind.ITEM, 64)));
        StorageSnapshot i = inv.provider.read(inv.ref, 500); assertEquals(Source.CONTAINER, i.source()); assertEquals(Confidence.OBSERVED, i.confidence()); assertEquals(12L, i.entries().get(0).amount());
        inv.readers.raw = new ModdedReaders.RawSnapshot(List.of(item(1, 12)), List.of(fluid(0, "lava", 10, 100)), List.of());
        assertUnknown(inv.provider.read(inv.ref, 501), "RTS-RES-015");
        Harness fl = new Harness(ModdedKind.GENERIC_FLUID);
        fl.readers.raw = new ModdedReaders.RawSnapshot(List.of(), List.of(fluid(2, "lava", 100, 1000)), List.of(fl.spec(2, ResourceKind.FLUID, 1000)));
        StorageSnapshot f = fl.provider.read(fl.ref, 502); assertEquals(Source.CONTAINER, f.source()); assertEquals(Confidence.OBSERVED, f.confidence()); assertEquals(FluidKey.of("lava", ""), f.entries().get(0).key());
        Harness unsupported = new Harness(ModdedKind.GENERIC_INVENTORY); ModdedStorageProvider defaultReaders = new ModdedStorageProvider(ModdedKind.GENERIC_INVENTORY, r -> Optional.of(ModdedRef.block("modded.inventory", 0, 1, 2, 3)), availableProbe(), new ModdedReaders());
        assertUnknown(defaultReaders.read(unsupported.ref, 503), "RTS-RES-003"); assertTrue(defaultReaders.specs(ModdedRef.block("modded.inventory", 0, 1, 2, 3)).isEmpty());
    }
    @Test void malformedRawNeverBecomesConfirmedEmptyAndEveryFailureConsumesRevision() {
        Harness h = new Harness(ModdedKind.DRAWER);
        h.readers.runtime = new IllegalStateException("world-null-sensitive");
        StorageSnapshot first = h.provider.read(h.ref, 600); assertUnknown(first, "RTS-RES-001"); assertEquals(1, first.revision()); assertFalse(first.toString().contains("sensitive"));
        h.readers.runtime = null;
        List<ModdedReaders.RawSnapshot> malformed = List.of(
                new ModdedReaders.RawSnapshot(List.of(item(0, 0)), List.of(), List.of()),
                new ModdedReaders.RawSnapshot(List.of(item(0, -2)), List.of(), List.of()),
                new ModdedReaders.RawSnapshot(List.of(item(0, 1), item(0, 2)), List.of(), List.of()),
                new ModdedReaders.RawSnapshot(List.of(new ModdedReaders.RawItem(0, "", 0, "", 1, 0)), List.of(), List.of()),
                new ModdedReaders.RawSnapshot(List.of(new ModdedReaders.RawItem(0, "minecraft:stone", 40000, "", 1, 0)), List.of(), List.of()),
                new ModdedReaders.RawSnapshot(List.of(new ModdedReaders.RawItem(0, "minecraft:stone", 0, null, 1, 0)), List.of(), List.of()),
                new ModdedReaders.RawSnapshot(List.of(new ModdedReaders.RawItem(0, "minecraft:stone", 0, "", 1, -1)), List.of(), List.of()),
                new ModdedReaders.RawSnapshot(List.of(item(0, 1)), List.of(fluid(0, "water", 1, 1)), List.of()),
                new ModdedReaders.RawSnapshot(List.of(), List.of(), List.of(h.spec(0, ResourceKind.ITEM, 1), h.spec(0, ResourceKind.ITEM, 2))),
                new ModdedReaders.RawSnapshot(List.of(), List.of(), List.of(h.spec(0, ResourceKind.FLUID, 1))));
        long expectedRevision = 2;
        for (ModdedReaders.RawSnapshot raw : malformed) { h.readers.raw = raw; StorageSnapshot s = h.provider.read(h.ref, 600); assertUnknown(s, "RTS-RES-015"); assertEquals(expectedRevision++, s.revision()); assertTrue(h.provider.specs(h.readers.last).isEmpty()); }
        List<ModdedReaders.RawItem> oversized = new ArrayList<>(); for (int i = 0; i <= 1024; i++) oversized.add(new ModdedReaders.RawItem(i, "minecraft:stone", 0, "", 1, 0));
        h.readers.raw = new ModdedReaders.RawSnapshot(oversized, List.of(), List.of()); assertUnknown(h.provider.read(h.ref, 600), "RTS-RES-015");
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(), List.of(), List.of()); StorageSnapshot recovered = h.provider.read(h.ref, 600);
        assertEquals(Confidence.OBSERVED, recovered.confidence()); assertEquals(expectedRevision + 1, recovered.revision());
        Harness fluidMany = new Harness(ModdedKind.GENERIC_FLUID); List<ModdedReaders.RawFluid> tanks = new ArrayList<>(); for (int i = 0; i <= 64; i++) tanks.add(fluid(i, "water", 1, 1000));
        fluidMany.readers.raw = new ModdedReaders.RawSnapshot(List.of(), tanks, List.of()); assertUnknown(fluidMany.provider.read(fluidMany.ref, 600), "RTS-RES-015");
        h.readers.runtime = null; h.readers.failure = new ModdedReaders.ReadFailure("RTS-RES-015", "raw-too-large-detail"); assertUnknown(h.provider.read(h.ref, 601), "RTS-RES-015");
    }
    @Test void badRefsResolverFailuresAndProbeUnavailableFailClosedWithoutReaderCalls() throws Exception {
        Harness h = new Harness(ModdedKind.DRAWER);
        StorageRef foreign = new StorageRef(h.id, "gt.tank"); assertFalse(h.provider.supports(foreign)); assertUnknown(h.provider.read(foreign, 700), "RTS-RES-005"); assertEquals(0, h.readers.calls);
        h.resolverFailure = new SecurityException("secret-resolver-stack"); StorageSnapshot denied = h.provider.read(h.ref, 701); assertUnknown(denied, "RTS-RES-003"); assertFalse(denied.toString().contains("secret-resolver")); assertEquals(0, h.readers.calls);
        h.resolverFailure = null; AtomicInteger resolved = new AtomicInteger(); AtomicInteger read = new AtomicInteger();
        ModdedStorageProvider mismatched = new ModdedStorageProvider(ModdedKind.DRAWER, r -> { resolved.incrementAndGet(); return Optional.of(ModdedRef.block("backpack", 0, 1, 2, 3)); },
                availableProbe(), new ModdedReaders() { @Override public RawSnapshot read(ModdedRef r, ModdedKind k, long t) { read.incrementAndGet(); return new RawSnapshot(List.of(), List.of(), List.of()); } });
        assertUnknown(mismatched.read(h.ref, 702), "RTS-RES-005"); assertEquals(1, resolved.get()); assertEquals(0, read.get());
        ModdedStorageProvider missingMod = new ModdedStorageProvider(ModdedKind.DRAWER, r -> { resolved.incrementAndGet(); return Optional.of(ModdedRef.block("drawer", 0, 1, 2, 3)); },
                new ModdedProbe(new ClassLoader(null) {}, mod -> false), new ModdedReaders() { @Override public RawSnapshot read(ModdedRef r, ModdedKind k, long t) { read.incrementAndGet(); return new RawSnapshot(List.of(), List.of(), List.of()); } });
        assertUnknown(missingMod.read(h.ref, 703), "RTS-RES-003"); assertEquals(1, resolved.get()); assertEquals(0, read.get());
        ModdedRef block = ModdedRef.block("drawer", 0, 1, 2, 3);
        h.readers.raw = new ModdedReaders.RawSnapshot(List.of(item(0, 3)), List.of(), List.of(h.spec(0, ResourceKind.ITEM, 0)));
        List<ModdedSlotSpec> valid = h.provider.specs(block); assertEquals(1, valid.size()); assertThrows(UnsupportedOperationException.class, () -> valid.clear());
        assertTrue(h.provider.specs(ModdedRef.block("gt.tank", 0, 1, 2, 3)).isEmpty());
        h.readers.runtime = new IllegalStateException("secret"); assertTrue(h.provider.specs(block).isEmpty()); assertTrue(h.provider.specs(null).isEmpty());
    }
}
