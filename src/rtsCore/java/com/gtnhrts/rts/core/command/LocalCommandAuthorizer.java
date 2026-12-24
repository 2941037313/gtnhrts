package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.RtsCommand;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Default local-only policy: trusted local origins may execute; network AI and module origins are
 * denied until an explicit policy replaces this authorizer. It does not implement roles or approvals.
 */
public final class LocalCommandAuthorizer implements CommandAuthorizer {

    private static final Set<CommandOrigin> ALLOWED = Collections.unmodifiableSet(EnumSet.of(
            CommandOrigin.PLAYER_UI, CommandOrigin.HOTKEY, CommandOrigin.CHAT,
            CommandOrigin.RECOVERY, CommandOrigin.TEST));

    public LocalCommandAuthorizer() {
    }

    @Override
    public boolean authorize(RtsCommand command, CommandContext context) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(context, "context");
        return ALLOWED.contains(command.origin());
    }
}
