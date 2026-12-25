package com.gtnhrts.rts.api.plan;

import java.util.Objects;
import java.util.Set;

/** C05 explicit shared-group membership; ports are never inferred from adjacency. */
public record SharedGroup(String groupId, SharedKind kind, Set<String> memberStations, Set<String> ports, int capacity,
        String fluidKeyOrNull, String recipeRef) {
    public SharedGroup {
        requireText(groupId, "groupId");
        Objects.requireNonNull(kind, "kind");
        memberStations = Set.copyOf(Objects.requireNonNull(memberStations, "memberStations"));
        ports = Set.copyOf(Objects.requireNonNull(ports, "ports"));
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0");
        }
        if (fluidKeyOrNull != null && fluidKeyOrNull.isBlank()) {
            throw new IllegalArgumentException("fluidKeyOrNull must be null or non-blank");
        }
        Objects.requireNonNull(recipeRef, "recipeRef");
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
