package com.gtnhrts.rts.api.core;

import java.util.Objects;

public record InstructionProgress(int done, int total, String detailKey) {

    public InstructionProgress {
        if (done < 0) {
            throw new IllegalArgumentException("done must be >= 0");
        }
        if (total >= 0 && done > total) {
            throw new IllegalArgumentException("done must not exceed total");
        }
        Objects.requireNonNull(detailKey, "detailKey");
    }
}
