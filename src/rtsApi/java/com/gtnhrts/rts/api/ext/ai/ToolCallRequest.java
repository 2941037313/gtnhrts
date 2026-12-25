package com.gtnhrts.rts.api.ext.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Candidate tool call. Parameter/plan values are transient and must be redacted before persistence/logging. */
public record ToolCallRequest(String requestId, String toolCallId, String tool, String target, long quantity,
        String scope, Map<String, String> args, Map<String, String> plan, String playerId, String sessionId) {
    public ToolCallRequest {
        Objects.requireNonNull(requestId, "requestId"); Objects.requireNonNull(toolCallId, "toolCallId");
        Objects.requireNonNull(tool, "tool"); Objects.requireNonNull(target, "target");
        Objects.requireNonNull(scope, "scope"); Objects.requireNonNull(args, "args");
        Objects.requireNonNull(plan, "plan"); Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sessionId, "sessionId");
        if (requestId.isBlank() || toolCallId.isBlank() || tool.isBlank() || target.isBlank() || scope.isBlank()
                || playerId.isBlank() || sessionId.isBlank() || quantity < 0) throw new IllegalArgumentException("invalid request");
        args = Collections.unmodifiableMap(new LinkedHashMap<>(args));
        plan = Collections.unmodifiableMap(new LinkedHashMap<>(plan));
    }
}
