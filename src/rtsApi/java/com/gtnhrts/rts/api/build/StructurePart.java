package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.util.Objects;
import java.util.Set;

/**
 * One structural part role. {@code acceptedBlockIds} is an immutable set of exact block ids; an
 * empty set is never guessed as "anything" by the API.
 */
public record StructurePart(StructureRole role, boolean required, Set<String> acceptedBlockIds) {

    public StructurePart {
        Objects.requireNonNull(role, "role");
        acceptedBlockIds = Set.copyOf(Objects.requireNonNull(acceptedBlockIds, "acceptedBlockIds"));
    }
}
