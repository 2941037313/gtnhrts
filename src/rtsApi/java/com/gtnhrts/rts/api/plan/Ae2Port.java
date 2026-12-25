package com.gtnhrts.rts.api.plan;

/** C05 AE2 request port; draft states are DRAFT. */
public interface Ae2Port {
    Ae2Request submit(Ae2Request draft);

    Ae2Request poll(String requestId);
}
