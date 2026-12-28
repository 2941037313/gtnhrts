package com.gtnhrts.rts.architect.build.diag;

import java.util.Objects;

/** Bounded identity/status/revision/tick evidence; deliberately no inventory, energy or player data. */
public record BuildEvidence(String source, String evidenceRef, String status, long revision, long tick) {
    public BuildEvidence {
        source = token(source, 48);
        evidenceRef = token(evidenceRef, 128);
        status = token(status, 64);
        if (revision < 0 || tick < 0) throw new IllegalArgumentException("negative revision or tick");
    }
    private static String token(String value, int max) {
        Objects.requireNonNull(value, "evidence field");
        if (value.isBlank() || value.length() > max || !value.matches("[A-Za-z0-9_.:+-]+")) {
            throw new IllegalArgumentException("evidence must be a bounded token");
        }
        return value;
    }
}
