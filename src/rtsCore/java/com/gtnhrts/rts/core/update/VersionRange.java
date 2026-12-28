package com.gtnhrts.rts.core.update;

import java.util.Objects;

/** Half-open [minInclusive, maxExclusive) version range. */
public record VersionRange(Version minInclusive, Version maxExclusive) {
    public VersionRange {
        Objects.requireNonNull(minInclusive, "minInclusive");
        Objects.requireNonNull(maxExclusive, "maxExclusive");
        if (minInclusive.compareTo(maxExclusive) >= 0) throw new IllegalArgumentException("range must be non-empty");
    }
    public boolean contains(Version version) {
        Objects.requireNonNull(version, "version");
        return version.compareTo(minInclusive) >= 0 && version.compareTo(maxExclusive) < 0;
    }
    public static VersionRange parse(String value) {
        Objects.requireNonNull(value, "range");
        String[] parts = value.trim().split("\\.\\.", -1);
        if (parts.length != 2) throw new IllegalArgumentException("range requires min..max");
        return new VersionRange(Version.parse(parts[0]), Version.parse(parts[1]));
    }
    public String canonical() { return minInclusive.canonical() + ".." + maxExclusive.canonical(); }
}
