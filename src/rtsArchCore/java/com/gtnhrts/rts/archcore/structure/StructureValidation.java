package com.gtnhrts.rts.archcore.structure;

import java.util.*;

/** Immutable validation outcome with stable codes and field-only details (no player/data payloads). */
public record StructureValidation(boolean valid, List<String> codes, List<String> details) {
    public StructureValidation {
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
        details = List.copyOf(Objects.requireNonNull(details, "details"));
        if (valid && (!codes.isEmpty() || !details.isEmpty()))
            throw new IllegalArgumentException("valid result cannot carry codes/details");
        if (!valid && codes.isEmpty())
            throw new IllegalArgumentException("invalid result requires a code");
    }
    public static StructureValidation ok() { return new StructureValidation(true, List.of(), List.of()); }
    public static StructureValidation invalid(String code, String detail) {
        return new StructureValidation(false, List.of(Objects.requireNonNull(code)), List.of(detail == null ? "" : detail));
    }
    public static StructureValidation invalid(List<String> codes, List<String> details) {
        List<String> c = List.copyOf(codes);
        if (c.isEmpty()) throw new IllegalArgumentException("codes required");
        return new StructureValidation(false, c, details == null ? List.of() : List.copyOf(details));
    }
    public StructureValidation merge(StructureValidation other) {
        Objects.requireNonNull(other, "other");
        if (valid && other.valid) return this;
        LinkedHashSet<String> c = new LinkedHashSet<>();
        List<String> d = new ArrayList<>();
        if (!valid) { c.addAll(codes); d.addAll(details); }
        if (!other.valid) { c.addAll(other.codes); d.addAll(other.details); }
        return new StructureValidation(false, List.copyOf(c), List.copyOf(d));
    }
}
