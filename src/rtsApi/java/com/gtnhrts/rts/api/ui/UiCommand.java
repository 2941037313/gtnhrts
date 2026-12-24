package com.gtnhrts.rts.api.ui;

import com.gtnhrts.rts.api.core.CommandOrigin;
import java.util.Map;
import java.util.Objects;

public record UiCommand(
        String requestId,
        CommandOrigin origin,
        String type,
        Map<String, Object> args,
        String confirmToken,
        boolean dryRun) {

    public UiCommand {
        requireText(requestId, "requestId");
        Objects.requireNonNull(origin, "origin");
        requireText(type, "type");
        args = Map.copyOf(Objects.requireNonNull(args, "args"));
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be empty");
        }
    }
}
