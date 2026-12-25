package com.gtnhrts.rts.api.exploration;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKind;
import java.util.Objects;

/**
 * Bounded read-only scan request. The scanner reads only loaded facts already present in a
 * {@link com.gtnhrts.rts.api.world.WorldSnapshot}; it never loads or generates chunks.
 *
 * @param includeLoadedOnly requested policy; the R2 scanner always behaves read-only and
 *     ignores any attempt to read an unloaded position regardless of this flag
 * @param maxBlocks hard budget of positions considered, including unloaded/skipped positions
 */
public record ScanRequest(
        ScopeId scope,
        int dimension,
        ScanScope box,
        boolean includeLoadedOnly,
        int maxBlocks) {

    public static final int DEFAULT_MAX_BLOCKS = 16_384;
    public static final int HARD_MAX_BLOCKS = 1_048_576;

    public ScanRequest {
        Objects.requireNonNull(scope, "scope");
        if (scope.kind() != ScopeKind.SOLO && scope.kind() != ScopeKind.MULTIPLAYER) {
            throw new IllegalArgumentException("survey scans require a SOLO or MULTIPLAYER scope");
        }
        Objects.requireNonNull(box, "box");
        if (maxBlocks <= 0 || maxBlocks > HARD_MAX_BLOCKS) {
            throw new IllegalArgumentException("maxBlocks must be in [1, " + HARD_MAX_BLOCKS + "]");
        }
    }

    /** Request using loaded-only policy and the default block budget. */
    public static ScanRequest of(ScopeId scope, int dimension, ScanScope box) {
        return new ScanRequest(scope, dimension, box, true, DEFAULT_MAX_BLOCKS);
    }

    /** Request using loaded-only policy and an explicit budget. */
    public static ScanRequest of(ScopeId scope, int dimension, ScanScope box, int maxBlocks) {
        return new ScanRequest(scope, dimension, box, true, maxBlocks);
    }
}
