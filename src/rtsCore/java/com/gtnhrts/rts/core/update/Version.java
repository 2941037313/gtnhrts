package com.gtnhrts.rts.core.update;

import java.util.Objects;

/** Four part integer version; never string-sorted. */
public record Version(int a, int b, int c, int d) implements Comparable<Version> {
    public Version {
        if (a < 0 || b < 0 || c < 0 || d < 0) throw new IllegalArgumentException("negative version");
    }
    public static Version parse(String text) {
        Objects.requireNonNull(text, "version");
        String value = text.trim();
        boolean prefixed = value.startsWith("v") || value.startsWith("V");
        if (prefixed) value = value.substring(1);
        if (prefixed && !value.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:\\.[0-9]+)?"))
            throw new IllegalArgumentException("bad version");
        if (!value.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:\\.[0-9]+)?"))
            throw new IllegalArgumentException("version must be A.B.C[.D]");
        String[] parts = value.split("\\.");
        if (parts.length == 3) return new Version(part(parts[0]), part(parts[1]), part(parts[2]), 0);
        return new Version(part(parts[0]), part(parts[1]), part(parts[2]), part(parts[3]));
    }
    private static int part(String value) {
        if (value.length() > 10) throw new IllegalArgumentException("version part overflow");
        return Integer.parseInt(value);
    }
    public String canonical() { return a + "." + b + "." + c + "." + d; }
    @Override public int compareTo(Version other) {
        Objects.requireNonNull(other, "other");
        int result = Integer.compare(a, other.a);
        if (result != 0) return result;
        result = Integer.compare(b, other.b);
        if (result != 0) return result;
        result = Integer.compare(c, other.c);
        return result != 0 ? result : Integer.compare(d, other.d);
    }
    @Override public String toString() { return canonical(); }
}
