package com.gtnhrts.rts.core.runtime;

import com.gtnhrts.rts.api.core.CancelToken;
import java.util.concurrent.atomic.AtomicBoolean;

/** One-shot, thread-safe cooperative cancellation source. Create one per cancellable operation. */
public final class CancelSource implements CancelToken {

    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    /** Returns the same read-only token view for this source on every call. */
    public CancelToken token() {
        return this;
    }

    public void cancel() {
        cancelled.set(true);
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }
}
