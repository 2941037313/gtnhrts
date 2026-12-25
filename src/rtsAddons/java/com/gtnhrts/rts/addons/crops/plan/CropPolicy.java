package com.gtnhrts.rts.addons.crops.plan;

import java.util.List;
import java.util.Objects;

/** Deterministic planning limits; keepLastParents never lets a consuming action use the last seed lot unit. */
public record CropPolicy(int maxRounds, int maxNodes, int maxFields, boolean keepLastParents,
        boolean allowExpansion, boolean mutationUncertainty, List<String> fieldPriority) {
    public static final int MAX_ROUNDS_CEILING = 4096;
    public static final int MAX_NODES_CEILING = 8192;
    public static final int MAX_FIELDS_CEILING = 64;

    public CropPolicy {
        if (maxRounds < 0 || maxRounds > MAX_ROUNDS_CEILING || maxNodes < 0 || maxNodes > MAX_NODES_CEILING
                || maxFields < 0 || maxFields > MAX_FIELDS_CEILING) {
            throw new IllegalArgumentException("policy limit out of supported range");
        }
        Objects.requireNonNull(fieldPriority, "fieldPriority");
        fieldPriority = List.copyOf(fieldPriority);
        if (fieldPriority.size() > MAX_FIELDS_CEILING || fieldPriority.stream().anyMatch(id -> id == null || id.isBlank())
                || fieldPriority.stream().distinct().count() != fieldPriority.size()) {
            throw new IllegalArgumentException("fieldPriority must contain distinct non-blank ids");
        }
    }

    public static CropPolicy standard() {
        return new CropPolicy(32, 256, 64, true, false, true, List.of());
    }

    public static CropPolicy limited(int maxRounds, int maxNodes, int maxFields, boolean keepLastParents,
            boolean allowExpansion, boolean mutationUncertainty, List<String> fieldPriority) {
        return new CropPolicy(maxRounds, maxNodes, maxFields, keepLastParents, allowExpansion, mutationUncertainty,
                fieldPriority);
    }
}
