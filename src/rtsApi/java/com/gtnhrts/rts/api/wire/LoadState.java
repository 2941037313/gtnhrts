package com.gtnhrts.rts.api.wire;

/**
 * Whether electrical/fluid/channel load of a wire route could be verified. Unknown load is always
 * {@code UNVERIFIED} ({@code RTS-BLD-026}); the API never fabricates capacity or availability.
 */
public enum LoadState {
    VERIFIED,
    UNVERIFIED
}
