package com.gtnhrts.rts.architect.select;

import java.util.Optional;

/** Existing C06 codes plus internal SEL_* tokens; internal tokens are never C06 codes. */
public enum SelectionCode {
    OUT_OF_BOUNDS("RTS-BLD-001", true),
    INVALID_BOX("RTS-BLD-006", true),
    LIMIT_EXCEEDED("RTS-BLD-007", true),
    DIMENSION_MISMATCH("RTS-BLD-015", true),
    UNLOADED("RTS-BLD-016", true),
    UI_OWNED("SEL_UI_OWNED", false),
    CAMERA_INACTIVE("SEL_CAMERA_INACTIVE", false),
    NO_SELECTION("SEL_NO_SELECTION", false),
    STALE("SEL_STALE", false),
    LAYER_EMPTY("SEL_LAYER_EMPTY", false),
    SYNTHETIC_INPUT("SEL_SYNTHETIC_INPUT", false);

    private final String token;
    private final boolean c06;

    SelectionCode(String token, boolean c06) {
        this.token = token;
        this.c06 = c06;
    }

    public String token() {
        return token;
    }

    public boolean isC06() {
        return c06;
    }

    public static Optional<SelectionCode> fromToken(String value) {
        for (SelectionCode code : values()) {
            if (code.token.equals(value)) return Optional.of(code);
        }
        return Optional.empty();
    }
}
