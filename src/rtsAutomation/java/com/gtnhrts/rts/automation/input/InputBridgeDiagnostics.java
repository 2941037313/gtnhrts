package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * In-memory, bounded, de-duplicated diagnostic sink for main-thread forwarding to P010/UI.
 * Entries deliberately contain only tick/kind/owner/leaseId/revision/reason; never key codes,
 * cursor coordinates, chat, player names or exception text. No logging or wall clock.
 */
public final class InputBridgeDiagnostics {
    public static final String OWNERSHIP_CONFLICT = "RTS-INT-014";
    public static final String YIELDED = "RTS-INT-011";
    public static final String UNSUPPORTED = "RTS-INT-016";
    public static final String CANCELLED = "RTS-INT-017";
    public static final String REPLAY_FORBIDDEN = "RTS-INT-018";
    public static final String KEY_OWNERSHIP_CONFLICT = "rts.automation.input.ownershipConflict";
    public static final String KEY_YIELDED = "rts.automation.input.yielded";
    public static final String KEY_UNSUPPORTED = "rts.automation.input.unsupported";
    public static final String KEY_CANCELLED = "rts.automation.input.cancelled";
    public static final String KEY_REPLAY_FORBIDDEN = "rts.automation.input.replayForbidden";
    public static final String KEY_RELEASED = "rts.automation.input.released";
    private static final int MAX_ENTRIES = 256;

    public record Entry(String code, String messageKey, long tick, InputKind kind, InputOwner owner,
            Long leaseId, long revision, String reason) {
        public Entry {
            if (messageKey == null || !messageKey.matches("rts\\.automation\\.input\\.[A-Za-z]+")) {
                throw new IllegalArgumentException("unknown input message key");
            }
            if (tick < 0 || revision < 0 || reason == null || reason.isBlank() || reason.length() > 80) {
                throw new IllegalArgumentException("invalid diagnostic fields");
            }
            if (code != null && !KNOWN_CODES.contains(code)) {
                throw new IllegalArgumentException("unknown input diagnostic code");
            }
        }
    }

    private static final java.util.Set<String> KNOWN_CODES = java.util.Set.of(OWNERSHIP_CONFLICT, YIELDED,
            UNSUPPORTED, CANCELLED, REPLAY_FORBIDDEN);
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    public synchronized Entry recordError(String code, long tick, InputKind kind, InputOwner owner,
            Long leaseId, long revision, String reason) {
        Objects.requireNonNull(code, "code");
        String safeReason = sanitize(reason);
        Entry entry = new Entry(code, messageKeyFor(code), Math.max(0L, tick), kind, owner, leaseId,
                Math.max(0L, revision), safeReason);
        String dedupeKey = tick + "\u0000" + code;
        if (!entries.containsKey(dedupeKey)) {
            if (entries.size() >= MAX_ENTRIES) {
                var iterator = entries.entrySet().iterator();
                if (iterator.hasNext()) {
                    iterator.next();
                    iterator.remove();
                }
            }
            entries.put(dedupeKey, entry);
        }
        return entry;
    }

    public synchronized Entry recordReleased(long tick, String reason) {
        String safeReason = sanitize(reason);
        Entry entry = new Entry(null, KEY_RELEASED, Math.max(0L, tick), null, null, null, 0L, safeReason);
        String key = tick + "\u0000released";
        entries.putIfAbsent(key, entry);
        return entry;
    }

    public synchronized List<Entry> snapshot() {
        return List.copyOf(new ArrayList<>(entries.values()));
    }

    public synchronized List<Entry> errors() {
        return entries.values().stream().filter(entry -> entry.code() != null).toList();
    }

    public synchronized int size() {
        return entries.size();
    }

    public static String messageKeyFor(String code) {
        return switch (code) {
            case OWNERSHIP_CONFLICT -> KEY_OWNERSHIP_CONFLICT;
            case YIELDED -> KEY_YIELDED;
            case UNSUPPORTED -> KEY_UNSUPPORTED;
            case CANCELLED -> KEY_CANCELLED;
            case REPLAY_FORBIDDEN -> KEY_REPLAY_FORBIDDEN;
            default -> throw new IllegalArgumentException("unknown input diagnostic code");
        };
    }

    public static String sanitize(String reason) {
        String lower = reason == null ? "" : reason.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "-")
                .replaceAll("-+", "-").replaceAll("^-|-$", "");
        if (lower.isEmpty()) {
            return "unspecified";
        }
        return lower.length() > 64 ? lower.substring(0, 64) : lower;
    }
}
