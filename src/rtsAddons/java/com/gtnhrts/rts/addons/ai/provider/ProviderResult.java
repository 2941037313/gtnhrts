package com.gtnhrts.rts.addons.ai.provider;

import java.util.List;
import java.util.Objects;

/** In-memory result only; callers must not log/export raw content/tool arguments. */
public record ProviderResult(ProviderState state, String content, List<ToolCall> toolCalls, ProviderError error) {
    public ProviderResult {
        Objects.requireNonNull(state, "state"); content = content == null ? "" : content;
        toolCalls = List.copyOf(Objects.requireNonNull(toolCalls, "toolCalls"));
        if (state == ProviderState.COMPLETED && error != null) throw new IllegalArgumentException("completed result cannot have error");
    }
    public boolean completed() { return state == ProviderState.COMPLETED; }
}
