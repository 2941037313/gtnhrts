package com.gtnhrts.rts.autocore.item;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Raw immutable NBT input tree; width and order are preserved until normalization. */
public record NbtNode(NbtKind kind, Object value) {

    public NbtNode {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(value, "value");
        value = switch (kind) {
            case BYTE -> require(value, Byte.class);
            case SHORT -> require(value, Short.class);
            case INT -> require(value, Integer.class);
            case LONG -> require(value, Long.class);
            case FLOAT -> require(value, Float.class);
            case DOUBLE -> require(value, Double.class);
            case BYTE_ARRAY -> cloneBytes((byte[]) require(value, byte[].class));
            case INT_ARRAY -> ((int[]) require(value, int[].class)).clone();
            case LONG_ARRAY -> ((long[]) require(value, long[].class)).clone();
            case STRING -> require(value, String.class);
            case LIST -> copyList(value);
            case COMPOUND -> copyCompound(value);
        };
    }

    @Override
    public Object value() {
        if (value instanceof byte[] bytes) {
            return bytes.clone();
        }
        if (value instanceof int[] ints) {
            return ints.clone();
        }
        if (value instanceof long[] longs) {
            return longs.clone();
        }
        return value;
    }

    public static NbtNode integer(NbtKind kind, long value) {
        return switch (kind) {
            case BYTE -> new NbtNode(NbtKind.BYTE, (byte) value);
            case SHORT -> new NbtNode(NbtKind.SHORT, (short) value);
            case INT -> new NbtNode(NbtKind.INT, (int) value);
            case LONG -> new NbtNode(NbtKind.LONG, value);
            default -> throw new IllegalArgumentException("not an integer NBT kind: " + kind);
        };
    }

    private static <T> T require(Object value, Class<T> type) {
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException("value does not match NBT kind: expected " + type.getSimpleName());
        }
        return type.cast(value);
    }

    private static byte[] cloneBytes(byte[] bytes) {
        return bytes.clone();
    }

    private static List<NbtNode> copyList(Object value) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("LIST value must be a List<NbtNode>");
        }
        List<NbtNode> copy = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof NbtNode node)) {
                throw new IllegalArgumentException("LIST must contain only NbtNode values");
            }
            copy.add(node);
        }
        return List.copyOf(copy);
    }

    private static Map<String, NbtNode> copyCompound(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("COMPOUND value must be a Map<String,NbtNode>");
        }
        Map<String, NbtNode> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof NbtNode node)) {
                throw new IllegalArgumentException("COMPOUND requires String keys and NbtNode values");
            }
            if (copy.put(key, node) != null) {
                throw new IllegalArgumentException("duplicate compound key");
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
