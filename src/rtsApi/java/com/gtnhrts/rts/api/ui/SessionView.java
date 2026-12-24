package com.gtnhrts.rts.api.ui;

import java.util.Objects;
import java.util.UUID;

public record SessionView(
        String worldKey,
        int dimension,
        boolean inWorld,
        UUID playerId,
        String playerName,
        boolean automationActive,
        long sessionGeneration) {

    public SessionView {
        Objects.requireNonNull(worldKey, "worldKey");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(playerName, "playerName");
        if (sessionGeneration < 0L) {
            throw new IllegalArgumentException("sessionGeneration must be >= 0");
        }
    }
}
