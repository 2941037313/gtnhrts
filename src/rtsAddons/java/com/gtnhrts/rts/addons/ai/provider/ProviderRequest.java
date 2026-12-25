package com.gtnhrts.rts.addons.ai.provider;

import java.util.List;
import java.util.Objects;

public record ProviderRequest(String requestId, List<ChatMessage> messages, List<ProviderTool> tools, boolean readOnly, boolean stream) {
    public static final int MAX_MESSAGES = 64;
    public static final int MAX_TOTAL_CHARS = 64_000;
    public ProviderRequest {
        if (requestId == null || !requestId.matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("invalid requestId");
        messages = List.copyOf(Objects.requireNonNull(messages, "messages")); tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
        if (messages.isEmpty() || messages.size() > MAX_MESSAGES || tools.size() > 64) throw new IllegalArgumentException("message/tool limit exceeded");
        long chars = 0; for (ChatMessage m : messages) { Objects.requireNonNull(m, "message"); chars += m.content().length(); }
        if (chars > MAX_TOTAL_CHARS) throw new IllegalArgumentException("total message size limit exceeded");
    }
}
