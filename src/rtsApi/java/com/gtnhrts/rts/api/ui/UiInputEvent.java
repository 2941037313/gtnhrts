package com.gtnhrts.rts.api.ui;

import java.util.Objects;

public record UiInputEvent(
        UiInputKind kind,
        int keyCode,
        char ch,
        int mouseX,
        int mouseY,
        int button,
        int wheel,
        int modifiers,
        boolean composing,
        String text) {

    public UiInputEvent {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(text, "text");
    }
}
