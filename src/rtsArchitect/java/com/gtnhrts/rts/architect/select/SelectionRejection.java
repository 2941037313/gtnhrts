package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** rtsCode is populated only for existing C06 codes; internal SEL_* tokens stay in reason/code(). */
public record SelectionRejection(SelectionCode reason, String rtsCode, GridPos at, String detail) {
    public SelectionRejection {
        Objects.requireNonNull(reason, "reason");
        if (detail == null || !detail.matches("[a-z][a-z0-9_-]{0,79}")) {
            throw new IllegalArgumentException("rejection detail must be a stable lowercase token");
        }
        if (reason.isC06()) {
            if (!reason.token().equals(rtsCode)) {
                throw new IllegalArgumentException("C06 rejection requires its matching rtsCode");
            }
        } else if (rtsCode != null) {
            throw new IllegalArgumentException("internal SEL_* rejection must not masquerade as C06");
        }
    }

    public static SelectionRejection of(SelectionCode reason, GridPos at, String detail) {
        return new SelectionRejection(reason, reason.isC06() ? reason.token() : null, at, detail);
    }

    /** Canonical rejection token: C06 code for C06 reasons, SEL_* token otherwise. */
    public String code() {
        return reason.token();
    }

    public boolean isC06() {
        return reason.isC06();
    }
}
