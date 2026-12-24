package com.gtnhrts.rts.api.build;

import java.util.Objects;

/**
 * Full block identity: registry block id, metadata and machine model id. The machine id is nullable
 * (or empty) when the block has no machine model; it must be compared so two GT machines sharing a
 * block id and metadata are still distinguished. A null machine id is never treated as a wildcard.
 */
public record BlockIdentity(String blockId, int meta, String machineId) {

    public BlockIdentity {
        Objects.requireNonNull(blockId, "blockId");
        if (blockId.isEmpty()) {
            throw new IllegalArgumentException("blockId must not be empty");
        }
    }
}
