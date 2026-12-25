package com.gtnhrts.rts.addons.bees.model;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Only observed genome traits. Unobserved or unknown traits are absent, never stored as
 * "unknown"/"0"/"false" defaults. Trait keys are canonical, non-localized identifiers.
 */
public final class BeeGenome {

    private static final Pattern TRAIT_KEY = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:/-]{0,63}");
    private static final int MAX_TRAITS = 64;
    private static final int MAX_VALUE = 128;
    private static final BeeGenome EMPTY = new BeeGenome(Map.of());

    private final Map<String, String> traits;

    public BeeGenome(Map<String, String> traits) {
        Objects.requireNonNull(traits, "traits");
        if (traits.size() > MAX_TRAITS) {
            throw new IllegalArgumentException("too many observed traits");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : traits.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "trait key");
            String value = Objects.requireNonNull(entry.getValue(), "trait value");
            if (!TRAIT_KEY.matcher(key).matches()) {
                throw new IllegalArgumentException("invalid trait key");
            }
            if (value.isEmpty() || value.length() > MAX_VALUE) {
                throw new IllegalArgumentException("trait value must be 1..128 characters");
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw new IllegalArgumentException("trait value must not contain control characters");
                }
            }
            sorted.put(key, value);
        }
        this.traits = Collections.unmodifiableMap(sorted);
    }

    public static BeeGenome empty() {
        return EMPTY;
    }

    public static BeeGenome of(Map<String, String> traits) {
        return new BeeGenome(traits);
    }

    public Map<String, String> traits() {
        return traits;
    }

    public boolean hasTrait(String key) {
        return key != null && traits.containsKey(key);
    }

    public Optional<String> trait(String key) {
        return Optional.ofNullable(key == null ? null : traits.get(key));
    }

    public int size() {
        return traits.size();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof BeeGenome genome && traits.equals(genome.traits);
    }

    @Override
    public int hashCode() {
        return traits.hashCode();
    }

    @Override
    public String toString() {
        return "BeeGenome" + traits;
    }
}
