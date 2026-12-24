package com.gtnhrts.rts.core.async;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Generation;

/** Read-only cooperative context exposed to a background computation. */
public interface AsyncContext {

    String operationKey();

    Generation generation();

    long worldRevision();

    long revision();

    long submittedTick();

    Budget budget();

    CancelToken cancelToken();
}
