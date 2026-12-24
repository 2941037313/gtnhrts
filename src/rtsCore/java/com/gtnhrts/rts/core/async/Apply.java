package com.gtnhrts.rts.core.async;

/** Main-thread application of a validated background result. */
@FunctionalInterface
public interface Apply<T> {

    void apply(AsyncResult<T> result);
}
