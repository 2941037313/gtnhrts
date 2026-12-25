package com.gtnhrts.rts.ui.kit.widget;

import java.util.Objects;

/** Immutable button presentation state; label is already-resolved display text, never a key. */
public record ButtonModel(String id, String labelKey, String label, boolean enabled, ButtonVariant variant,
        boolean hovered, boolean pressed, boolean focused) {
    public enum ButtonVariant { PRIMARY, SECONDARY, GHOST, DANGER }
    public ButtonModel {
        Objects.requireNonNull(id, "id"); Objects.requireNonNull(labelKey, "labelKey");
        if (id.isEmpty()) throw new IllegalArgumentException("id must not be empty");
        label = label == null ? "" : label;
        variant = variant == null ? ButtonVariant.SECONDARY : variant;
        if (!enabled) pressed = false;
    }
    public ButtonModel withHovered(boolean v) { return new ButtonModel(id,labelKey,label,enabled,variant,v,pressed,focused); }
    public ButtonModel withPressed(boolean v) { return new ButtonModel(id,labelKey,label,enabled,variant,hovered,v,focused); }
    public ButtonModel withFocused(boolean v) { return new ButtonModel(id,labelKey,label,enabled,variant,hovered,pressed,v); }
    public ButtonModel withEnabled(boolean v) { return new ButtonModel(id,labelKey,label,v,variant,hovered,v && pressed,focused); }
}
