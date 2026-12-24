package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import java.util.Map;
import java.util.Optional;

/**
 * Idempotent command entry point. The same {@link CommandId} with the same canonical arguments
 * executes once and reuses the first recorded result; attributes are context only and never part
 * of the idempotency digest.
 */
public interface CommandBus {

    CommandResult execute(RtsCommand command);

    Optional<CommandResult> lookup(CommandId id);

    /**
     * Executes with non-persisted context attributes (for example confirmation or dry-run hints
     * supplied by a UI adapter). The default has no attributes; implementations must not record
     * attribute values in the journal or audit fields.
     */
    default CommandResult execute(RtsCommand command, Map<String, String> attributes) {
        return execute(command);
    }
}
