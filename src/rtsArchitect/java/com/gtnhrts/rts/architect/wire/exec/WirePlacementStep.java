package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** One unit automation.place intent; support is clicked, placement target is pos=support+face. */
public record WirePlacementStep(GridPos pos, GridPos support, Face face, String piece, ItemKey itemToken,
        boolean reused, boolean alreadyMatched, int expectedMask, Map<String, String> instructionArgs) {
    public WirePlacementStep {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(support, "support");
        Objects.requireNonNull(face, "face");
        if (piece == null || piece.isBlank()) throw new IllegalArgumentException("piece");
        Objects.requireNonNull(itemToken, "itemToken");
        if (expectedMask < 0 || expectedMask > 0x3f) throw new IllegalArgumentException("expectedMask");
        instructionArgs = Collections.unmodifiableMap(new LinkedHashMap<>(
                Objects.requireNonNull(instructionArgs, "instructionArgs")));
        if (reused && alreadyMatched) throw new IllegalArgumentException("invalid skip classification");
    }
    /** Factory for skipped cells represented in planner's plan (never submitted). */
    public static WirePlacementStep skipped(GridPos pos, GridPos support, Face face, String piece, ItemKey item,
            boolean reused, boolean alreadyMatched, int expectedMask) {
        return new WirePlacementStep(pos, support, face, piece, item, reused, alreadyMatched, expectedMask, Map.of());
    }
}
