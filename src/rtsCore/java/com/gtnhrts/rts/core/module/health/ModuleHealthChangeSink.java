package com.gtnhrts.rts.core.module.health;

/** Optional change projection hook; P026 event/view implementation remains outside this package. */
@FunctionalInterface
public interface ModuleHealthChangeSink {
    void publish(ModuleHealthChange change);
}
