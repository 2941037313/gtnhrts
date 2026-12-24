package com.gtnhrts.rts.api.resource;

/** Stable resource identity; canonical() is a deterministic map/persistence key. */
public interface ResourceKey {

    ResourceKind kind();

    Unit unit();

    String canonical();
}
