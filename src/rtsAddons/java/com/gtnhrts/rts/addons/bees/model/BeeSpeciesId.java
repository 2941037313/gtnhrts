package com.gtnhrts.rts.addons.bees.model;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Stable bee species identity {@code modId:path}. Display names (including localized names that
 * merely resemble a species) are never identities and are never used to construct this value.
 */
public record BeeSpeciesId(String modId, String path) implements Comparable<BeeSpeciesId> {

    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern PATH = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_./-]{0,127}");
    private static final int MAX_CANONICAL = 200;

    public BeeSpeciesId {
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(path, "path");
        if (!MOD_ID.matcher(modId).matches()) {
            throw new IllegalArgumentException("invalid species modId");
        }
        if (!PATH.matcher(path).matches() || path.contains("//") || path.contains("..")
                || path.endsWith("/") || path.endsWith(".")) {
            throw new IllegalArgumentException("invalid species path");
        }
        if (modId.length() + 1 + path.length() > MAX_CANONICAL) {
            throw new IllegalArgumentException("species id is too long");
        }
    }

    public static BeeSpeciesId of(String modId, String path) {
        return new BeeSpeciesId(modId, path);
    }

    /** Parses exactly one {@code modId:path} separator; surrounding whitespace is rejected. */
    public static BeeSpeciesId parse(String canonical) {
        Objects.requireNonNull(canonical, "canonical");
        int colon = canonical.indexOf(':');
        if (colon <= 0 || colon != canonical.lastIndexOf(':') || colon == canonical.length() - 1) {
            throw new IllegalArgumentException("species id must be modId:path");
        }
        return new BeeSpeciesId(canonical.substring(0, colon), canonical.substring(colon + 1));
    }

    public static boolean isValid(String canonical) {
        if (canonical == null || canonical.isEmpty() || canonical.length() > MAX_CANONICAL) {
            return false;
        }
        int colon = canonical.indexOf(':');
        if (colon <= 0 || colon != canonical.lastIndexOf(':') || colon == canonical.length() - 1) {
            return false;
        }
        String mod = canonical.substring(0, colon);
        String rest = canonical.substring(colon + 1);
        return MOD_ID.matcher(mod).matches() && PATH.matcher(rest).matches()
                && !rest.contains("//") && !rest.contains("..")
                && !rest.endsWith("/") && !rest.endsWith(".");
    }

    public String canonical() {
        return modId + ":" + path;
    }

    @Override
    public String toString() {
        return canonical();
    }

    @Override
    public int compareTo(BeeSpeciesId other) {
        return canonical().compareTo(other.canonical());
    }
}
