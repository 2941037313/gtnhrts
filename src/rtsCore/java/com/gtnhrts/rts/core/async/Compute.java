package com.gtnhrts.rts.core.async;

/** Read-only background computation receiving cooperative budget and cancellation handles. */
@FunctionalInterface
public interface Compute<T> {

    T compute(AsyncContext context) throws Exception;
}
