package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Exact canonical resource-key text codec shared by W3 commands and window readback. It mirrors the
 * frozen {@code ItemKey.canonical()} / {@code FluidKey.canonical()} format and always round-trips:
 * a token that does not re-encode to the identical text is rejected instead of guessed.
 */
public final class Step1StorageKeys {
    public static final int MAX_CANONICAL_LENGTH = 1024;
    private static final Pattern ITEM_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Comparator<ResourceKey> CANONICAL_ORDER =
            Comparator.comparing(ResourceKey::canonical);

    private Step1StorageKeys() {
    }

    /** Parses exactly the canonical text emitted by ItemKey/FluidKey; never normalizes or guesses. */
    public static ResourceKey parse(String canonical) {
        if (canonical == null || canonical.isEmpty() || canonical.length() > MAX_CANONICAL_LENGTH) {
            throw new IllegalArgumentException("canonical key empty or too long");
        }
        ResourceKey key;
        if (canonical.startsWith("i:")) {
            Cursor cursor = new Cursor(canonical, 2);
            String itemId = cursor.lengthPrefixed();
            if (!ITEM_ID.matcher(itemId).matches()) throw new IllegalArgumentException("invalid item id");
            cursor.expect(':');
            int meta = cursor.intUntilColon();
            cursor.expect(':');
            String nbt = cursor.lengthPrefixed();
            if (!cursor.atEnd()) throw new IllegalArgumentException("trailing key text");
            if (meta < 0 || meta > 32767) throw new IllegalArgumentException("meta out of range");
            key = ItemKey.of(itemId, meta, nbt);
        } else if (canonical.startsWith("f:")) {
            Cursor cursor = new Cursor(canonical, 2);
            String fluidName = cursor.lengthPrefixed();
            if (fluidName.isEmpty()) throw new IllegalArgumentException("invalid fluid name");
            cursor.expect(':');
            String nbt = cursor.lengthPrefixed();
            if (!cursor.atEnd()) throw new IllegalArgumentException("trailing key text");
            key = FluidKey.of(fluidName, nbt);
        } else {
            throw new IllegalArgumentException("unknown resource-key prefix");
        }
        if (!key.canonical().equals(canonical)) throw new IllegalArgumentException("non-canonical key text");
        return key;
    }

    /** Parses an item-only canonical key (storage transfer supports items; never fluids). */
    public static ItemKey parseItem(String canonical) {
        ResourceKey key = parse(canonical);
        if (!(key instanceof ItemKey item)) throw new IllegalArgumentException("item key required");
        return item;
    }

    /** Deterministic canonical ordering for maps/evidence. */
    public static Map<ResourceKey, Integer> sorted(Map<ResourceKey, Integer> source) {
        if (source == null || source.isEmpty()) return Map.of();
        List<ResourceKey> keys = new ArrayList<>(source.keySet());
        keys.sort(CANONICAL_ORDER);
        LinkedHashMap<ResourceKey, Integer> out = new LinkedHashMap<>();
        for (ResourceKey key : keys) {
            int count = source.get(key);
            if (count > 0) out.put(key, count);
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    /** Exact-key merge: different NBT/meta are different keys and are never combined. */
    public static void add(Map<ResourceKey, Integer> target, Map<ResourceKey, Integer> source) {
        if (source == null) return;
        for (Map.Entry<ResourceKey, Integer> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) continue;
            target.merge(entry.getKey(), entry.getValue(), Step1StorageKeys::saturatedAdd);
        }
    }

    private static int saturatedAdd(int left, int right) {
        long sum = (long) left + (long) right;
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    private static final class Cursor {
        private final String text;
        private int index;

        Cursor(String text, int index) {
            this.text = text;
            this.index = index;
        }

        int intUntilColon() {
            int start = index;
            while (index < text.length() && text.charAt(index) != ':') index++;
            if (start == index || index - start > 10) throw new IllegalArgumentException("bad number");
            int value;
            try {
                value = Integer.parseInt(text.substring(start, index));
            } catch (NumberFormatException overflow) {
                throw new IllegalArgumentException("bad number");
            }
            if (value < 0) throw new IllegalArgumentException("negative number");
            return value;
        }

        String lengthPrefixed() {
            int length = intUntilColon();
            expect(':');
            if (index + length > text.length()) throw new IllegalArgumentException("bad length");
            String value = text.substring(index, index + length);
            index += length;
            return value;
        }

        void expect(char expected) {
            if (index >= text.length() || text.charAt(index) != expected) {
                throw new IllegalArgumentException("expected separator");
            }
            index++;
        }

        boolean atEnd() {
            return index == text.length();
        }
    }
}
