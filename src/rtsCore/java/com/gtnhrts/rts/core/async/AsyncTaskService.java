package com.gtnhrts.rts.core.async;

import com.gtnhrts.rts.core.runtime.Generation;

/** Background computation service with cooperative cancellation and main-thread application. */
public interface AsyncTaskService {

    <T> AsyncHandle submit(AsyncRequest<T> request);

    int activeCount();

    boolean isIdle();

    int cancelStale(Generation current);

    void cancelAll();

    void close();

    boolean isClosed();
}
