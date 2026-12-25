package com.gtnhrts.rts.automation.nav.exec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** Bounded de-duplicated execution diagnostics: no coordinates, key codes, chat or exception text. */
public final class PathExecutionDiagnostics {
    private static final int MAX_ENTRIES = 256;
    public static final String NO_STANDING = "RTS-INT-002";
    public static final String STANDING_UNVERIFIED = "RTS-INT-003";
    public static final String STALE = "RTS-INT-007";
    public static final String YIELDED = "RTS-INT-011";
    public static final String NO_PATH = "RTS-INT-012";
    public static final String STUCK = "RTS-INT-013";
    public static final String OWNERSHIP_CONFLICT = "RTS-INT-014";
    public static final String UNSUPPORTED_FLIGHT = "RTS-INT-016";
    public static final String CANCELLED = "RTS-INT-017";
    public static final String REUSE_CONFLICT = "RTS-INT-018";
    public static final String NO_PATH_KEY = "rts.automation.nav.exec.noPath";
    public static final String STUCK_KEY = "rts.automation.nav.exec.stuck";
    public static final String YIELDED_KEY = "rts.automation.nav.exec.yielded";
    public static final String CANCELLED_KEY = "rts.automation.nav.exec.cancelled";
    public static final String FLIGHT_KEY = "rts.automation.nav.exec.unsupportedFlight";
    public static final String STANDING_KEY = "rts.automation.nav.exec.standingUnverified";
    public static final String STALE_KEY = "rts.automation.nav.exec.stale";

    public record Entry(String code, String messageKey, String requestId, long generation, long worldRevision,
            int nodeIndex, long tick, String reason) {
        public Entry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(messageKey, "messageKey");
            if (!messageKeyFor(code).equals(messageKey) || requestId == null || requestId.isBlank()
                    || requestId.length() > 128 || generation < 0 || worldRevision < 0 || nodeIndex < -1
                    || tick < 0 || reason == null || !reason.matches("[a-z][a-z0-9-]{0,63}")) {
                throw new IllegalArgumentException("invalid path execution diagnostic");
            }
        }
    }

    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    public static String messageKeyFor(String code) {
        return switch (code) {
            case NO_STANDING, STANDING_UNVERIFIED -> STANDING_KEY;
            case STALE, REUSE_CONFLICT -> STALE_KEY;
            case YIELDED, OWNERSHIP_CONFLICT -> YIELDED_KEY;
            case NO_PATH -> NO_PATH_KEY;
            case STUCK -> STUCK_KEY;
            case UNSUPPORTED_FLIGHT -> FLIGHT_KEY;
            case CANCELLED -> CANCELLED_KEY;
            default -> throw new IllegalArgumentException("unknown path execution diagnostic code");
        };
    }

    public synchronized Entry recordError(String code, String requestId, long generation, long worldRevision,
            int nodeIndex, long tick, String reason) {
        Entry entry = new Entry(code, messageKeyFor(code), requestId, Math.max(0L, generation),
                Math.max(0L, worldRevision), nodeIndex, Math.max(0L, tick), reason);
        String key = requestId + "\u0000" + tick + "\u0000" + code;
        if (!entries.containsKey(key)) {
            if (entries.size() >= MAX_ENTRIES) {
                var iterator = entries.entrySet().iterator();
                if (iterator.hasNext()) {
                    iterator.next();
                    iterator.remove();
                }
            }
            entries.put(key, entry);
        }
        return entry;
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(new ArrayList<>(entries.values()));
    }

    public synchronized int size() {
        return entries.size();
    }
}
