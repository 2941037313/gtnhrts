package com.gtnhrts.rts.addons.research.thaum;

import java.util.Objects;
import java.util.regex.Pattern;

/** Local syntax checks only; these are neutral identifiers, not Thaumcraft registry lookups. */
final class ResearchIds {
    private static final Pattern ASPECT = Pattern.compile("[a-z][a-z0-9_]{0,47}");
    private static final Pattern PAPER = Pattern.compile("[A-Za-z0-9_.:-]{1,96}");
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9_.:@-]{1,160}");

    private ResearchIds() { }

    static String aspect(String value, String name) {
        Objects.requireNonNull(value, name);
        if (!ASPECT.matcher(value).matches()) throw new IllegalArgumentException(name + " is not a neutral aspect id");
        return value;
    }

    static String paperId(String value, String name) {
        Objects.requireNonNull(value, name);
        if (!PAPER.matcher(value).matches()) throw new IllegalArgumentException(name + " is not a paper id");
        return value;
    }

    static String text(String value, String name, int max) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > max) throw new IllegalArgumentException(name + " must be 1.." + max + " chars");
        return value;
    }

    static String scope(String value) {
        Objects.requireNonNull(value, "scope");
        if (!SCOPE.matcher(value).matches()) throw new IllegalArgumentException("scope is not a neutral key");
        return value;
    }
}
