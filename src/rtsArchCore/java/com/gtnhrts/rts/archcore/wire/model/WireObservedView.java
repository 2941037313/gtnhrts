package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Optional;

/** P056/P098-style read-only observed world view; no loading or mutation is allowed here. */
public interface WireObservedView {

    boolean loaded(GridPos pos);

    Optional<WireObservedCell> wireAt(GridPos pos);

    WireSiteClass siteAt(GridPos pos);

    long revision();

    /** Fail-closed empty view: unloaded/unknown, no wire, never treated as air. */
    static WireObservedView empty() {
        return new WireObservedView() {
            @Override
            public boolean loaded(GridPos pos) {
                return false;
            }

            @Override
            public Optional<WireObservedCell> wireAt(GridPos pos) {
                return Optional.empty();
            }

            @Override
            public WireSiteClass siteAt(GridPos pos) {
                return WireSiteClass.UNLOADED;
            }

            @Override
            public long revision() {
                return 0L;
            }
        };
    }
}
