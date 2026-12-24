package com.gtnhrts.rts.autocore.item;

import com.gtnhrts.rts.api.resource.MatchMode;
import java.util.Objects;

/** Immutable result of a planning comparison; only exact identity is executable. */
public record MatchDecision(boolean matched, String basis, boolean evidenceMissing) {

    public MatchDecision {
        Objects.requireNonNull(basis, "basis");
        if (basis.isBlank()) {
            throw new IllegalArgumentException("basis must not be blank");
        }
    }

    public boolean executionAllowed() {
        return matched && ItemMatchPolicy.EXACT_BASIS.equals(basis);
    }

    public boolean executionAllowed(MatchMode mode) {
        return ItemMatchPolicy.executionAllowed(mode);
    }
}
