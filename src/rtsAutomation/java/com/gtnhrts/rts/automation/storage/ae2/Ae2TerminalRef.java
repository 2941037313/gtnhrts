package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** Terminal type plus world position; position is used only for window identity verification. */
public record Ae2TerminalRef(String terminalType, WorldPos pos) {

    public Ae2TerminalRef {
        Objects.requireNonNull(terminalType, "terminalType");
        Objects.requireNonNull(pos, "pos");
        if (terminalType.isEmpty() || terminalType.length() > 128
                || terminalType.chars().anyMatch(c -> c < 0x21 || c > 0x7e)) {
            throw new IllegalArgumentException("invalid terminalType");
        }
    }

    public boolean supported() {
        return Ae2Codes.isSupportedTerminalType(terminalType);
    }
}
