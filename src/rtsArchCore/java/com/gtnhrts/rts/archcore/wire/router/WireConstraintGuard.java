package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WiringSpec;
import java.util.Optional;

/** Entry guard for constraint shapes; over-limit values are rejected, never clamped. */
public final class WireConstraintGuard {
    private WireConstraintGuard() {
    }

    public static Optional<String> violation(WireConstraints c) {
        if (c == null) {
            return Optional.of("max-length");
        }
        if (c.maxLength() < 1 || c.maxLength() > WireConstraints.WIRE_MAX_LENGTH) {
            return Optional.of("max-length");
        }
        if (c.maxBends() < 0 || c.maxBends() > WireConstraints.WIRE_MAX_BENDS) {
            return Optional.of("max-bends");
        }
        if (c.minSeparation() < 0) {
            return Optional.of("min-separation");
        }
        return Optional.empty();
    }

    public static Optional<WireFailure> violation(WiringSpec spec) {
        return violation(spec == null ? null : spec.constraints()).map(detail ->
                new WireFailure(WireFailure.CODE_NO_ROUTE, null, detail));
    }
}
