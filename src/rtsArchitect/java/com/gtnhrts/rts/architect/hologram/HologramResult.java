package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.build.ToolCapability;
import java.util.*;

/** Immutable adapter result carrying capability, scope, mapping, guidance/readback evidence and degradation. */
public record HologramResult(HologramOutcome outcome, String primaryCode, List<String> diagnostics,
        ProjectorDescriptor descriptor, ToolCapability capability, long worldRevision, long observedAtTick,
        Optional<HologramScope> scope, Optional<HologramPlanMapping> mapping, Optional<HologramGuide> guide,
        Optional<HologramReadback> readback, Optional<StructureLibReadback> structureLib) {
    public HologramResult {
        Objects.requireNonNull(outcome, "outcome");
        primaryCode = primaryCode == null ? "" : primaryCode;
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(capability, "capability");
        scope = scope == null ? Optional.empty() : scope;
        mapping = mapping == null ? Optional.empty() : mapping;
        guide = guide == null ? Optional.empty() : guide;
        readback = readback == null ? Optional.empty() : readback;
        structureLib = structureLib == null ? Optional.empty() : structureLib;
    }
    public boolean confirmed() { return outcome == HologramOutcome.READBACK_CONFIRMED; }
}
