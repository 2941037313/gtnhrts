package com.gtnhrts.rts.api.world;

/** Read-only access to world facts. snapshot is a main-thread call. */
public interface WorldQuery {

    WorldSnapshot snapshot(ViewScope scope);

    long revision();
}
