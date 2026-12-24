package com.gtnhrts.rts.core.module.registry;

import com.gtnhrts.rts.api.module.RtsModule;

/** Creates a discovered module instance; class-loading or constructor failures are isolated by the registry. */
@FunctionalInterface
public interface ModuleFactory {

    RtsModule create() throws Throwable;
}
