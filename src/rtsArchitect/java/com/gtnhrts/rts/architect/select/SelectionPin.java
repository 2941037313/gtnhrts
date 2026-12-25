package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Explicit pin only: no inference of machine/controller footprint or hidden world state. */
public record SelectionPin(String pinId, String sourceId, GridPos anchor, SelectionSize size, SelectionTool tool) {
    public SelectionPin {
        if (pinId == null || pinId.isBlank() || pinId.length() > 128 || sourceId == null || sourceId.isBlank()
                || sourceId.length() > 128) {
            throw new IllegalArgumentException("pin/source id must be non-blank and bounded");
        }
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(size, "size");
        Objects.requireNonNull(tool, "tool");
    }
}
