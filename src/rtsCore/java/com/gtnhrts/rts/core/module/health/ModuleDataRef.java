package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.data.DataKey;
import java.util.Objects;

/** Relative, read-only reference to one module data artifact; never an absolute path. */
public record ModuleDataRef(DataKey key, String relativePath, boolean exists, boolean backupAvailable,
        boolean quarantined, String versionState) {
    public ModuleDataRef {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(relativePath, "relativePath");
        Objects.requireNonNull(versionState, "versionState");
        if (relativePath.isEmpty() || relativePath.startsWith("/") || relativePath.startsWith("\\")
                || relativePath.contains(":") || relativePath.contains("\\") || relativePath.contains("..")
                || relativePath.equals(".")) {
            throw new IllegalArgumentException("module data reference must be a safe relative path");
        }
    }
}
