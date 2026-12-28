package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.module.RtsContext;

/** The client supplies this port so the architect source set never imports the Forge host. */
@FunctionalInterface
public interface ProjectionRenderHost {
    Registration install(RtsContext owner);

    @FunctionalInterface
    interface Registration {
        void uninstall();
    }
}
