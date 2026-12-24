package com.gtnhrts.rts.api.core;

import java.util.Objects;

public record TaskKind(String id) {

    public TaskKind {
        Objects.requireNonNull(id, "id");
        if (!id.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) {
            throw new IllegalArgumentException("TaskKind must be a lowercase dot-separated identifier");
        }
    }

    public static TaskKind of(String id) {
        return new TaskKind(id);
    }
}
