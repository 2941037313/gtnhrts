package com.gtnhrts.rts.api.interact;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** A target resolved from snapshot and reach evidence, never guessed from the current window. */
public record InteractionTarget(
        WorldPos pos,
        BlockFace face,
        String expectedType,
        Set<String> requiredCapabilities,
        long maxReachMm) {

    public InteractionTarget {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(face, "face");
        Objects.requireNonNull(expectedType, "expectedType");
        requiredCapabilities = copyCapabilities(requiredCapabilities);
        if (maxReachMm <= 0) {
            throw new IllegalArgumentException("maxReachMm must be > 0");
        }
    }

    private static Set<String> copyCapabilities(Set<String> source) {
        Objects.requireNonNull(source, "requiredCapabilities");
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String capability : source) {
            String value = Objects.requireNonNull(capability, "capability");
            if (value.isEmpty()) {
                throw new IllegalArgumentException("capability must not be empty");
            }
            copy.add(value);
        }
        return Collections.unmodifiableSet(copy);
    }
}
