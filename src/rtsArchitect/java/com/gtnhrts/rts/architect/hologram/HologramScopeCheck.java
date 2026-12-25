package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Optional;

/** One read-only scope check: dimension, freshness, site bounds, chunk loaded, protection or projector range. */
public record HologramScopeCheck(boolean ok, Optional<GridPos> target, String kind, String code, String detail) {
    public HologramScopeCheck {
        target = target == null ? Optional.empty() : target;
        kind = kind == null ? "" : kind;
        code = code == null ? "" : code;
        detail = detail == null ? "" : detail;
    }
}
