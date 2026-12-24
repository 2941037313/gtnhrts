package com.gtnhrts.rts.core.ledger;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.data.ScopeId;
import java.util.Optional;

/** Read-only task relationship and scope port supplied by P018. */
public interface LedgerTaskLookup {

    boolean exists(TaskId taskId);

    Optional<ScopeId> scopeOf(TaskId taskId);

    boolean isDirectParentChild(TaskId parent, TaskId child);

    TaskState state(TaskId taskId);
}
