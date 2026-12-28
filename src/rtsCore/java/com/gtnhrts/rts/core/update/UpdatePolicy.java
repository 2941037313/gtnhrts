package com.gtnhrts.rts.core.update;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Update checks are opt-in/manual by default; auto-download is deliberately impossible. */
public record UpdatePolicy(boolean enabled, CheckMode mode, Set<Version> ignored, boolean autoDownload) {
    public enum CheckMode { MANUAL, DAILY }
    public UpdatePolicy {
        Objects.requireNonNull(mode, "mode");
        ignored = Set.copyOf(Objects.requireNonNull(ignored, "ignored"));
        if (autoDownload) throw new IllegalArgumentException("autoDownload is unsupported and must be false");
    }
    public static UpdatePolicy defaults() { return new UpdatePolicy(false, CheckMode.MANUAL, Set.of(), false); }
    public UpdatePolicy withIgnored(Version version) {
        Objects.requireNonNull(version, "version");
        LinkedHashSet<Version> copy = new LinkedHashSet<>(ignored);
        copy.add(version);
        return new UpdatePolicy(enabled, mode, Set.copyOf(copy), false);
    }
}
