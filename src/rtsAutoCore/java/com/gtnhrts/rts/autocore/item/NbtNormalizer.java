package com.gtnhrts.rts.autocore.item;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stateless bounded normalizer. Limits are checked before recursion/construction and failures
 * never return a partial value or truncate input. Instances hold no mutable state.
 */
public final class NbtNormalizer {

    public static final int MAX_DEPTH = 32;
    public static final int MAX_NODES = 8192;
    public static final int MAX_CHARS = 131072;

    public CanonicalNbt normalize(NbtNode raw) {
        if (raw == null) {
            return CanonicalNbt.EMPTY;
        }
        return normalize(raw, 1, new Counter());
    }

    private CanonicalNbt normalize(NbtNode raw, int depth, Counter counter) {
        if (depth > MAX_DEPTH) {
            throw failure("too-deep", MAX_DEPTH);
        }
        counter.nodes++;
        if (counter.nodes > MAX_NODES) {
            throw failure("too-many-nodes", MAX_NODES);
        }
        if (raw == null) {
            throw new IllegalArgumentException("NBT node must not be null");
        }
        return switch (raw.kind()) {
            case BYTE, SHORT, INT, LONG -> CanonicalNbt.ofLong(((Number) raw.value()).longValue());
            case FLOAT, DOUBLE -> CanonicalNbt.ofDouble(((Number) raw.value()).doubleValue());
            case BYTE_ARRAY -> {
                byte[] bytes = (byte[]) raw.value();
                long[] values = new long[bytes.length];
                for (int i = 0; i < bytes.length; i++) {
                    values[i] = bytes[i];
                }
                yield CanonicalNbt.ofLongArray(values);
            }
            case INT_ARRAY -> {
                int[] ints = (int[]) raw.value();
                long[] values = new long[ints.length];
                for (int i = 0; i < ints.length; i++) {
                    values[i] = ints[i];
                }
                yield CanonicalNbt.ofLongArray(values);
            }
            case LONG_ARRAY -> CanonicalNbt.ofLongArray((long[]) raw.value());
            case STRING -> {
                String text = (String) raw.value();
                countChars(counter, text.length());
                yield CanonicalNbt.ofString(text);
            }
            case LIST -> {
                @SuppressWarnings("unchecked")
                List<NbtNode> list = (List<NbtNode>) raw.value();
                List<CanonicalNbt> normalized = new ArrayList<>(list.size());
                for (NbtNode element : list) {
                    normalized.add(normalize(element, depth + 1, counter));
                }
                yield CanonicalNbt.ofList(normalized);
            }
            case COMPOUND -> {
                @SuppressWarnings("unchecked")
                Map<String, NbtNode> compound = (Map<String, NbtNode>) raw.value();
                Map<String, CanonicalNbt> normalized = new LinkedHashMap<>();
                for (Map.Entry<String, NbtNode> entry : compound.entrySet()) {
                    countChars(counter, entry.getKey().length());
                    normalized.put(entry.getKey(), normalize(entry.getValue(), depth + 1, counter));
                }
                yield CanonicalNbt.ofCompound(normalized);
            }
            default -> throw failure("unsupported-nbt-tag", 0L);
        };
    }

    private static void countChars(Counter counter, int chars) {
        counter.chars += chars;
        if (counter.chars > MAX_CHARS) {
            throw failure("too-long", MAX_CHARS);
        }
    }

    private static ItemIdentityException failure(String reason, long limit) {
        return new ItemIdentityException(ItemIdentityException.INVALID_NBT, reason, limit);
    }

    private static final class Counter {
        private int nodes;
        private long chars;
    }
}
