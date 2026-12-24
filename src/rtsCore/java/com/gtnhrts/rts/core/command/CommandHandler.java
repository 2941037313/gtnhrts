package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;

/** Registered command body. Handlers run synchronously on the main thread and must not re-enter the bus. */
@FunctionalInterface
public interface CommandHandler {

    CommandResult handle(CommandContext context, RtsCommand command);
}
