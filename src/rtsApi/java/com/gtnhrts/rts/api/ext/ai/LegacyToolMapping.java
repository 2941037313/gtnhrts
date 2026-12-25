package com.gtnhrts.rts.api.ext.ai;

import java.util.Objects;

public record LegacyToolMapping(String legacyTool, String commandName, String taskKind, boolean readOnly) {
    public LegacyToolMapping {
        Objects.requireNonNull(legacyTool, "legacyTool"); Objects.requireNonNull(commandName, "commandName");
        taskKind = taskKind == null ? "" : taskKind;
        if (legacyTool.isBlank() || commandName.isBlank()) throw new IllegalArgumentException("mapping name required");
        if (!readOnly && taskKind.isBlank()) throw new IllegalArgumentException("write mapping requires task kind");
    }
}
