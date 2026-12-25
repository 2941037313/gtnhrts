package com.gtnhrts.rts.addons.ai.provider;

import java.util.Objects;

public record ChatMessage(String role, String content) {
    public ChatMessage {
        Objects.requireNonNull(role, "role"); Objects.requireNonNull(content, "content");
        if (!role.matches("system|user|assistant|tool")) throw new IllegalArgumentException("invalid role");
        if (content.isEmpty() || content.length() > 20_000) throw new IllegalArgumentException("message content length out of bounds");
    }
}
