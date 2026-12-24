package com.gtnhrts.rts.core.migrate;

import java.util.Objects;

public record FileSnapshot(String relativePath, long bytes, String sha256, long mtimeMillis) {
    public FileSnapshot {
        Objects.requireNonNull(relativePath, "relativePath");
        Objects.requireNonNull(sha256, "sha256");
        if (bytes < 0 || mtimeMillis < 0) throw new IllegalArgumentException("negative snapshot field");
        if (!sha256.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid sha256");
    }
}
