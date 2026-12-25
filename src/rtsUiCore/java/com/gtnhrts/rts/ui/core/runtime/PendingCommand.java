package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.Objects;

/** Immutable command acknowledgement track; ok=true with pending=true is only acceptance, never completion. */
public record PendingCommand(String requestId, UiCommand command, long submittedAtTick, long deadlineTick,
        long expectedRevision, boolean pending, UiResult result) {
    public PendingCommand {
        Objects.requireNonNull(requestId); Objects.requireNonNull(command);
        if (requestId.isEmpty() || !requestId.equals(command.requestId()) || submittedAtTick < 0L || deadlineTick < submittedAtTick || expectedRevision < 0L) throw new IllegalArgumentException("pending command");
        if (!pending && result == null) throw new IllegalArgumentException("terminal result required");
    }
}
