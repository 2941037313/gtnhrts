package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.world.ViewScope;
import java.util.Objects;

/** Exact cache identity: any revision, tick, scope or catalog change is a different key. */
public record StationCacheKey(long worldRevision, long tick, String scopeKey, long catalogRevision) {

    public StationCacheKey {
        if (worldRevision < 0L) {
            throw new IllegalArgumentException("worldRevision must be >= 0");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        Objects.requireNonNull(scopeKey, "scopeKey");
        if (scopeKey.isEmpty()) {
            throw new IllegalArgumentException("scopeKey must not be empty");
        }
        if (catalogRevision < 0L) {
            throw new IllegalArgumentException("catalogRevision must be >= 0");
        }
    }

    public static String scopeKey(ViewScope scope) {
        Objects.requireNonNull(scope, "scope");
        return scope.dimension() + "@" + scope.center().pos().x() + "," + scope.center().pos().y()
                + "," + scope.center().pos().z() + "/r" + scope.radius();
    }
}
