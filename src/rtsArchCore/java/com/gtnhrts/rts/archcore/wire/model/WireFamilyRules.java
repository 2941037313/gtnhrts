package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Frozen five-family matrix; this is the only family rule source used by P096/P097. */
public final class WireFamilyRules {

    private static final Map<WiringFamily, WireFamilyRule> STANDARD;

    static {
        EnumMap<WiringFamily, WireFamilyRule> rules = new EnumMap<>(WiringFamily.class);
        rules.put(WiringFamily.GT_CABLE, new WireFamilyRule(WiringFamily.GT_CABLE,
                WireFamilyRule.ConnectionSource.EXPLICIT, true, false, false, true, false, 6));
        rules.put(WiringFamily.GT_FLUID_PIPE, new WireFamilyRule(WiringFamily.GT_FLUID_PIPE,
                WireFamilyRule.ConnectionSource.EXPLICIT, true, false, false, false, false, 6));
        rules.put(WiringFamily.GT_LASER, new WireFamilyRule(WiringFamily.GT_LASER,
                WireFamilyRule.ConnectionSource.EXPLICIT, false, true, true, false, false, 2));
        rules.put(WiringFamily.AE_CABLE, new WireFamilyRule(WiringFamily.AE_CABLE,
                WireFamilyRule.ConnectionSource.AUTO, false, false, false, true, true, 6));
        rules.put(WiringFamily.OC_CABLE, new WireFamilyRule(WiringFamily.OC_CABLE,
                WireFamilyRule.ConnectionSource.AUTO, false, false, false, false, true, 6));
        STANDARD = Collections.unmodifiableMap(rules);
    }

    private WireFamilyRules() {
    }

    /** Unmodifiable family-to-rule map in enum order. */
    public static Map<WiringFamily, WireFamilyRule> standard() {
        return STANDARD;
    }

    public static WireFamilyRule rule(WiringFamily family) {
        Objects.requireNonNull(family, "family");
        return STANDARD.get(family);
    }

    public static boolean supportsJunction(WiringFamily family) {
        return rule(family).supportsJunction();
    }
}
