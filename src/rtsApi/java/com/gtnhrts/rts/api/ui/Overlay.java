package com.gtnhrts.rts.api.ui;

import java.util.Map;
import java.util.Objects;

public record Overlay(
        String id,
        OverlayKind kind,
        PageId owner,
        boolean modal,
        boolean passThrough,
        Rect screenBounds,
        double zOrder,
        Map<String, Object> data) {

    public Overlay {
        Objects.requireNonNull(id, "id");
        if (id.isEmpty()) {
            throw new IllegalArgumentException("overlay id must not be empty");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(screenBounds, "screenBounds");
        data = Map.copyOf(Objects.requireNonNull(data, "data"));
        if (passThrough && (modal || kind != OverlayKind.HUD)) {
            throw new IllegalArgumentException("passThrough is only valid for non-modal HUD overlays");
        }
    }
}
