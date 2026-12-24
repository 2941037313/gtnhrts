package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.RtsCommand;

/** Authorization hook evaluated before a new command's BEGIN record is appended. */
@FunctionalInterface
public interface CommandAuthorizer {

    boolean authorize(RtsCommand command, CommandContext context);
}
