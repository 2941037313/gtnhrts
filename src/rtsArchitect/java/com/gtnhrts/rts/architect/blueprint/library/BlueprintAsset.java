package com.gtnhrts.rts.architect.blueprint.library;

import java.util.*;

/** Stored asset record with current version, append-only version list and optional deletion tombstone. */
public record BlueprintAsset(BlueprintAssetMeta meta, int currentVersion, List<BlueprintVersion> versions,
        Optional<String> deletedAt) {
    public BlueprintAsset {
        Objects.requireNonNull(meta, "meta");
        versions = List.copyOf(Objects.requireNonNull(versions, "versions"));
        deletedAt = Objects.requireNonNull(deletedAt, "deletedAt");
        if (versions.isEmpty() || versions.size() > BlueprintLibraryLimits.MAX_VERSIONS_PER_ASSET)
            throw new IllegalArgumentException("versions count invalid");
        int currentCount = 0;
        int previous = 0;
        for (BlueprintVersion version : versions) {
            if (version.version() <= previous) throw new IllegalArgumentException("versions must be strictly ascending");
            previous = version.version();
            if (version.current()) { currentCount++; if (version.version() != currentVersion) throw new IllegalArgumentException("current flag mismatch"); }
        }
        if (currentCount != 1) throw new IllegalArgumentException("exactly one current version required");
        if (deletedAt.isPresent() && deletedAt.get().isBlank()) throw new IllegalArgumentException("blank deletedAt");
    }
    public boolean deleted() { return deletedAt.isPresent(); }
    public BlueprintVersion current() { return versions.stream().filter(BlueprintVersion::current).findFirst().orElseThrow(); }
    public Optional<BlueprintVersion> findVersion(int version) {
        return versions.stream().filter(v -> v.version() == version).findFirst();
    }
    public BlueprintAsset withHistory(String updatedAt, List<BlueprintVersion> nextVersions, int nextCurrent) {
        return new BlueprintAsset(meta.withUpdated(updatedAt), nextCurrent, nextVersions, deletedAt);
    }
}
