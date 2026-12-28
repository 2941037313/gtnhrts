package com.gtnhrts.rts.automation.tinkers;

import java.util.Locale;

/** Stable diagnostic keys and small redaction helpers; no raw NBT, player names or coordinates. */
public final class TinkersDiagnostics {
    public static final String D_ABSENT = "rts.tinkers.diag.absent";
    public static final String D_UNSUPPORTED = "rts.tinkers.diag.unsupported";
    public static final String D_UNAVAILABLE = "rts.tinkers.diag.unavailable";
    public static final String D_DEFINITIONS_UNVERIFIED = "rts.tinkers.diag.definitionsUnverified";
    public static final String D_WINDOW_CHANGED = "rts.tinkers.diag.windowChanged";
    public static final String D_RECEIPT_UNCONFIRMED = "rts.tinkers.diag.receiptUnconfirmed";
    public static final String D_VERIFY_FAILED = "rts.tinkers.diag.verifyFailed";
    public static final String D_RESERVATION_FAILED = "rts.tinkers.diag.reservationFailed";
    public static final String D_RECOVERY_ATTENTION = "rts.tinkers.diag.recoveryAttention";

    private TinkersDiagnostics() { }

    public static String safeToken(String value) {
        if (value == null) return "";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(Math.min(normalized.length(), 96));
        for (int i = 0; i < normalized.length() && out.length() < 96; i++) {
            char c = normalized.charAt(i);
            boolean keep = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == ':' || c == '/' || c == '_' || c == '-';
            out.append(keep ? c : '_');
        }
        String token = out.toString();
        while (token.contains("..")) token = token.replace("..", "_");
        return token;
    }

    public static boolean isStableKey(String key) {
        return key != null && key.matches("rts\\.tinkers\\.[a-z][a-zA-Z0-9.]*");
    }
}
