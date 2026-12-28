package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.build.RepairCell;
import java.util.List;
import java.util.Objects;

/** Advice only. P103 never creates a repair task, executes a cell, rolls back or replays a receipt. */
public record BuildRepairSuggestion(String sourceOrderId, String reason, List<String> codes,
        List<RepairCell> cells) {
    public BuildRepairSuggestion {
        Objects.requireNonNull(sourceOrderId, "sourceOrderId");
        Objects.requireNonNull(reason, "reason");
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
        cells = List.copyOf(Objects.requireNonNull(cells, "cells"));
        if (sourceOrderId.isBlank() || reason.isBlank() || reason.length() > 192) {
            throw new IllegalArgumentException("repair suggestion text bounds");
        }
        for (String code : codes) BuildDiagCodeMap.mapping(code);
    }
    public boolean executable() { return false; }
}
