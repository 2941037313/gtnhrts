package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import java.util.Optional;

/** Stable failure tuple; only C06 wire codes and stable detail tokens are accepted. */
public record WireFailure(String code, GridPos at, String detail) {
    public static final String CODE_NO_ROUTE = WireRuleIssue.WIRE_NO_ROUTE;
    public static final String CODE_UNSUPPORTED = WireRuleIssue.WIRE_UNSUPPORTED;
    public static final String CODE_ENDPOINT = WireRuleIssue.WIRE_ENDPOINT_INVALID;
    public static final String CODE_CROSS = WireRuleIssue.WIRE_CROSS_NOT_CONNECTED;

    public WireFailure {
        if (!CODE_NO_ROUTE.equals(code) && !CODE_UNSUPPORTED.equals(code) && !CODE_ENDPOINT.equals(code)
                && !CODE_CROSS.equals(code)) {
            throw new IllegalArgumentException("unsupported wire failure code");
        }
        if (detail == null || !detail.matches("[a-z][a-z0-9-]{0,63}")) {
            throw new IllegalArgumentException("failure detail must be a stable token");
        }
    }

    public WireResult result() {
        return new WireResult(Optional.empty(), code, at, detail);
    }

    public static WireFailure fromIssue(WireRuleIssue issue) {
        return new WireFailure(issue.code(), issue.pos(), normalize(issue.detail()));
    }

    public static String normalize(String detail) {
        String lower = detail == null ? "invalid" : detail.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9-]", "-").replaceAll("-+", "-")
                .replaceAll("^-|-$", "");
        if (lower.isEmpty()) {
            lower = "invalid";
        }
        return lower.length() > 64 ? lower.substring(0, 64) : lower;
    }
}
