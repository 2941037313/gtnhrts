package com.gtnhrts.rts.automation.production.driver;

/** Stable-key evidence sink; never logs raw stacks, coordinates, player data or tokens. */
@FunctionalInterface
public interface DriverEvidenceSink {
    void emit(String orderId, String stageId, String code, String reason);
}
