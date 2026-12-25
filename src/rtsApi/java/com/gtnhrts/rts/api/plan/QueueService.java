package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.data.ScopeId;
import java.util.Map;

/** C05 production queue service port. */
public interface QueueService {
    ProductionQueue snapshot(ScopeId scope);

    QueueEntry enqueue(ScopeId scope, String targetKey, int count, boolean manualTree, Map<String, String> pins,
            boolean pinned, CancelToken cancel);

    boolean setCount(ScopeId scope, String entryId, int count);

    boolean removeEntry(ScopeId scope, String entryId);

    void setRunning(ScopeId scope, boolean running);

    void startEntry(ScopeId scope, String entryId);
}
