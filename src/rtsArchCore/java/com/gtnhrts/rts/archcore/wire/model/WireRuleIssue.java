package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Stable wire rule issue; code is one of the four frozen C06 wire codes only. */
public record WireRuleIssue(String code, GridPos pos, String detail) {

    public static final String WIRE_NO_ROUTE = "RTS-BLD-022";
    public static final String WIRE_UNSUPPORTED = "RTS-BLD-023";
    public static final String WIRE_ENDPOINT_INVALID = "RTS-BLD-024";
    public static final String WIRE_CROSS_NOT_CONNECTED = "RTS-BLD-025";

    public WireRuleIssue {
        if (!WIRE_NO_ROUTE.equals(code) && !WIRE_UNSUPPORTED.equals(code)
                && !WIRE_ENDPOINT_INVALID.equals(code) && !WIRE_CROSS_NOT_CONNECTED.equals(code)) {
            throw new IllegalArgumentException("unsupported wire issue code");
        }
        if (detail == null || detail.isBlank() || detail.length() > 128 || detail.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("detail must be a non-blank token");
        }
    }

    public int priority() {
        return switch (code) {
            case WIRE_ENDPOINT_INVALID -> 0;
            case WIRE_CROSS_NOT_CONNECTED -> 1;
            case WIRE_UNSUPPORTED -> 2;
            default -> 3;
        };
    }
}
