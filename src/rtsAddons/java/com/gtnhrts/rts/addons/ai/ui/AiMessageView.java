package com.gtnhrts.rts.addons.ai.ui;

import java.util.List;
import java.util.Objects;

/** One conversation item; partial streams stay explicitly partial until confirmed. */
public record AiMessageView(String id, String role, String state, String content, boolean partial, List<AiToolCardView> toolCards) {
    public AiMessageView {
        Objects.requireNonNull(id); Objects.requireNonNull(role); Objects.requireNonNull(state); content = content == null ? "" : content;
        toolCards = List.copyOf(Objects.requireNonNull(toolCards));
    }
    public AiMessageView appendPartial(String chunk) { return new AiMessageView(id, role, "STREAMING", content + (chunk == null ? "" : chunk), true, toolCards); }
    public AiMessageView finish(boolean cancelled) { return new AiMessageView(id, role, cancelled ? "CANCELLED" : state, content, false, toolCards); }
}
