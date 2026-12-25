package com.gtnhrts.rts.addons.seed;

import java.util.Optional;
import java.util.regex.Pattern;

/** Pure in-memory seed text normalizer. It never throws with or retains the input text. */
public final class SeedParser {

    private static final Pattern DECIMAL = Pattern.compile("[+-]?\\d+");

    private SeedParser() {
    }

    /**
     * Strips leading/trailing ASCII whitespace. A decimal integer that fits in signed 64 bits
     * becomes that value; an out-of-range pure decimal is rejected (never hashed). Any other
     * non-empty text becomes the sign-extended 32-bit {@link String#hashCode()} of the trimmed
     * text. Empty/blank input is rejected. No raw input appears in the returned value's string.
     */
    public static Optional<SeedInput> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        int start = 0;
        int end = raw.length();
        while (start < end && raw.charAt(start) <= 0x20) {
            start++;
        }
        while (end > start && raw.charAt(end - 1) <= 0x20) {
            end--;
        }
        if (start == end) {
            return Optional.empty();
        }
        String trimmed = raw.substring(start, end);
        if (DECIMAL.matcher(trimmed).matches()) {
            try {
                return Optional.of(new SeedInput(Long.parseLong(trimmed)));
            } catch (NumberFormatException outOfRange) {
                return Optional.empty();
            }
        }
        return Optional.of(new SeedInput((long) trimmed.hashCode()));
    }
}
