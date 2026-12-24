package com.gtnhrts.rts.api.nav;

/** plan is read-only over the request snapshot; start/cancel are main-thread calls. */
public interface NavigationService {

    Path plan(NavigationRequest request);

    NavigationHandle start(NavigationRequest request, Path path);

    void cancel(String requestId);
}
