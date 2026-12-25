package com.gtnhrts.rts.architect.mm.nativeplan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Pure smart-copy content policy. P054 identity is the full blockId+meta+machineId triple; the
 * caller supplies read-only observed/expected facts and P054 classification. No catalog expansion,
 * NBT reading or inventory loading occurs here.
 */
public final class MmSmartCopyPolicy {
    public enum DataClass { BLOCK_ONLY, INVENTORY, ENERGY, PRIVATE_NETWORK, AE_STORAGE, PLAYER_DATA, UNKNOWN }
    public record CellFacts(GridPos pos, BlockIdentity observed, BlockIdentity expected, DataClass dataClass,
            boolean readable, boolean knownMachineType, boolean configReadable, boolean orientationReadable,
            boolean arrayReadable) {
        public CellFacts { Objects.requireNonNull(pos); Objects.requireNonNull(dataClass); }
    }
    public record Verdict(boolean allowed, boolean requireReadback, List<MmDegradeReason> reasons,
            List<GridPos> unverifiedCells, String detail) {
        public Verdict {
            reasons = List.copyOf(Objects.requireNonNull(reasons)); unverifiedCells = List.copyOf(Objects.requireNonNull(unverifiedCells));
            detail = detail == null ? "" : detail;
            if (allowed && (!reasons.isEmpty() || !unverifiedCells.isEmpty())) throw new IllegalArgumentException("allowed verdict cannot carry reasons or unverified cells");
        }
    }
    private MmSmartCopyPolicy() { }
    public static Verdict assess(Set<MmNativeFeature> features, List<CellFacts> cells) {
        Objects.requireNonNull(features);
        if (features.isEmpty() || cells == null || cells.isEmpty()) {
            return new Verdict(false, true, List.of(MmDegradeReason.SMART_COPY_UNVERIFIED), List.of(),
                    "no observed native feature or source cell facts; content is not promised");
        }
        LinkedHashSet<MmDegradeReason> reasons = new LinkedHashSet<>();
        LinkedHashSet<GridPos> unverified = new LinkedHashSet<>();
        for (CellFacts f:cells) {
            if (f == null) { reasons.add(MmDegradeReason.SMART_COPY_UNVERIFIED); continue; }
            boolean bad=false;
            if (!f.readable() || f.observed() == null || f.expected() == null) { reasons.add(MmDegradeReason.SMART_COPY_UNVERIFIED); bad=true; }
            else if (!f.knownMachineType()) { reasons.add(MmDegradeReason.UNKNOWN_MACHINE_TYPE); bad=true; }
            else if (!f.observed().equals(f.expected())) { reasons.add(MmDegradeReason.SOURCE_IDENTITY_MISMATCH); bad=true; }
            if (f.dataClass() == DataClass.UNKNOWN) { reasons.add(MmDegradeReason.SMART_COPY_UNVERIFIED); bad=true; }
            else if (f.dataClass() != DataClass.BLOCK_ONLY) { reasons.add(MmDegradeReason.DATA_FORBIDDEN); bad=true; }
            if (!f.configReadable() || !f.orientationReadable() || !f.arrayReadable()) { reasons.add(MmDegradeReason.CONFIG_OR_ORIENTATION_UNVERIFIED); bad=true; }
            if (bad) unverified.add(f.pos());
        }
        List<GridPos> sorted = new ArrayList<>(unverified);
        sorted.sort(Comparator.comparingInt(GridPos::x).thenComparingInt(GridPos::y).thenComparingInt(GridPos::z));
        boolean allowed = reasons.isEmpty();
        String detail = allowed ? "block-only identity/config/orientation/array facts readable; content still requires world readback"
                : "forbidden/unknown data or unreadable smart-copy facts; do not promise contents";
        return new Verdict(allowed, true, List.copyOf(reasons), List.copyOf(sorted), detail);
    }
}
