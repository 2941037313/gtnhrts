package com.gtnhrts.rts.architect.build.diag;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Export-safe provenance: bounded identity/revision/tick references only, never raw host payloads. */
public record BuildReportEvidence(String planId, String planHash, long worldRevision, long observedAtTick,
        List<String> refs) {
    public BuildReportEvidence {
        planId = safe("planId", planId, 128);
        planHash = safe("planHash", planHash, 128);
        if (worldRevision < 0 || observedAtTick < 0) throw new IllegalArgumentException("negative revision or tick");
        List<String> copy = new ArrayList<>();
        for (String ref : Objects.requireNonNull(refs, "refs")) {
            if (copy.size() >= 64) break;
            copy.add(safe("ref", ref, 128));
        }
        refs = List.copyOf(copy);
    }
    private static String safe(String name, String value, int max) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > max || !value.matches("[A-Za-z0-9_.:+-]+")) {
            throw new IllegalArgumentException("unsafe report evidence " + name);
        }
        return value;
    }
}
