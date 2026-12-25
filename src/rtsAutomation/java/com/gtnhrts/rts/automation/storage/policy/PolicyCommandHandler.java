package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.core.command.CommandHandler;
import java.util.Objects;

/** CommandHandler adapter; register on P015 CommandRegistry for rts.policy.* commands. */
public final class PolicyCommandHandler implements CommandHandler {
    private final PolicyCommands commands;

    public PolicyCommandHandler(PolicyCommands commands) {
        this.commands = Objects.requireNonNull(commands, "commands");
    }

    @Override
    public CommandResult handle(CommandContext context, RtsCommand command) {
        return commands.execute(context, command);
    }
}
