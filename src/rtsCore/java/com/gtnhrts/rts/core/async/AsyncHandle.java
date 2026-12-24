package com.gtnhrts.rts.core.async;

/** Read-mostly handle for one submitted background computation. */
public interface AsyncHandle {

    String operationId();

    String operationKey();

    AsyncState state();

    String code();

    boolean isDone();

    boolean cancel();
}
