package com.gtnhrts.rts.architect.mm.state;

import java.util.Locale;
import java.util.Objects;

/**
 * Pure identification rules for a Matter Manipulator held item. Detection uses only the observed
 * registry name, item class name, tooltip and chat text (never internal MM classes) and a MM
 * marker; the version must match the {@code 0.1.77} baseline exactly for compatibility.
 */
public final class MmProbe {

    public static final String SUPPORTED_VERSION = MmModDescriptor.BASELINE_VERSION;
    private static final String MARKER = "mattermanipulator";

    private MmProbe() {
    }

    public static MmModDescriptor inspect(MmHeldItemProbe.Facts facts) {
        Objects.requireNonNull(facts, "facts");
        if (!facts.itemPresent() || !hasMmMarker(facts)) {
            return MmModDescriptor.unavailable(facts.source());
        }
        return MmModDescriptor.detected(facts.modVersion(), facts.source());
    }

    /**
     * True when registry/class/tooltip/chat carries the normalized "Matter Manipulator" marker.
     * Case and separators are folded for recognition only; display names are never identities and
     * cannot select a species/coordinate.
     */
    public static boolean hasMmMarker(MmHeldItemProbe.Facts facts) {
        Objects.requireNonNull(facts, "facts");
        return normalized(facts.registryName()).contains(MARKER)
                || normalized(facts.className()).contains(MARKER)
                || normalized(facts.tooltip()).contains(MARKER)
                || normalized(facts.chat()).contains(MARKER);
    }

    private static String normalized(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder builder = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') {
                builder.append(c);
            }
        }
        return builder.toString();
    }
}
