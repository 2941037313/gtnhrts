package com.gtnhrts.rts.api.world;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable view of one block; loaded=false means unknown/not loaded, never air.
 * An unloaded or unreadable placeholder may carry an empty blockId and rts:unloaded / rts:read-failed tags.
 */
public record BlockView(
        BlockPos pos,
        String blockId,
        String stateKey,
        boolean loaded,
        boolean passable,
        boolean standable,
        boolean blocksSight,
        boolean canBreak,
        boolean canPlace,
        Set<String> tags,
        Observation observation) {

    public BlockView {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(stateKey, "stateKey");
        tags = copyTags(tags);
        Objects.requireNonNull(observation, "observation");
    }

    private static Set<String> copyTags(Set<String> source) {
        Objects.requireNonNull(source, "tags");
        LinkedHashSet<String> copy = new LinkedHashSet<>();
        for (String tag : source) {
            String value = Objects.requireNonNull(tag, "tag");
            if (value.isEmpty()) {
                throw new IllegalArgumentException("tag must not be empty");
            }
            copy.add(value);
        }
        return Collections.unmodifiableSet(copy);
    }
}
