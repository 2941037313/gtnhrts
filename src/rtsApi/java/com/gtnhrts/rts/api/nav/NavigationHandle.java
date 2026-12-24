package com.gtnhrts.rts.api.nav;

/** Handle for one started navigation; tick and cancel are main-thread operations. */
public interface NavigationHandle {

    String requestId();

    NavigationStatus status();

    void tick();

    void cancel();

    Path currentPath();
}
