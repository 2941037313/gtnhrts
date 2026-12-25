package com.gtnhrts.rts.automation.storage.ae2;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Server-confirmed network identity scoped to one world key. Empty/blank/unconfirmed/sentinel
 * identities never construct a key; display names are never identities.
 */
public record Ae2GridKey(String worldKey, String gridIdentity) {

    public Ae2GridKey {
        worldKey = requireConfirmed(worldKey, "worldKey");
        gridIdentity = requireConfirmed(gridIdentity, "gridIdentity");
    }

    public static Optional<Ae2GridKey> confirmed(String worldKey, String gridIdentity) {
        try {
            return Optional.of(new Ae2GridKey(worldKey, gridIdentity));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    private static String requireConfirmed(String raw, String name) {
        Objects.requireNonNull(raw, name);
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 256
                || value.chars().anyMatch(c -> c < 0x21 || c > 0x7e)) {
            throw new IllegalArgumentException("invalid " + name);
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.equals("unknown") || lower.equals("unconfirmed") || lower.equals("null")
                || lower.startsWith("unconfirmed:") || lower.startsWith("predicted:")) {
            throw new IllegalArgumentException(name + " is not server-confirmed");
        }
        return value;
    }
}
