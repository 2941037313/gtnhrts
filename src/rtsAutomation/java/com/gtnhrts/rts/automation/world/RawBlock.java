package com.gtnhrts.rts.automation.world;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Raw read-only block facts produced by a read source or classifier; it never contains MC objects. */
public record RawBlock(
        String blockId,
        String stateKey,
        boolean passable,
        boolean standable,
        boolean blocksSight,
        boolean canBreak,
        boolean canPlace,
        boolean air,
        Set<String> tags) {

    public RawBlock {
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(stateKey, "stateKey");
        if (blockId.isEmpty()) {
            throw new IllegalArgumentException("blockId must not be empty");
        }
        tags = copyTags(tags);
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
