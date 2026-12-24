package com.gtnhrts.rts.api.migrate;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

public record ImportSource(String rootLabel, Path root, String format, long bytes, String sha256,
        boolean readable, List<String> warnings) {
    public ImportSource {
        Objects.requireNonNull(rootLabel, "rootLabel");
        Objects.requireNonNull(root, "root");
        format = format == null ? "" : format;
        sha256 = sha256 == null ? "" : sha256;
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
        if (bytes < 0) throw new IllegalArgumentException("negative bytes");
    }
}
