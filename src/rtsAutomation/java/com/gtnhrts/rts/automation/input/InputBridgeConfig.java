package com.gtnhrts.rts.automation.input;

import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Immutable bridge limits. allowedKeyCodes are resolved movement bindings only; callers must not
 * include inventory/chat/Esc/pause/page/NEI bindings. Neutral package supplies no Forge key table.
 */
public record InputBridgeConfig(Set<Integer> allowedKeyCodes, int maxEventsPerTick, double maxLookYawDelta,
        double maxLookPitchDelta, int maxOwnerAgeTicks, BooleanSupplier mainThreadCheck) {
    public static final int DEFAULT_MAX_EVENTS_PER_TICK = 4;

    public InputBridgeConfig {
        Objects.requireNonNull(allowedKeyCodes, "allowedKeyCodes");
        allowedKeyCodes = Set.copyOf(allowedKeyCodes);
        if (allowedKeyCodes.isEmpty() || allowedKeyCodes.stream().anyMatch(code -> code == null || code <= 0)) {
            throw new IllegalArgumentException("allowedKeyCodes must be positive resolved movement codes");
        }
        if (maxEventsPerTick < 1 || maxEventsPerTick > 64) {
            throw new IllegalArgumentException("maxEventsPerTick must be in [1, 64]");
        }
        if (!Double.isFinite(maxLookYawDelta) || !Double.isFinite(maxLookPitchDelta)
                || maxLookYawDelta <= 0 || maxLookPitchDelta <= 0 || maxLookYawDelta > 180 || maxLookPitchDelta > 90) {
            throw new IllegalArgumentException("look delta limits must be finite positive degrees");
        }
        if (maxOwnerAgeTicks < 0) {
            throw new IllegalArgumentException("maxOwnerAgeTicks must be >= 0");
        }
        Objects.requireNonNull(mainThreadCheck, "mainThreadCheck");
    }

    /**
     * Defaults: 4 events/tick, yaw 30 degrees, pitch 20 degrees, owner age 2 ticks. The supplied
     * predicate is the real main-thread gate; tests inject a flag instead of claiming a game thread.
     */
    public static InputBridgeConfig standard(Set<Integer> movementKeyCodes, BooleanSupplier mainThreadCheck) {
        return new InputBridgeConfig(movementKeyCodes, DEFAULT_MAX_EVENTS_PER_TICK, 30.0d, 20.0d, 2,
                mainThreadCheck);
    }

    public InputBridgeConfig withMaxEventsPerTick(int value) {
        return new InputBridgeConfig(allowedKeyCodes, value, maxLookYawDelta, maxLookPitchDelta, maxOwnerAgeTicks,
                mainThreadCheck);
    }

    public InputBridgeConfig withOwnerAgeTicks(int value) {
        return new InputBridgeConfig(allowedKeyCodes, maxEventsPerTick, maxLookYawDelta, maxLookPitchDelta, value,
                mainThreadCheck);
    }
}
