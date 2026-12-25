package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Read-only LP request-table observation port. Never clicks/opens/sends or mutates LP. */
public interface LpRequestTableGateway {

    Optional<LpTableObservation> observe(StorageRef ref, long tick);

    /** One occupied request-table slot (index 0..26); ItemKey comes from P030 normalization. */
    record Slot(int index, ItemKey key, long count) {
        public Slot {
            Objects.requireNonNull(key, "key");
            if (index < 0 || index >= LpCodes.SLOT_COUNT) {
                throw new IllegalArgumentException("slot index must be 0..26");
            }
            if (count <= 0) {
                throw new IllegalArgumentException("occupied slot count must be > 0");
            }
        }
    }

    /** Neutral observation of one server-confirmed request table window (27 slots). */
    record LpTableObservation(LpRequestTableRef table, boolean windowConfirmed, WindowIdentity window,
            int slotCount, List<Slot> slots, String diagnosticCode) {
        public LpTableObservation {
            Objects.requireNonNull(table, "table");
            Objects.requireNonNull(window, "window");
            Objects.requireNonNull(slots, "slots");
            Objects.requireNonNull(diagnosticCode, "diagnosticCode");
            if (slotCount < 0) {
                throw new IllegalArgumentException("slotCount must be >= 0");
            }
            if (!diagnosticCode.isEmpty() && !LpCodes.isDiagnosticCode(diagnosticCode)) {
                throw new IllegalArgumentException("unsupported LP diagnostic code");
            }
            List<Slot> copy = new ArrayList<>();
            Set<Integer> indexes = new HashSet<>();
            for (Slot slot : slots) {
                Slot present = Objects.requireNonNull(slot, "slot");
                if (present.index() >= slotCount || !indexes.add(present.index())) {
                    throw new IllegalArgumentException("slot index out of range or duplicate");
                }
                copy.add(present);
            }
            copy.sort(Comparator.comparingInt(Slot::index));
            slots = List.copyOf(copy);
        }
    }
}
