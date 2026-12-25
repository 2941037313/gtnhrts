package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.ui.OverlayKind;
import java.util.Map;
import java.util.Objects;

/** Read-only Overlay data descriptor; no drawing, capture, coordinates or command code. */
public record UiOverlayContribution(String id, ModuleId owner, OverlayKind kind, double zOrder,
        boolean passThrough, OverlayDataFactory factory) {
    public UiOverlayContribution {
        Objects.requireNonNull(id, "id"); Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(kind, "kind"); Objects.requireNonNull(factory, "factory");
    }
    @FunctionalInterface public interface OverlayDataFactory { Map<String, Object> create(); }
}
