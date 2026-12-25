package com.gtnhrts.rts.autocore.policy;

import java.util.ArrayList;
import java.util.List;

/** Stable conflict explanation; only rule ids and reason tokens, no player data or raw coordinates. */
public record PolicyConflict(String targetKey, List<String> conflictIds, String reason) {
    public PolicyConflict {
        if (targetKey == null || targetKey.isBlank() || conflictIds == null || reason == null) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        }
        List<String> copy = new ArrayList<>();
        for (String id : conflictIds) {
            if (id != null && !id.isBlank() && !copy.contains(id)) copy.add(id);
        }
        if (copy.isEmpty()) throw new IllegalArgumentException(PolicyCodes.CONFLICT);
        conflictIds = List.copyOf(copy);
    }
}
