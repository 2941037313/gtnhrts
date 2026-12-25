package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Canonical lower-case crop species identity {@code modid:name}. Localized names / display names
 * are never identities and can never be parsed into or compared with this value.
 */
public record CropSpeciesId(String modId, String name) implements Comparable<CropSpeciesId> {

    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern NAME = Pattern.compile("[a-z0-9_][a-z0-9_./-]{0,127}");
    private static final int MAX_CANONICAL = 200;

    public CropSpeciesId {
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(name, "name");
        if (!MOD_ID.matcher(modId).matches()) {
            throw new IllegalArgumentException("invalid crop species modId");
        }
        if (!NAME.matcher(name).matches() || name.contains("//") || name.contains("..")
                || name.endsWith("/") || name.endsWith(".")) {
            throw new IllegalArgumentException("invalid crop species name");
        }
        if (modId.length() + 1 + name.length() > MAX_CANONICAL) {
            throw new IllegalArgumentException("crop species id is too long");
        }
    }

    public static CropSpeciesId of(String modId, String name) {
        return new CropSpeciesId(modId, name);
    }

    public static CropSpeciesId parse(String canonical) {
        Objects.requireNonNull(canonical, "canonical");
        int colon = canonical.indexOf(':');
        if (colon <= 0 || colon != canonical.lastIndexOf(':') || colon == canonical.length() - 1) {
            throw new IllegalArgumentException("crop species id must be modid:name");
        }
        return new CropSpeciesId(canonical.substring(0, colon), canonical.substring(colon + 1));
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
        return MOD_ID.matcher(mod).matches() && NAME.matcher(rest).matches()
                && !rest.contains("//") && !rest.contains("..")
                && !rest.endsWith("/") && !rest.endsWith(".");
    }

    public String canonical() {
        return modId + ":" + name;
    }

    @Override
    public String toString() {
        return canonical();
    }

    @Override
    public int compareTo(CropSpeciesId other) {
        return canonical().compareTo(other.canonical());
    }
}
