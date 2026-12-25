package com.gtnhrts.rts.automation.storage.modded;

import com.gtnhrts.rts.api.resource.ResourceKind;
import java.util.*;

/**
 * Read-only normalized seam. Default has no world adapter and fails closed; P147/integration supplies a subclass.
 * No method in this type writes containers, NBT, fluids or world state.
 */
public class ModdedReaders {
    public static final class ReadFailure extends Exception {
        private final String code;
        public ReadFailure(String code, String detail) {
            super(detail == null ? "" : detail, null, false, false);
            if (!Set.of("RTS-RES-001", "RTS-RES-003", "RTS-RES-005", "RTS-RES-015").contains(code)) throw new IllegalArgumentException("read failure code");
            this.code = code;
        }
        public String code() { return code; }
    }
    public record RawItem(int slot, String itemId, int meta, String normalizedNbt, long count, int slotCapacity) {}
    public record RawFluid(int tank, String fluidName, String normalizedNbt, long amount, int capacity) {}
    public record RawSnapshot(List<RawItem> items, List<RawFluid> fluids, List<ModdedSlotSpec> specs) {
        public RawSnapshot {
            items = List.copyOf(Objects.requireNonNull(items, "items")); fluids = List.copyOf(Objects.requireNonNull(fluids, "fluids"));
            specs = List.copyOf(Objects.requireNonNull(specs, "specs"));
        }
    }
    /** @MainThread when overridden to access game state; always read-only, never throws checked outside ReadFailure. */
    public RawSnapshot read(ModdedRef ref, ModdedKind kind, long tick) throws ReadFailure {
        throw new ReadFailure("RTS-RES-003", "reader-unavailable");
    }
}
