package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.InputOwner;
import java.util.Objects;

/** Read-only routing snapshot. An unavailable/missing snapshot is never interpreted as WORLD. */
public record InputRouteView(InputOwner owner, long epoch, long tick, boolean available) {
    public InputRouteView {
        if (epoch < 0 || tick < 0) {
            throw new IllegalArgumentException("epoch/tick must be >= 0");
        }
        if (available && owner == null) {
            throw new IllegalArgumentException("available route view needs an owner");
        }
        if (!available && owner != null) {
            throw new IllegalArgumentException("unavailable route view must not claim an owner");
        }
    }

    public static InputRouteView of(InputOwner owner, long epoch, long tick) {
        return new InputRouteView(Objects.requireNonNull(owner, "owner"), epoch, tick, true);
    }

    public static InputRouteView unavailable() {
        return new InputRouteView(null, 0L, 0L, false);
    }

    public boolean freshFor(long currentTick, int maxAgeTicks) {
        return available && owner != null && currentTick >= tick && currentTick - tick <= maxAgeTicks;
    }
}
