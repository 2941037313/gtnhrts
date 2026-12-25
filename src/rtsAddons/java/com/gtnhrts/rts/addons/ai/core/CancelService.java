package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.CancelReceipt;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import java.util.Objects;
import java.util.Optional;

/** Cancels only unsubmitted requests immediately; submitted work keeps its honest state and only flags cancel. */
public final class CancelService {
    private final ToolRequestMachine machine;
    public CancelService(ToolRequestMachine machine) { this.machine = Objects.requireNonNull(machine, "machine"); }
    public synchronized Optional<CancelReceipt> cancel(String requestId) {
        Optional<ToolRequestState> current = machine.state(requestId);
        if (current.isEmpty()) return Optional.empty();
        ToolRequestState before = current.get();
        if (before == ToolRequestState.PENDING || before == ToolRequestState.EXECUTING) {
            // Existing cancelRequested or persisted state is consulted through machine.cancelInternal.
        }
        ToolRequestMachine.Transition transition = machine.cancelInternal(requestId, 0L);
        ToolRequestState after = transition.state();
        boolean cancelRequested = after == ToolRequestState.CANCELLED || before == ToolRequestState.EXECUTING;
        return Optional.of(new CancelReceipt(requestId, after, cancelRequested, transition.code()));
    }
}
