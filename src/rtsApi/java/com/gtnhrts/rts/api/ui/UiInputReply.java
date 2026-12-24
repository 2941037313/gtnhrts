package com.gtnhrts.rts.api.ui;

import com.gtnhrts.rts.api.nav.InputOwner;
import java.util.Objects;

public record UiInputReply(
        boolean handled,
        InputOwner owner,
        boolean stopPropagation,
        boolean blockWorld,
        boolean capturePointer,
        boolean releasePointer,
        boolean requestTextFocus) {

    public UiInputReply {
        Objects.requireNonNull(owner, "owner");
    }
}
