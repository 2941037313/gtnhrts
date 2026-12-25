package com.gtnhrts.rts.automation.storage.modded;

import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;

/** Read-only provider for six modded container families. Unknown, unavailable and malformed data never become empty facts. */
public final class ModdedStorageProvider implements StorageProvider {
    private final ModdedKind kind; private final ModdedRefResolver resolver; private final ModdedProbe probe; private final ModdedReaders readers;
    private final Map<StorageId, Long> revisions = new HashMap<>();
    public ModdedStorageProvider(ModdedKind kind, ModdedRefResolver resolver, ModdedProbe probe, ModdedReaders readers) {
        this.kind = Objects.requireNonNull(kind, "kind"); this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.probe = Objects.requireNonNull(probe, "probe"); this.readers = Objects.requireNonNull(readers, "readers");
    }
    @Override public String providerId() { return kind.providerId(); }
    @Override public boolean supports(StorageRef ref) { return ref != null && kind.providerId().equals(ref.providerId()); }
    @Override public StorageSnapshot read(StorageRef ref, long tick) {
        Objects.requireNonNull(ref, "ref"); long safeTick = Math.max(0L, tick); StorageId id = ref.id();
        long revision = revisions.compute(id, (k, old) -> old == null ? 1L : old == Long.MAX_VALUE ? Long.MAX_VALUE : old + 1L);
        if (!supports(ref)) return unknown(id, safeTick, revision, "RTS-RES-005");
        final ModdedCapability capability;
        try { capability = probe.probe(kind); } catch (RuntimeException unavailable) { return unknown(id, safeTick, revision, "RTS-RES-003"); }
        if (capability == null || capability.availability() != ModdedCapability.Availability.AVAILABLE || !kind.equals(capability.kind()))
            return unknown(id, safeTick, revision, "RTS-RES-003");
        final Optional<ModdedRef> located;
        try { located = resolver.resolve(ref); } catch (RuntimeException unavailable) { return unknown(id, safeTick, revision, "RTS-RES-003"); }
        if (located == null || located.isEmpty()) return unknown(id, safeTick, revision, "RTS-RES-003");
        ModdedRef target = located.get();
        if (!kind.providerId().equals(target.providerId())) return unknown(id, safeTick, revision, "RTS-RES-005");
        final ModdedReaders.RawSnapshot raw;
        try { raw = readers.read(target, kind, safeTick); }
        catch (ModdedReaders.ReadFailure failure) { return unknown(id, safeTick, revision, failure.code()); }
        catch (RuntimeException failure) { return unknown(id, safeTick, revision, "RTS-RES-001"); }
        if (raw == null) return unknown(id, safeTick, revision, "RTS-RES-001");
        String invalid = validateRaw(raw); if (invalid != null) return unknown(id, safeTick, revision, invalid);
        try {
            List<StorageEntry> entries = new ArrayList<>();
            List<ModdedReaders.RawItem> items = new ArrayList<>(raw.items()); items.sort(Comparator.comparingInt(ModdedReaders.RawItem::slot));
            for (ModdedReaders.RawItem item : items) {
                ItemKey key = ItemKey.of(item.itemId(), item.meta(), item.normalizedNbt());
                entries.add(new StorageEntry(new SlotRef(id, item.slot()), key, item.count(), key.unit(), item.slotCapacity(), Confidence.OBSERVED, safeTick));
            }
            List<ModdedReaders.RawFluid> fluids = new ArrayList<>(raw.fluids()); fluids.sort(Comparator.comparingInt(ModdedReaders.RawFluid::tank));
            for (ModdedReaders.RawFluid fluid : fluids) {
                FluidKey key = FluidKey.of(fluid.fluidName(), fluid.normalizedNbt());
                entries.add(new StorageEntry(new SlotRef(id, fluid.tank()), key, fluid.amount(), key.unit(), fluid.capacity(), Confidence.OBSERVED, safeTick));
            }
            Source source = kind == ModdedKind.GT_MACHINE || kind == ModdedKind.GT_TANK ? Source.MACHINE : Source.CONTAINER;
            return new StorageSnapshot(id, safeTick, revision, source, Confidence.OBSERVED, entries, List.of());
        } catch (RuntimeException malformed) { return unknown(id, safeTick, revision, "RTS-RES-015"); }
    }
    /** Returns normalized read-only specs; an unavailable/unresolved/failed reader yields an empty list, never guessed slots. */
    public List<ModdedSlotSpec> specs(ModdedRef ref) {
        if (ref == null) return List.of();
        try {
            ModdedCapability c = probe.probe(kind); if (c == null || c.availability() != ModdedCapability.Availability.AVAILABLE) return List.of();
            if (!kind.providerId().equals(ref.providerId())) return List.of();
            ModdedReaders.RawSnapshot raw = readers.read(ref, kind, 0L); if (raw == null || validateRaw(raw) != null) return List.of();
            List<ModdedSlotSpec> copy = new ArrayList<>(raw.specs()); copy.sort(Comparator.comparingInt(ModdedSlotSpec::index)); return List.copyOf(copy);
        } catch (ModdedReaders.ReadFailure | RuntimeException unavailable) { return List.of(); }
    }
    private String validateRaw(ModdedReaders.RawSnapshot raw) {
        List<ModdedReaders.RawItem> items = raw.items(); List<ModdedReaders.RawFluid> fluids = raw.fluids(); List<ModdedSlotSpec> specs = raw.specs();
        if (items.size() > 1024 || fluids.size() > 64 || specs.size() > 1024 || items.size() + fluids.size() > 1024) return "RTS-RES-015";
        boolean inventoryOnly = kind == ModdedKind.DRAWER || kind == ModdedKind.BACKPACK || kind == ModdedKind.GENERIC_INVENTORY;
        boolean fluidOnly = kind == ModdedKind.GT_TANK || kind == ModdedKind.GENERIC_FLUID;
        if (inventoryOnly && !fluids.isEmpty()) return "RTS-RES-015";
        if (fluidOnly && !items.isEmpty()) return "RTS-RES-015";
        if (kind == ModdedKind.BACKPACK && items.size() > 256) return "RTS-RES-015";
        Set<Integer> itemSlots = new HashSet<>();
        for (ModdedReaders.RawItem item : items) {
            if (item == null || item.slot() < 0 || item.slot() >= 1024 || item.itemId() == null || item.itemId().isEmpty() || item.itemId().length() > 256
                    || item.meta() < 0 || item.meta() > 32767 || item.normalizedNbt() == null || item.normalizedNbt().length() > 65536
                    || item.count() <= 0 || item.slotCapacity() < 0 || (kind == ModdedKind.BACKPACK && item.slot() >= 256)
                    || !itemSlots.add(item.slot())) return "RTS-RES-015";
        }
        Set<Integer> fluidTanks = new HashSet<>();
        for (ModdedReaders.RawFluid fluid : fluids) {
            if (fluid == null || fluid.tank() < 0 || fluid.tank() >= 64 || fluid.fluidName() == null || fluid.fluidName().isEmpty() || fluid.fluidName().length() > 256
                    || fluid.normalizedNbt() == null || fluid.normalizedNbt().length() > 65536 || fluid.amount() <= 0 || fluid.capacity() < 0
                    || !fluidTanks.add(fluid.tank())) return "RTS-RES-015";
        }
        Set<Integer> specIndexes = new HashSet<>();
        for (ModdedSlotSpec spec : specs) {
            if (spec == null || spec.index() >= 1024 || !specIndexes.add(spec.index()) || spec.canInsert() || spec.canExtract()) return "RTS-RES-015";
            if (inventoryOnly && spec.kind() != ResourceKind.ITEM) return "RTS-RES-015";
            if (fluidOnly && spec.kind() != ResourceKind.FLUID) return "RTS-RES-015";
        }
        return null;
    }
    private StorageSnapshot unknown(StorageId id, long tick, long revision, String code) {
        Source source = kind == ModdedKind.GT_MACHINE || kind == ModdedKind.GT_TANK ? Source.MACHINE : Source.CONTAINER;
        return new StorageSnapshot(id, tick, revision, source, Confidence.UNKNOWN, List.of(), List.of(code));
    }
}
