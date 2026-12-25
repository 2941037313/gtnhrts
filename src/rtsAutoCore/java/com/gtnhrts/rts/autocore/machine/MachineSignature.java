package com.gtnhrts.rts.autocore.machine;

import java.util.Objects;

/**
 * A recognition signature with nullable wildcards. A non-null field must match the corresponding
 * raw block identity exactly.
 */
public record MachineSignature(String blockId, String stateKey, String typeId) {

    public MachineSignature {
        if (blockId == null && stateKey == null && typeId == null) {
            throw new IllegalArgumentException("a signature needs at least one concrete field");
        }
        requireNonEmptyIfPresent(blockId, "blockId");
        requireNonEmptyIfPresent(stateKey, "stateKey");
        requireNonEmptyIfPresent(typeId, "typeId");
    }

    public boolean matches(String rawBlockId, String rawStateKey, String rawTypeId) {
        return fieldMatches(blockId, rawBlockId)
                && fieldMatches(stateKey, rawStateKey)
                && fieldMatches(typeId, rawTypeId);
    }

    private static boolean fieldMatches(String expected, String observed) {
        return expected == null || expected.equals(observed);
    }

    private static void requireNonEmptyIfPresent(String value, String name) {
        if (value != null && value.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty when present");
        }
    }
}
