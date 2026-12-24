package com.gtnhrts.rts.autocore.item;

import java.util.Objects;

/** Display-only fluid projection; amount, container and names never enter FluidKey. */
public record FluidDisplay(
        String fluidName,
        String displayName,
        String plainName,
        String iconKey,
        boolean reliable,
        String messageKey) {

    public FluidDisplay {
        Objects.requireNonNull(fluidName, "fluidName");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(plainName, "plainName");
        Objects.requireNonNull(iconKey, "iconKey");
        messageKey = messageKey == null ? "" : messageKey;
    }
}
