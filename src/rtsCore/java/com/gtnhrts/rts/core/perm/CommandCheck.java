package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;

/** Command authorization input; deliberately carries no token, args or exception text. */
public record CommandCheck(
        CommandId id,
        CommandOrigin origin,
        String actor,
        String commandName,
        String capability) {

    public CommandCheck {
        if (id == null || origin == null || actor == null || actor.isEmpty()
                || commandName == null || commandName.isEmpty()
                || capability == null || capability.isEmpty()) {
            throw new IllegalArgumentException("command check fields must be present and non-empty");
        }
    }
}
