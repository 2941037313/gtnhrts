package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintLimitsSupport;
import java.util.*;

public record FormatOptions(BlueprintLimits limits, Set<String> knownBlockIds,
        long maxUncompressedBytes, int maxArchiveEntries, double maxCompressionRatio, int maxRegions) {
    public static final long DEFAULT_MAX_UNCOMPRESSED = 64L * 1024L * 1024L;
    public static final int DEFAULT_MAX_ARCHIVE_ENTRIES = 64;
    public static final double DEFAULT_MAX_RATIO = 100.0D;
    public static final int DEFAULT_MAX_REGIONS = 32;
    public FormatOptions {
        if (limits == null) throw new IllegalArgumentException("limits required");
        if (knownBlockIds == null) throw new IllegalArgumentException("knownBlockIds required");
        Set<String> known = new LinkedHashSet<>();
        for (String id : knownBlockIds) {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("blank known block id");
            known.add(id);
        }
        knownBlockIds = Collections.unmodifiableSet(known);
        if (maxUncompressedBytes <= 0L) throw new IllegalArgumentException("maxUncompressedBytes must be > 0");
        if (maxArchiveEntries <= 0) throw new IllegalArgumentException("maxArchiveEntries must be > 0");
        if (!(maxCompressionRatio > 1.0D) || Double.isInfinite(maxCompressionRatio)) {
            throw new IllegalArgumentException("maxCompressionRatio must be finite and > 1");
        }
        if (maxRegions <= 0) throw new IllegalArgumentException("maxRegions must be > 0");
    }
    public static FormatOptions standard() {
        Set<String> known = new LinkedHashSet<>(NbtMapper.standardKnownBlocks());
        known.add(NbtMapper.UNKNOWN_BLOCK_ID);
        return new FormatOptions(BlueprintLimitsSupport.standard(), known, DEFAULT_MAX_UNCOMPRESSED,
                DEFAULT_MAX_ARCHIVE_ENTRIES, DEFAULT_MAX_RATIO, DEFAULT_MAX_REGIONS);
    }
    public FormatOptions withKnownBlocks(Collection<String> ids) {
        if (ids == null) throw new IllegalArgumentException("ids required");
        Set<String> known = new LinkedHashSet<>(knownBlockIds);
        for (String id : ids) {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("blank known block id");
            known.add(id);
        }
        return new FormatOptions(limits, known, maxUncompressedBytes, maxArchiveEntries, maxCompressionRatio, maxRegions);
    }
    public FormatOptions withLimits(BlueprintLimits value) {
        return new FormatOptions(value, knownBlockIds, maxUncompressedBytes, maxArchiveEntries, maxCompressionRatio, maxRegions);
    }
    public FormatOptions withUncompressedLimit(long value) {
        return new FormatOptions(limits, knownBlockIds, value, maxArchiveEntries, maxCompressionRatio, maxRegions);
    }
    public FormatOptions withArchiveLimit(int entries, double ratio) {
        return new FormatOptions(limits, knownBlockIds, maxUncompressedBytes, entries, ratio, maxRegions);
    }
    public FormatOptions withRegions(int regions) {
        return new FormatOptions(limits, knownBlockIds, maxUncompressedBytes, maxArchiveEntries, maxCompressionRatio, regions);
    }
    public boolean isKnownBlock(String blockId) { return blockId != null && knownBlockIds.contains(blockId); }
}
