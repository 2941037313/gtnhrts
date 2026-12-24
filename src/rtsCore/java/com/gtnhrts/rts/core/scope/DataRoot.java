package com.gtnhrts.rts.core.scope;

import java.nio.file.Path;
import java.util.Objects;

/** Authoritative R2 data root: <gameDir>/config/gtnhrts/r2. */
public record DataRoot(Path directory) {

    public DataRoot {
        directory = Objects.requireNonNull(directory, "directory").toAbsolutePath().normalize();
    }

    public static DataRoot of(Path gameDir) {
        return new DataRoot(Objects.requireNonNull(gameDir, "gameDir")
                .resolve("config").resolve("gtnhrts").resolve("r2"));
    }
}
