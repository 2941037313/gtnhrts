package com.gtnhrts.rts.api.wire;

import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.core.CancelToken;

/**
 * Pure routing boundary. Implementations read only the supplied world view, poll {@code cancel}
 * during long searches and return either a complete route or an explicit failure; partial routes
 * are never returned.
 */
public interface WiringRouter {

    WireResult route(WiringSpec spec, BuildWorldView view, CancelToken cancel);
}
