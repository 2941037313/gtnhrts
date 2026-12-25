package com.gtnhrts.rts.api.plan;

/** C05 production driver port. */
public interface ProductionDriver {
    void tick(String orderId);

    void pause(String orderId);

    void resume(String orderId);

    void emergencyStop(String orderId);

    CancelReport cancel(String orderId);
}
