package com.gtnhrts.rts.api.blueprint;

import java.util.List;
import java.util.Objects;

/**
 * Immutable blueprint metadata. It is a plain snapshot: agreement between the declared format,
 * version, counts and the actual content is checked by the model validator (P079) so malformed
 * input can be reported through structured issues instead of being rejected silently or guessed.
 * The warnings list is an immutable copy.
 */
public record BlueprintMeta(
        String sourceName,
        BlueprintFormat format,
        int formatVersion,
        String sourceHash,
        int cellCount,
        int missingCount,
        List<String> warnings) {

    public BlueprintMeta {
        Objects.requireNonNull(sourceName, "sourceName");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(sourceHash, "sourceHash");
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
    }
}
