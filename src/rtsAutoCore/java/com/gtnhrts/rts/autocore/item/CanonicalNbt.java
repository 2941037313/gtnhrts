package com.gtnhrts.rts.autocore.item;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Immutable canonical NBT value. Canonical kinds reduce integers to LONG, floats to DOUBLE and
 * all numeric arrays to LONG_ARRAY; list order is preserved and compound keys are sorted.
 */
public final class CanonicalNbt {

    public static final CanonicalNbt EMPTY = new CanonicalNbt(NbtKind.COMPOUND, Map.of());

    private final NbtKind kind;
    private final Object value;

    private CanonicalNbt(NbtKind kind, Object value) {
        this.kind = kind;
        this.value = value;
    }

    public static CanonicalNbt ofLong(long value) {
        return new CanonicalNbt(NbtKind.LONG, value);
    }

    public static CanonicalNbt ofDouble(double value) {
        return new CanonicalNbt(NbtKind.DOUBLE, canonicalDouble(value));
    }

    public static CanonicalNbt ofString(String value) {
        return new CanonicalNbt(NbtKind.STRING, Objects.requireNonNull(value, "value"));
    }

    public static CanonicalNbt ofLongArray(long[] values) {
        Objects.requireNonNull(values, "values");
        return new CanonicalNbt(NbtKind.LONG_ARRAY, values.clone());
    }

    public static CanonicalNbt ofList(List<CanonicalNbt> values) {
        Objects.requireNonNull(values, "values");
        List<CanonicalNbt> copy = new ArrayList<>(values.size());
        for (CanonicalNbt value : values) {
            if (value == null) {
                throw new IllegalArgumentException("canonical list must not contain null");
            }
            copy.add(value);
        }
        return new CanonicalNbt(NbtKind.LIST, List.copyOf(copy));
    }

    public static CanonicalNbt ofCompound(Map<String, CanonicalNbt> values) {
        Objects.requireNonNull(values, "values");
        TreeMap<String, CanonicalNbt> sorted = new TreeMap<>();
        for (Map.Entry<String, CanonicalNbt> entry : values.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "key");
            CanonicalNbt value = Objects.requireNonNull(entry.getValue(), "value");
            sorted.put(key, value);
        }
        if (sorted.isEmpty()) {
            return EMPTY;
        }
        return new CanonicalNbt(NbtKind.COMPOUND, Collections.unmodifiableMap(new LinkedHashMap<>(sorted)));
    }

    public NbtKind kind() {
        return kind;
    }

    public Object value() {
        return value instanceof long[] longs ? longs.clone() : value;
    }

    public long longValue() {
        return require(NbtKind.LONG, Long.class);
    }

    public double doubleValue() {
        return require(NbtKind.DOUBLE, Double.class);
    }

    public String stringValue() {
        return require(NbtKind.STRING, String.class);
    }

    public long[] longArrayValue() {
        return ((long[]) value).clone();
    }

    @SuppressWarnings("unchecked")
    public List<CanonicalNbt> listValue() {
        return (List<CanonicalNbt>) require(NbtKind.LIST, List.class);
    }

    @SuppressWarnings("unchecked")
    public Map<String, CanonicalNbt> compoundValue() {
        return (Map<String, CanonicalNbt>) require(NbtKind.COMPOUND, Map.class);
    }

    private <T> T require(NbtKind expected, Class<T> type) {
        if (kind != expected) {
            throw new IllegalStateException("not a canonical " + expected + " value");
        }
        return type.cast(value);
    }

    static double canonicalDouble(double value) {
        if (value == 0.0d) {
            return 0.0d;
        }
        return Double.isNaN(value) ? Double.NaN : value;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof CanonicalNbt that) || kind != that.kind) {
            return false;
        }
        if (value instanceof long[] longs) {
            return that.value instanceof long[] otherLongs && Arrays.equals(longs, otherLongs);
        }
        if (value instanceof Double number) {
            return Double.doubleToLongBits(number) == Double.doubleToLongBits((Double) that.value);
        }
        return value.equals(that.value);
    }

    @Override
    public int hashCode() {
        int hash = kind.hashCode();
        if (value instanceof long[] longs) {
            return 31 * hash + Arrays.hashCode(longs);
        }
        if (value instanceof Double number) {
            return 31 * hash + Long.hashCode(Double.doubleToLongBits(number));
        }
        return 31 * hash + value.hashCode();
    }

    @Override
    public String toString() {
        return "CanonicalNbt[" + kind + "]";
    }
}
