package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.FormationState;
import java.util.*;

/** Per-cell readback evidence. UNKNOWN is not air/missing, optional formation is present only for multiblock plans. */
public record HologramReadback(long worldRevision, long observedAtTick, boolean stale, boolean planRevisionCurrent,
        Optional<FormationState> formationState, List<Cell> cells, int matched, int mismatched, int missing,
        int unknown, int outOfRange, List<String> codes, boolean formationConfirmed) {
    public enum Status { MATCHED, MISMATCHED, MISSING, UNKNOWN, OUT_OF_RANGE }
    public record Cell(int stepIndex, GridPos target, String expectedBlockId, int expectedMeta,
            boolean expectedConfigReadable, String actualBlockId, Integer actualMeta, Status status, String code, String detail) {
        public Cell {
            if (stepIndex < 0) throw new IllegalArgumentException("stepIndex must be >= 0");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(expectedBlockId, "expectedBlockId");
            actualBlockId = actualBlockId == null ? "" : actualBlockId;
            Objects.requireNonNull(status, "status");
            code = code == null ? "" : code;
            detail = detail == null ? "" : detail;
        }
    }
    public HologramReadback {
        formationState = formationState == null ? Optional.empty() : formationState;
        cells = List.copyOf(Objects.requireNonNull(cells, "cells"));
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
        if (matched < 0 || mismatched < 0 || missing < 0 || unknown < 0 || outOfRange < 0)
            throw new IllegalArgumentException("negative readback count");
        if (matched + mismatched + missing + unknown + outOfRange != cells.size())
            throw new IllegalArgumentException("readback counts must sum to cells");
    }
    public boolean allMatched() { return !stale && !cells.isEmpty() && matched == cells.size(); }
    public boolean allMatchedOrEmpty() { return !stale && mismatched == 0 && missing == 0 && unknown == 0 && outOfRange == 0; }
}
