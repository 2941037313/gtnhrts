package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.diag.Severity;
import java.util.*;

/** The frozen C03 §7 eighteen RTS-INT codes; this package defines no new error code. */
public final class InteractionDiagCodes {
    public static final String TARGET_NOT_FOUND = "RTS-INT-001";
    public static final String TARGET_UNREACHABLE = "RTS-INT-002";
    public static final String AIM_BLOCKED = "RTS-INT-003";
    public static final String WINDOW_NOT_CONFIRMED = "RTS-INT-004";
    public static final String WRONG_WINDOW = "RTS-INT-005";
    public static final String WINDOW_LOST = "RTS-INT-006";
    public static final String SNAPSHOT_STALE = "RTS-INT-007";
    public static final String CLICK_REJECTED = "RTS-INT-008";
    public static final String CLICK_TIMEOUT_UNKNOWN = "RTS-INT-009";
    public static final String CURSOR_BLOCKED = "RTS-INT-010";
    public static final String YIELDED = "RTS-INT-011";
    public static final String NO_PATH = "RTS-INT-012";
    public static final String STUCK = "RTS-INT-013";
    public static final String INPUT_OWNERSHIP_CONFLICT = "RTS-INT-014";
    public static final String PARTIAL = "RTS-INT-015";
    public static final String UNSUPPORTED = "RTS-INT-016";
    public static final String CANCELLED = "RTS-INT-017";
    public static final String REPLAY_FORBIDDEN = "RTS-INT-018";
    private static final Map<String, String> NAMES;
    private static final Set<String> EXPLICIT_ONLY;
    static {
        LinkedHashMap<String, String> names = new LinkedHashMap<>();
        names.put(TARGET_NOT_FOUND, "target_not_found"); names.put(TARGET_UNREACHABLE, "target_unreachable");
        names.put(AIM_BLOCKED, "aim_blocked"); names.put(WINDOW_NOT_CONFIRMED, "window_not_confirmed");
        names.put(WRONG_WINDOW, "wrong_window"); names.put(WINDOW_LOST, "window_lost");
        names.put(SNAPSHOT_STALE, "snapshot_stale"); names.put(CLICK_REJECTED, "click_rejected");
        names.put(CLICK_TIMEOUT_UNKNOWN, "click_timeout_unknown"); names.put(CURSOR_BLOCKED, "cursor_blocked");
        names.put(YIELDED, "yielded"); names.put(NO_PATH, "no_path"); names.put(STUCK, "stuck");
        names.put(INPUT_OWNERSHIP_CONFLICT, "input_ownership_conflict"); names.put(PARTIAL, "partial");
        names.put(UNSUPPORTED, "unsupported"); names.put(CANCELLED, "cancelled"); names.put(REPLAY_FORBIDDEN, "replay_forbidden");
        NAMES = Collections.unmodifiableMap(names);
        EXPLICIT_ONLY = Set.of(TARGET_NOT_FOUND, TARGET_UNREACHABLE, AIM_BLOCKED, NO_PATH, STUCK,
                INPUT_OWNERSHIP_CONFLICT, UNSUPPORTED, CANCELLED, REPLAY_FORBIDDEN);
    }
    private InteractionDiagCodes() { }
    public static Set<String> all() { return NAMES.keySet(); }
    public static boolean isKnown(String code) { return code != null && NAMES.containsKey(code); }
    public static String name(String code) { return NAMES.get(code); }
    public static String titleKey(String code) {
        String name = NAMES.get(code);
        if (name == null) throw new IllegalArgumentException("unknown interaction diagnostic code");
        return "rts.automation.interact.diag.reason." + name;
    }
    public static Severity severity(String code) {
        if (!isKnown(code)) throw new IllegalArgumentException("unknown interaction diagnostic code");
        if (code.equals(PARTIAL) || code.equals(CANCELLED)) return Severity.INFO;
        if (code.equals(WINDOW_LOST) || code.equals(INPUT_OWNERSHIP_CONFLICT) || code.equals(REPLAY_FORBIDDEN)) return Severity.ERROR;
        return Severity.WARN;
    }
    public static boolean explicitOnly(String code) { return EXPLICIT_ONLY.contains(code); }
}
