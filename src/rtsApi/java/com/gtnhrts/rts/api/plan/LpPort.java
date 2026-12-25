package com.gtnhrts.rts.api.plan;

/** C05 Logistic Pipes order port; draft states are RECORDED. */
public interface LpPort {
    LpOrder submit(LpOrder draft);

    LpOrder poll(String orderId);
}
