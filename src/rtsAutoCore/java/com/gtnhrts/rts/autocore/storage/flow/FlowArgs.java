package com.gtnhrts.rts.autocore.storage.flow;

import com.gtnhrts.rts.api.ledger.ReservationId;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Canonical string-only instruction args codec. Unknown/missing/duplicate/oversized/out-of-range
 * fields fail with IllegalArgumentException; no player coordinates, chat or tokens are encoded.
 */
public final class FlowArgs {
    private static final int MAX_VALUE = 4096;
    private static final int MAX_ARGS = 512;

    private FlowArgs() {
    }

    public static Map<String, String> encode(FlowRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request must not be null");
        }
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        put(out, "flow.kind", request.kind().name());
        put(out, "flow.id", request.flowId());
        put(out, "item.count", Integer.toString(request.items().size()));
        for (int i = 0; i < request.items().size(); i++) {
            ResourceAmount item = request.items().get(i);
            put(out, "item." + i + ".key", item.key().canonical());
            put(out, "item." + i + ".amount", Long.toString(item.amount()));
            if (request.kind() == FlowKind.SURPLUS) {
                put(out, "item." + i + ".keep", Long.toString(request.keepAmounts().get(i)));
            }
        }
        put(out, "source.count", Integer.toString(request.sources().size()));
        for (int i = 0; i < request.sources().size(); i++) {
            put(out, "source." + i, request.sources().get(i).value());
        }
        if (request.target() != null) {
            put(out, "target", request.target().value());
        }
        put(out, "stash.count", Integer.toString(request.stashes().size()));
        for (int i = 0; i < request.stashes().size(); i++) {
            StashRecord stash = request.stashes().get(i);
            put(out, "stash." + i + ".id", stash.stashId());
            put(out, "stash." + i + ".storage", stash.storage().value());
            put(out, "stash." + i + ".key", stash.key().canonical());
            put(out, "stash." + i + ".amount", Long.toString(stash.amount()));
            put(out, "stash." + i + ".slot", Integer.toString(stash.slotIndex()));
            put(out, "stash." + i + ".tick", Long.toString(stash.recordedAtTick()));
        }
        put(out, "reserve.count", Integer.toString(request.reservationIds().size()));
        for (int i = 0; i < request.reservationIds().size(); i++) {
            put(out, "reserve." + i, request.reservationIds().get(i).canonical());
        }
        FlowConstraints c = request.constraints();
        put(out, "opt.allowPartial", Boolean.toString(c.allowPartial()));
        put(out, "opt.wholeStackOnly", Boolean.toString(c.wholeStackOnly()));
        put(out, "opt.wholeContainerOnly", Boolean.toString(c.wholeContainerOnly()));
        put(out, "opt.preserveHotbar", Boolean.toString(c.preserveHotbar()));
        put(out, "opt.allowHotbarForFetch", Boolean.toString(c.allowHotbarForFetch()));
        put(out, "opt.maxBatches", Integer.toString(c.maxBatches()));
        put(out, "opt.maxClicksPerStep", Integer.toString(c.maxClicksPerStep()));
        if (out.size() > MAX_ARGS) {
            throw new IllegalArgumentException("encoded flow args exceed limit");
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    public static FlowRequest decode(Map<String, String> args) {
        if (args == null) {
            throw new IllegalArgumentException("args must not be null");
        }
        if (args.isEmpty() || args.size() > MAX_ARGS) {
            throw new IllegalArgumentException("args size invalid");
        }
        LinkedHashMap<String, String> remaining = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : args.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isBlank() || key.length() > 128 || value == null || value.isEmpty()
                    || value.length() > MAX_VALUE) {
                throw new IllegalArgumentException("invalid arg key/value");
            }
            if (remaining.put(key, value) != null) {
                throw new IllegalArgumentException("duplicate arg key");
            }
        }
        FlowKind kind = parseKind(take(remaining, "flow.kind"));
        String flowId = take(remaining, "flow.id");
        int itemCount = count(take(remaining, "item.count"), 1, 32);
        java.util.List<ResourceAmount> items = new java.util.ArrayList<>();
        for (int i = 0; i < itemCount; i++) {
            ResourceKey key = parseKey(take(remaining, "item." + i + ".key"));
            long amount = positiveLong(take(remaining, "item." + i + ".amount"));
            items.add(new ResourceAmount(key, amount, key.unit()));
        }
        java.util.List<Long> keeps = new java.util.ArrayList<>();
        if (kind == FlowKind.SURPLUS) {
            for (int i = 0; i < itemCount; i++) {
                keeps.add(nonNegativeLong(take(remaining, "item." + i + ".keep")));
            }
        }
        int sourceCount = count(take(remaining, "source.count"), 0, 64);
        java.util.List<StorageId> sources = new java.util.ArrayList<>();
        for (int i = 0; i < sourceCount; i++) {
            sources.add(new StorageId(take(remaining, "source." + i)));
        }
        StorageId target = remaining.containsKey("target") ? new StorageId(take(remaining, "target")) : null;
        int stashCount = count(take(remaining, "stash.count"), 0, 32);
        java.util.List<StashRecord> stashes = new java.util.ArrayList<>();
        for (int i = 0; i < stashCount; i++) {
            String prefix = "stash." + i + ".";
            String id = take(remaining, prefix + "id");
            StorageId storage = new StorageId(take(remaining, prefix + "storage"));
            ResourceKey key = parseKey(take(remaining, prefix + "key"));
            long amount = positiveLong(take(remaining, prefix + "amount"));
            int slot = integer(take(remaining, prefix + "slot"), -1, Integer.MAX_VALUE);
            long tick = nonNegativeLong(take(remaining, prefix + "tick"));
            stashes.add(new StashRecord(id, storage, key, amount, slot, tick));
        }
        int reserveCount = count(take(remaining, "reserve.count"), 0, 64);
        java.util.List<ReservationId> reserves = new java.util.ArrayList<>();
        for (int i = 0; i < reserveCount; i++) {
            reserves.add(ReservationId.parse(take(remaining, "reserve." + i)));
        }
        FlowConstraints constraints = new FlowConstraints(bool(take(remaining, "opt.allowPartial")),
                bool(take(remaining, "opt.wholeStackOnly")), bool(take(remaining, "opt.wholeContainerOnly")),
                bool(take(remaining, "opt.preserveHotbar")), bool(take(remaining, "opt.allowHotbarForFetch")),
                integer(take(remaining, "opt.maxBatches"), 1, 64),
                integer(take(remaining, "opt.maxClicksPerStep"), 1, 64));
        if (!remaining.isEmpty()) {
            throw new IllegalArgumentException("unknown flow arg key");
        }
        return new FlowRequest(flowId, kind, items, keeps, sources, target, stashes, reserves, constraints);
    }

    private static void put(Map<String, String> out, String key, String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_VALUE) {
            throw new IllegalArgumentException("arg value empty or too long: " + key);
        }
        out.put(key, value);
    }

    private static String take(Map<String, String> remaining, String key) {
        String value = remaining.remove(key);
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("missing arg " + key);
        }
        return value;
    }

    private static FlowKind parseKind(String value) {
        try {
            return FlowKind.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("invalid flow.kind");
        }
    }

    private static boolean bool(String value) {
        if ("true".equals(value)) return true;
        if ("false".equals(value)) return false;
        throw new IllegalArgumentException("boolean arg must be true/false");
    }

    private static int count(String value, int min, int max) {
        return integer(value, min, max);
    }

    private static int integer(String value, int min, int max) {
        if (!value.matches("-?[0-9]{1,10}")) {
            throw new IllegalArgumentException("invalid integer arg");
        }
        long parsed;
        try {
            parsed = Long.parseLong(value);
        } catch (NumberFormatException overflow) {
            throw new IllegalArgumentException("integer out of range");
        }
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException("integer out of range");
        }
        return (int) parsed;
    }

    private static long nonNegativeLong(String value) {
        if (!value.matches("[0-9]{1,19}")) {
            throw new IllegalArgumentException("invalid non-negative integer arg");
        }
        try {
            long parsed = Long.parseLong(value);
            return parsed;
        } catch (NumberFormatException overflow) {
            throw new IllegalArgumentException("integer out of range");
        }
    }

    private static long positiveLong(String value) {
        long parsed = nonNegativeLong(value);
        if (parsed <= 0) {
            throw new IllegalArgumentException("amount must be > 0");
        }
        return parsed;
    }

    /** Parses only the canonical ItemKey/FluidKey text emitted by this codec. */
    private static ResourceKey parseKey(String value) {
        try {
            if (value.startsWith("i:")) {
                Cursor c = new Cursor(value, 2);
                String itemId = c.lengthPrefixed();
                c.expect(':');
                int meta = c.intUntilColon();
                c.expect(':');
                String nbt = c.lengthPrefixed();
                if (!c.atEnd()) throw new IllegalArgumentException("trailing key text");
                return ItemKey.of(itemId, meta, nbt);
            }
            if (value.startsWith("f:")) {
                Cursor c = new Cursor(value, 2);
                String fluidName = c.lengthPrefixed();
                c.expect(':');
                String nbt = c.lengthPrefixed();
                if (!c.atEnd()) throw new IllegalArgumentException("trailing key text");
                return FluidKey.of(fluidName, nbt);
            }
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("invalid canonical resource key");
        }
        throw new IllegalArgumentException("invalid canonical resource key");
    }

    private static final class Cursor {
        private final String text;
        private int index;

        Cursor(String text, int index) {
            this.text = text;
            this.index = index;
        }

        private int intUntilColon() {
            int start = index;
            while (index < text.length() && text.charAt(index) != ':') index++;
            if (start == index || index - start > 10) throw new IllegalArgumentException("bad number");
            int value = Integer.parseInt(text.substring(start, index));
            if (value < 0) throw new IllegalArgumentException("negative number");
            return value;
        }

        private String lengthPrefixed() {
            int length = intUntilColon();
            expect(':');
            if (length < 0 || index + length > text.length()) throw new IllegalArgumentException("bad length");
            String value = text.substring(index, index + length);
            index += length;
            return value;
        }

        private void expect(char expected) {
            if (index >= text.length() || text.charAt(index) != expected) {
                throw new IllegalArgumentException("expected separator");
            }
            index++;
        }

        private boolean atEnd() {
            return index == text.length();
        }
    }
}
